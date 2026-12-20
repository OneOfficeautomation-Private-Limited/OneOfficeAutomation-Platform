import "./consoleApi";
import { useCallback, useEffect, useId, useMemo, useState } from "react";
import type { CrApi, CrUser, FlowVariable } from "../../api/cr";
import type { AppComponent, AppCondition, AppDefinition, AppEmbed, AppInfo, AppRegistryEntry, AppVersion } from "./consoleApi";
import { calcText } from "./appCalc";
import { problem, required as isRequired, shown, startValues, usedBy } from "./appRules";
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
export type AppApi = Pick<CrApi, "app" | "appAct" | "appRun" | "appRecords" | "appOptions" | "appUpload">;

const HELP: HelpTopic = { title: "Apps", about: "Simple apps made of pages, fields and buttons, used here in the console by people who never open Studio.",
  items: [
    { name: "Components", text: "Heading, Text, Field, Button, Records (a table of a data store entity) and Result (what the last button gave back)." },
    { name: "Field types", text: "Text, long text, number, date, yes/no, choice and several choices (each may allow other answers), e-mail address, phone number, amount of money (with its currency), "
      + "a choice from a data store entity, a person, a file upload, a hidden value, a read-only value and a calculated value (a formula such as {quantity} * {price})." },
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
  // A7: the builder is a page of its own (three panes), in place of the list
  if (editing) return <AppDesigner api={api} app={editing === "new" ? null : editing} onClose={() => { setEditing(null); load(); }} onSaved={(t) => { onNotice(t); setEditing(null); load(); }}
    onNotice={onNotice} onPreview={(id) => { setEditing(null); setBackToBuilder(true); openApp(id, true); }} />;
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

type Fields = Record<string, string | boolean | string[]>;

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
  // A9: after a button was refused, fields say what is missing too (until then only what is wrong)
  const [tried, setTried] = useState(false);
  const [result, setResult] = useState<AppResult | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.app(appId, draft).then((a) => { const pages = a.definition?.pages ?? []; setApp(a);
    setFields(startValues(pages.flatMap((p) => p.components), initial));   // A9: each field's default, then the link's values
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
  // A8: fields are drawn afresh after a clear, so an "Other" box or a chosen file does not stay on screen
  const [resets, setResets] = useState(0);
  const clearPage = (c: AppComponent) => {
    if (c.after === "keep") return;
    setResets((n) => n + 1); setTried(false);
    const comps = current?.components ?? [];
    const names = new Set(comps.filter((x) => x.kind === "input" && x.name).map((x) => x.name!));
    // back to how the page opened: the fields' defaults, or the values an embedding site passed in
    setFields((f) => ({ ...Object.fromEntries(Object.entries(f).filter(([k]) => !names.has(k))), ...startValues(comps, initial) }));
  };
  // A10: the button waiting for its question to be answered
  const [asking, setAsking] = useState<string | null>(null);
  const press = async (c: AppComponent, answered = false) => {
    if (c.confirm && !answered) { setAsking(c.id); return; }
    setAsking(null);
    // A9: the page's own checks first, so the person sees at once what to correct (the server checks again)
    if (c.action?.kind !== "go_page") {
      const used = usedBy(c);
      const wrong = (current?.components ?? []).filter((x) => problem(x, fields, used.has(x.name ?? "")));
      if (wrong.length) { setTried(true); setResult({ text: "Check " + wrong.map((x) => x.label || x.name).join(", ") + ".", error: true }); return; }
    }
    setBusy(true); setError(null);
    try {
      const r = await api.appAct(appId, c.id, fields, draft);
      if (r.page) { setPage(r.page); setResult(null); return; }
      if (r.link) {   // A10: opened in a new tab; the result keeps the link for when the browser blocks it
        window.open(r.link, "_blank", "noopener,noreferrer");
        setResult({ text: r.message ?? "Opened in a new tab.", link: r.link }); return;
      }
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
        {current.components.filter((c) => c.kind !== "input" || shown(c, fields)).map((c) => <AppPart key={c.kind === "input" ? c.id + ":" + resets : c.id} api={api} appId={appId} c={c}
          fields={fields} setFields={setFields} result={result} busy={busy} onPress={press} labels={labels}
          asking={asking === c.id} onCancel={() => setAsking(null)} stamp={stamps.all + (c.entity ? stamps.by[c.entity.toLowerCase()] ?? 0 : 0)} draft={draft}
          problem={c.kind === "input" ? problem(c, fields, tried) : null} />)}
      </div>}
    </section>
  );
}

function AppPart({ api, appId, c, fields, setFields, result, busy, onPress, labels, stamp, draft, preview, problem: wrong, asking, onCancel }: { api: AppApi; appId: string; c: AppComponent; fields: Fields;
  setFields: (f: Fields) => void; result: AppResult | null; busy: boolean; onPress: (c: AppComponent, answered?: boolean) => void;
  labels: Record<string, string>; stamp: number; draft?: boolean;
  /** In the builder: nothing is read from or sent to the server. */
  preview?: boolean;
  /** A9: what is wrong with the field's value, in words. */
  problem?: string | null;
  /** A10: the button's question is on screen. */
  asking?: boolean; onCancel?: () => void }) {
  switch (c.kind) {
    case "heading": return <h2 className="cc-log-title">{c.text}</h2>;
    case "text": return <p>{c.text}</p>;
    case "input": return <div className={wrong ? "cc-app-bad" : undefined}>
      <FieldInput api={api} appId={appId} c={c} fields={fields} setFields={setFields} draft={draft} preview={preview} />
      {wrong && <p className="cc-app-err" aria-live="polite">{(c.label || c.name) + " " + wrong + "."}</p>}</div>;
    case "button": {
      const missing = c.requires?.some((n) => fields[n] === undefined || fields[n] === "");
      if (asking) return <div className="cc-app-ask" role="alertdialog" aria-label={c.label || "Go"}>   {/* A10: asked in place, no pop-up */}
        <p>{c.confirm}</p>
        <span className="cc-inline"><Button kind="primary" disabled={busy} onClick={() => onPress(c, true)}>{"Yes, " + (c.label || "go").toLowerCase()}</Button>
          <Button kind="secondary" onClick={onCancel}>No</Button></span></div>;
      return <p><Button kind={c.style === "secondary" ? "secondary" : "primary"} disabled={busy || missing} onClick={() => onPress(c)}>{c.label || "Go"}</Button></p>;
    }
    case "result": return result ? <div className={result.error ? "st-alert" : "cc-list-bulk"} role="status"><span>{result.text}</span>
      {result.link && <a href={result.link} target="_blank" rel="noopener noreferrer">{result.link}</a>}
      {result.outputs && Object.keys(result.outputs).length > 0 && <dl className="cc-app-out">{Object.entries(result.outputs).map(([k, v]) =>
        <div key={k}><dt>{k}</dt><dd>{typeof v === "object" ? JSON.stringify(v) : String(v)}</dd></div>)}</dl>}</div> : null;
    case "records": return <AppRecords api={api} appId={appId} c={c} labels={labels} stamp={stamp} draft={draft} />;
    default: return null;
  }
}

/** A8: the field types the builder offers when the server's list cannot be read (the server checks every type at save). */
/** A10: the actions this module registers, for when the server's list cannot be read. */
const BUILT_IN_ACTIONS: AppRegistryEntry[] = [["run_agent", "Run an agent"], ["create_record", "Add a data store record"], ["update_record", "Change a data store record"],
  ["delete_record", "Delete a data store record"], ["add_queue_item", "Add a work item"], ["go_page", "Open a page"], ["open_link", "Open a link"]]
  .map(([key, label]) => ({ key, label, on: true }));

const BUILT_IN_TYPES: [string, string][] = [["text", "Text"], ["textarea", "Long text"], ["number", "Number"], ["date", "Date"], ["boolean", "Yes/no"], ["choice", "Choice"],
  ["multi_choice", "Several choices"], ["email", "E-mail address"], ["phone", "Phone number"], ["currency", "Amount of money"], ["entity_choice", "Choice from a data store entity"],
  ["user", "Person"], ["file", "File upload"], ["hidden", "Hidden value"], ["readonly", "Read-only value"], ["calculated", "Calculated"]];
const OTHER = "\u0000other";

/** One field of an app's page, by its type (A8). The server checks each value again when a button is pressed. */
function FieldInput({ api, appId, c, fields, setFields, draft, preview }: { api: AppApi; appId: string; c: AppComponent; fields: Fields; setFields: (f: Fields) => void;
  draft?: boolean; preview?: boolean }) {
  const name = c.name ?? "";
  const v = fields[name];
  const set = (x: string | boolean | string[]) => setFields({ ...fields, [name]: x });
  const label = (c.label || name) + (isRequired(c, fields) ? " (required)" : "");
  const choices = c.choices ?? [];
  const [other, setOther] = useState(false);
  const [options, setOptions] = useState<{ value: string; label: string }[] | null>(null);
  const [upload, setUpload] = useState<{ busy?: boolean; name?: string; error?: string }>({});
  const remote = c.type === "entity_choice" || c.type === "user";
  useEffect(() => { if (remote && !preview) api.appOptions(appId, c.id, draft).then(setOptions, (e) => setUpload({ error: message(e) })); }, [api, appId, c.id, draft, remote, preview]);
  switch (c.type) {
    case "hidden": return preview ? <p className="cc-appb-ghost">Hidden value{c.default ? " " + c.default : ""}: sent with the buttons, its users do not see it.</p> : null;
    case "readonly": return <Field label={c.label || name} hint={c.hint}>{(id) => <output id={id} className="cc-app-value">{c.default || "Not set"}</output>}</Field>;
    case "calculated": {
      const t = preview ? "= " + (c.formula || "no formula yet") : calcText(c.formula ?? "", fields, c.decimals);
      return <Field label={c.label || name} hint={c.hint}>{(id) => <output id={id} className="cc-app-value" aria-live="polite">{t || "Fills in as the fields are typed"}</output>}</Field>;
    }
    case "multi_choice": {
      const sel = Array.isArray(v) ? v : [];
      const others = sel.filter((x) => !choices.includes(x));
      return <fieldset className="cc-app-multi"><legend>{label}</legend>
        {choices.map((x) => <label key={x} className="st-check-line"><input type="checkbox" checked={sel.includes(x)}
          onChange={(e) => set(e.target.checked ? [...sel, x] : sel.filter((y) => y !== x))} /> {x}</label>)}
        {c.allow_other && <TextInput aria-label={(c.label || name) + ": other answers"} placeholder="Other (separate with commas)" value={others.join(", ")}
          onChange={(e) => set([...sel.filter((x) => choices.includes(x)), ...e.target.value.split(",").map((x) => x.trim()).filter(Boolean)])} />}
        {c.hint && <p className="cc-none">{c.hint}</p>}</fieldset>;
    }
    default: return <Field label={label} hint={upload.error ?? c.hint}>{(id) => {
      const text = typeof v === "string" ? v : "";
      switch (c.type) {
        case "boolean": return <input id={id} type="checkbox" checked={v === true} onChange={(e) => set(e.target.checked)} />;
        case "textarea": return <TextArea id={id} rows={4} value={text} onChange={(e) => set(e.target.value)} />;
        case "choice": {
          const isOther = other || (!!text && !choices.includes(text));
          return <span className="cc-inline">
            <Select id={id} value={isOther ? OTHER : text} onChange={(e) => { const x = e.target.value; setOther(x === OTHER); set(x === OTHER ? "" : x); }}
              options={[{ value: "", label: "" }, ...choices.map((x) => ({ value: x, label: x })), ...(c.allow_other ? [{ value: OTHER, label: "Other…" }] : [])]} />
            {isOther && <TextInput aria-label={(c.label || name) + ": other"} placeholder="Type the answer" value={text} onChange={(e) => set(e.target.value)} />}</span>;
        }
        case "entity_choice": case "user":
          return <Select id={id} value={text} onChange={(e) => set(e.target.value)} disabled={preview}
            options={preview ? [{ value: "", label: c.type === "user" ? "People of this One CommandCenter" : "Values of " + (c.entity || "the entity") + (c.field ? " > " + c.field : "") }]
              : [{ value: "", label: options ? "" : "Loading…" }, ...(options ?? []).map((o) => ({ value: o.value, label: o.label }))]} />;
        case "file": return <span className="cc-inline">
          <input id={id} type="file" disabled={preview || upload.busy} onChange={(e) => { const f = e.target.files?.[0]; if (!f) return;
            setUpload({ busy: true }); api.appUpload(appId, c.id, f, draft).then((r) => { setUpload({ name: r.name }); set(r.path); }, (err) => { setUpload({ error: message(err) }); set(""); }); }} />
          {upload.busy && <span role="status">Uploading…</span>}{upload.name && text && <span role="status">Uploaded {upload.name}</span>}</span>;
        case "currency": return <span className="cc-inline"><TextInput id={id} type="number" step="any" inputMode="decimal" value={text} onChange={(e) => set(e.target.value)} />
          {c.currency && <span aria-label={"in " + c.currency}>{c.currency}</span>}</span>;
        default: return <TextInput id={id} type={c.type === "number" ? "number" : c.type === "date" ? "date" : c.type === "email" ? "email" : c.type === "phone" ? "tel" : "text"}
          autoComplete={c.type === "email" ? "email" : c.type === "phone" ? "tel" : undefined} value={text} onChange={(e) => set(e.target.value)} />;
      }
    }}</Field>;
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
/** A part in words for the builder's lists: "Field Amount", "Button Ask for the check". */
const partLabel = (c: AppComponent) => c.kind === "result" ? "Result" : (KIND_LABEL[c.kind] ?? c.kind) + " " + (c.label || c.title || c.text?.slice(0, 40) || c.name || c.entity || c.id);
const DRAG_NEW = "application/x-ooa-app-part";
const DRAG_MOVE = "application/x-ooa-app-move";

/**
 * A7: the app builder in three panes. Left: pages, the parts to add (drag onto the page, or click to add after the
 * chosen part) and the parts on this page. Middle: the page as its users will see it; click a part to choose it, drag
 * it to move it. Right: the settings of the chosen part, the page and the app.
 */
function AppDesigner({ api, app, onClose, onSaved, onNotice, onPreview }: { api: CrApi; app: AppInfo | null; onClose: () => void; onSaved: (t: string) => void;
  onNotice: (t: string) => void; onPreview: (id: string) => void }) {
  // A6: the app's id once its first draft is saved
  const [savedId, setSavedId] = useState<string | null>(app?.id ?? null);
  const [hasDraft, setHasDraft] = useState(!!app?.draft_shown);
  const [publishing, setPublishing] = useState<string | null>(null);   // the note while the Publish box is open
  const [discarding, setDiscarding] = useState(false);
  const [busy, setBusy] = useState(false);
  const [v, setV] = useState({ name: app?.name ?? "", description: app?.description ?? "", audience: app?.audience ?? [], folder: app?.folder ?? "" });
  const [def, setDefNow] = useState<AppDefinition>(app?.definition ?? { pages: [{ id: "main", title: "Main", components: [
    { id: "heading1", kind: "heading", text: "Request" }, { id: "input1", kind: "input", name: "customer", label: "Customer", type: "text", required: true },
    { id: "button1", kind: "button", label: "Submit", action: { kind: "create_record", entity: "", values: { customer: "{customer}" } } }, { id: "result1", kind: "result" }] }] });
  // Undo and Redo: the pages as they were; typing in the settings within a second of the last key is one step
  const [hist, setHist] = useState<{ past: AppDefinition[]; future: AppDefinition[]; at: number }>({ past: [], future: [], at: 0 });
  const setDef = (d: AppDefinition, typing = false) => {
    const now = Date.now();
    setHist((h) => ({ past: typing && now - h.at < 1000 && h.past.length ? h.past : [...h.past.slice(-49), def], future: [], at: typing ? now : 0 }));
    setDefNow(d);
  };
  const undo = () => { const p = hist.past[hist.past.length - 1]; if (!p) return; setHist({ past: hist.past.slice(0, -1), future: [def, ...hist.future], at: 0 }); setDefNow(p); };
  const redo = () => { const f = hist.future[0]; if (!f) return; setHist({ past: [...hist.past, def], future: hist.future.slice(1), at: 0 }); setDefNow(f); };
  const [pageIdx, setPageIdx] = useState(0);
  const [chosen, setChosen] = useState<string | null>(null);
  const [tab, setTab] = useState<"part" | "page" | "app">(app ? "part" : "app");
  const [width, setWidth] = useState<"desktop" | "phone">("desktop");
  const [find, setFind] = useState("");
  const [drop, setDrop] = useState<number | null>(null);   // where a dragged part would land
  const [error, setError] = useState<string | null>(null);
  // A8/A24: what the server offers (switched-off parts and field types are not offered); null: the built-in lists
  const [registry, setRegistry] = useState<{ components: AppRegistryEntry[]; field_types: AppRegistryEntry[]; actions?: AppRegistryEntry[] } | null>(null);
  useEffect(() => { api.appRegistry().then(setRegistry, () => setRegistry(null)); }, [api]);
  const page = def.pages[Math.min(pageIdx, def.pages.length - 1)];
  const ids = useMemo(() => new Set(def.pages.flatMap((p) => p.components.map((c) => c.id))), [def]);
  const chosenIdx = page.components.findIndex((c) => c.id === chosen);
  const setPageComps = (comps: AppComponent[], typing = false) => setDef({ pages: def.pages.map((p) => p === page ? { ...p, components: comps } : p) }, typing);
  const setComp = (i: number, c: AppComponent) => setPageComps(page.components.map((x, j) => j === i ? c : x), true);
  const choose = (id: string | null) => { setChosen(id); if (id) setTab("part"); };
  const moveTo = (from: number, to: number) => {
    const l = [...page.components]; const [x] = l.splice(from, 1); l.splice(to > from ? to - 1 : to, 0, x); setPageComps(l);
  };
  const made = (kind: string): AppComponent => ({ id: newId(kind, ids), kind, ...(kind === "input" ? { name: newId("field", new Set(page.components.map((c) => c.name ?? ""))), label: "New field", type: "text" } : {}),
    ...(kind === "heading" ? { text: "New heading" } : {}), ...(kind === "text" ? { text: "New text" } : {}),
    ...(kind === "button" ? { label: "Go", action: { kind: "run_agent", agent: "", inputs: {} } } : {}) } as AppComponent);
  /** RU-075: a new part goes where it is dropped, else after the chosen part, else at the end; it becomes the chosen part. */
  const add = (kind: string, at?: number) => {
    const c = made(kind); const l = [...page.components];
    l.splice(at ?? (chosenIdx >= 0 ? chosenIdx + 1 : l.length), 0, c);
    setPageComps(l); choose(c.id);
  };
  const copy = (i: number) => { const c = { ...structuredClone(page.components[i]), id: newId(page.components[i].kind, ids) }; const l = [...page.components]; l.splice(i + 1, 0, c); setPageComps(l); choose(c.id); };
  const remove = (i: number) => { setPageComps(page.components.filter((_, j) => j !== i)); setChosen(null); };
  const onDropAt = (e: React.DragEvent, at: number) => {
    e.preventDefault(); setDrop(null);
    const kind = e.dataTransfer.getData(DRAG_NEW); const from = e.dataTransfer.getData(DRAG_MOVE);
    if (kind) add(kind, at);
    else if (from) { const i = page.components.findIndex((c) => c.id === from); if (i >= 0 && i !== at && i + 1 !== at) moveTo(i, at); }
  };
  const overPart = (e: React.DragEvent, i: number) => {
    if (![DRAG_NEW, DRAG_MOVE].some((t) => e.dataTransfer.types.includes(t))) return;
    e.preventDefault(); const r = e.currentTarget.getBoundingClientRect(); setDrop(e.clientY < r.top + r.height / 2 ? i : i + 1);
  };
  const addPage = () => { const pid = newId("page", new Set(def.pages.map((p) => p.id))); setDef({ pages: [...def.pages, { id: pid, title: "Page " + (def.pages.length + 1), components: [] }] }); setPageIdx(def.pages.length); setChosen(null); };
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
    setDefNow(a.definition ?? def); setHist({ past: [], future: [], at: 0 }); setV({ name: a.name, description: a.description ?? "", audience: a.audience ?? [], folder: a.folder ?? "" });
    setHasDraft(false); setDiscarding(false); setPageIdx(0); setChosen(null); onNotice("Discarded the draft of " + a.name + "; the builder shows version " + (a.version ?? 1) + " again.");
  }, (e) => { setDiscarding(false); setError(message(e)); });
  const live = app?.status === "live" ? app.version ?? 1 : 0;
  const noName = !v.name.trim();
  const palette = Object.entries(KIND_LABEL).filter(([k, l]) => l.toLowerCase().includes(find.trim().toLowerCase())
    && (!registry?.components?.length || registry.components.some((x) => x.key === k && x.on)));
  const title = app ? "App " + app.name : "New app";
  const chosenPart = chosenIdx >= 0 ? page.components[chosenIdx] : null;
  return (
    <section className="st-page cc-appb" aria-label={title}>
      <header className="cc-appb-head">
        <Button kind="plain" onClick={onClose}>← Apps</Button>
        <h1>{v.name.trim() || "New app"}</h1>
        {(hasDraft || app?.status === "draft" || !app) && <span className="cc-appb-tag">{live ? "Draft · users still see version " + live : "Not published yet"}</span>}
        <span className="ov-fill" />
        {publishing !== null ? <>
          <span className="cc-app-pubnote"><TextInput aria-label="What changed" placeholder="What changed (optional), such as: added the Amount field" maxLength={1000} value={publishing}
            autoFocus onChange={(e) => setPublishing(e.target.value)} onKeyDown={(e) => { if (e.key === "Enter" && !busy) publish(publishing); if (e.key === "Escape") setPublishing(null); }} /></span>
          <Button kind="plain" onClick={() => setPublishing(null)}>Back</Button>
          <Button kind="primary" disabled={busy || noName} onClick={() => publish(publishing)}>{live ? "Publish as version " + (live + 1) : "Publish"}</Button></>
        : <>
          <Button kind="plain" disabled={!hist.past.length} onClick={undo}>Undo</Button>
          <Button kind="plain" disabled={!hist.future.length} onClick={redo}>Redo</Button>
          <Select aria-label="Show the page as on" value={width} onChange={(e) => setWidth(e.target.value === "phone" ? "phone" : "desktop")}
            options={[{ value: "desktop", label: "A computer" }, { value: "phone", label: "A phone" }]} />
          <Button kind="secondary" onClick={onClose}>Cancel</Button>
          <Button kind="secondary" disabled={busy || noName} title={noName ? "Give the app a name first (App tab)" : "Save the draft and open it as its users will see it"}
            onClick={async () => { const id = await saveDraft(); if (id) onPreview(id); }}>Preview</Button>
          <Button kind="secondary" disabled={busy || noName} title={noName ? "Give the app a name first (App tab)" : undefined}
            onClick={async () => { if (await saveDraft()) onNotice("Saved the draft of " + v.name.trim() + "."); }}>Save draft</Button>
          <Button kind="primary" disabled={busy || noName} title={noName ? "Give the app a name first (App tab)" : undefined} onClick={() => setPublishing("")}>Publish…</Button></>}
      </header>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {(hasDraft && live > 0 || discarding) && <div className="cc-list-bulk" role="status">
        <span>You are changing a draft. People using the app still see version {live} until you publish.</span>
        {!discarding && <Button kind="plain" onClick={() => setDiscarding(true)}>Discard draft…</Button>}
        {discarding && <><span>Throw away the draft and go back to version {live}?</span><Button kind="danger" onClick={discard}>Discard</Button>
          <Button kind="plain" onClick={() => setDiscarding(false)}>Keep it</Button></>}
      </div>}
      <div className="cc-appb-body">
        <aside className="cc-appb-left" aria-label="Pages and parts">
          <h2 className="cc-appb-h">Pages</h2>
          <ul className="cc-appb-list" aria-label="Pages">
            {def.pages.map((p, i) => <li key={p.id}><button type="button" className="cc-appb-item" aria-current={p === page ? "page" : undefined}
              onClick={() => { setPageIdx(i); setChosen(null); }}>{p.title || p.id}</button></li>)}
          </ul>
          <Button kind="plain" onClick={addPage}>+ Add a page</Button>
          <h2 className="cc-appb-h">Add a part</h2>
          <p className="cc-appb-note">Drag onto the page, or click to add after the chosen part.</p>
          <TextInput type="search" aria-label="Find a part" placeholder="Find a part" value={find} onChange={(e) => setFind(e.target.value)} />
          <div className="cc-appb-list" role="group" aria-label="Add a part">
            {palette.map(([k, l]) => <button key={k} type="button" className="cc-appb-item" draggable onClick={() => add(k)}
              onDragStart={(e) => { e.dataTransfer.setData(DRAG_NEW, k); e.dataTransfer.effectAllowed = "copy"; }} onDragEnd={() => setDrop(null)}>
              <span aria-hidden="true" className="cc-appb-grip">⋮⋮</span>{l}</button>)}
            {!palette.length && <p className="cc-none">No part is called that.</p>}
          </div>
          <h2 className="cc-appb-h">On this page</h2>
          <ol className="cc-appb-list" aria-label="Parts on this page">
            {page.components.map((c) => <li key={c.id}><button type="button" className="cc-appb-item" aria-current={c.id === chosen ? "true" : undefined}
              onClick={() => choose(c.id)}>{partLabel(c)}</button></li>)}
            {!page.components.length && <li className="cc-none">No parts yet.</li>}
          </ol>
        </aside>
        <div className="cc-appb-mid" onClick={(e) => { if (e.target === e.currentTarget) setChosen(null); }}>
          <div className={"cc-appb-canvas" + (width === "phone" ? " is-phone" : "")} role="region" aria-label="The page as its users see it"
            onDragOver={(e) => { if (!page.components.length && [DRAG_NEW, DRAG_MOVE].some((t) => e.dataTransfer.types.includes(t))) { e.preventDefault(); setDrop(0); } }}
            onDrop={(e) => onDropAt(e, drop ?? page.components.length)} onDragLeave={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node)) setDrop(null); }}>
            {page.components.map((c, i) => <div key={c.id}>
              {drop === i && <div className="cc-appb-drop" aria-hidden="true"><span>Drop here</span></div>}
              <div className={"cc-appb-part" + (c.id === chosen ? " is-chosen" : "")} role="group" aria-label={partLabel(c)}
                onMouseDownCapture={() => { if (c.id !== chosen) choose(c.id); }} onFocusCapture={() => { if (c.id !== chosen) choose(c.id); }}
                onDragOver={(e) => overPart(e, i)}>
                {c.id === chosen && <div className="cc-appb-tools" role="toolbar" aria-label={"Change " + partLabel(c)}>
                  <span className="cc-appb-grip" draggable title="Drag to move" aria-hidden="true"
                    onDragStart={(e) => { e.dataTransfer.setData(DRAG_MOVE, c.id); e.dataTransfer.effectAllowed = "move";
                      const box = e.currentTarget.closest(".cc-appb-part"); if (box) e.dataTransfer.setDragImage(box, 16, 16); }} onDragEnd={() => setDrop(null)}>⋮⋮</span>
                  <button type="button" aria-label={"Move " + c.id + " up"} disabled={i === 0} onClick={() => { moveTo(i, i - 1); }}>↑</button>
                  <button type="button" aria-label={"Move " + c.id + " down"} disabled={i === page.components.length - 1} onClick={() => moveTo(i, i + 2)}>↓</button>
                  <button type="button" onClick={() => copy(i)}>Copy</button>
                  <button type="button" aria-label={"Remove " + c.id} onClick={() => remove(i)}>Delete</button>
                </div>}
                <PartPreview c={c} labels={{}} />
                {c.kind === "input" && (c.show_when?.field || c.required_when?.field) && <p className="cc-appb-cond">
                  {[c.show_when?.field ? "Shown only when " + condText(c.show_when, page.components) : "", c.required_when?.field ? "Required when " + condText(c.required_when, page.components) : ""]
                    .filter(Boolean).join("; ")}</p>}
              </div>
            </div>)}
            {drop === page.components.length && <div className="cc-appb-drop" aria-hidden="true"><span>Drop here</span></div>}
            {!page.components.length && <p className="cc-none">This page is empty: drag a part here from the left.</p>}
          </div>
        </div>
        <aside className="cc-appb-right" aria-label="Settings">
          <div role="tablist" aria-label="Settings of" className="cc-appb-tabs">
            {([["part", "Part"], ["page", "Page"], ["app", "App"]] as const).map(([k, l]) => <button key={k} type="button" role="tab" aria-selected={tab === k}
              onClick={() => setTab(k)}>{l}</button>)}
          </div>
          <div role="tabpanel" aria-label={tab === "part" ? "Part" : tab === "page" ? "Page" : "App"} className="cc-appb-panel">
            {tab === "part" && (chosenPart ? <>
              <h2 className="cc-appb-h2">{partLabel(chosenPart)}</h2>
              <p className="cc-appb-note">Part id <code>{chosenPart.id}</code></p>
              <ComponentEditor key={chosenPart.id} api={api} c={chosenPart} pages={def.pages.map((p) => p.id)} types={registry?.field_types} actions={registry?.actions}
                others={page.components.filter((x) => x.kind === "input" && x.name && x.id !== chosenPart.id)} onChange={(x) => setComp(chosenIdx, x)} />
            </> : <p className="cc-none">Click a part on the page to change it.</p>)}
            {tab === "page" && <>
              <Field label="Page title">{(id) => <TextInput id={id} value={page.title} onChange={(e) => setDef({ pages: def.pages.map((p) => p === page ? { ...p, title: e.target.value } : p) }, true)} />}</Field>
              <p className="cc-none">Page id <code>{page.id}</code>: buttons that open this page use it.</p>
              {def.pages.length > 1 && <Button kind="secondary" onClick={() => { setDef({ pages: def.pages.filter((p) => p !== page) }); setPageIdx(0); setChosen(null); }}>Remove this page</Button>}
            </>}
            {tab === "app" && <>
              <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={120} onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
              <Field label="Description">{(id) => <TextInput id={id} value={v.description} maxLength={500} onChange={(e) => setV({ ...v, description: e.target.value })} />}</Field>
              <Field label="Folder" hint="Groups apps in the list, such as /Finance; empty for the top level">{(id) => <TextInput id={id} value={v.folder} maxLength={400} placeholder="/Finance"
                onChange={(e) => setV({ ...v, folder: e.target.value })} />}</Field>
              <div role="group" aria-label="Who may use it">
                <strong>For</strong>
                {ROLES.map(([k, l]) => <label key={k} className="st-check-line"><input type="checkbox" checked={v.audience.includes(k)}
                  onChange={(e) => setV({ ...v, audience: e.target.checked ? [...v.audience, k] : v.audience.filter((x) => x !== k) })} /> {l}</label>)}
                <p className="cc-none">{v.audience.length ? "" : "None ticked: everyone signed in."}</p>
              </div>
            </>}
          </div>
        </aside>
      </div>
    </section>
  );
}

/** A part drawn in the builder as its users will see it; nothing runs and no records are read. */
function PartPreview({ c, labels }: { c: AppComponent; labels: Record<string, string> }) {
  const [fields, setFields] = useState<Fields>({});
  switch (c.kind) {
    case "button": return <p><Button kind={c.style === "secondary" ? "secondary" : "primary"} tabIndex={-1}>{c.label || "Go"}</Button></p>;
    case "result": return <p className="cc-appb-ghost">The message of the last button pressed shows here.</p>;
    case "records": {
      const cols = c.columns?.length ? c.columns : [];
      return <div>
        {c.title && <h3 className="cc-log-title">{c.title}</h3>}
        <table className="cc-list-table" aria-label={c.title || c.entity || "Records"}>
          {cols.length > 0 && <thead><tr>{cols.map((k) => <th key={k} scope="col">{columnTitle(k, labels)}</th>)}</tr></thead>}
          <tbody><tr className="is-static"><td colSpan={Math.max(1, cols.length)} className="cc-none">
            {c.entity ? "Records of " + c.entity + " show here." : "Choose the entity in the part's settings."}</td></tr></tbody>
        </table>
      </div>;
    }
    default: return <AppPart api={null as never} appId="" c={c} fields={fields} setFields={setFields} result={null} busy={false} onPress={() => undefined} labels={labels} stamp={0} preview />;
  }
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

const OPS: [NonNullable<AppCondition["op"]>, string][] = [["=", "is"], ["!=", "is not"], ["empty", "is empty"], ["not_empty", "is filled in"]];
/** A condition in words: "Region is East". */
const condText = (c: AppCondition | undefined, comps: AppComponent[]) => {
  if (!c?.field) return "";
  const f = comps.find((x) => x.kind === "input" && x.name === c.field);
  const op = OPS.find(([k]) => k === (c.op ?? "="))?.[1] ?? "is";
  return (f?.label || c.field) + " " + op + (c.op === "empty" || c.op === "not_empty" ? "" : " " + (c.value || "(empty)"));
};

/** A9: a field's own checks, by its type: default value, lowest and highest, length, a pattern with its message. */
function FieldChecks({ c, onChange }: { c: AppComponent; onChange: (c: AppComponent) => void }) {
  const ty = c.type ?? "text";
  const set = (k: keyof AppComponent, v: string) => onChange({ ...c, [k]: v.trim() === "" ? undefined : v });
  const len = (k: "min_length" | "max_length", v: string) => onChange({ ...c, [k]: v === "" ? undefined : Math.max(0, Math.min(10000, Math.round(Number(v)))) });
  const box = (k: keyof AppComponent, label: string, type = "text", hint?: string) => <Field label={label} hint={hint}>{(id) =>
    <TextInput id={id} type={type} value={String(c[k] ?? "")} onChange={(e) => set(k, e.target.value)} />}</Field>;
  const numeric = ty === "number" || ty === "currency";
  const texty = ["text", "textarea", "email", "phone"].includes(ty);
  return <>
    <h3 className="cc-appb-sub">Checks</h3>
    {ty === "boolean"
      ? <Field label="Starts">{(id) => <Select id={id} value={String(c.default ?? "") === "true" ? "true" : ""} onChange={(e) => set("default", e.target.value)}
          options={[{ value: "", label: "Not ticked" }, { value: "true", label: "Ticked" }]} />}</Field>
      : ty !== "file" && box("default", "Default value", ty === "date" ? "date" : numeric ? "number" : "text", ty === "multi_choice" ? "Choices separated by commas" : "What the field holds when the page opens")}
    {numeric && <div className="cc-appb-pair">{box("min", "Lowest", "number")}{box("max", "Highest", "number")}</div>}
    {ty === "date" && <div className="cc-appb-pair">{box("min", "Earliest", "date")}{box("max", "Latest", "date")}</div>}
    {texty && <>
      <div className="cc-appb-pair">
        <Field label="Fewest characters">{(id) => <TextInput id={id} type="number" min={0} value={c.min_length ?? ""} onChange={(e) => len("min_length", e.target.value)} />}</Field>
        <Field label="Most characters">{(id) => <TextInput id={id} type="number" min={0} value={c.max_length ?? ""} onChange={(e) => len("max_length", e.target.value)} />}</Field></div>
      {box("pattern", "Pattern", "text", "A regular expression the whole value must match, such as [A-Z]{2}[0-9]{6}")}
      {c.pattern && box("pattern_message", "Message when it does not match", "text", "Finishes the sentence: <label> ...; such as: is two letters and six digits")}</>}
  </>;
}

/** A9: a condition on another field of the page; "Always" removes it. */
function ConditionEditor({ label, value, others, onChange }: { label: string; value?: AppCondition; others: AppComponent[]; onChange: (v: AppCondition | undefined) => void }) {
  const op = value?.op ?? "=";
  const on = others.find((x) => x.name === value?.field);
  const listId = useId();
  return <div role="group" aria-label={label + ": condition"} className="cc-appb-cond-edit">
    <Field label={label}>{(id) => <Select id={id} value={value?.field ?? ""} onChange={(e) => onChange(e.target.value ? { field: e.target.value, op, value: value?.value ?? "" } : undefined)}
      options={[{ value: "", label: "Always" }, ...others.map((x) => ({ value: x.name!, label: (x.label || x.name!) + " (" + x.name + ")" })),
        ...(value?.field && !on ? [{ value: value.field, label: value.field + " (not on this page)" }] : [])]} />}</Field>
    {value?.field && <div className="cc-appb-pair">
      <Select aria-label={label + ": test"} value={op} onChange={(e) => onChange({ ...value, op: e.target.value as AppCondition["op"] })} options={OPS.map(([k, l]) => ({ value: k, label: l }))} />
      {(op === "=" || op === "!=") && <><TextInput aria-label={label + ": value"} list={listId} value={value.value ?? ""} onChange={(e) => onChange({ ...value, value: e.target.value })} />
        <datalist id={listId}>{(on?.choices ?? []).map((x) => <option key={x} value={x} />)}{on?.type === "boolean" && <><option value="true" /><option value="false" /></>}</datalist></>}
    </div>}
  </div>;
}

/** A8: the data store entity and its field a "choice from an entity" offers; typed names when the store cannot be read. */
function EntityFieldChoice({ api, entity, field, onChange }: { api: CrApi; entity: string; field: string; onChange: (v: { entity: string; field: string }) => void }) {
  // undefined while loading; null when the store cannot be read (then the names are typed)
  const [list, setList] = useState<{ name: string; fields: string[] }[] | null | undefined>(undefined);
  useEffect(() => { api.dataEntities().then((l) => setList(l.map((e) => ({ name: e.name, fields: e.fields.map((f) => f.name) }))), () => setList(null)); }, [api]);
  const chosen = list?.find((e) => e.name.toLowerCase() === entity.toLowerCase());
  if (list === null) return <>
    <Field label="Entity">{(id) => <TextInput id={id} value={entity} onChange={(e) => onChange({ entity: e.target.value, field })} />}</Field>
    <Field label="Its field" hint="The values offered">{(id) => <TextInput id={id} value={field} onChange={(e) => onChange({ entity, field: e.target.value })} />}</Field></>;
  return <>
    <Field label="Entity">{(id) => <Select id={id} value={chosen?.name ?? entity} onChange={(e) => onChange({ entity: e.target.value, field: "" })}
      options={[{ value: "", label: list ? "Choose an entity" : "Loading…" }, ...(list ?? []).map((e) => ({ value: e.name, label: e.name })), ...(entity && !chosen ? [{ value: entity, label: entity + " (not found)" }] : [])]} />}</Field>
    <Field label="Its field" hint="The values offered">{(id) => <Select id={id} value={field} disabled={!chosen} onChange={(e) => onChange({ entity, field: e.target.value })}
      options={[{ value: "", label: chosen ? "Choose a field" : "Choose the entity first" }, ...(chosen?.fields ?? []).map((f) => ({ value: f, label: columnTitle(f) + " (" + f + ")" }))]} />}</Field></>;
}

/** A8: the storage bucket a file field keeps its files in. */
function BucketChoice({ api, value, onChange }: { api: CrApi; value: string; onChange: (v: string) => void }) {
  const [list, setList] = useState<string[] | null | undefined>(undefined);
  useEffect(() => { api.dataBuckets().then((l) => setList(l.map((b) => b.name)), () => setList(null)); }, [api]);
  return <Field label="Storage bucket" hint="Where the files are kept (Manage > Data store)">{(id) => list !== null
    ? <Select id={id} value={value} onChange={(e) => onChange(e.target.value)} options={[{ value: "", label: !list ? "Loading…" : list.length ? "Choose a bucket" : "No buckets yet" },
        ...(list ?? []).map((b) => ({ value: b, label: b })), ...(list && value && !list.some((b) => b.toLowerCase() === value.toLowerCase()) ? [{ value, label: value + " (not found)" }] : [])]} />
    : <TextInput id={id} value={value} onChange={(e) => onChange(e.target.value)} />}</Field>;
}

function ComponentEditor({ api, c, pages, types, actions, others = [], onChange }: { api: CrApi; c: AppComponent; pages: string[]; types?: AppRegistryEntry[];
  /** A10: the server's actions; the built-in ones when it cannot be read. */
  actions?: AppRegistryEntry[];
  /** A9: the page's other fields, for conditions. */
  others?: AppComponent[]; onChange: (c: AppComponent) => void }) {
  const t = (k: keyof AppComponent, label: string, hint?: string) => <Field label={label} hint={hint}>{(id) =>
    <TextInput id={id} value={String(c[k] ?? "")} onChange={(e) => onChange({ ...c, [k]: e.target.value })} />}</Field>;
  switch (c.kind) {
    case "heading": case "text": return t("text", "Text");
    case "input": {
      const ty = c.type ?? "text";
      const offered: [string, string][] = types?.length ? types.filter((x) => x.on || x.key === ty).map((x) => [x.key, x.label]) : BUILT_IN_TYPES;
      return <div className="cc-grid2">
        {t("name", "Field name", "Used as {name} in buttons")}{t("label", "Label")}
        <Field label="Type">{(id) => <Select id={id} value={ty} onChange={(e) => onChange({ ...c, type: e.target.value })}
          options={offered.map(([value, label]) => ({ value, label }))} />}</Field>
        {(ty === "choice" || ty === "multi_choice") && <>
          <Field label="Choices" hint="Separated by commas">{(id) => <TextInput id={id} value={(c.choices ?? []).join(", ")}
            onChange={(e) => onChange({ ...c, choices: e.target.value.split(",").map((x) => x.trim()).filter(Boolean) })} />}</Field>
          <label className="st-check-line"><input type="checkbox" checked={!!c.allow_other} onChange={(e) => onChange({ ...c, allow_other: e.target.checked || undefined })} /> Allow other answers</label></>}
        {ty === "currency" && <Field label="Currency" hint="Three-letter code, such as EUR, INR or USD; empty for none">{(id) => <TextInput id={id} maxLength={3} placeholder="EUR"
          value={c.currency ?? ""} onChange={(e) => onChange({ ...c, currency: e.target.value.toUpperCase().replace(/[^A-Z]/g, "") || undefined })} />}</Field>}
        {ty === "entity_choice" && <EntityFieldChoice api={api} entity={c.entity ?? ""} field={c.field ?? ""} onChange={(x) => onChange({ ...c, ...x })} />}
        {ty === "file" && <BucketChoice api={api} value={c.bucket ?? ""} onChange={(x) => onChange({ ...c, bucket: x })} />}
        {(ty === "hidden" || ty === "readonly") && t("default", "Value", ty === "hidden" ? "Sent with the buttons; a value the link passes in takes its place" : "Shown to its users, who cannot change it")}
        {ty === "calculated" && <>
          {t("formula", "Formula", "Fields of this page, numbers and + - * / ( ), such as {quantity} * {price}")}
          <Field label="Decimals" hint="Empty: as many as needed">{(id) => <TextInput id={id} type="number" min={0} max={6} value={c.decimals ?? ""}
            onChange={(e) => onChange({ ...c, decimals: e.target.value === "" ? undefined : Math.max(0, Math.min(6, Math.round(Number(e.target.value)))) })} />}</Field></>}
        {ty !== "hidden" && t("hint", "Hint")}
        {!["hidden", "readonly", "calculated"].includes(ty) && <label className="st-check-line"><input type="checkbox" checked={!!c.required} onChange={(e) => onChange({ ...c, required: e.target.checked })} /> Required</label>}
        {!["hidden", "readonly", "calculated"].includes(ty) && <FieldChecks c={c} onChange={onChange} />}
        {others.length > 0 && ty !== "hidden" && <>
          <h3 className="cc-appb-sub">Conditions</h3>
          <ConditionEditor label="Show only when" value={c.show_when} others={others} onChange={(x) => onChange({ ...c, show_when: x })} />
          {!["readonly", "calculated"].includes(ty) && <ConditionEditor label="Required when" value={c.required_when} others={others} onChange={(x) => onChange({ ...c, required_when: x })} />}</>}
      </div>;
    }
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
            options={(actions ?? BUILT_IN_ACTIONS).filter((x) => (x.on && !x.unavailable) || x.key === a.kind).map((x) => ({ value: x.key, label: x.label }))} />}</Field>
          <Field label="Needs fields" hint="Names, separated by commas; the button waits for them">{(id) => <TextInput id={id} value={(c.requires ?? []).join(", ")}
            onChange={(e) => onChange({ ...c, requires: e.target.value.split(",").map((x) => x.trim()).filter(Boolean) })} />}</Field>
          {a.kind !== "go_page" && <Field label="Message when done" hint="May use {field}">{(id) => <TextInput id={id} value={a.success ?? ""} onChange={(e) => setA({ success: e.target.value })} />}</Field>}
          {a.kind !== "go_page" && <Field label="Ask first" hint={a.kind === "delete_record" ? "Such as: Delete this order? It cannot be undone." : "A question asked before it runs; empty: none"}>{(id) =>
            <TextInput id={id} maxLength={300} value={c.confirm ?? ""} onChange={(e) => onChange({ ...c, confirm: e.target.value || undefined })} />}</Field>}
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
        {(a.kind === "update_record" || a.kind === "delete_record") && <div className="cc-grid2">
          <Field label="Entity">{(id) => <TextInput id={id} value={a.entity ?? ""} onChange={(e) => setA({ entity: e.target.value })} />}</Field>
          <Field label="Record" hint="Its id, from a field: such as {order_id}">{(id) => <TextInput id={id} value={a.record ?? ""} onChange={(e) => setA({ record: e.target.value })} />}</Field>
          {a.kind === "update_record" && <JsonField label="New values" hint='Only the fields to change, such as {"status": "{status}"}' value={a.values} onChange={(x) => setA({ values: x })} />}</div>}
        {a.kind === "open_link" && <Field label="Address" hint="https://..., may use {field}; opens in a new tab">{(id) =>
          <TextInput id={id} value={a.url ?? ""} onChange={(e) => setA({ url: e.target.value })} />}</Field>}
        {(actions ?? []).some((x) => x.unavailable) && <p className="cc-appb-note">Not available here yet: {(actions ?? []).filter((x) => x.unavailable)
          .map((x) => x.label + " (" + x.unavailable + ")").join("; ")}.</p>}
        {a.kind === "go_page" && <Field label="Page">{(id) => <Select id={id} value={a.page ?? ""} onChange={(e) => setA({ page: e.target.value })}
          options={[{ value: "", label: "" }, ...pages.map((p) => ({ value: p, label: p }))]} />}</Field>}
      </div>;
    }
    default: return null;
  }
}

/** What the Result part shows: the last button's message, its outputs, and (A10) the link it opened. */
type AppResult = { text: string; outputs?: Record<string, unknown>; error?: boolean; link?: string };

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
