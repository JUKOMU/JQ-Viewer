package io.github.jukomu.desktop.feature.network;

import com.sun.net.httpserver.HttpServer;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ImageHostOptimizerTest {
    @Test
    void coversUseSavedRouteBeforeClientStartupAndAppliedRouteAfterSwitch() {
        var routes = ImageHostOptimizer.candidates();
        var original = JmConstants.DEFAULT_IMAGE_DOMAINS;
        try {
            assertEquals(routes.get(0), ImageHostOptimizer.coverHost(""));
            String saved = "saved-dynamic.test";
            String discovered = "new-dynamic.test";
            assertEquals(saved, ImageHostOptimizer.coverHost(saved));
            ImageHostOptimizer.apply(saved);
            JmConstants.DEFAULT_IMAGE_DOMAINS.add(discovered);
            ImageHostOptimizer.apply(routes.get(1));
            assertEquals(routes.get(1), ImageHostOptimizer.coverHost());
            assertTrue(ImageHostOptimizer.candidates().contains(discovered));
            assertTrue(ImageHostOptimizer.candidates().contains(saved));
        } finally {
            JmConstants.DEFAULT_IMAGE_DOMAINS = original;
        }
    }

    @Test
    void fillsFreedSlotAndInterruptsBothDownloadsWhenBackendCloses() throws Exception {
        var hosts = ImageHostOptimizer.candidates();
        var firstPair = new CountDownLatch(2);
        var thirdStarted = new CountDownLatch(1);
        var releaseSecond = new CountDownLatch(1);
        var releaseOthers = new CountDownLatch(1);
        var requested = new ConcurrentLinkedQueue<String>();
        var progress = new ConcurrentLinkedQueue<ImageHostOptimizer.Progress>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var handlers = Executors.newCachedThreadPool(); var coordinator = Executors.newSingleThreadExecutor()) {
            server.setExecutor(handlers);
            server.createContext("/", exchange -> {
                try (exchange) {
                    String host = exchange.getRequestURI().getPath().split("/")[1];
                    requested.add(host);
                    if (host.equals(hosts.get(0)) || host.equals(hosts.get(1))) firstPair.countDown();
                    if (host.equals(hosts.get(2))) thirdStarted.countDown();
                    (host.equals(hosts.get(1)) ? releaseSecond : releaseOthers).await();
                    exchange.sendResponseHeaders(503, -1);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException(error);
                }
            });
            server.start();
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            var optimizer = new ImageHostOptimizer(host -> origin + "/" + host);
            try {
                var batch = optimizer.optimizeAsync(coordinator, progress::add);
                assertTrue(firstPair.await(5, TimeUnit.SECONDS));
                assertEquals(Set.copyOf(hosts.subList(0, 2)), Set.copyOf(optimizer.status().currentHosts()));
                releaseSecond.countDown();
                assertTrue(thirdStarted.await(5, TimeUnit.SECONDS));
                assertEquals(Set.of(hosts.get(0), hosts.get(2)), Set.copyOf(optimizer.status().currentHosts()));

                // A 和 C 的服务器响应仍被阻塞，关闭协调线程池应取消请求并结束本批任务。
                coordinator.shutdownNow();
                var failure = assertThrows(ExecutionException.class, () -> batch.get(5, TimeUnit.SECONDS));
                assertInstanceOf(InterruptedException.class, failure.getCause().getCause());
                assertTrue(coordinator.awaitTermination(5, TimeUnit.SECONDS));
                assertEquals(3, requested.size());
                assertEquals(Set.copyOf(hosts.subList(0, 3)), Set.copyOf(requested));
                var terminal = optimizer.status();
                assertFalse(terminal.running());
                assertTrue(terminal.currentHosts().isEmpty());
                assertEquals(List.of(hosts.get(1)), terminal.hosts().stream().map(ImageHostOptimizer.HostResult::host).toList());
                assertEquals("图片测速被中断", terminal.error());
                assertEquals(1, progress.stream().filter(snapshot -> !snapshot.running()).count());
                assertSame(terminal, List.copyOf(progress).getLast());
                assertEquals(2, progress.stream().mapToInt(snapshot -> snapshot.currentHosts().size()).max().orElseThrow());
            } finally {
                releaseSecond.countDown();
                releaseOthers.countDown();
                server.stop(0);
            }
        }
    }

    @Test
    void startupReusesManualProbeAndOnlyExpectedImagesContributeToSpeed() throws Exception {
        List<String> paths = List.of(
            "/media/photos/1064001/00001.webp", "/media/photos/1064001/00002.webp",
            "/media/photos/1064001/00003.webp", "/media/photos/1064001/00004.webp",
            "/media/photos/1064001/00005.webp");
        var received = new ConcurrentLinkedQueue<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().toString();
                if (path.startsWith("/unavailable/")) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                received.add(path);
                if (!"GET".equals(exchange.getRequestMethod()) || !paths.contains(path)) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                byte[] image = new byte[paths.indexOf(path) + 1];
                exchange.getResponseHeaders().set("Content-Type", "image/webp");
                exchange.sendResponseHeaders(200, image.length);
                exchange.getResponseBody().write(image);
            }
        });
        server.start();
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        String goodHost = ImageHostOptimizer.candidates().get(0);
        var optimizer = new ImageHostOptimizer(host -> host.equals(goodHost) ? origin : origin + "/unavailable");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var single = optimizer.measureHost(goodHost);
            assertTrue(single.available());
            assertTrue(single.bytesPerSecond() > 0);
            assertEquals(3, received.size());
            assertEquals(3, received.stream().distinct().count());
            assertEquals(received.stream().mapToLong(path -> paths.indexOf(path) + 1).sum(), single.bytes());
            received.clear();

            var manual = optimizer.optimizeAsync(executor, progress -> {
                if (started.getCount() > 0) {
                    started.countDown();
                    try {
                        assertTrue(resume.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException error) {
                        throw new AssertionError(error);
                    }
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            // API 此时恢复，启动优选的执行机会排在手动全测之后。
            var startup = optimizer.optimizeAsync(executor, progress -> fail("启动优选重复发起全量测速"));
            resume.countDown();
            var result = manual.get(10, TimeUnit.SECONDS);
            assertSame(result, startup.get(5, TimeUnit.SECONDS));
            assertEquals(goodHost, result.selectedHost());
            assertTrue(result.hosts().stream().filter(ImageHostOptimizer.HostResult::available)
                .allMatch(host -> host.host().equals(goodHost) && host.bytesPerSecond() > 0));
            assertEquals(3, received.size());
            assertEquals(3, received.stream().distinct().count());
            assertEquals(received.stream().mapToLong(path -> paths.indexOf(path) + 1).sum(),
                result.hosts().get(0).bytes());

            String current = ImageHostOptimizer.coverHost();
            var offline = new ImageHostOptimizer(host -> origin + "/unavailable");
            var failed = offline.optimizeAsync(executor, progress -> {
            }).get(10, TimeUnit.SECONDS);
            assertNull(failed.selectedHost());
            assertEquals(ImageHostOptimizer.candidates().size(), failed.hosts().size());
            assertTrue(failed.hosts().stream().allMatch(host -> !host.available()
                && host.bytesPerSecond() == 0 && host.error().contains("503")));
            assertEquals("本次测速没有可用线路", offline.status().error());
            assertEquals(current, ImageHostOptimizer.coverHost());
        } finally {
            resume.countDown();
            server.stop(0);
        }
    }
}
