package com.proctor.proctorbackend.question.bulk.dto;

import com.proctor.proctorbackend.question.dto.QuestionRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** The questions an examiner kept in the bulk-upload preview, saved all at once. */
@Data
public class BulkSaveRequest {

    @NotNull(message = "Exam ID is required")
    private Long examId;

    @NotEmpty(message = "At least one question is required")
    @Size(max = 200, message = "At most 200 questions can be saved at once")
    private List<@Valid QuestionRequest> questions;
}
