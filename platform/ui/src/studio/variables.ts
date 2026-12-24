import type { Flow, FlowStep, FlowVariable, RunEvent } from "../api/client";
import { allSteps } from "./flowEdit";

/**
 * Variables, as pure functions: their types and colours, how they are used (input, output, both, inside), which
 * variable fits which field or result, renaming everywhere, and the values a run left. The rules Classic Studio
 * used, so the same choices are offered as before.
 */

export const TYPES = ["String", "Number", "Boolean", "DateTime", "Time", "TimeSpan", "List", "Dictionary", "Table", "Record", "File", "Image", "Binary",
  "Window", "UIElement", "Credential", "Any"] as const;

/** A colour (white letters at 4.5:1 or more) and a plain description for each type. */
/** Each type's colour and the word on its badge (14 Nov usability round, item 8: words, not abbreviations). */
export const TYPE_STYLE: Record<string, { color: string; short: string; hint: string }> = {
  String: { color: "#1d4ed8", short: "Text", hint: "Text" }, Number: { color: "#047857", short: "Number", hint: "Whole or decimal number" },
  Boolean: { color: "#6d28d9", short: "Yes/No", hint: "True or false" }, DateTime: { color: "#a14d05", short: "Date", hint: "Date and time" },
  List: { color: "#0e7490", short: "List", hint: "Ordered items" }, Dictionary: { color: "#be185d", short: "Dictionary", hint: "Named keys and values" },
  Table: { color: "#15803d", short: "Table", hint: "Rows and columns" }, Record: { color: "#7e22ce", short: "Record", hint: "One row of named values" },
  File: { color: "#475569", short: "File", hint: "File or folder path" }, Window: { color: "#c2410c", short: "Window", hint: "An application window" },
  UIElement: { color: "#9a3412", short: "Element", hint: "An element on screen or in a web page" }, Credential: { color: "#b91c1c", short: "Secret", hint: "Secret from the vault" },
  Any: { color: "#475569", short: "Any", hint: "Any kind of value" },
  Time: { color: "#0f766e", short: "Time", hint: "Time of day, e.g. 14:30:05" }, TimeSpan: { color: "#9d174d", short: "Duration", hint: "Length of time, e.g. 2h 15m" },
  Image: { color: "#4338ca", short: "Image", hint: "A picture held in memory" }, Binary: { color: "#334155", short: "Bytes", hint: "Bytes held in memory, e.g. a file's contents" },
};

/** A type as its badge says it: Text for String, Yes/No for Boolean, Secret for Credential. */
export const typeWord = (type: string) => TYPE_STYLE[type]?.short ?? type;

/** "14:30" or "2:30 PM" as 14:30:00; undefined when the text is not a time of day. */
export function parseTime(text: string): string | undefined {
  const t = text.trim();
  let m = /^(\d{1,2}):(\d{2})(?::(\d{2}))?$/.exec(t);
  let h: number, min: number, s: number;
  if (m) { h = +m[1]; min = +m[2]; s = +(m[3] ?? 0); }
  else {
    m = /^(\d{1,2})(?::(\d{2}))?(?::(\d{2}))?\s*([ap])\.?\s*m\.?$/i.exec(t);
    if (!m || +m[1] < 1 || +m[1] > 12) return undefined;
    h = (+m[1] % 12) + (m[4].toLowerCase() === "p" ? 12 : 0); min = +(m[2] ?? 0); s = +(m[3] ?? 0);
  }
  if (h > 23 || min > 59 || s > 59) return undefined;
  const two = (n: number) => String(n).padStart(2, "0");
  return two(h) + ":" + two(min) + ":" + two(s);
}

const SPAN_UNITS: Record<string, number> = { w: 604800, wk: 604800, wks: 604800, week: 604800, weeks: 604800, d: 86400, day: 86400, days: 86400,
  h: 3600, hr: 3600, hrs: 3600, hour: 3600, hours: 3600, m: 60, min: 60, mins: 60, minute: 60, minutes: 60,
  s: 1, sec: 1, secs: 1, second: 1, seconds: 1, ms: 0.001, millisecond: 0.001, milliseconds: 0.001 };

/** Seconds as ISO 8601, the way the runner writes a TimeSpan: PT2H15M, PT0S, -PT30M. */
export function isoSpan(seconds: number): string {
  if (seconds < 0) return "-" + isoSpan(-seconds);
  const h = Math.floor(seconds / 3600), m = Math.floor((seconds % 3600) / 60), s = Math.round((seconds % 60) * 1000) / 1000;
  return seconds === 0 ? "PT0S" : "PT" + (h ? h + "H" : "") + (m ? m + "M" : "") + (s ? s + "S" : "");
}

/** "2h 15m", "1d 3h", "01:30:00", "PT2H15M" or a number of seconds as ISO 8601 (PT2H15M); undefined when it is not a length of time. */
export function parseTimeSpan(text: string): string | undefined {
  let t = text.trim().toLowerCase();
  const neg = t.startsWith("-");
  if (neg || t.startsWith("+")) t = t.slice(1).trim();
  let secs: number | undefined;
  const iso = /^p(?:(\d+(?:\.\d+)?)d)?(?:t(?:(\d+(?:\.\d+)?)h)?(?:(\d+(?:\.\d+)?)m)?(?:(\d+(?:\.\d+)?)s)?)?$/.exec(t);
  const clock = /^(?:(\d+)\.)?(\d+):(\d{1,2})(?::(\d{1,2})(?:\.(\d+))?)?$/.exec(t);
  if (iso && t !== "p" && t !== "pt") secs = +(iso[1] ?? 0) * 86400 + +(iso[2] ?? 0) * 3600 + +(iso[3] ?? 0) * 60 + +(iso[4] ?? 0);
  else if (/^\d+(\.\d+)?$/.test(t)) secs = +t;
  else if (clock) { if (+clock[3] < 60 && +(clock[4] ?? 0) < 60) secs = +(clock[1] ?? 0) * 86400 + +clock[2] * 3600 + +clock[3] * 60 + +(clock[4] ?? 0) + +("0." + (clock[5] ?? "0")); }
  else {
    const rest = t.replace(/,/g, " ").replace(/\band\b/g, " ");
    const parts = [...rest.matchAll(/(\d+(?:\.\d+)?)\s*([a-z]+)/g)];
    let at = 0, total = 0;
    for (const p of parts) {
      if (rest.slice(at, p.index).trim() || !(p[2] in SPAN_UNITS)) return undefined;
      total += +p[1] * SPAN_UNITS[p[2]]; at = p.index! + p[0].length;
    }
    if (parts.length && !rest.slice(at).trim()) secs = total;
  }
  return secs === undefined || !Number.isFinite(secs) ? undefined : isoSpan(neg ? -secs : secs);
}

/** An Image or Binary value in its JSON form ({"$binary": Base64, ...}) as people read it: "Image 640x480", "Binary 1.2 KB". */
export function binarySummary(v: unknown): string | undefined {
  if (!v || typeof v !== "object" || typeof (v as { $binary?: unknown }).$binary !== "string") return undefined;
  const o = v as { $binary: string; width?: number; height?: number };
  if (typeof o.width === "number" && typeof o.height === "number") return "Image " + o.width + "x" + o.height;
  const b64 = o.$binary.replace(/\s+/g, "");
  const n = Math.max(0, Math.floor(b64.length * 3 / 4) - (b64.endsWith("==") ? 2 : b64.endsWith("=") ? 1 : 0));
  return "Binary " + (n < 1024 ? n + (n === 1 ? " byte" : " bytes") : n < 1048576 ? (n / 1024).toFixed(1) + " KB" : (n / 1048576).toFixed(1) + " MB");
}

export type Direction = NonNullable<FlowVariable["direction"]>;
export const isInput = (v: FlowVariable) => v.direction === "input" || v.direction === "in_out";
export const isOutput = (v: FlowVariable) => v.direction === "output" || v.direction === "in_out";
/** The direction for two ticks, Use as input and Use as output (local when neither). */
export const directionOf = (input: boolean, output: boolean): Direction | undefined => input && output ? "in_out" : input ? "input" : output ? "output" : undefined;

export const GROUPS: { dir: Direction; label: string; hint: string }[] = [
  { dir: "input", label: "Inputs", hint: "Given when the agent starts" },
  { dir: "in_out", label: "Inputs and outputs", hint: "Given at the start and returned at the end" },
  { dir: "output", label: "Outputs", hint: "Returned when the agent ends" },
  { dir: "local", label: "Inside the agent", hint: "Working values" },
];

/** Can a variable of type `have` be used where a field expects `want`? Text takes most values (they are written out). */
export function compatible(want: string | undefined, have: string | undefined): boolean {
  if (!want || want === "Any" || !have || have === "Any" || want === have) return true;
  if (want === "String") return ["Number", "Boolean", "DateTime", "File", "Time", "TimeSpan"].includes(have);
  if (want === "File") return have === "String";
  return (want === "Record" && have === "Dictionary") || (want === "Dictionary" && have === "Record");
}

/** Can a variable of type `varType` take a result of type `valueType`? Only the same kind (a Number result, a Number variable). */
export function holdsType(varType: string | undefined, valueType: string | undefined): boolean {
  if (!valueType || valueType === "Any" || !varType || varType === "Any" || varType === valueType) return true;
  const pair = (a: string, b: string) => (varType === a && valueType === b) || (varType === b && valueType === a);
  return pair("Record", "Dictionary") || pair("String", "File");
}

export function guessType(v: unknown): string {
  if (typeof v === "number") return "Number";
  if (typeof v === "boolean") return "Boolean";
  if (Array.isArray(v)) return "List";
  const bin = binarySummary(v);
  if (bin) return bin.startsWith("Image") ? "Image" : "Binary";
  if (v && typeof v === "object") return Array.isArray((v as { columns?: unknown }).columns) ? "Table" : "Dictionary";
  return "String";
}

/** $name and the start of ${name ...}; group 1 keeps the "{" so a rename puts it back. */
const refRegex = (name: string) => new RegExp("\\$(\\{\\s*)?" + name.replace(/[.*+?^${}()|[\]\\]/g, "\\$&") + "(?![A-Za-z0-9_])", "g");
const NAME_ARGS = ["variable", "as", "index"];
/** The rows of Assign several variables, each naming its variable without a $. */
const assignments = (s: FlowStep) => s.action === "core/set_many" && Array.isArray(s.args?.assignments)
  ? (s.args!.assignments as { variable?: unknown }[]).filter((r) => r && typeof r === "object") : [];

/** The conditions of a State machine's transitions. */
const transitionConditions = (s: FlowStep) => (s.states ?? []).flatMap((st) => (st.transitions ?? []).map((t) => t.when));

/** How many times a variable is used: in settings, Else if conditions, Switch case values, transition conditions, outputs, and as a loop's or catch's name. */
export function usageCount(flow: Flow, name: string): number {
  const re = refRegex(name);
  let n = 0;
  for (const s of allSteps(flow)) {
    n += (JSON.stringify([s.args ?? {}, (s.elseIf ?? []).map((b) => b.condition), (s.cases ?? []).map((c) => c.values), transitionConditions(s)]).match(re) ?? []).length;
    n += Object.values(s.out ?? {}).filter((v) => v === name).length;
    n += NAME_ARGS.filter((k) => s.args?.[k] === name).length;
    n += assignments(s).filter((r) => r.variable === name).length;
    n += (s.catch ?? []).filter((c) => c.as === name).length;
  }
  return n + (flow.onError?.as === name ? 1 : 0);   // the error handler's variable
}

/** After a rename, every $old, ${old}, output and loop or catch name in the agent points to the new name. */
export function renameRefs(flow: Flow, oldName: string, newName: string): Flow {
  const f = structuredClone(flow);
  const re = refRegex(oldName);
  const map = (v: unknown): unknown => typeof v === "string" ? v.replace(re, (_m, brace) => "$" + (brace ?? "") + newName)
    : Array.isArray(v) ? v.map(map) : v && typeof v === "object" ? Object.fromEntries(Object.entries(v).map(([k, x]) => [k, map(x)])) : v;
  for (const s of allSteps(f)) {
    if (s.args) { s.args = map(s.args) as Record<string, unknown>; for (const k of NAME_ARGS) if (s.args[k] === oldName) s.args[k] = newName; }
    for (const r of assignments(s)) if (r.variable === oldName) r.variable = newName;
    for (const b of s.elseIf ?? []) b.condition = map(b.condition);
    for (const c of s.cases ?? []) if (c.values) c.values = map(c.values) as unknown[];
    for (const st of s.states ?? []) for (const t of st.transitions ?? []) if (t.when !== undefined) t.when = map(t.when);
    for (const [k, v] of Object.entries(s.out ?? {})) if (v === oldName) s.out![k] = newName;
    for (const c of s.catch ?? []) if (c.as === oldName) c.as = newName;
  }
  if (f.onError?.as === oldName) f.onError.as = newName;
  return f;
}

/** A free variable name from a hint ("Window title" becomes Window_title, then Window_title_2 ...). */
export function uniqueName(flow: Flow, base: string): string {
  const b = (base || "variable").replace(/[^A-Za-z0-9_]+/g, "_").replace(/^([0-9])/, "_$1").slice(0, 56) || "variable";
  const taken = new Set((flow.variables ?? []).map((v) => v.name));
  let n = b, k = 2;
  while (taken.has(n)) n = b + "_" + k++;
  return n;
}

/**
 * Saves a variable from the editor: a new one is added, an existing one replaced, and a renamed one renamed
 * everywhere it is used. Throws a message a person can act on when the name is not allowed.
 */
export function saveVariable(flow: Flow, v: FlowVariable, previousName?: string): Flow {
  if (!/^[A-Za-z_][A-Za-z0-9_]{0,63}$/.test(v.name)) throw new Error("A variable name starts with a letter or _ and has only letters, digits and _.");
  if (v.name !== previousName && (flow.variables ?? []).some((x) => x.name === v.name)) throw new Error("There is already a variable called " + v.name + ".");
  let f = previousName && previousName !== v.name ? renameRefs(flow, previousName, v.name) : structuredClone(flow);
  const clean: FlowVariable = { ...v };
  if (!clean.direction || clean.direction === "local") delete clean.direction;
  if (!isInput(clean)) { delete clean.required; delete clean.enum; }
  if (!clean.required) delete clean.required;
  if (!isOutput(clean)) delete clean.kpi;
  // Phase 2.12: a private variable is never a business figure; a Credential is masked anyway
  if (clean.type === "Credential" || !clean.private) delete clean.private;
  if (clean.private) delete clean.kpi;
  if (!clean.description?.trim()) delete clean.description;
  if (clean.type === "Credential") delete clean.default;
  if (clean.default === undefined) delete clean.default;
  const vars = [...(f.variables ?? [])];
  const i = previousName ? vars.findIndex((x) => x.name === previousName) : -1;
  if (i >= 0) vars[i] = clean; else vars.push(clean);
  f = { ...f, variables: vars };
  return f;
}

/**
 * Phase 2.11: an input or output renamed, which the agents that run this one name in their Run agent steps; null for
 * any other change (a new variable, an inside variable, the same name).
 */
export function renamedIo(before: FlowVariable | undefined, after: FlowVariable): { from: string; to: string } | null {
  if (!before || before.name === after.name || !(isInput(before) || isOutput(before))) return null;
  return { from: before.name, to: after.name };
}

/**
 * Phase 2.11: in a caller, the Run agent steps that run the agent `childId` give its inputs (inputs) and take its
 * outputs (output_map) by its variable names; the old name's key becomes the new one, in the same place. A step that
 * already has the new name is left alone. Gives the changed agent and how many keys changed.
 */
export function renameIoKeys(flow: Flow, childId: string, from: string, to: string): { flow: Flow; keys: number } {
  const f = structuredClone(flow);
  let keys = 0;
  for (const s of allSteps(f)) {
    if (s.action !== "core/run_bot" || s.args?.automation !== childId) continue;
    for (const where of ["inputs", "output_map"]) {
      const m = s.args[where];
      if (!m || typeof m !== "object" || Array.isArray(m) || !(from in m) || to in m) continue;
      s.args[where] = Object.fromEntries(Object.entries(m as Record<string, unknown>).map(([k, v]) => [k === from ? to : k, v]));
      keys++;
    }
  }
  return { flow: keys ? f : flow, keys };
}

/** The last value of each variable in a run, from its variable.set events. */
export function lastValues(events: RunEvent[] | undefined): Map<string, unknown> {
  const last = new Map<string, unknown>();
  for (const e of events ?? []) if (e.type === "variable.set" && e.data && typeof e.data.name === "string") last.set(e.data.name, e.data.value);
  return last;
}

/** What each system value holds, in one line, for the Insert a value list (14 Nov 2026, item C, predefined values). */
export const SYS_HELP: Record<string, string> = {
  date: "Today's date (yyyy-mm-dd)", time: "The time now (hh:mm:ss)", now: "The date and time now", today: "Today at midnight",
  year: "This year", month: "This month (1 to 12)", day: "Today's day of the month", weekday: "Today's day of the week",
  hour: "The hour now (0 to 23)", minute: "The minute now", second: "The second now", millisecond: "The millisecond now",
  day_of_year: "Today's day of the year (1 to 366)", timestamp: "Milliseconds since 1 January 1970 (UTC)",
  os: "The operating system's name", os_version: "The operating system's version", processors: "The number of processors",
  cpu_usage: "Processor use now, in percent", total_ram_mb: "Memory of this computer, in MB", ram_usage_mb: "Memory in use now, in MB",
  user: "The Windows user the agent runs as", user_domain: "That user's domain", machine: "This computer's name",
  home_folder: "That user's home folder", temp_folder: "The folder for temporary files", file_separator: "The character between folder names",
  workspace: "The workspace folder the agent runs in", run_id: "This run's id", bot_id: "This agent's id", bot_name: "This agent's name",
  principal: "Who started the run", newline: "A line break", tab: "A tab character", empty: "An empty text",
};

/**
 * How a variable is written in a field: $name$ (14 Nov 2026, item F). The runner also reads the
 * earlier $name and ${name}; in text only $name$ (or ${name}) is replaced by the value.
 */
export const varRef = (name: string) => "$" + name + "$";

/** A whole field that is one variable, in any form: $name$, $name, ${name}, with .field or [index] parts. */
const WHOLE_REF = /^\$(?:\{\s*)?([A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+|\[[^\]$]+\])*)(?:\s*\}|\$)?$/;

/** Whether a value is one variable and nothing else. */
export const isRef = (v: unknown): v is string => typeof v === "string" && WHOLE_REF.test(v.trim());

/** The name (with any .field or [index]) a reference points to, in any form; "" when it is not one. */
export const refName = (v: unknown): string => (typeof v === "string" ? WHOLE_REF.exec(v.trim())?.[1] ?? "" : "");

/**
 * The agent with its references written $name$ (item F, when it is saved): a whole field $name or ${name} becomes
 * $name$, and so do $name and ${name} inside a calculation ({"expr": ...}). Text with $name inside it is left as it
 * is: the runner never replaced that, and scripts and code fields keep their own $ words.
 */
export function upgradeRefs(flow: Flow): Flow {
  const EXPR_REF = /\$\{?\s*([A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+|\[[^\]$]+\])*)(\s*\})?(?![A-Za-z0-9_.\[$])/g;
  const fix = (v: unknown): unknown => {
    if (typeof v === "string") { const t = v.trim(); return WHOLE_REF.test(t) && !t.endsWith("$") ? varRef(refName(t)) : v; }
    if (Array.isArray(v)) return v.map(fix);
    if (v && typeof v === "object") {
      const o = v as Record<string, unknown>;
      if (Object.keys(o).length === 1 && "literal" in o) return v;
      if (Object.keys(o).length === 1 && typeof o.expr === "string") return { expr: o.expr.replace(EXPR_REF, (m, p, brace) => (m.startsWith("${") && !brace ? m : varRef(p))) };
      return Object.fromEntries(Object.entries(o).map(([k, x]) => [k, fix(x)]));
    }
    return v;
  };
  // every setting of every step, nested blocks and subflows too; a step's note is the builder's own words
  const steps = (list: FlowStep[]) => list.map((st) => {
    const { note, ...rest } = st;
    const out = fix(rest) as FlowStep;
    return note === undefined ? out : { ...out, note };
  });
  return { ...flow, steps: steps(flow.steps ?? []), ...(flow.subflows ? { subflows: flow.subflows.map((sf) => ({ ...sf, steps: steps(sf.steps ?? []) })) } : {}) };
}
