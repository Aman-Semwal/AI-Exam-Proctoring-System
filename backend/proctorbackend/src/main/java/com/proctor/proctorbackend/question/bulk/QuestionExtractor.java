package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.question.bulk.dto.DraftQuestion;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument;

import java.util.List;

/** Reads questions out of a file the template parser could not handle, using an AI model. */
public interface QuestionExtractor {

    /** False when no API key is configured; callers then accept template files only. */
    boolean isEnabled();

    /**
     * @return drafts already passed through {@link DraftQuestionChecker}, at most 200
     * @throws QuestionAiUnavailableException when the model can't be reached or answers nonsense
     */
    List<DraftQuestion> extract(ExtractedDocument doc);
}
