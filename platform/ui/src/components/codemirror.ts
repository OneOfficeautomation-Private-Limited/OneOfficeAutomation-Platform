/**
 * The code editor's engine (Phase 2.10, decision P3): CodeMirror 6 (MIT licence), bundled, working offline. This module
 * is only ever imported with import() from CodeEditor.tsx, so it and CodeMirror form their own chunk, loaded the first
 * time a code field opens; Studio's first load does not grow.
 */
import { defaultKeymap, history, historyKeymap, indentWithTab } from "@codemirror/commands";
import { javascript } from "@codemirror/lang-javascript";
import { json } from "@codemirror/lang-json";
import { python } from "@codemirror/lang-python";
import { sql } from "@codemirror/lang-sql";
import { bracketMatching, foldGutter, foldKeymap, HighlightStyle, indentOnInput, StreamLanguage, syntaxHighlighting, type LanguageSupport } from "@codemirror/language";
import { csharp } from "@codemirror/legacy-modes/mode/clike";
import { powerShell } from "@codemirror/legacy-modes/mode/powershell";
import { vb } from "@codemirror/legacy-modes/mode/vb";
import { vbScript } from "@codemirror/legacy-modes/mode/vbscript";
import { highlightSelectionMatches, search, searchKeymap } from "@codemirror/search";
import { Compartment, EditorState, type Extension } from "@codemirror/state";
import { drawSelection, EditorView, highlightActiveLine, highlightActiveLineGutter, keymap, lineNumbers, placeholder as placeholderText } from "@codemirror/view";
import { tags as t } from "@lezer/highlight";
import type { CodeLanguage } from "./CodeEditor";

const LANGUAGES: Record<CodeLanguage, () => Extension | LanguageSupport> = {
  python: () => python(), javascript: () => javascript(), sql: () => sql(), json: () => json(),
  powershell: () => StreamLanguage.define(powerShell), vbscript: () => StreamLanguage.define(vbScript),
  csharp: () => StreamLanguage.define(csharp), vbnet: () => StreamLanguage.define(vb), text: () => [],
};

/** Colours from the theme's tokens, so the editor follows the light or dark theme the page uses. */
const colours = HighlightStyle.define([
  { tag: [t.keyword, t.controlKeyword, t.operatorKeyword, t.modifier, t.definitionKeyword, t.moduleKeyword], color: "var(--ui-accent-text)", fontWeight: "600" },
  { tag: [t.string, t.special(t.string), t.regexp], color: "var(--ui-ok-text)" },
  { tag: [t.comment, t.lineComment, t.blockComment], color: "var(--ui-text-2)", fontStyle: "italic" },
  { tag: [t.number, t.bool, t.null, t.atom], color: "var(--ui-warning-text)" },
  { tag: [t.variableName, t.propertyName, t.special(t.variableName)], color: "var(--ui-variable)" },
  { tag: [t.typeName, t.className, t.namespace], color: "var(--ui-ai-text)" },
  { tag: [t.function(t.variableName), t.function(t.propertyName)], color: "var(--ui-text)", fontWeight: "600" },
  { tag: t.invalid, color: "var(--ui-error-text)" },
]);

const theme = EditorView.theme({
  "&": { color: "var(--ui-text)", backgroundColor: "var(--ui-bg)", fontSize: "12.5px", border: "1px solid var(--ui-field)", borderRadius: "var(--ui-radius)" },
  "&.cm-focused": { outline: "none", boxShadow: "var(--ui-focus)" },
  ".cm-content": { fontFamily: "var(--ui-mono)", caretColor: "var(--ui-text)" },
  ".cm-scroller": { fontFamily: "var(--ui-mono)", lineHeight: "1.5" },
  ".cm-gutters": { backgroundColor: "var(--ui-soft)", color: "var(--ui-text-2)", borderRight: "1px solid var(--ui-divider)" },
  ".cm-activeLine": { backgroundColor: "var(--ui-row-hover)" },
  ".cm-activeLineGutter": { backgroundColor: "var(--ui-selected)", color: "var(--ui-text)" },
  "&.cm-focused .cm-selectionBackground, .cm-selectionBackground, ::selection": { backgroundColor: "var(--ui-selected)" },
  ".cm-matchingBracket": { backgroundColor: "var(--ui-ok-bg)", outline: "1px solid var(--ui-ok-text)" },
  ".cm-panels": { backgroundColor: "var(--ui-soft)", color: "var(--ui-text)" },
  ".cm-panels input, .cm-panels button": { fontSize: "12px" },
  ".cm-placeholder": { color: "var(--ui-text-3)" },
});

/** The page's style nonce (index.html, console.html): CodeMirror's style element needs it under the server's CSP. */
function styleNonce(): string | null {
  const n = document.querySelector<HTMLMetaElement>('meta[name="ooa-style-nonce"]')?.content;
  return n && !n.startsWith("__") ? n : null;
}

export type MountedEditor ={ set: (text: string) => void; setLanguage: (l: CodeLanguage) => void; focus: () => void; destroy: () => void };

/** Puts an editor in `parent`: line numbers, bracket matching, folding, search (Ctrl+F), Tab to indent, undo. */
export function mountEditor(parent: HTMLElement, o: { doc: string; language: CodeLanguage; label: string; readOnly?: boolean; placeholder?: string;
  onChange: (text: string) => void }): MountedEditor {
  const lang = new Compartment();
  const nonce = styleNonce();
  let quiet = false;   // a value set from outside is not reported back as a change
  const view = new EditorView({
    parent,
    state: EditorState.create({
      doc: o.doc,
      extensions: [
        lineNumbers(), highlightActiveLineGutter(), foldGutter(), history(), drawSelection(), indentOnInput(), bracketMatching(), highlightActiveLine(),
        highlightSelectionMatches(), search({ top: true }), syntaxHighlighting(colours), theme, lang.of(LANGUAGES[o.language]?.() ?? []),
        keymap.of([indentWithTab, ...defaultKeymap, ...historyKeymap, ...foldKeymap, ...searchKeymap]),
        EditorState.readOnly.of(!!o.readOnly), EditorView.editable.of(!o.readOnly),
        EditorView.contentAttributes.of({ "aria-label": o.label, "aria-multiline": "true" }),
        ...(o.placeholder ? [placeholderText(o.placeholder)] : []), ...(nonce ? [EditorView.cspNonce.of(nonce)] : []),
        EditorView.updateListener.of((u) => { if (u.docChanged && !quiet) o.onChange(u.state.doc.toString()); }),
      ],
    }),
  });
  return {
    set: (text) => {
      if (text === view.state.doc.toString()) return;
      quiet = true;
      try { view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: text } }); } finally { quiet = false; }
    },
    setLanguage: (l) => view.dispatch({ effects: lang.reconfigure(LANGUAGES[l]?.() ?? []) }),
    focus: () => view.focus(),
    destroy: () => view.destroy(),
  };
}
