package com.proctor.proctorbackend.question.bulk.dto;

import java.util.List;

/**
 * Output of the template parser.
 *
 * @param questions   drafts, at most 200
 * @param blocksFound question blocks seen in the whole file (may exceed 200)
 * @param cleanBlocks blocks with a type tag or options and no issues
 */
public record TemplateParseResult(List<DraftQuestion> questions, int blocksFound, int cleanBlocks) {

    /** Share of clean blocks needed to trust the template parse instead of asking the AI. */
    public static final double ACCEPT_RATIO = 0.70;

    public boolean accepted() {
        return blocksFound >= 1 && cleanBlocks >= ACCEPT_RATIO * blocksFound;
    }
}
