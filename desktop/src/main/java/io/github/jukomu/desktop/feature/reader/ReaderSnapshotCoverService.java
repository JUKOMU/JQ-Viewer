package io.github.jukomu.desktop.feature.reader;

import io.github.jukomu.desktop.bridge.ApiException;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** 为阅读快照取得远程封面字节；缩略图生成和持久化由前端负责。 */
public final class ReaderSnapshotCoverService implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReaderSnapshotCoverService.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);

    public record Cover(byte[] bytes, String mimeType) {
    }

    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(REQUEST_TIMEOUT)
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();
    private final Map<String, CompletableFuture<HttpResponse<byte[]>>> requests = new ConcurrentHashMap<>();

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
        HttpRequest request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofMillis(timeoutMs))
            .header("user-agent", JmConstants.DEFAULT_API_HEADERS.get("user-agent"))
            .GET().build();
        // 响应头不符合图片要求时立即终止，不等待或下载无效响应体。
        CompletableFuture<HttpResponse<byte[]>> pendingResponse = http.sendAsync(request, response -> {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw ApiException.network("读取封面失败：HTTP " + response.statusCode());
            }
            String contentType = response.headers().firstValue("content-type").orElse("");
            if (!contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
                throw ApiException.network("封面地址未返回图片");
            }
            return HttpResponse.BodySubscribers.ofByteArray();
        });
        requests.put(requestId, pendingResponse);
        CompletableFuture<Cover> result = pendingResponse.thenApply(response -> new Cover(
            response.body(), response.headers().firstValue("content-type").orElseThrow()));
        // 时限覆盖响应体，单独的结果 future 超时时仍能取消底层 HTTP future。
        return result.orTimeout(timeoutMs, TimeUnit.MILLISECONDS).handle((cover, error) -> {
            requests.remove(requestId, pendingResponse);
            if (error == null) return cover;
            pendingResponse.cancel(true);
            Throwable cause = error instanceof CompletionException ? error.getCause() : error;
            if (cause instanceof ApiException apiError) throw apiError;
            if (cause instanceof CancellationException) throw ApiException.cancelled("读取封面已取消");
            LOGGER.warn("读取远程封面失败 host={} errorType={}",
                uri.getHost(), cause.getClass().getSimpleName(), cause);
            throw ApiException.network("读取远程封面失败");
        });
    }

    public void cancel(String requestId) {
        CompletableFuture<?> request = requests.get(requestId);
        if (request != null) request.cancel(true);
    }

    @Override
    public void close() {
        requests.values().forEach(request -> request.cancel(true));
        http.shutdownNow();
    }
}
