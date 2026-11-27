# Bulk Question Upload (.docx / .pdf): Design

Date: 2026-11-27
Status: Draft, awaiting approval

## Intent

Examiners today add questions one by one in `QuestionBank.jsx`. Many already
have question papers as Word or PDF files, and some will write new ones. Let an
examiner upload one .docx or .pdf for an exam, review everything that was read
from it, fix it, and save all the questions at once.

The examiners are a mix. Some write a new file in our template. Others upload
old papers in whatever format they already have, possibly scanned. Both must work.

## Goals

- Upload one .docx or .pdf per exam and get a list of draft questions.
- Support all 5 question types: MCQ, TRUE_FALSE, FILL_BLANK, DESCRIPTIVE, CODING.
- A downloadable sample template (.docx) that shows the examiner how to write the file.
- A preview screen where the examiner edits, removes or completes each draft
  question before anything is saved.
- Works with no AI key configured (template files only).

## Non-goals

- Images, diagrams or math formulas inside questions (the entity has no image field).
- Excel/CSV question import.
- Uploading several files at once, or importing into several exams at once.
- Saving the uploaded file itself.

## Anti-goals (a failure even if it "works")

- Questions saved without the examiner seeing them first. A wrong answer key
  silently mis-grades a whole exam.
- Bulk save that skips the rules `createQuestion` enforces today.
- The Gemini API key reaching the frontend, or the platform breaking when no key is set.

## Approaches considered

1. **Fixed template only.** A rule-based parser reads our template. Free,
   fast and deterministic, but examiners with old papers must retype them,
   and scanned PDFs can never work.
2. **AI only.** Every file goes to an LLM. Reads any format, including scans,
   but every upload costs money, needs an API key and internet, and the AI
   sometimes gets things wrong.
3. **Hybrid (chosen).** Try the template parser first. If the file doesn't
   match the template, or has no text layer (a scan), fall back to AI. Every
   path ends in the preview screen.

The examiner picked 3, because both kinds of examiner will use it. The AI is
**Gemini for now** (the examiner's choice; it has a free tier). Keep the AI
behind an interface so it can be swapped for Claude later.

## How it works

### Flow

1. In QuestionBank, with an exam selected, the examiner clicks **Bulk Upload**.
   A dialog opens with a file picker (.docx, .pdf) and a **Download sample
   template (.docx)** link.
2. `POST /api/questions/bulk/parse` (multipart: `examId`, `file`). Nothing is
   saved. The backend:
   - checks the role (`EXAM_CREATOR`, `ORG_ADMIN`, `SUPER_ADMIN`, same as
     `createQuestion`) and checks that the examiner can access this exam
     (`validateStaffExamAccess`);
   - checks the file type by its content as well as its extension, and
     enforces a 10 MB limit;
   - extracts text (POI `XWPFDocument` for .docx, which is already a dependency;
     PDFBox for .pdf, which must be added);
   - runs the template parser. If the template parser finds at least one
     `Q<n>.`/`<n>.` question block **and** most blocks parse cleanly, use its
     result (`source: "TEMPLATE"`);
   - otherwise, if a Gemini key is set, send the file to Gemini
     (`source: "AI"`). Send the raw PDF for PDFs with no text layer, otherwise
     the extracted text;
   - otherwise, return 400 "This file isn't in the template format. Download
     the sample template, or ask your admin to enable AI reading."
   - returns `{ source, questions: [DraftQuestion…], warnings: [...] }`, at
     most 200 questions.
3. **Preview screen** (a full-width modal or page in QuestionBank): a table
   with one row per draft and columns for checkbox, type, question text,
   answer, marks, track, and edit/delete actions. Edit opens the same form used
   for single-question add, pre-filled. Rows with a problem show ⚠ and the
   reason (missing answer, MCQ answer not among the options, CODING without test
   cases, …). The examiner can't save ⚠ rows while they are selected. A header line shows
   "N questions found (read from template / read by AI)". If `source` is AI, it
   also shows "AI reading can be wrong. Check every answer."
4. **Save N selected**: `POST /api/questions/bulk` with
   `{ examId, questions: [QuestionRequest…] }`. It runs in one transaction, and
   each item goes through the same `validateByType` / `buildOptions` /
   `normalizeCorrectOption` path as `createQuestion`. If any item fails,
   nothing is saved and the response lists each failing item by index with
   its message, so the preview can mark those rows.

### Draft question shape

Same fields as `QuestionRequest` (type, text, options, correctOption, metadata,
marks, track), plus `issues: string[]` for the ⚠ reasons. Drafts can be
incomplete; only the save endpoint validates strictly.

### Defaults when the file doesn't say

- marks = 1, track = "COMMON".
- If the type isn't written: has A/B/C… options → MCQ; answer is True/False → TRUE_FALSE;
  otherwise DESCRIPTIVE.
- CODING with no test cases: kept, flagged ⚠ ("add test cases").
- Answer not found: kept, flagged ⚠ (DESCRIPTIVE doesn't need one).

### Template format (and the sample file)

The sample .docx has a short "How to use" block at the top, then one example of each type:

```
Q1. [MCQ] [2 marks] What is the capital of France?
A) Paris
B) London
C) Berlin
D) Rome
Answer: A

Q2. [TRUE_FALSE] [1 mark] The sun rises in the west.
Answer: False

Q3. [FILL_BLANK] [1 mark] Plants make food by ________.
Answer: photosynthesis

Q4. [DESCRIPTIVE] [5 marks] Explain the water cycle.
Max words: 200

Q5. [CODING] [10 marks] [Language: java] Print the sum of two numbers.
Test case: 2 3 => 5
Test case: 10 20 => 30
```

Optional `[Track: SDE1]` on the question line. The parser is lenient. It accepts:
- `Q1.`, `Q1)` or `1.` to start a question;
- `A)`, `A.`, `(a)` or `a)` for options, stored as uppercase keys `A`, `B`…;
- `Answer:`, `Ans:` or `Correct:` (case-insensitive) for the answer;
- type tags in any case, and `TF`, `T/F`, `FILL`, `FIB`, `DESC` as aliases;
- `mark`, `marks`, `M` for marks.

Mapping to the entity:
- `Max words: N` → `metadata.maxWords`
- `[Language: x]` → `metadata.language`
- `Test case: in => out` → `metadata.testCases[] = {input, output}`

The sample file is a static resource generated once and served by
`GET /api/questions/bulk/template`. Making it with POI at build time or
committing a hand-made .docx are both fine.

### AI (Gemini) extraction

- Put it behind a `QuestionExtractor` interface with a `GeminiQuestionExtractor`
  implementation, so a Claude implementation can be added later without
  touching the rest.
- Config: `ai.question-extract.gemini.api-key=${GEMINI_API_KEY:}`,
  `…model=${GEMINI_MODEL:<current Gemini Flash model>}`, and a timeout of
  about 90 s. An empty key means AI is off.
- Call the Gemini REST API from the Java backend (Spring `RestClient`), or use
  Google's Java GenAI SDK. The builder picks. Ask for **structured JSON
  output** with a schema matching `DraftQuestion`, and a prompt telling the
  model to copy text exactly, never to invent an answer that isn't in the
  document, and to leave `correctOption` empty when unsure.
- Validate the model's JSON: drop anything that doesn't parse, and mark issues
  on the items that do.
- Never log file contents or the key.
- `GET /api/questions/bulk/capabilities` returns `{ aiEnabled: boolean }` so
  the dialog can say whether non-template files are supported.

### Config and limits

- Spring multipart defaults to 1 MB and isn't set today. Set
  `spring.servlet.multipart.max-file-size=10MB` and `max-request-size=11MB`,
  and check this doesn't affect the existing `bulk-import` endpoint.
- At most 200 questions per file, and question text at most 2000 characters
  (the column limit). Longer text is flagged ⚠, not cut silently.
- Add `GEMINI_API_KEY` to `.env.example` and the docker-compose backend env.

### Security

- Same roles and org check as single create, on both parse and save.
- Use PDFBox / POI on bytes in memory with the size cap. Treat `.docm` and
  other macro files as invalid.
- Rate-limit the parse endpoint per user, because it spends AI quota. Reuse the
  existing rate limiting if it fits.

## Testing

- Template parser unit tests: every type, every alias, missing answer, mixed
  numbering, a non-template file falling through.
- Bulk save: all-or-nothing behaviour, an error index per item, and the same
  validation as single create.
- Gemini extractor: test it against a mocked HTTP response, and check it
  behaves correctly when the key is empty.
- Frontend: the upload → preview → edit → save path, checked by running the
  app (the `verify` skill).

## Left to the builder

- Gemini REST vs SDK, the exact model name, and the prompt wording.
- Whether the preview is a modal or a sub-route, and how the shared
  question-form component is pulled out of the 1300-line `QuestionBank.jsx`.
- The threshold for "most blocks parse cleanly" (start with ≥ 70%).
