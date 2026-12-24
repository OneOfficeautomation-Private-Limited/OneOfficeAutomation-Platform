import { readTextFile } from "../components/textFile";
import { useCallback, useEffect, useMemo, useState } from "react";
import { type CrApi, type CrUser, type FlowVariable, type HolidayCalendar, type Runner, type RunnerPool, type Schedule, type ScheduleConflicts, type ScheduleHistoryRow, type SchedulePreview, type ScheduleTimeline, type ScheduleUpcoming, type ScheduleUpcomingRun } from "../api/cr";
import { AgentInputs, agentFilesBrowse, filesOf, Button, ChoiceFilter, choiceText, choicesOf, choiceHas, Dialog, Field, HelpButton, Select, TextArea, TextInput, type HelpTopic, reportMinor, PageError, missingInputs, vaultRefsFrom,
  FilterSummary, GroupBy, Pager, chipsOf, groupChoice, groupedRows, pageRows, useFolded, useListState, useRowsPerPage, type GroupChoice } from "../components";
import { RefreshButton, RowMenu, rowClick, when, bulkProblems } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { HelpLinks } from "../shell/HelpLinks";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { csvCell } from "../components/csv";

/**
 * Run > Schedules (reviewed 31 Oct 2026): schedules with what runs, where, how often, the next and last run; filters; for the
 * selected: enable, disable, run now, change owner, delete. Create in order (agent, run-as, runner or pool, then
 * timing with a time zone) with holiday calendars and rules for missed times and overlaps.
 * Laid out as the design plan's list pattern (applied 31 Oct 2026): a count, one toolbar, the selected's actions in a
 * bar only while rows are ticked, a ⋯ menu per row.
 * Review round 2 (31 Oct 2026): the last run says how it ended and opens in Agent activity; the agent has its icon, as in Automation.
 * Gap G35 (5 Nov 2026): monthly schedules (days of the month or the last day, or an ordinal weekday such as the first
 * Monday, every N months) and cron expressions,
 * with the next five times shown while the schedule is made.
 */
const DAYS = ["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"];
const agentName = (p: string) => p.split("/").pop()!.replace(/\.flow\.json$/, "");
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
/** How a schedule's last run ended, as a pill (the words and colours of Agent activity). */
const LAST: Record<string, [string, string]> = { success: ["Completed", "success"], failed: ["Failed", "failed"], stopped: ["Stopped", "stopped"], running: ["Running", "active"], queued: ["Waiting", "pending"] };
const DAY_WORDS: Record<string, string> = { MON: "Monday", TUE: "Tuesday", WED: "Wednesday", THU: "Thursday", FRI: "Friday", SAT: "Saturday", SUN: "Sunday" };
const ORDINALS = ["first", "second", "third", "fourth", "fifth", "last"];
/** A monthly rule's parts, as the dialog edits them. */
type MonthlyParts = { mode: "days" | "weekday"; days: string[]; ord: string; wday: string; every: string; missing: string };
/** Reads a stored monthly rule ("days=1,15,last;every=3;start=2026-11;missing=last" or "weekday=first MON"). */
export function parseMonthly(rule?: string | null): MonthlyParts {
  const m: MonthlyParts = { mode: "days", days: ["1"], ord: "first", wday: "MON", every: "1", missing: "skip" };
  for (const part of (rule ?? "").split(";")) {
    const [k, v = ""] = part.split("=").map((x) => x.trim());
    if (k === "days") m.days = v.split(",").filter(Boolean);
    else if (k === "weekday") { const [o, d] = v.split(",")[0].split(/\s+/); m.mode = "weekday"; m.ord = o ?? "first"; m.wday = (d ?? "MON").toUpperCase(); }
    else if (k === "every") m.every = v;
    else if (k === "missing") m.missing = v;
  }
  return m;
}
/** Writes the monthly rule the server stores (it adds the start month when it repeats every N months). */
export function monthlyRule(m: MonthlyParts) {
  const parts = [m.mode === "weekday" ? "weekday=" + m.ord + " " + m.wday : "days=" + m.days.join(",")];
  if (m.every && m.every !== "1") parts.push("every=" + m.every);
  if (m.mode === "days" && m.missing === "last") parts.push("missing=last");
  return parts.join(";");
}
/** A monthly rule in words: "Monthly on day 1, 15 and the last day", "Every 3 months on the first Monday". */
export function monthlyWords(rule?: string | null) {
  const m = parseMonthly(rule);
  const head = m.every && m.every !== "1" ? "Every " + m.every + " months" : "Monthly";
  if (m.mode === "weekday") return head + " on the " + m.ord + " " + (DAY_WORDS[m.wday] ?? m.wday);
  const nums = m.days.filter((d) => d !== "last"), last = m.days.includes("last");
  const list = [...(nums.length ? ["day " + nums.join(", ")] : []), ...(last ? ["the last day"] : [])].join(" and ");
  return head + " on " + list + (m.missing === "last" ? " (the last day when a month is shorter)" : "");
}
/** When a schedule repeats; in lists (short) the time zone only when it is not the viewer's own, so a row fits at 1366 px. */
export const repeats = (s: Schedule, short = false) => (s.kind === "once" ? "Once, " + new Date(s.rule ?? "").toLocaleString([], { dateStyle: "medium", timeStyle: "short" })
  : s.kind === "every" ? "Every " + s.every_minutes + " min" + (s.window_from && s.window_to ? " from " + s.window_from + " to " + s.window_to : "") : s.kind === "daily" ? "Daily at " + s.at_time
  : s.kind === "monthly" ? monthlyWords(s.rule) + " at " + s.at_time : s.kind === "cron" ? "Cron " + s.rule
  : (s.days ?? "").split(",").filter(Boolean).map((d) => d.charAt(0) + d.slice(1).toLowerCase()).join(", ") + " at " + s.at_time)
  + (s.starts_on ? ", from " + s.starts_on : "") + (s.ends_on ? ", until " + s.ends_on : "")   // run review S9
  + (short && s.time_zone === Intl.DateTimeFormat().resolvedOptions().timeZone ? "" : " (" + s.time_zone + ")");
/** A preview time in the schedule's own zone: "Mon, 2 Nov 2026 09:00", and its UTC offset. */
const localTime = (local: string) => {
  const [d, rest = ""] = local.split("T");
  const day = new Date(d + "T00:00:00Z").toLocaleDateString("en-GB", { weekday: "short", day: "numeric", month: "short", year: "numeric", timeZone: "UTC" });
  const off = rest.slice(5).replace(/^:\d\d/, "");
  return { text: day + " " + rest.slice(0, 5), offset: off === "Z" ? "UTC" : "UTC" + off };
};

const HELP: HelpTopic = { title: "Schedules",
  about: "Run agents automatically at set times. A scheduled run uses the permissions and vault access of the schedule's owner, or of the run-as person; "
    + "holiday calendars skip the dates you list.",
  items: [
    { name: "Create schedule", text: "Choose the agent (its live version runs), who it runs as, where it runs (a runner, a runner pool or the run-as "
      + "person's default runner) and when: every N minutes, daily, weekly, monthly or by a cron expression, in a time zone. The next five "
      + "times are shown as you choose. Needs permission to manage schedules." },
    { name: "Monthly", text: "On days of the month (and/or the last day), or on a weekday such as the first Monday or the last Friday, every month "
      + "or every N months. A day a month does not have (31 in April) is skipped, unless you choose to run on the month's last day instead." },
    { name: "Cron", text: "A cron expression: five fields (minute hour day month weekday, such as 0 9 * * MON-FRI) or six to seven Quartz fields "
      + "(seconds first, such as 0 0 9 ? * MON#1). Times skipped when clocks go forward run as much later; a time repeated when "
      + "clocks go back runs once." },
    { name: "Holiday calendars", text: "Named lists of dates, such as public holidays, with the days of the weekend. A schedule that uses a calendar does not run on its dates; "
      + "agents count working days with it (Date and time: Add working days, Count working days, Next working day, Is working day)." },
    { name: "Times missed and overlapping runs", text: "When creating or opening a schedule: run once for times missed while One CommandCenter was down, or "
      + "skip them; and start another run or skip this time when the previous run is still going." },
    { name: "Last run", text: "How the latest run ended and when. Click it to open that run in Agent activity." },
    { name: "Open", text: "Shows the schedule and its history; you can change its name, when it runs, its holiday calendar, owner, run-as person and "
      + "the two rules. A warning shows when its runs would overlap another schedule's on the same runner or pool. To change the agent or where it runs, "
      + "copy it as a new schedule and delete this one." },
    { name: "Run now", text: "Starts the schedule's agent straight away, as the schedule would. Needs permission to start runs." },
    { name: "Enable and Disable", text: "A disabled schedule keeps its settings but does not run until you enable it again." },
    { name: "Change owner", text: "Gives the selected schedules to another person; their runs then use that person's permissions and vault access." },
    { name: "Export CSV", text: "Saves the schedules shown, with where and when they run and their next and last runs, as a CSV file." },
    { name: "Filters and Group by", text: "The line above the list names each filter in use: × takes one off, Clear all shows every schedule again. "
      + "Group by puts the schedules under a heading per status or agent, with a count. The address keeps them, so a link opens the same list." },
  ] };

/** Group by, one line each (Phase 3.1). */
/** Where a schedule runs, as one filter value: runner:<id>, pool:<id> or default. */
const whereKey = (s: Schedule) => s.pool_id ? "pool:" + s.pool_id : s.device_id ? "runner:" + s.device_id : "default";
const LAST_RUN = [{ value: "failed", label: "Failed" }, { value: "success", label: "Succeeded" }, { value: "stopped", label: "Stopped" }, { value: "never", label: "Never run" }];
const lastKey = (s: Schedule) => !s.last_run_id && !s.last_run ? "never" : s.last_status === "failed" ? "failed" : s.last_status === "success" ? "success" : s.last_status === "stopped" ? "stopped" : "other";

/** Run review S13: the time zones with their offset now, "(UTC+05:30) Asia/Kolkata", read once. */
let zoneList: { value: string; label: string }[] | null = null;
export function timeZones(current?: string) {
  if (!zoneList) {
    const names: string[] = (Intl as unknown as { supportedValuesOf?: (k: string) => string[] }).supportedValuesOf?.("timeZone") ?? ["UTC"];
    const now = new Date();
    const off = (z: string) => { try { return new Intl.DateTimeFormat("en", { timeZone: z, timeZoneName: "longOffset" }).formatToParts(now).find((p) => p.type === "timeZoneName")?.value ?? "GMT"; } catch { return "GMT"; } };
    const mins = (o: string) => { const m = /GMT([+-])(\d\d):(\d\d)/.exec(o); return m ? (m[1] === "-" ? -1 : 1) * (parseInt(m[2], 10) * 60 + parseInt(m[3], 10)) : 0; };
    zoneList = [...new Set(["UTC", ...names])].map((z) => { const o = off(z); return { z, o, m: mins(o) }; }).sort((a, b) => a.m - b.m || a.z.localeCompare(b.z))
      .map(({ z, o }) => ({ value: z, label: "(" + (o === "GMT" ? "UTC" : o.replace("GMT", "UTC")) + ") " + z }));
  }
  return current && !zoneList.some((x) => x.value === current) ? [{ value: current, label: current }, ...zoneList] : zoneList;
}
function TimeZoneField({ value, disabled, onChange }: { value: string; disabled?: boolean; onChange: (v: string) => void }) {
  return <Field label="Time zone">{(id) => <Select id={id} value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)} options={timeZones(value)} />}</Field>;
}

/** Run review X5b: the columns, with the server's sort key where the list can be sorted by it. */
const COLS: [string, string][] = [["Status", "status"], ["Schedule", "name"], ["Agent", "agent"], ["Runner", ""], ["Repeats", ""], ["Next run", "next"], ["Last run", "last"], ["Owner", "owner"]];
const SCHEDULE_GROUPS: GroupChoice<Schedule>[] = [
  { key: "status", label: "Status", value: (s) => s.enabled ? "Enabled" : "Disabled" },
  { key: "agent", label: "Agent", value: (s) => agentName(s.bot_path) },
];

export function Schedules({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<Schedule[] | null>(null);
  // run review X5b: what the server says about the whole list (null: an older server sent every schedule, filtered here)
  const [srv, setSrv] = useState<null | { total: number; all: number; enabled: number; facets: { agents: string[]; places: string[]; owners: string[] } }>(null);
  const [runners, setRunners] = useState<Runner[]>([]);
  const [pools, setPools] = useState<RunnerPool[]>([]);
  const [error, setError] = useState<string | null>(null);
  // the list in the address (Phase 3.1): #/schedules?q=…&state=on&agent=<path>&group=agent&page=2
  const filters = useListState({ page: "schedules", keys: ["q", "state", "agent", "where", "owner", "last", "group", "sort", "page", "open", "view"], text: ["q"] });
  const f = filters.values;
  const setF = (patch: Record<string, string>) => filters.set(patch);
  const [size, setSize] = useRowsPerPage("schedules", 50);
  const group = groupChoice(SCHEDULE_GROUPS, f.group);
  const [folded, fold] = useFolded(f.group);
  const [selected, setSelected] = useState<string[]>([]);
  const [dialog, setDialog] = useState<null | { kind: "new"; from?: Schedule } | { kind: "edit"; s: Schedule } | { kind: "calendars" } | { kind: "owner" } | { kind: "delete" }
    | { kind: "bulk"; what: "runner" | "calendar" | "time_zone" } | { kind: "timeline" }>(null);
  // run review X7: #/schedules?open=<id> (a run's "Came from" link) opens that schedule once the list is read
  useEffect(() => {
    if (!f.open || !list) return;
    const id = f.open;
    setF({ open: "" });
    const s = list.find((x) => x.id === id);
    const gone = () => setError("That schedule is not in the list: it was deleted, or you may not see its folder.");
    if (s) setDialog({ kind: "edit", s });
    else if (srv) api.schedules().then((all) => { const x = all.find((y) => y.id === id); if (x) setDialog({ kind: "edit", s: x }); else gone(); }, (e) => setError(message(e)));
    else gone();
  }, [f.open, list]);   // eslint-disable-line react-hooks/exhaustive-deps
  // Upcoming runs links #/schedules?view=timeline: the Timeline opens once
  useEffect(() => { if (f.view === "timeline") { setDialog({ kind: "timeline" }); setF({ view: "" }); } }, [f.view]);   // eslint-disable-line react-hooks/exhaustive-deps
  const can = (p: string) => user.permissions.includes(p);
  const manage = can("schedules.manage");

  // run review X5b: search, filters, sort and the page go to the server
  const params = { q: (f.q ?? "").trim(), state: f.state ?? "", agent: f.agent ?? "", where: f.where ?? "", owner: f.owner ?? "", last: f.last ?? "",
    group: f.group ?? "", sort: f.sort ?? "", offset: String((filters.page - 1) * size), limit: String(size) };
  const paramKey = JSON.stringify(params);
  const load = useCallback(async () => {
    try {
      const [r, d, p] = await Promise.all([api.schedulesPage(JSON.parse(paramKey)), can("devices.view") ? api.devices().catch(() => []) : Promise.resolve([]), can("devices.view") ? api.pools().catch(() => []) : Promise.resolve([])]);
      const s = r.schedules ?? [];
      setList(s); setRunners(d); setPools(p); setError(null); setSelected((x) => x.filter((id) => s.some((y) => y.id === id)));
      setSrv(typeof r.total === "number" ? { total: r.total, all: r.all ?? r.total, enabled: r.enabled ?? 0, facets: r.facets ?? { agents: [], places: [], owners: [] } } : null);
    } catch (e) { setError(message(e)); }
  }, [api, paramKey]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { if (!params.q) { load(); return; } const t = setTimeout(load, 250); return () => clearTimeout(t); }, [load]);   // eslint-disable-line react-hooks/exhaustive-deps

  const runsOn = useCallback((s: Schedule) => s.pool_id ? "Pool " + (pools.find((p) => p.id === s.pool_id)?.name ?? s.pool_id)
    : s.device_id ? runners.find((r) => r.id === s.device_id)?.name ?? s.device_id : "Default runner of " + s.run_as, [pools, runners]);
  const shown = useMemo(() => {
    if (srv) return list ?? [];
    const text = (f.q ?? "").trim().toLowerCase();
    return (list ?? []).filter((s) => (!text || (s.name + " " + s.bot_path + " " + (s.created_by ?? "") + " " + (s.run_as ?? "")).toLowerCase().includes(text))
      && choiceHas(f.state, s.enabled ? "on" : "off") && choiceHas(f.agent, s.bot_path) && choiceHas(f.where, whereKey(s)) && choiceHas(f.owner, s.created_by ?? "")
      && choiceHas(f.last, lastKey(s)));
  }, [list, srv, f.q, f.state, f.agent, f.where, f.owner, f.last]);
  const page = srv ? shown : pageRows(shown, filters.page, size);
  const matching = srv ? srv.total : shown.length;
  const chosen = (list ?? []).filter((s) => selected.includes(s.id));
  const each = async (what: string, fn: (s: Schedule) => Promise<unknown>) => {
    let done = 0, failed: string | null = null;
    for (const s of chosen) { try { await fn(s); done++; } catch (e) { failed ??= s.name + ": " + message(e); } }
    onNotice(what + " " + done + " schedule" + (done === 1 ? "" : "s") + "."); setError(failed); setSelected([]); load();
  };
  const exportCsv = async () => {
    const rows = srv ? await api.schedulesPage({ ...params, offset: "0", limit: "1000" }).then((r) => r.schedules ?? [], (e) => { setError(message(e)); return [] as Schedule[]; }) : shown;
    const text = [["Schedule", "Agent", "Runs on", "Repeats", "Holiday calendar", "Owner", "Run as", "Next run", "Last run", "Enabled"],
      ...rows.map((s) => [s.name, s.bot_path, runsOn(s), repeats(s), s.holiday_calendar ?? "", s.created_by ?? "", s.run_as ?? "", when(s.next_run), when(s.last_run), s.enabled ? "yes" : "no"])]
      .map((l) => l.map(csvCell).join(",")).join("\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    a.download = "schedules.csv";
    document.body.appendChild(a); a.click(); a.remove();
    onNotice("Exported " + rows.length + " schedule" + (rows.length === 1 ? "" : "s") + ".");
  };
  const agents = srv ? srv.facets.agents : [...new Set((list ?? []).map((s) => s.bot_path))].sort();
  // run review S13: filters by where it runs, owner and how its last run ended
  const placeName = (k: string) => k.startsWith("pool:") ? "Pool " + (pools.find((p) => p.id === k.slice(5))?.name ?? k.slice(5))
    : k.startsWith("runner:") ? runners.find((r) => r.id === k.slice(7))?.name ?? k.slice(7) : "A person's default runner";
  const places = (srv ? srv.facets.places : [...new Set((list ?? []).map(whereKey))].sort()).map((k) => ({ value: k, label: placeName(k) }));
  const owners = srv ? srv.facets.owners : [...new Set((list ?? []).map((s) => s.created_by ?? "").filter(Boolean))].sort();

  const STATES = [{ value: "on", label: "Enabled" }, { value: "off", label: "Disabled" }];
  const chips = chipsOf(filters, [{ key: "q", label: "Search", text: (v) => v }, { key: "state", label: "Status", options: STATES },
    { key: "agent", label: "Agent", text: (v) => choicesOf(v).map(agentName).join(", ") }, { key: "where", label: "Runs on", text: (v) => choicesOf(v).map(placeName).join(", ") },
    { key: "owner", label: "Owner", text: (v) => choicesOf(v).join(", ") }, { key: "last", label: "Last run", options: LAST_RUN }]);
  const enabled = srv ? srv.enabled : (list ?? []).filter((s) => s.enabled).length;
  const allCount = srv ? srv.all : list?.length ?? 0;
  const setState = (s: Schedule, on: boolean) => api.bulkSchedules([s.id], on ? "enable" : "disable")
    .then(() => { onNotice((on ? "Enabled " : "Disabled ") + s.name + "."); load(); }, (e) => setError(message(e)));
  const rowMenu = (s: Schedule) => [
    { key: "open", label: "Open", onSelect: () => setDialog({ kind: "edit", s }) },
    ...(can("runs.start") ? [{ key: "run", label: "Run now", onSelect: () => {
      // run review S7: Run now starts it as the schedule would (its runner and run-as person), so it says so first
      if (confirm("Run " + s.name + " now on " + (runsOn(s) || "the run-as person's default runner") + (s.run_as ? ", as " + s.run_as : "") + "?"))
        api.runSchedule(s.id).then(() => onNotice("Started " + s.name + "."), (e) => setError(message(e)));
    } }] : []),
    ...(manage ? [{ key: "state", label: s.enabled ? "Disable" : "Enable", onSelect: () => { setState(s, !s.enabled); } },
      { key: "copy", label: "Copy as a new schedule", onSelect: () => setDialog({ kind: "new", from: s }) },
      { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => { setSelected([s.id]); setDialog({ kind: "delete" }); } }] : []),
  ];

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-sched-title">
      <header className="cc-list-head">
        <PageTitle id="cc-sched-title" name="Schedules" />
        <HelpButton topic={HELP} /><PageIntro k="page:schedules" />
        {list && <span className="cc-list-count">{allCount} schedule{allCount === 1 ? "" : "s"} · {enabled} enabled</span>}
        <span className="ov-fill" />
        <Button kind="secondary" onClick={() => setDialog({ kind: "calendars" })}>Holiday calendars</Button>
        {manage && <Button kind="primary" onClick={() => setDialog({ kind: "new" })}>Create schedule</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search schedules" placeholder="Search schedules, agents, owners" value={f.q ?? ""} onChange={(e) => setF({ q: e.target.value })} /></span>
          <ChoiceFilter label="Status" value={choicesOf(f.state)} onChange={(v) => setF({ state: choiceText(v) })} options={STATES} />
          {agents.length > 1 && <ChoiceFilter label="Agent" value={choicesOf(f.agent)} onChange={(v) => setF({ agent: choiceText(v) })} options={agents.map((a) => ({ value: a, label: agentName(a) }))} />}
          {places.length > 1 && <ChoiceFilter label="Runs on" value={choicesOf(f.where)} onChange={(v) => setF({ where: choiceText(v) })} options={places} />}
          {owners.length > 1 && <ChoiceFilter label="Owner" value={choicesOf(f.owner)} onChange={(v) => setF({ owner: choiceText(v) })} options={owners.map((o) => ({ value: o, label: o }))} />}
          <ChoiceFilter label="Last run" value={choicesOf(f.last)} onChange={(v) => setF({ last: choiceText(v) })} options={LAST_RUN} />
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Schedules list tools">
          <GroupBy choices={SCHEDULE_GROUPS} value={group?.key ?? ""} onChange={(g) => setF({ group: g })} />
          <Button kind="plain" onClick={() => setDialog({ kind: "timeline" })}>Timeline</Button>
          <Button kind="plain" onClick={exportCsv}>Export CSV</Button>
          <RefreshButton onClick={load} />
        </div>
      </div>
      <div className="cc-list-panel">
        <FilterSummary table="Schedules list" shown={matching} total={list ? allCount : null} noun={["schedule", "schedules"]} chips={chips} onClear={() => filters.reset(["group"])} />
        {chosen.length > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="Schedule actions">
          <strong>{chosen.length} selected</strong>
          {manage && <>
            {chosen.some((s) => !s.enabled) && <Button kind="secondary" onClick={() => api.bulkSchedules(chosen.map((s) => s.id), "enable").then((r) => { onNotice("Enabled " + r.changed + " schedule(s)." + bulkProblems(r.results)); setSelected([]); load(); }, (e) => setError(message(e)))}>Enable</Button>}
            {chosen.some((s) => s.enabled) && <Button kind="secondary" onClick={() => api.bulkSchedules(chosen.map((s) => s.id), "disable").then((r) => { onNotice("Disabled " + r.changed + " schedule(s)." + bulkProblems(r.results)); setSelected([]); load(); }, (e) => setError(message(e)))}>Disable</Button>}
            <Button kind="secondary" onClick={() => setDialog({ kind: "owner" })}>Change owner</Button>
            {runners.length + pools.length > 0 && <Button kind="secondary" onClick={() => setDialog({ kind: "bulk", what: "runner" })}>Change runner</Button>}
            <Button kind="secondary" onClick={() => setDialog({ kind: "bulk", what: "calendar" })}>Holiday calendar</Button>
            <Button kind="secondary" onClick={() => setDialog({ kind: "bulk", what: "time_zone" })}>Time zone</Button>
          </>}
          {can("runs.start") && <Button kind="secondary" onClick={() => { if (confirm("Run " + chosen.length + " schedule(s) now, each on its own runner and as its run-as person?")) each("Started", (s) => api.runSchedule(s.id)); }}>Run now</Button>}
          {manage && <Button kind="danger" onClick={() => setDialog({ kind: "delete" })}>Delete</Button>}
          <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button>
        </div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Schedules list">
            <thead><tr><th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={page.length > 0 && page.every((s) => selected.includes(s.id))}
              onChange={(e) => setSelected(e.target.checked ? page.map((s) => s.id) : [])} /></th>
              {COLS.map(([label, k]) => { if (!k || !srv) return <th key={label} scope="col">{label}</th>;
                const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
                return <th key={label} scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
                  <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label.toLowerCase()}
                    onClick={() => setF({ sort: on && !desc ? "-" + k : on ? "" : k, page: "" })}>{label}</button></th>; })}<th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {groupedRows({ rows: page, choice: group, folded, onFold: fold, span: 10, row: (s) => (
                <tr key={s.id} className={selected.includes(s.id) ? "is-selected" : ""} onClick={rowClick(() => setDialog({ kind: "edit", s }))}>
                  <td className="cc-check"><input type="checkbox" aria-label={"Select " + s.name} checked={selected.includes(s.id)}
                    onChange={(e) => setSelected(e.target.checked ? [...selected, s.id] : selected.filter((x) => x !== s.id))} /></td>
                  <td><span className={"cc-pill is-" + (s.enabled ? "active" : "disabled")}><span className="cc-pill-dot" />{s.enabled ? "Enabled" : "Disabled"}</span></td>
                  <td><strong>{s.name}</strong></td><td><span className="cc-aico" aria-hidden="true">A</span>{agentName(s.bot_path)}</td><td className="cc-clip cc-cap" title={runsOn(s)}>{runsOn(s)}</td>
                  <td title={repeats(s)}>{repeats(s, true)}{s.holiday_calendar ? ", not on " + s.holiday_calendar : ""}</td>
                  <td>{s.enabled ? when(s.next_run) : <span className="cc-none">–</span>}</td><td>{s.last_run_id ? <a className="cc-last-run" href={"#/activity?run=" + encodeURIComponent(s.last_run_id)} title="Open this run in Agent activity">
                    <span className={"cc-pill is-" + (LAST[s.last_status ?? ""]?.[1] ?? "pending")}><span className="cc-pill-dot" />{LAST[s.last_status ?? ""]?.[0] ?? s.last_status}</span> {when(s.last_run)}</a>
                    : s.last_run ? when(s.last_run) : <span className="cc-none">Never</span>}
                    {s.last_skipped && (!s.last_run || s.last_skipped > s.last_run) && <span className="cc-none cc-skip-note" title={"Not run at " + when(s.last_skipped) + ": " + (s.last_skip_reason ?? "")}> · skipped {when(s.last_skipped)}</span>}</td>
                  <td>{s.created_by}{s.run_as && s.run_as !== s.created_by && <span className="cc-none"> · runs as {s.run_as}</span>}</td>
                  <td className="cc-list-menu"><RowMenu label={"Actions for " + s.name} items={rowMenu(s)} /></td>
                </tr>
              ) })}
              {list && !shown.length && <tr className="is-static"><td colSpan={10} className="cc-none">{allCount ? "No schedules match." : "No schedules yet. Press Create schedule to run an agent at set times: every day, every week, every N minutes or on a calendar."}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={10} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {list && <Pager total={matching} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} />}
      </div>

      {dialog?.kind === "new" && <NewSchedule api={api} from={dialog.from} defaultTz={user.default_time_zone} runners={runners} pools={pools} onClose={() => setDialog(null)} onCreated={(t) => { onNotice(t); setDialog(null); load(); }} />}
      {dialog?.kind === "bulk" && <BulkChange api={api} what={dialog.what} count={chosen.length} runners={runners} pools={pools} onClose={() => setDialog(null)}
        onSave={(b) => api.bulkScheduleChange(chosen.map((s) => s.id), dialog.what, b).then((r) => { onNotice("Changed " + r.changed + " of " + chosen.length + " schedule(s)." + bulkProblems(r.results)); setDialog(null); setSelected([]); load(); })} />}
      {dialog?.kind === "timeline" && <Timeline api={api} runners={runners} pools={pools} onClose={() => setDialog(null)}
        onOpen={(id) => { const s = list?.find((x) => x.id === id); if (s) setDialog({ kind: "edit", s }); }} />}
      {dialog?.kind === "edit" && <EditSchedule key={dialog.s.id} api={api} s={dialog.s} manage={manage} runsOn={runsOn(dialog.s)} runners={runners} pools={pools} onClose={() => setDialog(null)}
        onCopy={() => setDialog({ kind: "new", from: dialog.s })} onSaved={(t) => { onNotice(t); setDialog(null); load(); }} />}
      {dialog?.kind === "calendars" && <Calendars api={api} manage={manage} onClose={() => setDialog(null)} onNotice={onNotice} />}
      {dialog?.kind === "owner" && <OwnerDialog count={chosen.length} onClose={() => setDialog(null)}
        onSave={(o) => api.bulkSchedules(chosen.map((s) => s.id), "owner", o).then((r) => { onNotice("Gave " + r.changed + " schedule(s) to " + o + "." + bulkProblems(r.results)); setDialog(null); setSelected([]); load(); })} />}
      {dialog?.kind === "delete" && (
        <Dialog open title="Delete schedules" width={440} onClose={() => setDialog(null)} footer={<>
          <Button kind="plain" onClick={() => setDialog(null)}>Cancel</Button>
          <Button kind="danger" onClick={() => { setDialog(null); each("Deleted", (s) => api.deleteSchedule(s.id)); }}>Delete</Button></>}>
          <p>Delete {chosen.map((s) => s.name).join(", ")}? Runs already started go on.</p>
        </Dialog>
      )}
    </section>
  );
}

/** Run review S9: a schedule's first and last day, and (for "every") the daily window it runs in. */
type Bounds = { starts: string; ends: string; wfrom: string; wto: string; runAt: string };
const boundsOf = (s?: Schedule): Bounds => ({ starts: s?.starts_on ?? "", ends: s?.ends_on ?? "", wfrom: s?.window_from ?? "", wto: s?.window_to ?? "",
  runAt: s?.kind === "once" && s.rule ? localInput(s.rule) : "" });
/** The bounds as the server reads them. */
function boundsTiming(kind: string, b: Bounds): Record<string, unknown> {
  if (kind === "once") return { run_at: b.runAt ? new Date(b.runAt).toISOString() : null };
  const x: Record<string, unknown> = { starts_on: b.starts || null, ends_on: b.ends || null };
  if (kind === "every" && b.wfrom && b.wto) { x.window_from = b.wfrom; x.window_to = b.wto; }
  return x;
}
function BoundFields({ kind, b, onChange }: { kind: string; b: Bounds; onChange: (b: Partial<Bounds>) => void }) {
  if (kind === "once") return <Field label="Run at (your time)">{(id) => <TextInput id={id} type="datetime-local" value={b.runAt} onChange={(e) => onChange({ runAt: e.target.value })} />}</Field>;
  return <div className="cc-grid4">
    <Field label="First day (optional)">{(id) => <TextInput id={id} type="date" value={b.starts} onChange={(e) => onChange({ starts: e.target.value })} />}</Field>
    <Field label="Last day (optional)">{(id) => <TextInput id={id} type="date" value={b.ends} onChange={(e) => onChange({ ends: e.target.value })} />}</Field>
    {kind === "every" && <Field label="Only from (HH:MM)">{(id) => <TextInput id={id} value={b.wfrom} placeholder="08:00" onChange={(e) => onChange({ wfrom: e.target.value })} />}</Field>}
    {kind === "every" && <Field label="Until (HH:MM)">{(id) => <TextInput id={id} value={b.wto} placeholder="18:00" onChange={(e) => onChange({ wto: e.target.value })} />}</Field>}
  </div>;
}

/** Run review S8/S11: trying a failed start again, telling the owner, and the priority of its runs. */
type StartOpts = { retry: string; notify: boolean; prio: string; calAction: string };
const startOptsOf = (s?: Schedule): StartOpts => ({ retry: s?.start_retry_minutes ? String(s.start_retry_minutes) : "", notify: !!s?.notify_failed, prio: s?.priority ? String(s.priority) : "", calAction: s?.calendar_action ?? "skip" });
const startOptsBody = (o: StartOpts) => ({ start_retry_minutes: o.retry ? Number(o.retry) : 0, notify_failed: o.notify, priority: o.prio ? Number(o.prio) : 0, calendar_action: o.calAction || "skip" });
function StartFields({ o, disabled, calendar, onChange }: { o: StartOpts; disabled?: boolean; calendar?: string; onChange: (o: Partial<StartOpts>) => void }) {
  return <div className="cc-grid2">
    {calendar && <Field label={"On a day of " + calendar}>{(id) => <Select id={id} value={o.calAction} disabled={disabled} onChange={(e) => onChange({ calAction: e.target.value })}
      options={[{ value: "skip", label: "Skip the run" }, { value: "skip_weekend", label: "Skip the run, also on its weekend days" },
        { value: "next", label: "Move it to the next working day" }, { value: "previous", label: "Move it to the previous working day" }]} />}</Field>}
    <Field label="When a run cannot start, try again after (minutes)" hint="Up to 3 times; empty: do not">{(id) => <TextInput id={id} type="number" min={0} max={120} value={o.retry} disabled={disabled} placeholder="5" onChange={(e) => onChange({ retry: e.target.value })} />}</Field>
    <Field label="Priority of its runs" hint="Above 5 needs permission to manage runner pools">{(id) => <Select id={id} value={o.prio} disabled={disabled} onChange={(e) => onChange({ prio: e.target.value })}
      options={[{ value: "", label: "Normal (0)" }, ...[1, 2, 3, 4, 5, 6, 7, 8, 9, 10].map((n) => ({ value: String(n), label: String(n) + (n > 5 ? " (high)" : "") }))]} />}</Field>
    <label className="cc-switch"><input type="checkbox" role="switch" aria-label="Tell the owner when a run cannot start" checked={o.notify} disabled={disabled} onChange={(e) => onChange({ notify: e.target.checked })} />
      <span className="cc-switch-track" aria-hidden="true" />Tell the owner when a run cannot start</label>
  </div>;
}

/** Missed times and overlapping runs: the two rules a schedule follows. */
function RuleFields({ missed, overlap, grace, disabled, onMissed, onOverlap, onGrace }: { missed: string; overlap: string; grace: string; disabled?: boolean;
  onMissed: (v: string) => void; onOverlap: (v: string) => void; onGrace: (v: string) => void }) {
  return <div className="cc-grid3">
    <Field label="Times missed while One CommandCenter was down">{(id) => <Select id={id} value={missed} disabled={disabled} onChange={(e) => onMissed(e.target.value)} options={[{ value: "once", label: "Run once for them" }, { value: "skip", label: "Skip them" }]} />}</Field>
    <Field label="A time counts as missed after (minutes)" hint="Empty: One CommandCenter's setting">{(id) => <TextInput id={id} type="number" min={1} max={1440} value={grace} disabled={disabled} placeholder="Setting" onChange={(e) => onGrace(e.target.value)} />}</Field>
    <Field label="When the previous run is still going">{(id) => <Select id={id} value={overlap} disabled={disabled} onChange={(e) => onOverlap(e.target.value)} options={[{ value: "allow", label: "Start another run" },
      { value: "skip", label: "Skip this time" }, { value: "wait_one", label: "Keep one run waiting, start it after" }, { value: "stop_previous", label: "Stop the previous run, start this one" }]} />}</Field>
  </div>;
}
const graceBody = (g: string) => ({ missed_grace_minutes: g.trim() ? parseInt(g, 10) : null });

/** A copied schedule's inputs as an object (older ones kept them as JSON text). */
function startInputs(x: unknown): Record<string, unknown> {
  if (typeof x === "string") { try { x = JSON.parse(x); } catch { return {}; } }
  return x && typeof x === "object" && !Array.isArray(x) ? x as Record<string, unknown> : {};
}

/** Create schedule in order: name and agent, run-as, where it runs, then when (with a time zone and holiday calendar). */
function NewSchedule({ api, from, defaultTz, runners, pools, onClose, onCreated }: { api: CrApi; from?: Schedule; defaultTz?: string; runners: Runner[]; pools: RunnerPool[];
  onClose: () => void; onCreated: (t: string) => void }) {
  const [agents, setAgents] = useState<string[]>([]);
  const [people, setPeople] = useState<{ username: string; device_name?: string | null }[]>([]);
  const [cals, setCals] = useState<string[]>([]);
  const [v, setV] = useState({ name: from ? from.name + " (copy)" : "", bot: from?.bot_path ?? "", runAs: from?.run_as ?? "",
    where: from ? (from.pool_id ? "pool" : from.device_id ? "runner" : "default") : "runner", device: from?.device_id ?? "", pool: from?.pool_id ?? "",
    kind: from?.kind ?? "daily", every: String(from?.every_minutes ?? 60), at: from?.at_time ?? "08:30", days: (from?.days ?? "MON,TUE,WED,THU,FRI").split(",").filter(Boolean),
    monthly: parseMonthly(from?.kind === "monthly" ? from.rule : null), cron: from?.kind === "cron" ? from.rule ?? "" : "0 9 * * MON-FRI",
    tz: from?.time_zone ?? (defaultTz || Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC"), cal: from?.holiday_calendar ?? "", missed: from?.missed_runs ?? "once", overlap: from?.overlap ?? "allow" });
  const [bounds, setBounds] = useState<Bounds>(() => boundsOf(from));
  const [opts, setOpts] = useState<StartOpts>(() => startOptsOf(from));
  const [grace, setGrace] = useState(from?.missed_grace_minutes ? String(from.missed_grace_minutes) : "");
  const [inputs, setInputs] = useState<Record<string, unknown>>(() => startInputs(from?.inputs));
  const [vars, setVars] = useState<FlowVariable[] | null>(null);
  const [files, setFiles] = useState<string[]>([]);   // pickers (14 Nov 2026): the agent's files, for Browse… on File inputs
  const [bad, setBad] = useState<string | null>(null);
  const vault = useMemo(() => vaultRefsFrom(api), [api]);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {   // the chosen agent's inputs, one field each (usability round, 14 Nov 2026)
    setVars(null);
    setFiles([]);
    if (v.bot) api.agentFlow(v.bot, "production").then((r) => { setVars((r.flow.variables ?? []).filter((x) => x.direction === "input" || x.direction === "in_out")); setFiles(filesOf(r.flow)); },
      (e) => { setVars(null); reportMinor("the agent's inputs", e); });
  }, [api, v.bot]);
  useEffect(() => {
    api.liveAgents().then((b) => { setAgents(b.map((x) => x.path)); if (!v.bot && b.length) setV((o) => ({ ...o, bot: o.bot || b[0].path })); }, (e) => reportMinor("the list of agents", e));
    api.defaultRunners().then(setPeople, (e) => reportMinor("the default runners", e));
    api.calendars().then((c) => setCals(c.map((x) => x.name)), (e) => reportMinor("the business calendars", e));
  }, [api]);   // eslint-disable-line react-hooks/exhaustive-deps
  // functional updates: the agent list fills in the agent when it arrives, and a change made before React re-renders
  // must not put back the empty agent of an older render (that left Create disabled)
  const set = (k: keyof typeof v) => (e: { target: { value: string } }) => { const x = e.target.value; setV((o) => ({ ...o, [k]: x })); };
  const setM = (m: Partial<MonthlyParts>) => setV((o) => ({ ...o, monthly: { ...o.monthly, ...m } }));
  /** The timing part of the schedule, as the server and its preview read it. */
  const timing = useMemo(() => {
    const t: Record<string, unknown> = { kind: v.kind, time_zone: v.tz.trim(), holiday_calendar: v.cal || null, ...boundsTiming(v.kind, bounds) };
    if (v.kind === "every") t.every_minutes = parseInt(v.every, 10); else if (v.kind !== "cron" && v.kind !== "once") t.at_time = v.at;
    if (v.kind === "weekly") t.days = v.days.join(",");
    if (v.kind === "monthly") t.rule = monthlyRule(v.monthly);
    if (v.kind === "cron") t.rule = v.cron.trim();
    return t;
  }, [v.kind, v.tz, v.cal, v.every, v.at, v.days, v.monthly, v.cron, bounds]);
  const create = async () => {
    if (bad) { setError(bad); return; }
    const b: Record<string, unknown> = { name: v.name.trim() || "Schedule", bot_path: v.bot, run_as: v.runAs || null, ...timing,
      missed_runs: v.missed, overlap: v.overlap, ...graceBody(grace), inputs, device_id: v.where === "runner" ? v.device : null, pool_id: v.where === "pool" ? v.pool : null, ...startOptsBody(opts) };
    try { const r = await api.createSchedule(b); onCreated("Created " + b.name + "." + (r.next_run ? " Next run " + when(r.next_run) + "." : "")); } catch (e) { setError(message(e)); }
  };
  const ok = !bad && !missingInputs(vars, inputs).length && v.bot && (v.where !== "runner" || v.device) && (v.where !== "pool" || v.pool) && (v.where !== "default" || v.runAs) && (v.kind !== "weekly" || v.days.length > 0)
    && (v.kind !== "monthly" || v.monthly.mode === "weekday" || v.monthly.days.length > 0) && (v.kind !== "cron" || v.cron.trim() !== "") && (v.kind !== "once" || bounds.runAt !== "");
  return (
    <Dialog open title={from ? "Copy of " + from.name : "Create schedule"} width={680} onClose={onClose} help={<HelpLinks k="dialog:schedule" label="Schedules" />} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!ok} onClick={create}>Create schedule</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} placeholder="Nightly invoice run" onChange={set("name")} />}</Field>
        <Field label="Agent (its live version)">{(id) => <Select id={id} value={v.bot} onChange={set("bot")} options={agents.length ? agents.map((a) => ({ value: a, label: agentName(a) })) : [{ value: "", label: "No agent is live yet" }]} />}</Field>
      </div>
      <Field label="Run as (credentials are checked against this person)">{(id) => <Select id={id} value={v.runAs} onChange={set("runAs")}
        options={[{ value: "", label: "The owner (you)" }, ...people.map((p) => ({ value: p.username, label: p.username + (p.device_name ? " (default runner " + p.device_name + ")" : "") }))]} />}</Field>
      <h3 className="cc-log-title">Where</h3>
      <div role="radiogroup" aria-label="Where it runs" className="cc-inline">
        {([["runner", "A runner"], ["pool", "A runner pool"], ["default", "The run-as user's default runner"]] as const).map(([k, l]) =>
          <label key={k} className="st-check-line"><input type="radio" name="where" checked={v.where === k} disabled={k === "default" && !v.runAs} onChange={() => setV((o) => ({ ...o, where: k }))} /> {l}</label>)}
      </div>
      {v.where === "runner" && <Field label="Runner">{(id) => <Select id={id} value={v.device} onChange={set("device")} options={[{ value: "", label: "Choose a runner" }, ...runners.map((r) => ({ value: r.id, label: r.name + " (" + r.status + ")" }))]} />}</Field>}
      {v.where === "pool" && <Field label="Runner pool">{(id) => <Select id={id} value={v.pool} onChange={set("pool")} options={[{ value: "", label: "Choose a pool" }, ...pools.map((p) => ({ value: p.id, label: p.name }))]} />}</Field>}
      <h3 className="cc-log-title">When</h3>
      <div className="cc-grid2">
        <Field label="Repeat">{(id) => <Select id={id} value={v.kind} onChange={set("kind")} options={[{ value: "once", label: "Once, at a time" }, { value: "every", label: "Every N minutes" }, { value: "daily", label: "Daily" },
          { value: "weekly", label: "Weekly" }, { value: "monthly", label: "Monthly" }, { value: "cron", label: "Cron expression" }]} />}</Field>
        {v.kind === "every" ? <Field label="Minutes">{(id) => <TextInput id={id} type="number" min={1} value={v.every} onChange={set("every")} />}</Field>
          : v.kind === "cron" ? <Field label="Cron expression" hint="minute hour day month weekday; Quartz: second first, ? and L, W, #">{(id) =>
            <TextInput id={id} mono value={v.cron} placeholder="0 9 * * MON-FRI" spellCheck={false} onChange={set("cron")} />}</Field>
          : v.kind === "once" ? <BoundFields kind="once" b={bounds} onChange={(x) => setBounds((o) => ({ ...o, ...x }))} />
          : <Field label="Time (HH:MM)">{(id) => <TextInput id={id} value={v.at} placeholder="08:30" onChange={set("at")} />}</Field>}
      </div>
      {v.kind !== "once" && <BoundFields kind={v.kind} b={bounds} onChange={(x) => setBounds((o) => ({ ...o, ...x }))} />}
      {v.kind === "weekly" && <div className="cc-inline" role="group" aria-label="Days">{DAYS.map((d) =>
        <label key={d} className="st-check-line"><input type="checkbox" checked={v.days.includes(d)} onChange={(e) => { const on = e.target.checked; setV((o) => ({ ...o, days: on ? [...o.days, d] : o.days.filter((x) => x !== d) })); }} /> {d.charAt(0) + d.slice(1).toLowerCase()}</label>)}</div>}
      {v.kind === "monthly" && <MonthlyFields m={v.monthly} onChange={setM} />}
      <div className="cc-grid2">
        <TimeZoneField value={v.tz} onChange={(x) => setV((o) => ({ ...o, tz: x }))} />
        <Field label="Skip the dates of a holiday calendar">{(id) => <Select id={id} value={v.cal} onChange={set("cal")} options={[{ value: "", label: "None" }, ...cals.map((c) => ({ value: c, label: c }))]} />}</Field>
      </div>
      <NextRuns api={api} timing={timing} />
      <Overlaps api={api} timing={timing} bot={v.bot} device={v.where === "runner" ? v.device : ""} pool={v.where === "pool" ? v.pool : ""} />
      <RuleFields missed={v.missed} overlap={v.overlap} grace={grace} onGrace={setGrace} onMissed={(x) => setV((o) => ({ ...o, missed: x }))} onOverlap={(x) => setV((o) => ({ ...o, overlap: x }))} />
      <StartFields o={opts} calendar={v.cal} onChange={(x) => setOpts((o) => ({ ...o, ...x }))} />
      <AgentInputs label="Inputs of the agent" inputs={vars} value={inputs} onChange={setInputs} credentials={vault} onJsonError={setBad} browse={agentFilesBrowse(files)} />
    </Dialog>
  );
}

/** A monthly schedule's days: days of the month (and the last day), or an ordinal weekday; every N months; a missing day. */
function MonthlyFields({ m, onChange }: { m: MonthlyParts; onChange: (m: Partial<MonthlyParts>) => void }) {
  const toggle = (d: string) => onChange({ days: m.days.includes(d) ? m.days.filter((x) => x !== d)
    : [...m.days, d].sort((a, b) => (a === "last" ? 99 : +a) - (b === "last" ? 99 : +b)) });
  return <div className="cc-monthly">
    <div role="radiogroup" aria-label="Monthly on" className="cc-inline">
      <label className="st-check-line"><input type="radio" name="mmode" checked={m.mode === "days"} onChange={() => onChange({ mode: "days" })} /> Days of the month</label>
      <label className="st-check-line"><input type="radio" name="mmode" checked={m.mode === "weekday"} onChange={() => onChange({ mode: "weekday" })} /> A weekday of the month</label>
    </div>
    {m.mode === "days" ? <>
      <div className="cc-mdays" role="group" aria-label="Days of the month">
        {[...Array.from({ length: 31 }, (_, i) => String(i + 1)), "last"].map((d) =>
          <button key={d} type="button" className={d === "last" ? "is-last" : ""} aria-pressed={m.days.includes(d)} aria-label={d === "last" ? "Last day" : "Day " + d}
            onClick={() => toggle(d)}>{d === "last" ? "Last day" : d}</button>)}
      </div>
    </> : <div className="cc-grid2">
      <Field label="Which">{(id) => <Select id={id} value={m.ord} onChange={(e) => onChange({ ord: e.target.value })}
        options={ORDINALS.map((o) => ({ value: o, label: o.charAt(0).toUpperCase() + o.slice(1) }))} />}</Field>
      <Field label="Weekday">{(id) => <Select id={id} value={m.wday} onChange={(e) => onChange({ wday: e.target.value })}
        options={DAYS.map((d) => ({ value: d, label: DAY_WORDS[d] }))} />}</Field>
    </div>}
    <div className="cc-grid2">
      <Field label="Every (months)">{(id) => <TextInput id={id} type="number" min={1} max={120} value={m.every} onChange={(e) => onChange({ every: e.target.value })} />}</Field>
      {m.mode === "days" && <Field label="A day the month does not have">{(id) => <Select id={id} value={m.missing} onChange={(e) => onChange({ missing: e.target.value })}
        options={[{ value: "skip", label: "Skip that month" }, { value: "last", label: "Run on the month's last day" }]} />}</Field>}
    </div>
  </div>;
}

/** The next five times a draft schedule runs, asked of One CommandCenter as the timing changes (holidays marked). */
function NextRuns({ api, timing }: { api: CrApi; timing: Record<string, unknown> }) {
  const [p, setP] = useState<SchedulePreview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const key = JSON.stringify(timing);
  useEffect(() => {
    let live = true;
    const t = setTimeout(() => api.previewSchedule(JSON.parse(key)).then((r) => { if (live) { setP(r); setError(null); } }, (e) => { if (live) { setP(null); setError(message(e)); /* the message carries the fix */ } }), 300);
    return () => { live = false; clearTimeout(t); };
  }, [api, key]);
  return <div className="cc-nextruns" aria-live="polite">
    <h3 className="cc-log-title">Next runs</h3>
    {error ? <p className="cc-nextruns-error" role="alert">{error}</p>
      : !p ? <p className="cc-none">Working them out…</p>
      : !p.next_runs.length ? <p className="cc-none">This schedule does not run again.</p>
      : <ol aria-label="Next runs">{p.next_runs.map((r) => { const l = localTime(r.local); return <li key={r.time} className={r.holiday ? "is-holiday" : ""}>
        <span>{l.text}</span> <span className="cc-none">{l.offset}</span>{r.holiday && <span className="cc-tag">holiday, skipped</span>}</li>; })}</ol>}
  </div>;
}

/** A schedule: what can change in place (name, timing, calendar, owner, run-as, the two rules; timing since 29 Nov 2026) and its history. */
export function EditSchedule({ api, s, manage, runsOn, runners = [], pools = [], onClose, onCopy, onSaved }: { api: CrApi; s: Schedule; manage: boolean; runsOn: string;
  runners?: Runner[]; pools?: RunnerPool[]; onClose: () => void; onCopy: () => void; onSaved: (t: string) => void }) {
  const [v, setV] = useState({ name: s.name, cal: s.holiday_calendar ?? "", owner: s.created_by ?? "", runAs: s.run_as ?? "", missed: s.missed_runs ?? "once", overlap: s.overlap ?? "allow",
    grace: s.missed_grace_minutes ? String(s.missed_grace_minutes) : "" });
  // run review S13: the agent, where it runs and its inputs changed in place (they were a copy and a delete)
  const [changeWhat, setChangeWhat] = useState(false);
  const [w, setW] = useState({ bot: s.bot_path, where: s.pool_id ? "pool" : s.device_id ? "runner" : "default", device: s.device_id ?? "", pool: s.pool_id ?? "" });
  const [inputs, setInputs] = useState<Record<string, unknown>>(() => startInputs(s.inputs));
  const [agents, setAgents] = useState<string[]>([]);
  const [vars, setVars] = useState<FlowVariable[] | null>(null);
  const [files, setFiles] = useState<string[]>([]);
  const [bad, setBad] = useState<string | null>(null);
  const vault = useMemo(() => vaultRefsFrom(api), [api]);
  useEffect(() => {
    if (!changeWhat) return;
    api.liveAgents().then((b) => setAgents([...new Set([s.bot_path, ...b.map((x) => x.path)])]), (e) => reportMinor("the list of agents", e));
  }, [api, changeWhat, s.bot_path]);
  useEffect(() => {
    if (!changeWhat || !w.bot) return;
    api.agentFlow(w.bot, "production").then((r) => { setVars((r.flow.variables ?? []).filter((x) => x.direction === "input" || x.direction === "in_out")); setFiles(filesOf(r.flow)); },
      (e) => { setVars(null); reportMinor("the agent's inputs", e); });
  }, [api, changeWhat, w.bot]);
  const [changeTiming, setChangeTiming] = useState(false);
  const [bounds, setBounds] = useState<Bounds>(() => boundsOf(s));
  const [opts, setOpts] = useState<StartOpts>(() => startOptsOf(s));
  const [t, setT] = useState({ kind: s.kind ?? "daily", every: String(s.every_minutes ?? 60), at: s.at_time ?? "08:30", days: (s.days ?? "MON,TUE,WED,THU,FRI").split(",").filter(Boolean),
    monthly: parseMonthly(s.kind === "monthly" ? s.rule : null), cron: s.kind === "cron" ? s.rule ?? "" : "0 9 * * MON-FRI", tz: s.time_zone ?? "UTC" });
  const timing = useMemo(() => {
    const x: Record<string, unknown> = { kind: t.kind, time_zone: t.tz.trim(), holiday_calendar: v.cal || null, ...boundsTiming(t.kind, bounds) };
    if (t.kind === "every") x.every_minutes = parseInt(t.every, 10); else if (t.kind !== "cron" && t.kind !== "once") x.at_time = t.at;
    if (t.kind === "weekly") x.days = t.days.join(",");
    if (t.kind === "monthly") x.rule = monthlyRule(t.monthly);
    if (t.kind === "cron") x.rule = t.cron.trim();
    return x;
  }, [t, v.cal, bounds]);
  const setTk = (k: keyof typeof t) => (e: { target: { value: string } }) => { const x = e.target.value; setT((o) => ({ ...o, [k]: x })); };
  const [cals, setCals] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.calendars().then((c) => setCals(c.map((x) => x.name)), (e) => reportMinor("the business calendars", e)); }, [api]);
  const save = () => {
    if (changeWhat && bad) { setError(bad); return; }
    const b: Record<string, unknown> = { name: v.name.trim(), holiday_calendar: v.cal || null, run_as: v.runAs.trim() || null, missed_runs: v.missed, overlap: v.overlap, ...graceBody(v.grace),
      ...(changeTiming ? timing : {}), ...startOptsBody(opts),
      ...(changeWhat ? { bot_path: w.bot, device_id: w.where === "runner" ? w.device : null, pool_id: w.where === "pool" ? w.pool : null, inputs } : {}) };
    if (v.owner.trim() && v.owner.trim() !== s.created_by) b.owner = v.owner.trim();
    api.updateSchedule(s.id, b).then(() => onSaved("Saved " + v.name.trim() + "."), (e) => setError(message(e)));
  };
  return (
    <Dialog open title={"Schedule " + s.name} width={760} onClose={onClose} help={<HelpLinks k="dialog:schedule" label="Schedules" />} footer={manage ? <>
      <Button kind="secondary" onClick={() => api.setScheduleEnabled(s.id, !s.enabled).then(() => onSaved((s.enabled ? "Disabled " : "Enabled ") + s.name + "."), (e) => setError(message(e)))}>{s.enabled ? "Disable" : "Enable"}</Button>
      <Button kind="secondary" onClick={onCopy}>Copy as a new schedule</Button>
      <span className="st-bar-fill" /><Button kind="primary" onClick={save}>Save changes</Button></> : null}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <dl className="cc-facts">
        <dt>Agent</dt><dd>{s.bot_path}</dd>
        <dt>Runs on</dt><dd>{runsOn}</dd>
        <dt>Repeats</dt><dd>{repeats(s)}</dd>
        <dt>Next run</dt><dd>{s.enabled ? when(s.next_run) : "Disabled"}</dd>
        <dt>Last run</dt><dd>{s.last_run ? when(s.last_run) : "Never"}</dd>
        {s.last_skipped && <><dt>Last skipped</dt><dd>{when(s.last_skipped)}{s.last_skip_reason ? ": " + s.last_skip_reason : ""}</dd></>}
      </dl>
      {manage && <label className="cc-switch"><input type="checkbox" role="switch" aria-label="Change what it runs and where" checked={changeWhat} onChange={(e) => setChangeWhat(e.target.checked)} />
        <span className="cc-switch-track" aria-hidden="true" />Change what it runs and where</label>}
      {changeWhat && <div aria-label="What it runs and where">
        <div className="cc-grid2">
          <Field label="Agent (its live version)">{(id) => <Select id={id} value={w.bot} onChange={(e) => { const x = e.target.value; setW((o) => ({ ...o, bot: x })); setInputs({}); }}
            options={(agents.length ? agents : [s.bot_path]).map((a) => ({ value: a, label: agentName(a) }))} />}</Field>
          <Field label="Where it runs">{(id) => <Select id={id} value={w.where} onChange={(e) => { const x = e.target.value; setW((o) => ({ ...o, where: x })); }} searchable={false}
            options={[{ value: "runner", label: "A runner" }, { value: "pool", label: "A runner pool" }, ...(v.runAs || s.run_as ? [{ value: "default", label: "The run-as person's default runner" }] : [])]} />}</Field>
          {w.where === "runner" && <Field label="Runner">{(id) => <Select id={id} value={w.device} onChange={(e) => { const x = e.target.value; setW((o) => ({ ...o, device: x })); }}
            options={[{ value: "", label: "Choose a runner" }, ...runners.map((r) => ({ value: r.id, label: r.name + " (" + r.status + ")" })), ...(w.device && !runners.some((r) => r.id === w.device) ? [{ value: w.device, label: runsOn }] : [])]} />}</Field>}
          {w.where === "pool" && <Field label="Runner pool">{(id) => <Select id={id} value={w.pool} onChange={(e) => { const x = e.target.value; setW((o) => ({ ...o, pool: x })); }}
            options={[{ value: "", label: "Choose a pool" }, ...pools.map((p) => ({ value: p.id, label: p.name })), ...(w.pool && !pools.some((p) => p.id === w.pool) ? [{ value: w.pool, label: runsOn }] : [])]} />}</Field>}
        </div>
        <AgentInputs label="Inputs of the agent" inputs={vars} value={inputs} onChange={setInputs} credentials={vault} onJsonError={setBad} browse={agentFilesBrowse(files)} />
      </div>}
      {manage && <label className="cc-switch"><input type="checkbox" role="switch" aria-label="Change when it runs" checked={changeTiming} onChange={(e) => setChangeTiming(e.target.checked)} />
        <span className="cc-switch-track" aria-hidden="true" />Change when it runs</label>}
      {changeTiming && <div aria-label="When it runs">
        <div className="cc-grid2">
          <Field label="Repeat">{(id) => <Select id={id} value={t.kind} onChange={setTk("kind")} options={[{ value: "once", label: "Once, at a time" }, { value: "every", label: "Every N minutes" }, { value: "daily", label: "Daily" },
            { value: "weekly", label: "Weekly" }, { value: "monthly", label: "Monthly" }, { value: "cron", label: "Cron expression" }]} />}</Field>
          {t.kind === "every" ? <Field label="Minutes">{(id) => <TextInput id={id} type="number" min={1} value={t.every} onChange={setTk("every")} />}</Field>
            : t.kind === "cron" ? <Field label="Cron expression">{(id) => <TextInput id={id} mono value={t.cron} spellCheck={false} onChange={setTk("cron")} />}</Field>
            : t.kind === "once" ? <BoundFields kind="once" b={bounds} onChange={(x) => setBounds((o) => ({ ...o, ...x }))} />
            : <Field label="Time (HH:MM)">{(id) => <TextInput id={id} value={t.at} onChange={setTk("at")} />}</Field>}
        </div>
        {t.kind !== "once" && <BoundFields kind={t.kind} b={bounds} onChange={(x) => setBounds((o) => ({ ...o, ...x }))} />}
        {t.kind === "weekly" && <div className="cc-inline" role="group" aria-label="Days">{DAYS.map((d) =>
          <label key={d} className="st-check-line"><input type="checkbox" checked={t.days.includes(d)} onChange={(e) => { const on = e.target.checked; setT((o) => ({ ...o, days: on ? [...o.days, d] : o.days.filter((x) => x !== d) })); }} /> {d.charAt(0) + d.slice(1).toLowerCase()}</label>)}</div>}
        {t.kind === "monthly" && <MonthlyFields m={t.monthly} onChange={(m) => setT((o) => ({ ...o, monthly: { ...o.monthly, ...m } }))} />}
        <TimeZoneField value={t.tz} onChange={(x) => setT((o) => ({ ...o, tz: x }))} />
        <NextRuns api={api} timing={timing} />
        <Overlaps api={api} timing={timing} bot={s.bot_path} device={s.device_id ?? ""} pool={s.pool_id ?? ""} id={s.id} />
      </div>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} disabled={!manage} onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
        <Field label="Skip the dates of a holiday calendar">{(id) => <Select id={id} value={v.cal} disabled={!manage} onChange={(e) => setV({ ...v, cal: e.target.value })} options={[{ value: "", label: "None" }, ...cals.map((c) => ({ value: c, label: c }))]} />}</Field>
        <Field label="Owner (runs use the owner's permissions)">{(id) => <TextInput id={id} value={v.owner} disabled={!manage} onChange={(e) => setV({ ...v, owner: e.target.value })} />}</Field>
        <Field label="Run as (empty: the owner)">{(id) => <TextInput id={id} value={v.runAs} disabled={!manage} onChange={(e) => setV({ ...v, runAs: e.target.value })} />}</Field>
      </div>
      <RuleFields missed={v.missed} overlap={v.overlap} grace={v.grace} disabled={!manage} onGrace={(x) => setV({ ...v, grace: x })} onMissed={(x) => setV({ ...v, missed: x })} onOverlap={(x) => setV({ ...v, overlap: x })} />
      <StartFields o={opts} calendar={v.cal} disabled={!manage} onChange={(x) => setOpts((o) => ({ ...o, ...x }))} />
      <UpcomingRuns api={api} s={s} manage={manage} />
      <History api={api} id={s.id} />
    </Dialog>
  );
}

/**
 * Overlaps (29 Nov 2026): runs of other enabled schedules on the same runner or pool that this schedule's runs would
 * overlap in the next 7 days, each run taken as long as its agent's runs usually take. Nothing shows when there are none.
 */
function Overlaps({ api, timing, bot, device, pool, id }: { api: CrApi; timing: Record<string, unknown>; bot: string; device: string; pool: string; id?: string }) {
  const [c, setC] = useState<ScheduleConflicts | null>(null);
  const key = JSON.stringify({ ...timing, bot_path: bot, device_id: device || null, pool_id: pool || null, id: id ?? null });
  useEffect(() => {
    let live = true;
    if (!device && !pool) { setC(null); return; }
    const t = setTimeout(() => api.scheduleConflicts(JSON.parse(key)).then((r) => { if (live) setC(r); }, () => { if (live) setC(null); }), 400);
    return () => { live = false; clearTimeout(t); };
  }, [api, key, device, pool]);
  if (!c || !c.conflicts.length) return null;
  const names = [...new Set(c.conflicts.map((x) => x.schedule))];
  return <div className="cc-nextruns" role="note" aria-label="Overlapping schedules">
    <p className="st-alert">Its runs would overlap {names.join(", ")} on the same {pool ? "pool" : "runner"} ({c.conflicts.length}{c.conflicts.length >= 20 ? "+" : ""} times in the
      next 7 days, taking about {c.minutes} minutes a run). Runs then wait for the runner, or are skipped when set to skip overlapping runs.</p>
    <ol>{c.conflicts.slice(0, 3).map((x) => <li key={x.at + x.schedule_id}>{when(x.at)}: {x.schedule} at {when(x.theirs_at)}</li>)}</ol>
  </div>;
}

/** A time as a datetime-local field holds it, in the viewer's own time (to the minute). */
const localInput = (iso: string) => { const d = new Date(iso); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 16); };

/**
 * Upcoming runs (29 Nov 2026, step 4 of the pending list; design A on the canvas): the schedule's next runs as they will
 * happen. One run can be skipped or moved to another time, with a reason kept in the history; the timing stays as it is.
 * A move shows the other schedules it would overlap before it is saved. Undo puts the run back at its own time.
 */
function UpcomingRuns({ api, s, manage }: { api: CrApi; s: Schedule; manage: boolean }) {
  const [u, setU] = useState<ScheduleUpcoming | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);
  const [form, setForm] = useState<{ run: ScheduleUpcomingRun; change: "skip" | "move"; to: string; reason: string } | null>(null);
  const [overlap, setOverlap] = useState<ScheduleConflicts["conflicts"]>([]);
  const load = useCallback(() => api.scheduleUpcoming(s.id).then((x) => { setU(x); setError(null); }, (e) => setError(message(e))), [api, s.id]);
  useEffect(() => { load(); }, [load]);
  const toIso = form && form.change === "move" && form.to && !isNaN(Date.parse(form.to)) ? new Date(form.to).toISOString() : null;
  const at = form?.run.time;
  useEffect(() => {   // a move's overlaps with other schedules, while the time is picked
    let live = true;
    setOverlap([]);
    if (!at || !toIso) return;
    const t = setTimeout(() => api.changeScheduleRun(s.id, { change: "move", at, to: toIso, check: true })
      .then((r) => { if (live) setOverlap(r.conflicts); }, () => { if (live) setOverlap([]); }), 400);
    return () => { live = false; clearTimeout(t); };
  }, [api, s.id, at, toIso]);
  const save = () => {
    if (!form) return;
    const b = { change: form.change, at: form.run.time, reason: form.reason.trim() || undefined, ...(toIso ? { to: toIso } : {}) };
    api.changeScheduleRun(s.id, b).then(() => { setDone(form.change === "skip" ? "Skipped the run of " + when(form.run.time) + "." : "Moved the run of " + when(form.run.time) + " to " + when(toIso!) + ".");
      setForm(null); load(); }, (e) => setError(message(e)));
  };
  const undo = (r: ScheduleUpcomingRun) => api.undoScheduleRunChange(s.id, r.change_id!)
    .then(() => { setDone("Undone: the run is back at its own time."); load(); }, (e) => setError(message(e)));
  const original = (r: ScheduleUpcomingRun) => r.moved_from ?? r.time;
  return <div aria-label="Upcoming runs">
    <h3 className="cc-log-title">Upcoming runs</h3>
    {error && <p className="st-alert" role="alert">{error}</p>}
    {done && <p className="cc-none" role="status">{done}</p>}
    {!u ? <p className="cc-none">Loading…</p> : !u.runs.length ? <p className="cc-none">This schedule does not run again.</p> : <>
      <p className="st-muted">{u.can_change ? "A change applies to that one run only; the timing stays as it is." : "This schedule repeats every few minutes, so single runs cannot be skipped or moved; disable it for a while instead."}</p>
      <table className="cc-table cc-no-filter" aria-label="Upcoming runs"><thead><tr><th>When</th><th>Change</th><th>Why</th>{manage && u.can_change && <th>Actions</th>}</tr></thead>
        <tbody>{u.runs.map((r) => <tr key={r.time + (r.change_id ?? "")} className={form && original(form.run) === original(r) ? "is-selected" : ""}>
          <td>{r.change === "skipped" ? <s>{when(r.time)}</s> : when(r.time)}</td>
          <td>{r.change === "skipped" ? "Skipped" : r.change === "moved" ? "Moved from " + when(r.moved_from!) : r.holiday ? "Holiday, skipped" : ""}</td>
          <td>{r.reason ?? ""}{r.by ? (r.reason ? " (" + r.by + ")" : r.by) : ""}</td>
          {manage && u.can_change && <td>{r.change_id ? <Button onClick={() => undo(r)}>Undo</Button>
            : <span className="cc-inline"><Button onClick={() => setForm({ run: r, change: "skip", to: "", reason: "" })}>Skip</Button>
              <Button onClick={() => setForm({ run: r, change: "move", to: localInput(r.time), reason: "" })}>Move…</Button></span>}</td>}
        </tr>)}</tbody></table></>}
    {form && <div className="cc-nextruns" role="group" aria-label={form.change === "skip" ? "Skip this run" : "Move this run"}>
      <b>{form.change === "skip" ? "Skip" : "Move"} the run of {when(form.run.time)}</b>
      <div className="cc-grid2">
        {form.change === "move" && <Field label="To (your time)">{(id) => <TextInput id={id} type="datetime-local" value={form.to} onChange={(e) => setForm({ ...form, to: e.target.value })} />}</Field>}
        <Field label="Why (kept in the history)">{(id) => <TextInput id={id} value={form.reason} maxLength={500} onChange={(e) => setForm({ ...form, reason: e.target.value })} />}</Field>
      </div>
      {overlap.length > 0 && <p className="st-alert" role="note">Would overlap {[...new Set(overlap.map((x) => x.schedule))].join(", ")} on the same {s.pool_id ? "pool" : "runner"} at {when(overlap[0].theirs_at)}.</p>}
      <div className="cc-inline"><span className="st-bar-fill" /><Button onClick={() => setForm(null)}>Cancel</Button>
        <Button kind="primary" disabled={form.change === "move" && !form.to} onClick={save}>{form.change === "skip" ? "Skip this run" : "Move this run"}</Button></div>
    </div>}
  </div>;
}

/** What a history row adds: a skipped or moved run as its times and reason, with who did it; other details as they are. */
function historyDetails(r: ScheduleHistoryRow): string {
  let d: { at?: string; to?: string; reason?: string } | null = null;
  if (r.details && r.what.includes("one run")) try { d = JSON.parse(String(r.details)); } catch { d = null; }
  const who = r.by ? " · " + r.by : "";
  if (d && d.at) return when(d.at) + (d.to ? " → " + when(d.to) : "") + (d.reason ? " · " + d.reason : "") + who;
  return (r.details ? String(r.details).slice(0, 120) : "") + who;
}

/** A schedule's history (29 Nov 2026): the runs it started and the times it did not start one, newest first. */
const HISTORY_PAGE = 30;
function History({ api, id }: { api: CrApi; id: string }) {
  const [rows, setRows] = useState<ScheduleHistoryRow[] | null>(null);
  const [more, setMore] = useState(false);
  useEffect(() => { api.scheduleHistory(id, HISTORY_PAGE).then((r) => { setRows(r); setMore(r.length >= HISTORY_PAGE); }, (e) => { setRows([]); reportMinor("the schedule's history", e); }); }, [api, id]);
  // run review S13: older entries a page at a time
  const next = () => api.scheduleHistory(id, HISTORY_PAGE, rows?.length ?? 0).then((r) => { setRows((o) => [...(o ?? []), ...r]); setMore(r.length >= HISTORY_PAGE); }, (e) => reportMinor("the schedule's history", e));
  return <div aria-label="History">
    <h3 className="cc-log-title">History</h3>
    {!rows ? <p className="cc-none">Loading…</p> : !rows.length ? <p className="cc-none">Nothing yet.</p>
      : <table className="cc-table cc-no-filter" aria-label="Schedule history"><thead><tr><th>When</th><th>What</th><th>Result</th></tr></thead>
        <tbody>{rows.map((r, i) => <tr key={i}><td>{when(r.at)}</td>
          <td>{r.run_id ? <a href={"#/activity?run=" + encodeURIComponent(r.run_id)}>Run</a> : r.what}</td>
          <td>{r.status ?? historyDetails(r)}</td></tr>)}</tbody></table>}
    {more && <Button kind="plain" onClick={next}>Show older</Button>}
  </div>;
}

/** A weekend as short day names, e.g. "Sat, Sun"; "none" when every day is a working day. */
export const weekendText = (w?: string[]) => { const d = w ?? ["SAT", "SUN"]; return d.length ? d.map((x) => x.charAt(0) + x.slice(1).toLowerCase()).join(", ") : "none"; };

/**
 * Holiday calendars: named lists of dates schedules skip. Since gap
 * G34 a calendar also has a weekend (its working week): agents' working-day steps in Date and time skip both.
 */
function Calendars({ api, manage, onClose, onNotice }: { api: CrApi; manage: boolean; onClose: () => void; onNotice: (t: string) => void }) {
  const [cals, setCals] = useState<HolidayCalendar[] | null>(null);
  const [name, setName] = useState("");
  const [dates, setDates] = useState("");
  const [weekend, setWeekend] = useState<string[]>(["SAT", "SUN"]);
  const [error, setError] = useState<string | null>(null);
  const read = useCallback(() => api.calendars().then(setCals, (e) => setError(message(e))), [api]);
  useEffect(() => { read(); }, [read]);
  const today = new Date().toISOString().slice(0, 10);
  const allWeekend = weekend.length === DAYS.length;
  return (
    <Dialog open title="Holiday calendars" width={680} onClose={onClose} help={<HelpLinks k="dialog:holiday-calendars" label="Holiday calendars" />} footer={manage ? <Button kind="primary" disabled={!name.trim() || allWeekend}
      onClick={() => api.saveCalendar(name.trim(), dates.split(/[\s,;]+/).filter(Boolean), DAYS.filter((d) => weekend.includes(d)))
        .then(() => { onNotice("Saved the calendar " + name.trim() + "."); setName(""); setDates(""); setWeekend(["SAT", "SUN"]); read(); }, (e) => setError(message(e)))}>Save calendar</Button> : null}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <table className="st-table" aria-label="Calendars">
        <thead><tr><th scope="col">Calendar</th><th scope="col">Dates</th><th scope="col">Weekend</th><th scope="col">Used by</th><th scope="col">Last modified</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
        <tbody>
          {(cals ?? []).map((c) => <tr key={c.name}><td>{c.name}</td><td>{c.dates.length} dates{c.dates.length ? " (next " + (c.dates.filter((d) => !d.startsWith("*-")).find((d) => d >= today) ?? (c.dates.some((d) => d.startsWith("*-")) ? "yearly" : "none")) + ")" : ""}</td>
            <td>{weekendText(c.weekend)}</td>
            <td>{c.used_by ? c.used_by + (c.used_by === 1 ? " schedule" : " schedules") : "None"}</td>
            <td>{when(c.updated)}{c.updated_by ? " by " + c.updated_by : ""}</td>
            <td>{manage && <span className="cc-inline"><Button kind="plain" onClick={() => { setName(c.name); setDates(c.dates.join("\n")); setWeekend(c.weekend ?? ["SAT", "SUN"]); }}>Edit</Button>
              <Button kind="plain" disabled={!!c.used_by} title={c.used_by ? "Schedules use this calendar: choose another calendar on them first" : undefined}
                onClick={() => { if (confirm("Delete the calendar " + c.name + "? This cannot be undone.")) api.deleteCalendar(c.name).then(() => { onNotice("Deleted the calendar " + c.name + "."); read(); }, (e) => setError(message(e))); }}>Delete</Button></span>}</td></tr>)}
          {cals && !cals.length && <tr><td colSpan={6} className="st-muted">No holiday calendars yet.</td></tr>}
        </tbody>
      </table>
      {manage && <>
        <h3 className="cc-log-title">Add or change a calendar</h3>
        <Field label="Name">{(id) => <TextInput id={id} value={name} placeholder="For example: Office closed days" onChange={(e) => setName(e.target.value)} />}</Field>
        <Field label="Dates (YYYY-MM-DD; *-MM-DD for the same day every year; one per line or separated by commas)">{(id) => <TextArea id={id} rows={4} value={dates} placeholder={"*-01-01\n2027-03-15"} onChange={(e) => setDates(e.target.value)} />}</Field>
        <label className="cc-inline st-muted">Add dates from a file (calendar .ics, or .csv / .txt with one date per line):
          <input type="file" accept=".ics,.csv,.txt,text/calendar,text/csv,text/plain" aria-label="Add dates from a file" onChange={(e) => {
            const f = e.target.files?.[0];
            if (f) readTextFile(f).then((t) => { const found = datesFromFile(t); setDates((d) => [...new Set([...d.split(/[\s,;]+/).filter(Boolean), ...found])].sort().join("\n"));
              onNotice(found.length ? "Added " + found.length + " dates from " + f.name + "; save the calendar to keep them." : "No dates found in " + f.name + "."); });
            e.target.value = "";
          }} /></label>
        <div className="cc-inline" role="group" aria-label="Weekend days">
          <span className="st-muted">Weekend (not working days):</span>
          {DAYS.map((d) => <label key={d} className="st-check-line"><input type="checkbox" checked={weekend.includes(d)}
            onChange={(e) => setWeekend(e.target.checked ? [...weekend, d] : weekend.filter((x) => x !== d))} /> {d.charAt(0) + d.slice(1).toLowerCase()}</label>)}
        </div>
        <p className="st-muted">{allWeekend ? "Leave at least one working day in the week." : "Schedules skip the dates. Agents' working-day steps (Date and time: Add working days, "
          + "Count working days, Next working day, Is working day) skip the dates and the weekend."}</p>
      </>}
    </Dialog>
  );
}

/** Run review S10: the dates of a calendar file: DTSTART of each event (.ics), or any YYYY-MM-DD in the text (.csv, .txt). */
export function datesFromFile(text: string): string[] {
  const out = new Set<string>();
  if (/BEGIN:VCALENDAR/i.test(text)) {
    for (const m of text.matchAll(/^DTSTART[^:\r\n]*:(\d{4})(\d{2})(\d{2})/gim)) out.add(m[1] + "-" + m[2] + "-" + m[3]);
  } else {
    for (const m of text.matchAll(/\b(\d{4})-(\d{2})-(\d{2})\b/g)) out.add(m[1] + "-" + m[2] + "-" + m[3]);
  }
  return [...out].sort();
}

function OwnerDialog({ count, onClose, onSave }: { count: number; onClose: () => void; onSave: (owner: string) => Promise<void> }) {
  const [owner, setOwner] = useState("");
  const [error, setError] = useState<string | null>(null);
  return (
    <Dialog open title="Change owner" width={420} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!owner.trim()} onClick={() => onSave(owner.trim()).catch((e) => setError(message(e)))}>Change owner</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <Field label={"New owner (user name) for " + count + " schedule" + (count === 1 ? "" : "s")}>{(id) => <TextInput id={id} value={owner} onChange={(e) => setOwner(e.target.value)} />}</Field>
      <p className="st-muted">Scheduled runs use the owner's permissions and vault access.</p>
    </Dialog>
  );
}

/** Run review S13: the selected schedules moved to a runner or pool, given a holiday calendar, or a time zone. */
function BulkChange({ api, what, count, runners, pools, onClose, onSave }: { api: CrApi; what: "runner" | "calendar" | "time_zone"; count: number; runners: Runner[]; pools: RunnerPool[];
  onClose: () => void; onSave: (b: { device_id?: string | null; pool_id?: string | null; holiday_calendar?: string | null; time_zone?: string }) => Promise<void> }) {
  const [value, setValue] = useState(what === "time_zone" ? Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC" : "");
  const [cals, setCals] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { if (what === "calendar") api.calendars().then((c) => setCals(c.map((x) => x.name)), (e) => reportMinor("the business calendars", e)); }, [api, what]);
  const title = what === "runner" ? "Change runner" : what === "calendar" ? "Holiday calendar" : "Time zone";
  const body = what === "runner" ? (value.startsWith("pool:") ? { device_id: null, pool_id: value.slice(5) } : { device_id: value.slice(7), pool_id: null })
    : what === "calendar" ? { holiday_calendar: value || null } : { time_zone: value };
  const n = count + " schedule" + (count === 1 ? "" : "s");
  return (
    <Dialog open title={title} width={440} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={what !== "calendar" && !value} onClick={() => onSave(body).catch((e) => setError(message(e)))}>Change {n}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {what === "runner" && <Field label={"Runner or pool for " + n}>{(id) => <Select id={id} value={value} onChange={(e) => setValue(e.target.value)}
        options={[{ value: "", label: "Choose" }, ...runners.map((r) => ({ value: "runner:" + r.id, label: r.name + " (" + r.status + ")" })), ...pools.map((p) => ({ value: "pool:" + p.id, label: "Pool " + p.name }))]} />}</Field>}
      {what === "calendar" && <Field label={"Skip the dates of (for " + n + ")"}>{(id) => <Select id={id} value={value} onChange={(e) => setValue(e.target.value)}
        options={[{ value: "", label: "None" }, ...cals.map((c) => ({ value: c, label: c }))]} />}</Field>}
      {what === "time_zone" && <TimeZoneField value={value} onChange={setValue} />}
      <p className="st-muted">{what === "time_zone" ? "Their next runs are worked out again in this time zone." : what === "runner" ? "Each is checked: a schedule you may not change is listed and left as it is." : "Their next runs skip the calendar's dates."}</p>
    </Dialog>
  );
}

/** A day as YYYY-MM-DD in the browser's time zone. */
const localDay = (d: Date) => d.getFullYear() + "-" + String(d.getMonth() + 1).padStart(2, "0") + "-" + String(d.getDate()).padStart(2, "0");

/**
 * Run review S14: every schedule's runs for a day or a week, a row per runner or pool, each run as long as its agent's
 * runs usually take; runs that overlap on the same runner are marked. Click a run to open its schedule.
 */
function Timeline({ api, runners, pools, onClose, onOpen }: { api: CrApi; runners: Runner[]; pools: RunnerPool[]; onClose: () => void; onOpen: (id: string) => void }) {
  const [from, setFrom] = useState(() => localDay(new Date()));   // the person's own day, not the UTC one
  const [days, setDays] = useState(1);
  const [t, setT] = useState<ScheduleTimeline | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { setT(null); setError(null); api.scheduleTimeline(new Date(from + "T00:00:00").toISOString(), days).then(setT, (e) => setError(message(e))); }, [api, from, days]);
  const start = new Date(from + "T00:00:00").getTime(), span = days * 86_400_000;
  const place = (r: ScheduleTimeline["runs"][number]) => r.pool_id ? "Pool " + (pools.find((p) => p.id === r.pool_id)?.name ?? r.pool_id)
    : r.device_id ? runners.find((x) => x.id === r.device_id)?.name ?? r.device_id : "A person's default runner";
  const rows = useMemo(() => {
    const m = new Map<string, (ScheduleTimeline["runs"][number] & { clash: boolean })[]>();
    for (const r of t?.runs ?? []) { const k = place(r); m.set(k, [...(m.get(k) ?? []), { ...r, clash: false }]); }
    for (const runs of m.values()) {
      runs.sort((a, b) => a.at.localeCompare(b.at));
      // a pool has several runners, so only runs on one runner can clash; each run is checked against the longest one before it
      let last: (typeof runs)[number] | null = null, end = 0;
      for (const r of runs) {
        const at = new Date(r.at).getTime();
        if (!r.pool_id && last && at < end) { r.clash = true; last.clash = true; }
        if (at + r.minutes * 60_000 > end) { end = at + r.minutes * 60_000; last = r; }
      }
    }
    return [...m.entries()].sort((a, b) => a[0].localeCompare(b[0]));
  }, [t, runners, pools]);   // eslint-disable-line react-hooks/exhaustive-deps
  const ticks = days === 1 ? [0, 3, 6, 9, 12, 15, 18, 21].map((h) => ({ at: h / 24, label: String(h).padStart(2, "0") + ":00" }))
    : Array.from({ length: days }, (_, i) => ({ at: i / days, label: new Date(start + i * 86_400_000).toLocaleDateString(undefined, { weekday: "short", day: "numeric" }) }));
  const clashes = rows.reduce((n, [, r]) => n + r.filter((x) => x.clash).length, 0);
  return (
    <Dialog open title="Schedules timeline" width={980} onClose={onClose} footer={<Button kind="primary" onClick={onClose}>Close</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-inline">
        <Field label="From">{(id) => <TextInput id={id} type="date" value={from} onChange={(e) => e.target.value && setFrom(e.target.value)} />}</Field>
        <Field label="Show">{(id) => <Select id={id} value={String(days)} searchable={false} onChange={(e) => setDays(parseInt(e.target.value, 10))} options={[{ value: "1", label: "One day" }, { value: "7", label: "One week" }]} />}</Field>
        {t && <span className="cc-list-count" role="status">{t.runs.length} run{t.runs.length === 1 ? "" : "s"}{t.cut ? " (first ones only)" : ""}{clashes ? " · " + clashes + " overlapping on the same runner" : ""}</span>}
      </div>
      {!t ? !error && <p className="cc-none" role="status">Loading…</p> : !rows.length ? <p className="cc-none">No schedule runs in this time.</p> :
        <div className="cc-timeline-grid" role="table" aria-label="Schedules timeline">
          <div className="cc-tl-row cc-tl-head" role="row"><span role="columnheader">Runner</span><span className="cc-tl-track" role="columnheader">
            {ticks.map((x) => <span key={x.label} className="cc-tl-tick" style={{ left: x.at * 100 + "%" }}>{x.label}</span>)}</span></div>
          {rows.map(([k, runs]) => <div key={k} className="cc-tl-row" role="row"><span role="rowheader" title={k}>{k}</span>
            <span className="cc-tl-track" role="cell">{runs.map((r, i) => {
              const left = Math.max(0, (new Date(r.at).getTime() - start) / span), width = Math.max(0.004, Math.min(1 - left, r.minutes * 60_000 / span));
              return <button key={i} type="button" className={"cc-tl-run" + (r.clash ? " is-clash" : "")} style={{ left: left * 100 + "%", width: width * 100 + "%" }}
                title={r.schedule + " · " + when(r.at) + " · about " + r.minutes + " min" + (r.clash ? " · overlaps another run" : "")}
                aria-label={r.schedule + " at " + when(r.at) + (r.clash ? ", overlaps another run" : "")} onClick={() => onOpen(r.schedule_id)} />;
            })}</span></div>)}
        </div>}
    </Dialog>
  );
}
