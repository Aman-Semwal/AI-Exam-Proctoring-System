import { useEffect, useRef, useState } from "react";
import { FaDownload, FaFileUpload, FaTimes } from "react-icons/fa";
import api from "../../../services/api";
import BulkPreview from "./BulkPreview";

const MAX_BYTES = 10 * 1024 * 1024;

/** Upload a .docx/.pdf of questions, review what was read, then save. */
export default function BulkUploadDialog({ examId, examTitle, onClose, onSaved }) {
  const [aiEnabled, setAiEnabled] = useState(null);
  const [file, setFile] = useState(null);
  const [uploading, setUploading] = useState(false);
  const [error, setError] = useState("");
  const [result, setResult] = useState(null);
  const inputRef = useRef(null);

  useEffect(() => {
    let alive = true;
    api
      .get("/questions/bulk/capabilities")
      .then((res) => alive && setAiEnabled(Boolean(res.data?.data?.aiEnabled)))
      .catch(() => alive && setAiEnabled(false));
    return () => {
      alive = false;
    };
  }, []);

  const chooseFile = (f) => {
    setError("");
    if (!f) return setFile(null);
    const name = f.name.toLowerCase();
    if (!name.endsWith(".docx") && !name.endsWith(".pdf")) {
      setFile(null);
      return setError("Only .docx and .pdf files are supported");
    }
    if (f.size > MAX_BYTES) {
      setFile(null);
      return setError("The file is larger than 10 MB");
    }
    setFile(f);
  };

  const downloadTemplate = async () => {
    try {
      const res = await api.get("/questions/bulk/template", { responseType: "blob" });
      const url = URL.createObjectURL(res.data);
      const a = document.createElement("a");
      a.href = url;
      a.download = "question-upload-template.docx";
      document.body.appendChild(a);
      a.click();
      a.remove();
      URL.revokeObjectURL(url);
    } catch {
      setError("Could not download the template. Please try again.");
    }
  };

  const upload = async () => {
    if (!file) return;
    setUploading(true);
    setError("");
    try {
      const form = new FormData();
      form.append("examId", examId);
      form.append("file", file);
      const res = await api.post("/questions/bulk/parse", form, {
        timeout: 120000,
        headers: { "Content-Type": "multipart/form-data" },
      });
      setResult(res.data?.data);
    } catch (err) {
      setError(
        err.code === "ECONNABORTED"
          ? "Reading the file took too long. Please try again."
          : err.response?.data?.message || "Could not read the file. Please try again."
      );
    } finally {
      setUploading(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-md flex items-center justify-center p-4 overflow-y-auto">
      <div className={`bg-[#121520] border border-white/10 rounded-2xl w-full p-6 shadow-2xl my-8 ${result ? "max-w-5xl" : "max-w-xl"}`}>
        <div className="flex items-center justify-between pb-4 mb-5 border-b border-white/6">
          <div>
            <h3 className="text-base font-bold text-white">{result ? "Review questions" : "Bulk upload questions"}</h3>
            <p className="text-[11px] text-slate-500 mt-1">{examTitle || "Selected exam"}</p>
          </div>
          <button type="button" onClick={onClose} className="text-slate-400 hover:text-white p-1" title="Close">
            <FaTimes size={14} />
          </button>
        </div>

        {result ? (
          <BulkPreview
            result={result}
            examId={examId}
            onBack={() => {
              setResult(null);
              setFile(null);
            }}
            onSaved={onSaved}
          />
        ) : (
          <div className="space-y-4 text-xs">
            <p className="text-slate-300 leading-relaxed">
              Upload a Word (.docx) or PDF file of questions. You will see everything that was read and can fix it
              before anything is saved.
            </p>

            <button
              type="button"
              onClick={downloadTemplate}
              className="text-blue-400 hover:text-blue-300 flex items-center gap-2 font-semibold"
            >
              <FaDownload size={11} /> Download sample template (.docx)
            </button>

            {aiEnabled === false && (
              <p className="text-[11px] text-amber-300">Only files in the template format can be read.</p>
            )}
            {aiEnabled && (
              <p className="text-[11px] text-slate-400">
                Files in other formats, including scanned PDFs, will be read by AI.
              </p>
            )}

            <button
              type="button"
              onClick={() => inputRef.current?.click()}
              onDragOver={(e) => e.preventDefault()}
              onDrop={(e) => {
                e.preventDefault();
                chooseFile(e.dataTransfer.files?.[0]);
              }}
              className="w-full border border-dashed border-white/15 hover:border-blue-500/50 rounded-xl p-8 flex flex-col items-center gap-2 text-slate-400 hover:text-slate-200 transition"
            >
              <FaFileUpload size={22} />
              <span>{file ? file.name : "Click to choose a file, or drop it here"}</span>
              <span className="text-[10px] text-slate-500">.docx or .pdf, up to 10 MB</span>
            </button>
            <input
              ref={inputRef}
              type="file"
              accept=".docx,.pdf"
              className="hidden"
              onChange={(e) => {
                chooseFile(e.target.files?.[0]);
                e.target.value = "";
              }}
            />

            {error && (
              <div className="rounded-lg border border-red-500/20 bg-red-500/5 px-3 py-2 text-[11px] text-red-300">{error}</div>
            )}

            <div className="flex items-center justify-end gap-3 pt-2">
              {uploading && <span className="text-[11px] text-slate-400">Reading file… this can take up to a minute</span>}
              <button type="button" onClick={onClose} className="px-4 py-2.5 rounded-lg bg-white/5 hover:bg-white/10 text-white font-semibold">
                Cancel
              </button>
              <button
                type="button"
                onClick={upload}
                disabled={!file || uploading}
                className="bg-blue-600 hover:bg-blue-500 disabled:opacity-40 disabled:cursor-not-allowed text-white px-4 py-2.5 rounded-lg font-semibold transition"
              >
                {uploading ? "Reading…" : "Read file"}
              </button>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
