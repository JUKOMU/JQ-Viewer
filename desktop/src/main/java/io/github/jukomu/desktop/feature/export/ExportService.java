package io.github.jukomu.desktop.feature.export;

import io.github.jukomu.desktop.bridge.ApiException;
import io.github.jukomu.desktop.bridge.EventHub;
import io.github.jukomu.desktop.feature.download.DownloadFiles;
import io.github.jukomu.desktop.feature.download.data.DownloadStore;
import io.github.jukomu.desktop.feature.download.data.StoredDownloadTask;
import io.github.jukomu.desktop.feature.download.validation.ChapterManifestValidator;
import io.github.jukomu.desktop.feature.export.archive.ArchiveExportPlanner;
import io.github.jukomu.desktop.feature.export.archive.ArchiveVolumeWriter;
import io.github.jukomu.desktop.feature.files.ExportTargetResolver;
import io.github.jukomu.desktop.feature.files.FileReferences;
import io.github.jukomu.desktop.feature.localfile.management.PdfFileValidator;
import io.github.jukomu.desktop.feature.localfile.model.*;
import io.github.jukomu.desktop.util.JsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.github.jukomu.desktop.util.LogFields.clean;
import static io.github.jukomu.desktop.util.RequestValidation.requiredTrimmedText;

/**
 * Desktop 持久化单线程通用导出队列。
 */
public final class ExportService implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(ExportService.class);
    private static final long LOG_HEARTBEAT_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
    private final ExportStore store;
    private final DownloadStore downloads;
    private final DownloadFiles downloadFiles;
    private final ExecutorService executor;
    private final EventHub events;
    private final PdfVolumeWriter pdfWriter;
    private final ArchiveVolumeWriter archiveWriter;
    private final AtomicBoolean startupReconciled = new AtomicBoolean();
    private boolean closed;
    private java.util.function.Function<StoredDownloadTask, StoredDownloadTask> metadataResolver;

    public ExportService(
        ExportStore store,
        DownloadStore downloads,
        DownloadFiles downloadFiles,
        ExecutorService executor,
        EventHub events
    ) {
        this(store, downloads, downloadFiles, executor, events,
            new PdfBoxVolumeWriter(), new ArchiveVolumeWriter());
    }

    ExportService(
        ExportStore store,
        DownloadStore downloads,
        DownloadFiles downloadFiles,
        ExecutorService executor,
        EventHub events,
        PdfVolumeWriter writer
    ) {
        this(store, downloads, downloadFiles, executor, events, writer, new ArchiveVolumeWriter());
    }

    ExportService(
        ExportStore store,
        DownloadStore downloads,
        DownloadFiles downloadFiles,
        ExecutorService executor,
        EventHub events,
        PdfVolumeWriter pdfWriter,
        ArchiveVolumeWriter archiveWriter
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.downloads = Objects.requireNonNull(downloads, "downloads");
        this.downloadFiles = Objects.requireNonNull(downloadFiles, "downloadFiles");
        this.metadataResolver = downloads::completeMetadata;
        this.executor = Objects.requireNonNull(executor, "executor");
        this.events = Objects.requireNonNull(events, "events");
        this.pdfWriter = Objects.requireNonNull(pdfWriter, "pdfWriter");
        this.archiveWriter = Objects.requireNonNull(archiveWriter, "archiveWriter");
    }

    /**
     * 恢复成品已登记的原图清理，其余活动任务标为 interrupted 并清理临时文件。
     */
    public void reconcileOnStartup() {
        if (!startupReconciled.compareAndSet(false, true)) return;
        // 所有成品完整落库后，恢复清理不再依赖可能已被删除的原图。
        for (ExportTaskResponse task : store.sourceCleanupCandidates()) {
            var volumes = store.volumes(task.exportId());
            if (volumes.isEmpty() || volumes.size() != task.totalVolumes()
                || volumes.stream().anyMatch(volume -> !"completed".equals(volume.status()))) continue;
            try {
                NormalizedTask normalized = taskFromPersisted(task, store.chapters(task.exportId()));
                for (var volume : volumes) {
                    Path output = FileReferences.parseFile(volume.outputFileRef());
                    ensureCleanupTargetOutsideSources(normalized, output);
                    if ("pdf".equals(task.format())) {
                        PdfFileValidator.validate(volume.outputFileRef(), volume.expectedPageCount());
                    } else {
                        new io.github.jukomu.desktop.feature.cbz.CbzDocumentService()
                            .validate(volume.outputFileRef(), volume.expectedPageCount());
                    }
                }
                boolean complete = deleteSourceDownloads(task.exportId(), normalized, true);
                store.updateProgress(task.exportId(), "completed", "completed",
                    task.totalPages(), task.totalPages(), task.totalVolumes(), task.totalVolumes(),
                    complete ? null : "SOURCE_CLEANUP_FAILED",
                    complete ? null : "导出已完成，但部分原下载文件未能删除");
            } catch (Exception error) {
                LOGGER.warn("无法恢复导出清理，保留剩余原图: exportId={}", task.exportId(), error);
            }
        }
        for (String tempPath : store.markActiveInterrupted()) deleteQuietly(Path.of(tempPath));
    }

    public synchronized ExportBatchResponse submit(List<ExportTaskRequest> requestedTasks) {
        synchronized (downloadFiles) {
            return submitWhileRootStable(requestedTasks);
        }
    }

    public void setMetadataResolver(java.util.function.Function<StoredDownloadTask, StoredDownloadTask> resolver) {
        this.metadataResolver = Objects.requireNonNull(resolver, "resolver");
    }

    private ExportBatchResponse submitWhileRootStable(List<ExportTaskRequest> requestedTasks) {
        requireOpen();
        if (requestedTasks == null || requestedTasks.isEmpty()) {
            throw ApiException.invalidRequest("tasks不能为空");
        }
        String batchId = UUID.randomUUID().toString();
        logEvent("submit", null, batchId, null, "submit", "queued", 0, 0, 0,
            requestedTasks.size(), null, null, false, null);
        List<ExportTaskResponse> results = new ArrayList<>();
        List<Plan> acceptedPlans = new ArrayList<>();
        for (ExportTaskRequest request : requestedTasks) {
            String exportId = UUID.randomUUID().toString();
            NormalizedTask task = null;
            try {
                task = normalize(request);
                long preflightStarted = System.nanoTime();
                Plan plan = preflight(exportId, batchId, task, request.overwriteTargets(), null, List.of());
                logEvent("preflight", plan, "preflight", "queued", elapsed(preflightStarted),
                    0, plan.images().size(), 0, plan.volumes().size(), null, null, false, null);
                if (store.hasActiveChapterConflict(plan.chapters())) {
                    logEvent("failed", plan, "submit", "failed", 0, 0, 0, 0,
                        plan.volumes().size(), "TASK_CONFLICT", null, false, null);
                    results.add(ExportTaskResponse.rejected(task.format(),
                        "TASK_CONFLICT", "相同章节已有导出任务正在排队或运行",
                        task.displayPath()));
                    continue;
                }
                reserve(plan, "queued", "queued", null, null);
                ExportTaskResponse snapshot = requireTask(exportId).withAccepted(true);
                results.add(snapshot);
                acceptedPlans.add(plan);
                publish(snapshot);
            } catch (OutputExistsException exception) {
                logEvent("failed", exportId, batchId, task.format(), "preflight", "failed", 0,
                    0, 0, 0, exception.code(), exception.getMessage(), false, exception);
                results.add(ExportTaskResponse.rejected(null, task.format(),
                    exception.code(), exception.getMessage(), task.displayPath(), exception.conflicts));
            } catch (ExportException exception) {
                logEvent("failed", exportId, batchId, task.format(), "preflight", "failed", 0,
                    0, 0, 0, exception.code(), exception.getMessage(), false, exception);
                Plan failed = failedPlan(exportId, batchId, task);
                if ("DOWNLOAD_METADATA_INCOMPLETE".equals(exception.code())) {
                    results.add(ExportTaskResponse.rejected(task.format(), exception.code(), exception.getMessage(), task.displayPath()));
                    continue;
                }
                reserve(failed, "failed", "failed", exception.code(), exception.getMessage());
                ExportTaskResponse snapshot = requireTask(exportId).withAccepted(false);
                results.add(snapshot);
                publish(snapshot);
            } catch (ApiException exception) {
                String format = request == null || request.format() == null || request.format().isBlank()
                    ? "pdf" : request.format().trim().toLowerCase(Locale.ROOT);
                String displayPath = request == null ? null : request.displayPath();
                logEvent("failed", exportId, batchId, format, "preflight", "failed", 0,
                    0, 0, 0, exception.code(), exception.getMessage(), false, exception);
                results.add(ExportTaskResponse.rejected(
                    format, exception.code(), exception.getMessage(), displayPath));
            }
        }
        for (Plan plan : acceptedPlans) schedule(plan);
        logEvent("submitted", null, batchId, null, "submit", "queued", 0, 0, 0,
            acceptedPlans.size(), null, null, false, null);
        return new ExportBatchResponse(List.copyOf(results));
    }

    public ExportTasksResponse getTasks(String format, String status, String cursor, int limit) {
        if (format != null && !format.isBlank() && !isFormat(format)) {
            throw ApiException.invalidRequest("format必须是pdf、cbz或zip");
        }
        ExportStore.Page page = store.list(format, status, cursor, limit);
        return new ExportTasksResponse(page.tasks(), page.nextCursor());
    }

    public ExportTaskResponse getTask(String exportId) {
        return requireTask(requireText(exportId, "exportId"));
    }

    public ExportTaskResponse cancel(String exportId) {
        ExportTaskResponse task = store.requestCancel(requireText(exportId, "exportId"));
        if (task == null) throw ApiException.notFound("导出任务不存在");
        if ("cancelled".equals(task.status())) cleanupQueuedCancellation(task.exportId());
        logEvent("cancelled", task.exportId(), task.batchId(), task.format(), "cancelled",
            task.status(), elapsedSince(task.createdAt()), task.currentPage(), task.totalPages(),
            task.currentVolume(), task.totalVolumes(), null, null, false, null);
        publish(task);
        return task;
    }

    public synchronized ExportTaskResponse retry(String exportId, List<String> overwriteTargets) {
        synchronized (downloadFiles) {
            return retryWhileRootStable(exportId, overwriteTargets);
        }
    }

    private ExportTaskResponse retryWhileRootStable(String exportId, List<String> overwriteTargets) {
        requireOpen();
        ExportTaskResponse persisted = requireTask(requireText(exportId, "exportId"));
        if (!ExportStore.isTerminal(persisted.status())) {
            throw ApiException.conflict("当前导出任务不能重试");
        }
        List<ExportStore.Chapter> chapters = store.chapters(exportId);
        NormalizedTask task = taskFromPersisted(persisted, chapters);
        final Plan plan;
        try {
            plan = preflight(exportId, persisted.batchId(), task, overwriteTargets,
                chapters, store.volumes(exportId));
        } catch (OutputExistsException exception) {
            return ExportTaskResponse.rejected(exportId, task.format(), exception.code(),
                exception.getMessage(), task.displayPath(), exception.conflicts);
        } catch (ExportException exception) {
            throw new ApiException("internal", 409, exception.getMessage());
        }
        if (store.hasActiveChapterConflict(plan.chapters())) {
            throw ApiException.conflict("相同章节已有导出任务正在排队或运行");
        }
        if (!store.prepareRetry(exportId, plan.volumes().stream().anyMatch(VolumePlan::overwrite),
                plan.volumes().stream().map(VolumePlan::record).toList())) {
            throw ApiException.conflict("当前导出任务不能重试");
        }
        ExportTaskResponse queued = requireTask(exportId);
        logEvent("retry", queued.exportId(), queued.batchId(), queued.format(), "submit", "queued",
            0, 0, queued.totalPages(), 0, queued.totalVolumes(), null, null, true, null);
        publish(queued);
        schedule(plan);
        return queued;
    }

    public synchronized boolean deleteTask(String exportId) {
        ExportTaskResponse task = requireTask(requireText(exportId, "exportId"));
        if (!ExportStore.isTerminal(task.status())) {
            throw ApiException.conflict("活动导出任务不能删除");
        }
        if (task.retainDownloadEntry() && "completed".equals(task.status())
            && store.chapters(exportId).stream().anyMatch(chapter ->
                downloads.findTask(chapter.albumId(), chapter.chapterId()) != null
                    && store.isSourceDeletedAfterExport(chapter.albumId(), chapter.chapterId()))) {
            throw ApiException.conflict("导出任务仍关联下载列表，请先移除对应下载记录");
        }
        for (ExportStore.Volume volume : store.volumes(exportId)) {
            deleteQuietly(Path.of(volume.tempPath()));
        }
        return store.delete(exportId);
    }

    private void schedule(Plan plan) {
        try {
            executor.execute(() -> execute(plan));
        } catch (RejectedExecutionException exception) {
            ExportTaskResponse failed = store.updateProgress(
                plan.exportId(), "failed", "failed", 0, plan.images().size(),
                0, plan.volumes().size(), "QUEUE_REJECTED", "导出队列已关闭");
            cleanupTemporaryFiles(plan);
            logEvent("failed", plan, "submit", "failed", 0, 0, plan.images().size(),
                0, plan.volumes().size(), "QUEUE_REJECTED", "导出队列已关闭", false, exception);
            publish(failed);
        }
    }

    private void execute(Plan plan) {
        long startedNanos = System.nanoTime();
        ExportTaskResponse claimed = store.claim(plan.exportId());
        if (claimed == null) return;
        logEvent("started", plan, "prepare", "running", 0, 0, plan.images().size(),
            0, plan.volumes().size(), null, null, false, null);
        publish(claimed);
        try {
            for (VolumePlan volume : plan.volumes()) {
                checkCancelled(plan.exportId());
                long volumeStarted = System.nanoTime();
                store.markVolumeStatus(plan.exportId(), volume.record().volumeIndex(), "writing");
                logEvent("started", plan, "writing", "running", elapsed(startedNanos),
                    volume.record().startPage(), plan.images().size(), volume.record().volumeIndex(),
                    plan.volumes().size(), null, null, false, null);
                publish(store.updateProgress(
                    plan.exportId(), "running", "writing", volume.record().startPage(),
                    plan.images().size(), volume.record().volumeIndex(), plan.volumes().size(),
                    null, null));

                VolumeReport report = writeTemporary(plan, volume);
                checkCancelled(plan.exportId());
                logEvent("validated", plan, "validating", "running", elapsed(volumeStarted),
                    volume.record().endPage(), plan.images().size(), volume.record().volumeIndex(),
                    plan.volumes().size(), null, null, false, null);
                long publishStarted = System.nanoTime();
                Path target = ExportTargetResolver.resolvePersisted(
                    plan.task().folderRef(), volume.record().targetName());
                if (!target.equals(volume.outputFile())) {
                    throw new ExportException(code(plan.task().format(), "TARGET_INVALID"), "导出目标位置已变化");
                }
                publishTemporary(plan.task().format(), volume);
                logEvent("published", plan, "publishing", "running", elapsed(publishStarted),
                    volume.record().endPage(), plan.images().size(), volume.record().volumeIndex(),
                    plan.volumes().size(), null, null, false, null);
                String fileRef = FileReferences.fileRef(volume.outputFile());
                store.completeVolumeAndRegisterFile(
                    plan.exportId(), volume.record().volumeIndex(), fileRef,
                    volume.record().displayPath(), volume.outputFile().getFileName().toString(),
                    report.fileSize(), report.pageCount());
                logEvent("volume_completed", plan, "completed", "running", elapsed(volumeStarted),
                    volume.record().endPage(), plan.images().size(), volume.record().volumeIndex(),
                    plan.volumes().size(), null, null, false, null);
            }
            boolean cleanupComplete = deleteSourceDownloads(plan.exportId(), plan.task(), false);
            ExportTaskResponse completed = store.updateProgress(
                plan.exportId(), "completed", "completed", plan.images().size(),
                plan.images().size(), plan.volumes().size(), plan.volumes().size(),
                cleanupComplete ? null : "SOURCE_CLEANUP_FAILED",
                cleanupComplete ? null : "导出已完成，但部分原下载文件未能删除");
            publish(completed);
            logEvent("completed", plan, "completed", "completed", elapsed(startedNanos),
                plan.images().size(), plan.images().size(), plan.volumes().size(),
                plan.volumes().size(), null, null, false, null);
        } catch (CancelledException | InterruptedException exception) {
            if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
            String status = store.completedVolumeCount(plan.exportId()) > 0 ? "partial" : "cancelled";
            int currentVolume = requireTask(plan.exportId()).currentVolume();
            finishFailure(plan, status,
                "CANCELLED", "导出已取消");
            logEvent("cancelled", plan, "cancelled", status, elapsed(startedNanos),
                0, plan.images().size(), currentVolume, plan.volumes().size(), "CANCELLED",
                "导出已取消", false, exception);
        } catch (Exception exception) {
            ExportFailure failure = describe(exception, plan.task().format());
            String status = store.completedVolumeCount(plan.exportId()) > 0 ? "partial" : "failed";
            int currentVolume = requireTask(plan.exportId()).currentVolume();
            finishFailure(plan, status,
                failure.code(), failure.message());
            logEvent("failed", plan, "failed", status, elapsed(startedNanos),
                0, plan.images().size(), currentVolume, plan.volumes().size(), failure.code(),
                failure.message(), false, exception);
        }
    }

    private boolean deleteSourceDownloads(String exportId, NormalizedTask task, boolean recovering) {
        if (!task.deleteSourceAfterExport() || "zip".equals(task.format())) return true;
        boolean complete = true;
        for (RequestedChapter chapter : task.chapters()) {
            var download = downloads.findTask(chapter.albumId(), chapter.chapterId());
            if (download == null) {
                store.updateSourceCleanup(exportId, chapter.albumId(), chapter.chapterId(), "deleted");
                continue;
            }
            // 恢复旧导出时不能清理后来建立的下载任务。
            if (!"completed".equals(download.status())
                || (recovering && download.createdAt() > store.find(exportId).createdAt())) {
                complete = false;
                store.updateSourceCleanup(exportId, chapter.albumId(), chapter.chapterId(), "failed");
                continue;
            }
            try {
                downloadFiles.cleanup(download.relativeDirectory());
                if (!task.retainDownloadEntry()) downloads.deleteTask(download.taskId());
                store.updateSourceCleanup(exportId, chapter.albumId(), chapter.chapterId(), "deleted");
            } catch (RuntimeException exception) {
                complete = false;
                store.updateSourceCleanup(exportId, chapter.albumId(), chapter.chapterId(), "failed");
                LOGGER.warn("导出已完成，但原下载文件清理失败: albumId={} chapterId={} errorClass={}",
                    chapter.albumId(), chapter.chapterId(), exception.getClass().getSimpleName(), exception);
            }
        }
        return complete;
    }

    /** 输出文件不能位于本次原图清理会递归删除的目录中。 */
    private void ensureCleanupTargetOutsideSources(NormalizedTask task, Path output)
        throws IOException, ExportException {
        if (!task.deleteSourceAfterExport()) return;
        Path canonicalOutput = output.toFile().getCanonicalFile().toPath();
        for (RequestedChapter chapter : task.chapters()) {
            Path source = downloadFiles.chapterDirectory(
                downloadFiles.relativeDirectory(chapter.albumId(), chapter.chapterId()))
                .toFile().getCanonicalFile().toPath();
            if (canonicalOutput.startsWith(source)) {
                throw new ExportException(code(task.format(), "TARGET_INVALID"),
                    "导出位置位于待清理的原图目录内，请更换导出位置");
            }
        }
    }

    private VolumeReport writeTemporary(Plan plan, VolumePlan volume) throws Exception {
        long startedNanos = System.nanoTime();
        long[] lastLogNanos = {0};
        int[] lastLoggedPage = {0};
        PdfVolumeWriter.Progress progress = pageCount -> {
            checkCancelled(plan.exportId());
            int taskPage = volume.record().startPage() + pageCount;
            long now = System.nanoTime();
            boolean due = shouldLogProgress(now, pageCount, lastLogNanos[0], lastLoggedPage[0],
                volume.record().expectedPageCount());
            if (due) {
                lastLogNanos[0] = now;
                lastLoggedPage[0] = pageCount;
                logEvent("progress", plan, "writing", "running", elapsed(startedNanos), taskPage,
                    plan.images().size(), volume.record().volumeIndex(), plan.volumes().size(),
                    null, null, false, null);
            }
            publish(store.updateProgress(
                plan.exportId(), "running", "writing", taskPage,
                plan.images().size(), volume.record().volumeIndex(),
                plan.volumes().size(), null, null));
        };
        if ("pdf".equals(plan.task().format())) {
            List<Path> volumeImages = plan.images().subList(
                volume.record().startPage(), volume.record().endPage());
            pdfWriter.write(volumeImages, volume.temporaryFile(), plan.task().useOriginal(),
                plan.task().compressionRatio(), progress);
            PdfFileValidator.Report report = validateTemporary(volume);
            logEvent("validated", plan, "validating", "running", 0, volume.record().endPage(),
                plan.images().size(), volume.record().volumeIndex(), plan.volumes().size(),
                null, null, false, null);
            return new VolumeReport(report.fileSize(), report.pageCount());
        }

        ArchiveExportPlanner.Plan archivePlan = ArchiveExportPlanner.plan(
            plan.task().format(), plan.task().mode(), plan.task().albumId(),
            plan.task().albumTitle(), plan.task().authors(),
            plan.chapters().stream().map(chapter -> new ArchiveExportPlanner.Chapter(
                chapter.chapterId(), chapter.chapterTitle(), chapter.sortOrder(),
                chapter.expectedPageCount())).toList(),
            plan.images(), volume.record().startPage(), volume.record().endPage(),
            volume.record().volumeIndex(), plan.volumes().size());
        ArchiveVolumeWriter.Report report = archiveWriter.write(
            archivePlan, volume.temporaryFile(), progress::pageWritten);
        return new VolumeReport(report.fileSize(), report.pageCount());
    }

    private void finishFailure(Plan plan, String status, String code, String message) {
        cleanupTemporaryFiles(plan);
        for (ExportStore.Volume volume : store.volumes(plan.exportId())) {
            store.markVolumeStatus(plan.exportId(), volume.volumeIndex(), status);
        }
        ExportTaskResponse current = requireTask(plan.exportId());
        publish(store.updateProgress(
            plan.exportId(), status, status, current.currentPage(), plan.images().size(),
            store.completedVolumeCount(plan.exportId()), plan.volumes().size(), code, message));
    }

    private Plan preflight(
        String exportId,
        String batchId,
        NormalizedTask task,
        List<String> overwriteTargets,
        List<ExportStore.Chapter> persistedChapters,
        List<ExportStore.Volume> persistedVolumes
    ) throws ExportException {
        List<ExportStore.Chapter> chapters = new ArrayList<>();
        List<Path> images = new ArrayList<>();
        List<RequestedChapter> requested = task.chapters();
        String albumTitle = task.albumTitle();
        String coverUrl = task.coverUrl();
        String authors = task.authors();
        Boolean singleEpisode = task.singleEpisode();
        for (int index = 0; index < requested.size(); index++) {
            RequestedChapter chapter = requested.get(index);
            StoredDownloadTask download = downloads.findTask(chapter.albumId(), chapter.chapterId());
            if (download == null || !"completed".equals(download.status())) {
                throw new ExportException("DOWNLOAD_NOT_COMPLETED",
                    "章节“" + chapter.title() + "”尚未完成下载");
            }
            try {
                download = metadataResolver.apply(download);
                if (download.chapterTitle() == null || download.chapterTitle().isBlank()
                    || download.albumTitle() == null || download.albumTitle().isBlank()
                    || download.isSingleEpisode() == null) {
                    throw new IllegalStateException("DOWNLOAD_METADATA_INCOMPLETE");
                }
            } catch (RuntimeException exception) {
                throw new ExportException("DOWNLOAD_METADATA_INCOMPLETE", "无法补全下载元数据", exception);
            }
            if (index == 0) {
                albumTitle = value(download.albumTitle());
                coverUrl = value(download.coverUrl());
                authors = authorText(download.author(), download.authorsJson());
                singleEpisode = download.isSingleEpisode();
            }
            chapter = new RequestedChapter(chapter.albumId(), chapter.chapterId(),
                value(download.chapterTitle()), download.chapterSortOrder());
            var pages = downloads.pages(download.taskId());
            if (pages.stream().anyMatch(page -> !page.completed())) {
                throw new ExportException("DOWNLOAD_MANIFEST_INVALID",
                    "章节“" + chapter.title() + "”下载清单不完整");
            }
            ChapterManifestValidator.Report manifest;
            try {
                manifest = ChapterManifestValidator.validate(
                    downloads, downloadFiles, chapter.albumId(), chapter.chapterId());
            } catch (ChapterManifestValidator.ValidationException exception) {
                throw new ExportException(exportValidationCode(exception.code()),
                    "章节“" + chapter.title() + "”" + exception.getMessage(), exception);
            }
            images.addAll(manifest.expectedFiles());
            int sortOrder = chapter.sortOrder() != null
                ? chapter.sortOrder() : download.chapterSortOrder();
            chapters.add(new ExportStore.Chapter(
                index, chapter.albumId(), chapter.chapterId(), chapter.title(),
                sortOrder, manifest.totalPages()));
        }
        if (images.isEmpty()) throw new ExportException("DOWNLOAD_MANIFEST_INVALID", "没有可导出的图片");

        if (persistedChapters != null) {
            ensureRetryLayoutUnchanged(persistedChapters, persistedVolumes, chapters,
                images.size(), task.splitPages(), task.format());
        }

        Path root;
        try {
            root = io.github.jukomu.desktop.feature.files.FileReferences.parseFolder(task.folderRef());
        } catch (RuntimeException exception) {
            throw new ExportException(code(task.format(), "TARGET_INVALID"), "导出目录引用无效", exception);
        }
        if (!Files.isDirectory(root) || !Files.isWritable(root)) {
            throw new ExportException(code(task.format(), "TARGET_INACCESSIBLE"),
                "导出目录不存在或不可写");
        }
        String resolvedDisplayTitle = "merged".equals(task.mode()) ? albumTitle
            : chapters.get(0).chapterTitle();
        NormalizedTask resolved = new NormalizedTask(task.format(), task.mode(), task.albumId(),
            albumTitle, coverUrl, authors, singleEpisode, resolvedDisplayTitle,
            chapters.stream().map(c -> new RequestedChapter(c.albumId(), c.chapterId(),
                c.chapterTitle(), c.sortOrder())).toList(), task.folderRef(), task.targetName(),
            task.displayPath(), task.useOriginal(), task.compressionRatio(), task.splitPages(),
            task.deleteSourceAfterExport(), task.retainDownloadEntry());
        // 元数据补全后再构造目标卷，确保后续目标布局使用已固定的任务快照。
        List<VolumePlan> volumes = buildVolumes(
            exportId, resolved, images.size(), overwriteTargets == null ? Set.of() : new HashSet<>(overwriteTargets),
            persistedChapters == null ? null : persistedVolumes);
        return new Plan(exportId, batchId, resolved,
            List.copyOf(chapters), List.copyOf(images), List.copyOf(volumes));
    }

    private List<VolumePlan> buildVolumes(
        String exportId,
        NormalizedTask task,
        int totalPages,
        Set<String> overwriteTargets,
        List<ExportStore.Volume> persistedVolumes
    ) throws ExportException {
        int pagesPerVolume = task.splitPages() > 0 ? task.splitPages() : totalPages;
        int volumeCount = 1 + (totalPages - 1) / pagesPerVolume;
        List<VolumePlan> volumes = new ArrayList<>(volumeCount);
        List<ExportTaskResponse.OverwriteConflict> conflicts = new ArrayList<>();
        String taskKey = task.mode() + ":" + task.chapters().stream()
            .map(chapter -> chapter.albumId() + "/" + chapter.chapterId()).toList();
        for (int index = 0; index < volumeCount; index++) {
            int start = index * pagesPerVolume;
            int end = start + Math.min(totalPages - start, pagesPerVolume);
            String targetName = persistedVolumes != null ? persistedVolumes.get(index).targetName()
                : volumeCount == 1 ? task.targetName() : ExportTargetResolver.withVolumeSuffix(
                    task.targetName(), String.format(Locale.ROOT, "_%03d-%03d", start + 1, end));
            Path output;
            try {
                output = ExportTargetResolver.resolvePersisted(task.folderRef(), targetName);
                ensureCleanupTargetOutsideSources(task, output);
                Files.createDirectories(output.getParent());
            } catch (RuntimeException | IOException exception) {
                throw new ExportException(code(task.format(), "TARGET_INVALID"),
                    "导出目标路径无效", exception);
            }
            boolean overwrite = false;
            if (Files.exists(output)) {
                if (!Files.isRegularFile(output)) {
                    throw new ExportException(code(task.format(), "TARGET_INVALID"),
                        "导出目标不是普通文件");
                }
                String target = taskKey + ":" + (index + 1) + ":" + start + ":" + end + ":"
                    + FileReferences.fileRef(output);
                overwrite = overwriteTargets.contains(target);
                if (!overwrite) conflicts.add(new ExportTaskResponse.OverwriteConflict(
                    index + 1, target, output.toString()));
            }
            Path temporary = output.resolveSibling(".jq-export-" + exportId + "-" + (index + 1)
                + ".tmp." + task.format());
            ExportStore.Volume record = new ExportStore.Volume(
                index + 1, start, end, end - start, targetName,
                output.toString(), temporary.toString());
            volumes.add(new VolumePlan(record, output, temporary, overwrite));
        }
        if (!conflicts.isEmpty()) throw new OutputExistsException(code(task.format(), "OUTPUT_EXISTS"),
            "目标文件已存在，请确认覆盖后重试: " + conflicts.get(0).displayPath(), List.copyOf(conflicts));
        return volumes;
    }

    private void reserve(Plan plan, String status, String phase, String code, String message) {
        long now = System.currentTimeMillis();
        NormalizedTask task = plan.task();
        store.reserve(new ExportStore.ReserveTask(
                plan.exportId(), plan.batchId(), task.format(), task.mode(), task.albumId(),
                task.albumTitle(), task.coverUrl(), task.authors(), task.singleEpisode(),
                "merged".equals(task.mode()) ? null : task.chapters().get(0).chapterId(),
                task.displayTitle(), task.folderRef(), task.targetName(), task.displayPath(),
                plan.volumes().stream().anyMatch(VolumePlan::overwrite), task.useOriginal(), task.compressionRatio(),
                task.splitPages(), task.deleteSourceAfterExport(), task.retainDownloadEntry(),
                status, phase, plan.images().size(), code, message, now),
            plan.chapters(), plan.volumes().stream().map(VolumePlan::record).toList());
    }

    private static Plan failedPlan(String exportId, String batchId, NormalizedTask task) {
        List<ExportStore.Chapter> chapters = new ArrayList<>();
        for (int index = 0; index < task.chapters().size(); index++) {
            RequestedChapter chapter = task.chapters().get(index);
            chapters.add(new ExportStore.Chapter(index, chapter.albumId(), chapter.chapterId(),
                chapter.title(), chapter.sortOrder() == null ? 0 : chapter.sortOrder(), 0));
        }
        return new Plan(exportId, batchId, task, List.copyOf(chapters), List.of(), List.of());
    }

    private static NormalizedTask normalize(ExportTaskRequest request) {
        if (request == null) throw ApiException.invalidRequest("tasks包含空任务");
        String format = request.format() == null || request.format().isBlank()
            ? "pdf" : request.format().trim().toLowerCase(Locale.ROOT);
        if (!isFormat(format)) {
            throw ApiException.invalidRequest("format必须是pdf、cbz或zip");
        }
        String mode = request.mode() == null || request.mode().isBlank() ? "chapter" : request.mode();
        if (!"chapter".equals(mode) && !"merged".equals(mode)) {
            throw ApiException.invalidRequest("mode必须是chapter或merged");
        }
        String albumId = requireText(request.albumId(), "albumId");
        if (request.target() == null) throw ApiException.invalidRequest("target不能为空");
        String folderRef = requireText(request.target().folder(), "target.folder");
        String targetName = ExportTargetResolver.normalizeRelativePath(
            requireText(request.target().relativePath(), "target.relativePath"));
        String extension = "." + format;
        if (!targetName.toLowerCase(Locale.ROOT).endsWith(extension)) {
            throw ApiException.invalidRequest("target.relativePath必须以" + extension + "结尾");
        }
        List<RequestedChapter> chapters = new ArrayList<>();
        if ("merged".equals(mode)) {
            if (request.chapters() == null || request.chapters().isEmpty()) {
                throw ApiException.invalidRequest("merged任务的chapters不能为空");
            }
            for (ExportTaskChapterRequest chapter : request.chapters()) {
                if (chapter == null) throw ApiException.invalidRequest("chapters包含空章节");
                chapters.add(new RequestedChapter(
                    requireText(chapter.albumId(), "chapters.albumId"),
                    requireText(chapter.chapterId(), "chapters.chapterId"),
                    "", null));
            }
        } else {
            chapters.add(new RequestedChapter(albumId,
                requireText(request.chapterId(), "chapterId"),
                "", null));
        }
        String displayTitle = request.chapterTitle();
        if (displayTitle == null || displayTitle.isBlank()) displayTitle = request.albumTitle();
        if (displayTitle == null || displayTitle.isBlank()) displayTitle = albumId;
        double compressionRatio = request.compressionRatio() == null ? 1D
            : Math.max(0.1D, Math.min(1D, request.compressionRatio()));
        int splitPages = Math.max(0, request.splitPages() == null ? 0 : request.splitPages());
        boolean deleteSource = "zip".equals(format) ? false
            : Boolean.TRUE.equals(request.deleteSourceAfterExport());
        boolean retainEntry = deleteSource && Boolean.TRUE.equals(request.retainDownloadEntry());
        return new NormalizedTask(
            format, mode, albumId, "", "", "", null, albumId,
            List.copyOf(chapters), folderRef, targetName, value(request.displayPath()),
            !"pdf".equals(format) || request.useOriginal() == null || request.useOriginal(),
            compressionRatio,
            splitPages, deleteSource, retainEntry);
    }

    private static NormalizedTask taskFromPersisted(
        ExportTaskResponse task,
        List<ExportStore.Chapter> chapters
    ) {
        List<RequestedChapter> requested = chapters.stream()
            .map(chapter -> new RequestedChapter(chapter.albumId(), chapter.chapterId(),
                chapter.chapterTitle(), chapter.sortOrder()))
            .toList();
        return new NormalizedTask(
            task.format(), task.mode(), task.albumId(), task.albumTitle(), task.coverUrl(), task.authors(),
            task.isSingleEpisode(), task.displayTitle(), requested, task.targetFolderRef(),
            task.targetName(), task.displayPath(), task.useOriginal(), task.compressionRatio(),
            task.splitPages(), task.deleteSourceAfterExport(),
            task.retainDownloadEntry());
    }

    private static void ensureRetryLayoutUnchanged(
        List<ExportStore.Chapter> persistedChapters,
        List<ExportStore.Volume> persistedVolumes,
        List<ExportStore.Chapter> chapters,
        int totalPages,
        int splitPages,
        String format
    ) throws ExportException {
        int pagesPerVolume = splitPages > 0 ? splitPages : totalPages;
        if (persistedChapters.size() != chapters.size()
            || persistedVolumes.size() != 1 + (totalPages - 1) / pagesPerVolume) {
            throw retryInputChanged(format);
        }
        for (int index = 0; index < persistedChapters.size(); index++) {
            ExportStore.Chapter before = persistedChapters.get(index);
            ExportStore.Chapter after = chapters.get(index);
            if (!before.albumId().equals(after.albumId())
                || !before.chapterId().equals(after.chapterId())
                || before.expectedPageCount() != after.expectedPageCount()) {
                throw retryInputChanged(format);
            }
        }
        for (int index = 0; index < persistedVolumes.size(); index++) {
            ExportStore.Volume before = persistedVolumes.get(index);
            int start = index * pagesPerVolume;
            int end = start + Math.min(totalPages - start, pagesPerVolume);
            if (before.volumeIndex() != index + 1 || before.startPage() != start
                || before.endPage() != end || before.expectedPageCount() != end - start) {
                throw retryInputChanged(format);
            }
        }
    }

    private static PdfFileValidator.Report validateTemporary(VolumePlan volume) throws ExportException {
        try {
            return PdfFileValidator.validate(FileReferences.fileRef(volume.temporaryFile()),
                volume.record().expectedPageCount());
        } catch (PdfFileValidator.ValidationException exception) {
            throw new ExportException(exception.code(), exception.getMessage(), exception);
        }
    }

    private static void publishTemporary(String format, VolumePlan volume) throws Exception {
        try {
            if (volume.overwrite()) {
                try {
                    Files.move(volume.temporaryFile(), volume.outputFile(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException exception) {
                    Files.move(volume.temporaryFile(), volume.outputFile(),
                        StandardCopyOption.REPLACE_EXISTING);
                }
            } else {
                java.io.OutputStream created = Files.newOutputStream(volume.outputFile(),
                    java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE);
                try (java.io.OutputStream output = created) {
                    Files.copy(volume.temporaryFile(), output);
                } catch (IOException | RuntimeException failure) {
                    try {
                        Files.delete(volume.outputFile());
                    } catch (IOException | RuntimeException cleanupFailure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                    throw failure;
                }
                Files.delete(volume.temporaryFile());
            }
        } catch (FileAlreadyExistsException exception) {
            throw new OutputExistsException(code(format, "OUTPUT_EXISTS"),
                "目标文件已存在，请确认覆盖后重试: " + volume.outputFile(), List.of());
        }
    }

    private void checkCancelled(String exportId) throws CancelledException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (store.isCancellationRequested(exportId)) throw new CancelledException();
    }

    private ExportTaskResponse requireTask(String exportId) {
        ExportTaskResponse task = store.find(exportId);
        if (task == null) throw ApiException.notFound("导出任务不存在");
        return task;
    }

    private void publish(ExportTaskResponse task) {
        if (task != null) events.publish("exportProgress", task);
    }

    private static ExportFailure describe(Exception exception, String format) {
        if (exception instanceof OutputExistsException exists) {
            return new ExportFailure(exists.code(), exists.getMessage());
        }
        if (exception instanceof ExportException export) {
            return new ExportFailure(export.code(), export.getMessage());
        }
        String message = exception.getMessage();
        if (message != null) {
            int separator = message.indexOf(':');
            if (separator > 0 && separator < 40) {
                return new ExportFailure(message.substring(0, separator),
                    message.substring(separator + 1).trim());
            }
        }
        return new ExportFailure(code(format, "EXPORT_FAILED"),
            message == null || message.isBlank() ? "导出失败" : message);
    }

    private static boolean isFormat(String format) {
        return "pdf".equals(format) || "cbz".equals(format) || "zip".equals(format);
    }

    private static String code(String format, String suffix) {
        return format.toUpperCase(Locale.ROOT) + "_" + suffix;
    }

    private static String exportValidationCode(String validationCode) {
        return validationCode.startsWith("IMAGE_MANIFEST") || "IMAGE_EXTRA".equals(validationCode)
            ? "DOWNLOAD_MANIFEST_INVALID" : "DOWNLOAD_FILE_INVALID";
    }

    private static ExportException retryInputChanged(String format) {
        return new ExportException(code(format, "RETRY_INPUT_CHANGED"),
            "下载内容已变化，请新建导出任务");
    }

    private static String requireText(String value, String name) {
        return requiredTrimmedText(value, name);
    }

    private synchronized void requireOpen() {
        if (closed) throw ApiException.unavailable("导出服务已关闭");
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }

    private String authorText(String author, String authorsJson) {
        try {
            List<String> authors = JsonUtils.parseJsonStringList(
                authorsJson == null ? "[]" : authorsJson);
            if (authors != null && !authors.isEmpty()) return String.join("、", authors);
        } catch (Exception ignored) {
            // 历史记录中的作者 JSON 损坏时降级到兼容字段。
        }
        return value(author);
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 后续重试或启动恢复仍会再次尝试清理同一个持久化临时路径。
        }
    }

    private static void cleanupTemporaryFiles(Plan plan) {
        for (VolumePlan volume : plan.volumes()) deleteQuietly(volume.temporaryFile());
    }

    private static long elapsed(long startedNanos) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }

    private static long elapsedSince(long createdAtMillis) {
        return Math.max(0, System.currentTimeMillis() - createdAtMillis);
    }

    static boolean shouldLogProgress(long nowNanos, int page, long lastLogNanos,
                                     int lastPage, int totalPages) {
        return page == 1 || page == totalPages || lastLogNanos == 0
            || page - lastPage >= 25 || nowNanos - lastLogNanos >= LOG_HEARTBEAT_NANOS;
    }

    private void logEvent(String event, Plan plan, String phase, String status, long elapsedMs,
                          int page, int totalPages, int volume, String code, String message,
                          boolean retry, Throwable failure) {
        logEvent(event, plan.exportId(), plan.batchId(), plan.task().format(), phase, status,
            elapsedMs, page, totalPages, volume, 0, code, message, retry, failure);
    }

    private void logEvent(String event, Plan plan, String phase, String status, long elapsedMs,
                          int page, int totalPages, int volume, int totalVolumes, String code,
                          String message, boolean retry, Throwable failure) {
        logEvent(event, plan.exportId(), plan.batchId(), plan.task().format(), phase, status,
            elapsedMs, page, totalPages, volume, totalVolumes, code, message, retry, failure);
    }

    private void logEvent(String event, String exportId, String batchId, String format,
                          String phase, String status, long elapsedMs, int page, int totalPages,
                          int volume, String code, String message, boolean retry, Throwable failure) {
        logEvent(event, exportId, batchId, format, phase, status, elapsedMs, page, totalPages,
            volume, 0, code, message, retry, failure);
    }

    private void logEvent(String event, String exportId, String batchId, String format,
                          String phase, String status, long elapsedMs, int page, int totalPages,
                          int volume, int totalVolumes, String code, String message,
                          boolean retry, Throwable failure) {
        StringBuilder line = new StringBuilder("export event=").append(clean(event))
            .append(" exportId=").append(clean(exportId)).append(" batchId=").append(clean(batchId))
            .append(" format=").append(clean(format)).append(" phase=").append(clean(phase))
            .append(" status=").append(clean(status)).append(" elapsedMs=").append(elapsedMs)
            .append(" page=").append(page).append(" totalPages=").append(totalPages)
            .append(" volume=").append(volume);
        if (totalVolumes > 0) line.append(" totalVolumes=").append(totalVolumes);
        append(line, "retry", retry ? "true" : null);
        append(line, "errorCode", code);
        boolean outputExists = code != null && code.endsWith("_OUTPUT_EXISTS");
        if (!outputExists) append(line, "message", message);
        if (failure != null) append(line, "errorClass", failure.getClass().getName());
        if (failure == null || outputExists) {
            if ("failed".equals(status)) LOGGER.error(line.toString());
            else LOGGER.info(line.toString());
        } else {
            LOGGER.error(line.toString(), failure);
        }
    }

    private static void append(StringBuilder line, String key, String value) {
        if (value != null && !value.isBlank()) line.append(' ').append(key).append('=').append(clean(value));
    }

    private void cleanupQueuedCancellation(String exportId) {
        for (ExportStore.Volume volume : store.volumes(exportId)) {
            deleteQuietly(Path.of(volume.tempPath()));
            store.markVolumeStatus(exportId, volume.volumeIndex(), "cancelled");
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        for (String exportId : store.activeExportIds()) {
            ExportTaskResponse task = store.requestCancel(exportId);
            if (task != null && "cancelled".equals(task.status())) {
                cleanupQueuedCancellation(exportId);
            }
            publish(task);
        }
    }

    private record RequestedChapter(String albumId, String chapterId, String title, Integer sortOrder) {
    }

    private record NormalizedTask(
        String format,
        String mode,
        String albumId,
        String albumTitle,
        String coverUrl,
        String authors,
        Boolean singleEpisode,
        String displayTitle,
        List<RequestedChapter> chapters,
        String folderRef,
        String targetName,
        String displayPath,
        boolean useOriginal,
        double compressionRatio,
        int splitPages,
        boolean deleteSourceAfterExport,
        boolean retainDownloadEntry
    ) {
    }

    private record Plan(
        String exportId,
        String batchId,
        NormalizedTask task,
        List<ExportStore.Chapter> chapters,
        List<Path> images,
        List<VolumePlan> volumes
    ) {
    }

    private record VolumePlan(ExportStore.Volume record, Path outputFile, Path temporaryFile, boolean overwrite) {
    }

    private record ExportFailure(String code, String message) {
    }

    private record VolumeReport(long fileSize, int pageCount) {
    }

    private static class ExportException extends Exception {
        private final String code;

        ExportException(String code, String message) {
            super(message);
            this.code = code;
        }

        ExportException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    private static final class OutputExistsException extends ExportException {
        final List<ExportTaskResponse.OverwriteConflict> conflicts;

        OutputExistsException(String code, String message, List<ExportTaskResponse.OverwriteConflict> conflicts) {
            super(code, message);
            this.conflicts = conflicts;
        }
    }

    private static final class CancelledException extends Exception {
    }
}
