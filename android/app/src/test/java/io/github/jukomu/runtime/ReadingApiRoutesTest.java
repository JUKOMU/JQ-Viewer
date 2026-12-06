package io.github.jukomu.runtime;

import org.junit.Test;
import com.google.gson.JsonParser;
import io.github.jukomu.feature.catalog.ApiService;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import io.github.jukomu.jmcomic.core.config.JmConfiguration;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import io.github.jukomu.jmcomic.core.net.provider.JmDomainManager;
import okhttp3.HttpUrl;
import okhttp3.JavaNetCookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.net.CookieManager;
import java.net.CookiePolicy;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

public class ReadingApiRoutesTest {
    @Test
    public void logoutDuringRouteLoginDiscardsLateCookie() throws Exception {
        var loginEntered = new CountDownLatch(1);
        var releaseLogin = new CountDownLatch(1);
        var current = new AtomicBoolean(true);
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var jar = new JavaNetCookieJar(cookies);
        var http = new OkHttpClient.Builder().cookieJar(jar).addInterceptor(chain -> {
            Request request = chain.request();
            String path = request.url().encodedPath();
            String data = "{}";
            if (path.equals("/login")) {
                loginEntered.countDown();
                try {
                    assertTrue(releaseLogin.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
                data = "{\"username\":\"alice\",\"s\":\"old-session\"}";
            }
            String timestamp = request.header("tokenparam").split(",")[0];
            return response(request, 200, "{\"code\":200,\"data\":\"" + encrypt(data, timestamp) + "\"}");
        }).build();
        var config = new JmConfiguration.Builder().build();
        var manager = new JmDomainManager(List.of("b.test"));
        try (var client = new JmApiClient(config, http, cookies, manager)) {
            client.useDomain("b.test");
            var service = new ApiService(client, null, null);
            var recovery = CompletableFuture.supplyAsync(() -> assertThrows(IllegalStateException.class,
                () -> service.restoreReadingLogin("alice", "test", current::get, user -> {
                    throw new AssertionError("退出后不应提交登录状态");
                })));
            try {
                assertTrue(loginEntered.await(5, TimeUnit.SECONDS));
                current.set(false);
                client.logout();
            } finally {
                releaseLogin.countDown();
            }
            assertEquals("认证状态已变化", recovery.get(5, TimeUnit.SECONDS).getMessage());
            assertTrue(jar.loadForRequest(HttpUrl.get("https://b.test/album")).isEmpty());
        }
    }

    @Test
    public void chapterMustMatchAndContainAReadableFilename() {
        for (String images : List.of("null", "[]", "[\" \"]", "[{}]", "[12]", "[null]",
            "[\"/\"]", "[{\"image\":\"..\"}]", "[\"001.webp\",null]")) {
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
        String readableHost = "xn--bcher-kva.test";
        var images = new ConcurrentHashMap<>(Map.of("a.test", "[]", readableHost, "[\"001.webp\"]"));
        var probes = new ConcurrentHashMap<String, List<String>>();
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            String host = request.url().host();
            assertEquals(host, request.header("Authority"));
            assertEquals("https://" + host, request.header("Origin"));
            assertEquals("https://" + host, request.header("Referer"));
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
        var hosts = List.of("bücher.test", "https://invalid.test", "A.TEST", "c.test");
        var routes = new ReadingApiRoutes(http, 0, hosts);
        routes.refresh();
        assertEquals(Map.of("A.TEST", -1, "bücher.test", 0, "c.test", -1, "https://invalid.test", -1), routes.states());
        assertEquals(hosts, List.copyOf(routes.states().keySet()));
        assertEquals(List.of("HEAD /setting", "GET /chapter"), probes.get("a.test"));
        assertEquals(List.of("HEAD /setting"), probes.get("c.test"));

        var builder = new OkHttpClient.Builder();
        routes.installRouting(builder, chain -> chain.proceed(chain.request()));
        var business = builder.addInterceptor(chain -> response(chain.request(), 200, "")).build();
        var read = new Request.Builder().url("https://" + JmConstants.PLACEHOLDER_HOST + "/chapter?id=42")
            .header("token", "test").build();
        try (var result = business.newCall(read).execute()) {
            assertEquals(readableHost, result.request().url().host());
        }
        // 登录会话可能仍指向刚刚探活失败的域名。
        var pinned = read.newBuilder().url("https://a.test/chapter?id=42").build();
        assertThrows(java.io.IOException.class,
            () -> business.newCall(pinned).execute());
        try (var sdk = new JmApiClient(new JmConfiguration.Builder().build(), new OkHttpClient(), new CookieManager(),
            new JmDomainManager(hosts))) {
            routes.select(sdk, "A.TEST");
            assertEquals("A.TEST", sdk.getUsedDomain());
            try (var result = business.newCall(pinned).execute()) {
                assertEquals("a.test", result.request().url().host());
            }
            routes.select(sdk, null);
        }
        var loginHost = new AtomicReference<>("A.TEST");
        var loginStarted = new CountDownLatch(1);
        var cookieReady = new CountDownLatch(1);
        routes.setSessionRecovery(loginHost::get, () -> {
            Request login = pinned.newBuilder().url("https://" + loginHost.get() + "/login").build();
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
            assertEquals(readableHost, queuedRead.get(5, TimeUnit.SECONDS));
        } finally {
            cookieReady.countDown();
            waiting.shutdownNow();
        }
        recovery.get(5, TimeUnit.SECONDS);
        try (var result = business.newCall(pinned).execute()) {
            assertEquals(readableHost, loginHost.get());
            assertEquals(readableHost, result.request().url().host());
        }
        images.put(readableHost, "[]");
        routes.refresh();
        assertTrue(routes.states().values().stream().allMatch(state -> state == -1));
        images.put("a.test", "[{\"image\":\"002.jpg\"}]");
        routes.refresh();
        try (var result = business.newCall(read).execute()) {
            assertEquals("a.test", result.request().url().host());
        }
        images.put(readableHost, "[\"003.jpg\"]");
        routes.refresh();
        try (var result = business.newCall(read).execute()) {
            assertEquals(readableHost, result.request().url().host());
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
