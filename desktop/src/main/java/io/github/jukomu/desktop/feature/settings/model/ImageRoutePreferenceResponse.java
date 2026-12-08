package io.github.jukomu.desktop.feature.settings.model;

/** 图片线路设置与实际用于首个封面请求的 Host。 */
public record ImageRoutePreferenceResponse(String imageRouteMode, String imageRouteHost, String albumCoverHost) {
}
