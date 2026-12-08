package io.github.jukomu.desktop.feature.network;

import com.sun.net.httpserver.HttpServer;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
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
