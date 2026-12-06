package io.github.jukomu.desktop.feature.network;

import org.junit.jupiter.api.Test;
import com.google.gson.JsonParser;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class ReadingApiRoutesTest {
    @Test
    public void chapterMustMatchAndContainAReadableFilename() {
        for (String images : List.of("null", "[]", "[\" \"]", "[{}]", "[12]", "[null]")) {
            assertFalse(ReadingApiRoutes.hasReadableImages(JsonParser.parseString(
                "{\"id\":1064000,\"images\":" + images + "}").getAsJsonObject()));
        }
        for (String images : List.of("[\"001.webp\"]", "[{\"image\":\"002.jpg\"}]")) {
            assertTrue(ReadingApiRoutes.hasReadableImages(JsonParser.parseString(
                "{\"id\":\"1064000\",\"images\":" + images + "}").getAsJsonObject()));
        }
        assertFalse(ReadingApiRoutes.hasReadableImages(JsonParser.parseString(
            "{\"id\":1,\"images\":[\"001.webp\"]}").getAsJsonObject()));
    }

    @Test
    public void onlyReadableDomainsReceiveAutomaticRequestsUntilNextProbe() throws Exception {
        var images = new ConcurrentHashMap<>(Map.of("a.test", "[]", "b.test", "[\"001.webp\"]"));
        var probes = new ConcurrentHashMap<String, List<String>>();
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            String host = request.url().host();
            probes.computeIfAbsent(host, key -> new CopyOnWriteArrayList<>())
                .add(request.method() + " " + request.url().encodedPath());
            if (request.method().equals("HEAD")) {
                return response(request, host.equals("c.test") ? 500 : 200, "");
            }
            assertEquals("1064000", request.url().queryParameter("id"));
            String timestamp = request.header("tokenparam").split(",")[0];
            String chapter = "{\"id\":1064000,\"images\":" + images.get(host) + "}";
            return response(request, 200, "{\"code\":200,\"data\":\"" + encrypt(chapter, timestamp) + "\"}");
        }).build();
        var hosts = List.of("b.test", "https://invalid.test", "a.test", "c.test");
        var routes = new ReadingApiRoutes(http, 0, hosts);
        routes.refresh();
        assertEquals(Map.of("a.test", -1, "b.test", 0, "c.test", -1, "https://invalid.test", -1), routes.states());
        assertEquals(hosts, List.copyOf(routes.states().keySet()));
        assertEquals(List.of("HEAD /setting", "GET /chapter"), probes.get("a.test"));
        assertEquals(List.of("HEAD /setting"), probes.get("c.test"));

        var builder = new OkHttpClient.Builder();
        routes.installRouting(builder, chain -> chain.proceed(chain.request()));
        var business = builder.addInterceptor(chain -> response(chain.request(), 200, "")).build();
        var read = new Request.Builder().url("https://" + JmConstants.PLACEHOLDER_HOST + "/chapter?id=42")
            .header("token", "test").build();
        try (var result = business.newCall(read).execute()) {
            assertEquals("b.test", result.request().url().host());
        }
        // 登录会话可能仍指向刚刚探活失败的域名。
        var pinned = read.newBuilder().url("https://a.test/chapter?id=42").build();
        assertThrows(java.io.IOException.class,
            () -> business.newCall(pinned).execute());
        var loginHost = new AtomicReference<>("a.test");
        var loginStarted = new CountDownLatch(1);
        var cookieReady = new CountDownLatch(1);
        routes.setSessionRecovery(loginHost::get, previousHost -> {
            if (loginHost.get().equals(previousHost)) {
                Request login = pinned.newBuilder().url("https://" + previousHost + "/login").build();
                try (var signedIn = business.newCall(login).execute()) {
                    loginHost.set(signedIn.request().url().host());
                    loginStarted.countDown();
                    assertTrue(cookieReady.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                } catch (java.io.IOException error) {
                    throw new AssertionError(error);
                }
            }
            return loginHost.get();
        });
        var recovery = CompletableFuture.runAsync(routes::refresh);
        assertTrue(loginStarted.await(5, TimeUnit.SECONDS));
        var waiting = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var entered = new CountDownLatch(1);
            var queuedRead = waiting.submit(() -> {
                entered.countDown();
                try (var result = business.newCall(pinned).execute()) {
                    return result.request().url().host();
                }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> queuedRead.get(100, TimeUnit.MILLISECONDS));
            cookieReady.countDown();
            assertEquals("b.test", queuedRead.get(5, TimeUnit.SECONDS));
        } finally {
            cookieReady.countDown();
            waiting.shutdownNow();
        }
        recovery.get(5, TimeUnit.SECONDS);
        try (var result = business.newCall(pinned).execute()) {
            assertEquals("b.test", loginHost.get());
            assertEquals("b.test", result.request().url().host());
        }
        images.put("b.test", "[]");
        routes.refresh();
        assertTrue(routes.states().values().stream().allMatch(state -> state == -1));
        images.put("a.test", "[{\"image\":\"002.jpg\"}]");
        routes.refresh();
        try (var result = business.newCall(read).execute()) {
            assertEquals("a.test", result.request().url().host());
        }
        images.put("b.test", "[\"003.jpg\"]");
        routes.refresh();
        try (var result = business.newCall(read).execute()) {
            assertEquals("b.test", result.request().url().host());
        }
    }

    private static Response response(Request request, int status, String body) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status).message("test").body(ResponseBody.create(body, null)).build();
    }

    private static String encrypt(String json, String timestamp) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(
                (timestamp + JmConstants.APP_DATA_SECRET).getBytes(StandardCharsets.UTF_8));
            var key = new StringBuilder();
            for (byte value : digest) key.append(String.format("%02x", value));
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.toString().getBytes(StandardCharsets.UTF_8), "AES"));
            return Base64.getEncoder().encodeToString(cipher.doFinal(json.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException error) {
            throw new AssertionError(error);
        }
    }
}
