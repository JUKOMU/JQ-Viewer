package io.github.jukomu.runtime;

import io.github.jukomu.jmcomic.core.constant.JmConstants;
import okhttp3.*;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ImageHostOptimizerTest {
    @Test
    public void coversUseSavedRouteBeforeClientStartupAndAppliedRouteAfterSwitch() {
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
    public void failedHostReleasesItsSlotWhileSingleProbeWaitsForTheSharedBatch() throws Exception {
        List<String> hosts = ImageHostOptimizer.candidates();
        String slow = hosts.get(0);
        String failing = hosts.get(1);
        String next = hosts.get(2);
        var firstPair = new CountDownLatch(2);
        var releaseSlow = new CountDownLatch(1);
        var releaseFailing = new CountDownLatch(1);
        var replacementStarted = new CountDownLatch(1);
        var singleQueued = new CountDownLatch(1);
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        var failedRequests = new AtomicInteger();
        var requests = new ConcurrentLinkedQueue<String>();
        var paths = new ConcurrentLinkedQueue<String>();
        var client = new OkHttpClient.Builder().addInterceptor(chain -> {
            var url = chain.request().url();
            String host = url.host();
            String path = url.encodedPath();
            requests.add(host);
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                boolean success = host.equals(slow) || host.equals("single.test");
                if (host.equals(slow) && paths.isEmpty()) {
                    firstPair.countDown();
                    assertTrue(releaseSlow.await(5, TimeUnit.SECONDS));
                }
                if (host.equals(slow)) paths.add(path);
                if (host.equals(failing) && failedRequests.incrementAndGet() == 1) {
                    firstPair.countDown();
                    assertTrue(releaseFailing.await(5, TimeUnit.SECONDS));
                    success = true;
                }
                if (host.equals(next)) replacementStarted.countDown();
                assertTrue(path.matches("/media/photos/1064001/0000[1-5]\\.webp"));
                int size = Character.digit(path.charAt(path.lastIndexOf('.') - 1), 10);
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(success ? 200 : 503).message(success ? "OK" : "Unavailable")
                    .body(ResponseBody.create(new byte[size], MediaType.get("image/webp"))).build();
            } catch (InterruptedException error) {
                throw new AssertionError(error);
            } finally {
                active.decrementAndGet();
            }
        }).build();
        var optimizer = new ImageHostOptimizer(client);
        var singleExecutor = Executors.newSingleThreadExecutor();
        try {
            var manual = optimizer.optimizeAsync(ForkJoinPool.commonPool(), progress -> {
            });
            assertTrue(firstPair.await(5, TimeUnit.SECONDS));
            assertEquals(2, optimizer.status().currentHosts().size());
            var startup = optimizer.optimizeAsync(ForkJoinPool.commonPool(),
                progress -> fail("启动优选重复发起全量测速"));
            var single = CompletableFuture.supplyAsync(() -> {
                singleQueued.countDown();
                return optimizer.measureHost("single.test");
            }, singleExecutor);
            assertTrue(singleQueued.await(5, TimeUnit.SECONDS));
            releaseFailing.countDown();
            assertTrue(replacementStarted.await(5, TimeUnit.SECONDS));
            releaseSlow.countDown();
            var result = manual.get(10, TimeUnit.SECONDS);
            assertSame(result, startup.get(5, TimeUnit.SECONDS));
            assertTrue(single.get(5, TimeUnit.SECONDS).available());
            assertEquals(2, peak.get());
            assertEquals(hosts, result.hosts().stream().map(ImageHostOptimizer.HostResult::host)
                .collect(java.util.stream.Collectors.toList()));
            var order = List.copyOf(requests);
            assertEquals(order.size() - 3, order.indexOf("single.test"));
            assertEquals(slow, result.selectedHost());
            assertEquals(3, paths.size());
            assertEquals(3L, paths.stream().distinct().count());
            assertEquals(paths.stream().mapToLong(path -> Character.digit(path.charAt(path.lastIndexOf('.') - 1), 10)).sum(),
                result.hosts().get(0).bytes());
            assertEquals(2, failedRequests.get());
            var failed = result.hosts().get(1);
            assertFalse(failed.available());
            assertTrue(failed.error().contains("503"));
            assertEquals(0, failed.bytes());
            assertEquals(0, failed.bytesPerSecond());
        } finally {
            releaseSlow.countDown();
            releaseFailing.countDown();
            singleExecutor.shutdownNow();
        }
    }
}
