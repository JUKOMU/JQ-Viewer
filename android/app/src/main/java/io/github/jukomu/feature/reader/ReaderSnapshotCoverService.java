package io.github.jukomu.feature.reader;

import io.github.jukomu.jmcomic.core.constant.JmConstants;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** 阅读快照专用的远程封面读取；请求标识用于取消底层网络传输。 */
public final class ReaderSnapshotCoverService implements AutoCloseable {
    public record Cover(byte[] bytes, String mimeType) {
    }

    private final OkHttpClient http = new OkHttpClient();
    private final Map<String, Call> requests = new ConcurrentHashMap<>();

    public CompletableFuture<Cover> read(String requestId, String url, int timeoutMs) {
        if (requestId == null || requestId.isEmpty() || url == null || timeoutMs <= 0) {
            throw new IllegalArgumentException("封面请求需要 requestId、URL 和有效超时");
        }
        Request request = new Request.Builder().url(url)
            .header("User-Agent", JmConstants.DEFAULT_API_HEADERS.get("user-agent"))
            .build();
        Call call = http.newCall(request);
        // OkHttp 的 call timeout 覆盖连接、重定向和完整响应体读取。
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS);
        requests.put(requestId, call);
        CompletableFuture<Cover> result = new CompletableFuture<>();
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call failedCall, IOException error) {
                requests.remove(requestId, failedCall);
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
                } finally {
                    requests.remove(requestId, completedCall);
                }
            }
        });
        return result;
    }

    public void cancel(String requestId) {
        Call call = requests.get(requestId);
        if (call != null) call.cancel();
    }

    @Override
    public void close() {
        http.dispatcher().cancelAll();
        http.dispatcher().executorService().shutdownNow();
        http.connectionPool().evictAll();
    }
}
