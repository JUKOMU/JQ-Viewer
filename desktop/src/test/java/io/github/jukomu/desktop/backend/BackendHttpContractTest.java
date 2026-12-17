package io.github.jukomu.desktop.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import io.github.jukomu.desktop.bridge.Plugin;
import io.github.jukomu.desktop.bridge.PluginMethod;
import io.github.jukomu.desktop.data.Database;
import io.github.jukomu.desktop.data.Paths;
import io.github.jukomu.desktop.feature.auth.CredentialStore;
import io.github.jukomu.desktop.feature.auth.LoginCredentials;
import io.github.jukomu.desktop.feature.files.FileReferences;
import io.github.jukomu.desktop.feature.files.FileService;
import io.github.jukomu.desktop.feature.network.NetworkService;
import io.github.jukomu.desktop.logging.ApplicationLogging;
import io.github.jukomu.jmcomic.api.client.JmClient;
import io.github.jukomu.jmcomic.api.client.JmDownloadClient;
import io.github.jukomu.jmcomic.api.download.DownloadProgress;
import io.github.jukomu.jmcomic.api.download.IDownloadManager;
import io.github.jukomu.jmcomic.api.download.enums.TaskState;
import io.github.jukomu.jmcomic.api.download.task.BaseDownloadTask;
import io.github.jukomu.jmcomic.api.enums.FavoriteFolderType;
import io.github.jukomu.jmcomic.api.model.FavoriteQuery;
import io.github.jukomu.jmcomic.api.model.ForumQuery;
import io.github.jukomu.jmcomic.api.model.JmAlbum;
import io.github.jukomu.jmcomic.api.model.JmAlbumMeta;
import io.github.jukomu.jmcomic.api.model.JmCategoryMeta;
import io.github.jukomu.jmcomic.api.model.JmComment;
import io.github.jukomu.jmcomic.api.model.JmCommentList;
import io.github.jukomu.jmcomic.api.model.JmDailyCheckInRecordItem;
import io.github.jukomu.jmcomic.api.model.JmDailyCheckInResult;
import io.github.jukomu.jmcomic.api.model.JmDailyCheckInStatus;
import io.github.jukomu.jmcomic.api.model.JmFavoriteFolderResult;
import io.github.jukomu.jmcomic.api.model.JmFavoritePage;
import io.github.jukomu.jmcomic.api.model.JmImage;
import io.github.jukomu.jmcomic.api.model.JmPhoto;
import io.github.jukomu.jmcomic.api.model.JmPhotoMeta;
import io.github.jukomu.jmcomic.api.model.JmSearchPage;
import io.github.jukomu.jmcomic.api.model.JmUserInfo;
import io.github.jukomu.jmcomic.api.model.JmUserProfile;
import io.github.jukomu.jmcomic.api.model.SearchQuery;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendHttpContractTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String WEBP_FIXTURE_BASE64 =
            "UklGRioAAABXRUJQVlA4TB0AAAAvV8JKAAcQ0f/+BwQkSf//hxH9z/jPf/7zn/+fBwA=";
    private static final String[] HISTORY_GROUPS = {
            "today", "yesterday", "thisWeek", "thisMonth",
            "lastThreeMonths", "lastSixMonths", "thisYear", "earlier"
    };

    @Test
    void readsRemoteCoverBytesWithoutCorsAndRejectsNonImageResponses() throws Exception {
        byte[] image = webpBytes();
        HttpServer source = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService sourceExecutor = Executors.newFixedThreadPool(2);
        source.setExecutor(sourceExecutor);
        source.createContext("/cover", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "image/webp");
            exchange.sendResponseHeaders(200, image.length);
            try (var output = exchange.getResponseBody()) {
                output.write(image);
            }
        });
        source.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "/cover");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        source.createContext("/json", exchange -> {
            byte[] error = "{\"errorMsg\":\"Not legal:media\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, error.length);
            try (var output = exchange.getResponseBody()) {
                output.write(error);
            }
        });
        CountDownLatch releaseBody = new CountDownLatch(1);
        CountDownLatch cancelStarted = new CountDownLatch(1);
        source.createContext("/cancel", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "image/webp");
            exchange.sendResponseHeaders(200, 2);
            try (var output = exchange.getResponseBody()) {
                output.write(1);
                output.flush();
                cancelStarted.countDown();
                releaseBody.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        source.createContext("/slow", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "image/webp");
            exchange.sendResponseHeaders(200, 2);
            try (var output = exchange.getResponseBody()) {
                output.write(1);
                output.flush();
                releaseBody.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        source.start();
        try (Backend backend = backend(new FakeClient(image)); HttpClient http = HttpClient.newHttpClient()) {
            backend.start();
            String base = "http://127.0.0.1:" + backend.port();
            String route = base + "/remote-image?requestId=cover&timeoutMs=3000&url=";
            String remote = "http://127.0.0.1:" + source.getAddress().getPort();
            for (String path : List.of("/cover?size=3x4", "/redirect")) {
                HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(
                    URI.create(route + URLEncoder.encode(remote + path, StandardCharsets.UTF_8)))
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, response.statusCode());
                assertArrayEquals(image, response.body());
                assertEquals("image/webp", response.headers().firstValue("Content-Type").orElseThrow());
                assertEquals("sandbox", response.headers().firstValue("Content-Security-Policy").orElseThrow());
                assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElseThrow());
                assertTrue(response.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
            }
            CompletableFuture<HttpResponse<String>> cancelled = http.sendAsync(HttpRequest.newBuilder(
                URI.create(route + URLEncoder.encode(remote + "/cancel", StandardCharsets.UTF_8)))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(cancelStarted.await(2, TimeUnit.SECONDS));
            HttpResponse<String> cancellation = http.send(HttpRequest.newBuilder(
                URI.create(base + "/remote-image/cancel?requestId=cover"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(204, cancellation.statusCode());
            assertEquals(409, cancelled.get(2, TimeUnit.SECONDS).statusCode());
            for (String path : List.of("/json", "/missing", "/slow")) {
                HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                    URI.create(route + URLEncoder.encode(remote + path, StandardCharsets.UTF_8)))
                    .timeout(Duration.ofSeconds(8)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(503, response.statusCode());
                assertEquals("network", json(response).path("code").asText());
            }
            for (String url : List.of("file:///private.jpg", "http://user:password@localhost/cover", "https://")) {
                HttpResponse<String> invalid = http.send(HttpRequest.newBuilder(
                    URI.create(route + URLEncoder.encode(url, StandardCharsets.UTF_8)))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(400, invalid.statusCode());
            }
        } finally {
            releaseBody.countDown();
            source.stop(0);
            sourceExecutor.shutdownNow();
        }
    }

    @Test
    void cachesRemoteCoversAccordingToOriginHeadersAcrossRequestIds() throws Exception {
        byte[] image = webpBytes();
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer source = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        source.createContext("/image", exchange -> {
            hits.incrementAndGet();
            String policy = exchange.getRequestURI().getQuery();
            exchange.getResponseHeaders().set("Content-Type", "image/webp");
            exchange.getResponseHeaders().set("Cache-Control", policy);
            exchange.getResponseHeaders().set("ETag", "\"cover\"");
            if ("\"cover\"".equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                exchange.sendResponseHeaders(304, -1);
                exchange.close();
            } else {
                exchange.sendResponseHeaders(200, image.length);
                try (var output = exchange.getResponseBody()) { output.write(image); }
            }
        });
        source.start();
        try (Backend backend = backend(new FakeClient(image)); HttpClient http = HttpClient.newHttpClient()) {
            backend.start();
            for (String policy : List.of("max-age=3600", "no-store", "no-cache")) {
                hits.set(0);
                String url = "http://127.0.0.1:" + source.getAddress().getPort() + "/image?" + policy;
                for (int i = 0; i < 2; i++) {
                    URI uri = URI.create("http://127.0.0.1:" + backend.port()
                        + "/remote-image?requestId=image-" + i + "&timeoutMs=10000&url="
                        + URLEncoder.encode(url, StandardCharsets.UTF_8));
                    var response = http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofByteArray());
                    assertEquals(200, response.statusCode());
                    assertArrayEquals(image, response.body());
                }
                assertEquals(policy.equals("max-age=3600") ? 1 : 2, hits.get());
            }
        } finally {
            source.stop(0);
        }
    }

    @Test
    void rejectsInvalidRemoteCoverHeadersWithoutWaitingForTheBody() throws Exception {
        HttpServer source = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService sourceExecutor = Executors.newFixedThreadPool(2);
        source.setExecutor(sourceExecutor);
        CountDownLatch releaseBody = new CountDownLatch(1);
        source.createContext("/cover", exchange -> {
            boolean missing = "missing".equals(exchange.getRequestURI().getQuery());
            exchange.getResponseHeaders().set("Content-Type", missing ? "image/jpeg" : "application/json");
            exchange.sendResponseHeaders(missing ? 404 : 200, 100);
            try (var output = exchange.getResponseBody()) {
                output.write(1);
                output.flush();
                releaseBody.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        source.start();
        try (Backend backend = backend(new FakeClient(webpBytes())); HttpClient http = HttpClient.newHttpClient()) {
            backend.start();
            String route = "http://127.0.0.1:" + backend.port()
                + "/remote-image?requestId=invalid-body&timeoutMs=3000&url=";
            for (String query : List.of("json", "missing")) {
                String remote = "http://127.0.0.1:" + source.getAddress().getPort() + "/cover?" + query;
                HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                    URI.create(route + URLEncoder.encode(remote, StandardCharsets.UTF_8)))
                    .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(503, response.statusCode());
                assertEquals("network", json(response).path("code").asText());
            }
        } finally {
            releaseBody.countDown();
            source.stop(0);
            sourceExecutor.shutdownNow();
        }
    }

    @Test
    void appliedImageRouteReachesBothOpenEventStreams() throws Exception {
        try (Backend backend = backend(new FakeClient(webpBytes())); HttpClient http = HttpClient.newHttpClient()) {
            backend.start();
            URI base = URI.create("http://127.0.0.1:" + backend.port());
            var methods = new LinkedHashSet<String>();
            var routes = body(post(http, base, methods, "getImageRouteCandidates", "{}")).path("hosts");
            String host = routes.get(1).asText();
            var request = HttpRequest.newBuilder(base.resolve("/events")).header("Accept", "text/event-stream").build();
            try (var first = http.send(request, HttpResponse.BodyHandlers.ofInputStream()).body();
                 var second = http.send(request, HttpResponse.BodyHandlers.ofInputStream()).body()) {
                var readers = List.of(awaitStreamReady(first), awaitStreamReady(second));
                assertOk(post(http, base, methods, "setImageRoutePreference",
                    MAPPER.writeValueAsString(Map.of("mode", "manual", "host", host))));
                for (var reader : readers) {
                    NamedEvent event = CompletableFuture.supplyAsync(() -> readEvent(reader)).get(5, TimeUnit.SECONDS);
                    assertEquals("networkProbe", event.name());
                    assertEquals("image_route_applied", event.data().path("phase").asText());
                    assertEquals("manual", event.data().path("imageRouteMode").asText());
                    assertEquals(host, event.data().path("selectedHost").asText());
                }
                var saved = body(post(http, base, methods, "getImageRoutePreference", "{}"));
                assertEquals(host, saved.path("albumCoverHost").asText());
            }
        }
    }

    @Test
    void servesEveryRegisteredMethodAndResourceContract() throws Exception {
        FakeClient fake = new FakeClient(webpBytes());
        MemoryCredentialStore credentials = new MemoryCredentialStore();
        Set<String> requestedMethods = new LinkedHashSet<>();
        HttpClient http = HttpClient.newHttpClient();

        try (Backend backend = backend(fake, credentials)) {
            backend.start();
            URI base = URI.create("http://127.0.0.1:" + backend.port());

            assertOk(post(http, base, requestedMethods, "getInitStatus", "{}"));
            assertEquals("ready", body(post(
                    http, base, requestedMethods, "getClientState", "{}")).path("state").asText());
            ObjectNode updateState = body(post(
                    http, base, requestedMethods, "getUpdateState", "{}"));
            ObjectNode cancelledUpdate = body(post(
                    http, base, requestedMethods, "cancelUpdate", "{}"));
            assertEquals("idle", updateState.path("phase").asText());
            assertFalse(cancelledUpdate.path("cancelled").asBoolean());
            assertEquals(503, post(http, base, requestedMethods, "checkUpdate", "{}").statusCode());
            assertEquals(503, post(http, base, requestedMethods, "startUpdate", "{}").statusCode());
            assertEquals(503, post(http, base, requestedMethods, "installUpdate", "{}").statusCode());
            assertTrue(body(post(
                    http, base, requestedMethods, "consumeLaunchRoute", "{}")).isEmpty());
            ObjectNode domainStates = body(post(
                    http, base, requestedMethods, "getDomainStates", "{}"));
            assertEquals(503, post(http, base, requestedMethods, "getUsedDomain", "{}").statusCode());
            assertEquals(503, post(http, base, requestedMethods, "applyApiRoute",
                    "{\"mode\":\"manual\",\"domain\":\"api.example\"}").statusCode());
            ObjectNode latency = body(post(
                    http, base, requestedMethods, "measureLatency", "{}"));
            assertEquals(400, post(http, base, requestedMethods, "measureDomainLatency",
                    "{\"domain\":\"unknown.invalid\"}").statusCode());
            ObjectNode imageHosts = body(post(
                    http, base, requestedMethods, "getImageRouteCandidates", "{}"));
            assertTrue(imageHosts.path("hosts").size() > 0);
            ObjectNode preference = body(post(http, base, requestedMethods, "getImageRoutePreference", "{}"));
            assertEquals(imageHosts.path("hosts").get(0).asText(), preference.path("albumCoverHost").asText());
            ObjectNode imageRouteStatus = body(post(
                    http, base, requestedMethods, "getImageRouteStatus", "{}"));
            assertTrue(imageRouteStatus.has("running"));
            // 让本地代理拒绝 CDN 隧道，在没有 JmApiClient 时也应返回逐条测速结果。
            HttpServer proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            proxy.createContext("/", exchange -> {
                exchange.sendResponseHeaders(403, -1);
                exchange.close();
            });
            proxy.start();
            Map<String, String> proxySettings = new HashMap<>();
            try {
                proxySettings.put("https.proxyHost", System.setProperty("https.proxyHost", "127.0.0.1"));
                proxySettings.put("https.proxyPort", System.setProperty("https.proxyPort",
                        Integer.toString(proxy.getAddress().getPort())));
                proxySettings.put("http.nonProxyHosts", System.setProperty("http.nonProxyHosts", "127.*|localhost"));
                String host = imageHosts.path("hosts").get(0).asText();
                ObjectNode single = body(post(http, base, requestedMethods, "measureImageHost",
                        MAPPER.createObjectNode().put("host", host).toString()));
                assertEquals(host, single.required("host").asText());
                assertFalse(single.required("available").asBoolean());
                ObjectNode batch = body(post(http, base, requestedMethods, "measureImageHosts", "{}"));
                assertEquals(imageHosts.path("hosts").size(), batch.required("hosts").size());
                for (var measured : batch.required("hosts")) {
                    assertFalse(measured.required("available").asBoolean());
                    assertFalse(measured.required("error").asText().isBlank());
                }
                assertTrue(fake.invocations.stream().noneMatch(call -> call.method().equals("getPhoto")));
            } finally {
                proxySettings.forEach((key, previous) -> {
                    if (previous == null) System.clearProperty(key);
                    else System.setProperty(key, previous);
                });
                proxy.stop(0);
            }
            assertEquals(400, post(http, base, requestedMethods, "measureImageHost",
                    "{\"host\":\"unknown.invalid\"}").statusCode());
            assertEquals(400, post(http, base, requestedMethods, "setImageRoutePreference",
                    "{\"mode\":\"manual\",\"host\":\"missing.invalid\"}").statusCode());
            assertOk(post(http, base, requestedMethods, "reprobeDomains", "{}"));
            ObjectNode search = body(post(http, base, requestedMethods, "search",
                    "{\"keyword\":\"needle\",\"category\":\"0\",\"orderBy\":\"mr\","
                            + "\"time\":\"a\",\"searchMainTag\":0,\"page\":2}"));
            ObjectNode categories = body(post(http, base, requestedMethods, "categories", "{}"));
            ObjectNode album = body(post(http, base, requestedMethods, "getAlbum",
                    "{\"id\":\"album-1\"}"));
            ObjectNode photo = body(post(http, base, requestedMethods, "getPhoto",
                    "{\"id\":\"photo-1\"}"));
            ObjectNode comments = body(post(http, base, requestedMethods, "getComments",
                    "{\"albumId\":\"album-1\",\"page\":2}"));
            ObjectNode favorites = body(post(http, base, requestedMethods, "getFavorites",
                    "{\"folderId\":\"7\",\"page\":2}"));
            assertOk(post(http, base, requestedMethods, "toggleAlbumLike",
                    "{\"id\":\"album-1\"}"));
            assertOk(post(http, base, requestedMethods, "toggleAlbumFavorite",
                    "{\"id\":\"album-1\",\"folderId\":\"7\"}"));
            ObjectNode managedFolder = body(post(http, base, requestedMethods,
                    "manageFavoriteFolder",
                    "{\"type\":\"move\",\"folderId\":\"7\","
                            + "\"albumId\":\"album-1\"}"));

            HttpResponse<InputStream> eventResponse = http.sendAsync(
                    HttpRequest.newBuilder(base.resolve("/events"))
                            .header("Accept", "text/event-stream")
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofInputStream()).get(5, TimeUnit.SECONDS);
            assertEquals(200, eventResponse.statusCode());
            var eventReader = awaitStreamReady(eventResponse.body());
            CompletableFuture<NamedEvent> event = CompletableFuture.supplyAsync(
                    () -> readEvent(eventReader));

            String imageRequest = "{\"photoId\":\"photo-1\",\"type\":\"image\","
                    + "\"images\":[{\"scrambleId\":\"1\",\"filename\":\"001.webp\","
                    + "\"url\":\"https://example.invalid/001.webp\",\"queryParams\":\"\","
                    + "\"sortOrder\":1}],\"replacePending\":false,"
                    + "\"sessionId\":\"reader-session\",\"priority\":300}";
            ObjectNode preload = body(post(http, base, requestedMethods, "preloadImages", imageRequest));
            NamedEvent imageReady = event.get(5, TimeUnit.SECONDS);
            assertEquals("imageReady", imageReady.name());
            assertEquals("photo-1", imageReady.data().path("photoId").asText());
            assertEquals(1, imageReady.data().path("sortOrder").asInt());
            assertEquals(1, preload.path("pending").get(0).asInt());
            assertOk(post(http, base, requestedMethods, "cancelPreload",
                    "{\"sessionId\":\"reader-session\"}"));

            assertOk(post(http, base, requestedMethods, "retryImage",
                    "{\"photoId\":\"photo-1\",\"image\":{\"scrambleId\":\"1\","
                            + "\"filename\":\"001.webp\",\"url\":\"https://example.invalid/001.webp\","
                            + "\"queryParams\":\"\",\"sortOrder\":1}}"));
            ObjectNode login = body(post(http, base, requestedMethods, "login",
                    "{\"username\":\"alice\",\"password\":\"secret\"}"));
            ObjectNode autoLogin = body(post(http, base, requestedMethods, "autoLogin", "{}"));
            ObjectNode loginState = body(post(http, base, requestedMethods, "checkLoginState", "{}"));
            ObjectNode profile = body(post(http, base, requestedMethods, "getUserProfile",
                    "{\"uid\":\"user-1\"}"));
            ObjectNode checkIn = body(post(http, base, requestedMethods, "getDailyCheckInStatus",
                    "{\"uid\":\"user-1\"}"));
            assertEquals(409, post(http, base, requestedMethods, "doDailyCheckIn",
                    "{\"uid\":\"user-2\",\"dailyId\":75}").statusCode());
            assertEquals(400, post(http, base, requestedMethods, "doDailyCheckIn",
                    "{\"uid\":\"user-1\"}").statusCode());
            ObjectNode receipt = body(post(http, base, requestedMethods, "doDailyCheckIn",
                    "{\"uid\":\"user-1\",\"dailyId\":75}"));
            assertOk(post(http, base, requestedMethods, "logout", "{}"));
            assertEquals(403, post(http, base, requestedMethods, "doDailyCheckIn",
                    "{\"uid\":\"user-1\",\"dailyId\":75}").statusCode());
            ObjectNode loggedOutState = body(post(
                    http, base, requestedMethods, "checkLoginState", "{}"));

            assertOk(post(http, base, requestedMethods, "setPreloadConcurrency", "{\"n\":4}"));
            assertOk(post(http, base, requestedMethods, "setDownloadConcurrency", "{\"n\":5}"));
            assertOk(post(http, base, requestedMethods, "setReaderPreloadPages", "{\"n\":10}"));
            assertOk(post(http, base, requestedMethods, "setReaderDisplayMode",
                    "{\"mode\":\"horizontal\"}"));
            assertOk(post(http, base, requestedMethods, "setReaderWidthPercent",
                    "{\"value\":75}"));
            assertOk(post(http, base, requestedMethods, "setReaderAutoShowToolbarAtEnd",
                    "{\"enabled\":false}"));
            assertEquals(400, post(http, base, requestedMethods, "setReaderAutoPlayInterval",
                    "{\"seconds\":0}").statusCode());
            assertOk(post(http, base, requestedMethods, "setReaderAutoPlayInterval",
                    "{\"seconds\":-1.8}"));
            assertOk(post(http, base, requestedMethods, "setOcrEnabled",
                    "{\"enabled\":true}"));
            ObjectNode settings = body(post(http, base, requestedMethods, "getAllSettings", "{}"));
            assertTrue(settings.path("ocrEnabled").asBoolean());
            assertEquals(75, settings.path("readerWidthPercent").asInt());
            assertEquals(-1.8, settings.path("readerAutoPlayInterval").asDouble(), 0.0001);
            assertEquals("auto", settings.path("apiRouteMode").asText());
            assertOk(post(http, base, requestedMethods, "setApiRoutePreference",
                    "{\"mode\":\"manual\",\"domain\":\"api.example\"}"));
            ObjectNode routeSettings = body(post(
                    http, base, requestedMethods, "getAllSettings", "{}"));
            assertEquals("manual", routeSettings.path("apiRouteMode").asText());
            assertEquals("api.example", routeSettings.path("apiRouteDomain").asText());
            assertOk(post(http, base, requestedMethods, "setDownloadPublic", "{\"open\":false}"));
            ObjectNode downloadLocation = body(post(
                    http, base, requestedMethods, "getDownloadPublic", "{}"));

            ObjectNode pickedFolder = body(post(http, base, requestedMethods, "pickFolder",
                    "{\"purpose\":\"export\"}"));
            String folderRef = pickedFolder.path("ref").asText();
            ObjectNode defaultFolder = body(post(http, base, requestedMethods, "getDefaultFolder",
                    "{\"purpose\":\"download\"}"));
            ObjectNode scannedFiles = body(post(http, base, requestedMethods, "scanImportableFiles",
                    MAPPER.writeValueAsString(Map.of("folder", folderRef))));
            String fileRef = scannedFiles.path("files").get(0).path("ref").asText();
            ObjectNode existingFiles = body(post(http, base, requestedMethods, "checkFilesExist",
                    MAPPER.writeValueAsString(Map.of("files", List.of(fileRef)))));
            assertOk(post(http, base, requestedMethods, "openFile",
                    MAPPER.writeValueAsString(Map.of("file", fileRef))));
            assertOk(post(http, base, requestedMethods, "openContainingFolder",
                    MAPPER.writeValueAsString(Map.of("file", fileRef))));

            String importBody = MAPPER.writeValueAsString(Map.of("items", List.of(Map.ofEntries(
                    Map.entry("fileRef", fileRef),
                    Map.entry("displayPath",
                            scannedFiles.path("files").get(0).path("displayPath").asText()),
                    Map.entry("fileName", "sample.pdf"),
                    Map.entry("albumId", "album-1"),
                    Map.entry("albumTitle", "Album"),
                    Map.entry("coverUrl", ""),
                    Map.entry("authors", "Alice"),
                    Map.entry("chapterId", "photo-1"),
                    Map.entry("chapterTitle", "Photo"),
                    Map.entry("chapterSortOrder", 1),
                    Map.entry("isSingleEpisode", false),
                    Map.entry("folderId", "folder-1")
            ))));
            ObjectNode imported = body(post(http, base, requestedMethods, "importLocalFiles", importBody));
            long importedId = imported.path("results").get(0).path("id").asLong();
            ObjectNode importedFiles = body(post(
                    http, base, requestedMethods, "getImportedLocalFiles", "{}"));
            ObjectNode pdfFiles = body(post(http, base, requestedMethods, "getLocalFiles",
                    "{\"formats\":[\"pdf\"],\"sourceType\":\"imported\",\"limit\":50}"));
            ObjectNode refreshedPdfs = body(post(http, base, requestedMethods,
                    "refreshLocalFileAvailability", "{\"ids\":[" + importedId + "]}"));
            ObjectNode inspectedPdf = body(post(http, base, requestedMethods,
                    "inspectLocalFileForDeletion", "{\"id\":" + importedId + "}"));
            ObjectNode verifiedPdf = body(post(http, base, requestedMethods,
                    "verifyLocalFile", "{\"id\":" + importedId + "}"));
            ObjectNode pdfManagement = body(post(http, base, requestedMethods,
                    "getLocalFileManagementState", "{}"));
            ObjectNode pdfReset = body(post(http, base, requestedMethods,
                    "acknowledgeLocalFileDatabaseReset", "{}"));
            assertOk(post(http, base, requestedMethods, "updateLocalEpisodeType",
                    "{\"albumId\":\"album-1\",\"isSingleEpisode\":true}"));
            assertOk(post(http, base, requestedMethods, "openLocalFile",
                    MAPPER.writeValueAsString(Map.of("fileRef", fileRef))));
            assertOk(post(http, base, requestedMethods, "openLocalFileFolder",
                    MAPPER.writeValueAsString(Map.of("fileRef", fileRef))));
            ObjectNode pdfInfo = body(post(http, base, requestedMethods, "getPdfInfo",
                    MAPPER.writeValueAsString(Map.of("fileRef", fileRef))));
            ObjectNode renderedPdfPage = body(post(http, base, requestedMethods, "renderPdfPage",
                    MAPPER.writeValueAsString(Map.of(
                            "fileRef", fileRef, "page", 1, "targetWidth", 720))));
            HttpResponse<byte[]> pdfPage = getBytes(
                    http, base.resolve(renderedPdfPage.path("resourceUrl").asText()));
            String encodedPdf = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    fileRef.getBytes(StandardCharsets.UTF_8));
            HttpResponse<byte[]> originalPdf = getBytes(http, base.resolve("/pdf/" + encodedPdf));
            String missingRef = FileReferences.fileRef(
                    FileReferences.parseFile(fileRef).resolveSibling("missing.pdf"));
            String encodedMissing = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    missingRef.getBytes(StandardCharsets.UTF_8));
            HttpResponse<byte[]> missingPdf = getBytes(
                    http, base.resolve("/pdf/" + encodedMissing));
            Path invalidPdfPath = FileReferences.parseFile(fileRef).resolveSibling("invalid.pdf");
            Files.writeString(invalidPdfPath, "not a pdf");
            String invalidPdfRef = FileReferences.fileRef(invalidPdfPath);
            String encodedInvalid = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    invalidPdfRef.getBytes(StandardCharsets.UTF_8));
            HttpResponse<byte[]> invalidPdfContent = getBytes(
                    http, base.resolve("/pdf/" + encodedInvalid));

            Path cbzPath = FileReferences.parseFile(fileRef).resolveSibling("sample.cbz");
            byte[] cbzPageBytes = "cbz-page".getBytes(StandardCharsets.UTF_8);
            writeCbz(cbzPath, cbzPageBytes);
            String cbzRef = FileReferences.fileRef(cbzPath);
            ObjectNode cbzInfo = body(post(http, base, requestedMethods, "getCbzInfo",
                    MAPPER.writeValueAsString(Map.of("fileRef", cbzRef))));
            String encodedCbz = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    cbzRef.getBytes(StandardCharsets.UTF_8));
            HttpResponse<byte[]> cbzPage = getBytes(
                    http, base.resolve("/cbz-page/" + encodedCbz + "/1"));

            assertOk(post(http, base, requestedMethods, "removeLocalFileFromLibrary",
                    "{\"id\":" + importedId + "}"));
            long secondPdfId = body(post(http, base, requestedMethods, "importLocalFiles", importBody))
                    .path("results").get(0).path("id").asLong();
            assertOk(post(http, base, requestedMethods, "deleteImportedLocalFile",
                    "{\"id\":" + secondPdfId + "}"));
            long thirdPdfId = body(post(http, base, requestedMethods, "importLocalFiles", importBody))
                    .path("results").get(0).path("id").asLong();
            ObjectNode deletedPdf = body(post(http, base, requestedMethods, "deleteLocalFile",
                    "{\"id\":" + thirdPdfId + "}"));

            assertOk(post(http, base, requestedMethods, "setExportFolder",
                    MAPPER.writeValueAsString(Map.of("folder", Map.of(
                            "folderRef", folderRef,
                            "displayPath", pickedFolder.path("displayPath").asText())))));
            assertOk(post(http, base, requestedMethods, "setExportDirectoryTemplate",
                    "{\"value\":\"{author}/{id}\"}"));
            assertOk(post(http, base, requestedMethods, "setExportFileNameTemplate",
                    "{\"value\":\"{title}\"}"));
            assertOk(post(http, base, requestedMethods, "setExportLastFormat",
                    "{\"value\":\"cbz\"}"));
            ObjectNode pdfPreferences = body(post(http, base, requestedMethods,
                    "getExportPreferences", "{}"));
            assertEquals("cbz", pdfPreferences.path("lastFormat").asText());

            ObjectNode submission = body(post(http, base, requestedMethods, "downloadChapter",
                    "{\"albumId\":\"album-1\",\"chapterId\":\"download-photo\","
                            + "\"albumTitle\":\"Album\",\"chapterTitle\":\"Downloaded\","
                            + "\"coverUrl\":\"https://cover.invalid/album-1.jpg\"}"));
            assertEquals("album-1_download-photo", submission.path("taskId").asText());
            ObjectNode downloads = waitForDownload(
                    http, base, requestedMethods, "album-1_download-photo", "completed");
            ObjectNode completedAlbumIds = body(post(http, base, requestedMethods,
                    "getCompletedDownloadAlbumIds", "{\"albumIds\":[\"album-1\"]}"));
            assertEquals("album-1", completedAlbumIds.path("albumIds").get(0).asText());
            ObjectNode taskStatuses = body(post(http, base, requestedMethods,
                    "getDownloadTaskStatuses", "{\"albumId\":\"album-1\"}"));
            assertEquals("completed", taskStatuses.path("statuses").get(0).path("status").asText());
            ObjectNode completedChapters = body(post(http, base, requestedMethods,
                    "getCompletedDownloadChapters", "{\"albumId\":\"album-1\"}"));
            assertEquals("download-photo", completedChapters.path("tasks").get(0)
                    .path("chapterId").asText());
            ObjectNode activeProgress = body(post(http, base, requestedMethods,
                    "getActiveDownloadProgress", "{}"));
            assertTrue(activeProgress.path("tasks").isArray());
            ObjectNode resourceKeys = body(post(http, base, requestedMethods,
                    "getDownloadedResourceKeys",
                    "{\"items\":[{\"albumId\":\"album-1\",\"chapterId\":\"download-photo\"}]}"));
            assertEquals("album-1|download-photo", resourceKeys.path("keys").get(0).asText());
            ObjectNode clearedFailed = body(post(http, base, requestedMethods,
                    "clearDownloadTasks", "{\"status\":\"failed\"}"));
            assertTrue(clearedFailed.path("success").asBoolean());
            ObjectNode downloadedPhoto = body(post(http, base, requestedMethods,
                    "getDownloadedPhoto",
                    "{\"albumId\":\"album-1\",\"chapterId\":\"download-photo\"}"));
            HttpResponse<byte[]> downloadedImage = getBytes(
                    http, base.resolve("/image/download-photo/1"));
            String exportBody = MAPPER.writeValueAsString(Map.of("tasks", List.of(Map.ofEntries(
                    Map.entry("mode", "chapter"),
                    Map.entry("albumId", "album-1"),
                    Map.entry("albumTitle", "Album"),
                    Map.entry("coverUrl", ""),
                    Map.entry("authors", "Alice"),
                    Map.entry("isSingleEpisode", false),
                    Map.entry("chapterId", "download-photo"),
                    Map.entry("chapterTitle", "Downloaded"),
                    Map.entry("target", Map.of("folder", folderRef,
                            "relativePath", "exported.pdf")),
                    Map.entry("displayPath", pickedFolder.path("displayPath").asText()
                            + "/exported.pdf"),
                    Map.entry("useOriginal", true),
                    Map.entry("compressionRatio", 1D),
                    Map.entry("splitPages", 0)
            ))));
            ObjectNode exported = body(post(http, base, requestedMethods,
                    "exportBatch", exportBody));
            String exportId = exported.path("tasks").get(0).path("exportId").asText();
            ObjectNode exportTask = waitForPdfExport(
                    http, base, requestedMethods, exportId, "completed");
            ObjectNode exportTasks = body(post(http, base, requestedMethods,
                    "getExportTasks", "{\"limit\":50}"));
            ObjectNode cancelledCompletedExport = body(post(http, base, requestedMethods,
                    "cancelExport", "{\"exportId\":\"" + exportId + "\"}"));
            ObjectNode retryConflict = body(post(http, base, requestedMethods,
                    "retryExport", MAPPER.writeValueAsString(Map.of("exportId", exportId))));
            assertEquals(exportId, retryConflict.path("exportId").asText());
            assertEquals("PDF_OUTPUT_EXISTS", retryConflict.path("errorCode").asText());
            assertEquals(1, retryConflict.path("conflicts").size());
            String target = retryConflict.path("conflicts").get(0).required("target").asText();
            ObjectNode retriedExport = body(post(http, base, requestedMethods,
                    "retryExport", MAPPER.writeValueAsString(Map.of(
                            "exportId", exportId, "overwriteTargets", List.of(target)))));
            ObjectNode completedRetry = waitForPdfExport(
                    http, base, requestedMethods, exportId, "completed");
            assertOk(post(http, base, requestedMethods, "deleteExportTask",
                    "{\"exportId\":\"" + exportId + "\"}"));
            assertEquals(409, post(http, base, requestedMethods, "removeRetainedDownload",
                    "{\"albumId\":\"album-1\",\"chapterId\":\"download-photo\"}").statusCode());
            assertOk(post(http, base, requestedMethods, "deleteDownloaded",
                    "{\"albumId\":\"album-1\",\"chapterId\":\"download-photo\"}"));
            assertOk(post(http, base, requestedMethods, "cancelDownload",
                    "{\"taskId\":\"missing\"}"));
            assertEquals(404, post(http, base, requestedMethods, "pauseDownload",
                    "{\"taskId\":\"missing\"}").statusCode());
            assertEquals(404, post(http, base, requestedMethods, "resumeDownload",
                    "{\"taskId\":\"missing\"}").statusCode());

            assertOk(post(http, base, requestedMethods, "recordBrowse",
                    "{\"albumId\":\"album-1\",\"albumTitle\":\"Album\","
                            + "\"coverUrl\":\"https://cover.invalid/album-1.jpg\","
                            + "\"authors\":\"Alice\",\"chapterId\":\"photo-1\","
                            + "\"chapterTitle\":\"Photo\"}"));
            ObjectNode history = body(post(http, base, requestedMethods, "getBrowseHistory",
                    "{\"limit\":10,\"offset\":0}"));
            ObjectNode overviewRequest = MAPPER.createObjectNode();
            ArrayNode ranges = overviewRequest.putArray("ranges");
            for (String group : HISTORY_GROUPS) {
                ObjectNode range = ranges.addObject().put("key", group);
                if ("thisWeek".equals(group)) {
                    range.put("startInclusive", 2L).put("endExclusive", 1L);
                }
            }
            ObjectNode overview = body(post(http, base, requestedMethods, "getBrowseHistoryOverview",
                    MAPPER.writeValueAsString(overviewRequest)));
            long historyId = history.path("items").get(0).path("id").asLong();
            assertOk(post(http, base, requestedMethods, "deleteBrowseItem",
                    "{\"id\":" + historyId + "}"));
            assertOk(post(http, base, requestedMethods, "clearBrowseHistory", "{}"));

            assertOk(post(http, base, requestedMethods, "addParseHistory",
                    "{\"text\":\"  First  \",\"mode\":\"batch-mode\"}"));
            assertOk(post(http, base, requestedMethods, "addParseHistory",
                    "{\"text\":\"second\"}"));
            ObjectNode parseHistory = body(post(http, base, requestedMethods, "getParseHistory",
                    "{\"limit\":10,\"offset\":0}"));
            long parseHistoryId = parseHistory.path("items").get(0).path("id").asLong();
            assertOk(post(http, base, requestedMethods, "deleteParseItem",
                    "{\"id\":" + parseHistoryId + "}"));
            assertOk(post(http, base, requestedMethods, "clearParseHistory", "{}"));

            ObjectNode offlineSource = body(post(http, base, requestedMethods,
                    "createOfflineFolder", "{\"name\":\"Offline Source\"}"));
            ObjectNode offlineTarget = body(post(http, base, requestedMethods,
                    "createOfflineFolder", "{\"name\":\"Offline Target\"}"));
            String offlineSourceId = offlineSource.path("folderId").asText();
            String offlineTargetId = offlineTarget.path("folderId").asText();
            String offlineItem = "{\"id\":\"offline-album-1\",\"title\":\"Offline One\","
                    + "\"coverUrl\":\"offline-cover.jpg\",\"authors\":[\"Alice\"],"
                    + "\"tags\":[\"offline\"]}";
            assertOk(post(http, base, requestedMethods, "addOfflineFavorite",
                    "{\"folderId\":\"" + offlineSourceId + "\",\"item\":"
                            + offlineItem + "}"));
            ObjectNode offlineBatch = body(post(http, base, requestedMethods,
                    "addOfflineFavoritesBatch",
                    "{\"folderId\":\"" + offlineSourceId + "\",\"items\":["
                            + "{\"id\":\"offline-album-2\",\"title\":\"Offline Two\","
                            + "\"coverUrl\":\"\",\"authors\":[],\"tags\":[]}] }"));
            ObjectNode offlineFolders = body(post(http, base, requestedMethods,
                    "getOfflineFolders", "{}"));
            ObjectNode offlinePage = body(post(http, base, requestedMethods,
                    "getOfflineFavorites",
                    "{\"folderId\":\"" + offlineSourceId
                            + "\",\"page\":1,\"pageSize\":1}"));
            ObjectNode offlineItems = body(post(http, base, requestedMethods,
                    "getAllOfflineFavorites",
                    "{\"folderId\":\"" + offlineSourceId + "\"}"));
            ObjectNode offlineCount = body(post(http, base, requestedMethods,
                    "getOfflineFavoritesTotalCount", "{}"));
            ObjectNode offlineMerged = body(post(http, base, requestedMethods,
                    "getAllOfflineFavoritesMerged", "{}"));
            ObjectNode offlineCopy = body(post(http, base, requestedMethods,
                    "copyOfflineFolder",
                    "{\"sourceId\":\"" + offlineSourceId + "\",\"name\":\"Offline Copy\"}"));
            assertOk(post(http, base, requestedMethods, "moveAllOfflineFavorites",
                    "{\"sourceId\":\"" + offlineSourceId + "\",\"targetId\":\""
                            + offlineTargetId + "\"}"));
            assertOk(post(http, base, requestedMethods, "mergeOfflineAllToFolder",
                    "{\"targetId\":\"" + offlineTargetId + "\"}"));
            assertOk(post(http, base, requestedMethods, "saveOfflineBackup",
                    "{\"key\":\"offline-backup\",\"items\":[" + offlineItem + "]}"));
            ObjectNode offlineBackup = body(post(http, base, requestedMethods,
                    "loadOfflineBackup", "{\"key\":\"offline-backup\"}"));
            ObjectNode offlineBackupKeys = body(post(http, base, requestedMethods,
                    "listOfflineBackupKeys", "{}"));
            assertOk(post(http, base, requestedMethods, "deleteOfflineBackup",
                    "{\"key\":\"offline-backup\"}"));
            assertOk(post(http, base, requestedMethods, "removeOfflineFavorite",
                    "{\"folderId\":\"" + offlineTargetId
                            + "\",\"albumId\":\"offline-album-1\"}"));
            assertOk(post(http, base, requestedMethods, "renameOfflineFolder",
                    "{\"folderId\":\"" + offlineTargetId
                            + "\",\"name\":\"Offline Renamed\"}"));
            assertOk(post(http, base, requestedMethods, "deleteOfflineFolder",
                    "{\"folderId\":\"" + offlineSourceId + "\"}"));

            HttpResponse<byte[]> image = getBytes(http, base.resolve("/image/photo-1/1"));
            HttpResponse<byte[]> thumb = getBytes(http, base.resolve("/thumb/photo-1/1"));
            BufferedImage thumbnail = ImageIO.read(new ByteArrayInputStream(thumb.body()));
            ObjectNode cacheCapacity = body(post(
                    http, base, requestedMethods, "getCacheCapacityInfo", "{}"));
            ObjectNode cacheContents = body(post(
                    http, base, requestedMethods, "getImageCacheContents", "{}"));
            ObjectNode updatedCacheCapacity = body(post(
                    http, base, requestedMethods, "setCacheCapacity", "{\"mb\":64}"));
            ObjectNode cacheSettings = body(post(
                    http, base, requestedMethods, "getAllSettings", "{}"));
            ObjectNode diagnostics = body(post(
                    http, base, requestedMethods, "getDiagnostics", "{}"));
            ObjectNode logs = body(post(
                    http, base, requestedMethods, "getLogs", "{}"));
            assertTrue(logs.has("fileName"));
            assertTrue(logs.has("updatedAt"));
            assertTrue(logs.has("content"));
            ObjectNode logFiles = body(post(http, base, requestedMethods, "listLogFiles", "{}"));
            assertTrue(logFiles.has("files"));
            assertEquals(400, post(http, base, requestedMethods, "exportLogFiles", "{}").statusCode());
            String logFileName = logFiles.path("files").get(0).path("fileName").asText();
            ObjectNode logTarget = body(post(http, base, requestedMethods, "getDefaultFolder",
                    "{\"purpose\":\"download\"}"));
            ObjectNode copiedLogs = body(post(http, base, requestedMethods, "exportLogFiles",
                    MAPPER.writeValueAsString(Map.of(
                            "folder", logTarget.path("ref").asText(),
                            "fileNames", List.of(logFileName)))));
            assertEquals(List.of(logFileName), MAPPER.convertValue(
                    copiedLogs.path("exported"), MAPPER.getTypeFactory().constructCollectionType(List.class, String.class)));
            assertTrue(Files.isRegularFile(FileReferences.parseFolder(logTarget.path("ref").asText())
                    .resolve(logFileName)));
            ObjectNode sameDirectory = body(post(http, base, requestedMethods, "getDefaultFolder",
                    "{\"purpose\":\"logs\"}"));
            ObjectNode skippedLogs = body(post(http, base, requestedMethods, "exportLogFiles",
                    MAPPER.writeValueAsString(Map.of(
                            "folder", sameDirectory.path("ref").asText(),
                            "fileNames", List.of(logFileName)))));
            assertEquals(List.of(logFileName), MAPPER.convertValue(
                    skippedLogs.path("skipped"), MAPPER.getTypeFactory().constructCollectionType(List.class, String.class)));
            ObjectNode partialLogs = body(post(http, base, requestedMethods, "exportLogFiles",
                    MAPPER.writeValueAsString(Map.of(
                            "folder", logTarget.path("ref").asText(),
                            "fileNames", List.of(logFileName, "jq-viewer-missing.log")))));
            assertEquals(List.of(logFileName), MAPPER.convertValue(
                    partialLogs.path("exported"), MAPPER.getTypeFactory().constructCollectionType(List.class, String.class)));
            assertEquals("jq-viewer-missing.log", partialLogs.path("failed").get(0).path("fileName").asText());
            List<Object> nullFileNames = new ArrayList<>();
            nullFileNames.add(null);
            ObjectNode nullNameLogs = body(post(http, base, requestedMethods, "exportLogFiles",
                    MAPPER.writeValueAsString(Map.of(
                            "folder", logTarget.path("ref").asText(),
                            "fileNames", nullFileNames))));
            assertEquals("", nullNameLogs.path("failed").get(0).path("fileName").asText());
            Path protectedLogDirectory = FileReferences.parseFolder(logTarget.path("ref").asText())
                .resolve(logFileName);
            Files.delete(protectedLogDirectory);
            Files.createDirectory(protectedLogDirectory);
            ObjectNode directoryLog = body(post(http, base, requestedMethods, "exportLogFiles",
                MAPPER.writeValueAsString(Map.of(
                    "folder", logTarget.path("ref").asText(), "fileNames", List.of(logFileName)))));
            assertEquals(1, directoryLog.path("failed").size());
            assertTrue(Files.isDirectory(protectedLogDirectory));
            assertOk(post(http, base, requestedMethods, "clearImageCache", "{}"));
            ObjectNode clearedCacheContents = body(post(
                    http, base, requestedMethods, "getImageCacheContents", "{}"));

            assertEquals(2, search.path("currentPage").asInt());
            assertEquals("album-1", search.path("content").get(0).path("id").asText());
            assertEquals("album-1", categories.path("content").get(0).path("id").asText());
            assertEquals("https://cover.invalid/album-1.jpg", album.path("image").asText());
            assertTrue(album.has("isSingleEpisode"));
            assertEquals("photo-1", photo.path("id").asText());
            assertEquals(6, photo.path("images").get(0).size());
            assertEquals("comment-1", comments.path("list").get(0).path("commentId").asText());
            assertEquals("Folder 7", favorites.path("folderName").asText());
            assertEquals("7", favorites.path("folderId").asText());
            assertEquals(2, favorites.path("currentPage").asInt());
            assertEquals("album-1", favorites.path("content").get(0).path("id").asText());
            assertEquals("Reading", favorites.path("folderList").path("7").asText());
            assertEquals("ok", managedFolder.path("status").asText());
            assertEquals("moved", managedFolder.path("msg").asText());
            assertEquals("alice", login.path("username").asText());
            assertTrue(autoLogin.path("success").asBoolean());
            assertEquals("alice", autoLogin.path("userInfo").path("username").asText());
            assertTrue(loginState.path("loggedIn").asBoolean());
            assertTrue(!loggedOutState.path("loggedIn").asBoolean());
            assertTrue(loggedOutState.has("hasSavedCredentials"));
            assertTrue(loggedOutState.path("hasSavedCredentials").isBoolean());
            assertTrue(!loggedOutState.path("hasSavedCredentials").asBoolean());
            assertEquals("Alice", profile.path("nickname").asText());
            assertEquals(75, checkIn.path("dailyId").asInt());
            assertEquals("12月 圣诞月", checkIn.path("eventName").asText());
            assertTrue(checkIn.path("days").get(0).path("signed").asBoolean());
            assertEquals("02", checkIn.path("days").get(1).path("date").asText());
            assertTrue(checkIn.path("days").get(1).path("signed").isNull());
            assertFalse(checkIn.path("days").get(1).has("bonus"));
            assertTrue(receipt.path("coin").isNull());
            assertTrue(receipt.path("exp").isNull());
            assertEquals(List.of("user-1", 75), fake.arguments("doDailyCheckin"));
            assertEquals(1, fake.invocations.stream()
                    .filter(call -> call.method().equals("doDailyCheckin")).count());
            assertEquals(4, settings.path("preloadConcurrency").asInt());
            assertEquals(5, settings.path("downloadConcurrency").asInt());
            assertTrue(defaultFolder.path("ref").asText().startsWith("folder:path:"));
            assertEquals(1, existingFiles.path("existing").size());
            assertEquals(1, imported.path("imported").asInt());
            assertEquals(1, importedFiles.path("files").size());
            assertEquals(1, pdfFiles.path("files").size());
            assertEquals("available",
                    refreshedPdfs.path("files").get(0).path("availability").asText());
            assertEquals("available", inspectedPdf.path("availability").asText());
            assertEquals("valid", verifiedPdf.path("verificationStatus").asText());
            assertEquals("ready", pdfManagement.path("recoveryState").asText());
            assertTrue(!pdfReset.path("acknowledged").asBoolean());
            assertEquals(1, pdfInfo.path("pageCount").asInt());
            assertEquals(200, pdfPage.statusCode());
            assertEquals("image/png", pdfPage.headers().firstValue("Content-Type").orElseThrow());
            assertEquals(200, originalPdf.statusCode());
            assertEquals("application/pdf",
                    originalPdf.headers().firstValue("Content-Type").orElseThrow());
            assertTrue(originalPdf.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
            assertEquals(404, missingPdf.statusCode());
            assertEquals("file-missing",
                    missingPdf.headers().firstValue("X-JQViewer-Pdf-Error").orElseThrow());
            assertTrue(missingPdf.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
            assertEquals(400, invalidPdfContent.statusCode());
            assertEquals("invalid-content",
                    invalidPdfContent.headers().firstValue("X-JQViewer-Pdf-Error").orElseThrow());
            assertTrue(invalidPdfContent.headers()
                    .firstValue("Access-Control-Allow-Origin").isEmpty());
            assertEquals(1, cbzInfo.path("pageCount").asInt());
            assertEquals("Contract CBZ", cbzInfo.path("title").asText());
            assertEquals(200, cbzPage.statusCode());
            assertEquals("image/png",
                    cbzPage.headers().firstValue("Content-Type").orElseThrow());
            assertArrayEquals(cbzPageBytes, cbzPage.body());
            assertEquals("deleted", deletedPdf.path("result").asText());
            assertEquals(folderRef, pdfPreferences.path("exportFolder").path("folderRef").asText());
            assertEquals("{author}/{id}", pdfPreferences.path("directoryTemplate").asText());
            assertEquals("{title}", pdfPreferences.path("fileNameTemplate").asText());
            assertEquals("completed", downloads.path("items").get(0)
                    .path("chapters").get(0).path("status").asText());
            assertEquals("download-photo", downloadedPhoto.path("id").asText());
            assertEquals(200, downloadedImage.statusCode());
            assertEquals("image/webp",
                    downloadedImage.headers().firstValue("Content-Type").orElseThrow());
            assertTrue(exported.path("tasks").get(0).path("accepted").asBoolean());
            assertEquals("completed", exportTask.path("status").asText());
            assertTrue(exportTask.path("outputFileRef").asText().startsWith("file:path:"));
            assertEquals(1, exportTasks.path("tasks").size());
            assertEquals("completed", cancelledCompletedExport.path("status").asText());
            assertEquals("queued", retriedExport.path("status").asText());
            assertEquals("completed", completedRetry.path("status").asText());
            assertEquals(1, history.path("totalCount").asInt());
            assertTrue(overview.path("groupCounts").has("thisWeek"));
            assertEquals(0, overview.path("groupCounts").path("thisWeek").asInt());
            assertEquals(1, overview.path("totalCount").asInt());
            assertEquals(2, parseHistory.path("totalCount").asInt());
            assertEquals("second", parseHistory.path("items").get(0).path("text").asText());
            assertEquals("single-mode", parseHistory.path("items").get(0).path("mode").asText());
            assertEquals("First", parseHistory.path("items").get(1).path("text").asText());
            assertEquals("batch-mode", parseHistory.path("items").get(1).path("mode").asText());
            assertFalse(offlineSourceId.isEmpty());
            assertFalse(offlineTargetId.isEmpty());
            assertEquals(1, offlineBatch.path("count").asInt());
            assertEquals(2, offlineFolders.path("folders").size());
            assertEquals(2, offlinePage.path("totalItems").asInt());
            assertEquals(2, offlinePage.path("totalPages").asInt());
            assertEquals(1, offlinePage.path("content").size());
            assertEquals(2, offlineItems.path("items").size());
            assertEquals(2, offlineCount.path("count").asInt());
            assertEquals(2, offlineMerged.path("items").size());
            assertFalse(offlineCopy.path("folderId").asText().isEmpty());
            assertEquals(1, offlineBackup.path("items").size());
            assertEquals("offline-backup", offlineBackupKeys.path("keys").get(0).asText());
            assertEquals(200, image.statusCode());
            assertEquals("image/webp", image.headers().firstValue("Content-Type").orElseThrow());
            assertEquals(200, thumb.statusCode());
            assertEquals("image/jpeg", thumb.headers().firstValue("Content-Type").orElseThrow());
            assertNotNull(thumbnail);
            assertEquals(300, thumbnail.getWidth());
            assertEquals(150, thumbnail.getHeight());
            assertEquals(256, cacheCapacity.path("requestedMb").asInt());
            assertTrue(cacheCapacity.path("effectiveMb").asInt() > 0);
            assertTrue(cacheContents.path("entries").size() >= 2);
            assertTrue(updatedCacheCapacity.path("success").asBoolean());
            assertEquals(64, updatedCacheCapacity.path("requestedMb").asInt());
            assertEquals(64, cacheSettings.path("cacheRequestedMb").asInt());
            assertTrue(diagnostics.path("generatedAt").asLong() > 0);
            assertEquals("data", diagnostics.path("paths").get(0).path("kind").asText());
            assertEquals(2, diagnostics.path("tasks").size());
            assertEquals(2, diagnostics.path("clearableResources").size());
            assertEquals(0, clearedCacheContents.path("entries").size());
            assertFalse(downloadLocation.path("downloadPublic").asBoolean());
            assertEquals(1, domainStates.path("alive").asInt());
            assertEquals(2, domainStates.path("total").asInt());
            assertFalse(domainStates.path("allDeadFallback").asBoolean());
            assertTrue(domainStates.path("domains").get(0).path("reachable").asBoolean());
            assertFalse(domainStates.path("domains").get(1).path("reachable").asBoolean());
            assertEquals(35, latency.path("results").get(0).path("latencyMs").asInt());
            assertFalse(latency.path("results").get(0).path("timedOut").asBoolean());
            assertEquals(0, latency.path("results").get(1).path("latencyMs").asInt());
            assertTrue(latency.path("results").get(1).path("timedOut").asBoolean());

            SearchQuery forwardedSearch = (SearchQuery) fake.firstArgument("search");
            ForumQuery forwardedComments = (ForumQuery) fake.firstArgument("getComments");
            FavoriteQuery forwardedFavorites = (FavoriteQuery) fake.firstArgument("getFavorites");
            List<Object> forwardedFolderManagement = fake.arguments("manageFavoriteFolder");
            assertEquals("needle", forwardedSearch.getSearchQuery());
            assertEquals(2, forwardedSearch.getPage());
            assertEquals("album-1", forwardedComments.getEntityId());
            assertEquals(2, forwardedComments.getPage());
            assertEquals(7, forwardedFavorites.getFolderId());
            assertEquals(2, forwardedFavorites.getPage());
            assertEquals("album-1", fake.firstArgument("toggleAlbumLike"));
            assertEquals(List.of("album-1", "7"), fake.arguments("toggleAlbumFavorite"));
            assertEquals(FavoriteFolderType.MOVE, forwardedFolderManagement.get(0));
            assertEquals(List.of("7", "", "album-1"),
                    forwardedFolderManagement.subList(1, 4));
            assertEquals(registeredMethods(), requestedMethods);
        }
    }

    @Test
    void servesCachedImagesWhileImageResourceWorkersAreBusy() throws Exception {
        byte[] fixture = webpBytes();
        FakeClient fake = new FakeClient(fixture);
        HttpClient http = HttpClient.newHttpClient();
        CountDownLatch workersStarted = new CountDownLatch(2);
        CountDownLatch releaseWorkers = new CountDownLatch(1);

        try (Backend backend = backend(fake)) {
            backend.start();
            URI imageUri = URI.create("http://127.0.0.1:" + backend.port()
                    + "/image/photo-1/1");
            HttpResponse<byte[]> initial = getBytes(http, imageUri);
            assertEquals(200, initial.statusCode());

            for (int index = 0; index < 2; index++) {
                backend.serviceExecutors().imageResource().execute(() -> {
                    workersStarted.countDown();
                    await(releaseWorkers);
                });
            }
            assertTrue(workersStarted.await(2, TimeUnit.SECONDS));

            try {
                HttpResponse<byte[]> cached = http.send(
                        HttpRequest.newBuilder(imageUri)
                                .timeout(Duration.ofSeconds(1))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, cached.statusCode());
                assertArrayEquals(initial.body(), cached.body());
            } finally {
                releaseWorkers.countDown();
            }
        } finally {
            releaseWorkers.countDown();
        }
    }

    @Test
    void preservesControlledFailuresAndPublicErrorCodes() throws Exception {
        FakeClient fake = new FakeClient(webpBytes());
        HttpClient http = HttpClient.newHttpClient();
        try (Backend backend = backend(fake)) {
            backend.start();
            URI base = URI.create("http://127.0.0.1:" + backend.port());

            fake.fail("getAlbum", new IllegalStateException("remote failed"));
            HttpResponse<String> upstream = post(http, base, new LinkedHashSet<>(), "getAlbum",
                    "{\"id\":\"album-1\"}");
            fake.fail("manageFavoriteFolder", new IllegalStateException("folder rejected"));
            HttpResponse<String> favoriteFailure = post(http, base, new LinkedHashSet<>(),
                    "manageFavoriteFolder",
                    "{\"type\":\"move\",\"folderId\":\"7\","
                            + "\"albumId\":\"album-1\"}");
            HttpResponse<String> invalidFavoriteFolder = post(http, base, new LinkedHashSet<>(),
                    "getFavorites", "{\"folderId\":\"invalid\",\"page\":1}");
            HttpResponse<String> protectedFolder = post(http, base, new LinkedHashSet<>(),
                    "manageFavoriteFolder", "{\"type\":\"del\",\"folderId\":\"0\"}");
            HttpResponse<String> malformed = post(http, base, new LinkedHashSet<>(),
                    "getAllSettings", "[]");
            HttpResponse<String> wrongType = post(http, base, new LinkedHashSet<>(),
                    "setReaderPreloadPages", "{\"n\":\"10\"}");
            HttpResponse<String> invalidCacheCapacity = post(
                    http, base, new LinkedHashSet<>(), "setCacheCapacity", "{\"mb\":63}");
            HttpResponse<String> invalidImage = http.send(
                    HttpRequest.newBuilder(base.resolve("/image/photo-1/not-a-number")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());

            assertEquals(500, upstream.statusCode());
            assertEquals("internal", json(upstream).path("code").asText());
            assertEquals("remote failed", json(upstream).path("message").asText());
            assertEquals(500, favoriteFailure.statusCode());
            assertEquals("internal", json(favoriteFailure).path("code").asText());
            assertEquals("folder rejected", json(favoriteFailure).path("message").asText());
            assertEquals(400, invalidFavoriteFolder.statusCode());
            assertEquals("folderId必须是非负整数",
                    json(invalidFavoriteFolder).path("message").asText());
            assertEquals(400, protectedFolder.statusCode());
            assertEquals("编辑或删除收藏夹时 folderId 不能为空",
                    json(protectedFolder).path("message").asText());
            assertEquals(400, malformed.statusCode());
            assertEquals("internal", json(malformed).path("code").asText());
            assertEquals(400, wrongType.statusCode());
            assertEquals("n必须是整数", json(wrongType).path("message").asText());
            assertEquals(400, invalidCacheCapacity.statusCode());
            assertEquals("mb must be between 64 and 1024",
                    json(invalidCacheCapacity).path("message").asText());
            assertEquals(400, invalidImage.statusCode());
            assertEquals("internal", json(invalidImage).path("code").asText());
        }
    }

    private static Backend backend(FakeClient fake) throws Exception {
        return backend(fake, new MemoryCredentialStore());
    }

    private static Backend backend(FakeClient fake, CredentialStore credentials) throws Exception {
        java.nio.file.Path root = Files.createTempDirectory("jq-viewer-contract-");
        Paths paths = new Paths(root.resolve("program"), root.resolve("home"), Map.of(), "Linux");
        paths.ensureDirectories();
        Files.writeString(paths.logsDirectory().resolve("jq-viewer-test.log"),
                "contract log\n", StandardCharsets.UTF_8);
        ApplicationLogging.initialize(paths);
        java.nio.file.Path samplePdf = paths.pdfDirectory().resolve("sample.pdf");
        writePdf(samplePdf);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                6, 6, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        FileService files = new FileService(paths, ignored -> paths.pdfDirectory(), ignored -> {
        });
        return new Backend(paths, new Database(paths), executor, fake.client(),
                id -> "https://cover.invalid/" + id + ".jpg", files, credentials,
                fake.networkOperations());
    }

    private static void writePdf(Path target) throws Exception {
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(target.toFile());
        }
    }

    private static void writeCbz(Path target, byte[] pageBytes) throws Exception {
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(target))) {
            output.putNextEntry(new ZipEntry("ComicInfo.xml"));
            output.write(("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                    + "<ComicInfo><Title>Contract CBZ</Title>"
                    + "<Pages><Page Image=\"0\" Type=\"FrontCover\"/></Pages>"
                    + "</ComicInfo>").getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
            output.putNextEntry(new ZipEntry("001.png"));
            output.write(pageBytes);
            output.closeEntry();
        }
    }

    private static HttpResponse<String> post(
            HttpClient client,
            URI base,
            Set<String> requestedMethods,
            String method,
            String body
    ) throws Exception {
        requestedMethods.add(method);
        return client.send(HttpRequest.newBuilder(base.resolve("/api/" + method))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<byte[]> getBytes(HttpClient client, URI uri) throws Exception {
        return client.send(HttpRequest.newBuilder(uri).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static ObjectNode waitForPdfExport(
            HttpClient http,
            URI base,
            Set<String> requestedMethods,
            String exportId,
            String status
    ) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        ObjectNode task;
        do {
            task = body(post(http, base, requestedMethods, "getExportTask",
                    "{\"exportId\":\"" + exportId + "\"}"));
            if (status.equals(task.path("status").asText())) return task;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("PDF 导出任务未进入状态 " + status + ": " + task);
    }

    private static ObjectNode waitForDownload(
            HttpClient client,
            URI base,
            Set<String> requestedMethods,
            String taskId,
            String status
    ) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        ObjectNode latest = null;
        while (System.nanoTime() < deadline) {
            latest = body(post(client, base, requestedMethods, "getDownloadTasksPage",
                    "{\"status\":\"completed\",\"sort\":\"time\",\"direction\":\"desc\",\"limit\":50}"));
            for (var group : latest.path("items")) {
                for (var task : group.path("chapters")) {
                    if (taskId.equals(task.path("taskId").asText())
                            && status.equals(task.path("status").asText())) {
                        return latest;
                    }
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Download did not reach " + status + ": " + latest);
    }

    private static void assertOk(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
    }

    private static ObjectNode body(HttpResponse<String> response) throws Exception {
        assertOk(response);
        return json(response);
    }

    private static ObjectNode json(HttpResponse<String> response) throws Exception {
        return (ObjectNode) MAPPER.readTree(response.body());
    }

    private static Set<String> registeredMethods() {
        Set<String> result = new LinkedHashSet<>();
        for (Method method : Plugin.class.getDeclaredMethods()) {
            // 系统选图需要真实桌面会话，由 OcrServiceTest 覆盖其非 UI 行为。
            if (method.isAnnotationPresent(PluginMethod.class)
                    && !method.getName().equals("pickImageAndOcr")) {
                result.add(method.getName());
            }
        }
        return result;
    }

    /** 等待服务端登记连接，并复用同一个读取器，保留可能已经缓冲的后续事件。 */
    private static BufferedReader awaitStreamReady(InputStream stream) throws Exception {
        var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        var ready = CompletableFuture.supplyAsync(() -> readEvent(reader)).get(5, TimeUnit.SECONDS);
        assertEquals("streamReady", ready.name());
        return reader;
    }

    private static NamedEvent readEvent(BufferedReader reader) {
        try {
            String name = null;
            String data = null;
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.startsWith("event:")) name = line.substring("event:".length()).trim();
                if (line.startsWith("data:")) data = line.substring("data:".length()).trim();
                if (line.isEmpty() && name != null && data != null) {
                    return new NamedEvent(name, (ObjectNode) MAPPER.readTree(data));
                }
            }
            throw new AssertionError("SSE connection closed before an event was received");
        } catch (Exception exception) {
            throw new AssertionError("Unable to read SSE event", exception);
        }
    }

    private static byte[] webpBytes() {
        return Base64.getDecoder().decode(WEBP_FIXTURE_BASE64);
    }

    private record NamedEvent(String name, ObjectNode data) {
    }

    private record Invocation(String method, List<Object> arguments) {
    }

    private static final class MemoryCredentialStore implements CredentialStore {
        private LoginCredentials credentials;

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public LoginCredentials load() {
            return credentials;
        }

        @Override
        public void save(String username, String password) {
            credentials = new LoginCredentials(username, password);
        }

        @Override
        public void clear() {
            credentials = null;
        }
    }

    private static final class FakeClient {
        private final byte[] imageBytes;
        private final FakeDownloadManager downloadManager = new FakeDownloadManager();
        private final ConcurrentLinkedQueue<Invocation> invocations = new ConcurrentLinkedQueue<>();
        private volatile String failedMethod;
        private volatile RuntimeException failure;

        private FakeClient(byte[] imageBytes) {
            this.imageBytes = imageBytes;
        }

        private JmClient client() {
            return (JmClient) Proxy.newProxyInstance(
                    JmClient.class.getClassLoader(),
                    new Class<?>[]{JmClient.class, JmDownloadClient.class},
                    (proxy, method, arguments) -> invoke(proxy, method, arguments));
        }

        private NetworkService.Operations networkOperations() {
            Map<String, Integer> states = new java.util.LinkedHashMap<>();
            states.put("https://fast.invalid", 35);
            states.put("https://dead.invalid", io.github.jukomu.desktop.feature.network.ReadingApiRoutes.TIMED_OUT);
            return new NetworkService.Operations(() -> states, states::get, () -> {
            });
        }

        private Object invoke(Object proxy, Method method, Object[] arguments) {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "toString" -> "FakeJmClient";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    default -> throw new AssertionError(method.getName());
                };
            }
            List<Object> values = arguments == null
                    ? List.of()
                    : new ArrayList<>(Arrays.asList(arguments));
            invocations.add(new Invocation(method.getName(), values));
            if (method.getName().equals(failedMethod)) throw failure;
            return switch (method.getName()) {
                case "search", "getCategories" -> searchPage();
                case "getAlbum" -> album();
                case "getPhoto" -> photo((String) arguments[0]);
                case "getComments" -> comments();
                case "getFavorites" -> favorites((FavoriteQuery) arguments[0]);
                case "toggleAlbumLike", "toggleAlbumFavorite" -> null;
                case "manageFavoriteFolder" -> new JmFavoriteFolderResult("ok", "moved");
                case "fetchImageBytes" -> imageBytes;
                case "login" -> userInfo();
                case "logout" -> null;
                case "getUserProfile" -> userProfile();
                case "getDailyCheckInStatus" -> new JmDailyCheckInStatus(
                        75, "0", "0", "0", "0", "12月 圣诞月", "", "", "0%",
                        List.of(List.of(new JmDailyCheckInRecordItem("01", true, false)),
                                List.of(new JmDailyCheckInRecordItem("02", null, true))));
                case "doDailyCheckin" -> new JmDailyCheckInResult("签到成功", null, null);
                case "createDownloadTask" -> new ImmediateDownloadTask(
                        (JmPhoto) arguments[0], (Path) arguments[1], imageBytes, downloadManager);
                case "downloadManager" -> downloadManager;
                case "close" -> null;
                default -> throw new AssertionError("Unexpected client call: " + method.getName());
            };
        }

        private void fail(String method, RuntimeException exception) {
            failedMethod = method;
            failure = exception;
        }

        private Object firstArgument(String method) {
            return arguments(method).getFirst();
        }

        private List<Object> arguments(String method) {
            return invocations.stream()
                    .filter(invocation -> invocation.method().equals(method))
                    .findFirst()
                    .orElseThrow()
                    .arguments();
        }

        private static JmSearchPage searchPage() {
            return new JmSearchPage(2, 1, 4, List.of(albumMeta()));
        }

        private static JmAlbumMeta albumMeta() {
            return new JmAlbumMeta("album-1", "Album", List.of("Alice"), List.of("tag"),
                    "Description", "cover.jpg", new JmCategoryMeta("0", "All"), null);
        }

        private static JmAlbum album() {
            return new JmAlbum(
                    "album-1", "Album", "Description", "1", "2026-09-12", 1,
                    "2", "3", 1, "cover.jpg", new JmCategoryMeta("0", "All"), null,
                    List.of("Alice"), List.of("Work"), List.of("Actor"), List.of("tag"),
                    List.of(albumMeta()), List.of(new JmPhotoMeta("photo-1", "Photo", 1)),
                    "series-1", false, false, false, List.of(image()), "0", "0");
        }

        private static JmFavoritePage favorites(FavoriteQuery query) {
            return new JmFavoritePage(
                    "Folder " + query.getFolderId(),
                    query.getFolderId(),
                    query.getPage(),
                    1,
                    3,
                    List.of(albumMeta()),
                    Map.of("0", "All", "7", "Reading")
            );
        }

        private static JmPhoto photo(String id) {
            return new JmPhoto(id, "Photo", "album-1", "1", 1,
                    "Alice", List.of("tag"), List.of(image(id)), false);
        }

        private static JmImage image(String photoId) {
            return new JmImage(photoId, "1", "001.webp",
                    "https://example.invalid/001.webp", "", 1);
        }

        private static JmImage image() {
            return image("photo-1");
        }

        private static JmCommentList comments() {
            JmComment comment = new JmComment(
                    "comment-1", "user-1", "alice", "Alice", "Hello", "2026-09-12",
                    "", "", "album-1", List.of(), 1, 0);
            return new JmCommentList(1, List.of(comment));
        }

        private static JmUserInfo userInfo() {
            return new JmUserInfo(
                    "user-1", "alice", "alice@example.invalid", true, "avatar.jpg", "Alice",
                    "", "", 10, 2, 3, "Level 3", 100, 50, 0.5, 100);
        }

        private static JmUserProfile userProfile() {
            return new JmUserProfile(
                    "alice", "alice@example.invalid", "Alice", "", "", "", "", "", "",
                    "", "City", "Country", "Engineer", "", "", "About", "", "", "", "", "", "");
        }
    }

    private static final class FakeDownloadManager implements IDownloadManager {
        private final Map<String, BaseDownloadTask> tasks = new HashMap<>();

        @Override
        public BaseDownloadTask getTask(String taskId) {
            return tasks.get(taskId);
        }

        @Override
        public List<BaseDownloadTask> getActiveTasks() {
            return tasks.values().stream().filter(task -> !task.currentState().isTerminal()).toList();
        }

        @Override
        public List<BaseDownloadTask> getTaskRegistry() {
            return List.copyOf(tasks.values());
        }

        @Override
        public void submit(BaseDownloadTask task) {
            if (task.transitState(TaskState.PENDING, TaskState.QUEUED)
                    || task.transitState(TaskState.PAUSED, TaskState.QUEUED)) {
                tasks.put(task.getTaskId(), task);
                task.notifyStateChanged(TaskState.QUEUED);
                task.run();
            }
        }

        @Override
        public void pause(String taskId) {
            BaseDownloadTask task = tasks.get(taskId);
            if (task != null) task.pause();
        }

        @Override
        public void resume(String taskId) {
            BaseDownloadTask task = tasks.get(taskId);
            if (task != null) task.resume();
        }

        @Override
        public void cancel(String taskId) {
            BaseDownloadTask task = tasks.get(taskId);
            if (task != null) task.cancel();
        }

        @Override
        public void close() {
            for (BaseDownloadTask task : List.copyOf(tasks.values())) task.cancel();
        }
    }

    private static final class ImmediateDownloadTask extends BaseDownloadTask {
        private final JmPhoto photo;
        private final Path directory;
        private final byte[] bytes;
        private final IDownloadManager manager;

        private ImmediateDownloadTask(
                JmPhoto photo,
                Path path,
                byte[] bytes,
                IDownloadManager manager
        ) {
            this.photo = photo;
            this.directory = photo.isSingleAlbum() ? path : path.resolve(photo.getId());
            this.bytes = bytes;
            this.manager = manager;
            this.totalBytes = (long) bytes.length * photo.getImages().size();
        }

        @Override
        public void start() {
            if (!transitState(TaskState.QUEUED, TaskState.RUNNING)) return;
            notifyStateChanged(TaskState.RUNNING);
            try {
                Files.createDirectories(directory);
                for (JmImage image : photo.getImages()) {
                    Path target = directory.resolve(image.getFilename());
                    Files.write(target, bytes);
                    addSuccessfulFile(target);
                    completedCount++;
                    downloadedBytes += bytes.length;
                    notifyProgressUpdate(new DownloadProgress(
                            photo.getAlbumId(), null, photo.getId(), photo.getTitle(),
                            completedCount, 0, photo.getImages().size(), 0, 0, 0,
                            false, downloadedBytes, String.valueOf(System.currentTimeMillis())));
                }
                if (transitState(TaskState.RUNNING, TaskState.COMPLETED)) {
                    notifyStateChanged(TaskState.COMPLETED);
                    notifyFinish(getCurrentDownloadResult());
                }
            } catch (Exception exception) {
                notifyError(exception);
                if (transitState(TaskState.RUNNING, TaskState.FAILED)) {
                    notifyStateChanged(TaskState.FAILED);
                }
            }
        }

        @Override
        public void pause() {
            if (transitState(TaskState.RUNNING, TaskState.PAUSED)
                    || transitState(TaskState.QUEUED, TaskState.PAUSED)) {
                notifyStateChanged(TaskState.PAUSED);
            }
        }

        @Override
        public void resume() {
            manager.submit(this);
        }

        @Override
        public void cancel() {
            boolean cancelling = transitState(TaskState.RUNNING, TaskState.CANCELLING);
            boolean cancelled = transitState(TaskState.PENDING, TaskState.CANCELLED)
                    || transitState(TaskState.QUEUED, TaskState.CANCELLED)
                    || transitState(TaskState.PAUSED, TaskState.CANCELLED);
            if (cancelling) cancelled = transitState(TaskState.CANCELLING, TaskState.CANCELLED);
            if (cancelled) notifyStateChanged(TaskState.CANCELLED);
        }
    }
}
