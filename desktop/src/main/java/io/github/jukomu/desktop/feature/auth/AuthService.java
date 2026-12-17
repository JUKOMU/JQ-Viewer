package io.github.jukomu.desktop.feature.auth;

import io.github.jukomu.desktop.bridge.ApiException;
import io.github.jukomu.desktop.bridge.model.SuccessResponse;
import io.github.jukomu.desktop.feature.auth.model.AutoLoginResponse;
import io.github.jukomu.desktop.feature.auth.model.DailyCheckInReceipt;
import io.github.jukomu.desktop.feature.auth.model.DailyCheckInStatusResponse;
import io.github.jukomu.desktop.feature.auth.model.LoginStateResponse;
import io.github.jukomu.desktop.feature.auth.model.UserInfoResponse;
import io.github.jukomu.desktop.feature.auth.model.UserProfileResponse;
import io.github.jukomu.desktop.feature.network.ReadingApiRoutes;
import io.github.jukomu.jmcomic.api.client.JmClient;
import io.github.jukomu.jmcomic.api.exception.NetworkException;
import io.github.jukomu.jmcomic.api.exception.ResponseException;
import io.github.jukomu.jmcomic.api.model.JmUserInfo;
import io.github.jukomu.jmcomic.api.model.JmUserProfile;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import static io.github.jukomu.desktop.util.TextUtils.text;

/**
 * 协调当前登录会话与操作系统安全凭据。
 */
public final class AuthService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AuthService.class);
    private final Supplier<JmClient> clientSupplier;
    private final CredentialStore credentials;
    private final Executor remoteLogoutExecutor;
    private final Object remoteAuthLock = new Object();
    // 受 remoteAuthLock 保护，后台注销只能清理退出之前建立的会话。
    private long successfulLoginGeneration;
    private volatile UserInfoResponse userInfo;
    private volatile LoginCredentials memoryCredentials;
    private volatile boolean credentialsLoaded;
    private volatile boolean credentialsReadFailed;
    private volatile long authGeneration;
    private ReadingApiRoutes readingRoutes;

    public AuthService(JmClient client, CredentialStore credentials) {
        this(() -> Objects.requireNonNull(client, "client"), credentials, Runnable::run);
    }

    public AuthService(Supplier<JmClient> clientSupplier, CredentialStore credentials) {
        this(clientSupplier, credentials, Runnable::run);
    }

    public AuthService(
        Supplier<JmClient> clientSupplier,
        CredentialStore credentials,
        Executor remoteLogoutExecutor
    ) {
        this.clientSupplier = Objects.requireNonNull(clientSupplier, "clientSupplier");
        this.credentials = Objects.requireNonNull(credentials, "credentials");
        this.remoteLogoutExecutor = Objects.requireNonNull(
            remoteLogoutExecutor, "remoteLogoutExecutor");
    }

    /**
     * 完成一次手动登录；rememberMe 只控制安全凭据，当前会话始终建立。
     */
    public UserInfoResponse login(String username, String password) {
        return login(username, password, true);
    }

    public UserInfoResponse login(String username, String password, boolean rememberMe) {
        long started = System.nanoTime();
        long expectedGeneration = nextAuthGeneration();
        UserInfoResponse result;
        try {
            result = remoteLogin(username, password, expectedGeneration, () -> {
                if (rememberMe) {
                    memoryCredentials = new LoginCredentials(username, password);
                    credentialsLoaded = true;
                    saveCredentials(username, password);
                } else {
                    clearCredentials("未勾选自动登录时无法清除旧凭据");
                    clearMemoryCredentials();
                }
            });
        } catch (NetworkException failure) {
            logFailure("login", "network", started, failure);
            throw ApiException.network(message(failure, "登录网络请求失败"));
        } catch (ResponseException failure) {
            logFailure("login", responseError(failure), started, failure);
            if (isAuthenticationFailure(failure) && expectedGeneration != authGeneration) {
                throw ApiException.cancelled("认证状态已变化");
            }
            throw mapResponseFailure(failure, "用户名或密码错误");
        }
        LOGGER.info("auth_request operation=login status=success elapsedMs={}", elapsedMs(started));
        return result;
    }

    /**
     * 立即清除本地会话与凭据，远端注销仅作为后台尽力操作。
     */
    public SuccessResponse logout() {
        long started = System.nanoTime();
        long logoutGeneration;
        ApiException credentialFailure = null;
        synchronized (this) {
            logoutGeneration = nextAuthGeneration();
            readingRoutes = null;
            userInfo = null;
            clearMemoryCredentials();
            try {
                clearCredentials("退出后无法清除自动登录凭据");
            } catch (ApiException failure) {
                credentialFailure = failure;
            }
        }
        // 凭据删除失败也须安排当前会话注销；释放认证锁后再提交后台任务。
        scheduleRemoteLogout(logoutGeneration);
        if (credentialFailure != null) throw credentialFailure;
        LOGGER.info("auth_request operation=logout status=success elapsedMs={}", elapsedMs(started));
        return SuccessResponse.ok();
    }

    /**
     * 自动登录失败只报告认证结果，不修改安全存储中的凭据。
     */
    public AutoLoginResponse autoLogin() {
        long started = System.nanoTime();
        long expectedGeneration = currentAuthGeneration();
        try {
            LoginCredentials saved = requireSavedCredentials();
            synchronized (this) {
                if (expectedGeneration != authGeneration) throw ApiException.cancelled("认证状态已变化");
                expectedGeneration = nextAuthGeneration();
            }
            AutoLoginResponse result = loginWithSavedCredentials(saved, expectedGeneration, true);
            LOGGER.info("auth_request operation=autoLogin status=success elapsedMs={}", elapsedMs(started));
            return result;
        } catch (ApiException failure) {
            logFailure("autoLogin", failure.code(), started, failure);
            throw failure;
        }
    }

    /**
     * 线路切换后只清理 JM 客户端的远端会话，再复用应用层凭据登录。
     * 应用层凭据不能因线路切换而清除。
     */
    public AutoLoginResponse reauthenticateAfterRouteChange() {
        long started = System.nanoTime();
        long expectedGeneration = nextAuthGeneration();
        userInfo = null;
        logoutClientQuietly();
        try {
            AutoLoginResponse result = loginWithSavedCredentials(requireSavedCredentials(), expectedGeneration, false);
            LOGGER.info("auth_request operation=reauthenticate status=success elapsedMs={}", elapsedMs(started));
            return result;
        } catch (RuntimeException failure) {
            LOGGER.warn("auth_request operation=reauthenticate status=failed error={} errorClass={} elapsedMs={}",
                errorCategory(failure), failure.getClass().getSimpleName(), elapsedMs(started));
            throw failure;
        }
    }

    private LoginCredentials requireSavedCredentials() {
        LoginCredentials saved = loadCredentialsOnce();
        if (saved == null || saved.username() == null || saved.username().isBlank()
            || saved.password() == null || saved.password().isEmpty()) {
            throw ApiException.notFound("没有保存的自动登录凭据");
        }
        return saved;
    }

    /**
     * 普通自动登录将过期的认证拒绝报告为取消，换线恢复保留服务端的拒绝原因。
     */
    private AutoLoginResponse loginWithSavedCredentials(LoginCredentials saved, long expectedGeneration,
                                                        boolean cancelStaleRejection) {
        try {
            UserInfoResponse result = remoteLogin(saved.username(), saved.password(), expectedGeneration,
                () -> memoryCredentials = saved);
            return new AutoLoginResponse(true, result);
        } catch (NetworkException failure) {
            throw ApiException.network(message(failure, "自动登录网络请求失败"));
        } catch (ResponseException failure) {
            boolean authenticationFailure = isAuthenticationFailure(failure);
            if (authenticationFailure && cancelStaleRejection && expectedGeneration != authGeneration) {
                throw ApiException.cancelled("认证状态已变化");
            }
            throw mapResponseFailure(
                failure,
                authenticationFailure ? "自动登录失败：凭据无效或已过期" : "自动登录失败");
        }
    }

    public LoginStateResponse state() {
        UserInfoResponse currentUserInfo = userInfo;
        return currentUserInfo == null
            ? new LoginStateResponse(false, null, null, hasSavedCredentials())
            : new LoginStateResponse(true, currentUserInfo.username(), currentUserInfo,
            hasSavedCredentials());
    }

    /**
     * 返回可用于自动登录的凭据状态；安全存储读取失败时返回 null 表示未知。
     */
    private Boolean hasSavedCredentials() {
        LoginCredentials saved = memoryCredentials;
        if (saved != null) {
            return saved.username() != null && !saved.username().isBlank()
                && saved.password() != null && !saved.password().isEmpty();
        }
        if (credentialsReadFailed) return null;
        if (saved == null && !credentialsLoaded && credentials.isAvailable()) {
            try {
                saved = loadCredentialsOnce();
            } catch (ApiException failure) {
                return null;
            }
        }
        return saved != null
            && saved.username() != null && !saved.username().isBlank()
            && saved.password() != null && !saved.password().isEmpty();
    }

    public UserProfileResponse profile(String uid) {
        long started = System.nanoTime();
        try {
            JmClient client = requireClient();
            ReadingApiRoutes.prepareForRequest(client);
            JmUserProfile profile = client.getUserProfile(uid);
            UserProfileResponse result = new UserProfileResponse(
                text(profile.username()),
                text(profile.email()),
                text(profile.nickname()),
                text(profile.birthday()),
                text(profile.city()),
                text(profile.country()),
                text(profile.occupation()),
                text(profile.aboutMe()),
                text(profile.website())
            );
            LOGGER.info("auth_request operation=profile status=success elapsedMs={}", elapsedMs(started));
            return result;
        } catch (RuntimeException failure) {
            LOGGER.warn("auth_request operation=profile status=failed error={} errorClass={} elapsedMs={}",
                errorCategory(failure), failure.getClass().getSimpleName(), elapsedMs(started));
            throw failure;
        }
    }

    /** 只传递月历所需的日号与三态记录，原始分组并不对应自然周。 */
    public DailyCheckInStatusResponse getDailyCheckInStatus(String uid) {
        return withCheckInSession(uid, (client, currentUid) -> {
            var status = client.getDailyCheckInStatus(currentUid);
            var days = status.record().stream().flatMap(List::stream)
                .map(day -> new DailyCheckInStatusResponse.Day(day.date(), day.signed()))
                .toList();
            return new DailyCheckInStatusResponse(status.dailyId(), status.eventName(), days);
        });
    }

    /** 以本次签到回执确认成功，月历可能稍后才更新。 */
    public DailyCheckInReceipt doDailyCheckIn(String uid, int dailyId) {
        return withCheckInSession(uid, (client, currentUid) -> {
            var result = client.doDailyCheckin(currentUid, dailyId);
            return new DailyCheckInReceipt(result.coin(), result.exp());
        });
    }

    /** 与远端登录、注销互斥，避免核对账号后 JM 客户端被切换到另一个用户。 */
    private <T> T withCheckInSession(String uid, BiFunction<JmClient, String, T> action) {
        synchronized (remoteAuthLock) {
            long generation = authGeneration;
            UserInfoResponse current = userInfo;
            if (current == null) throw ApiException.permissionDenied("请先登录");
            if (!current.uid().equals(uid)) throw ApiException.cancelled("登录账号已变化");
            JmClient client = requireClient();
            try {
                ReadingApiRoutes.prepareForRequest(client);
                if (generation != authGeneration) throw ApiException.cancelled("认证状态已变化");
                T result = action.apply(client, current.uid());
                if (generation != authGeneration) throw ApiException.cancelled("认证状态已变化");
                return result;
            } catch (NetworkException failure) {
                throw ApiException.network(message(failure, "签到网络请求失败"));
            } catch (ResponseException failure) {
                throw mapResponseFailure(failure, "签到请求失败");
            }
        }
    }

    private void saveCredentials(String username, String password) {
        if (!credentials.isAvailable()) return;
        try {
            credentials.save(username, password);
        } catch (RuntimeException failure) {
            LOGGER.warn("auth_credentials operation=save status=failed errorClass={}",
                failure.getClass().getSimpleName());
        }
    }

    private LoginCredentials loadCredentialsOnce() {
        if (credentialsLoaded) return memoryCredentials;
        synchronized (this) {
            if (credentialsLoaded) return memoryCredentials;
            if (!credentials.isAvailable()) {
                throw ApiException.unavailable("操作系统安全凭据存储不可用，无法自动登录");
            }
            try {
                LoginCredentials loaded = credentials.load();
                memoryCredentials = loaded;
                credentialsLoaded = true;
                return loaded;
            } catch (RuntimeException failure) {
                credentialsReadFailed = true;
                throw ApiException.unavailable("无法读取操作系统安全凭据，自动登录不可用");
            }
        }
    }

    private long nextAuthGeneration() {
        synchronized (this) {
            if (readingRoutes != null) readingRoutes.closeBinding();
            return ++authGeneration;
        }
    }

    private long currentAuthGeneration() {
        synchronized (this) {
            return authGeneration;
        }
    }

    private void clearMemoryCredentials() {
        // 关闭记住我或登出时，内存凭据必须与安全存储同时失效。
        memoryCredentials = null;
        credentialsLoaded = true;
        credentialsReadFailed = false;
    }

    private void clearCredentialsQuietly() {
        if (!credentials.isAvailable()) return;
        try {
            credentials.clear();
        } catch (RuntimeException failure) {
            LOGGER.warn("auth_credentials operation=clear status=failed errorClass={}",
                failure.getClass().getSimpleName());
        }
    }

    private void logoutClientQuietly() {
        try {
            JmClient client = clientSupplier.get();
            if (client != null) client.logout();
        } catch (RuntimeException failure) {
            LOGGER.warn("auth_request operation=remoteLogout status=failed errorClass={}",
                failure.getClass().getSimpleName());
        }
    }

    private void clearCredentials(String failureMessage) {
        if (!credentials.isAvailable()) return;
        try {
            credentials.clear();
        } catch (RuntimeException failure) {
            throw ApiException.unavailable(failureMessage);
        }
    }

    private void scheduleRemoteLogout(long logoutGeneration) {
        JmClient client;
        try {
            client = clientSupplier.get();
        } catch (RuntimeException failure) {
            LOGGER.warn("auth_request operation=remoteLogout status=client_unavailable errorClass={}",
                failure.getClass().getSimpleName());
            return;
        }
        if (client == null) return;

        try {
            remoteLogoutExecutor.execute(() -> {
                synchronized (remoteAuthLock) {
                    if (successfulLoginGeneration > logoutGeneration) return;
                    try {
                        client.logout();
                    } catch (RuntimeException failure) {
                        LOGGER.warn("auth_request operation=remoteLogout status=failed errorClass={}",
                            failure.getClass().getSimpleName());
                    }
                }
            });
        } catch (RuntimeException failure) {
            LOGGER.warn("auth_request operation=remoteLogout status=submit_failed errorClass={}",
                failure.getClass().getSimpleName());
        }
    }

    /**
     * 登录失败且应用仍保留原账号时，由 JM 核对会话身份并恢复续登授权。
     */
    private synchronized void allowRetainedSessionRecovery(long generation) {
        if (authGeneration == generation && userInfo != null && readingRoutes != null) {
            readingRoutes.rebindSession();
        }
    }

    private UserInfoResponse remoteLogin(String username, String password, long expectedGeneration,
                                         Runnable publishCredentials) {
        synchronized (remoteAuthLock) {
            if (expectedGeneration != authGeneration) throw ApiException.cancelled("认证状态已变化");
            JmClient client = null;
            UserInfoResponse result;
            boolean clientLoggedIn = false;
            try {
                client = requireClient();
                JmUserInfo user = client.login(username, password);
                clientLoggedIn = true;
                result = toUserInfoResponse(user);
                synchronized (this) {
                    if (expectedGeneration != authGeneration) throw ApiException.cancelled("认证状态已变化");
                    publishCredentials.run();
                    readingRoutes = client instanceof JmApiClient api ? ReadingApiRoutes.of(api) : null;
                    if (readingRoutes != null) readingRoutes.bindSession();
                    successfulLoginGeneration = expectedGeneration;
                    userInfo = result;
                }
            } catch (RuntimeException failure) {
                if (clientLoggedIn) {
                    userInfo = null;
                } else if (failure instanceof ResponseException response && isAuthenticationFailure(response)) {
                    // 拒绝只撤销当前尝试的会话，清理完成后才允许下一次远端登录。
                    if (expectedGeneration != authGeneration) throw failure;
                    userInfo = null;
                } else if (expectedGeneration == authGeneration) {
                    allowRetainedSessionRecovery(expectedGeneration);
                    throw failure;
                }
                try {
                    if (client != null) client.logout();
                } catch (RuntimeException logoutFailure) {
                    failure.addSuppressed(logoutFailure);
                }
                throw failure;
            }
            return result;
        }
    }

    private static String message(RuntimeException failure, String fallback) {
        return failure.getMessage() == null || failure.getMessage().isBlank()
            ? fallback
            : failure.getMessage();
    }

    private static boolean isAuthenticationFailure(ResponseException failure) {
        int status = failure.getErrorCode();
        return status == 401 || status == 403;
    }

    private static ApiException mapResponseFailure(ResponseException failure, String fallback) {
        int status = failure.getErrorCode();
        String message = message(failure, fallback);
        if (status == 401 || status == 403) return ApiException.permissionDenied(message);
        if (status >= 500) return ApiException.network(message);
        return new ApiException("internal", status > 0 ? status : 500, message);
    }

    private JmClient requireClient() {
        JmClient client = clientSupplier.get();
        if (client == null) throw ApiException.unavailable("在线客户端不可用");
        return client;
    }

    private static UserInfoResponse toUserInfoResponse(JmUserInfo info) {
        return new UserInfoResponse(
            text(info.getUid()),
            text(info.getUsername()),
            text(info.getEmail()),
            info.isEmailVerified(),
            text(info.getPhotoUrl()),
            text(info.getFirstName()),
            text(info.getGender()),
            text(info.getMessage()),
            info.getLevel(),
            text(info.getLevelName()),
            info.getNextLevelExp(),
            info.getCurrentExp(),
            info.getExpPercent(),
            info.getCoin(),
            info.getAlbumFavorites(),
            info.getMaxAlbumFavorites()
        );
    }

    private void logFailure(String operation, String error, long started, RuntimeException failure) {
        LOGGER.warn("auth_request operation={} status=failed error={} errorClass={} elapsedMs={}",
            operation, error, failure.getClass().getSimpleName(), elapsedMs(started));
    }

    private static String responseError(ResponseException failure) {
        int status = failure.getErrorCode();
        return status == 401 || status == 403
            ? "authentication" : status >= 500 ? "server" : "response";
    }

    private static String errorCategory(RuntimeException failure) {
        if (failure instanceof ApiException apiException) return apiException.code();
        return "runtime";
    }

    private static long elapsedMs(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }
}
