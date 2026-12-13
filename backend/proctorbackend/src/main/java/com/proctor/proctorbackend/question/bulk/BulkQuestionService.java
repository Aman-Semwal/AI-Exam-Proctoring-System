package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.common.exception.BadRequestException;
import com.proctor.proctorbackend.common.scan.ClamAvScanner;
import com.proctor.proctorbackend.common.exception.RateLimitExceededException;
import com.proctor.proctorbackend.question.QuestionService;
import com.proctor.proctorbackend.question.bulk.dto.DraftQuestion;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument;
import com.proctor.proctorbackend.question.bulk.dto.ParseResult;
import com.proctor.proctorbackend.question.bulk.dto.ParseSource;
import com.proctor.proctorbackend.question.bulk.dto.TemplateParseResult;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Turns an uploaded question file into draft questions: template parser first, AI as fallback.
 * Never saves anything; saving goes through {@link QuestionService#createQuestions}.
 */
@Service
public class BulkQuestionService {

    static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    static final int AI_PARSES_PER_HOUR = 10;
    static final String NOT_TEMPLATE =
            "This file isn't in the template format. Download the sample template, or ask your admin to enable AI reading.";

    private final DocumentTextExtractor textExtractor;
    private final TemplateQuestionParser templateParser;
    private final QuestionExtractor aiExtractor;
    private final QuestionService questionService;
    private final ClamAvScanner scanner;
    private final Map<String, Bucket> aiBuckets = new ConcurrentHashMap<>();

    public BulkQuestionService(DocumentTextExtractor textExtractor,
                               TemplateQuestionParser templateParser,
                               QuestionExtractor aiExtractor,
                               QuestionService questionService,
                               ClamAvScanner scanner) {
        this.scanner = scanner;
        this.textExtractor = textExtractor;
        this.templateParser = templateParser;
        this.aiExtractor = aiExtractor;
        this.questionService = questionService;
    }

    public boolean aiEnabled() {
        return aiExtractor.isEnabled();
    }

    public ParseResult parse(Long examId, MultipartFile file, String email) {
        questionService.requireStaffExam(examId, email);

        if (file == null || file.isEmpty()) throw new BadRequestException("Please choose a file to upload");
        if (file.getSize() > MAX_FILE_BYTES) throw new BadRequestException("The file is larger than 10 MB");

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BadRequestException("Could not read the uploaded file");
        }
        scanner.scan(bytes);
        ExtractedDocument doc = textExtractor.extract(bytes, file.getOriginalFilename());

        if (doc.hasTextLayer()) {
            TemplateParseResult template = templateParser.parse(doc.text());
            if (template.accepted()) {
                List<String> warnings = new ArrayList<>();
                if (template.blocksFound() > TemplateQuestionParser.MAX_QUESTIONS) {
                    warnings.add("Only the first 200 questions were read.");
                }
                return new ParseResult(ParseSource.TEMPLATE, template.questions(), warnings);
            }
        }

        if (!aiExtractor.isEnabled()) throw new BadRequestException(NOT_TEMPLATE);

        if (!bucketFor(email).tryConsume(1)) {
            throw new RateLimitExceededException("AI reading limit reached. Try again later or use the template.");
        }
        List<DraftQuestion> drafts = aiExtractor.extract(doc);
        if (drafts.isEmpty()) throw new BadRequestException("No questions could be read from this file.");
        return new ParseResult(ParseSource.AI, drafts, List.of());
    }

    private Bucket bucketFor(String email) {
        return aiBuckets.computeIfAbsent(email.toLowerCase(Locale.ROOT), k -> Bucket.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(AI_PARSES_PER_HOUR)
                        .refillGreedy(AI_PARSES_PER_HOUR, Duration.ofHours(1))
                        .build())
                .build());
    }
}
