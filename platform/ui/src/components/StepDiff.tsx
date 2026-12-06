import { useMemo, useState } from "react";
import type { ChangeOutline, FlowStep, FlowVariable } from "../api/client";

/**
 * Step-level diff (Phase 2.9): two versions of an agent compared by step id, which stays the same for the life of a
 * step (flow.v1.json). It says which steps were added, removed, moved (another parent or another place) and changed,
 * each changed input with its old and new value, and which variables and agent settings changed. The `ui` block (folded
 * blocks, breakpoints) is how the agent is shown, not what it does, so it is left out.
 */

/** The parts of an agent file the diff reads; the console's and Studio's flow types both fit. */
export type DiffFlow = {
  steps?: FlowStep[]; variables?: FlowVariable[]; subflows?: { name: string; description?: string; steps?: FlowStep[] }[];
  onError?: { steps?: FlowStep[]; [key: string]: unknown }; ui?: unknown; [key: string]: unknown;
};
/** One changed field: an input (args), a result variable (out) or another setting of the step. */
export type FieldChange = { field: string; label: string; before: unknown; after: unknown };
export type DiffStatus = "added" | "removed" | "same";
export type DiffRow =
  | { kind: "section"; key: string; depth: number; label: string; removed?: boolean }
  | { kind: "step"; key: string; depth: number; step: FlowStep; side: "a" | "b"; n: number; status: DiffStatus; moved: string | null; changes: FieldChange[] };
export type NamedChange = { name: string; status: "added" | "removed" | "changed"; changes: FieldChange[] };
export type FlowDiff = {
  rows: DiffRow[]; variables: NamedChange[]; settings: FieldChange[];
  counts: { added: number; removed: number; moved: number; changed: number };
};

type Container = { key: string; label: string; steps: FlowStep[] };
type Place = { step: FlowStep; parent: string; index: number; n: number };

/** Values compared as text with keys in order, so {a,b} and {b,a} are the same. */
const canon = (v: unknown): string => JSON.stringify(v, (_k, x) => x && typeof x === "object" && !Array.isArray(x)
  ? Object.keys(x).sort().reduce<Record<string, unknown>>((o, k) => { o[k] = (x as Record<string, unknown>)[k]; return o; }, {}) : x) ?? "";
const same = (x: unknown, y: unknown) => canon(x) === canon(y);

/** The lists of steps inside a step (a block's parts), each with a key that is the same in both versions. */
function containersOf(s: FlowStep): Container[] {
  const c: Container[] = [];
  if (s.children) c.push({ key: s.id + "/children", label: "", steps: s.children });
  (s.handlers ?? []).forEach((h, k) => c.push({ key: `${s.id}/handlers:${k}`, label: "Handler " + (h.name?.trim() || k + 1), steps: h.children ?? [] }));
  (s.elseIf ?? []).forEach((b, k) => c.push({ key: `${s.id}/elseIf:${k}`, label: "Else if " + (k + 1), steps: b.children ?? [] }));
  if (s.else) c.push({ key: s.id + "/else", label: "Else", steps: s.else });
  (s.catch ?? []).forEach((b, k) => c.push({ key: `${s.id}/catch:${k}`, label: b.codes?.length ? "Catch " + b.codes.join(", ") : "Catch (any error)", steps: b.children ?? [] }));
  if (s.finally) c.push({ key: s.id + "/finally", label: "Finally", steps: s.finally });
  (s.cases ?? []).forEach((b, k) => c.push({ key: `${s.id}/cases:${k}`, label: "Case " + (k + 1), steps: b.children ?? [] }));
  if (s.default) c.push({ key: s.id + "/default", label: "Default", steps: s.default });
  (s.states ?? []).forEach((st) => {
    c.push({ key: `${s.id}/state:${st.name}`, label: "State " + st.name, steps: st.entry ?? [] });
    (st.transitions ?? []).forEach((t, j) => c.push({ key: `${s.id}/state:${st.name}/to:${j}`, label: st.name + " → " + t.to, steps: t.steps ?? [] }));
  });
  return c;
}

/** The top lists of an agent: its steps, its error handler's and each subflow's. */
function rootsOf(f: DiffFlow): Container[] {
  return [{ key: "main", label: "", steps: f.steps ?? [] },
    ...(f.onError ? [{ key: "onError", label: "Error handler", steps: f.onError.steps ?? [] }] : []),
    ...(f.subflows ?? []).map((s) => ({ key: "sub:" + s.name, label: "Subflow " + s.name, steps: s.steps ?? [] }))];
}

/** Every step by id, with its parent list, its place in it and its line number (the main steps and error handler on from 1, each subflow from 1). */
function placesOf(f: DiffFlow): { places: Map<string, Place>; lists: Map<string, string[]> } {
  const places = new Map<string, Place>(), lists = new Map<string, string[]>();
  for (const root of rootsOf(f)) {
    let n = root.key.startsWith("sub:") ? 0 : root.key === "onError" ? count(f.steps ?? []) : 0;
    const walk = (c: Container) => {
      lists.set(c.key, c.steps.map((s) => s.id));
      c.steps.forEach((s, index) => {
        n++;
        if (!places.has(s.id)) places.set(s.id, { step: s, parent: c.key, index, n });
        containersOf(s).forEach(walk);
      });
    };
    walk(root);
  }
  return { places, lists };
}
const count = (list: FlowStep[]): number => list.reduce((k, s) => k + 1 + containersOf(s).reduce((m, c) => m + count(c.steps), 0), 0);

const SETTING_LABEL: Record<string, string> = { action: "Action", disabled: "Disabled", note: "Note", connection: "Saved connection", continueOnError: "Continue on error",
  retry: "Try again", elseIf: "Else if conditions", else: "Has Else", catch: "Catch settings", finally: "Has Finally", cases: "Case values", default: "Has Default",
  handlers: "Handler settings", states: "States and transitions" };

/** A step's own settings, without the steps inside it (those are compared as steps). */
function ownOf(s: FlowStep): Record<string, unknown> {
  const o: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(s)) {
    if (k === "id" || k === "args" || k === "out" || k === "children") continue;
    if (k === "else" || k === "finally" || k === "default") o[k] = true;
    else if (k === "elseIf") o[k] = (v as FlowStep["elseIf"])!.map((b) => b.condition);
    else if (k === "catch") o[k] = (v as NonNullable<FlowStep["catch"]>).map(({ children: _c, ...rest }) => rest);
    else if (k === "cases") o[k] = (v as NonNullable<FlowStep["cases"]>).map((b) => b.values);
    else if (k === "handlers") o[k] = (v as NonNullable<FlowStep["handlers"]>).map(({ children: _c, ...rest }) => rest);
    else if (k === "states") o[k] = (v as NonNullable<FlowStep["states"]>).map((st) => ({ name: st.name, description: st.description, final: st.final,
      transitions: (st.transitions ?? []).map((t) => ({ to: t.to, when: t.when })) }));
    else o[k] = v;
  }
  return o;
}

/** What changed in one step: inputs first (in the newer order), then results, then its other settings. */
export function stepChanges(x: FlowStep, y: FlowStep): FieldChange[] {
  const out: FieldChange[] = [];
  const keys = (p?: Record<string, unknown>, q?: Record<string, unknown>) => [...new Set([...Object.keys(q ?? {}), ...Object.keys(p ?? {})])];
  for (const k of keys(x.args, y.args)) if (!same(x.args?.[k], y.args?.[k])) out.push({ field: "args." + k, label: k.replace(/_/g, " "), before: x.args?.[k], after: y.args?.[k] });
  for (const k of keys(x.out, y.out)) if (!same(x.out?.[k], y.out?.[k])) out.push({ field: "out." + k, label: "Result " + k.replace(/_/g, " ") + " into", before: x.out?.[k], after: y.out?.[k] });
  const ox = ownOf(x), oy = ownOf(y);
  for (const k of keys(ox, oy)) if (!same(ox[k], oy[k])) out.push({ field: k, label: SETTING_LABEL[k] ?? k, before: ox[k], after: oy[k] });
  return out;
}

/** The ids that kept their place among the steps both lists share (longest common subsequence); the rest moved. */
function kept(a: string[], b: string[]): Set<string> {
  const n = a.length, m = b.length;
  const L = Array.from({ length: n + 1 }, () => new Array<number>(m + 1).fill(0));
  for (let i = n - 1; i >= 0; i--) for (let j = m - 1; j >= 0; j--) L[i][j] = a[i] === b[j] ? L[i + 1][j + 1] + 1 : Math.max(L[i + 1][j], L[i][j + 1]);
  const keep = new Set<string>();
  let i = 0, j = 0;
  while (i < n && j < m) { if (a[i] === b[j]) { keep.add(a[i]); i++; j++; } else if (L[i + 1][j] >= L[i][j + 1]) i++; else j++; }
  return keep;
}

const VAR_FIELDS: [keyof FlowVariable | "private", string][] = [["type", "Type"], ["direction", "Direction"], ["default", "Default"], ["required", "Required"],
  ["description", "Description"], ["enum", "Choices"], ["kpi", "KPI"], ["private", "Private"]];
const TOP_LABEL: Record<string, string> = { name: "Name", description: "Description", tags: "Tags", requires: "Needs", errorHandling: "When a step fails",
  agent: "AI agent settings", chat: "Chat settings", files: "Files", version: "Version", kind: "Kind", id: "Agent id" };
const NOT_SETTINGS = new Set(["steps", "variables", "subflows", "onError", "ui", "$schema"]);

/** Compares two versions of an agent: a is the older (or the repository's), b the newer (or the open copy). */
export function diffFlows(a: DiffFlow, b: DiffFlow): FlowDiff {
  const A = placesOf(a), B = placesOf(b);
  // moved: another parent list, or out of order among the steps that stayed in the same list
  const moved = new Map<string, string>();
  const listLabel = (key: string) => {
    if (key === "main") return "the top level";
    if (key === "onError") return "the error handler";
    if (key.startsWith("sub:")) return "subflow " + key.slice(4);
    const owner = A.places.get(key.split("/")[0]);
    const part = owner ? containersOf(owner.step).find((c) => c.key === key)?.label : "";
    return (part ? part + " of " : "inside ") + "line " + (owner?.n ?? "?");
  };
  for (const [key, ids] of B.lists) {
    const before = A.lists.get(key) ?? [];
    const stayed = ids.filter((id) => A.places.get(id)?.parent === key);
    const order = before.filter((id) => stayed.includes(id));
    const keep = kept(order, stayed);
    for (const id of ids) {
      const was = A.places.get(id);
      if (!was) continue;
      if (was.parent !== key) moved.set(id, "Moved from " + listLabel(was.parent));
      else if (!keep.has(id)) moved.set(id, "Moved within its list (was line " + was.n + ")");
    }
  }
  const rows: DiffRow[] = [];
  const counts = { added: 0, removed: 0, moved: moved.size, changed: 0 };
  const removedTree = (c: Container, depth: number) => {
    for (const s of c.steps) if (!B.places.has(s.id)) {
      counts.removed++;
      rows.push({ kind: "step", key: "a:" + s.id, depth, step: s, side: "a", n: A.places.get(s.id)?.n ?? 0, status: "removed", moved: null, changes: [] });
      for (const inner of containersOf(s)) {
        if (inner.label && inner.steps.some((x) => !B.places.has(x.id))) rows.push({ kind: "section", key: "a:" + inner.key, depth: depth + 1, label: inner.label, removed: true });
        removedTree(inner, depth + (inner.label ? 2 : 1));
      }
    }
  };
  /** One list of the newer version, with the steps removed from the same list of the older one put back where they were. */
  const merged = (c: Container, old: Container | undefined, depth: number) => {
    const after = new Map<string, FlowStep[]>(), lead: FlowStep[] = [];
    let anchor: string | null = null;
    for (const s of old?.steps ?? []) {
      if (B.places.has(s.id)) { if (c.steps.some((x) => x.id === s.id)) anchor = s.id; continue; }
      if (anchor) after.set(anchor, [...(after.get(anchor) ?? []), s]); else lead.push(s);
    }
    const putRemoved = (list: FlowStep[]) => { if (list.length) removedTree({ key: c.key, label: "", steps: list }, depth); };
    putRemoved(lead);
    for (const s of c.steps) {
      const was = A.places.get(s.id);
      const changes = was ? stepChanges(was.step, s) : [];
      if (!was) counts.added++; else if (changes.length) counts.changed++;
      rows.push({ kind: "step", key: "b:" + s.id, depth, step: s, side: "b", n: B.places.get(s.id)?.n ?? 0, status: was ? "same" : "added", moved: moved.get(s.id) ?? null, changes });
      const olds = was ? containersOf(was.step) : [];
      const news = containersOf(s);
      for (const inner of news) {
        if (inner.label) rows.push({ kind: "section", key: "b:" + inner.key, depth: depth + 1, label: inner.label });
        merged(inner, olds.find((o) => o.key === inner.key), depth + (inner.label ? 2 : 1));
      }
      // a part the newer version no longer has (an Else taken away): its steps were removed with it
      for (const gone of olds.filter((o) => !news.some((x) => x.key === o.key))) {
        if (!gone.steps.some((x) => !B.places.has(x.id))) continue;
        rows.push({ kind: "section", key: "a:" + gone.key, depth: depth + 1, label: (gone.label || "Steps inside") + " (taken away)", removed: true });
        removedTree(gone, depth + 2);
      }
      putRemoved(after.get(s.id) ?? []);
    }
  };
  const ra = rootsOf(a), rb = rootsOf(b);
  for (const root of rb) {
    if (root.label) rows.push({ kind: "section", key: "b:" + root.key, depth: 0, label: root.label + (ra.some((r) => r.key === root.key) ? "" : " (new)") });
    merged(root, ra.find((r) => r.key === root.key), root.label ? 1 : 0);
  }
  for (const root of ra.filter((r) => !rb.some((x) => x.key === r.key))) {
    rows.push({ kind: "section", key: "a:" + root.key, depth: 0, label: root.label + " (taken away)", removed: true });
    removedTree(root, 1);
  }

  const variables: NamedChange[] = [];
  const va = new Map((a.variables ?? []).map((v) => [v.name, v])), vb = new Map((b.variables ?? []).map((v) => [v.name, v]));
  for (const [name, v] of vb) {
    const w = va.get(name);
    if (!w) { variables.push({ name, status: "added", changes: [] }); continue; }
    const changes = VAR_FIELDS.filter(([k]) => !same((w as Record<string, unknown>)[k], (v as Record<string, unknown>)[k]))
      .map(([k, label]) => ({ field: k, label, before: (w as Record<string, unknown>)[k], after: (v as Record<string, unknown>)[k] }));
    if (changes.length) variables.push({ name, status: "changed", changes });
  }
  for (const name of va.keys()) if (!vb.has(name)) variables.push({ name, status: "removed", changes: [] });

  const settings: FieldChange[] = [];
  for (const k of [...new Set([...Object.keys(a), ...Object.keys(b)])]) {
    if (NOT_SETTINGS.has(k) || same(a[k], b[k])) continue;
    settings.push({ field: k, label: TOP_LABEL[k] ?? k, before: a[k], after: b[k] });
  }
  const ea = a.onError ?? {}, eb = b.onError ?? {};
  for (const k of [...new Set([...Object.keys(ea), ...Object.keys(eb)])])
    if (k !== "steps" && !same(ea[k], eb[k])) settings.push({ field: "onError." + k, label: "Error handler: " + k, before: ea[k], after: eb[k] });
  if (!!a.onError !== !!b.onError) settings.push({ field: "onError", label: "Error handler", before: a.onError ? "on" : "none", after: b.onError ? "on" : "none" });
  for (const s of b.subflows ?? []) {
    const o = (a.subflows ?? []).find((x) => x.name === s.name);
    if (o && !same(o.description, s.description)) settings.push({ field: "subflow." + s.name, label: "Subflow " + s.name + ": description", before: o.description, after: s.description });
  }
  return { rows, variables, settings, counts };
}

/** Rows that changed, with the rows they sit in (so a changed step inside an If shows its If), for "Changes only". */
export function changedOnly(rows: DiffRow[]): DiffRow[] {
  const keep = rows.map((r) => r.kind === "step" ? r.status !== "same" || !!r.moved || r.changes.length > 0 : !!r.removed || /\((new|taken away)\)$/.test(r.label));
  rows.forEach((r, j) => {
    if (!keep[j]) return;
    let d = r.depth;
    for (let k = j - 1; k >= 0 && d > 0; k--) if (rows[k].depth < d) { keep[k] = true; d = rows[k].depth; }
  });
  return rows.filter((_, j) => keep[j]);
}

/** A value as one short line: text as it is, other values as JSON. */
export function valueText(v: unknown, max = 120): string {
  if (v === undefined) return "(none)";
  if (v === null || v === "") return "(empty)";
  let t = typeof v === "string" ? v : typeof v === "object" && v && typeof (v as { expr?: unknown }).expr === "string" ? String((v as { expr: string }).expr) : JSON.stringify(v);
  t = t.replace(/\s+/g, " ");
  return t.length > max ? t.slice(0, max - 1) + "…" : t;
}

/** The one-line summary above the diff: steps, variables and settings, each by what happened to them. */
export function diffSummary(d: FlowDiff): string {
  const words = (pairs: [number, string][]) => pairs.filter(([k]) => k).map(([k, w]) => k + " " + w).join(", ");
  const { added, removed, moved, changed } = d.counts;
  const steps = words([[added, "added"], [removed, "removed"], [moved, "moved"], [changed, "changed"]]);
  const vars = words((["added", "removed", "changed"] as const).map((s) => [d.variables.filter((v) => v.status === s).length, s]));
  if (!steps && !vars && !d.settings.length) return "No differences in steps, variables or settings.";
  return (steps ? "Steps: " + steps : "Steps: no change") + (vars ? " · Variables: " + vars : "") + (d.settings.length ? " · Settings: " + d.settings.length + " changed" : "");
}

/**
 * Phase 4.4: the change in words a model may see, for Suggest in Studio's check-in dialog: each step added, removed,
 * moved or changed by its name and command, a changed step's changed fields by name, and the variables and settings
 * that changed by name. Never a value: no inputs, no conditions, no notes, no defaults.
 */
export function changeOutline(d: FlowDiff, nameOf: (action: string) => string): ChangeOutline {
  const steps: ChangeOutline["steps"] = [];
  for (const r of d.rows) {
    if (r.kind !== "step") continue;
    const change = r.status === "added" ? "added" : r.status === "removed" ? "removed" : r.changes.length ? "changed" : r.moved ? "moved" : null;
    if (!change) continue;
    steps.push({ change, name: nameOf(r.step.action), action: r.step.action, ...(change === "changed" ? { fields: r.changes.map((c) => c.label) } : {}) });
  }
  return { steps, variables: d.variables.map((v) => ({ change: v.status, name: v.name, ...(v.changes.length ? { fields: v.changes.map((c) => c.label) } : {}) })),
    settings: d.settings.map((s) => s.label) };
}

/** A new agent's outline for Suggest ("First version: …"): every step in order by name and command, and its variables by name. */
export function firstOutline(f: DiffFlow, nameOf: (action: string) => string): ChangeOutline {
  const steps: ChangeOutline["steps"] = [];
  const walk = (list: FlowStep[]) => list.forEach((s) => { steps.push({ change: "added", name: nameOf(s.action), action: s.action }); containersOf(s).forEach((c) => walk(c.steps)); });
  rootsOf(f).forEach((r) => walk(r.steps));
  return { steps, variables: (f.variables ?? []).map((v) => ({ change: "added" as const, name: v.name })), settings: [] };
}

const MARK: Record<string, [string, string]> = { added: ["+", "Added"], removed: ["−", "Removed"], moved: ["↕", "Moved"], changed: ["~", "Changed"], same: ["", "Same"] };

/**
 * The diff on screen: counts, a "Changes only" switch, the steps as a tree with colour marks, then the variables and the
 * agent's settings that changed. A step's button opens it (in the editor, or in the version view) when onOpenStep is given.
 */
export function StepDiff({ a, b, nameOf, onOpenStep, openable, labels = ["Before", "After"] }: {
  a: DiffFlow; b: DiffFlow;
  /** The name of an action as people read it ("Open workbook"). */
  nameOf: (action: string) => string;
  /** A step chosen in the diff: its id, and which version it is in (a removed step is only in the older one). */
  onOpenStep?: (id: string, side: "a" | "b") => void;
  /** Which steps can be opened (all, without it). */
  openable?: (id: string, side: "a" | "b") => boolean;
  /** What the two sides are called, older first ("v2", "v3" or "v3", "Your copy"). */
  labels?: [string, string];
}) {
  const d = useMemo(() => diffFlows(a, b), [a, b]);
  const [only, setOnly] = useState(true);
  const rows = only ? changedOnly(d.rows) : d.rows;
  return (
    <div className="sd">
      <div className="sd-head">
        <span className="sd-sum" role="status">{diffSummary(d)}</span>
        <span className="sd-fill" />
        <label className="sd-only"><input type="checkbox" checked={only} onChange={(e) => setOnly(e.target.checked)} /> Changes only</label>
      </div>
      <p className="sd-legend"><span className="sd-k is-added">+ added</span><span className="sd-k is-removed">− removed</span><span className="sd-k is-moved">↕ moved</span>
        <span className="sd-k is-changed">~ changed</span><span className="sd-note">{labels[0]} → {labels[1]}</span></p>
      <ol className="sd-tree" aria-label="Step changes">
        {rows.map((r) => {
          if (r.kind === "section") return <li key={r.key} className={"sd-sec" + (r.removed ? " is-removed" : "")} style={{ paddingLeft: 8 + r.depth * 16 }}>{r.label}</li>;
          const state = r.status !== "same" ? r.status : r.changes.length ? "changed" : r.moved ? "moved" : "same";
          const [mark, word] = MARK[state];
          const name = nameOf(r.step.action ?? "");
          const label = "Line " + r.n + ", " + name + (state !== "same" ? ", " + word.toLowerCase() : "") + (r.moved && state !== "moved" ? ", moved" : "");
          const body = <><span className="sd-mark" aria-hidden="true">{mark}</span><span className="sd-n">{r.n}</span><strong>{name}</strong>
            {r.step.note && <span className="sd-dim">{r.step.note}</span>}{r.moved && <span className="sd-tag">{r.moved}</span>}</>;
          return <li key={r.key} className={"sd-step is-" + state} style={{ paddingLeft: 8 + r.depth * 16 }}>
            {onOpenStep && (!openable || openable(r.step.id, r.side)) ? <button type="button" className="sd-open" aria-label={label} title={"Open line " + r.n} onClick={() => onOpenStep(r.step.id, r.side)}>{body}</button>
              : <span className="sd-open" aria-label={label}>{body}</span>}
            {r.changes.length > 0 && <ul className="sd-changes" aria-label={"Changes in line " + r.n}>
              {r.changes.map((c) => <li key={c.field}><span className="sd-field">{c.label}</span> <del>{valueText(c.before)}</del> <span aria-hidden="true">→</span><span className="st-sr"> to </span> <ins>{valueText(c.after)}</ins></li>)}
            </ul>}
          </li>;
        })}
        {!rows.length && <li className="sd-dim">{only ? "No step changed." : "No steps."}</li>}
      </ol>
      {d.variables.length > 0 && <table className="st-table sd-table" aria-label="Variable changes">
        <thead><tr><th scope="col">Variable</th><th scope="col">Change</th></tr></thead>
        <tbody>{d.variables.map((v) => <tr key={v.name} className={"is-static is-" + v.status}><td className="ui-mono">{v.name}</td>
          <td>{v.status === "changed" ? v.changes.map((c) => <div key={c.field}>{c.label}: <del>{valueText(c.before)}</del> → <ins>{valueText(c.after)}</ins></div>) : v.status === "added" ? "Added" : "Removed"}</td></tr>)}</tbody>
      </table>}
      {d.settings.length > 0 && <table className="st-table sd-table" aria-label="Setting changes">
        <thead><tr><th scope="col">Setting</th><th scope="col">Before</th><th scope="col">After</th></tr></thead>
        <tbody>{d.settings.map((c) => <tr key={c.field} className="is-static"><td>{c.label}</td><td><del>{valueText(c.before)}</del></td><td><ins>{valueText(c.after)}</ins></td></tr>)}</tbody>
      </table>}
    </div>
  );
}
