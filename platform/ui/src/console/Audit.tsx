import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import type { AuditRecord, CrApi } from "../api/cr";
import { Button, ChoiceFilter, DateRange, Dialog, HelpButton, Select, TextInput, choiceParam, choiceText, choicesOf, rangeFrom, rangeParams, rangeWords, usePersistent, type DateRangeValue, type HelpTopic, PageError,
  FilterSummary, GroupBy, Pager, addressQuery, chipsOf, groupChoice, groupedRows, periodChip, useFolded, useListState, useRowsPerPage, type GroupChoice } from "../components";
import { RefreshButton, RowMenu, rowClick, CloseView } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { takeFocus } from "../components/takeFocus";

/**
 * Manage > Audit trail (reviewed 31 Oct 2026): a time range (last 24 hours, 7 or 30 days, or chosen dates), filters by area
 * (item types), action, person, result and object; a column chooser; a record's details with the changed values
 * and "more about this object" (related records); CSV export of the search; and the hash-chain check, which
 * shows whether history was edited (tamper evidence).
 * Laid out as the design plan's step 5 (approved on the canvas 31 Oct 2026): the list pattern with records grouped by
 * day and said in plain words, history checkpoints hidden by default, and a record in a side panel beside the list
 * (Newer / Older, details by name, the run's other records, one-click searches, what seals it).
 * Review round 2 (1 Nov 2026): fits at 1366 px (who, what happened and the object cut to one width, in full on hover),
 * only time, who, what happened and result beside an open record, the Who filter kept narrow, and Hide checkpoints moved
 * under More filters (the pager still says when they are hidden). Since 13 Nov 2026 (improvement list item 11) Who and
 * Result are under More filters too, so the filters fit one line; a filter that is set keeps its row open.
 * Manage review (22 Dec 2026): the Who filter lists every person in the trail from the server (AU4); Export CSV needs
 * the audit.export permission and says when an export was cut (AU3); Check history checks from the last checkpoint,
 * and Check all history (audit.export) the whole chain.
 */
type Col = { key: string; label: string; cell: (a: AuditRecord) => string };

/** Areas by the first part of the action (user.create is Users), with the mark and colour of their icon tile. */
export const AREAS: [string, string, string, string][] = [["auth.", "Sign-ins", "In", "#2f6fde"], ["user.", "Users", "U", "#1d4ed8"], ["role.", "Roles", "Ro", "#475569"],
  ["team.", "Teams", "T", "#475569"], ["locker.", "Vault folders", "V", "#be185d"], ["vault.", "Credential vault", "V", "#be185d"], ["credential.", "Credentials", "V", "#be185d"],
  ["repo.", "Agent repository", "A", "#2f6fde"], ["lifecycle.", "Export and import", "A", "#2f6fde"], ["template.", "Templates", "A", "#2f6fde"], ["run.", "Runs", "R", "#0f766e"],
  ["device.", "Runner machines", "M", "#0e7490"], ["pool.", "Runner pools", "M", "#0e7490"], ["schedule.", "Schedules", "S", "#b45309"], ["trigger.", "Triggers", "S", "#b45309"],
  ["queue.", "Work queues", "Q", "#7c3aed"], ["dashboard.", "Dashboards", "D", "#0369a1"], ["alert.", "Alerts", "!", "#b91c1c"], ["settings.", "Settings", "Se", "#475569"],
  ["license.", "Licenses", "L", "#475569"], ["apitask.", "Agent APIs", "P", "#1d4ed8"], ["apikey.", "API keys", "K", "#1d4ed8"], ["audit.", "Audit trail", "H", "#475569"],
  ["app.", "Apps", "Ap", "#1d4ed8"], ["data.", "Data store", "D", "#0e7490"], ["global.", "Shared values", "G", "#475569"], ["connection.", "Connections", "C", "#0e7490"],
  ["outside_tool.", "Outside tools", "O", "#0e7490"], ["toolkit.", "Toolkits", "T", "#2f6fde"], ["idea.", "Ideas", "I", "#b45309"], ["skill.", "Skills", "Sk", "#7c3aed"],
  ["knowledge.", "Knowledge bases", "K", "#7c3aed"], ["guardrails.", "Guardrails", "Gu", "#7c3aed"], ["ai.", "AI models", "AI", "#7c3aed"],
  ["agent.", "AI agents", "AI", "#7c3aed"], ["chat.", "OneChat", "Ch", "#7c3aed"], ["onechat.", "OneChat", "Ch", "#7c3aed"], ["assistant.", "Assistants", "As", "#7c3aed"],
  ["mcp.", "MCP server", "M", "#7c3aed"], ["docflow.", "Document Automation", "Da", "#0f766e"], ["workflow.", "Workflows", "W", "#0f766e"],
  ["task.", "Tasks", "T", "#0f766e"], ["lock.", "Locks", "L", "#0f766e"], ["calendar.", "Calendars", "Ca", "#b45309"], ["run_as.", "Run as", "R", "#475569"],
  ["policy.", "Policies", "P", "#475569"], ["events.", "Event subscriptions", "E", "#0369a1"], ["metrics.", "Metrics", "M", "#0369a1"],
  ["mail_account.", "Mail accounts", "@", "#0e7490"], ["mail_rule.", "Mail rules", "@", "#0e7490"], ["mail.", "Mail", "@", "#0e7490"],
  ["notification.", "Notifications", "N", "#b91c1c"], ["push.", "Phone notifications", "N", "#b91c1c"], ["scim.", "Directory sync", "U", "#1d4ed8"],
  ["backup.", "Backups", "B", "#475569"], ["bot.", "Savings", "A", "#2f6fde"], ["feedback.", "Feedback", "F", "#475569"], ["tenant.", "Workspace", "W", "#475569"],
  ["search.", "Search", "S", "#475569"]];
/** What happened, in plain words; other actions fall back to their area and verb. */
const WORDS: Record<string, string> = {
  "auth.login": "Signed in", "auth.logout": "Signed out", "auth.failed": "Sign-in refused", "user.create": "Created a user", "user.update": "Changed a user", "user.delete": "Deleted a user",
  "user.change_password": "Changed a password", "user.reset_password": "Reset a password", "user.recover": "Recovered an account", "user.bootstrap": "Created the first administrator",
  "user.unlock": "Unlocked a user", "role.save": "Saved a role", "role.delete": "Deleted a role", "team.save": "Saved a team", "team.delete": "Deleted a team", "team.members": "Changed a team's members",
  "locker.create": "Created a vault folder", "locker.members": "Changed a vault folder's members", "vault.rotate": "Rotated the vault key", "credential.set": "Set a credential value",
  "credential.read": "Read a credential", "credential.delete": "Deleted a credential", "repo.checkin": "Checked in an agent", "repo.import": "Imported agents", "repo.set_production": "Put a version in production",
  "repo.delete": "Deleted an agent", "lifecycle.import": "Imported a bundle", "lifecycle.export": "Exported a bundle", "template.install": "Installed a template", "run.start": "Started a run",
  "run.finish": "Finished a run", "run.stop": "Stopped a run", "device.register": "Registered a runner", "device.registration_key": "Made a runner registration key", "device.delete": "Deleted a runner",
  "device.disable": "Switched off a runner", "device.enable": "Switched on a runner", "device.logs_request": "Asked a runner for its logs", "device.logs": "Sent its logs",
  "dashboard.save": "Saved a dashboard", "dashboard.delete": "Deleted a dashboard", "settings.update": "Changed settings", "license.install": "Installed a license", "audit.export": "Exported audit records", "ai.calls_export": "Exported AI calls", "ai.content_view": "Opened a logged AI prompt", "ai.content_purged": "Removed old logged AI prompts",
  "audit.checkpoint": "History checkpoint", "audit.purged": "Archived old records",
  "app.create": "Created an app", "app.update": "Changed an app", "app.delete": "Deleted an app", "app.publish": "Published an app", "app.duplicate": "Copied an app", "app.act": "Used an app",
  "app.discard_draft": "Discarded an app's draft", "app.restore": "Restored an app's version", "app.owner": "Changed an app's owner", "app.export": "Exported an app", "app.import": "Imported an app",
  "chat.propose": "Asked in OneChat to start work", "onechat.propose": "Asked in OneChat to start work", "global.create": "Created a shared value", "global.set": "Changed a shared value",
  "global.delete": "Deleted a shared value", "global.import": "Imported shared values", "connection.save": "Saved a connection", "connection.delete": "Deleted a connection", "connection.test": "Tested a connection",
  "outside_tool.create": "Added an outside tool", "outside_tool.update": "Changed an outside tool", "outside_tool.delete": "Deleted an outside tool", "credential.save": "Changed a credential",
  "user.import": "Imported users",
};
/** Detail names in plain words. */
const DETAIL_NAMES: Record<string, string> = { bot: "Agent", version: "Version", mode: "How it ran", source: "Started by", device: "Runner", status: "Status", run: "Run",
  upto_seq: "Covers records up to", upto_hash: "Hash", widgets: "Widgets", name: "Name", shared_with: "Shared with", role: "Role" };
const RESULTS: [string, string, string][] = [["ok", "Succeeded", "success"], ["failed", "Failed", "failed"], ["denied", "Refused", "failed"], ["not_found", "Not found", "pending"]];
const areaOf = (action: string) => AREAS.find(([p]) => action.startsWith(p));
const sentence = (w: string) => (w.charAt(0).toUpperCase() + w.slice(1)).replace(/_/g, " ");
export const wordsOf = (action: string) => WORDS[action] ?? ((areaOf(action)?.[1] ?? sentence(action.split(".")[0])) + ": " + action.split(".").slice(1).join(" ").replace(/_/g, " "));
const resultOf = (r: string) => RESULTS.find(([k]) => k === r) ?? [r, r, "pending"];
const pad = (n: number) => String(n).padStart(2, "0");
const hhmm = (t: string) => { const d = new Date(t); return pad(d.getHours()) + ":" + pad(d.getMinutes()); };
const isoDay = (t: string) => { const d = new Date(t); return d.getFullYear() + "-" + pad(d.getMonth() + 1) + "-" + pad(d.getDate()); };
function dayLabel(t: string) {
  const d = new Date(t), today = new Date(), y = new Date(); y.setDate(today.getDate() - 1);
  const words = d.toLocaleDateString(undefined, { weekday: "short", day: "numeric", month: "short", ...(d.getFullYear() !== today.getFullYear() ? { year: "numeric" } : {}) });
  return isoDay(t) === isoDay(today.toISOString()) ? "Today · " + words : isoDay(t) === isoDay(y.toISOString()) ? "Yesterday · " + words : words;
}
function ago(t: string) {
  const s = (Date.now() - new Date(t).getTime()) / 1000;
  return s < 90 ? "just now" : s < 5400 ? Math.round(s / 60) + " minutes ago" : s < 129600 ? Math.round(s / 3600) + " hours ago" : Math.round(s / 86400) + " days ago";
}
function parseDetails(d?: string | null): [string, string][] {
  if (!d) return [];
  try { return Object.entries(JSON.parse(d)).map(([k, v]) => [k, typeof v === "object" ? JSON.stringify(v) : String(v)]); } catch { return [["details", d]]; }
}
/** One changed value: its name, what it was and what it is now. */
export type Change = { key: string; was: unknown; now: unknown };
/**
 * The changes an entry records as {name: {was, now}} (settings, policies), only those whose value differs; null when
 * the details are not in that form.
 */
export function changesOf(d?: string | null): Change[] | null {
  if (!d) return null;
  let o: unknown;
  try { o = JSON.parse(d); } catch { return null; }
  if (!o || typeof o !== "object" || Array.isArray(o)) return null;
  const entries = Object.entries(o as Record<string, unknown>);
  if (!entries.length || !entries.every(([, v]) => !!v && typeof v === "object" && "was" in v && "now" in v)) return null;
  return entries.map(([key, v]) => ({ key, was: (v as Change).was, now: (v as Change).now }))
    .filter((c) => JSON.stringify(c.was) !== JSON.stringify(c.now));
}
/** A recorded value in words: empty, a word or number, or the JSON of a list or group. */
export const valueText = (v: unknown) => v === null || v === undefined || v === "" ? "(empty)" : typeof v === "object" ? JSON.stringify(v) : String(v);
/** The Details column: "3 settings changed" for a was/now entry, else each value by name. */
export function detailsText(d?: string | null, action = "") {
  const changes = changesOf(d);
  if (changes) {
    const what = action.startsWith("settings.") ? ["setting", "settings"] : ["value", "values"];
    return changes.length === 0 ? "Saved with no changes" : changes.length + " " + what[changes.length === 1 ? 0 : 1] + " changed";
  }
  return parseDetails(d).map(([k, v]) => k + ": " + v).join("; ");
}
const runOf = (a: AuditRecord) => a.object_type === "run" ? a.object_id ?? null : parseDetails(a.details).find(([k]) => k === "run")?.[1] ?? null;
/** The columns kept beside an open record. */
/** Cells cut to one width, their full text on hover. */
const CELL_CLASS: Record<string, string> = { details: "cc-clip", actor: "cc-au-cut cc-au-who-c", action: "cc-au-cut cc-au-what", object: "cc-au-cut cc-au-obj" };
const BESIDE_RECORD = new Set(["ts", "actor", "action", "result"]);
/** A long name cut for the Who filter (the whole name is the value). */
const cut = (t: string, n = 28) => t.length > n ? t.slice(0, n - 1) + "…" : t;
const COLS: Col[] = [
  { key: "seq", label: "#", cell: (a) => String(a.seq) },
  { key: "ts", label: "Event time", cell: (a) => new Date(a.ts).toLocaleString() },
  { key: "actor", label: "User", cell: (a) => a.actor },
  { key: "action", label: "What happened", cell: (a) => wordsOf(a.action) + " (" + a.action + ")" },
  { key: "object", label: "Object", cell: (a) => [a.object_type, a.object_id].filter(Boolean).join(" ") },
  { key: "result", label: "Result", cell: (a) => resultOf(a.result)[1] },
  { key: "ip", label: "From address", cell: (a) => a.ip ?? "" },
  { key: "details", label: "Details", cell: (a) => detailsText(a.details, a.action) },
];
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

const HELP: HelpTopic = { title: "Audit trail", about: "Every sign-in, change, run and credential use, grouped by day. "
  + "Records are chained by hashes, so any edit to history shows. Click a record to open it beside the list.",
  items: [
    { name: "Check history", text: "Checks the records since the last checkpoint and says whether history is intact or where it was changed. "
      + "Check all history checks every record kept; it needs the permission to export the audit trail." },
    { name: "Period", text: "Pick how far back to look: today, yesterday, the last 24 hours, 7, 30 or 90 days, this or last month, any time, "
      + "or Custom… to pick days on the calendar or type a From and To date, with times if you like." },
    { name: "Search everything", text: "Finds records by any word in them: a person, an action, an object or a detail." },
    { name: "Area, Who, Result", text: "Narrow the list to one part of One CommandCenter (such as Runs or Users), one person or runner, "
      + "or records that succeeded, failed or were refused." },
    { name: "More filters", text: "Filter by an exact action code (such as user.create), object type or object id, choose newest or oldest first, "
      + "and show or hide history checkpoints." },
    { name: "Hide checkpoints", text: "History checkpoints seal the records before them. "
      + "They are hidden by default so the list shows what people and runners did." },
    { name: "Filters in use", text: "The line above the list names each filter in use: × takes one off, Clear all shows every record of the last 24 hours again. "
      + "The address keeps the period and filters, so a link or bookmark opens the same list." },
    { name: "Group by", text: "Puts the records of the page shown under a heading per action, user or object type, with a count; click a heading to fold it." },
    { name: "Columns", text: "Choose which columns the list shows, such as the address someone came from or the details; your choice is kept for next time." },
    { name: "Export CSV", text: "Saves every record the filters find as a CSV file, up to 50,000 records (you are told when there are more). "
      + "It needs the permission to export the audit trail, and the export is recorded in the Audit trail too." },
    { name: "Actions (⋯)", text: "Open a record, find every record about the same object, or show the records from 5 minutes around it." },
  ] };
const HELP_RECORD: HelpTopic = { title: "An audit record", about: "One record beside the list: what happened, who did it and from where, "
  + "its details and how it is sealed.",
  items: [
    { name: "‹ Newer, Older ›", text: "Open the record above or below this one in the list." },
    { name: "Details", text: "The values recorded with it, by name. Agents and runs are links that open them. "
      + "For a change to settings or a policy, each changed value shows what it was and what it is now." },
    { name: "This run's records", text: "For a record about a run: every record of that run in order, with this one marked." },
    { name: "Every record about this", text: "Searches all time for records about the same object, such as the same agent or user." },
    { name: "Everything they did that day", text: "Searches the records of the same person or runner on that day." },
    { name: "5 minutes around it", text: "Shows every record from 5 minutes before to 5 minutes after it, to see what else happened at the time." },
    { name: "Sealed by checkpoint", text: "Each record is chained to the one before; a checkpoint seals them. Use Check history to prove nothing was edited." },
  ] };

/** The area's icon tile. */
function AreaIcon({ action }: { action: string }) {
  const [, , mark, colour] = areaOf(action) ?? ["", "", action.slice(0, 1).toUpperCase(), "#475569"];
  return <span className="cc-au-ic" style={{ background: colour }} aria-hidden="true">{mark}</span>;
}
/** Who did it: a person with their initials, System, or a runner (acting for someone). */
function Who({ actor }: { actor: string }) {
  if (actor === "system") return <span className="cc-au-who"><span className="cc-au-av is-system" aria-hidden="true">S</span>System</span>;
  if (actor.startsWith("agent:")) {
    const [name, forWhom] = actor.slice(6).split(" for ");
    return <span className="cc-au-who" title={actor}><span className="cc-au-av is-runner" aria-hidden="true">M</span>{name}{forWhom && <span className="cc-none"> for {forWhom}</span>}</span>;
  }
  return <span className="cc-au-who"><span className="cc-au-av" aria-hidden="true">{actor.slice(0, 2).toUpperCase()}</span>{actor}</span>;
}
const ResultPill = ({ result }: { result: string }) => { const [, label, cls] = resultOf(result); return <span className={"cc-pill is-" + cls}><span className="cc-pill-dot" />{label}</span>; };

/**
 * The list in the address (Phase 3.1), as Operations > Audit links here: #/audit?range=7d&actor=admin&result=failed
 * &area=auth.&q=…&action=…&object_type=…&object_id=…&around=<time>&sort=oldest&group=user&page=2.
 */
const LIST_KEYS = ["range", "from", "to", "around", "q", "area", "actor", "result", "action", "object_type", "object_id", "sort", "group", "page"] as const;
/** The keys a search from a record replaces (the period only when it gives one). */
const FILTER_KEYS = ["around", "q", "area", "actor", "result", "action", "object_type", "object_id", "sort"] as const;
/** Group by: one line each (Phase 3.1). */
const AUDIT_GROUPS: GroupChoice<AuditRecord>[] = [
  { key: "action", label: "Action", value: (a) => wordsOf(a.action) },
  { key: "user", label: "User", value: (a) => a.actor === "system" ? "System" : a.actor },
  { key: "object_type", label: "Object type", value: (a) => a.object_type },
];
const sameRange = (a: DateRangeValue, b: DateRangeValue) => a.key === b.key && (a.from ?? "") === (b.from ?? "") && (a.to ?? "") === (b.to ?? "");

export function Audit({ api, onNotice, permissions }: { api: CrApi; onNotice: (t: string) => void; permissions?: string[] }) {
  // without the signed-in person's permissions (a page test) everything shows; the server checks each call anyway
  const canExport = !permissions || permissions.includes("audit.export");
  const [hidden, setHidden] = usePersistent<string[]>("audit.hidden2", ["details"]);
  const [stored, setStored] = usePersistent<DateRangeValue>("audit.period", { key: "24h" });
  const [hideCheckpoints, setHideCheckpoints] = usePersistent<boolean>("audit.hideCheckpoints", true);
  const list = useListState({ page: "audit", keys: LIST_KEYS, defaults: { range: "24h" }, text: ["q", "action", "object_type", "object_id"],
    // the period used last, unless the address names one
    initial: addressQuery().has("range") ? {} : { range: stored.key, from: stored.key === "custom" ? stored.from ?? "" : "", to: stored.key === "custom" ? stored.to ?? "" : "" } });
  const f = list.values;
  const range = rangeFrom(f.range, f.from, f.to, { key: "24h" });
  useEffect(() => { if (!sameRange(range, stored)) setStored(range); }, [f.range, f.from, f.to]);   // eslint-disable-line react-hooks/exhaustive-deps -- the period is remembered for next time
  const [more, setMore] = useState(() => !!(f.object_type || f.object_id || f.action));
  const [size, setSize] = useRowsPerPage("audit", 100);
  const offset = (list.page - 1) * size;
  const group = groupChoice(AUDIT_GROUPS, f.group);
  const [folded, fold] = useFolded(f.group);
  const [data, setData] = useState<{ records: AuditRecord[]; total: number } | null>(null);
  const [actors, setActors] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [check, setCheck] = useState<{ valid: boolean; text: string } | null>(null);
  const [open, setOpen] = useState<AuditRecord | null>(null);
  const [columns, setColumns] = useState(false);

  /** The query: filters, then the time (5 minutes around a record, or the range; Any time adds nothing). */
  const filterKey = LIST_KEYS.filter((k) => k !== "group" && k !== "page").map((k) => f[k]).join("\u0001");   // grouping and the page do not change the query
  const params = useCallback(() => {
    const p: Record<string, string> = {};
    for (const k of ["q", "object_type", "object_id", "sort"]) if (f[k]?.trim()) p[k] = f[k].trim();
    for (const k of ["actor", "result"]) if (f[k]) p[k] = choiceParam(f[k]);   // several, as a comma list
    const action = f.action?.trim() || choiceParam(f.area);
    if (action) p.action = action;
    if (hideCheckpoints && !action.split(",").some((x) => x.startsWith("audit."))) p.checkpoints = "hide";
    if (f.around) { const t = new Date(f.around).getTime(); p.from = new Date(t - 300_000).toISOString(); p.to = new Date(t + 300_000).toISOString(); }
    else Object.assign(p, rangeParams(range));
    return p;
  }, [filterKey, hideCheckpoints]);   // eslint-disable-line react-hooks/exhaustive-deps
  const load = useCallback(async () => {
    try {
      const d = await api.audit({ ...params(), limit: String(size), offset: String(offset) });
      setData(d); setError(null);
      setActors((a) => [...new Set([...a, ...d.records.map((r) => r.actor)])].sort());
    } catch (e) { setError(message(e)); }
  }, [api, params, offset, size]);
  // the Who filter knows everyone in the trail, not only the people on the pages loaded (AU4)
  useEffect(() => { api.auditActors().then((all) => setActors((a) => [...new Set([...a, ...all])].sort()), () => { /* the loaded pages' people still show */ }); }, [api]);
  useEffect(() => { const t = setTimeout(load, 250); return () => clearTimeout(t); }, [load]);   // typing waits a moment
  // a page past the end (fewer records now, or a page number in an old link) goes to the last page there is
  useEffect(() => { if (data && data.total > 0 && offset >= data.total) list.setPage(Math.ceil(data.total / size)); }, [data, offset, size]);   // eslint-disable-line react-hooks/exhaustive-deps

  const setFilter = (k: string, v: string) => list.set({ [k]: v });
  // beside an open record the list keeps only what tells records apart, so both fit at 1366 px
  const cols = COLS.filter((c) => !hidden.includes(c.key) && (!open || BESIDE_RECORD.has(c.key)));
  const chips = chipsOf(list, [
    { key: "range", label: "Period", text: () => periodChip(range), also: ["from", "to"] },
    { key: "around", label: "Time", text: (v) => "within 5 minutes of " + new Date(v).toLocaleString() },
    { key: "q", label: "Search", text: (v) => v },
    { key: "area", label: "Area", options: AREAS.map(([value, label]) => ({ value, label })) },
    { key: "actor", label: "Who", text: (v) => choicesOf(v).map((a) => a === "system" ? "System" : a).join(", ") },
    { key: "result", label: "Result", options: RESULTS.map(([value, label]) => ({ value, label })) },
    { key: "action", label: "Action", text: (v) => v },
    { key: "object_type", label: "Object type", text: (v) => v },
    { key: "object_id", label: "Object id", text: (v) => v },
    { key: "sort", label: "Order", text: (v) => v === "oldest" ? "Oldest first" : "Newest first" },
  ]);
  const exportCsv = async () => {
    try {
      const out = await api.auditExport(params());
      const a = document.createElement("a");
      a.href = URL.createObjectURL(new Blob([out.text], { type: "text/csv" }));
      a.download = "audit-trail.csv";
      document.body.appendChild(a); a.click(); a.remove();
      onNotice(out.cut ? "Exported the newest " + out.cut.toLocaleString() + " of " + (out.matching ?? 0).toLocaleString() + " matching records: narrow the period or filters to export the rest."
        : "Exported the audit records that match (the export is recorded too).");
    } catch (e) { setError(message(e)); }
  };
  const verify = async (full: boolean) => {
    try {
      const v = await api.auditVerify(full);
      const at = hhmm(new Date().toISOString());
      const since = !full && v.from_seq ? " since checkpoint #" + v.from_seq : "";
      setCheck({ valid: v.valid, text: v.valid ? "History intact · " + v.records + " records checked" + since + " at " + at
        : "History was changed: the chain breaks at record " + (v.broken_at ?? "?") + (v.reason ? " (" + v.reason + ")" : "") });
    } catch (e) { setError(message(e)); }
  };
  const records = data?.records ?? [];
  /** Searches from a record: about its object, by its person that day, or 5 minutes around it. */
  const search = (next: Record<string, string>, nextRange?: DateRangeValue) => {
    list.set({ ...Object.fromEntries(FILTER_KEYS.map((k) => [k, ""])), ...next, ...(nextRange ? { range: nextRange.key, from: nextRange.from ?? "", to: nextRange.to ?? "" } : {}) });
    setOpen(null);
  };
  const cell = (c: Col, a: AuditRecord) => {
    if (c.key === "ts") return <span title={new Date(a.ts).toLocaleString()}>{hhmm(a.ts)}</span>;
    if (c.key === "actor") return <Who actor={a.actor} />;
    if (c.key === "action") return <><AreaIcon action={a.action} />{wordsOf(a.action)}<span className="cc-au-code">{a.action}</span></>;
    if (c.key === "object") return a.object_type || a.object_id ? <span title={a.object_id ?? ""}><span className="cc-none">{a.object_type}</span> {a.object_id}</span> : <span className="cc-none">–</span>;
    if (c.key === "result") return <ResultPill result={a.result} />;
    if (c.key === "seq") return <span className="cc-none">{a.seq}</span>;
    const v = c.cell(a);
    return v || <span className="cc-none">–</span>;
  };
  const recordRow = (a: AuditRecord) => (
    <tr key={a.seq} className={open?.seq === a.seq ? "is-selected" : ""} onClick={rowClick(() => setOpen(a))}>
      {cols.map((c) => <td key={c.key} className={CELL_CLASS[c.key]} title={c.key in CELL_CLASS && c.key !== "details" ? c.cell(a) : undefined}>{cell(c, a)}</td>)}
      <td className="cc-list-menu"><RowMenu label={"Actions for record " + a.seq} items={[
        { key: "open", label: "Open", onSelect: () => setOpen(a) },
        ...(a.object_type && a.object_id ? [{ key: "about", label: "Every record about this " + a.object_type, onSelect: () => search({ object_type: a.object_type!, object_id: a.object_id! }, { key: "any" }) }] : []),
        { key: "around", label: "5 minutes around it", onSelect: () => search({ around: a.ts }) }]} /></td>
    </tr>);
  // grouped: a heading per group of the page shown; else a heading per day
  const rows: ReactNode[] = group ? groupedRows({ rows: records, choice: group, folded, onFold: fold, span: cols.length + 1, onPage: true, row: recordRow }) : [];
  if (!group) records.forEach((a, i) => {
    if (i === 0 || isoDay(a.ts) !== isoDay(records[i - 1].ts)) rows.push(<tr key={"d" + a.seq} className="cc-au-day is-static"><td colSpan={cols.length + 1}>{dayLabel(a.ts)}</td></tr>);
    rows.push(recordRow(a));
  });
  const index = open ? records.findIndex((r) => r.seq === open.seq) : -1;

  return (
    <section className={"st-page cc-home cc-list cc-au" + (open ? " has-panel" : "")} aria-labelledby="cc-audit-title">
      <header className="cc-list-head">
        <PageTitle id="cc-audit-title" name="Audit trail" />
        <HelpButton topic={HELP} /><PageIntro k="page:audit" />
        {data && <span className="cc-list-count">{data.total} record{data.total === 1 ? "" : "s"} {f.around ? "within 5 minutes of " + hhmm(f.around) : rangeWords(range)}</span>}
        {check && <span className={"cc-pill is-" + (check.valid ? "success" : "failed")} role="status"><span className="cc-pill-dot" />{check.text}</span>}
        <span className="ov-fill" />
        <Button kind="secondary" onClick={() => verify(false)}>Check history</Button>
        {canExport && <Button kind="plain" onClick={() => verify(true)} title="Checks every record kept, not only those since the last checkpoint">Check all history</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <DateRange label="Period" value={range} choices={["today", "yesterday", "24h", "7d", "30d", "90d", "month", "last-month", "any", "custom"]}
            onChange={(v) => list.set({ range: v.key, from: v.from ?? "", to: v.to ?? "", around: "" })} />
          <span className="cc-list-search"><TextInput type="search" aria-label="Search the audit trail" placeholder="Search everything" value={f.q ?? ""} onChange={(e) => setFilter("q", e.target.value)} /></span>
          <ChoiceFilter label="Area" value={choicesOf(f.area)} onChange={(v) => setFilter("area", choiceText(v))} options={AREAS.map(([value, label]) => ({ value, label }))} />
          <Button kind="plain" aria-expanded={more || !!f.actor || !!f.result} onClick={() => setMore(!more)}>{more ? "Fewer filters" : "More filters"}</Button>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Audit trail tools">
          <GroupBy choices={AUDIT_GROUPS} value={group?.key ?? ""} onChange={(g) => list.set({ group: g })} />
          <Button kind="plain" onClick={() => setColumns(true)}>Columns</Button>
          {canExport && <Button kind="plain" onClick={exportCsv}>Export CSV</Button>}
          <RefreshButton onClick={load} />
        </div>
      </div>
      {(more || !!f.actor || !!f.result) && <div className="cc-list-filters cc-au-more" role="group" aria-label="More filters">
        <ChoiceFilter label="Who" any="Anyone" value={choicesOf(f.actor)} onChange={(v) => setFilter("actor", choiceText(v))}
          options={[...new Set([...actors, ...choicesOf(f.actor)])].map((a) => ({ value: a, label: a === "system" ? "System" : cut(a) }))} />
        <ChoiceFilter label="Result" value={choicesOf(f.result)} onChange={(v) => setFilter("result", choiceText(v))} options={RESULTS.map(([value, label]) => ({ value, label }))} />
        <TextInput aria-label="Action" placeholder="Action, e.g. user.create" value={f.action ?? ""} onChange={(e) => setFilter("action", e.target.value)} />
        <TextInput aria-label="Object type" placeholder="Object type, e.g. run" value={f.object_type ?? ""} onChange={(e) => setFilter("object_type", e.target.value)} />
        <TextInput aria-label="Object id" placeholder="Object id" value={f.object_id ?? ""} onChange={(e) => setFilter("object_id", e.target.value)} />
        <span className="cc-chip"><Select aria-label="Order" value={f.sort || "newest"} onChange={(e) => setFilter("sort", e.target.value === "newest" ? "" : e.target.value)}
          options={[{ value: "newest", label: "Newest first" }, { value: "oldest", label: "Oldest first" }]} /></span>
        <label className={"cc-chip-check" + (hideCheckpoints ? " is-on" : "")} title="History checkpoints seal the records before them; they are hidden to keep the list to what people and runners did">
          <input type="checkbox" checked={hideCheckpoints} onChange={(e) => { setHideCheckpoints(e.target.checked); list.setPage(1); }} /> Hide checkpoints</label>
      </div>}
      <div className="cc-list-panel">
        <FilterSummary table="Audit records" shown={data?.total ?? null} noun={["record", "records"]} chips={chips} onClear={() => list.reset(["group"])} />
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Audit records">
            <thead><tr>{cols.map((c) => <th key={c.key} scope="col">{c.label}</th>)}<th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {rows}
              {data && !records.length && <tr className="is-static"><td colSpan={cols.length + 1} className="cc-none">No records match.</td></tr>}
              {!data && !error && <tr className="is-static"><td colSpan={cols.length + 1} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {data && <Pager total={data.total} page={list.page} size={size} onPage={list.setPage} onSize={setSize} note={hideCheckpoints ? "history checkpoints hidden" : undefined} />}
      </div>
      {columns && (
        <Dialog open title="Columns" width={360} onClose={() => setColumns(false)} footer={<Button kind="primary" onClick={() => setColumns(false)}>Done</Button>}>
          <div className="cc-cols" role="group" aria-label="Columns shown">
            {COLS.map((c) => <label key={c.key} className="st-check-line"><input type="checkbox" checked={!hidden.includes(c.key)} disabled={c.key === "action"}
              onChange={(e) => setHidden(e.target.checked ? hidden.filter((k) => k !== c.key) : [...hidden, c.key])} /> {c.label}</label>)}
          </div>
        </Dialog>
      )}
      {open && <RecordPanel key={open.seq} api={api} record={open} onClose={() => setOpen(null)}
        newer={index > 0 ? () => setOpen(records[index - 1]) : null} older={index >= 0 && index < records.length - 1 ? () => setOpen(records[index + 1]) : null}
        onSearch={search} />}
    </section>
  );
}

/**
 * One record in a side panel beside the list: what happened and who, its details by name (agents, runners and runs as
 * links), the run's other records in order, searches from it, and the checkpoint that seals it.
 */
function RecordPanel({ api, record: a, onClose, newer, older, onSearch }: { api: CrApi; record: AuditRecord; onClose: () => void;
  newer: (() => void) | null; older: (() => void) | null; onSearch: (f: Record<string, string>, range?: DateRangeValue) => void }) {
  const run = runOf(a);
  const [runRecords, setRunRecords] = useState<AuditRecord[] | null>(null);
  const [seal, setSeal] = useState<AuditRecord | null | undefined>(undefined);
  const head = useRef<HTMLHeadingElement>(null);
  useEffect(() => { head.current?.focus(); }, []);
  useEffect(() => {
    if (run) api.audit({ q: run, sort: "oldest", limit: "50" }).then((d) => setRunRecords(d.records), () => setRunRecords([]));
    if (a.action !== "audit.checkpoint") api.audit({ action: "audit.checkpoint", sort: "oldest", from: a.ts, limit: "1" })
      .then((d) => setSeal(d.records.find((c) => Number(parseDetails(c.details).find(([k]) => k === "upto_seq")?.[1]) >= a.seq) ?? null), () => setSeal(null));
  }, [api, a, run]);
  useEffect(() => {
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") onClose(); };
    window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key);
  }, [onClose]);
  const details = useMemo(() => parseDetails(a.details), [a.details]);
  const changes = useMemo(() => changesOf(a.details), [a.details]);
  const value = (k: string, v: string) => {
    if (k === "run") return <a href={"#/activity?run=" + encodeURIComponent(v)}>{v}</a>;
    if (k === "bot") return <a href={"#/automation?q=" + encodeURIComponent(v.replace(/\.flow\.json$/, "").split("/").pop() ?? v)}>{v.replace(/\.flow\.json$/, "")}</a>;
    if (k === "source" && v === "rerun") return "Run again (a rerun)";
    if (k === "mode") return v.charAt(0).toUpperCase() + v.slice(1);
    return v;
  };
  return (
    <aside className="cc-au-panel" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={"Audit record " + a.seq}>
      <div className="cc-au-panel-head">
        <AreaIcon action={a.action} />
        <h2 ref={head} tabIndex={-1}>{wordsOf(a.action)}</h2>
        <HelpButton topic={HELP_RECORD} />
        <ResultPill result={a.result} />
        <span className="ov-fill" />
        <span className="cc-none">#{a.seq}</span>
        <Button kind="plain" disabled={!newer} onClick={() => newer?.()}>‹ Newer</Button>
        <Button kind="plain" disabled={!older} onClick={() => older?.()}>Older ›</Button>
        <CloseView onClick={onClose} />
      </div>
      <div className="cc-au-panel-body">
        <dl className="cc-facts">
          <dt>When</dt><dd>{new Date(a.ts).toLocaleString()} ({ago(a.ts)})</dd>
          <dt>Who</dt><dd><Who actor={a.actor} />{a.ip && <span className="cc-none"> from {a.ip}</span>}</dd>
          <dt>Object</dt><dd>{a.object_type || a.object_id ? <>{a.object_type} {run && a.object_type === "run" ? <a href={"#/activity?run=" + encodeURIComponent(run)}>{a.object_id}</a> : a.object_id}</> : "None"}</dd>
          <dt>Action code</dt><dd className="ui-mono">{a.action}</dd>
        </dl>
        <section aria-label="Details">
          <h3 className="cc-au-sec">Details</h3>
          {changes ? (changes.length ? <table className="cc-au-kv cc-au-changes"><thead><tr><th scope="col">Name</th><th scope="col">Was</th><th scope="col">Now</th></tr></thead>
            <tbody>{changes.map((c) => <tr key={c.key}><th scope="row">{DETAIL_NAMES[c.key] ?? c.key}</th><td>{valueText(c.was)}</td><td><span aria-hidden="true">→ </span>{valueText(c.now)}</td></tr>)}</tbody></table>
            : <p className="cc-none">Saved with no changes.</p>)
          : details.length ? <table className="cc-au-kv"><tbody>{details.map(([k, v]) => <tr key={k}><th scope="row">{DETAIL_NAMES[k] ?? k}</th><td className={k.endsWith("hash") ? "ui-mono" : undefined}>{value(k, v)}</td></tr>)}</tbody></table>
            : <p className="cc-none">No further details.</p>}
        </section>
        {run && <section aria-label="This run's records">
          <h3 className="cc-au-sec">This run's records</h3>
          {runRecords === null ? <p className="cc-none" role="status">Loading…</p> : <ul className="cc-au-tl">
            {runRecords.map((r) => <li key={r.seq} className={r.seq === a.seq ? "is-now" : ""}><AreaIcon action={r.action} /><span>{hhmm(r.ts)}</span><span>{wordsOf(r.action)}</span>
              <span className="ov-fill" /><span className="cc-none">{r.actor.replace(/^agent:/, "")}</span></li>)}
          </ul>}
        </section>}
        <div className="cc-au-links">
          {run && <a className="ui-btn ui-btn-secondary" href={"#/activity?run=" + encodeURIComponent(run)}>Open the run in Agent activity</a>}
          {a.object_type && a.object_id && <Button kind="secondary" onClick={() => onSearch({ object_type: a.object_type!, object_id: a.object_id! }, { key: "any" })}>Every record about this {a.object_type}</Button>}
          {a.actor !== "system" && <Button kind="secondary" onClick={() => onSearch({ actor: a.actor }, { key: "custom", from: isoDay(a.ts), to: isoDay(a.ts) })}>Everything {a.actor.replace(/^agent:/, "")} did that day</Button>}
          <Button kind="secondary" onClick={() => onSearch({ around: a.ts })}>5 minutes around it</Button>
        </div>
        <p className="cc-au-seal">
          <svg aria-hidden="true" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.4"><path d="M12 3 4 6v6c0 5 3.5 8 8 9 4.5-1 8-4 8-9V6z" /><path d="m9 12 2 2 4-4" /></svg>
          {a.seq > 1 ? "Chained to record #" + (a.seq - 1) + "; " : "The first record; "}
          {seal === undefined ? (a.action === "audit.checkpoint" ? "this checkpoint seals the records before it." : "looking for its checkpoint…")
            : seal ? "sealed by checkpoint #" + seal.seq + "." : "the next checkpoint will seal it."} Use Check history to prove nothing was edited.
        </p>
      </div>
    </aside>
  );
}
