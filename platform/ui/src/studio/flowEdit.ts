import type { ActionManifest, Flow, FlowOnError, FlowState, FlowStep, FlowVariable, PackageManifest, PanelEntry, RetryPolicy, FlowHandler } from "../api/client";

/**
 * Editing an agent, as pure functions: each takes a flow and returns a changed copy, so undo is keeping the old one.
 * New steps are built the way Classic Studio built them, so agents made there and here are alike.
 */

type Lists = { list: FlowStep[]; index: number; step: FlowStep };
/** An agent, or anything holding steps as one does. */
type StepHolder = Pick<Flow, "steps" | "onError">;

/**
 * The lists of steps inside a step: Then/Repeat/Try (children), Else if, Else, Catch, Finally, a Switch's cases, Default,
 * then a State machine's lists (see stateLists). The runner numbers lines in this order.
 */
export function innerLists(s: FlowStep): FlowStep[][] {
  const out: FlowStep[][] = [];
  if (s.children) out.push(s.children);
  for (const h of s.handlers ?? []) if (h.children) out.push(h.children);   // as the runner numbers them: right after the block's own steps
  for (const b of s.elseIf ?? []) if (b.children) out.push(b.children);
  if (s.else) out.push(s.else);
  for (const c of s.catch ?? []) if (c.children) out.push(c.children);
  if (s.finally) out.push(s.finally);
  for (const c of s.cases ?? []) if (c.children) out.push(c.children);
  if (s.default) out.push(s.default);
  out.push(...stateLists(s));
  return out;
}

/** The step lists of a State machine: each state's entry steps, then the steps of each of its transitions. */
export function stateLists(s: FlowStep): FlowStep[][] {
  const out: FlowStep[][] = [];
  for (const st of s.states ?? []) {
    if (st.entry) out.push(st.entry);
    for (const t of st.transitions ?? []) if (t.steps) out.push(t.steps);
  }
  return out;
}

/** Where a step is: the list that holds it and its place there. */
export function locate(steps: FlowStep[], id: string): Lists | null {
  for (let i = 0; i < steps.length; i++) {
    if (steps[i].id === id) return { list: steps, index: i, step: steps[i] };
    for (const inner of innerLists(steps[i])) { const r = locate(inner, id); if (r) return r; }
  }
  return null;
}

/**
 * Whether a step is skipped when the agent runs: disabled itself ("self"), inside a disabled block ("inside"), or not
 * (null). Used by the step menu (usage review item 25): Run from here then starts at the next enabled step.
 */
export function disabledState(steps: FlowStep[], id: string, offAbove = false): "self" | "inside" | null | undefined {
  for (const s of steps) {
    if (s.id === id) return s.disabled ? "self" : offAbove ? "inside" : null;
    for (const inner of innerLists(s)) {
      const r = disabledState(inner, id, offAbove || !!s.disabled);
      if (r !== undefined) return r;
    }
  }
  return undefined;
}

function* every(steps: FlowStep[]): Generator<FlowStep> {
  for (const s of steps) { yield s; for (const inner of innerLists(s)) yield* every(inner); }
}

/** The top lists of the steps on screen: the steps, then the error handler's (On error) when there is one. */
export function rootLists(flow: StepHolder): FlowStep[][] {
  return flow.onError ? [flow.steps, flow.onError.steps ?? []] : [flow.steps];
}

/** Where a step is, in the steps on screen or in the error handler's. */
export function findStep(flow: StepHolder, id: string): Lists | null {
  for (const list of rootLists(flow)) { const r = locate(list, id); if (r) return r; }
  return null;
}

/** Every step of the agent: its main steps, the error handler's and every subflow's, nested steps included. */
export function allSteps(flow: Flow): FlowStep[] {
  return [...rootLists(flow), ...(flow.subflows ?? []).map((s) => s.steps ?? [])].flatMap((l) => [...every(l)]);
}

/** True when the step is one of the error handler's steps (or inside one). */
export const inHandler = (flow: Flow, id: string) => !!flow.onError && !!locate(flow.onError.steps ?? [], id);

/** The next free step id (s1, s2 ...), as Classic Studio numbers them; ids are unique across the main steps, On error and subflows. */
export function nextId(flow: Flow, taken = new Set<string>()): string {
  let n = 0;
  for (const s of allSteps(flow)) { const m = /^s(\d+)$/.exec(s.id); if (m) n = Math.max(n, +m[1]); }
  for (const t of taken) { const m = /^s(\d+)$/.exec(t); if (m) n = Math.max(n, +m[1]); }
  return "s" + (n + 1);
}

export function findAction(action: string, packages: PackageManifest[]): ActionManifest | undefined {
  const [p, id] = action.split("/");
  return packages.find((x) => x.id === p)?.actions.find((a) => a.id === id);
}

const BLOCKS = new Set(["core/if", "core/loop", "core/try", "core/step", "core/parallel", "core/switch", "core/state_machine", "core/interrupt_scope"]);
/** Blocks whose steps are all in named parts (Switch cases, State machine states), not in children. */
const PARTS_ONLY = new Set(["core/switch", "core/state_machine"]);
export const isBlock = (action: string) => BLOCKS.has(action);

/** A new step for an action, with the starting values Classic Studio gives it. */
export function newStep(action: string, flow: Flow, packages: PackageManifest[]): FlowStep {
  const spec = findAction(action, packages);
  const step: FlowStep = { id: nextId(flow), action };
  const args: Record<string, unknown> = {};
  const props = spec?.inputs?.properties ?? {};
  for (const [name, prop] of Object.entries(props)) {
    if (action === "core/loop" && name === "iterator") args.iterator = "list";
    else if ((spec?.inputs?.required ?? []).includes(name) && prop.examples?.length) args[name] = prop.examples[0];
    // a safer default for new steps only (overwrite off, as AA): written into the step, so saved agents keep theirs
    else if (prop["x-ooa-new-step-default"] !== undefined) args[name] = prop["x-ooa-new-step-default"];
  }
  if (action === "core/throw" && args.code === undefined) args.code = "BUSINESS.ERROR";   // a business error unless another code is chosen
  // a new date step works in the runner's own time zone, as AA's dates (command review D1); older steps keep UTC
  if (action.startsWith("ooa.datetime/") && "time_zone" in props && args.time_zone === undefined) args.time_zone = "local";
  if (Object.keys(args).length) step.args = args;
  if (action === "core/if") { step.children = []; step.else = []; }
  else if (action === "core/try") { step.children = []; step.catch = [{ codes: [], children: [] }]; }   // Finally only when wanted
  else if (action === "core/switch") { step.cases = [{ values: [], children: [] }]; step.default = []; }   // a Switch holds cases, not children
  else if (action === "core/interrupt_scope") { step.children = []; step.handlers = [{ name: "Pop-up", children: [] }]; }   // the watched steps and a first handler
  else if (action === "core/state_machine")   // a start state that moves on to a final one, ready to rename and fill
    step.states = [{ name: "Start", entry: [], transitions: [{ to: "Done", steps: [] }] }, { name: "Done", final: true, entry: [] }];
  else if (isBlock(action)) step.children = [];
  return step;
}

const copy = (f: Flow): Flow => structuredClone(f);

/**
 * Adds a step where the selection says (see spotFor): inside the selected block (at its end), after the selected step,
 * at the start, in a block part, or at the end of the agent.
 */
export function addStep(flow: Flow, selected: string | string[] | null, step: FlowStep): Flow {
  const f = copy(flow);
  const sel = selected === null ? [] : Array.isArray(selected) ? selected : [selected];
  if (!put(f, [step], spotFor(flow, sel))) f.steps.push(step);
  return f;
}

/** True when a step is the one with this id or holds it somewhere inside. */
export function holds(step: FlowStep, id: string): boolean {
  return step.id === id || innerLists(step).some((list) => list.some((s) => holds(s, id)));
}

export type Place = "before" | "after" | "inside";

/**
 * A block's part: its first steps (Then, Repeat, Try), an Else if, Catch or Switch case by number, Else, Finally or
 * Default; for a State machine a state's entry steps (entry:state) or a transition's steps (trans:state:transition).
 */
export type Part = "children" | "else" | "finally" | "default" | `elseIf:${number}` | `catch:${number}` | `cases:${number}`
  | `entry:${number}` | `trans:${number}:${number}` | `handlers:${number}`;

/** The list of steps of a block's part, or undefined when the block has no such part. */
export function partList(step: FlowStep, part: Part = "children"): FlowStep[] | undefined {
  if (part === "children") return isBlock(step.action) && !PARTS_ONLY.has(step.action) ? (step.children ??= []) : undefined;
  if (part === "else") return step.else;
  if (part === "finally") return step.finally;
  if (part === "default") return step.default;
  const [kind, k, j] = part.split(":");
  if (kind === "entry") { const st = step.states?.[+k]; return st ? (st.entry ??= []) : undefined; }
  if (kind === "trans") { const t = step.states?.[+k]?.transitions?.[+j]; return t ? (t.steps ??= []) : undefined; }
  if (kind === "handlers") { const h = step.handlers?.[+k]; return h ? (h.children ??= []) : undefined; }
  const b = kind === "elseIf" ? step.elseIf?.[+k] : kind === "cases" ? step.cases?.[+k] : step.catch?.[+k];
  return b ? (b.children ??= []) : undefined;
}

/** Where a new step goes inside a block: its first steps, for a Switch its first case, for a State machine its first state. */
const firstPart = (step: FlowStep): Part => step.action === "core/switch" ? "cases:0" : step.action === "core/state_machine" ? "entry:0" : "children";

/**
 * Where steps go: before or after a step, at the end of a block's part, or with no step at the start ("before") or
 * the end ("after") of the agent.
 */
export type Spot = { id: string | null; where: Place; part?: Part };

/** Puts steps at a spot; false when the spot is not there (any more). */
function put(f: Flow, steps: FlowStep[], spot: Spot): boolean {
  if (!spot.id) { if (spot.where === "before") f.steps.unshift(...steps); else f.steps.push(...steps); return true; }
  if (spot.id === ON_ERROR) { const h = (f.onError ??= { steps: [] }); (h.steps ??= []).push(...steps); return true; }   // at the end of On error
  const at = findStep(f, spot.id);
  if (!at) return false;
  if (spot.where === "inside") {
    const list = partList(at.step, spot.part ?? firstPart(at.step));
    if (!list) return false;
    list.push(...steps);
  } else at.list.splice(at.index + (spot.where === "after" ? 1 : 0), 0, ...steps);
  return true;
}

/** Inserts a new step (one dragged from the library) at a place; no target means the end of the agent. */
export function insertAt(flow: Flow, step: FlowStep, targetId: string | null, where: Place, part?: Part): Flow {
  const f = copy(flow);
  return put(f, [step], { id: targetId, where, part }) ? f : flow;
}

/**
 * Adds a new step at a place chosen beforehand (the "+" between two steps, Ctrl+Alt+A; Phase 1.3); when that place is
 * gone (the step was deleted, or another agent is open now), after the selection, as a click in Actions does.
 */
export function insertOrAdd(flow: Flow, step: FlowStep, targetId: string | null, where: Place, selected: string[]): Flow {
  const next = insertAt(flow, step, targetId, where);
  return next !== flow ? next : addStep(flow, selected, step);
}

/**
 * Moves a step (with what is inside it) to a place, by drag and drop. A step cannot go inside itself or next to a
 * step inside itself; then, or when nothing would change, the flow comes back unchanged.
 */
export function moveTo(flow: Flow, id: string, targetId: string, where: Place, part?: Part): Flow {
  return moveManyTo(flow, [id], targetId, where, part);
}

/** Moves several steps, in the agent's order, to one place (dragging one of several selected steps moves them all). */
export function moveManyTo(flow: Flow, ids: string[], targetId: string | null, where: Place, part?: Part): Flow {
  const chosen = topSteps(flow, ids);
  if (!chosen.length || (targetId && chosen.some((s) => holds(s, targetId)))) return flow;
  const f = copy(flow);
  const moving: FlowStep[] = [];
  for (const s of chosen) { const at = findStep(f, s.id)!; at.list.splice(at.index, 1); moving.push(at.step); }
  return put(f, moving, { id: targetId, where, part }) ? f : flow;
}

/** The chosen steps in the agent's order, leaving out those inside another chosen block (they go with it). */
export function topSteps(flow: Flow, ids: string[]): FlowStep[] {
  const want = new Set(ids);
  const out: FlowStep[] = [];
  const walk = (list: FlowStep[]) => { for (const s of list) { if (want.has(s.id)) out.push(s); else innerLists(s).forEach(walk); } };
  rootLists(flow).forEach(walk);
  return out;
}

/** Selection keys that are not steps: the Start row, and a block part's heading (its steps go to the end of it). */
export const START = "@start";
/** The heading of the agent's error handler (On error): steps clicked or dropped there go at its end. */
export const ON_ERROR = "@onerror";
export const sectionKey = (id: string, part: Part) => `@part:${id}:${part}`;
export function parseSection(key: string): { id: string; part: Part } | null {
  const m = /^@part:([^:]+):(.+)$/.exec(key);
  return m ? { id: m[1], part: m[2] as Part } : null;
}

/**
 * Where an action clicked in the library, or pasted steps, go for the current selection: after the last selected step
 * (inside it at the end, for a new step on one selected block), at the start when Start is selected, at the end of a
 * selected block part, or at the end of the agent.
 */
export function spotFor(flow: Flow, selected: string[], intoBlock = true): Spot {
  const last = selected[selected.length - 1];
  if (last === START) return { id: null, where: "before" };
  if (last === ON_ERROR) return { id: ON_ERROR, where: "inside" };
  const sec = last ? parseSection(last) : null;
  if (sec) return { id: sec.id, where: "inside", part: sec.part };
  const real = topSteps(flow, selected.filter((x) => !x.startsWith("@")));
  const at = real.length ? real[real.length - 1] : null;
  if (!at) return { id: null, where: "after" };
  const hasFirst = at.action === "core/switch" ? !!at.cases?.length : at.action === "core/state_machine" ? !!at.states?.length : true;
  return intoBlock && real.length === 1 && isBlock(at.action) && hasFirst ? { id: at.id, where: "inside", part: firstPart(at) } : { id: at.id, where: "after" };
}

/** Removes several steps; a step inside another removed step goes with it. */
export function removeSteps(flow: Flow, ids: string[]): Flow {
  let f = flow;
  for (const id of ids) f = removeStep(f, id);
  return f;
}

/** Switches several steps off, or on again when every one of them is off already. */
export function toggleDisabledMany(flow: Flow, ids: string[]): Flow {
  const f = copy(flow);
  const steps = ids.map((id) => findStep(f, id)?.step).filter((s): s is FlowStep => !!s);
  const allOff = steps.every((s) => s.disabled);
  for (const s of steps) { if (allOff) delete s.disabled; else s.disabled = true; }
  return f;
}

/** Copies of several steps, each right after its original; returns the copies' ids. */
export function duplicateSteps(flow: Flow, ids: string[]): { flow: Flow; ids: string[] } {
  let f = flow;
  const out: string[] = [];
  for (const id of ids) { const d = duplicateStep(f, id); f = d.flow; if (d.id) out.push(d.id); }
  return { flow: f, ids: out };
}

export function removeStep(flow: Flow, id: string): Flow {
  const f = copy(flow);
  const at = findStep(f, id);
  if (at) at.list.splice(at.index, 1);
  return f;
}

/** Moves a step one place up (-1) or down (+1) within its own list; at either end nothing changes. */
export function moveStep(flow: Flow, id: string, by: -1 | 1): Flow {
  const f = copy(flow);
  const at = findStep(f, id);
  if (!at) return flow;
  const to = at.index + by;
  if (to < 0 || to >= at.list.length) return flow;
  at.list.splice(at.index, 1);
  at.list.splice(to, 0, at.step);
  return f;
}

/** A copy of a step (and the steps inside it, with new ids) right after it. Returns the copy's id with the flow. */
export function duplicateStep(flow: Flow, id: string): { flow: Flow; id: string | null } {
  const f = copy(flow);
  const at = findStep(f, id);
  if (!at) return { flow, id: null };
  const dup = structuredClone(at.step);
  const taken = new Set<string>();
  for (const s of every([dup])) { s.id = nextId(f, taken); taken.add(s.id); }
  at.list.splice(at.index + 1, 0, dup);
  return { flow: f, id: dup.id };
}

export function toggleDisabled(flow: Flow, id: string): Flow {
  const f = copy(flow);
  const at = findStep(f, id);
  if (at) { if (at.step.disabled) delete at.step.disabled; else at.step.disabled = true; }
  return f;
}

/** Sets one input of a step; undefined clears it (the toolkit's default applies). */
export function setArg(flow: Flow, id: string, name: string, value: unknown): Flow {
  const f = copy(flow);
  const at = findStep(f, id);
  if (!at) return flow;
  const args = { ...(at.step.args ?? {}) };
  if (value === undefined) delete args[name]; else args[name] = value;
  if (Object.keys(args).length) at.step.args = args; else delete at.step.args;
  return f;
}

/** Saves one output of a step in a variable (name without $); empty stops saving it. */
export function setOut(flow: Flow, id: string, output: string, variable: string): Flow {
  const f = copy(flow);
  const at = findStep(f, id);
  if (!at) return flow;
  const out = { ...(at.step.out ?? {}) };
  const v = variable.trim().replace(/^\$/, "");
  if (v) out[output] = v; else delete out[output];
  if (Object.keys(out).length) at.step.out = out; else delete at.step.out;
  return f;
}

export function setNote(flow: Flow, id: string, note: string): Flow {
  const f = copy(flow);
  const at = findStep(f, id);
  if (at) { if (note.trim()) at.step.note = note; else delete at.step.note; }
  return f;
}

export const VARIABLE_NAME = /^[A-Za-z_][A-Za-z0-9_]*$/;

/** Adds or replaces a variable (by name); a new name must be a valid identifier and not already used. */
export function putVariable(flow: Flow, v: FlowVariable, previousName?: string): Flow {
  if (!VARIABLE_NAME.test(v.name)) throw new Error("A variable name starts with a letter or _ and has only letters, digits and _.");
  const f = copy(flow);
  const vars = f.variables ?? [];
  if (v.name !== previousName && vars.some((x) => x.name === v.name)) throw new Error("There is already a variable called " + v.name + ".");
  const i = previousName ? vars.findIndex((x) => x.name === previousName) : -1;
  if (i >= 0) vars[i] = v; else vars.push(v);
  f.variables = vars;
  return f;
}

export function removeVariable(flow: Flow, name: string): Flow {
  const f = copy(flow);
  f.variables = (f.variables ?? []).filter((v) => v.name !== name);
  return f;
}

/** Text from a field to a flow value, as Classic Studio reads it: JSON when it parses, otherwise the text; empty = not set. */
export function parseLoose(text: string): unknown {
  if (text.trim() === "") return undefined;
  if (/^\s*[[{"]|^\s*-?\d|^\s*(true|false|null)\s*$/.test(text)) {
    try { return JSON.parse(text); } catch { /* keep as text */ }
  }
  return text;
}

export const showValue = (v: unknown) => v === undefined ? "" : typeof v === "string" ? v : JSON.stringify(v);

/** A log event's fields (Add log fields) as "  [invoice=INV-7, customer=Acme]"; empty when it has none. */
export function logFields(f: unknown): string {
  if (!f || typeof f !== "object") return "";
  const parts = Object.entries(f as Record<string, unknown>).map(([k, v]) => k + "=" + showValue(v));
  return parts.length ? "  [" + parts.join(", ") + "]" : "";
}

/**
 * The order of an action's fields: the main ones first, then those under More options, as its panel layout lists
 * them; any input the layout does not mention goes under More options.
 */
/** The groups of a panel (choices and tick boxes) and the fields each holds (command review X2, 10 Nov 2026). */
export type PanelGroup = Exclude<PanelEntry, string>;
export const groupFields = (g: PanelGroup): string[] => "choice" in g ? g.options.flatMap((o) => o.fields) : g.fields;

export function fieldOrder(spec: ActionManifest | undefined): { main: string[]; more: string[]; groups: PanelGroup[] } {
  const names = Object.keys(spec?.inputs?.properties ?? {});
  // a choice or a tick box holds fields of its own: they count where the group stands (before X2 an object read as
  // "[object Object]", so 329 commands showed those fields under More options)
  const pick = (entries: PanelEntry[] | undefined) => {
    const out: string[] = [];
    for (const e of entries ?? []) for (const n of typeof e === "string" ? (e.match(/[A-Za-z_][A-Za-z0-9_]*/g) ?? []) : groupFields(e))
      if (names.includes(n) && !out.includes(n)) out.push(n);
    return out;
  };
  const panel = spec?.["x-ooa-panel"];
  if (!panel) return { main: names, more: [], groups: [] };
  const groups = [...(panel.main ?? []), ...(panel.more ?? [])].filter((e): e is PanelGroup => typeof e !== "string");
  const main = pick(panel.main);
  const more = pick(panel.more).filter((n) => !main.includes(n));
  return { main, more: [...more, ...names.filter((n) => !main.includes(n) && !more.includes(n))], groups };
}

/** Moves every selected step one place up (-1) or down (+1) in its own list; selected neighbours move together. */
export function moveSelection(flow: Flow, ids: string[], by: -1 | 1): Flow {
  const f = copy(flow);
  const chosen = topSteps(f, ids);
  const lists = new Map<FlowStep[], number[]>();
  for (const s of chosen) { const at = findStep(f, s.id)!; lists.set(at.list, [...(lists.get(at.list) ?? []), at.index]); }
  let moved = 0;
  for (const [list, idx] of lists) {
    const set = new Set(idx.map((i) => list[i]));
    idx.sort((a, b) => by < 0 ? a - b : b - a);
    for (const i of idx) {
      const j = i + by;
      if (j < 0 || j >= list.length || set.has(list[j])) continue;
      [list[i], list[j]] = [list[j], list[i]];
      moved++;
    }
  }
  return moved ? f : flow;
}

/** What Copy keeps: the steps and the variables they use, the shape Classic Studio puts on the clipboard. */
export type Clip = { steps: FlowStep[]; variables: FlowVariable[] };
export const CLIP_KEY = "ooaSteps";

/** The variables of this agent that steps use: $name or ${name} in their settings, or outputs saved in them. */
export function referencedVariables(flow: Flow, steps: FlowStep[]): FlowVariable[] {
  const names = new Set<string>();
  for (const m of JSON.stringify(steps).matchAll(/\$\{?([A-Za-z_][A-Za-z0-9_]*)/g)) names.add(m[1]);
  for (const s of every(steps)) for (const v of Object.values(s.out ?? {})) names.add(v);
  return (flow.variables ?? []).filter((v) => names.has(v.name));
}

export function copySteps(flow: Flow, ids: string[]): Clip | null {
  const steps = topSteps(flow, ids);
  return steps.length ? structuredClone({ steps, variables: referencedVariables(flow, steps) }) : null;
}

/** Reads a clipboard text Copy wrote, in either Studio; null when it is something else. */
export function readClip(text: string): Clip | null {
  try {
    const v = JSON.parse(text)?.[CLIP_KEY];
    return v && Array.isArray(v.steps) ? { steps: v.steps, variables: Array.isArray(v.variables) ? v.variables : [] } : null;
  } catch { return null; }
}

/** Pastes copies (new ids throughout) at a spot, adding the variables they use that this agent does not have yet. */
export function pasteSteps(flow: Flow, clip: Clip, spot: Spot): { flow: Flow; ids: string[] } {
  const f = copy(flow);
  const steps = structuredClone(clip.steps);
  const taken = new Set<string>();
  for (const s of every(steps)) { s.id = nextId(f, taken); taken.add(s.id); }
  if (!put(f, steps, spot)) f.steps.push(...steps);
  const have = new Set((f.variables ?? []).map((v) => v.name));
  const add = clip.variables.filter((v) => !have.has(v.name));
  if (add.length) f.variables = [...(f.variables ?? []), ...structuredClone(add)];
  return { flow: f, ids: steps.map((s) => s.id) };
}

/**
 * Adds a part to an If (Else if, Else), a Try (Catch, Finally), a Switch (Case, Default) or a State machine (a state);
 * returns the part, so the editor can select it.
 */
export function addBranch(flow: Flow, id: string, kind: "elseIf" | "else" | "catch" | "finally" | "cases" | "default" | "states" | "handlers"): { flow: Flow; part: Part | null } {
  if (kind === "states") return addState(flow, id);
  const f = copy(flow);
  const s = findStep(f, id)?.step;
  if (!s) return { flow, part: null };
  if (kind === "elseIf") { (s.elseIf ??= []).push({ condition: undefined, children: [] }); return { flow: f, part: `elseIf:${s.elseIf.length - 1}` }; }
  if (kind === "catch") { (s.catch ??= []).push({ codes: [], children: [] }); return { flow: f, part: `catch:${s.catch.length - 1}` }; }
  if (kind === "cases") { (s.cases ??= []).push({ values: [], children: [] }); return { flow: f, part: `cases:${s.cases.length - 1}` }; }
  if (kind === "handlers") {   // Watch for interruptions: another pop-up to deal with; a trigger loop: another trigger to watch
    const n = (s.handlers ??= []).length + 1;
    s.handlers.push(s.action === "core/loop" ? { name: "Trigger " + n, children: [] } : { name: "Pop-up " + n, children: [] });
    return { flow: f, part: `handlers:${s.handlers.length - 1}` };
  }
  if (s[kind]) return { flow, part: null };
  s[kind] = [];
  return { flow: f, part: kind };
}

/**
 * Removes an Else if, Else, Catch, Finally, Case or Default with the steps in it (a Try keeps at least one Catch or a
 * Finally, a Switch at least one Case).
 */
export function removeBranch(flow: Flow, id: string, part: Part): Flow {
  const f = copy(flow);
  const s = findStep(f, id)?.step;
  if (!s || part === "children") return flow;
  if (part.startsWith("entry:")) return removeState(flow, id, +part.split(":")[1]);
  if (part.startsWith("trans:")) { const [, k, j] = part.split(":"); return removeTransition(flow, id, +k, +j); }
  if (part === "else" || part === "finally" || part === "default") delete s[part];
  else {
    const [kind, k] = part.split(":") as ["elseIf" | "catch" | "cases" | "handlers", string];
    const list = s[kind];
    list?.splice(+k, 1);
    if (list && !list.length) delete s[kind];
  }
  if (s.action === "core/try" && !s.catch?.length && !s.finally) return flow;
  if (s.action === "core/switch" && !s.cases?.length) return flow;
  if (s.action === "core/interrupt_scope" && !s.handlers?.length) return flow;   // Watch for interruptions keeps at least one handler
  return f;
}

/** Moves a handler one place up (-1) or down (+1): handlers are checked from the top. Null at either end. */
export function moveHandler(flow: Flow, id: string, k: number, by: -1 | 1): { flow: Flow; part: Part | null } {
  const f = copy(flow);
  const list = findStep(f, id)?.step.handlers;
  const to = k + by;
  if (!list || k < 0 || k >= list.length || to < 0 || to >= list.length) return { flow, part: null };
  [list[k], list[to]] = [list[to], list[k]];
  return { flow: f, part: `handlers:${to}` };
}

/** Changes a handler's settings (name, when, max_times, trigger, args, as, disabled); undefined removes one. */
export function setHandler(flow: Flow, id: string, k: number, patch: Partial<Omit<FlowHandler, "children">>): Flow {
  const f = copy(flow);
  const h = findStep(f, id)?.step.handlers?.[k];
  if (!h) return flow;
  for (const [key, v] of Object.entries(patch)) {
    const empty = v === undefined || v === "" || v === false || (typeof v === "object" && v !== null && !Array.isArray(v) && !Object.keys(v).length);
    if (empty) delete (h as Record<string, unknown>)[key]; else (h as Record<string, unknown>)[key] = v;
  }
  return f;
}

/** Moves a Switch case one place up (-1) or down (+1), with its steps; returns the case's new part, or null at either end. */
export function moveCase(flow: Flow, id: string, k: number, by: -1 | 1): { flow: Flow; part: Part | null } {
  const f = copy(flow);
  const cases = findStep(f, id)?.step.cases;
  const to = k + by;
  if (!cases || k < 0 || k >= cases.length || to < 0 || to >= cases.length) return { flow, part: null };
  [cases[k], cases[to]] = [cases[to], cases[k]];
  return { flow: f, part: `cases:${to}` };
}

/** Sets the values that select a Switch case (empty entries are left out). */
export function setCaseValues(flow: Flow, id: string, k: number, values: unknown[]): Flow {
  const f = copy(flow);
  const c = findStep(f, id)?.step.cases?.[k];
  if (!c) return flow;
  c.values = values.filter((v) => v !== undefined && v !== "");
  return f;
}

// ------------------------------------------------------------------ state machine

export const STATE_NAME = /^[A-Za-z0-9_][A-Za-z0-9_ -]*$/;

/** A state's name checked: letters, digits, spaces, _ and -, and not used by another state of the same State machine. */
function checkStateName(step: FlowStep, name: string, previous?: string): string {
  const n = name.trim();
  if (!STATE_NAME.test(n)) throw new Error("A state name has letters, digits, spaces, _ and - only.");
  if (n !== previous && (step.states ?? []).some((s) => s.name === n)) throw new Error("There is already a state called " + n + ".");
  return n;
}

/** A state name not used yet: State 2, State 3 ... */
function freeStateName(step: FlowStep): string {
  const names = new Set((step.states ?? []).map((s) => s.name));
  let n = (step.states?.length ?? 0) + 1;
  while (names.has("State " + n)) n++;
  return "State " + n;
}

/** Adds a state (named, or State n) at the end of a State machine; returns its entry part, so the editor can select it. */
export function addState(flow: Flow, id: string, name?: string): { flow: Flow; part: Part | null } {
  const f = copy(flow);
  const s = findStep(f, id)?.step;
  if (!s || s.action !== "core/state_machine") return { flow, part: null };
  const n = name === undefined ? freeStateName(s) : checkStateName(s, name);
  (s.states ??= []).push({ name: n, entry: [], transitions: [] });
  return { flow: f, part: `entry:${s.states.length - 1}` };
}

/** Renames a state, and the transitions that lead to it and the start state when it named it. */
export function renameState(flow: Flow, id: string, k: number, name: string): Flow {
  const f = copy(flow);
  const s = findStep(f, id)?.step;
  const st = s?.states?.[k];
  if (!s || !st) return flow;
  const from = st.name, to = checkStateName(s, name, from);
  if (to === from) return flow;
  st.name = to;
  for (const x of s.states!) for (const t of x.transitions ?? []) if (t.to === from) t.to = to;
  if (s.args?.initial === from) s.args = { ...s.args, initial: to };
  return f;
}

/**
 * Removes a state with its steps (a State machine keeps at least one). Transitions that led to it stay, and the check
 * reports them; the start state setting is cleared when it named it.
 */
export function removeState(flow: Flow, id: string, k: number): Flow {
  const f = copy(flow);
  const s = findStep(f, id)?.step;
  if (!s?.states?.[k] || s.states.length < 2) return flow;
  const [gone] = s.states.splice(k, 1);
  if (s.args?.initial === gone.name) { const { initial: _, ...rest } = s.args; if (Object.keys(rest).length) s.args = rest; else delete s.args; }
  return f;
}

/** Moves a state one place up (-1) or down (+1); returns its entry part, or null at either end. Order matters only for the first state, the default start. */
export function moveState(flow: Flow, id: string, k: number, by: -1 | 1): { flow: Flow; part: Part | null } {
  const f = copy(flow);
  const states = findStep(f, id)?.step.states;
  const to = k + by;
  if (!states || k < 0 || k >= states.length || to < 0 || to >= states.length) return { flow, part: null };
  [states[k], states[to]] = [states[to], states[k]];
  return { flow: f, part: `entry:${to}` };
}

/** Marks a state final (the State machine ends after its entry steps) or not. Its transitions stay; the check reports them on a final state. */
export function setStateFinal(flow: Flow, id: string, k: number, final: boolean): Flow {
  const f = copy(flow);
  const st = findStep(f, id)?.step.states?.[k];
  if (!st) return flow;
  if (final) st.final = true; else delete st.final;
  return f;
}

/**
 * Adds a transition to a state, leading to `to` (by default the next state, or the state itself when it is the only one)
 * and without a condition; returns its part.
 */
export function addTransition(flow: Flow, id: string, k: number, to?: string): { flow: Flow; part: Part | null } {
  const f = copy(flow);
  const s = findStep(f, id)?.step;
  const st = s?.states?.[k];
  if (!s || !st) return { flow, part: null };
  const target = to ?? (s.states![k + 1] ?? s.states![0]).name;
  (st.transitions ??= []).push({ to: target, steps: [] });
  return { flow: f, part: `trans:${k}:${st.transitions.length - 1}` };
}

/** Removes a transition with its steps. */
export function removeTransition(flow: Flow, id: string, k: number, j: number): Flow {
  const f = copy(flow);
  const ts = findStep(f, id)?.step.states?.[k]?.transitions;
  if (!ts?.[j]) return flow;
  ts.splice(j, 1);
  return f;
}

/** Moves a transition one place up (-1) or down (+1) among its state's transitions (they are tried from the top); returns its new part. */
export function moveTransition(flow: Flow, id: string, k: number, j: number, by: -1 | 1): { flow: Flow; part: Part | null } {
  const f = copy(flow);
  const ts = findStep(f, id)?.step.states?.[k]?.transitions;
  const to = j + by;
  if (!ts || j < 0 || j >= ts.length || to < 0 || to >= ts.length) return { flow, part: null };
  [ts[j], ts[to]] = [ts[to], ts[j]];
  return { flow: f, part: `trans:${k}:${to}` };
}

/** Sets where a transition leads, and its condition: undefined makes it the default (taken when no transition above it is). */
export function setTransition(flow: Flow, id: string, k: number, j: number, patch: { to?: string; when?: unknown }): Flow {
  const f = copy(flow);
  const t = findStep(f, id)?.step.states?.[k]?.transitions?.[j];
  if (!t) return flow;
  if ("to" in patch && patch.to) t.to = patch.to;
  if ("when" in patch) { if (patch.when === undefined || patch.when === "") delete t.when; else t.when = patch.when; }
  return f;
}

/** Sets the error codes a Catch takes (none = every error). */
export function setCatchCodes(flow: Flow, id: string, k: number, codes: string[]): Flow {
  const f = copy(flow);
  const c = findStep(f, id)?.step.catch?.[k];
  if (!c) return flow;
  c.codes = codes;
  return f;
}

/** A step's "If it fails" (C3): continue with the next step, and trying it again; false or undefined removes the setting. */
export function setStepPolicy(flow: Flow, id: string, patch: { continueOnError?: boolean; retry?: RetryPolicy | undefined }): Flow {
  const f = copy(flow);
  const s = findStep(f, id)?.step;
  if (!s) return flow;
  if ("continueOnError" in patch) { if (patch.continueOnError) s.continueOnError = true; else delete s.continueOnError; }
  if ("retry" in patch) { if (patch.retry) s.retry = patch.retry; else delete s.retry; }
  return f;
}

/** A Catch part's settings besides its codes (items 19 and 20): where the error goes, and what happens around its steps. */
export type CatchSettings = { as?: string; message_to?: string; line_to?: string; continueOnError?: boolean; screenshot?: boolean; rethrow?: boolean };

/** Sets a Catch part's settings; an empty name or false removes the setting. */
export function setCatch(flow: Flow, id: string, k: number, patch: CatchSettings): Flow {
  const f = copy(flow);
  const c = findStep(f, id)?.step.catch?.[k] as (Record<string, unknown> | undefined);
  if (!c) return flow;
  for (const [key, v] of Object.entries(patch)) { if (v === undefined || v === "" || v === false) delete c[key]; else c[key] = v; }
  return f;
}

/** Sets the condition of an Else if. */
export function setElseIfCondition(flow: Flow, id: string, k: number, condition: unknown): Flow {
  const f = copy(flow);
  const b = findStep(f, id)?.step.elseIf?.[k];
  if (!b) return flow;
  b.condition = condition;
  return f;
}

/** Folded blocks are kept in the agent's ui section, apart from what it does. */
export function foldedSet(flow: Flow): Set<string> { return new Set(flow.ui?.collapsed ?? []); }

export function setFolded(flow: Flow, ids: string[], folded: boolean): Flow {
  const f = copy(flow);
  const c = foldedSet(f);
  for (const id of ids) { if (folded) c.add(id); else c.delete(id); }
  const ui = { ...(f.ui ?? {}) };
  if (c.size) ui.collapsed = [...c]; else delete ui.collapsed;
  if (Object.keys(ui).length) f.ui = ui; else delete f.ui;
  return f;
}

/** Every block in the agent (for Fold all). */
export function blockIds(flow: Flow): string[] { return allSteps(flow).filter((s) => isBlock(s.action)).map((s) => s.id); }

/** The keys of a step that are not its settings: never changed by find and replace. */
const STRUCTURE = new Set(["id", "action", "children", "elseIf", "else", "catch", "finally", "cases", "default", "states", "handlers", "disabled", "connection"]);

/**
 * Find and replace (AA's Ctrl+H) in the steps' settings and names: every text in their settings (args, outputs, notes,
 * conditions), in the steps given and the steps inside them (all steps when ids is empty). Ids, actions and the
 * structure are never touched. Returns the new agent and how many places changed.
 */
export function replaceInSteps(flow: Flow, find: string, replace: string, matchCase: boolean, ids: string[] = []): { flow: Flow; count: number } {
  if (!find) return { flow, count: 0 };
  let count = 0;
  const pattern = new RegExp(find.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"), matchCase ? "g" : "gi");
  const text = (v: string) => v.replace(pattern, () => { count++; return replace; });
  const deep = (v: unknown): unknown => typeof v === "string" ? text(v) : Array.isArray(v) ? v.map(deep)
    : v && typeof v === "object" ? Object.fromEntries(Object.entries(v as Record<string, unknown>).map(([k, x]) => [k, deep(x)])) : v;
  const step = (st: FlowStep, inScope: boolean): FlowStep => {
    const on = inScope || ids.includes(st.id);
    const out: FlowStep = { ...st };
    for (const [k, v] of Object.entries(st)) {
      if (k === "children" || k === "else" || k === "finally" || k === "default") (out as Record<string, unknown>)[k] = (v as FlowStep[]).map((c) => step(c, on));
      else if (k === "elseIf" || k === "catch" || k === "cases" || k === "handlers") (out as Record<string, unknown>)[k] = (v as { children?: FlowStep[] }[]).map((b) => {
        const nb: Record<string, unknown> = { ...b };
        for (const [bk, bv] of Object.entries(b)) nb[bk] = bk === "children" ? (bv as FlowStep[]).map((c) => step(c, on))
          : on && bk !== "codes" && bk !== "trigger" && bk !== "max_times" && bk !== "disabled" ? deep(bv) : bv;
        return nb;
      });
      // a state machine's steps, and its transitions' conditions; state names and targets are structure
      else if (k === "states") (out as Record<string, unknown>)[k] = (v as FlowState[]).map((st) => ({
        ...st, ...(st.entry ? { entry: st.entry.map((c) => step(c, on)) } : {}),
        ...(st.transitions ? { transitions: st.transitions.map((t) => ({ ...t, ...(t.steps ? { steps: t.steps.map((c) => step(c, on)) } : {}),
          ...(on && t.when !== undefined ? { when: deep(t.when) } : {}) })) } : {}),
      }));
      else if (on && !STRUCTURE.has(k)) (out as Record<string, unknown>)[k] = deep(v);
    }
    return out;
  };
  const steps = flow.steps.map((st) => step(st, ids.length === 0));
  const onError = flow.onError && { ...flow.onError, steps: (flow.onError.steps ?? []).map((st) => step(st, ids.length === 0)) };
  return { flow: count ? { ...flow, steps, ...(onError ? { onError } : {}) } : flow, count };
}

/** Gives the agent an error handler (On error), empty: the run still fails with the error after it, until changed. */
export function addOnError(flow: Flow): Flow {
  if (flow.onError) return flow;
  const f = copy(flow);
  f.onError = { steps: [] };
  return f;
}

/** Changes the error handler's settings: its variables, what happens after it (fail or succeed), the screenshot. */
export function setOnError(flow: Flow, patch: { as?: string; message_to?: string; line_to?: string; then?: "fail" | "succeed"; screenshot?: boolean }): Flow {
  if (!flow.onError) return flow;
  const f = copy(flow);
  const h = f.onError!;
  for (const key of ["as", "message_to", "line_to"] as const)
    if (key in patch) { const v = (patch[key] ?? "").trim().replace(/^\$/, ""); if (v) h[key] = v; else delete h[key]; }
  if ("then" in patch) { if (patch.then === "succeed") h.then = "succeed"; else delete h.then; }   // fail is the default
  if ("screenshot" in patch) { if (patch.screenshot) h.screenshot = true; else delete h.screenshot; }
  return f;
}

/** Removes the error handler with its steps. */
export function removeOnError(flow: Flow): Flow {
  if (!flow.onError) return flow;
  const f = copy(flow);
  delete f.onError;
  return f;
}

// ------------------------------------------------------------------ subflows

/**
 * The agent with a subflow's steps in place of its main steps, and the main steps kept in that subflow's entry. The
 * editor shows and edits this view with the same functions as the main steps (ids, variable renames and the like still
 * see every step); swapping again with the same name gives the agent back. An unknown name swaps nothing.
 */
export function swapSubflow(flow: Flow, name: string | null): Flow {
  const sub = name === null ? undefined : flow.subflows?.find((s) => s.name === name);
  if (!sub) return flow;
  const swapped: Flow & SubflowView = { ...flow, steps: sub.steps ?? [], subflows: flow.subflows!.map((s) => s === sub ? { ...s, steps: flow.steps } : s) };
  // the error handler (On error) belongs to the main steps: set aside while a subflow is shown, back with the main steps
  const view = flow as Flow & SubflowView;
  if (view.subflowView === undefined) {
    if (flow.onError) swapped.mainOnError = flow.onError;
    delete swapped.onError;
    swapped.subflowView = name!;
  } else {
    if (view.mainOnError) swapped.onError = view.mainOnError;
    delete swapped.mainOnError;
    delete swapped.subflowView;
  }
  return swapped;
}

/** What swapSubflow keeps on the agent while one of its subflows is shown. */
type SubflowView = { subflowView?: string; mainOnError?: FlowOnError };

export const SUBFLOW_NAME = /^[A-Za-z0-9_][A-Za-z0-9_ -]*$/;

function checkSubflowName(flow: Flow, name: string, previous?: string): string {
  const n = name.trim();
  if (!SUBFLOW_NAME.test(n)) throw new Error("A subflow name has letters, digits, spaces, _ and - only.");
  if (n !== previous && (flow.subflows ?? []).some((s) => s.name === n)) throw new Error("There is already a subflow called " + n + ".");
  return n;
}

/** Adds an empty subflow (the name must be new). */
export function addSubflow(flow: Flow, name: string): Flow {
  const n = checkSubflowName(flow, name);
  return { ...flow, subflows: [...(flow.subflows ?? []), { name: n, steps: [] }] };
}

/** Renames a subflow, and the Run subflow steps that run it. */
export function renameSubflow(flow: Flow, from: string, to: string): Flow {
  const n = checkSubflowName(flow, to, from);
  if (n === from) return flow;
  const f = copy(flow);
  f.subflows = (f.subflows ?? []).map((s) => s.name === from ? { ...s, name: n } : s);
  for (const s of allSteps(f)) if (s.action === "core/run_subflow" && s.args?.subflow === from) s.args = { ...s.args, subflow: n };
  return f;
}

/** Removes a subflow with its steps (Run subflow steps that run it stay, and the check reports them). */
export function removeSubflow(flow: Flow, name: string): Flow {
  const subflows = (flow.subflows ?? []).filter((s) => s.name !== name);
  const f: Flow = { ...flow, subflows };
  if (!subflows.length) delete f.subflows;
  return f;
}

/** Where a step is: null for the main steps, a subflow's name, or undefined when the agent has no such step. */
export function listOf(flow: Flow, id: string): string | null | undefined {
  if (findStep(flow, id)) return null;   // the main steps, and the error handler's, shown with them
  return flow.subflows?.find((s) => locate(s.steps ?? [], id))?.name;
}

/** Finds a step in the main steps, the error handler or any subflow. */
export function locateAny(flow: Flow, id: string): Lists | null {
  const sub = listOf(flow, id);
  return sub === undefined ? null : sub === null ? findStep(flow, id) : locate(flow.subflows!.find((s) => s.name === sub)!.steps, id);
}

/**
 * The labels a Go to step can jump to: those in its own step list and in the lists around it (not inside blocks, and
 * not across a Parallel branch or out of a State machine), nearest first.
 */
/** The names of the loops around a step, innermost first (C5): what Exit loop and Continue loop can name. */
export function loopLabelsAround(steps: FlowStep[], id: string): string[] {
  const find = (list: FlowStep[], around: string[]): string[] | null => {
    for (const s of list) {
      if (s.id === id) return around;
      const here = s.action === "core/loop" && typeof s.args?.label === "string" && s.args.label.trim() ? [String(s.args.label).trim(), ...around] : around;
      for (const inner of innerLists(s)) { const r = find(inner, here); if (r) return r; }
    }
    return null;
  };
  return find(steps, []) ?? [];
}

export function labelsInScope(steps: FlowStep[], id: string): string[] {
  const labelsOf = (list: FlowStep[]) => list.filter((s) => s.action === "core/label" && typeof s.args?.name === "string" && s.args.name.trim())
    .map((s) => String(s.args!.name).trim());
  const find = (list: FlowStep[], seen: string[]): string[] | null => {
    const here = [...labelsOf(list), ...seen.filter((n) => !labelsOf(list).includes(n))];
    for (const s of list) {
      if (s.id === id) return here;
      if (s.action === "core/parallel") {
        // each branch runs on its own: inside it only its own labels count
        for (const b of s.children ?? []) {
          if (b.id === id) return [];
          for (const inner of innerLists(b)) { const r = find(inner, []); if (r) return r; }
        }
        continue;
      }
      // a State machine's step lists stand apart too: Go to cannot jump into or out of them
      for (const inner of stateLists(s)) { const r = find(inner, []); if (r) return r; }
      for (const inner of innerLists(s)) { if (stateLists(s).includes(inner)) continue; const r = find(inner, here); if (r) return r; }
    }
    return null;
  };
  return find(steps, []) ?? [];
}
