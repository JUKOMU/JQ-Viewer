package io.github.jukomu.feature.reader;

import io.github.jukomu.jmcomic.core.constant.JmConstants;
import okhttp3.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 按上游 HTTP 缓存规则读取封面；每次调用使用调用方的完整请求时限。
 */
public final class ReaderSnapshotCoverService implements AutoCloseable {
    public record Cover(byte[] bytes, String mimeType) {
    }

    private static final long HTTP_CACHE_BYTES = 32L * 1024 * 1024;
    private static final Logger LOGGER = LoggerFactory.getLogger(ReaderSnapshotCoverService.class);
    private final OkHttpClient http;
    private final Map<String, CompletableFuture<Cover>> requests = new ConcurrentHashMap<>();

    public ReaderSnapshotCoverService(File cacheDirectory) {
        http = new OkHttpClient.Builder()
            .cache(new Cache(cacheDirectory, HTTP_CACHE_BYTES))
            .connectTimeout(0, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .addNetworkInterceptor(chain -> {
                Response response = chain.proceed(chain.request());
                // 允许 HTTP 升级到 HTTPS，但每次重定向都禁止降级到明文传输。
                if (response.isRedirect() && chain.request().url().isHttps()) {
                    String location = response.header("Location");
                    HttpUrl target = location == null ? null : chain.request().url().resolve(location);
                    if (target != null && !target.isHttps()) {
                        response.close();
                        throw new IOException("封面地址不允许从 HTTPS 重定向到 HTTP");
                    }
                }
                return response;
            }).build();
    }

    public CompletableFuture<Cover> read(String requestId, String url, int timeoutMs) {
        if (requestId == null || requestId.isEmpty() || timeoutMs <= 0) {
            throw new IllegalArgumentException("封面请求需要 requestId 和有效超时");
        }
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("图片地址无效", exception);
        }
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
            || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("图片地址必须是 HTTP 或 HTTPS URL，且不能包含用户名或密码");
        }
        Request request = new Request.Builder().url(uri.toString())
            .header("User-Agent", JmConstants.DEFAULT_API_HEADERS.get("user-agent"))
            .build();
        Call call = http.newCall(request);
        // OkHttp 的 call timeout 覆盖连接、重定向和完整响应体读取。
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS);
        CompletableFuture<Cover> result = new CompletableFuture<>();
        requests.put(requestId, result);
        result.whenComplete((cover, error) -> {
            requests.remove(requestId, result);
            // 主动取消 future 时同步中止传输；网络超时仍保留原始异常。
            if (result.isCancelled()) call.cancel();
        });
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call failedCall, IOException error) {
                result.completeExceptionally(error);
            }

            @Override
            public void onResponse(Call completedCall, Response response) {
                try (Response closeable = response) {
                    if (!closeable.isSuccessful()) {
                        throw new IOException("读取封面失败：HTTP " + closeable.code());
                    }
                    String mimeType = closeable.header("Content-Type", "");
                    if (!mimeType.toLowerCase(Locale.ROOT).startsWith("image/")) {
                        throw new IOException("封面地址未返回图片");
                    }
                    result.complete(new Cover(closeable.body().bytes(), mimeType));
                } catch (IOException error) {
                    result.completeExceptionally(error);
                }
            }
        });
        return result;
    }

    public void cancel(String requestId) {
        CompletableFuture<?> request = requests.get(requestId);
        if (request != null) request.cancel(false);
    }

    @Override
    public void close() {
        requests.values().forEach(request -> request.cancel(false));
        http.dispatcher().executorService().shutdownNow();
        http.connectionPool().evictAll();
        try {
            http.cache().close();
        } catch (IOException error) {
            LOGGER.warn("关闭封面 HTTP 缓存失败", error);
        }
    }
}
