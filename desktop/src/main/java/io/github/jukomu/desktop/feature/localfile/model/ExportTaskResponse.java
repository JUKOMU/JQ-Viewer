package io.github.jukomu.desktop.feature.localfile.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 前端可观察的持久化导出任务快照。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExportTaskResponse(
    Boolean accepted,
    String exportId,
    String batchId,
    String format,
    String mode,
    String albumId,
    String albumTitle,
    String coverUrl,
    String authors,
    Boolean isSingleEpisode,
    String chapterId,
    String displayTitle,
    String targetFolderRef,
    String targetName,
    String outputFileRef,
    String displayPath,
    boolean allowOverwrite,
    boolean useOriginal,
    double compressionRatio,
    int splitPages,
    boolean deleteSourceAfterExport,
    boolean retainDownloadEntry,
    String status,
    String phase,
    int currentPage,
    int totalPages,
    int currentVolume,
    int totalVolumes,
    long snapshotRevision,
    boolean cancelRequested,
    String errorCode,
    String errorMessage,
    long createdAt,
    Long startedAt,
    long updatedAt,
    Long completedAt,
    List<OverwriteConflict> conflicts
) {
    public record OverwriteConflict(int volumeIndex, String target, String displayPath) {
    }

    public ExportTaskResponse withAccepted(boolean value) {
        return new ExportTaskResponse(
            value, exportId, batchId, format, mode, albumId, albumTitle, coverUrl, authors,
            isSingleEpisode, chapterId, displayTitle, targetFolderRef, targetName,
            outputFileRef, displayPath, allowOverwrite, useOriginal, compressionRatio,
            splitPages, deleteSourceAfterExport, retainDownloadEntry, status, phase, currentPage, totalPages, currentVolume,
            totalVolumes, snapshotRevision, cancelRequested, errorCode, errorMessage,
            createdAt, startedAt, updatedAt, completedAt, conflicts
        );
    }

    public static ExportTaskResponse rejected(
        String format,
        String code,
        String message,
        String displayPath
    ) {
        return rejected(null, format, code, message, displayPath, null);
    }

    public static ExportTaskResponse rejected(
        String exportId, String format, String code, String message, String displayPath,
        List<OverwriteConflict> conflicts
    ) {
        return new ExportTaskResponse(
            false, exportId, null, format, null, null, null, null, null, null, null, null,
            null, null, null, displayPath, false, true, 1D, 0, false, false,
            null, null, 0, 0, 0, 0, 0, false, code, message, 0, null, 0, null, conflicts
        );
    }
}
