package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.question.QuestionType;
import com.proctor.proctorbackend.question.bulk.dto.DraftQuestion;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DraftQuestionCheckerTest {

    private static final Map<String, String> FOUR = Map.of("A", "Paris", "B", "London", "C", "Berlin", "D", "Rome");

    private final DraftQuestionChecker checker = new DraftQuestionChecker();

    private List<String> check(DraftQuestion d) {
        List<String> issues = checker.check(d);
        assertThat(d.getIssues()).isEqualTo(issues);
        return issues;
    }

    private static DraftQuestion draft(QuestionType type, String text) {
        return DraftQuestion.builder().questionType(type).questionText(text).marks(1).build();
    }

    private static DraftQuestion mcq(Map<String, String> options, String answer) {
        DraftQuestion d = draft(QuestionType.MCQ, "Q?");
        d.setOptions(new HashMap<>(options));
        d.setCorrectOption(answer);
        return d;
    }

    private static DraftQuestion tf(String answer) {
        DraftQuestion d = draft(QuestionType.TRUE_FALSE, "Q?");
        d.setCorrectOption(answer);
        return d;
    }

    private static DraftQuestion fill(String answer) {
        DraftQuestion d = draft(QuestionType.FILL_BLANK, "Q?");
        d.setCorrectOption(answer);
        return d;
    }

    private static DraftQuestion desc() { return desc("Explain."); }

    private static DraftQuestion desc(String text) { return draft(QuestionType.DESCRIPTIVE, text); }

    private static DraftQuestion coding(Map<String, Object> metadata) {
        DraftQuestion d = draft(QuestionType.CODING, "Q?");
        d.setMetadata(new HashMap<>(metadata));
        return d;
    }

    @Test void mcq_valid()              { assertThat(check(mcq(FOUR, "B"))).isEmpty(); }
    @Test void mcq_missingAnswer()      { assertThat(check(mcq(FOUR, null))).containsExactly("Answer missing"); }
    @Test void mcq_answerNotAnOption()  { assertThat(check(mcq(FOUR, "E"))).containsExactly("Answer 'E' is not one of the options"); }
    @Test void mcq_answerAsOptionText() { var d = mcq(FOUR, "paris"); assertThat(check(d)).isEmpty(); assertThat(d.getCorrectOption()).isEqualTo("A"); }
    @Test void mcq_lowercaseKey()       { var d = mcq(FOUR, "b"); assertThat(check(d)).isEmpty(); assertThat(d.getCorrectOption()).isEqualTo("B"); }
    @Test void mcq_lowercaseOptionKeys() { var d = mcq(Map.of("a", "w", "b", "x", "c", "y", "d", "z"), "B"); assertThat(check(d)).isEmpty(); assertThat(d.getOptions()).containsOnlyKeys("A", "B", "C", "D"); }
    @Test void mcq_twoOptions()         { assertThat(check(mcq(Map.of("A", "x", "B", "y"), "A"))).containsExactly("MCQ needs options A, B, C and D"); }
    @Test void mcq_blankOption()        { var o = new HashMap<>(FOUR); o.put("C", " "); assertThat(check(mcq(o, "A"))).containsExactly("MCQ needs options A, B, C and D"); }
    @Test void mcq_fifthOption()        { var o = new HashMap<>(FOUR); o.put("E", "Oslo"); assertThat(check(mcq(o, "A"))).containsExactly("MCQ supports options A to D only"); }
    @Test void tf_badAnswer()           { assertThat(check(tf("maybe"))).containsExactly("Answer must be True or False"); }
    @Test void tf_normalises()          { var d = tf("TRUE"); check(d); assertThat(d.getCorrectOption()).isEqualTo("True"); }
    @Test void fill_missingAnswer()     { assertThat(check(fill(null))).containsExactly("Answer missing"); }
    @Test void descriptive_noAnswerOk() { assertThat(check(desc())).isEmpty(); }
    @Test void coding_noTestCases()     { assertThat(check(coding(Map.of("language", "java")))).containsExactly("Add test cases"); }
    @Test void coding_emptyTestCases()  { assertThat(check(coding(Map.of("language", "java", "testCases", List.of())))).containsExactly("Add test cases"); }
    @Test void coding_noLanguage()      { assertThat(check(coding(Map.of("testCases", List.of(Map.of("input", "1", "expectedOutput", "1")))))).containsExactly("Add language"); }
    @Test void longText()               { assertThat(check(desc("x".repeat(2001)))).containsExactly("Question text is longer than 2000 characters"); }
    @Test void blankText()              { assertThat(check(desc(" "))).containsExactly("Question text missing"); }
    @Test void missingType()            { var d = desc(); d.setQuestionType(null); assertThat(check(d)).containsExactly("Question type missing"); }

    @Test void defaults() {
        var d = desc();
        d.setMarks(null);
        d.setTrack(null);
        check(d);
        assertThat(d.getMarks()).isEqualTo(1);
        assertThat(d.getTrack()).isEqualTo("COMMON");
    }
}
