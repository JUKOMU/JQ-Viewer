package io.github.jukomu.desktop.backend;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.github.jukomu.desktop.bridge.*;
import io.github.jukomu.desktop.bridge.handler.*;
import io.github.jukomu.desktop.bridge.model.ErrorResponse;
import io.github.jukomu.desktop.data.Database;
import io.github.jukomu.desktop.data.Paths;
import io.github.jukomu.desktop.feature.auth.AuthService;
import io.github.jukomu.desktop.feature.auth.CredentialStore;
import io.github.jukomu.desktop.feature.auth.CredentialStores;
import io.github.jukomu.desktop.feature.catalog.CatalogService;
import io.github.jukomu.desktop.feature.cbz.CbzDocumentService;
import io.github.jukomu.desktop.feature.client.JmcomicSessionManager;
import io.github.jukomu.desktop.feature.diagnostics.DiagnosticsService;
import io.github.jukomu.desktop.feature.download.DownloadFiles;
import io.github.jukomu.desktop.feature.download.DownloadLocationService;
import io.github.jukomu.desktop.feature.download.DownloadService;
import io.github.jukomu.desktop.feature.download.data.DownloadStore;
import io.github.jukomu.desktop.feature.export.ExportService;
import io.github.jukomu.desktop.feature.export.ExportStore;
import io.github.jukomu.desktop.feature.favorite.OfflineFavoriteService;
import io.github.jukomu.desktop.feature.favorite.data.OfflineFavoriteStore;
import io.github.jukomu.desktop.feature.files.FileService;
import io.github.jukomu.desktop.feature.history.HistoryService;
import io.github.jukomu.desktop.feature.image.CacheService;
import io.github.jukomu.desktop.feature.image.ImageCache;
import io.github.jukomu.desktop.feature.image.ImageService;
import io.github.jukomu.desktop.feature.localfile.data.LocalFileStore;
import io.github.jukomu.desktop.feature.localfile.management.LocalFileManagementService;
import io.github.jukomu.desktop.feature.network.ImageHostOptimizer;
import io.github.jukomu.desktop.feature.network.NetworkService;
import io.github.jukomu.desktop.feature.network.ReadingApiRoutes;
import io.github.jukomu.desktop.feature.network.model.NetworkProbeEvent;
import io.github.jukomu.desktop.feature.notification.DesktopNotificationSink;
import io.github.jukomu.desktop.feature.notification.DesktopTaskNotificationService;
import io.github.jukomu.desktop.feature.notification.LaunchRouteService;
import io.github.jukomu.desktop.feature.ocr.OcrService;
import io.github.jukomu.desktop.feature.pdf.render.PdfDocumentService;
import io.github.jukomu.desktop.feature.pdf.render.PdfPageCache;
import io.github.jukomu.desktop.feature.pdf.render.PdfResourceService;
import io.github.jukomu.desktop.feature.reader.ReaderSnapshotCoverService;
import io.github.jukomu.desktop.feature.settings.SettingsService;
import io.github.jukomu.desktop.feature.update.DesktopUpdateConfiguration;
import io.github.jukomu.desktop.feature.update.DesktopUpdateService;
import io.github.jukomu.desktop.lifecycle.CloseSequence;
import io.github.jukomu.jmcomic.api.client.JmClient;
import io.github.jukomu.jmcomic.api.client.JmDownloadClient;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import io.github.jukomu.jmcomic.core.config.JmConfiguration;
import io.javalin.Javalin;
import io.javalin.http.staticfiles.Location;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 在同一 JVM 内承载 loopback Javalin 服务与本地资源。
 */
public final class Backend implements AutoCloseable {
    public static final String LOOPBACK_HOST = "127.0.0.1";
    private static final Logger LOGGER = LoggerFactory.getLogger(Backend.class);
    private static final List<String> SPA_PATHS = List.of(
        "/home",
        "/category",
        "/search",
        "/favorite",
        "/download",
        "/setting",
        "/cache",
        "/history",
        "/album",
        "/login",
        "/user",
        "/network-status",
        "/about",
        "/logs",
        "/pdf-template-help",
        "/batch-parse",
        "/import-review",
        "/pdf-reader",
        "/cbz-reader"
    );

    private final Paths paths;
    private final Database database;
    private final ServiceExecutors executors;
    private final FileService fileService;
    private final JmClient providedClient;
    private final Function<String, String> providedAlbumCoverUrl;
    private final CredentialStore providedCredentialStore;
    private final NetworkService.Operations providedNetworkOperations;
    private final JmcomicSessionManager.Factory providedClientFactory;
    private final ReaderSnapshotCoverService readerSnapshotCovers;

    private Javalin app;
    private JmcomicSessionManager clientSession;
    private DownloadService downloadService;
    private ImageService imageService;
    private ExportService exportService;
    private NetworkService networkService;
    private OcrService ocrService;
    private EventHub eventHub;
    private LaunchRouteService launchRouteService;
    private DesktopTaskNotificationService taskNotifications;
    private DesktopUpdateService updateService;
    private URI homeUrl;
    private boolean running;
    private boolean closed;

    public Backend(Paths paths) {
        this(paths, new Database(paths), new ServiceExecutors(), null, null,
            new FileService(paths), null, null, null);
    }

    public Backend(
        Paths paths,
        Database database,
        ExecutorService apiExecutor
    ) {
        this(paths, database, new ServiceExecutors(apiExecutor), null, null,
            new FileService(paths), null, null, null);
    }

    Backend(
        Paths paths,
        Database database,
        ExecutorService apiExecutor,
        JmClient providedClient,
        Function<String, String> providedAlbumCoverUrl
    ) {
        this(paths, database, new ServiceExecutors(apiExecutor), providedClient, providedAlbumCoverUrl,
            new FileService(paths), CredentialStores.unavailable(), null, null);
    }

    Backend(
        Paths paths,
        Database database,
        ExecutorService apiExecutor,
        JmClient providedClient,
        Function<String, String> providedAlbumCoverUrl,
        FileService fileService
    ) {
        this(paths, database, new ServiceExecutors(apiExecutor), providedClient, providedAlbumCoverUrl,
            fileService, CredentialStores.unavailable(), null, null);
    }

    Backend(
        Paths paths,
        Database database,
        ExecutorService apiExecutor,
        JmClient providedClient,
        Function<String, String> providedAlbumCoverUrl,
        FileService fileService,
        CredentialStore credentialStore
    ) {
        this(paths, database, new ServiceExecutors(apiExecutor), providedClient, providedAlbumCoverUrl,
            fileService, credentialStore, null, null);
    }

    Backend(
        Paths paths,
        Database database,
        ExecutorService apiExecutor,
        JmClient providedClient,
        Function<String, String> providedAlbumCoverUrl,
        FileService fileService,
        CredentialStore credentialStore,
        NetworkService.Operations networkOperations
    ) {
        this(paths, database, new ServiceExecutors(apiExecutor), providedClient, providedAlbumCoverUrl,
            fileService, credentialStore, networkOperations, null);
    }

    Backend(
        Paths paths,
        Database database,
        ExecutorService apiExecutor,
        FileService fileService,
        CredentialStore credentialStore,
        JmcomicSessionManager.Factory clientFactory
    ) {
        this(paths, database, new ServiceExecutors(apiExecutor), null, null,
            fileService, credentialStore, null, clientFactory);
    }

    private Backend(
        Paths paths,
        Database database,
        ServiceExecutors executors,
        JmClient providedClient,
        Function<String, String> providedAlbumCoverUrl,
        FileService fileService,
        CredentialStore providedCredentialStore,
        NetworkService.Operations providedNetworkOperations,
        JmcomicSessionManager.Factory providedClientFactory
    ) {
        this.paths = Objects.requireNonNull(paths, "paths");
        this.readerSnapshotCovers = new ReaderSnapshotCoverService(paths.cacheDirectory().resolve("cover-http").toFile());
        this.database = Objects.requireNonNull(database, "database");
        this.executors = Objects.requireNonNull(executors, "executors");
        this.fileService = Objects.requireNonNull(fileService, "fileService");
        this.providedCredentialStore = providedCredentialStore;
        this.providedNetworkOperations = providedNetworkOperations;
        this.providedClientFactory = providedClientFactory;
        if ((providedClient == null) != (providedAlbumCoverUrl == null)) {
            throw new IllegalArgumentException("客户端和封面地址解析器必须同时提供");
        }
        if (providedClient != null && providedClientFactory != null) {
            throw new IllegalArgumentException("不能同时提供固定客户端和客户端工厂");
        }
        this.providedClient = providedClient;
        this.providedAlbumCoverUrl = providedAlbumCoverUrl;
    }

    public synchronized URI start() throws Exception {
        long startedAt = System.nanoTime();
        LOGGER.info("backend_lifecycle event=start status=started");
        if (closed) {
            throw new IllegalStateException("本地后端已关闭");
        }
        if (running) {
            LOGGER.info("backend_lifecycle event=start status=already-started elapsedMs={}", elapsedMs(startedAt));
            return homeUrl;
        }

        Javalin candidate = null;
        EventHub startedEventHub = null;
        JmcomicSessionManager startedClientSession = null;
        DownloadService startedDownloadService = null;
        ImageService startedImageService = null;
        ExportService startedExportService = null;
        NetworkService startedNetworkService = null;
        OcrService startedOcrService = null;
        LaunchRouteService startedLaunchRoutes = null;
        DesktopTaskNotificationService startedTaskNotifications = null;
        DesktopUpdateService startedUpdateService = null;
        try {
            paths.ensureDirectories();
            if (Backend.class.getResource("/static/index.html") == null) {
                throw new IllegalStateException(
                    "静态资源缺失；请先运行 npm run desktop:sync"
                );
            }

            database.open();
            ObjectMapper mapper = JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .build();
            SettingsService settingsService = new SettingsService(database, mapper);
            startedOcrService = OcrService.createDefault(settingsService, paths.ocrDirectory());
            int preloadConcurrency = settingsService.preloadConcurrency();
            executors.configureImagePreload(preloadConcurrency);
            startedEventHub = new EventHub(mapper);
            startedUpdateService = new DesktopUpdateService(
                DesktopUpdateConfiguration.fromSystemProperties(), mapper, startedEventHub, paths);
            final Function<String, String> albumCoverUrl;
            final NetworkService.Operations networkOperations;
            if (providedClient == null) {
                EventHub imageRouteEvents = startedEventHub;
                JmConfiguration configuration = new JmConfiguration.Builder()
                    .downloadThreadPoolSize(settingsService.downloadConcurrency())
                    .imageTimeout(Duration.ofSeconds(30))
                    .retryTimes(3)
                    .build();
                JmcomicSessionManager.Factory clientFactory = providedClientFactory == null
                    ? () -> ReadingApiRoutes.createClient(configuration).thenApply(client -> {
                    try {
                        applySavedRoute(client, settingsService);
                        applySavedImageRoute(settingsService);
                        scheduleImageHostOptimization(
                            settingsService, imageRouteEvents, executors.imageRoute());
                        return client;
                    } catch (RuntimeException error) {
                        client.close();
                        throw error;
                    }
                })
                    : providedClientFactory;
                startedClientSession = JmcomicSessionManager.managed(
                    clientFactory, startedEventHub);
                JmcomicSessionManager clientSession = startedClientSession;
                albumCoverUrl = id -> requireApiClient(clientSession)
                    .getAlbumCoverUrl(id, ImageHostOptimizer.coverHost(), "_3x4");
                networkOperations = new NetworkService.Operations(
                    () -> ReadingApiRoutes.of(requireApiClient(clientSession)).states(),
                    domain -> ReadingApiRoutes.of(requireApiClient(clientSession)).measureDomain(domain),
                    () -> {
                        var client = requireApiClient(clientSession);
                        ReadingApiRoutes.of(client).refresh();
                    },
                    () -> requireApiClient(clientSession).recoverNetwork(),
                    () -> clientSession.getClient() != null,
                    clientSession::startOrRetry);
            } else {
                startedClientSession = JmcomicSessionManager.provided(
                    providedClient, startedEventHub);
                albumCoverUrl = providedAlbumCoverUrl;
                networkOperations = providedNetworkOperations;
            }
            final JmcomicSessionManager clientSession = startedClientSession;
            final EventHub eventHub = startedEventHub;
            if (networkOperations != null) {
                startedNetworkService = new NetworkService(
                    networkOperations, executors.networkProbe(), eventHub);
            }
            DownloadStore downloadStore = new DownloadStore(database);
            ExportStore exportStore = new ExportStore(database);
            startedLaunchRoutes = new LaunchRouteService(eventHub);
            startedTaskNotifications = new DesktopTaskNotificationService(
                downloadStore, exportStore, startedLaunchRoutes, eventHub,
                fileService::openContainingFolder);
            DesktopTaskNotificationService taskNotifications = startedTaskNotifications;
            DownloadFiles downloadFiles = new DownloadFiles(
                settingsService.downloadRoot(paths.downloadsDirectory()));
            DownloadLocationService downloadLocationService = new DownloadLocationService(
                paths, settingsService, downloadStore, downloadFiles, exportStore,
                fileService, eventHub);
            downloadLocationService.reconcileOnStartup();
            startedDownloadService = new DownloadService(
                downloadStore,
                downloadFiles,
                exportStore,
                clientSession::getClient,
                () -> clientSession.getClient() instanceof JmDownloadClient client
                    ? client
                    : null,
                executors.downloadPrepare(),
                eventHub
            );
            startedDownloadService.reconcileOnStartup();
            final DownloadService downloadService = startedDownloadService;
            ImageService imageService = new ImageService(
                clientSession::getClient,
                executors.imagePreload(),
                eventHub,
                downloadService::findCompletedImage);
            startedImageService = imageService;
            RequestExecutor apiRequests = new RequestExecutor(executors.api(), mapper);
            RequestExecutor imageRequests = new RequestExecutor(executors.imageCommand(), mapper);
            RequestExecutor settingsRequests = new RequestExecutor(executors.settings(), mapper);
            RequestExecutor historyRequests = new RequestExecutor(executors.history(), mapper);
            RequestExecutor favoriteRequests = new RequestExecutor(
                executors.offlineFavorite(), mapper);
            RequestExecutor diagnosticsRequests = new RequestExecutor(
                executors.diagnostics(), mapper);
            RequestExecutor fileRequests = new RequestExecutor(executors.fileIo(), mapper);
            RequestExecutor dialogRequests = new RequestExecutor(executors.fileDialog(), mapper);
            RequestExecutor relocationRequests = new RequestExecutor(executors.relocation(), mapper);
            RequestExecutor downloadRequests = new RequestExecutor(
                executors.downloadCommand(), mapper);
            RequestExecutor pdfRequests = new RequestExecutor(executors.pdfCommand(), mapper);
            RequestExecutor networkRequests = new RequestExecutor(
                executors.networkCommand(), mapper);
            RequestExecutor imageRouteRequests = new RequestExecutor(
                executors.imageRoute(), mapper);
            RequestExecutor ocrRequests = new RequestExecutor(executors.ocr(), mapper);
            RequestExecutor updateRequests = new RequestExecutor(executors.updateCommand(), mapper);
            CredentialStore credentialStore = providedCredentialStore == null
                ? CredentialStores.system()
                : providedCredentialStore;
            AuthService authService = new AuthService(
                clientSession::getClient, credentialStore, executors.api());
            PdfPageCache pdfPageCache = new PdfPageCache(paths.cacheDirectory());
            CbzDocumentService cbzDocuments = new CbzDocumentService();
            CacheService cacheService = new CacheService(
                settingsService, imageService.cache(), pdfPageCache);
            DiagnosticsService diagnosticsService = new DiagnosticsService(
                paths, downloadStore, exportStore, cacheService);
            LocalFileManagementService pdfManagementService = new LocalFileManagementService(
                new LocalFileStore(database),
                downloadStore,
                downloadFiles,
                fileService,
                new PdfDocumentService(pdfPageCache),
                cbzDocuments
            );
            startedExportService = new ExportService(
                exportStore, downloadStore, downloadFiles,
                executors.exportJobs(), eventHub);
            startedExportService.setMetadataResolver(startedDownloadService::prepareExportMetadata);
            startedExportService.reconcileOnStartup();
            taskNotifications.start();
            Plugin plugin = new Plugin(
                new ApiPluginHandler(apiRequests, imageRequests,
                    new CatalogService(clientSession::getClient, imageService, albumCoverUrl),
                    imageService),
                new AuthPluginHandler(apiRequests,
                    authService),
                new CachePluginHandler(imageRequests, cacheService),
                new SettingsPluginHandler(
                    settingsRequests, relocationRequests,
                    settingsService, downloadLocationService, eventHub),
                new HistoryPluginHandler(historyRequests, new HistoryService(database)),
                new OfflineFavoritePluginHandler(favoriteRequests, new OfflineFavoriteService(
                    new OfflineFavoriteStore(database))),
                new FilePluginHandler(fileRequests, dialogRequests, fileService),
                new DownloadPluginHandler(downloadRequests, downloadService),
                new LocalFilePluginHandler(pdfRequests, pdfManagementService, startedExportService),
                new SystemPluginHandler(
                    networkRequests, imageRouteRequests, diagnosticsRequests,
                    clientSession,
                    startedNetworkService, startedLaunchRoutes, diagnosticsService, paths,
                    authService, executors.api(),
                    event -> eventHub.publish("networkProbe", event)),
                new OcrPluginHandler(ocrRequests, startedOcrService),
                new UpdatePluginHandler(updateRequests, startedUpdateService));
            PdfResourceService pdfResources = new PdfResourceService();
            int preferredPort = preferredBackendPort();
            candidate = Javalin.create(config -> {
                configureApplication(config, preferredPort, plugin, eventHub,
                    imageService, downloadService, pdfResources, pdfPageCache, cbzDocuments);
            });
            try {
                candidate.start();
            } catch (Exception | Error firstStartFailure) {
                if (preferredPort <= 0) {
                    throw firstStartFailure;
                }
                candidate.stop();
                candidate = Javalin.create(config -> configureApplication(config, 0, plugin,
                    eventHub, imageService, downloadService, pdfResources, pdfPageCache,
                    cbzDocuments));
                candidate.start();
            }
            int port = candidate.port();
            if (port <= 0) {
                throw new IllegalStateException("Javalin did not expose an operating-system port");
            }
            clientSession.startOrRetry();

            this.app = candidate;
            this.clientSession = clientSession;
            this.downloadService = downloadService;
            this.imageService = startedImageService;
            this.exportService = startedExportService;
            this.networkService = startedNetworkService;
            this.ocrService = startedOcrService;
            this.eventHub = eventHub;
            this.launchRouteService = startedLaunchRoutes;
            this.taskNotifications = startedTaskNotifications;
            this.updateService = startedUpdateService;
            this.homeUrl = URI.create("http://" + LOOPBACK_HOST + ":" + port + "/home");
            this.running = true;
            persistBackendPort(port);
            LOGGER.info("backend_lifecycle event=start status=completed port={} elapsedMs={}",
                port, elapsedMs(startedAt));
            return homeUrl;
        } catch (Exception | Error exception) {
            LOGGER.error("backend_lifecycle event=start status=failed elapsedMs={} errorClass={}",
                elapsedMs(startedAt), exception.getClass().getSimpleName());
            Javalin failedApp = candidate;
            DownloadService failedDownloadService = startedDownloadService;
            ImageService failedImageService = startedImageService;
            ExportService failedExportService = startedExportService;
            NetworkService failedNetworkService = startedNetworkService;
            OcrService failedOcrService = startedOcrService;
            DesktopTaskNotificationService failedTaskNotifications = startedTaskNotifications;
            DesktopUpdateService failedUpdateService = startedUpdateService;
            LaunchRouteService failedLaunchRoutes = startedLaunchRoutes;
            EventHub failedEventHub = startedEventHub;
            JmcomicSessionManager failedClientSession = startedClientSession;
            CloseSequence.run(LOGGER,
                step("阅读快照封面", readerSnapshotCovers::close),
                step("图片服务", () -> {
                    if (failedImageService != null) failedImageService.close();
                }),
                step("启动中的本地后端", () -> {
                    if (failedApp != null) failedApp.stop();
                }),
                step("任务通知", () -> {
                    if (failedTaskNotifications != null) failedTaskNotifications.close();
                }),
                step("更新服务", () -> {
                    if (failedUpdateService != null) failedUpdateService.close();
                }),
                step("启动路由", () -> {
                    if (failedLaunchRoutes != null) failedLaunchRoutes.close();
                }),
                step("下载服务", () -> {
                    if (failedDownloadService != null) failedDownloadService.close();
                }),
                step("文件导出服务", () -> {
                    if (failedExportService != null) failedExportService.close();
                }),
                step("网络服务", () -> {
                    if (failedNetworkService != null) failedNetworkService.close();
                }),
                step("OCR 服务", () -> {
                    if (failedOcrService != null) failedOcrService.close();
                }),
                step("事件中心", () -> {
                    if (failedEventHub != null) failedEventHub.close();
                }),
                step("JMComic 客户端会话", () -> {
                    if (failedClientSession != null) failedClientSession.close();
                }),
                step("服务执行器", executors::close),
                step("数据库", database::close)
            );
            throw exception;
        }
    }

    static JmApiClient applySavedRoute(JmApiClient client, SettingsService settingsService) {
        var route = settingsService.all();
        if (!"manual".equals(route.apiRouteMode())) return client;

        String domain = route.apiRouteDomain();
        if (isSavedDomainCurrent(domain, client.getDomainStates())) {
            ReadingApiRoutes.of(client).select(client, domain);
            return client;
        }

        client.useAutoDomain();
        settingsService.setApiRoute("auto", "");
        LOGGER.warn("保存的手动线路已失效，已回退自动线路 route={}", domain);
        return client;
    }

    /**
     * 恢复已保存的线路，包括 JM 本次启动尚未公布的动态 Host。
     */
    static void applySavedImageRoute(SettingsService settingsService) {
        String host = settingsService.imageRouteHost();
        if (!host.isBlank()) {
            ImageHostOptimizer.apply(host);
        }
    }

    private static void scheduleImageHostOptimization(
        SettingsService settingsService,
        EventHub eventHub,
        java.util.concurrent.Executor executor
    ) {
        String host = settingsService.imageRouteHost();
        if (ImageHostOptimizer.contains(host)) return;
        ImageHostOptimizer.INSTANCE.optimizeAsync(executor, progress ->
                eventHub.publish("networkProbe", NetworkProbeEvent.imageRouteProgress(
                    progress.currentHosts().isEmpty() && progress.hosts().isEmpty()
                        ? "image_route_probing" : "image_route_progress",
                    progress.running() && progress.currentHosts().isEmpty() && progress.hosts().isEmpty()
                        ? "开始图片线路测速" : "", progress)))
            .thenAccept(result -> {
                if (result.selectedHost() != null
                    && "auto".equals(settingsService.imageRouteMode())) {
                    ImageHostOptimizer.apply(result.selectedHost());
                    settingsService.setImageRoute("auto", result.selectedHost());
                    eventHub.publish("networkProbe", NetworkProbeEvent.imageRoute(
                        "image_route_result", "图片线路优选完成：" + result.selectedHost(),
                        result, null));
                } else if (result.selectedHost() == null) {
                    eventHub.publish("networkProbe", NetworkProbeEvent.imageRoute(
                        "image_route_error", "本次测速没有可用线路",
                        result, "本次测速没有可用线路"));
                } else {
                    eventHub.publish("networkProbe", NetworkProbeEvent.imageRoute(
                        "image_route_result", "图片线路测速完成，保留手动选择",
                        result, null));
                }
            })
            .exceptionally(error -> {
                LOGGER.warn("image_route operation=optimize status=failed", error);
                eventHub.publish("networkProbe", NetworkProbeEvent.imageRoute(
                    "image_route_error", "图片线路优选失败，请稍后重试",
                    ImageHostOptimizer.INSTANCE.status(), "图片线路优选失败，请稍后重试"));
                return null;
            });
    }

    private static List<NetworkProbeEvent.ImageHostResult> toImageHostResults(
        ImageHostOptimizer.Result result
    ) {
        return toImageHostResults(result.hosts());
    }

    private static List<NetworkProbeEvent.ImageHostResult> toImageHostResults(
        List<ImageHostOptimizer.HostResult> hosts
    ) {
        return hosts.stream().map(host -> new NetworkProbeEvent.ImageHostResult(
            host.host(), host.available(), host.elapsedMs(), host.bytes(),
            host.bytesPerSecond(), host.error())).toList();
    }

    static boolean isSavedDomainCurrent(String domain, Map<String, Integer> domainStates) {
        return domain != null && !domain.isBlank() && domainStates.containsKey(domain);
    }

    private void configureApplication(
        io.javalin.config.JavalinConfig config,
        int port,
        Plugin plugin,
        EventHub eventHub,
        ImageService imageService,
        DownloadService downloadService,
        PdfResourceService pdfResources,
        PdfPageCache pdfPageCache,
        CbzDocumentService cbzDocuments
    ) {
        config.jetty.host = LOOPBACK_HOST;
        config.jetty.port = port;
        config.http.asyncTimeout = 30_000;
        config.staticFiles.add("/static", Location.CLASSPATH);
        for (String path : SPA_PATHS) {
            config.spaRoot.addFile(path, "static/index.html", Location.CLASSPATH);
        }
        config.routes.get("/", context -> context.redirect("/home"));
        PluginMethodRoutes.register(config.routes, plugin);
        config.routes.sse("/events", eventHub::connect);
        registerImageRoute(config, imageService, downloadService,
            "image", "/image/{photoId}/{sortOrder}");
        registerImageRoute(config, imageService, downloadService,
            "thumb", "/thumb/{photoId}/{sortOrder}");
        // 封面字节由本地后端读取，前端不依赖远端服务器的 CORS 配置。
        config.routes.get("/remote-image", context -> {
            String url = context.queryParam("url");
            String requestId = context.queryParam("requestId");
            int timeoutMs;
            try {
                timeoutMs = Integer.parseInt(context.queryParam("timeoutMs"));
            } catch (NumberFormatException error) {
                sendImageError(context, ApiException.invalidRequest("封面请求需要有效超时"));
                return;
            }
            try {
                CompletableFuture<?> response = readerSnapshotCovers.read(requestId, url, timeoutMs)
                    .handle((entry, failure) -> {
                        if (failure == null) {
                            // 缓存以源站 URL 为键；携带一次性取消标识的桥接地址无需再缓存。
                            context.header("Cache-Control", "no-store");
                            // 封面作为文档打开时也应隔离远端内容。
                            context.header("Content-Security-Policy", "sandbox");
                            context.header("X-Content-Type-Options", "nosniff");
                            context.contentType(entry.mimeType()).result(entry.bytes());
                        } else {
                            sendImageError(context, unwrap(failure));
                        }
                        return null;
                    });
                context.future(() -> response);
            } catch (ApiException | RejectedExecutionException exception) {
                sendImageError(context, exception);
            }
        });
        config.routes.post("/remote-image/cancel", context -> {
            String requestId = context.queryParam("requestId");
            if (requestId == null || requestId.isEmpty()) {
                sendImageError(context, ApiException.invalidRequest("缺少封面请求标识"));
                return;
            }
            readerSnapshotCovers.cancel(requestId);
            context.status(204);
        });
        registerPdfRoutes(config, pdfResources, pdfPageCache);
        registerCbzRoutes(config, cbzDocuments);
    }

    private int preferredBackendPort() {
        try {
            String value = Files.readString(paths.backendPortPath(), StandardCharsets.UTF_8).trim();
            int port = Integer.parseInt(value);
            return port > 0 && port <= 65_535 ? port : 0;
        } catch (Exception ignored) {
            return 0;
        }
    }

    private void persistBackendPort(int port) {
        try {
            Files.writeString(paths.backendPortPath(), Integer.toString(port), StandardCharsets.UTF_8);
        } catch (Exception exception) {
            LOGGER.warn("无法保存本地后端端口 {}", port, exception);
        }
    }

    private void registerPdfRoutes(
        io.javalin.config.JavalinConfig config,
        PdfResourceService pdfResources,
        PdfPageCache pdfPageCache
    ) {
        config.routes.get("/pdf/{encodedFileRef}", context -> {
            try {
                PdfResourceService.Resource resource = pdfResources.open(
                    context.pathParam("encodedFileRef"));
                context.contentType("application/pdf").result(resource.input());
            } catch (PdfResourceService.ResourceException exception) {
                context.status(exception.status());
                context.header("X-JQViewer-Pdf-Error", exception.code());
                context.contentType("text/plain; charset=utf-8").result(exception.getMessage());
            }
        });
        config.routes.get("/pdf-page/{resourceFile}", context -> {
            String resourceFile = context.pathParam("resourceFile");
            if (!resourceFile.endsWith(".png")) {
                context.status(400).result("PDF 页面资源路径无效");
                return;
            }
            String resourceId = resourceFile.substring(0, resourceFile.length() - 4);
            if (!PdfPageCache.isResourceId(resourceId)) {
                context.status(400).result("PDF 页面资源路径无效");
                return;
            }
            try {
                context.header("Cache-Control", "private, max-age=31536000, immutable");
                context.contentType("image/png").result(pdfPageCache.open(resourceId));
            } catch (java.nio.file.NoSuchFileException exception) {
                context.status(404).result("PDF 页面资源不存在");
            }
        });
    }

    private void registerCbzRoutes(
        io.javalin.config.JavalinConfig config,
        CbzDocumentService cbzDocuments
    ) {
        config.routes.get("/cbz-page/{encodedFileRef}/{page}", context -> {
            try {
                String fileRef = new String(java.util.Base64.getUrlDecoder().decode(
                    context.pathParam("encodedFileRef")), java.nio.charset.StandardCharsets.UTF_8);
                int page = Integer.parseInt(context.pathParam("page"));
                CbzDocumentService.PageResource resource = cbzDocuments.openPage(fileRef, page);
                context.header("Cache-Control", "private, max-age=3600");
                context.contentType(resource.mimeType()).result(resource.input());
            } catch (IllegalArgumentException exception) {
                context.status(400).result("CBZ 页面资源路径无效");
            } catch (CbzDocumentService.CbzException exception) {
                context.status(exception.status());
                context.header("X-JQViewer-Cbz-Error", exception.code());
                context.result(exception.getMessage());
            }
        });
    }

    private void registerImageRoute(
        io.javalin.config.JavalinConfig config,
        ImageService imageService,
        DownloadService downloadService,
        String type,
        String path
    ) {
        config.routes.get(path, context -> {
            String photoId = context.pathParam("photoId");
            int sortOrder;
            try {
                sortOrder = Integer.parseInt(context.pathParam("sortOrder"));
            } catch (NumberFormatException exception) {
                sendImageError(context, ApiException.invalidRequest("sortOrder必须是整数"));
                return;
            }
            int finalSortOrder = sortOrder;
            ImageCache.Entry cached = imageService.readCached(photoId, finalSortOrder, type);
            if (cached != null) {
                context.contentType(cached.mimeType()).result(cached.bytes());
                return;
            }
            try {
                CompletableFuture<?> response = CompletableFuture
                    .supplyAsync(
                        () -> downloadService.findCompletedImage(photoId, finalSortOrder)
                            .map(local -> imageService.readLocal(
                                photoId, finalSortOrder, type, local))
                            .orElse(null),
                        executors.imageResource())
                    .thenCompose(entry -> entry != null
                        ? CompletableFuture.completedFuture(entry)
                        : CompletableFuture.supplyAsync(
                        () -> imageService.read(
                            photoId, finalSortOrder, type),
                        executors.imageOnDemand()))
                    .handle((entry, failure) -> {
                        if (failure == null) {
                            context.contentType(entry.mimeType()).result(entry.bytes());
                        } else {
                            sendImageError(context, unwrap(failure));
                        }
                        return null;
                    });
                context.future(() -> response);
            } catch (RejectedExecutionException exception) {
                sendImageError(context, new ApiException("internal", 503, "图片任务队列已满"));
            }
        });
    }

    private static void sendImageError(io.javalin.http.Context context, Throwable failure) {
        ApiException error = failure instanceof ApiException apiException
            ? apiException
            : failure instanceof RejectedExecutionException
              ? new ApiException("internal", 503, "图片任务队列已满")
              : new ApiException("internal", 500, messageOf(failure));
        context.status(error.status()).json(new ErrorResponse(error.code(), error.getMessage()));
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
            && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static JmApiClient requireApiClient(JmcomicSessionManager clientSession) {
        JmClient client = clientSession.requireClient();
        if (!(client instanceof JmApiClient apiClient)) {
            throw ApiException.unavailable("在线客户端不支持域名状态查询");
        }
        return apiClient;
    }

    private static String messageOf(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? "图片请求失败" : message;
    }

    public synchronized boolean isRunning() {
        return running;
    }

    public synchronized String host() {
        return LOOPBACK_HOST;
    }

    public synchronized int port() {
        if (!running || app == null) {
            return -1;
        }
        return app.port();
    }

    public Database database() {
        return database;
    }

    public ExecutorService apiExecutor() {
        return executors.api();
    }

    public ExecutorService imagePreloadExecutor() {
        return executors.imagePreload();
    }

    public boolean serviceExecutorsShutdown() {
        return executors.allShutdown();
    }

    ServiceExecutors serviceExecutors() {
        return executors;
    }

    public synchronized void attachDesktopHost(
        DesktopNotificationSink notificationSink,
        Consumer<String> routeOpener,
        Runnable updateExitRequest
    ) {
        if (!running || taskNotifications == null || launchRouteService == null
            || updateService == null) {
            throw new IllegalStateException("本地后端尚未启动");
        }
        launchRouteService.attachRouteOpener(routeOpener);
        if (notificationSink != null) taskNotifications.attach(notificationSink);
        updateService.attachExitRequest(updateExitRequest);
    }

    public synchronized void detachDesktopHost() {
        if (taskNotifications != null) taskNotifications.detach();
        if (launchRouteService != null) launchRouteService.detachRouteOpener();
        if (updateService != null) updateService.detachExitRequest();
    }

    @Override
    public synchronized void close() {
        if (closed) {
            LOGGER.info("backend_lifecycle event=close status=already-closed");
            return;
        }
        long startedAt = System.nanoTime();
        LOGGER.info("backend_lifecycle event=close status=started running={}", running);
        closed = true;
        running = false;

        Javalin current = app;
        app = null;
        homeUrl = null;
        DesktopTaskNotificationService closingTaskNotifications = taskNotifications;
        taskNotifications = null;
        DesktopUpdateService closingUpdateService = updateService;
        updateService = null;
        LaunchRouteService closingLaunchRoutes = launchRouteService;
        launchRouteService = null;
        ExportService closingExportService = exportService;
        exportService = null;
        NetworkService closingNetworkService = networkService;
        networkService = null;
        OcrService closingOcrService = ocrService;
        ocrService = null;
        EventHub closingEventHub = eventHub;
        eventHub = null;
        DownloadService closingDownloadService = downloadService;
        downloadService = null;
        ImageService closingImageService = imageService;
        imageService = null;
        JmcomicSessionManager closingClientSession = clientSession;
        clientSession = null;

        CloseSequence.run(LOGGER,
            step("阅读快照封面", readerSnapshotCovers::close),
            step("图片服务", () -> {
                if (closingImageService != null) closingImageService.close();
            }),
            step("任务通知", () -> {
                if (closingTaskNotifications != null) closingTaskNotifications.close();
            }),
            step("更新服务", () -> {
                if (closingUpdateService != null) closingUpdateService.close();
            }),
            step("启动路由", () -> {
                if (closingLaunchRoutes != null) closingLaunchRoutes.close();
            }),
            step("文件导出服务", () -> {
                if (closingExportService != null) closingExportService.close();
            }),
            step("网络服务", () -> {
                if (closingNetworkService != null) closingNetworkService.close();
            }),
            step("OCR 服务", () -> {
                if (closingOcrService != null) closingOcrService.close();
            }),
            step("事件中心", () -> {
                if (closingEventHub != null) closingEventHub.close();
            }),
            step("本地后端", () -> {
                if (current != null) current.stop();
            }),
            step("下载服务", () -> {
                if (closingDownloadService != null) closingDownloadService.close();
            }),
            step("JMComic 客户端会话", () -> {
                if (closingClientSession != null) closingClientSession.close();
            }),
            step("服务执行器", executors::close),
            step("数据库", database::close)
        );
        LOGGER.info("backend_lifecycle event=close status=completed elapsedMs={}", elapsedMs(startedAt));
    }

    private static CloseSequence.Step step(String name, Runnable action) {
        return new CloseSequence.Step(name, action);
    }

    private static long elapsedMs(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

}
