package io.github.jukomu.bridge;

import android.content.Context;
import com.getcapacitor.*;
import com.getcapacitor.annotation.CapacitorPlugin;
import io.github.jukomu.bridge.handler.ApiPluginHandler;
import io.github.jukomu.bridge.handler.AuthPluginHandler;
import io.github.jukomu.feature.catalog.ApiService;
import io.github.jukomu.feature.settings.SettingsService;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import io.github.jukomu.platform.persistence.SettingsStore;
import io.github.jukomu.runtime.ImageHostOptimizer;
import io.github.jukomu.runtime.JmcomicSessionManager;
import io.github.jukomu.runtime.ReadingApiRoutes;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;

/**
 * 在线功能JMComic插件。本地功能在 {@link JqViewerPlugin} 中。
 */
@CapacitorPlugin(name = "Jmcomic")
public class JmcomicPlugin extends Plugin {

    private static final String TAG = "JmcomicPlugin";
    private static final String CLIENT_UNAVAILABLE = "在线客户端不可用";

    private JmcomicSessionManager sessionManager;
    private JmcomicSessionManager.Listener sessionListener;
    private JmApiClient boundClient;
    private ApiSession apiSession;
    private ApiPluginHandler apiHandler;
    private AuthPluginHandler authHandler;

    @Override
    public void load() {
        Context context = getContext();
        SettingsStore settings = SettingsStore.getInstance(context);
        int downloadConcurrency = SettingsService.normalizeConcurrency(
            settings.getInt("download_concurrency", SettingsService.DEFAULT_CONCURRENCY));
        sessionManager = JmcomicSessionManager.getOrCreate(context, downloadConcurrency);
        sessionListener = new JmcomicSessionManager.Listener() {
            @Override
            public void onClientStateChanged(
                JmcomicSessionManager.ClientStateSnapshot snapshot,
                JmApiClient client) {
                bindClient(client);
                notifyListeners("clientStateChanged", clientStateJson(snapshot));
            }

            @Override
            public void onNetworkEvent(JmcomicSessionManager.NetworkEvent event) {
                notifyListeners("networkProbe", networkEventJson(event));
            }

            @Override
            public void onImageRouteEvent(String phase, String message,
                                          ImageHostOptimizer.Progress progress,
                                          ImageHostOptimizer.Result result) {
                notifyListeners("networkProbe",
                    imageRouteEventJson(phase, message, progress, result));
            }
        };
        sessionManager.attachListener(sessionListener);
    }

    @Override
    protected void handleOnDestroy() {
        if (sessionManager != null && sessionListener != null) {
            sessionManager.detachListener(sessionListener);
        }
        synchronized (this) {
            if (authHandler != null) {
                authHandler.invalidateSession();
            }
            if (apiSession != null) {
                apiSession.destroy();
                apiSession = null;
            }
            apiHandler = null;
            authHandler = null;
            boundClient = null;
        }
    }

    /**
     * 将图片线路测速进度转换为前端网络探测事件。
     */
    private JSObject imageRouteEventJson(
        String phase, String message, ImageHostOptimizer.Progress progress,
        ImageHostOptimizer.Result result
    ) {
        JSObject event = new JSObject();
        event.put("phase", phase);
        event.put("message", message);
        event.put("timestamp", System.currentTimeMillis());
        if (progress != null) {
            event.put("runId", progress.runId());
            event.put("revision", progress.revision());
            event.put("running", progress.running());
            if (progress.currentHost() != null) {
                event.put("currentHost", progress.currentHost());
            }
            if (progress.error() != null) event.put("error", progress.error());
            event.put("hosts", imageHostResultsJson(progress.hosts()));
        }
        if (result != null) {
            event.put("runId", result.runId());
            event.put("revision", result.revision());
            event.put("running", false);
            event.put("selectedHost", result.selectedHost());
            event.put("hosts", imageHostResultsJson(result.hosts()));
        }
        return event;
    }

    private JSArray imageHostResultsJson(java.util.List<ImageHostOptimizer.HostResult> results) {
        JSArray hosts = new JSArray();
        for (ImageHostOptimizer.HostResult host : results) {
            JSObject item = new JSObject();
            item.put("host", host.host());
            item.put("available", host.available());
            item.put("elapsedMs", host.elapsedMs());
            item.put("bytes", host.bytes());
            item.put("bytesPerSecond", host.bytesPerSecond());
            item.put("error", host.error());
            hosts.put(item);
        }
        return hosts;
    }

    /**
     * 返回当前图片线路测速快照，供页面重新打开时恢复进度。
     */
    @PluginMethod
    public void getImageRouteStatus(PluginCall call) {
        call.resolve(imageRouteStatusJson(ImageHostOptimizer.INSTANCE.status()));
    }

    private JSObject imageRouteStatusJson(ImageHostOptimizer.Progress progress) {
        return imageRouteEventJson("image_route_status", "", progress, null);
    }

    private synchronized void bindClient(JmApiClient client) {
        if (client == boundClient) return;
        if (authHandler != null) {
            authHandler.invalidateSession();
        }
        if (apiSession != null) {
            apiSession.destroy();
            apiSession = null;
        }
        apiHandler = null;
        authHandler = null;
        boundClient = null;
        if (client == null) return;

        apiSession = new ApiSession(client);
        ApiService apiService = apiSession.getApiService();
        PluginCallSession callSession = apiSession.getCallSession();
        apiHandler = new ApiPluginHandler(apiService, callSession);
        authHandler = new AuthPluginHandler(
            getContext(), apiService, client::getCookies, callSession,
            event -> notifyListeners("networkProbe", event));
        authHandler.clearAuthState(SettingsStore.getInstance(getContext()));
        AuthPluginHandler sessionAuth = authHandler;
        ReadingApiRoutes.of(client).setSessionRecovery(client::getUsedDomain, previousHost -> {
            if (previousHost.equals(client.getUsedDomain())) sessionAuth.restoreReadingSession();
            return client.getUsedDomain();
        });
        boundClient = client;
    }

    @PluginMethod
    public void getClientState(PluginCall call) {
        call.resolve(clientStateJson(sessionManager.getClientState()));
    }

    /**
     * Kept for older web bundles while getClientState is rolled out.
     */
    @PluginMethod
    public void getInitStatus(PluginCall call) {
        JSObject result = new JSObject();
        result.put("complete", sessionManager.getClient() != null);
        call.resolve(result);
    }

    @PluginMethod
    public void getDomainStates(PluginCall call) {
        JmApiClient client = requireClient(call);
        if (client == null) return;
        try {
            call.resolve(domainStatesJson(ReadingApiRoutes.of(client).states()));
        } catch (RuntimeException error) {
            call.reject("获取域名状态失败，请稍后重试", error);
        }
    }

    @PluginMethod
    public void getUsedDomain(PluginCall call) {
        JmApiClient client = requireClient(call);
        if (client == null) return;
        JSObject result = new JSObject();
        result.put("domain", client.getUsedDomain());
        call.resolve(result);
    }

    @PluginMethod
    public void applyApiRoute(PluginCall call) {
        JmApiClient client = requireClient(call);
        if (client == null) return;
        try {
            String previousDomain = client.getUsedDomain();
            String mode = call.getString("mode");
            if ("auto".equals(mode)) {
                ReadingApiRoutes.of(client).select(client, null);
            } else if ("manual".equals(mode)) {
                String domain = call.getString("domain");
                if (domain == null || domain.isBlank()) {
                    call.reject("domain is required in manual mode");
                    return;
                }
                ReadingApiRoutes.of(client).select(client, domain);
            } else {
                call.reject("mode must be auto or manual");
                return;
            }
            JSObject result = new JSObject();
            String domain = client.getUsedDomain();
            result.put("domain", domain);
            call.resolve(result);
            if (authHandler != null && !java.util.Objects.equals(previousDomain, domain)) {
                authHandler.reauthenticateAfterRouteChange();
            }
        } catch (RuntimeException error) {
            call.reject(error.getMessage(), error);
        }
    }

    @PluginMethod
    public void reprobeDomains(PluginCall call) {
        sessionManager.retryOrReprobe();
        call.resolve();
    }

    @PluginMethod
    public void measureLatency(PluginCall call) {
        JmApiClient client = requireClient(call);
        if (client == null) return;
        try {
            JSArray items = new JSArray();
            for (Map.Entry<String, Integer> entry : client.getDomainLatency().entrySet()) {
                JSObject item = new JSObject();
                item.put("domain", entry.getKey());
                int latency = entry.getValue();
                item.put("latencyMs", latency == -1 ? 0 : latency);
                item.put("timedOut", latency == -1);
                items.put(item);
            }
            JSObject result = new JSObject();
            result.put("results", items);
            call.resolve(result);
        } catch (RuntimeException error) {
            call.reject("测速失败，请稍后重试", error);
        }
    }

    @PluginMethod
    public void measureDomainLatency(PluginCall call) {
        JmApiClient client = requireClient(call);
        if (client == null) return;
        String domain = call.getString("domain");
        if (domain == null || domain.isBlank() || !client.getDomainStates().containsKey(domain)) {
            call.reject("无效的 API 域名");
            return;
        }
        HttpUrl parsedUrl = HttpUrl.get(domain.contains("://") ? domain : "https://" + domain);
        // 域名状态键可能包含协议，测速请求只使用其 Host。
        HttpUrl url = new HttpUrl.Builder().scheme("https").host(parsedUrl.host()).build();
        Request request = new Request.Builder().url(url).head().build();
        OkHttpClient probeClient = new OkHttpClient.Builder()
            .callTimeout(Duration.ofSeconds(5))
            .connectTimeout(Duration.ofSeconds(5))
            .readTimeout(Duration.ofSeconds(5))
            .build();
        long started = System.nanoTime();
        boolean timedOut = false;
        try (Response ignored = probeClient.newCall(request).execute()) {
            // HEAD 响应完成即表示该域名的单项延迟测量完成。
        } catch (IOException error) {
            timedOut = true;
        }
        JSObject result = new JSObject();
        result.put("domain", domain);
        result.put("latencyMs", timedOut ? 0 : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        result.put("timedOut", timedOut);
        call.resolve(result);
    }

    /**
     * 返回当前客户端的图片 Host 候选。
     */
    @PluginMethod
    public void getImageRouteCandidates(PluginCall call) {
        JSObject result = new JSObject();
        JSArray hosts = new JSArray();
        for (String host : ImageHostOptimizer.candidates()) hosts.put(host);
        result.put("hosts", hosts);
        call.resolve(result);
    }

    /**
     * 测试固定样本图片并返回各 Host 的有效性与吞吐量。
     */
    @PluginMethod
    public void measureImageHosts(PluginCall call) {
        call.setKeepAlive(true);
        ImageHostOptimizer.INSTANCE.optimizeAsync(ForkJoinPool.commonPool(),
                progress -> notifyListeners("networkProbe", imageRouteEventJson(
                    !progress.running() && progress.error() != null
                        ? "image_route_error"
                        : progress.currentHost() == null && progress.hosts().isEmpty()
                          ? "image_route_probing"
                          : "image_route_progress",
                    progress.running() && progress.currentHost() == null && progress.hosts().isEmpty()
                        ? "开始图片线路测速"
                        : "",
                    progress,
                    null)))
            .whenComplete((result, failure) -> {
                if (failure != null) {
                    android.util.Log.e(TAG, "图片线路测速失败", failure);
                    notifyListeners("networkProbe", imageRouteStatusJson(ImageHostOptimizer.INSTANCE.status()));
                    call.reject("图片线路测速失败");
                    return;
                }
                JSObject response = new JSObject();
                JSArray items = new JSArray();
                for (ImageHostOptimizer.HostResult host : result.hosts()) {
                    JSObject item = new JSObject();
                    item.put("host", host.host());
                    item.put("available", host.available());
                    item.put("elapsedMs", host.elapsedMs());
                    item.put("bytes", host.bytes());
                    item.put("bytesPerSecond", host.bytesPerSecond());
                    item.put("error", host.error());
                    items.put(item);
                }
                response.put("selectedHost", result.selectedHost());
                response.put("runId", result.runId());
                response.put("revision", result.revision());
                response.put("hosts", items);
                notifyListeners("networkProbe", imageRouteEventJson(
                    result.selectedHost() == null ? "image_route_error" : "image_route_result",
                    result.selectedHost() == null ? "没有可用的图片线路" : "图片线路测速完成",
                    null, result));
                call.resolve(response);
            });
    }

    @PluginMethod
    public void measureImageHost(PluginCall call) {
        String host = call.getString("host");
        if (!ImageHostOptimizer.contains(host)) {
            call.reject("无效的图片 Host");
            return;
        }
        call.setKeepAlive(true);
        java.util.concurrent.CompletableFuture.supplyAsync(() -> ImageHostOptimizer.INSTANCE.measureHost(host))
            .whenComplete((measured, failure) -> {
                if (failure != null) {
                    call.reject("图片线路测速失败");
                    return;
                }
                JSObject result = new JSObject();
                result.put("host", measured.host());
                result.put("available", measured.available());
                result.put("elapsedMs", measured.elapsedMs());
                result.put("bytes", measured.bytes());
                result.put("bytesPerSecond", measured.bytesPerSecond());
                result.put("error", measured.error());
                call.resolve(result);
            });
    }

    @PluginMethod
    public void search(PluginCall call) {
        ApiPluginHandler handler = requireApiHandler(call);
        if (handler != null) handler.search(call);
    }

    @PluginMethod
    public void categories(PluginCall call) {
        ApiPluginHandler handler = requireApiHandler(call);
        if (handler != null) handler.categories(call);
    }

    @PluginMethod
    public void getAlbum(PluginCall call) {
        ApiPluginHandler handler = requireApiHandler(call);
        if (handler != null) handler.getAlbum(call);
    }

    @PluginMethod
    public void getPhoto(PluginCall call) {
        ApiPluginHandler handler = requireApiHandler(call);
        if (handler != null) handler.getPhoto(call);
    }

    @PluginMethod
    public void getComments(PluginCall call) {
        ApiPluginHandler handler = requireApiHandler(call);
        if (handler != null) handler.getComments(call);
    }

    @PluginMethod
    public void toggleAlbumLike(PluginCall call) {
        ApiPluginHandler handler = requireApiHandler(call);
        if (handler != null) handler.toggleAlbumLike(call);
    }

    @PluginMethod
    public void getFavorites(PluginCall call) {
        ApiPluginHandler handler = requireApiHandler(call);
        if (handler != null) handler.getFavorites(call);
    }

    @PluginMethod
    public void manageFavoriteFolder(PluginCall call) {
        ApiPluginHandler handler = requireApiHandler(call);
        if (handler != null) handler.manageFavoriteFolder(call);
    }

    @PluginMethod
    public void toggleAlbumFavorite(PluginCall call) {
        ApiPluginHandler handler = requireApiHandler(call);
        if (handler != null) handler.toggleAlbumFavorite(call);
    }

    @PluginMethod
    public void login(PluginCall call) {
        AuthPluginHandler handler = requireAuthHandler(call);
        if (handler != null) handler.login(call);
    }

    @PluginMethod
    public void logout(PluginCall call) {
        AuthPluginHandler handler = requireAuthHandler(call);
        if (handler != null) handler.logout(call);
    }

    @PluginMethod
    public void getUserProfile(PluginCall call) {
        AuthPluginHandler handler = requireAuthHandler(call);
        if (handler != null) handler.getUserProfile(call);
    }

    @PluginMethod
    public void checkLoginState(PluginCall call) {
        AuthPluginHandler handler = requireAuthHandler(call);
        if (handler != null) handler.checkLoginState(call);
    }

    @PluginMethod
    public void autoLogin(PluginCall call) {
        AuthPluginHandler handler = requireAuthHandler(call);
        if (handler != null) handler.autoLogin(call);
    }

    private synchronized ApiPluginHandler requireApiHandler(PluginCall call) {
        if (apiHandler == null) {
            call.reject(CLIENT_UNAVAILABLE, "unavailable");
            return null;
        }
        return apiHandler;
    }

    private synchronized AuthPluginHandler requireAuthHandler(PluginCall call) {
        if (authHandler == null) {
            call.reject(CLIENT_UNAVAILABLE, "unavailable");
            return null;
        }
        return authHandler;
    }

    private JmApiClient requireClient(PluginCall call) {
        JmApiClient client = sessionManager.getClient();
        if (client == null) {
            call.reject(CLIENT_UNAVAILABLE, "unavailable");
        }
        return client;
    }

    private static JSObject clientStateJson(
        JmcomicSessionManager.ClientStateSnapshot snapshot) {
        JSObject result = new JSObject();
        result.put("state", snapshot.state());
        if (snapshot.reason() != null) {
            result.put("reason", snapshot.reason());
        }
        result.put("timestamp", snapshot.timestamp());
        return result;
    }

    private static JSObject networkEventJson(JmcomicSessionManager.NetworkEvent event) {
        JSObject result = new JSObject();
        result.put("phase", event.phase());
        result.put("message", event.message());
        result.put("timestamp", event.timestamp());
        if (event.domains() != null) {
            JSObject states = domainStatesJson(event.domains());
            result.put("domains", states.optJSONArray("domains"));
            result.put("alive", states.optInt("alive"));
            result.put("total", states.optInt("total"));
            result.put("allDeadFallback", event.allDeadFallback());
        }
        return result;
    }

    private static JSObject domainStatesJson(Map<String, Integer> states) {
        JSArray domains = new JSArray();
        int alive = 0;
        for (Map.Entry<String, Integer> entry : states.entrySet()) {
            JSObject domain = new JSObject();
            domain.put("domain", entry.getKey());
            boolean reachable = isDomainReachable(entry.getValue());
            domain.put("reachable", reachable);
            if (reachable) alive++;
            domains.put(domain);
        }
        boolean allDeadFallback = !states.isEmpty()
            && states.values().stream().allMatch(value -> value != null && value == -1);
        JSObject result = new JSObject();
        result.put("domains", domains);
        result.put("alive", alive);
        result.put("total", states.size());
        result.put("allDeadFallback", allDeadFallback);
        return result;
    }

    private static boolean isDomainReachable(Integer state) {
        return state != null && state >= 0 && state < (Integer.MAX_VALUE / 2);
    }
}
