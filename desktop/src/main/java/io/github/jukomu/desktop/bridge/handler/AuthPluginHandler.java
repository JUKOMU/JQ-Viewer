package io.github.jukomu.desktop.bridge.handler;

import io.github.jukomu.desktop.bridge.ApiException;
import io.github.jukomu.desktop.bridge.RequestExecutor;
import io.github.jukomu.desktop.feature.auth.AuthService;
import io.github.jukomu.desktop.feature.auth.model.DailyCheckInRequest;
import io.github.jukomu.desktop.feature.auth.model.LoginRequest;
import io.github.jukomu.desktop.feature.auth.model.UserProfileRequest;
import io.javalin.http.Context;

import static io.github.jukomu.desktop.util.RequestValidation.requiredText;

/**
 * 处理当前进程登录会话的 bridge 请求。
 */
public final class AuthPluginHandler {
    private final RequestExecutor requests;
    private final AuthService auth;

    public AuthPluginHandler(RequestExecutor requests, AuthService auth) {
        this.requests = requests;
        this.auth = auth;
    }

    public void login(Context context) {
        requests.run(context, LoginRequest.class, request -> auth.login(
            requiredText(request.username(), "username"),
            requiredText(request.password(), "password"),
            request.rememberMe() == null || request.rememberMe()));
    }

    public void logout(Context context) {
        requests.run(context, auth::logout);
    }

    public void checkLoginState(Context context) {
        requests.run(context, auth::state);
    }

    public void autoLogin(Context context) {
        requests.run(context, auth::autoLogin);
    }

    public void getUserProfile(Context context) {
        requests.run(context, UserProfileRequest.class,
            request -> auth.profile(requiredText(request.uid(), "uid")));
    }

    public void getDailyCheckInStatus(Context context) {
        requests.run(context, DailyCheckInRequest.class,
            request -> auth.getDailyCheckInStatus(requiredText(request.uid(), "uid")));
    }

    public void doDailyCheckIn(Context context) {
        requests.run(context, DailyCheckInRequest.class, request -> {
            if (request.dailyId() == null || request.dailyId() <= 0) {
                throw ApiException.invalidRequest("签到活动 ID 无效");
            }
            return auth.doDailyCheckIn(requiredText(request.uid(), "uid"), request.dailyId());
        });
    }
}
