import type { Breakpoint, Flow } from "../api/client";

/*
 * Phase 2.5: breakpoints with options, kept in the agent's ui block (P2) so they travel with the agent; the runner and
 * diffs ignore that block. A breakpoint with no options is kept as its plain step id, as before, so older files and
 * requests still work.
 */

/** A stored breakpoint (a step id or an object) as an object. */
export function asBreakpoint(b: string | Breakpoint): Breakpoint {
  return typeof b === "string" ? { step: b } : { ...b };
}

/** The agent's breakpoints, in their order, one per step. */
export function breakpointsOf(flow: Flow): Breakpoint[] {
  const seen = new Set<string>();
  const out: Breakpoint[] = [];
  for (const b of flow.ui?.breakpoints ?? []) {
    const bp = asBreakpoint(b);
    if (bp.step && !seen.has(bp.step)) { seen.add(bp.step); out.push(bp); }
  }
  return out;
}

/** True when the breakpoint has nothing but its step (stored as a plain id). */
const plain = (b: Breakpoint) => b.enabled !== false && !b.condition?.trim() && !(b.hitCount && b.hitCount > 0) && !b.log?.trim();

/** A breakpoint as stored: a plain id when it has no options; empty options left out. */
export function compact(b: Breakpoint): string | Breakpoint {
  if (plain(b)) return b.step;
  const o: Breakpoint = { step: b.step };
  if (b.enabled === false) o.enabled = false;
  if (b.condition?.trim()) o.condition = b.condition.trim();
  if (b.hitCount && b.hitCount > 0) o.hitCount = Math.floor(b.hitCount);
  if (b.log?.trim()) o.log = b.log.trim();
  return o;
}

/** The flow with these breakpoints in its ui block (the block, or its breakpoints, removed when empty). */
export function withBreakpoints(flow: Flow, list: Breakpoint[]): Flow {
  const ui = { ...(flow.ui ?? {}) };
  if (list.length) ui.breakpoints = list.map(compact); else delete ui.breakpoints;
  const next: Flow = { ...flow, ui };
  if (!Object.keys(ui).length) delete next.ui;
  return next;
}

/** Adds a breakpoint on the step, or removes the one there. */
export function toggleBreakpoint(list: Breakpoint[], step: string): Breakpoint[] {
  return list.some((b) => b.step === step) ? list.filter((b) => b.step !== step) : [...list, { step }];
}

/** Changes a breakpoint's options; adds it when the step has none yet. */
export function updateBreakpoint(list: Breakpoint[], step: string, change: Partial<Breakpoint>): Breakpoint[] {
  return list.some((b) => b.step === step) ? list.map((b) => b.step === step ? { ...b, ...change, step } : b) : [...list, { ...change, step }];
}

/** How the breakpoint's mark looks: switched off (hollow), a logpoint (diamond), with a condition ("?"), or plain. */
export type BreakpointLook = "off" | "log" | "condition" | "plain";
export function lookOf(b: Breakpoint): BreakpointLook {
  return b.enabled === false ? "off" : b.log?.trim() ? "log" : b.condition?.trim() || b.hitCount ? "condition" : "plain";
}

/** What the mark says to a screen reader and in its tooltip. */
export function describeBreakpoint(b: Breakpoint): string {
  const parts = [b.enabled === false ? "breakpoint, switched off" : b.log?.trim() ? "logpoint" : "breakpoint"];
  if (b.condition?.trim()) parts.push("when " + b.condition.trim());
  if (b.hitCount) parts.push("on hit " + b.hitCount);
  if (b.log?.trim()) parts.push("writes: " + b.log.trim());
  return parts.join(", ");
}
