package com.proctor.proctorbackend.question.bulk;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.proctor.proctorbackend.question.QuestionType;
import com.proctor.proctorbackend.question.bulk.dto.DraftQuestion;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument.DocKind;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads question papers with Google Gemini. Off unless {@code GEMINI_API_KEY} is set.
 * File contents and the key are never logged.
 */
@Slf4j
@Component
public class GeminiQuestionExtractor implements QuestionExtractor {

    private static final String BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final List<String> OPTION_KEYS = List.of("A", "B", "C", "D", "E", "F", "G", "H");

    static final String PROMPT = """
            You read exam question papers and return every question as JSON.
            Rules:
            - Copy question text and option text exactly as written. Do not fix, translate or reword.
            - questionType is one of MCQ, TRUE_FALSE, FILL_BLANK, DESCRIPTIVE, CODING.
            - MCQ options go in "options" under keys A, B, C, D in the order they appear.
            - correctOption: for MCQ the option key; for TRUE_FALSE "True" or "False"; for FILL_BLANK the answer text.
              Only fill it when the document states the answer. Never guess an answer; leave it null instead.
            - marks only when the document states them.
            - For CODING, set language and testCases (input/expectedOutput) only if the document gives them.
            - For DESCRIPTIVE, set maxWords only if the document gives a word limit.
            - Ignore titles, instructions to students, headers, footers and page numbers.
            - Return an empty array if the document contains no questions.
            """;

    private final RestClient restClient;
    private final DraftQuestionChecker checker;
    private final ObjectMapper mapper;
    private final String apiKey;
    private final String model;

    @Autowired
    public GeminiQuestionExtractor(DraftQuestionChecker checker,
                                   ObjectMapper mapper,
                                   @Value("${ai.question-extract.gemini.api-key:}") String apiKey,
                                   @Value("${ai.question-extract.gemini.model:gemini-2.5-flash}") String model,
                                   @Value("${ai.question-extract.gemini.timeout-seconds:90}") int timeoutSeconds) {
        this(buildClient(timeoutSeconds), checker, mapper, apiKey, model);
    }

    GeminiQuestionExtractor(RestClient restClient, DraftQuestionChecker checker, ObjectMapper mapper,
                            String apiKey, String model) {
        this.restClient = restClient;
        this.checker = checker;
        this.mapper = mapper;
        this.apiKey = apiKey == null ? "" : apiKey.strip();
        this.model = model;
    }

    private static RestClient buildClient(int timeoutSeconds) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        return RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public boolean isEnabled() {
        return !apiKey.isEmpty();
    }

    @Override
    public List<DraftQuestion> extract(ExtractedDocument doc) {
        if (!isEnabled()) throw new IllegalStateException("Gemini extractor is not configured");

        String reply;
        try {
            reply = restClient.post()
                    .uri(BASE_URL + model + ":generateContent")
                    .header("x-goog-api-key", apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody(doc))
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException e) {
            log.warn("Gemini question extraction failed: {}", e.getClass().getSimpleName());
            throw new QuestionAiUnavailableException("AI reading failed", e);
        }
        return parseReply(reply);
    }

    // ------------------------------------------------------------------ request

    private Map<String, Object> requestBody(ExtractedDocument doc) {
        Map<String, Object> filePart = doc.kind() == DocKind.PDF && !doc.hasTextLayer()
                ? Map.of("inline_data", Map.of(
                        "mime_type", "application/pdf",
                        "data", Base64.getEncoder().encodeToString(doc.bytes())))
                : Map.of("text", doc.text());
        return Map.of(
                "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", PROMPT), filePart))),
                "generationConfig", Map.of(
                        "responseMimeType", "application/json",
                        "responseSchema", responseSchema(),
                        "temperature", 0));
    }

    private static Map<String, Object> responseSchema() {
        Map<String, Object> optionProps = new LinkedHashMap<>();
        OPTION_KEYS.forEach(k -> optionProps.put(k, Map.of("type", "STRING")));

        Map<String, Object> props = new LinkedHashMap<>();
        props.put("questionType", Map.of("type", "STRING",
                "enum", List.of("MCQ", "TRUE_FALSE", "FILL_BLANK", "DESCRIPTIVE", "CODING")));
        props.put("questionText", Map.of("type", "STRING"));
        props.put("options", Map.of("type", "OBJECT", "nullable", true, "properties", optionProps));
        props.put("correctOption", Map.of("type", "STRING", "nullable", true));
        props.put("marks", Map.of("type", "INTEGER", "nullable", true));
        props.put("language", Map.of("type", "STRING", "nullable", true));
        props.put("maxWords", Map.of("type", "INTEGER", "nullable", true));
        props.put("testCases", Map.of("type", "ARRAY", "nullable", true, "items", Map.of(
                "type", "OBJECT",
                "properties", Map.of("input", Map.of("type", "STRING"), "expectedOutput", Map.of("type", "STRING")),
                "required", List.of("input", "expectedOutput"))));

        return Map.of("type", "ARRAY", "items", Map.of(
                "type", "OBJECT",
                "properties", props,
                "required", List.of("questionType", "questionText")));
    }

    // ------------------------------------------------------------------ response

    private List<DraftQuestion> parseReply(String reply) {
        JsonNode items;
        try {
            JsonNode root = mapper.readTree(reply == null ? "" : reply);
            String text = root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asText(null);
            if (text == null) throw new QuestionAiUnavailableException("AI returned no content", null);
            items = mapper.readTree(text);
        } catch (JsonProcessingException e) {
            throw new QuestionAiUnavailableException("AI returned unreadable output", e);
        }
        if (!items.isArray()) throw new QuestionAiUnavailableException("AI returned unreadable output", null);

        List<DraftQuestion> drafts = new ArrayList<>();
        for (JsonNode item : items) {
            if (drafts.size() >= TemplateQuestionParser.MAX_QUESTIONS) break;
            DraftQuestion d = toDraft(item);
            if (d != null) {
                checker.check(d);
                drafts.add(d);
            }
        }
        return drafts;
    }

    /** @return null when the item can't be a question (unknown type, no text) */
    private static DraftQuestion toDraft(JsonNode n) {
        QuestionType type;
        try {
            type = QuestionType.valueOf(n.path("questionType").asText("").trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
        String text = textOrNull(n.get("questionText"));
        if (text == null) return null;

        Map<String, String> options = null;
        if (type == QuestionType.MCQ && n.path("options").isObject()) {
            options = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> it = n.get("options").fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                String v = textOrNull(e.getValue());
                if (v != null) options.put(e.getKey(), v);
            }
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        String language = textOrNull(n.get("language"));
        if (language != null) metadata.put("language", language);
        if (n.path("maxWords").canConvertToInt() && n.path("maxWords").isNumber()) {
            metadata.put("maxWords", n.get("maxWords").intValue());
        }
        if (n.path("testCases").isArray()) {
            List<Map<String, String>> tcs = new ArrayList<>();
            for (JsonNode tc : n.get("testCases")) {
                tcs.add(Map.of("input", tc.path("input").asText(""),
                        "expectedOutput", tc.path("expectedOutput").asText("")));
            }
            if (!tcs.isEmpty()) metadata.put("testCases", tcs);
        }

        return DraftQuestion.builder()
                .questionType(type)
                .questionText(text)
                .options(options)
                .correctOption(textOrNull(n.get("correctOption")))
                .metadata(metadata.isEmpty() ? null : metadata)
                .marks(n.path("marks").isInt() ? n.get("marks").intValue() : null)
                .build();
    }

    private static String textOrNull(JsonNode n) {
        if (n == null || n.isNull()) return null;
        String s = n.asText("").strip();
        return s.isEmpty() ? null : s;
    }
}
