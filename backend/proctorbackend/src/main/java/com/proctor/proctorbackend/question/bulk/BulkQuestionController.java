package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.common.response.ApiResponse;
import com.proctor.proctorbackend.question.QuestionService;
import com.proctor.proctorbackend.question.bulk.dto.BulkSaveRequest;
import com.proctor.proctorbackend.question.bulk.dto.ParseResult;
import com.proctor.proctorbackend.question.dto.QuestionResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/questions/bulk")
@RequiredArgsConstructor
@Tag(name = "Questions - bulk upload", description = "Read questions from a .docx/.pdf, review, then save")
@SecurityRequirement(name = "bearerAuth")
@PreAuthorize("hasAnyRole('EXAM_CREATOR', 'ORG_ADMIN', 'SUPER_ADMIN')")
public class BulkQuestionController {

    private static final MediaType DOCX = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    private final BulkQuestionService bulkQuestionService;
    private final QuestionService questionService;
    private final QuestionTemplateGenerator templateGenerator;

    @PostMapping(value = "/parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Read draft questions from a .docx/.pdf (nothing is saved)")
    public ResponseEntity<ApiResponse<ParseResult>> parse(
            @RequestParam("examId") Long examId,
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal UserDetails user) {
        ParseResult result = bulkQuestionService.parse(examId, file, user.getUsername());
        return ResponseEntity.ok(ApiResponse.success("File read", result));
    }

    @PostMapping
    @Operation(summary = "Save reviewed questions to an exam, all or nothing")
    public ResponseEntity<ApiResponse<List<QuestionResponse>>> save(
            @Valid @RequestBody BulkSaveRequest request,
            @AuthenticationPrincipal UserDetails user) {
        List<QuestionResponse> saved = questionService.createQuestions(request, user.getUsername());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(saved.size() + " questions saved", saved));
    }

    @GetMapping("/template")
    @Operation(summary = "Download the sample question template (.docx)")
    public ResponseEntity<byte[]> template() {
        return ResponseEntity.ok()
                .contentType(DOCX)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("question-upload-template.docx").build().toString())
                .body(templateGenerator.sampleDocx());
    }

    @GetMapping("/capabilities")
    @Operation(summary = "Whether files outside the template format can be read (AI configured)")
    public ResponseEntity<ApiResponse<Map<String, Boolean>>> capabilities() {
        return ResponseEntity.ok(ApiResponse.success("OK", Map.of("aiEnabled", bulkQuestionService.aiEnabled())));
    }
}
