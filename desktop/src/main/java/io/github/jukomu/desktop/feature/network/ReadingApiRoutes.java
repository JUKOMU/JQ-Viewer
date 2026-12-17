package io.github.jukomu.desktop.feature.network;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import io.github.jukomu.jmcomic.api.client.JmClient;
import io.github.jukomu.jmcomic.api.client.SessionRecovery;
import io.github.jukomu.jmcomic.api.exception.JmComicException;
import io.github.jukomu.jmcomic.api.exception.ResponseException;
import io.github.jukomu.jmcomic.api.model.JmAlbum;
import io.github.jukomu.jmcomic.api.model.JmPhoto;
import io.github.jukomu.jmcomic.core.cache.CacheKey;
import io.github.jukomu.jmcomic.core.cache.CachePool;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import io.github.jukomu.jmcomic.core.config.JmConfiguration;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import io.github.jukomu.jmcomic.core.crypto.JmCryptoTool;
import io.github.jukomu.jmcomic.core.net.OkHttpBuilder;
import io.github.jukomu.jmcomic.core.net.interceptor.RetryAndDomainRedirectInterceptor;
import io.github.jukomu.jmcomic.core.net.provider.JmDomainManager;
import okhttp3.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 按章节可读性筛选 API 域名，为每个 JM 会话维护独立的自动选线范围。
 */
public final class ReadingApiRoutes {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReadingApiRoutes.class);
    private static final String CHAPTER_ID = "1064000";
    // 非负数表示已验证章节的请求耗时（毫秒），超时无法确认章节是否可读。
    public static final int TIMED_OUT = -2;
    private static final int UNAVAILABLE = -1;

    private enum LoginRoute {BACKUP}

    // 客户端的拦截器持有线路对象；索引不能通过认证回调反向保活客户端。
    private static final Map<JmApiClient, WeakReference<ReadingApiRoutes>> BY_CLIENT =
        Collections.synchronizedMap(new WeakHashMap<>());

    // 界面和 JM 客户端 使用原始候选值，HTTP 路由和失败计数使用 OkHttp 规范化后的主机名。
    private record Snapshot(Map<String, Integer> states, Map<String, Integer> hostStates,
                            Interceptor automaticRetry, JmDomainManager available) {
    }

    private final OkHttpClient probeHttp;
    private final List<String> domains;
    private final Object sessionLock = new Object();
    private volatile SessionRecovery binding;
    private SessionRecovery previousBinding;
    private JmApiClient client;
    private final int retries;
    private final CachePool<CacheKey, Object> cache;
    private volatile Snapshot snapshot = new Snapshot(Map.of(), Map.of(), null, null);
    private volatile String manualDomain;

    ReadingApiRoutes(OkHttpClient probeHttp, JmConfiguration config, List<String> domains) {
        this.probeHttp = probeHttp;
        this.retries = config.getRetryTimes();
        this.cache = config.getCachePool();
        this.domains = domains;
    }

    public static ReadingApiRoutes of(JmApiClient client) {
        var reference = BY_CLIENT.get(client);
        return reference == null ? null : reference.get();
    }

    /**
     * 应用确认登录成功后，授权 JM 使用本次会话的内存凭据续登。
     */
    public void bindSession() {
        // 新登录不能继承上一账号的详情缓存，同一账号的受控续登保留缓存。
        cache.clear();
        binding = client.bindSessionRecovery(this::recoveryDomain);
        previousBinding = null;
    }

    /**
     * 换号或退出时撤销续登授权，保留句柄以核对换号失败后的会话身份。
     */
    public void closeBinding() {
        if (binding != null) {
            binding.close();
            previousBinding = binding;
            binding = null;
        }
    }

    /**
     * 应用决定保留原账号后，仅为同一次登录重新授权。
     */
    public void rebindSession() {
        if (previousBinding != null) {
            binding = client.tryRebindSessionRecovery(previousBinding, this::recoveryDomain);
            previousBinding = null;
        }
    }

    public static JmAlbum getAlbum(JmClient client, String id) {
        var routes = client instanceof JmApiClient api ? of(api) : null;
        var cached = routes == null ? null : routes.detailBeforeRecovery(JmAlbum.class, id);
        return cached != null ? cached : client.getAlbum(id);
    }

    public static JmPhoto getPhoto(JmClient client, String id) {
        var routes = client instanceof JmApiClient api ? of(api) : null;
        var cached = routes == null ? null : routes.detailBeforeRecovery(JmPhoto.class, id);
        return cached != null ? cached : client.getPhoto(id);
    }

    /**
     * 登录域名被淘汰时优先使用本次会话的详情缓存，只有缺失才等待续登。
     */
    private <T> T detailBeforeRecovery(Class<T> type, String id) {
        SessionRecovery original = binding;
        if (!requiresNewHost(canonicalHost(client.getUsedDomain()), snapshot)) return null;
        if (original != null) {
            T cached = type.cast(cache.get(CacheKey.of(type, id)));
            if (original != binding) throw new IllegalStateException("认证状态已变化");
            if (cached != null) return cached;
        }
        prepareForRequest(original);
        return null;
    }

    private String recoveryDomain(String host) {
        Snapshot current = snapshot;
        String manual = manualDomain;
        if (manual != null) return manual;
        host = canonicalHost(host);
        if (host != null && Integer.valueOf(0).equals(current.hostStates().get(host))) return host;
        return current.available() == null ? null : current.available().getBestDomain();
    }

    /**
     * 在 JM 为业务请求选取 Cookie 容器之前，恢复被淘汰线路上的登录会话。
     */
    public static void prepareForRequest(JmClient client) {
        if (client instanceof JmApiClient api) {
            var routes = of(api);
            if (routes != null) routes.prepareForRequest();
        }
    }

    /**
     * 等待当前账号在可读域名上的续登。
     */
    public void prepareForRequest() {
        prepareForRequest(binding);
    }

    private void prepareForRequest(SessionRecovery original) {
        if (client == null || !requiresNewHost(canonicalHost(client.getUsedDomain()), snapshot)) return;
        synchronized (sessionLock) {
            if (original == null || binding != original) throw new IllegalStateException("认证状态已变化");
            if (requiresNewHost(canonicalHost(client.getUsedDomain()), snapshot) && !original.recover()) {
                throw new IllegalStateException("可读线路的登录会话尚未恢复");
            }
            if (binding != original) throw new IllegalStateException("认证状态已变化");
        }
    }

    public static CompletableFuture<JmApiClient> createClient(JmConfiguration config) {
        var context = OkHttpBuilder.build(config);
        var base = context.getClient();
        var probe = base.newBuilder().followRedirects(false).cookieJar(CookieJar.NO_COOKIES)
            .callTimeout(Duration.ofSeconds(10));
        probe.interceptors().removeIf(RetryAndDomainRedirectInterceptor.class::isInstance);
        ReadingApiRoutes routes = new ReadingApiRoutes(probe.build(), config,
            context.getDomainManager().getDomains());
        var business = base.newBuilder();
        business.interceptors().removeIf(RetryAndDomainRedirectInterceptor.class::isInstance);
        routes.installRouting(business, new RetryAndDomainRedirectInterceptor(
            config.getRetryTimes(), context.getDomainManager()));
        var client = new JmApiClient(config, business.build(), context.getCookieManager(), context.getDomainManager());
        routes.manage(client);
        return client.initializeAsync().thenApply(ignored -> {
            try {
                routes.refresh();
                return client;
            } catch (RuntimeException error) {
                client.close();
                throw error;
            }
        });
    }

    /**
     * 在客户端发布前启用受控续登，未绑定的请求不能借用后来的登录。
     */
    void manage(JmApiClient client) {
        client.requireSessionRecoveryBinding();
        this.client = client;
        BY_CLIENT.put(client, new WeakReference<>(this));
    }

    /**
     * 保留手动域名以及健康的登录域名，自动请求仅在本轮合格的线路间重试。
     */
    void installRouting(OkHttpClient.Builder business, Interceptor defaultRetry) {
        business.addInterceptor(chain -> {
            var request = chain.request();
            String host = request.url().host();
            Snapshot current = snapshot;
            var routed = request.newBuilder().tag(Snapshot.class, current);
            String path = request.url().encodedPath();
            if (request.header(JmConstants.APP_HEADER_TOKEN) != null) {
                if (path.equals("/" + JmConstants.API_LOGIN)) {
                    boolean redirect = requiresNewHost(host, current);
                    if (redirect) routed.url(request.url().newBuilder().host(JmConstants.PLACEHOLDER_HOST).build());
                    // 显式续登可直接以备用域名发起；经占位主机重试时同样保留本次校验标记。
                    if (manualDomain == null && (redirect || (client != null
                        && Integer.valueOf(0).equals(current.hostStates().get(host))
                        && requiresNewHost(canonicalHost(client.getUsedDomain()), current)))) {
                        routed.tag(LoginRoute.class, LoginRoute.BACKUP);
                    }
                } else if (!path.equals("/" + JmConstants.API_MEMBER_LOGOUT)) {
                    // 已创建的请求持有原会话的 Cookie 容器，不能直接改发新域名。
                    if (requiresNewHost(host, current)) throw new IOException("请求创建后 API 线路已变化");
                }
            }
            return chain.proceed(routed.build());
        });
        business.addInterceptor(chain -> {
            var request = chain.request();
            Snapshot current = request.tag(Snapshot.class);
            String host = request.url().host();
            // 固定域名的登录仍发往原目标，失败次数计入本轮可读线路，供下次续登选域。
            boolean readableLogin = manualDomain == null && request.url().encodedPath().equals("/" + JmConstants.API_LOGIN)
                && Integer.valueOf(0).equals(current.hostStates().get(host));
            if (current.automaticRetry() != null && (JmConstants.PLACEHOLDER_HOST.equals(host) || readableLogin)) {
                return current.automaticRetry().intercept(chain);
            }
            return defaultRetry.intercept(chain);
        });
        // 在 JM 重试拦截器记下 HTTP 成功之前，验证备用线路实际返回的登录数据。
        business.addInterceptor(chain -> {
            var request = chain.request();
            var response = chain.proceed(request);
            if ((response.isSuccessful() || response.code() == 403)
                && request.tag(LoginRoute.class) == LoginRoute.BACKUP) {
                try {
                    checkRecoveryResponse(response, request);
                } catch (IOException | ResponseException invalid) {
                    response.close();
                    throw invalid;
                }
            }
            return response;
        });
    }

    /**
     * 核对备用线路返回的登录身份。凭据拒绝不计为线路故障。
     */
    private static void checkRecoveryResponse(Response response, Request request) throws IOException {
        try (var body = response.peekBody(Long.MAX_VALUE)) {
            var envelope = JsonParser.parseString(body.string()).getAsJsonObject();
            var code = envelope.get("code");
            if (code == null || !code.isJsonPrimitive() || !code.getAsJsonPrimitive().isNumber()) {
                throw new IOException("备用线路登录响应缺少业务码");
            }
            int status = code.getAsInt();
            if (response.code() == 403 && (status == 401 || status == 403)) {
                throw new ResponseException("备用线路拒绝登录凭据", response.code());
            }
            if (status >= 500) throw new IOException("备用线路登录服务返回错误 " + status);
            if (status != 200 || !response.isSuccessful()) return;
            String timestamp = request.header(JmConstants.APP_HEADER_TOKEN_PARAM).split(",", 2)[0];
            var data = envelope.get("data");
            if (data != null && data.isJsonPrimitive()) {
                String decoded = JmCryptoTool.decryptApiResponse(data.getAsString(), timestamp, JmConstants.APP_DATA_SECRET);
                var username = JsonParser.parseString(decoded).getAsJsonObject().get("username");
                if (username != null && username.isJsonPrimitive() && username.getAsJsonPrimitive().isString()
                    && request.body() instanceof FormBody form && form.value(0).equals(username.getAsString())) return;
            }
        } catch (ResponseException rejected) {
            throw rejected;
        } catch (JmComicException | JsonParseException | IllegalStateException | IllegalArgumentException malformed) {
            throw new IOException("备用线路返回的登录数据无效", malformed);
        }
        throw new IOException("备用线路登录响应的用户身份无效");
    }

    private boolean requiresNewHost(String host, Snapshot current) {
        return host != null && current.automaticRetry() != null && !host.equals(manualDomain)
            && Integer.valueOf(-1).equals(current.hostStates().get(host));
    }

    public void select(JmApiClient client, String domain) {
        synchronized (sessionLock) {
            if (domain == null) client.useAutoDomain();
            else client.useDomain(domain);
            manualDomain = canonicalHost(domain);
        }
    }

    /** 原始候选域名对应的章节耗时，负值分别表示超时或不可用。 */
    public Map<String, Integer> states() {
        return snapshot.states();
    }

    /**
     * 每个主机只请求一次章节，整轮完成后同时发布耗时和自动选线范围。
     */
    public synchronized Map<String, Integer> refresh() {
        var roots = new LinkedHashMap<String, HttpUrl>();
        var checks = new LinkedHashMap<HttpUrl, CompletableFuture<Integer>>();
        for (String domain : domains) {
            HttpUrl root = domainRoot(domain);
            roots.put(domain, root);
            if (root != null) {
                checks.computeIfAbsent(root, url -> CompletableFuture.supplyAsync(() -> probeChapter(url)));
            }
        }
        var states = new LinkedHashMap<String, Integer>();
        roots.forEach((domain, root) -> states.put(domain, root == null ? UNAVAILABLE : checks.get(root).join()));
        publish(states);
        return snapshot.states();
    }

    /** 只重测指定候选线路，保留其他线路上次的探测结果。 */
    public synchronized int measureDomain(String domain) {
        if (!snapshot.states().containsKey(domain)) throw new IllegalArgumentException("无效的 API 域名");
        HttpUrl root = domainRoot(domain);
        if (root == null) return UNAVAILABLE;
        int result = probeChapter(root);
        Snapshot previous = snapshot;
        var states = new LinkedHashMap<>(previous.states());
        int before = states.put(domain, result);
        if ((before >= 0) != (result >= 0)) {
            publish(states);
        } else {
            // 可用范围未变时保留当前重试器及各线路的失败计数。
            synchronized (sessionLock) {
                snapshot = new Snapshot(Collections.unmodifiableMap(states), previous.hostStates(),
                    previous.automaticRetry(), previous.available());
            }
        }
        return result;
    }

    private void publish(Map<String, Integer> states) {
        var hostStates = new LinkedHashMap<String, Integer>();
        states.forEach((domain, result) -> {
            String host = canonicalHost(domain);
            if (host != null) hostStates.put(host, result >= 0 ? 0 : -1);
        });
        List<String> available = new ArrayList<>();
        hostStates.forEach((host, state) -> {
            if (state == 0) available.add(host);
        });
        Interceptor automatic = null;
        JmDomainManager manager = null;
        if (!available.isEmpty()) {
            // 复用 JM 的失败计数、重试和请求头处理，每轮候选独立于上一轮的在途请求。
            manager = new JmDomainManager(available);
            manager.setInitialized(true);
            automatic = new RetryAndDomainRedirectInterceptor(retries, manager);
        }
        synchronized (sessionLock) {
            snapshot = new Snapshot(Collections.unmodifiableMap(states), Map.copyOf(hostStates), automatic, manager);
        }
        try {
            prepareForRequest();
        } catch (RuntimeException failure) {
            LOGGER.warn("自动换线登录恢复失败 error={}", failure.getClass().getSimpleName());
        }
    }

    private static String canonicalHost(String domain) {
        HttpUrl root = domain == null ? null : domainRoot(domain);
        return root == null ? null : root.host();
    }

    private static HttpUrl domainRoot(String domain) {
        try {
            return new HttpUrl.Builder().scheme("https").host(domain).build();
        } catch (IllegalArgumentException invalidHost) {
            LOGGER.debug("章节探活收到无效 API 域名", invalidHost);
            return null;
        }
    }

    private int probeChapter(HttpUrl root) {
        try {
            String authority = root.uri().getRawAuthority();
            String origin = root.scheme() + "://" + authority;
            var request = new Request.Builder().header("Authority", authority)
                .header("Origin", origin).header("Referer", origin).header("Accept-Encoding", "identity");
            String timestamp = String.valueOf(Instant.now().getEpochSecond());
            String[] token = JmCryptoTool.generateToken(timestamp, JmConstants.APP_TOKEN_SECRET, "");
            Request chapter = request.url(root.newBuilder().addPathSegment(JmConstants.API_CHAPTER)
                    .addQueryParameter("id", CHAPTER_ID).build()).get()
                .header(JmConstants.APP_HEADER_TOKEN, token[0])
                .header(JmConstants.APP_HEADER_TOKEN_PARAM, token[1]).build();
            long started = System.nanoTime();
            try (Response response = probeHttp.newCall(chapter).execute()) {
                if (!response.isSuccessful()) return UNAVAILABLE;
                String body = response.body().string();
                // 计时覆盖完整响应体读取，解密和章节校验只决定结果是否有效。
                int elapsedMs = (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                JsonObject envelope = JsonParser.parseString(body).getAsJsonObject();
                JsonElement code = envelope.get("code");
                JsonElement data = envelope.get("data");
                if (code == null || !code.isJsonPrimitive() || !code.getAsJsonPrimitive().isNumber()
                    || code.getAsDouble() != 200 || data == null || !data.isJsonPrimitive()) return UNAVAILABLE;
                String json = JmCryptoTool.decryptApiResponse(data.getAsString(), timestamp, JmConstants.APP_DATA_SECRET);
                return hasReadableImages(JsonParser.parseString(json).getAsJsonObject()) ? elapsedMs : UNAVAILABLE;
            }
        } catch (InterruptedIOException timeout) {
            LOGGER.debug("章节探活超时 domain={}", root.host());
            return TIMED_OUT;
        } catch (IOException | IllegalArgumentException | JsonParseException | IllegalStateException |
                 JmComicException error) {
            LOGGER.debug("章节探活失败 domain={} error={}", root.host(), error.getClass().getSimpleName());
            return UNAVAILABLE;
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
            String filename = name.getAsString().strip();
            if (!filename.isEmpty() && filename.indexOf('/') < 0 && filename.indexOf('\\') < 0
                && !filename.equals(".") && !filename.equals("..")) readable = true;
        }
        return readable;
    }
}
