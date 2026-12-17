import { useEffect, useRef, useState } from "react";
import { Button } from "./Button";
import { Dialog } from "./Dialog";
import type { MountedEditor } from "./codemirror";

/** The languages the code editor colours (Phase 2.10); text is plain. */
export type CodeLanguage = "python" | "powershell" | "javascript" | "vbscript" | "csharp" | "vbnet" | "sql" | "json" | "text";
export const LANGUAGE_NAMES: Record<CodeLanguage, string> = { python: "Python", powershell: "PowerShell", javascript: "JavaScript", vbscript: "VBScript",
  csharp: "C#", vbnet: "VB.NET", sql: "SQL", json: "JSON", text: "Text" };

/** A script file's language by its extension (.py, .ps1, .js, .vbs, .cs, .vb, .sql, .json). */
export function languageOfFile(path: string): CodeLanguage {
  const ext = path.toLowerCase().split(".").pop() ?? "";
  return ({ py: "python", ps1: "powershell", psm1: "powershell", js: "javascript", mjs: "javascript", vbs: "vbscript", cs: "csharp", vb: "vbnet", sql: "sql", json: "json" } as
    Record<string, CodeLanguage>)[ext] ?? "text";
}

/** CodeMirror is read once, the first time a code field opens (its own chunk). */
let engine: Promise<typeof import("./codemirror")> | null = null;
const loadEngine = () => (engine ??= import("./codemirror"));

/**
 * A code editor (Phase 2.10, P3): syntax colours, line numbers, bracket matching, folding, search (Ctrl+F) and Tab to
 * indent, in the theme's colours. Until CodeMirror has loaded, the same text is in a plain text box, so typing never
 * waits. Esc leaves the editor (Tab indents inside it).
 */
export function CodeEditor({ value, onChange, language, label, readOnly, placeholder, lines = 8, autoFocus }: {
  value: string; onChange: (text: string) => void; language: CodeLanguage;
  /** The accessible name of the text area. */
  label: string; readOnly?: boolean; placeholder?: string;
  /** About how many lines show before it scrolls. */
  lines?: number; autoFocus?: boolean;
}) {
  const host = useRef<HTMLDivElement>(null);
  const ed = useRef<MountedEditor | null>(null);
  const change = useRef(onChange);
  change.current = onChange;
  const [ready, setReady] = useState(false);
  const latest = useRef(value);
  latest.current = value;
  useEffect(() => {
    let gone = false;
    loadEngine().then((m) => {
      if (gone || !host.current) return;
      ed.current = m.mountEditor(host.current, { doc: latest.current, language, label, readOnly, placeholder, onChange: (t) => change.current(t) });
      setReady(true);
      if (autoFocus) ed.current.focus();
    }, () => { /* left as the plain text box */ });
    return () => { gone = true; ed.current?.destroy(); ed.current = null; };
  }, [readOnly]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { ed.current?.set(value); }, [value]);
  useEffect(() => { ed.current?.setLanguage(language); }, [language]);
  return (
    <div className={"ui-code" + (ready ? " is-ready" : "")} style={{ ["--code-lines" as string]: String(lines) }} data-language={language}
      onKeyDown={(e) => { if (e.key === "Escape" && ready) (e.target as HTMLElement).blur?.(); }}>
      {!ready && <textarea className="ui-input ui-code-plain" aria-label={label} value={value} readOnly={readOnly} placeholder={placeholder} spellCheck={false}
        rows={lines} autoFocus={autoFocus} onChange={(e) => onChange(e.target.value)} />}
      <div ref={host} className="ui-code-host" hidden={!ready} />
    </div>
  );
}

/**
 * A code input of a step (Phase 2.10): the editor in the Details panel, and Open larger for a big pop-out over the page
 * with the same text.
 */
export function CodeField({ value, onChange, language, label, placeholder }: { value: string; onChange: (text: string) => void; language: CodeLanguage; label: string; placeholder?: string }) {
  const [large, setLarge] = useState(false);
  return (
    <div className="ui-code-field">
      {!large && <CodeEditor value={value} onChange={onChange} language={language} label={label} placeholder={placeholder} lines={8} />}
      <div className="ui-code-bar"><span className="ui-code-lang">{LANGUAGE_NAMES[language]}</span>
        <Button kind="plain" onClick={() => setLarge(true)} aria-label={"Open " + label + " larger"}>Open larger</Button></div>
      {large && <Dialog open title={label + " (" + LANGUAGE_NAMES[language] + ")"} width={1000} onClose={() => setLarge(false)}
        footer={<Button kind="secondary" onClick={() => setLarge(false)}>Done</Button>}>
        <CodeEditor value={value} onChange={onChange} language={language} label={label} placeholder={placeholder} lines={28} autoFocus />
      </Dialog>}
    </div>
  );
}
