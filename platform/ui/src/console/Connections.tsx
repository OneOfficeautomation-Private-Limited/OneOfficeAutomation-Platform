import { MailAccountsPanel } from "./MailAccounts";
import { SignInFields, type SignInBags } from "../studio/SignInFields";
import { useCallback, useEffect, useState } from "react";
import type { ConnectionKind, ConnectionTest, CrApi, CrUser, SavedConnection } from "../api/cr";
import { Button, Dialog, Field, HelpButton, Pager, Select, TextInput, type HelpTopic, PageError, useListState, useRowsPerPage } from "../components";
import { RefreshButton, RowMenu, rowClick, when } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { UsedByLine, VersionHistory } from "./VersionHistory";
import { enumWord } from "../studio/enumWords";

/**
 * Manage > Connections (a connector's sign-in is kept in the Credential vault, as all
 * secrets are here; reviewed 31 Oct 2026): a connector's address and
 * settings kept once, chosen by name on agent steps. Each shows its toolkit, settings and which secrets come from the
 * vault, with a filter by toolkit. Secrets are never typed here: a connection keeps only vault references.
 * Review round 2 (31 Oct 2026): one line per connection (its description on hover), a menu per connection (Edit, Copy the
 * name, Delete asked first), and rows you cannot open shown as such.
 * Manage review 22 Dec 2026: headers as name and value rows (a value may come from the vault), values hidden from
 * people who may not change connections (CN4, CN5); the list paged, sorted and searched on the server with its filters
 * in the address (CN9); Test before saving, last test and last use (CN10); the agents that use one in the delete
 * prompt (SD4); earlier versions with Restore (SD5).
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

const HELP: HelpTopic = { title: "Connections", about: "A connector's address and sign-in, kept once and chosen by name on agent steps. "
  + "Secrets stay in the Credential vault; a connection keeps only their references.",
  items: [
    { name: "Create connection", text: "Pick the toolkit, give the connection a name and fill in its settings. The name and toolkit cannot change later. "
      + "It needs the Manage shared global values permission." },
    { name: "Settings and sign-in", text: "In the form: plain settings such as an address are kept as values; "
      + "secrets are written as vault references (folder/credential/attribute). Leave one empty to set it on each step instead." },
    { name: "Headers", text: "One row per header. Tick From the vault when the value is a key: then give its vault reference. "
      + "Only people who may change connections see header values." },
    { name: "Test", text: "Checks that you may use each vault reference and that it exists, and that the address answers. Works before saving too." },
    { name: "Toolkit", text: "Show only the connections of one toolkit, such as ServiceNow." },
    { name: "Last used", text: "When a run last used the connection on one of its steps." },
    { name: "Actions (⋯)", text: "Edit, test, copy the name, see earlier versions, or delete. A connection agents use cannot be deleted until they use another." },
  ] };

const COLS: [string, string][] = [["Connection", "name"], ["Toolkit", "package"], ["Settings", ""], ["Secrets from the vault", ""], ["Last test", ""], ["Last used", "used"], ["Last modified", "updated"]];

export function Connections({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<SavedConnection[] | null>(null);
  const [srv, setSrv] = useState<null | { total: number; all: number; packages: string[] }>(null);
  const [kinds, setKinds] = useState<ConnectionKind[]>([]);
  const [error, setError] = useState<string | null>(null);
  const filters = useListState({ page: "savedconn", keys: ["tab", "q", "package", "sort", "page"], text: ["q"], defaults: { tab: "mail" } });
  const f = filters.values;
  const [size, setSize] = useRowsPerPage("savedconn", 50);
  const [dialog, setDialog] = useState<null | { c: SavedConnection | null; view?: "history" }>(null);
  const tab = f.tab === "toolkit" ? "toolkit" : "mail";
  const manage = user.permissions.includes("globals.manage");
  const [ask, setAsk] = useState<SavedConnection | null>(null);   // a connection to delete, asked first
  const params = { q: (f.q ?? "").trim(), package: f.package ?? "", sort: f.sort ?? "", offset: String((filters.page - 1) * size), limit: String(size) };
  const paramKey = JSON.stringify(params);
  const load = useCallback(async () => {
    try {
      const [r, k] = await Promise.all([api.savedConnectionsPage(JSON.parse(paramKey)), api.connectionKinds()]);
      setList(r.connections ?? []); setKinds(k); setError(null);
      setSrv(typeof r.total === "number" ? { total: r.total, all: r.all ?? r.total, packages: r.facets?.packages ?? [] } : null);
    } catch (e) { setError(message(e)); }
  }, [api, paramKey]);
  useEffect(() => { if (tab !== "toolkit") return; if (!params.q) { load(); return; } const t = setTimeout(load, 300); return () => clearTimeout(t); }, [load, tab]);   // eslint-disable-line react-hooks/exhaustive-deps
  const kindName = (p: string) => kinds.find((k) => k.package === p)?.name ?? p;
  const rows = list ?? [];
  const total = srv ? srv.total : rows.length;
  const copy = (c: SavedConnection) => (navigator.clipboard?.writeText(c.name) ?? Promise.reject(new Error("no clipboard")))
    .then(() => onNotice("Copied " + c.name + "."), () => setError("Copying is not allowed here: choose " + c.name + " on the agent step."));
  const del = (c: SavedConnection) => api.deleteConnection(c.name).then(() => { onNotice("Deleted the connection " + c.name + "."); setAsk(null); load(); }, (e) => setError(message(e)));
  const test = (c: SavedConnection) => api.testConnection(c.name).then((r) => { (r.ok ? onNotice : setError)(c.name + ": " + r.message); load(); }, (e) => setError(message(e)));
  const rowMenu = (c: SavedConnection) => [
    ...(manage ? [{ key: "edit", label: "Edit", onSelect: () => setDialog({ c }) }, { key: "test", label: "Test", onSelect: () => { test(c); } },
      { key: "history", label: "Earlier versions", onSelect: () => setDialog({ c, view: "history" as const }) }] : []),
    { key: "copy", label: "Copy the name", onSelect: () => { copy(c); } },
    ...(manage ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setAsk(c) }] : []),
  ];
  const packages = srv?.packages.length ? srv.packages : kinds.map((k) => k.package);

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-conn-title">
      <header className="cc-list-head">
        <PageTitle id="cc-conn-title" name="Connections" />
        <HelpButton topic={HELP} /><PageIntro k="page:savedconn" />
        {tab === "toolkit" && list && <span className="cc-list-count">{srv?.all ?? rows.length} connection{(srv?.all ?? rows.length) === 1 ? "" : "s"}</span>}
        <span className="ov-fill" />
        {tab === "toolkit" && manage && <Button kind="primary" disabled={!kinds.length} onClick={() => setDialog({ c: null })}>Create connection</Button>}
      </header><PageTabs />
      {/* a page's own views: a switch under the entry's tab row (fix list 27 Nov, item 3e) */}
      <div className="ov-tabs cc-list-tabs" role="tablist" aria-label="Kinds of connection">
        <button type="button" role="tab" aria-selected={tab === "mail"} className="ov-tab" onClick={() => filters.set({ tab: "mail" })}>Mail accounts</button>
        <button type="button" role="tab" aria-selected={tab === "toolkit"} className="ov-tab" onClick={() => filters.set({ tab: "toolkit" })}>Toolkit connections</button>
      </div>
      {tab === "mail" ? <MailAccountsPanel api={api} user={user} onNotice={onNotice} /> : <>
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
      <div className="cc-list-filters" role="group" aria-label="Filters">
        <span className="cc-list-search"><TextInput type="search" aria-label="Search connections" placeholder="Search connections" value={f.q ?? ""} onChange={(e) => filters.set({ q: e.target.value })} /></span>
        <span className="cc-chip"><Select aria-label="Toolkit" value={f.package ?? ""} onChange={(e) => filters.set({ package: e.target.value })}
          options={[{ value: "", label: "Every toolkit" }, ...packages.map((p) => ({ value: p, label: kindName(p) }))]} /></span>
      </div>
      <div className="cc-list-right" role="toolbar" aria-label="List tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {ask && <div className="cc-list-bulk" role="alert"><span>Delete the connection {ask.name}?<UsedByLine noun="connection" load={() => api.connectionUsedBy(ask.name)} /> Its versions are kept, so it can be restored.</span>
          <Button kind="danger" onClick={() => del(ask)}>Delete</Button><Button kind="plain" onClick={() => setAsk(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Connections list">
          <thead><tr>{COLS.map(([label, k]) => { if (!k || !srv) return <th key={label} scope="col">{label}</th>;
            const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
            return <th key={label} scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
              <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label.toLowerCase()}
                onClick={() => filters.set({ sort: on && !desc ? "-" + k : on ? "" : k })}>{label}</button></th>; })}
            <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>
            {rows.map((c) => (
              <tr key={c.name} onClick={rowClick(() => manage && setDialog({ c }))} className={manage ? undefined : "is-static"}>
                <td className="cc-clip" title={c.description || undefined}>{c.name}</td>
                <td>{kindName(c.package)}</td>
                <td className="cc-clip">{settingsText(c.values)}</td>
                <td className="ui-mono cc-break">{Object.entries(c.credentials ?? {}).map(([n, v]) => n + " → " + v).join("; ")}</td>
                <td title={c.last_test_message ?? undefined}>{c.last_test ? <><span className={"cc-pill is-" + (c.last_test_ok ? "active" : "failed")}><span className="cc-pill-dot" />{c.last_test_ok ? "Passed" : "Failed"}</span> {when(c.last_test)}</> : <span className="cc-none">Not tested</span>}</td>
                <td>{c.last_used ? when(c.last_used) : <span className="cc-none">Never</span>}</td>
                <td>{when(c.updated)}{c.updated_by ? " by " + c.updated_by : ""}</td>
                <td className="cc-list-menu"><RowMenu label={"Actions for " + c.name} items={rowMenu(c)} /></td>
              </tr>
            ))}
            {list && !rows.length && <tr className="is-static"><td colSpan={8} className="cc-none">{(srv?.all ?? 0) ? "No connections match." : "No connections yet. Create one so agent steps do not repeat an address and sign-in."}</td></tr>}
            {!list && !error && <tr className="is-static"><td colSpan={8} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
        {list && <Pager total={total} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} />}</div>
      {dialog?.view === "history" && dialog.c && <Dialog open title={"Earlier versions of " + dialog.c.name} width={760} onClose={() => setDialog(null)} footer={<Button kind="plain" onClick={() => setDialog(null)}>Close</Button>}>
        <VersionHistory load={() => api.connectionHistory(dialog.c!.name)} restore={(v) => api.restoreConnection(dialog.c!.name, v.id)} show={(v) => settingsText((v as SavedConnection | null)?.values)}
          onRestored={() => { onNotice("Restored the connection " + dialog.c!.name + "."); setDialog(null); load(); }} />
      </Dialog>}
      {dialog && dialog.view !== "history" && <ConnectionForm key={dialog.c?.name ?? "new"} api={api} c={dialog.c} kinds={kinds} onClose={() => setDialog(null)} onSaved={(t) => { onNotice(t); setDialog(null); load(); }} />}
      </>}
    </section>
  );
}

/** A connection's settings as one line; headers as name: value (CN4: never [object Object]). */
export function settingsText(values?: Record<string, unknown> | null) {
  return Object.entries(values ?? {}).map(([n, v]) => n === "headers" && v && typeof v === "object"
    ? "headers: " + Object.entries(v as Record<string, unknown>).map(([h, x]) => h + "=" + String(x)).join(", ")
    : n + ": " + (v && typeof v === "object" ? JSON.stringify(v) : String(v))).join("; ");
}

/** CN4/CN5: a header row: its name, and a plain value or a vault reference. */
export type HeaderRow = { name: string; value: string; vault: boolean };

/** The header rows of a saved connection: plain ones from its values, vault ones from its references (headers.Name). */
export function headerRows(c: SavedConnection | null): HeaderRow[] {
  const plain = c?.values?.headers && typeof c.values.headers === "object" ? Object.entries(c.values.headers as Record<string, unknown>).map(([name, v]) => ({ name, value: String(v), vault: false })) : [];
  const secret = Object.entries(c?.credentials ?? {}).filter(([n]) => n.startsWith("headers.")).map(([n, v]) => ({ name: n.slice(8), value: v, vault: true }));
  return [...plain, ...secret];
}

/** The header rows back as the connection keeps them: plain values and vault references. */
export function headersOut(rows: HeaderRow[]) {
  const headers: Record<string, string> = {}, credentials: Record<string, string> = {};
  for (const r of rows) { const n = r.name.trim(), v = r.value.trim(); if (!n || !v) continue; if (r.vault) credentials["headers." + n] = v; else headers[n] = v; }
  return { headers, credentials };
}

export function HeadersEditor({ rows, onChange }: { rows: HeaderRow[]; onChange: (r: HeaderRow[]) => void }) {
  const put = (i: number, patch: Partial<HeaderRow>) => onChange(rows.map((r, j) => j === i ? { ...r, ...patch } : r));
  return <fieldset className="cc-guard-models" aria-label="Headers"><legend>Headers</legend>
    {rows.map((r, i) => <div key={i} className="cc-inline">
      <TextInput aria-label={"Header " + (i + 1) + " name"} placeholder="X-Api-Key" value={r.name} onChange={(e) => put(i, { name: e.target.value })} />
      <TextInput aria-label={"Header " + (i + 1) + " value"} placeholder={r.vault ? "vault folder/credential/attribute" : "value"} value={r.value} onChange={(e) => put(i, { value: e.target.value })} />
      <label className="st-check-line"><input type="checkbox" checked={r.vault} onChange={(e) => put(i, { vault: e.target.checked, value: "" })} /> From the vault</label>
      <Button kind="plain" onClick={() => onChange(rows.filter((_, j) => j !== i))}>Remove</Button>
    </div>)}
    {!rows.length && <p className="cc-none">No headers.</p>}
    <Button kind="secondary" onClick={() => onChange([...rows, { name: "", value: "", vault: false }])}>Add header</Button>
  </fieldset>;
}

/** A connection: its toolkit's inputs, settings as values and secrets as vault references; empty ones are set on each step. */
function ConnectionForm({ api, c, kinds, onClose, onSaved }: { api: CrApi; c: SavedConnection | null; kinds: ConnectionKind[]; onClose: () => void; onSaved: (t: string) => void }) {
  const [name, setName] = useState(c?.name ?? "");
  const [description, setDescription] = useState(c?.description ?? "");
  const [pkg, setPkg] = useState(c?.package ?? kinds[0]?.package ?? "");
  const k = kinds.find((x) => x.package === pkg);
  // CN4: settings as text, except headers (rows below)
  const [v, setV] = useState<Record<string, string>>(() => Object.fromEntries([...Object.entries(c?.values ?? {}).filter(([n]) => n !== "headers").map(([n, x]) => [n, String(x)]),
    ...Object.entries(c?.credentials ?? {}).filter(([n]) => !n.startsWith("headers."))]));
  const [headers, setHeaders] = useState<HeaderRow[]>(() => headerRows(c));
  const [error, setError] = useState<string | null>(null);
  const [tested, setTested] = useState<ConnectionTest | null>(null);
  const [confirm, setConfirm] = useState(false);
  // A1: the sign-in that renews the access token, kept with sign_in_ names next to the toolkit's own settings
  const [signIn, setSignIn] = useState<SignInBags>(() => ({
    values: Object.fromEntries(Object.entries(c?.values ?? {}).filter(([n]) => n.startsWith("sign_in_"))),
    credentials: Object.fromEntries(Object.entries(c?.credentials ?? {}).filter(([n]) => n.startsWith("sign_in_"))) }));
  const takesHeaders = !!k?.inputs.some((i) => i.name === "headers");
  const body = () => {
    const values: Record<string, unknown> = {}, credentials: Record<string, string> = {};
    for (const i of k?.inputs ?? []) { if (i.name === "headers") continue; const x = (v[i.name] ?? "").trim(); if (x) (i.credential ? credentials : values)[i.name] = x; }
    if (takesHeaders) { const h = headersOut(headers); if (Object.keys(h.headers).length) values.headers = h.headers; Object.assign(credentials, h.credentials); }
    if (k?.sign_in) { for (const [n, x] of Object.entries(signIn.values)) values[n] = String(x); Object.assign(credentials, signIn.credentials); }
    return { package: pkg, description: description.trim(), values, credentials };
  };
  const save = () => (c ? api.saveConnection(name.trim(), body()) : api.createConnection(name.trim(), body()))
    .then(() => onSaved("Saved the connection " + name.trim() + "."), (e) => setError(message(e)));
  const test = () => api.testConnection(null, { name: name.trim(), ...body() }).then((r) => { setTested(r); setError(null); }, (e) => setError(message(e)));
  return (
    <Dialog open title={c ? "Connection " + c.name : "Create connection"} width={680} onClose={onClose} footer={<>
      {c && <Button kind="danger" onClick={() => setConfirm(true)}>Delete</Button>}
      <Button kind="secondary" disabled={!pkg} onClick={test}>Test</Button>
      <span className="st-bar-fill" /><Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!name.trim() || !pkg} onClick={save}>{c ? "Save changes" : "Create connection"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {tested && <div className={tested.ok ? "st-note" : "st-alert"} role="status"><strong>{tested.ok ? "Test passed" : "Test failed"}:</strong> {tested.message}
        {tested.checks.length > 1 && <ul>{tested.checks.map((x, i) => <li key={i}>{x.ok ? "✓" : "✗"} {x.message}</li>)}</ul>}</div>}
      {confirm && <div className="st-alert" role="alert"><span>Delete {c!.name}?<UsedByLine noun="connection" load={() => api.connectionUsedBy(c!.name)} /></span>
        <Button kind="danger" onClick={() => api.deleteConnection(c!.name).then(() => onSaved("Deleted the connection " + c!.name + "."), (e) => setError(message(e)))}>Delete</Button>
        <Button kind="plain" onClick={() => setConfirm(false)}>Cancel</Button></div>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={name} disabled={!!c} placeholder="ServiceNow production" onChange={(e) => setName(e.target.value)} />}</Field>
        <Field label="Toolkit">{(id) => <Select id={id} value={pkg} disabled={!!c} onChange={(e) => setPkg(e.target.value)} options={kinds.map((x) => ({ value: x.package, label: x.name }))} />}</Field>
      </div>
      <Field label="Description (what it is for)">{(id) => <TextInput id={id} value={description} onChange={(e) => setDescription(e.target.value)} />}</Field>
      <h3 className="cc-log-title">Settings and sign-in</h3>
      {k ? <div className="cc-grid2">{k.inputs.filter((i) => i.name !== "headers").map((i) => <Field key={i.name} label={enumWord(i.name) + (i.credential ? " (vault reference)" : "")}>{(id) =>
        <TextInput id={id} value={v[i.name] ?? ""} placeholder={i.credential ? "vault folder/credential/attribute" : i.description ?? ""} title={i.description} onChange={(e) => setV({ ...v, [i.name]: e.target.value })} />}</Field>)}</div>
        : <p className="st-muted">No toolkit takes a connection.</p>}
      {takesHeaders && <HeadersEditor rows={headers} onChange={setHeaders} />}
      {k?.sign_in && <><h3 className="cc-log-title">Sign-in that renews itself</h3>
        <SignInFields bags={signIn} onChange={setSignIn} />
        <p className="cc-list-hint">With a sign-in, leave Access token empty: the runner gets the token when a step needs it and renews it before it runs out.</p></>}
      <p className="cc-list-hint">Leave a setting empty to set it on each step instead. Secrets are read from the vault when the agent runs, as the person it runs as.</p>
    </Dialog>
  );
}
