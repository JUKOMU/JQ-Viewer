package io.github.jukomu.runtime;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ImageHostOptimizerTest {
    @Test
    public void apiReadyDuringManualFullProbeReusesItsResult() throws Exception {
        String goodHost = ImageHostOptimizer.candidates().get(0);
        CountDownLatch firstRequest = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicInteger imageRequests = new AtomicInteger();
        var client = new OkHttpClient.Builder().addInterceptor(chain -> {
            boolean available = chain.request().url().host().equals(goodHost);
            if (available) {
                imageRequests.incrementAndGet();
                firstRequest.countDown();
                try {
                    assertTrue(resume.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    throw new AssertionError(error);
                }
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(available ? 200 : 404).message(available ? "OK" : "Not Found")
                .body(ResponseBody.create(new byte[]{1}, MediaType.get("image/webp"))).build();
        }).build();
        try {
            var optimizer = new ImageHostOptimizer(client);
            var manual = optimizer.optimizeAsync(ForkJoinPool.commonPool(), progress -> {});
            assertTrue(firstRequest.await(5, TimeUnit.SECONDS));
            var startup = optimizer.optimizeAsync(ForkJoinPool.commonPool(),
                progress -> fail("启动优选重复发起全量测速"));
            resume.countDown();
            var result = manual.get(10, TimeUnit.SECONDS);
            assertSame(result, startup.get(5, TimeUnit.SECONDS));
            assertEquals(goodHost, result.selectedHost());
            assertEquals(10, imageRequests.get());
        } finally {
            resume.countDown();
        }
    }
}
