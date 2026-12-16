import { useState } from "react";
import type { Breakpoint } from "../api/client";
import { Button, Dialog, Field, IconButton, TextInput } from "../components";
import { describeBreakpoint, lookOf, updateBreakpoint } from "./breakpoints";

/*
 * Phase 2.5: the breakpoint mark on a step's line, the Breakpoints tab of the Output dock, and the Edit breakpoint
 * dialog. The list itself lives in the agent's ui block (see breakpoints.ts).
 */

/** The mark on a line: a dot; hollow when switched off, with "?" for a condition or hit count, a diamond for a logpoint. */
export function BreakpointMark({ bp }: { bp: Breakpoint }) {
  const look = lookOf(bp);
  const text = describeBreakpoint(bp);
  return <span className={"st-bp is-" + look} role="img" aria-label={text} title={text}>{look === "condition" ? "?" : ""}</span>;
}

/** A text field that saves when it loses focus or on Enter (not at every key, so each change is one edit). */
function CommitField({ value, label, mono, numeric, onCommit }: { value: string; label: string; mono?: boolean; numeric?: boolean; onCommit: (v: string) => void }) {
  const [text, setText] = useState(value);
  const [was, setWas] = useState(value);
  if (value !== was) { setWas(value); setText(value); }
  const commit = () => { if (text !== value) onCommit(text); };
  return <TextInput mono={mono} aria-label={label} value={text} inputMode={numeric ? "numeric" : undefined}
    onChange={(e) => setText(numeric ? e.target.value.replace(/[^0-9]/g, "") : e.target.value)}
    onBlur={commit} onKeyDown={(e) => { if (e.key === "Enter") commit(); if (e.key === "Escape") setText(value); }} />;
}

/**
 * The Breakpoints tab: every breakpoint with its line, step, switch, condition, hit count and log message, each
 * changeable here, plus "Switch all off" and "Remove all". A click on the step goes to it.
 */
export function BreakpointsTab({ list, lineOf, exists, onChange, onStep }:
  { list: Breakpoint[]; lineOf: (id: string) => string; exists: (id: string) => boolean; onChange: (next: Breakpoint[]) => void; onStep: (id: string) => void }) {
  if (!list.length) return <p className="st-muted st-pad">No breakpoints. Click a line number, press F9 on a step, or use Edit breakpoint… in the step's menu.</p>;
  const set = (step: string, change: Partial<Breakpoint>) => onChange(updateBreakpoint(list, step, change));
  const anyOn = list.some((b) => b.enabled !== false);
  return (
    <div role="region" aria-label="Breakpoints">
      <div className="st-pad st-row-tight">
        <Button kind="secondary" onClick={() => onChange(list.map((b) => ({ ...b, enabled: !anyOn ? true : false })))}>{anyOn ? "Switch all off" : "Switch all on"}</Button>
        <Button kind="secondary" onClick={() => onChange([])}>Remove all</Button>
        <span className="st-muted">A condition is an expression such as $n &gt; 2. A log message writes to the run log instead of stopping.</span>
      </div>
      <table className="st-table st-bp-table" aria-label="Breakpoints list">
        <thead><tr><th scope="col">On</th><th scope="col">Step</th><th scope="col">Condition</th><th scope="col">Stop on hit</th><th scope="col">Log message</th><th scope="col" aria-label="Remove" /></tr></thead>
        <tbody>
          {list.map((b) => {
            const name = lineOf(b.step);
            return <tr key={b.step}>
              <td><input type="checkbox" checked={b.enabled !== false} aria-label={"Breakpoint on " + name + " is on"} onChange={(e) => set(b.step, { enabled: e.target.checked })} /></td>
              <td><BreakpointMark bp={b} />{exists(b.step)
                ? <button type="button" className="st-link" onClick={() => onStep(b.step)} title="Go to the step">{name}</button>
                : <span className="st-muted">{b.step} (step removed)</span>}</td>
              <td><CommitField mono label={"Condition of " + name} value={b.condition ?? ""} onCommit={(v) => set(b.step, { condition: v.trim() || undefined })} /></td>
              <td className="st-bp-hit"><CommitField numeric label={"Stop on hit of " + name} value={b.hitCount ? String(b.hitCount) : ""} onCommit={(v) => set(b.step, { hitCount: Number(v) || undefined })} /></td>
              <td><CommitField label={"Log message of " + name} value={b.log ?? ""} onCommit={(v) => set(b.step, { log: v.trim() || undefined })} /></td>
              <td><IconButton icon="close" label={"Remove the breakpoint on " + name} onClick={() => onChange(list.filter((x) => x.step !== b.step))} /></td>
            </tr>;
          })}
        </tbody>
      </table>
    </div>
  );
}

/** Edit breakpoint… from the step menu: the same options for one step; saving adds the breakpoint when there is none. */
export function BreakpointDialog({ step, name, list, onSave, onClose }:
  { step: string; name: string; list: Breakpoint[]; onSave: (next: Breakpoint[]) => void; onClose: () => void }) {
  const had = list.find((b) => b.step === step);
  const [b, setB] = useState<Breakpoint>(had ?? { step });
  const put = (c: Partial<Breakpoint>) => setB({ ...b, ...c });
  return (
    <Dialog open title={"Breakpoint on " + name} width={480} onClose={onClose} footer={<>
      {had && <Button kind="plain" onClick={() => { onSave(list.filter((x) => x.step !== step)); onClose(); }}>Remove</Button>}
      <span className="st-bar-fill" /><Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" onClick={() => { onSave(updateBreakpoint(list, step, { enabled: b.enabled, condition: b.condition?.trim() || undefined,
        hitCount: b.hitCount || undefined, log: b.log?.trim() || undefined })); onClose(); }}>Save</Button></>}>
      <label className="st-check-line"><input type="checkbox" checked={b.enabled !== false} onChange={(e) => put({ enabled: e.target.checked ? undefined : false })} /> On (switched off, it is kept but skipped)</label>
      <Field label="Condition" hint="Optional: stop only when this is true, for example $total > 1000. An error in it stops the run and says why.">{(id) =>
        <TextInput id={id} mono value={b.condition ?? ""} onChange={(e) => put({ condition: e.target.value })} />}</Field>
      <Field label="Stop on hit" hint="Optional: stop only the Nth time the step is reached (counting the times the condition held).">{(id) =>
        <TextInput id={id} inputMode="numeric" value={b.hitCount ? String(b.hitCount) : ""} onChange={(e) => put({ hitCount: Number(e.target.value.replace(/[^0-9]/g, "")) || undefined })} />}</Field>
      <Field label="Log message" hint="Optional: write this to the run log instead of stopping, with $name$ filled in. Secrets and private values show as ****.">{(id) =>
        <TextInput id={id} value={b.log ?? ""} onChange={(e) => put({ log: e.target.value })} />}</Field>
    </Dialog>
  );
}
