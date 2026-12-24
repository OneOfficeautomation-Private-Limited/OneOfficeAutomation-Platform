import "./consoleApi";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { CrApi, CrUser } from "../../api/cr";
import type { KbSources, KnowledgeBase, KnowledgeSettings } from "./consoleApi";
import { Button, Dialog, Field, HelpButton, Pager, Select, TextArea, TextInput, pageRows, useRowsPerPage, type HelpTopic } from "../../components";
import { CloseView, RefreshButton, RowMenu, rowClick, when } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { HelpLinks } from "../../shell/HelpLinks";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import { KnowledgeAsk, message, useConnections } from "./TryParts";
import { takeFocus } from "../../components/takeFocus";

/**
 * Build > Knowledge bases (gap G71; upgrade review 20 Dec 2026, B2, B15, B16, B22-B26): documents agents search and
 * answer from. The list has search, a filter and pages like every list (B2) and says which agents may use each base
 * (B22). A base opens as its own page: Sources (files, web pages and data store records, refreshed now or on a
 * schedule), Documents (passages, remove, limit one to a folder), Settings and Ask.
 */
const size = (b: number) => b < 1048576 ? Math.max(1, Math.round(b / 1024)) + " KB" : (b / 1048576).toFixed(1) + " MB";
/** B22: which agents may use a base, in words. */
export const usedByWords = (folder: string) => folder ? "Agents in " + folder : "All folders";
const many = (n: number | undefined, one: string) => (n ?? 0) + " " + one + (n === 1 ? "" : "s");

const HELP: HelpTopic = { title: "Knowledge bases", about: "Documents indexed once and asked by many agents: policies, manuals, product sheets, web pages, records.",
  items: [
    { name: "Create knowledge base", text: "Makes an empty base. Add its sources on its page and refresh it, or fill it from an agent's Knowledge Q&A > Build index step." },
    { name: "Used by agents in", text: "A base with a folder is only for agents in that folder or below it; All folders: every agent." },
    { name: "Asking it", text: "Knowledge Q&A > Search or Ask with Knowledge base set. A runner fetches the base once and again only when it changed." },
    { name: "Ask…", text: "Type a question to see the passages the base finds, with how well each matches (0 to 1); weak ones are marked. Choose a model connection to "
      + "get the answer an agent's Ask step would give, with numbered sources. Each question is in the Audit Trail." },
  ] };

const HELP_KB: HelpTopic = { title: "Knowledge base", about: "One base: where its documents come from, what it holds, how it is searched, and a box to ask it.",
  items: [
    { name: "Sources", text: "Files you upload, web pages (when an administrator allows them) and data store records. Refresh reads them all again; a schedule does it daily or weekly." },
    { name: "Documents", text: "What the base holds, from its sources or an agent's Build index step: open a document's passages, remove it, or limit it to one folder's people and agents." },
    { name: "Settings", text: "Passage size and overlap, the embedding connection (search by meaning; empty: by words only), the file types allowed, the no good match cut-off, "
      + "re-ranking by the model, and how often it refreshes." },
    { name: "Ask", text: "A question in, the passages found and, with a model connection, the answer citing them." },
  ] };

export function KnowledgeBases({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<KnowledgeBase[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<KnowledgeBase | "new" | null>(null);
  const [deleting, setDeleting] = useState<KnowledgeBase | null>(null);
  const [asking, setAsking] = useState<KnowledgeBase | null>(null);   // RU-079: the Ask box
  const [open, setOpen] = useState<KnowledgeBase | null>(null);
  const [q, setQ] = useState("");
  const [state, setState] = useState("");
  const [at, setAt] = useState(1);
  const [rows, setRows] = useRowsPerPage("knowledge", 50);
  const manage = user.permissions.includes("knowledge.manage");
  const load = useCallback(async () => { try { setList(await api.knowledgeBases()); setError(null); } catch (e) { setError(message(e)); } }, [api]);
  useEffect(() => { load(); }, [load]);
  const shown = useMemo(() => (list ?? []).filter((k) => (!q.trim() || (k.name + " " + (k.description ?? "")).toLowerCase().includes(q.trim().toLowerCase()))
    && (!state || (state === "empty" ? !k.passages : state === "filled" ? k.passages > 0 : !!k.folder))), [list, q, state]);
  useEffect(() => setAt(1), [q, state]);
  const remove = (k: KnowledgeBase) => api.deleteKnowledgeBase(k.id).then(() => { onNotice("Deleted the knowledge base " + k.name + "."); setDeleting(null); load(); },
    (e) => { setDeleting(null); setError(message(e)); });
  if (open) return <section className="st-page cc-home cc-explorer" aria-label="Knowledge base">
    <KbPage api={api} kb={open} manage={manage} onClose={() => { setOpen(null); load(); }} onNotice={onNotice} onAsk={() => setAsking(open)} />
    {asking && <KnowledgeAsk api={api} kb={asking} onClose={() => setAsking(null)} />}
  </section>;
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-kb-title">
      <header className="cc-list-head">
        <PageTitle id="cc-kb-title" name="Knowledge bases" />
        <HelpButton topic={HELP} /><PageIntro k="page:knowledge" />
        {list && <span className="cc-list-count">{list.length + (list.length === 1 ? " knowledge base" : " knowledge bases")}</span>}
        <span className="ov-fill" />
        {manage && <Button kind="primary" onClick={() => setEditing("new")}>Create knowledge base</Button>}
      </header><PageTabs />
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search knowledge bases" placeholder="Search knowledge bases" value={q} onChange={(e) => setQ(e.target.value)} /></span>
          <span className="cc-chip"><Select aria-label="Show" value={state} onChange={(e) => setState(e.target.value)} options={[{ value: "", label: "Every knowledge base" },
            { value: "filled", label: "Filled" }, { value: "empty", label: "Empty" }, { value: "folder", label: "Only for one folder" }]} /></span>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {deleting && <div className="cc-list-bulk" role="alert"><span>Delete the knowledge base {deleting.name}? Agents that ask it will fail until it is made and filled again.</span>
          <Button kind="danger" onClick={() => remove(deleting)}>Delete</Button><Button kind="plain" onClick={() => setDeleting(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Knowledge bases list">
            <thead><tr>{["Knowledge base", "Used by agents in", "Documents", "Passages", "Size", "Search", "Refreshed"].map((h) => <th key={h} scope="col">{h}</th>)}
              <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {pageRows(shown, at, rows).map((k) => (
                <tr key={k.id} onClick={rowClick(() => setOpen(k))}>
                  <td className="cc-clip" title={k.description || undefined}><span className="cc-ai-name">{k.name}</span>{k.description && <div className="cc-none cc-clip">{k.description}</div>}</td>
                  <td>{usedByWords(k.folder)}</td>
                  <td>{k.documents}</td>
                  <td>{k.passages}</td>
                  <td>{k.bytes ? size(k.bytes) : ""}</td>
                  <td>{k.settings?.embedding_connection ? "Meaning and words" : "Words"}{k.settings?.rerank ? ", re-ranked" : ""}</td>
                  <td title={k.updated_by_agent ? "By " + k.updated_by_agent + " (run " + k.updated_by_run + ")" : undefined}>{k.updated ? when(k.updated) : "Not filled yet"}</td>
                  <td className="cc-list-menu"><RowMenu label={"Actions for " + k.name} items={[
                    { key: "open", label: "Open", onSelect: () => setOpen(k) },
                    ...(manage ? [{ key: "ask", label: "Ask…", onSelect: () => setAsking(k) },
                      { key: "edit", label: "Edit", onSelect: () => setEditing(k) },
                      { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setDeleting(k) }] : [])]} /></td>
                </tr>
              ))}
              {list && !shown.length && <tr className="is-static"><td colSpan={8} className="cc-none">{list.length ? "No knowledge bases match." : "No knowledge bases yet."}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={8} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {list && <div className="cc-list-pager"><Pager total={shown.length} page={at} size={rows} onPage={setAt} onSize={(n) => { setRows(n); setAt(1); }} /></div>}
      </div>
      {asking && <KnowledgeAsk api={api} kb={asking} onClose={() => setAsking(null)} />}
      {editing && <KbDialog api={api} kb={editing === "new" ? null : editing} onClose={() => setEditing(null)}
        onSaved={(t, made) => { onNotice(t); setEditing(null); load(); if (made) setOpen(made); }} />}
    </section>
  );
}

function KbDialog({ api, kb, onClose, onSaved }: { api: CrApi; kb: KnowledgeBase | null; onClose: () => void; onSaved: (t: string, made?: KnowledgeBase) => void }) {
  const [v, setV] = useState({ name: kb?.name ?? "", folder: kb?.folder ?? "", description: kb?.description ?? "" });
  const [error, setError] = useState<string | null>(null);
  const save = () => api.saveKnowledgeBase(kb?.id ?? null, { name: v.name.trim(), folder: v.folder.trim(), description: v.description })
    .then((r) => onSaved((kb ? "Saved " : "Made the knowledge base ") + v.name.trim() + (kb ? "." : "; add its sources and refresh it."), kb ? undefined : r), (e) => setError(message(e)));
  return (
    <Dialog open title={kb ? "Knowledge base " + kb.name : "New knowledge base"} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!v.name.trim()} onClick={save}>{kb ? "Save" : "Make it"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <Field label="Name" hint="Letters, digits, spaces, _ . and -, up to 80. Agents use this name.">{(id) => <TextInput id={id} value={v.name} maxLength={80} placeholder="HR policies" onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
      <Field label="Used by agents in" hint="A folder, such as Finance; empty: all folders">{(id) => <TextInput id={id} value={v.folder} onChange={(e) => setV({ ...v, folder: e.target.value })} />}</Field>
      <Field label="What it holds">{(id) => <TextArea id={id} rows={3} maxLength={1000} value={v.description} onChange={(e) => setV({ ...v, description: e.target.value })} />}</Field>
    </Dialog>
  );
}

const toBase64 = (f: File) => new Promise<string>((ok, bad) => {
  const r = new FileReader();
  r.onload = () => ok(String(r.result).replace(/^data:[^,]*,/, ""));
  r.onerror = () => bad(new Error("Cannot read " + f.name));
  r.readAsDataURL(f);
});

/** A knowledge base's own page (B15, B16, B24, B25). */
function KbPage({ api, kb, manage, onClose, onNotice, onAsk }: { api: CrApi; kb: KnowledgeBase; manage: boolean; onClose: () => void; onNotice: (t: string) => void; onAsk: () => void }) {
  const [s, setS] = useState<KbSources | null>(null);
  const [tab, setTab] = useState<"sources" | "documents" | "settings">("sources");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const load = useCallback(() => api.kbSources(kb.id).then((x) => { setS(x); setError(null); }, (e) => setError(message(e))), [api, kb.id]);
  useEffect(() => { load(); }, [load]);
  const act = (p: Promise<KbSources>, t?: string) => { setBusy(true); return p.then((x) => { setS(x); setError(null); if (t) onNotice(t); }, (e) => setError(message(e))).finally(() => setBusy(false)); };
  const last = s?.last_refresh;
  return <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={"Knowledge base " + kb.name}>
    <div className="cc-agent-head">
      <span className="cc-crumbs-path"><button type="button" className="cc-link" onClick={onClose}>Knowledge bases</button> ›</span>
      <h1>{kb.name}</h1><HelpButton topic={HELP_KB} /><HelpLinks k="page:knowledge" />
      <span className="cc-none">{usedByWords(kb.folder)} · {s ? many(s.documents.length, "document") : ""}</span>
      <span className="ov-fill" />
      {manage && <Button kind="secondary" onClick={onAsk}>Ask…</Button>}
      {manage && <Button kind="primary" disabled={busy} onClick={() => act(api.refreshKb(kb.id), "Refreshed " + kb.name + ".")}>{busy ? "Working…" : "Refresh now"}</Button>}
      <CloseView onClick={onClose} to="the knowledge bases" />
    </div>
    {error && <p className="st-alert" role="alert">{error}</p>}
    {last && <p className={last.ok ? "cc-ai-note" : "st-alert"} role="status">{last.ok
      ? <>Last refreshed {when(last.at)}{last.by ? " by " + last.by : ""}{last.how === "schedule" ? " (on schedule)" : ""}: {many(last.documents, "document")}, {many(last.passages, "passage")}, searched by {last.by_meaning ? "meaning and words" : "words only"}
        {last.skipped?.length ? "; " + last.skipped.length + " skipped" : ""}.</>
      : <>The last refresh ({when(last.at)}) failed: {last.error}{last.fix ? " " + last.fix : ""}</>}</p>}
    <div className="ov-tabs cc-list-tabs cc-agent-tabs" role="tablist" aria-label="About this knowledge base">
      {([["sources", "Sources"], ["documents", "Documents" + (s ? " (" + s.documents.length + ")" : "")], ["settings", "Settings"]] as const).map(([k, l]) =>
        <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{l}</button>)}
    </div>
    {!s && !error && <p className="cc-none cc-agent-pad" role="status">Loading…</p>}
    {s && tab === "sources" && <KbSourcesTab api={api} kb={kb} s={s} manage={manage} act={act} />}
    {s && tab === "documents" && <KbDocuments api={api} kb={kb} s={s} manage={manage} act={act} />}
    {s && tab === "settings" && <KbSettingsTab api={api} kb={kb} s={s} manage={manage} onSaved={() => { onNotice("Saved the settings of " + kb.name + "; refresh it to use new passage settings."); load(); }} onError={setError} />}
  </div>;
}

type Act = (p: Promise<KbSources>, t?: string) => Promise<void>;

function KbSourcesTab({ api, kb, s, manage, act }: { api: CrApi; kb: KnowledgeBase; s: KbSources; manage: boolean; act: Act }) {
  const file = useRef<HTMLInputElement>(null);
  const [url, setUrl] = useState("");
  const [entity, setEntity] = useState("");
  const [max, setMax] = useState("1000");
  const upload = async (files: FileList | null) => {
    for (const f of Array.from(files ?? [])) await act(toBase64(f).then((c) => api.addKbFile(kb.id, f.name, c)), "Added " + f.name + "; refresh to index it.");
    if (file.current) file.current.value = "";
  };
  return <div className="cc-agent-tab" role="region" aria-label="Sources">
    <h3 className="cc-log-title">Files</h3>
    <table className="cc-list-table" aria-label="Files"><thead><tr><th scope="col">File</th><th scope="col">Size</th><th scope="col">Added</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
      <tbody>{s.files.map((f) => <tr key={f.name} className="is-static"><td className="cc-clip">{f.name}</td><td>{size(f.bytes)}</td><td>{when((f as { added?: string }).added)}</td>
        <td>{manage && <Button kind="plain" onClick={() => act(api.removeKbSource(kb.id, { kind: "file", name: f.name }), "Removed " + f.name + "; refresh to drop it from the index.")}>Remove</Button>}</td></tr>)}
        {!s.files.length && <tr className="is-static"><td colSpan={4} className="cc-none">No files. Types allowed: {s.settings.file_types.join(", ")}.</td></tr>}</tbody></table>
    {manage && <div className="cc-ai-bar cc-inline">
      <input ref={file} type="file" multiple hidden aria-label="Files to add" accept={s.settings.file_types.map((t) => "." + t).join(",")} onChange={(e) => { upload(e.target.files); }} />
      <Button kind="secondary" onClick={() => file.current?.click()}>Upload files</Button></div>}
    <h3 className="cc-log-title">Web pages</h3>
    {!s.web_pages_allowed && <p className="cc-none">Reading web pages is switched off; an administrator switches it on in Manage &gt; Settings.</p>}
    <table className="cc-list-table" aria-label="Web pages"><tbody>{s.web_pages.map((p) => <tr key={p.url} className="is-static"><td className="cc-clip">{p.url}</td><td>{when(p.added)}{p.by ? " by " + p.by : ""}</td>
      <td>{manage && <Button kind="plain" onClick={() => act(api.removeKbSource(kb.id, { kind: "page", url: p.url }))}>Remove</Button>}</td></tr>)}
      {!s.web_pages.length && <tr className="is-static"><td className="cc-none">No web pages.</td></tr>}</tbody></table>
    {manage && s.web_pages_allowed && <div className="cc-ai-bar cc-inline">
      <Field label="Page address">{(id) => <TextInput id={id} value={url} placeholder="https://example.com/returns" onChange={(e) => setUrl(e.target.value)} />}</Field>
      <Button kind="secondary" disabled={!/^https?:\/\/\S+/i.test(url.trim())} onClick={() => act(api.addKbPage(kb.id, url.trim()), "Added the page; refresh to read it.").then(() => setUrl(""))}>Add page</Button></div>}
    <h3 className="cc-log-title">Data store records</h3>
    {!s.records_allowed && <p className="cc-none">The data store is not installed or is switched off.</p>}
    <table className="cc-list-table" aria-label="Records"><tbody>{s.records.map((r) => <tr key={r.entity} className="is-static"><td>{r.entity}</td><td>Up to {r.max} records</td><td>{when(r.added)}{r.by ? " by " + r.by : ""}</td>
      <td>{manage && <Button kind="plain" onClick={() => act(api.removeKbSource(kb.id, { kind: "records", entity: r.entity }))}>Remove</Button>}</td></tr>)}
      {!s.records.length && <tr className="is-static"><td className="cc-none">No records. Each entity's records become one document, a section per record.</td></tr>}</tbody></table>
    {manage && s.records_allowed && <div className="cc-ai-bar cc-inline">
      <Field label="Entity">{(id) => <Select id={id} value={entity} onChange={(e) => setEntity(e.target.value)} options={[{ value: "", label: s.entities.length ? "Choose an entity" : "No entities you may read" },
        ...s.entities.map((n) => ({ value: n, label: n }))]} />}</Field>
      <Field label="Records to read" hint="Up to 5,000">{(id) => <TextInput id={id} type="number" min={1} max={5000} value={max} onChange={(e) => setMax(e.target.value)} />}</Field>
      <Button kind="secondary" disabled={!entity} onClick={() => act(api.addKbRecords(kb.id, entity, Math.min(5000, Math.max(1, Number(max) || 1000))), "Added " + entity + "; refresh to read its records.")}>Add records</Button></div>}
  </div>;
}

function KbDocuments({ api, kb, s, manage, act }: { api: CrApi; kb: KnowledgeBase; s: KbSources; manage: boolean; act: Act }) {
  const [open, setOpen] = useState<{ source: string; passages: { seq: number; text: string }[] } | null>(null);
  const [folder, setFolder] = useState<{ source: string; value: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  return <div className="cc-agent-tab" role="region" aria-label="Documents">
    {error && <p className="st-alert" role="alert">{error}</p>}
    <div className="cc-list-scroll">
      <table className="cc-list-table" aria-label="Documents list"><thead><tr><th scope="col">Document</th><th scope="col">Passages</th><th scope="col">Characters</th><th scope="col">Only for</th>
        <th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
        <tbody>{s.documents.map((d) => <tr key={d.source} className="is-static"><td className="cc-clip">{d.source}</td><td>{d.passages}</td><td>{d.characters.toLocaleString()}</td>
          <td>{d.folder ? "People and agents of " + d.folder : <span className="cc-none">Everyone who may use the base</span>}</td>
          <td className="cc-ai-rowbtns">
            <Button kind="plain" onClick={() => api.kbPassages(kb.id, d.source).then((p) => setOpen({ source: d.source, passages: p }), (e) => setError(message(e)))}>Passages</Button>
            {manage && <Button kind="plain" onClick={() => setFolder({ source: d.source, value: d.folder })}>Limit…</Button>}
            {manage && <Button kind="plain" onClick={() => act(api.removeKbDocument(kb.id, d.source), "Removed " + d.source + ".")}>Remove</Button>}</td></tr>)}
          {!s.documents.length && <tr className="is-static"><td colSpan={5} className="cc-none">Nothing indexed yet: add sources and refresh, or run an agent's Build index step.</td></tr>}</tbody></table>
    </div>
    {open && <Dialog open title={open.source} width={760} onClose={() => setOpen(null)} footer={<Button kind="plain" onClick={() => setOpen(null)}>Close</Button>}>
      <ol className="cc-ai-passages">{open.passages.map((p) => <li key={p.seq}>{p.text}</li>)}</ol></Dialog>}
    {folder && <Dialog open title={"Limit " + folder.source} onClose={() => setFolder(null)} footer={<>
      <Button kind="plain" onClick={() => setFolder(null)}>Cancel</Button>
      <Button kind="primary" onClick={() => act(api.setKbDocumentFolder(kb.id, folder.source, folder.value.trim()), folder.value.trim() ? "Limited " + folder.source + " to " + folder.value.trim() + "." : "Opened " + folder.source + " again.").then(() => setFolder(null))}>Save</Button></>}>
      <Field label="Only for the people and agents of folder" hint="Empty: everyone who may use the base">{(id) => <TextInput id={id} value={folder.value} placeholder="Finance" onChange={(e) => setFolder({ ...folder, value: e.target.value })} />}</Field>
      <p className="cc-none">Agents outside the folder, and people who may not see it, get the base without this document's passages.</p>
    </Dialog>}
  </div>;
}

function KbSettingsTab({ api, kb, s, manage, onSaved, onError }: { api: CrApi; kb: KnowledgeBase; s: KbSources; manage: boolean; onSaved: () => void; onError: (t: string) => void }) {
  const { c } = useConnections(api);
  const [v, setV] = useState<KnowledgeSettings>(s.settings);
  const [types, setTypes] = useState(s.settings.file_types.join(", "));
  const save = () => api.saveKbSettings(kb.id, { ...v, file_types: types.split(/[\s,]+/).map((t) => t.trim()).filter(Boolean) }).then(onSaved, (e) => onError(message(e)));
  const conns = [...new Set([...(c?.connections ?? []), ...(v.embedding_connection ? [v.embedding_connection] : [])])];
  return <div className="cc-agent-tab" role="region" aria-label="Settings">
    <div className="cc-grid3">
      <Field label="Passage size (characters)" hint="200 to 8,000">{(id) => <TextInput id={id} type="number" min={200} max={8000} disabled={!manage} value={v.passage_size} onChange={(e) => setV({ ...v, passage_size: Number(e.target.value) })} />}</Field>
      <Field label="Overlap (characters)" hint="Shared by passages next to each other">{(id) => <TextInput id={id} type="number" min={0} max={2000} disabled={!manage} value={v.overlap} onChange={(e) => setV({ ...v, overlap: Number(e.target.value) })} />}</Field>
      <Field label="Embedding connection" hint="Search by meaning; empty: by words only">{(id) => <Select id={id} value={v.embedding_connection ?? ""} disabled={!manage}
        onChange={(e) => setV({ ...v, embedding_connection: e.target.value })} options={[{ value: "", label: "None: words only" }, ...conns.map((n) => ({ value: n, label: n }))]} />}</Field>
      <Field label="No good match cut-off" hint="0 to 1: weaker passages are marked, and the model is not asked when the best is under it">{(id) => <TextInput id={id} type="number" min={0} max={1} step="0.05" disabled={!manage}
        value={v.min_similarity} onChange={(e) => setV({ ...v, min_similarity: Number(e.target.value) })} />}</Field>
      <Field label="Refresh from the sources">{(id) => <Select id={id} value={v.refresh} disabled={!manage} onChange={(e) => setV({ ...v, refresh: e.target.value })}
        options={[{ value: "off", label: "Only when Refresh now is pressed" }, { value: "daily", label: "Every day" }, { value: "weekly", label: "Every week" }]} />}</Field>
      <Field label="File types allowed" hint="Such as pdf, docx, md">{(id) => <TextInput id={id} value={types} disabled={!manage} onChange={(e) => setTypes(e.target.value)} />}</Field>
    </div>
    <label className="st-check-line"><input type="checkbox" checked={!!v.rerank} disabled={!manage} onChange={(e) => setV({ ...v, rerank: e.target.checked })} /> Re-rank: the model picks the best passages before it answers (one more model call)</label>
    {manage && <div className="cc-ai-bar cc-inline"><Button kind="primary" onClick={save}>Save settings</Button>
      {v.refresh !== "off" && <span className="cc-none">A scheduled refresh runs as you, with your model connections.</span>}</div>}
  </div>;
}
