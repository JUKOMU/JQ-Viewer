package io.github.jukomu.desktop.feature.network;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import io.github.jukomu.jmcomic.api.exception.JmComicException;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import io.github.jukomu.jmcomic.core.config.JmConfiguration;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import io.github.jukomu.jmcomic.core.crypto.JmCryptoTool;
import io.github.jukomu.jmcomic.core.net.OkHttpBuilder;
import io.github.jukomu.jmcomic.core.net.interceptor.RetryAndDomainRedirectInterceptor;
import io.github.jukomu.jmcomic.core.net.provider.JmDomainManager;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/** 按章节可读性筛选 API 域名，为每个 JM 会话维护独立的自动选线范围。 */
public final class ReadingApiRoutes {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReadingApiRoutes.class);
    private static final String CHAPTER_ID = "1064000";
    // 客户端的拦截器持有线路对象；索引不能通过认证回调反向保活客户端。
    private static final Map<JmApiClient, WeakReference<ReadingApiRoutes>> BY_CLIENT =
        Collections.synchronizedMap(new WeakHashMap<>());

    private record Snapshot(Map<String, Integer> states, Interceptor automaticRetry) {}

    private final OkHttpClient probeHttp;
    private final List<String> domains;
    private final Object sessionLock = new Object();
    private volatile Function<String, String> sessionRecovery;
    private Supplier<String> usedDomain;
    private final int retries;
    private volatile Snapshot snapshot = new Snapshot(Map.of(), null);
    private volatile String manualDomain;

    ReadingApiRoutes(OkHttpClient probeHttp, int retries, List<String> domains) {
        this.probeHttp = probeHttp;
        this.retries = retries;
        this.domains = domains;
    }

    public static ReadingApiRoutes of(JmApiClient client) {
        return BY_CLIENT.get(client).get();
    }

    /** 恢复会话并返回实际登录域名，用于释放在旧域名上构造的业务请求。 */
    public void setSessionRecovery(Supplier<String> usedDomain, Function<String, String> recovery) {
        this.usedDomain = usedDomain;
        sessionRecovery = recovery;
    }

    public static CompletableFuture<JmApiClient> createClient(JmConfiguration config) {
        var context = OkHttpBuilder.build(config);
        var base = context.getClient();
        var probe = base.newBuilder().followRedirects(false).cookieJar(CookieJar.NO_COOKIES)
            .callTimeout(Duration.ofMillis(config.getDomainProbeTimeoutMs()));
        probe.interceptors().removeIf(RetryAndDomainRedirectInterceptor.class::isInstance);
        ReadingApiRoutes routes = new ReadingApiRoutes(probe.build(), config.getRetryTimes(),
            context.getDomainManager().getDomains());
        var business = base.newBuilder();
        business.interceptors().removeIf(RetryAndDomainRedirectInterceptor.class::isInstance);
        routes.installRouting(business, new RetryAndDomainRedirectInterceptor(
            config.getRetryTimes(), context.getDomainManager()));
        var client = new JmApiClient(config, business.build(), context.getCookieManager(), context.getDomainManager());
        return client.initializeAsync().thenApply(ignored -> {
            try {
                routes.refresh();
                BY_CLIENT.put(client, new WeakReference<>(routes));
                return client;
            } catch (RuntimeException error) {
                client.close();
                throw error;
            }
        });
    }

    /** 保留手动域名以及健康的登录域名，自动请求仅在本轮合格的线路间重试。 */
    void installRouting(OkHttpClient.Builder business, Interceptor defaultRetry) {
        business.addInterceptor(chain -> {
            var request = chain.request();
            String host = request.url().host();
            Snapshot current = snapshot;
            String path = request.url().encodedPath();
            if (request.header(JmConstants.APP_HEADER_TOKEN) != null) {
                if (path.equals("/" + JmConstants.API_LOGIN) && requiresNewHost(host, current)) {
                    request = request.newBuilder().url(request.url().newBuilder()
                        .host(JmConstants.PLACEHOLDER_HOST).build()).build();
                } else if (!path.equals("/" + JmConstants.API_LOGIN)
                    && !path.equals("/" + JmConstants.API_MEMBER_LOGOUT)) {
                    // JM 登录时先设置 loginHost，随后才写入 Cookie；新旧域名的业务请求都要等待。
                    synchronized (sessionLock) {
                        current = snapshot;
                        if (requiresNewHost(host, current)) {
                            String restored = restoreSession(host, current);
                            request = request.newBuilder().url(request.url().newBuilder().host(restored).build()).build();
                        }
                    }
                }
            }
            return chain.proceed(request.newBuilder().tag(Snapshot.class, current).build());
        });
        business.addInterceptor(chain -> {
            var request = chain.request();
            Interceptor automatic = request.tag(Snapshot.class).automaticRetry();
            if (automatic != null && JmConstants.PLACEHOLDER_HOST.equals(request.url().host())) {
                return automatic.intercept(chain);
            }
            return defaultRetry.intercept(chain);
        });
    }

    private String restoreSession(String host, Snapshot current) throws IOException {
        if (sessionRecovery == null) throw new IOException("当前线路需要重新登录");
        String restored = sessionRecovery.apply(host);
        if (!Integer.valueOf(0).equals(current.states().get(restored))) {
            throw new IOException("可读线路的登录会话尚未恢复");
        }
        return restored;
    }

    private boolean requiresNewHost(String host, Snapshot current) {
        return host != null && current.automaticRetry() != null && !host.equals(manualDomain)
            && Integer.valueOf(-1).equals(current.states().get(host));
    }

    public void select(JmApiClient client, String domain) {
        synchronized (sessionLock) {
            if (domain == null) client.useAutoDomain();
            else client.useDomain(domain);
            manualDomain = domain;
        }
    }

    public Map<String, Integer> states() {
        return snapshot.states();
    }

    /** 并行检查各域名，两阶段均完成后一次发布整轮结果。 */
    public synchronized void refresh() {
        var checks = new LinkedHashMap<String, CompletableFuture<Boolean>>();
        for (String domain : domains) {
            checks.put(domain, CompletableFuture.supplyAsync(() -> isReadable(domain)));
        }
        var states = new LinkedHashMap<String, Integer>();
        List<String> available = new ArrayList<>();
        checks.forEach((domain, check) -> {
            boolean readable = check.join();
            states.put(domain, readable ? 0 : -1);
            if (readable) available.add(domain);
        });
        Interceptor automatic = null;
        if (!available.isEmpty()) {
            // 复用 JM 的失败计数、重试和请求头处理，每轮候选独立于上一轮的在途请求。
            var manager = new JmDomainManager(available);
            manager.setInitialized(true);
            automatic = new RetryAndDomainRedirectInterceptor(retries, manager);
        }
        synchronized (sessionLock) {
            snapshot = new Snapshot(Collections.unmodifiableMap(states), automatic);
            String active = sessionRecovery == null ? null : usedDomain.get();
            if (requiresNewHost(active, snapshot)) {
                try {
                    restoreSession(active, snapshot);
                } catch (IOException | RuntimeException failure) {
                    // 线路探活结果仍有效；后续请求须重新取得新域名会话才能放行。
                    LOGGER.warn("自动换线登录恢复失败 error={}", failure.getClass().getSimpleName());
                }
            }
        }
    }

    private boolean isReadable(String domain) {
        HttpUrl root;
        try {
            root = new HttpUrl.Builder().scheme("https").host(domain).build();
        } catch (IllegalArgumentException invalidHost) {
            LOGGER.debug("章节探活收到无效 API 域名", invalidHost);
            return false;
        }
        var request = new Request.Builder().header("Authority", domain)
            .header("Origin", "https://" + domain).header("Referer", "https://" + domain)
            .header("Accept-Encoding", "identity");
        try {
            try (Response response = probeHttp.newCall(request.url(root.newBuilder()
                .addPathSegment(JmConstants.API_SETTING).build()).head().build()).execute()) {
                if (response.isRedirect() || response.code() >= 500) return false;
            }
            String timestamp = String.valueOf(Instant.now().getEpochSecond());
            String[] token = JmCryptoTool.generateToken(timestamp, JmConstants.APP_TOKEN_SECRET, "");
            Request chapter = request.url(root.newBuilder().addPathSegment(JmConstants.API_CHAPTER)
                .addQueryParameter("id", CHAPTER_ID).build()).get()
                .header(JmConstants.APP_HEADER_TOKEN, token[0])
                .header(JmConstants.APP_HEADER_TOKEN_PARAM, token[1]).build();
            try (Response response = probeHttp.newCall(chapter).execute()) {
                if (!response.isSuccessful()) return false;
                JsonObject envelope = JsonParser.parseString(response.body().string()).getAsJsonObject();
                JsonElement code = envelope.get("code");
                JsonElement data = envelope.get("data");
                if (code == null || !code.isJsonPrimitive() || !code.getAsJsonPrimitive().isNumber()
                    || code.getAsDouble() != 200 || data == null || !data.isJsonPrimitive()) return false;
                String json = JmCryptoTool.decryptApiResponse(data.getAsString(), timestamp, JmConstants.APP_DATA_SECRET);
                return hasReadableImages(JsonParser.parseString(json).getAsJsonObject());
            }
        } catch (IOException | JsonParseException | IllegalStateException | JmComicException error) {
            LOGGER.debug("章节探活失败 domain={} error={}", domain, error.getClass().getSimpleName());
            return false;
        }
    }

    static boolean hasReadableImages(JsonObject chapter) {
        JsonElement id = chapter.get("id");
        JsonElement images = chapter.get("images");
        if (id == null || !id.isJsonPrimitive() || !CHAPTER_ID.equals(id.getAsString())
            || images == null || !images.isJsonArray()) return false;
        boolean readable = false;
        for (JsonElement item : images.getAsJsonArray()) {
            JsonElement name = item.isJsonObject() ? item.getAsJsonObject().get("image") : item;
            if (name == null || !name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()) return false;
            if (!name.getAsString().isBlank()) readable = true;
        }
        return readable;
    }
}
