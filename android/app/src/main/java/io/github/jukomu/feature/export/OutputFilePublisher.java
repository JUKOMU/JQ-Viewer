package io.github.jukomu.feature.export;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;

/**
 * PDF/归档共用的最终文件提交；临时文件完成后再发布到最终路径。
 */
public final class OutputFilePublisher {
    private static final Logger LOGGER = LoggerFactory.getLogger(OutputFilePublisher.class);

    private OutputFilePublisher() {
    }

    public static void publish(File temporary, File target, boolean allowOverwrite)
        throws IOException {
        if (!temporary.isFile()) {
            throw new IOException("导出临时文件不存在: " + temporary.getAbsolutePath());
        }
        if (target.isDirectory()) {
            throw new IOException("导出目标是目录: " + target.getAbsolutePath());
        }
        if (allowOverwrite) {
            // 普通路径优先移动完整成品；不能移动时仍可通过已授权的目标写入。
            if (temporary.renameTo(target)) return;
        } else {
            try {
                Files.move(temporary.toPath(), target.toPath());
                return;
            } catch (FileAlreadyExistsException conflict) {
                throw conflict;
            } catch (IOException moveFailure) {
                LOGGER.debug("无法移动导出文件，将改为复制", moveFailure);
            }
        }
        try (InputStream input = Files.newInputStream(temporary.toPath())) {
            OutputStream destination = allowOverwrite ? Files.newOutputStream(target.toPath())
                : Files.newOutputStream(target.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try (OutputStream output = destination) {
                input.transferTo(output);
            } catch (IOException failure) {
                if (!allowOverwrite) {
                    try {
                        Files.delete(target.toPath());
                    } catch (IOException cleanupFailure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                }
                throw failure;
            }
        }
        try {
            Files.delete(temporary.toPath());
        } catch (IOException | SecurityException cleanupFailure) {
            // 成品已提交；导出任务结束时还会按卷清理暂存目录。
            LOGGER.warn("成品已写入，暂存文件清理失败: " + temporary, cleanupFailure);
        }
    }
}
