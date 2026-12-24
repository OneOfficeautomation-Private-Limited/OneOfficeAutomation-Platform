import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, CrUser, Runner, RunnerFile, RunnerPool } from "../api/cr";
import { Button, ChoiceFilter, Dialog, Field, HelpButton, PrincipalPicker, principalDirectory, Select, choiceText, choicesOf, choiceParam, TextArea, TextInput, usePersistent, type HelpTopic, PageError,
  FilterSummary, GroupBy, Pager, addressQuery, chipsOf, groupChoice, groupedRows, setAddressKeys, useFolded, useListState, useRowsPerPage, type GroupChoice } from "../components";
import { RefreshButton, RowMenu, rowClick, when } from "./ListParts";
import { modulePart } from "../modules/pages";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { csvCell } from "../components/csv";

/** Auto-scaling a pool, when the runner-management module is installed. */
/** Who registered a runner; "self:<name>" is a person who connected their own computer (My devices, round 3 item 9 B3). */
const byWhom = (by: string) => by.startsWith("self:") ? by.slice(5) + " (own computer)" : by;
const PoolScalingDialog = modulePart<{ api: CrApi; pool: RunnerPool; onClose: () => void; onSaved: (t: string) => void }>("pool-scaling");

/**
 * Run > Runners (reviewed 30 Oct 2026): two tabs, Runners and Runner pools. Runners: search in a chosen field, filters,
 * a column chooser, and for the selected runners: update settings (with CPU and memory limits), update the runner
 * program, maintenance (no new work; runs finish or are stopped), disable or enable, delete, export. A
 * runner's details open from its row, with its nickname and description, CPU and memory use, and its logs and a
 * screen picture on request. Pools: runners that share work, with owners and users (roles). Refreshes every 15 s.
 * Review round 2 (31 Oct 2026): the columns shown at first are the essentials (status, name, pool, type, users) and what an
 * operator watches (running, CPU, version, last seen), so the list fits the screen; the rest are in Columns. A pool is
 * one line (its runners counted, named on hover) with a menu.
 */
type Tab = "runners" | "pools";
type Col = { key: string; label: string; cell: (d: Runner, pools: RunnerPool[]) => string };

const STATUS: Record<string, string> = { online: "Online", busy: "Busy", maintenance: "Maintenance", offline: "Offline", disabled: "Disabled" };
/** The status shown: disabled, maintenance, offline, busy (above a CPU or memory limit) or online. */
const stateOf = (d: Runner) => d.status === "disabled" ? "disabled" : d.maintenance ? "maintenance" : d.status === "offline" ? "offline" : d.over_limit ? "busy" : "online";
/** Run review R16: runners counted by the state each row shows (in maintenance or over its limits is not available). */
const states = (runners: Runner[], ids?: string[]) => { const c: Record<string, number> = {}; for (const d of runners) if (!ids || ids.includes(d.id)) c[stateOf(d)] = (c[stateOf(d)] ?? 0) + 1; return c; };
const stateLine = (c: Record<string, number>) => ["busy", "maintenance", "offline", "disabled"].filter((k) => c[k]).map((k) => c[k] + " " + STATUS[k].toLowerCase()).join(", ");
const pct = (v?: number | null) => v == null ? "" : v + "%";
const TYPE: Record<string, string> = { single_user: "Single-user", multi_user: "Multi-user", serverless: "Serverless (in One CommandCenter)" };
const SCREEN: Record<string, string> = { unlocked: "Unlocked", locked: "Locked", no_desktop: "No desktop (service)" };
const AFTER_RUN: Record<string, string> = { nothing: "Leave the screen as it is", lock: "Lock the screen", sign_out: "Sign out" };
const LOG_LEVELS = ["error", "warning", "info", "debug"];
function ago(t?: string | null) {
  if (!t) return "";
  const s = Math.max(0, Math.round((Date.now() - new Date(t).getTime()) / 1000));
  return s < 60 ? "just now" : s < 3600 ? Math.floor(s / 60) + " min ago" : s < 86_400 ? Math.floor(s / 3600) + " h ago" : Math.floor(s / 86_400) + " days ago";
}
const poolsOf = (d: Runner, pools: RunnerPool[]) => pools.filter((p) => p.devices.includes(d.id)).map((p) => p.name).join(", ");
const program = (d: Runner) => d.up_to_date === undefined ? "" : d.up_to_date ? "Up to date" : d.update_requested ? "Updating" : "Update available";

const COLS: Col[] = [
  { key: "status", label: "Status", cell: (d) => STATUS[stateOf(d)] },
  { key: "name", label: "Runner", cell: (d) => d.name },
  { key: "pools", label: "Runner pools", cell: poolsOf },
  { key: "type", label: "Runner type", cell: (d) => TYPE[d.device_type ?? "multi_user"] ?? d.device_type ?? "" },
  { key: "users", label: "Default users", cell: (d) => (d.default_users ?? []).join(", ") },
  { key: "running", label: "Running", cell: (d) => String(d.running ?? 0) },
  { key: "cpu", label: "CPU", cell: (d) => pct(d.cpu_pct) },
  { key: "version", label: "Runner version", cell: (d) => (d.agent_version ?? "") + (d.version_status && d.version_status !== "ok" ? " (newer than One CommandCenter)" : "")
    + (d.up_to_date === false ? (d.update_requested ? " · updating" : " · update available") : "") },
  { key: "seen", label: "Last seen", cell: (d) => ago(d.last_seen) },
  { key: "nickname", label: "Nickname", cell: (d) => d.nickname ?? "" },
  { key: "os", label: "Platform", cell: (d) => d.os ?? "" },
  { key: "lifespan", label: "Lifespan", cell: (d) => d.lifespan === "temporary" ? "Temporary" : "Persistent" },
  { key: "log", label: "Log level", cell: (d) => d.log_level ?? "info" },
  { key: "screen", label: "Screen", cell: (d) => SCREEN[d.session_state ?? ""] ?? "" },
  { key: "after", label: "After a run", cell: (d) => AFTER_RUN[d.after_run ?? "nothing"] },
  { key: "mem", label: "Memory", cell: (d) => pct(d.mem_pct) },
  { key: "program", label: "Program", cell: program },
  { key: "registered", label: "Registered", cell: (d) => when(d.registered) + (d.registered_by ? " by " + byWhom(d.registered_by) : "") },
];
/** The fields the search box can look in. */
const SEARCH_IN: [string, string][] = [["name", "Runner name"], ["nickname", "Nickname"], ["os", "Platform"], ["users", "Default users"], ["type", "Runner type"], ["lifespan", "Lifespan"], ["pools", "Runner pools"]];
/** The list in the address (Phase 3.1): #/devices?tab=pools, or #/devices?searchIn=os&q=…&status=online&pool=<id>&group=pool&page=2. */
const LIST_KEYS = ["tab", "searchIn", "q", "status", "pool", "group", "page", "sort"] as const;
/** Run review R22: the columns the server sorts by. */
const SORTS: Record<string, string> = { status: "status", name: "name", running: "running", cpu: "cpu", version: "version", seen: "seen" };
/** Group by, one line each (Phase 3.1); a runner in several pools is grouped under all their names. */
const runnerGroups = (pools: RunnerPool[]): GroupChoice<Runner>[] => [
  { key: "status", label: "Status", value: (d) => STATUS[stateOf(d)] },
  { key: "pool", label: "Pool", value: (d) => poolsOf(d, pools) },
  { key: "type", label: "Type", value: (d) => TYPE[d.device_type ?? "multi_user"] ?? d.device_type },
];
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

const HELP: HelpTopic = { title: "Runner machines", about: "Machines running the OneRunner, and runner pools that share work between them. "
  + "A runner is online when it checked in during the last minute; the list refreshes every 15 seconds. "
  + "Click a runner to see its details, health, logs and screen.",
  items: [
    { name: "Create runner", text: "Creates a one-time key, valid for 24 hours, and shows the command to run on the new runner machine. "
      + "Tick Temporary runner for VDI or pooled desktops; they are removed by themselves after a time without contact. "
      + "It needs the Manage runners permission." },
    { name: "Search in", text: "Choose the field the search box looks in, such as the runner name, nickname, platform or default users." },
    { name: "Status, Pool", text: "Show only runners that are online, busy, in maintenance, offline or disabled, or only the runners of one pool. "
      + "The line above the list names each filter in use: × takes one off, Clear all shows every runner again. The address keeps them, so a link opens the same list." },
    { name: "Group by", text: "Puts the runners under a heading per status, pool or type, with a count; click a heading to fold it." },
    { name: "Columns", text: "Choose which columns the list shows, such as memory, platform or log level; your choice is kept for next time." },
    { name: "Update settings", text: "For the selected runners: the log level, runner type, what happens to the screen after an unattended run, "
      + "and the CPU and memory use above which they take no new work. Only what you choose changes." },
    { name: "Maintenance", text: "The selected runners take no new work until maintenance ends; "
      + "runs going on now finish or are stopped after their current step. Pools send new runs to their other runners." },
    { name: "Update program", text: "Asks the runners to update the OneRunner program; each updates when it is idle." },
    { name: "Disable, Enable, Delete", text: "A disabled runner gets no work. A deleted runner must be registered again; "
      + "runners with work waiting or running, or used by a schedule or trigger, are kept." },
    { name: "Runner pools", text: "Runners that share work: a run sent to a pool goes to its least busy online runner. Owners may change the pool; "
      + "Users are the roles that may send runs to it. Select runners and use Make a pool, or New runner pool." },
    { name: "Actions (⋯)", text: "A runner's own menu: open it, update its settings, put it in or out of maintenance, update its program, "
      + "disable it or delete it." },
  ] };

export function Devices({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [stored, setStored] = usePersistent<Tab>("devices.tab", "runners");
  // v2: the shorter first choice of review round 2 (earlier choices kept under the old key are not carried over)
  const [hidden, setHidden] = usePersistent<string[]>("devices.hidden.v2", ["nickname", "os", "lifespan", "log", "screen", "after", "mem", "program", "registered"]);
  const [runners, setRunners] = useState<Runner[] | null>(null);
  const [pools, setPools] = useState<RunnerPool[]>([]);
  const [error, setError] = useState<string | null>(null);
  // the tab used last, unless the address names the list: then its tab, Runners when none is named
  // (#/devices?status=online shows the runners for everyone; the default tab is not written)
  const list = useListState({ page: "devices", keys: LIST_KEYS, defaults: { tab: "runners", searchIn: "name" }, text: ["q"],
    initial: { tab: LIST_KEYS.some((k) => addressQuery().has(k)) ? "runners" : stored } });
  const f = list.values;
  const tab: Tab = f.tab === "pools" ? "pools" : "runners";
  const setTab = (t: Tab) => list.set({ tab: t });
  useEffect(() => { if (tab !== stored) setStored(tab); }, [tab]);   // eslint-disable-line react-hooks/exhaustive-deps -- the tab is remembered for next time
  const searchIn = SEARCH_IN.some(([k]) => k === f.searchIn) ? f.searchIn : "name";
  const [size, setSize] = useRowsPerPage("devices", 50);
  const [selected, setSelected] = useState<string[]>([]);
  const [dialog, setDialog] = useState<null | { kind: "columns" | "register" | "settings" | "delete" | "maintenance" } | { kind: "details"; id: string } | { kind: "pool"; pool: RunnerPool | null; members?: string[] }>(() => {
    const id = addressQuery().get("runner");   // #/devices?runner=<id> opens that runner
    return id ? { kind: "details", id } : null;
  });
  const groups = useMemo(() => runnerGroups(pools), [pools]);
  const group = groupChoice(groups, f.group);
  const [folded, fold] = useFolded(f.group);
  const can = (p: string) => user.permissions.includes(p);
  const manage = can("devices.manage");
  const [scaling, setScaling] = useState<RunnerPool | null>(null);   // a pool's auto-scaling (G52)

  // run review R22: the list is searched, filtered, sorted and paged on the server; the header counts come with it
  const [total, setTotal] = useState(0);
  const [counts, setCounts] = useState<Record<string, number>>({});
  const [allCount, setAllCount] = useState(0);
  const params = { searchIn, q: (f.q ?? "").trim(), status: choiceParam(f.status), pool: choiceParam(f.pool), sort: f.sort ?? "", offset: String((list.page - 1) * size), limit: String(size) };
  const paramKey = JSON.stringify(params);
  const load = useCallback(async () => {
    try {
      const [d, p] = await Promise.all([api.devicesPage(JSON.parse(paramKey)), api.pools()]);
      setRunners(d.devices); setTotal(d.total); setCounts(d.counts ?? {}); setAllCount(d.all ?? d.total); setPools(p); setError(null);
      setSelected((s) => s.filter((id) => d.devices.some((x) => x.id === id)));
    } catch (e) { setError(message(e)); }
  }, [api, paramKey]);
  useEffect(() => { const t = setTimeout(load, params.q ? 250 : 0); return () => clearTimeout(t); }, [load]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { setAddressKeys("devices", { runner: null }); }, []);   // the runner named in the address is open; the address then keeps the list
  // run review R21: the list keeps refreshing while a runner's details are open (that runner reads itself again too)
  useEffect(() => { const t = setInterval(() => { if (!dialog || dialog.kind === "details") load(); }, 15_000); return () => clearInterval(t); }, [load, dialog]);
  // every runner, for the pools (their members by name) and the pool dialog's list
  const [allRunners, setAllRunners] = useState<Runner[]>([]);
  useEffect(() => { if (tab === "pools" || dialog?.kind === "pool") api.devices().then(setAllRunners, (e) => setError(message(e))); }, [api, tab, dialog?.kind]);

  const shown = runners ?? [];
  const page = shown;
  const chosen = (runners ?? []).filter((d) => selected.includes(d.id));
  const cols = COLS.filter((c) => !hidden.includes(c.key));
  const setFilter = (k: string, v: string) => list.set({ [k]: v });
  const chips = chipsOf(list, [
    { key: "q", label: "Search", text: (v) => (searchIn === "name" ? "" : (SEARCH_IN.find(([k]) => k === searchIn)?.[1] ?? "") + " has ") + v },
    { key: "status", label: "Status", options: Object.entries(STATUS).map(([value, label]) => ({ value, label })) },
    { key: "pool", label: "Pool", options: pools.map((p) => ({ value: p.id, label: p.name })) },
  ]);

  /** Run review R23: enable or disable the selected runners in one call; disabling asks first when runs wait on them. */
  const setEnabled = async (on: boolean) => {
    const ids = chosen.filter((d) => d.enabled !== on).map((d) => d.id);
    const waiting = chosen.filter((d) => !on && d.enabled).reduce((n, d) => n + (d.queued ?? 0), 0);
    if (!on && waiting > 0 && !confirm("Disable " + ids.length + " runner" + (ids.length === 1 ? "" : "s") + "? " + waiting + " run" + (waiting === 1 ? " waits" : "s wait")
      + " on them and stay" + (waiting === 1 ? "s" : "") + " waiting until they are enabled again (pool runs go to other runners).")) return;
    try {
      const r = await api.setDevicesEnabled(ids, on);
      const bad = r.results.filter((x) => !x.ok);
      onNotice((on ? "Enabled " : "Disabled ") + r.changed + " of " + ids.length + " runner" + (ids.length === 1 ? "" : "s") + "."
        + (bad.length ? " Not changed: " + bad.map((x) => (x.name ?? x.id) + " (" + x.error + ")").join(", ") + "." : ""));
      setSelected([]); load();
    } catch (e) { setError(message(e)); }
  };
  /** One action on each selected runner; counts what worked and shows the first failure. */
  const each = async (what: string, fn: (d: Runner) => Promise<unknown>) => {
    let done = 0, failed: string | null = null;
    for (const d of chosen) { try { await fn(d); done++; } catch (e) { failed ??= d.name + ": " + message(e); } }
    onNotice(what + " " + done + " runner" + (done === 1 ? "" : "s") + ".");
    setError(failed); setSelected([]); load();
  };
  const exportCsv = async () => {
    // every runner that matches, not only this page
    const rows = chosen.length ? chosen : await api.devicesPage({ ...params, offset: "0", limit: "1000" }).then((r) => r.devices, (e) => { setError(message(e)); return [] as Runner[]; });
    const text = [["Runner id", ...COLS.map((c) => c.label)], ...rows.map((d) => [d.id, ...COLS.map((c) => c.cell(d, pools))])].map((l) => l.map(csvCell).join(",")).join("\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    a.download = "runners.csv";
    document.body.appendChild(a); a.click(); a.remove();
    onNotice("Exported " + rows.length + " runner" + (rows.length === 1 ? "" : "s") + ".");
  };

  const all = counts;
  const online = all.online ?? 0;
  /** A row's own actions run on that runner alone (the dialogs act on the selected runners). */
  const only = (d: Runner, next: NonNullable<typeof dialog>) => { setSelected([d.id]); setDialog(next); };
  const rowMenu = (d: Runner) => [
    { key: "open", label: "Open", onSelect: () => setDialog({ kind: "details", id: d.id }) },
    ...(manage ? [
      { key: "settings", label: "Update settings…", onSelect: () => only(d, { kind: "settings" }) },
      d.maintenance ? { key: "endmt", label: "End maintenance", onSelect: () => { api.maintenance([d.id], null).then(() => { onNotice("Ended maintenance on " + d.name + "."); load(); }, (e) => setError(message(e))); } }
        : { key: "mt", label: "Maintenance…", onSelect: () => only(d, { kind: "maintenance" }) },
      { key: "program", label: "Update program", onSelect: () => { api.updateRunnerProgram([d.id]).then(() => { onNotice("Program update asked for on " + d.name + "."); load(); }, (e) => setError(message(e))); } },
      { key: "state", label: d.enabled ? "Disable" : "Enable", onSelect: () => { api.patchDevice(d.id, { enabled: !d.enabled }).then(() => { onNotice((d.enabled ? "Disabled " : "Enabled ") + d.name + "."); load(); }, (e) => setError(message(e))); } },
      { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => only(d, { kind: "delete" }) }] : []),
  ];
  const PILL: Record<string, string> = { online: "active", busy: "pending", maintenance: "pending", offline: "stopped", disabled: "disabled" };
  const cell = (c: (typeof COLS)[number], d: Runner) => c.key === "status" ? <span className={"cc-pill is-" + PILL[stateOf(d)]} title={d.over_limit ?? undefined}><span className="cc-pill-dot" />{c.cell(d, pools)}</span>
    : c.key === "name" ? <strong>{c.cell(d, pools)}</strong> : c.cell(d, pools) || <span className="cc-none">–</span>;
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-dev-title">
      <header className="cc-list-head">
        <PageTitle id="cc-dev-title" name="Runner machines" />
        <HelpButton topic={HELP} /><PageIntro k="page:devices" />
        {runners && <span className="cc-list-count">{allCount} runner{allCount === 1 ? "" : "s"} · {online} of {allCount} available{stateLine(all) ? " (" + stateLine(all) + ")" : ""} · {pools.length} pool{pools.length === 1 ? "" : "s"}</span>}
        <span className="ov-fill" />
        {tab === "runners" && manage && <Button kind="primary" onClick={() => setDialog({ kind: "register" })}>Create runner</Button>}
        {tab === "pools" && can("pools.manage") && <Button kind="primary" onClick={() => setDialog({ kind: "pool", pool: null })}>New runner pool</Button>}
      </header><PageTabs />
      <div className="ov-tabs cc-list-tabs" role="tablist" aria-label="Runner machines">
        {(["runners", "pools"] as const).map((t) => <button key={t} type="button" role="tab" className="ov-tab" aria-selected={tab === t} onClick={() => { setTab(t); setSelected([]); }}>
          {t === "runners" ? "Runners" : "Runner pools"}{runners && <span className="ov-cnt">{t === "runners" ? allCount : pools.length}</span>}</button>)}
      </div>
      {error && <PageError text={error} />}
      {tab === "runners" ? <>
        <div className="cc-list-tools">
          <div className="cc-list-filters" role="group" aria-label="Filters">
            <span className="cc-chip"><Select aria-label="Search in" value={searchIn} onChange={(e) => list.set({ searchIn: e.target.value })} options={SEARCH_IN.map(([value, label]) => ({ value, label }))} /></span>
            <span className="cc-list-search"><TextInput type="search" aria-label="Search runners" placeholder="Search" value={f.q ?? ""} onChange={(e) => setFilter("q", e.target.value)} /></span>
            <ChoiceFilter label="Status" value={choicesOf(f.status)} onChange={(v) => setFilter("status", choiceText(v))} options={Object.entries(STATUS).map(([value, label]) => ({ value, label }))} />
            {pools.length > 0 && <ChoiceFilter label="Pool" value={choicesOf(f.pool)} onChange={(v) => setFilter("pool", choiceText(v))} options={pools.map((p) => ({ value: p.id, label: p.name }))} />}
          </div>
          <div className="cc-list-right" role="toolbar" aria-label="Runners list tools">
            <GroupBy choices={groups} value={group?.key ?? ""} onChange={(g) => list.set({ group: g })} />
            <Button kind="plain" onClick={() => setDialog({ kind: "columns" })}>Columns</Button>
            <Button kind="plain" onClick={exportCsv}>{chosen.length ? "Export selected" : "Export CSV"}</Button>
            <RefreshButton onClick={load} />
          </div>
        </div>
        <div className="cc-list-panel">
          <FilterSummary table="Runners list" shown={total} total={runners ? allCount : null} noun={["runner", "runners"]} chips={chips} onClear={() => list.reset(["tab", "searchIn", "group"])} />
          {chosen.length > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="Runner actions">
            <strong>{chosen.length} selected</strong>
            {manage && <>
              <Button kind="secondary" onClick={() => setDialog({ kind: "settings" })}>Update settings</Button>
              <Button kind="secondary" onClick={() => api.updateRunnerProgram(chosen.map((d) => d.id)).then((r) => { onNotice("Program update asked for on " + (r.requested ?? chosen.length) + " of " + chosen.length + " runner" + (chosen.length === 1 ? "" : "s") + "; each updates when it is idle."); setSelected([]); load(); }, (e) => setError(message(e)))}>Update program</Button>
              <Button kind="secondary" onClick={() => setDialog({ kind: "maintenance" })}>Maintenance</Button>
              {chosen.some((d) => d.maintenance) && <Button kind="secondary" onClick={() => api.maintenance(chosen.filter((d) => d.maintenance).map((d) => d.id), null)
                .then((r) => { onNotice("Ended maintenance on " + r.updated + " runner" + (r.updated === 1 ? "" : "s") + "."); setSelected([]); load(); }, (e) => setError(message(e)))}>End maintenance</Button>}
              {chosen.some((d) => d.enabled) && <Button kind="secondary" onClick={() => setEnabled(false)}>Disable</Button>}
              {chosen.some((d) => !d.enabled) && <Button kind="secondary" onClick={() => setEnabled(true)}>Enable</Button>}
            </>}
            {can("pools.manage") && <Button kind="secondary" onClick={() => setDialog({ kind: "pool", pool: null, members: chosen.map((d) => d.id) })}>Make a pool</Button>}
            {manage && <Button kind="danger" onClick={() => setDialog({ kind: "delete" })}>Delete</Button>}
            <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button>
          </div>}
          <div className="cc-list-scroll">
            <table className="cc-list-table" aria-label="Runners list">
              <thead><tr>
                <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={page.length > 0 && page.every((d) => selected.includes(d.id))}
                  onChange={(e) => setSelected(e.target.checked ? page.map((d) => d.id) : [])} /></th>
                {cols.map((c) => { const k = SORTS[c.key]; if (!k) return <th key={c.key} scope="col">{c.label}</th>;
                  const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
                  return <th key={c.key} scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
                    <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + c.label.toLowerCase()}
                      onClick={() => list.set({ sort: on && !desc ? "-" + k : on ? "" : k, page: "" })}>{c.label}</button></th>; })}
                <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th>
              </tr></thead>
              <tbody>
                {groupedRows({ rows: page, choice: group, folded, onFold: fold, span: cols.length + 2, row: (d) => (
                  <tr key={d.id} className={selected.includes(d.id) ? "is-selected" : ""} onClick={rowClick(() => setDialog({ kind: "details", id: d.id }))}>
                    <td className="cc-check"><input type="checkbox" aria-label={"Select " + d.name} checked={selected.includes(d.id)}
                      onChange={(e) => setSelected(e.target.checked ? [...selected, d.id] : selected.filter((x) => x !== d.id))} /></td>
                    {cols.map((c) => <td key={c.key}>{cell(c, d)}</td>)}
                    <td className="cc-list-menu"><RowMenu label={"Actions for " + d.name} items={rowMenu(d)} /></td>
                  </tr>
                ) })}
                {runners && !shown.length && <tr className="is-static"><td colSpan={cols.length + 2} className="cc-none">{allCount ? "No runners match these filters." : "No runners yet. Add one from My devices > Connect to my computer, or with Create runner."}</td></tr>}
                {!runners && !error && <tr className="is-static"><td colSpan={cols.length + 2} className="cc-none" role="status">Loading…</td></tr>}
              </tbody>
            </table>
          </div>
          {runners && <Pager total={total} page={list.page} size={size} onPage={list.setPage} onSize={setSize} note="refreshes every 15 seconds" />}
        </div>
      </> : <Pools pools={pools} runners={allRunners} canManage={can("pools.manage")} onOpen={(p) => setDialog({ kind: "pool", pool: p })}
        onScaling={manage && PoolScalingDialog ? (p) => setScaling(p) : undefined}
        onRunners={(p) => { setSelected([]); list.set({ tab: "runners", searchIn: "", q: "", status: "", pool: p.id }); }} />}

      {dialog?.kind === "columns" && (
        <Dialog open title="Columns" width={360} onClose={() => setDialog(null)} footer={<Button kind="primary" onClick={() => setDialog(null)}>Done</Button>}>
          <div className="cc-cols" role="group" aria-label="Columns shown">
            {COLS.map((c) => <label key={c.key} className="st-check-line"><input type="checkbox" checked={!hidden.includes(c.key)} disabled={c.key === "name"}
              onChange={(e) => setHidden(e.target.checked ? hidden.filter((k) => k !== c.key) : [...hidden, c.key])} /> {c.label}</label>)}
          </div>
        </Dialog>
      )}
      {dialog?.kind === "register" && <RegisterRunner api={api} onClose={() => setDialog(null)} />}
      {dialog?.kind === "settings" && <RunnerSettings runners={chosen} onClose={() => setDialog(null)}
        onSave={async (changes) => { const r = await api.updateDevices(chosen.map((d) => d.id), changes); onNotice("Updated " + r.updated + " runner" + (r.updated === 1 ? "" : "s") + "."); setDialog(null); setSelected([]); load(); }} />}
      {dialog?.kind === "maintenance" && <Maintenance runners={chosen} onClose={() => setDialog(null)}
        onStart={async (mode) => { const r = await api.maintenance(chosen.map((d) => d.id), mode);
          onNotice("Maintenance on " + r.updated + " runner" + (r.updated === 1 ? "" : "s") + (r.runs_stopped ? "; stopping " + r.runs_stopped + " run" + (r.runs_stopped === 1 ? "" : "s") : "") + ".");
          setDialog(null); setSelected([]); load(); }} />}
      {dialog?.kind === "delete" && (
        <Dialog open title="Delete runners" width={420} onClose={() => setDialog(null)} footer={<>
          <Button kind="plain" onClick={() => setDialog(null)}>Cancel</Button>
          <Button kind="danger" onClick={() => { setDialog(null); each("Deleted", (d) => api.deleteDevice(d.id)); }}>Delete</Button></>}>
          <p>Delete {chosen.map((d) => d.name).join(", ")}? A deleted runner must be registered again before it gets work. Runners with work waiting or running, or used by a schedule or trigger, are kept.</p>
        </Dialog>
      )}
      {dialog?.kind === "details" && <OpenRunner api={api} id={dialog.id} listed={runners?.find((x) => x.id === dialog.id)} pools={pools} manage={manage}
        onClose={() => setDialog(null)} onChanged={(t) => { onNotice(t); load(); }} />}
      {scaling && PoolScalingDialog && <PoolScalingDialog api={api} pool={scaling} onClose={() => setScaling(null)} onSaved={onNotice} />}
      {dialog?.kind === "pool" && <PoolDialog api={api} pool={dialog.pool} members={dialog.members} runners={allRunners} chooseOwners={can("pools.manage")} onClose={() => setDialog(null)} onSaved={(t) => { onNotice(t); setDialog(null); load(); }} />}
    </section>
  );
}

function Pools({ pools, runners, canManage, onOpen, onRunners, onScaling }: { pools: RunnerPool[]; runners: Runner[]; canManage: boolean; onOpen: (p: RunnerPool) => void; onRunners: (p: RunnerPool) => void; onScaling?: (p: RunnerPool) => void }) {
  const nameOf = (id: string) => runners.find((d) => d.id === id)?.name ?? id;
  const mayOpen = (p: RunnerPool) => canManage || !!p.can_manage;
  return (
    <div className="cc-list-panel"><div className="cc-list-scroll">
      <table className="cc-list-table" aria-label="Runner pools list">
        <thead><tr><th scope="col">Pool</th><th scope="col">Description</th><th scope="col">Runners</th><th scope="col">Available</th><th scope="col">Owners</th><th scope="col">Users</th>
          <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
        <tbody>
          {pools.map((p) => (
            <tr key={p.id} onClick={rowClick(() => mayOpen(p) && onOpen(p))} className={mayOpen(p) ? undefined : "is-static"}>
              <td><strong>{p.name}</strong></td><td>{p.description || <span className="cc-none">–</span>}</td>
              <td title={p.devices.map(nameOf).join(", ")}>{p.devices.length} runner{p.devices.length === 1 ? "" : "s"}</td>
              <td>{states(runners, p.devices).online ?? 0} of {p.devices.length}{stateLine(states(runners, p.devices)) ? <span className="cc-none"> · {stateLine(states(runners, p.devices))}</span> : null}</td>
              <td>{(p.owners ?? []).join(", ") || p.created_by || ""}</td><td>{(p.consumers ?? []).join(", ") || "Anyone who may start runs"}</td>
              <td className="cc-list-menu"><RowMenu label={"Actions for " + p.name} items={[...(mayOpen(p) ? [{ key: "open", label: "Open", onSelect: () => onOpen(p) }] : []),
                { key: "runners", label: "Show its runners", onSelect: () => onRunners(p) },
                ...(onScaling ? [{ key: "scaling", label: "Auto-scaling", onSelect: () => onScaling(p) }] : [])]} /></td>
            </tr>
          ))}
          {!pools.length && <tr className="is-static"><td colSpan={7} className="cc-none">No runner pools yet. A pool shares work between runners: a run sent to it goes to its least busy online runner.</td></tr>}
        </tbody>
      </table>
    </div></div>
  );
}

/** A runner's details by topic (General, sessions, logs, program), with its own actions. */
/** Run review R21: the open runner reads itself again every 15 seconds (and when it is not on the page shown). */
function OpenRunner({ api, id, listed, pools, manage, onClose, onChanged }: { api: CrApi; id: string; listed?: Runner; pools: RunnerPool[]; manage: boolean; onClose: () => void; onChanged: (t: string) => void }) {
  const [fresh, setFresh] = useState<Runner | null>(null);
  useEffect(() => {
    let live = true;
    const read = () => Promise.resolve().then(() => api.device(id)).then((r) => { if (live && r?.id) setFresh(r); }, () => { /* the list's copy stays */ });
    read(); const t = setInterval(read, 15_000);
    return () => { live = false; clearInterval(t); };
  }, [api, id]);
  const d = fresh ?? listed;
  return d ? <RunnerDetails api={api} runner={d} pools={pools} manage={manage} onClose={onClose} onChanged={onChanged} /> : null;
}

function RunnerDetails({ api, runner: d, pools, manage, onClose, onChanged }:
  { api: CrApi; runner: Runner; pools: RunnerPool[]; manage: boolean; onClose: () => void; onChanged: (t: string) => void }) {
  const [name, setName] = useState(d.name);
  const [error, setError] = useState<string | null>(null);
  const run = async (fn: () => Promise<unknown>, done: string) => { try { await fn(); setError(null); onChanged(done); } catch (e) { setError(message(e)); } };
  return (
    <Dialog open title={"Runner " + d.name} width={640} onClose={onClose} footer={manage ? <>
      {d.maintenance ? <Button kind="secondary" onClick={() => run(() => api.maintenance([d.id], null), "Ended maintenance on " + d.name + ".")}>End maintenance</Button>
        : <Button kind="secondary" onClick={() => run(() => api.maintenance([d.id], "drain"), d.name + " is in maintenance; its runs finish.")}>Maintenance</Button>}
      <Button kind="secondary" onClick={() => run(() => api.patchDevice(d.id, { enabled: !d.enabled }), (d.enabled ? "Disabled " : "Enabled ") + d.name + ".")}>
        {d.enabled ? "Disable" : "Enable"}</Button>
      {d.up_to_date === false && !d.update_requested && <Button kind="secondary" onClick={() => run(() => api.updateRunnerProgram([d.id]), d.name + " updates its program when it is idle.")}>Update program</Button>}
    </> : null}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <h3 className="cc-log-title">General</h3>
      <dl className="cc-facts">
        <dt>Name</dt><dd>{manage ? <span className="cc-inline">
          <TextInput aria-label="Runner name" value={name} maxLength={120} onChange={(e) => setName(e.target.value)} />
          <Button kind="plain" disabled={!name.trim() || name === d.name} onClick={() => run(() => api.patchDevice(d.id, { name: name.trim() }), "Renamed to " + name.trim() + ".")}>Rename</Button></span> : d.name}</dd>
        <dt>Status</dt><dd className={"cc-status is-" + stateOf(d)}>{STATUS[stateOf(d)]}{d.status !== "disabled" && d.last_seen ? " · last seen " + ago(d.last_seen) : ""}</dd>
        <dt>Runs</dt><dd>{d.running ?? 0} running · {d.queued ?? 0} waiting{d.oldest_queued ? " (oldest since " + ago(d.oldest_queued) + ")" : ""}
          {" · last 24 h: "}{d.succeeded_24h ?? 0} completed, <span className={d.failed_24h ? "cc-risk" : undefined}>{d.failed_24h ?? 0} failed</span>
          {" · "}<a className="st-link" href={"#/activity?tab=completed&device=" + encodeURIComponent(d.id)} onClick={onClose}>Runs on this runner</a></dd>
        <dt>Computer</dt><dd>{d.hostname ?? ""}</dd>
        <dt>Platform</dt><dd>{d.os ?? ""}</dd>
        <dt>Runner pools</dt><dd>{poolsOf(d, pools) || "None"}</dd>
        <dt>Lifespan</dt><dd>{d.lifespan === "temporary" ? "Temporary: removed by itself after a time without contact (Settings)" : "Persistent"}</dd>
        <dt>Registered</dt><dd>{when(d.registered)}{d.registered_by ? " by " + byWhom(d.registered_by) : ""}</dd>
        <dt>Runner id</dt><dd className="ui-mono">{d.id}</dd>
      </dl>
      {manage && <DescribeRunner api={api} runner={d} onChanged={onChanged} />}
      <h3 className="cc-log-title">Health</h3>
      <dl className="cc-facts">
        <dt>CPU</dt><dd>{d.cpu_pct == null ? "Not reported yet" : d.cpu_pct + "%"}{d.cpu_limit ? " (takes no new work above " + d.cpu_limit + "%" + (d.cpu_max == null ? ", One CommandCenter setting" : "") + ")" : ""}</dd>
        <dt>Memory</dt><dd>{d.mem_pct == null ? "Not reported yet" : d.mem_pct + "%"}{d.mem_limit ? " (takes no new work above " + d.mem_limit + "%" + (d.mem_max == null ? ", One CommandCenter setting" : "") + ")" : ""}</dd>
        {d.maintenance && <><dt>Maintenance</dt><dd>{d.maintenance === "stop" ? "Runs stopped" : "Runs allowed to finish"}; since {when(d.maintenance_since)}{d.maintenance_by ? " by " + d.maintenance_by : ""}. Runs queued for it wait until it ends.</dd></>}
        {d.over_limit && <><dt>No new work</dt><dd className="cc-err">{d.over_limit}</dd></>}
      </dl>
      <h3 className="cc-log-title">Sessions</h3>
      <dl className="cc-facts">
        <dt>Runner type</dt><dd>{TYPE[d.device_type ?? "multi_user"]}</dd>
        <dt>Default users</dt><dd>{(d.default_users ?? []).join(", ") || "None"}</dd>
        <dt>Screen</dt><dd>{SCREEN[d.session_state ?? ""] ?? "Not reported yet"}</dd>
        <dt>After a run</dt><dd>{AFTER_RUN[d.after_run ?? "nothing"]}</dd>
        <dt>Running now</dt><dd>{d.running ?? 0}</dd>
      </dl>
      <h3 className="cc-log-title">Logs and program</h3>
      <dl className="cc-facts">
        <dt>Log level</dt><dd>{d.log_level ?? "info"}</dd>
        <dt>Version</dt><dd>{d.agent_version ?? ""}{d.version_status && d.version_status !== "ok" ? " (newer than One CommandCenter: it gets no work until One CommandCenter is updated)" : ""}</dd>
        <dt>Program</dt><dd>{program(d) || "No update information"}</dd>
        <dt>Toolkits</dt><dd>{d.toolkits ? d.toolkits.split(",").length + " installed" : "None reported"}</dd>
      </dl>
      {manage && <AskRunner api={api} runner={d} kind="logs" />}
      {manage && <AskRunner api={api} runner={d} kind="screen" />}
    </Dialog>
  );
}

/** Settings for the selected runners; only what is chosen changes. */
function RunnerSettings({ runners, onClose, onSave }: { runners: Runner[]; onClose: () => void;
  onSave: (c: { log_level?: string; device_type?: string; after_run?: string; cpu_max?: number; mem_max?: number }) => Promise<void> }) {
  const [c, setC] = useState<{ log_level?: string; device_type?: string; after_run?: string; cpu_max?: string; mem_max?: string }>({});
  const [error, setError] = useState<string | null>(null);
  const keep = { value: "", label: "Keep as it is" };
  const set = (k: keyof typeof c, v: string) => setC({ ...c, [k]: v || undefined });
  return (
    <Dialog open title={"Update " + runners.length + " runner" + (runners.length === 1 ? "" : "s")} width={480} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!Object.values(c).some(Boolean)} onClick={() => {
        const { cpu_max, mem_max, ...rest } = c;
        onSave({ ...rest, ...(cpu_max ? { cpu_max: Number(cpu_max) } : {}), ...(mem_max ? { mem_max: Number(mem_max) } : {}) }).catch((e) => setError(message(e)));
      }}>Save</Button></>}>
      <p className="st-muted">{runners.map((d) => d.name).join(", ")}. Runners pick up a new log level with their next check-in.</p>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <Field label="Log level">{(id) => <Select id={id} value={c.log_level ?? ""} onChange={(e) => set("log_level", e.target.value)} options={[keep, ...LOG_LEVELS.map((v) => ({ value: v, label: v }))]} />}</Field>
      <Field label="Runner type">{(id) => <Select id={id} value={c.device_type ?? ""} onChange={(e) => set("device_type", e.target.value)}
        options={[keep, { value: "single_user", label: "Single-user: one person's default runner" }, { value: "multi_user", label: "Multi-user: the default runner of several people" }]} />}</Field>
      <Field label="After an unattended run">{(id) => <Select id={id} value={c.after_run ?? ""} onChange={(e) => set("after_run", e.target.value)}
        options={[keep, ...Object.entries(AFTER_RUN).map(([value, label]) => ({ value, label }))]} />}</Field>
      <Field label="No new work above this CPU use">{(id) => <Select id={id} value={c.cpu_max ?? ""} onChange={(e) => set("cpu_max", e.target.value)} options={LIMITS(keep)} />}</Field>
      <Field label="No new work above this memory use">{(id) => <Select id={id} value={c.mem_max ?? ""} onChange={(e) => set("mem_max", e.target.value)} options={LIMITS(keep)} />}</Field>
    </Dialog>
  );
}

/** A one-time key and the commands that register a runner with it (installed copy, MSI, setup package). */
function RegisterRunner({ api, onClose }: { api: CrApi; onClose: () => void }) {
  const [temporary, setTemporary] = useState(false);
  const [key, setKey] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const url = location.origin;
  return (
    <Dialog open title="Register a runner" width={640} onClose={onClose} footer={key ? <Button kind="primary" onClick={onClose}>Done</Button> : <>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" onClick={() => api.registrationKey(temporary).then((k) => setKey(k.key), (e) => setError(message(e)))}>Create key</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {!key ? <>
        <p>Creates a one-time key, valid for 24 hours, and shows the command to run on the runner machine.</p>
        <label className="st-check-line"><input type="checkbox" checked={temporary} onChange={(e) => setTemporary(e.target.checked)} /> Temporary runner (VDI or pooled desktop): removed by itself after a time without contact, freeing its seat</label>
      </> : <div role="region" aria-label="Registration commands">
        <p>On the runner machine, run one of these. The key works once, expires in 24 hours and is shown only now.</p>
        <RunnerDownload api={api} runnerKey={key} />
        <h3 className="cc-log-title">Already installed (in its folder)</h3>
        <code className="cc-key">{"bin\\ooa.bat agent register --url " + url + " --key " + key}</code>
        <h3 className="cc-log-title">With the MSI (runs as a Windows service)</h3>
        <code className="cc-key">{"msiexec /i ooa.msi /qn ROLE=Runner URL=" + url + " REGISTRATION_KEY=" + key}</code>
        <h3 className="cc-log-title">With the setup package</h3>
        <code className="cc-key">{"Install.cmd -Silent -Role Runner -Url " + url + " -RegistrationKey " + key}</code>
      </div>}
    </Dialog>
  );
}

/** Round 4 A1, Connect local device: the runner installer with this address and key in it, when this server has a setup package. */
export function RunnerDownload({ api, runnerKey }: { api: CrApi; runnerKey: string }) {
  const [info, setInfo] = useState<{ available: boolean; why?: string } | null>(null);
  useEffect(() => { api.runnerPackageInfo().then(setInfo, () => setInfo({ available: false })); }, [api]);
  if (!info) return null;
  return info.available
    ? <p><a className="ui-btn ui-btn-primary" href={api.runnerPackageUrl(runnerKey)} download>Download the runner installer</a> Unzip it on the runner machine and double-click Install.cmd: the address and key are already in it.</p>
    : <p className="st-muted">{info.why ?? "No ready installer here."} Use one of the commands below instead.</p>;
}

function PoolDialog({ api, pool, members: initial, runners, chooseOwners, onClose, onSaved }: { api: CrApi; pool: RunnerPool | null; members?: string[]; chooseOwners: boolean; runners: Runner[]; onClose: () => void; onSaved: (t: string) => void }) {
  const [name, setName] = useState(pool?.name ?? "");
  const [description, setDescription] = useState(pool?.description ?? "");
  const [members, setMembers] = useState<string[]>(pool?.devices ?? initial ?? []);
  const [owners, setOwners] = useState((pool?.owners ?? []).join(", "));
  const [consumers, setConsumers] = useState((pool?.consumers ?? []).join(", "));
  const [whenNone, setWhenNone] = useState<"wait" | "fail">(pool?.when_none === "fail" ? "fail" : "wait");
  const [share, setShare] = useState<"least_busy" | "in_order">(pool?.distribution === "in_order" ? "in_order" : "least_busy");
  const list = (v: string) => v.split(",").map((x) => x.trim()).filter(Boolean);
  const [error, setError] = useState<string | null>(null);
  // run review R20: owners and users are picked from the people and roles (typed names still work when the lists cannot be read)
  const directory = useCallback(() => principalDirectory(api), [api]);
  const [find, setFind] = useState("");
  const listed = runners.filter((d) => !find.trim() || (d.name + " " + (d.hostname ?? "") + " " + (d.nickname ?? "")).toLowerCase().includes(find.trim().toLowerCase()));
  const save = () => api.savePool(pool?.id ?? null, { name: name.trim(), description, devices: members, ...(chooseOwners ? { owners: list(owners) } : {}), consumers: list(consumers), when_none: whenNone, distribution: share }).then(() => onSaved("Saved runner pool " + name.trim() + "."), (e) => setError(message(e)));
  const used = pool?.used_by ?? [];
  const remove = () => confirm("Delete the runner pool " + pool!.name + "? Its " + pool!.devices.length + " runner(s) stay; only the pool goes.") && api.deletePool(pool!.id).then(() => onSaved("Deleted runner pool " + pool!.name + "."), (e) => setError(message(e)));
  return (
    <Dialog open title={pool ? "Runner pool " + pool.name : "New runner pool"} width={520} onClose={onClose} footer={<>
      {pool && <Button kind="danger" disabled={used.length > 0} title={used.length ? "Still used by " + used.join(", ") : undefined} onClick={remove}>Delete pool</Button>}
      <span className="st-bar-fill" />
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!name.trim()} onClick={save}>Save</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {used.length > 0 && <p className="cc-list-hint">Used by {used.join(", ")}. Send those elsewhere before deleting the pool.</p>}
      <Field label="Name">{(id) => <TextInput id={id} value={name} maxLength={120} onChange={(e) => setName(e.target.value)} />}</Field>
      <Field label="Description">{(id) => <TextArea id={id} value={description} onChange={(e) => setDescription(e.target.value)} />}</Field>
      {chooseOwners && <Field label="Owners: may change and delete the pool">{(id) =>
        <PrincipalPicker id={id} label="Owners" kinds={["user"]} bareUsers source={directory} value={owners} onChange={setOwners} />}</Field>}
      <Field label="Users (roles): who may send runs to the pool; none: anyone who may start runs">{(id) =>
        <PrincipalPicker id={id} label="Users" kinds={["role"]} source={directory} value={list(consumers).map((r) => "role:" + r).join(", ")}
          onChange={(v) => setConsumers(list(v).map((t) => t.replace(/^role:/, "")).join(", "))} />}</Field>
      <div className="cc-grid2">
        <Field label="When no runner is free">{(id) => <Select id={id} value={whenNone} onChange={(e) => setWhenNone(e.target.value as "wait" | "fail")}
          options={[{ value: "wait", label: "The run waits for the first free runner" }, { value: "fail", label: "The start fails at once" }]} />}</Field>
        <Field label="Share the work">{(id) => <Select id={id} value={share} onChange={(e) => setShare(e.target.value as "least_busy" | "in_order")}
          options={[{ value: "least_busy", label: "Least busy runner first" }, { value: "in_order", label: "First free runner in the order below" }]} />}</Field>
      </div>
      {runners.length > 8 && <TextInput type="search" aria-label="Find runners" placeholder={"Find among " + runners.length + " runners"} value={find} onChange={(e) => setFind(e.target.value)} />}
      <p className="cc-list-hint">{members.length} of {runners.length} runner{runners.length === 1 ? "" : "s"} in the pool</p>
      <div className="cc-cols" role="group" aria-label="Runners in the pool">
        {listed.map((d) => <label key={d.id} className="st-check-line"><input type="checkbox" checked={members.includes(d.id)}
          onChange={(e) => setMembers(e.target.checked ? [...members, d.id] : members.filter((x) => x !== d.id))} /> {d.name} <span className="st-muted">({STATUS[d.status]})</span></label>)}
        {!runners.length && <p className="st-muted">No runners registered yet.</p>}
        {runners.length > 0 && !listed.length && <p className="st-muted">No runner matches “{find}”.</p>}
      </div>
    </Dialog>
  );
}

const LIMITS = (keep: { value: string; label: string }) => [keep, { value: "0", label: "One CommandCenter's setting" },
  ...[50, 60, 70, 75, 80, 85, 90, 95].map((v) => ({ value: String(v), label: v + "%" }))];

/** Maintenance for the selected runners: they take no new work; their runs finish, or are stopped after the current step. */
function Maintenance({ runners, onClose, onStart }: { runners: Runner[]; onClose: () => void; onStart: (mode: "drain" | "stop") => Promise<void> }) {
  const [mode, setMode] = useState<"drain" | "stop">("drain");
  const [error, setError] = useState<string | null>(null);
  return (
    <Dialog open title="Maintenance" width={480} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" onClick={() => onStart(mode).catch((e) => setError(message(e)))}>Start maintenance</Button></>}>
      <p>{runners.map((d) => d.name).join(", ")} take no new work until maintenance ends. Runs queued for them wait; runner pools send new runs to their other runners.</p>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div role="radiogroup" aria-label="Runs going on now">
        <label className="st-check-line"><input type="radio" name="mt" checked={mode === "drain"} onChange={() => setMode("drain")} /> Let the runs going on now finish</label>
        <label className="st-check-line"><input type="radio" name="mt" checked={mode === "stop"} onChange={() => setMode("stop")} /> Stop the runs going on now (after their current step)</label>
      </div>
    </Dialog>
  );
}

/** A runner's nickname and description, as on the runner's page. */
function DescribeRunner({ api, runner: d, onChanged }: { api: CrApi; runner: Runner; onChanged: (t: string) => void }) {
  const [nickname, setNickname] = useState(d.nickname ?? "");
  const [description, setDescription] = useState(d.description ?? "");
  const [error, setError] = useState<string | null>(null);
  const changed = nickname !== (d.nickname ?? "") || description !== (d.description ?? "");
  return (
    <div className="cc-describe">
      <Field label="Nickname">{(id) => <TextInput id={id} value={nickname} maxLength={120} onChange={(e) => setNickname(e.target.value)} />}</Field>
      <Field label="Description">{(id) => <TextArea id={id} value={description} maxLength={1000} rows={2} onChange={(e) => setDescription(e.target.value)} />}</Field>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <Button kind="plain" disabled={!changed} onClick={() => api.patchDevice(d.id, { nickname, description }).then(() => onChanged("Saved the details of " + d.name + "."), (e) => setError(message(e)))}>Save details</Button>
    </div>
  );
}

/**
 * Logs or a screen picture on request: the runner sends them with its next check-in (within about 10 seconds); the
 * page asks every 3 seconds until they come, for at most 2 minutes. The latest of each is kept.
 */
function AskRunner({ api, runner: d, kind }: { api: CrApi; runner: Runner; kind: "logs" | "screen" }) {
  const [file, setFile] = useState<RunnerFile | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [asking, setAsking] = useState(false);
  const read = useCallback(() => api.runnerFile(d.id, kind).then((f) => { setFile(f); return f; }), [api, d.id, kind]);
  useEffect(() => { read().catch(() => {}); }, [read]);
  useEffect(() => {
    if (!asking) return;
    const t = setInterval(() => read().then((f) => { if (!f.waiting) setAsking(false); }, (e) => { setError(message(e)); setAsking(false); }), 3000);
    return () => clearInterval(t);
  }, [asking, read]);
  const ask = () => { setError(null); api.askRunner(d.id, kind).then(() => { setAsking(true); return read(); }, (e) => setError(message(e))); };
  const download = () => {
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([file?.content ?? ""], { type: "text/plain" }));
    a.download = d.name + "-logs.txt";
    document.body.appendChild(a); a.click(); a.remove();
  };
  const title = kind === "logs" ? "Logs" : "Screen";
  return (
    <section aria-label={title}>
      <h3 className="cc-log-title">{title}</h3>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="st-muted">
        {asking || file?.waiting ? "Asked; the runner sends " + (kind === "logs" ? "them" : "it") + " with its next check-in…"
          : file?.unanswered ? "The runner did not answer. It may be offline."
          : file?.taken ? (kind === "logs" ? "Logs" : "Picture") + " from " + when(file.taken) + (file.requested_by ? ", asked by " + file.requested_by : "") + "."
          : kind === "logs" ? "The runner's recent log lines and its newest run logs." : "A picture of the runner's screen, when someone is signed in and it is unlocked."}
      </p>
      {file?.error && !file.waiting && <p className="cc-err">{file.error}</p>}
      {kind === "screen" && file?.content && !file.error && <img className="cc-shot" alt={"Screen of " + d.name} src={"data:image/jpeg;base64," + file.content} />}
      <span className="cc-inline">
        <Button kind="secondary" disabled={asking} onClick={ask}>{kind === "logs" ? "Collect logs" : "Take a screen picture"}</Button>
        {kind === "logs" && file?.content && !file.error && <Button kind="plain" onClick={download}>Download logs</Button>}
      </span>
    </section>
  );
}
