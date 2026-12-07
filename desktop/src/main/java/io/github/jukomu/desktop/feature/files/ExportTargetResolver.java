package io.github.jukomu.desktop.feature.files;

import io.github.jukomu.desktop.bridge.ApiException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * 将 FolderRef 与目录内相对路径解析为受约束的本地导出目标。
 */
public final class ExportTargetResolver {
    private ExportTargetResolver() {
    }

    public static Path resolve(String folderReference, String relativePath) {
        return resolveValidated(folderReference, normalizeRelativePath(relativePath));
    }

    public static Path resolvePersisted(String folderReference, String relativePath) {
        // 旧任务可能保存重复分隔符，沿用文件系统解析并检查规范路径边界。
        if (relativePath == null || relativePath.isBlank()) {
            throw ApiException.invalidRequest("relativePath不能为空");
        }
        String normalized = relativePath.replace('\\', '/');
        for (String segment : normalized.split("/")) {
            if (".".equals(segment) || "..".equals(segment)) {
                throw ApiException.invalidRequest("relativePath包含无效路径段");
            }
        }
        return resolveValidated(folderReference, normalized);
    }

    private static Path resolveValidated(String folderReference, String relativePath) {
        Path root = FileReferences.parseFolder(folderReference);

        try {
            Path relative = Path.of(relativePath);
            if (relative.isAbsolute()) {
                throw ApiException.invalidRequest("relativePath必须是相对路径");
            }
            Path canonicalRoot = resolveExistingAncestors(root);
            Path target = resolveExistingAncestors(canonicalRoot.resolve(relative));
            if (target.equals(canonicalRoot) || !target.startsWith(canonicalRoot)) {
                throw ApiException.invalidRequest("导出目标超出所选目录");
            }
            return target;
        } catch (InvalidPathException exception) {
            throw ApiException.invalidRequest("relativePath包含无效路径");
        } catch (IOException exception) {
            throw ApiException.invalidRequest("导出目标路径无法解析");
        }
    }

    /**
     * 成品尚未创建时，仍需解析已存在的上级目录及符号链接。
     */
    private static Path resolveExistingAncestors(Path path) throws IOException {
        Path ancestor = path;
        while (Files.notExists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
            ancestor = ancestor.getParent();
        }
        return ancestor.toRealPath().resolve(ancestor.relativize(path)).normalize();
    }

    public static String normalizeRelativePath(String relativePath) {
        String normalized = requireRelativePath(relativePath);

        String[] rawSegments = normalized.split("/", -1);
        StringBuilder result = new StringBuilder(normalized.length());
        for (int index = 0; index < rawSegments.length; index++) {
            String segment = rawSegments[index];
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw ApiException.invalidRequest("relativePath包含无效路径段");
            }
            String sanitized = index == rawSegments.length - 1
                ? sanitizeFileName(segment, "")
                : sanitizeSegment(segment, 255);
            if (index == rawSegments.length - 1 && sanitized.isEmpty()) {
                throw ApiException.invalidRequest("relativePath文件名不能为空");
            }
            if (sanitized.isEmpty()) continue;
            if (result.length() > 0) result.append('/');
            result.append(sanitized);
        }
        return result.toString();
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
        boolean windows = java.io.File.separatorChar == '\\';
        int end = 0;
        while (end < sanitized.length()) {
            int point = sanitized.codePointAt(end);
            int units = Character.charCount(point);
            int length = windows ? units : point <= 0x7f ? 1 : point <= 0x7ff ? 2 : units + 2;
            if (limit < length) break;
            limit -= length;
            end += units;
        }
        return sanitized.substring(0, end).replaceAll("[_.\\s]+$", "");
    }

    public static String withVolumeSuffix(String relativePath, String suffix) {
        int slash = relativePath.lastIndexOf('/');
        return relativePath.substring(0, slash + 1)
            + sanitizeFileName(relativePath.substring(slash + 1), suffix);
    }

    private static String sanitizeFileName(String segment, String suffix) {
        int separator = segment.lastIndexOf('.');
        String extension = separator >= 0 ? segment.substring(separator) : "";
        String base = separator >= 0 ? segment.substring(0, separator) : segment;
        return sanitizeSegment(base, 255 - suffix.length() - extension.length()) + suffix + extension;
    }

    private static boolean isWindowsAbsolute(String value) {
        return value.length() >= 2
            && Character.isLetter(value.charAt(0))
            && value.charAt(1) == ':';
    }

    private static String requireRelativePath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw ApiException.invalidRequest("relativePath不能为空");
        }

        String normalized = relativePath.replace('\\', '/');
        if (normalized.startsWith("/") || isWindowsAbsolute(normalized)) {
            throw ApiException.invalidRequest("relativePath必须是相对路径");
        }
        return normalized;
    }
}
