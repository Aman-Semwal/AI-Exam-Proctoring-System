import { FaPlus, FaTrash } from "react-icons/fa";
import { OPTION_KEYS, QUESTION_TYPES, draftIssues } from "./draftIssues";

const input =
  "w-full px-3 py-2 bg-[#090a0f] border border-white/8 rounded-lg text-white text-xs focus:outline-none focus:border-blue-500";
const label = "block text-slate-300 font-medium mb-1 text-[11px]";

const TYPE_LABELS = {
  MCQ: "MCQ",
  TRUE_FALSE: "True / False",
  FILL_BLANK: "Fill in the Blank",
  DESCRIPTIVE: "Descriptive",
  CODING: "Coding",
};

/** Inline editor for one draft question in the bulk-upload preview. */
export default function DraftEditor({ draft, onChange, onDone }) {
  const set = (patch) => onChange({ ...draft, ...patch });
  const setMeta = (patch) => set({ metadata: { ...(draft.metadata || {}), ...patch } });
  const options = draft.options || {};
  const testCases = draft.metadata?.testCases || [];
  const issues = draftIssues(draft);

  // Show at least A-D, plus any further keys already filled.
  const lastFilled = OPTION_KEYS.reduce((acc, k, i) => (options[k] ? i : acc), -1);
  const visibleKeys = OPTION_KEYS.slice(0, Math.max(4, lastFilled + 1));

  const changeType = (questionType) => {
    const patch = { questionType };
    if (questionType === "TRUE_FALSE" && draft.correctOption !== "True" && draft.correctOption !== "False") {
      patch.correctOption = "True";
    }
    set(patch);
  };

  return (
    <div className="bg-[#0d0f17] border border-blue-500/25 rounded-xl p-4 space-y-3">
      <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
        <div>
          <label className={label}>Type</label>
          <select value={draft.questionType || ""} onChange={(e) => changeType(e.target.value)} className={input}>
            {!draft.questionType && <option value="">Choose…</option>}
            {QUESTION_TYPES.map((t) => (
              <option key={t} value={t}>{TYPE_LABELS[t]}</option>
            ))}
          </select>
        </div>
        <div>
          <label className={label}>Marks</label>
          <input type="number" min="1" value={draft.marks ?? ""} onChange={(e) => set({ marks: e.target.value })} className={input} />
        </div>
        <div>
          <label className={label}>Track</label>
          <input type="text" value={draft.track ?? ""} onChange={(e) => set({ track: e.target.value })} placeholder="COMMON" className={input} />
        </div>
      </div>

      <div>
        <label className={label}>Question</label>
        <textarea rows={3} value={draft.questionText ?? ""} onChange={(e) => set({ questionText: e.target.value })} className={input} />
      </div>

      {draft.questionType === "MCQ" && (
        <div className="space-y-2">
          <label className={label}>Options (pick the correct one)</label>
          {visibleKeys.map((k) => (
            <div key={k} className="flex items-center gap-2">
              <input
                type="radio"
                name="correct-option"
                checked={draft.correctOption === k}
                onChange={() => set({ correctOption: k })}
                disabled={!options[k]}
                title="Correct answer"
              />
              <span className="w-4 text-slate-400 text-xs">{k}</span>
              <input
                type="text"
                value={options[k] ?? ""}
                onChange={(e) => set({ options: { ...options, [k]: e.target.value } })}
                className={input}
              />
            </div>
          ))}
          {visibleKeys.length < OPTION_KEYS.length && (
            <button
              type="button"
              onClick={() => set({ options: { ...options, [OPTION_KEYS[visibleKeys.length]]: " " } })}
              className="text-[11px] text-blue-400 hover:text-blue-300 flex items-center gap-1"
            >
              <FaPlus size={9} /> Add option
            </button>
          )}
        </div>
      )}

      {draft.questionType === "TRUE_FALSE" && (
        <div>
          <label className={label}>Answer</label>
          <select value={draft.correctOption ?? ""} onChange={(e) => set({ correctOption: e.target.value })} className={input}>
            <option value="True">True</option>
            <option value="False">False</option>
          </select>
        </div>
      )}

      {draft.questionType === "FILL_BLANK" && (
        <div>
          <label className={label}>Answer</label>
          <input type="text" value={draft.correctOption ?? ""} onChange={(e) => set({ correctOption: e.target.value })} className={input} />
        </div>
      )}

      {draft.questionType === "DESCRIPTIVE" && (
        <div>
          <label className={label}>Max words (optional)</label>
          <input
            type="number"
            min="1"
            value={draft.metadata?.maxWords ?? ""}
            onChange={(e) => setMeta({ maxWords: e.target.value === "" ? undefined : Number(e.target.value) })}
            className={input}
          />
        </div>
      )}

      {draft.questionType === "CODING" && (
        <div className="space-y-2">
          <div>
            <label className={label}>Language</label>
            <select value={draft.metadata?.language ?? ""} onChange={(e) => setMeta({ language: e.target.value })} className={input}>
              <option value="">Choose…</option>
              {["java", "python", "cpp", "c", "javascript"].map((l) => (
                <option key={l} value={l}>{l}</option>
              ))}
            </select>
          </div>
          <label className={label}>Test cases</label>
          {testCases.map((tc, i) => (
            <div key={i} className="flex items-center gap-2">
              <input
                type="text"
                placeholder="input"
                value={tc.input}
                onChange={(e) => setMeta({ testCases: testCases.map((t, j) => (j === i ? { ...t, input: e.target.value } : t)) })}
                className={input}
              />
              <span className="text-slate-500">→</span>
              <input
                type="text"
                placeholder="output"
                value={tc.output}
                onChange={(e) => setMeta({ testCases: testCases.map((t, j) => (j === i ? { ...t, output: e.target.value } : t)) })}
                className={input}
              />
              <button
                type="button"
                onClick={() => setMeta({ testCases: testCases.filter((_, j) => j !== i) })}
                className="text-red-400 hover:text-red-300 p-1"
                title="Remove test case"
              >
                <FaTrash size={11} />
              </button>
            </div>
          ))}
          <button
            type="button"
            onClick={() => setMeta({ testCases: [...testCases, { input: "", output: "" }] })}
            className="text-[11px] text-blue-400 hover:text-blue-300 flex items-center gap-1"
          >
            <FaPlus size={9} /> Add test case
          </button>
        </div>
      )}

      <div className="flex items-center justify-between pt-1">
        <p className={`text-[11px] ${issues.length ? "text-amber-300" : "text-emerald-400"}`}>
          {issues.length ? `⚠ ${issues.join(" · ")}` : "✓ Ready to save"}
        </p>
        <button type="button" onClick={onDone} className="px-3 py-1.5 rounded-lg bg-white/6 hover:bg-white/10 text-white text-[11px] font-semibold">
          Done
        </button>
      </div>
    </div>
  );
}
