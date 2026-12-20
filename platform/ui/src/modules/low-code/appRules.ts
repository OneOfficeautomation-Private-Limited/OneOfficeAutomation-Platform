import type { AppComponent } from "./consoleApi";

/**
 * A field's own checks and conditions in the browser (upgrade A9), with the rules of the server's FieldRules.java:
 * required, min and max (numbers, amounts, dates), length, a pattern with its own message, and "show only when" /
 * "required when" conditions ({field, op, value}; op =, !=, empty, not_empty). They help the person as they type;
 * the server checks everything again when a button is pressed.
 */
export type Condition = { field: string; op?: "=" | "!=" | "empty" | "not_empty"; value?: string };
export type Values = Record<string, string | boolean | string[]>;

const text = (v: unknown) => v == null ? "" : String(v).trim();
export const isEmpty = (v: unknown) => v == null || v === false || (Array.isArray(v) ? v.length === 0 : text(v) === "");

/** Whether a condition holds for the values; no condition always holds. */
export function holds(cond: Condition | undefined | null, values: Values): boolean {
  if (!cond || !cond.field) return true;
  const have = values[cond.field];
  const want = text(cond.value);
  switch (cond.op ?? "=") {
    case "empty": return isEmpty(have);
    case "not_empty": return !isEmpty(have);
    case "!=": return text(have).toLowerCase() !== want.toLowerCase();
    default: return text(have).toLowerCase() === want.toLowerCase();
  }
}

/** Types whose value people type (not hidden, read-only or calculated). */
export const typed = (c: AppComponent) => !["hidden", "readonly", "calculated"].includes(c.type ?? "text");
export const shown = (c: AppComponent, values: Values) => holds(c.show_when, values);
export const required = (c: AppComponent, values: Values) => !!c.required || (!!c.required_when && holds(c.required_when, values));

/** What is wrong with a field's value in words ("is at least 1"), or null. needed: whether a button uses the field. */
export function problem(c: AppComponent, values: Values, needed = true): string | null {
  if (c.kind !== "input" || !typed(c) || !shown(c, values)) return null;
  const v = values[c.name ?? ""];
  if (isEmpty(v)) return needed && required(c, values) ? "is required" : null;
  if (Array.isArray(v) || typeof v === "boolean") return null;
  const s = text(v);
  const t = c.type ?? "text";
  if (t === "number" || t === "currency") {
    const n = Number(s);
    if (s === "" || Number.isNaN(n)) return "is a number";
    if (num(c.min) !== null && n < num(c.min)!) return "is at least " + c.min;
    if (num(c.max) !== null && n > num(c.max)!) return "is at most " + c.max;
    return null;
  }
  if (t === "date") {
    if (text(c.min) && s < text(c.min)) return "is on or after " + c.min;
    if (text(c.max) && s > text(c.max)) return "is on or before " + c.max;
    return null;
  }
  if (typeof c.min_length === "number" && s.length < c.min_length) return "has at least " + c.min_length + " characters";
  if (typeof c.max_length === "number" && s.length > c.max_length) return "has at most " + c.max_length + " characters";
  if (c.pattern) {
    let ok = true;
    try { ok = new RegExp("^(?:" + c.pattern + ")$", "u").test(s); } catch { ok = true; }   // a pattern only the server reads: it decides
    if (!ok) return c.pattern_message || "is not in the expected form";
  }
  return null;
}

const num = (o: unknown) => { const t = text(o); if (!t || /^\d{4}-\d{2}-\d{2}$/.test(t)) return null; const n = Number(t); return Number.isNaN(n) ? null : n; };

/** The fields a button uses: those its action names as {field}, and those it waits for. */
export function usedBy(button: AppComponent): Set<string> {
  const out = new Set(button.requires ?? []);
  for (const m of JSON.stringify(button.action ?? {}).matchAll(/\{([A-Za-z][A-Za-z0-9_]*)\}/g)) out.add(m[1]);
  return out;
}

/** The values a page opens with: each field's default, then what the link or embedding site passed in. */
export function startValues(components: AppComponent[], initial: Record<string, string> = {}): Values {
  const out: Values = {};
  for (const c of components) if (c.kind === "input" && typed(c) && c.name && c.default != null && c.default !== "")
    out[c.name] = c.type === "boolean" ? ["true", "yes", "1"].includes(String(c.default).toLowerCase()) : c.type === "multi_choice" ? String(c.default).split(",").map((x) => x.trim()).filter(Boolean) : String(c.default);
  return { ...out, ...initial };
}
