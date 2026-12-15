package io.github.jukomu.desktop.feature.auth.model;

/**
 * 前端预期的登录账号和活动。查询状态时无需活动 ID。
 */
public record DailyCheckInRequest(String uid, Integer dailyId) {
}
