package io.github.jukomu.bridge;

import android.content.Context;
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
import okhttp3.Cookie;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.JavaNetCookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.*;

public class AuthPluginContractInstrumentedTest {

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
    public void routeRecoveryCannotUseAliceCredentialsWhileBobIsSigningIn() throws Exception {
        var accounts = new ArrayList<String>();
        var bobStarted = new CountDownLatch(1);
        var releaseBob = new CountDownLatch(1);
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var jar = new JavaNetCookieJar(cookies);
        var http = new OkHttpClient.Builder().cookieJar(jar).addInterceptor(chain -> {
            var request = chain.request();
            assertEquals("/login", request.url().encodedPath());
            String username = ((FormBody) request.body()).value(0);
            accounts.add(username);
            if ("offline".equals(username)) throw new IOException("network unavailable");
            if ("bob".equals(username)) {
                bobStarted.countDown();
                try {
                    assertTrue(releaseBob.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            String timestamp = request.header("tokenparam").split(",")[0];
            String data = encryptLoginResponse(username, timestamp);
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(ResponseBody.create("{\"code\":200,\"data\":\"" + data + "\"}", null)).build();
        }).build();
        var executor = Executors.newSingleThreadExecutor();
        var timers = Executors.newSingleThreadScheduledExecutor();
        var domain = "b.test";
        try (var client = new JmApiClient(new JmConfiguration.Builder().build(), http, cookies,
            new JmDomainManager(List.of(domain)))) {
            client.useDomain(domain);
            var auth = new AuthPluginHandler(context, new ApiService(client, executor, timers),
                client::getCookies, callSession);
            var alice = call("login", "username", "alice", "password", "first");
            auth.login(alice);
            assertTrue(alice.awaitCompletion(5, TimeUnit.SECONDS));
            assertEquals("alice", alice.resolvedData.getString("username"));
            var bob = call("login", "username", "bob", "password", "second");
            auth.login(bob);
            try {
                assertTrue(bobStarted.await(5, TimeUnit.SECONDS));
                assertThrows(IllegalStateException.class, auth::restoreReadingSession);
            } finally {
                releaseBob.countDown();
            }
            assertTrue(bob.awaitCompletion(5, TimeUnit.SECONDS));
            assertEquals("bob", bob.resolvedData.getString("username"));
            assertEquals(List.of("alice", "bob"), accounts);
            auth.restoreReadingSession();
            assertEquals(List.of("alice", "bob", "bob"), accounts);
            var next = jar.loadForRequest(HttpUrl.get("https://b.test/album"));
            assertTrue(next.stream().anyMatch(c -> c.name().equals("AVS") && c.value().equals("bob")));
            assertFalse(next.stream().anyMatch(c -> c.value().equals("alice")));
            assertEquals("bob", credentialStore.getUsername());
            var failed = call("login", "username", "offline", "password", "third");
            auth.login(failed);
            assertTrue(failed.awaitCompletion(5, TimeUnit.SECONDS));
            assertEquals("network", failed.rejectionCode);
            auth.restoreReadingSession();
            assertEquals(List.of("alice", "bob", "bob", "offline", "bob"), accounts);
            assertEquals("bob", settingsStore.getString("auth_username"));
        } finally {
            releaseBob.countDown();
            executor.shutdownNow();
            timers.shutdownNow();
        }
    }

    @Test
    public void rejectedReadingLoginRemovesSdkCookieBeforeReturning() throws Exception {
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var jar = new JavaNetCookieJar(cookies);
        var http = new OkHttpClient.Builder().cookieJar(jar).addInterceptor(chain -> {
            var request = chain.request();
            String timestamp = request.header("tokenparam").split(",")[0];
            String encrypted = encryptLoginResponse("alice", timestamp);
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(ResponseBody.create("{\"code\":200,\"data\":\"" + encrypted + "\"}", null)).build();
        }).build();
        try (var client = new JmApiClient(new JmConfiguration.Builder().build(), http, cookies,
            new JmDomainManager(List.of("b.test")))) {
            client.useDomain("b.test");
            var service = new ApiService(client, null, null);
            var album = HttpUrl.get("https://b.test/album");
            assertThrows(IllegalStateException.class, () -> service.restoreReadingLogin("alice", "first",
                () -> true, user -> {
                    assertTrue(jar.loadForRequest(album).stream().anyMatch(cookie -> cookie.value().equals("alice")));
                    return false;
                }));
            assertTrue(jar.loadForRequest(album).isEmpty());
        }
    }

    private static String encryptLoginResponse(String username, String timestamp) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(
                (timestamp + JmConstants.APP_DATA_SECRET).getBytes(StandardCharsets.UTF_8));
            var key = new StringBuilder();
            for (byte value : digest) key.append(String.format("%02x", value));
            var cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.toString().getBytes(StandardCharsets.UTF_8), "AES"));
            String json = "{\"username\":\"" + username + "\",\"s\":\"" + username + "\"}";
            return android.util.Base64.encodeToString(cipher.doFinal(json.getBytes(StandardCharsets.UTF_8)),
                android.util.Base64.NO_WRAP);
        } catch (GeneralSecurityException error) {
            throw new AssertionError(error);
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
