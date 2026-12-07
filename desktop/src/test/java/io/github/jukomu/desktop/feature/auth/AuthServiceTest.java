package io.github.jukomu.desktop.feature.auth;

import io.github.jukomu.desktop.bridge.ApiException;
import io.github.jukomu.jmcomic.api.client.JmClient;
import io.github.jukomu.jmcomic.api.exception.NetworkException;
import io.github.jukomu.jmcomic.api.exception.ResponseException;
import io.github.jukomu.jmcomic.api.model.JmUserInfo;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {
    @Test
    void routeRecoveryCannotUseAliceCredentialsWhileBobIsSigningIn() throws Exception {
        var accounts = new ArrayList<String>();
        var cookie = new AtomicReference<String>();
        var requestCookie = new AtomicReference<String>();
        var bobStarted = new CountDownLatch(1);
        var releaseBob = new CountDownLatch(1);
        var jm = (JmClient) Proxy.newProxyInstance(JmClient.class.getClassLoader(),
            new Class<?>[]{JmClient.class}, (proxy, method, args) -> switch (method.getName()) {
                case "login" -> {
                    String username = (String) args[0];
                    accounts.add(username);
                    if (username.equals("offline")) throw new NetworkException("network unavailable");
                    if (username.equals("bob")) {
                        bobStarted.countDown();
                        assertTrue(releaseBob.await(5, TimeUnit.SECONDS));
                    }
                    cookie.set("AVS=" + username);
                    yield userInfo(username);
                }
                case "getAlbum" -> {
                    requestCookie.set(cookie.get());
                    yield null;
                }
                default -> throw new AssertionError(method.getName());
            });
        var service = new AuthService(jm, new MemoryCredentialStore(true));
        service.login("alice", "first");
        var bob = CompletableFuture.supplyAsync(() -> service.login("bob", "second"));
        try {
            assertTrue(bobStarted.await(5, TimeUnit.SECONDS));
            assertEquals("cancelled", assertThrows(ApiException.class, service::restoreReadingSession).code());
        } finally {
            releaseBob.countDown();
        }
        assertEquals("bob", bob.get(5, TimeUnit.SECONDS).username());
        assertEquals(List.of("alice", "bob"), accounts);
        service.restoreReadingSession();
        jm.getAlbum("42");
        assertEquals(List.of("alice", "bob", "bob"), accounts);
        assertEquals("AVS=bob", requestCookie.get());
        assertEquals("bob", service.state().username());
        assertEquals("network", assertThrows(ApiException.class, () -> service.login("offline", "third")).code());
        service.restoreReadingSession();
        jm.getAlbum("42");
        assertEquals(List.of("alice", "bob", "bob", "offline", "bob"), accounts);
        assertEquals("AVS=bob", requestCookie.get());
    }

    @Test
    void restoresSessionFromSavedCredentialsAfterRestart() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        AuthService firstProcess = new AuthService(client(null), credentials);
        firstProcess.login("alice", "secret", true);

        AuthService restartedProcess = new AuthService(client(null), credentials);

        assertFalse(restartedProcess.state().loggedIn());
        assertTrue(restartedProcess.state().hasSavedCredentials());
        assertTrue(restartedProcess.autoLogin().success());
        assertTrue(restartedProcess.state().loggedIn());
        assertEquals("alice", restartedProcess.state().username());
    }

    @Test
    void reusesInMemoryCredentialsWithoutReloadingSecureStorage() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        credentials.save("alice", "secret");
        AuthService service = new AuthService(client(null), credentials);

        assertTrue(service.autoLogin().success());
        assertTrue(service.autoLogin().success());

        assertEquals(1, credentials.loadCalls());
    }

    @Test
    void reportsUnknownCredentialStateWhenSecureStorageReadFails() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(
                true, new IllegalStateException("secure storage unavailable"));
        AuthService service = new AuthService(client(null), credentials);

        assertNull(service.state().hasSavedCredentials());
        assertNull(service.state().hasSavedCredentials());
        assertEquals(1, credentials.loadCalls());
    }

    @Test
    void keepsManualLoginAvailableWhenSecureStorageIsUnavailable() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(false);
        AuthService service = new AuthService(client(null), credentials);

        assertEquals("alice", service.login("alice", "secret", true).username());
        assertTrue(service.autoLogin().success());
        assertNull(credentials.loadDirectly());
    }

    @Test
    void uncheckedRememberMeClearsOldCredentialsAfterSuccessfulLogin() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        credentials.save("old-account", "old-secret");
        AuthService service = new AuthService(client(null), credentials);

        assertEquals("alice", service.login("alice", "secret", false).username());

        assertTrue(service.state().loggedIn());
        assertFalse(service.state().hasSavedCredentials());
        assertNull(credentials.loadDirectly());
    }

    @Test
    void failedCredentialClearRevokesSdkSessionBeforeReturning() {
        var credentials = new MemoryCredentialStore(true);
        var sdkLoggedIn = new AtomicBoolean();
        var logoutFailure = new NetworkException("remote logout failed");
        var jm = client(null, logoutFailure, () -> sdkLoggedIn.set(false), () -> sdkLoggedIn.set(true));
        var service = new AuthService(jm, credentials);
        service.login("alice", "first");
        credentials.failClear = true;

        var failure = assertThrows(ApiException.class, () -> service.login("bob", "second", false));

        assertEquals("unavailable", failure.code());
        assertEquals("未勾选自动登录时无法清除旧凭据", failure.getMessage());
        assertEquals(List.of(logoutFailure), List.of(failure.getSuppressed()));
        assertFalse(sdkLoggedIn.get());
        assertFalse(service.state().loggedIn());
        assertEquals("alice", credentials.loadDirectly().username());
    }

    @Test
    void clearsOnlyConfirmedInvalidCredentials() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        credentials.save("alice", "secret");

        AuthService networkFailure = new AuthService(
                client(new NetworkException("network unavailable")), credentials);
        ApiException network = assertThrows(ApiException.class, networkFailure::autoLogin);
        assertEquals("network", network.code());
        assertEquals("alice", credentials.loadDirectly().username());

        AuthService authFailure = new AuthService(
                client(new ResponseException("unauthorized", 401)), credentials);
        ApiException denied = assertThrows(ApiException.class, authFailure::autoLogin);
        assertEquals("permission-denied", denied.code());
        assertEquals("alice", credentials.loadDirectly().username());

        credentials.save("alice", "secret");
        AuthService serverFailure = new AuthService(
                client(new ResponseException("service unavailable", 503)), credentials);
        ApiException unavailable = assertThrows(ApiException.class, serverFailure::autoLogin);
        assertEquals("network", unavailable.code());
        assertEquals("alice", credentials.loadDirectly().username());

        AuthService businessFailure = new AuthService(
                client(new ResponseException("invalid request", 400)), credentials);
        ApiException business = assertThrows(ApiException.class, businessFailure::autoLogin);
        assertEquals("internal", business.code());
        assertEquals(400, business.status());
        assertEquals("alice", credentials.loadDirectly().username());
    }

    @Test
    void failedManualLoginKeepsApplicationCredentials() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        credentials.save("alice", "secret");
        AuthService service = new AuthService(
                client(new ResponseException("unauthorized", 401)), credentials);

        assertThrows(ApiException.class, () -> service.login("alice", "wrong", true));
        assertEquals("alice", credentials.loadDirectly().username());
        assertEquals("secret", credentials.loadDirectly().password());
    }

    @Test
    void logoutClearsSessionAndSavedCredentials() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        AuthService service = new AuthService(client(null), credentials);
        service.login("alice", "secret", true);

        service.logout();

        assertFalse(service.state().loggedIn());
        assertNull(credentials.loadDirectly());
    }

    @Test
    void logoutClearsSavedCredentialsWhenOnlineClientIsUnavailable() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        credentials.save("alice", "secret");
        AuthService service = new AuthService(() -> null, credentials);

        service.logout();

        assertNull(credentials.loadDirectly());
    }

    @Test
    void logoutClearsLocalStateWhenRemoteLogoutFails() {
        MemoryCredentialStore networkCredentials = new MemoryCredentialStore(true);
        AuthService networkFailure = new AuthService(
                client(null, new NetworkException("network unavailable")), networkCredentials);
        networkFailure.login("alice", "secret", true);

        networkFailure.logout();

        assertFalse(networkFailure.state().loggedIn());
        assertNull(networkCredentials.loadDirectly());

        MemoryCredentialStore responseCredentials = new MemoryCredentialStore(true);
        AuthService responseFailure = new AuthService(
                client(null, new ResponseException("logout rejected", 403)), responseCredentials);
        responseFailure.login("alice", "secret", true);

        responseFailure.logout();

        assertFalse(responseFailure.state().loggedIn());
        assertNull(responseCredentials.loadDirectly());
    }

    @Test
    void logoutReturnsBeforeRemoteRequestRuns() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        Queue<Runnable> remoteTasks = new ArrayDeque<>();
        AtomicBoolean remoteLogoutCalled = new AtomicBoolean();
        JmClient client = client(null, null, () -> remoteLogoutCalled.set(true));
        AuthService service = new AuthService(() -> client, credentials, remoteTasks::add);
        service.login("alice", "secret", true);

        service.logout();

        assertFalse(service.state().loggedIn());
        assertNull(credentials.loadDirectly());
        assertFalse(remoteLogoutCalled.get());
        assertEquals(1, remoteTasks.size());

        remoteTasks.remove().run();
        assertTrue(remoteLogoutCalled.get());
    }

    @Test
    void delayedRemoteLogoutDoesNotTerminateNewLoginSession() {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        Queue<Runnable> remoteTasks = new ArrayDeque<>();
        AtomicBoolean remoteLogoutCalled = new AtomicBoolean();
        JmClient client = client(null, null, () -> remoteLogoutCalled.set(true));
        AuthService service = new AuthService(() -> client, credentials, remoteTasks::add);
        service.login("alice", "old-secret", true);
        service.logout();

        service.login("bob", "new-secret", false);
        remoteTasks.remove().run();

        assertFalse(remoteLogoutCalled.get());
        assertTrue(service.state().loggedIn());
        assertEquals("bob", service.state().username());
        assertNull(credentials.loadDirectly());
    }

    @Test
    void logoutDuringRouteLoginClearsLateSessionBeforeRemoteLogoutRuns() throws Exception {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        credentials.save("alice", "secret");
        Queue<Runnable> remoteTasks = new ArrayDeque<>();
        var loginEntered = new CountDownLatch(1);
        var releaseLogin = new CountDownLatch(1);
        var session = new AtomicReference<String>();
        JmClient jm = client(null, null, () -> session.set(null), () -> {
            loginEntered.countDown();
            try {
                assertTrue(releaseLogin.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new AssertionError(error);
            }
            session.set("alice");
        });
        AuthService service = new AuthService(() -> jm, credentials, remoteTasks::add);
        var recovery = java.util.concurrent.CompletableFuture.supplyAsync(() ->
            assertThrows(ApiException.class, service::reauthenticateAfterRouteChange));
        try {
            assertTrue(loginEntered.await(5, TimeUnit.SECONDS));
            service.logout();
            assertFalse(service.state().loggedIn());
        } finally {
            releaseLogin.countDown();
        }
        assertEquals("cancelled", recovery.get(5, TimeUnit.SECONDS).code());
        assertNull(session.get());
        remoteTasks.remove().run();
        assertNull(session.get());
        assertFalse(service.state().loggedIn());
        assertNull(credentials.loadDirectly());
    }

    @Test
    void logoutAfterSdkLoginBeforePublicationRevokesCookie() throws Exception {
        var credentials = new MemoryCredentialStore(true);
        var session = new AtomicReference<String>();
        var restoring = new AtomicBoolean();
        var recoveryThread = new AtomicReference<Thread>();
        var cookieWritten = new CountDownLatch(1);
        var releaseResponse = new CountDownLatch(1);
        var jm = client(null, null, () -> session.set(null), () -> {
            session.set("alice");
            if (!restoring.get()) return;
            recoveryThread.set(Thread.currentThread());
            cookieWritten.countDown();
            try {
                assertTrue(releaseResponse.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new AssertionError(error);
            }
        });
        Queue<Runnable> remoteTasks = new ArrayDeque<>();
        var service = new AuthService(() -> jm, credentials, remoteTasks::add);
        service.login("alice", "secret");
        restoring.set(true);
        var recovery = CompletableFuture.supplyAsync(() ->
            assertThrows(ApiException.class, service::restoreReadingSession));
        try {
            assertTrue(cookieWritten.await(5, TimeUnit.SECONDS));
            synchronized (service) {
                releaseResponse.countDown();
                // 等恢复线程返回 SDK 并等待提交锁，再让退出先取得新代次。
                var threads = java.lang.management.ManagementFactory.getThreadMXBean();
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (threads.getThreadInfo(recoveryThread.get().threadId()).getLockOwnerId()
                    != Thread.currentThread().threadId()) {
                    assertTrue(System.nanoTime() < until, "恢复线程未等待认证状态提交");
                    Thread.sleep(1);
                }
                service.logout();
            }
            assertEquals("cancelled", recovery.get(5, TimeUnit.SECONDS).code());
            assertNull(session.get());
            assertFalse(service.state().loggedIn());
            assertEquals(1, remoteTasks.size());
        } finally {
            releaseResponse.countDown();
        }
    }

    @Test
    void logoutInvalidatesAutoLoginBeforeCredentialsAreLoaded() throws Exception {
        MemoryCredentialStore credentials = new MemoryCredentialStore(true);
        credentials.save("alice", "secret");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch releaseLogin = new CountDownLatch(1);
        AuthService service = new AuthService(client(null, null, () -> {}, () -> {
            try {
                assertTrue(releaseLogin.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
        }), credentials);
        credentials.blockNextLoad();

        Thread autoLogin = new Thread(() -> {
            try {
                service.autoLogin();
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        autoLogin.start();
        assertTrue(credentials.loadEntered.await(5, TimeUnit.SECONDS));

        Thread logout = new Thread(service::logout);
        logout.start();
        credentials.releaseLoad.countDown();
        long logoutDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (credentials.loadDirectly() != null && System.nanoTime() < logoutDeadline) {
            Thread.sleep(10);
        }
        assertNull(credentials.loadDirectly());
        releaseLogin.countDown();

        autoLogin.join(5000);
        logout.join(5000);
        assertTrue(failure.get() instanceof ApiException);
        assertEquals("cancelled", ((ApiException) failure.get()).code());
        assertFalse(service.state().loggedIn());
        assertNull(credentials.loadDirectly());
    }

    private static JmClient client(RuntimeException loginFailure) {
        return client(loginFailure, null);
    }

    private static JmClient client(RuntimeException loginFailure, RuntimeException logoutFailure) {
        return client(loginFailure, logoutFailure, () -> {
        }, () -> {
        });
    }

    private static JmClient client(
            RuntimeException loginFailure,
            RuntimeException logoutFailure,
            Runnable logoutAction
    ) {
        return client(loginFailure, logoutFailure, logoutAction, () -> {
        });
    }

    private static JmClient client(
            RuntimeException loginFailure,
            RuntimeException logoutFailure,
            Runnable logoutAction,
            Runnable loginAction
    ) {
        return (JmClient) Proxy.newProxyInstance(
                JmClient.class.getClassLoader(),
                new Class<?>[]{JmClient.class},
                (proxy, method, arguments) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> "AuthTestJmClient";
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == arguments[0];
                            default -> throw new AssertionError(method.getName());
                        };
                    }
                    return switch (method.getName()) {
                        case "login" -> {
                            loginAction.run();
                            if (loginFailure != null) throw loginFailure;
                            yield userInfo((String) arguments[0]);
                        }
                        case "logout" -> {
                            logoutAction.run();
                            if (logoutFailure != null) throw logoutFailure;
                            yield null;
                        }
                        default -> throw new AssertionError("未预期的客户端调用: " + method.getName());
                    };
                }
        );
    }

    private static JmUserInfo userInfo(String username) {
        return new JmUserInfo(
                "user-1", username, "alice@example.invalid", true, "avatar.jpg", "Alice",
                "", "", 10, 2, 3, "Level 3", 100, 50, 0.5, 100);
    }

    private static final class MemoryCredentialStore implements CredentialStore {
        private final boolean available;
        private final RuntimeException loadFailure;
        private boolean failClear;
        private LoginCredentials credentials;
        private int loadCalls;
        private CountDownLatch loadEntered;
        private CountDownLatch releaseLoad;

        private MemoryCredentialStore(boolean available) {
            this(available, null);
        }

        private MemoryCredentialStore(boolean available, RuntimeException loadFailure) {
            this.available = available;
            this.loadFailure = loadFailure;
        }

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public LoginCredentials load() {
            loadCalls++;
            if (!available) throw new IllegalStateException("unavailable");
            if (loadFailure != null) throw loadFailure;
            LoginCredentials loaded = credentials;
            CountDownLatch entered = loadEntered;
            CountDownLatch release = releaseLoad;
            if (entered != null && release != null) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("凭据加载未及时释放");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
            return loaded;
        }

        private void blockNextLoad() {
            loadEntered = new CountDownLatch(1);
            releaseLoad = new CountDownLatch(1);
        }

        @Override
        public void save(String username, String password) {
            if (!available) throw new IllegalStateException("unavailable");
            credentials = new LoginCredentials(username, password);
        }

        @Override
        public void clear() {
            if (!available) throw new IllegalStateException("unavailable");
            if (failClear) throw new IllegalStateException("secure storage clear failed");
            credentials = null;
        }

        private LoginCredentials loadDirectly() {
            return credentials;
        }

        private int loadCalls() {
            return loadCalls;
        }
    }
}
