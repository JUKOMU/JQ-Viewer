package io.github.jukomu.desktop.feature.download;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.jukomu.desktop.bridge.EventHub;
import io.github.jukomu.desktop.bridge.ApiException;
import io.github.jukomu.desktop.data.Database;
import io.github.jukomu.desktop.data.Paths;
import io.github.jukomu.desktop.feature.download.data.DownloadStore;
import io.github.jukomu.desktop.feature.download.data.StoredDownloadTask;
import io.github.jukomu.desktop.feature.export.ExportStore;
import io.github.jukomu.desktop.feature.download.model.DownloadChapterRequest;
import io.github.jukomu.desktop.feature.download.model.DownloadProgressEvent;
import io.github.jukomu.desktop.feature.download.model.DownloadTasksPageRequest;
import io.github.jukomu.jmcomic.api.client.JmClient;
import io.github.jukomu.jmcomic.api.client.JmDownloadClient;
import io.github.jukomu.jmcomic.api.download.DownloadProgress;
import io.github.jukomu.jmcomic.api.download.IDownloadManager;
import io.github.jukomu.jmcomic.api.download.enums.TaskState;
import io.github.jukomu.jmcomic.api.download.task.BaseDownloadTask;
import io.github.jukomu.jmcomic.api.model.JmImage;
import io.github.jukomu.jmcomic.api.model.JmAlbum;
import io.github.jukomu.jmcomic.api.model.JmPhoto;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadServiceTest {
    @Test
    void completesListsReadsAndDeletesDownloadedChapter() throws Exception {
        try (Fixture fixture = fixture(Mode.COMPLETE)) {
            fixture.service.downloadChapter(request());

            StoredDownloadTask task = fixture.store.findTask("album-1_photo-1");
            assertNotNull(task);
            assertEquals(DownloadService.STATUS_COMPLETED, task.status());
            assertEquals(1, task.downloadedPages());
            assertEquals("[\"Alice\",\"Bob\"]", task.authorsJson());
            var page = fixture.service.getDownloadTasksPage(
                    new DownloadTasksPageRequest("completed", "time", "desc", null, 50));
            assertEquals(List.of("Alice", "Bob"),
                    ((io.github.jukomu.desktop.feature.download.model.CompletedDownloadGroupResponse)
                            page.items().get(0)).chapters().get(0).authors());
            assertTrue(task.totalSize() > 0);
            assertEquals(1, page.items().size());
            assertTrue(page.availableBytes() >= 0);
            assertTrue(page.totalBytes() >= page.availableBytes());
            assertTrue(fixture.service.findCompletedImage("photo-1", 1).isPresent());
            assertEquals("photo-1",
                    fixture.service.getDownloadedPhoto("album-1", "photo-1").id());

            fixture.service.deleteDownloaded("album-1", "photo-1");

            assertNull(fixture.store.findTask("album-1_photo-1"));
            assertFalse(Files.exists(fixture.files.chapterDirectory("album-1/photo-1")));
        }
    }

    @Test
    void pausesResumesAndCancelsCurrentProcessTask() throws Exception {
        try (Fixture fixture = fixture(Mode.RUNNING)) {
            fixture.service.downloadChapter(request());
            assertEquals(DownloadService.STATUS_DOWNLOADING,
                    fixture.store.findTask("album-1_photo-1").status());

            fixture.service.pauseDownload("album-1_photo-1");
            assertEquals(DownloadService.STATUS_PAUSED,
                    fixture.store.findTask("album-1_photo-1").status());

            fixture.service.resumeDownload("album-1_photo-1");
            assertEquals(DownloadService.STATUS_DOWNLOADING,
                    fixture.store.findTask("album-1_photo-1").status());

            fixture.service.cancelDownload("album-1_photo-1");
            assertNull(fixture.store.findTask("album-1_photo-1"));
            assertFalse(Files.exists(fixture.files.chapterDirectory("album-1/photo-1")));
        }
    }

    @Test
    void lateCancellationAfterTimeoutCleansUpAfterTerminalCallback() throws Exception {
        try (Fixture fixture = fixture(Mode.STALLED_CANCEL)) {
            fixture.service.downloadChapter(request());
            assertEquals(1, fixture.store.findTask("album-1_photo-1").downloadedPages());

            ApiException failure = assertThrows(ApiException.class,
                    () -> fixture.service.cancelDownload("album-1_photo-1"));
            assertEquals("底层下载任务仍在取消，请稍后重试", failure.getMessage());

            fixture.client.completeCancellation();

            StoredDownloadTask task = fixture.store.findTask("album-1_photo-1");
            assertNull(task);
            assertFalse(Files.exists(fixture.files.chapterDirectory("album-1/photo-1")));
        }
    }

    @Test
    void lateCancellationDuringCloseStillCleansUp() throws Exception {
        try (Fixture fixture = fixture(Mode.STALLED_CANCEL)) {
            fixture.service.downloadChapter(request());
            assertThrows(ApiException.class,
                    () -> fixture.service.cancelDownload("album-1_photo-1"));

            fixture.service.close();
            fixture.client.completeCancellation();

            assertNull(fixture.store.findTask("album-1_photo-1"));
            assertFalse(Files.exists(fixture.files.chapterDirectory("album-1/photo-1")));
        }
    }

    @Test
    void lateCancellationDoesNotRemoveRuntimeOfResubmittedTask() throws Exception {
        try (Fixture fixture = fixture(Mode.STALLED_CANCEL)) {
            fixture.service.downloadChapter(request());
            assertThrows(ApiException.class,
                    () -> fixture.service.cancelDownload("album-1_photo-1"));

            var runtimes = DownloadService.class.getDeclaredField("runtimes");
            runtimes.setAccessible(true);
            ((Map<?, ?>) runtimes.get(fixture.service)).remove("album-1_photo-1");

            AtomicBoolean resubmitted = new AtomicBoolean();
            AutoCloseable subscription = fixture.events.subscribe("downloadProgress", value -> {
                DownloadProgressEvent event = (DownloadProgressEvent) value;
                if ("cancelled".equals(event.status()) && resubmitted.compareAndSet(false, true)) {
                    fixture.service.downloadChapter(request());
                }
            });
            try {
                fixture.service.finishCancellation("album-1_photo-1");
            } finally {
                subscription.close();
            }

            assertTrue(resubmitted.get());
            assertEquals(DownloadService.STATUS_DOWNLOADING,
                    fixture.store.findTask("album-1_photo-1").status());
            fixture.service.pauseDownload("album-1_photo-1");
            assertEquals(DownloadService.STATUS_PAUSED,
                    fixture.store.findTask("album-1_photo-1").status());
        }
    }

    @Test
    void persistsLibraryFailureWithoutPublishingCompletedFiles() throws Exception {
        try (Fixture fixture = fixture(Mode.FAIL)) {
            fixture.service.downloadChapter(request());

            StoredDownloadTask task = fixture.store.findTask("album-1_photo-1");
            assertNotNull(task);
            assertEquals(DownloadService.STATUS_FAILED, task.status());
            assertEquals("下载失败", task.error());
            assertTrue(fixture.service.findCompletedImage("photo-1", 1).isEmpty());
            assertThrows(RuntimeException.class,
                    () -> fixture.service.getDownloadedPhoto("album-1", "photo-1"));
        }
    }

    @Test
    void leavesActiveStateOnCloseAndReconcilesItOnNextStartup() throws Exception {
        try (Fixture fixture = fixture(Mode.RUNNING)) {
            fixture.service.downloadChapter(request());
            Path directory = fixture.files.chapterDirectory("album-1/photo-1");
            assertTrue(Files.exists(directory));

            fixture.service.close();
            fixture.downloadClient.close();
            assertEquals(DownloadService.STATUS_DOWNLOADING,
                    fixture.store.findTask("album-1_photo-1").status());

            DownloadService restarted = fixture.newService(Mode.RUNNING);
            restarted.reconcileOnStartup();

            StoredDownloadTask recovered = fixture.store.findTask("album-1_photo-1");
            assertEquals(DownloadService.STATUS_FAILED, recovered.status());
            assertTrue(recovered.error().contains("应用重启"));
            assertTrue(fixture.store.pages("album-1_photo-1").isEmpty());
            assertFalse(Files.exists(directory));
            restarted.close();
        }
    }

    @Test
    void rejectsPathSegmentsThatEscapeDownloadRoot() throws Exception {
        try (Fixture fixture = fixture(Mode.RUNNING)) {
            assertThrows(RuntimeException.class, () -> fixture.service.downloadChapter(
                    new DownloadChapterRequest("..", "photo-1", "Album", "Photo", "")));
            assertTrue(fixture.store.listTasks().isEmpty());
        }
    }

    @Test
    void rejectsNewOnlineDownloadWithoutCreatingLocalTaskWhenClientIsUnavailable() throws Exception {
        try (Fixture fixture = fixture(Mode.RUNNING)) {
            DownloadService unavailable = new DownloadService(
                    fixture.store,
                    fixture.files,
                    fixture.exports,
                    () -> null,
                    () -> null,
                    Runnable::run,
                    fixture.events);

            ApiException failure = assertThrows(
                    ApiException.class, () -> unavailable.downloadChapter(request()));

            assertEquals("unavailable", failure.code());
            assertTrue(fixture.store.listTasks().isEmpty());
            unavailable.close();
        }
    }

    private static DownloadChapterRequest request() {
        return new DownloadChapterRequest(
                "album-1", "photo-1", "Album", "Photo", "https://cover.invalid/album-1.jpg");
    }

    @Test
    void supplementsLegacyMetadataAndPreservesRowsOnFailure() throws Exception {
        try (Fixture fixture = fixture(Mode.COMPLETE)) {
            fixture.service.downloadChapter(request());
            fixture.database.connection().createStatement().executeUpdate(
                "UPDATE download_tasks SET authors_json='[]',album_title='',chapter_title='',is_single_episode=NULL");
            StoredDownloadTask restored = fixture.service.prepareExportMetadata(fixture.store.findTask("album-1_photo-1"));
            assertEquals("Album", restored.albumTitle());
            assertEquals("Photo", restored.chapterTitle());
            assertEquals("[\"Alice\",\"Bob\"]", restored.authorsJson());
            fixture.database.connection().createStatement().executeUpdate("UPDATE download_tasks SET authors_json='[]'");
            fixture.client.albumUnavailable = true;
            assertEquals("[\"Alice\"]", fixture.service.prepareExportMetadata(fixture.store.findTask("album-1_photo-1")).authorsJson());
            fixture.database.connection().createStatement().executeUpdate("UPDATE download_tasks SET album_title='',authors_json='[]'");
            assertThrows(IllegalStateException.class, () -> fixture.service.prepareExportMetadata(fixture.store.findTask("album-1_photo-1")));
            assertEquals("", fixture.store.findTask("album-1_photo-1").albumTitle());
            assertEquals("[]", fixture.store.findTask("album-1_photo-1").authorsJson());
        }
    }

    @Test
    void exportUsesLocalAuthorWhenRouteRecoveryFailsButRequiresMissingChapter() throws Exception {
        try (Fixture fixture = fixture(Mode.COMPLETE)) {
            fixture.service.downloadChapter(request());
            var recoveryFailure = new IllegalStateException("线路续登失败");
            try (var service = new DownloadService(fixture.store, fixture.files, fixture.exports,
                () -> { throw recoveryFailure; }, () -> fixture.downloadClient, Runnable::run, fixture.events);
                 var update = fixture.database.connection().createStatement()) {
                update.executeUpdate("UPDATE download_tasks SET authors_json='[]'");
                var restored = service.prepareExportMetadata(fixture.store.findTask("album-1_photo-1"));
                assertEquals("[\"Alice\"]", restored.authorsJson());
                update.executeUpdate("UPDATE download_tasks SET chapter_title=''");
                assertEquals(recoveryFailure, assertThrows(IllegalStateException.class,
                    () -> service.prepareExportMetadata(fixture.store.findTask("album-1_photo-1"))));
                assertEquals("", fixture.store.findTask("album-1_photo-1").chapterTitle());
            }
        }
    }

    @Test
    void clearRetainsFailedDirectoryAndContinuesOtherTasks() throws Exception {
        try (Fixture fixture = fixture(Mode.COMPLETE)) {
            fixture.service.downloadChapter(request());
            Path directory = fixture.files.chapterDirectory("bad/chapter");
            Files.createDirectories(directory);
            Files.writeString(directory.resolve("page.jpg"), "image");
            org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.getFileStore(directory).supportsFileAttributeView("posix"));
            var permissions = Files.getPosixFilePermissions(directory);
            fixture.store.createOrResetTask("bad_chapter", "bad", "chapter", "Bad", "Chapter",
                "", "bad/chapter", 1);
            fixture.store.saveManifest("bad_chapter", 1, "", "[]", 1, false, List.of(
                new io.github.jukomu.desktop.feature.download.data.StoredDownloadPage(
                    "bad_chapter", 1, "chapter", "page.jpg", "bad/chapter/page.jpg", "", "", "", true)));
            fixture.store.complete("bad_chapter", 1, 1, 5, 1);
            try {
                Files.setPosixFilePermissions(directory, java.util.Set.of(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE));
                org.junit.jupiter.api.Assumptions.assumeFalse(Files.isWritable(directory));
                assertEquals(Map.of("deletedCount", 1, "failedCount", 1),
                    fixture.service.clearDownloadTasks("completed"));
                assertNull(fixture.store.findTask("album-1_photo-1"));
                assertNotNull(fixture.store.findTask("bad_chapter"));
                assertTrue(Files.exists(directory.resolve("page.jpg")));
                assertFalse(Files.exists(fixture.files.chapterDirectory("album-1/photo-1")));
            } finally {
                Files.setPosixFilePermissions(directory, permissions);
            }
            assertEquals(Map.of("deletedCount", 1, "failedCount", 0),
                fixture.service.clearDownloadTasks("completed"));
            assertNull(fixture.store.findTask("bad_chapter"));
        }
    }

    private static Fixture fixture(Mode mode) throws Exception {
        Path root = Files.createTempDirectory("jq-viewer-download-");
        Paths paths = new Paths(root.resolve("program"), root.resolve("home"), Map.of(), "Linux");
        paths.ensureDirectories();
        Database database = new Database(paths);
        database.open();
        return new Fixture(paths, database, mode);
    }

    private enum Mode {
        COMPLETE,
        RUNNING,
        STALLED_CANCEL,
        FAIL
    }

    private static final class Fixture implements AutoCloseable {
        private final Paths paths;
        private final Database database;
        private final DownloadStore store;
        private final DownloadFiles files;
        private final ExportStore exports;
        private final ObjectMapper mapper = new ObjectMapper();
        private final EventHub events = new EventHub(mapper);
        private final TestClient client;
        private final JmDownloadClient downloadClient;
        private final DownloadService service;

        private Fixture(Paths paths, Database database, Mode mode) throws Exception {
            this.paths = paths;
            this.database = database;
            this.store = new DownloadStore(database);
            this.files = new DownloadFiles(paths);
            this.exports = new ExportStore(database);
            this.client = new TestClient(mode, pngBytes());
            this.downloadClient = client.downloadClient();
            this.service = new DownloadService(
                    store, files, exports, client.client(), downloadClient, Runnable::run, events);
        }

        private DownloadService newService(Mode mode) throws Exception {
            TestClient restarted = new TestClient(mode, pngBytes());
            return new DownloadService(
                    store, files, exports, restarted.client(), restarted.downloadClient(),
                    Runnable::run, events);
        }

        @Override
        public void close() {
            service.close();
            downloadClient.close();
            events.close();
            database.close();
        }
    }

    private static final class TestClient {
        private final Mode mode;
        private final byte[] bytes;
        private final TestDownloadManager manager = new TestDownloadManager();
        private final Object proxy;
        private boolean albumUnavailable;

        private TestClient(Mode mode, byte[] bytes) {
            this.mode = mode;
            this.bytes = bytes;
            this.proxy = Proxy.newProxyInstance(
                    JmClient.class.getClassLoader(),
                    new Class<?>[]{JmClient.class, JmDownloadClient.class},
                    this::invoke);
        }

        private JmClient client() {
            return (JmClient) proxy;
        }

        private JmDownloadClient downloadClient() {
            return (JmDownloadClient) proxy;
        }

        private void completeCancellation() {
            manager.completeCancellation();
        }

        private Object invoke(Object proxy, Method method, Object[] arguments) {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "toString" -> "TestDownloadClient";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    default -> throw new AssertionError(method.getName());
                };
            }
            return switch (method.getName()) {
                case "getPhoto" -> photo((String) arguments[0]);
                case "getAlbum" -> {
                    if (albumUnavailable) throw new IllegalStateException("Offline album metadata");
                    yield new JmAlbum("album-1", "Album", "", "1", "", 1, "0", "0", 0,
                        "", null, null, List.of("Alice", "Bob"), List.of(), List.of(), List.of("tag"),
                        List.of(), List.of(), "1", false, false, false, List.of(), "0", "0");
                }
                case "createDownloadTask" -> new TestDownloadTask(
                        photo(((JmPhoto) arguments[0]).getId()),
                        (Path) arguments[1], bytes, mode, manager);
                case "downloadManager" -> manager;
                case "close" -> {
                    manager.close();
                    yield null;
                }
                default -> throw new AssertionError("Unexpected client call: " + method.getName());
            };
        }

        private static JmPhoto photo(String id) {
            return new JmPhoto(
                    id,
                    "Photo",
                    "album-1",
                    "1",
                    2,
                    "Alice",
                    List.of("tag"),
                    List.of(new JmImage(
                            id, "1", "001.png", "https://example.invalid/001.png", "", 1)),
                    false
            );
        }
    }

    private static final class TestDownloadManager implements IDownloadManager {
        private final Map<String, BaseDownloadTask> tasks = new HashMap<>();
        private BaseDownloadTask lastTask;

        @Override
        public BaseDownloadTask getTask(String taskId) {
            return tasks.get(taskId);
        }

        @Override
        public List<BaseDownloadTask> getActiveTasks() {
            return tasks.values().stream().filter(task -> !task.currentState().isTerminal()).toList();
        }

        @Override
        public List<BaseDownloadTask> getTaskRegistry() {
            return List.copyOf(tasks.values());
        }

        @Override
        public void submit(BaseDownloadTask task) {
            if (task.transitState(TaskState.PENDING, TaskState.QUEUED)
                    || task.transitState(TaskState.PAUSED, TaskState.QUEUED)) {
                tasks.put(task.getTaskId(), task);
                lastTask = task;
                task.notifyStateChanged(TaskState.QUEUED);
                task.run();
            }
        }

        @Override
        public void pause(String taskId) {
            BaseDownloadTask task = tasks.get(taskId);
            if (task != null) task.pause();
        }

        @Override
        public void resume(String taskId) {
            BaseDownloadTask task = tasks.get(taskId);
            if (task != null) task.resume();
        }

        @Override
        public void cancel(String taskId) {
            BaseDownloadTask task = tasks.get(taskId);
            if (task != null) task.cancel();
        }

        @Override
        public void close() {
            for (BaseDownloadTask task : List.copyOf(tasks.values())) task.cancel();
        }

        private void completeCancellation() {
            lastTask.transitState(TaskState.CANCELLING, TaskState.CANCELLED);
            lastTask.notifyStateChanged(TaskState.CANCELLED);
        }
    }

    private static final class TestDownloadTask extends BaseDownloadTask {
        private final JmPhoto photo;
        private final Path directory;
        private final byte[] bytes;
        private final Mode mode;
        private final IDownloadManager manager;

        private TestDownloadTask(
                JmPhoto photo,
                Path path,
                byte[] bytes,
                Mode mode,
                IDownloadManager manager
        ) {
            this.photo = photo;
            this.directory = photo.isSingleAlbum() ? path : path.resolve(photo.getId());
            this.bytes = bytes;
            this.mode = mode;
            this.manager = manager;
            this.totalBytes = bytes.length;
        }

        @Override
        public void start() {
            if (!transitState(TaskState.QUEUED, TaskState.RUNNING)) return;
            notifyStateChanged(TaskState.RUNNING);
            try {
                Files.createDirectories(directory);
                if (mode == Mode.RUNNING || mode == Mode.STALLED_CANCEL) {
                    Files.write(directory.resolve("001.png.tmp"), new byte[]{1, 2, 3});
                    if (mode == Mode.STALLED_CANCEL) {
                        completedCount = 1;
                        downloadedBytes = 3;
                        notifyProgressUpdate(new DownloadProgress(
                                photo.getAlbumId(), null, photo.getId(), photo.getTitle(),
                                1, 0, 1, 0, 0, 0, false, downloadedBytes,
                                String.valueOf(System.currentTimeMillis())));
                    }
                    return;
                }
                if (mode == Mode.FAIL) {
                    if (transitState(TaskState.RUNNING, TaskState.FAILED)) {
                        notifyStateChanged(TaskState.FAILED);
                    }
                    return;
                }
                Path target = directory.resolve("001.png");
                Files.write(target, bytes);
                addSuccessfulFile(target);
                completedCount = 1;
                downloadedBytes = bytes.length;
                notifyProgressUpdate(new DownloadProgress(
                        photo.getAlbumId(), null, photo.getId(), photo.getTitle(),
                        1, 0, 1, 0, 0, 0, false, downloadedBytes,
                        String.valueOf(System.currentTimeMillis())));
                if (transitState(TaskState.RUNNING, TaskState.COMPLETED)) {
                    notifyStateChanged(TaskState.COMPLETED);
                    notifyFinish(getCurrentDownloadResult());
                }
            } catch (Exception exception) {
                notifyError(exception);
                if (transitState(TaskState.RUNNING, TaskState.FAILED)) {
                    notifyStateChanged(TaskState.FAILED);
                }
            }
        }

        @Override
        public void pause() {
            if (transitState(TaskState.RUNNING, TaskState.PAUSED)
                    || transitState(TaskState.QUEUED, TaskState.PAUSED)) {
                notifyStateChanged(TaskState.PAUSED);
            }
        }

        @Override
        public void resume() {
            manager.submit(this);
        }

        @Override
        public void cancel() {
            if (mode == Mode.STALLED_CANCEL) {
                transitState(TaskState.RUNNING, TaskState.CANCELLING);
                return;
            }
            boolean cancelling = transitState(TaskState.RUNNING, TaskState.CANCELLING);
            boolean cancelled = transitState(TaskState.PENDING, TaskState.CANCELLED)
                    || transitState(TaskState.QUEUED, TaskState.CANCELLED)
                    || transitState(TaskState.PAUSED, TaskState.CANCELLED);
            if (cancelling) cancelled = transitState(TaskState.CANCELLING, TaskState.CANCELLED);
            if (cancelled) notifyStateChanged(TaskState.CANCELLED);
        }
    }

    private static byte[] pngBytes() throws Exception {
        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, Color.BLUE.getRGB());
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", output));
        return output.toByteArray();
    }
}
