// Mirrors backend DraftQuestionChecker: same rules, same messages, so warnings
// update live while the examiner edits a draft in the bulk-upload preview.

export const QUESTION_TYPES = ["MCQ", "TRUE_FALSE", "FILL_BLANK", "DESCRIPTIVE", "CODING"];
// The rest of the app (single add/edit, exam screen) works with exactly options A-D.
export const OPTION_KEYS = ["A", "B", "C", "D"];
const MAX_TEXT_LENGTH = 2000;

const isBlank = (s) => s == null || String(s).trim() === "";

/** Options that actually have text, keyed A, B, C... */
export function filledOptions(options) {
  const out = {};
  Object.entries(options || {}).forEach(([k, v]) => {
    if (!isBlank(v)) out[k.toUpperCase()] = String(v).trim();
  });
  return out;
}

export function draftIssues(d) {
  const issues = [];
  const text = d.questionText ?? "";

  if (isBlank(text)) issues.push("Question text missing");
  else if (text.trim().length > MAX_TEXT_LENGTH) issues.push("Question text is longer than 2000 characters");

  if (!(Number(d.marks) >= 1)) issues.push("Marks must be at least 1");

  switch (d.questionType) {
    case "MCQ": {
      const options = filledOptions(d.options);
      if (Object.keys(options).some((k) => !OPTION_KEYS.includes(k))) issues.push("MCQ supports options A to D only");
      else if (OPTION_KEYS.some((k) => !(k in options))) issues.push("MCQ needs options A, B, C and D");
      if (isBlank(d.correctOption)) issues.push("Answer missing");
      else if (!(d.correctOption in options)) issues.push(`Answer '${d.correctOption}' is not one of the options`);
      break;
    }
    case "TRUE_FALSE":
      if (d.correctOption !== "True" && d.correctOption !== "False") issues.push("Answer must be True or False");
      break;
    case "FILL_BLANK":
      if (isBlank(d.correctOption)) issues.push("Answer missing");
      break;
    case "DESCRIPTIVE":
      break;
    case "CODING": {
      const m = d.metadata || {};
      if (isBlank(m.language)) issues.push("Add language");
      if (!Array.isArray(m.testCases) || m.testCases.length === 0) issues.push("Add test cases");
      break;
    }
    default:
      issues.push("Question type missing");
  }
  return issues;
}

/** Shape a reviewed draft as the backend's QuestionRequest. */
export function toQuestionRequest(d, examId) {
  const type = d.questionType;
  const metadata = d.metadata && Object.keys(d.metadata).length ? d.metadata : null;
  return {
    examId: Number(examId),
    questionType: type,
    questionText: d.questionText.trim(),
    options: type === "MCQ" ? filledOptions(d.options) : null,
    correctOption: type === "DESCRIPTIVE" || type === "CODING" ? null : String(d.correctOption).trim(),
    metadata,
    marks: Number(d.marks),
    track: isBlank(d.track) ? "COMMON" : d.track.trim(),
  };
}
