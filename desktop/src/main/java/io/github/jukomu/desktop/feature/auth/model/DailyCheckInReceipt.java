package io.github.jukomu.desktop.feature.auth.model;

/**
 * 成功回执未给出具体奖励时保留 null，避免误报为零。
 */
public record DailyCheckInReceipt(Integer coin, Integer exp) {
}
