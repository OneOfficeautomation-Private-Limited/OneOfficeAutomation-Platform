import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import type { AiCall, BulkResult, CrApi, CrUser, Run, RunEvent, RunSource, RunTraceData, Schedule } from "../api/cr";
import { AiFeedback, Button, ChoiceFilter, DateRange, Dialog, HelpButton, IconTile, PrincipalPicker, principalDirectory, Select, TextInput, choiceHas, choiceParam, choiceText, choicesOf, rangeFrom, rangeParams, rangeWords, usePersistent, type HelpTopic, reportMinor, PageError,
  FilterSummary, GroupBy, Pager, addressQuery, chipsOf, groupChoice, groupedRows, periodChip, setAddressKeys, useFolded, useListState, useRowsPerPage, type GroupChoice } from "../components";
import { RefreshButton, RowMenu, rowClick, when as whenLong, CloseView, costText, bulkProblems } from "./ListParts";
/** A run's time, short enough for the list at 1366 px: "13 Nov, 08:49" (the year only when it is not this year); in full on hover. */
function when(t?: string | null) {
  if (!t) return "";
  const d = new Date(t);
  if (isNaN(d.getTime())) return whenLong(t);
  const sameYear = d.getFullYear() === new Date().getFullYear();
  return d.toLocaleDateString(undefined, { day: "numeric", month: "short", ...(sameYear ? {} : { year: "numeric" }) }) + ", " + d.toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit", hour12: false });
}
import { repeats } from "./Schedules";
import { logFields } from "../studio/flowEdit";
import { SuspendedRuns, waitsFor } from "./SuspendedRuns";
import { PageIntro } from "../shell/PageIntro";
import "../modules/insights/consoleApi";
import { errorLink } from "../components/errorLink";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { TraceWaterfall, subRunLabel } from "./RunTrace";
import { WhyFailedAnswer, useWhyFailed } from "./WhyFailed";
import { csvCell } from "../components/csv";
import { RunFailures } from "./RunFailures";

/**
 * Run > Agent activity (In progress, Scheduled, Historical), with job details
 * (input and output arguments, the log, why it ended) and a live session log and request-stop (reviewed
 * 31 Oct 2026). A summary row; tabs: In progress (queued and running, refreshed
 * every 5 seconds), Scheduled (each schedule's next run), Suspended (long-running agents waiting, G36) and Completed (a chosen period, the last 90 days unless
 * changed); filters; a column chooser; selected runs paused, resumed, stopped, run again or exported; a run's view
 * with its progress, steps, log, variables, inputs and outputs and AI calls, followed live while it runs.
 * A run opens from a link: #/activity?run=<id>.
 * Laid out as the design plan's step 7 (approved on the canvas 31 Oct 2026): the list pattern with the summary as one
 * strip of figures, completed runs grouped by day with why each ended, and a run in a side panel beside the list
 * (Newer / Older; why it failed first, with its step and whether a retry helps; the steps as a nested list).
 * Review round 2 (31 Oct 2026): one line per run as in Automation (the agent with its version, its folder in a column
 * of its own), why it ended on one line with the whole text on hover, and a row menu.
 */
type Tab = "progress" | "scheduled" | "suspended" | "completed";
type Names = Record<string, string>;
type Col = { key: string; label: string; cell: (r: Run) => string };

const name = (path: string) => path.split("/").pop()!.replace(/\.(flow|process)\.json$/, "");
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const SOURCES: [string, string][] = [["manual", "Run now"], ["schedule", "Schedule"], ["trigger", "Trigger"], ["queue", "Work queue"], ["api", "API"], ["rerun", "Run again"], ["mcp", "AI assistant (MCP)"]];
/** Run review R10/X7: a link to what started the run (schedule, trigger, work queue) and the queue item it worked. */
function sourceLink(src?: RunSource) {
  if (!src) return null;
  const page: Record<string, string> = { schedule: "#/schedules?open=", trigger: "#/triggers?open=", queue: "#/queues?queue=" };
  const from = src.kind && src.id && page[src.kind]
    ? <><dt>Came from</dt><dd>{src.gone ? (src.kind === "queue" ? "A work queue" : "A " + src.kind) + " deleted since" : <a className="st-link" href={page[src.kind] + encodeURIComponent(src.id)}>{src.name ?? src.id}</a>}</dd></> : null;
  const item = src.queue_item
    ? <><dt>Work item</dt><dd><a className="st-link" href={"#/queues?queue=" + encodeURIComponent(src.queue_item.queue_id) + "&q=" + encodeURIComponent(src.queue_item.reference || src.queue_item.id)}>{src.queue_item.reference || src.queue_item.id}</a> · {src.queue_item.status.replace("_", " ")}</dd></> : null;
  return <>{from}{item}</>;
}

export function howStarted(src?: string) {
  const s = String(src ?? "");
  const hit = SOURCES.find(([k]) => s === k || s.startsWith(k + ":"));
  if (hit) return hit[1];
  if (s.startsWith("webhook") || s.startsWith("file")) return "Trigger";
  const kind = s.split(":")[0];   // workflow:<run id>, app:<id>: the kind, not the id
  return kind ? kind.charAt(0).toUpperCase() + kind.slice(1) : "";
}
const STATUS: Record<string, string> = { queued: "Queued", running: "Running", paused: "Paused", stopping: "Stopping", success: "Completed", failed: "Failed", stopped: "Stopped", suspended: "Suspended",
  waiting_person: "Waiting for a person" };
export const runState = (r: Run) => r.status === "running" && r.pause_requested ? "paused" : r.status === "running" && r.cancel_requested ? "stopping"
  : r.status === "suspended" && r.waiting_for?.kind === "task" ? "waiting_person" : r.status;
/** Phase 3.7: Serverless from the runner's type, otherwise the run's mode (none: Unattended). */
const KINDS: [string, string][] = [["attended", "Attended"], ["unattended", "Unattended"], ["headless", "Headless"], ["serverless", "Serverless"]];
export const runnerKind = (r: Run) => r.device_type === "serverless" ? "Serverless" : r.run_mode === "attended" ? "Attended" : r.run_mode === "headless" ? "Headless" : "Unattended";
const HEALED_TIP = "Found by a fallback locator; update the captured objects";
const healedText = (r: Run) => r.healed_steps ? r.healed_steps + " step" + (r.healed_steps === 1 ? "" : "s") : "";
const waitingText = (r: Run) => r.waiting_for ? waitsFor(r.waiting_for) : "";
const isActive = (r: Run) => r.status === "queued" || r.status === "running";
/** The most events a run view reads into the browser (run review R2); a longer run says how many it shows. */
const MAX_EVENTS = 100_000;
function duration(ms?: number | null) {
  if (ms == null) return "";
  const s = Math.round(ms / 1000);
  return s < 60 ? s + " s" : s < 3600 ? Math.floor(s / 60) + " min " + (s % 60) + " s" : Math.floor(s / 3600) + " h " + Math.floor((s % 3600) / 60) + " min";
}
// run review part 2 (M3): a run an app button started shows the person who pressed it, and the account the app acts as
const startedBy = (r: Run) => r.on_behalf_of ? r.on_behalf_of + " (app button, as " + (r.requested_by ?? "") + ")" : r.requested_by ?? "";   // whose account it ran as is its own column, Run as user (round 2 item 6)
type RunError = { code?: string; message?: string; stepId?: string; suggestedFix?: string };
function parseError(e?: string | null): RunError | null {
  if (!e) return null;
  try { const o = JSON.parse(e); return typeof o === "object" && o ? o : { message: String(o) }; } catch { return { message: e }; }
}
function errorText(e?: string | null) { const o = parseError(e); return o ? (o.code ? o.code + ": " : "") + (o.message ?? "") : ""; }
const actionLabel = (names: Names, a?: unknown) => a == null ? "" : names[String(a)] ?? String(a);
/** Phase 4.7: a guardrail event as a log line: what an AI guardrail found or did (the event holds no content). */
const GUARD_ACTIONS: Record<string, string> = { log: "logged", block: "the step stops", ask: "a person is asked first" };
export function guardrailLine(d: Record<string, unknown>): string {
  const what = d.kind === "prompt_injection" ? "prompt injection in the " + String(d.where ?? "text").replace("_", " ") + (d.tool ? " of " + d.tool : "")
      + (Array.isArray(d.found) && d.found.length ? " (" + d.found.map((f) => String(f).replace(/_/g, " ")).join(", ") + ")" : "")
    : "tool rule " + String(d.rule ?? "") + " for " + String(d.tool ?? "");
  return "AI guardrail: " + what + ": " + (GUARD_ACTIONS[String(d.action)] ?? String(d.action ?? ""));
}
const json = (v: unknown) => { if (typeof v === "string") { try { v = JSON.parse(v); } catch { return v as string; } } return JSON.stringify(v ?? {}, null, 2); };

const progressCols = (names: Names): Col[] => [
  { key: "status", label: "Status", cell: (r) => STATUS[runState(r)] ?? r.status },
  { key: "agent", label: "Agent", cell: (r) => name(r.bot_path) + (r.version ? " v" + r.version : "") },
  { key: "folder", label: "Folder", cell: (r) => folderOf(r.bot_path) },
  { key: "progress", label: "Current step", cell: (r) => r.progress ? `Step ${Math.min(r.progress.finished + 1, r.progress.total || r.progress.finished + 1)}${r.progress.total ? " of " + r.progress.total : ""}${r.progress.action ? ": " + actionLabel(names, r.progress.action) : ""}` : r.status === "queued" ? "Waiting for the runner" : "" },
  { key: "waiting", label: "Waiting for", cell: waitingText },
  { key: "runner", label: "Runner", cell: (r) => r.device_name ?? r.device_id ?? (r.pool_id ? "Waiting for a runner of its pool" : "") },
  { key: "kind", label: "Runner kind", cell: runnerKind },
  { key: "by", label: "Started by", cell: startedBy },
  { key: "runas", label: "Run as user", cell: (r) => r.run_as ?? r.requested_by ?? "" },
  { key: "how", label: "Trigger", cell: (r) => howStarted(r.source) },
  { key: "queued", label: "Queue time", cell: (r) => when(r.created) },
  { key: "started", label: "Start time", cell: (r) => when(r.started) },
];
const COMPLETED_COLS: Col[] = [
  { key: "status", label: "Status", cell: (r) => STATUS[r.status] ?? r.status },
  { key: "agent", label: "Agent", cell: (r) => name(r.bot_path) + (r.version ? " v" + r.version : "") },
  { key: "folder", label: "Folder", cell: (r) => folderOf(r.bot_path) },
  { key: "runner", label: "Runner", cell: (r) => r.device_name ?? r.device_id ?? (r.pool_id ? "Waiting for a runner of its pool" : "") },
  { key: "kind", label: "Runner kind", cell: runnerKind },
  { key: "by", label: "Started by", cell: startedBy },
  { key: "runas", label: "Run as user", cell: (r) => r.run_as ?? r.requested_by ?? "" },
  { key: "how", label: "Trigger", cell: (r) => howStarted(r.source) },
  { key: "started", label: "Start time", cell: (r) => r.started ? when(r.started) : "Did not start" },
  { key: "ended", label: "End time", cell: (r) => when(r.finished) },
  { key: "duration", label: "Duration", cell: (r) => duration(r.duration_ms) },
  { key: "steps", label: "Steps", cell: (r) => r.steps == null ? "" : String(r.steps) },
  { key: "healed", label: "Healed", cell: healedText },
  { key: "error", label: "Error message", cell: (r) => errorText(r.error) },
];
/** Columns hidden at first (Columns shows them); Runner kind (Phase 3.7) also for people who chose their columns before it came. */
function hiddenAtFirst(): Record<string, string[]> {
  const base = { progress: ["folder", "runas", "kind"], completed: ["steps", "folder", "runas", "kind"] };
  try {
    const old = JSON.parse(localStorage.getItem("ooa.studio.activity.hidden.v2") ?? "null") as Record<string, string[]> | null;
    return old ? { progress: [...(old.progress ?? []), "kind"], completed: [...(old.completed ?? []), "kind"] } : base;
  } catch { return base; }
}
/** Completed covers the last 90 days unless another period is chosen (f.period, and f.from / f.to for chosen dates). */
const rangeOf = (f: Record<string, string>) => rangeFrom(f.period, f.from, f.to, { key: "90d" });
/** Filters that take several values: the server takes them as a comma list. */
const MULTI = ["status", "bot", "device", "source", "kind"];
const folderOf = (path: string) => path.split("/").slice(0, -1).join("/");
const PILL: Record<string, string> = { queued: "pending", running: "active", paused: "pending", stopping: "pending", success: "success", failed: "failed", stopped: "stopped", suspended: "pending",
  waiting_person: "pending" };
const DAY = 86_400_000;
function save(fileName: string, text: string, type: string) {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([text], { type }));
  a.download = fileName;
  document.body.appendChild(a); a.click(); a.remove();
}
/**
 * The list in the address (Phase 3.1): #/activity?tab=completed&status=failed&period=24h&q=…&bot=…&device=…&source=…
 * &user=…&group=agent&page=2. A run opens from #/activity?run=<id>, kept beside the list's keys.
 */
const LIST_KEYS = ["tab", "status", "period", "from", "to", "q", "bot", "device", "source", "kind", "healed", "user", "group", "page", "sort"] as const;
/** Run review R8: the columns sorted by the server, and the server's name for each. */
const SORTS: Record<string, string> = { status: "status", agent: "agent", runner: "runner", by: "requested_by", queued: "created", started: "started", ended: "finished", duration: "duration" };
const TABS: Tab[] = ["progress", "scheduled", "suspended", "completed"];
/** The keys sent to the server as they are (the period is sent as dates). */
const QUERY_KEYS = ["status", "q", "bot", "device", "source", "kind", "healed", "user"] as const;
/** Group by: one line each (Phase 3.1). */
const RUN_GROUPS: GroupChoice<Run>[] = [
  { key: "status", label: "Status", value: (r) => STATUS[runState(r)] ?? r.status },
  { key: "agent", label: "Agent", value: (r) => name(r.bot_path) },
  { key: "folder", label: "Folder", value: (r) => folderOf(r.bot_path) },
  { key: "runner", label: "Runner", value: (r) => r.device_name ?? r.device_id },
  { key: "how", label: "How started", value: (r) => howStarted(r.source) },
  { key: "kind", label: "Runner kind", value: runnerKind },
];

type Summary = { running: number; queued: number; failed: number; ended: number; succeeded: number; next: Schedule | null; schedulesOn: number | null;
  suspended: number | null; completed: number; waitingPerson: number };

const HELP: HelpTopic = { title: "Agent activity", about: "What is running now, what runs next on a schedule, and every run that has ended. "
  + "Click a run to open it beside the list.",
  items: [
    { name: "Running now", text: "The figures at the top open the runs behind them: "
      + "running now, waiting for a runner, failed or ended in the last 24 hours, and the next scheduled run." },
    { name: "In progress", text: "Runs waiting for a runner, running now, or waiting for a person to do a task; the list refreshes every 5 seconds. "
      + "Select runs to pause, resume or stop them after their current step." },
    { name: "Waiting for", text: "A run waiting for a person shows the task it waits for. Click it to open the task in the Task inbox." },
    { name: "Healed", text: "Steps that found their screen element by a fallback locator instead of the captured one. "
      + "The run went on, but update the captured objects in OneAgentStudio before the fallback stops working too." },
    { name: "Runner kind", text: "Attended, Unattended, Headless or Serverless. Shown under Columns; filter by it under More filters." },
    { name: "Scheduled", text: "The next run of each schedule, soonest first. Select schedules to run them now or turn them on or off; "
      + "make or change them on the Schedules page." },
    { name: "Suspended", text: "Long-running agents that stopped to wait for a time, a task, a work item, another run or a callback; "
      + "their runner is free meanwhile. A new run carries on from the waiting step when the wait is over. Resume one now or stop it here." },
    { name: "Completed", text: "Every run that ended in the chosen period, newest first, with its error message. Select runs to run them again." },
    { name: "Period", text: "On Completed, choose how far back to look: today, yesterday, the last 24 hours, 7, 30 or 90 days (the default), "
      + "this or last month, or Custom… to pick days on the calendar or type a From and To date, with times if you like." },
    { name: "Status, Agent, Runner, Trigger", text: "Narrow the list to the runs you want: tick one or several in each. The line above the list names each filter in use: × takes one off, Clear all shows every run again. "
      + "The search box finds an agent, run id, user or error. The address keeps the filters, so a link or bookmark opens the same list." },
    { name: "Group by", text: "Puts the runs under a heading per status, agent, folder, runner, how they started or runner kind, with a count; click a heading to fold it. "
      + "On Completed only the page shown is grouped." },
    { name: "More filters", text: "Adds Runner, Trigger, Runner kind and Started by; on Completed also Healed steps only." },
    { name: "Columns", text: "Choose which columns the list shows; your choice is kept for next time." },
    { name: "Export CSV", text: "Saves every run the filters find as a CSV file. With runs selected it becomes Export selected and saves only those." },
    { name: "Actions (⋯)", text: "A run's own menu: open it, stop it while it runs, run it again once it ended, or find its agent on the Agents page." },
  ] };
const HELP_RUN: HelpTopic = { title: "A run", about: "One run beside the list: how it stands, why it ended and what to try, then its steps, log, variables, "
  + "inputs and outputs. While it runs, it follows along live.",
  items: [
    { name: "‹ Newer, Older ›", text: "Open the run above or below this one in the list, without closing the panel." },
    { name: "Why it ended", text: "The error, the step it happened at and whether running it again may help. "
      + "Every run that failed this way finds other runs with the same error." },
    { name: "Steps", text: "Each step with its time, retries and error; steps inside other steps are indented. "
      + "A healed step found its element by a fallback locator: update the captured object." },
    { name: "Log", text: "Everything the run recorded, with the time since it started. "
      + "Choose to show only errors and retries, log messages or variables set." },
    { name: "Variables", text: "The last value of each variable the run set. Credentials always show as ****." },
    { name: "Inputs and outputs", text: "The values the run started with and the values it gave back; outputs show once the run ends." },
    { name: "AI calls", text: "Shows when the run called an AI model: which model, tokens, time, what was masked and which tools it used." },
    { name: "Download log", text: "Saves the log as a text file." },
    { name: "Pause, Resume, Stop", text: "Pause or stop the run after its current step, or let a paused run go on. "
      + "It needs the Pause and stop runs permission." },
    { name: "Run again", text: "Once the run has ended, starts it again as a new run and opens that one." },
  ] };

export function Activity({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [stored, setStored] = usePersistent<Tab>("activity.tab", "progress");
  // the tab used last, unless the address names the list: then its tab, In progress when none is named
  // (the default is not written, so a shared #/activity?status=running opens In progress for everyone)
  const list = useListState({ page: "activity", keys: LIST_KEYS, defaults: { tab: "progress" }, text: ["q", "user"],
    initial: { tab: LIST_KEYS.some((k) => addressQuery().has(k)) || !TABS.includes(stored) ? "progress" : stored } });
  const f = list.values;
  const named = f.tab as Tab;
  const tab: Tab = !TABS.includes(named) || (named === "scheduled" && !user.permissions.includes("schedules.view")) ? "progress" : named;
  const [firstHidden] = useState(hiddenAtFirst);
  const [hidden, setHidden] = usePersistent<Record<string, string[]>>("activity.hidden.v3", firstHidden);   // one line at 1366 px; Columns shows them
  const [size, setSize] = useRowsPerPage("activity.completed", 25);
  const offset = (list.page - 1) * size;
  const group = groupChoice(RUN_GROUPS, f.group);
  const [folded, fold] = useFolded(f.group);
  const [data, setData] = useState<{ runs: Run[]; total: number } | null>(null);
  const [summary, setSummary] = useState<Summary | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [agents, setAgents] = useState<string[]>([]);
  const [runners, setRunners] = useState<{ id: string; name: string }[]>([]);
  const [names, setNames] = useState<Names>({});
  const [choosing, setChoosing] = useState(false);
  const [failures, setFailures] = useState(false);   // run review R10
  const [more, setMore] = useState(false);
  const [details, setDetails] = useState<string | null>(() => addressQuery().get("run"));
  const can = (p: string) => user.permissions.includes(p);
  const allCols = useMemo(() => tab === "progress" ? progressCols(names) : COMPLETED_COLS, [tab, names]);
  const cols = allCols.filter((c) => !(hidden[tab] ?? []).includes(c.key));

  useEffect(() => { if (tab !== stored) setStored(tab); }, [tab]);   // eslint-disable-line react-hooks/exhaustive-deps -- a tab named in the address is remembered too
  useEffect(() => {
    if (can("repo.view")) api.agents().then((b) => setAgents(b.map((x) => x.path)), (e) => reportMinor("the list of agents", e));
    if (can("devices.view")) api.runners().then(setRunners, (e) => reportMinor("the list of runners", e));
    api.actionNames().then(setNames, (e) => reportMinor("the command names", e));
  }, [api]);   // eslint-disable-line react-hooks/exhaustive-deps

  /** Opens a tab, with the filters given (a tab's own status filter does not carry over to another tab). */
  const go = (t: Tab, filters?: Record<string, string>) => {
    setSelected([]);
    if (t !== tab) setData(null);
    if (filters) list.set({ ...Object.fromEntries(LIST_KEYS.map((k) => [k, ""])), tab: t, ...filters });
    else list.set(t === tab ? { tab: t } : { tab: t, status: "", period: "", from: "", to: "", healed: "" });
  };

  /** The query for the tab: Completed covers the chosen period, the last 90 days unless changed. */
  const filterKey = [...QUERY_KEYS, "period", "from", "to", "sort"].map((k) => f[k]).join("\u0001");   // grouping and the page do not change the query
  const params = useCallback((limit: number, off: number) => {
    // In progress: queued and running runs and those waiting for a person (Phase 3.7)
    const p: Record<string, string> = { filter: tab === "progress" ? "progress" : "history", limit: String(limit), offset: String(off) };
    for (const k of QUERY_KEYS) { const v = f[k]; if (v) p[k] = MULTI.includes(k) ? choiceParam(v) : v; }
    if (tab === "completed") Object.assign(p, rangeParams(rangeOf(f)));
    if (f.sort && SORTS[f.sort.replace(/^-/, "")]) p.sort = (f.sort.startsWith("-") ? "-" : "") + SORTS[f.sort.replace(/^-/, "")];
    return p;
  }, [tab, filterKey]);   // eslint-disable-line react-hooks/exhaustive-deps

  const load = useCallback(async () => {
    if (tab === "scheduled" || tab === "suspended") return;
    try {
      // run review R4: In progress is paged by the server too (it stopped at 200 runs without saying so)
      const r = await api.runs(params(size, offset));
      setData(r); setError(null);
      setSelected((s) => s.filter((id) => r.runs.some((x) => x.id === id)));
    } catch (e) { setError(message(e)); }
  }, [api, params, tab, offset, size]);
  useEffect(() => { load(); }, [load]);
  // run review R7b: In progress asks every 2 seconds whether anything changed (one small call) and reads the list again
  // only then, and at least every minute; a server without that call keeps the list read every 5 seconds
  useEffect(() => {
    if (tab !== "progress") return;
    let token: string | null = null, last = Date.now(), plain = false, busy = false;
    const tick = async () => {
      if (busy) return;
      busy = true;
      try {
        if (plain) { if (Date.now() - last >= 5000) { last = Date.now(); await load(); } return; }
        const now = await api.runChanges().then((r) => r.token, () => null);
        if (now === null) { plain = true; return; }
        if ((token !== null && now !== token) || Date.now() - last >= 60_000) { last = Date.now(); await load(); }
        token = now;
      } finally { busy = false; }
    };
    const t = setInterval(tick, 2000);
    return () => clearInterval(t);
  }, [tab, load, api]);

  /** The figures on top: running and waiting now, the last 24 hours, and the next scheduled run. */
  const loadSummary = useCallback(async () => {
    // run review R7: one call; a server without it is asked the old way
    const one = await Promise.resolve().then(() => api.runSummary()).catch(() => null);
    if (one && typeof one.running === "number") {
      setSummary({ running: one.running, queued: one.queued, failed: one.failed, ended: one.ended, succeeded: one.succeeded, completed: one.completed, waitingPerson: one.waiting_person,
        suspended: one.suspended, schedulesOn: one.schedules_on ?? null, next: one.next ? ({ ...one.next, enabled: true } as unknown as Schedule) : null });
      return;
    }
    const since = new Date(Date.now() - DAY).toISOString();
    const n = (p: Record<string, string>) => api.runs({ ...p, limit: "1" }).then((r) => r.total, () => 0);
    const [running, queued, failed, ended, succeeded, schedules, waits, completed, waitingPerson] = await Promise.all([n({ filter: "active", status: "running" }), n({ filter: "active", status: "queued" }),
      n({ filter: "history", status: "failed", from: since }), n({ filter: "history", from: since }), n({ filter: "history", status: "success", from: since }),
      can("schedules.view") ? api.schedules().catch(() => null) : Promise.resolve(null),
      api.runWaits().catch(() => null), n({ filter: "history", from: new Date(Date.now() - 90 * DAY).toISOString() }), n({ filter: "progress", status: "waiting_person" })]);
    const on = (schedules ?? []).filter((s) => s.enabled && s.next_run).sort((a, b) => Date.parse(a.next_run!) - Date.parse(b.next_run!));
    setSummary({ running, queued, failed, ended, succeeded, next: on[0] ?? null, schedulesOn: schedules ? schedules.filter((s) => s.enabled).length : null,
      suspended: waits ? waits.filter((w) => w.status === "waiting").length : null, completed, waitingPerson });
  }, [api]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { loadSummary(); const t = setInterval(loadSummary, 15000); return () => clearInterval(t); }, [loadSummary]);

  const runs = data?.runs ?? [];
  const chosen = runs.filter((r) => selected.includes(r.id));
  const setFilter = (k: string, v: string) => list.set({ [k]: v });
  const people = useCallback(() => principalDirectory(api), [api]);   // run review R12: Started by is picked from the people
  // a page past the end (fewer runs now, or a page number in an old link) goes to the last page there is
  useEffect(() => { if (data && data.total > 0 && offset >= data.total) list.setPage(Math.ceil(data.total / size)); }, [data, offset, size, tab]);   // eslint-disable-line react-hooks/exhaustive-deps
  const act = async (what: "pause" | "resume" | "stop" | "rerun") => {
    // run review R9: Stop asks first, naming the runs; the result names each run that could not change
    if (what === "stop" && !confirm("Stop " + chosen.length + " run" + (chosen.length === 1 ? "" : "s") + " after the current step?\n"
      + chosen.slice(0, 5).map((r) => name(r.bot_path) + " (" + r.id + ")").join("\n") + (chosen.length > 5 ? "\nand " + (chosen.length - 5) + " more" : ""))) return;
    let done = 0;
    const results: BulkResult[] = [];
    for (const r of chosen) {
      try { if (what === "rerun") await api.rerun(r.id); else await api.control(r.id, what); done++; results.push({ id: r.id, ok: true }); }
      catch (e) { results.push({ id: r.id, name: name(r.bot_path), ok: false, error: message(e) }); }
    }
    const verb = { pause: "Pause asked for", resume: "Resumed", stop: "Stop asked for", rerun: "Started again" }[what];
    onNotice(verb + " " + done + " run" + (done === 1 ? "" : "s") + (what === "pause" || what === "stop" ? " (after the current step)" : "") + "." + bulkProblems(results));
    setSelected([]); load(); loadSummary();
  };
  /** CSV of the chosen runs, or of every run the filters find (read 500 at a time). */
  const exportCsv = async () => {
    let rows: Run[] = chosen;
    if (!rows.length) {
      rows = [];
      for (let off = 0; ; off += 500) {
        const r = await api.runs(params(500, off));
        rows.push(...r.runs);
        if (rows.length >= r.total || !r.runs.length || rows.length >= 100_000) break;
      }
    }
    save(tab === "progress" ? "runs-in-progress.csv" : "runs-completed.csv",
      [["Run id", ...allCols.map((c) => c.label)], ...rows.map((r) => [r.id, ...allCols.map((c) => c.cell(r))])].map((l) => l.map(csvCell).join(",")).join("\n"), "text/csv");
    onNotice("Exported " + rows.length + " run" + (rows.length === 1 ? "" : "s") + ".");
  };
  const openRun = (id: string | null) => { setDetails(id); setAddressKeys("activity", { run: id }); };
  const counts: Record<Tab, number | null> = { progress: tab === "progress" && data ? data.total : summary ? summary.running + summary.queued + summary.waitingPerson : null, scheduled: summary?.schedulesOn ?? null, suspended: summary?.suspended ?? null,
    completed: tab === "completed" && data ? data.total : summary?.completed ?? null };
  const tabs: [Tab, string][] = [["progress", "In progress"], ...(can("schedules.view") ? [["scheduled", "Scheduled"] as [Tab, string]] : []), ["suspended", "Suspended"], ["completed", "Completed"]];

  const statusOptions = (tab === "progress" ? [["queued", "Queued"], ["running", "Running"], ["waiting_person", "Waiting for a person"]] : [["success", "Completed"], ["failed", "Failed"], ["stopped", "Stopped"]]).map(([value, label]) => ({ value, label }));
  const chips = chipsOf(list, [
    { key: "q", label: "Search", text: (v) => v },
    ...(tab === "completed" ? [{ key: "period", label: "Period", text: () => periodChip(rangeOf(f)), also: ["from", "to"] }] : []),
    { key: "status", label: "Status", options: statusOptions },
    { key: "bot", label: "Agent", text: (v) => choicesOf(v).map(name).join(", ") },
    { key: "device", label: "Runner", options: runners.map((d) => ({ value: d.id, label: d.name })) },
    { key: "source", label: "Trigger", options: SOURCES.map(([value, label]) => ({ value, label })) },
    { key: "kind", label: "Runner kind", options: KINDS.map(([value, label]) => ({ value, label })) },
    { key: "healed", label: "Healed steps", text: () => "only" },
    { key: "user", label: "Started by", text: (v) => v },
  ]);
  /** Both tabs are paged by the server. */
  const shownRuns = runs;
  const periodWords = rangeWords(rangeOf(f));
  const byOutcome = data && data.runs.length === data.total && tab === "completed"
    ? ([["success", "completed"], ["failed", "failed"], ["stopped", "stopped"]] as const).map(([k, l]) => [runs.filter((r) => r.status === k).length, l] as const).filter(([n]) => n > 0) : [];
  const cell = (c: Col, r: Run) => {
    if (c.key === "status") { const st = runState(r); return <span className={"cc-pill is-" + (PILL[st] ?? "pending")}><span className="cc-pill-dot" />{STATUS[st] ?? r.status}</span>; }
    if (c.key === "agent") return <span className="cc-agent-cell"><IconTile name="bolt" color="#2f6fde" size={16} /><strong>{name(r.bot_path)}</strong>{r.version ? <span className="cc-none"> v{r.version}</span> : null}</span>;
    if (c.key === "error") { const e = parseError(r.error); return e ? <span className="cc-run-why" title={errorText(r.error)}>{errorText(r.error)}</span> : <span className="cc-none">–</span>; }
    // a run waiting for a person: its task, opened in the Task inbox (Phase 3.7)
    if (c.key === "waiting" && r.waiting_for?.kind === "task" && r.waiting_for.ref) return <a className="st-link" href={"#/inbox?task=" + encodeURIComponent(r.waiting_for.ref)}>{waitingText(r)}</a>;
    if (c.key === "healed" && r.healed_steps) return <span title={HEALED_TIP}>{healedText(r)}</span>;
    const v = c.cell(r);
    return v || <span className="cc-none">–</span>;
  };
  /** One run's actions: open it, stop it while it runs, run it again once it ended, its agent in Automation. */
  const rowMenu = (r: Run) => {
    const st = runState(r), active = ["queued", "running", "paused"].includes(st), suspended = r.status === "suspended";   // a run waiting for a person has not ended
    const one = (what: string, call: () => Promise<unknown>) => call().then(() => { onNotice(what + "."); load(); loadSummary(); }, (e) => setError(message(e)));
    return [
      { key: "open", label: "Open", onSelect: () => openRun(r.id) },
      // Notify me (29 Nov 2026): told once in one's own task inbox when this run ends
      ...(active ? [{ key: "notify", label: "Notify me when it ends", onSelect: () => api.notifyMe({ run: r.id }).then(
        // N4: in the bell when its list is on, else in the task inbox as before
        () => api.notificationCount().then((c) => c.enabled, () => false).then((bell) =>
          onNotice("You will be told " + (bell ? "in the bell" : "in your task inbox") + " when this run of " + name(r.bot_path) + " ends.")), (e) => setError(message(e))) }] : []),
      ...(can("runs.stop") && active ? [{ key: "stop", label: "Stop", onSelect: () => { if (confirm("Stop the run of " + name(r.bot_path) + " after the current step?")) one("Stop asked for the run of " + name(r.bot_path) + " (after the current step)", () => api.control(r.id, "stop")); } }] : []),
      ...(can("runs.stop") && suspended ? [{ key: "stop", label: "Stop", onSelect: () => { if (confirm("Stop the suspended run of " + name(r.bot_path) + "? Its wait is cancelled.")) one("Stopped the suspended run of " + name(r.bot_path) + "; its wait is cancelled", () => api.control(r.id, "stop")); } }] : []),
      ...(can("runs.start") && !active && !suspended ? [{ key: "rerun", label: "Run again", onSelect: () => one("Started " + name(r.bot_path) + " again", () => api.rerun(r.id)) }] : []),
      ...(can("repo.view") ? [{ key: "agent", label: "Open the agent in Agents", onSelect: () => { location.hash = "#/automation?q=" + encodeURIComponent(name(r.bot_path)); } }] : []),
    ];
  };
  const rows: ReactNode[] = groupedRows({ rows: shownRuns, choice: group, folded, onFold: fold, span: cols.length + 2, onPage: tab === "completed", row: (r) => (
    <tr key={r.id} className={(selected.includes(r.id) ? "is-selected" : "") + (details === r.id ? " is-open" : "")} onClick={rowClick(() => openRun(r.id))}>
      <td className="cc-check"><input type="checkbox" aria-label={"Select the run of " + name(r.bot_path)} checked={selected.includes(r.id)}
        onChange={(e) => setSelected(e.target.checked ? [...selected, r.id] : selected.filter((x) => x !== r.id))} /></td>
      {cols.map((c) => <td key={c.key} className={c.key === "duration" || c.key === "steps" ? "cc-num" : c.key === "error" ? "cc-clip cc-fill" : c.key === "agent" || c.key === "runner" ? "cc-clip cc-cap" : undefined}
        title={c.key === "error" ? errorText(r.error) || undefined : undefined}>{cell(c, r)}</td>)}
      <td className="cc-list-menu"><RowMenu label={"Actions for the run of " + name(r.bot_path)} items={rowMenu(r)} /></td>
    </tr>) });
  const at = details ? shownRuns.findIndex((r) => r.id === details) : -1;

  return (
    <section className={"st-page cc-home cc-list" + (details ? " has-run" : "")} aria-labelledby="cc-act-title">
      <header className="cc-list-head">
        <PageTitle id="cc-act-title" name="Agent activity" />
        <HelpButton topic={HELP} /><PageIntro k="page:activity" />
        {data && tab === "completed" && <span className="cc-list-count">{data.total} run{data.total === 1 ? "" : "s"} {periodWords}
          {byOutcome.map(([n, l]) => " · " + n + " " + l).join("")}</span>}
        {summary && tab === "progress" && <span className="cc-list-count">{summary.running} running · {summary.queued} waiting for a runner
          {summary.waitingPerson ? " · " + summary.waitingPerson + " waiting for a person" : ""}</span>}
        <span className="ov-fill" />
      </header><PageTabs />
      {summary && <div className="cc-sums" role="group" aria-label="Summary">
        <button type="button" className="cc-sum" onClick={() => go("progress", { status: "running" })}><strong>{summary.running}</strong><span>Running now</span></button>
        <button type="button" className="cc-sum" onClick={() => go("progress", { status: "queued" })}><strong>{summary.queued}</strong><span>Waiting for a runner</span></button>
        <button type="button" className="cc-sum" onClick={() => go("completed", { period: "24h", status: "failed" })}>
          <strong className={summary.failed ? "cc-err" : undefined}>{summary.failed}</strong><span>Failed in the last 24 hours</span></button>
        <button type="button" className="cc-sum" onClick={() => go("completed", { period: "24h" })}><strong>{summary.ended}</strong>
          <span>Ended in the last 24 hours{summary.succeeded + summary.failed ? " · " + Math.round(100 * summary.succeeded / (summary.succeeded + summary.failed)) + "% completed" : ""}</span></button>
        {summary.schedulesOn != null && <button type="button" className="cc-sum" onClick={() => go("scheduled")}>
          <strong className="cc-sum-text">{summary.next ? new Date(summary.next.next_run!).toLocaleString() : "None"}</strong>
          <span>{summary.next ? "Next scheduled: " + name(summary.next.bot_path) : "No schedule is on"}</span></button>}
      </div>}
      <div className="ov-tabs cc-list-tabs" role="tablist" aria-label="Agent activity">
        {tabs.map(([t, label]) => <button key={t} type="button" role="tab" className="ov-tab" aria-selected={tab === t} onClick={() => go(t)}>
          {label}{counts[t] != null && <span className="ov-cnt">{counts[t]}</span>}</button>)}
      </div>
      {tab === "scheduled" ? <Upcoming api={api} user={user} agents={agents} onNotice={onNotice} onStarted={(id) => { loadSummary(); openRun(id); }} />
        : tab === "suspended" ? <SuspendedRuns api={api} user={user} onNotice={onNotice} onOpen={openRun} /> : <>
        <div className="cc-list-tools">
          <div className="cc-list-filters" role="group" aria-label="Filters">
            <span className="cc-list-search"><TextInput type="search" aria-label="Search runs" placeholder="Search agent, run id, user or error" value={f.q ?? ""} onChange={(e) => setFilter("q", e.target.value)} /></span>
            {tab === "completed" && <DateRange label="Period" value={rangeOf(f)} choices={["today", "yesterday", "24h", "7d", "30d", "90d", "month", "last-month", "custom"]}
              onChange={(v) => list.set({ period: v.key === "90d" ? "" : v.key, from: v.from ?? "", to: v.to ?? "" })} />}
            <ChoiceFilter label="Status" value={choicesOf(f.status)} onChange={(v) => setFilter("status", choiceText(v))} options={statusOptions} />
            {agents.length > 0 && <ChoiceFilter label="Agent" value={choicesOf(f.bot)} onChange={(v) => setFilter("bot", choiceText(v))} options={agents.map((p) => ({ value: p, label: name(p) }))} />}
            <Button kind="plain" aria-expanded={more || !!f.user || !!f.device || !!f.source || !!f.kind || !!f.healed} onClick={() => setMore(!more)}>{more ? "Fewer filters" : "More filters"}</Button>
          </div>
          <div className="cc-list-right" role="toolbar" aria-label="Runs list tools">
            <GroupBy choices={RUN_GROUPS} value={group?.key ?? ""} onChange={(g) => list.set({ group: g })} />
            <Button kind="plain" onClick={() => setChoosing(true)}>Columns</Button>
            <Button kind="plain" onClick={() => exportCsv().catch((e) => setError(message(e)))}>{chosen.length ? "Export selected" : "Export CSV"}</Button>
            {tab === "completed" && <Button kind="plain" onClick={() => setFailures(true)}>Failures by error</Button>}
            {choicesOf(f.bot).length === 1 && typeof api.notifyMe === "function" && <Select aria-label="Alert me" value="" onChange={(e) => {
              // run review R11: a personal alert on the agent this list is filtered to, in the bell or task inbox
              const on = e.target.value as "failure" | "long" | "waiting";
              if (!on) return;
              const agent = choicesOf(f.bot)[0];
              api.notifyMe({ agent, on }).then(() => onNotice("You will be told when " + name(agent) + ({ failure: " fails", long: " runs longer than an hour", waiting: " waits more than 15 minutes to start" })[on]
                + ". Change it from the agent's Notify me in Agents."), (err) => setError(message(err)));
            }} options={[{ value: "", label: "Alert me…" }, { value: "failure", label: "When a run fails" }, { value: "long", label: "When a run takes over an hour" },
              { value: "waiting", label: "When a run waits over 15 minutes" }]} />}
            <RefreshButton onClick={() => { load(); loadSummary(); }} />
          </div>
        </div>
        {(more || !!f.user || !!f.device || !!f.source || !!f.kind || !!f.healed) && <div className="cc-list-filters cc-au-more" role="group" aria-label="More filters">
          {runners.length > 0 && <ChoiceFilter label="Runner" value={choicesOf(f.device)} onChange={(v) => setFilter("device", choiceText(v))} options={runners.map((d) => ({ value: d.id, label: d.name }))} />}
          <ChoiceFilter label="Trigger" value={choicesOf(f.source)} onChange={(v) => setFilter("source", choiceText(v))} options={SOURCES.map(([value, label]) => ({ value, label }))} />
          <ChoiceFilter label="Runner kind" value={choicesOf(f.kind)} onChange={(v) => setFilter("kind", choiceText(v))} options={KINDS.map(([value, label]) => ({ value, label }))} />
          {tab === "completed" && <label className={"cc-chip-check" + (f.healed ? " is-on" : "")} title={HEALED_TIP}>
            <input type="checkbox" checked={!!f.healed} onChange={(e) => setFilter("healed", e.target.checked ? "1" : "")} /> Healed steps only</label>}
          <span className="cc-au-who"><PrincipalPicker label="Started by" single kinds={["user"]} bareUsers source={people} placeholder="Started by" value={f.user ?? ""} onChange={(v) => setFilter("user", v)} /></span>
        </div>}
        {error && <PageError text={error} />}
        <div className="cc-list-panel">
          <FilterSummary table={tab === "progress" ? "Runs in progress" : "Completed runs"} shown={data?.total ?? null} noun={["run", "runs"]} chips={chips} onClear={() => list.reset(["tab", "group"])} />
          {chosen.length > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="Runs actions">
            <strong>{chosen.length} selected</strong>
            {tab === "progress" && can("runs.stop") && <>
              <Button kind="secondary" onClick={() => act("pause")}>Pause</Button>
              <Button kind="secondary" onClick={() => act("resume")}>Resume</Button>
              <Button kind="danger" onClick={() => act("stop")}>Stop</Button>
            </>}
            {tab === "completed" && can("runs.start") && <Button kind="secondary" onClick={() => act("rerun")}>Run again</Button>}
            <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button>
          </div>}
          <div className="cc-list-scroll">
            <table className="cc-list-table" aria-label={tab === "progress" ? "Runs in progress" : "Completed runs"}>
              <thead><tr>
                <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={shownRuns.length > 0 && shownRuns.every((r) => selected.includes(r.id))}
                  onChange={(e) => setSelected(e.target.checked ? shownRuns.map((r) => r.id) : [])} /></th>
                {cols.map((c) => {
                  const cls = c.key === "duration" || c.key === "steps" ? "cc-num" : c.key === "error" ? "cc-fill" : undefined;
                  if (!SORTS[c.key]) return <th key={c.key} scope="col" className={cls}>{c.label}</th>;
                  // run review R8: a click sorts by the column (on the server, kept in the address); again: the other way
                  const on = f.sort?.replace(/^-/, "") === c.key, desc = on && f.sort!.startsWith("-");
                  return <th key={c.key} scope="col" className={cls} aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
                    <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + c.label.toLowerCase()} onClick={() => list.set({ sort: on && !desc ? "-" + c.key : on ? "" : c.key, page: "" })}>
                      {c.label}</button></th>;
                })}
                <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th>
              </tr></thead>
              <tbody>
                {rows}
                {data && !runs.length && <tr className="is-static"><td colSpan={cols.length + 2} className="cc-none">{tab === "progress" ? "Nothing is running or waiting." : "No runs match these filters."}</td></tr>}
                {!data && !error && <tr className="is-static"><td colSpan={cols.length + 2} className="cc-none" role="status">Loading…</td></tr>}
              </tbody>
            </table>
          </div>
          {data && <Pager total={data.total} page={list.page} size={size} onPage={list.setPage} onSize={setSize}
            note={tab === "progress" ? "refreshes every 5 seconds" : undefined} />}
        </div>
      </>}
      {failures && <RunFailures api={api} params={(({ limit: _l, offset: _o, ...rest }) => rest)(params(1, 0))} canStart={can("runs.start")} onClose={() => setFailures(false)}
        onNotice={(t) => { onNotice(t); load(); loadSummary(); }} onShow={(text) => { setFailures(false); list.set({ status: "failed", q: text, page: "" }); }} />}
      {choosing && (
        <Dialog open title="Columns" width={360} onClose={() => setChoosing(false)} footer={<Button kind="primary" onClick={() => setChoosing(false)}>Done</Button>}>
          <div className="cc-cols" role="group" aria-label="Columns shown">
            {allCols.map((c) => (
              <label key={c.key} className="st-check-line"><input type="checkbox" checked={!(hidden[tab] ?? []).includes(c.key)} disabled={c.key === "agent"}
                onChange={(e) => setHidden({ ...hidden, [tab]: e.target.checked ? (hidden[tab] ?? []).filter((k) => k !== c.key) : [...(hidden[tab] ?? []), c.key] })} /> {c.label}</label>
            ))}
          </div>
        </Dialog>
      )}
      {details && <RunView api={api} user={user} id={details} names={names} onClose={() => openRun(null)} onOpen={openRun} onNotice={onNotice}
        onChanged={() => { load(); loadSummary(); }} newer={at > 0 ? shownRuns[at - 1].id : null} older={at >= 0 && at < shownRuns.length - 1 ? shownRuns[at + 1].id : null}
        onSearch={(q) => { openRun(null); go("completed", { q }); }} />}
    </section>
  );
}

/**
 * Scheduled (Activity > Scheduled): each schedule's next run, soonest first (schedules that are off last).
 * Selected schedules turned on or off, or run now; they are made and changed on the Schedules page.
 */
function Upcoming({ api, user, agents, onNotice, onStarted }: { api: CrApi; user: CrUser; agents: string[]; onNotice: (t: string) => void; onStarted: (runId: string) => void }) {
  const [list, setList] = useState<Schedule[] | null>(null);
  const [targets, setTargets] = useState<Record<string, string>>({});
  const [q, setQ] = useState("");
  const [bot, setBot] = useState("");
  const [state, setState] = useState("");
  const [selected, setSelected] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  const can = (p: string) => user.permissions.includes(p);
  const load = useCallback(() => api.schedules().then((s) => { setList(s); setError(null); setSelected((o) => o.filter((id) => s.some((x) => x.id === id))); }, (e) => setError(message(e))), [api]);
  useEffect(() => { load(); }, [load]);
  useEffect(() => {
    Promise.all([api.runners().catch(() => []), api.pools().catch(() => [])]).then(([d, p]) =>
      setTargets(Object.fromEntries([...d.map((x) => ["d:" + x.id, x.name]), ...p.map((x) => ["p:" + x.id, x.name + " (pool)"])])));
  }, [api]);
  const shown = useMemo(() => (list ?? []).filter((s) => choiceHas(bot, s.bot_path) && choiceHas(state, s.enabled ? "on" : "off")
    && (!q.trim() || (s.name + " " + s.bot_path).toLowerCase().includes(q.trim().toLowerCase())))
    .sort((a, b) => Number(b.enabled) - Number(a.enabled) || (a.next_run ? Date.parse(a.next_run) : Infinity) - (b.next_run ? Date.parse(b.next_run) : Infinity)), [list, bot, state, q]);
  const chosen = shown.filter((s) => selected.includes(s.id));
  const runsOn = (s: Schedule) => s.pool_id ? targets["p:" + s.pool_id] ?? s.pool_id : s.device_id ? targets["d:" + s.device_id] ?? s.device_id : "";
  const turn = (on: boolean) => api.bulkSchedules(chosen.map((s) => s.id), on ? "enable" : "disable")
    .then((r) => { onNotice("Turned " + (on ? "on " : "off ") + r.changed + " schedule" + (r.changed === 1 ? "" : "s") + "." + bulkProblems(r.results)); setSelected([]); load(); }, (e) => setError(message(e)));
  const runNow = async () => {
    if (!confirm("Run " + chosen.length + " schedule(s) now, each on its own runner and as its run-as person?")) return;
    let last = "";
    for (const s of chosen) { try { last = (await api.runSchedule(s.id)).run_id; } catch (e) { setError(message(e)); } }
    setSelected([]);
    if (last) { onNotice("Started " + chosen.length + " run" + (chosen.length === 1 ? "" : "s") + "."); if (chosen.length === 1) onStarted(last); }
  };
  return <>
    <div className="cc-filters" role="group" aria-label="Filters">
      <TextInput type="search" aria-label="Search schedules" placeholder="Search schedule or agent" value={q} onChange={(e) => setQ(e.target.value)} />
      {agents.length > 0 && <ChoiceFilter label="Agent" value={choicesOf(bot)} onChange={(v) => setBot(choiceText(v))} options={agents.map((p) => ({ value: p, label: name(p) }))} />}
      <ChoiceFilter label="State" any="On and off" value={choicesOf(state)} onChange={(v) => setState(choiceText(v))} options={[{ value: "on", label: "On" }, { value: "off", label: "Off" }]} />
    </div>
    <div className="cc-bar" role="toolbar" aria-label="Schedules actions">
      {chosen.length > 0 && <span className="cc-chosen">{chosen.length} selected</span>}
      {can("runs.start") && <Button kind="secondary" disabled={!chosen.length} onClick={runNow}>Run now</Button>}
      {can("schedules.manage") && <>
        <Button kind="secondary" disabled={!chosen.length} onClick={() => turn(true)}>Turn on</Button>
        <Button kind="secondary" disabled={!chosen.length} onClick={() => turn(false)}>Turn off</Button>
      </>}
      <span className="st-bar-fill" />
      <Button kind="plain" onClick={load}>Refresh</Button>
      <a className="ui-btn ui-btn-plain" href="#/schedules">Make or change schedules</a>
    </div>
    {error && <PageError text={error} />}
    <div className="cc-list-panel"><div className="cc-list-scroll">
      <table className="cc-list-table" aria-label="Scheduled runs">
        <thead><tr>
          <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={shown.length > 0 && chosen.length === shown.length}
            onChange={(e) => setSelected(e.target.checked ? shown.map((s) => s.id) : [])} /></th>
          {["Next run", "Agent", "Schedule", "Repeats", "Runs on", "Run as", "Holidays", "State"].map((h) => <th key={h} scope="col">{h}</th>)}
        </tr></thead>
        <tbody>
          {shown.map((s) => (
            <tr key={s.id} className={"is-static" + (selected.includes(s.id) ? " is-selected" : "")}>
              <td className="cc-check"><input type="checkbox" aria-label={"Select the schedule " + s.name} checked={selected.includes(s.id)}
                onChange={(e) => setSelected(e.target.checked ? [...selected, s.id] : selected.filter((x) => x !== s.id))} /></td>
              <td>{s.enabled && s.next_run ? when(s.next_run) : "Not planned"}</td>
              <td>{name(s.bot_path)}</td><td>{s.name}</td><td title={repeats(s)}>{repeats(s, true)}</td><td>{runsOn(s)}</td><td>{s.run_as ?? s.created_by ?? ""}</td>
              <td>{s.holiday_calendar ? "Skips " + s.holiday_calendar : ""}</td>
              <td className={"cc-status is-" + (s.enabled ? "success" : "stopped")}>{s.enabled ? "On" : "Off"}</td>
            </tr>
          ))}
          {list && !shown.length && <tr className="is-static"><td colSpan={9} className="cc-none">{list.length ? "No schedule matches." : "No schedules yet: make one on the Schedules page."}</td></tr>}
          {!list && !error && <tr className="is-static"><td colSpan={9} className="cc-none" role="status">Loading…</td></tr>}
        </tbody>
      </table>
    </div></div>
  </>;
}

type RunTab = "steps" | "trace" | "log" | "vars" | "io" | "ai";
type Step = { id: string; action?: unknown; status: "running" | "done" | "failed"; ms?: number; retries: number; error?: string; depth?: number;
  /** Phase 3.7: how a fallback locator found its element (self-healing). */
  healed?: string;
  /** Phase 4 G-b: the sub-run (a child agent or an AI agent's tool run) the step belongs to; absent for the run's own steps. */
  run?: string; key: string;
  /** Phase 4.13: the variables the step set (name = value, as the log shows them), kept with feedback on an AI agent step's answer. */
  output?: string };
/** Phase 4.13: an AI agent step, whose answer people rate in the run view. */
const AI_AGENT = "ooa.ai_agent/run";
/** A step's key in the run view: its sub-run and its id, as the same step id may come in the run and in a child agent. */
export const stepKey = (run: string | undefined, stepId: string, top: string) => (run && run !== top ? run + "|" : "") + stepId;
const seconds = (t?: number | string) => typeof t === "number" ? t : t ? Date.parse(t) / 1000 : 0;

/**
 * A run's view, its job details and session log: how it stands (progress, or why it ended and the
 * fix to try), then its steps, log, variables, inputs and outputs and AI calls. While the run goes on, new events are
 * read every 2 seconds and added (only those after the last one seen).
 */
export function RunView({ api, user, id, names, onClose, onOpen, onNotice, onChanged, newer, older, onSearch }: { api: CrApi; user: CrUser; id: string; names: Names; onClose: () => void;
  onOpen: (id: string) => void; onNotice: (t: string) => void; onChanged: () => void; newer: string | null; older: string | null; onSearch: (q: string) => void }) {
  const [run, setRun] = useState<Run | null>(null);
  const [events, setEvents] = useState<RunEvent[]>([]);
  const [ai, setAi] = useState<AiCall[] | null>(null);
  const [trace, setTrace] = useState<RunTraceData | null>(null);
  const [traceError, setTraceError] = useState<string | null>(null);
  /** The step a click on a trace span opened in Steps (its key). */
  const [focus, setFocus] = useState<string | null>(null);
  const focusRef = useRef<HTMLLIElement | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = usePersistent<RunTab>("activity.runTab", "steps");
  const [show, setShow] = useState("all");
  // run review R12: words found in the log, and the error lines one at a time
  const [find, setFind] = useState("");
  const [at, setAt] = useState(-1);
  const logRef = useRef<HTMLOListElement | null>(null);
  const [nonce, setNonce] = useState(0);
  const after = useRef(0);
  const can = (p: string) => user.permissions.includes(p);

  const loaded = useRef(0);
  const [eventsTotal, setEventsTotal] = useState<number | null>(null);
  const [capped, setCapped] = useState(false);
  useEffect(() => { after.current = 0; loaded.current = 0; setEventsTotal(null); setCapped(false); setEvents([]); setRun(null); setAi(null); setTrace(null); setFocus(null); }, [id]);
  useEffect(() => {
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") onClose(); };
    window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key);
  }, [onClose]);
  useEffect(() => {
    let stop = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const tick = async () => {
      try {
        const r = await api.run(id, after.current);
        if (stop) return;
        const fresh = (r.events ?? []).filter((e) => e.seq > after.current);
        if (fresh.length) { after.current = Math.max(...fresh.map((e) => e.seq)); setEvents((o) => [...o, ...fresh]); }
        if (r.last_seq && r.last_seq > after.current) after.current = r.last_seq;   // a page whose last events could not be read
        if (r.events_total !== undefined) setEventsTotal(r.events_total);
        setRun(r); setError(null);
        // run review R2: a long run's events come a page at a time; read on until the last (up to MAX_EVENTS in the browser)
        loaded.current += r.events?.length ?? 0;
        if (r.more && loaded.current < MAX_EVENTS) timer = setTimeout(tick, 0);
        else if (r.more) setCapped(true);
        else if (isActive(r)) timer = setTimeout(tick, 2000);
        else api.runAiCalls(id).then((c) => { if (!stop) setAi(c); }, (e) => reportMinor("the run's AI calls", e));
      } catch (e) { if (!stop) setError(message(e)); }
    };
    tick();
    return () => { stop = true; clearTimeout(timer); };
  }, [api, id, nonce]);

  const x = useMemo(() => {
    const steps = new Map<string, Step>(), vars = new Map<string, string>();
    let total = 0, finished = 0, current: Step | null = null;
    const open: string[] = [];
    for (const e of events) {
      const d = (e.data ?? {}) as Record<string, unknown>;
      // Phase 4 G-b: events of child agents and AI agent tool runs come too; only the run's own steps count towards its progress
      const own = !e.runId || e.runId === id;
      if (e.type === "run.started" && !total && typeof d.totalSteps === "number" && !d.depth && own) total = d.totalSteps;
      if (e.stepId && e.type.startsWith("step.")) {
        const key = stepKey(e.runId, e.stepId, id);
        const s = steps.get(key) ?? { id: e.stepId, key, action: d.action, status: "running", retries: 0, ...(own ? {} : { run: e.runId }) };
        if (d.action) s.action = d.action;
        if (e.type === "step.started") { s.status = "running"; current = s; if (s.depth === undefined) s.depth = open.length; if (!open.includes(key)) open.push(key); }
        if (e.type === "step.finished" || e.type === "step.failed") { const at = open.lastIndexOf(key); if (at >= 0) open.splice(at, 1); }
        if (e.type === "step.finished") { s.status = "done"; s.ms = Number(d.durationMs ?? 0); if (own) finished++; }
        if (e.type === "step.failed") { s.status = "failed"; s.error = (d.code ? d.code + ": " : "") + String(d.message ?? ""); }
        if (e.type === "step.retry") s.retries++;
        if (e.type === "step.healed") s.healed = String(d.by ?? "fallback");
        steps.set(key, s);
      }
      if (e.type === "variable.set" && own) vars.set(String(d.name), String(d.value));
      // Phase 4.13: what a step set, as its output
      if (e.type === "variable.set" && e.stepId) {
        const s = steps.get(stepKey(e.runId, e.stepId, id));
        if (s) s.output = ((s.output ? s.output + "\n" : "") + d.name + " = " + d.value).slice(0, 2000);
      }
    }
    return { steps: [...steps.values()], vars, total, finished, current: current as Step | null, t0: seconds(events[0]?.ts) };
  }, [events, id]);
  const lines = useMemo(() => events.map((e) => {
    const d = (e.data ?? {}) as Record<string, unknown>;
    const a = actionLabel(names, d.action);
    const text = e.type === "step.started" ? "Started " + a
      : e.type === "step.finished" ? "Finished " + a + (d.durationMs != null ? " (" + duration(Number(d.durationMs)) + ")" : "")
      : e.type === "step.failed" ? "Failed " + a + ": " + (d.code ? d.code + " " : "") + String(d.message ?? "")
      : e.type === "step.retry" ? "Retry " + d.attempt + " after " + d.code
      : e.type === "step.healed" ? "Healed: found by its " + d.by + " (update the captured object)"
      : e.type === "log" ? String(d.message ?? "") + logFields(d.fields)
      : e.type === "guardrail" ? guardrailLine(d)
      : e.type === "variable.set" ? d.name + " = " + d.value
      : e.type === "run.started" ? "Run started" + (d.automation ? " " + d.automation : "")
      : e.type === "run.finished" ? "Run " + d.status + (d.durationMs != null ? " (" + duration(Number(d.durationMs)) + ")" : "")
      : e.type === "error_handler.started" ? "Error handler (On error) started for " + d.code
      : e.type === "error_handler.finished" ? "Error handler (On error) " + (d.status === "failed" ? "failed; the run keeps the original error" : "finished")
      : e.type;
    const kind = e.type === "step.failed" || e.type === "step.retry" || e.type.startsWith("error_handler.") ? "errors" : e.type === "log" || e.type === "guardrail" ? "logs" : e.type === "variable.set" ? "vars" : "other";
    return { seq: e.seq, t: e.ts != null ? "+" + (seconds(e.ts) - x.t0).toFixed(2) + "s" : "", step: e.stepId ?? "", text, kind };
  }), [events, names, x.t0]);

  const control = (what: "pause" | "resume" | "stop") => (what !== "stop" || confirm("Stop this run after the current step?")) && api.control(id, what).then(() => {
    onNotice({ pause: "Pause asked for: the agent pauses after the current step.", resume: "Resumed.", stop: "Stop asked for: the agent stops after the current step." }[what]);
    setNonce((n) => n + 1); onChanged();
  }, (e) => setError(message(e)));
  const again = () => api.rerun(id).then((r) => { onNotice("Started again as run " + r.run_id + "."); onChanged(); onOpen(r.run_id); }, (e) => setError(message(e)));
  const download = () => save(id + ".log", lines.map((l) => l.t + "  " + (l.step ? "[" + l.step + "] " : "") + l.text).join("\r\n") + "\r\n", "text/plain");

  const active = run ? isActive(run) : false;
  const state = run ? runState(run) : "";
  const err = parseError(run?.error);
  const elapsed = run ? run.duration_ms ?? (run.started ? Date.now() - Date.parse(run.started) : null) : null;
  const needle = find.trim().toLowerCase();
  const shown = lines.filter((l) => (show === "all" || l.kind === show) && (!needle || (l.step + " " + l.text).toLowerCase().includes(needle)));
  const errorLines = shown.filter((l) => l.kind === "errors").map((l) => l.seq);
  /** Moves to the next (1) or previous (-1) error line shown, around the ends, and scrolls it into view. */
  const goError = (dir: 1 | -1) => {
    if (!errorLines.length) return;
    const i = at < 0 ? (dir === 1 ? 0 : errorLines.length - 1) : (errorLines.indexOf(at) + dir + errorLines.length) % errorLines.length;
    const seq = errorLines[i < 0 ? 0 : i];
    setAt(seq);
    logRef.current?.querySelector<HTMLElement>('[data-seq="' + seq + '"]')?.scrollIntoView?.({ block: "center" });
  };
  const tabs: [RunTab, string][] = [["steps", "Steps (" + x.steps.length + ")"], ["trace", "Trace"], ["log", "Log (" + events.length + ")"], ["vars", "Variables (" + x.vars.size + ")"], ["io", "Inputs and outputs"],
    ...(ai?.length ? [["ai", "AI calls (" + ai.length + ")"] as [RunTab, string]] : [])];
  const open = tabs.some(([t]) => t === tab) ? tab : "steps";
  // Phase 4.11: the trace is built by One CommandCenter from the run's events when the tab is opened, and again when the run ends
  useEffect(() => {
    if (open !== "trace" || !run) return;
    let stop = false;
    api.runTrace(id).then((t) => { if (!stop) { setTrace(t); setTraceError(null); } }, (e) => { if (!stop) setTraceError(message(e)); });
    return () => { stop = true; };
  }, [api, id, open, active, nonce, !!run]);   // eslint-disable-line react-hooks/exhaustive-deps
  // a span opened in Steps: shown and marked there
  useEffect(() => { if (open === "steps" && focus) focusRef.current?.scrollIntoView?.({ block: "nearest" }); }, [open, focus]);
  const openStep = (sub: string, step: string) => { setFocus(stepKey(sub, step, id)); setTab("steps"); };
  // Phase 4.12: "Why did this fail?"
  const why = useWhyFailed(api, id);

  const errStep = err?.stepId ? x.steps.find((st) => st.id === err.stepId && !st.run) : undefined;
  const retry = (run?.error ? (() => { try { return (JSON.parse(run.error) as { retryable?: boolean }).retryable; } catch { return undefined; } })() : undefined);
  const title = run ? "Run of " + name(run.bot_path) : "Run";

  return (
    <aside className="cc-run-panel" role="dialog" aria-modal="false" aria-label={title}>
      <div className="cc-run-head">
        {run && <span className={"cc-pill is-" + (PILL[state] ?? "pending")}><span className="cc-pill-dot" />{STATUS[state] ?? run.status}</span>}
        <h2>{run ? name(run.bot_path) : "Run"}</h2>
        <HelpButton topic={HELP_RUN} />
        <span className="ov-fill" />
        <span className="cc-none ui-mono" title={id}>{id.length > 16 ? id.slice(0, 14) + "…" : id}</span>
        <Button kind="plain" disabled={!newer} onClick={() => newer && onOpen(newer)}>‹ Newer</Button>
        <Button kind="plain" disabled={!older} onClick={() => older && onOpen(older)}>Older ›</Button>
        <CloseView onClick={onClose} />
      </div>
      <div className="cc-run-body">
      {error && <PageError text={error} />}
      {!run && !error && <p className="cc-none" role="status">Loading…</p>}
      {run && <>
        {err && <div className="cc-errbox" role="note" aria-label="Why it ended">
          <div><strong className="cc-run-code">{err.code ?? "Error"}</strong> {err.message}</div>
          {err.stepId && <div className="cc-run-at">At step <strong>{err.stepId}{errStep ? " · " + actionLabel(names, errStep.action) : ""}</strong>.
            {retry === false ? " Not retryable: the same input fails again until the agent changes." : retry ? " Retryable: running it again may work." : ""}</div>}
          {err.suggestedFix && <div>Fix: {err.suggestedFix}</div>}
          {err.code && <span>{!active && <><Button kind="secondary" disabled={why.busy} onClick={why.ask}>{why.busy ? "Asking…" : "Why did this fail?"}</Button> </>}
            <Button kind="secondary" onClick={() => onSearch(err.code!)}>Every run that failed this way</Button>
            {errorLink(err.code) && <> <a className="ui-learn-more" href={errorLink(err.code)} target="_blank" rel="noopener noreferrer">Learn more</a></>}</span>}
          <WhyFailedAnswer answer={why.answer} error={why.error} label={(a) => actionLabel(names, a)}
            feedback={(a) => <AiFeedback send={(rating, comment) => api.aiFeedback({ kind: "run_explain", rating, comment, ref: "run_explain:" + id, run_id: id,
              connection: a.ai?.connection ?? undefined, question: "Why did this run fail? " + a.plain.code + ": " + a.plain.message, answer: a.ai?.text })} />} />
        </div>}
        <p className="cc-run-state"><span className="cc-none">{run.status === "queued" ? "Waiting for " + (run.device_name ?? run.device_id ?? "a runner")
            : active ? "Running for " + duration(elapsed) : !run.started ? "It ended before it started" : (run.status === "success" ? "Finished in " : "Ended after ") + duration(elapsed)}</span></p>
        {(active || x.total > 0) && <div className="cc-run-progress">
          <progress max={x.total || 1} value={x.total ? x.finished : run.status === "success" ? 1 : 0} aria-label="Steps done" />
          <span className="cc-none">{x.finished}{x.total ? " of " + x.total : ""} steps{active && x.current ? " · now: " + actionLabel(names, x.current.action) + " [" + x.current.id + "]" : ""}</span>
        </div>}
        <dl className="cc-facts cc-facts-wide">
          <dt>Agent</dt><dd>{run.bot_path}{run.version ? " (version " + run.version + ")" : ""}</dd>
          <dt>Runner</dt><dd>{run.device_name ?? run.device_id ?? ""}</dd>
          <dt>Started by</dt><dd>{startedBy(run)} · {howStarted(run.source)}</dd>
          {sourceLink(run.source_link)}
          <dt>Queued</dt><dd>{when(run.created)}</dd>
          <dt>Started</dt><dd>{when(run.started)}</dd>
          <dt>Ended</dt><dd>{when(run.finished)}</dd>
          <dt>Steps run</dt><dd>{run.steps ?? x.finished}</dd>
          {!!run.healed_steps && <><dt>Healed</dt><dd title={HEALED_TIP}>{healedText(run)}: found by a fallback locator</dd></>}
          <dt>Run id</dt><dd className="ui-mono">{run.id}</dd>
        </dl>
        <div className="ov-tabs cc-list-tabs cc-run-tabs" role="tablist" aria-label="Run details">
          {tabs.map(([t, l]) => <button key={t} type="button" role="tab" className="ov-tab" aria-selected={open === t} onClick={() => setTab(t)}>{l}</button>)}
        </div>
        {open === "steps" && (x.steps.length ? <ol className="cc-run-steps" aria-label="Steps">
          {x.steps.map((s) => <li key={s.key} ref={focus === s.key ? focusRef : undefined} className={"is-" + s.status + (focus === s.key ? " is-focus" : "")}
            aria-current={focus === s.key ? "step" : undefined} style={{ paddingLeft: 10 + 22 * (s.depth ?? 0) }}>
            <span className={"cc-run-ic is-" + s.status} role="img" aria-label={s.status === "done" ? "Done" : s.status === "failed" ? "Failed" : "Running"}>{s.status === "done" ? "✓" : s.status === "failed" ? "!" : "…"}</span>
            <span className="ui-mono cc-none">{s.id}</span>
            <span className="cc-run-step">{s.run && <><span className="cc-tag" title={"Run " + s.run}>{subRunLabel(s.run)}</span> </>}
              {actionLabel(names, s.action)}{s.retries ? <span className="cc-none"> · retried {s.retries}×</span> : null}
              {s.healed ? <span className="cc-none" title={HEALED_TIP}> · healed: found by its {s.healed}</span> : null}
              {s.action === AI_AGENT && s.status !== "running" && <AiFeedback compact send={(rating, comment) => api.aiFeedback({ kind: "agent_step", rating, comment,
                ref: "agent_step:" + id + ":" + s.key, run_id: id, step_id: s.id, answer: s.output })} />}
              {s.error && <span className="cc-run-err">{s.error}</span>}</span>
            <span className="cc-num cc-none">{s.status === "running" ? "" : duration(s.ms)}</span>
          </li>)}
        </ol> : <p className="cc-none">{active ? "Waiting for the runner to start the agent…" : "No steps were recorded."}</p>)}
        {open === "trace" && (traceError ? <PageError text={traceError} />
          : !trace ? <p className="cc-none" role="status">Loading the trace…</p>
          : <>
            {active && <p className="cc-none">The trace so far; it is read again when the run ends.</p>}
            <TraceWaterfall trace={trace} label={(a) => actionLabel(names, a)} duration={duration} onStep={openStep} />
          </>)}
        {open === "log" && <>
          <div className="cc-bar cc-bar-tight"><Select aria-label="Show in the log" value={show} onChange={(e) => setShow(e.target.value)}
            options={[{ value: "all", label: "Everything" }, { value: "errors", label: "Errors and retries" }, { value: "logs", label: "Log messages" }, { value: "vars", label: "Variables set" }]} />
            <TextInput type="search" aria-label="Find in the log" placeholder="Find in the log" value={find} onChange={(e) => { setFind(e.target.value); setAt(-1); }} />
            {needle && <span className="cc-none" role="status">{shown.length} line{shown.length === 1 ? "" : "s"}</span>}
            <Button kind="plain" disabled={!errorLines.length} onClick={() => goError(-1)}>Previous error</Button>
            <Button kind="plain" disabled={!errorLines.length} onClick={() => goError(1)}>Next error</Button>
            {errorLines.length > 0 && <span className="cc-none">{at >= 0 ? errorLines.indexOf(at) + 1 + " of " : ""}{errorLines.length} error{errorLines.length === 1 ? "" : "s"}</span>}</div>
          {shown.length ? <ol className="cc-log" aria-label="Steps and log" ref={logRef}>{shown.map((l) =>
            <li key={l.seq} data-seq={l.seq} aria-current={l.seq === at ? "true" : undefined} className={(l.kind === "errors" ? "is-bad" : "") + (l.seq === at ? " is-at" : "") || undefined}>
              <span className="cc-log-t">{l.t}</span><span className="cc-log-step">{l.step}</span>{l.text}</li>)}</ol>
            : <p className="st-muted">{needle ? "No line has “" + find.trim() + "”." : "Nothing to show."}</p>}
        </>}
        {open === "vars" && (x.vars.size ? <table className="st-table" aria-label="Variables">
          <thead><tr><th scope="col">Variable</th><th scope="col">Last value</th></tr></thead>
          <tbody>{[...x.vars.entries()].map(([k, v]) => <tr key={k}><td className="ui-mono">{k}</td><td className="ui-mono">{v}</td></tr>)}</tbody>
        </table> : <p className="st-muted">No variables were set{active ? " yet" : ""}. Credentials always show as ****.</p>)}
        {open === "io" && <div className="cc-grid2">
          <div><h3 className="cc-log-title">Inputs</h3><pre className="cc-log" aria-label="Inputs">{json(run.inputs)}</pre></div>
          <div><h3 className="cc-log-title">Outputs</h3><pre className="cc-log" aria-label="Outputs">{run.outputs ? json(run.outputs) : active ? "Available when the run ends." : "{}"}</pre></div>
        </div>}
        {open === "ai" && ai && <table className="st-table" aria-label="AI calls">
          <thead><tr>{["When", "Purpose", "Model", "Tokens in + out", "Cost", "Time", "Masked", "Tools"].map((h) => <th key={h} scope="col">{h}</th>)}</tr></thead>
          <tbody>{ai.map((c, i) => <tr key={i}><td>+{((Date.parse(c.ts) - Date.parse(run.started ?? c.ts)) / 1000).toFixed(1)}s</td><td>{c.purpose ?? ""}</td>
            <td>{(c.model ?? "") + (c.connection ? " (" + c.connection + ")" : "")}</td><td>{(c.input_tokens ?? 0) + " + " + (c.output_tokens ?? 0)}</td>
            <td>{c.cost != null ? costText({ [c.currency ?? ""]: c.cost }) : "—"}</td>
            <td>{c.latency_ms ? duration(c.latency_ms) : ""}</td><td>{c.masked ? Object.entries(c.masked).map(([k, n]) => k + " " + n).join(", ") : ""}</td>
            <td>{(c.tool_calls ?? []).join(", ")}</td></tr>)}</tbody>
        </table>}
      </>}
      </div>
      {run && <div className="cc-run-foot">
        <Button kind="plain" onClick={download} disabled={!events.length}>Download log</Button>
        {eventsTotal !== null && eventsTotal > events.length && <span className="cc-none" role="status">
          {capped ? "Showing the first " + events.length.toLocaleString() + " of " + eventsTotal.toLocaleString() + " events" : "Reading events: " + events.length.toLocaleString() + " of " + eventsTotal.toLocaleString() + "…"}</span>}
        <span className="ov-fill" />
        {active && run.status === "running" && can("runs.stop") && (run.pause_requested
          ? <Button kind="secondary" onClick={() => control("resume")}>Resume</Button> : <Button kind="secondary" onClick={() => control("pause")}>Pause</Button>)}
        {active && can("runs.stop") && !run.cancel_requested && <Button kind="danger" onClick={() => control("stop")}>Stop</Button>}
        {!active && can("runs.start") && <Button kind="primary" onClick={again}>Run again</Button>}
      </div>}
    </aside>
  );
}
