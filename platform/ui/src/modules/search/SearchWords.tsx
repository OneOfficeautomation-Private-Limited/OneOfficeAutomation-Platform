import { useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import { Button, TextInput } from "../../components";
import { MENU_SECTIONS } from "../../shell/menu";

/**
 * Manage > Settings > Search > Other words per page (G5): one editable table of the words that also find a page
 * ("bots" finds Runner Machines). Each row saves on its own; empty puts back the default.
 */
type Row = { page: string; words: string; changed: boolean };
const pageName = (id: string) => MENU_SECTIONS.flatMap((s) => s.pages).find((p) => p.id === id)?.label ?? id;

export function SearchWords({ api, onNotice, onError }: { api: CrApi; onNotice: (t: string) => void; onError: (e: string) => void }) {
  const [rows, setRows] = useState<Row[] | null>(null);
  const [edit, setEdit] = useState<Record<string, string>>({});
  const [adding, setAdding] = useState("");
  const fail = (e: unknown) => onError(e instanceof Error ? e.message : String(e));
  useEffect(() => { api.request<{ words: Row[] }>("GET", "search/words").then((r) => setRows(r.words), fail); }, [api]);   // eslint-disable-line react-hooks/exhaustive-deps
  if (!rows) return <p className="st-muted" role="status">Loading…</p>;
  const save = (page: string, words: string) => api.request<{ words: Row[] }>("PUT", "search/words", { page, words })
    .then((r) => { setRows(r.words); setEdit((e) => { const n = { ...e }; delete n[page]; return n; }); onNotice(words.trim() ? "The words for " + pageName(page) + " are saved." : "The words for " + pageName(page) + " are back to the default."); }, fail);
  const pages = MENU_SECTIONS.flatMap((s) => s.pages).filter((p) => !rows.some((r) => r.page === p.id));
  return <div className="cc-search-words">
    <h3 className="cc-set-group">Other words per page</h3>
    <p className="cc-set-hint">Words that also find a page, separated by commas. Empty puts back the default.</p>
    <table className="st-table" aria-label="Other words per page">
      <thead><tr><th scope="col">Page</th><th scope="col">Other words</th><th scope="col"></th></tr></thead>
      <tbody>{rows.map((r) => { const v = edit[r.page] ?? r.words; return <tr key={r.page}>
        <td>{pageName(r.page)}{r.changed ? " (changed)" : ""}</td>
        <td><TextInput aria-label={"Other words for " + pageName(r.page)} value={v} maxLength={1000} onChange={(e) => setEdit({ ...edit, [r.page]: e.target.value })} /></td>
        <td><Button kind="secondary" disabled={edit[r.page] === undefined || edit[r.page] === r.words} onClick={() => save(r.page, v)}>Save</Button>
          {r.changed && <Button kind="plain" onClick={() => save(r.page, "")}>Default</Button>}</td>
      </tr>; })}</tbody>
    </table>
    {pages.length > 0 && <p className="cc-inline">
      <select aria-label="Add words for another page" className="ui-select" value={adding} onChange={(e) => setAdding(e.target.value)}>
        <option value="">Another page…</option>{pages.map((p) => <option key={p.id} value={p.id}>{p.label}</option>)}
      </select>
      <Button kind="secondary" disabled={!adding} onClick={() => { setRows([...rows, { page: adding, words: "", changed: false }]); setEdit({ ...edit, [adding]: "" }); setAdding(""); }}>Add</Button>
    </p>}
  </div>;
}
