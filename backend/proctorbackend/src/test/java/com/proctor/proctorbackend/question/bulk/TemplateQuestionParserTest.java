package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.question.QuestionType;
import com.proctor.proctorbackend.question.bulk.dto.DraftQuestion;
import com.proctor.proctorbackend.question.bulk.dto.TemplateParseResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TemplateQuestionParserTest {

    private final TemplateQuestionParser parser = new TemplateQuestionParser(new DraftQuestionChecker());

    private DraftQuestion only(String text) {
        List<DraftQuestion> qs = parser.parse(text).questions();
        assertThat(qs).hasSize(1);
        return qs.get(0);
    }

    @Test
    void parsesAllFiveSampleTypes() {
        byte[] sample = new QuestionTemplateGenerator().sampleDocx();
        String text = new DocumentTextExtractor().extract(sample, "question-upload-template.docx").text();

        TemplateParseResult r = parser.parse(text);

        assertThat(r.accepted()).isTrue();
        List<DraftQuestion> qs = r.questions();
        assertThat(qs).extracting(DraftQuestion::getQuestionType).containsExactly(
                QuestionType.MCQ, QuestionType.TRUE_FALSE, QuestionType.FILL_BLANK,
                QuestionType.DESCRIPTIVE, QuestionType.CODING);
        assertThat(qs).allSatisfy(q -> assertThat(q.getIssues()).isEmpty());

        DraftQuestion mcq = qs.get(0);
        assertThat(mcq.getQuestionText()).isEqualTo("What is the capital of France?");
        assertThat(mcq.getOptions()).containsExactly(
                Map.entry("A", "Paris"), Map.entry("B", "London"), Map.entry("C", "Berlin"), Map.entry("D", "Rome"));
        assertThat(mcq.getCorrectOption()).isEqualTo("A");
        assertThat(mcq.getMarks()).isEqualTo(2);

        assertThat(qs.get(1).getCorrectOption()).isEqualTo("False");
        assertThat(qs.get(2).getCorrectOption()).isEqualTo("photosynthesis");
        assertThat(qs.get(3).getMetadata()).containsEntry("maxWords", 200);
        assertThat(qs.get(3).getMarks()).isEqualTo(5);

        DraftQuestion coding = qs.get(4);
        assertThat(coding.getMetadata()).containsEntry("language", "java");
        @SuppressWarnings("unchecked")
        List<Map<String, String>> tcs = (List<Map<String, String>>) coding.getMetadata().get("testCases");
        assertThat(tcs).hasSize(2);
        assertThat(tcs.get(0)).isEqualTo(Map.of("input", "2 3", "expectedOutput", "5"));
        assertThat(coding.getMarks()).isEqualTo(10);
    }

    @Test
    void aliases() {
        DraftQuestion q = only("1) [tf] [1 m] X\nAns: true");
        assertThat(q.getQuestionType()).isEqualTo(QuestionType.TRUE_FALSE);
        assertThat(q.getCorrectOption()).isEqualTo("True");
        assertThat(q.getMarks()).isEqualTo(1);
        assertThat(q.getQuestionText()).isEqualTo("X");
    }

    @Test
    void inlineOptions() {
        DraftQuestion q = only("Q1. Capital?\nA) Paris B) London C) Berlin D) Rome\nAnswer: B");
        assertThat(q.getQuestionType()).isEqualTo(QuestionType.MCQ);
        assertThat(q.getOptions()).containsExactly(
                Map.entry("A", "Paris"), Map.entry("B", "London"), Map.entry("C", "Berlin"), Map.entry("D", "Rome"));
        assertThat(q.getCorrectOption()).isEqualTo("B");
    }

    @Test
    void parenLowercaseOptions() {
        DraftQuestion q = only("Q1. Pick one\n(a) x\n(b) y\nCorrect: b");
        assertThat(q.getOptions()).containsOnlyKeys("A", "B");
        assertThat(q.getCorrectOption()).isEqualTo("B");
    }

    @Test
    void answerAsText() {
        DraftQuestion q = only("Q1. Capital?\nA) Paris\nB) London\nC) Berlin\nD) Rome\nAnswer: Paris");
        assertThat(q.getCorrectOption()).isEqualTo("A");
        assertThat(q.getIssues()).isEmpty();
    }

    @Test
    void multiLineQuestionText() {
        DraftQuestion q = only("Q1. [DESC] Line one\nline two");
        assertThat(q.getQuestionType()).isEqualTo(QuestionType.DESCRIPTIVE);
        assertThat(q.getQuestionText()).isEqualTo("Line one\nline two");
    }

    @Test
    void missingAnswerFlagged() {
        TemplateParseResult r = parser.parse("Q1. [MCQ] Capital?\nA) Paris\nB) London\nC) Berlin\nD) Rome");
        assertThat(r.questions().get(0).getIssues()).containsExactly("Answer missing");
        assertThat(r.cleanBlocks()).isZero();
    }

    @Test
    void trackTag() {
        assertThat(only("Q1. [DESC] [Track: SDE1] Explain").getTrack()).isEqualTo("SDE1");
    }

    @Test
    void defaultsApplied() {
        DraftQuestion q = only("Q1. [DESC] Explain");
        assertThat(q.getMarks()).isEqualTo(1);
        assertThat(q.getTrack()).isEqualTo("COMMON");
    }

    @Test
    void hindiText() {
        DraftQuestion q = only("Q1. [FILL] भारत की राजधानी ____ है\nAnswer: दिल्ली");
        assertThat(q.getQuestionText()).isEqualTo("भारत की राजधानी ____ है");
        assertThat(q.getCorrectOption()).isEqualTo("दिल्ली");
    }

    @Test
    void textBeforeFirstQuestionIgnored() {
        TemplateParseResult r = parser.parse("Mid-term exam 2026\nAnswer all questions.\n\nQ1. [TF] Sky is blue\nAnswer: True");
        assertThat(r.blocksFound()).isEqualTo(1);
        assertThat(r.questions().get(0).getQuestionText()).isEqualTo("Sky is blue");
    }

    @Test
    void proseIsNotAccepted() {
        TemplateParseResult r = parser.parse("This is a letter to the principal about the annual day.\nRegards, A teacher.");
        assertThat(r.blocksFound()).isZero();
        assertThat(r.accepted()).isFalse();
    }

    @Test
    void mostlyBrokenIsNotAccepted() {
        String text = """
                Q1. [TF] Sky is blue
                Answer: True

                Q2. [MCQ] Missing answer
                A) x
                B) y

                Q3. [MCQ] Missing answer
                A) x
                B) y

                Q4. [FILL] No answer here
                """;
        TemplateParseResult r = parser.parse(text);
        assertThat(r.blocksFound()).isEqualTo(4);
        assertThat(r.cleanBlocks()).isEqualTo(1);
        assertThat(r.accepted()).isFalse();
    }

    @Test
    void untaggedPlainLineIsNotClean() {
        // "1. Introduction" style headings have neither tag nor options: not counted as clean
        TemplateParseResult r = parser.parse("1. Introduction\nSome text\n2. Background\nMore text");
        assertThat(r.blocksFound()).isEqualTo(2);
        assertThat(r.cleanBlocks()).isZero();
        assertThat(r.accepted()).isFalse();
    }

    @Test
    void optionMentioningOtherLabelsIsNotSplit() {
        DraftQuestion q = only("Q1. [MCQ] Which are capitals?\nA) Paris\nB) Rome\nC) Neither\nD) Both (a) and (b)\nAnswer: D");
        assertThat(q.getOptions()).containsExactly(
                Map.entry("A", "Paris"), Map.entry("B", "Rome"), Map.entry("C", "Neither"), Map.entry("D", "Both (a) and (b)"));
        assertThat(q.getCorrectOption()).isEqualTo("D");
        assertThat(q.getIssues()).isEmpty();
        assertThat(q.getNotes()).isEmpty();
    }

    @Test
    void inlineOptionsMentioningLabels() {
        DraftQuestion q = only("Q1. [MCQ] Pick\nA) x B) y C) z D) Both (a) and (b)\nAnswer: A");
        assertThat(q.getOptions()).containsExactly(
                Map.entry("A", "x"), Map.entry("B", "y"), Map.entry("C", "z"), Map.entry("D", "Both (a) and (b)"));
    }

    @Test
    void duplicateOptionIsKeptAndNoted() {
        DraftQuestion q = only("Q1. [MCQ] Pick\nA) w\nB) x\nC) y\nD) z\nA) again\nAnswer: A");
        assertThat(q.getOptions()).containsEntry("A", "w");
        assertThat(q.getNotes()).containsExactly("Option 'A' appears twice: check the options");
        TemplateParseResult r = parser.parse("Q1. [MCQ] Pick\nA) w\nB) x\nC) y\nD) z\nA) again\nAnswer: A");
        assertThat(r.cleanBlocks()).isZero();
    }

    @Test
    void numberedInstructionIsNotedAsMaybeNotAQuestion() {
        TemplateParseResult r = parser.parse("1. All questions are compulsory.\n2. [TF] Sky is blue\nAnswer: True");
        assertThat(r.questions().get(0).getNotes()).containsExactly("Check: is this a question?");
        assertThat(r.questions().get(1).getNotes()).isEmpty();
    }

    @Test
    void taggedDescriptiveHasNoNote() {
        assertThat(only("Q1. [DESC] Explain").getNotes()).isEmpty();
    }

    @Test
    void capsAt200() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 250; i++) sb.append("Q").append(i).append(". [TF] S").append(i).append("\nAnswer: True\n");
        TemplateParseResult r = parser.parse(sb.toString());
        assertThat(r.blocksFound()).isEqualTo(250);
        assertThat(r.questions()).hasSize(200);
    }

    @Test
    void longPathologicalLines_parseQuickly() {
        String spaces = " ".repeat(30_000);
        String text = "Q1. [CODING] [Language: java] Add\n"
                + "Test case:" + spaces + "1" + spaces + "x\n"          // no "=>": worst case for backtracking
                + "Language:" + spaces + "x" + spaces + "y\n"
                + "Test case: 1 2 => 3";
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () -> {
            DraftQuestion q = parser.parse(text).questions().get(0);
            assertThat(q.getMetadata().get("testCases"))
                    .isEqualTo(List.of(Map.of("input", "1 2", "expectedOutput", "3")));
        });
    }

    @Test
    void testCase_splitsOnFirstArrow_andTrims() {
        DraftQuestion q = parser.parse("Q1. [CODING] [Language: java] Add\nTest case:   a => b => c  ").questions().get(0);
        assertThat(q.getMetadata().get("testCases"))
                .isEqualTo(List.of(Map.of("input", "a", "expectedOutput", "b => c")));
    }
}
