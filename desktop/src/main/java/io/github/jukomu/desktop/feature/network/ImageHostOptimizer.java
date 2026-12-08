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
import java.util.*;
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

    /**
     * 完整测速结果；未选出 Host 时 selectedHost 为 null。
     */
    public record Result(String selectedHost, List<HostResult> hosts, long runId, long revision) {
    }

    /**
     * 当前图片线路测速状态，供事件和页面快照查询共同使用。
     */
    public record Progress(long runId, long revision, boolean running, List<String> currentHosts,
                           List<HostResult> hosts, String error) {
    }

    // 每条线路独立从固定章节抽样，测速无需依赖 API 线路。
    private static final List<String> SAMPLE_IMAGE_PATHS = List.of(
        "/media/photos/1064001/00001.webp",
        "/media/photos/1064001/00002.webp",
        "/media/photos/1064001/00003.webp",
        "/media/photos/1064001/00004.webp",
        "/media/photos/1064001/00005.webp");
    private static final int SAMPLES_PER_HOST = 3;
    private static final int PARALLEL_HOSTS = 2;
    private static final long IMAGE_PROBE_TIMEOUT_SECONDS = 3;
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
        0, 0, false, List.of(), List.of(), null);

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

    /**
     * 已应用的 Host 位于 JM 图片列表首位；尚未优选时使用内置首项。
     */
    public static synchronized String coverHost() {
        return JmConstants.DEFAULT_IMAGE_DOMAINS.get(0);
    }

    /**
     * 离线读取旧封面时，在线客户端可能还没有恢复已保存的线路。
     */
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
                fullProbe = new FutureTask<>(() -> optimize(candidates(), progressListener));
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
    public synchronized HostResult measureHost(String host) {
        return probeHost(host);
    }

    private synchronized Result optimize(List<String> hostCandidates, Consumer<Progress> progressListener) {
        long runId = runIds.incrementAndGet();
        long started = System.nanoTime();
        var remaining = hostCandidates.iterator();
        List<String> currentHosts = new ArrayList<>(PARALLEL_HOSTS);
        List<HostResult> results = new ArrayList<>();
        LOGGER.info("image_route operation=optimize status=started runId={} hosts={}", runId, hostCandidates);
        publishProgress(runId, true, currentHosts, results, null, progressListener);

        // 两个工作线程共用候选队列。取下一条线路和发布快照串行，实际下载在锁外进行。
        Runnable measure = () -> {
            while (true) {
                String host;
                synchronized (currentHosts) {
                    if (Thread.currentThread().isInterrupted() || !remaining.hasNext()) return;
                    host = remaining.next();
                    currentHosts.add(host);
                    publishProgress(runId, true, currentHosts, results, null, progressListener);
                }
                HostResult result = probeHost(host);
                synchronized (currentHosts) {
                    currentHosts.remove(host);
                    results.add(result);
                    publishProgress(runId, true, currentHosts, results, null, progressListener);
                }
            }
        };
        try {
            // invokeAll 将协调线程的中断传给工作线程；关闭线程池后再发布终态快照。
            try (var workers = Executors.newFixedThreadPool(PARALLEL_HOSTS,
                    runnable -> new Thread(runnable, "jq-viewer-image-host-probe"))) {
                var tasks = workers.invokeAll(Collections.nCopies(PARALLEL_HOSTS, Executors.callable(measure)));
                for (var task : tasks) task.get();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("图片测速被中断", error);
            } catch (ExecutionException error) {
                throw new CompletionException(error.getCause());
            }
            // 结果沿用候选顺序，速度相同时优先选择排在前面的线路。
            results.sort(Comparator.comparingInt(result -> hostCandidates.indexOf(result.host())));
            String selectedHost = results.stream().filter(HostResult::available)
                .max(Comparator.comparingLong(HostResult::bytesPerSecond))
                .map(HostResult::host).orElse(null);
            Progress completed = publishProgress(runId, false, List.of(), results,
                selectedHost == null ? "本次测速没有可用线路" : null, progressListener);
            LOGGER.info("image_route operation=optimize status=completed runId={} selectedHost={} elapsedMs={}",
                runId, selectedHost, elapsedMs(started));
            return new Result(selectedHost, completed.hosts(), runId, completed.revision());
        } catch (RuntimeException error) {
            LOGGER.warn("image_route operation=optimize status=failed runId={}", runId, error);
            publishProgress(runId, false, List.of(), results, error.getMessage(), progressListener);
            throw error;
        }
    }

    /**
     * 每次独立抽取三张不同的图片，只有全部下载成功才计算吞吐量。
     */
    private HostResult probeHost(String host) {
        var samples = new ArrayList<>(SAMPLE_IMAGE_PATHS);
        Collections.shuffle(samples, ThreadLocalRandom.current());
        long started = System.nanoTime();
        long bytes = 0;
        try {
            String baseUrl = origin.apply(host);
            for (String path : samples.subList(0, SAMPLES_PER_HOST)) {
                bytes += fetchImageBytesWithTimeout(baseUrl + path).length;
            }
        } catch (IOException | IllegalArgumentException error) {
            long elapsed = elapsedMs(started);
            String reason = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            LOGGER.warn("image_route operation=host_probe status=failed host={} elapsedMs={} error={}",
                host, elapsed, reason);
            return new HostResult(host, false, elapsed, 0, 0, reason);
        }
        long elapsed = Math.max(1, elapsedMs(started));
        long speed = bytes * 1000 / elapsed;
        LOGGER.info("image_route operation=host_probe status=success host={} elapsedMs={} bytes={} bytesPerSecond={}",
            host, elapsed, bytes, speed);
        return new HostResult(host, true, elapsed, bytes, speed, null);
    }

    /**
     * 图片测速使用短时限请求，避免 JM 正常下载策略延长单张图片的等待。
     */
    private static byte[] fetchImageBytesWithTimeout(String url) throws IOException {
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(IMAGE_PROBE_TIMEOUT_SECONDS))
            .header("user-agent", JmConstants.DEFAULT_API_HEADERS.get("user-agent"))
            .GET().build();
        // 等待完整响应体也计入单图时限。
        var download = IMAGE_PROBE_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            HttpResponse<byte[]> response = download.get(IMAGE_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IOException("图片测速请求失败：HTTP " + response.statusCode());
            }
            byte[] content = response.body();
            if (content.length == 0) {
                throw new IOException("图片测速响应为空");
            }
            return content;
        } catch (TimeoutException error) {
            download.cancel(true);
            throw new IOException("单张图片测速超时", error);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof IOException failure) throw failure;
            throw new CompletionException(error.getCause());
        } catch (InterruptedException error) {
            download.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("图片测速被中断", error);
        }
    }

    private static long elapsedMs(long started) {
        return Duration.ofNanos(System.nanoTime() - started).toMillis();
    }

    private Progress publishProgress(
        long runId, boolean running, List<String> currentHosts, List<HostResult> hosts, String error,
        Consumer<Progress> progressListener
    ) {
        Progress progress = new Progress(
            runId, revisions.incrementAndGet(), running, List.copyOf(currentHosts), List.copyOf(hosts), error);
        latestProgress = progress;
        progressListener.accept(progress);
        return progress;
    }
}
