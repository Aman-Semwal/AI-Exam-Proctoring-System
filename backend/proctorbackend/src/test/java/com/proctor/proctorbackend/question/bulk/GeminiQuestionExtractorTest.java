package com.proctor.proctorbackend.question.bulk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.proctor.proctorbackend.question.QuestionType;
import com.proctor.proctorbackend.question.bulk.dto.DraftQuestion;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument.DocKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GeminiQuestionExtractorTest {

    private static final String URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-test:generateContent";

    private final ObjectMapper mapper = new ObjectMapper();
    private MockRestServiceServer server;
    private GeminiQuestionExtractor extractor;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        extractor = new GeminiQuestionExtractor(builder.build(), new DraftQuestionChecker(), mapper, "k", "gemini-test");
    }

    private String geminiReply(String modelText) throws Exception {
        return mapper.writeValueAsString(Map.of(
                "candidates", List.of(Map.of("content", Map.of("parts", List.of(Map.of("text", modelText)))))));
    }

    private static ExtractedDocument textDoc() {
        return new ExtractedDocument(DocKind.DOCX, "doc text", true, new byte[]{1});
    }

    @Test
    void disabledWhenKeyBlank() {
        var off = new GeminiQuestionExtractor(RestClient.create(), new DraftQuestionChecker(), mapper, " ", "m");
        assertThat(off.isEnabled()).isFalse();
        assertThat(extractor.isEnabled()).isTrue();
    }

    @Test
    void sendsTextForTextDocs() throws Exception {
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(requestTo(not(containsString("key="))))
                .andExpect(header("x-goog-api-key", "k"))
                .andExpect(jsonPath("$.contents[0].parts[1].text").value("doc text"))
                .andExpect(jsonPath("$.generationConfig.responseMimeType").value("application/json"))
                .andRespond(withSuccess(geminiReply("[]"), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(textDoc())).isEmpty();
        server.verify();
    }

    @Test
    void sendsPdfInlineForScans() throws Exception {
        var scan = new ExtractedDocument(DocKind.PDF, "", false, new byte[]{'%', 'P', 'D', 'F'});
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.contents[0].parts[1].inline_data.mime_type").value("application/pdf"))
                .andExpect(jsonPath("$.contents[0].parts[1].inline_data.data").value("JVBERg=="))
                .andRespond(withSuccess(geminiReply("[]"), MediaType.APPLICATION_JSON));

        extractor.extract(scan);
        server.verify();
    }

    @Test
    void mapsAndChecks() throws Exception {
        String items = """
                [{"questionType":"MCQ","questionText":"Q","options":{"A":"w","B":"x","C":"y","D":"z"},"correctOption":null,"marks":2},
                 {"questionType":"CODING","questionText":"Sum","marks":5,"language":"java",
                  "testCases":[{"input":"1 2","expectedOutput":"3"}]},
                 {"questionType":"DESCRIPTIVE","questionText":"Explain","maxWords":150}]
                """;
        server.expect(requestTo(URL)).andRespond(withSuccess(geminiReply(items), MediaType.APPLICATION_JSON));

        List<DraftQuestion> qs = extractor.extract(textDoc());

        assertThat(qs).hasSize(3);
        assertThat(qs.get(0).getQuestionType()).isEqualTo(QuestionType.MCQ);
        assertThat(qs.get(0).getOptions()).containsEntry("A", "w").containsEntry("D", "z").hasSize(4);
        assertThat(qs.get(0).getIssues()).containsExactly("Answer missing");
        assertThat(qs.get(0).getMarks()).isEqualTo(2);
        assertThat(qs.get(1).getMetadata()).containsEntry("language", "java");
        assertThat(qs.get(1).getMetadata().get("testCases")).isEqualTo(List.of(Map.of("input", "1 2", "expectedOutput", "3")));
        assertThat(qs.get(1).getIssues()).isEmpty();
        assertThat(qs.get(2).getMetadata()).containsEntry("maxWords", 150);
    }

    @Test
    void skipsBadItems() throws Exception {
        String items = """
                [{"questionType":"TRUE_FALSE","questionText":"Sky is blue","correctOption":"True"},
                 {"questionType":"ESSAY","questionText":"?"}]
                """;
        server.expect(requestTo(URL)).andRespond(withSuccess(geminiReply(items), MediaType.APPLICATION_JSON));

        assertThat(extractor.extract(textDoc())).hasSize(1);
    }

    @Test
    void non2xxThrows() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertThatThrownBy(() -> extractor.extract(textDoc())).isInstanceOf(QuestionAiUnavailableException.class);
    }

    @Test
    void garbageThrows() throws Exception {
        server.expect(requestTo(URL)).andRespond(withSuccess(geminiReply("not json"), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> extractor.extract(textDoc())).isInstanceOf(QuestionAiUnavailableException.class);
    }

    @Test
    void capsAt200() throws Exception {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 250; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"questionType\":\"DESCRIPTIVE\",\"questionText\":\"Q").append(i).append("\"}");
        }
        server.expect(requestTo(URL)).andRespond(withSuccess(geminiReply(sb.append(']').toString()), MediaType.APPLICATION_JSON));
        assertThat(extractor.extract(textDoc())).hasSize(200);
    }
}
