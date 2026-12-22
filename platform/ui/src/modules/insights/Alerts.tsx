import "./consoleApi";
import { useCallback, useEffect, useState } from "react";
import type { Alert, AlertKind, CrApi, CrUser } from "../../api/cr";
import type { AlertEvent, AlertPreview, AlertRule } from "./consoleApi";
import { Button, Dialog, Field, HelpButton, PrincipalPicker, principalDirectory, Select, TextInput, type HelpTopic, PageError,
  FilterSummary, GroupBy, Pager, addressQuery, chipsOf, groupChoice, groupedRows, useFolded, useListState, useRowsPerPage, type GroupChoice } from "../../components";
import { RefreshButton, RowMenu, rowClick, when } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";

/**
 * Monitor > Alerts: real-time monitoring alerts on processes, queues and machines, and
 * notifications (reviewed 31 Oct 2026). Rules watch one condition each, checked once a minute; an alert goes to the
 * task inbox, e-mail and a webhook. Alerts on a state clear by themselves when it ends; alerts on a failed run stay
 * open until acknowledged. Seeing needs analytics.view; changing rules needs alerts.manage.
 * Review round 2 (31 Oct 2026): one line per alert, severity as pills,
 * search and filters by state, severity and rule, a row opening what the alert is about, a menu per alert and per rule,
 * and deleting a rule asked first.
 * Monitor review (22 Dec 2026): acknowledging is its own permission (alerts.acknowledge) with a comment, undo, "I'm on it"
 * and a history per alert; CSV of the list; rules get a preview, snooze, quiet hours, escalation, a minimum of runs, and a
 * webhook kept secret (has_webhook only; its signing secret shown once).
 */
type Scope = "run" | "agent" | "runner" | "queue" | "connection" | "schedule" | "pool" | "trigger";
const KINDS: Record<AlertKind, { label: string; scope: Scope; threshold?: [string, number]; window?: [string, number]; hint: string; mine?: boolean }> = {
  run_failed: { label: "A run fails", scope: "agent", hint: "One alert for each failed run. It stays until someone acknowledges it." },
  failure_rate: { label: "Too many runs fail", scope: "agent", threshold: ["Failed share of finished runs (%)", 50], window: ["Over the last (minutes)", 60],
    hint: "Counts once at least 3 runs have finished in the period. Clears by itself when the share drops." },
  run_long: { label: "A run takes too long", scope: "agent", window: ["Running longer than (minutes)", 60], hint: "One alert for each run still running after this time. Clears when it ends." },
  runner_offline: { label: "A runner stops reporting", scope: "runner", window: ["Silent for (minutes)", 5], hint: "Runners that are off or out of service are left out. Clears when it reports again." },
  queue_overdue: { label: "Work queue items are overdue", scope: "queue", threshold: ["Overdue items, at least", 1], hint: "Only queues with a target time count. Clears when no item is overdue." },
  ai_budget: { label: "An AI budget is nearly used", scope: "connection", threshold: ["Share of the monthly budget (%)", 80], hint: "Only connections with a monthly token budget count. Raised once a month." },
  agent_raised: { label: "An agent raises an alert", scope: "agent", hint: "Sent when an agent's Raise alert step runs, with the agent's message and severity. It stays until someone acknowledges it." },
  // 29 Nov 2026: a schedule's run did not start (a holiday skip is meant, so it raises nothing)
  schedule_missed: { label: "A schedule did not run", scope: "schedule",
    hint: "When a run was skipped because its time was missed or the previous run was still going, or could not be started (owner disabled, no runner, a licence limit). Holidays raise nothing. It stays until someone acknowledges it." },
  // run review X6 (21 Dec 2026): starts that wait, runner health, and work that could not start
  run_waiting: { label: "A run waits too long to start", scope: "agent", window: ["Waiting longer than (minutes)", 15], hint: "One alert for each run still queued after this time (no free runner, a lock held, a runner offline). Clears when it starts." },
  runner_old_version: { label: "A runner runs an older version", scope: "runner", hint: "Compared with the newest version any runner reports. Clears when the runner is updated." },
  pool_no_runner: { label: "A runner pool has no free runner", scope: "pool", window: ["Runners silent for (minutes)", 5], hint: "When every runner of the pool is offline, in maintenance or switched off. Clears when one is back." },
  trigger_events_kept: { label: "Trigger events could not start", scope: "trigger", threshold: ["Events waiting, at least", 1], hint: "Events whose run could not start, kept to be tried again or given up. Clears when none is left." },
  queue_held: { label: "A work queue cannot start its agent", scope: "queue", hint: "The queue keeps its items and tries again every 2 minutes. Clears when its agent starts." },
  // Notify me: a person's own notices; listed with the rules, not made here
  run_succeeded: { label: "A run succeeds", scope: "agent", mine: true, hint: "Made with Notify me. One notice for each successful run." },
  run_ended: { label: "One run ends", scope: "run", mine: true, hint: "Made with Notify me. One notice when that run ends." },
};
/** What a kind is; one this page does not know (a newer server) shows as its own name rather than failing the page. */
const kindOf = (kind: string): (typeof KINDS)[AlertKind] => KINDS[kind as AlertKind] ?? { label: kind.replace(/_/g, " "), scope: "agent", mine: true, hint: "" };
const SCOPE_ANY: Record<Scope, string> = { run: "Any run", agent: "Any agent", runner: "Any runner", queue: "Any work queue", connection: "Any model connection", schedule: "Any schedule", pool: "Any runner pool", trigger: "Any trigger" };
const STATUS: Record<Alert["status"], string> = { open: "Open", acknowledged: "Acknowledged", cleared: "Cleared" };
/** A person or role as people read it: user:ana is ana, role:admin is role admin. */
const whoText = (p: string) => p.startsWith("user:") ? p.slice(5) : p.startsWith("role:") ? "role " + p.slice(5) : p;
const whos = (l: string[]) => l.map(whoText).join(", ");
/** Server texts carry times in UTC: shown in the reader's own time. */
const localTimes = (t: string) => t.replace(/\d{4}-\d\d-\d\dT\d\d:\d\d(:\d\d(\.\d+)?)?Z/g, (x) => new Date(x).toLocaleString([], { dateStyle: "medium", timeStyle: "short" }));
const name = (path: string) => path.split("/").pop()!.replace(/\.(flow|process)\.json$/, "");
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const sentTo = (d: Alert["delivery"]) => !d ? "" : [d.bell?.length ? "Bell: " + whos(d.bell) : "", d.inbox?.length ? "Inbox: " + whos(d.inbox) : "", d.emailed?.length ? "E-mail: " + d.emailed.join(", ") : "",
  d.not_emailed?.length ? "Not e-mailed: " + d.not_emailed.join(", ") : "", d.teams?.length ? "Teams: " + d.teams.join(", ") : "",
  d.not_teams?.length ? "Not sent to Teams: " + d.not_teams.join(", ") : "", d.teams_waiting?.length ? "Teams: waiting to be sent" : "",
  d.webhook ? "Webhook: " + d.webhook : "", d.left_out?.length ? "Left out (may not see it): " + whos(d.left_out) : "", d.held ? localTimes(d.held) : ""].filter(Boolean).join(" · ");
const DAYS = ["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"] as const;
const DAY_LABEL: Record<string, string> = { MON: "Mon", TUE: "Tue", WED: "Wed", THU: "Thu", FRI: "Fri", SAT: "Sat", SUN: "Sun" };
const ACTION: Record<string, string> = { raised: "Raised", held: "Raised; nobody told", taken: "Taken", released: "Let go", comment: "Comment", acknowledged: "Acknowledged",
  reopened: "Acknowledgement undone", escalated: "Escalated", cleared: "Cleared", sent: "Sent", failed: "Sending failed" };
function saveText(fileName: string, text: string) {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([text], { type: "text/csv;charset=utf-8" }));
  a.download = fileName;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}
type Choices = Record<Scope, { value: string; label: string }[]>;
/** Phase 3.1: the alerts list keeps its filters, grouping and page in the address (#/alerts?status=all&severity=critical). */
const LIST_KEYS = ["status", "severity", "rule", "q", "group", "page"] as const;
const STATUS_CHOICES = [{ value: "open", label: "Open" }, { value: "acknowledged", label: "Acknowledged" }, { value: "cleared", label: "Cleared" }, { value: "all", label: "Every state" }];
const SEVERITY_CHOICES = [{ value: "critical", label: "Critical" }, { value: "warning", label: "Warning" }];
const ALERT_GROUPS: GroupChoice<Alert>[] = [
  { key: "severity", label: "Severity", value: (a) => a.severity === "critical" ? "Critical" : "Warning" },
  { key: "kind", label: "Kind", value: (a) => kindOf(a.kind).label },
  { key: "status", label: "Status", value: (a) => STATUS[a.status] },
];

const HELP: HelpTopic = { title: "Alerts", about: "Rules that watch runs, runners, work queues and AI budgets once a minute, "
  + "and tell people in the bell (or the task inbox), by e-mail or through a webhook. Alerts about a state clear by themselves when it ends; "
  + "alerts about a failed run stay open until acknowledged.",
  items: [
    { name: "Alerts", text: "The alerts raised; open ones unless you choose another status. "
      + "Click an alert to open what it is about, such as the failed run or the runner." },
    { name: "Rules", text: "Every alert rule: what it watches, when it counts, who it tells and how many of its alerts are open. "
      + "Click the open count to see those alerts." },
    { name: "Status", text: "Show open, acknowledged or cleared alerts, or every state. The list refreshes every 30 seconds." },
    { name: "Severity, Rule", text: "Show only critical or warning alerts, or only the alerts of one rule. The line above the list shows the filters in use: "
      + "× takes one off, Clear all goes back to the open alerts. The address keeps them, so a copied link opens the same list." },
    { name: "Group by", text: "Put the alerts under a heading per severity, kind or status, with a count; click a heading to fold it. "
      + "It groups the page shown." },
    { name: "Acknowledge", text: "Select open alerts and acknowledge them to say it is handled; your name is shown with them. "
      + "It needs the Acknowledge alerts permission (or Manage alert rules). From an alert's menu you can add a comment, undo your acknowledgement, "
      + "say you are on it, and see its history." },
    { name: "Sent to", text: "Whose bell or task inbox the alert went to, which e-mail addresses got it, and how the webhook answered. "
      + "People who may not see the agent are left out; outside addresses, Teams and webhooks then get a notice without details." },
    { name: "Export CSV", text: "The alerts that match the filters, up to 10,000, as a CSV file. The export is recorded in the audit trail." },
    { name: "Create alert rule", text: "Choose what to watch for, in which agent, runner, work queue or model connection (or any), "
      + "the limit that counts and the severity. It needs the Manage alert rules permission." },
    { name: "Tell", text: "In a rule: people or roles get it in the bell, or their task inbox when the bell's list is off (role:NAME or user:NAME), e-mail addresses by mail, "
      + "and a webhook address as JSON, for example for Teams or Slack. Webhook posts are signed (X-OOA-Signature, HMAC-SHA256 of timestamp.body) "
      + "with a secret shown once; the address is kept in the vault and not shown again." },
    { name: "Quiet hours, snooze, escalation", text: "In a rule: during quiet hours or a snooze alerts are still raised and listed, but nobody is told. "
      + "An alert nobody acknowledges within the minutes given goes once to the escalation list." },
    { name: "Preview", text: "In a rule: what it would match now (event rules: in the last 24 hours), counting only what you may see." },
    { name: "Actions (⋯)", text: "On an alert: open what it is about, acknowledge it or open its rule. On a rule: "
      + "edit, turn on or off, send a test, show its alerts or delete it." },
  ] };

/**
 * Item 12 (docs/research/input-help-check.md): the alerts and their rules are two pages, Alerts and Alert rules, each
 * with its own address; "Show its alerts" on a rule opens Alerts for that rule (#/alerts?rule=<id>).
 */
export function Alerts({ api, user, onNotice, view = "alerts" }: { api: CrApi; user: CrUser; onNotice: (t: string) => void; view?: "alerts" | "rules" }) {
  const tab = view;
  const setTab = (t: "alerts" | "rules", query = "") => { location.hash = (t === "rules" ? "#/alert-rules" : "#/alerts") + query; };
  // an address naming a rule but no status (#/alerts?rule=<id>) shows that rule's alerts in every state
  const [initial] = useState(() => { const a = addressQuery(); return a.get("rule") && !a.get("status") ? { status: "all" } : {}; });
  const list = useListState({ page: "alerts", keys: LIST_KEYS, defaults: { status: "open" }, initial, text: ["q"], active: tab === "alerts" });
  const f = list.values;
  const { status, rule, severity, q } = f;
  const [size, setSize] = useRowsPerPage("alerts", 50);
  const offset = (list.page - 1) * size;
  const group = groupChoice(ALERT_GROUPS, f.group);
  const [folded, fold] = useFolded(f.group);
  const [alerts, setAlerts] = useState<Alert[] | null>(null);
  const [more, setMore] = useState(false);   // a next page exists
  const [open, setOpen] = useState<number | null>(null);
  const [rules, setRules] = useState<AlertRule[] | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  // #/alerts?new=1 (Overview's New alert rule) opens the new rule straight away
  const [editing, setEditing] = useState<AlertRule | "new" | null>(() => user.permissions.includes("alerts.manage") && /[?&]new=1/.test(location.hash) ? "new" : null);
  const [deleting, setDeleting] = useState<AlertRule | null>(null);   // a rule to delete, asked first
  const [choices, setChoices] = useState<Choices>({ run: [], agent: [], runner: [], queue: [], connection: [], schedule: [], pool: [], trigger: [] });
  const can = (p: string) => user.permissions.includes(p);
  const manage = can("alerts.manage");
  const act = manage || can("alerts.acknowledge");   // AL4: acknowledging is its own permission
  const [ackOf, setAckOf] = useState<Alert | null>(null);   // acknowledging one alert with a comment
  const [historyOf, setHistoryOf] = useState<Alert | null>(null);

  // one page from the server, its filters applied there (Phase 3.1)
  const load = useCallback(async () => {
    try {
      const [a, r] = await Promise.all([api.alerts({ status, limit: String(size), ...(offset ? { offset: String(offset) } : {}), ...(rule ? { rule } : {}),
        ...(severity ? { severity } : {}), ...(q.trim() ? { q: q.trim() } : {}) }), api.alertRules()]);
      setAlerts(a.alerts.map((x) => ({ ...x, message: localTimes(x.message) }))); setMore(!!a.more); setOpen(a.open); setRules(r); setError(null);
      setSelected((s) => s.filter((id) => a.alerts.some((x) => x.id === id && x.status === "open")));
    } catch (e) { setError(message(e)); }
  }, [api, status, rule, severity, q, size, offset]);
  // the first page at once; while a list is shown, typing waits a moment
  useEffect(() => { const first = setTimeout(load, alerts ? 250 : 0); const t = setInterval(load, 30000); return () => { clearTimeout(first); clearInterval(t); }; }, [load]);   // eslint-disable-line react-hooks/exhaustive-deps
  // a page past the end (alerts acknowledged, or a page number in an old link) goes back a page
  useEffect(() => { if (alerts && !alerts.length && list.page > 1) list.setPage(list.page - 1); }, [alerts]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {   // the names behind each rule's scope, and the choices when making one
    const list = <T,>(ok: boolean, p: () => Promise<T[]>) => ok ? p().catch(() => [] as T[]) : Promise.resolve([] as T[]);
    Promise.all([list(can("repo.view"), () => api.agents()), list(can("devices.view"), () => api.runners()), list(can("queues.view"), () => api.queues()),
      list(can("connections.manage"), () => api.modelConnections()), list(true, () => api.schedules()), list(can("devices.view"), () => api.pools()),
      list(can("triggers.view"), () => api.triggers())]).then(([a, d, q, c, s, p, t]) => setChoices({ run: [],
      agent: a.map((x) => ({ value: x.path, label: name(x.path) })), runner: d.map((x) => ({ value: x.id, label: x.name })),
      queue: q.map((x) => ({ value: x.id, label: x.name })), connection: c.map((x) => ({ value: x.name, label: x.name })),
      schedule: s.map((x) => ({ value: x.id, label: x.name })), pool: p.map((x) => ({ value: x.id, label: x.name })), trigger: t.map((x) => ({ value: x.id, label: x.name })) }));
  }, [api]);   // eslint-disable-line react-hooks/exhaustive-deps

  const scopeLabel = (r: AlertRule) => { const k = kindOf(r.kind); if (!r.scope) return SCOPE_ANY[k.scope]; return choices[k.scope].find((c) => c.value === r.scope)?.label ?? (k.scope === "agent" ? name(r.scope) : k.scope === "run" ? "one run" : r.scope); };
  const condition = (r: AlertRule) => { const k = kindOf(r.kind); return [k.threshold ? k.threshold[0].replace(/ \(.*\)$/, "").replace(", at least", "") + ": " + (r.threshold ?? k.threshold[1]) + (k.threshold[0].includes("%") ? "%" : "") : "",
    k.window ? k.window[0].replace(/ \(minutes\)$/, "") + " " + (r.window_minutes ?? k.window[1]) + " min" : ""].filter(Boolean).join(" · "); };
  const acknowledge = (ids: string[], comment?: string) => api.acknowledgeAlerts(ids, comment).then((r) => { onNotice("Acknowledged " + r.acknowledged + " alert" + (r.acknowledged === 1 ? "" : "s") + "."); setSelected([]); setAckOf(null); load(); }, (e) => setError(message(e)));
  const undo = (a: Alert) => api.undoAlert(a.id).then(() => { onNotice("The alert is open again."); load(); }, (e) => setError(message(e)));
  const take = (a: Alert, release: boolean) => api.takeAlert(a.id, release).then(() => { onNotice(release ? "You let the alert go." : "You are on it: others see your name with the alert."); load(); }, (e) => setError(message(e)));
  const snooze = (r: AlertRule, minutes: number) => api.snoozeAlertRule(r.id, minutes).then(() => { onNotice(minutes ? "Snoozed " + r.name + " for " + (minutes >= 60 ? minutes / 60 + " h" : minutes + " min") + ": alerts are listed but nobody is told." : "Woke " + r.name + "."); load(); }, (e) => setError(message(e)));
  const exportCsv = () => api.alertsCsv({ status, ...(rule ? { rule } : {}), ...(severity ? { severity } : {}), ...(q.trim() ? { q: q.trim() } : {}) })
    .then((t) => saveText("alerts-" + status + ".csv", t), (e) => setError(message(e)));
  const toggle = (r: AlertRule) => api.setAlertRuleEnabled(r.id, !r.enabled).then(() => { onNotice((r.enabled ? "Turned off " : "Turned on ") + r.name + "."); load(); }, (e) => setError(message(e)));
  const test = (r: AlertRule) => api.testAlertRule(r.id).then((d) => onNotice("Test sent. " + (sentTo(d) || "Nothing was sent.") + (d.note ? " " + d.note + "." : "")), (e) => setError(message(e)));
  const remove = (r: AlertRule) => api.deleteAlertRule(r.id).then(() => { onNotice("Deleted the alert rule " + r.name + "; its alerts are kept as cleared."); setDeleting(null); load(); }, (e) => setError(message(e)));
  /** A rule's alerts, in every state, on the Alerts tab. */
  const showAlerts = (r: AlertRule) => setTab("alerts", "?status=all&rule=" + encodeURIComponent(r.id));
  const goTo = (a: Alert) => { if (a.link?.startsWith("#")) location.hash = a.link; };
  const shown = alerts ?? [];
  const openAlerts = shown.filter((a) => a.status === "open");
  const ruleOf = (a: Alert) => rules?.find((r) => r.id === a.rule_id);
  const alertMenu = (a: Alert) => [
    ...(a.link?.startsWith("#") ? [{ key: "open", label: "Open what it is about", onSelect: () => goTo(a) }] : []),
    ...(act && a.status === "open" ? [{ key: "ack", label: "Acknowledge", onSelect: () => { acknowledge([a.id]); } },
      { key: "ackc", label: "Acknowledge with a comment…", onSelect: () => setAckOf(a) }] : []),
    ...(act && a.status !== "cleared" ? (a.taken_by === user.username ? [{ key: "release", label: "Let it go", onSelect: () => { take(a, true); } }]
      : [{ key: "take", label: "I'm on it", onSelect: () => { take(a, false); } }]) : []),
    ...(act && a.status === "acknowledged" && (a.acknowledged_by === user.username || manage) ? [{ key: "undo", label: "Undo acknowledge", onSelect: () => { undo(a); } }] : []),
    { key: "history", label: "History", onSelect: () => setHistoryOf(a) },
    ...(manage && ruleOf(a) ? [{ key: "rule", label: "Open its rule", onSelect: () => setEditing(ruleOf(a)!) }] : []),
  ];
  const ruleMenu = (r: AlertRule) => [
    ...(manage ? [{ key: "edit", label: "Edit", onSelect: () => setEditing(r) }, { key: "toggle", label: r.enabled ? "Turn off" : "Turn on", onSelect: () => { toggle(r); } },
      { key: "test", label: "Send a test", onSelect: () => { test(r); } },
      ...(r.snooze_until && new Date(r.snooze_until) > new Date() ? [{ key: "wake", label: "Wake (end the snooze)", onSelect: () => { snooze(r, 0); } }]
        : [{ key: "snooze1", label: "Snooze 1 hour", onSelect: () => { snooze(r, 60); } }, { key: "snooze8", label: "Snooze 8 hours", onSelect: () => { snooze(r, 480); } }])] : []),
    { key: "alerts", label: "Show its alerts", onSelect: () => showAlerts(r) },
    ...(manage ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setDeleting(r) }] : []),
  ];
  const chips = chipsOf(list, [
    { key: "status", label: "Status", options: STATUS_CHOICES },
    { key: "severity", label: "Severity", options: SEVERITY_CHOICES },
    { key: "rule", label: "Rule", text: (v) => rules?.find((r) => r.id === v)?.name ?? v },
    { key: "q", label: "Search", text: (v) => v },
  ]);
  const alertRow = (a: Alert) => (
    <tr key={a.id} className={a.link?.startsWith("#") ? (selected.includes(a.id) ? "is-selected" : undefined) : "is-static"} onClick={rowClick(() => goTo(a))}>
      <td className="cc-check">{act && a.status === "open" && <input type="checkbox" aria-label={"Select the alert " + a.message} checked={selected.includes(a.id)}
        onChange={(e) => setSelected(e.target.checked ? [...selected, a.id] : selected.filter((x) => x !== a.id))} />}</td>
      <td><span className={"cc-pill is-" + (a.severity === "critical" ? "failed" : "pending")}><span className="cc-pill-dot" />{a.severity === "critical" ? "Critical" : "Warning"}</span></td>
      <td className="cc-clip cc-alert-msg" title={a.message}>{a.link ? <a href={a.link}>{a.message}</a> : a.message}</td>
      <td>{a.rule_name}</td><td>{when(a.raised)}</td>
      <td title={a.ack_comment ?? undefined}>{STATUS[a.status]}{a.status === "acknowledged" && a.acknowledged_by ? " by " + a.acknowledged_by : a.status === "cleared" && a.cleared ? " " + when(a.cleared) : ""}
        {a.taken_by && a.status !== "cleared" && <span className="cc-tag" title="Who is on it">{a.taken_by === user.username ? "You" : a.taken_by}</span>}</td>
      <td className="cc-clip" title={[sentTo(a.delivery), a.delivery?.note].filter(Boolean).join("\n") || undefined}>{sentTo(a.delivery)}</td>
      <td className="cc-list-menu">{alertMenu(a).length > 0 && <RowMenu label={"Actions for the alert " + a.message} items={alertMenu(a)} />}</td>
    </tr>);

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-al-title">
      <header className="cc-list-head">
        <PageTitle id="cc-al-title" name={tab === "rules" ? "Alert rules" : "Alerts"} />
        <HelpButton topic={HELP} /><PageIntro k={tab === "rules" ? "page:alert-rules" : "page:alerts"} />
        <span className="ov-fill" />
        {manage && <Button kind="primary" onClick={() => setEditing("new")}>Create alert rule</Button>}
      </header><PageTabs />
      <p className="cc-list-count cc-al-count">{tab === "alerts"
        ? <>{open != null && <>{open} open · </>}<a href="#/alert-rules">{rules ? rules.length + " rule" + (rules.length === 1 ? "" : "s") : "Alert rules"} ›</a></>
        : <>{rules && <>{rules.length} rule{rules.length === 1 ? "" : "s"} · </>}<a href="#/alerts">{open != null ? open + " open alert" + (open === 1 ? "" : "s") : "Alerts"} ›</a></>}</p>
      {error && <PageError text={error} />}
      {tab === "alerts" ? <>
        <div className="cc-list-tools">
          <div className="cc-list-filters" role="group" aria-label="Filters">
            <span className="cc-list-search"><TextInput type="search" aria-label="Search alerts" placeholder="Search alerts and rules" value={q} onChange={(e) => list.set({ q: e.target.value })} /></span>
            <span className="cc-chip"><Select aria-label="Status" value={status} onChange={(e) => { list.set({ status: e.target.value }); setAlerts(null); }} options={STATUS_CHOICES} /></span>
            <span className="cc-chip"><Select aria-label="Severity" value={severity} onChange={(e) => list.set({ severity: e.target.value })}
              options={[{ value: "", label: "Every severity" }, ...SEVERITY_CHOICES]} /></span>
            <span className="cc-chip"><Select aria-label="Rule" value={rule} onChange={(e) => { list.set({ rule: e.target.value }); setAlerts(null); }}
              options={[{ value: "", label: "Every rule" }, ...(rules ?? []).map((r) => ({ value: r.id, label: r.name }))]} /></span>
          </div>
          <div className="cc-list-right" role="toolbar" aria-label="List tools">
            <GroupBy choices={ALERT_GROUPS} value={group?.key ?? ""} onChange={(g) => list.set({ group: g })} />
            <Button kind="secondary" onClick={exportCsv}>Export CSV</Button>
            <RefreshButton onClick={load} />
          </div>
        </div>
        <div className="cc-list-panel">
          {selected.length > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="Alert actions">
            <strong>{selected.length} selected</strong>
            <Button kind="secondary" onClick={() => acknowledge(selected)}>Acknowledge</Button>
            <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button>
          </div>}
          <FilterSummary table="Alerts list" shown={alerts && list.page === 1 && !more ? alerts.length : null} noun={["alert", "alerts"]} chips={chips} onClear={() => list.reset(["group"])} />
          <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Alerts list">
            <thead><tr>
              <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={openAlerts.length > 0 && openAlerts.every((a) => selected.includes(a.id))}
                onChange={(e) => setSelected(e.target.checked ? openAlerts.map((a) => a.id) : [])} /></th>
              {["Severity", "Alert", "Rule", "Raised", "Status", "Sent to"].map((h) => <th key={h} scope="col">{h}</th>)}
              <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th>
            </tr></thead>
            <tbody>
              {group ? groupedRows({ rows: shown, choice: group, folded, onFold: fold, span: 8, onPage: true, row: alertRow }) : shown.map(alertRow)}
              {alerts && !shown.length && <tr className="is-static"><td colSpan={8} className="cc-none">{severity || rule || q.trim() ? "No alerts match." : status === "open" ? "No open alerts." : "No alerts here."}{rules && !rules.length ? " No alert rules yet: make one to be told when something goes wrong." : ""}</td></tr>}
              {!alerts && !error && <tr className="is-static"><td colSpan={8} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
          {alerts && <Pager total={null} page={list.page} size={size} onPage={list.setPage} onSize={setSize} more={more} shown={alerts.length} />}</div>
      </> : <>
        <div className="cc-list-panel cc-gap">
          {deleting && <div className="cc-list-bulk" role="alert"><span>Delete the alert rule {deleting.name}? It stops watching; its alerts are kept as cleared.</span>
            <Button kind="danger" onClick={() => remove(deleting)}>Delete</Button><Button kind="plain" onClick={() => setDeleting(null)}>Cancel</Button></div>}
          <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Alert rules">
            <thead><tr>{["Status", "Rule", "Watches", "Condition", "Sends to", "Open alerts", "Last checked"].map((h) => <th key={h} scope="col">{h}</th>)}
              <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {(rules ?? []).map((r) => (
                <tr key={r.id} className={manage ? undefined : "is-static"} onClick={rowClick(() => { if (manage) setEditing(r); })}>
                  <td><span className={"cc-pill is-" + (r.enabled ? "active" : "disabled")}><span className="cc-pill-dot" />{r.enabled ? "On" : "Off"}</span></td>
                  <td>{r.name}{r.severity === "critical" && <span className="cc-tag">Critical</span>}{r.held && <span className="cc-tag" title={"Nobody is told now: " + localTimes(r.held)}>{r.held.startsWith("snoozed") ? "Snoozed" : "Quiet"}</span>}</td>
                  <td className="cc-clip">{kindOf(r.kind).label} · {scopeLabel(r)}</td>
                  <td className="cc-clip">{condition(r)}</td>
                  <td className="cc-clip" title={whos([...r.notify_to, ...(r.has_webhook ? ["webhook"] : [])])}>{whos([...r.notify_to, ...(r.has_webhook ? ["webhook"] : [])])}</td>
                  <td>{r.open ? <button type="button" className="cc-link cc-err" title="Show its alerts" onClick={() => showAlerts(r)}>{r.open}</button> : 0}</td>
                  <td>{when(r.last_checked)}</td>
                  <td className="cc-list-menu"><RowMenu label={"Actions for " + r.name} items={ruleMenu(r)} /></td>
                </tr>
              ))}
              {rules && !rules.length && <tr className="is-static"><td colSpan={8} className="cc-none">No alert rules yet.{manage ? " Make one with Create alert rule." : ""}</td></tr>}
            </tbody>
          </table>
        </div></div>
      </>}
      {editing && <RuleDialog api={api} rule={editing === "new" ? null : editing} choices={choices} onClose={() => setEditing(null)}
        onSaved={(t) => { onNotice(t); setEditing(null); if (tab !== "rules") setTab("rules"); else load(); }} />}
      {ackOf && <AckDialog alert={ackOf} onClose={() => setAckOf(null)} onAck={(c) => acknowledge([ackOf.id], c)} />}
      {historyOf && <HistoryDialog api={api} alert={historyOf} canComment={act && historyOf.status !== "cleared"} onClose={() => setHistoryOf(null)} />}
    </section>
  );
}

/** Making or changing a rule: what to watch, when it counts, and who hears of it. */
function RuleDialog({ api, rule, choices, onClose, onSaved }: { api: CrApi; rule: AlertRule | null; choices: Choices; onClose: () => void; onSaved: (t: string) => void }) {
  const [v, setV] = useState({ name: rule?.name ?? "", kind: (rule?.kind ?? "run_failed") as AlertKind, scope: rule?.scope ?? "", threshold: rule?.threshold != null ? String(rule.threshold) : "",
    window: rule?.window_minutes != null ? String(rule.window_minutes) : "",
    people: (rule?.notify_to ?? ["role:admin"]).filter((t) => !t.includes("@") && !t.startsWith("teams:")).join(", "),
    mail: (rule?.notify_to ?? []).filter((t) => t.includes("@") && !t.startsWith("teams:")).join(", "),
    teams: (rule?.notify_to ?? []).filter((t) => t.startsWith("teams:")).map((t) => t.slice(6)).join(", "),
    webhook: "", removeHook: false, newSecret: false, severity: rule?.severity ?? "warning",
    minRuns: rule?.min_runs != null ? String(rule.min_runs) : "",
    escalate: rule?.escalate_minutes != null ? String(rule.escalate_minutes) : "", escalateTo: (rule?.escalate_to ?? []).join(", "),
    quietFrom: rule?.quiet_from ?? "", quietTo: rule?.quiet_to ?? "", quietZone: rule?.quiet_zone ?? Intl.DateTimeFormat().resolvedOptions().timeZone ?? "UTC",
    quietDays: rule?.quiet_days ?? [] as string[] });
  const [error, setError] = useState<string | null>(null);
  const [secret, setSecret] = useState<{ text: string; value: string } | null>(null);   // AL10: the signing secret, shown once
  const [preview, setPreview] = useState<AlertPreview | null>(null);
  const who = useCallback(() => principalDirectory(api), [api]);
  const k = kindOf(v.kind);
  const list = (s: string) => s.split(",").map((x) => x.trim()).filter(Boolean);
  const condition = () => ({ kind: v.kind, scope: v.scope || null, threshold: k.threshold && v.threshold ? Number(v.threshold) : null, window_minutes: k.window && v.window ? Number(v.window) : null,
    ...(v.kind === "failure_rate" && v.minRuns.trim() ? { min_runs: Number(v.minRuns) } : {}) });
  const body = () => {
    const b: Record<string, unknown> = { name: v.name.trim(), kind: v.kind, scope: v.scope || null, severity: v.severity, enabled: rule?.enabled ?? true,
      threshold: k.threshold && v.threshold ? Number(v.threshold) : null, window_minutes: k.window && v.window ? Number(v.window) : null,
      notify_to: [...list(v.people), ...list(v.mail), ...list(v.teams).map((t) => "teams:" + t)], webhook_url: v.webhook.trim() || null };
    // only what is set is sent: a rule saved without them has none
    if (v.kind === "failure_rate" && v.minRuns.trim()) b.min_runs = Number(v.minRuns);
    if (v.escalate.trim()) { b.escalate_minutes = Number(v.escalate); b.escalate_to = list(v.escalateTo); }
    if (v.quietFrom || v.quietTo) { b.quiet_from = v.quietFrom; b.quiet_to = v.quietTo; b.quiet_zone = v.quietZone.trim() || "UTC"; b.quiet_days = v.quietDays; }
    if (v.removeHook) b.remove_webhook = true;
    if (v.newSecret) b.new_secret = true;
    if (rule?.updated) b.updated = rule.updated;   // someone else's save meanwhile is not overwritten
    return b;
  };
  const done = () => onSaved((rule ? "Saved " : "Made ") + v.name.trim() + ": checked once a minute.");
  const save = () => api.saveAlertRule(rule?.id ?? null, body())
    .then((r) => { if (r.webhook_secret) setSecret({ text: v.name.trim(), value: r.webhook_secret }); else done(); }, (e) => setError(message(e)));
  const runPreview = () => api.previewAlertRule(condition()).then((p) => { setPreview(p); setError(null); }, (e) => setError(message(e)));
  if (secret) return (
    <Dialog open title={"Webhook signing secret: " + secret.text} width={560} onClose={done} footer={<Button kind="primary" onClick={done}>Done</Button>}>
      <p style={{ margin: 0 }}>Each webhook post carries X-OOA-Signature: sha256= the HMAC-SHA256 of X-OOA-Timestamp, a dot and the body, with this secret.
        Give it to the receiver now: it is not shown again (make a new one from the rule if it is lost).</p>
      <Field label="Signing secret">{(id) => <TextInput id={id} readOnly value={secret.value} onFocus={(e) => e.target.select()} />}</Field>
    </Dialog>);
  return (
    <Dialog open title={rule ? "Alert rule " + rule.name : "New alert rule"} width={640} onClose={onClose}
      footer={<><Button kind="secondary" onClick={runPreview}>Preview</Button><span className="ov-fill" /><Button kind="plain" onClick={onClose}>Cancel</Button>
        <Button kind="primary" disabled={!v.name.trim()} onClick={save}>{rule ? "Save" : "Make the rule"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={120} placeholder="Invoice agents failing" onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
      <div className="cc-grid2">
        <Field label="Watch for" hint={k.hint}>{(id) => <Select id={id} searchable={false} value={v.kind} onChange={(e) => setV({ ...v, kind: e.target.value as AlertKind, scope: "" })}
          options={(Object.keys(KINDS) as AlertKind[]).filter((x) => !KINDS[x].mine || x === rule?.kind).map((x) => ({ value: x, label: KINDS[x].label }))} />}</Field>
        <Field label="In">{(id) => <Select id={id} value={v.scope} onChange={(e) => setV({ ...v, scope: e.target.value })}
          options={[{ value: "", label: SCOPE_ANY[k.scope] }, ...choices[k.scope]]} />}</Field>
        {k.threshold && <Field label={k.threshold[0]}>{(id) => <TextInput id={id} type="number" min={1} value={v.threshold} placeholder={String(k.threshold![1])} onChange={(e) => setV({ ...v, threshold: e.target.value })} />}</Field>}
        {k.window && <Field label={k.window[0]}>{(id) => <TextInput id={id} type="number" min={1} value={v.window} placeholder={String(k.window![1])} onChange={(e) => setV({ ...v, window: e.target.value })} />}</Field>}
        {v.kind === "failure_rate" && <Field label="Count agents with at least (finished runs)" hint="Each agent is counted on its own; default 3">{(id) =>
          <TextInput id={id} type="number" min={1} value={v.minRuns} placeholder="3" onChange={(e) => setV({ ...v, minRuns: e.target.value })} />}</Field>}
        <Field label="Severity">{(id) => <Select id={id} value={v.severity} onChange={(e) => setV({ ...v, severity: e.target.value as "warning" | "critical" })}
          options={[{ value: "warning", label: "Warning" }, { value: "critical", label: "Critical" }]} />}</Field>
      </div>
      <h3 className="cc-log-title">Tell</h3>
      <Field label="People" hint="Told in the bell (in their task inbox when the bell's list is off).">{(id) => <PrincipalPicker id={id} label="People" kinds={["user", "role"]} source={who} value={v.people} onChange={(x) => setV({ ...v, people: x })} />}</Field>
      <Field label="E-mail addresses" hint="Sent through Manage > Settings > E-mail">{(id) => <TextInput id={id} value={v.mail} placeholder="ops@example.com" onChange={(e) => setV({ ...v, mail: e.target.value })} />}</Field>
      <Field label="Microsoft Teams (address in the vault)"
        hint="Vault folder/credential/attribute holding the channel's Teams Workflows or incoming-webhook address, e.g. ops/teams-alerts/url. Each alert is posted as a card. Several: separate with commas.">
        {(id) => <TextInput id={id} value={v.teams} placeholder="ops/teams-alerts/url" onChange={(e) => setV({ ...v, teams: e.target.value })} />}</Field>
      <Field label="Webhook address" hint={rule?.has_webhook ? "A webhook is set; its address is kept secret. Type a new one to replace it, or vault:FOLDER/CREDENTIAL/ATTRIBUTE."
        : "Each alert is posted as signed JSON (Slack or your incident tool); or vault:FOLDER/CREDENTIAL/ATTRIBUTE"}>{(id) =>
        <TextInput id={id} value={v.webhook} placeholder={rule?.has_webhook ? "Kept as it is" : "https://"} disabled={v.removeHook} onChange={(e) => setV({ ...v, webhook: e.target.value })} />}</Field>
      {rule?.has_webhook && <div className="cc-grid2">
        <label className="st-check"><input type="checkbox" checked={v.removeHook} onChange={(e) => setV({ ...v, removeHook: e.target.checked, newSecret: false })} /> Remove the webhook</label>
        <label className="st-check"><input type="checkbox" checked={v.newSecret} disabled={v.removeHook} onChange={(e) => setV({ ...v, newSecret: e.target.checked })} /> Make a new signing secret</label>
      </div>}
      <h3 className="cc-log-title">When to tell</h3>
      <div className="cc-grid2">
        <Field label="Escalate after (minutes not acknowledged)" hint="Empty: no escalation">{(id) => <TextInput id={id} type="number" min={1} value={v.escalate} placeholder="30" onChange={(e) => setV({ ...v, escalate: e.target.value })} />}</Field>
        <Field label="Escalate to" hint="user:NAME, role:NAME or e-mail addresses">{(id) => <TextInput id={id} value={v.escalateTo} disabled={!v.escalate.trim()} placeholder="role:admin" onChange={(e) => setV({ ...v, escalateTo: e.target.value })} />}</Field>
        <Field label="Quiet from" hint="HH:MM; alerts are listed but nobody is told">{(id) => <TextInput id={id} value={v.quietFrom} placeholder="22:00" onChange={(e) => setV({ ...v, quietFrom: e.target.value })} />}</Field>
        <Field label="Quiet to">{(id) => <TextInput id={id} value={v.quietTo} placeholder="06:00" onChange={(e) => setV({ ...v, quietTo: e.target.value })} />}</Field>
        <Field label="Quiet hours time zone">{(id) => <TextInput id={id} value={v.quietZone} placeholder="UTC" onChange={(e) => setV({ ...v, quietZone: e.target.value })} />}</Field>
      </div>
      <div role="group" aria-label="Quiet days" className="cc-al-days">Quiet on{" "}{DAYS.map((d) => <label key={d} className="st-check"><input type="checkbox" checked={v.quietDays.includes(d)}
        onChange={(e) => setV({ ...v, quietDays: e.target.checked ? [...v.quietDays, d] : v.quietDays.filter((x) => x !== d) })} /> {DAY_LABEL[d]}</label>)}
        <span className="st-muted"> (none: every day)</span></div>
      {preview && <div aria-label="Preview" className="cc-al-preview">
        <h3 className="cc-log-title">Matches {preview.looked_at}: {preview.count}{preview.hidden ? " (and " + preview.hidden + " you may not see)" : ""}</h3>
        {preview.matches.length ? <ul className="cc-plain-list">{preview.matches.slice(0, 20).map((m, i) => <li key={i}>{m.message}</li>)}</ul> : <p className="st-muted" style={{ margin: 0 }}>Nothing would be raised now.</p>}
      </div>}
    </Dialog>
  );
}

/** Monitor review AL4: acknowledge one alert with a comment for whoever looks next. */
function AckDialog({ alert, onClose, onAck }: { alert: Alert; onClose: () => void; onAck: (comment: string) => void }) {
  const [c, setC] = useState("");
  return (
    <Dialog open title="Acknowledge the alert" width={520} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" onClick={() => onAck(c)}>Acknowledge</Button></>}>
      <p style={{ margin: 0 }}>{alert.message}</p>
      <Field label="Comment" hint="What was done or found; up to 1000 characters">{(id) => <TextInput id={id} value={c} maxLength={1000} onChange={(e) => setC(e.target.value)} />}</Field>
    </Dialog>);
}

/** Monitor review AL4: an alert's history (raised, told, taken, comments, acknowledged, undone, escalated, cleared), with a comment box. */
function HistoryDialog({ api, alert, canComment, onClose }: { api: CrApi; alert: Alert; canComment: boolean; onClose: () => void }) {
  const [h, setH] = useState<AlertEvent[] | null>(null);
  const [c, setC] = useState("");
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(() => api.alertHistory(alert.id).then((r) => setH(r.history), (e) => setError(message(e))), [api, alert.id]);
  useEffect(() => { load(); }, [load]);
  const add = () => api.commentAlert(alert.id, c.trim()).then(() => { setC(""); load(); }, (e) => setError(message(e)));
  return (
    <Dialog open title="Alert history" width={620} onClose={onClose} footer={<Button kind="plain" onClick={onClose}>Close</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p style={{ margin: 0 }}>{alert.message}</p>
      <table className="cc-list-table" aria-label="Alert history">
        <thead><tr>{["When", "Who", "What", "Details"].map((x) => <th key={x} scope="col">{x}</th>)}</tr></thead>
        <tbody>
          {(h ?? []).map((e, i) => <tr key={i} className="is-static"><td>{when(e.at)}</td><td>{e.actor}</td><td>{ACTION[e.action] ?? e.action}</td><td className="cc-clip" title={e.detail ?? undefined}>{e.detail}</td></tr>)}
          {!h && !error && <tr className="is-static"><td colSpan={4} className="cc-none" role="status">Loading…</td></tr>}
        </tbody>
      </table>
      {canComment && <div className="cc-grid2">
        <Field label="Add a comment">{(id) => <TextInput id={id} value={c} maxLength={1000} onChange={(e) => setC(e.target.value)} />}</Field>
        <div><Button kind="secondary" disabled={!c.trim()} onClick={add}>Add comment</Button></div>
      </div>}
    </Dialog>);
}
