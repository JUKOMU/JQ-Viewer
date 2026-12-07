package io.github.jukomu.feature.settings;

import android.content.Context;
import io.github.jukomu.feature.cache.ImageCache;
import io.github.jukomu.feature.download.api.DownloadTaskReader;
import io.github.jukomu.feature.settings.relocation.DownloadRelocationService;
import io.github.jukomu.feature.settings.relocation.RelocationEventSink;
import io.github.jukomu.platform.permission.PermissionService;
import io.github.jukomu.platform.permission.PermissionState;
import io.github.jukomu.platform.persistence.SettingsStore;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 设置管理——读写应用设置并协调公开/私有下载目录切换。
 * 纯业务逻辑，不依赖 Capacitor API。
 */
public class SettingsService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SettingsService.class);
    public static final int DEFAULT_CONCURRENCY = 6;
    private static final int MIN_CONCURRENCY = 1;
    private static final int MAX_CONCURRENCY = 12;

    private final SettingsStore settingsDb;
    private final DownloadTaskReader downloadDb;
    private final DownloadRelocationService relocationService;
    private final PermissionService permissionService;
    private final Context context;
    private final RelocationEventSink relocationEventSink;
    private final ImageCache imageCache;

    public SettingsService(SettingsStore settingsDb, DownloadTaskReader downloadDb,
                           DownloadRelocationService relocationService,
                           PermissionService permissionService,
                           Context context, RelocationEventSink relocationEventSink,
                           ImageCache imageCache) {
        this.settingsDb = settingsDb;
        this.downloadDb = downloadDb;
        this.relocationService = relocationService;
        this.permissionService = permissionService;
        this.context = context;
        this.relocationEventSink = relocationEventSink;
        this.imageCache = imageCache;
    }

    // ---- 设置读写 ----

    public void setDownloadConcurrency(int n) {
        if (n < MIN_CONCURRENCY || n > MAX_CONCURRENCY) {
            throw new IllegalArgumentException("n must be between 1 and 12");
        }
        if (!settingsDb.putString("download_concurrency", String.valueOf(n))) {
            throw new IllegalStateException("保存下载并发设置失败");
        }
    }

    public void setPreloadConcurrency(int n) {
        if (n < MIN_CONCURRENCY || n > MAX_CONCURRENCY) {
            throw new IllegalArgumentException("n must be between 1 and 12");
        }
        if (!settingsDb.putString("preload_concurrency", String.valueOf(n))) {
            throw new IllegalStateException("保存预载并发设置失败");
        }
    }

    public boolean getDownloadPublic() {
        return settingsDb.getBoolean("download_public", false);
    }

    public JSONObject getAllSettings() {
        JSONObject ret = new JSONObject();
        try {
            ret.put("readerPreloadPages", settingsDb.getInt("reader_preload_pages", 15));
            ret.put("preloadConcurrency", normalizeConcurrency(
                settingsDb.getInt("preload_concurrency", DEFAULT_CONCURRENCY)));
            ret.put("downloadConcurrency", normalizeConcurrency(
                settingsDb.getInt("download_concurrency", DEFAULT_CONCURRENCY)));
            ret.put("downloadPublic", settingsDb.getBoolean("download_public", false));
            ImageCache.CacheStats cacheStats = imageCache.getStats();
            // 旧字段继续表示实际容量；新前端通过显式字段区分用户设置和当前上限。
            ret.put("cacheCapacityMb", cacheStats.effectiveMb);
            ret.put("cacheRequestedMb", cacheStats.requestedMb);
            ret.put("cacheEffectiveMb", cacheStats.effectiveMb);
            ret.put("cacheMaxHeapMb", cacheStats.maxHeapMb);
            ret.put("cacheTemporaryClamp", cacheStats.temporaryClamp);
            ret.put("cacheLimitReason", cacheStats.reason);
            ret.put("cacheMemoryCapacityMb", cacheStats.memoryCapacityMb);
            ret.put("cacheMemoryUsedMb", Math.round(cacheStats.memoryBytes / (1024.0 * 1024.0)));
            ret.put("cacheDiskCapacityMb", cacheStats.diskCapacityMb);
            ret.put("cacheDiskUsedMb", Math.round(cacheStats.diskUsedBytes / (1024.0 * 1024.0)));
            ret.put("cacheDiskReserveMb", cacheStats.diskReserveMb);
            ret.put("ocrEnabled", settingsDb.getBoolean("ocr_enabled", true));
            ret.put("readerDisplayMode", getReaderDisplayMode());
            ret.put("readerWidthPercent", getReaderWidthPercent());
            ret.put("readerScreenOrientation", getReaderScreenOrientation());
            ret.put("readerBrightness", getReaderBrightness());
            ret.put("readerKeepScreenOn", getReaderKeepScreenOn());
            ret.put("readerVolumeNavigation", getReaderVolumeNavigation());
            ret.put("readerAutoShowToolbarAtEnd", getReaderAutoShowToolbarAtEnd());
            ret.put("readerAutoPlayInterval", getReaderAutoPlayInterval());
            ret.put("apiRouteMode", getApiRouteMode());
            ret.put("apiRouteDomain", settingsDb.getString("api_route_domain") == null
                ? "" : settingsDb.getString("api_route_domain"));
            ret.put("imageRouteMode", getImageRouteMode());
            ret.put("imageRouteHost", getImageRouteHost());
        } catch (Exception e) {
            LOGGER.warn("构建全部设置信息失败", e);
        }
        return ret;
    }

    public String getApiRouteMode() {
        return "manual".equals(settingsDb.getString("api_route_mode")) ? "manual" : "auto";
    }

    public void setApiRoute(String mode, String domain) {
        if (!"auto".equals(mode) && !"manual".equals(mode)) {
            throw new IllegalArgumentException("mode must be auto or manual");
        }
        if ("manual".equals(mode) && (domain == null || domain.isBlank())) {
            throw new IllegalArgumentException("domain is required in manual mode");
        }
        settingsDb.putString("api_route_mode", mode);
        settingsDb.putString("api_route_domain", "manual".equals(mode) ? domain : "");
    }

    /**
     * 读取图片线路模式，未保存时默认为自动。
     */
    public String getImageRouteMode() {
        return "manual".equals(settingsDb.getString("image_route_mode")) ? "manual" : "auto";
    }

    /**
     * 读取当前图片线路 Host，未保存时返回空字符串。
     */
    public String getImageRouteHost() {
        String host = settingsDb.getString("image_route_host");
        return host == null ? "" : host;
    }

    /**
     * 保存图片线路模式与 Host，自动模式允许暂时没有选定 Host。
     */
    public void setImageRoute(String mode, String host) {
        if (!"auto".equals(mode) && !"manual".equals(mode)) {
            throw new IllegalArgumentException("mode must be auto or manual");
        }
        if ("manual".equals(mode) && (host == null || host.isBlank())) {
            throw new IllegalArgumentException("image host is required");
        }
        boolean modeSaved = settingsDb.putString("image_route_mode", mode);
        boolean hostSaved = settingsDb.putString("image_route_host", host == null ? "" : host);
        if (!modeSaved || !hostSaved) {
            throw new IllegalStateException("保存图片线路设置失败");
        }
    }

    public static int normalizeConcurrency(int value) {
        return value < MIN_CONCURRENCY || value > MAX_CONCURRENCY
            ? DEFAULT_CONCURRENCY : value;
    }

    public void setReaderPreloadPages(int n) {
        if (n < 5 || n > 50) {
            throw new IllegalArgumentException("n must be between 5 and 50");
        }
        settingsDb.putString("reader_preload_pages", String.valueOf(n));
    }

    public boolean getOcrEnabled() {
        return settingsDb.getBoolean("ocr_enabled", true);
    }

    public void setOcrEnabled(boolean enabled) {
        settingsDb.putString("ocr_enabled", String.valueOf(enabled));
    }

    // ---- 阅读器设置 ----

    public String getReaderDisplayMode() {
        String raw = settingsDb.getString("reader_display_mode");
        return (raw != null && !raw.isEmpty()) ? raw : "vertical";
    }

    public void setReaderDisplayMode(String mode) {
        if (!"vertical".equals(mode) && !"horizontal".equals(mode)) {
            throw new IllegalArgumentException("mode must be vertical or horizontal");
        }
        settingsDb.putString("reader_display_mode", mode);
    }

    private Integer getReaderWidthPercent() {
        String raw = settingsDb.getString("reader_width_percent");
        return raw == null || raw.isEmpty() ? null : Integer.valueOf(raw);
    }

    /**
     * 空字符串表示自动适配，0 表示隐藏图片。
     */
    public void setReaderWidthPercent(Integer value) {
        if (value != null && (value < 0 || value > 100)) {
            throw new IllegalArgumentException("value must be between 0 and 100");
        }
        if (!settingsDb.putString("reader_width_percent", value == null ? "" : value.toString())) {
            throw new IllegalStateException("保存显示宽度失败");
        }
    }

    public String getReaderScreenOrientation() {
        String raw = settingsDb.getString("reader_screen_orientation");
        return (raw != null && !raw.isEmpty()) ? raw : "auto";
    }

    public void setReaderScreenOrientation(String orientation) {
        if (!"auto".equals(orientation) && !"portrait".equals(orientation) && !"landscape".equals(orientation)) {
            throw new IllegalArgumentException("orientation must be auto, portrait, or landscape");
        }
        settingsDb.putString("reader_screen_orientation", orientation);
    }

    public float getReaderBrightness() {
        String raw = settingsDb.getString("reader_brightness");
        if (raw == null) return -1f;
        try {
            return Float.parseFloat(raw);
        } catch (NumberFormatException e) {
            return -1f;
        }
    }

    public void setReaderBrightness(float brightness) {
        if (brightness < -1f || brightness > 1f) {
            throw new IllegalArgumentException("brightness must be between -1 and 1");
        }
        settingsDb.putString("reader_brightness", String.valueOf(brightness));
    }

    public boolean getReaderKeepScreenOn() {
        return settingsDb.getBoolean("reader_keep_screen_on", true);
    }

    public void setReaderKeepScreenOn(boolean enabled) {
        settingsDb.putString("reader_keep_screen_on", String.valueOf(enabled));
    }

    public boolean getReaderVolumeNavigation() {
        return settingsDb.getBoolean("reader_volume_navigation", false);
    }

    public void setReaderVolumeNavigation(boolean enabled) {
        settingsDb.putString("reader_volume_navigation", String.valueOf(enabled));
    }

    public boolean getReaderAutoShowToolbarAtEnd() {
        return settingsDb.getBoolean("reader_auto_show_toolbar_at_end", true);
    }

    public void setReaderAutoShowToolbarAtEnd(boolean enabled) {
        settingsDb.putString("reader_auto_show_toolbar_at_end", String.valueOf(enabled));
    }

    public double getReaderAutoPlayInterval() {
        String raw = settingsDb.getString("reader_auto_play_interval");
        return raw == null ? 10 : Double.parseDouble(raw);
    }

    /**
     * 保存自动播放间隔；符号同时表示正常或反向播放。
     */
    public void setReaderAutoPlayInterval(double seconds) {
        if (!Double.isFinite(seconds) || Math.abs(seconds) < 0.1 || Math.abs(seconds) > 30) {
            throw new IllegalArgumentException("seconds must be between 0.1 and 30, excluding zero");
        }
        if (!settingsDb.putString("reader_auto_play_interval", String.valueOf(seconds))) {
            throw new IllegalStateException("保存自动播放间隔设置失败");
        }
    }

    // ---- 下载公开/私有切换 ----

    /**
     * 校验是否可以切换（权限 + 非终态任务检查）。
     *
     * @return null 表示校验通过；非 null 为错误消息。
     */
    public String validateSwitch(boolean open) {
        if (!open) return null;

        PermissionState state = permissionService.checkState(context);
        if (!state.granted) {
            if ("not_supported".equals(state.permissionType)) {
                return "Android 10 不支持公开下载。";
            }
            if ("MANAGE_EXTERNAL_STORAGE".equals(state.permissionType)) {
                return "需要\"所有文件访问权限\"。请先在系统设置中授权后重试。";
            }
            return "需要存储权限。请先调用 requestManageStorage 授权。";
        }

        if (downloadDb.hasActiveTasks()) return "有下载任务未完成，请等待全部完成或取消后再切换";
        return null;
    }

    /**
     * 执行文件搬迁（后台线程），并发布搬迁进度。
     */
    public void relocate(boolean open, RelocateCallback callback) {
        Thread t = new Thread(() -> {
            try {
                int moved = relocationService.relocate(open,
                    (current, total, phase, currentFile) -> {
                        if (relocationEventSink != null) {
                            relocationEventSink.onRelocationProgress(
                                current, total, phase, currentFile);
                        }
                    });

                settingsDb.putString("download_public", String.valueOf(open));

                JSONObject ret = new JSONObject();
                ret.put("success", true);
                ret.put("downloadPublic", open);
                ret.put("moved", moved);
                callback.onSuccess(ret);
            } catch (Exception e) {
                callback.onError(e.getMessage(), e);
            }
        }, "relocation-worker");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 搬迁结果回调——SettingsService 不用 ApiCallback，因为搬迁可能产生中间进度事件。
     */
    public interface RelocateCallback {
        void onSuccess(JSONObject result);

        void onError(String message, Exception e);
    }
}
