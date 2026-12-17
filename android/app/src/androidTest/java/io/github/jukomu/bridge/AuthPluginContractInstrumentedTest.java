package io.github.jukomu.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.platform.app.InstrumentationRegistry;
import com.getcapacitor.JSObject;
import io.github.jukomu.bridge.handler.AuthPluginHandler;
import io.github.jukomu.feature.auth.data.CredentialStore;
import io.github.jukomu.feature.catalog.ApiService;
import io.github.jukomu.jmcomic.api.exception.ResponseException;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import io.github.jukomu.jmcomic.core.config.JmConfiguration;
import io.github.jukomu.jmcomic.core.constant.JmConstants;
import io.github.jukomu.jmcomic.core.net.provider.JmDomainManager;
import io.github.jukomu.platform.persistence.SettingsStore;
import io.github.jukomu.runtime.ReadingApiRoutes;
import okhttp3.Cookie;
import okhttp3.FormBody;
import okhttp3.JavaNetCookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.internal.connection.RealCall;
import okhttp3.internal.http.BridgeInterceptor;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.*;

public class AuthPluginContractInstrumentedTest {
    private final JmConfiguration config = new JmConfiguration.Builder().retryTimes(0).build();

    private IsolatedDatabaseContext context;
    private JmcomicPlugin plugin;
    private FakeApiService apiService;
    private AuthPluginHandler authHandler;
    private PluginCallSession callSession;
    private SettingsStore settingsStore;
    private CredentialStore credentialStore;

    @Before
    public void setUp() throws Exception {
        resetSingleton(SettingsStore.class, "instance");
        resetSingleton(CredentialStore.class, "instance");
        Context targetContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File directory = new File(targetContext.getCacheDir(),
            "auth-plugin-contract-" + System.nanoTime());
        context = new IsolatedDatabaseContext(targetContext, directory);
        plugin = new ContextPlugin(context);
        apiService = new FakeApiService();
        Cookie cookie = new Cookie.Builder()
            .name("session")
            .value("token")
            .domain("example.com")
            .path("/")
            .build();
        callSession = new PluginCallSession();
        authHandler = new AuthPluginHandler(
            context,
            apiService,
            () -> Collections.singletonList(cookie),
            callSession
        );
        injectAuthHandler(plugin, authHandler);
        settingsStore = SettingsStore.getInstance(context);
        credentialStore = CredentialStore.getInstance(context);
        credentialStore.clear();
    }

    @After
    public void tearDown() throws Exception {
        callSession.close();
        credentialStore.clear();
        resetSingleton(CredentialStore.class, "instance");
        settingsStore.close();
        resetSingleton(SettingsStore.class, "instance");
        context.deleteTestDatabases();
    }

    @Test
    public void logoutRevokesInFlightSameDomainRecovery() throws Exception {
        var renewalStarted = new CountDownLatch(1);
        var releaseRenewal = new CompletableFuture<Void>();
        var pauseRenewal = new AtomicBoolean();
        var expireNext = new AtomicBoolean();
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var jar = new JavaNetCookieJar(cookies);
        var http = new OkHttpClient.Builder().cookieJar(jar).addInterceptor(chain -> {
            var request = chain.request();
            String timestamp = request.header("tokenparam").split(",")[0];
            if (!request.url().encodedPath().equals("/login")) {
                String body = expireNext.getAndSet(false) ? "{\"code\":401,\"msg\":\"請先登入會員\"}"
                    : "{\"code\":200,\"data\":\"" + encryptLoginResponse("alice", timestamp) + "\"}";
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("OK").body(ResponseBody.create(body, null)).build();
            }
            String username = ((FormBody) request.body()).value(0);
            if (pauseRenewal.get()) {
                renewalStarted.countDown();
                releaseRenewal.join();
            }
            String data = encryptLoginResponse(username, timestamp);
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(ResponseBody.create("{\"code\":200,\"data\":\"" + data + "\"}", null)).build();
        }).build();
        var executor = Executors.newSingleThreadExecutor();
        var timers = Executors.newSingleThreadScheduledExecutor();
        var domain = "b.test";
        try (var client = new JmApiClient(config, http, cookies,
            new JmDomainManager(List.of(domain)))) {
            manageTestClient(client, http, domain);
            var auth = new AuthPluginHandler(context, new ApiService(client, executor, timers),
                client::getCookies, callSession);
            var alice = call("login", "username", "alice", "password", "first", "rememberMe", false);
            auth.login(alice);
            assertTrue(alice.awaitCompletion(5, TimeUnit.SECONDS));
            assertEquals("alice", alice.resolvedData.getString("username"));
            pauseRenewal.set(true);
            expireNext.set(true);
            var late = CompletableFuture.runAsync(() ->
                assertThrows(ResponseException.class, client::getTagsFavorite));
            try {
                assertTrue(renewalStarted.await(5, TimeUnit.SECONDS));
                var logout = call("logout");
                auth.logout(logout);
                assertTrue(logout.awaitCompletion(5, TimeUnit.SECONDS));
            } finally {
                releaseRenewal.complete(null);
            }
            late.get(5, TimeUnit.SECONDS);
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertTrue(client.getCookies().isEmpty());
            assertNull(settingsStore.getString("auth_username"));
        } finally {
            releaseRenewal.complete(null);
            executor.shutdownNow();
            timers.shutdownNow();
        }
    }

    private void manageTestClient(JmApiClient client, OkHttpClient http, String domain) throws Exception {
        var constructor = ReadingApiRoutes.class.getDeclaredConstructor(OkHttpClient.class, JmConfiguration.class, List.class);
        constructor.setAccessible(true);
        var routes = constructor.newInstance(http, config, List.of(domain));
        var manage = ReadingApiRoutes.class.getDeclaredMethod("manage", JmApiClient.class);
        manage.setAccessible(true);
        manage.invoke(routes, client);
        routes.select(client, domain);
    }

    @Test
    public void credentialWriteFailureClearsPublishedIdentityAndNextRequestsCookie() throws Exception {
        assertPublicationFailureSignsOut(true, false);
    }

    @Test
    public void credentialClearFailureClearsPublishedIdentityAndNextRequestsCookie() throws Exception {
        assertPublicationFailureSignsOut(false, false);
    }

    @Test
    public void rejectedSettingsWriteClearsIdentityAndNextRequestsCookie() throws Exception {
        assertPublicationFailureSignsOut(true, true);
    }

    private void assertPublicationFailureSignsOut(boolean rememberMe, boolean failSettingsWrite) throws Exception {
        var requestCookies = new ArrayList<String>();
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var http = new OkHttpClient.Builder().cookieJar(new JavaNetCookieJar(cookies))
            // 使用本次调用实际持有的 CookieJar 生成请求头，再由下一层返回本地响应。
            .addInterceptor(chain -> new BridgeInterceptor(((RealCall) chain.call()).getClient().cookieJar()).intercept(chain))
            .addInterceptor(chain -> {
                var request = chain.request();
                String timestamp = request.header("tokenparam").split(",")[0];
                String username = "guest";
                if (request.body() instanceof FormBody form) {
                    username = form.value(0);
                } else {
                    requestCookies.add(request.header("Cookie"));
                }
                String data = encryptLoginResponse(username, timestamp);
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("OK").body(ResponseBody.create("{\"code\":200,\"data\":\"" + data + "\"}", null)).build();
            }).build();
        var executor = Executors.newSingleThreadExecutor();
        var timers = Executors.newSingleThreadScheduledExecutor();
        Field prefs = CredentialStore.class.getDeclaredField("prefs");
        prefs.setAccessible(true);
        Object original = prefs.get(credentialStore);
        try (var client = new JmApiClient(config, http, cookies,
            new JmDomainManager(List.of("a.test")))) {
            manageTestClient(client, http, "a.test");
            var auth = new AuthPluginHandler(context, new ApiService(client, executor, timers), client::getCookies, callSession);
            credentialStore.save("alice", "saved-password");

            if (failSettingsWrite) {
                // 第二项写入触发 SQLite 异常，SettingsStore.putString() 将它报告为 false。
                settingsStore.getWritableDatabase().execSQL("CREATE TRIGGER reject_username BEFORE INSERT ON settings "
                    + "WHEN NEW.key='auth_username' BEGIN SELECT RAISE(ABORT,'reject username'); END");
            } else {
                prefs.set(credentialStore, java.lang.reflect.Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                    new Class<?>[]{SharedPreferences.class}, (proxy, method, arguments) -> {
                        if (method.getName().equals("edit")) throw new IllegalStateException("credential write failed");
                        return method.invoke(original, arguments);
                    }));
            }
            var login = call("login", "username", "alice", "password", "new-password", "rememberMe", rememberMe);
            auth.login(login);
            assertTrue(login.awaitCompletion(5, TimeUnit.SECONDS));
            assertRejected(login, failSettingsWrite ? "无法保存登录状态" : "credential write failed", true);
            if (failSettingsWrite) assertEquals("saved-password", credentialStore.getPassword());
            var state = call("checkLoginState");
            auth.checkLoginState(state);
            assertFalse(state.resolvedData.getBoolean("loggedIn"));
            assertNull(settingsStore.getString("auth_cookies_json"));
            assertNull(settingsStore.getString("auth_username"));
            assertNull(settingsStore.getString("auth_user_info_json"));
            client.getTagsFavorite();
            assertEquals(1, requestCookies.size());
            assertNull(requestCookies.get(0));
        } finally {
            prefs.set(credentialStore, original);
            executor.shutdownNow();
            timers.shutdownNow();
        }
    }

    @Test
    public void timedOutAutoLoginRestoresSessionAfterNetworkFailure() throws Exception {
        assertTimedOutLogin(AfterTimeout.NETWORK_FAILURE);
    }

    @Test
    public void logoutDuringTimedOutAutoLoginKeepsSessionClosed() throws Exception {
        assertTimedOutLogin(AfterTimeout.LOG_OUT);
    }

    @Test
    public void lateSuccessfulLoginIsDiscardedAfterTimeout() throws Exception {
        assertTimedOutLogin(AfterTimeout.LATE_SUCCESS);
    }

    private enum AfterTimeout { NETWORK_FAILURE, LOG_OUT, LATE_SUCCESS }

    @Test
    public void timedOutRouteLogoutOnlyStartsOneLoginAfterLateSuccess() throws Exception {
        assertSingleRouteLoginAfterTimeout(true);
    }

    @Test
    public void timedOutRouteLogoutOnlyStartsOneLoginAfterLateFailure() throws Exception {
        assertSingleRouteLoginAfterTimeout(false);
    }

    private void assertSingleRouteLoginAfterTimeout(boolean logoutSucceeds) throws Exception {
        var logoutStarted = new CountDownLatch(1);
        var releaseLogout = new CompletableFuture<Void>();
        var loggedIn = new CountDownLatch(1);
        var accounts = Collections.synchronizedList(new ArrayList<String>());
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var http = new OkHttpClient.Builder().cookieJar(new JavaNetCookieJar(cookies)).addInterceptor(chain -> {
            var request = chain.request();
            if (request.url().encodedPath().equals("/logout")) {
                logoutStarted.countDown();
                releaseLogout.join();
                if (!logoutSucceeds) throw new IOException("logout failed after timeout");
            } else {
                assertEquals("/login", request.url().encodedPath());
                accounts.add(((FormBody) request.body()).value(0));
            }
            String timestamp = request.header("tokenparam").split(",")[0];
            var data = encryptLoginResponse("alice", timestamp);
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(ResponseBody.create("{\"code\":200,\"data\":\"" + data + "\"}", null)).build();
        }).build();
        var executor = Executors.newSingleThreadExecutor();
        var deadline = new AtomicReference<Runnable>();
        var timers = captureDeadline(deadline);
        try (var client = new JmApiClient(config, http, cookies, new JmDomainManager(List.of("a.test")))) {
            manageTestClient(client, http, "a.test");
            credentialStore.save("alice", "first");
            var events = Collections.synchronizedList(new ArrayList<String>());
            var auth = new AuthPluginHandler(context, new ApiService(client, executor, timers), client::getCookies,
                callSession, event -> {
                    String phase = event.optString("phase");
                    events.add(phase);
                    if (phase.equals("route_auth_succeeded")) loggedIn.countDown();
                });
            auth.reauthenticateAfterRouteChange();
            assertTrue(logoutStarted.await(5, TimeUnit.SECONDS));
            deadline.get().run();
            releaseLogout.complete(null);
            assertTrue(loggedIn.await(5, TimeUnit.SECONDS));
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(List.of("alice"), accounts);
            assertEquals(List.of("route_auth_started", "route_auth_succeeded"), events);
        } finally {
            releaseLogout.complete(null);
            executor.shutdownNow();
            timers.shutdownNow();
        }
    }

    private static ScheduledThreadPoolExecutor captureDeadline(AtomicReference<Runnable> deadline) {
        return new ScheduledThreadPoolExecutor(1) {
            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                deadline.set(command);
                return super.schedule(command, delay, unit);
            }
        };
    }

    private void assertTimedOutLogin(AfterTimeout outcome) throws Exception {
        var loginStarted = new CountDownLatch(1);
        var releaseLogin = new CompletableFuture<Void>();
        var expireNext = new AtomicBoolean();
        var accounts = Collections.synchronizedList(new ArrayList<String>());
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var http = new OkHttpClient.Builder().cookieJar(new JavaNetCookieJar(cookies)).addInterceptor(chain -> {
            var request = chain.request();
            String timestamp = request.header("tokenparam").split(",")[0];
            String username = "guest";
            if (request.url().encodedPath().equals("/login")) {
                username = ((FormBody) request.body()).value(0);
                accounts.add(username);
                if (accounts.size() == 2) {
                    loginStarted.countDown();
                    releaseLogin.join();
                    if (outcome != AfterTimeout.LATE_SUCCESS) throw new IOException("login failed after timeout");
                }
            } else if (expireNext.getAndSet(false)) {
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create("{\"code\":401,\"msg\":\"請先登入會員\"}", null)).build();
            }
            String data = encryptLoginResponse(username, timestamp);
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(ResponseBody.create("{\"code\":200,\"data\":\"" + data + "\"}", null)).build();
        }).build();
        var executor = Executors.newSingleThreadExecutor();
        var deadline = new AtomicReference<Runnable>();
        var timers = captureDeadline(deadline);
        try (var client = new JmApiClient(config, http, cookies,
            new JmDomainManager(List.of("a.test")))) {
            manageTestClient(client, http, "a.test");
            var auth = new AuthPluginHandler(context, new ApiService(client, executor, timers), client::getCookies, callSession);
            var alice = call("login", "username", "alice", "password", "first");
            auth.login(alice);
            assertTrue(alice.awaitCompletion(5, TimeUnit.SECONDS));
            assertEquals("alice", alice.resolvedData.getString("username"));
            var retryLogin = call("autoLogin");
            auth.autoLogin(retryLogin);
            assertTrue(loginStarted.await(5, TimeUnit.SECONDS));
            deadline.get().run();
            assertEquals("network", retryLogin.rejectionCode);
            expireNext.set(true);
            assertThrows(ResponseException.class, client::getTagsFavorite);
            assertEquals(List.of("alice", "alice"), accounts);

            if (outcome == AfterTimeout.LOG_OUT) {
                var logout = call("logout");
                auth.logout(logout);
                assertTrue(logout.resolvedData.getBoolean("success"));
            }
            releaseLogin.complete(null);
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            expireNext.set(true);
            if (outcome == AfterTimeout.NETWORK_FAILURE) {
                assertEquals("alice", settingsStore.getString("auth_username"));
                client.getTagsFavorite();
                assertEquals(List.of("alice", "alice", "alice"), accounts);
            } else {
                assertNull(settingsStore.getString("auth_username"));
                assertTrue(client.getCookies().isEmpty());
                assertThrows(ResponseException.class, client::getTagsFavorite);
                assertEquals(List.of("alice", "alice"), accounts);
                var state = call("checkLoginState");
                auth.checkLoginState(state);
                boolean aliceRemembered = outcome == AfterTimeout.LATE_SUCCESS;
                assertEquals(aliceRemembered, state.resolvedData.getBoolean("hasSavedCredentials"));
                if (aliceRemembered) {
                    var retry = call("autoLogin");
                    auth.autoLogin(retry);
                    assertTrue(retry.awaitCompletion(5, TimeUnit.SECONDS));
                    assertTrue(retry.resolvedData.getBoolean("success"));
                    assertEquals("alice", settingsStore.getString("auth_username"));
                    assertEquals(List.of("alice", "alice", "alice"), accounts);
                }
            }
            assertEquals(1, retryLogin.completionCount);
        } finally {
            releaseLogin.complete(null);
            executor.shutdownNow();
            timers.shutdownNow();
        }
    }

    private static String encryptLoginResponse(String username, String timestamp) {
        return encryptApiResponse("{\"username\":\"" + username + "\",\"s\":\"" + username + "\"}", timestamp);
    }

    private static String encryptApiResponse(String json, String timestamp) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(
                (timestamp + JmConstants.APP_DATA_SECRET).getBytes(StandardCharsets.UTF_8));
            var key = new StringBuilder();
            for (byte value : digest) key.append(String.format("%02x", value));
            var cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.toString().getBytes(StandardCharsets.UTF_8), "AES"));
            return android.util.Base64.encodeToString(cipher.doFinal(json.getBytes(StandardCharsets.UTF_8)),
                android.util.Base64.NO_WRAP);
        } catch (GeneralSecurityException error) {
            throw new AssertionError(error);
        }
    }

    @Test
    public void dailyCheckInRejectsInvalidArgumentsBeforeDispatch() {
        var missingId = call("doDailyCheckIn", "uid", "user-1");
        plugin.doDailyCheckIn(missingId);
        assertRejected(missingId, "签到活动 ID 无效", false);
        assertEquals("internal", missingId.rejectionCode);

        var invalidId = call("doDailyCheckIn", "uid", "user-1", "dailyId", 0);
        plugin.doDailyCheckIn(invalidId);
        assertRejected(invalidId, "签到活动 ID 无效", false);

        var blankUid = call("getDailyCheckInStatus", "uid", " ");
        plugin.getDailyCheckInStatus(blankUid);
        assertRejected(blankUid, "uid不能为空", false);
        assertEquals("internal", blankUid.rejectionCode);
    }

    @Test
    public void dailyCheckInFlattensRecordsAndPreservesNullableStatus() throws Exception {
        try (var session = new CheckInSession()) {
            session.login();
            var query = call("getDailyCheckInStatus", "uid", "user-1");
            plugin.getDailyCheckInStatus(query);
            assertTrue(query.awaitCompletion(5, TimeUnit.SECONDS));
            assertNull(query.rejectionMessage);
            assertEquals(1, query.completionCount);
            assertEquals(1, session.requests.size());
            Request request = session.requests.get(0);
            assertEquals("GET", request.method());
            assertEquals("user-1", request.url().queryParameter("user_id"));
            assertEquals(75, query.resolvedData.getInt("dailyId"));
            assertEquals("12月 圣诞月", query.resolvedData.getString("eventName"));
            JSONArray days = query.resolvedData.getJSONArray("days");
            assertEquals(3, days.length());
            assertEquals("01", days.getJSONObject(0).getString("date"));
            assertTrue(days.getJSONObject(0).getBoolean("signed"));
            assertEquals("02", days.getJSONObject(1).getString("date"));
            assertSame(JSONObject.NULL, days.getJSONObject(1).get("signed"));
            assertFalse(days.getJSONObject(1).has("bonus"));
            assertEquals("03", days.getJSONObject(2).getString("date"));
            assertFalse(days.getJSONObject(2).getBoolean("signed"));
        }
    }

    @Test
    public void dailyCheckInSubmitsOnlyForCurrentAccountAndKeepsNullRewards() throws Exception {
        try (var session = new CheckInSession()) {
            session.login();
            var wrongUser = call("doDailyCheckIn", "uid", "user-2", "dailyId", 75);
            plugin.doDailyCheckIn(wrongUser);
            assertTrue(wrongUser.awaitCompletion(5, TimeUnit.SECONDS));
            assertRejected(wrongUser, "登录账号已变化", true);
            assertEquals("cancelled", wrongUser.rejectionCode);
            assertTrue(session.requests.isEmpty());

            var submit = call("doDailyCheckIn", "uid", "user-1", "dailyId", 75);
            plugin.doDailyCheckIn(submit);
            assertTrue(submit.awaitCompletion(5, TimeUnit.SECONDS));
            assertNull(submit.rejectionMessage);
            assertEquals(1, submit.completionCount);
            assertSame(JSONObject.NULL, submit.resolvedData.get("coin"));
            assertSame(JSONObject.NULL, submit.resolvedData.get("exp"));
            assertEquals(1, session.requests.size());
            Request request = session.requests.get(0);
            assertEquals("POST", request.method());
            assertEquals("/daily_chk", request.url().encodedPath());
            FormBody form = (FormBody) request.body();
            JSONObject fields = new JSONObject();
            for (int i = 0; i < form.size(); i++) fields.put(form.name(i), form.value(i));
            assertEquals("user-1", fields.getString("user_id"));
            assertEquals("75", fields.getString("daily_id"));

            var logout = call("logout");
            plugin.logout(logout);
            assertTrue(logout.awaitCompletion(5, TimeUnit.SECONDS));
            assertNull(logout.rejectionMessage);
            var loggedOut = call("doDailyCheckIn", "uid", "user-1", "dailyId", 75);
            plugin.doDailyCheckIn(loggedOut);
            assertTrue(loggedOut.awaitCompletion(5, TimeUnit.SECONDS));
            assertRejected(loggedOut, "请先登录", true);
            assertEquals("permission-denied", loggedOut.rejectionCode);
            assertEquals(1, session.requests.size());
        }
    }

    @Test
    public void dailyCheckInReturnsCoinAndExperienceSeparately() throws Exception {
        try (var session = new CheckInSession()) {
            session.login();
            session.receipt = "Jcoin:70 EXP:35";
            var submit = call("doDailyCheckIn", "uid", "user-1", "dailyId", 75);
            plugin.doDailyCheckIn(submit);
            assertTrue(submit.awaitCompletion(5, TimeUnit.SECONDS));
            assertNull(submit.rejectionMessage);
            assertEquals(70, submit.resolvedData.getInt("coin"));
            assertEquals(35, submit.resolvedData.getInt("exp"));
        }
    }

    @Test
    public void logoutCancelsQueuedDailyCheckInBeforeItReachesJm() throws Exception {
        try (var session = new CheckInSession()) {
            session.login();
            // 单线程队列中，先让前一个任务占住执行器，确保签到排在退出操作之前入队。
            var release = new CompletableFuture<Void>();
            session.executor.execute(release::join);
            var pending = call("doDailyCheckIn", "uid", "user-1", "dailyId", 75);
            try {
                plugin.doDailyCheckIn(pending);
                var logout = call("logout");
                plugin.logout(logout);
                assertTrue(logout.awaitCompletion(5, TimeUnit.SECONDS));
                assertNull(logout.rejectionMessage);
            } finally {
                release.complete(null);
            }
            assertTrue(pending.awaitCompletion(5, TimeUnit.SECONDS));
            assertRejected(pending, "认证状态已变化", true);
            assertEquals("cancelled", pending.rejectionCode);
            assertTrue(session.requests.isEmpty());
        }
    }

    /** 只在 HTTP 边界提供本地响应，保留插件、会话校验、JM 解析和 JSON 转换。 */
    private final class CheckInSession implements AutoCloseable {
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final ScheduledExecutorService timers = Executors.newSingleThreadScheduledExecutor();
        private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
        private final JmApiClient client;
        private String receipt = "签到成功";

        CheckInSession() throws Exception {
            var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
            var http = new OkHttpClient.Builder().cookieJar(new JavaNetCookieJar(cookies))
                .addInterceptor(chain -> {
                    Request request = chain.request();
                    String json = switch (request.url().encodedPath()) {
                        case "/login" -> "{\"uid\":\"user-1\",\"username\":\"alice\",\"s\":\"alice\"}";
                        case "/logout" -> "{}";
                        case "/daily" -> {
                            requests.add(request);
                            yield """
                                {"daily_id":75,"event_name":"12月 圣诞月","record":[
                                    [{"date":"01","signed":true,"bonus":false}],
                                    [{"date":"02","signed":null,"bonus":true},{"date":"03","signed":false}]
                                ]}
                                """;
                        }
                        case "/daily_chk" -> {
                            requests.add(request);
                            yield "{\"msg\":\"" + receipt + "\"}";
                        }
                        default -> throw new IOException("未预期的测试请求：" + request.url().encodedPath());
                    };
                    String timestamp = request.header("tokenparam").split(",")[0];
                    String data = encryptApiResponse(json, timestamp);
                    return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .body(ResponseBody.create("{\"code\":200,\"data\":\"" + data + "\"}", null)).build();
                }).build();
            client = new JmApiClient(config, http, cookies, new JmDomainManager(List.of("a.test")));
            manageTestClient(client, http, "a.test");
            injectAuthHandler(plugin, new AuthPluginHandler(context, new ApiService(client, executor, timers),
                client::getCookies, callSession));
        }

        void login() throws Exception {
            var login = call("login", "username", "alice", "password", "test", "rememberMe", false);
            plugin.login(login);
            assertTrue(login.awaitCompletion(5, TimeUnit.SECONDS));
            assertNull(login.rejectionMessage);
            assertEquals("user-1", login.resolvedData.getString("uid"));
        }

        @Override
        public void close() {
            executor.shutdownNow();
            timers.shutdownNow();
            client.close();
        }
    }

    @Test
    public void requiredInputsAndMissingCredentialsRejectBeforeKeepAlive() throws Exception {
        RecordingPluginCall login = call("login");
        plugin.login(login);
        assertRejected(login, "username and password are required", false);

        RecordingPluginCall profile = call("getUserProfile");
        plugin.getUserProfile(profile);
        assertRejected(profile, "uid is required", false);

        RecordingPluginCall autoLogin = call("autoLogin");
        plugin.autoLogin(autoLogin);
        assertRejected(autoLogin, "自动登录失败：无保存的凭据", false);

        RecordingPluginCall state = call("checkLoginState");
        plugin.checkLoginState(state);
        assertFalse(state.resolvedData.getBoolean("loggedIn"));
        assertEquals(1, state.completionCount);
        assertFalse(state.isKeptAlive());

        RecordingPluginCall validProfile = call("getUserProfile", "uid", "user-1");
        plugin.getUserProfile(validProfile);
        assertEquals("getUserProfile", apiService.method);
        assertEquals(Collections.singletonList("user-1"), apiService.arguments);
        assertTrue(validProfile.isKeptAlive());
        assertEquals(1, validProfile.completionCount);
    }

    @Test
    public void loginPersistsStateAndLogoutClearsIt() throws Exception {
        JSONObject userInfo = new JSONObject();
        userInfo.put("username", "alice");
        userInfo.put("uid", "1");
        apiService.succeedWith(userInfo);

        RecordingPluginCall login = call(
            "login", "username", "alice", "password", "secret");
        plugin.login(login);

        assertEquals("alice", login.resolvedData.getString("username"));
        assertTrue(login.isKeptAlive());
        assertEquals("alice", settingsStore.getString("auth_username"));
        assertEquals(userInfo.toString(), settingsStore.getString("auth_user_info_json"));
        JSONArray cookies = new JSONArray(settingsStore.getString("auth_cookies_json"));
        assertEquals(1, cookies.length());
        assertEquals("session", cookies.getJSONObject(0).getString("name"));
        assertEquals("token", cookies.getJSONObject(0).getString("value"));
        assertEquals("alice", credentialStore.getUsername());
        assertEquals("secret", credentialStore.getPassword());

        RecordingPluginCall state = call("checkLoginState");
        plugin.checkLoginState(state);
        assertTrue(state.resolvedData.getBoolean("loggedIn"));
        assertTrue(state.resolvedData.getBoolean("hasSavedCredentials"));
        assertEquals("alice", state.resolvedData.getString("username"));
        assertEquals("1", state.resolvedData.getJSONObject("userInfo").getString("uid"));
        assertFalse(state.isKeptAlive());

        apiService.succeedWith(new JSONObject().put("success", true));
        RecordingPluginCall logout = call("logout");
        plugin.logout(logout);

        assertTrue(logout.resolvedData.getBoolean("success"));
        assertTrue(logout.isKeptAlive());
        assertNull(settingsStore.getString("auth_cookies_json"));
        assertNull(settingsStore.getString("auth_username"));
        assertNull(settingsStore.getString("auth_user_info_json"));
        assertNull(credentialStore.getUsername());
        assertNull(credentialStore.getPassword());
    }

    @Test
    public void uncheckedRememberMeClearsOldCredentialsAfterSuccessfulLogin() throws Exception {
        credentialStore.save("old-account", "old-secret");
        apiService.succeedWith(new JSONObject().put("username", "alice").put("uid", "1"));
        RecordingPluginCall login = call(
            "login", "username", "alice", "password", "secret", "rememberMe", false);

        plugin.login(login);

        assertEquals("alice", login.resolvedData.getString("username"));
        RecordingPluginCall state = call("checkLoginState");
        plugin.checkLoginState(state);
        assertFalse(state.resolvedData.getBoolean("hasSavedCredentials"));
        assertNull(credentialStore.getUsername());
        assertNull(credentialStore.getPassword());
        assertEquals("alice", settingsStore.getString("auth_username"));
    }

    @Test
    public void failedCredentialDeletionStillClearsIdentityAndQueuesLogout() throws Exception {
        saveCurrentAuthState();
        Field prefs = CredentialStore.class.getDeclaredField("prefs");
        prefs.setAccessible(true);
        Object original = prefs.get(credentialStore);
        apiService.autoComplete = false;
        try {
            prefs.set(credentialStore, java.lang.reflect.Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("edit")) throw new IllegalStateException("credential clear failed");
                    return method.invoke(original, arguments);
                }));
            var logout = call("logout");
            plugin.logout(logout);
            assertRejected(logout, "credential clear failed", true);
            assertEquals("logout", apiService.method);
            var state = call("checkLoginState");
            plugin.checkLoginState(state);
            assertFalse(state.resolvedData.getBoolean("loggedIn"));
            assertNull(settingsStore.getString("auth_cookies_json"));
            assertEquals("current", credentialStore.getUsername());
            apiService.completeSuccess();
            assertEquals(1, logout.completionCount);
        } finally {
            prefs.set(credentialStore, original);
        }
    }

    @Test
    public void failedRemoteLogoutStillClearsCredentialsAndDisablesAutoLogin() {
        saveCurrentAuthState();
        apiService.failWith("network unavailable", new IOException("network unavailable"));
        RecordingPluginCall logout = call("logout");

        plugin.logout(logout);

        assertTrue(logout.resolvedData.optBoolean("success"));
        assertEquals(1, logout.completionCount);
        assertTrue(logout.isKeptAlive());
        assertAuthStateCleared();

        RecordingPluginCall autoLogin = call("autoLogin");
        plugin.autoLogin(autoLogin);
        assertRejected(autoLogin, "自动登录失败：无保存的凭据", false);
    }

    @Test
    public void damagedUserInfoIsTreatedAsLoggedOutAndCleared() throws Exception {
        settingsStore.putString("auth_cookies_json", "[]");
        settingsStore.putString("auth_username", "alice");
        settingsStore.putString("auth_user_info_json", "not-json");
        RecordingPluginCall call = call("checkLoginState");

        plugin.checkLoginState(call);

        assertFalse(call.resolvedData.getBoolean("loggedIn"));
        assertNull(settingsStore.getString("auth_cookies_json"));
        assertNull(settingsStore.getString("auth_username"));
        assertNull(settingsStore.getString("auth_user_info_json"));
        assertFalse(call.isKeptAlive());
    }

    @Test
    public void clearAuthStateDoesNotDeleteEncryptedCredentials() {
        settingsStore.putString("auth_cookies_json", "[]");
        settingsStore.putString("auth_username", "alice");
        settingsStore.putString("auth_user_info_json", "{}");
        settingsStore.putString("unrelated", "value");
        credentialStore.save("alice", "secret");

        authHandler.clearAuthState(settingsStore);

        assertNull(settingsStore.getString("auth_cookies_json"));
        assertNull(settingsStore.getString("auth_username"));
        assertNull(settingsStore.getString("auth_user_info_json"));
        assertEquals("value", settingsStore.getString("unrelated"));
        assertEquals("alice", credentialStore.getUsername());
        assertEquals("secret", credentialStore.getPassword());
    }

    @Test
    public void autoLoginPersistsSuccessAndAppliesCredentialFailurePolicy() throws Exception {
        credentialStore.save("alice", "secret");
        JSONObject userInfo = new JSONObject();
        userInfo.put("username", "alice");
        userInfo.put("uid", "1");
        apiService.succeedWith(userInfo);
        RecordingPluginCall success = call("autoLogin");

        plugin.autoLogin(success);

        assertTrue(success.resolvedData.getBoolean("success"));
        assertEquals("alice",
            success.resolvedData.getJSONObject("userInfo").getString("username"));
        assertTrue(success.isKeptAlive());
        assertEquals("alice", settingsStore.getString("auth_username"));

        credentialStore.save("alice", "secret");
        apiService.failWith("network unavailable", new IOException("network unavailable"));
        RecordingPluginCall networkFailure = call("autoLogin");
        plugin.autoLogin(networkFailure);
        assertRejected(networkFailure, "network unavailable", true);
        assertEquals("network", networkFailure.rejectionCode);
        assertEquals("alice", credentialStore.getUsername());

        apiService.failWith("unauthorized", new ResponseException("unauthorized", 401));
        RecordingPluginCall authFailure = call("autoLogin");
        plugin.autoLogin(authFailure);
        assertRejected(authFailure, "自动登录失败：凭据无效或已过期", true);
        assertEquals("permission-denied", authFailure.rejectionCode);
        assertEquals("alice", credentialStore.getUsername());
        assertEquals("secret", credentialStore.getPassword());

        credentialStore.save("alice", "secret");
        apiService.failWith(
            "service unavailable", new ResponseException("service unavailable", 503));
        RecordingPluginCall serverFailure = call("autoLogin");
        plugin.autoLogin(serverFailure);
        assertRejected(serverFailure, "service unavailable", true);
        assertEquals("network", serverFailure.rejectionCode);
        assertEquals("alice", credentialStore.getUsername());

        credentialStore.save("alice", "secret");
        apiService.failWith(
            "invalid request", new ResponseException("invalid request", 400));
        RecordingPluginCall businessFailure = call("autoLogin");
        plugin.autoLogin(businessFailure);
        assertRejected(businessFailure, "invalid request", true);
        assertEquals("internal", businessFailure.rejectionCode);
        assertEquals("alice", credentialStore.getUsername());
    }

    @Test
    public void closedSessionSkipsLateLoginStateChanges() throws Exception {
        saveCurrentAuthState();
        apiService.autoComplete = false;
        apiService.succeedWith(new JSONObject()
            .put("username", "stale")
            .put("uid", "stale-user"));
        RecordingPluginCall login = call(
            "login", "username", "stale", "password", "stale-secret");

        plugin.login(login);
        callSession.close();
        apiService.completeSuccess();

        assertRejected(login, PluginCallSession.SESSION_ENDED_MESSAGE, false);
        assertCurrentAuthState();
    }

    @Test
    public void logoutCompletesLocallyBeforeLateRemoteCallback() throws Exception {
        saveCurrentAuthState();
        apiService.autoComplete = false;
        apiService.succeedWith(new JSONObject().put("success", true));
        RecordingPluginCall logout = call("logout");

        plugin.logout(logout);
        assertTrue(logout.resolvedData.getBoolean("success"));
        assertEquals(1, logout.completionCount);
        assertAuthStateCleared();
        callSession.close();
        apiService.completeSuccess();

        assertEquals(1, logout.completionCount);
        assertAuthStateCleared();
    }

    @Test
    public void closedSessionSkipsLateAutoLoginSuccessStateChanges() throws Exception {
        saveCurrentAuthState();
        apiService.autoComplete = false;
        apiService.succeedWith(new JSONObject()
            .put("username", "stale")
            .put("uid", "stale-user"));
        RecordingPluginCall autoLogin = call("autoLogin");

        plugin.autoLogin(autoLogin);
        callSession.close();
        apiService.completeSuccess();

        assertRejected(autoLogin, PluginCallSession.SESSION_ENDED_MESSAGE, false);
        assertCurrentAuthState();
    }

    @Test
    public void closedSessionSkipsLateAutoLoginCredentialClear() throws Exception {
        saveCurrentAuthState();
        apiService.autoComplete = false;
        apiService.failWith("unauthorized", new ResponseException("unauthorized", 401));
        RecordingPluginCall autoLogin = call("autoLogin");

        plugin.autoLogin(autoLogin);
        callSession.close();
        apiService.completeError();

        assertRejected(autoLogin, PluginCallSession.SESSION_ENDED_MESSAGE, false);
        assertCurrentAuthState();
    }

    @Test
    public void logoutPreventsPendingRouteCallbackFromSubmittingLogin() {
        saveCurrentAuthState();
        apiService.autoComplete = false;
        authHandler.reauthenticateAfterRouteChange();
        var routeLogout = apiService.pendingCallback;
        plugin.logout(call("logout"));
        var userLogout = apiService.pendingCallback;
        routeLogout.onSuccess(new JSONObject());
        assertSame(userLogout, apiService.pendingCallback);
        assertEquals("logout", apiService.method);
        assertAuthStateCleared();
    }

    @Test
    public void routeReauthenticationCannotRestoreStateAfterSessionInvalidation() throws Exception {
        credentialStore.save("current", "current-secret");
        apiService.autoComplete = false;

        authHandler.reauthenticateAfterRouteChange();
        apiService.completeSuccess();
        authHandler.invalidateSession();
        apiService.completeSuccess();

        assertNull(settingsStore.getString("auth_cookies_json"));
        assertNull(settingsStore.getString("auth_username"));
        assertNull(settingsStore.getString("auth_user_info_json"));
        assertEquals("current", credentialStore.getUsername());
        assertEquals("current-secret", credentialStore.getPassword());
    }

    private void saveCurrentAuthState() {
        settingsStore.putString("auth_cookies_json", "[]");
        settingsStore.putString("auth_username", "current");
        settingsStore.putString(
            "auth_user_info_json", "{\"username\":\"current\",\"uid\":\"current-user\"}");
        credentialStore.save("current", "current-secret");
    }

    private void assertCurrentAuthState() {
        assertEquals("[]", settingsStore.getString("auth_cookies_json"));
        assertEquals("current", settingsStore.getString("auth_username"));
        assertEquals("{\"username\":\"current\",\"uid\":\"current-user\"}",
            settingsStore.getString("auth_user_info_json"));
        assertEquals("current", credentialStore.getUsername());
        assertEquals("current-secret", credentialStore.getPassword());
    }

    private void assertAuthStateCleared() {
        assertNull(settingsStore.getString("auth_cookies_json"));
        assertNull(settingsStore.getString("auth_username"));
        assertNull(settingsStore.getString("auth_user_info_json"));
        assertNull(credentialStore.getUsername());
        assertNull(credentialStore.getPassword());
    }

    private static void assertRejected(RecordingPluginCall call, String message,
                                       boolean keptAlive) {
        assertEquals(message, call.rejectionMessage);
        assertEquals(1, call.completionCount);
        assertEquals(keptAlive, call.isKeptAlive());
    }

    private static RecordingPluginCall call(String methodName, Object... entries) {
        JSObject data = new JSObject();
        for (int index = 0; index < entries.length; index += 2) {
            data.put((String) entries[index], entries[index + 1]);
        }
        return new RecordingPluginCall(methodName, data);
    }

    private static void injectAuthHandler(JmcomicPlugin plugin,
                                          AuthPluginHandler handler) throws Exception {
        Field field = JmcomicPlugin.class.getDeclaredField("authHandler");
        field.setAccessible(true);
        field.set(plugin, handler);
    }

    private static void resetSingleton(Class<?> type, String fieldName) throws Exception {
        Field field = type.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(null, null);
    }

    private static final class ContextPlugin extends JmcomicPlugin {

        private final Context context;

        private ContextPlugin(Context context) {
            this.context = context;
        }

        @Override
        public Context getContext() {
            return context;
        }
    }
}
