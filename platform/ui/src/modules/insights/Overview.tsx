import "./consoleApi";
import { useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import type { Alert, CrApi, CrUser, Dashboard, ModelConnection, Run, Runner, Schedule, WorkQueue } from "../../api/cr";
import type { AlertRule, CustomDashboard, Operations } from "./consoleApi";
import { MailDialog } from "./Dashboards";
import { Button, DateRange, HelpButton, listHref, rangeDays, rangeFrom, rangeParams, rangeShort, rangeWords, useListState, type DateRangeValue, type HelpTopic } from "../../components";
import { rowClick } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";

/**
 * Monitor > Overview: how agents, runners, queues and AI connections are doing now, on one screen (reviewed
 * 31 Oct 2026). Laid out as the design plan's step 2b (dense and clean): one row of figures with an icon each, what
 * needs attention in one tabbed panel, the latest runs as a table, and short side panels; "all clear" is one line.
 * Each figure opens the page behind it. Only what the viewer may see is shown; it refreshes every 30 seconds.
 * Review round 2 (31 Oct 2026): the latest runs as in Agent activity (its status pills, the agent icon and version, a row
 * opens the run, the error's message on hover), and the next scheduled runs.
 * Item 11 (docs/research/input-help-check.md): no short side panels. Runners, upcoming runs, work queues and AI use are
 * one card each with "View all", which opens their own full page (Runner status, Upcoming runs, Operations > Work
 * queues, AI governance); what is not set up yet stays as a short list.
 */
const HELP: HelpTopic = { title: "Overview", about: "How your agents, runners, work queues and AI connections are doing now, and what needs attention. "
  + "It refreshes every 30 seconds and shows only what you may see.",
  items: [
    { name: "Period", text: "The period for the run figures (the last 24 hours unless changed), failed runs and why they failed. "
      + "Alerts, runners and queues always show how they are now." },
    { name: "Figures", text: "Open alerts, runs going on, the share completed, failed runs, runners online, queue items waiting, AI tokens and hours saved. "
      + "Click a figure to open the page behind it; red means it needs a look." },
    { name: "Needs attention", text: "Everything to look at in one list: open alerts, failed runs, runners that are offline, out of service, "
      + "over a limit or out of date, and work queues behind." },
    { name: "Alerts, Failed runs, Runners, Queues", text: "The same, one kind at a time. Failed runs groups the failures by error; "
      + "click an error to see those runs." },
    { name: "Latest runs", text: "The last few runs, as in Agent activity. Click a run to open it." },
    { name: "Runners, Upcoming runs, Work queues, AI use", text: "A card each with the main figure; View all opens its own full page." },
    { name: "Set up next", text: "Things not set up yet, such as work queues, model connections, alert rules or minutes saved, with a link to do it." },
    { name: "Create alert rule", text: "Opens Alerts with a new rule ready to fill in. It needs the Manage alert rules permission." },
  ] };
export const name = (path: string) => path.split("/").pop()!.replace(/\.(flow|process)\.json$/, "");
export const time = (t?: string | null) => {
  if (!t) return "";
  const d = new Date(t);
  return d.toDateString() === new Date().toDateString() ? d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })
    : d.toLocaleDateString([], { day: "numeric", month: "short" }) + " " + d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
};
const took = (ms?: number | null) => ms == null ? "" : ms < 60000 ? Math.round(ms / 1000) + " s" : Math.floor(ms / 60000) + " min " + Math.round((ms % 60000) / 1000) + " s";
const short = (n: number) => n >= 1_000_000 ? Math.round(n / 100_000) / 10 + "M" : n >= 1000 ? Math.round(n / 100) / 10 + "k" : String(n);
const waiting = (q: WorkQueue) => (q.counts.new ?? 0) + (q.counts.retry ?? 0);
const errCode = (e?: string | null) => { if (!e) return ""; try { return JSON.parse(e).code ?? ""; } catch { return ""; } };
const errText = (e?: string | null) => { if (!e) return ""; try { return JSON.parse(e).message ?? ""; } catch { return e; } };
/** A run's state as Agent activity names and colours it. */
const STATUS: Record<string, string> = { queued: "Queued", running: "Running", paused: "Paused", stopping: "Stopping", success: "Completed", failed: "Failed", stopped: "Stopped" };
const PILL: Record<string, string> = { queued: "pending", running: "active", paused: "pending", stopping: "pending", success: "success", failed: "failed", stopped: "stopped" };
/** The Agent activity address for a tab and filters. */
const activity = (p: Record<string, string>) => listHref("activity", p);
/** Why a runner needs attention, or null when it is fine. */
export function trouble(d: Runner): string | null {
  if (d.status === "disabled") return null;
  if (d.maintenance) return d.maintenance === "drain" ? "Out of service, finishing its runs" : "Out of service";
  if (d.status === "offline") return "Offline" + (d.last_seen ? " since " + time(d.last_seen) : "");
  if (d.over_limit) return "Busy: " + d.over_limit;
  if (d.up_to_date === false) return "OneRunner out of date";
  return null;
}

/** A small coloured tile with a white sign, one per kind of thing. */
type Kind = "alert" | "run" | "ok" | "failed" | "runner" | "queue" | "ai" | "hours";
const KIND: Record<Kind, [string, ReactNode]> = {
  alert: ["#b42318", <path d="M6 8a6 6 0 1 1 12 0c0 7 3 9 3 9H3s3-2 3-9" />],
  run: ["#2f6fde", <path d="M8 5v14l11-7z" fill="#fff" stroke="none" />],
  ok: ["#1d7a46", <path d="m5 12 5 5 9-10" />],
  failed: ["#b42318", <path d="M6 6l12 12M18 6 6 18" />],
  runner: ["#0f766e", <><rect x="3" y="4" width="18" height="12" rx="1" /><path d="M8 20h8" /></>],
  queue: ["#0e7490", <path d="M4 6h16M4 12h16M4 18h10" />],
  ai: ["#7c3aed", <path d="m12 3 2 5 5 2-5 2-2 5-2-5-5-2 5-2z" fill="#fff" stroke="none" />],
  hours: ["#1d7a46", <><circle cx="12" cy="12" r="8" /><path d="M12 8v4l3 2" /></>],
};
const Tile = ({ kind }: { kind: Kind }) => <span className="ov-ic" style={{ background: KIND[kind][0] }} aria-hidden="true">
  <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="#fff" strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round">{KIND[kind][1]}</svg></span>;

type Tab = "summary" | "alerts" | "failed" | "runners" | "queues";

export function Overview({ api, user }: { api: CrApi; user: CrUser }) {
  // monitor review OV3: the period and the tab are in the address, so Back and a shared link open the same view
  const view = useListState({ page: "insights", keys: ["range", "from", "to", "tab"], defaults: { range: "24h", tab: "summary" } });
  const range = useMemo(() => rangeFrom(view.values.range, view.values.from, view.values.to, { key: "24h" }), [view.values.range, view.values.from, view.values.to]);
  const setRange = (r: DateRangeValue) => view.set({ range: r.key, from: r.from ?? "", to: r.to ?? "" });
  const [d, setD] = useState<Dashboard | null>(null);
  const [ops, setOps] = useState<Operations | null>(null);
  const [runners, setRunners] = useState<Runner[] | null>(null);
  const [queues, setQueues] = useState<WorkQueue[] | null>(null);
  const [ai, setAi] = useState<ModelConnection[] | null>(null);
  const [alerts, setAlerts] = useState<{ alerts: Alert[]; open: number } | null>(null);
  const [rules, setRules] = useState<AlertRule[] | null>(null);
  const [latest, setLatest] = useState<Run[] | null>(null);
  const [schedules, setSchedules] = useState<Schedule[] | null>(null);
  const tab = (["summary", "alerts", "failed", "runners", "queues"].includes(view.values.tab) ? view.values.tab : "summary") as Tab;
  const setTab = (t: Tab) => view.set({ tab: t });
  const [error, setError] = useState<string | null>(null);
  const [at, setAt] = useState<Date | null>(null);
  const can = (p: string) => user.permissions.includes(p);
  /** The same period in Agent activity's address. */
  const pq: Record<string, string> = { period: range.key, ...(range.from ? { from: range.from } : {}), ...(range.to ? { to: range.to } : {}) };

  const load = useCallback(async () => {
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
    const no = Promise.reject();
    no.catch(() => {});
    const [a, b, c, q, m, al, ru, la, sc] = await Promise.allSettled([api.dashboard(tz), can("analytics.view") ? api.operations({ ...rangeParams(range), top: "6", previous: "0", tz }) : no,
      can("devices.view") ? api.devices() : no, can("queues.view") ? api.queues() : no,
      can("connections.manage") ? api.modelConnections() : no, api.alerts({ status: "open", limit: "50" }), api.alertRules(),
      can("runs.view") ? api.runs({ limit: "6" }) : no, can("schedules.view") ? api.schedules() : no]);
    if (a.status === "fulfilled") setD(a.value);
    if (b.status === "fulfilled") setOps(b.value);
    setError(b.status === "rejected" && b.reason ? (b.reason instanceof Error ? b.reason.message : String(b.reason)) : null);
    setRunners(c.status === "fulfilled" ? c.value : null);
    setQueues(q.status === "fulfilled" ? q.value : null);
    setAi(m.status === "fulfilled" ? m.value : null);
    setAlerts(al.status === "fulfilled" ? al.value : null);
    setRules(ru.status === "fulfilled" ? ru.value : null);
    setLatest(la.status === "fulfilled" ? la.value.runs : null);
    setSchedules(sc.status === "fulfilled" ? sc.value : null);
    setAt(new Date());
  }, [api, range.key, range.from, range.to]);   // eslint-disable-line react-hooks/exhaustive-deps
  // monitor review OV5: no refresh while the tab is hidden; a fresh one on coming back
  useEffect(() => {
    load();
    const t = setInterval(() => { if (document.visibilityState !== "hidden") load(); }, 30000);
    const back = () => { if (document.visibilityState === "visible") load(); };
    document.addEventListener("visibilitychange", back);
    return () => { clearInterval(t); document.removeEventListener("visibilitychange", back); };
  }, [load]);

  // monitor review OV5: the figures as CSV (recorded in the audit trail), and e-mailed like a dashboard
  const [mail, setMail] = useState<CustomDashboard | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const exportCsv = () => api.operationsCsv("overview", { ...rangeParams(range), tz: Intl.DateTimeFormat().resolvedOptions().timeZone }).then((text) => {
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    a.download = "overview-" + rangeShort(range).replace(/\W+/g, "-").toLowerCase() + ".csv";
    document.body.appendChild(a); a.click(); a.remove();
  }, (e) => setError(e instanceof Error ? e.message : String(e)));
  const mailIt = () => api.overviewDashboard(Math.min(365, Math.max(1, Math.round(rangeDays(range) ?? 1)))).then(setMail, (e) => setError(e instanceof Error ? e.message : String(e)));
  const t = ops?.totals;
  const finished = t ? t.success + t.failed : 0;
  const live = (runners ?? []).filter((x) => x.status !== "disabled");
  const online = live.filter((x) => x.status === "online").length;
  const attention = live.map((x) => ({ x, why: trouble(x)! })).filter((r) => r.why);
  const overdue = (queues ?? []).reduce((n, q) => n + (q.overdue ?? 0), 0);
  const lateQueues = (queues ?? []).filter((q) => (q.overdue ?? 0) > 0 || (!q.processing && waiting(q) > 0));
  const tokens = (ai ?? []).reduce((n, c) => n + (c.tokens_this_month ?? 0), 0);
  const budget = (ai ?? []).reduce((n, c) => n + (c.monthly_tokens ?? 0), 0);
  const critical = (alerts?.alerts ?? []).filter((a) => a.severity === "critical").length;
  const reasons = ops?.failure_reasons ?? [];
  const counts: Record<Exclude<Tab, "summary">, number | null> = { alerts: alerts ? alerts.open : null, failed: t ? t.failed : null,
    runners: runners ? attention.length : null, queues: queues ? lateQueues.length : null };
  const problems = Object.values(counts).reduce<number>((n, v) => n + (v ?? 0), 0);
  const setUp = [
    queues && !queues.length && can("queues.manage") && { kind: "queue" as Kind, text: "No work queues yet", link: "Create one", href: "#/queues" },
    ai && !ai.length && { kind: "ai" as Kind, text: "No model connections yet", link: "Add one", href: "#/connections" },
    rules && !rules.length && can("alerts.manage") && { kind: "alert" as Kind, text: "No alert rules yet", link: "Make one", href: "#/alerts" },
    d && d.hours_saved_30d === 0 && { kind: "hours" as Kind, text: "No hours saved counted yet", link: "Set minutes saved", href: "#/business?tab=value" },
  ].filter(Boolean) as { kind: Kind; text: string; link: string; href: string }[];
  const figs: { kind: Kind; label: string; value: string; meta: string; href?: string; bad?: boolean }[] = [
    ...(alerts ? [{ kind: "alert" as Kind, label: "Open alerts", value: String(alerts.open), meta: critical ? critical + " critical" : "none critical", href: "#/alerts", bad: alerts.open > 0 }] : []),
    ...(d && can("runs.view") ? [{ kind: "run" as Kind, label: "Running", value: String(d.running), meta: d.queued + " waiting", href: activity({ tab: "progress" }) }] : []),
    ...(t ? [{ kind: "ok" as Kind, label: "Completed", value: t.success_rate == null ? "–" : t.success_rate + "%", meta: finished ? "of " + finished + " finished" : "no run finished", href: activity({ tab: "completed", ...pq }) },
      { kind: "failed" as Kind, label: "Failed", value: String(t.failed), meta: rangeShort(range), href: activity({ tab: "completed", status: "failed", ...pq }), bad: t.failed > 0 }] : []),
    ...(runners ? [{ kind: "runner" as Kind, label: "Runners", value: online + " / " + live.length, meta: attention.length ? attention.length + " need attention" : "all fine", href: "#/devices", bad: attention.length > 0 }] : []),
    ...(queues ? [{ kind: "queue" as Kind, label: "Queue items", value: String(queues.reduce((n, q) => n + waiting(q), 0)), meta: overdue + " overdue", href: "#/operations?tab=queues", bad: overdue > 0 }] : []),
    ...(ai ? [{ kind: "ai" as Kind, label: "AI tokens", value: short(tokens), meta: budget ? Math.round(100 * tokens / budget) + "% of budget" : "this month", href: "#/connections", bad: budget > 0 && tokens >= 0.8 * budget }] : []),
    ...(d?.hours_saved_30d != null ? [{ kind: "hours" as Kind, label: "Hours saved", value: d.hours_saved_30d.toLocaleString(undefined, { maximumFractionDigits: 1 }), meta: "last 30 days", href: "#/business?tab=value" }] : []),
  ];
  const next = (schedules ?? []).filter((s) => s.enabled && s.next_run).sort((x, y) => x.next_run!.localeCompare(y.next_run!)).slice(0, 5);
  /** The runner a run ran on: its name, or "Removed runner" once it is gone (its id on hover). */
  const runnerOf = (r: Run) => r.device_name ?? (runners ?? []).find((x) => x.id === r.device_id)?.name ?? (r.device_id ? (runners ? "Removed runner" : r.device_id) : "");
  const tabs: [Tab, string][] = [["summary", "Needs attention"], ["alerts", "Alerts"], ["failed", "Failed runs"], ["runners", "Runners"], ["queues", "Queues"]];

  return (
    <section className="st-page cc-home ov" aria-labelledby="cc-ov-title">
      <header className="ov-head">
        <PageTitle id="cc-ov-title" name="Overview" />
        <HelpButton topic={HELP} /><PageIntro k="page:insights" />
        <span className="ov-fill" />
        {at && <span className="ov-meta" role="status">Updated {at.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}</span>}
        <DateRange label="Period" value={range} onChange={setRange} choices={["24h", "today", "yesterday", "7d", "30d", "custom"]} />
        <button type="button" className="ov-icon-btn" aria-label="Refresh" title="Refresh" onClick={load}>
          <svg aria-hidden="true" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2"><path d="M21 12a9 9 0 1 1-3-6.7L21 8" /><path d="M21 3v5h-5" /></svg></button>
        {can("analytics.view") && <Button kind="secondary" onClick={exportCsv}>Export CSV</Button>}
        {can("insights.design") && <Button kind="secondary" onClick={mailIt}>E-mail…</Button>}
        {can("alerts.manage") && <a className="ui-btn ui-btn-primary" href="#/alerts?new=1">Create alert rule</a>}
      </header><PageTabs />
      {error && <p className="st-alert" role="alert">{error}</p>}

      {figs.length > 0 && <div className="ov-panel ov-figs" role="group" aria-label="Figures" style={{ gridTemplateColumns: `repeat(${figs.length}, minmax(0, 1fr))` }}>
        {figs.map((f) => <a key={f.label} className="ov-fig" href={f.href}>
          <span className="ov-fig-l"><Tile kind={f.kind} />{f.label}</span>
          <span className={"ov-fig-v" + (f.bad ? " is-bad" : "")}>{f.value}</span>
          <span className="ov-fig-m">{f.meta}</span></a>)}
      </div>}

      <div className="ov-grid ov-grid-single">
        <div className="ov-main">
          <div className="ov-panel">
            <div className="ov-tabs" role="tablist" aria-label="Needs attention">{tabs.map(([k, l]) => {
              const n = k === "summary" ? null : counts[k];
              if (k !== "summary" && n == null) return null;
              return <button key={k} type="button" role="tab" aria-selected={tab === k} className="ov-tab" onClick={() => setTab(k)}>
                {l}{n != null && <span className={"ov-cnt" + (n ? " is-bad" : "")}>{n}</span>}</button>;
            })}</div>
            {tab === "summary" && (problems ? <ul className="ov-rows" aria-label="What needs attention">
              {(alerts?.alerts ?? []).slice(0, 3).map((a) => <li key={a.id}><Tile kind="alert" />{a.link ? <a href={a.link}>{a.message}</a> : a.message}<span className="ov-r">{time(a.raised)}</span></li>)}
              {t && t.failed > 0 && <li><Tile kind="failed" /><a href={activity({ tab: "completed", status: "failed", ...pq })}>{t.failed} run{t.failed === 1 ? "" : "s"} failed {rangeWords(range)}</a>
                <span className="ov-r">{reasons[0] ? "mostly " + reasons[0].code : ""}</span></li>}
              {attention.map(({ x, why }) => <li key={x.id}><Tile kind="runner" /><a href="#/devices">{x.nickname || x.name}</a><span className="ov-r ov-bad">{why}</span></li>)}
              {lateQueues.map((q) => <li key={q.id}><Tile kind="queue" /><a href="#/operations?tab=queues">{q.name}</a>
                <span className="ov-r ov-bad">{q.overdue ? q.overdue + " overdue" : "processing is off, " + waiting(q) + " waiting"}</span></li>)}
            </ul> : <p className="ov-ok"><svg aria-hidden="true" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.6"><path d="m5 12 5 5 9-10" /></svg>Nothing needs attention {rangeWords(range)}.</p>)}
            {tab === "alerts" && ((alerts?.alerts.length ?? 0) ? <table className="ov-t" aria-label="Open alerts">
              <thead><tr><th>Severity</th><th>Alert</th><th>Rule</th><th className="n">Raised</th></tr></thead>
              <tbody>{alerts!.alerts.slice(0, 8).map((a) => <tr key={a.id}><td><span className={"ov-pill is-" + a.severity}>{a.severity === "critical" ? "Critical" : "Warning"}</span></td>
                <td>{a.link ? <a href={a.link}>{a.message}</a> : a.message}</td><td>{a.rule_name}</td><td className="n">{time(a.raised)}</td></tr>)}</tbody>
            </table> : <p className="ov-ok">No open alerts.</p>)}
            {tab === "failed" && (reasons.length ? <table className="ov-t" aria-label="Why runs failed">
              <thead><tr><th>Error</th><th className="n">Runs</th><th>Mostly in</th><th className="n">Last</th></tr></thead>
              <tbody>{reasons.map((r) => <tr key={r.code}><td><a href={activity({ tab: "completed", status: "failed", q: r.code, ...pq })}>{r.code}</a></td>
                <td className="n">{r.runs}</td><td>{r.agent ? name(r.agent) : ""}</td><td className="n">{time(r.last)}</td></tr>)}</tbody>
            </table> : <p className="ov-ok">No run failed {rangeWords(range)}.</p>)}
            {tab === "runners" && (attention.length ? <table className="ov-t" aria-label="Runners needing attention">
              <thead><tr><th>Runner</th><th>Why</th><th className="n">CPU</th><th className="n">Memory</th></tr></thead>
              <tbody>{attention.map(({ x, why }) => <tr key={x.id}><td><a href="#/devices">{x.nickname || x.name}</a></td><td className="ov-bad">{why}</td>
                <td className="n">{x.cpu_pct != null ? Math.round(x.cpu_pct) + "%" : ""}</td><td className="n">{x.mem_pct != null ? Math.round(x.mem_pct) + "%" : ""}</td></tr>)}</tbody>
            </table> : <p className="ov-ok">{live.length === 1 ? "Your runner is online, up to date and within its limits." : "All " + live.length + " runners are online, up to date and within their limits."}</p>)}
            {tab === "queues" && (lateQueues.length ? <table className="ov-t" aria-label="Work queues behind">
              <thead><tr><th>Queue</th><th className="n">Waiting</th><th className="n">Overdue</th><th>Processing</th></tr></thead>
              <tbody>{lateQueues.map((q) => <tr key={q.id}><td><a href="#/operations?tab=queues">{q.name}</a></td><td className="n">{waiting(q)}</td>
                <td className={"n" + (q.overdue ? " ov-bad" : "")}>{q.overdue ?? 0}</td><td className={q.processing ? undefined : "ov-bad"}>{q.processing ? "On" : "Off"}</td></tr>)}</tbody>
            </table> : <p className="ov-ok">{queues?.length ? "Every queue is within its target time." : "No work queues yet."}</p>)}
          </div>

          {latest && <div className="ov-panel">
            <div className="ov-ph"><h2>Latest runs</h2><a href="#/activity?tab=completed" className="ov-more">Agent activity ›</a></div>
            {latest.length ? <table className="ov-t" aria-label="Latest runs">
              <thead><tr><th>Status</th><th>Agent</th><th>Runner</th><th>Start time</th><th className="n">Duration</th><th>Error message</th></tr></thead>
              <tbody>{latest.map((r) => <tr key={r.id} className="is-open" title="Open this run in Agent activity" onClick={rowClick(() => { location.hash = "#/activity?run=" + encodeURIComponent(r.id); })}>
                <td><span className={"cc-pill is-" + (PILL[r.status] ?? "pending")}><span className="cc-pill-dot" />{STATUS[r.status] ?? r.status}</span></td>
                <td><span className="cc-aico" aria-hidden="true">A</span><a href={"#/activity?run=" + encodeURIComponent(r.id)}>{name(r.bot_path)}</a>{r.version ? " v" + r.version : ""}</td>
                <td title={r.device_id ?? undefined}>{runnerOf(r)}</td>
                <td>{time(r.started ?? r.created)}</td><td className="n">{took(r.duration_ms)}</td><td className="ov-bad" title={errText(r.error) || undefined}>{errCode(r.error)}</td></tr>)}</tbody>
            </table> : <p className="ov-ok">No runs yet.</p>}
          </div>}
        </div>

      </div>
      <div className="ov-cards" role="group" aria-label="More detail">
        {runners && <a className="ov-card" href="#/runner-status">
          <span className="ov-card-l"><Tile kind="runner" />Runners</span>
          <span className="ov-card-v">{online} of {live.length} online</span>
          <span className={"ov-card-m" + (attention.length ? " ov-bad" : "")}>{attention.length ? attention.length + " need attention" : "All fine"}</span>
          <span className="ov-card-go">View all ›</span></a>}
        {schedules && <a className="ov-card" href="#/upcoming">
          <span className="ov-card-l"><Tile kind="run" />Upcoming runs</span>
          <span className="ov-card-v">{next.length ? time(next[0].next_run) : "Nothing scheduled"}</span>
          <span className="ov-card-m">{next.length ? "Next: " + next[0].name : "Schedules start agents on time"}</span>
          <span className="ov-card-go">View all ›</span></a>}
        {queues && queues.length > 0 && <a className="ov-card" href="#/operations?tab=queues">
          <span className="ov-card-l"><Tile kind="queue" />Work queues</span>
          <span className="ov-card-v">{queues.reduce((n, q) => n + waiting(q), 0)} waiting</span>
          <span className={"ov-card-m" + (overdue ? " ov-bad" : "")}>{overdue ? overdue + " overdue" : "Within target times"}</span>
          <span className="ov-card-go">View all ›</span></a>}
        {ai && ai.length > 0 && <a className="ov-card" href={can("audit.view") ? "#/governance" : "#/connections"}>
          <span className="ov-card-l"><Tile kind="ai" />AI use this month</span>
          <span className="ov-card-v">{short(tokens)} tokens</span>
          <span className={"ov-card-m" + (budget && tokens / budget >= 0.8 ? " ov-bad" : "")}>{budget ? Math.round(100 * tokens / budget) + "% of budget" : ai.length + " model connection" + (ai.length === 1 ? "" : "s")}</span>
          <span className="ov-card-go">View all ›</span></a>}
      </div>
      {setUp.length > 0 && <div className="ov-panel">
        <div className="ov-ph"><h2>Set up next</h2></div>
        <ul className="ov-rows" aria-label="Set up next">{setUp.map((x) => <li key={x.text}><Tile kind={x.kind} />{x.text}<a className="ov-r" href={x.href}>{x.link}</a></li>)}</ul>
      </div>}
      {notice && <p className="st-muted cc-pad-x" role="status">{notice}</p>}
      {mail && <MailDialog api={api} user={user} d={mail} onClose={() => setMail(null)} onNotice={setNotice} />}
    </section>
  );
}
