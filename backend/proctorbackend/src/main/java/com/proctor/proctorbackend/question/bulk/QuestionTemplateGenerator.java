package com.proctor.proctorbackend.question.bulk;

import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * Builds the sample .docx examiners download to see how a bulk question file is written.
 * The example questions must stay parseable by {@link TemplateQuestionParser}.
 */
@Component
public class QuestionTemplateGenerator {

    private static final List<String> HOW_TO = List.of(
            "• Start every question with Q and its number: Q1. Q2. Q3. ...",
            "• Put the type and marks in square brackets: [MCQ] [2 marks]. Types: MCQ, TRUE_FALSE, FILL_BLANK, DESCRIPTIVE, CODING.",
            "• No marks written means 1 mark. Add [Track: SDE1] to limit a question to one track; otherwise it is COMMON.",
            "• MCQ options go on their own lines: A) ... B) ... C) ... D) ...",
            "• Write the correct answer on an \"Answer:\" line. DESCRIPTIVE questions need no answer.",
            "• For CODING, add [Language: java] and one \"Test case: input => output\" line per test case.",
            "• Leave an empty line between questions. You will review everything before it is saved.");

    private static final List<List<String>> EXAMPLES = List.of(
            List.of("Q1. [MCQ] [2 marks] What is the capital of France?",
                    "A) Paris", "B) London", "C) Berlin", "D) Rome", "Answer: A"),
            List.of("Q2. [TRUE_FALSE] [1 mark] The sun rises in the west.",
                    "Answer: False"),
            List.of("Q3. [FILL_BLANK] [1 mark] Plants make food by ________.",
                    "Answer: photosynthesis"),
            List.of("Q4. [DESCRIPTIVE] [5 marks] Explain the water cycle.",
                    "Max words: 200"),
            List.of("Q5. [CODING] [10 marks] [Language: java] Print the sum of two numbers.",
                    "Test case: 2 3 => 5", "Test case: 10 20 => 30"));

    private volatile byte[] cached;

    public byte[] sampleDocx() {
        byte[] b = cached;
        if (b == null) {
            b = build();
            cached = b;
        }
        return b.clone();
    }

    private static byte[] build() {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph title = doc.createParagraph();
            title.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun t = title.createRun();
            t.setBold(true);
            t.setFontSize(16);
            t.setText("Question Upload Template");

            XWPFRun h = doc.createParagraph().createRun();
            h.setBold(true);
            h.setText("How to use (you can delete this part)");
            for (String line : HOW_TO) doc.createParagraph().createRun().setText(line);
            doc.createParagraph();

            XWPFRun q = doc.createParagraph().createRun();
            q.setBold(true);
            q.setText("Questions (replace these examples with your own)");
            doc.createParagraph();

            for (List<String> example : EXAMPLES) {
                for (String line : example) doc.createParagraph().createRun().setText(line);
                doc.createParagraph();
            }
            doc.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
