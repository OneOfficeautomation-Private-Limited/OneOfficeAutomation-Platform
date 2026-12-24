import "./consoleApi";
import { useCallback, useEffect, useId, useMemo, useRef, useState } from "react";
import { CrFailure, type CrApi, type CrUser, type FlowVariable } from "../../api/cr";
import type { AppComponent, AppCondition, AppDefinition, AppInfo, AppPage, AppRegistryEntry, AppSettings, AppVersion, DataEntity } from "./consoleApi";
import { StartChoice, type AppStart } from "./AppStart";
import { AgentChoice, BucketChoice, ProcessChoice } from "./pickers";
import { calcText } from "./appCalc";
import { problem, required as isRequired, shown, startValues, usedBy } from "./appRules";
import { AccessFields, AppFolders, AppUsage, EmbedLinks, ImportApp, exportApp, inFolder } from "./AppAdmin";
import { AppRecords, EntityPicker, RecordsEditor, columnTitle, entityFields, shownValue, useEntities, type RowPress } from "./AppRecords";
export { columnTitle } from "./AppRecords";
import { AgentInputs, Button, Dialog, Field, HelpButton, PrincipalPicker, principalDirectory, Select, TextArea, TextInput, type HelpTopic, PageError, vaultRefsFrom,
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
export type AppApi = Pick<CrApi, "app" | "appAct" | "appRun" | "appRecords" | "appOptions" | "appUpload" | "appActRow" | "appRecordsCsv">;

const HELP: HelpTopic = { title: "Apps", about: "Simple apps made of pages, fields and buttons, used here in the console by people who never open Studio.",
  items: [
    { name: "Components", text: "Heading, Text, Field, Button, Records (a table of a data store entity) and Result (what the last button gave back)." },
    { name: "Field types", text: "Text, long text, number, date, yes/no, choice and several choices (each may allow other answers), e-mail address, phone number, amount of money (with its currency), "
      + "a choice from a data store entity, a person, a file upload, a hidden value, a read-only value and a calculated value (a formula such as {quantity} * {price})." },
    { name: "Buttons", text: "Run an agent (its inputs from the fields, written as {field}; the app waits and shows the agent's outputs), add a data store record, add a work item to a queue, or open another page." },
    { name: "Rights", text: "An app acts with the rights of its owner (Owner…), or of the person who last published it when it has none, checked every time a button is pressed; saving checks they may run its agents, change its entities and work its queues. "
      + "Its users need only to be in its audience. Making apps does not open other people's apps: only those shared with you or that you may change." },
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
  // A17: what a new app starts from; the choice is asked first
  const [choosing, setChoosing] = useState(false);
  const [start, setStart] = useState<AppStart | null>(null);
  const [deleting, setDeleting] = useState<AppInfo | null>(null);
  const [copying, setCopying] = useState<AppInfo | null>(null);
  const [embeds, setEmbeds] = useState<AppInfo | null>(null);
  const [usage, setUsage] = useState<AppInfo | null>(null);
  const [owning, setOwning] = useState<AppInfo | null>(null);
  const [importing, setImporting] = useState(false);
  // the address changed by hand, by Back or by a link (#/apps, #/apps?app=x): show what it names
  useEffect(() => {
    const sync = () => { const q = addressQuery(); if (!location.hash.startsWith("#/apps")) return;
      setOpen(q.get("app")); setPreview(q.get("app_draft") === "1"); };
    window.addEventListener("hashchange", sync);
    return () => window.removeEventListener("hashchange", sync);
  }, []);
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
      && (!status || a.status === status) && inFolder(a.folder, folder));
    const by = SORTS[sort];
    return [...hit].sort((a, b) => (desc ? -1 : 1) * (by(a, b) || SORTS.name(a, b)));
  }, [list, q, status, folder, sort, desc]);
  // the builder opens the draft when there is one (A6)
  const edit = (id: string) => api.app(id, true).then((full) => setEditing(full), (e) => setError(message(e)));
  if (open) return <AppView key={open + (preview ? ":draft" : "")} api={api} appId={open} draft={preview} initialPage={addressQuery().get("app_page") ?? undefined}
    onPage={(p) => setAddressKeys("apps", { app_page: p })} backLabel={backToBuilder ? "← Back to the builder" : undefined}
    onBack={() => { const id = open; const back = backToBuilder; setBackToBuilder(false); openApp(null); if (back) edit(id); }} />;
  // A7: the builder is a page of its own (three panes), in place of the list
  if (editing) return <AppDesigner api={api} app={editing === "new" ? null : editing} start={editing === "new" ? start : null} onClose={() => { setEditing(null); load(); }} onSaved={(t) => { onNotice(t); setEditing(null); load(); }}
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
        {maker && <Button kind="secondary" onClick={() => setImporting(true)}>Import app…</Button>}
        {maker && <Button kind="primary" onClick={() => setChoosing(true)}>Create app</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-explorer-body">
      {list && folders.some(Boolean) && <AppFolders apps={list} folder={folder === "/" ? "" : folder} onFolder={(f) => filters.set({ folder: f })} />}
      <div className="cc-files-pane">
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search apps" placeholder="Search apps" title="Search by name or description; pick a name from the list to go straight to it" list="cc-app-names" value={q}
            onChange={(e) => filters.set({ q: e.target.value })} /></span>
          <datalist id="cc-app-names">{(list ?? []).map((a) => <option key={a.id} value={a.name} />)}</datalist>
          <Select aria-label="Status" value={status} onChange={(e) => filters.set({ status: e.target.value })} options={STATUS_OPTIONS} />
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
                  <td><strong>{a.name}</strong>{a.folder ? <span className="cc-none"> · {a.folder}</span> : null}
                    {a.acts_as_active === false && <span className="cc-tag" title={"Its buttons use the rights of " + a.acts_as + ", who is switched off. Name a new owner."}>
                      not working: {a.owner ? "owner" : "publisher"} {a.acts_as} is switched off</span>}</td>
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
                    ...(a.can_edit !== false ? [{ key: "owner", label: "Owner…", onSelect: () => setOwning(a) }] : []),
                    { key: "copy", label: "Copy…", onSelect: () => setCopying(a) },
                    { key: "embed", label: "Embed links…", onSelect: () => setEmbeds(a) },
                    { key: "usage", label: "Usage…", onSelect: () => setUsage(a) },
                    { key: "export", label: "Export", onSelect: () => { exportApp(api, a).then(() => onNotice("Exported " + a.name + ": import the file on another One CommandCenter."), (e) => setError(message(e))); } },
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
      </div></div>
      {embeds && <EmbedLinks api={api} app={embeds} onClose={() => setEmbeds(null)} onNotice={onNotice} />}
      {usage && <AppUsage api={api} app={usage} onClose={() => setUsage(null)} />}
      {owning && <AppOwner api={api} app={owning} user={user} onClose={() => setOwning(null)} onDone={(t) => { onNotice(t); setOwning(null); load(); }} />}
      {choosing && <StartChoice api={api} onClose={() => setChoosing(false)} onChosen={(x) => { setChoosing(false); setStart(x); setEditing("new"); }} />}
      {importing && <ImportApp api={api} onClose={() => setImporting(false)} onDone={(made) => { setImporting(false); onNotice("Imported " + made.name + " as a draft. Check it, then publish."); load(); setEditing(made); }} />}
      {copying && <CopyApp api={api} app={copying} onClose={() => setCopying(null)} onDone={(made) => { setCopying(null); onNotice("Made the draft " + made.name + ". Change it, then publish."); load(); setEditing(made); }} />}
      {versions && <AppVersions api={api} app={versions} onClose={() => setVersions(null)} onRestored={(t) => { onNotice(t); setVersions(null); load(); }} />}
    </section>
  );
}

/**
 * Run review M7: the app's owner, whose rights its buttons use instead of the last publisher's, so the app keeps
 * working when its publisher leaves. A maker names themselves; an administrator may name anyone.
 */
function AppOwner({ api, app, user, onClose, onDone }: { api: CrApi; app: AppInfo; user: CrUser; onClose: () => void; onDone: (t: string) => void }) {
  const [owner, setOwner] = useState(app.owner ?? "");
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const save = (o: string) => { setBusy(true); api.setAppOwner(app.id, o, reason).then(() => onDone(o ? "The app " + app.name + " now uses the rights of " + o + "." : "The app " + app.name + " uses its publisher's rights again."),
    (e) => { setBusy(false); setError(message(e)); }); };
  return (
    <Dialog open title={"Owner of " + app.name} width={520} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button>
        {app.owner && <Button kind="secondary" disabled={busy} onClick={() => save("")}>Use the publisher</Button>}
        <Button kind="primary" disabled={busy || !owner.trim() || owner.trim() === app.owner} onClick={() => save(owner.trim())}>{busy ? "Saving…" : "Save"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p>Its buttons use the rights of <strong>{app.acts_as || app.published_by}</strong>{app.owner ? " (the owner)" : " (who published it last)"}
        {app.acts_as_active === false ? ", who is switched off: the app does not work until you name an active owner." : "."}</p>
      <Field label="Owner" hint="An active person who may do everything the app's buttons do. You may name yourself; an administrator may name anyone.">
        {(id) => <PrincipalPicker id={id} label="Owner" single kinds={["user"]} bareUsers source={() => principalDirectory(api)} value={owner} onChange={setOwner} />}</Field>
      <Field label="Reason (optional)">{(id) => <TextInput id={id} value={reason} maxLength={500} placeholder={"Such as: " + (user.display_name || user.username) + " takes over the app"} onChange={(e) => setReason(e.target.value)} />}</Field>
    </Dialog>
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

/** Run review M5: where a half-filled form of an app is kept in this browser tab (sessionStorage), per app. */
export const draftKey = (appId: string) => "ooa.app-draft." + appId;
function readDraft(appId: string): Fields | null {
  try { const t = sessionStorage.getItem(draftKey(appId)); const v = t ? JSON.parse(t) : null; return v && typeof v === "object" && !Array.isArray(v) ? v as Fields : null; } catch { return null; }
}
function writeDraft(appId: string, f: Fields | null) {
  try { if (f) sessionStorage.setItem(draftKey(appId), JSON.stringify(f)); else sessionStorage.removeItem(draftKey(appId)); } catch { /* storage off (a framed page): nothing kept */ }
}
/** Run review M6: a press's request id: the server refuses the same id again, so a retry does not act twice. */
const newRequestId = () => { try { if (typeof crypto !== "undefined" && "randomUUID" in crypto) return crypto.randomUUID(); } catch { /* older browser */ }
  return "r" + Date.now().toString(36) + Math.random().toString(36).slice(2, 12); };
/** How long a page follows a run (900 checks, 2 seconds apart: 30 minutes) before it says where the result will be. */
export const FOLLOW_CHECKS = 900;

/** Using an app: its pages, fields and buttons; runs started by a button are followed until they finish. */
export function AppView({ api, appId, onBack, backLabel, initial, initialPage, onPage, draft, onSubmissions, onLoaded, keepDraft, followChecks = FOLLOW_CHECKS }: { api: AppApi; appId: string; onBack?: () => void; backLabel?: string;
  initial?: Record<string, string>;
  /** Run review M3/M4: opens the person's submissions of this app (My apps); M5: keep a half-filled form in this tab; told the app once loaded. */
  onSubmissions?: () => void; keepDraft?: boolean; onLoaded?: (app: AppInfo) => void;
  /** How many times a run is checked (2 seconds apart) before the page stops following it. */
  followChecks?: number;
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
  // A20: the field the server said is at fault (a duplicate, a required value), marked until it is changed
  const [serverBad, setServerBad] = useState<{ field: string; text: string; value: unknown } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // M5: the values the form starts with; the form is "changed" when its values differ from them
  const startRef = useRef<string>("");
  const [restored, setRestored] = useState(false);
  const [stillRunning, setStillRunning] = useState(false);
  const keepKey = draft ? appId + ":draft" : appId;
  useEffect(() => { api.app(appId, draft).then((a) => { const pages = a.definition?.pages ?? []; setApp(a); onLoaded?.(a);
    const start = startValues(pages.flatMap((p) => p.components), initial);   // A9: each field's default, then the link's values
    startRef.current = JSON.stringify(start);
    const names = new Set(pages.flatMap((p) => p.components).filter((c) => c.kind === "input" && c.name).map((c) => c.name!));
    const kept = keepDraft ? readDraft(keepKey) : null;
    const back = kept ? Object.fromEntries(Object.entries(kept).filter(([k]) => names.has(k))) : {};
    if (Object.keys(back).length && JSON.stringify({ ...start, ...back }) !== startRef.current) { setFields({ ...start, ...back }); setRestored(true); }
    else setFields(start);
    setPageState(pages.some((p) => p.id === initialPage) ? initialPage! : pages[0]?.id ?? ""); }, (e) => setError(message(e))); }, [api, appId]);   // eslint-disable-line react-hooks/exhaustive-deps
  const changed = !!app && JSON.stringify(fields) !== startRef.current;
  // M5: kept as the person types; gone once the form is back to how it opened (after a button worked, say)
  useEffect(() => { if (keepDraft && app) writeDraft(keepKey, changed ? fields : null); }, [keepDraft, app, changed, fields, keepKey]);
  // M5: closing the tab loses this tab's draft: the browser asks first
  useEffect(() => {
    if (!keepDraft || !changed) return;
    const warn = (e: BeforeUnloadEvent) => { e.preventDefault(); e.returnValue = ""; };
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [keepDraft, changed]);
  const clearDraft = () => { const start = JSON.parse(startRef.current || "{}") as Fields; setFields(start); setRestored(false); setResets((n) => n + 1); setTried(false); writeDraft(keepKey, null); };
  // M6: the request id of the press being sent; kept for a retry of the same press after a network failure
  const pending = useRef<{ key: string; id: string } | null>(null);
  const current = app?.definition?.pages.find((p) => p.id === page);
  // A25: the app's own look and language; numbers and dates follow the language (A19)
  const settings = app?.definition?.settings ?? {};
  const locale = settings.language || undefined;
  // RU-082: the app's own field labels, so a records list says "Customer", not the stored name "customer"
  const labels = useMemo(() => Object.fromEntries((app?.definition?.pages ?? []).flatMap((p) => p.components)
    .filter((c) => c.kind === "input" && c.name && c.label).map((c) => [c.name!, c.label!])), [app]);
  // A18: the names of the fields a button waits for, in the page's words
  const names = labels;
  /** Follows a run to its end; true when it succeeded. */
  const follow = async (runId: string, success: string) => {
    setStillRunning(false);
    for (let i = 0; i < followChecks; i++) {
      const s = await api.appRun(appId, runId);
      if (!["queued", "running", "paused", "suspended"].includes(s.status)) {
        if (s.status === "success") { setResult({ text: success, outputs: s.outputs }); return true; }
        setResult({ text: "The agent ended " + s.status + (s.error ? ": " + s.error : "."), error: true });
        return false;
      }
      setResult({ text: s.status === "queued" ? "Waiting for a runner…" : "Working…" });
      await new Promise((r) => setTimeout(r, 2000));
    }
    // M4: the run goes on; its end is in My submissions (and the bell), not lost
    setResult({ text: "Still running. Its result will be in My submissions; you will get a notice when it ends." });
    setStillRunning(true);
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
    await run(c, (rid) => api.appAct(appId, c.id, fields, draft, rid), c.id);
  };
  /** A11: a row button of a list, on one record; the page's fields it uses are checked first. */
  const pressRow: RowPress = async (list, b, recordId) => {
    const used = usedBy(b);
    const wrong = (current?.components ?? []).filter((x) => problem(x, fields, used.has(x.name ?? "")));
    if (wrong.length) { setTried(true); setResult({ text: "Check " + wrong.map((x) => x.label || x.name).join(", ") + ".", error: true }); return; }
    await run({ ...b, after: b.after ?? "keep" }, (rid) => api.appActRow(appId, list.id, b.id, recordId, fields, draft, rid), list.id + "/" + b.id + "/" + recordId);
  };
  const run = async (c: AppComponent, call: (requestId: string) => ReturnType<AppApi["appAct"]>, what: string) => {
    setBusy(true); setError(null);
    // M6: the same press (same button, same values) sent again after a network failure keeps its request id
    const key = what + ":" + JSON.stringify(fields);
    if (pending.current?.key !== key) pending.current = { key, id: newRequestId() };
    try {
      const r = await call(pending.current.id);
      pending.current = null;
      setRestored(false);
      if (r.page) { setPage(r.page); setResult(null); return; }
      if (r.link) {   // A10: opened in a new tab; the result keeps the link for when the browser blocks it
        window.open(r.link, "_blank", "noopener,noreferrer");
        setResult({ text: r.message ?? "Opened in a new tab.", link: r.link }); return;
      }
      setServerBad(null);
      let ok = true;
      if (r.run_id) { ok = await follow(r.run_id, r.message ?? "Done."); if (ok) { refresh(null); clearPage(c); } }   // the agent may have changed records
      else { setResult({ text: r.message ?? "Done.", outputs: r.outputs }); if (r.refresh?.length) refresh(r.refresh); clearPage(c); }
      // A25: after a button worked, the page the app maker chose (its message shows there, in its Result part)
      if (ok && settings.after_submit && settings.after_submit !== page && app?.definition?.pages.some((p) => p.id === settings.after_submit)) setPage(settings.after_submit);
    } catch (e) {
      // the server answered (a refusal frees the id on the server): a new press gets a new id; no answer, or a proxy's
      // error, may mean it did act, so the retry keeps the id and is refused rather than done twice
      if (e instanceof CrFailure && e.status > 0 && e.status < 500) pending.current = null;
      const field = e instanceof CrFailure && typeof e.error.details?.field === "string" ? e.error.details.field : null;
      setServerBad(field ? { field, text: e instanceof CrFailure ? e.error.message : message(e), value: fields[field] } : null);
      setResult({ text: message(e), error: true });
    }
    finally { setBusy(false); }
  };
  const wrongOf = (c: AppComponent) => {
    if (c.kind !== "input") return null;
    const own = problem(c, fields, tried);
    if (own) return own;
    return serverBad && serverBad.field === c.name && fields[serverBad.field] === serverBad.value ? serverBad.text : null;
  };
  const cols = current?.columns === 2;
  const accentOk = !!settings.accent && /^#[0-9A-Fa-f]{6}$/.test(settings.accent);
  return (
    <section className={"st-page cc-home cc-list cc-app-view" + (current?.width ? " cc-app-w-" + current.width : "")} aria-labelledby="cc-app-title" lang={locale}
      data-accent={accentOk ? "" : undefined} style={accentOk ? { ["--cc-app-accent" as string]: settings.accent, ["--cc-app-accent-text" as string]: textOn(settings.accent!) } : undefined}>
      <header className="cc-list-head">
        {onBack && <Button kind="plain" onClick={onBack}>{backLabel ?? "← Apps"}</Button>}
        {settings.logo && <img className="cc-app-logo" src={settings.logo} alt="" referrerPolicy="no-referrer" />}
        <h1 id="cc-app-title">{app?.name ?? "App"}</h1>
        {onSubmissions && <Button kind="plain" onClick={onSubmissions}>My submissions</Button>}
        {app && app.definition && app.definition.pages.length > 1 && <span className="cc-inline" role="tablist" aria-label="Pages">
          {app.definition.pages.map((p) => <Button key={p.id} kind={p.id === page ? "secondary" : "plain"} role="tab" aria-selected={p.id === page} onClick={() => setPage(p.id)}>{p.title || p.id}</Button>)}</span>}
      </header>
      {draft && <p className="cc-list-bulk" role="status"><strong>Preview of the draft.</strong>&nbsp;People using the app still see
        {app?.version ? " version " + app.version : " nothing until it is published"}. Buttons here really run: records, work items and agent runs are real.</p>}
      {error && <p className="st-alert" role="alert">{error}</p>}
      {restored && <p className="cc-list-bulk" role="status">Your entries from before are back.&nbsp;<Button kind="plain" onClick={clearDraft}>Clear the form</Button></p>}
      {stillRunning && onSubmissions && <p className="cc-list-bulk" role="status">Still running.&nbsp;<Button kind="plain" onClick={onSubmissions}>See My submissions</Button></p>}
      {current && <div className={"cc-list-panel cc-app-page" + (cols ? " cc-app-cols2" : "")} role="form" aria-label={current.title || app?.name}>
        {current.components.filter((c) => c.kind !== "input" || shown(c, fields)).map((c) => {
          const part = <AppPart key={c.kind === "input" ? c.id + ":" + resets : c.id} api={api} appId={appId} c={c}
            fields={fields} setFields={setFields} result={result} busy={busy} onPress={press} labels={labels} locale={locale} names={names}
            asking={asking === c.id} onCancel={() => setAsking(null)} stamp={stamps.all + (c.entity ? stamps.by[c.entity.toLowerCase()] ?? 0 : 0)} draft={draft}
            problem={wrongOf(c)} onRow={pressRow} />;
          // A21: in two columns each part takes one, or both with "Full width"; headings, results and lists always take both
          return cols ? <div key={c.id + ":" + resets} className={c.span || ["heading", "result", "records"].includes(c.kind) ? "cc-app-span" : undefined}>{part}</div> : part;
        })}
      </div>}
    </section>
  );
}

/** A25: black or white, whichever reads better on the accent colour (WCAG relative luminance). */
export function textOn(hex: string): string {
  const ch = [1, 3, 5].map((i) => { const c = parseInt(hex.slice(i, i + 2), 16) / 255; return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4; });
  const l = 0.2126 * ch[0] + 0.7152 * ch[1] + 0.0722 * ch[2];
  return (l + 0.05) / 0.05 > 1.05 / (l + 0.05) ? "#000000" : "#ffffff";
}

function AppPart({ api, appId, c, fields, setFields, result, busy, onPress, labels, stamp, draft, preview, problem: wrong, asking, onCancel, onRow, locale, names = {} }: { api: AppApi; appId: string; c: AppComponent; fields: Fields;
  /** A19: the app's language, for numbers and dates. */
  locale?: string;
  /** A18: field labels by name, for "Fill in …" under a button that waits. */
  names?: Record<string, string>;
  setFields: (f: Fields) => void; result: AppResult | null; busy: boolean; onPress: (c: AppComponent, answered?: boolean) => void;
  labels: Record<string, string>; stamp: number; draft?: boolean;
  /** In the builder: nothing is read from or sent to the server. */
  preview?: boolean;
  /** A9: what is wrong with the field's value, in words. */
  problem?: string | null;
  /** A10: the button's question is on screen. */
  asking?: boolean; onCancel?: () => void;
  /** A11: a row button pressed in a Records list. */
  onRow?: RowPress }) {
  switch (c.kind) {
    case "heading": return <h2 className="cc-log-title">{c.text}</h2>;
    case "text": return <p>{c.text}</p>;
    case "input": return <div className={wrong ? "cc-app-bad" : undefined}>
      <FieldInput api={api} appId={appId} c={c} fields={fields} setFields={setFields} draft={draft} preview={preview} locale={locale} />
      {wrong && <p className="cc-app-err" aria-live="polite">{/^[A-Z]/.test(wrong) ? wrong.replace(/\.?$/, ".") : (c.label || c.name) + " " + wrong + "."}</p>}</div>;
    case "button": {
      const waiting = (c.requires ?? []).filter((n) => fields[n] === undefined || fields[n] === "" || (Array.isArray(fields[n]) && !(fields[n] as string[]).length));
      const missing = waiting.length > 0;
      if (asking) return <div className="cc-app-ask" role="alertdialog" aria-label={c.label || "Go"}>   {/* A10: asked in place, no pop-up */}
        <p>{c.confirm}</p>
        <span className="cc-inline"><Button kind="primary" disabled={busy} onClick={() => onPress(c, true)}>{"Yes, " + (c.label || "go").toLowerCase()}</Button>
          <Button kind="secondary" onClick={onCancel}>No</Button></span></div>;
      const hintId = "cc-app-wait-" + c.id;
      return <p className="cc-app-btn"><Button kind={c.style === "secondary" ? "secondary" : "primary"} disabled={busy || missing} aria-describedby={missing ? hintId : undefined}
        onClick={() => onPress(c)}>{c.label || "Go"}</Button>
        {missing && <span id={hintId} className="cc-app-wait">Fill in {waiting.map((n) => names[n] || n).join(", ")} first</span>}</p>;
    }
    case "result": return result ? <div className={result.error ? "st-alert" : "cc-list-bulk"} role="status"><span>{result.text}</span>
      {result.link && <a href={result.link} target="_blank" rel="noopener noreferrer">{result.link}</a>}
      {result.outputs && Object.keys(result.outputs).length > 0 && <dl className="cc-app-out">{Object.entries(result.outputs).map(([k, v]) =>
        <div key={k}><dt>{labels[k] ?? columnTitle(k)}</dt><dd>{shownValue(v, locale)}</dd></div>)}</dl>}</div> : null;   {/* A20: in the app's words; A19: formatted */}
    case "records": return <AppRecords api={api} appId={appId} c={c} labels={labels} stamp={stamp} draft={draft} fields={fields} onRow={onRow} busy={busy} locale={locale} />;
    default: return null;
  }
}

/** A8: the field types the builder offers when the server's list cannot be read (the server checks every type at save). */
/** A10: the actions this module registers, for when the server's list cannot be read. */
const BUILT_IN_ACTIONS: AppRegistryEntry[] = [["run_agent", "Run an agent"], ["create_record", "Add a data store record"], ["update_record", "Change a data store record"],
  ["delete_record", "Delete a data store record"], ["add_queue_item", "Add a work item"], ["go_page", "Open a page"], ["open_link", "Open a link"],
  ["start_workflow", "Start a workflow"], ["send_document", "Send a document to a Document Automation process"], ["answer_task", "Answer a Task inbox task"]]
  .map(([key, label]) => ({ key, label, on: true }));

const BUILT_IN_TYPES: [string, string][] = [["text", "Text"], ["textarea", "Long text"], ["number", "Number"], ["date", "Date"], ["boolean", "Yes/no"], ["choice", "Choice"],
  ["multi_choice", "Several choices"], ["email", "E-mail address"], ["phone", "Phone number"], ["currency", "Amount of money"], ["entity_choice", "Choice from a data store entity"],
  ["user", "Person"], ["file", "File upload"], ["hidden", "Hidden value"], ["readonly", "Read-only value"], ["calculated", "Calculated"]];
const OTHER = "\u0000other";

/** One field of an app's page, by its type (A8). The server checks each value again when a button is pressed. */
function FieldInput({ api, appId, c, fields, setFields, draft, preview, locale }: { api: AppApi; appId: string; c: AppComponent; fields: Fields; setFields: (f: Fields) => void;
  draft?: boolean; preview?: boolean; locale?: string }) {
  const name = c.name ?? "";
  const v = fields[name];
  const set = (x: string | boolean | string[]) => setFields({ ...fields, [name]: x });
  const label = (c.label || name) + (isRequired(c, fields) ? " *" : "");   // A18: the console's own required mark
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
      const raw = preview ? "= " + (c.formula || "no formula yet") : calcText(c.formula ?? "", fields, c.decimals);
      // A19: a calculated number in the app's language (1,234.50 or 1.234,50)
      const t = !preview && raw !== "" && !isNaN(Number(raw)) ? Number(raw).toLocaleString(locale, c.decimals !== undefined ? { minimumFractionDigits: c.decimals, maximumFractionDigits: c.decimals } : undefined) : raw;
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
function AppDesigner({ api, app, start, onClose, onSaved, onNotice, onPreview }: { api: CrApi; app: AppInfo | null; onClose: () => void; onSaved: (t: string) => void;
  onNotice: (t: string) => void; onPreview: (id: string) => void;
  /** A17: what a new app starts from (a template, an entity, an agent's inputs, a process). */
  start?: AppStart | null }) {
  // A6: the app's id once its first draft is saved
  const [savedId, setSavedId] = useState<string | null>(app?.id ?? null);
  const [hasDraft, setHasDraft] = useState(!!app?.draft_shown);
  const [publishing, setPublishing] = useState<string | null>(null);   // the note while the Publish box is open
  const [discarding, setDiscarding] = useState(false);
  const [busy, setBusy] = useState(false);
  const [v, setV] = useState({ name: app?.name ?? start?.name ?? "", description: app?.description ?? "", use: app?.may_use ?? (app?.audience ?? []).map((r) => r.includes(":") ? r : "role:" + r),
    editors: app?.editors ?? [], folder: app?.folder ?? "" });
  const [def, setDefNow] = useState<AppDefinition>(app?.definition ?? start?.definition ?? { pages: [{ id: "main", title: "Main", components: [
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
  const entities = useEntities(api);   // A22: the pickers list the data store's entities and their fields
  const page = def.pages[Math.min(pageIdx, def.pages.length - 1)];
  const ids = useMemo(() => new Set(def.pages.flatMap((p) => p.components.map((c) => c.id))), [def]);
  const chosenIdx = page.components.findIndex((c) => c.id === chosen);
  const setPageSet = (x: Partial<AppPage>, typing = false) => setDef({ ...def, pages: def.pages.map((p) => p === page ? { ...p, ...x } : p) }, typing);
  const setSettings = (x: Partial<AppSettings>, typing = false) => setDef({ ...def, settings: { ...def.settings, ...x } }, typing);
  const setPageComps = (comps: AppComponent[], typing = false) => setDef({ ...def, pages: def.pages.map((p) => p === page ? { ...p, components: comps } : p) }, typing);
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
  const addPage = () => { const pid = newId("page", new Set(def.pages.map((p) => p.id))); setDef({ ...def, pages: [...def.pages, { id: pid, title: "Page " + (def.pages.length + 1), components: [] }] }); setPageIdx(def.pages.length); setChosen(null); };
  const body = () => ({ name: v.name.trim(), description: v.description, folder: v.folder.trim(), audience: [], may_use: v.use, editors: v.editors, definition: def });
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
    setDefNow(a.definition ?? def); setHist({ past: [], future: [], at: 0 }); setV({ name: a.name, description: a.description ?? "", use: a.may_use ?? [], editors: a.editors ?? [], folder: a.folder ?? "" });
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
          <div className={"cc-appb-canvas" + (width === "phone" ? " is-phone" : "") + (page.columns === 2 && width !== "phone" ? " cc-app-cols2" : "")
            + (page.width && width !== "phone" ? " cc-app-w-" + page.width : "")} role="region" aria-label="The page as its users see it"
            onDragOver={(e) => { if (!page.components.length && [DRAG_NEW, DRAG_MOVE].some((t) => e.dataTransfer.types.includes(t))) { e.preventDefault(); setDrop(0); } }}
            onDrop={(e) => onDropAt(e, drop ?? page.components.length)} onDragLeave={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node)) setDrop(null); }}>
            {page.components.map((c, i) => <div key={c.id} className={page.columns === 2 && (c.span || ["heading", "result", "records"].includes(c.kind)) ? "cc-app-span" : undefined}>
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
                entities={entities} others={page.components.filter((x) => x.kind === "input" && x.name && x.id !== chosenPart.id)} onChange={(x) => setComp(chosenIdx, x)} />
              {page.columns === 2 && !["heading", "result", "records"].includes(chosenPart.kind) && <label className="st-check-line cc-app-check"><input type="checkbox"
                checked={!!chosenPart.span} onChange={(e) => setComp(chosenIdx, { ...chosenPart, span: e.target.checked || undefined })} /> Full width (both columns)</label>}
            </> : <p className="cc-none">Click a part on the page to change it.</p>)}
            {tab === "page" && <>
              <Field label="Page title">{(id) => <TextInput id={id} value={page.title} onChange={(e) => setPageSet({ title: e.target.value }, true)} />}</Field>
              <p className="cc-none">Page id <code>{page.id}</code>: buttons that open this page use it.</p>
              <Field label="Width" hint="How wide the page is on a large screen">{(id) => <Select id={id} value={page.width ?? ""} onChange={(e) => setPageSet({ width: (e.target.value || undefined) as AppPage["width"] })}
                options={[{ value: "", label: "Standard" }, { value: "narrow", label: "Narrow (a short form)" }, { value: "wide", label: "Wide" }, { value: "full", label: "The whole window" }]} />}</Field>
              <Field label="Columns" hint="Two columns put fields side by side; phones always show one">{(id) => <Select id={id} value={String(page.columns ?? 1)}
                onChange={(e) => setPageSet({ columns: e.target.value === "2" ? 2 : undefined })} options={[{ value: "1", label: "One column" }, { value: "2", label: "Two columns" }]} />}</Field>
              {def.pages.length > 1 && <Button kind="secondary" onClick={() => { setDef({ ...def, pages: def.pages.filter((p) => p !== page), settings: def.settings?.after_submit === page.id ? { ...def.settings, after_submit: undefined } : def.settings }); setPageIdx(0); setChosen(null); }}>Remove this page</Button>}
            </>}
            {tab === "app" && <>
              <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={120} onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
              <Field label="Description">{(id) => <TextInput id={id} value={v.description} maxLength={500} onChange={(e) => setV({ ...v, description: e.target.value })} />}</Field>
              <Field label="Folder" hint="Groups apps in the list, such as /Finance; empty for the top level">{(id) => <TextInput id={id} value={v.folder} maxLength={400} placeholder="/Finance"
                onChange={(e) => setV({ ...v, folder: e.target.value })} />}</Field>
              <AccessFields api={api} use={v.use} editors={v.editors} onChange={(x) => setV({ ...v, use: x.use, editors: x.editors })} />
              <AppLook settings={def.settings ?? {}} pages={def.pages} onChange={setSettings} />
            </>}
          </div>
        </aside>
      </div>
    </section>
  );
}

/** The languages offered first; any other language tag can be typed (global first: every list has Other). */
const LANGUAGES: [string, string][] = [["en", "English"], ["en-GB", "English (United Kingdom)"], ["en-IN", "English (India)"], ["de", "German"], ["fr", "French"],
  ["es", "Spanish"], ["pt-BR", "Portuguese (Brazil)"], ["it", "Italian"], ["nl", "Dutch"], ["ja", "Japanese"]];

/** A25: the app's look and behaviour: its accent colour, logo, language (numbers and dates) and the page shown after a button. */
function AppLook({ settings, pages, onChange }: { settings: AppSettings; pages: AppPage[]; onChange: (x: Partial<AppSettings>, typing?: boolean) => void }) {
  const lang = settings.language ?? "";
  const [otherLang, setOtherLang] = useState(!!lang && !LANGUAGES.some(([k]) => k === lang));
  const colourOk = !settings.accent || /^#[0-9A-Fa-f]{6}$/.test(settings.accent);
  const logoOk = !settings.logo || settings.logo.startsWith("https://");
  return <fieldset className="cc-app-look"><legend>Look and language</legend>
    <Field label="Accent colour" hint="Buttons and the page's top line; #RRGGBB, empty for the console's own">{(id) => <span className="cc-inline">
      <input type="color" aria-label="Pick the accent colour" value={colourOk && settings.accent ? settings.accent : "#1f5fbf"} onChange={(e) => onChange({ accent: e.target.value }, true)} />
      <TextInput id={id} value={settings.accent ?? ""} placeholder="#1F5FBF" maxLength={7} onChange={(e) => onChange({ accent: e.target.value || undefined }, true)} />
      {settings.accent && <Button kind="plain" onClick={() => onChange({ accent: undefined })}>Clear</Button>}</span>}</Field>
    {!colourOk && <p className="cc-app-err">The colour is # and six hex digits, such as #1F5FBF.</p>}
    <Field label="Logo" hint="An https:// address of an image, shown beside the app's name">{(id) => <TextInput id={id} value={settings.logo ?? ""} placeholder="https://acme.example/logo.png"
      maxLength={1000} onChange={(e) => onChange({ logo: e.target.value || undefined }, true)} />}</Field>
    {!logoOk && <p className="cc-app-err">The logo is an https:// address.</p>}
    <Field label="Language" hint="How numbers and dates are written on the app's pages">{(id) => <span className="cc-inline">
      <Select id={id} value={otherLang ? OTHER : lang} onChange={(e) => { const x = e.target.value; setOtherLang(x === OTHER); onChange({ language: x === OTHER || !x ? undefined : x }); }}
        options={[{ value: "", label: "The browser's language" }, ...LANGUAGES.map(([k, l]) => ({ value: k, label: l })), { value: OTHER, label: "Other…" }]} />
      {otherLang && <TextInput aria-label="Language tag" placeholder="fr-CA" maxLength={35} value={lang} onChange={(e) => onChange({ language: e.target.value || undefined }, true)} />}</span>}</Field>
    {pages.length > 1 && <Field label="After a button works" hint="The page to show next, such as a Thank you page">{(id) => <Select id={id} value={settings.after_submit ?? ""}
      onChange={(e) => onChange({ after_submit: e.target.value || undefined })}
      options={[{ value: "", label: "Stay on the same page" }, ...pages.map((p) => ({ value: p.id, label: p.title || p.id }))]} />}</Field>}
  </fieldset>;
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

/**
 * A22: an action's values as a box per field of the entity (each a fixed value or {field}); the JSON box when the
 * entity's fields are not known.
 */
function ValuesEditor({ label, hint, entity, entities, refs, value, onChange }: { label: string; hint?: string; entity?: string; entities?: DataEntity[] | null;
  refs: string[]; value: unknown; onChange: (v: Record<string, unknown>) => void }) {
  const fields = entityFields(entities, entity);
  const listId = useId();
  if (!fields.length) return <JsonField label={label} hint={hint ?? 'Field to value, such as {"name": "{customer}"}'} value={value} onChange={onChange} />;
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  const set = (k: string, x: string) => { const n = { ...v }; if (x === "") delete n[k]; else n[k] = x; onChange(n); };
  return <fieldset className="cc-app-values"><legend>{label}{hint ? <span className="cc-none"> ({hint.toLowerCase()})</span> : null}</legend>
    <datalist id={listId}>{refs.map((f) => <option key={f} value={"{" + f + "}"} />)}</datalist>
    {fields.map((f) => <label key={f.name} className="cc-app-value-row"><span>{f.name}{f.required ? " *" : ""}</span>
      <TextInput list={listId} aria-label={label + ": " + f.name} placeholder="A value or {field}" value={String(v[f.name] ?? "")} onChange={(e) => set(f.name, e.target.value)} /></label>)}
    {Object.keys(v).filter((k) => !fields.some((f) => f.name === k)).map((k) => <p key={k} className="cc-app-err">{k} is not a field of {entity}.</p>)}
  </fieldset>;
}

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

function ComponentEditor({ api, c, pages, types, actions, entities, others = [], row, onChange }: { api: CrApi; c: AppComponent; pages: string[]; types?: AppRegistryEntry[];
  /** A22: the data store's entities for the pickers (undefined while loading, null when they cannot be read). */
  entities?: DataEntity[] | null;
  /** A11: a row button of a list ({row_id}, {row_<field>} besides the page's fields). */
  row?: boolean;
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
    case "records": return <RecordsEditor c={c} entities={entities} pageFields={others.map((x) => x.name!)} onChange={onChange}
      buttonEditor={(b, set) => <ComponentEditor api={api} c={b} pages={pages} types={types} actions={actions} entities={entities} others={others} row onChange={set} />} />;
    case "result": return <p className="cc-none">Shows the message and outputs of the last button pressed.</p>;
    case "button": {
      const a = c.action ?? { kind: "run_agent" };
      const setA = (x: Partial<NonNullable<AppComponent["action"]>>) => onChange({ ...c, action: { ...a, ...x } });
      // what a value may name: the page's fields, and on a row button the row's record and values
      const refList = [...others.map((x) => x.name!), ...(row ? ["row_id"] : [])];
      const refsId = "cc-refs-" + c.id;
      const fileFields = others.filter((x) => x.type === "file");
      return <div>
        <div className="cc-grid2">{t("label", "Label")}
          <Field label="Does">{(id) => <Select id={id} value={a.kind} onChange={(e) => setA({ kind: e.target.value })}
            options={(actions ?? BUILT_IN_ACTIONS).filter((x) => (x.on && !x.unavailable) || x.key === a.kind).map((x) => ({ value: x.key, label: x.label }))} />}</Field>
          {others.length > 0 ? <fieldset className="cc-app-multi"><legend>Waits for <span className="cc-none">(the button stays off until these are filled in)</span></legend>
            {others.map((x) => <label key={x.name} className="st-check-line"><input type="checkbox" checked={(c.requires ?? []).includes(x.name!)}
              onChange={(e) => onChange({ ...c, requires: e.target.checked ? [...(c.requires ?? []), x.name!] : (c.requires ?? []).filter((y) => y !== x.name) })} /> {x.label || x.name}</label>)}
            {(c.requires ?? []).filter((n) => !others.some((x) => x.name === n)).map((n) => <p key={n} className="cc-app-err">{n} is not a field on this page.</p>)}</fieldset>
            : <Field label="Needs fields" hint="Names, separated by commas; the button waits for them">{(id) => <TextInput id={id} value={(c.requires ?? []).join(", ")}
              onChange={(e) => onChange({ ...c, requires: e.target.value.split(",").map((x) => x.trim()).filter(Boolean) })} />}</Field>}
          {a.kind !== "go_page" && <Field label="Message when done" hint="May use {field}">{(id) => <TextInput id={id} value={a.success ?? ""} onChange={(e) => setA({ success: e.target.value })} />}</Field>}
          {a.kind !== "go_page" && <Field label="Ask first" hint={a.kind === "delete_record" ? "Such as: Delete this order? It cannot be undone." : "A question asked before it runs; empty: none"}>{(id) =>
            <TextInput id={id} maxLength={300} value={c.confirm ?? ""} onChange={(e) => onChange({ ...c, confirm: e.target.value || undefined })} />}</Field>}
          {(a.kind === "run_agent" || a.kind === "create_record" || a.kind === "update_record") && <label className="st-check-line cc-app-check"><input type="checkbox" checked={!!c.show_outputs}
            onChange={(e) => onChange({ ...c, show_outputs: e.target.checked || undefined })} /> Show the values it gives back under the message</label>}
          {a.kind !== "go_page" && <Field label="After it works" hint="Clearing stops the same thing being sent twice">{(id) => <Select id={id} value={c.after ?? "clear"}
            onChange={(e) => onChange({ ...c, after: e.target.value === "keep" ? "keep" : undefined })}
            options={[{ value: "clear", label: "Clear the page's fields" }, { value: "keep", label: "Keep what was typed" }]} />}</Field>}
        </div>
        {a.kind === "run_agent" && <div className="cc-grid2">
          <AgentChoice api={api} value={a.agent ?? ""} onChange={(x) => setA({ agent: x })} />
          <RunsOn api={api} pool={a.pool ?? ""} runner={a.runner ?? ""} onChange={(x) => setA(x)} />
          </div>}
        {a.kind === "run_agent" && <ButtonInputs key={a.agent ?? ""} api={api} agent={a.agent ?? ""} value={a.inputs} onChange={(x) => setA({ inputs: x })} />}
        {a.kind === "create_record" && <div>
          <EntityPicker value={a.entity ?? ""} entities={entities} onChange={(x) => setA({ entity: x })} />
          <ValuesEditor label="Values" entity={a.entity} entities={entities} refs={refList} value={a.values} onChange={(x) => setA({ values: x })} /></div>}
        {a.kind === "add_queue_item" && <div className="cc-grid2">
          <Field label="Work queue">{(id) => <TextInput id={id} value={a.queue ?? ""} onChange={(e) => setA({ queue: e.target.value })} />}</Field>
          <JsonField label="Item data" value={a.data} onChange={(x) => setA({ data: x })} /></div>}
        {(a.kind === "update_record" || a.kind === "delete_record") && <div className="cc-grid2">
          <EntityPicker value={a.entity ?? ""} entities={entities} onChange={(x) => setA({ entity: x })} />
          <Field label="Record" hint={row ? "This row's record is {row_id}" : "Its id, from a field: such as {order_id}"}>{(id) => <TextInput id={id} value={a.record ?? ""} onChange={(e) => setA({ record: e.target.value })} />}</Field>
          {a.kind === "update_record" && <ValuesEditor label="New values" hint="Only the fields to change" entity={a.entity} entities={entities} refs={refList} value={a.values} onChange={(x) => setA({ values: x })} />}</div>}
        {a.kind === "start_workflow" && <div>
          <AgentChoice api={api} label="Workflow" only=".process.json" value={a.workflow ?? ""} onChange={(x) => setA({ workflow: x })} />
          <Field label="Reference" hint="Optional: how the run is found again, such as {order_number}">{(id) => <TextInput id={id} list={refsId} value={a.reference ?? ""} onChange={(e) => setA({ reference: e.target.value })} />}</Field>
          <JsonField label="Start data" hint='Field to value, such as {"order": "{order_number}"}' value={a.data} onChange={(x) => setA({ data: x })} /></div>}
        {a.kind === "send_document" && <div>
          <ProcessChoice api={api} value={a.process ?? ""} onChange={(x) => setA({ process: x })} />
          <Field label="The file" hint={fileFields.length ? "A file field of this page" : "Add a file field to the page first"}>{(id) =>
            <Select id={id} value={(a.file ?? "").replace(/^\{|\}$/g, "")} onChange={(e) => { const f = fileFields.find((x) => x.name === e.target.value);
              setA({ file: e.target.value ? "{" + e.target.value + "}" : "", bucket: f?.bucket ?? "" }); }}
              options={[{ value: "", label: "Choose a file field" }, ...fileFields.map((x) => ({ value: x.name!, label: x.label || x.name! }))]} />}</Field></div>}
        {a.kind === "answer_task" && <div>
          <Field label="Task" hint={row ? "The task's id, such as {row_task}" : "The task's id, from a field, such as {task_id}"}>{(id) =>
            <TextInput id={id} list={refsId} value={a.task ?? ""} onChange={(e) => setA({ task: e.target.value })} />}</Field>
          <Field label="Answer">{(id) => <Select id={id} value={["approved", "rejected", "submitted"].includes(a.outcome ?? "") ? a.outcome! : a.outcome ? "other" : ""}
            onChange={(e) => setA({ outcome: e.target.value === "other" ? "{" + (others[0]?.name ?? "answer") + "}" : e.target.value })}
            options={[{ value: "", label: "Choose" }, { value: "approved", label: "Approve" }, { value: "rejected", label: "Reject" }, { value: "submitted", label: "Submit the form" },
              { value: "other", label: "From a field ({field})" }]} />}</Field>
          {a.outcome && !["approved", "rejected", "submitted"].includes(a.outcome) && <Field label="Field with the answer" hint="It holds approved or rejected">{(id) =>
            <TextInput id={id} list={refsId} value={a.outcome ?? ""} onChange={(e) => setA({ outcome: e.target.value })} />}</Field>}
          <Field label="Comment" hint="Optional, may use {field}">{(id) => <TextInput id={id} list={refsId} value={a.comment ?? ""} onChange={(e) => setA({ comment: e.target.value })} />}</Field>
          <p className="cc-appb-note">The task is answered as the person who presses the button, and only if it is theirs to answer. Embed links cannot answer tasks.</p></div>}
        {a.kind === "open_link" && <Field label="Address" hint="https://..., may use {field}; opens in a new tab">{(id) =>
          <TextInput id={id} value={a.url ?? ""} onChange={(e) => setA({ url: e.target.value })} />}</Field>}
        <datalist id={refsId}>{refList.map((f) => <option key={f} value={"{" + f + "}"} />)}</datalist>
        <p className="cc-appb-note">To call a saved connection, run an agent: agents call connections on runners, where their secrets are kept.</p>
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
