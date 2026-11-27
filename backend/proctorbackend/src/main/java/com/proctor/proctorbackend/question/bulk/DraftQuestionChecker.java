package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.question.QuestionType;
import com.proctor.proctorbackend.question.bulk.dto.DraftQuestion;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Fills defaults on a draft question and lists what still blocks saving it.
 * The rules mirror {@code QuestionServiceImpl.validateByType}; the issue strings are
 * shown to examiners and mirrored in the frontend's {@code draftIssues.js}.
 */
@Component
public class DraftQuestionChecker {

    static final int MAX_TEXT_LENGTH = 2000;
    static final List<String> MCQ_KEYS = List.of("A", "B", "C", "D");

    public List<String> check(DraftQuestion d) {
        applyDefaults(d);
        List<String> issues = new ArrayList<>();

        if (d.getQuestionText() == null || d.getQuestionText().isBlank()) {
            issues.add("Question text missing");
        } else if (d.getQuestionText().length() > MAX_TEXT_LENGTH) {
            issues.add("Question text is longer than 2000 characters");
        }

        if (d.getQuestionType() == null) {
            issues.add("Question type missing");
        } else {
            switch (d.getQuestionType()) {
                case MCQ -> checkMcq(d, issues);
                case TRUE_FALSE -> checkTrueFalse(d, issues);
                case FILL_BLANK -> {
                    if (isBlank(d.getCorrectOption())) issues.add("Answer missing");
                }
                case DESCRIPTIVE -> { }
                case CODING -> checkCoding(d, issues);
            }
        }

        d.setIssues(issues);
        return issues;
    }

    private void applyDefaults(DraftQuestion d) {
        if (d.getMarks() == null || d.getMarks() < 1) d.setMarks(1);
        if (isBlank(d.getTrack())) d.setTrack("COMMON");
        if (d.getQuestionText() != null) d.setQuestionText(d.getQuestionText().strip());
        if (d.getCorrectOption() != null) d.setCorrectOption(d.getCorrectOption().strip());
    }

    private void checkMcq(DraftQuestion d, List<String> issues) {
        Map<String, String> options = new LinkedHashMap<>();
        if (d.getOptions() != null) {
            d.getOptions().forEach((k, v) -> {
                if (k != null) options.put(k.strip().toUpperCase(Locale.ROOT), v == null ? "" : v.strip());
            });
        }
        d.setOptions(options);

        // The rest of the app (single add/edit, exam screen) works with exactly options A-D.
        if (options.keySet().stream().anyMatch(k -> !MCQ_KEYS.contains(k))) {
            issues.add("MCQ supports options A to D only");
        } else if (MCQ_KEYS.stream().anyMatch(k -> isBlank(options.get(k)))) {
            issues.add("MCQ needs options A, B, C and D");
        }

        String answer = d.getCorrectOption();
        if (isBlank(answer)) {
            issues.add("Answer missing");
            return;
        }
        String key = answer.toUpperCase(Locale.ROOT);
        if (options.containsKey(key)) {
            d.setCorrectOption(key);
            return;
        }
        for (Map.Entry<String, String> e : options.entrySet()) {
            if (e.getValue().equalsIgnoreCase(answer)) {
                d.setCorrectOption(e.getKey());
                return;
            }
        }
        issues.add("Answer '" + answer + "' is not one of the options");
    }

    private void checkTrueFalse(DraftQuestion d, List<String> issues) {
        String a = d.getCorrectOption();
        if ("true".equalsIgnoreCase(a)) d.setCorrectOption("True");
        else if ("false".equalsIgnoreCase(a)) d.setCorrectOption("False");
        else issues.add("Answer must be True or False");
    }

    private void checkCoding(DraftQuestion d, List<String> issues) {
        Map<String, Object> m = d.getMetadata();
        Object lang = m == null ? null : m.get("language");
        if (lang == null || lang.toString().isBlank()) issues.add("Add language");
        Object tc = m == null ? null : m.get("testCases");
        if (!(tc instanceof Collection<?> c) || c.isEmpty()) issues.add("Add test cases");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
