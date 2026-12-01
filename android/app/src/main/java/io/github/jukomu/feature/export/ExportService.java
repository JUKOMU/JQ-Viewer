package io.github.jukomu.feature.export;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.documentfile.provider.DocumentFile;
import io.github.jukomu.feature.download.data.DownloadStore;
import io.github.jukomu.feature.download.storage.FileStore;
import io.github.jukomu.feature.download.validation.ChapterManifestValidator;
import io.github.jukomu.feature.export.archive.ArchiveExportPlanner;
import io.github.jukomu.feature.export.archive.ArchiveVolumeWriter;
import io.github.jukomu.feature.export.notification.ExportNotificationHelper;
import io.github.jukomu.feature.localfile.LocalFileOperationException;
import io.github.jukomu.feature.localfile.data.LocalFileRef;
import io.github.jukomu.feature.localfile.data.LocalFileRefResolver;
import io.github.jukomu.feature.localfile.data.LocalFileStore;
import io.github.jukomu.feature.localfile.management.PdfFileValidator;
import io.github.jukomu.platform.notification.NotificationIds;
import io.github.jukomu.runtime.ServiceExecutors;
import io.github.jukomu.util.LogFields;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 本地文件导出服务（单例）。
 * <p>
 * 使用 PdfBox-Android 分块生成 PDF。
 * 后台线程串行执行，通过系统通知报告进度。
 * 前台服务通知承载进行中状态，每任务 notificationId 只用于终态。
 */
public class ExportService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ExportService.class);
    private static final long FREE_SPACE_MARGIN_BYTES = 16L * 1024L * 1024L;
    private static final long ORIGINAL_OUTPUT_ESTIMATE_NUMERATOR = 110L;
    private static final long OUTPUT_ESTIMATE_DENOMINATOR = 100L;
    private static final int PDF_HEARTBEAT_PAGE_INTERVAL = 25;
    private static final long SAF_COPY_CHECK_BYTES = 64L * 1024L;

    private static ExportService instance;
    private final Context context;

    private final ExecutorService executor;

    private final AtomicInteger batchCounter = new AtomicInteger(0);
    private final AtomicInteger notificationCounter = new AtomicInteger(0);
    private final AtomicInteger foregroundSessionCounter = new AtomicInteger(0);
    private final Map<String, Long> taskStartedAtNanos = new ConcurrentHashMap<>();
    private final Map<String, Long> lastHeartbeatAtNanos = new ConcurrentHashMap<>();
    private final Map<String, Integer> lastHeartbeatPage = new ConcurrentHashMap<>();
    private boolean startupReconciled;
    private int foregroundRevision;
    private final Object activeJobsLock = new Object();
    private final Set<String> activeTaskKeys = new HashSet<>();
    private final Set<String> activeChapterKeys = new HashSet<>();
    private final PdfBoxExportWriter writer;
    private final ArchiveVolumeWriter archiveWriter;
    private final LocalFileStore localFileStore;
    private final ForegroundPublisher foregroundPublisher;
    private final WakeLockFactory wakeLockFactory;
    private volatile ExportEventSink eventSink = snapshot -> {
    };
    private volatile java.util.function.Function<String, JSONObject> metadataResolver;

    private final ExportNotificationHelper notif;

    private ExportService(Context context) {
        this(context, createExecutor(), ExportForegroundService::update, null);
    }

    ExportService(Context context, ExecutorService executor,
                  ForegroundPublisher foregroundPublisher, WakeLockFactory wakeLockFactory) {
        this.context = context.getApplicationContext();
        this.executor = executor;
        this.foregroundPublisher = foregroundPublisher;
        this.wakeLockFactory = wakeLockFactory == null ? this::createAndroidWakeLock : wakeLockFactory;
        this.notif = new ExportNotificationHelper(this.context);
        this.writer = new PdfBoxExportWriter(this.context);
        this.archiveWriter = new ArchiveVolumeWriter();
        this.localFileStore = LocalFileStore.getInstance(this.context);
        this.metadataResolver = DownloadStore.getInstance(this.context)::completeMetadata;
    }

    static ExecutorService createExecutor() {
        return ServiceExecutors.fixed("file-export", 1);
    }

    public void setMetadataResolver(java.util.function.Function<String, JSONObject> resolver) {
        this.metadataResolver = Objects.requireNonNull(resolver, "resolver");
    }

    public static synchronized ExportService getInstance(Context context) {
        if (instance == null) {
            instance = new ExportService(context.getApplicationContext());
        }
        return instance;
    }

    /**
     * Binds the current bridge event consumer; a null consumer disables publication.
     */
    public synchronized void attachEventSink(ExportEventSink sink) {
        eventSink = sink == null ? snapshot -> {
        } : sink;
    }

    /**
     * Detaches only the consumer that currently owns the binding.
     */
    public synchronized void detachEventSink(ExportEventSink expected) {
        if (eventSink == expected) {
            eventSink = snapshot -> {
            };
        }
    }

    private static JSONArray volumeSnapshots(ExportPreflight preflight) throws Exception {
        JSONArray volumes = new JSONArray();
        for (int index = 0; index < preflight.volumes.size(); index++) {
            ExportVolume volume = preflight.volumes.get(index);
            volumes.put(new JSONObject().put("volumeIndex", index + 1)
                .put("startPage", volume.start)
                .put("endPage", volume.end)
                .put("expectedPageCount", volume.end - volume.start)
                .put("targetName", volume.targetName)
                .put("displayPath", volume.displayPath)
                .put("tempPath", volume.file.getAbsolutePath())
                .put("workDir", volume.file.getParentFile().getAbsolutePath()));
        }
        return volumes;
    }

    private static JSONObject overwriteConflictResult(ExportJob job, PdfOutputExistsException error)
        throws Exception {
        return new JSONObject().put("accepted", false)
            .put("errorCode", errorCode(error, job))
            .put("errorMessage", error.getMessage())
            .put("displayPath", nullToEmpty(job.displayPath))
            .put("conflicts", error.conflicts);
    }

    /**
     * 恢复成品已登记的原图清理，其余未完成任务标为中断并清理临时文件。
     */
    public synchronized void reconcileOnStartup() {
        if (startupReconciled) return;
        Set<String> newlyInterrupted = new HashSet<>();
        JSONArray before = localFileStore.getAllExportTasks();
        for (int index = 0; index < before.length(); index++) {
            JSONObject task = before.optJSONObject(index);
            if (task != null && task.optBoolean("deleteSourceAfterExport")
                && !task.optBoolean("cancelRequested")
                && ("running".equals(task.optString("status")) || "interrupted".equals(task.optString("status")))) {
                String exportId = task.optString("exportId");
                JSONArray volumes = localFileStore.getExportVolumes(exportId);
                boolean allCompleted = volumes.length() > 0
                    && volumes.length() == task.optInt("totalVolumes");
                for (int volumeIndex = 0; volumeIndex < volumes.length(); volumeIndex++) {
                    allCompleted &= "completed".equals(volumes.optJSONObject(volumeIndex).optString("status"));
                }
                if (allCompleted) {
                    try {
                        ExportJob job = jobFromSnapshot(task, localFileStore.getExportChapters(exportId));
                        for (int volumeIndex = 0; volumeIndex < volumes.length(); volumeIndex++) {
                            JSONObject volume = volumes.getJSONObject(volumeIndex);
                            JSONObject file = localFileStore.getFileByRef(volume.getString("outputFileRef"));
                            if (file == null || !"available".equals(
                                io.github.jukomu.feature.localfile.management.LocalFileManagementService
                                    .getInstance(context).verifyFile(file.getLong("id")).optString("availability"))) {
                                throw new IOException("已登记的导出分卷不可用");
                            }
                        }
                        String cleanupError = cleanupSourceDownloadsIfSafe(job, true);
                        updateProgress(exportId, "completed", "completed",
                            task.optInt("totalPages"), task.optInt("totalPages"),
                            volumes.length(), volumes.length(),
                            cleanupError == null ? null : "SOURCE_CLEANUP_FAILED", cleanupError);
                        continue;
                    } catch (Exception error) {
                        LOGGER.warn("无法恢复导出清理，保留剩余原图: exportId={}", exportId, error);
                    }
                }
            }
            if (task != null && ("queued".equals(task.optString("status"))
                || "running".equals(task.optString("status"))
                || "cancelling".equals(task.optString("status")))) {
                newlyInterrupted.add(task.optString("exportId"));
            }
        }
        localFileStore.markActiveTasksInterrupted();
        JSONArray tasks = localFileStore.getAllExportTasks();
        for (int index = 0; index < tasks.length(); index++) {
            JSONObject task = tasks.optJSONObject(index);
            if (task != null && "interrupted".equals(task.optString("status"))) {
                cleanupKnownArtifactsQuietly(task.optString("exportId"));
                if (newlyInterrupted.contains(task.optString("exportId"))) {
                    notif.showError(NotificationIds.exportTask(notificationCounter.getAndIncrement()),
                        task.optString("exportId"), task.optString("chapterTitle"),
                        "interrupted", task.optString("errorMessage"));
                }
            }
            cleanupStagingDirectoryQuietly(task);
        }
        startupReconciled = true;
    }

    public JSONObject getManagementState() {
        return localFileStore.getManagementState();
    }

    public JSONObject getExportTasksPage(String format, String status, String cursor, int limit) {
        if (format != null && !format.isEmpty() && !isFormat(format)) {
            throw new IllegalArgumentException("format必须是pdf、cbz或zip");
        }
        return localFileStore.getExportTasksPage(format, status, cursor, limit);
    }

    public JSONObject getExportTask(String exportId) {
        return localFileStore.getExportTask(exportId);
    }

    public JSONObject cancelExport(String exportId) {
        return localFileStore.requestExportCancel(exportId);
    }

    public synchronized JSONObject retryExport(String exportId, Set<String> overwriteTargets) throws Exception {
        JSONObject task = localFileStore.getExportTask(exportId);
        if (task == null) {
            throw LocalFileOperationException.notFound("导出任务不存在");
        }
        JSONArray persistedChapters = localFileStore.getExportChapters(exportId);
        JSONArray persistedVolumes = localFileStore.getExportVolumes(exportId);
        ExportJob job = jobFromSnapshot(task, persistedChapters);
        job.overwriteTargets = overwriteTargets;
        ExportPreflight preflight;
        try {
            preflight = preflight(job, persistedChapters, persistedVolumes);
        } catch (PdfOutputExistsException error) {
            return overwriteConflictResult(job, error).put("exportId", exportId);
        }
        job.exportId = exportId;
        if (!acquireJobLocks(job)) {
            throw LocalFileOperationException.conflict("相同章节已有任务正在运行");
        }
        if (!localFileStore.prepareExportRetry(exportId, job.allowOverwrite, volumeSnapshots(preflight))) {
            releaseJobLocksAndUpdate(job);
            throw LocalFileOperationException.conflict("当前任务状态不能重试");
        }
        int batchId = batchCounter.incrementAndGet();
        taskStartedAtNanos.put(exportId, SystemClock.elapsedRealtimeNanos());
        QueuedExportJob queued = new QueuedExportJob(job, preflight,
            NotificationIds.exportTask(notificationCounter.getAndIncrement()));
        logExportEvent(job, String.valueOf(batchId), "retry", "submit", "queued",
            0, preflight.totalPages, 0, preflight.volumes.size(), null, null, null);
        updateProgress(exportId, "queued", "queued", 0, preflight.totalPages, 0,
            preflight.volumes.size(), null, null);
        updateForegroundQueued(Collections.singletonList(queued));
        executor.submit(() -> executeBatch(batchId,
            Collections.singletonList(queued)));
        return localFileStore.getExportTask(exportId);
    }

    public synchronized boolean deleteExportTask(String exportId) throws IOException {
        JSONObject task = localFileStore.getExportTask(exportId);
        if (task == null) return false;
        if (!LocalFileStore.isTerminalExportStatus(task.optString("status"))) {
            throw new IllegalStateException("活动导出任务不能删除");
        }
        if (task.optBoolean("retainDownloadEntry") && "completed".equals(task.optString("status"))) {
            JSONArray chapters = localFileStore.getExportChapters(exportId);
            for (int index = 0; index < chapters.length(); index++) {
                JSONObject chapter = chapters.optJSONObject(index);
                String albumId = chapter.optString("albumId");
                String chapterId = chapter.optString("chapterId");
                if (DownloadStore.getInstance(context).getTask(albumId + "_" + chapterId) != null
                    && localFileStore.isSourceDeletedAfterExport(albumId, chapterId)) {
                    throw LocalFileOperationException.conflict(
                        "导出任务仍关联下载列表，请先移除对应下载记录");
                }
            }
        }
        cleanupKnownArtifacts(exportId, true);
        cleanupStagingDirectoryQuietly(task);
        if (!localFileStore.deleteExportTask(exportId)) {
            throw new IllegalStateException("活动导出任务不能删除");
        }
        return true;
    }

    private void reserveExport(ExportJob job, ExportPreflight preflight, String batchId,
                               String status, String errorCode, String errorMessage) throws Exception {
        JSONObject task = new JSONObject();
        task.put("exportId", job.exportId);
        task.put("batchId", batchId);
        task.put("format", job.format);
        task.put("mode", job.mode);
        task.put("albumId", job.albumId);
        task.put("albumTitle", nullToEmpty(job.albumTitle));
        task.put("coverUrl", nullToEmpty(job.coverUrl));
        task.put("authors", nullToEmpty(job.authors));
        if (job.singleEpisode >= 0) task.put("isSingleEpisode", job.singleEpisode == 1);
        if (!"merged".equals(job.mode)) task.put("chapterId", job.chapterId);
        task.put("displayTitle", job.chapterTitle);
        task.put("targetFolderRef", job.targetFolderRef);
        task.put("targetName", job.targetName);
        task.put("displayPath", job.displayPath);
        task.put("allowOverwrite", job.allowOverwrite);
        task.put("useOriginal", job.useOriginal);
        task.put("compressionRatio", job.compressionRatio);
        task.put("splitPages", job.splitPages);
        task.put("deleteSourceAfterExport", job.deleteSourceAfterExport);
        task.put("retainDownloadEntry", job.retainDownloadEntry);
        task.put("status", status);
        task.put("phase", status);
        task.put("totalPages", preflight == null ? 0 : preflight.totalPages);
        task.put("createdAt", System.currentTimeMillis());
        if (errorCode != null) task.put("errorCode", errorCode);
        if (errorMessage != null) task.put("errorMessage", errorMessage);

        JSONArray chapters = new JSONArray();
        List<ExportChapter> requested = requestedChapters(job);
        for (int index = 0; index < requested.size(); index++) {
            ExportChapter chapter = requested.get(index);
            JSONObject value = new JSONObject();
            value.put("sequence", index);
            value.put("albumId", chapter.albumId);
            value.put("chapterId", chapter.chapterId);
            value.put("chapterTitle", nullToEmpty(chapter.chapterTitle));
            value.put("sortOrder", chapter.sortOrder);
            int pages = preflight == null ? 0 : preflight.chapters.get(index).images.size();
            value.put("expectedPageCount", pages);
            chapters.put(value);
        }

        JSONArray volumes = preflight == null ? new JSONArray() : volumeSnapshots(preflight);
        localFileStore.reserveExport(task, chapters, volumes);
        if ("failed".equals(status)) {
            updateProgress(job.exportId, "failed", "failed", 0, 0, 0, 0,
                errorCode, errorMessage);
        } else {
            updateProgress(job.exportId, "queued", "queued", 0,
                preflight == null ? 0 : preflight.totalPages,
                0, preflight == null ? 0 : preflight.volumes.size(), null, null);
        }
    }

    private static ExportJob jobFromSnapshot(JSONObject task, JSONArray chapters) {
        ExportJob job = new ExportJob();
        job.exportId = task.optString("exportId");
        job.format = task.optString("format", "pdf");
        job.mode = task.optString("mode");
        job.albumId = task.optString("albumId");
        job.albumTitle = task.optString("albumTitle");
        job.coverUrl = task.optString("coverUrl");
        job.authors = task.optString("authors");
        job.singleEpisode = task.has("isSingleEpisode")
            ? (task.optBoolean("isSingleEpisode") ? 1 : 0) : -1;
        job.chapterId = task.optString("chapterId");
        job.chapterTitle = task.optString("displayTitle");
        job.targetFolderRef = task.optString("targetFolderRef");
        job.targetName = task.optString("targetName");
        job.displayPath = task.optString("displayPath");
        job.useOriginal = task.optBoolean("useOriginal", true);
        job.compressionRatio = (float) task.optDouble("compressionRatio", 1D);
        job.splitPages = task.optInt("splitPages");
        job.deleteSourceAfterExport = task.optBoolean("deleteSourceAfterExport");
        job.retainDownloadEntry = task.optBoolean("retainDownloadEntry");
        job.chapters = new ArrayList<>();
        for (int index = 0; index < chapters.length(); index++) {
            JSONObject value = chapters.optJSONObject(index);
            if (value == null) continue;
            ExportChapter chapter = new ExportChapter();
            chapter.albumId = value.optString("albumId");
            chapter.chapterId = value.optString("chapterId");
            chapter.chapterTitle = value.optString("chapterTitle");
            chapter.sortOrder = value.optInt("sortOrder");
            job.chapters.add(chapter);
        }
        return job;
    }

    private void cleanupKnownArtifacts(String exportId, boolean strict) throws IOException {
        JSONArray volumes = localFileStore.getExportVolumes(exportId);
        IOException failure = null;
        for (int index = 0; index < volumes.length(); index++) {
            try {
                ExportArtifactCleaner.cleanupKnownVolume(volumes.getJSONObject(index));
            } catch (Exception error) {
                if (failure == null) failure = new IOException("导出临时产物清理失败", error);
                else failure.addSuppressed(error);
            }
        }
        if (strict && failure != null) throw failure;
        if (!strict && failure != null) LOGGER.warn("导出临时产物清理失败: " + exportId, failure);
    }

    private void cleanupKnownArtifactsQuietly(String exportId) {
        try {
            cleanupKnownArtifacts(exportId, false);
        } catch (IOException ignored) {
            // Non-strict cleanup already logs each failure.
        }
    }

    private void cleanupStagingDirectoryQuietly(ExportJob job) {
        if (job == null || !usesSafTargetFolder(job.targetFolderRef)) return;
        cleanupStagingDirectoryQuietly(job.exportId);
    }

    private void cleanupStagingDirectoryQuietly(JSONObject task) {
        if (task == null || !usesSafTargetFolder(task.optString("targetFolderRef"))) return;
        cleanupStagingDirectoryQuietly(task.optString("exportId"));
    }

    private void cleanupStagingDirectoryQuietly(String exportId) {
        if (exportId == null || exportId.isEmpty()) return;
        try {
            long bytes = ExportArtifactCleaner.cleanupStagingDirectory(
                new File(context.getCacheDir(), "file-export"), exportId);
            if (bytes > 0L) {
                LOGGER.info("已清理导出 SAF staging: exportId=" + exportId
                    + ", bytes=" + bytes);
            }
        } catch (Exception error) {
            LOGGER.warn("清理导出 SAF staging 失败: " + exportId, error);
        }
    }

    private static boolean usesSafTargetFolder(String targetFolderRef) {
        try {
            LocalFileRef.Parsed parsed = LocalFileRef.parse(targetFolderRef);
            return parsed.kind == LocalFileRef.Kind.FOLDER
                && parsed.provider == LocalFileRef.Provider.SAF;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private JSONObject updateProgress(String exportId, String status, String phase,
                                      int currentPage, int totalPages, int currentVolume, int totalVolumes,
                                      String errorCode, String errorMessage) {
        JSONObject snapshot = localFileStore.updateExportProgress(exportId, status, phase,
            currentPage, totalPages, currentVolume, totalVolumes, errorCode, errorMessage);
        if (snapshot != null) {
            try {
                eventSink.onExportProgress(snapshot);
            } catch (RuntimeException error) {
                LOGGER.warn("发布导出进度失败", error);
            }
        }
        return snapshot;
    }

    private void updateTerminalProgress(ExportJob job, ExportPreflight preflight, String status,
                                        int completedVolumes, String errorCode, String errorMessage) {
        JSONObject current = localFileStore.getExportTask(job.exportId);
        int currentPage = current == null ? 0 : current.optInt("currentPage");
        int totalPages = current == null
            ? preflight.totalPages
            : current.optInt("totalPages", preflight.totalPages);
        updateProgress(job.exportId, status, status, currentPage, totalPages, completedVolumes,
            preflight.volumes.size(), errorCode, errorMessage);
    }

    private static List<ExportChapter> requestedChapters(ExportJob job) {
        if ("merged".equals(job.mode)) return job.chapters;
        ExportChapter chapter = new ExportChapter();
        chapter.albumId = job.albumId;
        chapter.chapterId = job.chapterId;
        chapter.chapterTitle = job.chapterTitle;
        return Collections.singletonList(chapter);
    }

    private static String errorCode(Throwable error, ExportJob job) {
        String message = findErrorMessage(error);
        int separator = message.indexOf(':');
        return separator > 0 ? message.substring(0, separator)
            : formatCode(job == null ? "pdf" : job.format, "EXPORT_FAILED");
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    // ---- 导出任务数据结构 ----

    public static class ExportJob {
        public String exportId;
        public String format = "pdf";
        public String mode;
        public String albumId;
        public String albumTitle;
        public String coverUrl;
        public String authors;
        public int singleEpisode = -1;
        public String chapterId;
        public String chapterTitle;
        public List<ExportChapter> chapters;
        public String targetFolderRef;
        public String targetName;
        public String displayPath;
        public boolean useOriginal;
        public float compressionRatio; // 0.1~1.0
        public int splitPages;         // 0=不分卷, >0=每卷页数
        public Set<String> overwriteTargets = Collections.emptySet();
        private boolean allowOverwrite;
        public boolean deleteSourceAfterExport;
        public boolean retainDownloadEntry;
    }

    public static class ExportChapter {
        public String albumId;
        public String chapterId;
        public String chapterTitle;
        public int sortOrder;
    }

    // ---- 提交任务 ----

    /**
     * 提交批量导出任务。提交前的目标冲突返回轻量结果，其他任务照常进入队列。
     */
    public JSONObject submitExport(List<ExportJob> jobs) throws Exception {
        final int batchId = batchCounter.incrementAndGet();
        List<QueuedExportJob> accepted = new ArrayList<>();
        JSONArray results = new JSONArray();
        AtomicBoolean workerStarted = new AtomicBoolean(false);

        try {
            for (ExportJob job : jobs) {
                ExportJobValidator.validate(job);
                if (!acquireJobLocks(job)) {
                    logExportEvent(job, String.valueOf(batchId), "failed", "submit", "failed",
                        0, 0, "TASK_CONFLICT", null, null);
                    results.put(new JSONObject()
                        .put("accepted", false)
                        .put("errorCode", "TASK_CONFLICT")
                        .put("errorMessage", "相同章节已有导出任务正在排队或运行"));
                    continue;
                }
                job.exportId = UUID.randomUUID().toString();
                taskStartedAtNanos.put(job.exportId, SystemClock.elapsedRealtimeNanos());
                logExportEvent(job, String.valueOf(batchId), "started", "submit", "queued",
                    0, 0, null, null, null);
                publishExportForeground(0, job, "排队中", 0, 0, 0, 0);
                try {
                    ExportPreflight preflight = preflight(job, null, null);
                    logExportEvent(job, String.valueOf(batchId), "phase", "preflight", "queued",
                        0, preflight.totalPages, 0, preflight.volumes.size(), null, null, null);
                    reserveExport(job, preflight, String.valueOf(batchId), "queued", null, null);
                    int notificationId = NotificationIds.exportTask(
                        notificationCounter.getAndIncrement());
                    accepted.add(new QueuedExportJob(job, preflight, notificationId));
                    JSONObject task = localFileStore.getExportTask(job.exportId);
                    task.put("accepted", true);
                    results.put(task);
                } catch (Exception error) {
                    logExportEvent(job, String.valueOf(batchId), "failed", "preflight", "failed",
                        0, 0, errorCode(error, job), null, error);
                    taskStartedAtNanos.remove(job.exportId);
                    if (error instanceof PdfOutputExistsException conflict) {
                        cleanupStagingDirectoryQuietly(job);
                        releaseJobLocksAndUpdate(job);
                        results.put(overwriteConflictResult(job, conflict));
                        continue;
                    }
                    ExportFailure failure = describeExportFailure(error, job);
                    if (error.getMessage() != null && error.getMessage().startsWith("DOWNLOAD_METADATA_INCOMPLETE")) {
                        cleanupStagingDirectoryQuietly(job);
                        releaseJobLocksAndUpdate(job);
                        results.put(new JSONObject().put("accepted", false)
                            .put("errorCode", "DOWNLOAD_METADATA_INCOMPLETE")
                            .put("errorMessage", "无法补全下载元数据")
                            .put("displayPath", nullToEmpty(job.displayPath)));
                        continue;
                    }
                    reserveExport(job, null, String.valueOf(batchId), "failed",
                        errorCode(error, job), failure.userMessage);
                    notif.showError(NotificationIds.exportTask(notificationCounter.getAndIncrement()),
                        job.exportId, job.chapterTitle, "failed", failure.userMessage);
                    cleanupStagingDirectoryQuietly(job);
                    releaseJobLocksAndUpdate(job);
                    JSONObject task = localFileStore.getExportTask(job.exportId);
                    task.put("accepted", false);
                    results.put(task);
                }
            }

            if (!accepted.isEmpty()) {
                updateForegroundQueued(accepted);
                executor.submit(() -> {
                    workerStarted.set(true);
                    executeBatch(batchId, accepted);
                });
            }
        } catch (RuntimeException | Error failure) {
            if (!workerStarted.get()) {
                rollbackAcceptedJobs(accepted, failure);
            }
            throw failure;
        }
        try {
            return new JSONObject().put("tasks", results);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    // ---- 批量执行 ----

    private void logExportEvent(ExportJob job, String batchId, String event, String phase,
                                String status, int page, int totalPages, String errorCode,
                                String extra, Throwable error) {
        logExportEvent(job, batchId, event, phase, status, page, totalPages, 0, 0,
            errorCode, extra, error);
    }

    private void logExportEvent(ExportJob job, String batchId, String event, String phase,
                                String status, int page, int totalPages, int currentVolume,
                                int totalVolumes, String errorCode, String extra,
                                Throwable error) {
        long now = SystemClock.elapsedRealtimeNanos();
        Long started = job.exportId == null ? null : taskStartedAtNanos.get(job.exportId);
        long elapsedMs = started == null ? 0 : (now - started) / 1_000_000L;
        StringBuilder message = new StringBuilder("export event=").append(event);
        appendLogField(message, "taskId", job.exportId);
        appendLogField(message, "batchId", batchId);
        appendLogField(message, "albumId", job.albumId);
        appendLogField(message, "chapterId", job.chapterId);
        appendLogField(message, "format", job.format);
        appendLogField(message, "phase", phase);
        appendLogField(message, "status", status);
        message.append(" elapsedMs=").append(elapsedMs)
            .append(" page=").append(Math.max(0, page))
            .append(" totalPages=").append(Math.max(0, totalPages));
        if (currentVolume > 0) appendLogField(message, "volume", String.valueOf(currentVolume));
        if (totalVolumes > 0) appendLogField(message, "totalVolumes", String.valueOf(totalVolumes));
        appendLogField(message, "errorCode", errorCode);
        appendLogField(message, "detail", extra);
        if (error != null) appendLogField(message, "errorClass", error.getClass().getName());
        try {
            if ("failed".equals(event) || "crashed".equals(event)) {
                if (error == null || (errorCode != null && errorCode.endsWith("_OUTPUT_EXISTS"))) {
                    LOGGER.error(message.toString());
                } else {
                    LOGGER.error(message.toString(), error);
                }
            } else LOGGER.info(message.toString());
        } catch (RuntimeException ignored) {
            // Diagnostics must never change export state.
        }
    }

    private static void appendLogField(StringBuilder out, String key, String value) {
        if (value == null || value.isEmpty()) return;
        out.append(' ').append(key).append('=').append(LogFields.clean(value));
    }

    private int currentExportVolume(String exportId) {
        return localFileStore.getExportTask(exportId).optInt("currentVolume");
    }

    private void executeBatch(int batchId, List<QueuedExportJob> queuedJobs) {
        int success = 0;
        int fail = 0;
        WakeLockHandle wakeLock = null;
        int releasedJobs = 0;

        try {
            wakeLock = acquireExportWakeLock(batchId, queuedJobs.size());
            for (QueuedExportJob queuedJob : queuedJobs) {
                ExportJob job = queuedJob.job;
                int notificationId = queuedJob.notificationId;
                int sessionId = foregroundSessionCounter.incrementAndGet();

                try {
                    publishExportForeground(sessionId, job, "准备导出", 0, 0, 0, 0);
                    ExportPreflight preflight = queuedJob.preflight;
                    if (!localFileStore.claimQueuedExport(job.exportId)) {
                        continue;
                    }
                    logExportEvent(job, String.valueOf(batchId), "phase", "writing", "running",
                        0, preflight.totalPages, 1, preflight.volumes.size(), null, null, null);
                    publishExportForeground(sessionId, job, "准备写入", 0, preflight.totalPages, 1,
                        preflight.volumes.size());
                    exportJob(job, preflight, notificationId, sessionId, String.valueOf(batchId));
                    cleanupKnownArtifactsQuietly(job.exportId);
                    String cleanupError = cleanupSourceDownloadsIfSafe(job, false);
                    updateProgress(job.exportId, "completed", "completed", preflight.totalPages,
                        preflight.totalPages, preflight.volumes.size(), preflight.volumes.size(),
                        cleanupError == null ? null : "SOURCE_CLEANUP_FAILED", cleanupError);
                    success++;
                    logExportEvent(job, String.valueOf(batchId), "completed", "completed", "completed",
                        preflight.totalPages, preflight.totalPages, preflight.volumes.size(),
                        preflight.volumes.size(), null, null, null);
                } catch (ExportCancelledException | ExportCancelledRuntimeException error) {
                    int completed = localFileStore.countCompletedVolumes(job.exportId);
                    String status = completed > 0 ? "partial" : "cancelled";
                    int currentVolume = currentExportVolume(job.exportId);
                    logExportEvent(job, String.valueOf(batchId), "cancelled", "writing", status,
                        0, queuedJob.preflight.totalPages, currentVolume,
                        queuedJob.preflight.volumes.size(), "CANCELLED", null, null);
                    cleanupKnownArtifactsQuietly(job.exportId);
                    updateTerminalProgress(job, queuedJob.preflight, status, completed,
                        "CANCELLED", "导出已取消");
                    if ("partial".equals(status)) {
                        notif.showError(notificationId, job.exportId, job.chapterTitle,
                            status, "导出已取消，部分分卷已完成");
                    }
                } catch (Exception e) {
                    fail++;
                    ExportFailure failure = describeExportFailure(e, job);
                    int completed = localFileStore.countCompletedVolumes(job.exportId);
                    String status = completed > 0 ? "partial" : "failed";
                    int currentVolume = currentExportVolume(job.exportId);
                    logExportEvent(job, String.valueOf(batchId), "failed", "writing", status,
                        0, queuedJob.preflight.totalPages, currentVolume,
                        queuedJob.preflight.volumes.size(), errorCode(e, job), null, e);
                    LOGGER.error(failure.debugMessage, e);
                    cleanupKnownArtifactsQuietly(job.exportId);
                    updateTerminalProgress(job, queuedJob.preflight, status, completed,
                        errorCode(e, job), failure.userMessage);
                    notif.showError(notificationId, job.exportId, job.chapterTitle,
                        status, failure.userMessage);
                } catch (Throwable t) {
                    fail++;
                    int currentVolume = currentExportVolume(job.exportId);
                    logExportEvent(job, String.valueOf(batchId), "crashed", "writing", "failed",
                        0, queuedJob.preflight.totalPages, currentVolume,
                        queuedJob.preflight.volumes.size(), "INTERNAL_ERROR", null, t);
                    LOGGER.error(job.format.toUpperCase(Locale.ROOT)
                        + " export crashed: " + job.chapterTitle, t);
                    int completed = localFileStore.countCompletedVolumes(job.exportId);
                    cleanupKnownArtifactsQuietly(job.exportId);
                    updateTerminalProgress(job, queuedJob.preflight, "failed", completed,
                        "INTERNAL_ERROR",
                        "内部错误: " + t.getClass().getSimpleName());
                    notif.showError(notificationId, job.exportId, job.chapterTitle, "failed",
                        "内部错误: " + t.getClass().getSimpleName());
                } finally {
                    cleanupStagingDirectoryQuietly(job);
                    clearTaskTracking(job.exportId);
                    releaseJobLocksAndUpdate(job);
                    releasedJobs++;
                }
            }
        } finally {
            try {
                if (releasedJobs < queuedJobs.size()) {
                    releaseQueuedJobLocksAndUpdate(queuedJobs.subList(releasedJobs, queuedJobs.size()));
                }
            } finally {
                releasePdfWakeLock(wakeLock, batchId);
            }
        }

        LOGGER.info("Batch " + batchId + " done: " + success + " success, " + fail + " fail");
    }

    // ---- 文件导出 ----

    private void exportJob(ExportJob job, ExportPreflight preflight, int baseNotificationId,
                           int sessionId, String batchId)
        throws Exception {
        long exportStartedAt = SystemClock.elapsedRealtimeNanos();
        List<PdfBoxExportWriter.ExportImageDescriptor> images =
            flattenImageDescriptors(preflight.chapters, preflight.totalPages);
        int total = images.size();
        LOGGER.info("Exporting " + job.format.toUpperCase(Locale.ROOT) + ": " + job.chapterTitle
            + " (" + total + " pages, imageBytes=" + preflight.totalImageBytes
            + ", requiredBytes=" + preflight.requiredBytes
            + ", preflightMs=" + formatMillis(preflight.preflightDurationNanos) + ")");

        List<ExportVolume> volumes = preflight.volumes;
        long totalOutputBytes = 0L;
        String firstOutputFileRef = null;
        String firstOutputFileName = null;
        for (int volumeIndex = 0; volumeIndex < volumes.size(); volumeIndex++) {
            if (localFileStore.isCancelRequested(job.exportId)) throw new ExportCancelledException();
            ExportVolume volume = volumes.get(volumeIndex);
            final int volumeNumber = volumeIndex + 1;
            final int volumeCount = volumes.size();
            long volumeStartedAt = SystemClock.elapsedRealtimeNanos();
            LOGGER.info("Volume " + (volumeIndex + 1) + "/" + volumes.size()
                + ": " + volume.targetName);
            logExportEvent(job, batchId, "phase", "writing", "running", volume.start, total,
                volumeNumber, volumeCount, null, null, null);

            List<PdfBoxExportWriter.ExportImageDescriptor> volumeImages =
                images.subList(volume.start, volume.end);
            localFileStore.markVolumeWriting(job.exportId, volumeNumber);
            updateProgress(job.exportId, "running", "writing", volume.start, total,
                volumeNumber, volumeCount, null, null);
            File stagingDirectory = volume.file.getParentFile();
            if (volume.destination == null) Files.createDirectories(stagingDirectory.getParentFile().toPath());
            Files.createDirectory(stagingDirectory.toPath());
            ensureUsableSpace(
                volume.file.getParentFile(),
                estimateRequiredBytesForVolume(volumeImages, job.useOriginal)
            );
            PdfBoxExportWriter.ProgressListener progress = new PdfBoxExportWriter.ProgressListener() {
                @Override
                public void onPageWritten(int currentPage) {
                    int taskPage = volume.start + currentPage;
                    if (localFileStore.isCancelRequested(job.exportId)) {
                        throw new ExportCancelledRuntimeException();
                    }
                    updateProgress(job.exportId, "running", "writing", taskPage, total,
                        volumeNumber, volumeCount, null, null);
                    logExportHeartbeat(job, batchId, taskPage, total, volumeNumber, volumeCount);
                    publishExportForeground(sessionId, job, "正在导出", taskPage, total,
                        volumeNumber, volumeCount);
                }

                @Override
                public void onFinalizing() {
                    publishExportForeground(sessionId, job, "写入文件", volume.end, total,
                        volumeNumber, volumeCount);
                }
            };
            OutputReport report;
            try {
                if ("pdf".equals(job.format)) {
                    writer.writeVolume(volumeImages, volume.file, job.useOriginal,
                        job.compressionRatio, progress, true);
                    try {
                        logExportEvent(job, batchId, "phase", "validating", "running", volume.end,
                            total, volumeNumber, volumeCount, null, null, null);
                        PdfFileValidator.Report pdfReport = PdfFileValidator.validate(
                            context, LocalFileRef.createPathFileRef(volume.file.getAbsolutePath()),
                            volume.end - volume.start);
                        report = new OutputReport(pdfReport.fileSize, pdfReport.pageCount);
                    } catch (PdfFileValidator.ValidationException error) {
                        throw new IOException(error.code + ": " + error.getMessage(), error);
                    }
                } else {
                    ArchiveExportPlanner.Plan archivePlan = archivePlan(job, preflight, volume,
                        volumeNumber, volumeCount);
                    ArchiveVolumeWriter.Report archiveReport = archiveWriter.write(
                        archivePlan, volume.file, progress::onPageWritten, true);
                    progress.onFinalizing();
                    report = new OutputReport(archiveReport.fileSize, archiveReport.pageCount);
                }
            } catch (java.nio.file.FileAlreadyExistsException conflict) {
                throw new PdfOutputExistsException(formatCode(job.format, "OUTPUT_EXISTS")
                    + ": 目标文件已存在，请确认覆盖后重试");
            }
            long pathOutputLength = volume.file.length();
            logExportEvent(job, batchId, "phase", "publishing", "running", volume.end, total,
                volumeNumber, volumeCount, null, null, null);
            String outputFileRef = publishVolume(job, volume);
            long pathOutputLastModified = volume.destination == null ? 0L : volume.destination.lastModified();
            try {
                checkExportCancelled(job.exportId);
            } catch (ExportCancelledException error) {
                cleanupPublishedOutput(
                    job,
                    volume,
                    outputFileRef,
                    pathOutputLength,
                    pathOutputLastModified,
                    error
                );
                throw error;
            }
            if (firstOutputFileRef == null) {
                firstOutputFileRef = outputFileRef;
                firstOutputFileName = ExportTargetPath.basename(volume.targetName);
            }
            localFileStore.completeVolumeAndRegisterFile(job.exportId, volumeNumber,
                outputFileRef, volume.displayPath, ExportTargetPath.basename(volume.targetName),
                report.fileSize, report.pageCount, job.mode,
                job.albumId, job.albumTitle, job.coverUrl, job.authors, job.chapterId,
                job.chapterTitle, 0, job.singleEpisode);
            LOGGER.info(job.format.toUpperCase(Locale.ROOT) + " saved: " + volume.displayPath
                + " (" + pathOutputLength + " bytes, volumeMs="
                + formatMillis(SystemClock.elapsedRealtimeNanos() - volumeStartedAt) + ")");
            totalOutputBytes = saturatingAdd(totalOutputBytes, pathOutputLength);
        }
        ExportVolume firstVolume = volumes.get(0);
        String detail = volumes.size() > 1
            ? "共 " + volumes.size() + " 个分卷，位于同一目录"
            : null;
        notif.showComplete(
            baseNotificationId,
            job.exportId,
            job.format,
            job.chapterTitle,
            firstOutputFileName == null
                ? ExportTargetPath.basename(firstVolume.targetName) : firstOutputFileName,
            firstOutputFileRef,
            detail
        );
        LOGGER.info(job.format.toUpperCase(Locale.ROOT) + " export baseline: title=" + job.chapterTitle
            + ", mode=" + job.mode
            + ", useOriginal=" + job.useOriginal
            + ", pages=" + total
            + ", volumes=" + volumes.size()
            + ", imageBytes=" + preflight.totalImageBytes
            + ", outputBytes=" + totalOutputBytes
            + ", outputInputRatio=" + formatRatio(totalOutputBytes, preflight.totalImageBytes)
            + ", totalMs=" + formatMillis(SystemClock.elapsedRealtimeNanos() - exportStartedAt));
    }

    /** 只对可映射到本地路径的成品判断其是否位于待清理的章节目录。 */
    private boolean ensureCleanupTargetOutsideSources(ExportJob job, LocalFileRef.Parsed target,
                                                      String relativePath) throws IOException {
        if (!job.deleteSourceAfterExport || "zip".equals(job.format)) return true;
        File output;
        if (target.provider == LocalFileRef.Provider.PATH) {
            output = new File(target.payload);
        } else {
            android.net.Uri uri = android.net.Uri.parse(target.payload);
            if (!"com.android.externalstorage.documents".equals(uri.getAuthority())) return false;
            String documentId = target.kind == LocalFileRef.Kind.FOLDER
                ? android.provider.DocumentsContract.getTreeDocumentId(uri)
                : android.provider.DocumentsContract.getDocumentId(uri);
            if (!documentId.startsWith("primary:")) return false;
            output = new File(android.os.Environment.getExternalStorageDirectory(),
                documentId.substring("primary:".length()));
        }
        if (target.kind == LocalFileRef.Kind.FOLDER) output = resolvePathOutput(output, relativePath);
        File canonicalOutput = output.getCanonicalFile();
        for (ExportChapter chapter : requestedChapters(job)) {
            File source = FileStore.getInstance().getChapterDir(chapter.albumId, chapter.chapterId).getCanonicalFile();
            if (canonicalOutput.toPath().startsWith(source.toPath())) {
                throw new IOException("导出位置位于待清理的原图目录内，请更换导出位置");
            }
        }
        return true;
    }

    private String cleanupSourceDownloadsIfSafe(ExportJob job, boolean recovering) throws Exception {
        if (!job.deleteSourceAfterExport || "zip".equals(job.format)) return null;
        JSONArray volumes = localFileStore.getExportVolumes(job.exportId);
        try {
            for (int index = 0; index < volumes.length(); index++) {
                LocalFileRef.Parsed output = LocalFileRef.parse(
                    volumes.getJSONObject(index).getString("outputFileRef"));
                if (!ensureCleanupTargetOutsideSources(job, output, null)) {
                    return "导出已完成，无法确认导出文件与原图目录的位置关系，已保留原图";
                }
            }
        } catch (IOException error) {
            LOGGER.warn("导出已完成，无法安全清理原图: exportId={}", job.exportId, error);
            return "导出已完成，已保留原图。" + error.getMessage();
        }
        return deleteSourceDownloads(job, recovering) ? null : "导出已完成，但部分原下载文件未能删除";
    }

    private boolean deleteSourceDownloads(ExportJob job, boolean recovering) {
        if (!job.deleteSourceAfterExport || "zip".equals(job.format)) return true;
        DownloadStore downloadStore = DownloadStore.getInstance(context);
        boolean complete = true;
        for (ExportChapter chapter : requestedChapters(job)) {
            String taskId = chapter.albumId + "_" + chapter.chapterId;
            JSONObject download = downloadStore.getTask(taskId);
            if (download != null && (!"completed".equals(download.optString("status"))
                || (recovering && download.optLong("createdAt")
                    > localFileStore.getExportTask(job.exportId).optLong("createdAt")))) {
                complete = false;
                localFileStore.updateSourceCleanup(job.exportId, chapter.albumId, chapter.chapterId, "failed");
                continue;
            }
            try {
                FileStore.getInstance().deleteChapter(chapter.albumId, chapter.chapterId);
                if (!job.retainDownloadEntry) {
                    downloadStore.deleteImages(taskId);
                    downloadStore.deleteTask(taskId);
                }
                localFileStore.updateSourceCleanup(job.exportId, chapter.albumId, chapter.chapterId, "deleted");
            } catch (RuntimeException error) {
                complete = false;
                localFileStore.updateSourceCleanup(job.exportId, chapter.albumId, chapter.chapterId, "failed");
                LOGGER.warn("导出已完成，但原下载文件清理失败: albumId={} chapterId={} errorClass={}",
                    chapter.albumId, chapter.chapterId, error.getClass().getSimpleName(), error);
            }
        }
        return complete;
    }

    private String publishVolume(ExportJob job, ExportVolume volume) throws IOException {
        LocalFileRef.Parsed target = LocalFileRef.parse(job.targetFolderRef);
        checkExportCancelled(job.exportId);
        if (target.provider == LocalFileRef.Provider.PATH) {
            File destination = resolvePathOutput(new File(target.payload), volume.targetName);
            if (!destination.equals(volume.destination)) throw new IOException("导出目标位置已变化");
            try {
                OutputFilePublisher.publish(volume.file, destination, volume.overwriteTarget != null);
            } catch (java.nio.file.FileAlreadyExistsException error) {
                throw new PdfOutputExistsException(formatCode(job.format, "OUTPUT_EXISTS")
                    + ": 目标文件已存在，请确认覆盖后重试: " + volume.displayPath);
            }
            return LocalFileRef.createPathFileRef(destination.getPath());
        }

        DocumentFile folder = LocalFileRefResolver.documentFile(context, job.targetFolderRef);
        if (folder == null || !folder.isDirectory() || !folder.canWrite()) {
            throw new IOException("目标目录不可写，请重新授权");
        }
        String[] segments = ExportTargetPath.validatedSegments(volume.targetName);
        DocumentFile current = folder;
        for (int index = 0; index < segments.length - 1; index++) {
            String segment = segments[index];
            DocumentFile child = LocalFileRefResolver.findChild(context, current, segment, true);
            if (child == null) {
                child = current.createDirectory(segment);
                if (child == null) throw new IOException("无法创建导出子目录: " + segment);
                // SAF 提供方可在同名冲突时自动改名，仅进入请求名称对应的文档。
                requireExactSafChild(context, current, segment, child, job.format);
            }
            if (!child.isDirectory()) {
                throw new IOException("无法创建导出子目录");
            }
            current = child;
        }
        String fileName = segments[segments.length - 1];
        DocumentFile destination = LocalFileRefResolver.findChild(context, current, fileName, true);
        if (destination != null) {
            checkExportCancelled(job.exportId);
            if (destination.isDirectory()) {
                throw new IOException("目标路径指向文件夹");
            }
            if (!destination.isFile()) {
                throw new IOException("目标文件类型无效");
            }
            if (!destination.getUri().toString().equals(volume.overwriteTarget)) {
                throw new PdfOutputExistsException(
                    formatCode(job.format, "OUTPUT_EXISTS")
                        + ": 目标文件已存在，请确认覆盖后重试");
            }
            if (!android.provider.DocumentsContract.deleteDocument(
                context.getContentResolver(), destination.getUri())) {
                throw new IOException("目标文件删除失败，无法覆盖");
            }
        }
        checkExportCancelled(job.exportId);
        destination = current.createFile(mimeType(job.format), fileName);
        if (destination == null) throw new IOException("无法创建 SAF 导出文件");
        try (FileInputStream input = new FileInputStream(volume.file)) {
            requireExactSafChild(context, current, fileName, destination, job.format);
            OutputStream output = context.getContentResolver().openOutputStream(destination.getUri());
            copySafDestination(
                destination,
                input,
                output,
                () -> checkExportCancelled(job.exportId)
            );
        } catch (SecurityException error) {
            cleanupCreatedSafDestination(destination, error);
            throw new IOException("没有权限写入 SAF 导出文件", error);
        } catch (ExportCancelledException error) {
            cleanupCreatedSafDestination(destination, error);
            throw error;
        } catch (IOException error) {
            cleanupCreatedSafDestination(destination, error);
            throw error;
        } catch (RuntimeException error) {
            cleanupCreatedSafDestination(destination, error);
            throw error;
        }
        return LocalFileRef.createSafFileRef(destination.getUri().toString());
    }

    /** 只使用请求名称唯一对应的文档，防止提供方自动改名造成路径偏移。 */
    static void requireExactSafChild(Context context, DocumentFile parent, String requestedName,
                                     DocumentFile created, String format) throws IOException {
        DocumentFile exact = LocalFileRefResolver.findChild(context, parent, requestedName, true);
        if (exact == null || !exact.getUri().equals(created.getUri())) {
            throw new PdfOutputExistsException(formatCode(format, "OUTPUT_EXISTS")
                + ": 无法按指定名称创建导出路径: " + requestedName);
        }
    }

    // ---- 任务锁与预检 ----

    private boolean acquireJobLocks(ExportJob job) {
        String taskKey = ExportJobValidator.taskKey(job);
        List<String> chapterKeys = ExportJobValidator.chapterResourceKeys(job);
        synchronized (activeJobsLock) {
            if (activeTaskKeys.contains(taskKey)) return false;
            for (String chapterKey : chapterKeys) {
                if (activeChapterKeys.contains(chapterKey)) return false;
            }
            activeTaskKeys.add(taskKey);
            activeChapterKeys.addAll(chapterKeys);
            return true;
        }
    }

    private void releaseJobLocksAndUpdate(ExportJob job) {
        synchronized (activeJobsLock) {
            releaseJobLocksLocked(job);
            publishForegroundSummaryLocked();
        }
    }

    private ExportPreflight preflight(ExportJob job, JSONArray persistedChapters,
                                      JSONArray persistedVolumes) throws Exception {
        long preflightStartedAt = SystemClock.elapsedRealtimeNanos();
        FileStore fileStore = FileStore.getInstance();
        List<ExportChapter> exportChapters = new ArrayList<>();
        if ("merged".equals(job.mode)) {
            exportChapters.addAll(job.chapters);
        } else {
            ExportChapter chapter = new ExportChapter();
            chapter.albumId = job.albumId;
            chapter.chapterId = job.chapterId;
            chapter.chapterTitle = job.chapterTitle;
            exportChapters.add(chapter);
        }

        DownloadStore downloadStore = DownloadStore.getInstance(context);
        boolean metadataLoaded = false;
        List<ChapterPreflight> chapterResults = new ArrayList<>();
        long totalImageBytes = 0L;
        long totalPages = 0L;
        long boundsDecodeNanos = 0L;
        for (ExportChapter chapter : exportChapters) {
            JSONObject storedTask = downloadStore.getTask(chapter.albumId + "_" + chapter.chapterId);
            if (storedTask == null || !"completed".equals(storedTask.optString("status"))) {
                throw new IOException("章节“" + chapter.chapterId + "”尚未完成下载");
            }
            try {
                storedTask = metadataResolver.apply(chapter.albumId + "_" + chapter.chapterId);
                if (storedTask == null || storedTask.optString("albumTitle").isBlank()
                    || storedTask.optString("chapterTitle").isBlank() || !storedTask.has("isSingleEpisode")) {
                    throw new IllegalStateException("下载记录缺少必要元数据");
                }
            } catch (RuntimeException error) {
                throw new IOException("DOWNLOAD_METADATA_INCOMPLETE: 无法补全下载元数据", error);
            }
            chapter.chapterTitle = storedTask.optString("chapterTitle", chapter.chapterId);
            if (storedTask.has("chapterSortOrder")) {
                chapter.sortOrder = storedTask.optInt("chapterSortOrder", 0);
            }
            if (!metadataLoaded) {
                job.albumTitle = storedTask.optString("albumTitle");
                job.coverUrl = storedTask.optString("coverUrl");
                JSONArray authors = storedTask.optJSONArray("authors");
                if (authors == null) {
                    job.authors = storedTask.optString("author", "");
                } else {
                    StringBuilder joined = new StringBuilder();
                    for (int authorIndex = 0; authorIndex < authors.length(); authorIndex++) {
                        if (authorIndex > 0) joined.append('、');
                        joined.append(authors.optString(authorIndex));
                    }
                    job.authors = joined.toString();
                }
                if (storedTask.has("isSingleEpisode")) {
                    job.singleEpisode = storedTask.optBoolean("isSingleEpisode") ? 1 : 0;
                }
                metadataLoaded = true;
            }
            if (!"merged".equals(job.mode)) job.chapterTitle = chapter.chapterTitle;
            String label = chapter.chapterTitle == null || chapter.chapterTitle.trim().isEmpty()
                ? chapter.chapterId : chapter.chapterTitle;
            ChapterManifestValidator.Report manifest;
            try {
                manifest = ChapterManifestValidator.validate(fileStore,
                    DownloadStore.getInstance(context), chapter.albumId, chapter.chapterId);
            } catch (ChapterManifestValidator.ValidationException error) {
                throw new IOException(error.code + ": 章节“" + label + "”" + error.getMessage(),
                    error);
            }
            List<PdfBoxExportWriter.ExportImageDescriptor> descriptors =
                new ArrayList<>(manifest.expectedFiles.size());
            for (File imageFile : manifest.expectedFiles) {
                long boundsStartedAt = SystemClock.elapsedRealtimeNanos();
                PdfBoxExportWriter.ExportImageDescriptor descriptor =
                    PdfBoxExportWriter.inspectImage(imageFile);
                boundsDecodeNanos = saturatingAdd(
                    boundsDecodeNanos,
                    SystemClock.elapsedRealtimeNanos() - boundsStartedAt
                );
                descriptors.add(descriptor);
                totalImageBytes = saturatingAdd(totalImageBytes, imageFile.length());
            }
            totalPages = saturatingAdd(totalPages, manifest.totalPages);
            chapterResults.add(new ChapterPreflight(chapter, descriptors));
        }

        if ("merged".equals(job.mode)) job.chapterTitle = job.albumTitle;
        LocalFileRef.Parsed targetRef = LocalFileRef.parse(job.targetFolderRef);
        if (targetRef.kind != LocalFileRef.Kind.FOLDER) {
            throw new IOException("导出目标不是文件夹引用");
        }
        boolean saf = targetRef.provider == LocalFileRef.Provider.SAF;
        DocumentFile safFolder = saf ? LocalFileRefResolver.documentFile(context, job.targetFolderRef) : null;
        if (saf) {
            if (safFolder == null || !safFolder.exists() || !safFolder.isDirectory()) {
                throw new IOException("目标导出目录不存在");
            }
            if (!safFolder.canWrite()) {
                throw new IOException("目标目录不可写，请重新授权");
            }
        }

        if (totalPages > Integer.MAX_VALUE) {
            throw new IOException("导出页数过多，超出当前 PDF 引擎支持范围");
        }
        int totalPageCount = (int) totalPages;
        List<PdfBoxExportWriter.ExportImageDescriptor> imageDescriptors =
            flattenImageDescriptors(chapterResults, totalPageCount);
        List<ExportVolume> layouts = persistedVolumes == null
            ? buildVolumes(new File(job.targetName), totalPageCount, job.splitPages,
                job.targetName, job.displayPath, job.format)
            : persistedVolumeLayouts(persistedChapters, persistedVolumes, chapterResults,
                totalPageCount, job.splitPages, job.format);
        List<ExportVolume> volumes = new ArrayList<>(layouts.size());
        JSONArray conflicts = new JSONArray();
        job.allowOverwrite = false;
        String taskKey = ExportJobValidator.taskKey(job);
        for (int index = 0; index < layouts.size(); index++) {
            ExportVolume layout = layouts.get(index);
            int volumeIndex = index + 1;
            File destination = saf ? null : resolvePathOutput(new File(targetRef.payload), layout.targetName);
            ensureCleanupTargetOutsideSources(job, targetRef, layout.targetName);
            String displayPath = saf ? layout.displayPath : destination.getPath();
            File staging;
            String existing = null;
            if (saf) {
                staging = new File(stagingDirectory(job.exportId), String.valueOf(volumeIndex));
                DocumentFile document = findSafTarget(safFolder, layout.targetName, context);
                if (document != null && document.exists()) {
                    if (!document.isFile()) throw new IOException("导出目标不是普通文件: " + displayPath);
                    existing = document.getUri().toString();
                }
            } else {
                File parent = destination.getParentFile();
                Files.createDirectories(parent.toPath());
                if (!parent.canWrite()) throw new IOException("目标目录不可写: " + parent);
                validateOutputFile(destination);
                staging = new File(parent, ".jq-export-" + job.exportId + "-" + volumeIndex);
                if (destination.exists()) existing = destination.getPath();
            }
            String overwriteTarget = null;
            if (existing != null) {
                String target = taskKey + ":" + volumeIndex + ":" + layout.start + ":" + layout.end + ":" + existing;
                if (job.overwriteTargets.contains(target)) {
                    overwriteTarget = existing;
                    job.allowOverwrite = true;
                } else {
                    conflicts.put(new JSONObject().put("volumeIndex", volumeIndex)
                        .put("target", target).put("displayPath", displayPath));
                }
            }
            volumes.add(new ExportVolume(layout.start, layout.end, new File(staging, "output." + job.format),
                layout.targetName, displayPath, destination, overwriteTarget));
        }
        if (conflicts.length() > 0) {
            throw new PdfOutputExistsException(formatCode(job.format, "OUTPUT_EXISTS")
                + ": 目标文件已存在，请确认覆盖后重试", conflicts);
        }
        long preflightDurationNanos = SystemClock.elapsedRealtimeNanos() - preflightStartedAt;
        long requiredBytes = estimateRequiredBytesForExport(
            volumes,
            imageDescriptors,
            job.useOriginal
        );
        File spaceDirectory = saf ? context.getCacheDir() : volumes.get(0).destination.getParentFile();
        long availableBytes = spaceDirectory.getUsableSpace();
        ensureUsableSpace(spaceDirectory, requiredBytes);
        LOGGER.info("PDF preflight passed: mode=" + job.mode
            + ", chapters=" + chapterResults.size()
            + ", pages=" + totalPages
            + ", imageBytes=" + totalImageBytes
            + ", requiredBytes=" + requiredBytes
            + ", usableBytes=" + availableBytes
            + ", boundsDecodeMs=" + formatMillis(boundsDecodeNanos)
            + ", preflightMs=" + formatMillis(preflightDurationNanos));
        return new ExportPreflight(
            chapterResults,
            volumes,
            totalPageCount,
            totalImageBytes,
            requiredBytes,
            preflightDurationNanos
        );
    }

    // ---- 工具方法 ----

    static List<ExportVolume> buildVolumes(File pdfFile, int totalPages, int splitPages) {
        return buildVolumes(pdfFile, totalPages, splitPages,
            pdfFile.getName(), pdfFile.getAbsolutePath(), extension(pdfFile.getName()));
    }

    static List<ExportVolume> buildVolumes(File pdfFile, int totalPages, int splitPages,
                                           String targetName, String displayPath) {
        return buildVolumes(pdfFile, totalPages, splitPages, targetName, displayPath,
            extension(targetName));
    }

    static List<ExportVolume> buildVolumes(File pdfFile, int totalPages, int splitPages,
                                           String targetName, String displayPath, String format) {
        String normalizedTargetName = ExportTargetPath.normalize(targetName);
        int pagesPerVolume = splitPages > 0 ? splitPages : totalPages;
        int volumeCount = 1 + (totalPages - 1) / pagesPerVolume;
        List<ExportVolume> volumes = new ArrayList<>(volumeCount);
        int displayNameStart = Math.max(displayPath.lastIndexOf('/'), displayPath.lastIndexOf('\\')) + 1;

        for (int index = 0; index < volumeCount; index++) {
            int start = index * pagesPerVolume;
            int end = start + Math.min(totalPages - start, pagesPerVolume);
            String volumeTargetName = volumeCount > 1
                ? ExportTargetPath.withVolumeSuffix(normalizedTargetName, start + 1, end)
                : normalizedTargetName;
            File volumeFile = volumeCount > 1
                ? new File(pdfFile.getAbsoluteFile().getParentFile(), ExportTargetPath.basename(volumeTargetName))
                : pdfFile;
            String volumeDisplayPath = displayPath.substring(0, displayNameStart)
                + ExportTargetPath.basename(volumeTargetName);
            volumes.add(new ExportVolume(start, end, volumeFile,
                volumeTargetName, volumeDisplayPath));
        }
        return volumes;
    }

    private static String extension(String targetName) {
        int separator = targetName == null ? -1 : targetName.lastIndexOf('.');
        return separator >= 0 ? targetName.substring(separator + 1).toLowerCase(Locale.ROOT) : "pdf";
    }

    private static boolean isFormat(String format) {
        return "pdf".equals(format) || "cbz".equals(format) || "zip".equals(format);
    }

    private static String formatCode(String format, String suffix) {
        return format.toUpperCase(Locale.ROOT) + "_" + suffix;
    }

    private static String mimeType(String format) {
        if ("pdf".equals(format)) return "application/pdf";
        if ("cbz".equals(format)) return "application/vnd.comicbook+zip";
        return "application/zip";
    }

    private static ArchiveExportPlanner.Plan archivePlan(
        ExportJob job,
        ExportPreflight preflight,
        ExportVolume volume,
        int volumeNumber,
        int volumeCount
    ) {
        List<ArchiveExportPlanner.Chapter> chapters = new ArrayList<>();
        List<File> images = new ArrayList<>(preflight.totalPages);
        for (ChapterPreflight chapter : preflight.chapters) {
            chapters.add(new ArchiveExportPlanner.Chapter(
                chapter.chapter.chapterId,
                chapter.chapter.chapterTitle,
                chapter.chapter.sortOrder,
                chapter.images.size()
            ));
            for (PdfBoxExportWriter.ExportImageDescriptor image : chapter.images) {
                images.add(image.file);
            }
        }
        return ArchiveExportPlanner.plan(
            job.format, job.mode, job.albumId, job.albumTitle, job.authors,
            chapters, images, volume.start, volume.end, volumeNumber, volumeCount);
    }

    static void ensureOverwriteAllowed(List<ExportVolume> volumes, boolean allowOverwrite)
        throws IOException {
        ensureOverwriteAllowed(volumes, allowOverwrite, "pdf");
    }

    static void ensureOverwriteAllowed(List<ExportVolume> volumes, boolean allowOverwrite,
                                       String format) throws IOException {
        if (allowOverwrite) return;
        for (ExportVolume volume : volumes) {
            if (volume.file.exists()) {
                throw new PdfOutputExistsException(formatCode(format, "OUTPUT_EXISTS")
                    + ": 目标文件已存在，请确认覆盖后重试: " + volume.file.getAbsolutePath());
            }
        }
    }

    static void validateSafTarget(DocumentFile folder, String targetName, boolean allowOverwrite)
        throws IOException {
        validateSafTarget(folder, targetName, allowOverwrite, null);
    }

    private static void validateSafTarget(DocumentFile folder, String targetName,
                                          boolean allowOverwrite, String displayPath)
        throws IOException {
        validateSafTarget(folder, targetName, allowOverwrite, displayPath, extension(targetName));
    }

    private static void validateSafTarget(DocumentFile folder, String targetName,
                                          boolean allowOverwrite, String displayPath,
                                          String format) throws IOException {
        DocumentFile destination = findSafTarget(folder, targetName);
        if (destination == null || !destination.exists()) {
            return;
        }
        if (destination.isDirectory()) {
            throw new IOException("目标路径指向文件夹");
        }
        if (!destination.isFile()) {
            throw new IOException("目标文件类型无效");
        }
        if (!allowOverwrite) {
            String suffix = displayPath == null || displayPath.isEmpty()
                ? "" : ": " + displayPath;
            throw new PdfOutputExistsException(formatCode(format, "OUTPUT_EXISTS")
                + ": 目标文件已存在，请确认覆盖后重试" + suffix);
        }
    }

    static DocumentFile findSafTarget(DocumentFile folder, String targetName) throws IOException {
        return findSafTarget(folder, targetName, null);
    }

    private static DocumentFile findSafTarget(DocumentFile folder, String targetName, Context context)
        throws IOException {
        if (folder == null || !folder.isDirectory()) {
            throw new IOException("目标导出目录不存在");
        }
        String[] segments = ExportTargetPath.validatedSegments(targetName);
        DocumentFile current = folder;
        for (int index = 0; index < segments.length - 1; index++) {
            DocumentFile child = context == null ? current.findFile(segments[index])
                : LocalFileRefResolver.findChild(context, current, segments[index], true);
            if (child == null || !child.exists()) return null;
            if (!child.isDirectory()) {
                throw new IOException("目标路径中有一段不是目录");
            }
            current = child;
        }
        String fileName = segments[segments.length - 1];
        return context == null ? current.findFile(fileName)
            : LocalFileRefResolver.findChild(context, current, fileName, true);
    }

    private void checkExportCancelled(String exportId) throws ExportCancelledException {
        if (localFileStore.isCancelRequested(exportId)) {
            throw new ExportCancelledException();
        }
    }

    /**
     * SAF 写入只在固定数据量后查询取消状态，避免在 provider I/O 热路径上引入额外调度。
     */
    static void copySafData(InputStream input, OutputStream output,
                            ExportCancellationChecker cancellationChecker) throws IOException {
        if (input == null) {
            throw new IOException("无法读取 SAF 导出源文件");
        }
        if (output == null) {
            throw new IOException("无法写入 SAF 导出文件");
        }
        if (cancellationChecker != null) {
            cancellationChecker.check();
        }
        byte[] buffer = new byte[8192];
        long bytesSinceCheck = 0L;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count == 0) {
                continue;
            }
            output.write(buffer, 0, count);
            bytesSinceCheck += count;
            if (bytesSinceCheck >= SAF_COPY_CHECK_BYTES) {
                if (cancellationChecker != null) {
                    cancellationChecker.check();
                }
                bytesSinceCheck = 0L;
            }
        }
        output.flush();
        if (cancellationChecker != null) {
            cancellationChecker.check();
        }
    }

    static void copySafDestination(DocumentFile destination, InputStream input,
                                   OutputStream output,
                                   ExportCancellationChecker cancellationChecker)
        throws IOException {
        try (InputStream source = input; OutputStream target = output) {
            copySafData(source, target, cancellationChecker);
        } catch (SecurityException error) {
            cleanupCreatedSafDestination(destination, error);
            throw new IOException("没有权限写入 SAF 导出文件", error);
        } catch (ExportCancelledException error) {
            cleanupCreatedSafDestination(destination, error);
            throw error;
        } catch (IOException error) {
            cleanupCreatedSafDestination(destination, error);
            throw error;
        } catch (RuntimeException error) {
            cleanupCreatedSafDestination(destination, error);
            throw error;
        }
    }

    /**
     * 复制失败或取消时只删除本次创建且确认是普通文件的 SAF 文档。
     */
    static void cleanupCreatedSafDestination(DocumentFile destination, Throwable original) {
        if (destination == null) {
            return;
        }
        try {
            if (!destination.exists()) {
                return;
            }
            if (destination.isDirectory() || !destination.isFile()) {
                IOException cleanupFailure = new IOException("SAF 导出目标不是普通文件，跳过清理");
                LOGGER.warn(cleanupFailure.getMessage());
                if (original != null) {
                    original.addSuppressed(cleanupFailure);
                }
                return;
            }
            if (!destination.delete()) {
                IOException cleanupFailure = new IOException("无法删除失败的 SAF 导出文件");
                LOGGER.warn(cleanupFailure.getMessage());
                if (original != null) {
                    original.addSuppressed(cleanupFailure);
                }
            }
        } catch (RuntimeException cleanupFailure) {
            LOGGER.warn("清理失败的 SAF 导出文件时发生异常", cleanupFailure);
            if (original != null) {
                original.addSuppressed(cleanupFailure);
            }
        }
    }

    private void cleanupPublishedOutput(ExportJob job, ExportVolume volume,
                                        String outputFileRef, long pathOutputLength,
                                        long pathOutputLastModified, Throwable original) {
        if (job == null || volume == null || outputFileRef == null) {
            return;
        }
        try {
            LocalFileRef.Parsed parsed = LocalFileRef.parse(outputFileRef);
            if (parsed.kind != LocalFileRef.Kind.FILE) {
                return;
            }
            if (parsed.provider == LocalFileRef.Provider.SAF) {
                cleanupCreatedSafDestination(
                    LocalFileRefResolver.documentFile(context, outputFileRef),
                    original
                );
                return;
            }
            cleanupOwnedPathOutput(
                localFileStore,
                volume.destination,
                outputFileRef,
                parsed.payload,
                pathOutputLength,
                pathOutputLastModified,
                original
            );
        } catch (RuntimeException cleanupFailure) {
            LOGGER.warn("清理取消的导出文件时发生异常", cleanupFailure);
            if (original != null) {
                original.addSuppressed(cleanupFailure);
            }
        }
    }

    /**
     * path 输出只允许删除当前卷在本次写入后留下的普通文件，避免触及其他卷或目录。
     */
    static void cleanupOwnedPathOutput(LocalFileStore localFileStore, File volumeFile,
                                       String outputFileRef, String outputPath,
                                       long expectedLength, long expectedLastModified,
                                       Throwable original) {
        if (volumeFile == null || outputFileRef == null || outputFileRef.isEmpty()
            || outputPath == null || outputPath.isEmpty()) {
            return;
        }
        try {
            if (localFileStore != null && localFileStore.getFileByRef(outputFileRef) != null) {
                LOGGER.info("取消清理跳过已登记的 path 输出: " + outputFileRef);
                return;
            }
            File referencedPath = new File(outputPath);
            if (java.nio.file.Files.isSymbolicLink(volumeFile.toPath())
                || java.nio.file.Files.isSymbolicLink(referencedPath.toPath())) {
                LOGGER.warn("取消清理跳过符号链接 path 输出");
                return;
            }
            File expectedPath = volumeFile.getCanonicalFile();
            File actualPath = referencedPath.getCanonicalFile();
            if (!expectedPath.equals(actualPath)) {
                LOGGER.warn("取消清理跳过非当前卷 path 输出: " + outputPath);
                return;
            }
            if (!actualPath.exists()) {
                return;
            }
            if (!actualPath.isFile()) {
                LOGGER.warn("取消清理跳过非普通文件 path 输出: " + outputPath);
                return;
            }
            if (actualPath.length() != expectedLength
                || actualPath.lastModified() != expectedLastModified) {
                LOGGER.warn("取消清理跳过已变化的 path 输出: " + outputPath);
                return;
            }
            if (!actualPath.delete()) {
                IOException cleanupFailure = new IOException(
                    "无法删除取消的 path PDF 输出: " + outputPath);
                LOGGER.warn(cleanupFailure.getMessage());
                if (original != null) {
                    original.addSuppressed(cleanupFailure);
                }
            }
        } catch (IOException cleanupFailure) {
            LOGGER.warn("取消清理 path PDF 输出失败", cleanupFailure);
            if (original != null) {
                original.addSuppressed(cleanupFailure);
            }
        } catch (RuntimeException cleanupFailure) {
            LOGGER.warn("取消清理 path PDF 输出时发生异常", cleanupFailure);
            if (original != null) {
                original.addSuppressed(cleanupFailure);
            }
        }
    }

    private static boolean isSafTargetFolder(String targetFolderRef) {
        try {
            LocalFileRef.Parsed parsed = LocalFileRef.parse(targetFolderRef);
            return parsed.kind == LocalFileRef.Kind.FOLDER
                && parsed.provider == LocalFileRef.Provider.SAF;
        } catch (RuntimeException error) {
            return false;
        }
    }

    @FunctionalInterface
    interface ExportCancellationChecker {
        void check() throws IOException;
    }

    private static List<ExportVolume> persistedVolumeLayouts(JSONArray persistedChapters,
        JSONArray persistedVolumes, List<ChapterPreflight> chapters, int totalPages, int splitPages,
        String format) throws IOException {
        if (persistedChapters.length() != chapters.size()) {
            throw retryLayoutChanged(format);
        }
        List<Integer> persistedPageCounts = new ArrayList<>(chapters.size());
        List<Integer> currentPageCounts = new ArrayList<>(chapters.size());
        for (int index = 0; index < chapters.size(); index++) {
            ChapterPreflight current = chapters.get(index);
            JSONObject chapter = persistedChapters.optJSONObject(index);
            if (chapter == null || !current.chapter.albumId.equals(chapter.optString("albumId"))
                || !current.chapter.chapterId.equals(chapter.optString("chapterId"))) {
                throw retryLayoutChanged(format);
            }
            persistedPageCounts.add(chapter.optInt("expectedPageCount", -1));
            currentPageCounts.add(current.images.size());
        }
        List<ExportVolume> layouts = new ArrayList<>(persistedVolumes.length());
        for (int index = 0; index < persistedVolumes.length(); index++) {
            JSONObject volume = persistedVolumes.optJSONObject(index);
            if (volume == null || volume.optInt("volumeIndex", -1) != index + 1) {
                throw retryLayoutChanged(format);
            }
            int start = volume.optInt("startPage", -1);
            int end = volume.optInt("endPage", -1);
            if (start < 0 || end <= start || volume.optInt("expectedPageCount", -1) != end - start) {
                throw retryLayoutChanged(format);
            }
            layouts.add(new ExportVolume(start, end, null, volume.optString("targetName"),
                volume.optString("displayPath")));
        }
        ensureRetryLayoutUnchanged(persistedPageCounts, layouts, currentPageCounts,
            totalPages, splitPages, format);
        return layouts;
    }

    static void ensureRetryLayoutUnchanged(List<Integer> persistedChapterPageCounts,
                                           List<ExportVolume> persistedVolumes,
                                           List<Integer> currentChapterPageCounts,
                                           int totalPages, int splitPages,
                                           String format) throws IOException {
        int pagesPerVolume = splitPages > 0 ? splitPages : totalPages;
        int volumeCount = 1 + (totalPages - 1) / pagesPerVolume;
        if (!persistedChapterPageCounts.equals(currentChapterPageCounts)
            || persistedVolumes.size() != volumeCount) {
            throw retryLayoutChanged(format);
        }
        for (int index = 0; index < volumeCount; index++) {
            ExportVolume persisted = persistedVolumes.get(index);
            int start = index * pagesPerVolume;
            int end = start + Math.min(totalPages - start, pagesPerVolume);
            if (persisted.start != start || persisted.end != end) {
                throw retryLayoutChanged(format);
            }
        }
    }

    private static IOException retryLayoutChanged(String format) {
        return new IOException(formatCode(format, "RETRY_LAYOUT_CHANGED")
            + ": 章节页数或分卷布局已变化，"
            + "请重新创建导出任务");
    }

    private static List<PdfBoxExportWriter.ExportImageDescriptor> flattenImageDescriptors(
        List<ChapterPreflight> chapters, int totalPages) {
        List<PdfBoxExportWriter.ExportImageDescriptor> imageFiles = new ArrayList<>(totalPages);
        for (ChapterPreflight chapter : chapters) {
            imageFiles.addAll(chapter.images);
        }
        return imageFiles;
    }

    private static void validateOutputFile(File outputFile) throws IOException {
        if (outputFile.exists() && !outputFile.isFile()) {
            throw new IOException("目标路径指向文件夹: " + outputFile.getAbsolutePath());
        }
        if (outputFile.isFile() && !outputFile.canWrite()) {
            throw new IOException("目标文件不可写: " + outputFile.getAbsolutePath());
        }
    }

    private static File resolvePathOutput(File folder, String targetName) throws IOException {
        File root = folder.getCanonicalFile();
        String relative = String.join("/", ExportTargetPath.validatedSegments(targetName));
        File output = new File(root, relative).getCanonicalFile();
        if (output.equals(root) || !output.toPath().startsWith(root.toPath())) {
            throw new IOException("导出文件名越出目标目录");
        }
        return output;
    }

    private File stagingDirectory(String exportId) throws IOException {
        if (exportId == null || exportId.isEmpty()
            || exportId.contains("/") || exportId.contains("\\")) {
            throw new IOException("导出 staging 标识无效");
        }
        File root = new File(context.getCacheDir(), "file-export").getCanonicalFile();
        File directory = new File(root, exportId).getCanonicalFile();
        if (!directory.getPath().startsWith(root.getPath() + File.separator)) {
            throw new IOException("导出 staging 路径越界");
        }
        return directory;
    }

    private void updateForegroundQueued(List<QueuedExportJob> queuedJobs) {
        synchronized (activeJobsLock) {
            int activeCount = activeTaskKeys.size();
            ExportJob firstJob = queuedJobs.get(0).job;
            publishForegroundLocked(
                0,
                activeCount,
                Math.max(0, activeCount - 1),
                firstJob.format,
                firstJob.chapterTitle,
                "排队中",
                0,
                0,
                0,
                0
            );
        }
    }

    private void publishExportForeground(int sessionId, ExportJob job, String phase, int currentPage,
                                         int totalPages, int volumeIndex, int totalVolumes) {
        synchronized (activeJobsLock) {
            int activeCount = activeTaskKeys.size();
            publishForegroundLocked(
                sessionId,
                activeCount,
                Math.max(0, activeCount - 1),
                job.format,
                job.chapterTitle,
                phase,
                currentPage,
                totalPages,
                volumeIndex,
                totalVolumes
            );
        }
    }

    int getActiveJobCount() {
        synchronized (activeJobsLock) {
            return activeTaskKeys.size();
        }
    }

    WakeLockHandle acquireExportWakeLock(int batchId, int jobCount) {
        WakeLockHandle wakeLock = null;
        try {
            wakeLock = wakeLockFactory.create();
            if (wakeLock == null) {
                LOGGER.warn("Export wake lock unavailable: PowerManager service missing");
                return null;
            }
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
            LOGGER.info("Export wake lock acquired: batch=" + batchId + ", jobs=" + jobCount);
            return wakeLock;
        } catch (RuntimeException e) {
            releasePdfWakeLock(wakeLock, batchId);
            LOGGER.warn("Export wake lock acquire failed; export continues without wake lock", e);
            return null;
        }
    }

    private void releasePdfWakeLock(WakeLockHandle wakeLock, int batchId) {
        if (wakeLock == null) {
            return;
        }
        try {
            if (wakeLock.isHeld()) {
                wakeLock.release();
                LOGGER.info("Export wake lock released: batch=" + batchId);
            }
        } catch (RuntimeException e) {
            LOGGER.warn("Export wake lock release failed", e);
        }
    }

    private WakeLockHandle createAndroidWakeLock() {
        Object service = context.getSystemService(Context.POWER_SERVICE);
        if (!(service instanceof PowerManager)) {
            return null;
        }
        PowerManager.WakeLock wakeLock = ((PowerManager) service).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            context.getPackageName() + ":file-export"
        );
        return new AndroidWakeLockHandle(wakeLock);
    }

    private void rollbackAcceptedJobs(List<QueuedExportJob> accepted, Throwable failure) {
        if (accepted.isEmpty()) {
            return;
        }
        try {
            for (QueuedExportJob queuedJob : accepted) {
                cleanupStagingDirectoryQuietly(queuedJob.job);
                clearTaskTracking(queuedJob.job.exportId);
            }
            releaseQueuedJobLocksAndUpdate(accepted);
        } catch (RuntimeException | Error rollbackFailure) {
            if (rollbackFailure != failure) {
                failure.addSuppressed(rollbackFailure);
            }
        }
    }

    private void releaseQueuedJobLocksAndUpdate(List<QueuedExportJob> queuedJobs) {
        synchronized (activeJobsLock) {
            for (QueuedExportJob queuedJob : queuedJobs) {
                releaseJobLocksLocked(queuedJob.job);
            }
            publishForegroundSummaryLocked();
        }
    }

    private void releaseJobLocksLocked(ExportJob job) {
        activeTaskKeys.remove(ExportJobValidator.taskKey(job));
        activeChapterKeys.removeAll(ExportJobValidator.chapterResourceKeys(job));
    }

    private void publishForegroundSummaryLocked() {
        int activeCount = activeTaskKeys.size();
        publishForegroundLocked(
            0,
            activeCount,
            activeCount,
            "export",
            "导出",
            activeCount > 0 ? "排队中" : "已结束",
            0,
            0,
            0,
            0
        );
    }

    private void publishForegroundLocked(int sessionId, int activeCount, int queueRemaining,
                                         String format, String title, String phase, int currentPage,
                                         int totalPages, int volumeIndex, int totalVolumes) {
        foregroundPublisher.publish(
            context,
            new ExportForegroundService.Snapshot(
                sessionId,
                ++foregroundRevision,
                activeCount,
                queueRemaining,
                format,
                title,
                phase,
                currentPage,
                totalPages,
                volumeIndex,
                totalVolumes
            )
        );
    }

    private void logExportHeartbeat(ExportJob job, String batchId, int currentPage, int totalPages,
                                    int volumeNumber, int volumeCount) {
        synchronized (lastHeartbeatAtNanos) {
            long now = SystemClock.elapsedRealtimeNanos();
            Long lastAt = lastHeartbeatAtNanos.get(job.exportId);
            Integer lastPage = lastHeartbeatPage.get(job.exportId);
            if (!shouldLogHeartbeat(now, lastAt == null ? 0 : lastAt,
                currentPage, lastPage == null ? 0 : lastPage, totalPages)) {
                return;
            }
            lastHeartbeatAtNanos.put(job.exportId, now);
            lastHeartbeatPage.put(job.exportId, currentPage);
        }
        logExportEvent(job, batchId, "heartbeat", "writing", "running", currentPage,
            totalPages, volumeNumber, volumeCount, null, null, null);
    }

    private void clearTaskTracking(String exportId) {
        if (exportId == null || exportId.isEmpty()) return;
        taskStartedAtNanos.remove(exportId);
        synchronized (lastHeartbeatAtNanos) {
            lastHeartbeatAtNanos.remove(exportId);
            lastHeartbeatPage.remove(exportId);
        }
    }

    static boolean shouldLogHeartbeat(long nowNanos, long lastNanos, int currentPage,
                                      int lastPage, int totalPages) {
        return currentPage == totalPages
            || currentPage - lastPage >= PDF_HEARTBEAT_PAGE_INTERVAL
            || nowNanos - lastNanos >= 5_000_000_000L;
    }

    private static long saturatingAdd(long left, long right) {
        if (right > 0L && left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    static long estimateRequiredBytesForExport(
        List<ExportVolume> volumes,
        List<PdfBoxExportWriter.ExportImageDescriptor> images,
        boolean useOriginal) {
        long requiredBytes = 0L;
        long retainedDeltaBefore = 0L;
        for (ExportVolume volume : volumes) {
            long estimatedFinalBytes = estimateFinalPdfBytes(
                sumImageBytes(images, volume.start, volume.end),
                useOriginal
            );
            long candidate = saturatingAddSigned(
                retainedDeltaBefore,
                estimatePeakWorkingBytes(estimatedFinalBytes)
            );
            requiredBytes = Math.max(requiredBytes, Math.max(0L, candidate));
            File output = volume.destination == null ? volume.file : volume.destination;
            long existingFinalBytes = output.isFile() ? output.length() : 0L;
            retainedDeltaBefore = saturatingAddSigned(
                retainedDeltaBefore,
                saturatingSubtract(estimatedFinalBytes, existingFinalBytes)
            );
        }
        return saturatingAdd(requiredBytes, FREE_SPACE_MARGIN_BYTES);
    }

    static long estimateRequiredBytesForVolume(
        List<PdfBoxExportWriter.ExportImageDescriptor> images,
        boolean useOriginal) {
        return saturatingAdd(
            estimatePeakWorkingBytes(estimateFinalPdfBytes(sumImageBytes(images), useOriginal)),
            FREE_SPACE_MARGIN_BYTES
        );
    }

    private static long estimateFinalPdfBytes(long inputBytes, boolean useOriginal) {
        if (!useOriginal) {
            return inputBytes;
        }
        return saturatingDivideCeiling(
            saturatingMultiply(inputBytes, ORIGINAL_OUTPUT_ESTIMATE_NUMERATOR),
            OUTPUT_ESTIMATE_DENOMINATOR
        );
    }

    private static long estimatePeakWorkingBytes(long estimatedFinalBytes) {
        return saturatingAdd(estimatedFinalBytes, estimatedFinalBytes);
    }

    private static long sumImageBytes(List<PdfBoxExportWriter.ExportImageDescriptor> images) {
        return sumImageBytes(images, 0, images.size());
    }

    private static long sumImageBytes(List<PdfBoxExportWriter.ExportImageDescriptor> images,
                                      int start, int end) {
        long total = 0L;
        for (int index = start; index < end; index++) {
            total = saturatingAdd(total, images.get(index).fileBytes);
        }
        return total;
    }

    private static void ensureUsableSpace(File directory, long requiredBytes) throws IOException {
        long availableBytes = directory == null ? 0L : directory.getUsableSpace();
        if (availableBytes <= 0L) {
            throw new IOException("无法确认目标目录可用空间或可用空间为 0");
        }
        if (availableBytes < requiredBytes) {
            throw new IOException("存储空间不足，预计至少需要 " + formatMegabytes(requiredBytes) + " MB 可用空间");
        }
    }

    private static long saturatingMultiply(long left, long right) {
        if (left <= 0L || right <= 0L) {
            return 0L;
        }
        if (left > Long.MAX_VALUE / right) {
            return Long.MAX_VALUE;
        }
        return left * right;
    }

    private static long saturatingDivideCeiling(long value, long divisor) {
        if (value <= 0L) {
            return 0L;
        }
        return ((value - 1L) / divisor) + 1L;
    }

    private static long saturatingSubtract(long left, long right) {
        if (right > 0L && left < Long.MIN_VALUE + right) {
            return Long.MIN_VALUE;
        }
        return left - right;
    }

    private static long saturatingAddSigned(long left, long right) {
        if (right > 0L && left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        if (right < 0L && left < Long.MIN_VALUE - right) {
            return Long.MIN_VALUE;
        }
        return left + right;
    }

    private static long formatMegabytes(long bytes) {
        long megabyte = 1024L * 1024L;
        return Math.max(1L, ((bytes - 1L) / megabyte) + 1L);
    }

    private static String formatMillis(long nanos) {
        return String.format(Locale.ROOT, "%.3f", nanos / 1_000_000D);
    }

    private static String formatRatio(long outputBytes, long inputBytes) {
        if (inputBytes <= 0L) {
            return "n/a";
        }
        return String.format(Locale.ROOT, "%.3f", outputBytes / (double) inputBytes);
    }

    private static ExportFailure describeExportFailure(Throwable error, ExportJob job) {
        String rawMessage = findErrorMessage(error);
        String normalized = rawMessage.toLowerCase(Locale.ROOT);
        String userMessage;

        if (containsAny(normalized, "enametoolong", "file name too long", "filename too long")) {
            userMessage = "文件名或路径过长，请缩短导出模板中的标题、作者或标签后重试";
        } else if (containsAny(normalized, "enospc", "no space left")) {
            userMessage = "存储空间不足，请清理空间后重试";
        } else if (containsAny(normalized, "eacces", "permission denied", "operation not permitted")) {
            userMessage = "没有写入权限，请更换导出目录或重新授权";
        } else if (containsAny(normalized, "erofs", "read-only file system", "read only file system")) {
            userMessage = "目标目录不可写，请更换导出目录";
        } else if (containsAny(normalized, "enotdir", "not a directory")) {
            userMessage = "目标路径中有一段不是目录，请检查导出路径";
        } else if (containsAny(normalized, "eisdir", "is a directory")) {
            userMessage = "目标路径指向文件夹，请检查导出文件名";
        } else if (containsAny(normalized, "enoent", "no such file", "无法创建目录")) {
            userMessage = "目标路径不可用，请重新选择导出目录";
        } else if (!rawMessage.isEmpty()) {
            userMessage = "导出失败：" + rawMessage;
        } else {
            userMessage = "导出失败：未知错误";
        }

        String path = job != null && job.displayPath != null ? job.displayPath : "";
        String title = job != null && job.chapterTitle != null ? job.chapterTitle : "";
        String debugMessage = (job == null ? "Export" : job.format.toUpperCase(Locale.ROOT))
            + " export failed: " + title
            + (path.isEmpty() ? "" : ", path=" + path)
            + (rawMessage.isEmpty() ? "" : ", error=" + rawMessage);
        return new ExportFailure(userMessage, debugMessage);
    }

    private static String findErrorMessage(Throwable error) {
        Throwable current = error;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && !message.trim().isEmpty()) {
                return message.trim();
            }
            current = current.getCause();
        }
        return "";
    }

    private static boolean containsAny(String value, String... needles) {
        for (String needle : needles) {
            if (value.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    interface ForegroundPublisher {
        void publish(Context context, ExportForegroundService.Snapshot snapshot);
    }

    interface WakeLockFactory {
        WakeLockHandle create();
    }

    interface WakeLockHandle {
        void setReferenceCounted(boolean value);

        void acquire();

        boolean isHeld();

        void release();
    }

    private static final class AndroidWakeLockHandle implements WakeLockHandle {
        private final PowerManager.WakeLock wakeLock;

        AndroidWakeLockHandle(PowerManager.WakeLock wakeLock) {
            this.wakeLock = wakeLock;
        }

        @Override
        public void setReferenceCounted(boolean value) {
            wakeLock.setReferenceCounted(value);
        }

        @Override
        public void acquire() {
            wakeLock.acquire();
        }

        @Override
        public boolean isHeld() {
            return wakeLock.isHeld();
        }

        @Override
        public void release() {
            wakeLock.release();
        }
    }

    static final class ExportVolume {
        final int start;
        final int end;
        final File file;
        final String targetName;
        final String displayPath;
        final File destination;
        final String overwriteTarget;

        ExportVolume(int start, int end, File file) {
            this(start, end, file, file.getName(), file.getAbsolutePath());
        }

        ExportVolume(int start, int end, File file, String targetName, String displayPath) {
            this(start, end, file, targetName, displayPath, null, null);
        }

        ExportVolume(int start, int end, File file, String targetName, String displayPath,
                     File destination, String overwriteTarget) {
            this.start = start;
            this.end = end;
            this.file = file;
            this.targetName = targetName;
            this.displayPath = displayPath;
            this.destination = destination;
            this.overwriteTarget = overwriteTarget;
        }
    }

    private static final class QueuedExportJob {
        final ExportJob job;
        final ExportPreflight preflight;
        final int notificationId;

        QueuedExportJob(ExportJob job, ExportPreflight preflight, int notificationId) {
            this.job = job;
            this.preflight = preflight;
            this.notificationId = notificationId;
        }
    }

    private static final class ExportFailure {
        final String userMessage;
        final String debugMessage;

        ExportFailure(String userMessage, String debugMessage) {
            this.userMessage = userMessage;
            this.debugMessage = debugMessage;
        }
    }

    static final class PdfOutputExistsException extends IOException {
        final JSONArray conflicts;

        PdfOutputExistsException(String message) {
            this(message, null);
        }

        PdfOutputExistsException(String message, JSONArray conflicts) {
            super(message);
            this.conflicts = conflicts;
        }
    }

    private static final class ChapterPreflight {
        final ExportChapter chapter;
        final List<PdfBoxExportWriter.ExportImageDescriptor> images;

        ChapterPreflight(ExportChapter chapter,
                         List<PdfBoxExportWriter.ExportImageDescriptor> images) {
            this.chapter = chapter;
            this.images = images;
        }
    }

    static final class ExportCancelledException extends IOException {
        ExportCancelledException() {
            super("导出已取消");
        }
    }

    private static final class ExportCancelledRuntimeException extends RuntimeException {
        ExportCancelledRuntimeException() {
            super("导出已取消");
        }
    }

    private static final class OutputReport {
        final long fileSize;
        final int pageCount;

        OutputReport(long fileSize, int pageCount) {
            this.fileSize = fileSize;
            this.pageCount = pageCount;
        }
    }

    private static final class ExportPreflight {
        final List<ChapterPreflight> chapters;
        final List<ExportVolume> volumes;
        final int totalPages;
        final long totalImageBytes;
        final long requiredBytes;
        final long preflightDurationNanos;

        ExportPreflight(List<ChapterPreflight> chapters, List<ExportVolume> volumes,
                        int totalPages, long totalImageBytes, long requiredBytes,
                        long preflightDurationNanos) {
            this.chapters = chapters;
            this.volumes = volumes;
            this.totalPages = totalPages;
            this.totalImageBytes = totalImageBytes;
            this.requiredBytes = requiredBytes;
            this.preflightDurationNanos = preflightDurationNanos;
        }
    }
}
