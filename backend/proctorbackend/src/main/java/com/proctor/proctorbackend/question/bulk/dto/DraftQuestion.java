package com.proctor.proctorbackend.question.bulk.dto;

import com.proctor.proctorbackend.question.QuestionType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * A question read from an uploaded file but not saved yet. Unlike
 * {@code QuestionRequest} it may be incomplete; {@link #issues} says what is missing.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DraftQuestion {
    private QuestionType questionType;
    private String questionText;
    private Map<String, String> options;
    private String correctOption;
    private Map<String, Object> metadata;
    private Integer marks;
    private String track;
    private List<String> issues;
    /**
     * Doubts the reader has about this draft ("is this a question?"). Unlike {@link #issues},
     * the examiner clears them by reviewing the row, not by changing a field.
     */
    @Builder.Default
    private List<String> notes = new java.util.ArrayList<>();
}
