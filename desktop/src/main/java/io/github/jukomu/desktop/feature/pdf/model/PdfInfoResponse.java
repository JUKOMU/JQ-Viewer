package io.github.jukomu.desktop.feature.pdf.model;

/**
 * PDF 文档页数与文件名。
 */
public record PdfInfoResponse(int pageCount, String fileName) {
}
