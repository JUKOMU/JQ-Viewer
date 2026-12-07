package io.github.jukomu.desktop.feature.network;

import io.github.jukomu.jmcomic.core.constant.JmConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 在不改变 JM 库实现的前提下测量并应用图片 CDN Host。
 */
public final class ImageHostOptimizer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ImageHostOptimizer.class);

    public record HostResult(String host, boolean available, long elapsedMs,
                             long bytes, long bytesPerSecond, String error) {
    }

    private record RoundResult(long elapsedMs, long bytes, long bytesPerSecond) {
    }

    /**
     * 完整测速结果；未选出 Host 时 selectedHost 为 null。
     */
    public record Result(String selectedHost, List<HostResult> hosts, long runId, long revision) {
    }

    /**
     * 当前图片线路测速状态，供事件和页面快照查询共同使用。
     */
    public record Progress(long runId, long revision, boolean running, String currentHost,
                           List<HostResult> hosts, String error) {
    }

    // 每条 CDN 线路下载同一组样本，API 线路不可用时也可以比较吞吐量。
    private static final List<String> SAMPLE_IMAGE_PATHS = List.of(
        "/media/photos/1064001/00001.webp",
        "/media/photos/1064001/00002.webp",
        "/media/photos/1064001/00003.webp",
        "/media/photos/1064001/00004.webp",
        "/media/photos/1064001/00005.webp");
    private static final int SAMPLE_ROUNDS = 2;
    private static final long IMAGE_PROBE_TIMEOUT_SECONDS = 3;
    private static final long HOST_PROBE_TIMEOUT_SECONDS = 32;
    private static final HttpClient IMAGE_PROBE_CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(IMAGE_PROBE_TIMEOUT_SECONDS))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();
    private static final String DEFAULT_COVER_HOST = JmConstants.DEFAULT_IMAGE_DOMAINS.get(0);
    private static final LinkedHashSet<String> knownHosts = new LinkedHashSet<>(JmConstants.DEFAULT_IMAGE_DOMAINS);
    public static final ImageHostOptimizer INSTANCE = new ImageHostOptimizer(host -> "https://" + host);
    private final Function<String, String> origin;
    private final Object fullProbeLock = new Object();
    private FutureTask<Result> fullProbe;
    private final AtomicLong runIds = new AtomicLong();
    private final AtomicLong revisions = new AtomicLong();
    private volatile Progress latestProgress = new Progress(
        0, 0, false, null, List.of(), null);

    ImageHostOptimizer(Function<String, String> origin) {
        this.origin = origin;
    }

    /**
     * 返回内置图片 Host 与当前 JM 配置合并后的候选列表。
     */
    public static synchronized List<String> candidates() {
        knownHosts.addAll(JmConstants.DEFAULT_IMAGE_DOMAINS);
        return List.copyOf(knownHosts);
    }

    /**
     * 判断 Host 是否仍属于客户端当前候选集合。
     */
    public static boolean contains(String host) {
        return host != null && candidates().contains(host);
    }

    /** 已应用的 Host 位于 JM 图片列表首位；尚未优选时使用内置首项。 */
    public static synchronized String coverHost() {
        return JmConstants.DEFAULT_IMAGE_DOMAINS.get(0);
    }

    /** 离线读取旧封面时，在线客户端可能还没有恢复已保存的线路。 */
    public static String coverHost(String savedHost) {
        return savedHost == null || savedHost.isBlank() ? DEFAULT_COVER_HOST : savedHost;
    }

    /**
     * 将后续由 JM 解析生成的图片 URL 固定到指定 Host。
     */
    public static synchronized void apply(String host) {
        // JM 在当前列表的锁内追加动态域名。替换首选线路前，先保留本次会话发现的候选。
        var previous = JmConstants.DEFAULT_IMAGE_DOMAINS;
        synchronized (previous) {
            knownHosts.addAll(previous);
            knownHosts.add(host);
            JmConstants.DEFAULT_IMAGE_DOMAINS = new CopyOnWriteArrayList<>(List.of(host));
        }
    }

    /**
     * 返回最近一次图片线路测速状态。
     */
    public Progress status() {
        return latestProgress;
    }

    /**
     * 在排队前取得本次全量测速任务，重叠的启动优选和手动请求共享同一结果。
     * 进度由创建任务的调用方发布，单条测速独立执行。
     */
    public CompletableFuture<Result> optimizeAsync(Executor executor, Consumer<Progress> progressListener) {
        FutureTask<Result> task;
        synchronized (fullProbeLock) {
            if (fullProbe == null || fullProbe.isDone()) {
                fullProbe = new FutureTask<>(() -> optimize(candidates(), progressListener, true));
            }
            task = fullProbe;
        }
        return CompletableFuture.supplyAsync(() -> {
            task.run();
            try {
                return task.get();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待图片测速时被中断", error);
            } catch (ExecutionException error) {
                throw new CompletionException(error.getCause());
            }
        }, executor);
    }

    /**
     * 仅测量指定图片 Host，不改变客户端当前 Host。
     */
    public HostResult measureHost(String host) {
        return optimize(List.of(host), ignored -> {
        }, false).hosts().get(0);
    }

    private synchronized Result optimize(
        List<String> hostCandidates, Consumer<Progress> progressListener,
        boolean publishStatus) {
        long runId = runIds.incrementAndGet();
        long runStarted = System.nanoTime();
        List<HostResult> results = new ArrayList<>();
        LOGGER.info("image_route operation=optimize status=started runId={} hosts={} hostCount={}",
            runId, hostCandidates, hostCandidates.size());
        publishProgress(runId, true, null, results, null, progressListener, publishStatus);
        try {
            String selectedHost = null;
            long selectedSpeed = -1;

            for (int hostIndex = 0; hostIndex < hostCandidates.size(); hostIndex++) {
                String host = hostCandidates.get(hostIndex);
                String baseUrl = origin.apply(host);
                long hostStarted = System.nanoTime();
                long hostDeadline = hostStarted + Duration.ofSeconds(HOST_PROBE_TIMEOUT_SECONDS).toNanos();
                LOGGER.info("image_route operation=host_probe status=started runId={} host={} index={} total={}",
                    runId, host, hostIndex + 1, hostCandidates.size());
                publishProgress(runId, true, host, results, null, progressListener, publishStatus);
                List<RoundResult> rounds = new ArrayList<>();
                String errorMessage = null;
                boolean hostTimedOut = false;
                int timedOutRound = 0;
                int timedOutImage = 0;
                for (int round = 0; round < SAMPLE_ROUNDS; round++) {
                    if (System.nanoTime() >= hostDeadline) {
                        hostTimedOut = true;
                        timedOutRound = round + 1;
                        timedOutImage = 1;
                        break;
                    }
                    long started = System.nanoTime();
                    long bytes = 0;
                    int imageIndex = 0;
                    boolean requestLimitedByHostDeadline = false;
                    try {
                        for (; imageIndex < SAMPLE_IMAGE_PATHS.size(); imageIndex++) {
                            long remainingNanos = hostDeadline - System.nanoTime();
                            if (remainingNanos <= 0) {
                                hostTimedOut = true;
                                timedOutRound = round + 1;
                                timedOutImage = imageIndex + 1;
                                break;
                            }
                            requestLimitedByHostDeadline = remainingNanos
                                <= Duration.ofSeconds(IMAGE_PROBE_TIMEOUT_SECONDS).toNanos();
                            byte[] content = fetchImageBytesWithTimeout(
                                baseUrl + SAMPLE_IMAGE_PATHS.get(imageIndex), remainingNanos);
                            requestLimitedByHostDeadline = false;
                            bytes += content.length;
                        }
                        if (hostTimedOut) break;
                        long elapsedMs = Math.max(1,
                            Duration.ofNanos(System.nanoTime() - started).toMillis());
                        rounds.add(new RoundResult(elapsedMs, bytes, bytes * 1000 / elapsedMs));
                    } catch (IOException | RuntimeException error) {
                        if (requestLimitedByHostDeadline || System.nanoTime() >= hostDeadline) {
                            hostTimedOut = true;
                            timedOutRound = round + 1;
                            timedOutImage = imageIndex + 1;
                            break;
                        }
                        if (errorMessage == null) {
                            errorMessage = error.getMessage() == null
                                ? error.getClass().getSimpleName() : error.getMessage();
                        }
                    }
                }
                long hostElapsedMs = elapsedMs(hostStarted);
                long elapsedMs = 0;
                long bytes = 0;
                long speed = 0;
                boolean available = !hostTimedOut && !rounds.isEmpty();
                if (available) {
                    elapsedMs = rounds.stream().mapToLong(RoundResult::elapsedMs).sum()
                        / rounds.size();
                    bytes = rounds.stream().mapToLong(RoundResult::bytes).sum() / rounds.size();
                    speed = rounds.stream().mapToLong(RoundResult::bytesPerSecond).sum()
                        / rounds.size();
                }
                String resultError = hostTimedOut
                    ? "图片 Host 测速超时：" + HOST_PROBE_TIMEOUT_SECONDS + "s"
                    : (rounds.isEmpty() ? errorMessage : null);
                results.add(new HostResult(host, available, available ? elapsedMs : hostElapsedMs,
                    available ? bytes : 0, available ? speed : 0, resultError));
                if (hostTimedOut) {
                    LOGGER.warn("image_route operation=host_probe status=timeout runId={} host={} "
                            + "index={} total={} elapsedMs={} rounds={} round={} image={}",
                        runId, host, hostIndex + 1, hostCandidates.size(), hostElapsedMs, rounds.size(),
                        timedOutRound, timedOutImage);
                } else if (!available) {
                    LOGGER.warn("image_route operation=host_probe status=failed runId={} host={} "
                            + "index={} total={} elapsedMs={} rounds={} error={}",
                        runId, host, hostIndex + 1, hostCandidates.size(), hostElapsedMs,
                        rounds.size(), resultError);
                } else {
                    LOGGER.info("image_route operation=host_probe status=success runId={} host={} "
                            + "index={} total={} elapsedMs={} rounds={} bytes={} bytesPerSecond={}",
                        runId, host, hostIndex + 1, hostCandidates.size(), hostElapsedMs,
                        rounds.size(), bytes, speed);
                }
                publishProgress(runId, true, null, results, null, progressListener, publishStatus);
                if (available && speed > selectedSpeed) {
                    selectedHost = host;
                    selectedSpeed = speed;
                }
            }
            Progress completed = publishProgress(
                runId, false, null, results, null, progressListener, publishStatus);
            LOGGER.info("image_route operation=optimize status=completed runId={} hosts={} selectedHost={} elapsedMs={}",
                runId, hostCandidates.size(), selectedHost, elapsedMs(runStarted));
            return new Result(selectedHost, List.copyOf(results), runId, completed.revision());
        } catch (RuntimeException error) {
            LOGGER.warn("image_route operation=optimize status=failed runId={} elapsedMs={} errorType={}",
                runId, elapsedMs(runStarted), error.getClass().getSimpleName(), error);
            publishProgress(runId, false, null, results, error.getMessage(), progressListener, publishStatus);
            throw error;
        }
    }

    /**
     * 图片测速使用短时限请求，避免 JM 正常下载策略延长单张图片的等待。
     */
    private static byte[] fetchImageBytesWithTimeout(String url, long remainingNanos)
        throws IOException {
        long timeoutNanos = Math.min(
            Duration.ofSeconds(IMAGE_PROBE_TIMEOUT_SECONDS).toNanos(), remainingNanos);
        HttpRequest.Builder request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofNanos(Math.max(1, timeoutNanos)))
            .header("user-agent", JmConstants.DEFAULT_API_HEADERS.get("user-agent"))
            .GET();
        try {
            HttpResponse<byte[]> response = IMAGE_PROBE_CLIENT.send(
                request.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IOException("图片测速请求失败：HTTP " + response.statusCode());
            }
            byte[] content = response.body();
            if (content.length == 0) {
                throw new IOException("图片测速响应为空");
            }
            return content;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("图片测速被中断", error);
        }
    }

    private static long elapsedMs(long started) {
        return Duration.ofNanos(System.nanoTime() - started).toMillis();
    }

    private Progress publishProgress(
        long runId, boolean running, String currentHost, List<HostResult> hosts, String error,
        Consumer<Progress> progressListener, boolean publishStatus
    ) {
        Progress progress = new Progress(
            runId, revisions.incrementAndGet(), running, currentHost, List.copyOf(hosts), error);
        if (publishStatus) latestProgress = progress;
        progressListener.accept(progress);
        return progress;
    }
}
