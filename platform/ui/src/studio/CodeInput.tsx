import { useEffect, useRef, useState } from "react";
import { CodeField, Field, type CodeLanguage } from "../components";

/**
 * A step's code input (Phase 2.10) in the code editor. What is typed is kept in the step after a short pause and when
 * the editor is left, so a script typed in one go is one undo step, not one per key.
 */
export function CodeInput({ label, info, language, value, placeholder, onCommit }: {
  label: string; info?: string; language: CodeLanguage; value: unknown; placeholder?: string; onCommit: (v: string | undefined) => void;
}) {
  const given = typeof value === "string" ? value : value === undefined || value === null ? "" : JSON.stringify(value);
  const [text, setText] = useState(given);
  const pending = useRef<string | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const commit = useRef(onCommit);
  commit.current = onCommit;
  const flush = () => {
    if (timer.current) { clearTimeout(timer.current); timer.current = null; }
    if (pending.current !== null) { const t = pending.current; pending.current = null; commit.current(t === "" ? undefined : t); }
  };
  useEffect(() => { if (pending.current === null) setText(given); }, [given]);   // undo, or another step chosen
  useEffect(() => flush, []);   // eslint-disable-line react-hooks/exhaustive-deps
  const change = (t: string) => {
    setText(t); pending.current = t;
    if (timer.current) clearTimeout(timer.current);
    timer.current = setTimeout(flush, 700);
  };
  return (
    <Field label={label} info={info} layout="above">{() =>
      <div onBlur={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node | null)) flush(); }}>
        <CodeField value={text} onChange={change} language={language} label={label.replace(/ \*$/, "")} placeholder={placeholder} />
      </div>}</Field>
  );
}
