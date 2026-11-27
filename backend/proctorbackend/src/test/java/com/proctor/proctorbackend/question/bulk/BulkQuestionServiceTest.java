package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.common.exception.BadRequestException;
import com.proctor.proctorbackend.common.exception.RateLimitExceededException;
import com.proctor.proctorbackend.common.exception.UnauthorizedException;
import com.proctor.proctorbackend.question.QuestionService;
import com.proctor.proctorbackend.question.QuestionType;
import com.proctor.proctorbackend.question.bulk.dto.DraftQuestion;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument.DocKind;
import com.proctor.proctorbackend.question.bulk.dto.ParseResult;
import com.proctor.proctorbackend.question.bulk.dto.ParseSource;
import com.proctor.proctorbackend.question.bulk.dto.TemplateParseResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BulkQuestionServiceTest {

    private static final String EMAIL = "u@x.com";
    private static final String FALLBACK =
            "This file isn't in the template format. Download the sample template, or ask your admin to enable AI reading.";

    @Mock DocumentTextExtractor textExtractor;
    @Mock TemplateQuestionParser templateParser;
    @Mock QuestionExtractor aiExtractor;
    @Mock QuestionService questionService;
    @Mock com.proctor.proctorbackend.common.scan.ClamAvScanner scanner;

    BulkQuestionService service;
    MockMultipartFile file = new MockMultipartFile("file", "paper.docx", "application/octet-stream", new byte[]{1, 2});
    ExtractedDocument textDoc = new ExtractedDocument(DocKind.DOCX, "text", true, new byte[]{1, 2});
    ExtractedDocument scan = new ExtractedDocument(DocKind.PDF, "", false, new byte[]{1, 2});

    @BeforeEach
    void setUp() {
        service = new BulkQuestionService(textExtractor, templateParser, aiExtractor, questionService, scanner);
    }

    private static DraftQuestion draft() {
        return DraftQuestion.builder().questionType(QuestionType.DESCRIPTIVE).questionText("Q").marks(1)
                .track("COMMON").issues(List.of()).build();
    }

    private static TemplateParseResult accepted(int blocks) {
        return new TemplateParseResult(Collections.nCopies(Math.min(blocks, 200), draft()), blocks, blocks);
    }

    private static TemplateParseResult rejected() {
        return new TemplateParseResult(List.of(), 0, 0);
    }

    @Test
    void templateAccepted_noAiCall() {
        when(textExtractor.extract(any(), anyString())).thenReturn(textDoc);
        when(templateParser.parse("text")).thenReturn(accepted(3));

        ParseResult r = service.parse(10L, file, EMAIL);

        assertThat(r.source()).isEqualTo(ParseSource.TEMPLATE);
        assertThat(r.questions()).hasSize(3);
        assertThat(r.warnings()).isEmpty();
        verify(aiExtractor, never()).extract(any());
        verify(questionService).requireStaffExam(10L, EMAIL);
    }

    @Test
    void templateRejected_aiOn() {
        when(textExtractor.extract(any(), anyString())).thenReturn(textDoc);
        when(templateParser.parse("text")).thenReturn(rejected());
        when(aiExtractor.isEnabled()).thenReturn(true);
        when(aiExtractor.extract(textDoc)).thenReturn(List.of(draft(), draft()));

        ParseResult r = service.parse(10L, file, EMAIL);

        assertThat(r.source()).isEqualTo(ParseSource.AI);
        assertThat(r.questions()).hasSize(2);
    }

    @Test
    void scannedPdf_skipsTemplate() {
        when(textExtractor.extract(any(), anyString())).thenReturn(scan);
        when(aiExtractor.isEnabled()).thenReturn(true);
        when(aiExtractor.extract(scan)).thenReturn(List.of(draft()));

        ParseResult r = service.parse(10L, file, EMAIL);

        assertThat(r.source()).isEqualTo(ParseSource.AI);
        verify(templateParser, never()).parse(any());
    }

    @Test
    void templateRejected_aiOff() {
        when(textExtractor.extract(any(), anyString())).thenReturn(textDoc);
        when(templateParser.parse("text")).thenReturn(rejected());
        when(aiExtractor.isEnabled()).thenReturn(false);

        assertThatThrownBy(() -> service.parse(10L, file, EMAIL))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(FALLBACK);
    }

    @Test
    void scannedPdf_aiOff() {
        when(textExtractor.extract(any(), anyString())).thenReturn(scan);
        when(aiExtractor.isEnabled()).thenReturn(false);

        assertThatThrownBy(() -> service.parse(10L, file, EMAIL))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(FALLBACK);
    }

    @Test
    void aiFindsNothing() {
        when(textExtractor.extract(any(), anyString())).thenReturn(textDoc);
        when(templateParser.parse("text")).thenReturn(rejected());
        when(aiExtractor.isEnabled()).thenReturn(true);
        when(aiExtractor.extract(textDoc)).thenReturn(List.of());

        assertThatThrownBy(() -> service.parse(10L, file, EMAIL))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("No questions could be read from this file.");
    }

    @Test
    void over10MB() throws Exception {
        MultipartFile big = mock(MultipartFile.class);
        when(big.getSize()).thenReturn(10L * 1024 * 1024 + 1);
        lenient().when(big.isEmpty()).thenReturn(false);

        assertThatThrownBy(() -> service.parse(10L, big, EMAIL))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("The file is larger than 10 MB");
        verify(big, never()).getBytes();
    }

    @Test
    void emptyFile() {
        MockMultipartFile empty = new MockMultipartFile("file", "a.docx", null, new byte[0]);
        assertThatThrownBy(() -> service.parse(10L, empty, EMAIL))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Please choose a file to upload");
    }

    @Test
    void aiRateLimited() {
        when(textExtractor.extract(any(), anyString())).thenReturn(textDoc);
        when(templateParser.parse("text")).thenReturn(rejected());
        when(aiExtractor.isEnabled()).thenReturn(true);
        when(aiExtractor.extract(textDoc)).thenReturn(List.of(draft()));

        for (int i = 0; i < 10; i++) service.parse(10L, file, EMAIL);

        assertThatThrownBy(() -> service.parse(10L, file, EMAIL))
                .isInstanceOf(RateLimitExceededException.class)
                .hasMessage("AI reading limit reached. Try again later or use the template.");

        // another examiner has their own allowance
        assertThat(service.parse(10L, file, "other@x.com").source()).isEqualTo(ParseSource.AI);

        // template files are never counted
        when(templateParser.parse("text")).thenReturn(accepted(1));
        assertThat(service.parse(10L, file, EMAIL).source()).isEqualTo(ParseSource.TEMPLATE);
    }

    @Test
    void over200Warns() {
        when(textExtractor.extract(any(), anyString())).thenReturn(textDoc);
        when(templateParser.parse("text")).thenReturn(accepted(250));

        ParseResult r = service.parse(10L, file, EMAIL);

        assertThat(r.questions()).hasSize(200);
        assertThat(r.warnings()).containsExactly("Only the first 200 questions were read.");
    }

    @Test
    void accessCheckedFirst() {
        when(questionService.requireStaffExam(10L, EMAIL)).thenThrow(new UnauthorizedException("nope"));

        assertThatThrownBy(() -> service.parse(10L, file, EMAIL)).isInstanceOf(UnauthorizedException.class);
        verify(textExtractor, never()).extract(any(), any());
    }

    @Test
    void infectedFile_isBlocked_beforeReading() {
        org.mockito.Mockito.doThrow(new BadRequestException("This file looks unsafe and was blocked."))
                .when(scanner).scan(new byte[]{1, 2});

        assertThatThrownBy(() -> service.parse(10L, file, EMAIL))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("This file looks unsafe and was blocked.");
        verify(textExtractor, never()).extract(any(), anyString());
    }

    @Test
    void scannerDown_isBlocked_beforeReading() {
        org.mockito.Mockito.doThrow(new com.proctor.proctorbackend.common.scan.FileScanUnavailableException("down", null))
                .when(scanner).scan(any());

        assertThatThrownBy(() -> service.parse(10L, file, EMAIL))
                .isInstanceOf(com.proctor.proctorbackend.common.scan.FileScanUnavailableException.class);
        verify(textExtractor, never()).extract(any(), anyString());
    }

    @Test
    void cleanFile_isScanned_thenRead() {
        when(textExtractor.extract(any(), anyString())).thenReturn(textDoc);
        when(templateParser.parse("text")).thenReturn(accepted(1));

        service.parse(10L, file, EMAIL);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(scanner, textExtractor);
        order.verify(scanner).scan(new byte[]{1, 2});
        order.verify(textExtractor).extract(any(), anyString());
    }
}
