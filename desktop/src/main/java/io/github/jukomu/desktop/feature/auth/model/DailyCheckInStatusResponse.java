package io.github.jukomu.desktop.feature.auth.model;

import java.util.List;

/**
 * 活动内的日号与签到状态，星期和月历布局由前端按自然月计算。
 */
public record DailyCheckInStatusResponse(int dailyId, String eventName, List<Day> days) {
    public record Day(String date, Boolean signed) {
    }
}
