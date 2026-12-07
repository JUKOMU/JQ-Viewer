package io.github.jukomu.desktop.feature.reader;

import io.github.jukomu.desktop.bridge.ApiException;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import okhttp3.Cache;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.*;

/**
 * 以源站 URL 和 HTTP 缓存头复用远程封面，按请求标识取消进行中的读取。
 */
public final class ReaderSnapshotCoverService implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReaderSnapshotCoverService.class);
    private static final long HTTP_CACHE_BYTES = 32L * 1024 * 1024;

    public record Cover(byte[] bytes, String mimeType) {
    }

    private final OkHttpClient http;
    private final Map<String, CompletableFuture<Cover>> requests = new ConcurrentHashMap<>();

    public ReaderSnapshotCoverService(File cacheDirectory) {
        http = new OkHttpClient.Builder()
            .cache(new Cache(cacheDirectory, HTTP_CACHE_BYTES))
            // 总时限由每次调用设置，覆盖建连、重定向和响应体。
            .connectTimeout(0, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .addNetworkInterceptor(chain -> {
                Response response = chain.proceed(chain.request());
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
            throw ApiException.invalidRequest("封面请求需要 requestId 和有效超时");
        }
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url);
        } catch (IllegalArgumentException exception) {
            throw ApiException.invalidRequest("图片地址无效");
        }
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
            || uri.getHost() == null || uri.getUserInfo() != null) {
            throw ApiException.invalidRequest("图片地址必须是 HTTP 或 HTTPS URL，且不能包含用户名或密码");
        }
        Request request = new Request.Builder().url(uri.toString())
            .header("user-agent", JmConstants.DEFAULT_API_HEADERS.get("user-agent"))
            .build();
        Call call = http.newCall(request);
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS);
        CompletableFuture<Cover> result = new CompletableFuture<>();
        requests.put(requestId, result);
        result.whenComplete((cover, error) -> {
            requests.remove(requestId, result);
            if (result.isCancelled()) call.cancel();
        });
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call failed, IOException error) {
                if (result.isCancelled()) return;
                LOGGER.warn("读取远程封面失败 host={}", uri.getHost(), error);
                result.completeExceptionally(ApiException.network("读取远程封面失败"));
            }

            @Override
            public void onResponse(Call completed, Response response) {
                try (response) {
                    if (!response.isSuccessful()) {
                        result.completeExceptionally(ApiException.network("读取封面失败：HTTP " + response.code()));
                        return;
                    }
                    String mimeType = response.header("Content-Type", "");
                    if (!mimeType.toLowerCase(Locale.ROOT).startsWith("image/")) {
                        result.completeExceptionally(ApiException.network("封面地址未返回图片"));
                        return;
                    }
                    result.complete(new Cover(response.body().bytes(), mimeType));
                } catch (IOException error) {
                    onFailure(completed, error);
                }
            }
        });
        return result.exceptionally(error -> {
            if (error instanceof CancellationException) throw ApiException.cancelled("读取封面已取消");
            throw new CompletionException(error);
        });
    }

    public void cancel(String requestId) {
        CompletableFuture<?> request = requests.get(requestId);
        if (request != null) request.cancel(true);
    }

    @Override
    public void close() {
        requests.values().forEach(request -> request.cancel(true));
        http.dispatcher().executorService().shutdownNow();
        http.connectionPool().evictAll();
        try {
            http.cache().close();
        } catch (IOException error) {
            throw new UncheckedIOException("关闭封面 HTTP 缓存失败", error);
        }
    }
}
