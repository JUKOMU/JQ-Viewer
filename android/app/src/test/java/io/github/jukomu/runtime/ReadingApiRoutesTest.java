package io.github.jukomu.runtime;

import com.google.gson.JsonParser;
import io.github.jukomu.jmcomic.api.exception.ResponseException;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import io.github.jukomu.jmcomic.core.config.JmConfiguration;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import io.github.jukomu.jmcomic.core.net.provider.JmDomainManager;
import okhttp3.FormBody;
import okhttp3.JavaNetCookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ReadingApiRoutesTest {
    private final JmConfiguration config = new JmConfiguration.Builder().retryTimes(0).build();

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
            if (host.equals("c.test")) return response(request, 500, "");
            assertEquals("1064000", request.url().queryParameter("id"));
            String timestamp = request.header("tokenparam").split(",")[0];
            String chapter = "{\"id\":1064000,\"images\":" + images.get(host) + "}";
            return response(request, 200, "{\"code\":200,\"data\":\"" + encrypt(chapter, timestamp) + "\"}");
        }).build();
        var hosts = List.of("bücher.test", "https://invalid.test", "A.TEST", "c.test");
        var routes = new ReadingApiRoutes(http, config, hosts);
        routes.refresh();
        assertTrue(routes.states().get("bücher.test") >= 0);
        assertEquals(Map.of("A.TEST", -1, "bücher.test", routes.states().get("bücher.test"),
            "c.test", -1, "https://invalid.test", -1), routes.states());
        assertEquals(hosts, List.copyOf(routes.states().keySet()));
        assertEquals(List.of("GET /chapter"), probes.get("a.test"));
        assertEquals(List.of("GET /chapter"), probes.get("c.test"));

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
        assertThrows(IOException.class,
            () -> business.newCall(pinned).execute());
        try (var client = new JmApiClient(config, new OkHttpClient(), new CookieManager(),
            new JmDomainManager(hosts))) {
            routes.select(client, "A.TEST");
            assertEquals("A.TEST", client.getUsedDomain());
            try (var result = business.newCall(pinned).execute()) {
                assertEquals("a.test", result.request().url().host());
            }
            routes.select(client, null);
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

    @Test
    public void singleProbePreservesOtherResultsAndDistinguishesTimeoutFromRejection() {
        var requests = new CopyOnWriteArrayList<String>();
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            requests.add(request.url().host());
            if (request.url().host().equals("a.test")) throw new java.net.SocketTimeoutException();
            return response(request, 403, "");
        }).build();
        var routes = new ReadingApiRoutes(http, config, List.of("a.test", "b.test"));
        routes.refresh();
        requests.clear();
        assertEquals(ReadingApiRoutes.TIMED_OUT, routes.measureDomain("a.test"));
        assertEquals(List.of("a.test"), requests);
        assertEquals(Map.of("a.test", ReadingApiRoutes.TIMED_OUT, "b.test", -1), routes.states());
    }

    @Test
    public void redirectedLoginKeepsRejectedDomainAndPenalizesMalformedResponse() throws Exception {
        var hosts = List.of("a.test", "b.test", "c.test");
        var probe = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            if (request.url().host().equals("a.test")) return response(request, 500, "");
            String timestamp = request.header("tokenparam").split(",")[0];
            String data = encrypt("{\"id\":1064000,\"images\":[\"01.webp\"]}", timestamp);
            return response(request, 200, "{\"code\":200,\"data\":\"" + data + "\"}");
        }).build();
        var routes = new ReadingApiRoutes(probe, config, hosts);
        routes.refresh();
        var attempts = new ArrayList<String>();
        var builder = new OkHttpClient.Builder();
        routes.installRouting(builder, chain -> chain.proceed(chain.request()));
        var business = builder.addInterceptor(chain -> {
            var request = chain.request();
            attempts.add(request.url().host());
            return attempts.size() == 1 ? response(request, 403, "{\"code\":401}")
                : response(request, 200, "{}");
        }).build();
        var login = new Request.Builder().url("https://a.test/login").header("token", "test")
            .post(new FormBody.Builder().add("username", "alice").build()).build();
        assertThrows(ResponseException.class, () -> business.newCall(login).execute());
        assertThrows(IOException.class, () -> business.newCall(login).execute());
        assertThrows(IOException.class, () -> business.newCall(login).execute());
        assertEquals(List.of("b.test", "b.test", "c.test"), attempts);
    }

    @Test
    public void firstRequestAfterRouteRecoveryUsesNewDomainsCookie() throws Exception {
        assertFirstRequestAfterRecovery(BackupLogin.SUCCESS);
    }

    @Test
    public void failedBackupLoginMovesNextRecoveryToAnotherReadableDomain() throws Exception {
        assertFirstRequestAfterRecovery(BackupLogin.SERVER_ERROR);
    }

    @Test
    public void unreadableBackupLoginDataMovesNextRecoveryToAnotherDomain() throws Exception {
        assertFirstRequestAfterRecovery(BackupLogin.INVALID_DATA);
    }

    @Test
    public void accountRejectionDoesNotPenalizeReadableBackupDomain() throws Exception {
        assertFirstRequestAfterRecovery(BackupLogin.ACCOUNT_REJECTION);
    }

    @Test
    public void forbiddenCredentialsDoNotPenalizeReadableBackupDomain() throws Exception {
        assertFirstRequestAfterRecovery(BackupLogin.FORBIDDEN);
    }

    private enum BackupLogin { SUCCESS, SERVER_ERROR, INVALID_DATA, ACCOUNT_REJECTION, FORBIDDEN }

    private void assertFirstRequestAfterRecovery(BackupLogin backup) throws Exception {
        boolean firstBackupFails = backup == BackupLogin.SERVER_ERROR || backup == BackupLogin.INVALID_DATA;
        var rejectOnce = new AtomicBoolean(backup == BackupLogin.ACCOUNT_REJECTION || backup == BackupLogin.FORBIDDEN);
        var aReadable = new AtomicBoolean(true);
        var renewalStarted = new CountDownLatch(1);
        var releaseRenewal = new CountDownLatch(1);
        var probe = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request request = chain.request();
            if (request.url().host().equals("a.test") && !aReadable.get()) return response(request, 500, "");
            String timestamp = request.header("tokenparam").split(",")[0];
            String chapter = "{\"id\":1064000,\"images\":[\"01.webp\"]}";
            return response(request, 200, "{\"code\":200,\"data\":\"" + encrypt(chapter, timestamp) + "\"}");
        }).build();
        var domains = List.of("a.test", "b.test", "c.test");
        var routes = new ReadingApiRoutes(probe, config, domains);
        routes.refresh();
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var address = InetAddress.getByName("127.0.0.1");
        var workers = Executors.newFixedThreadPool(3);
        try (var server = new ServerSocket(0, 1, address)) {
            server.setSoTimeout(5000);
            var business = new OkHttpClient.Builder().cookieJar(new JavaNetCookieJar(cookies))
                .proxy(Proxy.NO_PROXY).dns(host -> List.of(address));
            routes.installRouting(business, chain -> chain.proceed(chain.request()));
            var http = business.addInterceptor(chain -> {
                Request request = chain.request();
                if (request.url().encodedPath().equals("/login")) {
                    String host = request.url().host();
                    if (host.equals("b.test")) {
                        renewalStarted.countDown();
                        try {
                            assertTrue(releaseRenewal.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException error) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(error);
                        }
                        if (backup == BackupLogin.SERVER_ERROR) return response(request, 503, "");
                        if (backup == BackupLogin.INVALID_DATA) return response(request, 200, "{\"code\":200,\"data\":\"!\"}");
                        if (rejectOnce.getAndSet(false)) {
                            return response(request, backup == BackupLogin.FORBIDDEN ? 403 : 200,
                                "{\"code\":401,\"msg\":\"invalid credentials\"}");
                        }
                    }
                    String timestamp = request.header("tokenparam").split(",")[0];
                    String user = "{\"username\":\"alice\",\"s\":\"" + host + "\"}";
                    return response(request, 200, "{\"code\":200,\"data\":\"" + encrypt(user, timestamp) + "\"}");
                }
                // 业务请求经过真实 CookieJar；只在测试传输层将目标接到本地监听端口。
                if ("42".equals(request.url().queryParameter("id"))) {
                    assertTrue(aReadable.get());
                    if (request.url().encodedPath().equals("/chapter_view_template")) {
                        return response(request, 200, "var scramble_id = 1;");
                    }
                    String timestamp = request.header("tokenparam").split(",")[0];
                    String data = encrypt("{\"id\":\"42\",\"name\":\"cached\",\"images\":[\"01.webp\"]}", timestamp);
                    return response(request, 200, "{\"code\":200,\"data\":\"" + data + "\"}");
                }
                return chain.proceed(request.newBuilder().url(request.url().newBuilder()
                    .scheme("http").port(server.getLocalPort()).build()).build());
            }).build();
            try (var client = new JmApiClient(config, http, cookies,
                new JmDomainManager(domains))) {
                routes.manage(client);
                client.login("alice", "secret");
                routes.bindSession();
                assertEquals("a.test", client.getUsedDomain());
                var album = ReadingApiRoutes.getAlbum(client, "42");
                var photo = ReadingApiRoutes.getPhoto(client, "42");
                aReadable.set(false);
                var refresh = CompletableFuture.runAsync(routes::refresh, workers);
                assertTrue(renewalStarted.await(5, TimeUnit.SECONDS));
                if (firstBackupFails) {
                    releaseRenewal.countDown();
                    refresh.get(5, TimeUnit.SECONDS);
                    assertEquals("a.test", client.getUsedDomain());
                }
                assertEquals(album, ReadingApiRoutes.getAlbum(client, "42"));
                assertEquals(photo, ReadingApiRoutes.getPhoto(client, "42"));
                var headers = CompletableFuture.supplyAsync(() -> {
                    try (var socket = server.accept()) {
                        socket.setSoTimeout(5000);
                        var reader = new BufferedReader(new InputStreamReader(
                            socket.getInputStream(), StandardCharsets.US_ASCII));
                        var received = new ArrayList<String>();
                        String line;
                        while ((line = reader.readLine()) != null && !line.isEmpty()) received.add(line);
                        String tokenParam = received.stream().filter(h -> h.regionMatches(true, 0, "tokenparam:", 0, 11))
                            .findFirst().orElseThrow();
                        String timestamp = tokenParam.substring(11).trim().split(",")[0];
                        String data = encrypt("{\"id\":\"43\",\"name\":\"fresh\"}", timestamp);
                        String body = "{\"code\":200,\"data\":\"" + data + "\"}";
                        socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length()
                            + "\r\nConnection: close\r\n\r\n" + body).getBytes(StandardCharsets.US_ASCII));
                        return received;
                    } catch (IOException error) {
                        throw new AssertionError(error);
                    }
                }, workers);
                var entered = new CountDownLatch(1);
                var read = CompletableFuture.runAsync(() -> {
                    entered.countDown();
                    assertEquals("43", ReadingApiRoutes.getAlbum(client, "43").getId());
                }, workers);
                try {
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    if (!firstBackupFails) assertThrows(TimeoutException.class, () -> read.get(100, TimeUnit.MILLISECONDS));
                } finally {
                    releaseRenewal.countDown();
                }
                refresh.get(5, TimeUnit.SECONDS);
                read.get(5, TimeUnit.SECONDS);
                String recoveredHost = firstBackupFails ? "c.test" : "b.test";
                assertEquals(recoveredHost, client.getUsedDomain());
                var received = headers.get(6, TimeUnit.SECONDS);
                assertTrue(received.get(0).startsWith("GET /album?id=43 "));
                assertTrue(received.stream().anyMatch(h -> h.startsWith("Host: " + recoveredHost + ":")));
                assertTrue(received.contains("Cookie: AVS=" + recoveredHost));
            }
        } finally {
            releaseRenewal.countDown();
            workers.shutdownNow();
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
