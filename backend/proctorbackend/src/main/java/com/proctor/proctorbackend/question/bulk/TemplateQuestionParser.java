package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.question.QuestionType;
import com.proctor.proctorbackend.question.bulk.dto.DraftQuestion;
import com.proctor.proctorbackend.question.bulk.dto.TemplateParseResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads question files written in the bulk-upload template (see {@link QuestionTemplateGenerator}).
 * Lenient about numbering, option labels and answer keywords; anything it cannot place is
 * either kept as question text or left for the examiner to fix in the preview.
 */
@Component
@RequiredArgsConstructor
public class TemplateQuestionParser {

    public static final int MAX_QUESTIONS = 200;

    private static final int CI = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern QUESTION_START = Pattern.compile("^\\s*(?:Q\\s*)?(\\d+)\\s*[.)]\\s+(.*)$", CI);
    private static final Pattern TAG = Pattern.compile("\\[([^\\]]*)]");
    private static final Pattern MARKS_TAG = Pattern.compile("^(\\d+)\\s*(?:marks?|m)$", CI);
    private static final Pattern TRACK_TAG = Pattern.compile("^track\\s*:\\s*(.+)$", CI);
    private static final Pattern LANGUAGE_TAG = Pattern.compile("^language\\s*:\\s*(.+)$", CI);
    private static final Pattern OPTION = Pattern.compile("^\\s*\\(?([A-Ha-h])[).]\\s+(.+)$");
    private static final Pattern ANSWER = Pattern.compile("^\\s*(?:answer|ans|correct)\\s*[:\\-]\\s*(.+)$", CI);
    private static final Pattern MAX_WORDS = Pattern.compile("^\\s*max\\s*words\\s*:\\s*(\\d+)\\s*$", CI);
    // Only the label is matched by regex; the rest is split and trimmed in code. Lazy groups
    // followed by \s* backtrack quadratically on long lines of spaces.
    private static final Pattern TEST_CASE = Pattern.compile("^\\s*test\\s*case\\s*:(.*)$", CI);
    private static final Pattern LANGUAGE_LINE = Pattern.compile("^\\s*language\\s*:(.*)$", CI);

    private static final Map<String, QuestionType> TYPE_ALIASES = Map.ofEntries(
            Map.entry("MCQ", QuestionType.MCQ),
            Map.entry("TRUE_FALSE", QuestionType.TRUE_FALSE),
            Map.entry("TRUE/FALSE", QuestionType.TRUE_FALSE),
            Map.entry("TF", QuestionType.TRUE_FALSE),
            Map.entry("T/F", QuestionType.TRUE_FALSE),
            Map.entry("FILL_BLANK", QuestionType.FILL_BLANK),
            Map.entry("FILL", QuestionType.FILL_BLANK),
            Map.entry("FIB", QuestionType.FILL_BLANK),
            Map.entry("DESCRIPTIVE", QuestionType.DESCRIPTIVE),
            Map.entry("DESC", QuestionType.DESCRIPTIVE),
            Map.entry("CODING", QuestionType.CODING));

    private final DraftQuestionChecker checker;

    public TemplateParseResult parse(String text) {
        List<List<String>> blocks = splitBlocks(text == null ? "" : text);
        List<DraftQuestion> questions = new ArrayList<>();
        int clean = 0;
        for (List<String> block : blocks) {
            Parsed p = parseBlock(block);
            if (p.clean) clean++;
            if (questions.size() < MAX_QUESTIONS) questions.add(p.draft);
        }
        return new TemplateParseResult(questions, blocks.size(), clean);
    }

    private static List<List<String>> splitBlocks(String text) {
        List<List<String>> blocks = new ArrayList<>();
        List<String> current = null;
        for (String line : text.split("\\R")) {
            if (QUESTION_START.matcher(line).matches()) {
                current = new ArrayList<>();
                blocks.add(current);
            }
            if (current != null) current.add(line);
        }
        return blocks;
    }

    private record Parsed(DraftQuestion draft, boolean clean) {}

    private Parsed parseBlock(List<String> lines) {
        Matcher start = QUESTION_START.matcher(lines.get(0));
        if (!start.matches()) throw new IllegalStateException("block must start with a question line");

        QuestionType type = null;
        Integer marks = null;
        String track = null;
        Map<String, Object> metadata = new LinkedHashMap<>();
        Map<String, String> options = new LinkedHashMap<>();
        List<Map<String, String>> testCases = new ArrayList<>();
        String answer = null;
        List<String> notes = new ArrayList<>();

        // ---- tags on the first line
        StringBuilder firstLine = new StringBuilder();
        Matcher tags = TAG.matcher(start.group(2));
        int last = 0;
        while (tags.find()) {
            String tag = tags.group(1).trim();
            String upper = tag.toUpperCase(Locale.ROOT).replace(' ', '_');
            Matcher m;
            boolean known = true;
            if (TYPE_ALIASES.containsKey(upper)) {
                type = TYPE_ALIASES.get(upper);
            } else if ((m = MARKS_TAG.matcher(tag)).matches()) {
                marks = Integer.parseInt(m.group(1));
            } else if ((m = TRACK_TAG.matcher(tag)).matches()) {
                track = m.group(1).trim();
            } else if ((m = LANGUAGE_TAG.matcher(tag)).matches()) {
                metadata.put("language", m.group(1).trim());
            } else {
                known = false;
            }
            firstLine.append(start.group(2), last, known ? tags.start() : tags.end());
            last = tags.end();
        }
        firstLine.append(start.group(2).substring(last));
        boolean typeTagged = type != null;

        List<String> textLines = new ArrayList<>();
        addIfNotBlank(textLines, firstLine.toString().replaceAll("\\s{2,}", " "));

        // ---- the rest of the block
        boolean pastText = false;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank()) continue;
            Matcher m;
            if ((m = ANSWER.matcher(line)).matches()) {
                answer = m.group(1).trim();
                pastText = true;
            } else if ((m = MAX_WORDS.matcher(line)).matches()) {
                metadata.put("maxWords", Integer.parseInt(m.group(1)));
                pastText = true;
            } else if ((m = TEST_CASE.matcher(line)).matches() && m.group(1).contains("=>")) {
                String rest = m.group(1);
                int arrow = rest.indexOf("=>");
                testCases.add(Map.of("input", rest.substring(0, arrow).trim(),
                        "expectedOutput", rest.substring(arrow + 2).trim()));
                pastText = true;
            } else if ((m = LANGUAGE_LINE.matcher(line)).matches() && !m.group(1).isBlank()) {
                metadata.put("language", m.group(1).trim());
                pastText = true;
            } else if (OPTION.matcher(line).matches()) {
                for (String[] option : splitOptions(line.trim())) {
                    if (options.containsKey(option[0])) {
                        notes.add("Option '" + option[0] + "' appears twice: check the options");
                    } else {
                        options.put(option[0], option[1]);
                    }
                }
                pastText = true;
            } else if (!pastText) {
                addIfNotBlank(textLines, line.trim());
            }
        }

        if (!testCases.isEmpty()) metadata.put("testCases", testCases);
        if (type == null) type = inferType(options, answer);

        DraftQuestion draft = DraftQuestion.builder()
                .questionType(type)
                .questionText(String.join("\n", textLines))
                .options(type == QuestionType.MCQ ? options : null)
                .correctOption(answer)
                .metadata(metadata.isEmpty() ? null : metadata)
                .marks(marks)
                .track(track)
                .build();
        List<String> issues = checker.check(draft);
        if (!typeTagged && options.isEmpty() && answer == null && metadata.isEmpty()) {
            // e.g. "1. All questions are compulsory." in the paper's instructions
            notes.add("Check: is this a question?");
        }
        draft.setNotes(notes);
        boolean clean = (typeTagged || !options.isEmpty()) && issues.isEmpty() && notes.isEmpty();
        return new Parsed(draft, clean);
    }

    /**
     * Splits an option line into {key, text} pairs. A line holds several options only when
     * the labels run in order from the first one ("A) x B) y C) z"), so text such as
     * "D) Both (a) and (b)" stays one option.
     */
    private static List<String[]> splitOptions(String line) {
        Matcher first = OPTION.matcher(line);
        if (!first.matches()) return List.of();
        char key = Character.toUpperCase(first.group(1).charAt(0));
        String rest = first.group(2);
        List<String[]> out = new ArrayList<>();
        while (true) {
            char next = (char) (key + 1);
            Pattern nextLabel = Pattern.compile("\\s\\(?[" + next + Character.toLowerCase(next) + "][).]\\s+");
            Matcher m = next <= 'H' ? nextLabel.matcher(rest) : null;
            if (m == null || !m.find()) {
                out.add(new String[]{String.valueOf(key), rest.trim()});
                return out;
            }
            out.add(new String[]{String.valueOf(key), rest.substring(0, m.start()).trim()});
            rest = rest.substring(m.end());
            key = next;
        }
    }

    private static QuestionType inferType(Map<String, String> options, String answer) {
        if (!options.isEmpty()) return QuestionType.MCQ;
        if (answer == null) return QuestionType.DESCRIPTIVE;
        if (answer.equalsIgnoreCase("true") || answer.equalsIgnoreCase("false")) return QuestionType.TRUE_FALSE;
        return QuestionType.FILL_BLANK;
    }

    private static void addIfNotBlank(List<String> list, String s) {
        if (s != null && !s.isBlank()) list.add(s.trim());
    }
}
