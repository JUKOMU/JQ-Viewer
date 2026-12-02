package io.github.jukomu.desktop.feature.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.jukomu.desktop.bridge.EventHub;
import io.github.jukomu.desktop.data.Database;
import io.github.jukomu.desktop.data.Paths;
import io.github.jukomu.desktop.feature.download.DownloadFiles;
import io.github.jukomu.desktop.feature.download.data.DownloadStore;
import io.github.jukomu.desktop.feature.download.data.StoredDownloadPage;
import io.github.jukomu.desktop.feature.files.FileReferences;
import io.github.jukomu.desktop.feature.localfile.data.LocalFileStore;
import io.github.jukomu.desktop.feature.localfile.model.ExportBatchResponse;
import io.github.jukomu.desktop.feature.localfile.model.ExportTargetRequest;
import io.github.jukomu.desktop.feature.localfile.model.ExportTaskRequest;
import io.github.jukomu.desktop.feature.localfile.model.ExportTaskResponse;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExportServiceTest {
    @Test
    void schedulesAcceptedTasksWhenLaterBatchTaskHasInvalidPath() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            fixture.addDownload("album-1", "chapter-2", 1);

            ExportBatchResponse batch = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "first.pdf", 0, false),
                    fixture.task("chapter-2", "../outside.pdf", 0, false)));

            ExportTaskResponse accepted = batch.tasks().get(0);
            ExportTaskResponse rejected = batch.tasks().get(1);
            assertTrue(accepted.accepted());
            assertFalse(rejected.accepted());
            assertEquals("internal", rejected.errorCode());
            assertEquals("completed", fixture.awaitTerminal(accepted.exportId()).status());
        }
    }

    @Test
    void retriesPersistedTargetNameWithoutRenormalizingIt() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            ExportTaskResponse completed = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "original.pdf", 0, false))).tasks().get(0);
            fixture.awaitTerminal(completed.exportId());

            String oldTarget = "series//book__name.pdf";
            String displayPath = fixture.output.resolve(oldTarget).toString();
            try (var taskUpdate = fixture.database.connection().prepareStatement(
                    "UPDATE export_tasks SET status='failed',phase='failed',target_name=?,display_path=? "
                        + "WHERE export_id=?")) {
                taskUpdate.setString(1, oldTarget);
                taskUpdate.setString(2, displayPath);
                taskUpdate.setString(3, completed.exportId());
                assertEquals(1, taskUpdate.executeUpdate());
            }
            try (var volumeUpdate = fixture.database.connection().prepareStatement(
                    "UPDATE export_task_volumes SET target_name=?,display_path=? WHERE export_id=?")) {
                volumeUpdate.setString(1, oldTarget);
                volumeUpdate.setString(2, displayPath);
                volumeUpdate.setString(3, completed.exportId());
                assertEquals(1, volumeUpdate.executeUpdate());
            }

            assertEquals("queued", fixture.service.retry(completed.exportId(), List.of()).status());
            assertEquals("completed", fixture.awaitTerminal(completed.exportId()).status());
            assertTrue(Files.isRegularFile(fixture.output.resolve("series/book__name.pdf")));
        }
    }

    @Test
    void reportsEveryConflictAndNeverReplacesANewUnconfirmedVolume() throws Exception {
        TrackingWriter writer = new TrackingWriter() {
            private int volume;

            @Override
            public void write(List<Path> images, Path temporaryFile, boolean useOriginal,
                              double compressionRatio, Progress progress) throws Exception {
                if (++volume == 2) {
                    Files.writeString(temporaryFile.resolveSibling("book_002-002.pdf"), "arrived during writing");
                }
                super.write(images, temporaryFile, useOriginal, compressionRatio, progress);
            }
        };
        try (Fixture fixture = fixture(writer)) {
            fixture.addDownload("album-1", "chapter-1", 3);
            Path first = fixture.output.resolve("book_001-001.pdf");
            Path second = fixture.output.resolve("book_002-002.pdf");
            Path third = fixture.output.resolve("book_003-003.pdf");
            Files.writeString(first, "old first");
            Files.writeString(third, "old third");

            ExportTaskResponse conflict = fixture.service.submit(List.of(
                fixture.task("chapter-1", "book.pdf", 1, false))).tasks().get(0);
            assertEquals(List.of(1, 3), conflict.conflicts().stream()
                .map(ExportTaskResponse.OverwriteConflict::volumeIndex).toList());
            List<String> approved = conflict.conflicts().stream()
                .map(ExportTaskResponse.OverwriteConflict::target).toList();
            var request = new ExportTaskRequest("pdf", "chapter", "album-1", "Album", "", "", false,
                "chapter-1", "Chapter 1", null,
                new ExportTargetRequest(FileReferences.folderRef(fixture.output), "book.pdf"),
                fixture.output.resolve("book.pdf").toString(), true, 1D, 1, approved, true, false);

            Files.writeString(second, "arrived before confirmation was submitted");
            ExportTaskResponse newConflict = fixture.service.submit(List.of(request)).tasks().get(0);
            assertFalse(newConflict.accepted());
            assertEquals(List.of(2), newConflict.conflicts().stream()
                .map(ExportTaskResponse.OverwriteConflict::volumeIndex).toList());
            assertEquals("arrived before confirmation was submitted", Files.readString(second));
            assertEquals("old first", Files.readString(first));
            Files.delete(second);

            ExportTaskResponse accepted = fixture.service.submit(List.of(request)).tasks().get(0);
            ExportTaskResponse terminal = fixture.awaitTerminal(accepted.exportId());
            assertEquals("partial", terminal.status());
            assertEquals("PDF_OUTPUT_EXISTS", terminal.errorCode());
            assertEquals(1, pageCount(first));
            assertEquals("arrived during writing", Files.readString(second));
            assertEquals("old third", Files.readString(third));
            assertTrue(Files.isRegularFile(fixture.files.chapterDirectory("album-1/chapter-1").resolve("001.png")));
        }
    }

    @Test
    void exportSnapshotsUseDownloadMetadataForEveryFormatAndRejectIncompleteMetadata() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            fixture.database.connection().createStatement().executeUpdate(
                "UPDATE download_tasks SET authors_json='[\"Alice\",\"Bob\"]',chapter_sort_order=7");
            for (String format : List.of("pdf", "cbz", "zip")) {
                ExportTaskRequest request = new ExportTaskRequest(format, "chapter", "album-1",
                    "Wrong album", "wrong-cover", "Wrong author", true, "chapter-1", "Wrong chapter", null,
                    new ExportTargetRequest(FileReferences.folderRef(fixture.output), "metadata." + format),
                    fixture.output.resolve("metadata." + format).toString(), true, 1D, 0, List.of());
                ExportTaskResponse accepted = fixture.service.submit(List.of(request)).tasks().get(0);
                assertTrue(accepted.accepted());
                assertEquals("Album", accepted.albumTitle());
                assertEquals("Alice、Bob", accepted.authors());
                assertEquals("Chapter 1", accepted.displayTitle());
                assertEquals(7, fixture.store.chapters(accepted.exportId()).get(0).sortOrder());
                assertEquals("completed", fixture.awaitTerminal(accepted.exportId()).status());
            }
            fixture.service.setMetadataResolver(task -> { throw new IllegalStateException("metadata unavailable"); });
            int before = fixture.service.getTasks(null, null, null, 100).tasks().size();
            ExportTaskResponse rejected = fixture.service.submit(List.of(fixture.task("chapter-1", "rejected.pdf", 0, false))).tasks().get(0);
            assertFalse(rejected.accepted());
            assertEquals("DOWNLOAD_METADATA_INCOMPLETE", rejected.errorCode());
            assertEquals(before, fixture.service.getTasks(null, null, null, 100).tasks().size());
        }
    }

    @Test
    void pdfBoxWriterCreatesReadableCompressedPdf() throws Exception {
        Path root = Files.createTempDirectory("jq-viewer-pdf-writer-");
        Path image = root.resolve("page.png");
        BufferedImage source = new BufferedImage(40, 60, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, Color.BLUE.getRGB());
        ImageIO.write(source, "png", image.toFile());
        Path output = root.resolve("volume.tmp.pdf");
        AtomicInteger progress = new AtomicInteger();

        new PdfBoxVolumeWriter().write(List.of(image), output, false, 0.6D,
                progress::set);

        assertEquals(1, progress.get());
        assertEquals(1, pageCount(output));
        try (PDDocument document = Loader.loadPDF(output.toFile())) {
            assertEquals(24F, document.getPage(0).getMediaBox().getWidth(), 0.01F);
            assertEquals(36F, document.getPage(0).getMediaBox().getHeight(), 0.01F);
        }
    }

    @Test
    void exportsSplitVolumesSeriallyRegistersFilesAndPreservesOutputsOnHistoryDelete()
            throws Exception {
        TrackingWriter writer = new TrackingWriter();
        try (Fixture fixture = fixture(writer)) {
            fixture.addDownload("album-1", "chapter-1", 3);
            fixture.addDownload("album-1", "chapter-2", 1);

            ExportBatchResponse submitted = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "first.pdf", 2, false),
                    fixture.task("chapter-2", "second.pdf", 0, false)
            ));
            assertTrue(submitted.tasks().stream().allMatch(ExportTaskResponse::accepted));
            long firstRevision = submitted.tasks().get(0).snapshotRevision();

            ExportTaskResponse first = fixture.awaitTerminal(submitted.tasks().get(0).exportId());
            ExportTaskResponse second = fixture.awaitTerminal(submitted.tasks().get(1).exportId());
            assertEquals("completed", first.status());
            assertEquals("completed", second.status());
            assertEquals(3, first.currentPage());
            assertEquals(2, first.totalVolumes());
            assertTrue(first.snapshotRevision() > firstRevision);
            assertEquals(1, writer.maxConcurrent.get());

            Path firstVolume = fixture.output.resolve("first_001-002.pdf");
            Path secondVolume = fixture.output.resolve("first_003-003.pdf");
            assertEquals(2, pageCount(firstVolume));
            assertEquals(1, pageCount(secondVolume));
            assertEquals(3, new LocalFileStore(fixture.database).listAll().size());
            assertNotNull(first.outputFileRef());

            assertTrue(fixture.service.deleteTask(first.exportId()));
            assertTrue(Files.isRegularFile(firstVolume));
            assertTrue(Files.isRegularFile(secondVolume));
            assertEquals("completed", second.status());

            ExportBatchResponse conflict = fixture.service.submit(List.of(
                    fixture.task("chapter-2", "second.pdf", 0, false)));
            assertFalse(conflict.tasks().get(0).accepted());
            assertEquals("PDF_OUTPUT_EXISTS", conflict.tasks().get(0).errorCode());
        }
    }

    @Test
    void targetCreatedAfterPreflightIsNotOverwritten() throws Exception {
        TrackingWriter writer = new TrackingWriter() {
            @Override
            public void write(List<Path> images, Path temporaryFile, boolean useOriginal,
                              double compressionRatio, Progress progress) throws Exception {
                super.write(images, temporaryFile, useOriginal, compressionRatio, progress);
                Files.writeString(temporaryFile.getParent().resolve("raced.pdf"), "external-file");
            }
        };
        try (Fixture fixture = fixture(writer)) {
            fixture.addDownload("album-1", "chapter-1", 1);
            ExportTaskResponse submitted = fixture.service.submit(List.of(
                fixture.task("chapter-1", "raced.pdf", 0, false))).tasks().get(0);
            assertTrue(submitted.accepted());
            ExportTaskResponse failed = fixture.awaitTerminal(submitted.exportId());
            assertEquals("failed", failed.status());
            assertEquals("PDF_OUTPUT_EXISTS", failed.errorCode());
            assertEquals("external-file", Files.readString(fixture.output.resolve("raced.pdf")));
            assertTrue(new LocalFileStore(fixture.database).listAll().isEmpty());
        }
    }

    @Test
    void cancellationAfterOneVolumeProducesPartialAndCleansIncompleteArtifacts() throws Exception {
        BlockingSecondVolumeWriter writer = new BlockingSecondVolumeWriter();
        try (Fixture fixture = fixture(writer)) {
            fixture.addDownload("album-1", "chapter-1", 2);
            Path sourceImage = fixture.files.chapterDirectory("album-1/chapter-1").resolve("001.png");
            ExportTaskResponse queued = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "cancel.pdf", 1, false, true, false))).tasks().get(0);

            assertTrue(writer.secondVolume.await(5, TimeUnit.SECONDS));
            ExportTaskResponse cancelling = fixture.service.cancel(queued.exportId());
            assertEquals("cancelling", cancelling.status());
            ExportTaskResponse terminal = fixture.awaitTerminal(queued.exportId());

            assertEquals("partial", terminal.status());
            assertEquals("CANCELLED", terminal.errorCode());
            assertTrue(Files.isRegularFile(fixture.output.resolve("cancel_001-001.pdf")));
            assertFalse(Files.exists(fixture.output.resolve("cancel_002-002.pdf")));
            assertTrue(Files.isRegularFile(sourceImage));
            assertTrue(fixture.store.volumes(queued.exportId()).stream()
                    .map(ExportStore.Volume::tempPath)
                    .noneMatch(path -> Files.exists(Path.of(path))));
        }
    }

    @Test
    void failureAfterOneVolumeCanRetryWithExplicitOverwrite() throws Exception {
        FailSecondVolumeOnceWriter writer = new FailSecondVolumeOnceWriter();
        try (Fixture fixture = fixture(writer)) {
            fixture.addDownload("album-1", "chapter-1", 2);
            String longName = "长标题🍀".repeat(73) + ".pdf";
            ExportTaskResponse queued = fixture.service.submit(List.of(
                    fixture.task("chapter-1", longName, 1, false, true, true))).tasks().get(0);
            ExportTaskResponse partial = fixture.awaitTerminal(queued.exportId());

            assertEquals("partial", partial.status());
            assertEquals("TEST_WRITE_FAILED", partial.errorCode());
            List<String> volumeNames = fixture.store.volumes(queued.exportId()).stream()
                .map(ExportStore.Volume::targetName).toList();
            assertTrue(volumeNames.get(0).endsWith("_001-001.pdf"));
            assertTrue(volumeNames.get(1).endsWith("_002-002.pdf"));
            fixture.addDownload("album-1", "chapter-1", 2);
            ExportTaskResponse conflict = fixture.service.retry(queued.exportId(), List.of());
            assertEquals(List.of(1), conflict.conflicts().stream()
                    .map(ExportTaskResponse.OverwriteConflict::volumeIndex).toList());
            ExportTaskResponse retried = fixture.service.retry(queued.exportId(), conflict.conflicts().stream()
                    .map(ExportTaskResponse.OverwriteConflict::target).toList());
            assertEquals("queued", retried.status());
            ExportTaskResponse completed = fixture.awaitTerminal(queued.exportId());

            assertEquals("completed", completed.status());
            assertEquals(2, completed.currentPage());
            assertEquals(1, pageCount(fixture.output.resolve(volumeNames.get(0))));
            assertEquals(1, pageCount(fixture.output.resolve(volumeNames.get(1))));
            assertFalse(Files.exists(fixture.files.chapterDirectory("album-1/chapter-1")));
        }
    }

    @Test
    void firstVolumeFailureProducesFailedTask() throws Exception {
        PdfVolumeWriter writer = (images, temporaryFile, useOriginal, compressionRatio, progress) -> {
            throw new Exception("TEST_WRITE_FAILED: 模拟首卷写入失败");
        };
        try (Fixture fixture = fixture(writer)) {
            fixture.addDownload("album-1", "chapter-1", 1);
            ExportTaskResponse queued = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "failed.pdf", 0, false))).tasks().get(0);

            ExportTaskResponse failed = fixture.awaitTerminal(queued.exportId());

            assertEquals("failed", failed.status());
            assertEquals("TEST_WRITE_FAILED", failed.errorCode());
            assertFalse(Files.exists(fixture.output.resolve("failed.pdf")));
        }
    }

    @Test
    void mergesPersistedChaptersIntoOneMultiChapterLibraryFile() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 2);
            fixture.addDownload("album-1", "chapter-2", 1);
            ExportTaskResponse queued = fixture.service.submit(List.of(
                    fixture.mergedTask("merged.pdf"))).tasks().get(0);

            ExportTaskResponse completed = fixture.awaitTerminal(queued.exportId());

            assertEquals("completed", completed.status());
            assertEquals(3, pageCount(fixture.output.resolve("merged.pdf")));
            var libraryFile = new LocalFileStore(fixture.database).listAll().get(0);
            assertEquals("pdf", libraryFile.format());
            assertEquals("multi_chapter", libraryFile.chapterLinkStatus());
            assertEquals(2, libraryFile.chapters().size());
            assertEquals("chapter-1", libraryFile.chapters().get(0).chapterId());
            assertEquals(1, libraryFile.chapters().get(0).startPage());
            assertEquals(2, libraryFile.chapters().get(0).endPage());
            assertEquals("chapter-2", libraryFile.chapters().get(1).chapterId());
            assertEquals(3, libraryFile.chapters().get(1).startPage());
            assertEquals(3, libraryFile.chapters().get(1).endPage());
        }
    }

    @Test
    void successfulExportDeletesSourceFilesAndRetainsTheDownloadEntryWhenRequested() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            Path sourceImage = fixture.files.chapterDirectory("album-1/chapter-1").resolve("001.png");
            ExportTaskResponse queued = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "retained.pdf", 0, false, true, true))).tasks().get(0);

            ExportTaskResponse completed = fixture.awaitTerminal(queued.exportId());

            assertEquals("completed", completed.status());
            assertTrue(completed.deleteSourceAfterExport());
            assertTrue(completed.retainDownloadEntry());
            long cleanupDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (Files.exists(sourceImage) && System.nanoTime() < cleanupDeadline) {
                Thread.sleep(10);
            }
            assertFalse(Files.exists(sourceImage));
            assertNotNull(fixture.downloads.findTask("album-1", "chapter-1"));
            assertNotNull(fixture.store.findRetainedExportForChapter("album-1", "chapter-1"));
            assertTrue(fixture.store.isSourceDeletedAfterExport("album-1", "chapter-1"));
            fixture.store.updateProgress(queued.exportId(), "completed", "completed",
                    completed.currentPage(), completed.totalPages(), completed.currentVolume(),
                    completed.totalVolumes(), "SOURCE_CLEANUP_FAILED", "原下载文件清理失败");
            assertTrue(fixture.store.isSourceDeletedAfterExport("album-1", "chapter-1"));
        }
    }

    @Test
    void failedExportDoesNotHidePreviouslyCleanedUpRetainedDownload() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            var first = fixture.service.submit(List.of(
                fixture.task("chapter-1", "first.pdf", 0, false, true, true))).tasks().get(0);
            fixture.awaitTerminal(first.exportId());
            var failed = fixture.service.submit(List.of(
                fixture.task("chapter-1", "missing-source.pdf", 0, false, true, true))).tasks().get(0);

            assertEquals("failed", failed.status());
            try (var statement = fixture.database.connection().prepareStatement(
                "UPDATE export_tasks SET updated_at=(SELECT updated_at+1 FROM export_tasks WHERE export_id=?) WHERE export_id=?")) {
                statement.setString(1, first.exportId());
                statement.setString(2, failed.exportId());
                assertEquals(1, statement.executeUpdate());
            }
            assertTrue(fixture.store.isSourceDeletedAfterExport("album-1", "chapter-1"));
            assertEquals(first.exportId(), fixture.store.findRetainedExportForChapter("album-1", "chapter-1").exportId());
        }
    }

    @Test
    void retainedExportLookupFallsBackWhenLatestExportIsMissingAVolume() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 2);
            ExportTaskResponse earlier = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "earlier.pdf", 1, false, true, true)))
                    .tasks().get(0);
            assertEquals("completed", fixture.awaitTerminal(earlier.exportId()).status());

            fixture.addDownload("album-1", "chapter-1", 2);
            ExportTaskResponse latest = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "latest.pdf", 1, false, true, true)))
                    .tasks().get(0);
            assertEquals("completed", fixture.awaitTerminal(latest.exportId()).status());
            String missingVolumeRef = fixture.store.volumes(latest.exportId()).get(1).outputFileRef();
            try (var statement = fixture.database.connection().prepareStatement(
                    "UPDATE local_files SET availability='missing' WHERE file_ref=?")) {
                statement.setString(1, missingVolumeRef);
                assertEquals(1, statement.executeUpdate());
            }

            var retained = fixture.store.findRetainedExportsForChapter("album-1", "chapter-1");

            assertEquals(2, retained.size());
            assertTrue(retained.stream().allMatch(volume -> earlier.exportId().equals(volume.exportId())));
        }
    }

    @Test
    void exportsAndRegistersCbzAndMergedZipWithoutChangingImageBytes() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 2);
            fixture.addDownload("album-1", "chapter-2", 1);
            byte[] firstSource = Files.readAllBytes(fixture.files.chapterDirectory("album-1/chapter-1")
                    .resolve("001.png"));

            ExportTaskResponse cbzTask = fixture.service.submit(List.of(
                    fixture.task("cbz", "chapter-1", "first.cbz", 1, false))).tasks().get(0);
            assertEquals("completed", fixture.awaitTerminal(cbzTask.exportId()).status());
            ExportTaskResponse zipTask = fixture.service.submit(List.of(
                    fixture.mergedTask("zip", "merged.zip", true, true))).tasks().get(0);

            assertEquals("completed", fixture.awaitTerminal(zipTask.exportId()).status());
            assertTrue(Files.isRegularFile(fixture.files.chapterDirectory("album-1/chapter-1")
                    .resolve("001.png")));
            assertTrue(Files.isRegularFile(fixture.files.chapterDirectory("album-1/chapter-2")
                    .resolve("001.png")));
            try (ZipFile firstVolume = new ZipFile(
                    fixture.output.resolve("first_001-001.cbz").toFile())) {
                ZipEntry image = firstVolume.getEntry("0001.png");
                assertEquals(ZipEntry.STORED, image.getMethod());
                assertArrayEquals(firstSource, firstVolume.getInputStream(image).readAllBytes());
                assertNotNull(firstVolume.getEntry("ComicInfo.xml"));
            }
            try (ZipFile merged = new ZipFile(fixture.output.resolve("merged.zip").toFile())) {
                assertNotNull(merged.getEntry("001_Chapter 1/0001.png"));
                assertNotNull(merged.getEntry("001_Chapter 1/0002.png"));
                assertNotNull(merged.getEntry("002_Chapter 2/0001.png"));
                assertNull(merged.getEntry("ComicInfo.xml"));
            }

            var files = new LocalFileStore(fixture.database).listAll();
            assertEquals(3, files.size());
            assertEquals(2, files.stream().filter(file -> "cbz".equals(file.format())).count());
            assertEquals(1, files.stream().filter(file -> "zip".equals(file.format())).count());
            assertEquals(2, files.stream().filter(file -> "zip".equals(file.format()))
                    .findFirst().orElseThrow().chapters().size());

            ExportTaskResponse conflict = fixture.service.submit(List.of(
                    fixture.task("cbz", "chapter-1", "first.cbz", 1, false))).tasks().get(0);
            assertFalse(conflict.accepted());
            assertEquals("CBZ_OUTPUT_EXISTS", conflict.errorCode());

            ExportTaskResponse retryConflict = fixture.service.retry(cbzTask.exportId(), List.of());
            assertEquals("queued", fixture.service.retry(cbzTask.exportId(), retryConflict.conflicts().stream()
                    .map(ExportTaskResponse.OverwriteConflict::target).toList()).status());
            assertEquals("completed", fixture.awaitTerminal(cbzTask.exportId()).status());
            try (ZipFile retried = new ZipFile(
                    fixture.output.resolve("first_001-001.cbz").toFile())) {
                assertArrayEquals(firstSource,
                        retried.getInputStream(retried.getEntry("0001.png")).readAllBytes());
            }
        }
    }

    @Test
    void startupMarksActiveTaskInterruptedAndRemovesKnownTemporaryFile() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter(), new HoldingExecutorService())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            ExportTaskResponse queued = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "interrupted.pdf", 0, false))).tasks().get(0);
            Path temporary = Path.of(fixture.store.volumes(queued.exportId()).get(0).tempPath());
            Files.writeString(temporary, "partial");

            fixture.service.reconcileOnStartup();

            assertEquals("interrupted", fixture.service.getTask(queued.exportId()).status());
            assertEquals("interrupted", fixture.store.volumes(queued.exportId()).get(0).status());
            assertFalse(Files.exists(temporary));
        }
    }

    @Test
    void cancellingQueuedTaskMarksItsVolumesCancelled() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter(), new HoldingExecutorService())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            ExportTaskResponse queued = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "queued-cancel.pdf", 0, false))).tasks().get(0);

            ExportTaskResponse cancelled = fixture.service.cancel(queued.exportId());

            assertEquals("cancelled", cancelled.status());
            assertEquals("cancelled", fixture.store.volumes(queued.exportId()).get(0).status());
        }
    }

    @Test
    void runningProgressCannotOverwriteCancellingStatus() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter(), new HoldingExecutorService())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            ExportTaskResponse queued = fixture.service.submit(List.of(
                    fixture.task("chapter-1", "cancel-race.pdf", 0, false))).tasks().get(0);
            assertNotNull(fixture.store.claim(queued.exportId()));
            ExportTaskResponse cancelling = fixture.store.requestCancel(queued.exportId());

            ExportTaskResponse afterProgress = fixture.store.updateProgress(
                    queued.exportId(), "running", "writing", 1, 1, 1, 1, null, null);

            assertEquals("cancelling", afterProgress.status());
            assertEquals("cancelling", afterProgress.phase());
            assertEquals(cancelling.snapshotRevision(), afterProgress.snapshotRevision());
        }
    }

    @Test
    void cleanupRejectsOutputsInsideTheSourceDirectory() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            Path source = fixture.files.chapterDirectory("album-1/chapter-1");
            var request = new ExportTaskRequest("pdf", "chapter", "album-1", "Album", "", "", false,
                "chapter-1", "Chapter 1", null,
                new ExportTargetRequest(FileReferences.folderRef(source), "nested/book.pdf"),
                source.resolve("nested/book.pdf").toString(), true, 1D, 0, List.of(), true, true);

            var result = fixture.service.submit(List.of(request)).tasks().get(0);

            assertFalse(result.accepted());
            assertTrue(result.errorMessage().contains("原图目录"));
            assertTrue(Files.isRegularFile(source.resolve("001.png")));
            assertFalse(Files.exists(source.resolve("nested/book.pdf")));
        }
    }

    @Test
    void removingAUniqueRetainedSourceIsRejectedAndDeletingAVolumePreservesTheEntry() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 2);
            var queued = fixture.service.submit(List.of(
                fixture.task("chapter-1", "protected.pdf", 1, false, true, true))).tasks().get(0);
            fixture.awaitTerminal(queued.exportId());
            var library = new LocalFileStore(fixture.database);
            var management = fixture.management();
            var volume = fixture.store.findRetainedExportsForChapter("album-1", "chapter-1").get(0);

            var error = org.junit.jupiter.api.Assertions.assertThrows(
                io.github.jukomu.desktop.bridge.ApiException.class,
                () -> management.removeFromLibrary(volume.fileId()));
            assertEquals("conflict", error.code());
            assertTrue(Files.exists(FileReferences.parseFile(volume.fileRef())));
            assertEquals(2, library.listAll().size());

            management.deleteFile(volume.fileId());

            assertFalse(library.hasRetainedExportForChapter("album-1", "chapter-1"));
            assertTrue(fixture.store.findRetainedExportsForChapter("album-1", "chapter-1").isEmpty());
            assertNotNull(fixture.downloads.findTask("album-1", "chapter-1"));
            var candidates = fixture.store.retainedExportCandidates("album-1", "chapter-1");
            assertEquals(2, candidates.size());
            assertEquals("missing", candidates.get(0).availability());
            assertNull(candidates.get(0).fileId());
            assertEquals(1, candidates.get(0).startPage());
            assertEquals(1, candidates.get(0).pageCount());
            org.junit.jupiter.api.Assertions.assertThrows(
                io.github.jukomu.desktop.bridge.ApiException.class,
                () -> fixture.service.deleteTask(queued.exportId()));
        }
    }

    @Test
    void removingOneRetainedExportPreservesAnotherCompleteExport() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            var first = fixture.service.submit(List.of(
                fixture.task("chapter-1", "first.pdf", 0, false, true, true))).tasks().get(0);
            fixture.awaitTerminal(first.exportId());
            var old = fixture.store.findRetainedExportForChapter("album-1", "chapter-1");
            fixture.addDownload("album-1", "chapter-1", 1);
            var second = fixture.service.submit(List.of(
                fixture.task("chapter-1", "second.pdf", 0, false, true, true))).tasks().get(0);
            fixture.awaitTerminal(second.exportId());

            assertTrue(fixture.management().removeFromLibrary(old.fileId()).success());
            assertTrue(Files.exists(FileReferences.parseFile(old.fileRef())));
            assertEquals(second.exportId(), fixture.store.findRetainedExportForChapter("album-1", "chapter-1").exportId());
            assertNotNull(fixture.downloads.findTask("album-1", "chapter-1"));
        }
    }

    @Test
    void deletingARetainedFilePreservesRestoredOriginalImages() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            var queued = fixture.service.submit(List.of(
                fixture.task("chapter-1", "originals.pdf", 0, false, true, true))).tasks().get(0);
            fixture.awaitTerminal(queued.exportId());
            var retained = fixture.store.findRetainedExportForChapter("album-1", "chapter-1");
            fixture.addDownload("album-1", "chapter-1", 1);

            fixture.management().deleteFile(retained.fileId());

            assertNotNull(fixture.downloads.findTask("album-1", "chapter-1"));
            assertTrue(Files.isRegularFile(fixture.files.chapterDirectory("album-1/chapter-1").resolve("001.png")));
        }
    }

    @Test
    void startupRecoversRegisteredOutputsWithoutReadingDeletedSourceImages() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            var queued = fixture.service.submit(List.of(
                fixture.task("chapter-1", "recover.pdf", 0, false, true, true))).tasks().get(0);
            var completed = fixture.awaitTerminal(queued.exportId());
            // 模拟成品和清理结果已落盘，任务最终完成状态尚未落盘就退出。
            try (var statement = fixture.database.connection().prepareStatement(
                "UPDATE export_tasks SET status='running',phase='writing' WHERE export_id=?")) {
                statement.setString(1, queued.exportId());
                assertEquals(1, statement.executeUpdate());
            }
            assertEquals(1, fixture.store.sourceCleanupCandidates().size());
            fixture.service.reconcileOnStartup();

            assertEquals("completed", fixture.store.find(queued.exportId()).status());
            assertNull(fixture.store.find(queued.exportId()).errorCode());
            assertTrue(fixture.store.isSourceDeletedAfterExport("album-1", "chapter-1"));
            assertNotNull(fixture.store.findRetainedExportForChapter("album-1", "chapter-1"));
            assertFalse(Files.exists(fixture.files.chapterDirectory("album-1/chapter-1")));
            assertEquals(completed.totalPages(), pageCount(fixture.output.resolve("recover.pdf")));
        }
    }

    @Test
    void startupRecoveryDoesNotDeleteANewerDownload() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            var queued = fixture.service.submit(List.of(
                fixture.task("chapter-1", "older.pdf", 0, false, true, true))).tasks().get(0);
            fixture.awaitTerminal(queued.exportId());
            fixture.addDownload("album-1", "chapter-1", 1);
            try (var statement = fixture.database.connection().prepareStatement(
                "UPDATE export_tasks SET status='running' WHERE export_id=?")) {
                statement.setString(1, queued.exportId());
                statement.executeUpdate();
            }

            fixture.service.reconcileOnStartup();

            assertTrue(Files.isRegularFile(fixture.files.chapterDirectory("album-1/chapter-1").resolve("001.png")));
            assertEquals("SOURCE_CLEANUP_FAILED", fixture.store.find(queued.exportId()).errorCode());
            assertNotNull(fixture.downloads.findTask("album-1", "chapter-1"));
        }
    }

    @Test
    void mergedSplitCandidatesKeepExactChapterRangesAfterDeletion() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            fixture.addDownload("album-1", "chapter-2", 2);
            var queued = fixture.service.submit(List.of(
                fixture.mergedTask("pdf", "merged.pdf", true, true, 2))).tasks().get(0);
            fixture.awaitTerminal(queued.exportId());
            var first = fixture.store.retainedExportCandidates("album-1", "chapter-1");
            var second = fixture.store.retainedExportCandidates("album-1", "chapter-2");
            assertEquals(1, first.size());
            assertEquals(1, first.get(0).startPage());
            assertEquals(1, first.get(0).pageCount());
            assertEquals(2, second.size());
            assertEquals(2, second.get(0).startPage());
            assertEquals(1, second.get(0).pageCount());
            assertEquals(1, second.get(1).startPage());
            fixture.management().deleteFile(first.get(0).fileId());
            assertNotNull(fixture.downloads.findTask("album-1", "chapter-1"));
            assertNotNull(fixture.downloads.findTask("album-1", "chapter-2"));
            assertEquals("missing", fixture.store.retainedExportCandidates("album-1", "chapter-2").get(0).availability());
            assertEquals("available", fixture.store.retainedExportCandidates("album-1", "chapter-2").get(1).availability());
        }
    }

    @Test
    void removalAndClearingRetainedEntriesKeepSharedExportAndDoNotResurrectRecords() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            fixture.addDownload("album-1", "chapter-2", 1);
            var queued = fixture.service.submit(List.of(
                fixture.mergedTask("pdf", "shared.pdf", true, true))).tasks().get(0);
            fixture.awaitTerminal(queued.exportId());
            try (var downloads = fixture.downloadService()) {
                downloads.removeRetainedDownload("album-1", "chapter-1");
                assertNull(fixture.downloads.findTask("album-1", "chapter-1"));
                assertNotNull(fixture.downloads.findTask("album-1", "chapter-2"));
                assertTrue(Files.isRegularFile(fixture.output.resolve("shared.pdf")));
                assertEquals(1, new LocalFileStore(fixture.database).listAll().size());
                downloads.clearDownloadTasks("completed");
            }
            try (var restarted = fixture.downloadService()) {
                assertTrue(restarted.getCompletedDownloadChapters("album-1").isEmpty());
                assertTrue(Files.isRegularFile(fixture.output.resolve("shared.pdf")));
                assertTrue(fixture.service.deleteTask(queued.exportId()));
            }
        }
    }

    @Test
    void keepingOriginalsExposesNoRetainedOperationAndDeletingDownloadKeepsExport() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            var queued = fixture.service.submit(List.of(
                fixture.task("chapter-1", "keep.pdf", 0, false))).tasks().get(0);
            fixture.awaitTerminal(queued.exportId());
            try (var downloads = fixture.downloadService()) {
                var task = downloads.getCompletedDownloadChapters("album-1").get(0);
                assertTrue(task.retainedExports().isEmpty());
                assertTrue(task.retainedExportCandidates().isEmpty());
                org.junit.jupiter.api.Assertions.assertThrows(
                    io.github.jukomu.desktop.bridge.ApiException.class,
                    () -> downloads.removeRetainedDownload("album-1", "chapter-1"));
                downloads.deleteDownloaded("album-1", "chapter-1");
                assertFalse(Files.exists(fixture.files.chapterDirectory("album-1/chapter-1")));
                assertTrue(Files.isRegularFile(fixture.output.resolve("keep.pdf")));
            }
        }
    }

    @Test
    void externalDeletionAndRestoredOriginalsUpdateRetainedIdentity() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            fixture.addDownload("album-1", "chapter-1", 1);
            var queued = fixture.service.submit(List.of(
                fixture.task("chapter-1", "external.pdf", 0, false, true, true))).tasks().get(0);
            fixture.awaitTerminal(queued.exportId());
            var file = fixture.store.findRetainedExportForChapter("album-1", "chapter-1");
            Files.delete(fixture.output.resolve("external.pdf"));
            fixture.management().refreshAvailability(List.of(file.fileId()));
            try (var downloads = fixture.downloadService()) {
                var missing = downloads.getCompletedDownloadChapters("album-1").get(0);
                assertTrue(missing.retainedExports().isEmpty());
                assertEquals("missing", missing.retainedExportCandidates().get(0).availability());
                fixture.store.invalidateSourceCleanup("album-1", "chapter-1");
                fixture.addDownload("album-1", "chapter-1", 1);
                assertTrue(downloads.getCompletedDownloadChapters("album-1").get(0).retainedExportCandidates().isEmpty());
                assertEquals(1, downloads.getDownloadedPhoto("album-1", "chapter-1").images().size());
            }
        }
    }

    @Test
    void deletingOrClearingOriginalsKeepsExportsInsideTheDownloadDirectory() throws Exception {
        try (Fixture fixture = fixture(new TrackingWriter())) {
            for (boolean clear : List.of(false, true)) {
                String chapterId = clear ? "chapter-2" : "chapter-1";
                fixture.addDownload("album-1", chapterId, 1);
                Path source = fixture.files.chapterDirectory("album-1/" + chapterId);
                String name = clear ? "clear.pdf" : "delete.pdf";
                var request = new ExportTaskRequest("pdf", "chapter", "album-1", "Album", "", "", false,
                    chapterId, "Chapter", null,
                    new ExportTargetRequest(FileReferences.folderRef(source), name),
                    source.resolve(name).toString(), true, 1D, 0, List.of());
                var queued = fixture.service.submit(List.of(request)).tasks().get(0);
                assertEquals("completed", fixture.awaitTerminal(queued.exportId()).status());
                try (var downloads = fixture.downloadService()) {
                    if (clear) downloads.clearDownloadTasks("completed");
                    else downloads.deleteDownloaded("album-1", chapterId);
                }
                assertNull(fixture.downloads.findTask("album-1", chapterId));
                assertFalse(Files.exists(source.resolve("001.png")));
                assertTrue(Files.isRegularFile(source.resolve(name)));
            }
        }
    }

    private static Fixture fixture(PdfVolumeWriter writer) throws Exception {
        return fixture(writer, Executors.newSingleThreadExecutor());
    }

    private static Fixture fixture(PdfVolumeWriter writer, ExecutorService executor) throws Exception {
        Path root = Files.createTempDirectory("jq-viewer-pdf-export-");
        Paths paths = new Paths(root.resolve("program"), root.resolve("home"), Map.of(), "Linux");
        paths.ensureDirectories();
        Path output = root.resolve("output");
        Files.createDirectories(output);
        Database database = new Database(paths);
        database.open();
        DownloadStore downloads = new DownloadStore(database);
        DownloadFiles files = new DownloadFiles(paths);
        EventHub events = new EventHub(new ObjectMapper());
        ExportStore store = new ExportStore(database);
        ExportService service = new ExportService(
                store, downloads, files, executor, events, writer);
        return new Fixture(paths, output, database, downloads, files, events, store, service, executor);
    }

    private static int pageCount(Path pdf) throws Exception {
        try (PDDocument document = Loader.loadPDF(pdf.toFile())) {
            return document.getNumberOfPages();
        }
    }

    private static void writePdf(Path target, int pages) throws Exception {
        Files.createDirectories(target.getParent());
        try (PDDocument document = new PDDocument()) {
            for (int index = 0; index < pages; index++) document.addPage(new PDPage());
            document.save(target.toFile());
        }
    }

    private static class TrackingWriter implements PdfVolumeWriter {
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger maxConcurrent = new AtomicInteger();

        @Override
        public void write(List<Path> images, Path temporaryFile, boolean useOriginal,
                          double compressionRatio, Progress progress) throws Exception {
            int now = active.incrementAndGet();
            maxConcurrent.accumulateAndGet(now, Math::max);
            try {
                writePdf(temporaryFile, images.size());
                for (int index = 1; index <= images.size(); index++) progress.pageWritten(index);
            } finally {
                active.decrementAndGet();
            }
        }
    }

    private static final class BlockingSecondVolumeWriter extends TrackingWriter {
        private final AtomicInteger calls = new AtomicInteger();
        private final CountDownLatch secondVolume = new CountDownLatch(1);

        @Override
        public void write(List<Path> images, Path temporaryFile, boolean useOriginal,
                          double compressionRatio, Progress progress) throws Exception {
            if (calls.incrementAndGet() == 1) {
                super.write(images, temporaryFile, useOriginal, compressionRatio, progress);
                return;
            }
            secondVolume.countDown();
            while (true) {
                progress.pageWritten(1);
                Thread.sleep(10);
            }
        }
    }

    private static final class FailSecondVolumeOnceWriter extends TrackingWriter {
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicBoolean failed = new AtomicBoolean();

        @Override
        public void write(List<Path> images, Path temporaryFile, boolean useOriginal,
                          double compressionRatio, Progress progress) throws Exception {
            int call = calls.incrementAndGet();
            if (call == 2 && failed.compareAndSet(false, true)) {
                throw new Exception("TEST_WRITE_FAILED: 模拟分卷写入失败");
            }
            super.write(images, temporaryFile, useOriginal, compressionRatio, progress);
        }
    }

    private static final class HoldingExecutorService extends AbstractExecutorService {
        private boolean shutdown;

        @Override
        public void shutdown() {
            shutdown = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown = true;
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean isTerminated() {
            return shutdown;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return shutdown;
        }

        @Override
        public void execute(Runnable command) {
            // Intentionally retain queued work to simulate a process exit before execution.
        }
    }

    private record Fixture(
            Paths paths,
            Path output,
            Database database,
            DownloadStore downloads,
            DownloadFiles files,
            EventHub events,
            ExportStore store,
            ExportService service,
            ExecutorService executor
    ) implements AutoCloseable {
        io.github.jukomu.desktop.feature.download.DownloadService downloadService() {
            return new io.github.jukomu.desktop.feature.download.DownloadService(
                downloads, files, store,
                (io.github.jukomu.jmcomic.api.client.JmClient) null,
                (io.github.jukomu.jmcomic.api.client.JmDownloadClient) null, Runnable::run, events);
        }

        io.github.jukomu.desktop.feature.localfile.management.LocalFileManagementService management() {
            return new io.github.jukomu.desktop.feature.localfile.management.LocalFileManagementService(
                new LocalFileStore(database), downloads, files,
                new io.github.jukomu.desktop.feature.files.FileService(paths),
                new io.github.jukomu.desktop.feature.pdf.render.PdfDocumentService(
                    new io.github.jukomu.desktop.feature.pdf.render.PdfPageCache(paths.cacheDirectory())),
                new io.github.jukomu.desktop.feature.cbz.CbzDocumentService());
        }

        void addDownload(String albumId, String chapterId, int pageCount) throws Exception {
            String taskId = albumId + "_" + chapterId;
            String relativeDirectory = files.relativeDirectory(albumId, chapterId);
            downloads.createOrResetTask(taskId, albumId, chapterId, "Album", "Chapter " + chapterId.substring(chapterId.lastIndexOf('-') + 1), "",
                    relativeDirectory, System.currentTimeMillis());
            List<StoredDownloadPage> pages = new java.util.ArrayList<>();
            long totalSize = 0;
            for (int index = 1; index <= pageCount; index++) {
                String filename = String.format("%03d.png", index);
                String relativePath = files.relativeImagePath(relativeDirectory, filename);
                Path imagePath = files.chapterDirectory(relativeDirectory).resolve(filename);
                Files.createDirectories(imagePath.getParent());
                BufferedImage image = new BufferedImage(20, 30, BufferedImage.TYPE_INT_RGB);
                image.setRGB(0, 0, Color.RED.getRGB());
                ImageIO.write(image, "png", imagePath.toFile());
                totalSize += Files.size(imagePath);
                pages.add(new StoredDownloadPage(taskId, index, chapterId, filename,
                        relativePath, "", "", "", false));
            }
            downloads.saveManifest(taskId, pageCount, "Alice", "[]", 1, false, pages);
            downloads.complete(taskId, pageCount, 1, totalSize, System.currentTimeMillis());
        }

        ExportTaskRequest task(
                String chapterId,
                String targetName,
                int splitPages,
                boolean allowOverwrite
        ) {
            return task("pdf", chapterId, targetName, splitPages, allowOverwrite, false, false);
        }

        ExportTaskRequest task(
                String chapterId,
                String targetName,
                int splitPages,
                boolean allowOverwrite,
                boolean deleteSourceAfterExport,
                boolean retainDownloadEntry
        ) {
            return task("pdf", chapterId, targetName, splitPages, allowOverwrite,
                    deleteSourceAfterExport, retainDownloadEntry);
        }

        ExportTaskRequest task(
                String format,
                String chapterId,
                String targetName,
                int splitPages,
                boolean allowOverwrite
        ) {
            return task(format, chapterId, targetName, splitPages, allowOverwrite, false, false);
        }

        ExportTaskRequest task(
                String format,
                String chapterId,
                String targetName,
                int splitPages,
                boolean allowOverwrite,
                boolean deleteSourceAfterExport,
                boolean retainDownloadEntry
        ) {
            return new ExportTaskRequest(
                    format, "chapter", "album-1", "Album", "", "Alice", false,
                    chapterId, "Chapter", null,
                    new ExportTargetRequest(FileReferences.folderRef(output), targetName),
                    output.resolve(targetName).toString(), true, 1D, splitPages, List.of(),
                    deleteSourceAfterExport, retainDownloadEntry);
        }

        ExportTaskRequest mergedTask(String targetName) {
            return mergedTask("pdf", targetName);
        }

        ExportTaskRequest mergedTask(String format, String targetName) {
            return mergedTask(format, targetName, false, false);
        }

        ExportTaskRequest mergedTask(String format, String targetName,
                                     boolean deleteSourceAfterExport, boolean retainDownloadEntry) {
            return mergedTask(format, targetName, deleteSourceAfterExport, retainDownloadEntry, 0);
        }

        ExportTaskRequest mergedTask(String format, String targetName,
                                     boolean deleteSourceAfterExport, boolean retainDownloadEntry, int splitPages) {
            return new ExportTaskRequest(
                    format, "merged", "album-1", "Album", "", "Alice", false,
                    null, "Album", List.of(
                    new io.github.jukomu.desktop.feature.localfile.model.ExportTaskChapterRequest(
                            "album-1", "chapter-1", "Chapter 1", 1),
                    new io.github.jukomu.desktop.feature.localfile.model.ExportTaskChapterRequest(
                            "album-1", "chapter-2", "Chapter 2", 2)),
                    new ExportTargetRequest(FileReferences.folderRef(output), targetName),
                    output.resolve(targetName).toString(), true, 1D, splitPages, List.of(),
                    deleteSourceAfterExport, retainDownloadEntry);
        }

        ExportTaskResponse awaitTerminal(String exportId) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            ExportTaskResponse current;
            do {
                current = service.getTask(exportId);
                if (ExportStore.isTerminal(current.status())) return current;
                Thread.sleep(10);
            } while (System.nanoTime() < deadline);
            throw new AssertionError("PDF 导出任务未结束: " + current.status());
        }

        @Override
        public void close() {
            service.close();
            executor.shutdownNow();
            events.close();
            database.close();
        }
    }
}
