import { CrApi, CrFailure } from "../../api/cr";
import type { Alert, AlertKind, AuditRecord, CrError } from "../../api/cr";

/**
 * insights's part of the console's API client (docs/architecture/13-modules.md, phase 6): its methods are added
 * to CrApi when this file is loaded (its pages import it), so the kernel's client (api/cr.ts) carries no module's calls.
 */
/** The Operations figures (GET analytics). */
export type Operations = { totals: RunStats; duration_distribution: { bucket: string; runs: number }[]; by_day: (RunStats & { day: string })[];
  most_run: (RunStats & { bot_path: string })[]; longest: (RunStats & { bot_path: string })[];
  most_failed: (RunStats & { bot_path: string; failure_rate: number; top_errors: string[] })[];
  failure_reasons?: { code: string; runs: number; agents: number; agent: string | null; last: string }[];
  by_runner: (RunStats & { runner: string })[]; by_source: (RunStats & { source: string })[]; period: { runs_counted: number; capped: boolean; counting?: boolean; from?: string; to?: string };
  /** Runs and failed runs per weekday (Monday first) and hour, in the time zone asked for. */
  by_hour?: { time_zone: string; runs: number[][]; failed: number[][] };
  /** The same totals for the period just before, as long as this one. */
  previous?: RunStats };
/** Runner capacity for a period (GET analytics/capacity): busy time, share in use, waits to start, a weekday-by-hour use heatmap. */
export type Capacity = { from: string; to: string; enabled_runners: number; busy_ms: number; use: number | null; full_time_people: number; avg_wait_ms: number | null;
  p95_wait_ms: number | null; waiting_now: number; runners: { device_id: string; busy_ms: number; runs: number; use: number; avg_wait_ms: number | null;
    /** A runner: its name and state now, how its runs ended, its last run and most common error. */
    name?: string | null; os?: string | null; status?: string; success?: number; failed?: number; stopped?: number; last_run?: string | null; top_error?: string | null;
    /** Its CPU and memory over the period (kept every 5 minutes; null before any), and its share of time in use across the period (29 Nov 2026). */
    cpu_avg?: number | null; cpu_peak?: number | null; mem_avg?: number | null; mem_peak?: number | null; trend?: number[] }[];
  heat: { time_zone: string; use: (number | null)[][] }; by_day: { day: string; busy_ms: number }[];
  online?: number; offline?: number; schedules?: number; next_schedule?: string | null; top_errors?: { code: string; runs: number }[]; pool?: string | null };
/** Audit figures for a period (GET analytics/audit), for the audit dashboard. */
export type AuditFigures = { from: string; to: string; time_zone: string; entries: number; capped: boolean; people: number; sign_ins: number; failed_sign_ins: number;
  by_kind: { kind: string; entries: number }[]; by_actor: { actor: string; entries: number; is: "person" | "runner" | "system" }[];
  by_result: { result: string; entries: number }[]; by_day: { day: string; entries: number }[]; busiest_day: { day: string; entries: number } | null;
  not_done: AuditRecord[] };
export type ValueReport = { currency: string; hourly_cost: number; default_minutes_saved: number; successful_runs: number; hours: number; money: number; full_time_people: number;
  previous_hours: number; previous_money: number; counting?: boolean; from?: string; to?: string;
  agents: (ValueRow & { bot_path: string; minutes_each: number; own_value: boolean; /** monitor review BU5: when its minutes saved or cost last changed in the period */ rate_changed?: string | null;
    /** Business (step 2): its own cost of an hour, and the runs a month expected (estimated against actual hours a month). */
    hourly_cost?: number; own_cost?: boolean; estimated_runs_month?: number | null; estimated_hours_month?: number | null; actual_hours_month?: number })[];
  folders: (ValueRow & { folder: string })[]; by_day: (ValueRow & { day: string })[];
  /** Work queues: an item done counts its queue's minutes saved (when set) instead of its agent's. */
  queues?: (ValueRow & { queue_id: string; name: string; minutes_each?: number | null; hourly_cost?: number | null })[];
  /** This year's goal (0: none), saved so far this year, and at this pace by its end. */
  goal?: { hours: number; money: number; year_hours: number; year_money: number; pace_hours: number; pace_money: number } };
/** A dashboard e-mailed on a schedule: to whom, each day, week (on a weekday) or month (its first day), at a time in a time zone. */
export type DashMail = { id: string; recipients: string; every: "day" | "week" | "month"; at_time: string; weekday?: string | null; time_zone: string; created_by: string;
  created: string; next_send: string; last_sent?: string | null; last_error?: string | null };
/** Business > Agents: an agent whose runs return values. */
export type BusinessAgent = { bot_path: string; values: string[]; kpis: string[]; runs: number; runs_with_values: number; last_run?: string | null };
/** Monitor review BU10: one page of Business > Agents, sorted and searched on the server. */
export type BusinessAgentsPage = { agents: BusinessAgent[]; total: number };
/** Monitor review OP7: a runner's online and offline spans in a period, from its samples (kept false: none kept). */
export type RunnerHistory = { device_id: string; from: string; to: string; kept: boolean; online_share: number | null; spans: { from: string; to: string; state: "online" | "offline" }[] };
/** A dashboard: its owner's, or shared with roles, teams, users or everyone (*). */
export type CustomDashboard = { id: string; name: string; description?: string | null; owner: string; shared_with: string[]; widgets: DashWidget[]; can_edit: boolean; updated?: string };
/** A widget with its figures: value for a number, points for the others, or why it could not be worked out. */
export type WidgetData = DashWidget & { value?: number | null; points?: { label: string; value: number | null }[]; error?: string };
/** One agent's statistics for a period (GET analytics/agent). */
export type AgentStats = { bot_path: string; totals: RunStats; by_day: (RunStats & { day: string })[]; errors: { code: string; runs: number }[]; by_runner: (RunStats & { runner: string })[];
  last_run?: { id: string; status: string; created: string } | null; last_failure?: { id: string; created: string; code: string } | null };
/** An agent's outputs over a period: how often each had a value, its common values and, for numbers, the range. */
export type VariableProfile = { runs: number; variables: { variable: string; runs: number; runs_with_value: number; min?: number; max?: number; avg?: number; common?: { value: string; runs: number }[];
  /** The data profile (Business, step 2): kind, total, different values, the total per day. */
  kind?: string; sum?: number; distinct?: number; by_day?: { day: string; sum: number }[] }[];
  /** The latest 20 runs that returned values. */
  recent?: { id: string; status: string; created: string; outputs: Record<string, unknown> }[] };
/** An alert rule: one condition watched once a minute, and who hears of it (Monitor > Alerts). */
export type AlertRule = { id: string; name: string; kind: AlertKind; scope?: string | null; threshold?: number | null; window_minutes?: number | null; notify_to: string[];
  /** Monitor review AL2: whether a webhook is set (rule managers only); its address is never listed. */
  has_webhook?: boolean; severity: "warning" | "critical"; enabled: boolean; created_by?: string; updated?: string; updated_by?: string; last_checked?: string | null; open?: number;
  /** AL8: snoozed until; quiet hours (days, from-to, time zone); escalation after minutes not acknowledged; held: why nobody is told now. */
  snooze_until?: string | null; quiet_days?: string[]; quiet_from?: string | null; quiet_to?: string | null; quiet_zone?: string | null;
  escalate_minutes?: number | null; escalate_to?: string[]; held?: string;
  /** AL9: an "any agent" failure rate counts agents with at least this many finished runs (default 3). */
  min_runs?: number | null };
/** AL11: what a rule would match now (event rules: in the last 24 hours), as the person may see it. */
export type AlertPreview = { matches: { kind: string; subject: string; bot_path?: string | null; message: string }[]; count: number; hidden?: number; looked_at: string };
/** AL4: one step in an alert's life. */
export type AlertEvent = { at: string; actor: string; action: string; detail?: string | null };
/** Run figures of a group: counts, success rate (of finished runs) and timing. */
export type RunStats = { runs: number; success: number; failed: number; stopped: number; active: number; success_rate: number | null; total_ms: number;
  avg_ms: number | null; p95_ms: number | null; max_ms: number | null };
/** Value saved for a period (GET analytics/value): hours of manual work and money, per agent, folder and day, and the period before. */
export type ValueRow = { runs: number; minutes: number; hours: number; money: number; run_hours: number };
/** A dashboard widget: a figure from the runs or from a KPI agents record, shown as a number, bars, a line, a table or a pie. */
export type DashWidget = { title?: string; type?: "number" | "bars" | "line" | "table" | "pie"; source?: "kpi" | "runs" | "output"; kpi?: string; agg?: "sum" | "avg" | "count" | "min" | "max" | "last";
  metric?: "runs" | "success_rate" | "failed" | "avg_seconds" | "hours_saved"; bot?: string; group?: "none" | "day" | "week" | "month" | "agent" | "value"; by?: string; days?: number;
  /** Monitor review BU1: a widget about an agent the viewer may not see: a placeholder; saved back, it keeps what it was (ref: its place). */
  hidden?: boolean; ref?: number };
/** BU7: a deleted dashboard, kept 30 days with its e-mail schedules. */
export type DeletedDashboard = { id: string; name: string; owner: string; deleted: string; deleted_by?: string; schedules: number };

/** Notify me (29 Nov 2026): one of a person's own notices, about an agent's runs or one run. */
export type MyNotice = { id: string; name: string; kind: "run_failed" | "run_succeeded" | "run_ended" | "run_long" | "run_waiting"; scope: string; created?: string; window_minutes?: number | null };

/** Run review U1: one run coming up (a schedule's run, or the time a workflow's Wait step goes on), with its mark. */
export type UpcomingRun = { source: "schedule" | "workflow"; at: string; bot_path: string; schedule_id?: string; schedule?: string; kind?: string;
  where?: string; where_name?: string; priority?: number | null; run_as?: string | null; time_zone?: string;
  mark?: "skipped" | "moved" | "holiday" | "missed" | null; reason?: string | null; by?: string | null; change_id?: string; moved_from?: string; moves_to?: string;
  may_change?: boolean; can_change_one?: boolean; workflow_run_id?: string; stage?: string | null };
/** GET schedules/upcoming: a page of runs, how many in all (more: cut at the server's cap), counts by mark, missed schedules, the places to filter by. */
export type UpcomingPage = { items: UpcomingRun[]; total: number; more: boolean; counts: Record<string, number>; missed: UpcomingRun[];
  places: { value: string; label: string }[]; can_manage: boolean; from: string; to: string };

declare module "../../api/cr" {
  interface CrApi {
    /** Be told (in the bell, or one's own task inbox when its list is off) when the agent's runs fail, succeed or either, or when one run ends. */
    notifyMe(target: { agent: string; on: "failure" | "success" | "either" | "long" | "waiting"; window_minutes?: number } | { run: string }): Promise<{ ids: string[]; notices: MyNotice[] }>;
    myNotices(): Promise<MyNotice[]>;
    removeNotice(id: string): Promise<void>;
    acknowledgeAlerts(ids: string[], comment?: string): Promise<{
      acknowledged: number;
    }>;
    /** Monitor review AL4: undo an acknowledgement, say who is on it, comment, and the alert's history. */
    undoAlert(id: string): Promise<unknown>;
    takeAlert(id: string, release?: boolean): Promise<{ taken_by?: string | null }>;
    commentAlert(id: string, comment: string): Promise<unknown>;
    alertHistory(id: string): Promise<{ alert: Alert; history: AlertEvent[] }>;
    /** AL11: the alerts list as CSV, with its filters. */
    alertsCsv(params: Record<string, string>): Promise<string>;
    previewAlertRule(b: Record<string, unknown>): Promise<AlertPreview>;
    /** AL8: snooze a rule for minutes (0: wake it). */
    snoozeAlertRule(id: string, minutes: number): Promise<{ snooze_until: string }>;
    alertRules(): Promise<AlertRule[]>;
    saveAlertRule(id: string | null, b: Record<string, unknown>): Promise<{
      id: string;
      /** AL10: the webhook's signing secret, shown once when it is made. */
      webhook_secret?: string;
    }>;
    setAlertRuleEnabled(id: string, enabled: boolean): Promise<void>;
    deleteAlertRule(id: string): Promise<void>;
    testAlertRule(id: string): Promise<{
      /** N4: told in the bell (the bell's list is on). */
      bell?: string[];
      inbox?: string[];
      emailed?: string[];
      not_emailed?: string[];
      note?: string;
      webhook?: string;
    }>;
    dashboards(): Promise<CustomDashboard[]>;
    dashboardKpis(): Promise<{
      bot_path: string;
      name: string;
      n: number;
    }[]>;
    saveDashboard(id: string | null, b: {
      name: string;
      description?: string;
      shared_with: string[];
      widgets: DashWidget[];
      /** BU8: the version changed; a save after someone else's is refused (DASHBOARD.CHANGED). */
      updated?: string;
    }): Promise<{
      id: string;
      updated?: string;
    }>;
    deleteDashboard(id: string): Promise<void>;
    deletedDashboards(): Promise<DeletedDashboard[]>;
    restoreDashboard(id: string): Promise<{ id: string; schedules: number }>;
    dashboardMail(id: string): Promise<DashMail[]>;
    addDashboardMail(id: string, b: {
      recipients: string;
      every: string;
      at_time: string;
      weekday?: string;
      time_zone: string;
    }): Promise<{
      id: string;
    }>;
    stopDashboardMail(schedule: string): Promise<void>;
    sendDashboardMail(schedule: string): Promise<{
      sent_to: number;
    }>;
    dashboardData(id: string, tz?: string): Promise<{
      id: string;
      name: string;
      widgets: WidgetData[];
    }>;
    value(params: Record<string, string>): Promise<ValueReport>;
    businessAgents(params: Record<string, string>): Promise<BusinessAgent[]>;
    businessAgentsPage(params: Record<string, string>): Promise<BusinessAgentsPage>;
    runnerHistory(device: string, params: Record<string, string>): Promise<RunnerHistory>;
    /** Monitor review OV5: the person's Overview kept as their own dashboard (made the first time), to e-mail on a schedule. */
    overviewDashboard(days: number): Promise<CustomDashboard>;
    agentStatsFor(params: Record<string, string>): Promise<AgentStats>;
    agentVariablesFor(params: Record<string, string>): Promise<VariableProfile>;
    capacity(params: Record<string, string>): Promise<Capacity>;
    auditFigures(params: Record<string, string>): Promise<AuditFigures>;
    agentStats(path: string, days: string): Promise<AgentStats>;
    agentVariables(path: string, days: string): Promise<VariableProfile>;
    /** One Operations list as CSV: most_run, longest, most_failed, by_runner, by_day, by_source, run_history or runners (the Runners tab's table). */
    operationsCsv(report: string, params: Record<string, string>): Promise<string>;
    /** Operations figures for a period (days, or from and to) and filters (bot, device, user, source): only agents the caller may see. */
    operations(params: Record<string, string>): Promise<Operations>;
    /** Run review U1-U7: every run schedules (and, asked for, workflow waits) will start in a range, paged; missed times apart. */
    upcomingRuns(params: Record<string, string>): Promise<UpcomingPage>;
  }
}

CrApi.prototype.acknowledgeAlerts = function (ids: string[], comment?: string) { return this.request<{ acknowledged: number }>("POST", "alerts/acknowledge", comment?.trim() ? { ids, comment: comment.trim() } : { ids }); };
CrApi.prototype.undoAlert = function (id: string) { return this.request("POST", "alerts/" + encodeURIComponent(id) + "/undo"); };
CrApi.prototype.takeAlert = function (id: string, release = false) { return this.request<{ taken_by?: string | null }>("POST", "alerts/" + encodeURIComponent(id) + "/take", { release }); };
CrApi.prototype.commentAlert = function (id: string, comment: string) { return this.request("POST", "alerts/" + encodeURIComponent(id) + "/comment", { comment }); };
CrApi.prototype.alertHistory = function (id: string) { return this.request<{ alert: Alert; history: AlertEvent[] }>("GET", "alerts/" + encodeURIComponent(id) + "/history"); };
CrApi.prototype.alertsCsv = async function (params: Record<string, string>) {
  const res = await this.fetcher(this.base + "alerts/export?" + new URLSearchParams(params).toString(), { method: "GET", credentials: "same-origin" });
  const text = await res.text();
  if (!res.ok) { let e: CrError = { code: "HTTP." + res.status, message: res.statusText || "Export failed" }; try { e = JSON.parse(text).error ?? e; } catch { /* not JSON */ } throw new CrFailure(res.status, e); }
  return text;
};
CrApi.prototype.previewAlertRule = function (b: Record<string, unknown>) { return this.request<AlertPreview>("POST", "alert-rules/preview", b); };
CrApi.prototype.snoozeAlertRule = function (id: string, minutes: number) { return this.request<{ snooze_until: string }>("POST", "alert-rules/" + encodeURIComponent(id) + "/snooze", { minutes }); };
CrApi.prototype.notifyMe = function (target: Record<string, unknown>) { return this.request<{ ids: string[]; notices: MyNotice[] }>("POST", "alerts/notify-me", target); };
CrApi.prototype.myNotices = async function () { return (await this.request<{ notices?: MyNotice[] }>("GET", "alerts/mine")).notices ?? []; };
CrApi.prototype.removeNotice = async function (id: string) { await this.request("DELETE", "alerts/mine/" + encodeURIComponent(id)); };
CrApi.prototype.alertRules = async function () { return (await this.request<{ rules?: AlertRule[] }>("GET", "alert-rules")).rules ?? []; };
CrApi.prototype.saveAlertRule = function (id: string | null, b: Record<string, unknown>) { return this.request<{ id: string; webhook_secret?: string }>(id ? "PUT" : "POST", "alert-rules" + (id ? "/" + encodeURIComponent(id) : ""), b); };
CrApi.prototype.setAlertRuleEnabled = async function (id: string, enabled: boolean) { await this.request("PATCH", "alert-rules/" + encodeURIComponent(id), { enabled }); };
CrApi.prototype.deleteAlertRule = async function (id: string) { await this.request("DELETE", "alert-rules/" + encodeURIComponent(id)); };
CrApi.prototype.testAlertRule = function (id: string) { return this.request<NonNullable<Alert["delivery"]>>("POST", "alert-rules/" + encodeURIComponent(id) + "/test"); };
// ---- Dashboards of business KPIs and run figures ----

CrApi.prototype.dashboards = async function () { return (await this.request<{ dashboards?: CustomDashboard[] }>("GET", "dashboards")).dashboards ?? []; };
CrApi.prototype.dashboardKpis = async function () { return (await this.request<{ kpis?: { bot_path: string; name: string; n: number }[] }>("GET", "dashboards/kpis")).kpis ?? []; };
CrApi.prototype.deletedDashboards = async function () { return (await this.request<{ dashboards?: DeletedDashboard[] }>("GET", "dashboards/deleted")).dashboards ?? []; };
CrApi.prototype.restoreDashboard = function (id: string) { return this.request<{ id: string; schedules: number }>("POST", "dashboards/" + encodeURIComponent(id) + "/restore"); };
CrApi.prototype.saveDashboard = function (id: string | null, b: { name: string; description?: string; shared_with: string[]; widgets: DashWidget[]; updated?: string }) {
  return this.request<{ id: string; updated?: string }>(id ? "PUT" : "POST", "dashboards" + (id ? "/" + encodeURIComponent(id) : ""), b); };
CrApi.prototype.deleteDashboard = async function (id: string) { await this.request("DELETE", "dashboards/" + encodeURIComponent(id)); };
CrApi.prototype.dashboardMail = async function (id: string) { return (await this.request<{ schedules?: DashMail[] }>("GET", "dashboards/" + encodeURIComponent(id) + "/mail")).schedules ?? []; };
CrApi.prototype.addDashboardMail = function (id: string, b: { recipients: string; every: string; at_time: string; weekday?: string; time_zone: string }) {
  return this.request<{ id: string }>("POST", "dashboards/" + encodeURIComponent(id) + "/mail", b); };
CrApi.prototype.stopDashboardMail = async function (schedule: string) { await this.request("DELETE", "dashboards/mail/" + encodeURIComponent(schedule)); };
CrApi.prototype.sendDashboardMail = function (schedule: string) { return this.request<{ sent_to: number }>("POST", "dashboards/mail/" + encodeURIComponent(schedule) + "/send"); };
CrApi.prototype.dashboardData = function (id: string, tz?: string) { return this.request<{ id: string; name: string; widgets: WidgetData[] }>("GET", "dashboards/" + encodeURIComponent(id) + "/data" + (tz ? "?tz=" + encodeURIComponent(tz) : "")); };
CrApi.prototype.value = function (params: Record<string, string>) { return this.request<ValueReport>("GET", "analytics/value?" + new URLSearchParams(params).toString()); };
CrApi.prototype.businessAgents = async function (params: Record<string, string>) { return (await this.request<{ agents?: BusinessAgent[] }>("GET", "analytics/business-agents?" + new URLSearchParams(params).toString())).agents ?? []; };
CrApi.prototype.businessAgentsPage = function (params: Record<string, string>) { return this.request<BusinessAgentsPage>("GET", "analytics/business-agents?" + new URLSearchParams(params).toString()); };
CrApi.prototype.overviewDashboard = function (days: number) { return this.request<CustomDashboard>("POST", "dashboards/overview", { days }); };
CrApi.prototype.runnerHistory = function (device: string, params: Record<string, string>) { return this.request<RunnerHistory>("GET", "analytics/runner-history?" + new URLSearchParams({ ...params, device }).toString()); };
CrApi.prototype.agentStatsFor = function (params: Record<string, string>) { return this.request<AgentStats>("GET", "analytics/agent?" + new URLSearchParams(params).toString()); };
CrApi.prototype.agentVariablesFor = function (params: Record<string, string>) { return this.request<VariableProfile>("GET", "analytics/variables?" + new URLSearchParams(params).toString()); };
CrApi.prototype.capacity = function (params: Record<string, string>) { return this.request<Capacity>("GET", "analytics/capacity?" + new URLSearchParams(params).toString()); };
CrApi.prototype.auditFigures = function (params: Record<string, string>) { return this.request<AuditFigures>("GET", "analytics/audit?" + new URLSearchParams(params).toString()); };
CrApi.prototype.agentStats = function (path: string, days: string) { return this.request<AgentStats>("GET", "analytics/agent?" + new URLSearchParams({ path, days }).toString()); };
CrApi.prototype.agentVariables = function (path: string, days: string) { return this.request<VariableProfile>("GET", "analytics/variables?" + new URLSearchParams({ path, days }).toString()); };
/** One Operations list as CSV: most_run, longest, most_failed, by_runner, by_day, by_source or run_history. */

CrApi.prototype.operationsCsv = async function (report: string, params: Record<string, string>) {
  const res = await this.fetcher(this.base + "analytics/export?" + new URLSearchParams({ ...params, report }).toString(), { method: "GET", credentials: "same-origin" });
  const text = await res.text();
  if (!res.ok) { let e: CrError = { code: "HTTP." + res.status, message: res.statusText || "Export failed" }; try { e = JSON.parse(text).error ?? e; } catch { /* not JSON */ } throw new CrFailure(res.status, e); }
  return text;
};
/** Operations figures for a period (days, or from and to) and filters (bot, device, user, source): only agents the caller may see. */

CrApi.prototype.operations = function (params: Record<string, string>) { return this.request<Operations>("GET", "analytics?" + new URLSearchParams(params).toString()); };

CrApi.prototype.upcomingRuns = function (params: Record<string, string>) { return this.request<UpcomingPage>("GET", "schedules/upcoming?" + new URLSearchParams(params).toString()); };
