package io.github.jukomu.feature.export;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import androidx.documentfile.provider.DocumentFile;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import io.github.jukomu.feature.download.data.DownloadStore;
import io.github.jukomu.feature.download.storage.FileStore;
import io.github.jukomu.feature.localfile.data.LocalFileStore;
import io.github.jukomu.feature.localfile.data.LocalFileRef;
import io.github.jukomu.feature.localfile.data.LocalFileRefResolver;
import io.github.jukomu.jmcomic.api.model.JmImage;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ExportServiceInstrumentedTest {

    private static final String ALBUM_ID = "900000001";
    private static final long EXPORT_TIMEOUT_MS = 10_000L;
    private static final long LARGE_EXPORT_TIMEOUT_MS = 90_000L;

    private Context context;
    private FileStore fileStore;
    private DownloadStore downloadStore;
    private File albumDirectory;
    private File outputDirectory;

    @Before
    public void setUp() throws IOException {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        fileStore = FileStore.getInstance();
        downloadStore = DownloadStore.getInstance(context);
        fileStore.init(context, downloadStore, false);
        albumDirectory = new File(fileStore.getBaseDir(), ALBUM_ID);
        outputDirectory = new File(context.getCacheDir(), "pdf-phase6-service");
        deleteRecursively(albumDirectory);
        deleteRecursively(outputDirectory);
        assertTrue(outputDirectory.mkdirs());
    }

    @After
    public void tearDown() throws IOException {
        deleteRecursively(albumDirectory);
        deleteRecursively(outputDirectory);
    }

    @Test
    public void exportsMergedChaptersInOrderAndSplitsByTotalPages() throws Exception {
        File chapterTwo = fileStore.ensureChapterDir(ALBUM_ID, "900000002");
        File chapterFive = fileStore.ensureChapterDir(ALBUM_ID, "900000005");
        File unselectedChapter = fileStore.ensureChapterDir(ALBUM_ID, "900000009");
        createImage(chapterTwo, "page-001.jpg", 10, 20, Color.RED);
        createImage(chapterTwo, "page-002.jpg", 20, 30, Color.GREEN);
        createImage(chapterFive, "page-001.jpg", 30, 40, Color.BLUE);
        createImage(chapterFive, "page-002.jpg", 40, 50, Color.YELLOW);
        createImage(unselectedChapter, "page-001.jpg", 50, 60, Color.MAGENTA);
        registerChapter("900000002", 2);
        registerChapter("900000005", 2);

        File output = new File(outputDirectory, "第2话+第5话.pdf");
        ExportService.ExportJob job = new ExportService.ExportJob();
        job.mode = "merged";
        job.albumId = ALBUM_ID;
        job.chapterTitle = "第2话+第5话";
        job.chapters = Arrays.asList(
            chapter("900000002", "第2话", 2),
            chapter("900000005", "第5话", 5)
        );
        job.targetFolderRef = LocalFileRef.createPathFolderRef(outputDirectory.getCanonicalPath());
        job.targetName = output.getName();
        job.displayPath = output.getAbsolutePath();
        job.useOriginal = true;
        job.compressionRatio = 1F;
        job.splitPages = 3;

        List<ExportService.ExportVolume> volumes =
            ExportService.buildVolumes(output, 4, job.splitPages);
        ExportService service = ExportService.getInstance(context);
        JSONObject submission = service.submitExport(Arrays.asList(job));
        String exportId = submission.getJSONArray("tasks").getJSONObject(0)
            .getString("exportId");
        waitForVolumes(volumes);

        JSONObject completed = waitForTaskTerminal(exportId, EXPORT_TIMEOUT_MS);
        assertEquals("completed", completed.optString("status"));
        assertFalse(output.exists());
        assertPdf(volumes.get(0).file, new int[][]{{10, 20}, {20, 30}, {30, 40}});
        assertPdf(volumes.get(1).file, new int[][]{{40, 50}});
        LocalFileStore store = LocalFileStore.getInstance(context);
        for (int index = 0; index < volumes.size(); index++) {
            JSONObject persisted = store.getExportVolume(exportId, index + 1);
            assertEquals("completed", persisted.optString("status"));
            assertNotNull(store.getFileByRef(persisted.getString("outputFileRef")));
        }
        for (ExportService.ExportVolume volume : volumes) {
            assertFalse(PdfBoxExportWriter.getTempFile(volume.file).exists());
            assertFalse(PdfBoxExportWriter.getWorkDirectory(volume.file).exists());
        }
    }

    @Test
    public void exportSnapshotsIgnoreSubmittedMetadataForEveryFormat() throws Exception {
        String chapterId = "900000080";
        File chapterDirectory = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
        createImage(chapterDirectory, "page-0001.jpg", 20, 30, Color.RED);
        registerChapter(chapterId, 1);
        downloadStore.updateTaskDetail(ALBUM_ID + "_" + chapterId, 1, "Alice",
            "[\"Alice\",\"Bob\"]", "[\"tag\"]", 7, false);
        ExportService service = ExportService.getInstance(context);
        for (String format : Arrays.asList("pdf", "cbz", "zip")) {
            ExportService.ExportJob job = new ExportService.ExportJob();
            job.format = format;
            job.mode = "chapter";
            job.albumId = ALBUM_ID;
            job.chapterId = chapterId;
            job.albumTitle = "Wrong album";
            job.chapterTitle = "Wrong chapter";
            job.authors = "Wrong author";
            job.targetFolderRef = LocalFileRef.createPathFolderRef(outputDirectory.getCanonicalPath());
            job.targetName = "metadata." + format;
            job.displayPath = new File(outputDirectory, job.targetName).getAbsolutePath();
            job.useOriginal = true;
            job.compressionRatio = 1F;
            JSONObject accepted = service.submitExport(Arrays.asList(job)).getJSONArray("tasks").getJSONObject(0);
            assertTrue(accepted.optBoolean("accepted"));
            assertEquals("测试漫画", accepted.optString("albumTitle"));
            assertEquals("Alice、Bob", accepted.optString("authors"));
            assertEquals("第" + chapterId + "话", job.chapterTitle);
            assertEquals("completed", waitForTaskTerminal(accepted.getString("exportId"), EXPORT_TIMEOUT_MS).optString("status"));
        }
    }

    @Test
    public void exportsAndRegistersCbzAndZipWithOriginalImageBytes() throws Exception {
        String firstChapterId = "8" + System.nanoTime();
        String secondChapterId = "7" + System.nanoTime();
        File firstChapter = fileStore.ensureChapterDir(ALBUM_ID, firstChapterId);
        File secondChapter = fileStore.ensureChapterDir(ALBUM_ID, secondChapterId);
        File firstImage = new File(firstChapter, "page-0001.jpg");
        File secondImage = new File(secondChapter, "page-0001.jpg");
        createImage(firstChapter, firstImage.getName(), 12, 18, Color.RED);
        createImage(secondChapter, secondImage.getName(), 20, 30, Color.BLUE);
        registerChapter(firstChapterId, 1);
        registerChapter(secondChapterId, 1);
        downloadStore.getWritableDatabase().execSQL("UPDATE download_tasks SET chapter_title=?,chapter_sort_order=? WHERE task_id=?",
            new Object[]{"第一话", 1, ALBUM_ID + "_" + firstChapterId});
        downloadStore.getWritableDatabase().execSQL("UPDATE download_tasks SET chapter_title=?,chapter_sort_order=? WHERE task_id=?",
            new Object[]{"第二话", 2, ALBUM_ID + "_" + secondChapterId});
        byte[] firstBytes = Files.readAllBytes(firstImage.toPath());

        File cbzOutput = new File(outputDirectory, "chapter.cbz");
        ExportService.ExportJob cbzJob = new ExportService.ExportJob();
        cbzJob.format = "cbz";
        cbzJob.mode = "chapter";
        cbzJob.albumId = ALBUM_ID;
        cbzJob.albumTitle = "测试漫画";
        cbzJob.authors = "测试作者";
        cbzJob.chapterId = firstChapterId;
        cbzJob.chapterTitle = "第一话";
        cbzJob.targetFolderRef = LocalFileRef.createPathFolderRef(outputDirectory.getCanonicalPath());
        cbzJob.targetName = cbzOutput.getName();
        cbzJob.displayPath = cbzOutput.getAbsolutePath();
        cbzJob.useOriginal = true;
        cbzJob.compressionRatio = 1F;

        ExportService service = ExportService.getInstance(context);
        JSONObject cbzSubmission = service.submitExport(Arrays.asList(cbzJob))
            .getJSONArray("tasks").getJSONObject(0);
        assertTrue(cbzSubmission.toString(), cbzSubmission.has("exportId"));
        String cbzId = cbzSubmission.getString("exportId");
        assertEquals("completed", waitForTaskTerminal(cbzId, EXPORT_TIMEOUT_MS)
            .optString("status"));
        try (ZipFile archive = new ZipFile(cbzOutput)) {
            ZipEntry image = archive.getEntry("0001.jpg");
            assertEquals(ZipEntry.STORED, image.getMethod());
            try (InputStream input = archive.getInputStream(image)) {
                assertArrayEquals(firstBytes, readAll(input));
            }
            assertNotNull(archive.getEntry("ComicInfo.xml"));
        }
        LocalFileStore store = LocalFileStore.getInstance(context);
        JSONObject cbzVolume = store.getExportVolume(cbzId, 1);
        JSONObject cbzFile = store.getFileByRef(cbzVolume.getString("outputFileRef"));
        assertEquals("cbz", cbzFile.optString("format"));
        assertEquals(1, cbzFile.getJSONArray("chapters").length());

        File zipOutput = new File(outputDirectory, "merged.zip");
        ExportService.ExportJob zipJob = new ExportService.ExportJob();
        zipJob.format = "zip";
        zipJob.mode = "merged";
        zipJob.albumId = ALBUM_ID;
        zipJob.albumTitle = "测试漫画";
        zipJob.authors = "测试作者";
        zipJob.chapterTitle = "第一话+第二话";
        zipJob.chapters = Arrays.asList(
            chapter(firstChapterId, "第一话", 1),
            chapter(secondChapterId, "第二话", 2)
        );
        zipJob.targetFolderRef = LocalFileRef.createPathFolderRef(outputDirectory.getCanonicalPath());
        zipJob.targetName = zipOutput.getName();
        zipJob.displayPath = zipOutput.getAbsolutePath();
        zipJob.useOriginal = true;
        zipJob.compressionRatio = 1F;

        JSONObject zipSubmission = service.submitExport(Arrays.asList(zipJob))
            .getJSONArray("tasks").getJSONObject(0);
        assertTrue(zipSubmission.toString(), zipSubmission.has("exportId"));
        String zipId = zipSubmission.getString("exportId");
        assertEquals("completed", waitForTaskTerminal(zipId, EXPORT_TIMEOUT_MS)
            .optString("status"));
        try (ZipFile archive = new ZipFile(zipOutput)) {
            assertNotNull(archive.getEntry("001_第一话/0001.jpg"));
            assertNotNull(archive.getEntry("002_第二话/0001.jpg"));
            assertNull(archive.getEntry("ComicInfo.xml"));
        }
        JSONObject zipVolume = store.getExportVolume(zipId, 1);
        JSONObject zipFile = store.getFileByRef(zipVolume.getString("outputFileRef"));
        assertEquals("zip", zipFile.optString("format"));
        assertEquals(2, zipFile.getJSONArray("chapters").length());
    }

    @Test
    public void existingPathOutputIsRejectedBeforePersistingAnExportTask() throws Exception {
        String chapterId = "9" + System.nanoTime();
        File chapterDirectory = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
        createImage(chapterDirectory, "page-0001.jpg", 20, 30, Color.RED);
        registerChapter(chapterId, 1);

        File output = new File(outputDirectory, "existing.pdf");
        assertTrue(output.createNewFile());
        ExportService.ExportJob job = new ExportService.ExportJob();
        job.mode = "chapter";
        job.albumId = ALBUM_ID;
        job.chapterId = chapterId;
        job.chapterTitle = "已存在文件";
        job.targetFolderRef = LocalFileRef.createPathFolderRef(outputDirectory.getCanonicalPath());
        job.targetName = output.getName();
        job.displayPath = output.getAbsolutePath();
        job.useOriginal = true;
        job.compressionRatio = 1F;

        JSONObject submission = ExportService.getInstance(context)
            .submitExport(Arrays.asList(job));
        JSONObject result = submission.getJSONArray("tasks").getJSONObject(0);

        assertFalse(result.optBoolean("accepted"));
        assertEquals("PDF_OUTPUT_EXISTS", result.getString("errorCode"));
        assertEquals(output.getAbsolutePath(), result.getString("displayPath"));
        assertFalse(result.has("exportId"));
    }

    @Test
    public void rejectsRenamedSafDirectoryWhenRequestedNameIsAbsent() throws Exception {
        android.net.Uri tree = android.provider.DocumentsContract.buildTreeDocumentUri(
            io.github.jukomu.bridge.FixtureDocumentsProvider.AUTHORITY, "root");
        DocumentFile parent = DocumentFile.fromTreeUri(context, tree);
        DocumentFile renamed = DocumentFile.fromSingleUri(context,
            android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, "series (1)"));
        IOException error = assertThrows(IOException.class,
            () -> ExportService.requireExactSafChild(context, parent, "series", renamed, "pdf"));
        assertTrue(error.getMessage().startsWith("PDF_OUTPUT_EXISTS:"));
    }

    @Test
    public void cleansOnlyEmptyCreatedSafDirectories() throws Exception {
        String authority = io.github.jukomu.bridge.FixtureDocumentsProvider.AUTHORITY;
        android.net.Uri tree = android.provider.DocumentsContract.buildTreeDocumentUri(authority, "root");
        for (String prefix : Arrays.asList("empty-dir-", "populated-dir-", "unreadable-dir-")) {
            String id = prefix + java.util.UUID.randomUUID();
            android.net.Uri uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id);
            DocumentFile directory = DocumentFile.fromSingleUri(context, uri);
            IOException failure = new IOException("目录名称不匹配");
            ExportService.cleanupCreatedSafDirectory(context, directory, failure);
            if (prefix.startsWith("unreadable")) {
                assertEquals(1, failure.getSuppressed().length);
            }
            assertEquals(!prefix.startsWith("empty"), directory.exists());
        }
    }

    @Test
    public void rejectsUnsafeSafReplacementWithoutDeletingTheDocument() {
        String authority = io.github.jukomu.bridge.FixtureDocumentsProvider.AUTHORITY;
        android.net.Uri tree = android.provider.DocumentsContract.buildTreeDocumentUri(authority, "root");
        android.net.Uri document = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, "existing-book");
        DocumentFile old = DocumentFile.fromSingleUri(context, document);
        assertTrue(old.exists());
        var volume = new ExportService.ExportVolume(0, 1, new File(outputDirectory, "candidate"),
            "book.pdf", "book.pdf", null, document.toString());
        var failure = assertThrows(io.github.jukomu.feature.localfile.LocalFileOperationException.class,
            () -> ExportService.publishSafReplacement(tree, volume, document, "pdf"));
        assertEquals("PDF_REPLACE_UNSUPPORTED", failure.code);
        assertTrue(old.exists());
    }

    @Test
    public void primarySafReplacementKeepsTheOldFileUntilCommit() throws Exception {
        File directory = Files.createTempDirectory(context.getExternalCacheDir().toPath(), "replace-")
            .toFile().getCanonicalFile();
        File target = new File(directory, "book.pdf");
        File candidate = new File(directory, "candidate");
        String folderId = "primary:" + android.os.Environment.getExternalStorageDirectory()
            .getCanonicalFile().toPath().relativize(directory.toPath());
        android.net.Uri tree = android.provider.DocumentsContract.buildTreeDocumentUri(
            "com.android.externalstorage.documents", folderId);
        android.net.Uri uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, folderId + "/book.pdf");
        var volume = new ExportService.ExportVolume(0, 1, candidate, "book.pdf", target.getPath(), target, uri.toString());
        try {
            Files.write(target.toPath(), new byte[]{1});
            var failure = assertThrows(io.github.jukomu.feature.localfile.LocalFileOperationException.class,
                () -> ExportService.publishSafReplacement(tree, volume, uri, "pdf"));
            assertEquals("PDF_REPLACE_UNSUPPORTED", failure.code);
            assertArrayEquals(new byte[]{1}, Files.readAllBytes(target.toPath()));
            Files.write(candidate.toPath(), new byte[]{2});
            assertEquals(LocalFileRef.createSafFileRef(uri.toString()),
                ExportService.publishSafReplacement(tree, volume, uri, "pdf"));
            assertArrayEquals(new byte[]{2}, Files.readAllBytes(target.toPath()));
        } finally {
            Files.deleteIfExists(candidate.toPath());
            Files.deleteIfExists(target.toPath());
            Files.delete(directory.toPath());
        }
    }

    @Test
    public void rejectsVolumesSharingAPathBeforePublishingOrCleaningSources() throws Exception {
        String chapterId = "900000132";
        File source = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
        createImage(source, "page-001.jpg", 20, 30, Color.RED);
        createImage(source, "page-002.jpg", 20, 30, Color.BLUE);
        registerChapter(chapterId, 2);
        ExportService.ExportJob job = cleanupJob(chapterId, "pdf");
        job.splitPages = 1;
        File first = new File(outputDirectory, chapterId + "_001-001.pdf");
        File second = new File(outputDirectory, chapterId + "_002-002.pdf");
        Files.write(first.toPath(), new byte[]{7});
        Os.symlink(first.getAbsolutePath(), second.getAbsolutePath());
        JSONObject result = ExportService.getInstance(context).submitExport(Collections.singletonList(job))
            .getJSONArray("tasks").getJSONObject(0);
        assertFalse(result.getBoolean("accepted"));
        assertEquals("PDF_VOLUME_TARGET_CONFLICT", result.getString("errorCode"));
        assertArrayEquals(new byte[]{7}, Files.readAllBytes(first.toPath()));
        assertTrue(source.isDirectory());
    }

    @Test
    public void safOverwriteRejectsDirectoriesAndFileIntermediatesWithoutDeletingData()
        throws Exception {
        File safRoot = new File(outputDirectory, "saf-root");
        File nested = new File(safRoot, "295852");
        File targetDirectory = new File(nested, "book.pdf");
        File targetContent = new File(targetDirectory, "keep.txt");
        assertTrue(targetDirectory.mkdirs());
        Files.write(targetContent.toPath(), new byte[]{7, 8, 9});

        IOException targetError = assertThrows(IOException.class,
            () -> ExportService.validateSafTarget(
                DocumentFile.fromFile(safRoot), "295852/book.pdf", true));
        assertEquals("目标路径指向文件夹", targetError.getMessage());
        assertTrue(targetDirectory.isDirectory());
        assertArrayEquals(new byte[]{7, 8, 9}, Files.readAllBytes(targetContent.toPath()));

        File intermediateFile = new File(safRoot, "not-directory");
        Files.write(intermediateFile.toPath(), new byte[]{1});
        IOException intermediateError = assertThrows(IOException.class,
            () -> ExportService.validateSafTarget(
                DocumentFile.fromFile(safRoot), "not-directory/book.pdf", true));
        assertEquals("目标路径中有一段不是目录", intermediateError.getMessage());
        assertTrue(intermediateFile.isFile());
    }

    @Test
    public void safCopyCleansFailedAndCancelledDocumentsAndKeepsSuccessfulCopy()
        throws Exception {
        File source = new File(outputDirectory, "source.bin");
        byte[] sourceBytes = new byte[128 * 1024];
        Arrays.fill(sourceBytes, (byte) 5);
        Files.write(source.toPath(), sourceBytes);

        File failed = new File(outputDirectory, "failed.pdf");
        assertTrue(failed.createNewFile());
        IOException copyFailure = new IOException("copy failed");
        IOException actualFailure = assertThrows(IOException.class,
            () -> ExportService.copySafDestination(
                DocumentFile.fromFile(failed),
                new FileInputStream(source),
                new FailingOutputStream(copyFailure),
                () -> {
                }));
        assertSame(copyFailure, actualFailure);
        assertFalse(failed.exists());

        File cancelled = new File(outputDirectory, "cancelled.pdf");
        assertTrue(cancelled.createNewFile());
        AtomicInteger checks = new AtomicInteger();
        ExportService.ExportCancelledException cancellation = assertThrows(
            ExportService.ExportCancelledException.class,
            () -> ExportService.copySafDestination(
                DocumentFile.fromFile(cancelled),
                new FileInputStream(source),
                new FileOutputStream(cancelled),
                () -> {
                    if (checks.incrementAndGet() == 2) {
                        throw new ExportService.ExportCancelledException();
                    }
                }));
        assertEquals("导出已取消", cancellation.getMessage());
        assertFalse(cancelled.exists());

        File successful = new File(outputDirectory, "successful.pdf");
        assertTrue(successful.createNewFile());
        ExportService.copySafDestination(
            DocumentFile.fromFile(successful),
            new FileInputStream(source),
            new FileOutputStream(successful),
            () -> {
            });
        assertArrayEquals(sourceBytes, Files.readAllBytes(successful.toPath()));
    }

    @Test
    public void cancellationAtRegistrationKeepsThePublishedVolumeAndSource() throws Exception {
        String chapterId = "900000131";
        File source = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
        createImage(source, "page-0001.jpg", 20, 30, Color.RED);
        registerChapter(chapterId, 1);
        ExportService.ExportJob job = cleanupJob(chapterId, "pdf");
        LocalFileStore store = LocalFileStore.getInstance(context);
        var db = store.getWritableDatabase();
        // 在登记成品的事务内模拟取消，避免测试依赖线程调度。
        db.execSQL("CREATE TRIGGER cancel_registered_test_volume AFTER UPDATE OF status ON export_task_volumes "
            + "WHEN NEW.status='completed' AND NEW.target_name='900000131.pdf' BEGIN "
            + "UPDATE export_tasks SET cancel_requested=1 WHERE export_id=NEW.export_id; END");
        try {
            String id = ExportService.getInstance(context).submitExport(Collections.singletonList(job))
                .getJSONArray("tasks").getJSONObject(0).getString("exportId");
            assertEquals("partial", waitForTaskTerminal(id, EXPORT_TIMEOUT_MS).getString("status"));
            JSONObject volume = store.getExportVolume(id, 1);
            assertNotNull(store.getFileByRef(volume.getString("outputFileRef")));
            assertTrue(new File(outputDirectory, job.targetName).isFile());
            assertTrue(source.isDirectory());
        } finally {
            db.execSQL("DROP TRIGGER cancel_registered_test_volume");
        }
    }

    @Test
    public void exportsOneThousandPagesWithoutLeavingArtifacts() throws Exception {
        File firstChapter = fileStore.ensureChapterDir(ALBUM_ID, "900001001");
        File secondChapter = fileStore.ensureChapterDir(ALBUM_ID, "900001002");
        createRepeatedImages(firstChapter, 500, Color.RED);
        createRepeatedImages(secondChapter, 500, Color.BLUE);
        registerChapter("900001001", 500);
        registerChapter("900001002", 500);

        File output = new File(outputDirectory, "large-1000.pdf");
        ExportService.ExportJob job = new ExportService.ExportJob();
        job.mode = "merged";
        job.albumId = ALBUM_ID;
        job.chapterTitle = "第1-2话";
        job.chapters = Arrays.asList(
            chapter("900001001", "第1话", 1),
            chapter("900001002", "第2话", 2)
        );
        job.targetFolderRef = LocalFileRef.createPathFolderRef(outputDirectory.getCanonicalPath());
        job.targetName = output.getName();
        job.displayPath = output.getAbsolutePath();
        job.useOriginal = true;
        job.compressionRatio = 1F;
        job.splitPages = 0;

        JSONObject submission = ExportService.getInstance(context)
            .submitExport(Arrays.asList(job));
        String exportId = submission.getJSONArray("tasks").getJSONObject(0)
            .getString("exportId");
        JSONObject completed = waitForTaskTerminal(exportId, LARGE_EXPORT_TIMEOUT_MS);

        assertEquals("completed", completed.optString("status"));
        try (PDDocument document = PDDocument.load(output)) {
            assertEquals(1000, document.getNumberOfPages());
            assertPdfBoxPageSize(document, 0, 480, 720);
            assertPdfBoxPageSize(document, 499, 480, 720);
            assertPdfBoxPageSize(document, 500, 480, 720);
            assertPdfBoxPageSize(document, 999, 480, 720);
        }
        assertFalse(PdfBoxExportWriter.getTempFile(output).exists());
        assertFalse(PdfBoxExportWriter.getWorkDirectory(output).exists());
    }

    @Test
    public void cleanupOptionsPreserveEntriesAndProtectTheirOnlySource() throws Exception {
        int chapterNumber = 900000100;
        for (String format : Arrays.asList("pdf", "cbz", "zip")) {
            for (boolean retain : new boolean[]{false, true}) {
                String chapterId = String.valueOf(chapterNumber++);
                File source = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
                createImage(source, "page-0001.jpg", 20, 30, Color.RED);
                registerChapter(chapterId, 1);
                ExportService.ExportJob job = cleanupJob(chapterId, format);
                job.retainDownloadEntry = retain;
                JSONObject accepted = ExportService.getInstance(context)
                    .submitExport(Arrays.asList(job)).getJSONArray("tasks").getJSONObject(0);
                assertTrue(accepted.optBoolean("accepted"));
                JSONObject completed = waitForTaskTerminal(accepted.getString("exportId"), EXPORT_TIMEOUT_MS);
                assertEquals("completed", completed.optString("status"));
                assertEquals("zip".equals(format), source.exists());
                assertEquals(retain || "zip".equals(format),
                    downloadStore.getTask(ALBUM_ID + "_" + chapterId) != null);
                if (retain && !"zip".equals(format)) {
                    LocalFileStore store = LocalFileStore.getInstance(context);
                    long fileId = store.findRetainedExportForChapter(ALBUM_ID, chapterId).getLong("fileId");
                    var management = io.github.jukomu.feature.localfile.management.LocalFileManagementService.getInstance(context);
                    try {
                        management.removeFromLibrary(fileId);
                        fail("唯一保留来源不可移出文件库");
                    } catch (io.github.jukomu.feature.localfile.LocalFileOperationException error) {
                        assertEquals("conflict", error.code);
                    }
                    assertNotNull(store.getFile(fileId));
                    assertTrue(new File(outputDirectory, job.targetName).isFile());
                }
            }
        }
    }

    @Test
    public void deletingCompletedImagesKeepsAnExportInTheSameDirectory() throws Exception {
        String chapterId = "900000199";
        File source = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
        createImage(source, "page-0001.jpg", 20, 30, Color.RED);
        registerChapter(chapterId, 1);
        File exported = new File(source, "keep.pdf");
        try (java.io.FileOutputStream output = new java.io.FileOutputStream(exported)) {
            output.write(1);
        }
        fileStore.deleteDownloadedImages(ALBUM_ID, chapterId,
            downloadStore.getImages(ALBUM_ID + "_" + chapterId));
        assertFalse(new File(source, "page-0001.jpg").exists());
        assertTrue(exported.isFile());
    }

    @Test
    public void cleanupRejectsAnOutputInsideTheSourceDirectory() throws Exception {
        String chapterId = "900000120";
        File source = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
        createImage(source, "page-0001.jpg", 20, 30, Color.RED);
        registerChapter(chapterId, 1);
        ExportService.ExportJob job = cleanupJob(chapterId, "pdf");
        job.targetFolderRef = LocalFileRef.createPathFolderRef(source.getCanonicalPath());
        job.displayPath = new File(source, job.targetName).getAbsolutePath();

        JSONObject rejected = ExportService.getInstance(context)
            .submitExport(Arrays.asList(job)).getJSONArray("tasks").getJSONObject(0);

        assertFalse(rejected.optBoolean("accepted"));
        assertTrue(rejected.optString("errorMessage").contains("原图目录"));
        assertTrue(new File(source, "page-0001.jpg").isFile());
        assertFalse(new File(source, job.targetName).exists());
    }

    @Test
    public void startupRecoversCleanupWithoutReadingDeletedImages() throws Exception {
        String chapterId = "900000121";
        File source = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
        createImage(source, "page-0001.jpg", 20, 30, Color.RED);
        registerChapter(chapterId, 1);
        ExportService.ExportJob job = cleanupJob(chapterId, "pdf");
        JSONObject accepted = ExportService.getInstance(context)
            .submitExport(Arrays.asList(job)).getJSONArray("tasks").getJSONObject(0);
        String exportId = accepted.getString("exportId");
        assertEquals("completed", waitForTaskTerminal(exportId, EXPORT_TIMEOUT_MS).optString("status"));
        LocalFileStore store = LocalFileStore.getInstance(context);
        JSONObject volume = store.getExportVolume(exportId, 1);
        File workDir = new File(volume.getString("workDir"));
        assertTrue(workDir.mkdir());
        assertTrue(new File(volume.getString("tempPath")).createNewFile());
        store.getWritableDatabase().execSQL(
            "UPDATE export_tasks SET status='running',phase='writing' WHERE export_id=?",
            new Object[]{exportId});
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            ExportService recovered = new ExportService(context, executor, (ctx, snapshot) -> {}, null);
            recovered.reconcileOnStartup();
            assertEquals("completed", store.getExportTask(exportId).optString("status"));
            assertTrue(store.getExportTask(exportId).optString("errorCode").isEmpty());
            assertTrue(store.isSourceDeletedAfterExport(ALBUM_ID, chapterId));
            assertFalse(workDir.exists());
            assertTrue(new File(outputDirectory, job.targetName).isFile());
            assertNotNull(store.findRetainedExportForChapter(ALBUM_ID, chapterId));
            assertFalse(source.exists());
        } finally {
            executor.shutdownNow();
        }
    }

    private ExportService.ExportJob cleanupJob(String chapterId, String format) throws IOException {
        ExportService.ExportJob job = new ExportService.ExportJob();
        job.format = format;
        job.mode = "chapter";
        job.albumId = ALBUM_ID;
        job.chapterId = chapterId;
        job.targetFolderRef = LocalFileRef.createPathFolderRef(outputDirectory.getCanonicalPath());
        job.targetName = chapterId + "." + format;
        job.displayPath = new File(outputDirectory, job.targetName).getAbsolutePath();
        job.useOriginal = true;
        job.compressionRatio = 1F;
        job.deleteSourceAfterExport = true;
        job.retainDownloadEntry = true;
        return job;
    }

    @Test
    public void retryKeepsPersistedLongVolumeNamesAndRequestsIndividualOverwrites() throws Exception {
        String chapterId = "900000122";
        File source = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
        createImage(source, "page-001.jpg", 20, 30, Color.RED);
        createImage(source, "page-002.jpg", 20, 30, Color.BLUE);
        registerChapter(chapterId, 2);
        ExportService.ExportJob job = cleanupJob(chapterId, "pdf");
        job.deleteSourceAfterExport = false;
        StringBuilder title = new StringBuilder();
        for (int index = 0; index < 100; index++) title.append("长标题🍀");
        job.targetName = title + ".pdf";
        job.displayPath = new File(outputDirectory, job.targetName).getAbsolutePath();
        job.splitPages = 1;
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            ExportService service = new ExportService(context, executor, (ctx, snapshot) -> {}, null);
            JSONObject accepted = service.submitExport(Arrays.asList(job)).getJSONArray("tasks").getJSONObject(0);
            String exportId = accepted.getString("exportId");
            assertEquals("completed", waitForTaskTerminal(exportId, EXPORT_TIMEOUT_MS).optString("status"));
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            LocalFileStore store = LocalFileStore.getInstance(context);
            JSONArray before = store.getExportVolumes(exportId);
            assertTrue(before.getJSONObject(0).getString("targetName").endsWith("_001-001.pdf"));
            assertTrue(before.getJSONObject(1).getString("targetName").endsWith("_002-002.pdf"));
            store.getWritableDatabase().execSQL(
                "UPDATE export_tasks SET status='interrupted' WHERE export_id=?", new Object[]{exportId});

            JSONArray conflicts = service.retryExport(exportId, Collections.emptySet()).getJSONArray("conflicts");
            assertEquals(2, conflicts.length());
            HashSet<String> approved = new HashSet<>();
            for (int index = 0; index < conflicts.length(); index++) {
                approved.add(conflicts.getJSONObject(index).getString("target"));
            }
            service.retryExport(exportId, approved);
            assertEquals("completed", waitForTaskTerminal(exportId, EXPORT_TIMEOUT_MS).optString("status"));
            JSONArray after = store.getExportVolumes(exportId);
            for (int index = 0; index < after.length(); index++) {
                assertEquals(before.getJSONObject(index).getString("targetName"),
                    after.getJSONObject(index).getString("targetName"));
                assertFalse(new File(after.getJSONObject(index).getString("workDir")).exists());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void retryRejectsOriginalCleanupWhenThePersistedTargetIsInsideTheSource() throws Exception {
        String chapterId = "900000123";
        File source = fileStore.ensureChapterDir(ALBUM_ID, chapterId);
        createImage(source, "page-0001.jpg", 20, 30, Color.RED);
        registerChapter(chapterId, 1);
        ExportService.ExportJob job = cleanupJob(chapterId, "pdf");
        job.deleteSourceAfterExport = false;
        ExportService service = ExportService.getInstance(context);
        String exportId = service.submitExport(Arrays.asList(job)).getJSONArray("tasks").getJSONObject(0)
            .getString("exportId");
        assertEquals("completed", waitForTaskTerminal(exportId, EXPORT_TIMEOUT_MS).optString("status"));
        String oldTarget = chapterId + "/archive__folder/book__name.pdf";
        LocalFileStore store = LocalFileStore.getInstance(context);
        store.getWritableDatabase().execSQL(
            "UPDATE export_tasks SET target_folder_ref=?,target_name=?,delete_source_after_export=1,"
                + "status='interrupted' WHERE export_id=?",
            new Object[]{LocalFileRef.createPathFolderRef(source.getParent()), oldTarget, exportId});
        store.getWritableDatabase().execSQL(
            "UPDATE export_task_volumes SET target_name=? WHERE export_id=?", new Object[]{oldTarget, exportId});

        IOException error = assertThrows(IOException.class,
            () -> service.retryExport(exportId, Collections.emptySet()));
        assertTrue(error.getMessage().contains("待清理的原图目录"));
        assertTrue(new File(source, "page-0001.jpg").isFile());
        assertFalse(store.isSourceDeletedAfterExport(ALBUM_ID, chapterId));
    }

    private ExportService.ExportChapter chapter(String chapterId, String title, int sortOrder) {
        ExportService.ExportChapter chapter = new ExportService.ExportChapter();
        chapter.albumId = ALBUM_ID;
        chapter.chapterId = chapterId;
        chapter.chapterTitle = title;
        chapter.sortOrder = sortOrder;
        return chapter;
    }

    private void registerChapter(String chapterId, int pageCount) throws Exception {
        String taskId = ALBUM_ID + "_" + chapterId;
        downloadStore.insertTask(taskId, ALBUM_ID, chapterId, "测试漫画", "第" + chapterId + "话", "");
        downloadStore.updateTaskDetail(taskId, pageCount, "", "[]", 0, false);
        downloadStore.updateCompleted(taskId, pageCount, 1);
        List<JmImage> images = new ArrayList<>();
        JSONArray metaImages = new JSONArray();
        for (int index = 1; index <= pageCount; index++) {
            String filename = pageCount == 2
                ? String.format(Locale.ROOT, "page-%03d.jpg", index)
                : String.format(Locale.ROOT, "page-%04d.jpg", index);
            images.add(new JmImage(chapterId, "", filename, "", "", index));
            metaImages.put(new JSONObject()
                .put("filename", filename)
                .put("photoId", chapterId)
                .put("sortOrder", index));
        }
        downloadStore.insertImages(taskId, images);
        fileStore.saveMeta(ALBUM_ID, chapterId, new JSONObject()
            .put("albumId", ALBUM_ID)
            .put("chapterId", chapterId)
            .put("totalPages", pageCount)
            .put("images", metaImages));
    }

    private static void createImage(File directory, String name, int width, int height, int color)
        throws IOException {
        File file = new File(directory, name);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        try (FileOutputStream stream = new FileOutputStream(file)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream)) {
                throw new IOException("Unable to write test image: " + file);
            }
        } finally {
            bitmap.recycle();
        }
    }

    private static void createRepeatedImages(File directory, int count, int color)
        throws IOException {
        File source = createSourceImage(directory, color);
        byte[] bytes = Files.readAllBytes(source.toPath());
        for (int index = 1; index <= count; index++) {
            File target = new File(directory, String.format(Locale.ROOT, "page-%04d.jpg", index));
            Files.write(target.toPath(), bytes);
        }
        assertTrue(source.delete());
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) >= 0) {
            if (count > 0) output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static File createSourceImage(File directory, int color) throws IOException {
        File source = new File(directory, "source.tmp");
        Bitmap bitmap = Bitmap.createBitmap(480, 720, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        try (FileOutputStream stream = new FileOutputStream(source)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 80, stream)) {
                throw new IOException("Unable to write source image: " + source);
            }
        } finally {
            bitmap.recycle();
        }
        return source;
    }

    private static void waitForVolumes(List<ExportService.ExportVolume> volumes)
        throws IOException {
        long deadline = SystemClock.elapsedRealtime() + EXPORT_TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            boolean complete = true;
            for (ExportService.ExportVolume volume : volumes) {
                if (!isExportComplete(volume.file)) {
                    complete = false;
                    break;
                }
            }
            if (complete) {
                return;
            }
            SystemClock.sleep(50L);
        }
        StringBuilder states = new StringBuilder();
        for (ExportService.ExportVolume volume : volumes) {
            if (!isExportComplete(volume.file)) {
                if (states.length() > 0) {
                    states.append("; ");
                }
                states.append(describeExportState(volume.file));
            }
        }
        throw new IOException("Timed out waiting for merged PDF volumes: " + states);
    }

    private JSONObject waitForTaskTerminal(String exportId, long timeoutMs) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        LocalFileStore store = LocalFileStore.getInstance(context);
        while (SystemClock.elapsedRealtime() < deadline) {
            JSONObject task = store.getExportTask(exportId);
            // The terminal snapshot is persisted before the worker releases chapter locks.
            if (task != null && LocalFileStore.isTerminalExportStatus(task.optString("status"))
                && ExportService.getInstance(context).getActiveJobCount() == 0) {
                return task;
            }
            SystemClock.sleep(50L);
        }
        throw new IOException("Timed out waiting for PDF task: " + exportId);
    }

    private static boolean isExportComplete(File file) {
        return file.isFile()
            && file.length() > 0L
            && !PdfBoxExportWriter.getTempFile(file).exists()
            && !PdfBoxExportWriter.getWorkDirectory(file).exists();
    }

    private static String describeExportState(File file) {
        File tempFile = PdfBoxExportWriter.getTempFile(file);
        File workDirectory = PdfBoxExportWriter.getWorkDirectory(file);
        return "output=" + file
            + " (exists=" + file.isFile() + ", size=" + file.length() + ")"
            + ", temp=" + tempFile + " (exists=" + tempFile.exists() + ")"
            + ", work=" + workDirectory + " (exists=" + workDirectory.exists() + ")";
    }

    private static void assertPdf(File file, int[][] expectedPageSizes) throws IOException {
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(
            file,
            ParcelFileDescriptor.MODE_READ_ONLY
        ); PdfRenderer renderer = new PdfRenderer(descriptor)) {
            assertEquals(expectedPageSizes.length, renderer.getPageCount());
            for (int index = 0; index < expectedPageSizes.length; index++) {
                try (PdfRenderer.Page page = renderer.openPage(index)) {
                    assertEquals(expectedPageSizes[index][0], page.getWidth());
                    assertEquals(expectedPageSizes[index][1], page.getHeight());
                }
            }
        }
    }

    private static void assertPdfBoxPageSize(PDDocument document, int index, int width,
                                             int height) {
        assertEquals(width, document.getPage(index).getMediaBox().getWidth(), 0F);
        assertEquals(height, document.getPage(index).getMediaBox().getHeight(), 0F);
    }

    private static void deleteRecursively(File target) throws IOException {
        if (target == null) return;
        boolean directory;
        try {
            // 按目录项自身的类型清理，悬空链接也直接删除。
            directory = OsConstants.S_ISDIR(LocalFileRefResolver.lstat(target).st_mode);
        } catch (FileNotFoundException missing) {
            return;
        }
        if (directory) {
            File[] children = target.listFiles();
            if (children == null) throw new IOException("Unable to list test directory: " + target);
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        if (!target.delete()) {
            throw new IOException("Unable to delete test file: " + target);
        }
    }

    private static final class FailingOutputStream extends OutputStream {
        private final IOException failure;

        FailingOutputStream(IOException failure) {
            this.failure = failure;
        }

        @Override
        public void write(int value) throws IOException {
            throw failure;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            throw failure;
        }
    }
}
