import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, CrUser, EnvironmentLock, LockEntry } from "../api/cr";
import { Button, Dialog, Field, HelpButton, Select, TextInput, type HelpTopic, PageError } from "../components";
import { RefreshButton, when } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";

/**
 * Run > Environment locks (gap G33): the named locks runs hold now, so two
 * runners never use the same single-user system together. Agents take and give back locks with the Environment locks
 * toolkit; a lock goes with its run when the run ends. Administrators (Release environment locks) can give one back by
 * hand, asked first and audited.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

const HELP: HelpTopic = { title: "Environment locks", about: "Named locks that one agent run holds at a time, so two runners never use the same "
  + "single-user system together, such as one SAP login or one shared mailbox. Agents take them with the Environment locks toolkit (Acquire lock).",
  items: [
    { name: "Lock", text: "The lock's name, as the agent gave it. Names are compared without case." },
    { name: "Held by", text: "The run holding the lock, the agent it runs and the person it runs for." },
    { name: "Runner", text: "The runner machine the run is on." },
    { name: "Since", text: "When the run took the lock." },
    { name: "Lease until", text: "After this time another run may take the lock. Marked when it has passed. The agent renews it by taking the lock again." },
    { name: "Release", text: "Give the lock back by hand, for example when a run is stuck. The run that held it is not stopped. "
      + "It needs the Release environment locks permission (administrators), and it is written to the audit trail." },
    { name: "Waiting", text: "Runs asking for the lock while another run holds it. Hover to see which runs and since when." },
    { name: "State", text: "The holder run's state. Likely left behind: its run is no longer running or its lease has passed; it is given back by itself shortly." },
    { name: "All locks", text: "Every lock defined or used before, held or free, with its last holder. A definition sets how many runs may hold the lock at once, "
      + "the lease when the agent gives none, and how long a run waits for it." },
    { name: "When locks are given back", text: "By the agent's Release lock step, when the agent that took it ends, and when its run ends however it ends "
      + "(succeeded, failed, stopped, or its runner stopped reporting)." },
  ] };

export function EnvironmentLocks({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<EnvironmentLock[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState("");
  const [ask, setAsk] = useState<EnvironmentLock | null>(null);   // a lock to release, asked first
  const manage = user.permissions.includes("locks.manage");
  const [tab, setTab] = useState<"held" | "all">("held");
  // run review R28: several locks given back together, with one reason
  const [picked, setPicked] = useState<Set<string>>(new Set());
  const [bulkAsk, setBulkAsk] = useState(false);
  const [reason, setReason] = useState("");
  const [readAt, setReadAt] = useState<Date | null>(null);
  const load = useCallback(async () => {
    try { setList(await api.environmentLocks()); setError(null); setReadAt(new Date()); } catch (e) { setError(message(e)); }
  }, [api]);
  useEffect(() => { load(); }, [load]);
  // run review R25: locks come and go with runs, so the list reads itself again every 15 seconds (not while asking to release)
  useEffect(() => { const t = setInterval(() => { if (!ask && !bulkAsk && tab === "held" && document.visibilityState !== "hidden") load(); }, 15_000); return () => clearInterval(t); }, [load, ask, bulkAsk, tab]);
  const shown = useMemo(() => (list ?? []).filter((l) => !q.trim()
    || [l.name, l.run_id, l.bot_path, l.held_by, l.device_name, l.comment].join(" ").toLowerCase().includes(q.trim().toLowerCase())), [list, q]);
  const [oneReason, setOneReason] = useState("");
  const release = (l: EnvironmentLock) => api.releaseEnvironmentLock(l.name, oneReason.trim())
    .then(() => { onNotice("Released the lock " + l.name + "."); setAsk(null); setOneReason(""); load(); }, (e) => { setAsk(null); setError(message(e)); });
  const cols = manage ? 11 : 9;
  const releaseMany = () => api.releaseLocks([...picked], reason.trim())
    .then((r) => { onNotice("Gave back " + r.released + " lock" + (r.released === 1 ? "" : "s") + "."); setPicked(new Set()); setBulkAsk(false); setReason(""); load(); }, (e) => setError(message(e)));

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-locks-title">
      <header className="cc-list-head">
        <PageTitle id="cc-locks-title" name="Environment locks" />
        <HelpButton topic={HELP} /><PageIntro k="page:locks" />
        {list && <span className="cc-list-count" title="The list refreshes every 15 seconds">{list.length} held{readAt ? " · read " + readAt.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" }) : ""}</span>}
        <span className="ov-fill" />
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="ov-tabs cc-list-tabs" role="tablist" aria-label="Locks">
        <button type="button" role="tab" className="ov-tab" aria-selected={tab === "held"} onClick={() => setTab("held")}>Held now</button>
        <button type="button" role="tab" className="ov-tab" aria-selected={tab === "all"} onClick={() => setTab("all")}>All locks</button>
      </div>
      {tab === "all" && <LockCatalogue api={api} manage={manage} onNotice={onNotice} />}
      {tab === "held" && <>
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search locks" placeholder="Search locks" value={q} onChange={(e) => setQ(e.target.value)} /></span>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools">
          {manage && picked.size > 0 && <Button kind="secondary" onClick={() => setBulkAsk(true)}>Give back {picked.size}</Button>}
          <RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {ask && <div className="cc-list-bulk" role="alert"><span>Release the lock {ask.name}? Run {ask.run_id} keeps running, and another run may take the lock at once.</span>
          <TextInput aria-label="Why the lock is released" placeholder="Why (kept in the audit trail)" value={oneReason} onChange={(e) => setOneReason(e.target.value)} />
          <Button kind="danger" disabled={!oneReason.trim()} onClick={() => release(ask)}>Release</Button><Button kind="plain" onClick={() => setAsk(null)}>Cancel</Button></div>}
        {bulkAsk && <div className="cc-list-bulk" role="alert"><span>Give back {picked.size} lock{picked.size === 1 ? "" : "s"}? Their runs keep running.</span>
          <TextInput aria-label="Why the locks are given back" placeholder="Why (kept in the audit trail)" value={reason} onChange={(e) => setReason(e.target.value)} />
          <Button kind="danger" disabled={!reason.trim()} onClick={releaseMany}>Give back</Button><Button kind="plain" onClick={() => setBulkAsk(false)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Environment locks list">
            <thead><tr>{manage && <th scope="col" className="cc-check"><span className="st-sr">Select</span></th>}
              <th scope="col">Lock</th><th scope="col">Held by</th><th scope="col">Agent</th><th scope="col">State</th><th scope="col">Runner</th><th scope="col">Since</th><th scope="col">Lease until</th>
              <th scope="col" className="cc-num">Waiting</th><th scope="col">Comment</th>
              {manage && <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th>}</tr></thead>
            <tbody>
              {shown.map((l) => (
                <tr key={l.name + (l.place ?? "")} className="is-static">
                  {manage && <td className="cc-check"><input type="checkbox" aria-label={"Select " + l.name} checked={picked.has(l.name)}
                    onChange={(e) => { const n = new Set(picked); if (e.target.checked) n.add(l.name); else n.delete(l.name); setPicked(n); }} /></td>}
                  <td className="cc-clip">{l.name}{l.place ? " (place " + l.place + ")" : ""}</td>
                  {/* run review R27: the holder run is a link */}
                  <td className="cc-clip"><a className="st-link" href={"#/activity?run=" + encodeURIComponent(l.run_id)}>Run {l.run_id}{l.held_by ? " for " + l.held_by : ""}</a></td>
                  <td className="cc-clip" title={l.bot_path || undefined}>{l.bot_path ? l.bot_path.split("/").pop()!.replace(/\.(flow|process)\.json$/, "") : ""}</td>
                  <td>{l.orphaned ? <span className="cc-pill is-failed" title="Its run is no longer running or its lease passed; it is given back by itself shortly"><span className="cc-pill-dot" />Likely left behind</span>
                    : <span className="cc-pill is-active"><span className="cc-pill-dot" />{l.run_status === "running" ? "Running" : l.run_status ?? ""}</span>}</td>
                  <td>{l.device_name ?? ""}</td>
                  <td>{when(l.acquired)}</td>
                  <td>{when(l.expires)}{l.expired ? " (passed)" : ""}</td>
                  <td className="cc-num" title={(l.waiters ?? []).map((w) => "Run " + w.run_id + (w.device_name ? " on " + w.device_name : "") + " since " + when(w.since)).join("\n") || undefined}>{l.waiting ?? 0}</td>
                  <td className="cc-clip" title={l.comment || undefined}>{l.comment ?? ""}</td>
                  {manage && <td className="cc-list-menu"><Button kind="secondary" aria-label={"Release " + l.name} onClick={() => setAsk(l)}>Release</Button></td>}
                </tr>
              ))}
              {list && !shown.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{list.length ? "No locks match." : "No locks are held now."}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {list && <div className="cc-list-pager"><span>{shown.length} of {list.length}</span></div>}
      </div>
      </>}
    </section>
  );
}

/** Run review R28/R29: every lock defined or used before, held or free, its definition and its last holder. */
function LockCatalogue({ api, manage, onNotice }: { api: CrApi; manage: boolean; onNotice: (t: string) => void }) {
  const [rows, setRows] = useState<LockEntry[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState("");
  const [state, setState] = useState("");
  const [editing, setEditing] = useState<LockEntry | "new" | null>(null);
  const load = useCallback(() => api.lockCatalogue({ ...(q.trim() ? { q: q.trim() } : {}), ...(state ? { state } : {}) }).then((r) => { setRows(r); setError(null); }, (e) => setError(message(e))), [api, q, state]);
  useEffect(() => { const t = setTimeout(load, q ? 250 : 0); return () => clearTimeout(t); }, [load, q]);
  return <>
    {error && <PageError text={error} />}
    <div className="cc-list-tools">
      <div className="cc-list-filters" role="group" aria-label="Filters">
        <span className="cc-list-search"><TextInput type="search" aria-label="Search all locks" placeholder="Search locks" value={q} onChange={(e) => setQ(e.target.value)} /></span>
        <Select aria-label="State" value={state} onChange={(e) => setState(e.target.value)}
          options={[{ value: "", label: "State: Any" }, { value: "held", label: "State: Held" }, { value: "free", label: "State: Free" }, { value: "waiting", label: "State: Runs waiting" }]} />
      </div>
      <div className="cc-list-right" role="toolbar" aria-label="Catalogue tools">
        {manage && <Button kind="secondary" onClick={() => setEditing("new")}>Define a lock</Button>}
        <RefreshButton onClick={load} /></div>
    </div>
    <div className="cc-list-panel"><div className="cc-list-scroll">
      <table className="cc-list-table" aria-label="All locks">
        <thead><tr><th scope="col">Lock</th><th scope="col" className="cc-num">Held</th><th scope="col" className="cc-num">Waiting</th><th scope="col">Runs at once</th>
          <th scope="col">Default lease</th><th scope="col">Wait limit</th><th scope="col">Last holder</th>{manage && <th scope="col"><span className="st-sr">Actions</span></th>}</tr></thead>
        <tbody>
          {(rows ?? []).map((l) => <tr key={l.name} className="is-static">
            <td className="cc-clip" title={l.description ?? undefined}>{l.name}{l.defined ? "" : <span className="cc-none"> · not defined</span>}</td>
            <td className="cc-num">{l.held}</td><td className="cc-num">{l.waiting}</td>
            <td>{l.capacity}</td>
            <td>{l.default_lease ? secs(l.default_lease) : "1 h"}</td>
            <td>{l.wait_limit ? secs(l.wait_limit) : "No limit"}</td>
            <td className="cc-clip" title={l.last_comment ?? undefined}>{l.last_run ? <><a className="st-link" href={"#/activity?run=" + encodeURIComponent(l.last_run)}>Run {l.last_run}</a>{l.last_released ? ", given back " + when(l.last_released) : ""}</> : ""}</td>
            {manage && <td className="cc-actions"><Button kind="plain" onClick={() => setEditing(l)}>{l.defined ? "Change" : "Define"}</Button>
              {l.defined && <Button kind="plain" onClick={() => { if (confirm("Remove the definition of " + l.name + "? It works as an ordinary lock again.")) api.undefineLock(l.name).then(() => { onNotice("Removed the definition of " + l.name + "."); load(); }, (e) => setError(message(e))); }}>Remove definition</Button>}</td>}
          </tr>)}
          {rows && !rows.length && <tr className="is-static"><td colSpan={manage ? 8 : 7} className="cc-none">No locks match.</td></tr>}
          {!rows && !error && <tr className="is-static"><td colSpan={manage ? 8 : 7} className="cc-none" role="status">Loading…</td></tr>}
        </tbody>
      </table>
    </div></div>
    {editing && <DefineLock lock={editing === "new" ? null : editing} onClose={() => setEditing(null)}
      onSave={(b) => api.defineLock(b).then(() => { onNotice("Saved the lock " + b.name + "."); setEditing(null); load(); })} />}
  </>;
}

const secs = (n: number) => n % 3600 === 0 ? n / 3600 + " h" : n % 60 === 0 ? n / 60 + " min" : n + " s";

function DefineLock({ lock, onClose, onSave }: { lock: LockEntry | null; onClose: () => void;
  onSave: (b: { name: string; description?: string; capacity?: number | null; default_lease?: number | null; wait_limit?: number | null }) => Promise<void> }) {
  const [v, setV] = useState({ name: lock?.name ?? "", description: lock?.description ?? "", capacity: String(lock?.capacity ?? 1),
    lease: lock?.default_lease ? String(lock.default_lease / 60) : "", wait: lock?.wait_limit ? String(lock.wait_limit / 60) : "" });
  const [error, setError] = useState<string | null>(null);
  const save = () => onSave({ name: v.name.trim(), description: v.description.trim() || undefined, capacity: Number(v.capacity) || 1,
    default_lease: v.lease ? Math.round(Number(v.lease) * 60) : null, wait_limit: v.wait ? Math.round(Number(v.wait) * 60) : null }).catch((e) => setError(message(e)));
  return <Dialog open title={lock ? "Lock " + lock.name : "Define a lock"} width={560} onClose={onClose}
    footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!v.name.trim()} onClick={save}>Save</Button></>}>
    {error && <p className="st-alert" role="alert">{error}</p>}
    <div className="cc-grid2">
      <Field label="Name (as agents give it)">{(id) => <TextInput id={id} value={v.name} disabled={!!lock} maxLength={200} onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
      <Field label="Runs that hold it at once">{(id) => <TextInput id={id} type="number" min={1} max={100} value={v.capacity} onChange={(e) => setV({ ...v, capacity: e.target.value })} />}</Field>
      <Field label="Lease when the agent gives none (minutes)">{(id) => <TextInput id={id} type="number" min={1} value={v.lease} placeholder="60" onChange={(e) => setV({ ...v, lease: e.target.value })} />}</Field>
      <Field label="A run waits at most (minutes)">{(id) => <TextInput id={id} type="number" min={1} value={v.wait} placeholder="No limit" onChange={(e) => setV({ ...v, wait: e.target.value })} />}</Field>
    </div>
    <Field label="Description">{(id) => <TextInput id={id} value={v.description} maxLength={500} onChange={(e) => setV({ ...v, description: e.target.value })} />}</Field>
    <p className="st-muted">With more than one run at once, each run takes a place of the lock. How many runs hold it changes only while no run holds it.</p>
  </Dialog>;
}
