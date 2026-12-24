import type { Idea, IdeaAction, Stage, StageKind } from "./consoleApi";
import { principalLabel, resolveRange, type DateRangeValue, type RangeKey } from "../../components";

/**
 * What the Ideas pages share (the workflow of 21 Dec 2026): stage colours and groups, the words for each action,
 * dates, and the filters each stage offers. Colours are dark enough for white text and for text on white (4.5:1 or more).
 */
export const STAGE_COLOURS: Record<string, string> = { blue: "#174ba6", teal: "#0f766e", green: "#15803d", amber: "#9a5b00", red: "#b42318",
  violet: "#6d28d9", sky: "#0369a1", gold: "#a16207", grey: "#4b5565", navy: "#1b2a41" };
export const colourOf = (c?: string | null) => !c ? STAGE_COLOURS.blue : c.startsWith("#") ? c : STAGE_COLOURS[c] ?? STAGE_COLOURS.blue;

/** The stage rail's groups, in order, by the kinds of stage in each. */
export const GROUPS: { name: string; kinds: StageKind[] }[] = [
  { name: "Intake", kinds: ["open"] }, { name: "Delivery", kinds: ["approved", "building"] }, { name: "Testing", kinds: ["testing"] },
  { name: "Live", kinds: ["live"] }, { name: "Closed", kinds: ["closed"] }];
export const KIND_NAMES: Record<StageKind, string> = { open: "Intake", approved: "Approved", building: "Building", testing: "Testing", live: "Live", closed: "Closed" };

/** The words on an action's button or menu item, and whether it needs a reason (the server checks too). */
export function actionLabel(a: IdeaAction): string {
  switch (a.action) {
    case "forward": return "Move to " + a.name;
    case "back": return "Send back to " + a.name + "…";
    case "reject": return "Reject…";
    case "hold": return "Put on hold…";
    case "resume": return "Resume in " + a.name;
    case "withdraw": return "Withdraw…";
    case "decommission": return "Decommission…";
    case "reopen": return "Reopen in " + a.name + "…";
    case "reassign": return "Reassign…";
    default: return "Move to " + a.name + "…";
  }
}
export const NEEDS_REASON = new Set(["back", "reject", "hold", "withdraw", "decommission", "reopen", "move"]);
export const ACTION_PAST: Record<string, string> = { forward: "Moved on", back: "Sent back", reject: "Rejected", hold: "Put on hold", resume: "Resumed",
  withdraw: "Withdrawn", decommission: "Decommissioned", reopen: "Reopened", move: "Moved by a manager", reassign: "Reassigned", plan: "Dates changed", test: "Test round" };

/** Who an idea is with, in words ("jane", "Team: QA", "Role: admin"; "Nobody" when the stage's team picks it up). */
export const withWho = (a?: string | null) => !a ? "Nobody yet" : a.startsWith("user:") ? a.slice(5) : principalLabel(a);

/** A date ("2026-12-23" or a time) as "Dec 23" (with the year when it is not this year). */
export function day(s?: string | null): string {
  if (!s) return "";
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(s);
  if (!m) return s;
  const d = new Date(+m[1], +m[2] - 1, +m[3]);
  return d.toLocaleDateString(undefined, { month: "short", day: "numeric", ...(d.getFullYear() !== new Date().getFullYear() ? { year: "numeric" } : {}) });
}
export const num = (n?: number | null) => n == null ? "" : n.toLocaleString();
export const plural = (n: number, one: string, many = one + "s") => n + " " + (n === 1 ? one : many);

/** A date filter kept in the address as one text: "30d", or "custom~2026-12-01~2026-12-31". */
export const rangeOf = (s: string): DateRangeValue => {
  if (!s) return { key: "any" };
  const [key, from, to] = s.split("~");
  return { key: key as RangeKey, from: from || undefined, to: to || undefined };
};
export const rangeText = (v: DateRangeValue) => v.key === "any" ? "" : v.key === "custom" ? ["custom", v.from ?? "", v.to ?? ""].join("~") : v.key;
export function inRange(s: string, at?: string | null): boolean {
  if (!s) return true;
  if (!at) return false;
  const { from, to } = resolveRange(rangeOf(s));
  const t = new Date(/^\d{4}-\d{2}-\d{2}$/.test(at) ? at + "T00:00:00" : at).getTime();
  return (!from || t >= from.getTime()) && (!to || t < to.getTime());
}

/** The keys a stage list keeps in the address, filters first. */
export const FILTER_KEYS = ["q", "dept", "assignee", "owner", "overdue", "since", "due", "by", "score", "complexity", "approval", "builder", "tester", "result", "low", "agent"] as const;
export type FilterKey = typeof FILTER_KEYS[number];
export type Filters = Partial<Record<FilterKey, string>>;

/** The filters a stage offers besides those of every stage (search, department, assignee, business owner, overdue, in stage since, due by). */
export function stageFilters(stage: Stage | null, first: boolean): FilterKey[] {
  if (!stage) return ["score"];
  switch (stage.kind) {
    case "open": return first ? ["by"] : ["score", "complexity"];
    case "approved": return ["score", "approval"];
    case "building": return ["builder"];
    case "testing": return ["tester", "result"];
    case "live": return ["low", "agent"];
    case "closed": return ["by"];
  }
}

const lines = (s?: string) => (s ?? "").split("\n").filter(Boolean);
const any = (s: string | undefined, v: string | null | undefined) => !s || lines(s).includes(v ?? "");

/** Whether an idea passes the filters (the same rules for every stage, list and board). */
export function matches(i: Idea, f: Filters, principals: string[]): boolean {
  const q = (f.q ?? "").trim().toLowerCase();
  if (q && ![i.title, i.description, i.department, i.process_owner, i.submitted_by, i.owner, i.builder, i.assignee, i.bot_path].join(" ").toLowerCase().includes(q)) return false;
  if (!any(f.dept, i.department ?? "")) return false;
  if (f.assignee) {
    const want = lines(f.assignee);
    const me = want.includes("me") && !!i.assignee && principals.includes(i.assignee);
    const none = want.includes("none") && !i.assignee;
    if (!me && !none && !want.includes(i.assignee ?? "")) return false;
  }
  if (!any(f.owner, i.owner ?? "")) return false;
  if (f.overdue === "1" && !(i.overdue && i.overdue > 0)) return false;
  if (f.since && !inRange(f.since, i.stage_entered)) return false;
  if (f.due && !inRange(f.due, i.due)) return false;
  if (!any(f.by, i.submitted_by)) return false;
  if (f.score) {
    const s = i.score;
    if (f.score === "none" ? s != null : s == null || (f.score === "80" ? s < 80 : f.score === "60" ? s < 60 || s >= 80 : s >= 60)) return false;
  }
  if (!any(f.complexity, i.complexity ?? "")) return false;
  if (f.approval && !(f.approval === "pending" ? !!i.pending_stage : f.approval === "none" ? !i.approval_state : i.approval_state === f.approval)) return false;
  if (!any(f.builder, i.builder ?? "")) return false;
  if (!any(f.tester, i.last_test?.tester ?? "")) return false;
  if (f.result && (f.result === "none" ? !!i.last_test : i.last_test?.result !== f.result)) return false;
  if (f.low === "1" && !i.below_expected) return false;
  if (f.agent === "1" && !i.bot_path) return false;
  if (f.agent === "0" && i.bot_path) return false;
  return true;
}

/** The choices of a people filter from the ideas shown, with how many ideas each has. */
export function peopleChoices(list: Idea[], get: (i: Idea) => string | null | undefined) {
  const c = new Map<string, number>();
  for (const i of list) { const v = get(i); if (v) c.set(v, (c.get(v) ?? 0) + 1); }
  return [...c.entries()].sort((a, b) => a[0].localeCompare(b[0])).map(([v, n]) => ({ value: v, label: withWho(v.includes(":") ? v : "user:" + v) + " (" + n + ")" }));
}
