package io.github.jukomu.feature.export;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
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
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return;
        }
        // 独占创建把同名检查和占用目标合为一次操作。
        OutputStream created = Files.newOutputStream(target.toPath(), StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE);
        try (OutputStream output = created) {
            Files.copy(temporary.toPath(), output);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.delete(target.toPath());
            } catch (IOException | RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
        try {
            Files.delete(temporary.toPath());
        } catch (IOException | SecurityException cleanupFailure) {
            // 成品已提交；导出任务结束时还会按卷清理暂存目录。
            LOGGER.warn("成品已写入，暂存文件清理失败: " + temporary, cleanupFailure);
        }
    }
}
