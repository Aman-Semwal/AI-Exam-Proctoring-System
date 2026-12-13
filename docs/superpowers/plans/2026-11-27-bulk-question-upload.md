# Bulk Question Upload Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Examiners upload a .docx/.pdf, review the parsed draft questions in a preview, and save them to an exam in one go.

**Architecture:** A new package `com.proctor.proctorbackend.question.bulk` handles parsing. It extracts text with POI/PDFBox, then runs a lenient template parser. If the result is poor, it falls back to Gemini behind a `QuestionExtractor` interface. Parsing never saves. Bulk save is a new all-or-nothing method on the existing `QuestionServiceImpl`, so it reuses `validateByType` and the access checks. The React preview edits the drafts client-side and posts them back.

**Tech Stack:** Spring Boot 3.3 / Java, Apache POI 5.4 (present), Apache PDFBox 3.0.x (new), Bucket4j (present), Spring `RestClient`, JUnit 5 + Mockito, React (Vite).

**Spec:** `docs/superpowers/specs/2026-11-27-bulk-question-upload-design.md`

## Global Constraints

- Roles for every bulk endpoint except the template download: `EXAM_CREATOR`, `ORG_ADMIN`, `SUPER_ADMIN`. Every exam-scoped call also runs `validateStaffExamAccess`.
- Max file 10 MB: `spring.servlet.multipart.max-file-size=10MB`, `max-request-size=11MB`.
- Max 200 questions per parse and per save.
- `questionText` max 2000 chars. Longer text is flagged as an issue, never cut.
- Defaults: marks = 1, track = `"COMMON"`.
- Template-accept threshold: blocks found ≥ 1 AND clean blocks / blocks found ≥ 0.70.
- Gemini config: `ai.question-extract.gemini.api-key=${GEMINI_API_KEY:}`, `ai.question-extract.gemini.model=${GEMINI_MODEL:gemini-2.5-flash}` (check the current Flash model name when implementing), `ai.question-extract.gemini.timeout-seconds=${GEMINI_TIMEOUT_SECONDS:90}`. An empty key means AI is off.
- AI parse rate limit: 10 AI parses per user per hour. Template parses are not counted.
- Never log file contents or the API key.
- The parse fallback error text, exact: `This file isn't in the template format. Download the sample template, or ask your admin to enable AI reading.`

## Review Focus

1. **Word auto-numbered lists.** If an examiner uses Word's numbering, the "1." / "A)" labels are not in the paragraph text. The extractor must rebuild the labels, or the template parser finds nothing. Tested in Task 2.
2. **Questions inside a Word table.** `XWPFDocument.getParagraphs()` skips tables. The extractor must walk body elements, including table cells, in order. Tested in Task 2.
3. **Options on one line** in PDF text (`A) Paris B) London C) Berlin D) Rome`) must split into 4 options. Tested in Task 3.
4. **Answer written as option text** (`Answer: Paris`) or as a lowercase key (`ans: a`) must map to key `A`. Tested in Task 3.
5. **Two people editing at once.** Questions added through the single-add form while a preview is open must not be duplicated or lost by bulk save. Bulk save only inserts, so this holds. Tested in Task 5 (`saveAll_onlyInserts`).

---

### Task 1: DTOs and draft checker

**Files:**
- Create: `backend/proctorbackend/src/main/java/com/proctor/proctorbackend/question/bulk/dto/DraftQuestion.java`
- Create: `.../question/bulk/dto/ParseResult.java`
- Create: `.../question/bulk/dto/ParseSource.java`
- Create: `.../question/bulk/DraftQuestionChecker.java`
- Test: `backend/proctorbackend/src/test/java/com/proctor/proctorbackend/question/bulk/DraftQuestionCheckerTest.java`

**Interfaces:**
- Produces: `DraftQuestion`, a Lombok `@Data @Builder @NoArgsConstructor @AllArgsConstructor` class with fields `QuestionType questionType; String questionText; Map<String,String> options; String correctOption; Map<String,Object> metadata; Integer marks; String track; List<String> issues`.
- Produces: `enum ParseSource { TEMPLATE, AI }`.
- Produces: `record ParseResult(ParseSource source, List<DraftQuestion> questions, List<String> warnings)`.
- Produces: `DraftQuestionChecker`, a `@Component` with `List<String> check(DraftQuestion d)`. It returns the issue strings and never throws. It also fills defaults (marks 1, track COMMON, uppercase option keys, TRUE_FALSE answer normalised to `True`/`False`, MCQ answer given as option text mapped to its key).

- [ ] **Step 1: Write the failing tests.** These are the rules the checker enforces, mirroring `QuestionServiceImpl.validateByType`:

```java
@Test void mcq_missingAnswer()      { assertThat(check(mcq(Map.of("A","x","B","y"), null))).containsExactly("Answer missing"); }
@Test void mcq_answerNotAnOption()  { assertThat(check(mcq(Map.of("A","x","B","y"), "C"))).containsExactly("Answer 'C' is not one of the options"); }
@Test void mcq_answerAsOptionText() { var d = mcq(Map.of("A","Paris","B","London"), "paris"); assertThat(check(d)).isEmpty(); assertThat(d.getCorrectOption()).isEqualTo("A"); }
@Test void mcq_lowercaseKey()       { var d = mcq(Map.of("A","x","B","y"), "b"); assertThat(check(d)).isEmpty(); assertThat(d.getCorrectOption()).isEqualTo("B"); }
@Test void mcq_oneOption()          { assertThat(check(mcq(Map.of("A","x"), "A"))).contains("MCQ needs at least 2 options"); }
@Test void tf_badAnswer()           { assertThat(check(tf("maybe"))).containsExactly("Answer must be True or False"); }
@Test void tf_normalises()          { var d = tf("TRUE"); check(d); assertThat(d.getCorrectOption()).isEqualTo("True"); }
@Test void fill_missingAnswer()     { assertThat(check(fill(null))).containsExactly("Answer missing"); }
@Test void descriptive_noAnswerOk() { assertThat(check(desc())).isEmpty(); }
@Test void coding_noTestCases()     { assertThat(check(coding(Map.of("language","java")))).containsExactly("Add test cases"); }
@Test void coding_noLanguage()      { assertThat(check(coding(Map.of("testCases", List.of())))).contains("Add language"); }
@Test void longText()               { assertThat(check(desc("x".repeat(2001)))).containsExactly("Question text is longer than 2000 characters"); }
@Test void blankText()              { assertThat(check(desc(" "))).containsExactly("Question text missing"); }
@Test void defaults()               { var d = desc(); d.setMarks(null); d.setTrack(null); check(d); assertThat(d.getMarks()).isEqualTo(1); assertThat(d.getTrack()).isEqualTo("COMMON"); }
```
`check(d)` calls `new DraftQuestionChecker().check(d)` and also asserts `d.getIssues()` equals the returned list. The `mcq/tf/fill/desc/coding` helpers build drafts with marks 1.

- [ ] **Step 2: Run them and confirm they fail.** Run `cd backend/proctorbackend && ./mvnw -q test -Dtest=DraftQuestionCheckerTest`. Expected: compilation failure.

- [ ] **Step 3: Implement the DTOs and `DraftQuestionChecker.check`.** `check` sets `d.setIssues(list)` before returning. The issue strings must match the tests exactly, because the frontend shows them.

- [ ] **Step 4: Run them and confirm they pass.** Same command. Expected: PASS.

- [ ] **Step 5: Commit.** `git commit -m "feat(questions): draft question DTOs and checker for bulk upload"`

---

### Task 2: Document text extraction (POI + PDFBox)

**Files:**
- Modify: `backend/proctorbackend/pom.xml`. Add `org.apache.pdfbox:pdfbox:3.0.3`, next to the POI dependency.
- Create: `.../question/bulk/DocumentTextExtractor.java`
- Create: `.../question/bulk/dto/ExtractedDocument.java`
- Test: `.../question/bulk/DocumentTextExtractorTest.java`

**Interfaces:**
- Produces: `enum DocKind { DOCX, PDF }`, nested in `ExtractedDocument`.
- Produces: `record ExtractedDocument(DocKind kind, String text, boolean hasTextLayer, byte[] bytes)`.
- Produces: `DocumentTextExtractor`, a `@Component` with `ExtractedDocument extract(byte[] bytes, String filename)`. It throws `BadRequestException` on: empty input, `"Only .docx and .pdf files are supported"` when the extension and magic bytes don't agree (PDF must start with `%PDF-`; DOCX must be a ZIP with `word/document.xml`), and `"Files with macros are not supported"` when the ZIP holds `word/vbaProject.bin`.

- [ ] **Step 1: Write the failing tests.** Build the .docx fixtures in the test with `XWPFDocument`, and the PDFs with PDFBox `PDDocument` + `PDPageContentStream`, so there are no binary fixtures in the repo.

```java
@Test void docx_plainParagraphs()   // "Q1. [MCQ] Hi" / "A) x" → text contains both lines, in order, separated by \n
@Test void docx_tableCells()        // question lines inside a 1-col table → present in text, in document order
@Test void docx_autoNumberedList()  // paragraphs numbered with a decimal list ("Q%1." level 0) and a letter list ("%1)" upperLetter)
                                    // → text has "Q1. ...", "Q2. ..." and "A) ...", "B) ..." prefixes
@Test void pdf_text()               // one-page PDF with "Q1. [TRUE_FALSE] Sky is blue" → hasTextLayer true, text contains it
@Test void pdf_noText()             // PDF with only an image or blank page → hasTextLayer false
@Test void rejects_txtRenamedToPdf()      // "hello".getBytes(), "a.pdf" → BadRequestException("Only .docx and .pdf files are supported")
@Test void rejects_docm()                 // zip containing word/vbaProject.bin, "a.docx" → BadRequestException("Files with macros are not supported")
```

- [ ] **Step 2: Run them and confirm they fail.** Run `./mvnw -q test -Dtest=DocumentTextExtractorTest`. Expected: compile failure.

- [ ] **Step 3: Implement `extract`.**
  - **DOCX:** iterate `doc.getBodyElements()`. For each `XWPFParagraph`, write the text. For each `XWPFTable`, write the text of every cell's paragraphs. Join with `\n`. For numbered paragraphs (`p.getNumID() != null`), rebuild the label from `p.getNumLevelText()` and `p.getNumFmt()` (decimal / upperLetter / lowerLetter / upperRoman). Keep a counter per `(numId, ilvl)` that resets the deeper levels, and prefix the label plus a space.
  - **PDF:** use `Loader.loadPDF(bytes)` with `PDFTextStripper`. `hasTextLayer` = the stripped text has ≥ 20 non-whitespace chars.

- [ ] **Step 4: Run them and confirm they pass.** Same command. Expected: PASS.

- [ ] **Step 5: Commit.** `git commit -m "feat(questions): extract text from docx/pdf for bulk upload"`

---

### Task 3: Template parser + sample template

**Files:**
- Create: `.../question/bulk/TemplateQuestionParser.java`
- Create: `.../question/bulk/dto/TemplateParseResult.java`
- Create: `.../question/bulk/QuestionTemplateGenerator.java`
- Test: `.../question/bulk/TemplateQuestionParserTest.java`

**Interfaces:**
- Consumes: `DraftQuestionChecker.check` (Task 1).
- Produces: `record TemplateParseResult(List<DraftQuestion> questions, int blocksFound, int cleanBlocks)` with `boolean accepted()`. `accepted()` is `blocksFound >= 1 && cleanBlocks >= 0.70 * blocksFound`. A block is clean when it has a type tag or options, and no checker issues.
- Produces: `TemplateQuestionParser`, a `@Component` with `TemplateParseResult parse(String text)`.
- Produces: `QuestionTemplateGenerator`, a `@Component` with `byte[] sampleDocx()`. It builds the sample with POI once, caches it, and returns a copy. Its content is the "How to use" block plus Q1–Q5, exactly as in the spec's "Template format" section.

Grammar. The regexes are case-insensitive and allow whitespace around punctuation.
- **Question start:** `^\s*(?:Q\s*)?(\d+)\s*[.)]\s+(.*)`. Text up to the next start or the end belongs to this block.
- **Tags on the first line:** each `[...]`, and they are removed from the text:
  - type: `MCQ | TRUE_FALSE | TF | T/F | FILL_BLANK | FILL | FIB | DESCRIPTIVE | DESC | CODING`
  - marks: `(\d+)\s*(marks?|m)`
  - `Track:\s*(.+)`
  - `Language:\s*(.+)`
- **Option line:** `^\s*\(?([A-Ha-h])[).]\s+(.+)`. Several options on one line are split on `\s(?=\(?[A-Ha-h][).]\s)`.
- **Answer line:** `^\s*(?:Answer|Ans|Correct)\s*[:\-]\s*(.+)`
- **`Max words:\s*(\d+)`** → `metadata.maxWords` (Integer).
- **`Test case:\s*(.*?)\s*=>\s*(.*)`** → appended to `metadata.testCases` as `{input, output}`. Also set `metadata.language` from the tag.
- **Other non-blank lines** before the first option or answer are added to the question text, joined with `\n`. Lines after that are ignored.
- **Type inference when there's no tag:** has options → MCQ; answer is true/false → TRUE_FALSE; else DESCRIPTIVE.

- [ ] **Step 1: Write the failing tests.**

```java
@Test void parsesAllFiveSampleTypes()   // parse(text of QuestionTemplateGenerator.sampleDocx() via DocumentTextExtractor)
                                        // → 5 questions; types MCQ,TRUE_FALSE,FILL_BLANK,DESCRIPTIVE,CODING; all issues empty; accepted()
                                        // MCQ: options {A:Paris,B:London,C:Berlin,D:Rome}, correctOption "A", marks 2
                                        // DESCRIPTIVE metadata.maxWords == 200; CODING metadata.language "java", testCases size 2, [0] = {input:"2 3", output:"5"}
@Test void aliases()                    // "1) [tf] [1 m] X\nAns: true" → TRUE_FALSE, correctOption "True", marks 1
@Test void inlineOptions()              // "Q1. Capital?\nA) Paris B) London C) Berlin D) Rome\nAnswer: B" → 4 options, correctOption "B"
@Test void parenLowercaseOptions()      // "(a) x" / "(b) y" + "Correct: b" → keys A,B; correctOption "B"
@Test void answerAsText()               // options A) Paris B) London, "Answer: Paris" → correctOption "A"
@Test void multiLineQuestionText()      // "Q1. [DESC] Line one\nline two" → questionText "Line one\nline two"
@Test void missingAnswerFlagged()       // MCQ without Answer → issues ["Answer missing"], cleanBlocks 0
@Test void trackTag()                   // "[Track: SDE1]" → track "SDE1"
@Test void defaultsApplied()            // no marks / no track → 1, "COMMON"
@Test void hindiText()                  // "Q1. [FILL] भारत की राजधानी ____ है\nAnswer: दिल्ली" → text and answer kept verbatim
@Test void proseIsNotAccepted()         // a paragraph of plain prose → blocksFound 0, accepted() false
@Test void mostlyBrokenIsNotAccepted()  // 4 blocks, 1 clean → accepted() false
@Test void capsAt200()                  // 250 blocks → 200 questions returned (truncation reported by the service, not here)
```

- [ ] **Step 2: Run them and confirm they fail.** Run `./mvnw -q test -Dtest=TemplateQuestionParserTest`. Expected: compile failure.

- [ ] **Step 3: Implement `QuestionTemplateGenerator.sampleDocx()` and `TemplateQuestionParser.parse`**, following the grammar above. The parser runs `checker.check` on every draft.

- [ ] **Step 4: Run them and confirm they pass.** Same command. Expected: PASS.

- [ ] **Step 5: Commit.** `git commit -m "feat(questions): lenient template parser and sample template"`

---

### Task 4: Gemini extractor (optional AI)

**Files:**
- Create: `.../question/bulk/QuestionExtractor.java`
- Create: `.../question/bulk/GeminiQuestionExtractor.java`
- Create: `.../question/bulk/GeminiProperties.java`
- Modify: `backend/proctorbackend/src/main/resources/application.properties`. Add the three `ai.question-extract.gemini.*` keys from Global Constraints, plus the two multipart limits.
- Modify: `backend/.env.example`. Add `GEMINI_API_KEY=` and `GEMINI_MODEL=gemini-2.5-flash`, under a `# Bulk question upload (optional AI)` comment.
- Test: `.../question/bulk/GeminiQuestionExtractorTest.java`

**Interfaces:**
- Consumes: `ExtractedDocument` (Task 2), `DraftQuestionChecker` (Task 1).
- Produces: `interface QuestionExtractor { boolean isEnabled(); List<DraftQuestion> extract(ExtractedDocument doc); }`.
- Produces: `GeminiQuestionExtractor implements QuestionExtractor`, a `@Component`. `isEnabled()` is true when the key is non-blank. `extract` throws the existing `AiServiceUnavailableException` on timeout, non-2xx or unparseable output.
- Produces: `GeminiProperties`, a `@ConfigurationProperties("ai.question-extract.gemini")` record `(String apiKey, String model, int timeoutSeconds)`.

The call is `POST https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent`:
- header `x-goog-api-key: <key>`, sent in the header and never in the URL, so it can't leak into logs;
- body: `contents[0].parts` = [prompt text, then either `{text: doc.text}` or, when `kind == PDF && !hasTextLayer`, `{inline_data: {mime_type: "application/pdf", data: base64(bytes)}}`];
- `generationConfig: {responseMimeType: "application/json", responseSchema: <array of DraftQuestion without issues>, temperature: 0}`.

Read the result from `candidates[0].content.parts[0].text` and parse it with Jackson into `List<DraftQuestion>`. Skip items that fail to map, and run `checker.check` on each kept item. Cap the list at 200.

Prompt rules, in substance: copy question and option text exactly; never invent an answer that isn't in the document, and leave `correctOption` null instead; option keys are A, B, C…; ignore headers, instructions and page numbers; use the type names from the enum.

- [ ] **Step 1: Write the failing tests.** Use `MockRestServiceServer` bound to the `RestClient.Builder` the extractor uses.

```java
@Test void disabledWhenKeyBlank()     // new GeminiQuestionExtractor(props("", ...)).isEnabled() == false
@Test void sendsTextForTextDocs()     // expect body jsonPath $.contents[0].parts[1].text == doc.text; header x-goog-api-key == "k"; URI has no "key="
@Test void sendsPdfInlineForScans()   // PDF hasTextLayer=false → parts[1].inline_data.mime_type == "application/pdf"
@Test void mapsAndChecks()            // response text = [{"questionType":"MCQ","questionText":"Q","options":{"A":"x","B":"y"},"correctOption":null,"marks":2}]
                                      // → 1 draft, issues ["Answer missing"]
@Test void skipsBadItems()            // one valid item + {"questionType":"ESSAY"} → 1 draft
@Test void non2xxThrows()             // 429 → AiServiceUnavailableException
@Test void garbageThrows()            // parts[0].text = "not json" → AiServiceUnavailableException
```

- [ ] **Step 2: Run them and confirm they fail.** Run `./mvnw -q test -Dtest=GeminiQuestionExtractorTest`. Expected: compile failure.

- [ ] **Step 3: Implement the extractor, the properties and the config changes.** Set the `RestClient` read timeout from `timeoutSeconds`. Enable the properties with `@ConfigurationPropertiesScan`, or with `@EnableConfigurationProperties(GeminiProperties.class)` on the extractor.

- [ ] **Step 4: Run them and confirm they pass**, then run the full suite to make sure the multipart change broke nothing. Run `./mvnw -q test`. Expected: PASS, including the existing bulk-import tests.

- [ ] **Step 5: Commit.** `git commit -m "feat(questions): optional Gemini extractor for non-template uploads"`

---

### Task 5: Bulk save on QuestionService (all-or-nothing)

**Files:**
- Create: `.../question/bulk/dto/BulkSaveRequest.java`
- Create: `.../question/bulk/dto/BulkSaveItemError.java`
- Create: `.../common/exception/BulkValidationException.java`
- Modify: `.../question/QuestionService.java`. Add `createQuestions`.
- Modify: `.../question/QuestionServiceImpl.java`. Implement it next to `createQuestion` (`:35`).
- Modify: `.../common/exception/GlobalExceptionHandler.java`. Add a handler for `BulkValidationException`.
- Test: `backend/proctorbackend/src/test/java/com/proctor/proctorbackend/question/QuestionServiceImplTest.java` (extend it).

**Interfaces:**
- Produces: `BulkSaveRequest`, a `@Data` class with `@NotNull Long examId` and `@NotEmpty @Size(max = 200) List<@Valid QuestionRequest> questions`.
- Produces: `record BulkSaveItemError(int index, String message)`.
- Produces: `BulkValidationException extends RuntimeException`, with `List<BulkSaveItemError> getErrors()`.
- Produces: `List<QuestionResponse> QuestionService.createQuestions(BulkSaveRequest request, String requesterEmail)`.
- The handler returns HTTP 400 with `ApiResponse.<List<BulkSaveItemError>>builder().success(false).message("Some questions are invalid").data(errors).build()`.

- [ ] **Step 1: Write the failing tests.** Add them to `QuestionServiceImplTest`, reusing its mocks and `u@x.com` setup.

```java
@Test void createQuestions_savesAll()         // 3 valid items → saveAll called once with 3 entities; 3 responses returned
@Test void createQuestions_reportsEveryBadIndex() // items [valid, MCQ no answer, valid, TF "maybe"] → BulkValidationException errors
                                              //   [(1,"MCQ question requires a correctOption"), (3,"TRUE_FALSE question requires correctOption to be 'True' or 'False'")]; saveAll never called
@Test void createQuestions_examIdMismatch()   // item.examId 99 ≠ request.examId → error (i,"Question belongs to a different exam")
@Test void createQuestions_otherOrgForbidden() // exam in another org → UnauthorizedException; nothing saved
@Test void saveAll_onlyInserts()              // every entity passed to saveAll has id == null
```

- [ ] **Step 2: Run them and confirm they fail.** Run `./mvnw -q test -Dtest=QuestionServiceImplTest`. Expected: compile failure.

- [ ] **Step 3: Implement `createQuestions`.**
  - Annotate it `@Transactional`.
  - Load the exam once and run `validateStaffExamAccess` once.
  - For each item, call `validateByType` inside a try-catch for `BadRequestException`, and collect the `(index, message)` pairs.
  - If there are any errors, throw `BulkValidationException`.
  - Otherwise, build each entity through the same builder code as `createQuestion`, moved into a private `toEntity(QuestionRequest, Exam)` that both methods use. Then call `questionRepository.saveAll` once.

- [ ] **Step 4: Run them and confirm they pass.** Same command. Expected: PASS, including the existing `createQuestion` tests.

- [ ] **Step 5: Commit.** `git commit -m "feat(questions): all-or-nothing bulk create"`

---

### Task 6: Bulk service + controller + AI rate limit

**Files:**
- Create: `.../question/bulk/BulkQuestionService.java`
- Create: `.../question/bulk/BulkQuestionController.java`
- Create: `.../common/exception/RateLimitExceededException.java`
- Modify: `.../common/exception/GlobalExceptionHandler.java`. Map it to 429.
- Modify: `.../question/QuestionServiceImpl.java`. Make the exam-access check reachable: add `Exam requireStaffExam(Long examId, String email)` to `QuestionService`, which loads the exam and runs `validateStaffExamAccess`.
- Test: `.../question/bulk/BulkQuestionServiceTest.java`

**Interfaces:**
- Consumes: `DocumentTextExtractor.extract`, `TemplateQuestionParser.parse`, `QuestionExtractor`, `QuestionService.createQuestions`, `QuestionService.requireStaffExam`.
- Produces: `BulkQuestionService` (`@Service`) with:
  - `ParseResult parse(Long examId, MultipartFile file, String email)`
  - `boolean aiEnabled()`
- Produces these endpoints, all under `@RequestMapping("/api/questions/bulk")`:

| Method | Path | Request | Response |
|---|---|---|---|
| POST | `/parse` | multipart: `examId`, `file` | `200 ApiResponse<ParseResult>` |
| POST | `""` | `@Valid BulkSaveRequest` | `201 ApiResponse<List<QuestionResponse>>` |
| GET | `/template` | none | `.docx` bytes |
| GET | `/capabilities` | none | `ApiResponse<Map<String,Boolean>>` = `{aiEnabled}` |

  - `GET /template` returns content type `application/vnd.openxmlformats-officedocument.wordprocessingml.document` with `Content-Disposition: attachment; filename="question-upload-template.docx"`.
  - All of them are `@PreAuthorize` with the three roles.

How `parse` works:
1. `requireStaffExam`.
2. If the file is empty or over 10 MB, throw `BadRequestException`.
3. `extract`.
4. If the doc has a text layer, run the template parser. If `accepted()`, return `TEMPLATE`.
5. Otherwise, if AI is enabled, consume the rate-limit token for this email, then extract with AI and return `AI`.
6. Otherwise, throw `BadRequestException` with the exact fallback text.
7. If the template parse found more than 200 blocks, add the warning `"Only the first 200 questions were read."`. If an AI result is empty, throw `BadRequestException("No questions could be read from this file.")`.

The rate limit is one Bucket4j bucket per email (capacity 10, greedy refill of 10 per hour), kept in a `ConcurrentHashMap` inside the service. When it's out of tokens, throw `RateLimitExceededException("AI reading limit reached. Try again later or use the template.")`.

- [ ] **Step 1: Write the failing tests.** Mock the extractor, the parser, `QuestionExtractor` and `QuestionService`.

```java
@Test void templateAccepted_noAiCall()      // parser.accepted() true → source TEMPLATE; aiExtractor.extract never called
@Test void templateRejected_aiOn()          // accepted() false, aiEnabled → source AI
@Test void scannedPdf_skipsTemplate()       // hasTextLayer false, aiEnabled → parser never called; source AI
@Test void templateRejected_aiOff()         // → BadRequestException with the exact fallback text from Global Constraints
@Test void over10MB()                       // file.getSize() = 10*1024*1024+1 → BadRequestException
@Test void aiRateLimited()                  // 11th AI parse for same email within the hour → RateLimitExceededException; template parses unaffected
@Test void over200Warns()                   // blocksFound 250 → warnings contains "Only the first 200 questions were read."
@Test void accessCheckedFirst()             // requireStaffExam throws UnauthorizedException → extractor never called
```

- [ ] **Step 2: Run them and confirm they fail.** Run `./mvnw -q test -Dtest=BulkQuestionServiceTest`. Expected: compile failure.

- [ ] **Step 3: Implement the service, the controller and the exception with its handler.**

- [ ] **Step 4: Run them, then the full suite.** Run `./mvnw -q test`. Expected: PASS.

- [ ] **Step 5: Commit.** `git commit -m "feat(questions): bulk parse/save endpoints with AI fallback and rate limit"`

---

### Task 7: Frontend upload dialog + preview

**Files:**
- Create: `frontend/src/components/questions/bulk/BulkUploadDialog.jsx`
- Create: `frontend/src/components/questions/bulk/BulkPreview.jsx`
- Create: `frontend/src/components/questions/bulk/DraftEditor.jsx`
- Create: `frontend/src/components/questions/bulk/draftIssues.js`
- Modify: `frontend/src/pages/Examiner/QuestionBank.jsx`. Add a **Bulk Upload** button next to the existing add-question control. It is enabled only when `selectedExamId` is set. On success, reload with the same `/questions/exam/${selectedExamId}?includeAnswer=true` call used at `:119`.

**Interfaces:**
- Consumes: the Task 6 endpoints through the existing axios instance `frontend/src/services/api.js` (the default export `api`).
- Produces: `draftIssues(draft) -> string[]`. It is a JS port of `DraftQuestionChecker`, with the same rules and the same strings, so the ⚠ marks update live while the examiner edits.

Behaviour:
- **Dialog:**
  - On open, call `GET /questions/bulk/capabilities`.
  - It accepts `.docx,.pdf` and rejects anything over 10 MB client-side.
  - It has a "Download sample template (.docx)" link that fetches `/questions/bulk/template` as a blob and saves it.
  - When `aiEnabled` is false, show the hint "Only files in the template format can be read."
  - Upload posts `FormData{examId, file}` to `/questions/bulk/parse`, and shows a spinner with "Reading file… this can take up to a minute". Set the axios timeout for this call to 120 s.
- **Preview:**
  - Header: "N questions found (read from template)", or "(read by AI)" plus the line "AI reading can be wrong. Check every answer."
  - Show the `warnings`.
  - Table columns: checkbox (default checked), type, question text (truncated), answer, marks, track, issues (⚠ + text), and edit/delete actions.
  - **Save N selected** is disabled while any selected row has issues.
  - Save posts `{examId, questions: selected.map(d => ({...d, examId, issues: undefined}))}` to `/questions/bulk`.
  - On a 400 with `data` being an array of `{index, message}`, put each message on that row (map the index back through the selected list).
  - On success, close and reload the list.
- **DraftEditor** is an inline panel for one draft:
  - type select, text, marks, track;
  - options A–H editor and answer select for MCQ;
  - True/False select for TRUE_FALSE; answer text for FILL_BLANK; maxWords for DESCRIPTIVE;
  - language plus a test-case list for CODING.

- [ ] **Step 1: Implement the four components and the QuestionBank button.**

- [ ] **Step 2: Run lint and build.** Run `cd frontend && npm run lint && npm run build`. Expected: no errors.

- [ ] **Step 3: Verify end to end with the `verify` skill.**
  1. Log in as an examiner and pick an exam.
  2. Download the template; it opens and has Q1–Q5.
  3. Upload that same template. The preview shows 5 rows and 0 ⚠, labelled "read from template".
  4. Delete the answer of Q1 in the editor. The row shows ⚠ "Answer missing" and Save is disabled. Restore the answer.
  5. Save. The QuestionBank list grows by 5.
  6. Upload a prose .docx with no `GEMINI_API_KEY`. The exact fallback error appears.
  7. With a key set, the same prose file containing two MCQs gives an "(read by AI)" preview.

- [ ] **Step 4: Commit.** `git commit -m "feat(questions): bulk upload dialog and preview in question bank"`

---

### Task 8: Docs + graph refresh

**Files:**
- Modify: `flow.md`. Add one short "Bulk question upload" subsection under the examiner flow, covering: upload, template or AI, preview, save.
- Modify: `README.md`. Add `GEMINI_API_KEY` (optional) to the env table or list, if one exists.

- [ ] **Step 1: Make the docs edits.**
- [ ] **Step 2: Refresh the graph.** Run `/c/Users/anura/AppData/Roaming/uv/tools/graphifyy/Scripts/python.exe -m graphify update .`. Expected: "Rebuilt: …".
- [ ] **Step 3: Commit.** `git commit -m "docs: bulk question upload flow and GEMINI_API_KEY"`
