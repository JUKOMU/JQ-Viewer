package io.github.jukomu.bridge;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Base64;
import androidx.core.app.ActivityCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import io.github.jukomu.bridge.handler.*;
import io.github.jukomu.feature.cache.CacheCapacityPolicy;
import io.github.jukomu.feature.cache.ImageCache;
import io.github.jukomu.feature.download.DownloadCommandPort;
import io.github.jukomu.feature.download.DownloadCommandRouter;
import io.github.jukomu.feature.download.DownloadService;
import io.github.jukomu.feature.download.data.DownloadStore;
import io.github.jukomu.feature.download.storage.FileStore;
import io.github.jukomu.feature.export.ExportEventSink;
import io.github.jukomu.feature.export.ExportService;
import io.github.jukomu.feature.favorite.data.FavoriteStore;
import io.github.jukomu.feature.history.data.HistoryStore;
import io.github.jukomu.feature.localfile.data.LocalFileStore;
import io.github.jukomu.feature.pdf.render.PdfPageCache;
import io.github.jukomu.feature.preload.PreloadService;
import io.github.jukomu.feature.reader.ReaderSnapshotCoverService;
import io.github.jukomu.feature.settings.SettingsService;
import io.github.jukomu.feature.settings.relocation.DownloadRelocationService;
import io.github.jukomu.feature.update.UpdateService;
import io.github.jukomu.platform.logging.ApplicationLogging;
import io.github.jukomu.platform.permission.PermissionService;
import io.github.jukomu.platform.permission.PermissionState;
import io.github.jukomu.platform.persistence.SettingsStore;
import io.github.jukomu.runtime.AppRuntime;
import io.github.jukomu.runtime.JmcomicSessionManager;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * @author JUKOMU
 * @Description: 应用相关插件
 * @Project: jq-viewer
 * @Date: 2026/4/22
 */
@CapacitorPlugin(name = "JqViewer")
public class JqViewerPlugin extends Plugin {
    private static final Logger LOGGER = LoggerFactory.getLogger(JqViewerPlugin.class);
    private int imageConcurrency = 6;
    private int downloadConcurrency = 6;
    private final CacheCapacityPolicy cacheCapacityPolicy = new CacheCapacityPolicy();
    private AppRuntime runtime;

    // ---- 权限相关 ----
    private static JqViewerPlugin instance;
    private PermissionService permissionService;

    // ---- 服务 ----
    private PreloadService preloadService;
    private SettingsService settingsService;
    private DownloadService downloadService;
    private CachePluginHandler cacheHandler;
    private DownloadCommandPort downloadCommandPort;
    private DownloadPluginHandler downloadHandler;
    private FavoritePluginHandler favoriteHandler;
    private FeatureEventAdapter featureEventAdapter;
    private HistoryPluginHandler historyHandler;
    private ReaderPluginHandler readerHandler;
    private ReaderSnapshotCoverService readerSnapshotCovers;
    private SettingsPluginHandler settingsHandler;
    private SystemPluginHandler systemHandler;
    private LocalFilePluginHandler localFileHandler;
    private RuntimeException localFileStartupError;
    private ExportEventSink exportEventSink;
    private UpdateService updateService;
    private Consumer<UpdateService.Snapshot> updateProgressSink;
    private UpdatePluginHandler updateHandler;

    // ---- 下载相关 ----
    private DownloadStore downloadDb;

    @Override
    public void load() {
        long startedAt = System.nanoTime();
        LOGGER.info("jq_viewer_plugin event=load phase=start");
        ApplicationLogging.initialize(getContext());
        this.featureEventAdapter = new FeatureEventAdapter(
            (eventName, event) -> notifyListeners(eventName, event));
        this.readerHandler = new ReaderPluginHandler(
            this::getActivity,
            () -> getBridge() == null ? null : getBridge().getWebView(),
            () -> settingsService,
            event -> notifyListeners("volumeKey", event),
            event -> notifyListeners("launchRoute", event));
        instance = this;
        this.permissionService = new PermissionService();

        Context ctx = getContext();
        readerSnapshotCovers = new ReaderSnapshotCoverService(new java.io.File(ctx.getCacheDir(), "cover-http"));
        SettingsStore settingsDb = SettingsStore.getInstance(ctx);

        // 读取下载公开设置 → 权限检查 → FileStore
        boolean downloadPublic = settingsDb.getBoolean("download_public", false);
        downloadDb = DownloadStore.getInstance(ctx);

        // API 感知的权限检查：决定实际使用的目录
        boolean usePublicDir = downloadPublic;
        if (downloadPublic) {
            PermissionState state = permissionService.checkState(ctx);
            if (!state.granted) {
                if (state.apiLevel >= Build.VERSION_CODES.M && state.apiLevel < Build.VERSION_CODES.Q) {
                    // API 23-28：启动时主动请求 WRITE_EXTERNAL_STORAGE
                    LOGGER.warn(
                        "公开下载已开启但缺少 " + state.permissionType + "，启动时请求权限");
                    ActivityCompat.requestPermissions(getActivity(),
                        new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                        PermissionService.REQUEST_WRITE_STORAGE);
                } else {
                    // API 30+：不自动跳转系统设置，静默回退
                    LOGGER.warn(
                        "公开下载已开启但缺少 " + state.permissionType + "，回退到私有目录");
                }
                usePublicDir = false;
                settingsDb.putString("download_public", "false");
            }
        }
        FileStore.getInstance().init(ctx, downloadDb, usePublicDir);
        ImageCache.getInstance().initDiskCache(ctx);

        // 初始化历史记录数据库
        HistoryStore historyStore = HistoryStore.getInstance(ctx);
        historyHandler = new HistoryPluginHandler(historyStore);
        FavoriteStore favoriteStore = FavoriteStore.getInstance(ctx);
        favoriteHandler = new FavoritePluginHandler(favoriteStore);
        try {
            LocalFileStore.getInstance(ctx).getReadableDatabase();
            try {
                PdfPageCache.getInstance(ctx);
            } catch (RuntimeException error) {
                LOGGER.warn("初始化 PDF 页面缓存失败，继续启动", error);
            }
            ExportService exportService = null;
            try {
                exportService = ExportService.getInstance(ctx);
                this.exportEventSink = snapshot -> {
                    if (snapshot == null) return;
                    try {
                        notifyListeners("exportProgress", JSObject.fromJSONObject(snapshot));
                    } catch (Exception error) {
                        LOGGER.warn("发布文件导出进度失败", error);
                    }
                };
                exportService.attachEventSink(exportEventSink);
            } catch (RuntimeException error) {
                LOGGER.warn("初始化文件导出服务失败，继续提供本地文件功能", error);
            }
            if (exportService != null) {
                exportService.reconcileOnStartup();
            }
        } catch (RuntimeException error) {
            localFileStartupError = error;
            LOGGER.error("本地文件初始化失败，保留历史、阅读和其他本地功能", error);
        }

        boolean runtimeExists = AppRuntime.exists();
        if (!runtimeExists) {
            // 仅进程首次初始化时清理上次进程遗留的下载任务。
            // 启动恢复使用全部活动任务，不能受页面分页窗口限制。
            List<JSONObject> zombieTasks = downloadDb.getActiveTasks();
            for (JSONObject t : zombieTasks) {
                String s = t.optString("status");
                if ("queued".equals(s) || "downloading".equals(s)
                    || "paused".equals(s) || "verifying".equals(s)) {
                    String albumId = t.optString("albumId");
                    String chapterId = t.optString("chapterId");
                    try {
                        FileStore.validateChapterIds(albumId, chapterId);
                    } catch (IllegalArgumentException error) {
                        LOGGER.warn("跳过章节标识无效的遗留任务: "
                            + t.optString("taskId"), error);
                        continue;
                    }
                    FileStore.getInstance().deleteChapter(albumId, chapterId);
                }
            }

            downloadDb.validateOnStartup();
        }

        // 读取用户期望容量，通过统一策略初始化实际缓存上限
        long userCacheMb = settingsDb.getLong("cache_capacity_mb",
            CacheCapacityPolicy.DEFAULT_REQUESTED_MB);
        applyCachePolicy(userCacheMb, CacheCapacityPolicy.PressureLevel.NORMAL);
        logCachePolicy("initialize");

        // 读取并发数设置并初始化进程级运行时
        imageConcurrency = SettingsService.normalizeConcurrency(
            settingsDb.getInt("preload_concurrency", SettingsService.DEFAULT_CONCURRENCY));
        downloadConcurrency = SettingsService.normalizeConcurrency(
            settingsDb.getInt("download_concurrency", SettingsService.DEFAULT_CONCURRENCY));
        localFileHandler = new LocalFilePluginHandler(ctx, downloadDb);

        JmcomicSessionManager sessionManager = JmcomicSessionManager.getOrCreate(
            ctx, downloadConcurrency);
        runtime = AppRuntime.getOrCreate(ctx, settingsDb, downloadDb,
            FileStore.getInstance(), ImageCache.getInstance(), cacheCapacityPolicy,
            imageConcurrency, sessionManager);
        runtime.attachEventSinks(
            featureEventAdapter, featureEventAdapter, featureEventAdapter);

        // 系统能力由本地 Plugin 承载；网络客户端生命周期由 JmcomicPlugin 管理。
        this.systemHandler = new SystemPluginHandler(
            ctx,
            this::getActivity,
            permissionService,
            sessionManager::getClient,
            event -> {
            },
            (permission, requestCode) -> ActivityCompat.requestPermissions(
                getActivity(), new String[]{permission}, requestCode));

        // 初始化服务
        DownloadRelocationService relocationService = new DownloadRelocationService(
            ctx, settingsDb, FileStore.getInstance());
        this.settingsService = new SettingsService(settingsDb, downloadDb,
            relocationService, permissionService, ctx,
            runtime.getRelocationEventSink(), ImageCache.getInstance());
        this.preloadService = runtime.getPreloadService();
        this.cacheHandler = new CachePluginHandler(preloadService);
        this.settingsHandler = new SettingsPluginHandler(settingsService);
        this.downloadService = runtime.getDownloadService();
        this.updateService = runtime.getUpdateService();
        this.updateProgressSink = snapshot ->
            notifyListeners("updateProgress", snapshot.toJson());
        this.updateService.setProgressSink(updateProgressSink);
        this.updateHandler = new UpdatePluginHandler(updateService, this::getActivity);
        this.downloadCommandPort = new DownloadCommandAdapter(downloadService);
        DownloadCommandRouter.getInstance().attach(downloadCommandPort);
        this.downloadHandler = new DownloadPluginHandler(downloadService);
        this.preloadService.setMemoryPressureLevel(CacheCapacityPolicy.PressureLevel.NORMAL);
        LOGGER.info("jq_viewer_plugin event=load phase=complete runtimeReady={} "
                + "localFileReady={} durationMs={}", runtime != null,
            localFileHandler != null && localFileStartupError == null, elapsedMs(startedAt));

    }

    @Override
    protected void handleOnResume() {
        long startedAt = System.nanoTime();
        LOGGER.info("jq_viewer_plugin event=resume phase=start");
        super.handleOnResume();
        readerHandler.setHostResumed(true);
        if (updateService != null) {
            updateService.onHostResume(getActivity());
        }
        if (preloadService == null) {
            LOGGER.warn("jq_viewer_plugin event=resume phase=complete result=skipped "
                + "reason=runtime_not_ready durationMs={}", elapsedMs(startedAt));
            return;
        }
        long requestedMb = SettingsStore.getInstance(getContext()).getLong(
            "cache_capacity_mb", CacheCapacityPolicy.DEFAULT_REQUESTED_MB);
        applyCachePolicy(requestedMb, CacheCapacityPolicy.PressureLevel.NORMAL);
        logCachePolicy("foreground-resume");
        LOGGER.info("jq_viewer_plugin event=resume phase=complete result=ready durationMs={}",
            elapsedMs(startedAt));
    }

    @Override
    protected void handleOnPause() {
        readerHandler.setHostResumed(false);
        super.handleOnPause();
    }

    @Override
    protected void handleOnDestroy() {
        long startedAt = System.nanoTime();
        LOGGER.info("jq_viewer_plugin event=destroy phase=start");
        readerSnapshotCovers.close();
        if (readerHandler != null) {
            readerHandler.destroy();
        }

        if (systemHandler != null) {
            systemHandler.destroy();
        }
        if (updateService != null && updateProgressSink != null) {
            updateService.clearProgressSink(updateProgressSink);
            updateProgressSink = null;
        }
        if (runtime != null) {
            runtime.detachEventSinks(
                featureEventAdapter, featureEventAdapter, featureEventAdapter);
        }
        DownloadCommandRouter.getInstance().detach(downloadCommandPort);
        if (exportEventSink != null) {
            ExportService.getInstance(getContext()).detachEventSink(exportEventSink);
        }
        if (instance == this) {
            instance = null;
        }

        if (localFileHandler != null) {
            localFileHandler.destroy();
        }
        // 图片、网络和下载准备 executor 由 AppRuntime 持有。
        LOGGER.info("jq_viewer_plugin event=destroy phase=complete result=detached durationMs={}",
            elapsedMs(startedAt));
    }

    private static long elapsedMs(long startedAt) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
    }

    static int pdfFolderGrantFlags(boolean canGrantUri) {
        return LocalFilePluginHandler.pdfFolderGrantFlags(canGrantUri);
    }

    @PluginMethod
    public void readReaderSnapshotCover(PluginCall call) {
        try {
            readerSnapshotCovers.read(call.getString("requestId"), call.getString("url"),
                call.getInt("timeoutMs", 0)).whenComplete((cover, error) -> {
                if (error instanceof CancellationException) {
                    call.reject("读取封面已取消", "cancelled");
                    return;
                }
                if (error != null) {
                    call.reject("读取快照封面失败：" + error.getMessage(), "network");
                    return;
                }
                JSObject result = new JSObject();
                result.put("data", Base64.encodeToString(cover.bytes(), Base64.NO_WRAP));
                result.put("mimeType", cover.mimeType());
                call.resolve(result);
            });
        } catch (IllegalArgumentException error) {
            call.reject(error.getMessage(), "invalid-request", error);
        }
    }

    @PluginMethod
    public void cancelReaderSnapshotCover(PluginCall call) {
        String requestId = call.getString("requestId");
        if (requestId == null || requestId.isEmpty()) {
            call.reject("缺少封面请求标识", "invalid-request");
            return;
        }
        readerSnapshotCovers.cancel(requestId);
        call.resolve();
    }

    @PluginMethod
    public void getLogs(PluginCall call) {
        try {
            JSONObject data = call.getData();
            long fromLine = data.optLong("fromLine", 0L);
            long fromOffset = data.optLong("fromOffset", 0L);
            ApplicationLogging.LogSnapshot snapshot =
                ApplicationLogging.readCurrent(getContext(), fromLine, fromOffset);
            JSObject result = new JSObject();
            result.put("fileName", snapshot.fileName());
            result.put("updatedAt", snapshot.updatedAt());
            result.put("nextLine", snapshot.nextLine());
            result.put("nextOffset", snapshot.nextOffset());
            result.put("content", snapshot.content());
            result.put("reset", snapshot.reset());
            call.resolve(result);
        } catch (Exception error) {
            LOGGER.error("读取应用日志失败", error);
            call.reject("读取应用日志失败", "LOG_READ_FAILED", error);
        }
    }

    @PluginMethod
    public void listLogFiles(PluginCall call) {
        systemHandler.listLogFiles(call);
    }

    @PluginMethod
    public void exportLogFiles(PluginCall call) {
        systemHandler.exportLogFiles(call);
    }

    /**
     * 请求存储权限（根据 API 版本选择最合适的权限）。
     * 返回 { granted: boolean, permissionType: string, apiLevel: int }
     */
    @PluginMethod
    public void requestManageStorage(PluginCall call) {
        systemHandler.requestManageStorage(call);
    }

    /**
     * 供 MainActivity.onRequestPermissionsResult 调用。
     */
    public void handlePermissionResult(int requestCode, String[] permissions,
                                       int[] grantResults) {
        systemHandler.handlePermissionResult(requestCode, permissions, grantResults);
    }

    /**
     * 供 MainActivity.onActivityResult 调用，处理图片选择结果并执行 OCR。
     */
    public void handleActivityResult(int requestCode, int resultCode, Intent data) {
        systemHandler.handleActivityResult(requestCode, resultCode, data);
    }

    public static JqViewerPlugin getInstance() {
        return instance;
    }

    public static void setPendingLaunchRoute(String route) {
        ReaderPluginHandler.setPendingLaunchRoute(route);
        JqViewerPlugin plugin = instance;
        if (plugin != null) {
            plugin.notifyLaunchRoute(route);
        }
    }

    // ---- 自适应缓存容量 ----

    private CacheCapacityPolicy.Result calculateCacheCapacity(long requestedMb,
                                                              CacheCapacityPolicy.PressureLevel pressureLevel) {
        ActivityManager am = (ActivityManager) getContext()
            .getSystemService(Context.ACTIVITY_SERVICE);
        boolean lowRam = am != null && am.isLowRamDevice();
        return cacheCapacityPolicy.calculate(requestedMb, Runtime.getRuntime().maxMemory(),
            lowRam, pressureLevel, ImageCache.getInstance().getSpaceSnapshot());
    }

    private void applyCachePolicy(long requestedMb,
                                  CacheCapacityPolicy.PressureLevel pressureLevel) {
        ImageCache.getInstance().applyPolicy(calculateCacheCapacity(requestedMb, pressureLevel));
        if (preloadService != null) preloadService.setMemoryPressureLevel(pressureLevel);
    }

    private void logCachePolicy(String event) {
        ImageCache.CacheStats stats = ImageCache.getInstance().getStats();
        LOGGER.info("缓存策略: requestedMb=" + stats.requestedMb
            + ", effectiveMb=" + stats.effectiveMb
            + ", currentMb=" + Math.round(stats.currentBytes / (1024.0 * 1024.0))
            + ", maxHeapMb=" + stats.maxHeapMb
            + ", safeRatio=" + stats.safeRatio
            + ", pressureLevel=" + stats.pressureLevel
            + ", temporaryClamp=" + stats.temporaryClamp
            + ", reason=" + stats.reason + ", event=" + event);
    }

    /**
     * 由 MainActivity.onTrimMemory/onLowMemory 调用，根据系统内存压力缩减缓存。
     */
    public void onMemoryPressure(int level) {
        CacheCapacityPolicy.PressureLevel pressureLevel;
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            pressureLevel = CacheCapacityPolicy.PressureLevel.COMPLETE;
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            pressureLevel = CacheCapacityPolicy.PressureLevel.MODERATE;
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            pressureLevel = CacheCapacityPolicy.PressureLevel.BACKGROUND;
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            pressureLevel = CacheCapacityPolicy.PressureLevel.UI_HIDDEN;
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            pressureLevel = CacheCapacityPolicy.PressureLevel.RUNNING_CRITICAL;
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            pressureLevel = CacheCapacityPolicy.PressureLevel.RUNNING_LOW;
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            pressureLevel = CacheCapacityPolicy.PressureLevel.RUNNING_MODERATE;
        } else {
            pressureLevel = CacheCapacityPolicy.PressureLevel.NORMAL;
        }

        long requestedMb = SettingsStore.getInstance(getContext()).getLong(
            "cache_capacity_mb", CacheCapacityPolicy.DEFAULT_REQUESTED_MB);
        applyCachePolicy(requestedMb, pressureLevel);

        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            ImageCache.getInstance().clearMemory();
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            ImageCache.getInstance().trimToFraction(0.2);
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            ImageCache.getInstance().trimToFraction(0.2);
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            ImageCache.getInstance().trimToFraction(0.5);
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            ImageCache.getInstance().trimToFraction(0.2);
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            ImageCache.getInstance().trimToFraction(0.5);
        }
        logCachePolicy("trim-memory-" + level);
    }

    @PluginMethod
    public void pickImageAndOcr(PluginCall call) {
        systemHandler.pickImageAndOcr(call);
    }

    @PluginMethod
    public void pickFolder(PluginCall call) {
        systemHandler.pickFolder(call);
    }

    @PluginMethod
    public void checkNotificationPermission(PluginCall call) {
        systemHandler.checkNotificationPermission(call);
    }

    @PluginMethod
    public void requestNotificationPermission(PluginCall call) {
        systemHandler.requestNotificationPermission(call);
    }

    @PluginMethod
    public void openNotificationSettings(PluginCall call) {
        systemHandler.openNotificationSettings(call);
    }

    @PluginMethod
    public void checkUpdate(PluginCall call) {
        updateHandler.checkUpdate(call);
    }

    @PluginMethod
    public void startUpdate(PluginCall call) {
        updateHandler.startUpdate(call);
    }

    @PluginMethod
    public void cancelUpdate(PluginCall call) {
        updateHandler.cancelUpdate(call);
    }

    @PluginMethod
    public void getUpdateState(PluginCall call) {
        updateHandler.getUpdateState(call);
    }

    @PluginMethod
    public void installUpdate(PluginCall call) {
        updateHandler.installUpdate(call);
    }

    @PluginMethod
    public void requestInstallPermission(PluginCall call) {
        updateHandler.requestInstallPermission(call);
    }

    @PluginMethod
    public void checkFilesExist(PluginCall call) {
        systemHandler.checkFilesExist(call);
    }

    @PluginMethod
    public void getExternalStoragePath(PluginCall call) {
        systemHandler.getExternalStoragePath(call);
    }

    @PluginMethod
    public void preloadImages(PluginCall call) {
        cacheHandler.preloadImages(call);
    }

    /**
     * 取消阅读页图片预载会话。
     */
    @PluginMethod
    public void cancelPreload(PluginCall call) {
        cacheHandler.cancelPreload(call);
    }

    @PluginMethod
    public void retryImage(PluginCall call) {
        cacheHandler.retryImage(call);
    }

    // @PluginMethod  // 暂不暴露给 Vue，后续需要时取消注释
    public void clearPhotoCache(PluginCall call) {
        String photoId = call.getString("photoId");
        if (photoId == null || photoId.isEmpty()) {
            call.reject("photoId is required");
            return;
        }
        preloadService.clearPhotoCache(photoId);
        JSObject ret = new JSObject();
        ret.put("success", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void setCacheCapacity(PluginCall call) {
        cacheHandler.setCacheCapacity(call);
    }

    @PluginMethod
    public void getCacheCapacityInfo(PluginCall call) {
        cacheHandler.getCacheCapacityInfo(call);
    }

    @PluginMethod
    public void getImageCacheContents(PluginCall call) {
        cacheHandler.getImageCacheContents(call);
    }

    @PluginMethod
    public void clearImageCache(PluginCall call) {
        cacheHandler.clearImageCache(call);
    }

    @PluginMethod
    public void setDownloadConcurrency(PluginCall call) {
        settingsHandler.setDownloadConcurrency(call);
    }

    @PluginMethod
    public void setPreloadConcurrency(PluginCall call) {
        settingsHandler.setPreloadConcurrency(call);
    }

    @PluginMethod
    public void setDownloadPublic(PluginCall call) {
        settingsHandler.setDownloadPublic(call);
    }

    @PluginMethod
    public void getDownloadPublic(PluginCall call) {
        settingsHandler.getDownloadPublic(call);
    }

    @PluginMethod
    public void getAllSettings(PluginCall call) {
        settingsHandler.getAllSettings(call);
    }

    @PluginMethod
    public void getImageRoutePreference(PluginCall call) {
        settingsHandler.getImageRoutePreference(call);
    }

    @PluginMethod
    public void setApiRoutePreference(PluginCall call) {
        settingsHandler.setApiRoutePreference(call);
    }

    @PluginMethod
    public void setImageRoutePreference(PluginCall call) {
        settingsHandler.setImageRoutePreference(call);
    }

    @PluginMethod
    public void setReaderPreloadPages(PluginCall call) {
        settingsHandler.setReaderPreloadPages(call);
    }

    @PluginMethod
    public void setOcrEnabled(PluginCall call) {
        settingsHandler.setOcrEnabled(call);
    }

    // ========== 阅读器设置 ==========

    @PluginMethod
    public void setReaderDisplayMode(PluginCall call) {
        readerHandler.setReaderDisplayMode(call);
    }

    @PluginMethod
    public void setReaderWidthPercent(PluginCall call) {
        readerHandler.setReaderWidthPercent(call);
    }

    @PluginMethod
    public void setReaderScreenOrientation(PluginCall call) {
        readerHandler.setReaderScreenOrientation(call);
    }

    @PluginMethod
    public void setReaderBrightness(PluginCall call) {
        readerHandler.setReaderBrightness(call);
    }

    @PluginMethod
    public void setReaderKeepScreenOn(PluginCall call) {
        readerHandler.setReaderKeepScreenOn(call);
    }

    @PluginMethod
    public void setReaderVolumeNavigation(PluginCall call) {
        readerHandler.setReaderVolumeNavigation(call);
    }

    @PluginMethod
    public void setReaderAutoShowToolbarAtEnd(PluginCall call) {
        readerHandler.setReaderAutoShowToolbarAtEnd(call);
    }

    @PluginMethod
    public void setReaderAutoPlayInterval(PluginCall call) {
        readerHandler.setReaderAutoPlayInterval(call);
    }

    @PluginMethod
    public void setReaderAutoPlayActive(PluginCall call) {
        readerHandler.setReaderAutoPlayActive(call);
    }

    @PluginMethod
    public void setReaderFullscreen(PluginCall call) {
        readerHandler.setReaderFullscreen(call);
    }

    @PluginMethod
    public void setReaderState(PluginCall call) {
        readerHandler.setReaderState(call);
    }

    public boolean isReaderActive() {
        return readerHandler.isReaderActive();
    }

    public boolean isVolumeNavigationEnabled() {
        return readerHandler.isVolumeNavigationEnabled();
    }

    public boolean isReaderAutoPlayActive() {
        return readerHandler.isReaderAutoPlayActive();
    }

    public boolean isReaderVertical() {
        return readerHandler.isReaderVertical();
    }

    public void notifyVolumeKey(String direction) {
        readerHandler.notifyVolumeKey(direction);
    }

    public void notifyLaunchRoute(String route) {
        readerHandler.notifyLaunchRoute(route);
    }

    @PluginMethod
    public void consumeLaunchRoute(PluginCall call) {
        readerHandler.consumeLaunchRoute(call);
    }

    // ========== 下载相关 ==========

    @SuppressLint("NewApi")
    @PluginMethod
    public void downloadChapter(PluginCall call) {
        downloadHandler.downloadChapter(call);
    }

    @PluginMethod
    public void getDownloadTasksPage(PluginCall call) {
        downloadHandler.getDownloadTasksPage(call);
    }

    @PluginMethod
    public void getCompletedDownloadAlbumIds(PluginCall call) {
        downloadHandler.getCompletedDownloadAlbumIds(call);
    }

    @PluginMethod
    public void getDownloadTaskStatuses(PluginCall call) {
        downloadHandler.getDownloadTaskStatuses(call);
    }

    @PluginMethod
    public void getCompletedDownloadChapters(PluginCall call) {
        downloadHandler.getCompletedDownloadChapters(call);
    }

    @PluginMethod
    public void getActiveDownloadProgress(PluginCall call) {
        downloadHandler.getActiveDownloadProgress(call);
    }

    @PluginMethod
    public void getDownloadedResourceKeys(PluginCall call) {
        downloadHandler.getDownloadedResourceKeys(call);
    }

    @PluginMethod
    public void clearDownloadTasks(PluginCall call) {
        downloadHandler.clearDownloadTasks(call);
    }

    @PluginMethod
    public void cancelDownload(PluginCall call) {
        downloadHandler.cancelDownload(call);
    }

    @PluginMethod
    public void pauseDownload(PluginCall call) {
        downloadHandler.pauseDownload(call);
    }

    @PluginMethod
    public void resumeDownload(PluginCall call) {
        downloadHandler.resumeDownload(call);
    }

    @PluginMethod
    public void deleteDownloaded(PluginCall call) {
        downloadHandler.deleteDownloaded(call);
    }

    @PluginMethod
    public void removeRetainedDownload(PluginCall call) {
        downloadHandler.removeRetainedDownload(call);
    }

    @PluginMethod
    public void getDownloadedPhoto(PluginCall call) {
        downloadHandler.getDownloadedPhoto(call);
    }

    // ========== 浏览历史 ==========

    @PluginMethod
    public void getBrowseHistory(PluginCall call) {
        historyHandler.getBrowseHistory(call);
    }

    @PluginMethod
    public void getBrowseHistoryOverview(PluginCall call) {
        historyHandler.getBrowseHistoryOverview(call);
    }

    @PluginMethod
    public void recordBrowse(PluginCall call) {
        historyHandler.recordBrowse(call);
    }

    @PluginMethod
    public void clearBrowseHistory(PluginCall call) {
        historyHandler.clearBrowseHistory(call);
    }

    @PluginMethod
    public void deleteBrowseItem(PluginCall call) {
        historyHandler.deleteBrowseItem(call);
    }

    // ========== 解析历史 ==========

    @PluginMethod
    public void getParseHistory(PluginCall call) {
        historyHandler.getParseHistory(call);
    }

    @PluginMethod
    public void addParseHistory(PluginCall call) {
        historyHandler.addParseHistory(call);
    }

    @PluginMethod
    public void clearParseHistory(PluginCall call) {
        historyHandler.clearParseHistory(call);
    }

    @PluginMethod
    public void deleteParseItem(PluginCall call) {
        historyHandler.deleteParseItem(call);
    }

    // ========== 离线收藏夹 ==========

    @PluginMethod
    public void getOfflineFolders(PluginCall call) {
        favoriteHandler.getOfflineFolders(call);
    }

    @PluginMethod
    public void createOfflineFolder(PluginCall call) {
        favoriteHandler.createOfflineFolder(call);
    }

    @PluginMethod
    public void renameOfflineFolder(PluginCall call) {
        favoriteHandler.renameOfflineFolder(call);
    }

    @PluginMethod
    public void deleteOfflineFolder(PluginCall call) {
        favoriteHandler.deleteOfflineFolder(call);
    }

    @PluginMethod
    public void addOfflineFavorite(PluginCall call) {
        favoriteHandler.addOfflineFavorite(call);
    }

    @PluginMethod
    public void removeOfflineFavorite(PluginCall call) {
        favoriteHandler.removeOfflineFavorite(call);
    }

    @PluginMethod
    public void getOfflineFavorites(PluginCall call) {
        favoriteHandler.getOfflineFavorites(call);
    }

    @PluginMethod
    public void getAllOfflineFavorites(PluginCall call) {
        favoriteHandler.getAllOfflineFavorites(call);
    }

    @PluginMethod
    public void getOfflineFavoritesTotalCount(PluginCall call) {
        favoriteHandler.getOfflineFavoritesTotalCount(call);
    }

    @PluginMethod
    public void getAllOfflineFavoritesMerged(PluginCall call) {
        favoriteHandler.getAllOfflineFavoritesMerged(call);
    }

    @PluginMethod
    public void moveAllOfflineFavorites(PluginCall call) {
        favoriteHandler.moveAllOfflineFavorites(call);
    }

    @PluginMethod
    public void copyOfflineFolder(PluginCall call) {
        favoriteHandler.copyOfflineFolder(call);
    }

    @PluginMethod
    public void addOfflineFavoritesBatch(PluginCall call) {
        favoriteHandler.addOfflineFavoritesBatch(call);
    }

    @PluginMethod
    public void mergeOfflineAllToFolder(PluginCall call) {
        favoriteHandler.mergeOfflineAllToFolder(call);
    }

    // ========== 离线收藏夹容灾备份 ==========

    @PluginMethod
    public void saveOfflineBackup(PluginCall call) {
        favoriteHandler.saveOfflineBackup(call);
    }

    @PluginMethod
    public void loadOfflineBackup(PluginCall call) {
        favoriteHandler.loadOfflineBackup(call);
    }

    @PluginMethod
    public void deleteOfflineBackup(PluginCall call) {
        favoriteHandler.deleteOfflineBackup(call);
    }

    @PluginMethod
    public void listOfflineBackupKeys(PluginCall call) {
        favoriteHandler.listOfflineBackupKeys(call);
    }

    private void callLocalFileHandler(PluginCall call, Consumer<PluginCall> command) {
        if (localFileStartupError != null) {
            call.reject("本地文件初始化失败，请重启应用后重试", "LOCAL_FILE_INIT_FAILED",
                localFileStartupError);
            return;
        }
        command.accept(call);
    }

    // ========== 文件导出 ==========

    // ========== PDF 导入 ==========

    @PluginMethod
    public void scanImportableFiles(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::scanImportableFiles);
    }

    @PluginMethod
    public void importLocalFiles(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::importLocalFiles);
    }

    @PluginMethod
    public void getImportedLocalFiles(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::getImportedLocalFiles);
    }

    @PluginMethod
    public void updateLocalEpisodeType(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::updateLocalEpisodeType);
    }

    @PluginMethod
    public void deleteImportedLocalFile(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::deleteImportedLocalFile);
    }

    @PluginMethod
    public void getLocalFiles(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::getLocalFiles);
    }

    @PluginMethod
    public void refreshLocalFileAvailability(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::refreshLocalFileAvailability);
    }

    @PluginMethod
    public void inspectLocalFileForDeletion(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::inspectLocalFileForDeletion);
    }

    @PluginMethod
    public void verifyLocalFile(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::verifyLocalFile);
    }

    @PluginMethod
    public void removeLocalFileFromLibrary(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::removeLocalFileFromLibrary);
    }

    @PluginMethod
    public void deleteLocalFile(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::deleteLocalFile);
    }

    @PluginMethod
    public void getLocalFileManagementState(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::getLocalFileManagementState);
    }

    @PluginMethod
    public void acknowledgeLocalFileDatabaseReset(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::acknowledgeLocalFileDatabaseReset);
    }

    @PluginMethod
    public void openLocalFile(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::openLocalFile);
    }

    @PluginMethod
    public void openLocalFileFolder(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::openLocalFileFolder);
    }

    @PluginMethod
    public void getPdfInfo(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::getPdfInfo);
    }

    @PluginMethod
    public void renderPdfPage(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::renderPdfPage);
    }

    @PluginMethod
    public void getCbzInfo(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::getCbzInfo);
    }

    @PluginMethod
    public void exportBatch(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::exportBatch);
    }

    @PluginMethod
    public void getExportTasks(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::getExportTasks);
    }

    @PluginMethod
    public void getExportTask(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::getExportTask);
    }

    @PluginMethod
    public void cancelExport(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::cancelExport);
    }

    @PluginMethod
    public void retryExport(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::retryExport);
    }

    @PluginMethod
    public void deleteExportTask(PluginCall call) {
        callLocalFileHandler(call, localFileHandler::deleteExportTask);
    }
}
