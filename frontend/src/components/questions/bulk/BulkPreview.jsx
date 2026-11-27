import { Fragment, useMemo, useState } from "react";
import { FaArrowLeft, FaEdit, FaTrash } from "react-icons/fa";
import api from "../../../services/api";
import DraftEditor from "./DraftEditor";
import { draftIssues, toQuestionRequest } from "./draftIssues";

const MAYBE_NOT_A_QUESTION = "Check: is this a question?";

const TYPE_SHORT = { MCQ: "MCQ", TRUE_FALSE: "T/F", FILL_BLANK: "Fill", DESCRIPTIVE: "Descr.", CODING: "Coding" };

function answerLabel(d) {
  if (d.questionType === "DESCRIPTIVE" || d.questionType === "CODING") return "n/a";
  return d.correctOption || "—";
}

/** Review screen for drafts read from an uploaded file. Nothing is saved until "Save". */
export default function BulkPreview({ result, examId, onBack, onSaved }) {
  // Rows the reader doubts (notes) block saving until the examiner opens them and clicks Done.
  // A row that may not be a question at all (numbered instructions) starts unticked.
  const [rows, setRows] = useState(() =>
    result.questions.map((q, i) => {
      const notes = q.notes || [];
      return {
        id: i,
        selected: !notes.includes(MAYBE_NOT_A_QUESTION),
        notes,
        reviewed: notes.length === 0,
        draft: q,
      };
    })
  );
  const [editingId, setEditingId] = useState(null);
  const [serverErrors, setServerErrors] = useState({});
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");

  const withIssues = useMemo(
    () => rows.map((r) => ({ ...r, issues: [...draftIssues(r.draft), ...(r.reviewed ? [] : r.notes)] })),
    [rows]
  );
  const selected = withIssues.filter((r) => r.selected);
  const blocked = selected.filter((r) => r.issues.length > 0).length;

  const updateRow = (id, patch) => {
    setRows((rs) => rs.map((r) => (r.id === id ? { ...r, ...patch } : r)));
    setServerErrors((e) => {
      if (!(id in e)) return e;
      const next = { ...e };
      delete next[id];
      return next;
    });
  };

  const removeRow = (id) => {
    setRows((rs) => rs.filter((r) => r.id !== id));
    if (editingId === id) setEditingId(null);
  };

  const allSelected = rows.length > 0 && rows.every((r) => r.selected);
  const toggleAll = () => setRows((rs) => rs.map((r) => ({ ...r, selected: !allSelected })));

  const save = async () => {
    setSaving(true);
    setError("");
    setServerErrors({});
    try {
      await api.post("/questions/bulk", {
        examId: Number(examId),
        questions: selected.map((r) => toQuestionRequest(r.draft, examId)),
      });
      onSaved(selected.length);
    } catch (err) {
      const data = err.response?.data;
      if (Array.isArray(data?.data)) {
        const byRow = {};
        data.data.forEach(({ index, message }) => {
          const row = selected[index];
          if (row) byRow[row.id] = message;
        });
        setServerErrors(byRow);
      }
      setError(data?.message || "Could not save the questions. Please try again.");
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <p className="text-sm font-semibold text-white">
            {rows.length} question{rows.length === 1 ? "" : "s"} found{" "}
            <span className="text-slate-400 font-normal">
              ({result.source === "AI" ? "read by AI" : "read from template"})
            </span>
          </p>
          {result.source === "AI" && (
            <p className="text-[11px] text-amber-300 mt-1">AI reading can be wrong. Check every answer.</p>
          )}
          {result.warnings?.map((w) => (
            <p key={w} className="text-[11px] text-amber-300 mt-1">{w}</p>
          ))}
        </div>
        <button type="button" onClick={onBack} className="text-[11px] text-slate-400 hover:text-white flex items-center gap-1">
          <FaArrowLeft size={10} /> Choose another file
        </button>
      </div>

      {error && (
        <div className="rounded-lg border border-red-500/20 bg-red-500/5 px-3 py-2 text-[11px] text-red-300">{error}</div>
      )}

      <div className="border border-white/7 rounded-xl overflow-hidden">
        <div className="max-h-[55vh] overflow-y-auto">
          <table className="w-full text-xs">
            <thead className="bg-[#0d0f17] text-slate-400 sticky top-0 z-10">
              <tr>
                <th className="p-2 w-8">
                  <input type="checkbox" checked={allSelected} onChange={toggleAll} title="Select all" />
                </th>
                <th className="p-2 text-left w-16">Type</th>
                <th className="p-2 text-left">Question</th>
                <th className="p-2 text-left w-24 hidden sm:table-cell">Answer</th>
                <th className="p-2 text-left w-14 hidden sm:table-cell">Marks</th>
                <th className="p-2 text-left w-20 hidden sm:table-cell">Track</th>
                <th className="p-2 w-16"></th>
              </tr>
            </thead>
            <tbody>
              {withIssues.map((r) => {
                const problem = serverErrors[r.id] || (r.issues.length ? r.issues.join(" · ") : null);
                return (
                  <Fragment key={r.id}>
                    <tr className={`border-t border-white/5 ${r.selected ? "" : "opacity-40"}`}>
                      <td className="p-2 text-center">
                        <input type="checkbox" checked={r.selected} onChange={() => updateRow(r.id, { selected: !r.selected })} />
                      </td>
                      <td className="p-2 text-slate-300">{TYPE_SHORT[r.draft.questionType] || "?"}</td>
                      <td className="p-2 text-slate-100">
                        <p className="line-clamp-2 whitespace-pre-line">{r.draft.questionText || <em className="text-slate-500">no text</em>}</p>
                        {problem && <p className="text-[11px] text-amber-300 mt-1">⚠ {problem}</p>}
                      </td>
                      <td className="p-2 text-slate-300 truncate max-w-24 hidden sm:table-cell">{answerLabel(r.draft)}</td>
                      <td className="p-2 text-slate-300 hidden sm:table-cell">{r.draft.marks}</td>
                      <td className="p-2 text-slate-400 hidden sm:table-cell truncate max-w-20">{r.draft.track || "COMMON"}</td>
                      <td className="p-2">
                        <div className="flex gap-2 justify-end">
                          <button type="button" onClick={() => setEditingId(editingId === r.id ? null : r.id)} className="text-blue-400 hover:text-blue-300" title="Edit">
                            <FaEdit size={12} />
                          </button>
                          <button type="button" onClick={() => removeRow(r.id)} className="text-red-400 hover:text-red-300" title="Remove">
                            <FaTrash size={11} />
                          </button>
                        </div>
                      </td>
                    </tr>
                    {editingId === r.id && (
                      <tr>
                        <td colSpan={7} className="p-3 bg-black/20">
                          <DraftEditor
                            draft={r.draft}
                            onChange={(draft) => updateRow(r.id, { draft })}
                            onDone={() => {
                              updateRow(r.id, { reviewed: true });
                              setEditingId(null);
                            }}
                          />
                        </td>
                      </tr>
                    )}
                  </Fragment>
                );
              })}
              {rows.length === 0 && (
                <tr>
                  <td colSpan={7} className="p-6 text-center text-slate-500">All questions removed.</td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-3">
        <p className="text-[11px] text-slate-400">
          {blocked > 0
            ? `${blocked} selected question${blocked === 1 ? " needs" : "s need"} fixing before saving.`
            : "Everything selected is ready."}
        </p>
        <button
          type="button"
          onClick={save}
          disabled={saving || selected.length === 0 || blocked > 0}
          className="bg-blue-600 hover:bg-blue-500 disabled:opacity-40 disabled:cursor-not-allowed text-white px-4 py-2.5 rounded-lg font-semibold text-xs transition"
        >
          {saving ? "Saving…" : `Save ${selected.length} selected`}
        </button>
      </div>
    </div>
  );
}
