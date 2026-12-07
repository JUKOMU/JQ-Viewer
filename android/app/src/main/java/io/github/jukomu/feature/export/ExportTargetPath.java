package io.github.jukomu.feature.export;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 导出目标的窄范围相对路径规则。
 * 目录引用负责提供根目录，本类只校验并拆分根目录下的文件段。
 */
final class ExportTargetPath {

    private ExportTargetPath() {
    }

    static String normalize(String targetName) {
        List<String> segments = segments(targetName);
        return String.join("/", segments);
    }

    static List<String> segments(String targetName) {
        String[] rawSegments = validatedSegments(targetName);
        List<String> result = new ArrayList<>(rawSegments.length);
        for (int index = 0; index < rawSegments.length; index++) {
            String sanitized = index == rawSegments.length - 1
                ? sanitizeFileName(rawSegments[index], "")
                : sanitizeSegment(rawSegments[index], 255);
            if (index == rawSegments.length - 1 && sanitized.isEmpty()) {
                throw new IllegalArgumentException("targetName 文件名不能为空");
            }
            if (!sanitized.isEmpty()) result.add(sanitized);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 已生成或持久化的卷名只校验相对路径，保留各段的原始拼写。
     */
    static String[] validatedSegments(String targetName) {
        if (targetName == null || targetName.isEmpty()) {
            throw new IllegalArgumentException("targetName 不能为空");
        }

        String normalized = targetName.replace('\\', '/');
        if (normalized.startsWith("/") || isWindowsAbsolute(normalized)) {
            throw new IllegalArgumentException("targetName 必须是相对路径");
        }

        String[] rawSegments = normalized.split("/", -1);
        for (String segment : rawSegments) {
            if (segment.isEmpty()) {
                throw new IllegalArgumentException("targetName 不能包含空目录段");
            }
            if (".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException("targetName 不能包含 . 或 .. 目录段");
            }
        }
        return rawSegments;
    }

    static String basename(String targetName) {
        String[] segments = validatedSegments(targetName);
        return segments[segments.length - 1];
    }

    static String withVolumeSuffix(String targetName, int startPage, int endPage) {
        int slash = targetName.lastIndexOf('/');
        String suffix = String.format(java.util.Locale.ROOT, "_%03d-%03d", startPage, endPage);
        return targetName.substring(0, slash + 1)
            + sanitizeFileName(targetName.substring(slash + 1), suffix);
    }

    private static boolean isWindowsAbsolute(String value) {
        return value.length() >= 2
            && Character.isLetter(value.charAt(0))
            && value.charAt(1) == ':';
    }

    private static String sanitizeSegment(String segment, int limit) {
        String sanitized = segment
            .replace(':', '_')
            .replace('*', '_')
            .replace('?', '_')
            .replace('"', '_')
            .replace('<', '_')
            .replace('>', '_')
            .replace('|', '_')
            .replaceAll("_+", "_")
            .replaceAll("^[_.\\s]+|[_.\\s]+$", "");
        int end = 0;
        while (end < sanitized.length()) {
            int point = sanitized.codePointAt(end);
            int units = Character.charCount(point);
            int bytes = point <= 0x7f ? 1 : point <= 0x7ff ? 2 : units + 2;
            if (limit < bytes) break;
            limit -= bytes;
            end += units;
        }
        return sanitized.substring(0, end).replaceAll("[_.\\s]+$", "");
    }

    private static String sanitizeFileName(String segment, String suffix) {
        int separator = segment.lastIndexOf('.');
        String extension = separator >= 0 ? segment.substring(separator) : "";
        String base = separator >= 0 ? segment.substring(0, separator) : segment;
        return sanitizeSegment(base, 255 - suffix.length() - extension.length()) + suffix + extension;
    }
}
