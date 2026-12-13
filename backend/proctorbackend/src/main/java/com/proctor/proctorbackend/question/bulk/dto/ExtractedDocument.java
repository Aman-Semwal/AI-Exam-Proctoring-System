package com.proctor.proctorbackend.question.bulk.dto;

/**
 * Text pulled out of an uploaded question file.
 *
 * @param hasTextLayer false for scanned PDFs, whose pages are only images
 * @param bytes        the original file, kept so a scan can be sent to the AI as-is
 */
public record ExtractedDocument(DocKind kind, String text, boolean hasTextLayer, byte[] bytes) {
    public enum DocKind { DOCX, PDF }
}
