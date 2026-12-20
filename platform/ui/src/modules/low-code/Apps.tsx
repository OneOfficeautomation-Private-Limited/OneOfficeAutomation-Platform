import "./consoleApi";
import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, CrUser, FlowVariable } from "../../api/cr";
import type { AppComponent, AppDefinition, AppEmbed, AppInfo, AppVersion } from "./consoleApi";
import { AgentInputs, Button, Dialog, Field, HelpButton, Select, TextArea, TextInput, type HelpTopic, PageError, vaultRefsFrom,
  FilterSummary, Pager, addressQuery, chipsOf, pageRows, setAddressKeys, useListState, useRowsPerPage } from "../../components";
import { RefreshButton, RowMenu, rowClick, when } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";

/**
 * Build > Apps (gap G67): low-code apps that business people use in the console. An app is pages of
 * components (heading, text, fields, buttons, a table of data store records, the last result); a button runs an agent
 * with the fields as inputs, adds a data store record or a work item, or opens another page. Apps act with the rights
 * of the person who published them, so their users need no right to start runs. Making apps needs apps.manage.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/** What an app's page needs from the server: the console's API, or an embed link's (EmbedApp). */
export type AppApi = Pick<CrApi, "app" | "appAct" | "appRun" | "appRecords">;

const HELP: HelpTopic = { title: "Apps", about: "Simple apps made of pages, fields and buttons, used here in the console by people who never open Studio.",
  items: [
    { name: "Components", text: "Heading, Text, Field (text, long text, number, date, yes/no, choice), Button, Records (a table of a data store entity) and Result (what the last button gave back)." },
    { name: "Buttons", text: "Run an agent (its inputs from the fields, written as {field}; the app waits and shows the agent's outputs), add a data store record, add a work item to a queue, or open another page." },
    { name: "Rights", text: "An app acts with the rights of the person who last published it, checked every time it is used; saving checks they may run its agents, change its entities and work its queues. "
      + "Its users need only to be in its audience." },
    { name: "Audience", text: "Everyone signed in, or only the roles you tick. App makers (Make apps) see every app." },
    { name: "Audit", text: "Every button press is in the audit trail as app:<name> for the person who pressed it; runs started from an app have the source app:<id>." },
  ] };

const KIND_LABEL: Record<string, string> = { heading: "Heading", text: "Text", input: "Field", button: "Button", records: "Records", result: "Result" };
const ROLES = [["viewer", "Viewers"], ["bot_runner", "Agent runners"], ["bot_creator", "Agent creators"]];

/** Who may use an app, in words: "role:bot_runner" is Agent runners, "team:x" the team x, a bare role name its label. */
export const forWho = (a: AppInfo) => {
  const l = a.may_use ?? a.audience ?? [];
  if (!l.length) return "Everyone";
  return l.map((p) => { const [k, v] = p.includes(":") ? p.split(/:(.*)/) : ["role", p]; const role = ROLES.find(([r]) => r === v)?.[1];
    return k === "role" ? role ?? v : k === "team" ? "Team " + v : v; }).join(", ");
};
const STATUS_OPTIONS = [{ value: "", label: "Any status" }, { value: "live", label: "Live" }, { value: "draft", label: "Draft" }];
type SortKey = "name" | "status" | "version" | "used" | "updated";
const SORTS: Record<SortKey, (a: AppInfo, b: AppInfo) => number> = {
  name: (a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: "base" }),
  status: (a, b) => (a.status ?? "").localeCompare(b.status ?? ""),
  version: (a, b) => (a.version ?? 0) - (b.version ?? 0),
  used: (a, b) => (a.used_30d ?? 0) - (b.used_30d ?? 0),
  updated: (a, b) => (a.updated ?? "").localeCompare(b.updated ?? ""),
};

/** A column heading that sorts the list: click once for A to Z (or low to high), again for the other way. */
function SortHead({ k, label, sort, desc, onSort }: { k: SortKey; label: string; sort: string; desc: boolean; onSort: (k: SortKey, desc: boolean) => void }) {
  const on = sort === k;
  return <th scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
    <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} onClick={() => onSort(k, on ? !desc : false)}>{label}</button></th>;
}

export function Apps({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<AppInfo[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  // A2: the open app (and its page) is kept in the address, #/apps?app=<id>&app_page=<page>, so reload, Back and links keep it
  const [open, setOpen] = useState<string | null>(() => addressQuery().get("app"));
  // A6: the open app shows its draft (Preview), from the builder or the row menu; kept in the address as app_draft=1
  const [preview, setPreview] = useState(() => addressQuery().get("app_draft") === "1");
  const [backToBuilder, setBackToBuilder] = useState(false);
  const [versions, setVersions] = useState<AppInfo | null>(null);
  const [editing, setEditing] = useState<AppInfo | "new" | null>(null);
  const [deleting, setDeleting] = useState<AppInfo | null>(null);
  const [copying, setCopying] = useState<AppInfo | null>(null);
  const [embeds, setEmbeds] = useState<AppInfo | null>(null);
  const filters = useListState({ page: "apps", keys: ["q", "status", "folder", "sort", "desc", "page"], text: ["q"], defaults: { sort: "name" }, active: !open });
  const [size, setSize] = useRowsPerPage("apps", 50);
  const maker = user.permissions.includes("apps.manage");
  const load = useCallback(async () => { try { setList(await api.apps()); setError(null); } catch (e) { setError(message(e)); } }, [api]);
  useEffect(() => { load(); }, [load]);
  const openApp = (id: string | null, draft = false) => { setOpen(id); setPreview(draft); setAddressKeys("apps", { app: id, app_page: null, app_draft: id && draft ? "1" : null }); if (!id) load(); };
  const { q, status, folder } = filters.values;
  const sort = (filters.values.sort in SORTS ? filters.values.sort : "name") as SortKey, desc = filters.values.desc === "1";
  const folders = useMemo(() => [...new Set((list ?? []).map((a) => a.folder ?? ""))].sort(), [list]);
  const shown = useMemo(() => {
    const words = q.trim().toLowerCase();
    const hit = (list ?? []).filter((a) => (!words || (a.name + " " + (a.description ?? "")).toLowerCase().includes(words))
      && (!status || a.status === status) && (!folder || (a.folder ?? "") === (folder === "/" ? "" : folder)));
    const by = SORTS[sort];
    return [...hit].sort((a, b) => (desc ? -1 : 1) * (by(a, b) || SORTS.name(a, b)));
  }, [list, q, status, folder, sort, desc]);
  // the builder opens the draft when there is one (A6)
  const edit = (id: string) => api.app(id, true).then((full) => setEditing(full), (e) => setError(message(e)));
  if (open) return <AppView key={open + (preview ? ":draft" : "")} api={api} appId={open} draft={preview} initialPage={addressQuery().get("app_page") ?? undefined}
    onPage={(p) => setAddressKeys("apps", { app_page: p })} backLabel={backToBuilder ? "← Back to the builder" : undefined}
    onBack={() => { const id = open; const back = backToBuilder; setBackToBuilder(false); openApp(null); if (back) edit(id); }} />;
  const remove = (a: AppInfo) => api.deleteApp(a.id).then(() => { onNotice("Deleted the app " + a.name + "."); setDeleting(null); load(); }, (e) => { setDeleting(null); setError(message(e)); });
  const onSort = (k: SortKey, d: boolean) => filters.set({ sort: k, desc: d ? "1" : "" });
  const cols = maker ? 8 : 7;
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-apps-title">
      <header className="cc-list-head">
        <PageTitle id="cc-apps-title" name="Apps" />
        <HelpButton topic={HELP} /><PageIntro k="page:apps" />
        {list && <span className="cc-list-count">{list.length + (list.length === 1 ? " app" : " apps")}</span>}
        <span className="ov-fill" />
        {maker && <Button kind="primary" onClick={() => setEditing("new")}>Create app</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search apps" placeholder="Search apps" title="Search by name or description; pick a name from the list to go straight to it" list="cc-app-names" value={q}
            onChange={(e) => filters.set({ q: e.target.value })} /></span>
          <datalist id="cc-app-names">{(list ?? []).map((a) => <option key={a.id} value={a.name} />)}</datalist>
          <Select aria-label="Status" value={status} onChange={(e) => filters.set({ status: e.target.value })} options={STATUS_OPTIONS} />
          {folders.some(Boolean) && <Select aria-label="Folder" value={folder} onChange={(e) => filters.set({ folder: e.target.value })}
            options={[{ value: "", label: "Any folder" }, ...folders.map((f) => ({ value: f || "/", label: f || "Top level" }))]} />}
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Apps list tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        <FilterSummary table="Apps list" shown={shown.length} total={list?.length ?? null} noun={["app", "apps"]} onClear={() => filters.reset(["sort", "desc"])}
          chips={chipsOf(filters, [{ key: "q", label: "Search", text: (v) => v }, { key: "status", label: "Status", text: (v) => v === "live" ? "Live" : "Draft" },
            { key: "folder", label: "Folder", text: (v) => v === "/" ? "Top level" : v }])} />
        {deleting && <div className="cc-list-bulk" role="alert"><span>Delete the app {deleting.name}? Its users can no longer open it.</span>
          <Button kind="danger" onClick={() => remove(deleting)}>Delete</Button><Button kind="plain" onClick={() => setDeleting(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table cc-apps-table" aria-label="Apps list">
            <thead><tr><SortHead k="name" label="App" sort={sort} desc={desc} onSort={onSort} /><th scope="col">Description</th>
              <SortHead k="status" label="Status" sort={sort} desc={desc} onSort={onSort} /><SortHead k="version" label="Version" sort={sort} desc={desc} onSort={onSort} />
              <th scope="col">For</th><SortHead k="used" label="Used (30 days)" sort={sort} desc={desc} onSort={onSort} />
              <SortHead k="updated" label="Last changed" sort={sort} desc={desc} onSort={onSort} />
              {maker && <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th>}</tr></thead>
            <tbody>
              {pageRows(shown, filters.page, size).map((a) => (
                <tr key={a.id} onClick={rowClick(() => openApp(a.id))}>
                  <td><strong>{a.name}</strong>{a.folder ? <span className="cc-none"> · {a.folder}</span> : null}</td>
                  <td className="cc-clip cc-fill" title={a.description ?? undefined}>{a.description ?? ""}</td>
                  <td><span className={"cc-pill is-" + (a.status === "draft" ? "disabled" : "active")}><span className="cc-pill-dot" />{a.status === "draft" ? "Draft" : "Live"}</span>
                    {a.status !== "draft" && a.has_draft && <span className="cc-tag">changes not published</span>}</td>
                  <td>{a.version ? "v" + a.version : <span className="cc-none">None</span>}</td>
                  <td className="cc-clip">{forWho(a)}</td>
                  <td>{a.used_30d ?? 0}</td>
                  <td title={a.updated_by ? "By " + a.updated_by : undefined}>{when(a.updated)}</td>
                  {maker && <td className="cc-list-menu"><RowMenu label={"Actions for " + a.name} items={[
                    { key: "open", label: "Open", onSelect: () => openApp(a.id) },
                    ...(a.can_edit !== false ? [{ key: "edit", label: "Edit", onSelect: () => { edit(a.id); } }] : []),
                    ...(a.can_edit !== false && (a.has_draft || a.status === "draft") ? [{ key: "preview", label: "Preview the draft", onSelect: () => openApp(a.id, true) }] : []),
                    ...(a.can_edit !== false ? [{ key: "versions", label: "Versions…", onSelect: () => setVersions(a) }] : []),
                    { key: "copy", label: "Copy…", onSelect: () => setCopying(a) },
                    { key: "embed", label: "Embed links…", onSelect: () => setEmbeds(a) },
                    ...(a.can_edit !== false ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setDeleting(a) }] : [])]} /></td>}
                </tr>
              ))}
              {list && !shown.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{list.length ? "No apps match. Clear the filters to see them all."
                : maker ? "No apps yet. Make one with Create app." : "No apps are shared with you yet."}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {list && <Pager total={shown.length} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} />}
      </div>
      {embeds && <EmbedLinks api={api} app={embeds} onClose={() => setEmbeds(null)} onNotice={onNotice} />}
      {copying && <CopyApp api={api} app={copying} onClose={() => setCopying(null)} onDone={(made) => { setCopying(null); onNotice("Made the draft " + made.name + ". Change it, then publish."); load(); setEditing(made); }} />}
      {versions && <AppVersions api={api} app={versions} onClose={() => setVersions(null)} onRestored={(t) => { onNotice(t); setVersions(null); load(); }} />}
      {editing && <AppDesigner api={api} app={editing === "new" ? null : editing} onClose={() => { setEditing(null); load(); }} onSaved={(t) => { onNotice(t); setEditing(null); load(); }}
        onNotice={onNotice} onPreview={(id) => { setEditing(null); setBackToBuilder(true); openApp(id, true); }} />}
    </section>
  );
}

/** A14: copy an app to make a similar one; the copy is a draft that opens in the builder. */
function CopyApp({ api, app, onClose, onDone }: { api: CrApi; app: AppInfo; onClose: () => void; onDone: (made: AppInfo) => void }) {
  const [name, setName] = useState(app.name + " (copy)");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const go = () => { setBusy(true); api.duplicateApp(app.id, name).then((made) => onDone(made), (e) => { setBusy(false); setError(message(e)); }); };
  return (
    <Dialog open title={"Copy " + app.name} width={520} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={busy || !name.trim()} onClick={go}>{busy ? "Copying…" : "Copy and open"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p>The copy has the same pages, fields, buttons, folder and users as {app.name}. It starts as a draft, so nobody sees it until you publish it.</p>
      <Field label="Name of the copy">{(id) => <TextInput id={id} value={name} maxLength={120} autoFocus onChange={(e) => setName(e.target.value)}
        onKeyDown={(e) => { if (e.key === "Enter" && name.trim() && !busy) go(); }} />}</Field>
    </Dialog>
  );
}

type Fields = Record<string, string | boolean>;

/** Using an app: its pages, fields and buttons; runs started by a button are followed until they finish. */
export function AppView({ api, appId, onBack, backLabel, initial, initialPage, onPage, draft }: { api: AppApi; appId: string; onBack?: () => void; backLabel?: string;
  initial?: Record<string, string>;
  /** A2: the page to open first (from the address), and where to report the page shown. */
  initialPage?: string; onPage?: (page: string) => void;
  /** A6: preview the unpublished draft (its makers only); buttons really run. */
  draft?: boolean }) {
  const [app, setApp] = useState<AppInfo | null>(null);
  const [page, setPageState] = useState<string>("");
  const setPage = (p: string) => { setPageState(p); onPage?.(p); };
  // A1: Records lists load again after a button changes records: a count per entity (lower case), and one for all lists
  const [stamps, setStamps] = useState<{ all: number; by: Record<string, number> }>({ all: 0, by: {} });
  const refresh = (entities?: string[] | null) => setStamps((s) => entities ? { all: s.all, by: entities.reduce((m, e) => ({ ...m, [e.toLowerCase()]: (m[e.toLowerCase()] ?? 0) + 1 }), s.by) }
    : { all: s.all + 1, by: s.by });
  const [fields, setFields] = useState<Fields>(initial ?? {});
  const [result, setResult] = useState<{ text: string; outputs?: Record<string, unknown>; error?: boolean } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.app(appId, draft).then((a) => { const pages = a.definition?.pages ?? []; setApp(a);
    setPageState(pages.some((p) => p.id === initialPage) ? initialPage! : pages[0]?.id ?? ""); }, (e) => setError(message(e))); }, [api, appId]);   // eslint-disable-line react-hooks/exhaustive-deps
  const current = app?.definition?.pages.find((p) => p.id === page);
  // RU-082: the app's own field labels, so a records list says "Customer", not the stored name "customer"
  const labels = useMemo(() => Object.fromEntries((app?.definition?.pages ?? []).flatMap((p) => p.components)
    .filter((c) => c.kind === "input" && c.name && c.label).map((c) => [c.name!, c.label!])), [app]);
  /** Follows a run to its end; true when it succeeded. */
  const follow = async (runId: string, success: string) => {
    for (let i = 0; i < 900; i++) {
      const s = await api.appRun(appId, runId);
      if (!["queued", "running", "paused", "suspended"].includes(s.status)) {
        if (s.status === "success") { setResult({ text: success, outputs: s.outputs }); return true; }
        setResult({ text: "The agent ended " + s.status + (s.error ? ": " + s.error : "."), error: true });
        return false;
      }
      setResult({ text: s.status === "queued" ? "Waiting for a runner…" : "Working…" });
      await new Promise((r) => setTimeout(r, 2000));
    }
    return false;
  };
  /** A5: after a button worked, its page's fields are cleared (unless the button keeps them), so a second press does not add the same again. */
  const clearPage = (c: AppComponent) => {
    if (c.after === "keep") return;
    const names = new Set((current?.components ?? []).filter((x) => x.kind === "input" && x.name).map((x) => x.name!));
    // back to how the page opened: empty, or the values an embedding site passed in
    setFields((f) => ({ ...Object.fromEntries(Object.entries(f).filter(([k]) => !names.has(k))), ...Object.fromEntries(Object.entries(initial ?? {}).filter(([k]) => names.has(k))) }));
  };
  const press = async (c: AppComponent) => {
    setBusy(true); setError(null);
    try {
      const r = await api.appAct(appId, c.id, fields, draft);
      if (r.page) { setPage(r.page); setResult(null); return; }
      if (r.run_id) { if (await follow(r.run_id, r.message ?? "Done.")) { refresh(null); clearPage(c); } }   // the agent may have changed records
      else { setResult({ text: r.message ?? "Done.", outputs: r.outputs }); if (r.refresh?.length) refresh(r.refresh); clearPage(c); }
    } catch (e) { setResult({ text: message(e), error: true }); }
    finally { setBusy(false); }
  };
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-app-title">
      <header className="cc-list-head">
        {onBack && <Button kind="plain" onClick={onBack}>{backLabel ?? "← Apps"}</Button>}
        <h1 id="cc-app-title">{app?.name ?? "App"}</h1>
        {app && app.definition && app.definition.pages.length > 1 && <span className="cc-inline" role="tablist" aria-label="Pages">
          {app.definition.pages.map((p) => <Button key={p.id} kind={p.id === page ? "secondary" : "plain"} role="tab" aria-selected={p.id === page} onClick={() => setPage(p.id)}>{p.title || p.id}</Button>)}</span>}
      </header>
      {draft && <p className="cc-list-bulk" role="status"><strong>Preview of the draft.</strong>&nbsp;People using the app still see
        {app?.version ? " version " + app.version : " nothing until it is published"}. Buttons here really run: records, work items and agent runs are real.</p>}
      {error && <p className="st-alert" role="alert">{error}</p>}
      {current && <div className="cc-list-panel cc-app-page" role="form" aria-label={current.title || app?.name}>
        {current.components.map((c) => <AppPart key={c.id} api={api} appId={appId} c={c} fields={fields} setFields={setFields} result={result} busy={busy} onPress={press}
          labels={labels} stamp={stamps.all + (c.entity ? stamps.by[c.entity.toLowerCase()] ?? 0 : 0)} draft={draft} />)}
      </div>}
    </section>
  );
}

function AppPart({ api, appId, c, fields, setFields, result, busy, onPress, labels, stamp, draft }: { api: AppApi; appId: string; c: AppComponent; fields: Fields;
  setFields: (f: Fields) => void; result: { text: string; outputs?: Record<string, unknown>; error?: boolean } | null; busy: boolean; onPress: (c: AppComponent) => void;
  labels: Record<string, string>; stamp: number; draft?: boolean }) {
  const set = (v: string | boolean) => setFields({ ...fields, [c.name ?? ""]: v });
  switch (c.kind) {
    case "heading": return <h2 className="cc-log-title">{c.text}</h2>;
    case "text": return <p>{c.text}</p>;
    case "input": {
      const v = fields[c.name ?? ""];
      return <Field label={(c.label || c.name || "") + (c.required ? " (required)" : "")} hint={c.hint}>{(id) =>
        c.type === "boolean" ? <input id={id} type="checkbox" checked={v === true} onChange={(e) => set(e.target.checked)} />
          : c.type === "textarea" ? <TextArea id={id} rows={4} value={String(v ?? "")} onChange={(e) => set(e.target.value)} />
          : c.type === "choice" ? <Select id={id} value={String(v ?? "")} onChange={(e) => set(e.target.value)} options={[{ value: "", label: "" }, ...(c.choices ?? []).map((x) => ({ value: x, label: x }))]} />
          : <TextInput id={id} type={c.type === "number" ? "number" : c.type === "date" ? "date" : "text"} value={String(v ?? "")} onChange={(e) => set(e.target.value)} />}</Field>;
    }
    case "button": {
      const missing = c.requires?.some((n) => fields[n] === undefined || fields[n] === "");
      return <p><Button kind={c.style === "secondary" ? "secondary" : "primary"} disabled={busy || missing} onClick={() => onPress(c)}>{c.label || "Go"}</Button></p>;
    }
    case "result": return result ? <div className={result.error ? "st-alert" : "cc-list-bulk"} role="status"><span>{result.text}</span>
      {result.outputs && Object.keys(result.outputs).length > 0 && <dl className="cc-app-out">{Object.entries(result.outputs).map(([k, v]) =>
        <div key={k}><dt>{k}</dt><dd>{typeof v === "object" ? JSON.stringify(v) : String(v)}</dd></div>)}</dl>}</div> : null;
    case "records": return <AppRecords api={api} appId={appId} c={c} labels={labels} stamp={stamp} draft={draft} />;
    default: return null;
  }
}

/** A column title in words: the app's label for that field, else the stored name made readable (credit_limit: Credit limit). */
export const columnTitle = (name: string, labels: Record<string, string> = {}) => labels[name]
  ?? (name.replace(/([a-z0-9])([A-Z])/g, "$1 $2").replace(/[_-]+/g, " ").trim().toLowerCase().replace(/^./, (x) => x.toUpperCase()) || name);

function AppRecords({ api, appId, c, labels, stamp, draft }: { api: AppApi; appId: string; c: AppComponent; labels: Record<string, string>; stamp: number; draft?: boolean }) {
  const [data, setData] = useState<{ records: { id: string; data: Record<string, unknown> }[]; total: number; fields: { name: string }[] } | null>(null);
  const [q, setQ] = useState("");
  const [error, setError] = useState<string | null>(null);
  // stamp: changes when a button changed this list's entity (A1), so the list loads again with the same search
  useEffect(() => { api.appRecords(appId, c.id, q, draft).then(setData, (e) => setError(message(e))); }, [api, appId, c.id, q, stamp, draft]);
  const cols = c.columns?.length ? c.columns : (data?.fields ?? []).map((f) => f.name);
  return (
    <div>
      {c.title && <h3 className="cc-log-title">{c.title}</h3>}
      {error && <p className="st-alert" role="alert">{error}</p>}
      <span className="cc-list-search"><TextInput type="search" aria-label={"Search " + (c.title || c.entity)} placeholder="Search" value={q} onChange={(e) => setQ(e.target.value)} /></span>
      <table className="cc-list-table" aria-label={c.title || c.entity}>
        <thead><tr>{cols.map((k) => <th key={k} scope="col">{columnTitle(k, labels)}</th>)}</tr></thead>
        <tbody>{(data?.records ?? []).map((r) => <tr key={r.id} className="is-static">{cols.map((k) => <td key={k} className="cc-clip">{String(r.data[k] ?? "")}</td>)}</tr>)}
          {data && !data.records.length && <tr className="is-static"><td colSpan={Math.max(1, cols.length)} className="cc-none">No records.</td></tr>}</tbody>
      </table>
    </div>
  );
}

const newId = (kind: string, taken: Set<string>) => { let i = 1; while (taken.has(kind + i)) i++; return kind + i; };

/** Making or changing an app: name, audience, pages and their components in order. */
function AppDesigner({ api, app, onClose, onSaved, onNotice, onPreview }: { api: CrApi; app: AppInfo | null; onClose: () => void; onSaved: (t: string) => void;
  onNotice: (t: string) => void; onPreview: (id: string) => void }) {
  // A6: the app's id once its first draft is saved; whether the pages differ from what was last saved
  const [savedId, setSavedId] = useState<string | null>(app?.id ?? null);
  const [hasDraft, setHasDraft] = useState(!!app?.draft_shown);
  const [publishing, setPublishing] = useState<string | null>(null);   // the note while the Publish box is open
  const [discarding, setDiscarding] = useState(false);
  const [busy, setBusy] = useState(false);
  const [v, setV] = useState({ name: app?.name ?? "", description: app?.description ?? "", audience: app?.audience ?? [], folder: app?.folder ?? "" });
  const [def, setDef] = useState<AppDefinition>(app?.definition ?? { pages: [{ id: "main", title: "Main", components: [
    { id: "heading1", kind: "heading", text: "Request" }, { id: "input1", kind: "input", name: "customer", label: "Customer", type: "text", required: true },
    { id: "button1", kind: "button", label: "Submit", action: { kind: "create_record", entity: "", values: { customer: "{customer}" } } }, { id: "result1", kind: "result" }] }] });
  const [pageIdx, setPageIdx] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const page = def.pages[pageIdx];
  const ids = useMemo(() => new Set(def.pages.flatMap((p) => p.components.map((c) => c.id))), [def]);
  const setPageComps = (comps: AppComponent[]) => setDef({ pages: def.pages.map((p, i) => i === pageIdx ? { ...p, components: comps } : p) });
  const setComp = (i: number, c: AppComponent) => setPageComps(page.components.map((x, j) => j === i ? c : x));
  const move = (i: number, d: number) => { const l = [...page.components]; const [x] = l.splice(i, 1); l.splice(i + d, 0, x); setPageComps(l); };
  // RU-075: a new part goes after the part being worked on (the one last clicked or typed in), or where "Place" says;
  // the end only when no part is chosen. The new part then becomes the one worked on, so parts added in a row stay in order.
  const [place, setPlace] = useState<string>("end");
  const after = page.components.findIndex((c) => "after:" + c.id === place);
  const at = place === "top" ? 0 : after >= 0 ? after + 1 : page.components.length;
  const placeValue = place === "top" || after >= 0 ? place : "end";
  const add = (kind: string) => {
    const made = { id: newId(kind, ids), kind, ...(kind === "input" ? { name: newId("field", new Set(page.components.map((c) => c.name ?? ""))), type: "text" } : {}),
      ...(kind === "button" ? { label: "Go", action: { kind: "run_agent", agent: "", inputs: {} } } : {}) } as AppComponent;
    const l = [...page.components];
    l.splice(at, 0, made);
    setPageComps(l);
    setPlace("after:" + made.id);
  };
  const body = () => ({ name: v.name.trim(), description: v.description, folder: v.folder.trim(), audience: v.audience, definition: def });
  /** Saves the pages as a draft: people using the app still get the published version. */
  const saveDraft = async () => {
    setBusy(true); setError(null);
    try { const r = await api.saveApp(savedId, { ...body(), draft: true }); setSavedId(r.id); setHasDraft(true); return r.id; }
    catch (e) { setError(message(e)); return null; }
    finally { setBusy(false); }
  };
  const publish = (note: string) => { setBusy(true); setError(null);
    api.saveApp(savedId, { ...body(), comment: note.trim() || undefined }).then((r) => onSaved("Published " + r.name + (r.version ? " as version " + r.version : "") + "."),
      (e) => { setBusy(false); setError(message(e)); }); };
  const discard = () => savedId && api.discardAppDraft(savedId).then(() => api.app(savedId, true)).then((a) => {
    setDef(a.definition ?? def); setV({ name: a.name, description: a.description ?? "", audience: a.audience ?? [], folder: a.folder ?? "" });
    setHasDraft(false); setDiscarding(false); setPageIdx(0); onNotice("Discarded the draft of " + a.name + "; the builder shows version " + (a.version ?? 1) + " again.");
  }, (e) => { setDiscarding(false); setError(message(e)); });
  const live = app?.status === "live" ? app.version ?? 1 : 0;
  return (
    <Dialog open title={app ? "App " + app.name : "New app"} width={980} onClose={onClose}
      footer={publishing !== null
        ? <><span className="cc-app-pubnote"><TextInput aria-label="What changed" placeholder="What changed (optional), such as: added the Amount field" maxLength={1000} value={publishing}
            autoFocus onChange={(e) => setPublishing(e.target.value)} onKeyDown={(e) => { if (e.key === "Enter" && !busy) publish(publishing); }} /></span>
          <Button kind="plain" onClick={() => setPublishing(null)}>Back</Button>
          <Button kind="primary" disabled={busy || !v.name.trim()} onClick={() => publish(publishing)}>{live ? "Publish as version " + (live + 1) : "Publish"}</Button></>
        : <><Button kind="plain" onClick={onClose}>Cancel</Button>
          <Button kind="secondary" disabled={busy || !v.name.trim()} title="Save the draft and open it as its users will see it"
            onClick={async () => { const id = await saveDraft(); if (id) onPreview(id); }}>Preview</Button>
          <Button kind="secondary" disabled={busy || !v.name.trim()} onClick={async () => { if (await saveDraft()) onNotice("Saved the draft of " + v.name.trim() + "."); }}>Save draft</Button>
          <Button kind="primary" disabled={busy || !v.name.trim()} onClick={() => setPublishing("")}>Publish…</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {(hasDraft || app?.status === "draft") && <div className="cc-list-bulk" role="status">
        <span>{live ? "You are changing a draft. People using the app still see version " + live + " until you publish."
          : "This app is not published yet: nobody can use it until you publish it."}</span>
        {live > 0 && hasDraft && !discarding && <Button kind="plain" onClick={() => setDiscarding(true)}>Discard draft…</Button>}
        {discarding && <><span>Throw away the draft and go back to version {live}?</span><Button kind="danger" onClick={discard}>Discard</Button>
          <Button kind="plain" onClick={() => setDiscarding(false)}>Keep it</Button></>}
      </div>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={120} onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
        <Field label="Description">{(id) => <TextInput id={id} value={v.description} maxLength={500} onChange={(e) => setV({ ...v, description: e.target.value })} />}</Field>
        <Field label="Folder" hint="Groups apps in the list, such as /Finance; empty for the top level">{(id) => <TextInput id={id} value={v.folder} maxLength={400} placeholder="/Finance"
          onChange={(e) => setV({ ...v, folder: e.target.value })} />}</Field>
      </div>
      <div role="group" aria-label="Who may use it" className="cc-inline">
        <strong>For</strong>
        {ROLES.map(([k, l]) => <label key={k} className="st-check-line"><input type="checkbox" checked={v.audience.includes(k)}
          onChange={(e) => setV({ ...v, audience: e.target.checked ? [...v.audience, k] : v.audience.filter((x) => x !== k) })} /> {l}</label>)}
        <span className="cc-none">{v.audience.length ? "" : "(none ticked: everyone signed in)"}</span>
      </div>
      <div className="cc-inline" role="group" aria-label="Pages">
        {def.pages.map((p, i) => <Button key={p.id} kind={i === pageIdx ? "secondary" : "plain"} onClick={() => { setPageIdx(i); setPlace("end"); }}>{p.title || p.id}</Button>)}
        <Button kind="plain" onClick={() => { const pid = newId("page", new Set(def.pages.map((p) => p.id))); setDef({ pages: [...def.pages, { id: pid, title: "Page " + (def.pages.length + 1), components: [] }] }); setPageIdx(def.pages.length); }}>+ Page</Button>
        {def.pages.length > 1 && <Button kind="plain" onClick={() => { setDef({ pages: def.pages.filter((_, i) => i !== pageIdx) }); setPageIdx(0); }}>Remove this page</Button>}
      </div>
      <Field label="Page title">{(id) => <TextInput id={id} value={page.title} onChange={(e) => setDef({ pages: def.pages.map((p, i) => i === pageIdx ? { ...p, title: e.target.value } : p) })} />}</Field>
      <ol className="cc-app-design" aria-label="Components">
        {page.components.map((c, i) => (
          <li key={c.id} className={place === "after:" + c.id ? "is-working" : undefined} onFocusCapture={() => setPlace("after:" + c.id)}>
            <div className="cc-inline"><strong>{KIND_LABEL[c.kind]}</strong> <code>{c.id}</code><span className="ov-fill" />
              <Button kind="plain" aria-label={"Move " + c.id + " up"} disabled={i === 0} onClick={() => move(i, -1)}>↑</Button>
              <Button kind="plain" aria-label={"Move " + c.id + " down"} disabled={i === page.components.length - 1} onClick={() => move(i, 1)}>↓</Button>
              <Button kind="plain" aria-label={"Remove " + c.id} onClick={() => { setPageComps(page.components.filter((_, j) => j !== i)); setPlace("end"); }}>Remove</Button></div>
            <ComponentEditor api={api} c={c} pages={def.pages.map((p) => p.id)} onChange={(x) => setComp(i, x)} />
          </li>
        ))}
      </ol>
      <div className="cc-inline cc-app-add" role="group" aria-label="Add a component"><span>Add</span>
        {Object.entries(KIND_LABEL).map(([k, l]) => <Button key={k} kind="secondary" onClick={() => add(k)}>{l}</Button>)}
        <Select aria-label="Place" value={placeValue} onChange={(e) => setPlace(e.target.value)} options={[{ value: "top", label: "At the top" },
          ...page.components.map((c) => ({ value: "after:" + c.id, label: "After " + KIND_LABEL[c.kind].toLowerCase() + " " + c.id })), { value: "end", label: "At the end" }]} /></div>
    </Dialog>
  );
}

const asJson = (o: unknown) => JSON.stringify(o ?? {}, null, 1);

function JsonField({ label, value, onChange, hint }: { label: string; value: unknown; onChange: (v: Record<string, unknown>) => void; hint?: string }) {
  const [text, setText] = useState(asJson(value));
  const [bad, setBad] = useState(false);
  return <Field label={label} hint={bad ? "Not valid JSON yet" : hint}>{(id) => <TextArea id={id} rows={3} className="ui-mono" value={text}
    onChange={(e) => { setText(e.target.value); try { onChange(JSON.parse(e.target.value)); setBad(false); } catch { setBad(true); } }} />}</Field>;
}

/** The agent a button runs: chosen from the live agents (a typed path when the list cannot be read). */
function AgentChoice({ api, value, onChange }: { api: CrApi; value: string; onChange: (v: string) => void }) {
  const [list, setList] = useState<string[] | null>(null);
  useEffect(() => { api.liveAgents().then((b) => setList(b.map((x) => x.path)), () => setList(null)); }, [api]);
  return <Field label="Agent">{(id) => list && list.length
    ? <Select id={id} value={value} onChange={(e) => onChange(e.target.value)} options={[{ value: "", label: "Choose an agent" },
        ...[...list, ...(value && !list.includes(value) ? [value] : [])].map((p) => ({ value: p, label: p.replace(/\.flow\.json$/, "").split("/").pop()!, group: p.includes("/") ? p.slice(0, p.lastIndexOf("/")) : undefined }))]} />
    : <TextInput id={id} value={value} placeholder="Finance/Refund.flow.json" onChange={(e) => onChange(e.target.value)} />}</Field>;
}

/**
 * RU-075: where a button's agent runs, picked by name from the runner pools and runners (the id is kept underneath);
 * the two typed id boxes only when neither list can be read.
 */
export function RunsOn({ api, pool, runner, onChange }: { api: CrApi; pool: string; runner: string; onChange: (v: { pool: string; runner: string }) => void }) {
  const [lists, setLists] = useState<{ pools: { id: string; name: string }[]; runners: { id: string; name: string }[] } | null | undefined>(undefined);
  useEffect(() => {
    Promise.allSettled([api.pools(), api.runners()]).then(([p, r]) => setLists(p.status === "rejected" && r.status === "rejected" ? null
      : { pools: p.status === "fulfilled" ? p.value : [], runners: r.status === "fulfilled" ? r.value : [] }));
  }, [api]);
  if (lists === null) return <>
    <Field label="Runner pool id" hint="Or a runner id below">{(id) => <TextInput id={id} value={pool} onChange={(e) => onChange({ pool: e.target.value, runner })} />}</Field>
    <Field label="Runner id">{(id) => <TextInput id={id} value={runner} onChange={(e) => onChange({ pool, runner: e.target.value })} />}</Field></>;
  const value = pool ? "pool:" + pool : runner ? "runner:" + runner : "";
  const known = (l: { id: string }[], id: string) => !id || l.some((x) => x.id === id);
  const options = [{ value: "", label: lists ? "Choose a runner pool or a runner" : "Loading…" },
    ...(lists?.pools ?? []).map((p) => ({ value: "pool:" + p.id, label: p.name || p.id, description: p.id, group: "Runner pools" })),
    ...(lists?.runners ?? []).map((r) => ({ value: "runner:" + r.id, label: r.name || r.id, description: r.id, group: "Runners" })),
    ...(lists && pool && !known(lists.pools, pool) ? [{ value: "pool:" + pool, label: pool + " (not found)", group: "Runner pools" }] : []),
    ...(lists && !pool && runner && !known(lists.runners, runner) ? [{ value: "runner:" + runner, label: runner + " (not found)", group: "Runners" }] : [])];
  return <Field label="Runs on" hint="A pool runs it on a free runner in that pool">{(id) => <Select id={id} value={value} options={options}
    onChange={(e) => { const v = e.target.value; onChange({ pool: v.startsWith("pool:") ? v.slice(5) : "", runner: v.startsWith("runner:") ? v.slice(7) : "" }); }} />}</Field>;
}

/** A button's agent inputs: one field per input of the chosen agent; values may name the app's fields as {field}. */
function ButtonInputs({ api, agent, value, onChange }: { api: CrApi; agent: string; value: unknown; onChange: (v: Record<string, unknown>) => void }) {
  const [vars, setVars] = useState<FlowVariable[] | null>(null);
  useEffect(() => {
    if (agent) api.agentFlow(agent, "production").then((r) => setVars((r.flow.variables ?? []).filter((v) => v.direction === "input" || v.direction === "in_out")), () => setVars(null));
  }, [api, agent]);
  return <AgentInputs label="Inputs of the agent" inputs={vars} refs="{field}" value={(value && typeof value === "object" && !Array.isArray(value) ? value : {}) as Record<string, unknown>}
    onChange={onChange} credentials={vaultRefsFrom(api)} />;
}

function ComponentEditor({ api, c, pages, onChange }: { api: CrApi; c: AppComponent; pages: string[]; onChange: (c: AppComponent) => void }) {
  const t = (k: keyof AppComponent, label: string, hint?: string) => <Field label={label} hint={hint}>{(id) =>
    <TextInput id={id} value={String(c[k] ?? "")} onChange={(e) => onChange({ ...c, [k]: e.target.value })} />}</Field>;
  switch (c.kind) {
    case "heading": case "text": return t("text", "Text");
    case "input": return <div className="cc-grid2">
      {t("name", "Field name", "Used as {name} in buttons")}{t("label", "Label")}
      <Field label="Type">{(id) => <Select id={id} value={c.type ?? "text"} onChange={(e) => onChange({ ...c, type: e.target.value })}
        options={[["text", "Text"], ["textarea", "Long text"], ["number", "Number"], ["date", "Date"], ["boolean", "Yes/no"], ["choice", "Choice"]].map(([value, label]) => ({ value, label }))} />}</Field>
      {c.type === "choice" ? <Field label="Choices" hint="Separated by commas">{(id) => <TextInput id={id} value={(c.choices ?? []).join(", ")}
        onChange={(e) => onChange({ ...c, choices: e.target.value.split(",").map((x) => x.trim()).filter(Boolean) })} />}</Field> : t("hint", "Hint")}
      <label className="st-check-line"><input type="checkbox" checked={!!c.required} onChange={(e) => onChange({ ...c, required: e.target.checked })} /> Required</label>
    </div>;
    case "records": return <div className="cc-grid2">{t("entity", "Entity")}{t("title", "Title")}
      <Field label="Columns" hint="Empty: every field">{(id) => <TextInput id={id} value={(c.columns ?? []).join(", ")}
        onChange={(e) => onChange({ ...c, columns: e.target.value.split(",").map((x) => x.trim()).filter(Boolean) })} />}</Field>{t("sort", "Sort by")}</div>;
    case "result": return <p className="cc-none">Shows the message and outputs of the last button pressed.</p>;
    case "button": {
      const a = c.action ?? { kind: "run_agent" };
      const setA = (x: Partial<NonNullable<AppComponent["action"]>>) => onChange({ ...c, action: { ...a, ...x } });
      return <div>
        <div className="cc-grid2">{t("label", "Label")}
          <Field label="Does">{(id) => <Select id={id} value={a.kind} onChange={(e) => setA({ kind: e.target.value })}
            options={[["run_agent", "Run an agent"], ["create_record", "Add a data store record"], ["add_queue_item", "Add a work item"], ["go_page", "Open a page"]].map(([value, label]) => ({ value, label }))} />}</Field>
          <Field label="Needs fields" hint="Names, separated by commas; the button waits for them">{(id) => <TextInput id={id} value={(c.requires ?? []).join(", ")}
            onChange={(e) => onChange({ ...c, requires: e.target.value.split(",").map((x) => x.trim()).filter(Boolean) })} />}</Field>
          {a.kind !== "go_page" && <Field label="Message when done" hint="May use {field}">{(id) => <TextInput id={id} value={a.success ?? ""} onChange={(e) => setA({ success: e.target.value })} />}</Field>}
          {a.kind !== "go_page" && <Field label="After it works" hint="Clearing stops the same thing being sent twice">{(id) => <Select id={id} value={c.after ?? "clear"}
            onChange={(e) => onChange({ ...c, after: e.target.value === "keep" ? "keep" : undefined })}
            options={[{ value: "clear", label: "Clear the page's fields" }, { value: "keep", label: "Keep what was typed" }]} />}</Field>}
        </div>
        {a.kind === "run_agent" && <div className="cc-grid2">
          <AgentChoice api={api} value={a.agent ?? ""} onChange={(x) => setA({ agent: x })} />
          <RunsOn api={api} pool={a.pool ?? ""} runner={a.runner ?? ""} onChange={(x) => setA(x)} />
          </div>}
        {a.kind === "run_agent" && <ButtonInputs key={a.agent ?? ""} api={api} agent={a.agent ?? ""} value={a.inputs} onChange={(x) => setA({ inputs: x })} />}
        {a.kind === "create_record" && <div className="cc-grid2">
          <Field label="Entity">{(id) => <TextInput id={id} value={a.entity ?? ""} onChange={(e) => setA({ entity: e.target.value })} />}</Field>
          <JsonField label="Values" hint='Field to value, such as {"name": "{customer}"}' value={a.values} onChange={(x) => setA({ values: x })} /></div>}
        {a.kind === "add_queue_item" && <div className="cc-grid2">
          <Field label="Work queue">{(id) => <TextInput id={id} value={a.queue ?? ""} onChange={(e) => setA({ queue: e.target.value })} />}</Field>
          <JsonField label="Item data" value={a.data} onChange={(x) => setA({ data: x })} /></div>}
        {a.kind === "go_page" && <Field label="Page">{(id) => <Select id={id} value={a.page ?? ""} onChange={(e) => setA({ page: e.target.value })}
          options={[{ value: "", label: "" }, ...pages.map((p) => ({ value: p, label: p }))]} />}</Field>}
      </div>;
    }
    default: return null;
  }
}

/** A part in words for the compare list: "Button Save request", "Field Customer name", "Records Requests". */
const partName = (c: AppComponent) => "the " + (KIND_LABEL[c.kind] ?? c.kind).toLowerCase() + " \u201c" + (c.label || c.title || c.text?.slice(0, 40) || c.name || c.id) + "\u201d";
const PART_KEYS: Record<string, string> = { label: "label", text: "text", name: "field name", type: "type", required: "required setting", choices: "choices", hint: "hint",
  action: "what it does", requires: "fields it waits for", after: "after it works", entity: "entity", columns: "columns", sort: "sort", title: "title", style: "style" };

/**
 * A6: what changed from one version of an app to another, in words: pages and parts added, removed or changed (with
 * the settings that changed). Parts are matched by their id within a page, so moving a part shows as "moved".
 */
export function diffDefinitions(from: AppDefinition | undefined, to: AppDefinition | undefined): string[] {
  const out: string[] = [];
  const a = from?.pages ?? [], b = to?.pages ?? [];
  const same = (x: unknown, y: unknown) => JSON.stringify(x ?? null) === JSON.stringify(y ?? null);
  for (const p of a) if (!b.some((q) => q.id === p.id)) out.push("Removed the page " + (p.title || p.id));
  for (const q of b) {
    const p = a.find((x) => x.id === q.id);
    const where = " on the page " + (q.title || q.id);
    if (!p) { out.push("Added the page " + (q.title || q.id) + " (" + q.components.length + " part" + (q.components.length === 1 ? "" : "s") + ")"); continue; }
    if ((p.title ?? "") !== (q.title ?? "")) out.push("Renamed the page " + (p.title || p.id) + " to " + (q.title || q.id));
    for (const c of p.components) if (!q.components.some((d) => d.id === c.id)) out.push("Removed " + partName(c) + where);
    const order = (l: AppComponent[]) => l.map((c) => c.id).filter((id) => p.components.some((c) => c.id === id) && q.components.some((c) => c.id === id));
    for (const d of q.components) {
      const c = p.components.find((x) => x.id === d.id);
      if (!c) { out.push("Added " + partName(d) + where); continue; }
      const keys = [...new Set([...Object.keys(c), ...Object.keys(d)])].filter((k) => k !== "id" && !same((c as Record<string, unknown>)[k], (d as Record<string, unknown>)[k]));
      if (keys.length) out.push("Changed " + partName(d) + where + ": its " + keys.map((k) => PART_KEYS[k] ?? k).join(", "));
    }
    if (!same(order(p.components), order(q.components))) out.push("Moved parts" + where);
  }
  return out;
}

/** A6: an app's published versions: who published each and when, with its note; compare any two and restore an older one. */
function AppVersions({ api, app, onClose, onRestored }: { api: CrApi; app: AppInfo; onClose: () => void; onRestored: (t: string) => void }) {
  const [list, setList] = useState<AppVersion[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [cmp, setCmp] = useState<{ from: string; to: string }>({ from: "", to: "" });
  const [changes, setChanges] = useState<string[] | null>(null);
  const [restoring, setRestoring] = useState<AppVersion | null>(null);
  useEffect(() => { api.appVersions(app.id).then((l) => {
    setList(l);
    const liveV = l.find((x) => x.live)?.version ?? l[0]?.version;
    setCmp({ from: String(l.find((x) => x.version !== liveV)?.version ?? liveV ?? ""), to: app.has_draft ? "draft" : String(liveV ?? "") });
  }, (e) => setError(message(e))); }, [api, app.id, app.has_draft]);
  const label = (v: string) => v === "draft" ? "The draft" : "Version " + v;
  const compare = () => { setChanges(null); setError(null);
    Promise.all([cmp.from, cmp.to].map((v) => api.appVersion(app.id, v === "draft" ? "draft" : Number(v))))
      .then(([a, b]) => setChanges(diffDefinitions(a.definition, b.definition)), (e) => setError(message(e))); };
  const restore = (x: AppVersion) => api.restoreAppVersion(app.id, x.version)
    .then((r) => onRestored("Published version " + x.version + " of " + app.name + " again, as version " + (r.version ?? "") + "."), (e) => { setRestoring(null); setError(message(e)); });
  const choices = [...(app.has_draft ? [{ value: "draft", label: "The draft" }] : []), ...(list ?? []).map((x) => ({ value: String(x.version), label: "Version " + x.version + (x.live ? " (live)" : "") }))];
  return (
    <Dialog open title={"Versions of " + app.name} width={820} onClose={onClose} footer={<Button kind="plain" onClick={onClose}>Close</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {restoring && <div className="cc-list-bulk" role="alert"><span>Publish version {restoring.version} again? It becomes the next version and its users get it at once.
        {app.has_draft ? " The draft being worked on is replaced." : ""}</span>
        <Button kind="primary" onClick={() => restore(restoring)}>Restore</Button><Button kind="plain" onClick={() => setRestoring(null)}>Cancel</Button></div>}
      <table className="cc-list-table" aria-label="Versions">
        <thead><tr><th scope="col">Version</th><th scope="col">Published</th><th scope="col">By</th><th scope="col">What changed</th><th scope="col"><span className="st-sr">Restore</span></th></tr></thead>
        <tbody>
          {(list ?? []).map((x) => <tr key={x.version} className="is-static">
            <td>v{x.version}{x.live && <span className="cc-pill is-active"><span className="cc-pill-dot" />Live</span>}</td>
            <td>{when(x.published)}</td><td>{x.published_by}</td><td className="cc-clip" title={x.comment ?? undefined}>{x.comment ?? <span className="cc-none">No note</span>}</td>
            <td>{!x.live && <Button kind="plain" onClick={() => setRestoring(x)}>Restore…</Button>}</td></tr>)}
          {list && !list.length && <tr className="is-static"><td colSpan={5} className="cc-none">Not published yet: the first publish makes version 1.</td></tr>}
          {!list && !error && <tr className="is-static"><td colSpan={5} className="cc-none" role="status">Loading…</td></tr>}
        </tbody>
      </table>
      {choices.length > 1 && <>
        <h3 className="cc-log-title">Compare</h3>
        <div className="cc-inline cc-app-cmp" role="group" aria-label="Compare two versions">
          <Select aria-label="From" value={cmp.from} onChange={(e) => { setCmp({ ...cmp, from: e.target.value }); setChanges(null); }} options={choices} />
          <span>with</span>
          <Select aria-label="To" value={cmp.to} onChange={(e) => { setCmp({ ...cmp, to: e.target.value }); setChanges(null); }} options={choices} />
          <Button kind="secondary" disabled={!cmp.from || !cmp.to || cmp.from === cmp.to} onClick={compare}>Compare</Button>
        </div>
        {changes && <div role="region" aria-label="Changes">
          <p><strong>From {label(cmp.from).toLowerCase()} to {label(cmp.to).toLowerCase()}:</strong>{changes.length ? "" : " no change to the pages."}</p>
          {changes.length > 0 && <ul className="cc-app-changes">{changes.map((t, i) => <li key={i}>{t}</li>)}</ul>}
        </div>}
      </>}
    </Dialog>
  );
}

/**
 * An app's embed links (G68): each names the sites that may show the app in a frame; its key is shown once. The
 * chat app package puts the link in a tab of a chat tool.
 */
function EmbedLinks({ api, app, onClose, onNotice }: { api: CrApi; app: AppInfo; onClose: () => void; onNotice: (t: string) => void }) {
  const [list, setList] = useState<AppEmbed[] | null>(null);
  const [v, setV] = useState({ name: "", origins: "" });
  const [made, setMade] = useState<AppEmbed & { key: string; path: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(() => { api.appEmbeds(app.id).then(setList, (e) => setError(message(e))); }, [api, app.id]);
  useEffect(() => { load(); }, [load]);
  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const make = () => api.makeAppEmbed(app.id, { name: v.name.trim(), origins: v.origins.split(/[\s,]+/).filter(Boolean) })
    .then((r) => { setMade(r); setV({ name: "", origins: "" }); setError(null); load(); }, (e) => setError(message(e)));
  const remove = (e: AppEmbed) => api.deleteAppEmbed(app.id, e.id).then(() => { onNotice("Removed the embed link " + e.name + "; pages using it stop working."); load(); }, (x) => setError(message(x)));
  const chat = () => made && api.chatPackage(app.id, made.id, made.key, origin).then((blob) => {
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob); a.download = app.name.replace(/[^A-Za-z0-9 _-]/g, "") + " chat app.zip"; a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 10_000);
  }, (e) => setError(message(e)));
  return (
    <Dialog open title={"Embed links for " + app.name} width={760} onClose={onClose} footer={<Button kind="plain" onClick={onClose}>Close</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="cc-none">An embed link shows this app inside another site (a CRM, a service desk, a chat tool, an intranet) without signing in.
        Whoever has the link can use the app, with the rights of its publisher, so make one only for what that site's users may do.
        Add fields to the link's query to fill them in, such as ?customer=ACME.</p>
      {made && <div className="cc-list-bulk" role="status">
        <span>The link for {made.name}, shown this once: copy it now.</span>
        <TextInput readOnly mono aria-label="Embed link" value={origin + made.path} onFocus={(e) => e.currentTarget.select()} />
        <Button kind="secondary" onClick={chat} title="A package that adds the link as a tab in a chat tool that takes app packages">Chat app package</Button>
        <Button kind="plain" onClick={() => setMade(null)}>Done</Button>
      </div>}
      <table className="cc-list-table" aria-label="Embed links">
        <thead><tr><th scope="col">Link</th><th scope="col">Sites</th><th scope="col">Made</th><th scope="col">Last used</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
        <tbody>
          {(list ?? []).map((e) => <tr key={e.id} className="is-static"><td>{e.name}</td><td className="cc-clip" title={e.origins.join(" ")}>{e.origins.join(" ")}</td>
            <td>{when(e.created)}</td><td>{e.last_used ? when(e.last_used) : "Never"}</td>
            <td><Button kind="plain" aria-label={"Remove " + e.name} onClick={() => remove(e)}>Remove</Button></td></tr>)}
          {list && !list.length && <tr className="is-static"><td colSpan={5} className="cc-none">No embed links yet.</td></tr>}
        </tbody>
      </table>
      <h3 className="cc-log-title">New embed link</h3>
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={80} placeholder="CRM account page" onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
        <Field label="Sites that may show it" hint="https:// addresses, separated by spaces; *. for every subdomain">{(id) =>
          <TextInput id={id} value={v.origins} placeholder="https://crm.acme.example https://*.intranet.acme.example" onChange={(e) => setV({ ...v, origins: e.target.value })} />}</Field>
      </div>
      <p><Button kind="primary" disabled={!v.name.trim() || !v.origins.trim()} onClick={make}>Make the link</Button></p>
    </Dialog>
  );
}
