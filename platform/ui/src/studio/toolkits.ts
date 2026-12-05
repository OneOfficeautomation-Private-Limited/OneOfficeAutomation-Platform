import type { IconName } from "../components";
import type { Flow, FlowStep, PackageManifest } from "../api/client";
import { innerLists, stateLists, type Part } from "./flowEdit";
import { binarySummary, varRef } from "./variables";

/** Colour and icon of a toolkit, so steps and the action library share one mark per toolkit (approved look). */
export type Mark = { color: string; icon: IconName };

// Families of toolkits, matched on the toolkit id (ooa.excel, ooa.microsoft365 ...). Every colour carries white
// icons at 3:1 or more. The first match wins, so the specific families come before the broad ones.
const BY_TOOLKIT: [RegExp, Mark][] = [
  [/excel|csv/, { color: "#1d7a46", icon: "grid" }],
  [/outlook|email|microsoft365|exchange|slack/, { color: "#0f6cbd", icon: "mail" }],
  [/ai_agent|ai_skills|genai|knowledge|web_agent|insights/, { color: "#7c3aed", icon: "spark" }],
  [/pdf|ocr|word|powerpoint|docusign|image/, { color: "#6d28d9", icon: "doc" }],
  [/browser|rest|soap|connector|network|kafka/, { color: "#c2410c", icon: "globe" }],
  [/workload|triggerloop/, { color: "#4338ca", icon: "queue" }],
  [/database|snowflake|databricks/, { color: "#334155", icon: "db" }],
  [/sap|terminal|java_apps|desktop|window|application|dll|services|printer|sound|system|credential_manager/, { color: "#475569", icon: "desk" }],
  [/forms|interrupts/, { color: "#0f766e", icon: "person" }],
  [/asana|jira|zendesk|servicenow|salesforce|workday|github|azure_devops|google|okta|active_directory|aws_ec2|azure_vm|aws_ai|azure_ai|google_ai/, { color: "#0e7490", icon: "process" }],
  [/file|folder|box|file_transfer|log|pgp|crypto/, { color: "#a16207", icon: "folder" }],
  [/datatable|dictionary|list|json|xml|string|number|boolean|datetime|currency|fuzzy|global_values|run_context/, { color: "#1e40af", icon: "code" }],
];

// the catalogue's names (command review C11): the same name before and after the catalogue loads
const CORE: Record<string, { name: string; mark: Mark }> = {
  "core/if": { name: "If", mark: { color: "#b45309", icon: "branch" } },
  "core/switch": { name: "Switch", mark: { color: "#b45309", icon: "branch" } },
  "core/state_machine": { name: "State machine", mark: { color: "#b45309", icon: "process" } },
  "core/loop": { name: "Loop", mark: { color: "#0e7490", icon: "loop" } },
  "core/try": { name: "Try", mark: { color: "#b91c1c", icon: "bug" } },
  "core/parallel": { name: "Parallel", mark: { color: "#0e7490", icon: "process" } },
  "core/step": { name: "Step", mark: { color: "#334155", icon: "folder" } },
  "core/run_bot": { name: "Run Agent", mark: { color: "#2f6fde", icon: "play" } },
  "core/set": { name: "Assign variable", mark: { color: "#334155", icon: "code" } },
  "core/set_many": { name: "Assign several variables", mark: { color: "#334155", icon: "code" } },
  "core/log": { name: "Log message", mark: { color: "#334155", icon: "doc" } },
  "core/comment": { name: "Comment", mark: { color: "#475569", icon: "doc" } },
  "core/delay": { name: "Delay", mark: { color: "#475569", icon: "pulse" } },
  "core/wait_until": { name: "Wait for condition", mark: { color: "#475569", icon: "pulse" } },
  "core/throw": { name: "Throw error", mark: { color: "#b91c1c", icon: "bug" } },
  "core/break": { name: "Exit loop", mark: { color: "#0e7490", icon: "loop" } },
  "core/continue": { name: "Continue loop", mark: { color: "#0e7490", icon: "loop" } },
  "core/run_subflow": { name: "Run subflow", mark: { color: "#2f6fde", icon: "play" } },
  "core/exit_subflow": { name: "Exit subflow", mark: { color: "#2f6fde", icon: "up" } },
  "core/label": { name: "Label", mark: { color: "#b45309", icon: "star" } },
  "core/goto": { name: "Go to", mark: { color: "#b45309", icon: "branch" } },
};

const OTHER: Mark = { color: "#334155", icon: "code" };

/**
 * One colour and one symbol per toolkit (command observations, 16 Nov 2026; option A on the design canvas): Aa for
 * text, 123 for numbers, a switch for Yes/No, a calendar for dates and so on. Toolkits of one family keep related
 * colours (Excel and CSV green, Office documents in their own colours, cloud apps teal). Every colour carries a white
 * symbol at 4.9:1 or more. Toolkits not listed here fall back to their family (BY_TOOLKIT).
 */
const OWN: Record<string, Mark> = {
  "ooa.string": { color: "#1d4ed8", icon: "textAa" },
  "ooa.number": { color: "#0369a1", icon: "text123" },
  "ooa.boolean": { color: "#0f766e", icon: "toggle" },
  "ooa.convert": { color: "#be185d", icon: "arrows" },
  "ooa.datetime": { color: "#b45309", icon: "calendar" },
  "ooa.list": { color: "#4338ca", icon: "list" },
  "ooa.dictionary": { color: "#6d28d9", icon: "keyValue" },
  "ooa.datatable": { color: "#15803d", icon: "table" },
  "ooa.json": { color: "#a21caf", icon: "textBraces" },
  "ooa.xml": { color: "#9a3412", icon: "textTag" },
  "ooa.csv": { color: "#166534", icon: "textCsv" },
  "ooa.excel": { color: "#1d7a46", icon: "sheet" },
  "ooa.excel_desktop": { color: "#1d7a46", icon: "sheet" },
  "ooa.word": { color: "#1e4fb4", icon: "wordDoc" },
  "ooa.powerpoint": { color: "#c2410c", icon: "slides" },
  "ooa.powerpoint_desktop": { color: "#c2410c", icon: "slides" },
  "ooa.pdf": { color: "#b91c1c", icon: "pdfDoc" },
  "ooa.email": { color: "#0f6cbd", icon: "mail" },
  "ooa.outlook_desktop": { color: "#0f6cbd", icon: "mail" },
  "ooa.exchange": { color: "#0f6cbd", icon: "mail" },
  "ooa.browser": { color: "#c2410c", icon: "globe" },
  "ooa.rest": { color: "#9a3412", icon: "arrows" },
  "ooa.soap": { color: "#9a3412", icon: "arrows" },
  "ooa.database": { color: "#334155", icon: "db" },
  "ooa.file": { color: "#a16207", icon: "doc" },
  "ooa.folder": { color: "#a16207", icon: "folder" },
  "ooa.crypto": { color: "#7c2d12", icon: "key" },
  "ooa.pgp": { color: "#7c2d12", icon: "key" },
  "ooa.vault": { color: "#7c2d12", icon: "lock" },
  "ooa.credential_manager": { color: "#7c2d12", icon: "lock" },
  "ooa.genai": { color: "#7c3aed", icon: "stars" },
  "ooa.ocr": { color: "#5b21b6", icon: "scan" },
  "ooa.image": { color: "#5b21b6", icon: "image" },
  "ooa.window": { color: "#475569", icon: "window" },
  "ooa.desktop": { color: "#3f3f46", icon: "keyboard" },
  "ooa.application": { color: "#475569", icon: "window" },
  "ooa.script": { color: "#1f2937", icon: "terminal" },
  "ooa.services": { color: "#4b5563", icon: "gear" },
  "ooa.system": { color: "#4b5563", icon: "machine" },
  "ooa.sound": { color: "#57534e", icon: "sound" },
  "ooa.log": { color: "#57534e", icon: "doc" },
  "ooa.fuzzy": { color: "#0369a1", icon: "target" },
  "ooa.currency": { color: "#0369a1", icon: "calc" },
  "ooa.global_values": { color: "#334155", icon: "keyValue" },
  "ooa.run_context": { color: "#334155", icon: "pulse" },
  "ooa.network": { color: "#c2410c", icon: "globe" },
  "ooa.terminal": { color: "#1f2937", icon: "terminal" },
};

export function toolkitMark(toolkitId: string): Mark {
  const id = toolkitId.toLowerCase();
  if (OWN[id]) return OWN[id];
  // business and cloud apps share the cloud symbol in teal; the families below keep their own symbols
  if (/^ooa\.(asana|jira|zendesk|servicenow|salesforce|workday|github|azure_devops|google|okta|box|docusign|slack|microsoft365|aws_ec2|azure_vm|snowflake|databricks|kafka)$/.test(id))
    return { color: "#0e7490", icon: "cloud" };
  return BY_TOOLKIT.find(([re]) => re.test(id))?.[1] ?? OTHER;
}

/** Display name and mark of a step's action: core blocks by name, toolkit actions from the toolkit catalogue. */
export function describeAction(action: string, packages: PackageManifest[]): { name: string; toolkit: string; mark: Mark; description?: string } {
  const [toolkitId, actionId] = action.split("/");
  const pkg = packages.find((p) => p.id === toolkitId);
  const a = pkg?.actions.find((x) => x.id === actionId);
  // the catalogue's name, as the action library shows it; ours only when the catalogue has not loaded
  const core = CORE[action];
  // the catalogue's one-line description, shown under the name in the step's panel (usage review item 24)
  const description = a?.description?.trim() || undefined;
  if (core) return { name: a?.name ?? core.name, toolkit: "Flow", mark: core.mark, description };
  return { name: a?.name ?? (actionId ?? action).replace(/_/g, " "), toolkit: pkg?.name ?? toolkitId, mark: toolkitMark(toolkitId), description };
}

/** Every action a list of steps uses, blocks included. */
export function actionsUsed(steps: FlowStep[] | undefined, out = new Set<string>()): Set<string> {
  for (const s of steps ?? []) {
    out.add(s.action);
    actionsUsed(s.children, out); actionsUsed(s.else, out); actionsUsed(s.finally, out); actionsUsed(s.default, out);
    for (const b of [...(s.elseIf ?? []), ...(s.catch ?? []), ...(s.cases ?? []), ...(s.handlers ?? [])]) actionsUsed(b.children, out);
    for (const l of stateLists(s)) actionsUsed(l, out);
  }
  return out;
}

/** True when every action the steps use is installed (a blueprint whose toolkit is missing is not offered). */
export function allInstalled(steps: FlowStep[], packages: PackageManifest[]): boolean {
  return [...actionsUsed(steps)].every((a) => { const [p, id] = a.split("/"); return packages.some((x) => x.id === p && x.actions.some((y) => y.id === id)); });
}

/**
 * One line of the steps view: a step (a folded block says how many steps it hides), or the heading of a block's
 * other part (Else if, Else, Catch, Finally), which can be selected and dropped on.
 */
export type StepRow = { kind: "step"; n: number; depth: number; step: FlowStep; folded: boolean; hidden: number }
  | { kind: "section"; depth: number; label: string; stepId: string; part: Part }
  /** Phase 2.2: the thin closing row of a block ("End If"); not a step, n is the block's line. */
  | { kind: "end"; depth: number; label: string; stepId: string; n: number };

/**
 * What stepRows draws besides the steps (Phase 2.2): ends adds an End row after each If, Loop, While, Try and Switch;
 * showElse lists the Ifs whose Else is drawn though it has no steps (an empty Else is not drawn otherwise).
 */
export type RowOptions = { ends?: boolean; showElse?: ReadonlySet<string> };

/** The closing row's words for a block that has one: "End If", "End Loop", "End While", "End Try", "End Switch". */
export function endLabel(step: FlowStep): string | undefined {
  if (step.action === "core/if") return "End If";
  if (step.action === "core/loop") return step.args?.iterator === "while" ? "End While" : "End Loop";
  if (step.action === "core/try") return "End Try";
  if (step.action === "core/switch") return "End Switch";
  return undefined;
}

/**
 * A handler's heading (G1): Watch for interruptions "Pop-up: when Window exists", a trigger loop "Invoices: each event of
 * Each new file in folder". Packages give the trigger's own name when installed.
 */
export function handlerText(step: FlowStep, k: number, packages: PackageManifest[] = []): string {
  const h = step.handlers?.[k];
  if (!h) return "Handler";
  const name = h.name?.trim() ? h.name.trim() + ": " : "";
  const off = h.disabled ? " (off)" : "";
  if (step.action === "core/loop") {
    const [pid, id] = (h.trigger ?? "").split("/");
    const it = packages.find((p) => p.id === pid)?.iterators?.find((x) => x.id === id);
    return name + (h.trigger ? "each event of " + (it?.name ?? h.trigger) : "choose a trigger") + off;
  }
  return name + (h.when === undefined ? "when… (choose the condition)" : "when " + conditionText(h.when, packages)) + off;
}

const countSteps = (s: FlowStep): number => innerLists(s).reduce((n, l) => n + l.reduce((m, x) => m + 1 + countSteps(x), 0), 0);

/** Flattens the steps for the numbered view, in the order they run. Line numbers count the steps of folded blocks too. */
export function stepRows(steps: FlowStep[], folded: Set<string> = new Set(), first = 0, packages: PackageManifest[] = [], opts: RowOptions = {}): StepRow[] {
  const rows: StepRow[] = [];
  let n = first;
  const walk = (list: FlowStep[] | undefined, depth: number) => {
    for (const s of list ?? []) {
      const fold = folded.has(s.id) && innerLists(s).length > 0;
      const hidden = fold ? countSteps(s) : 0;
      const line = ++n;
      rows.push({ kind: "step", n: line, depth, step: s, folded: fold, hidden });
      if (fold) { n += hidden; continue; }
      walk(s.children, depth + 1);
      const sec = (label: string, part: Part, inner: FlowStep[] | undefined) => { rows.push({ kind: "section", depth: depth + 1, label, stepId: s.id, part }); walk(inner, depth + 1); };
      (s.handlers ?? []).forEach((h, k) => sec(handlerText(s, k, packages), `handlers:${k}`, h.children));
      (s.elseIf ?? []).forEach((b, k) => sec("Else if " + conditionText(b.condition), `elseIf:${k}`, b.children));
      if (s.else?.length || (s.else && opts.showElse?.has(s.id))) sec("Else", "else", s.else);   // an empty Else is not drawn (Phase 2.2)
      (s.catch ?? []).forEach((c, k) => sec(c.codes?.length ? "Catch " + c.codes.join(", ") : "Catch (any error)", `catch:${k}`, c.children));
      if (s.finally) sec("Finally (always)", "finally", s.finally);
      (s.cases ?? []).forEach((c, k) => sec(caseText(c.values, s.args?.match), `cases:${k}`, c.children));
      if (s.default) sec("Default (no case matched)", "default", s.default);
      // a State machine: a heading per state with its entry steps, then one per transition with the steps run on the way
      (s.states ?? []).forEach((st, k) => {
        sec(stateText(s, k), `entry:${k}`, st.entry);
        (st.transitions ?? []).forEach((t, j) => {
          rows.push({ kind: "section", depth: depth + 2, label: transitionText(st.transitions!, j), stepId: s.id, part: `trans:${k}:${j}` });
          walk(t.steps, depth + 2);
        });
      });
      const end = opts.ends ? endLabel(s) : undefined;
      if (end) rows.push({ kind: "end", depth, label: end, stepId: s.id, n: line });
    }
  };
  walk(steps, 0);
  return rows;
}

/**
 * The rows of the whole agent: its steps, then its error handler's (On error), numbered on from the last line as the
 * runner numbers them; handlerFrom is where the handler's rows start.
 */
export function agentRows(flow: Flow, folded: Set<string> = new Set(), packages: PackageManifest[] = [], opts: RowOptions = {}): { rows: StepRow[]; handlerFrom: number } {
  const main = stepRows(flow.steps, folded, 0, packages, opts);
  if (!flow.onError) return { rows: main, handlerFrom: main.length };
  const lines = flow.steps.reduce((n, s) => n + 1 + countSteps(s), 0);
  return { rows: [...main, ...stepRows(flow.onError.steps ?? [], folded, lines, packages, opts)], handlerFrom: main.length };
}

// Comparisons in words, as Classic Studio wrote them, so a step reads the same as before.
export const OPS: Record<string, string> = {
  eq: "equals", ne: "does not equal", gt: "is greater than", ge: "is greater than or equal to", lt: "is less than", le: "is less than or equal to",
  contains: "contains", notContains: "does not contain", startsWith: "starts with", notStartsWith: "does not start with", endsWith: "ends with",
  notEndsWith: "does not end with", matches: "matches pattern", notMatches: "does not match pattern", empty: "is empty", notEmpty: "is not empty",
  in: "is one of", notIn: "is not one of", between: "is between", notBetween: "is not between",
};

type Obj = Record<string, unknown>;
const isObj = (v: unknown): v is Obj => typeof v === "object" && v !== null && !Array.isArray(v);

/** A value as a person reads it: expressions as their text, lists joined, credentials by name, other objects shortened. */
export function plainValue(v: unknown, max = 60): string {
  let t: string;
  if (v === undefined || v === null) t = "";
  else if (typeof v === "string") t = v;
  else if (typeof v === "number" || typeof v === "boolean") t = String(v);
  else if (Array.isArray(v)) t = v.map((x) => plainValue(x, max)).join(", ");
  else if (isObj(v) && typeof v.expr === "string") t = v.expr.replace(/^toString\((.*)\)$/s, "$1");
  else if (isObj(v) && (v.source === "credential" || v.credential)) t = "credential " + String(v.name ?? v.credential ?? "");
  else if (isObj(v) && v.source === "variable" && typeof v.variable === "string") t = v.variable;
  else if (binarySummary(v)) t = binarySummary(v)!;   // an Image or Binary value: its size, never its bytes
  else { const keys = Object.keys(v as Obj); t = keys.length ? "{" + keys.slice(0, 3).join(", ") + (keys.length > 3 ? ", …" : "") + "}" : "{}"; }
  return t.length > max ? t.slice(0, max - 1) + "…" : t;
}

const quoteIfText = (v: unknown) => typeof v === "string" && !v.startsWith("$") && !/^-?\d/.test(v) ? "“" + v + "”" : plainValue(v);

/** A condition as a sentence: "$total is greater than 1000", "Element exists (#next)", joined with and/or. */
export function conditionText(c: unknown, packages: PackageManifest[] = []): string {
  if (c === undefined || c === null || c === "") return "(no condition)";
  if (typeof c === "string") return c;
  if (!isObj(c)) return plainValue(c);
  if (typeof c.expr === "string") return c.expr;
  if (Array.isArray(c.all)) return c.all.map((x) => conditionText(x, packages)).join(" and ");
  if (Array.isArray(c.any)) return c.any.map((x) => conditionText(x, packages)).join(" or ");
  // a toolkit condition turned round reads as the builder shows it: "File exists (…) is not true"
  if (isObj(c.not) && typeof c.not.condition === "string") return conditionText(c.not, packages) + " is not true";
  if (c.not !== undefined) return "not (" + conditionText(c.not, packages) + ")";
  if (typeof c.condition === "string") {
    const [pid, cid] = c.condition.split("/");
    const name = packages.find((p) => p.id === pid)?.conditions?.find((x) => x.id === cid)?.name ?? c.condition;
    const args = Object.values(isObj(c.args) ? c.args : {}).filter((v) => v !== undefined && v !== "").map((v) => plainValue(v, 40));
    return name + (args.length ? " (" + args.join(", ") + ")" : "");
  }
  if (typeof c.op === "string") {
    if (c.op === "eq" && typeof c.right === "boolean") return plainValue(c.left) + " is " + c.right;
    return plainValue(c.left) + " " + (OPS[c.op] ?? c.op) + (c.right !== undefined ? " " + quoteIfText(c.right) : "");
  }
  return plainValue(c);
}

// How a Switch compares, in words for its case headings.
const MATCH_WORDS: Record<string, string> = { contains: "contains", starts_with: "starts with", ends_with: "ends with", regex: "matches" };

/** A Switch case's heading: "Case “a”, “b”", "Case contains “x”", "Case when $n > 5"; "Case (no values)" until it has one. */
export function caseText(values: unknown[] | undefined, match: unknown, packages: PackageManifest[] = []): string {
  if (!values?.length) return "Case (no values)";
  if (match === "expression") return "Case when " + values.map((v) => conditionText(v, packages)).join(" or ");
  const words = typeof match === "string" ? MATCH_WORDS[match] : undefined;
  return "Case " + (words ? words + " " : "") + values.map(quoteIfText).join(", ");
}

/** The state a State machine starts in: the one its initial setting names, or the first. */
export function startState(step: FlowStep): string | undefined {
  const named = typeof step.args?.initial === "string" ? step.args.initial.trim() : "";
  return named || step.states?.[0]?.name;
}

/** A state's heading: "State Waiting (start)", "State Paid (final)". */
export function stateText(step: FlowStep, k: number): string {
  const st = step.states?.[k];
  if (!st) return "State";
  const marks = [st.name === startState(step) ? "start" : "", st.final ? "final" : ""].filter(Boolean);
  return "State " + (st.name || "(no name)") + (marks.length ? " (" + marks.join(", ") + ")" : "");
}

/** A transition's heading: "→ Approved when $amount <= 1000", "→ Rejected otherwise", "→ Paid (always)". */
export function transitionText(ts: { to?: string; when?: unknown }[], j: number, packages: PackageManifest[] = []): string {
  const t = ts[j];
  const to = "→ " + (t?.to || "(no state)");
  if (t?.when !== undefined) return to + " when " + conditionText(t.when, packages);
  return to + (j === 0 ? " (always)" : " otherwise");
}

/**
 * One part of a step's summary (Phase 2.2): an input by its name and value ("path", "$workbook"), a sentence with no name
 * (a condition, a loop, the step's note), or where the outputs are kept (out, "→ $count").
 */
export type SummaryPart = { name?: string; value: string; out?: boolean };

/** A short, readable summary of a step's settings: conditions as sentences, then the first values, then the outputs. */
export function summarize(step: FlowStep, packages: PackageManifest[] = []): string {
  return summaryParts(step, packages).map((p) => p.name ? p.name + ": " + p.value : p.value).join(" · ");
}

/** The summary in parts, for the step cards' pills; summarize() joins the same parts into the text form. */
export function summaryParts(step: FlowStep, packages: PackageManifest[] = []): SummaryPart[] {
  if (step.note) return [{ value: step.note }];
  if (step.action === "core/state_machine") {
    const n = step.states?.length ?? 0;
    return [{ value: n + (n === 1 ? " state" : " states") + (n ? ", starts in " + startState(step) : "") }];
  }
  // a loop over a toolkit's loop type says it in words: "Each file in folder (C:/In) → $file" (C2)
  if (step.action === "core/loop" && typeof step.args?.iterator === "string" && step.args.iterator.includes("/")) {
    const [pid, iid] = step.args.iterator.split("/");
    const name = packages.find((p) => p.id === pid)?.iterators?.find((x) => x.id === iid)?.name ?? step.args.iterator;
    const args = Object.values(isObj(step.args.iterator_args) ? step.args.iterator_args : {}).filter((v) => v !== undefined && v !== "").map((v) => plainValue(v, 40));
    return [{ value: name + (args.length ? " (" + args.join(", ") + ")" : "") + (typeof step.args.as === "string" && step.args.as ? " → $" + step.args.as : "") }];
  }
  if (step.action === "core/set_many" && Array.isArray(step.args?.assignments))
    return (step.args!.assignments as { variable?: string; value?: unknown }[]).map((r) => ({ value: varRef((r.variable ?? "?")) + " = " + plainValue(r.value) }));
  const parts: SummaryPart[] = Object.entries(step.args ?? {}).filter(([, v]) => v !== "" && v != null).slice(0, 3)
    .map(([k, v]) => k === "condition" ? { value: conditionText(v, packages) } : { name: k.replace(/_/g, " "), value: plainValue(v) });
  const out = Object.values(step.out ?? {});
  if (out.length) parts.push({ value: "→ $" + out.join(", $"), out: true });
  return parts;
}
