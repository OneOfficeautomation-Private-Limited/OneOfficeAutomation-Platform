import { runErrorText } from "../api/client";
import type { DebugCommand, DebugState, RunEvent, RunResult } from "../api/client";
import { Button, withKey } from "../components";
import { logFields, showValue } from "./flowEdit";
import { varRef } from "./variables";

/** A run of the open agent from this Studio: what it reported so far and, when it is being debugged, where it stopped. */
export type LiveRun = { id: string; debug: boolean; state: string; events: RunEvent[]; result?: RunResult; stopped?: DebugState; elapsed: number };

const FINISHED = new Set(["success", "failed", "cancelled", "stopped", "timeout"]);
export const isFinished = (run: LiveRun | null | undefined) => !!run && FINISHED.has(run.state);

/** The step a run is at: where a debugged run is stopped, else the last step that started and has not ended. */
export function runningStep(run: LiveRun | null | undefined): string | null {
  if (!run || isFinished(run)) return null;
  if (run.stopped) return run.stopped.stepId;
  const open = new Set<string>();
  for (const e of run.events) {
    if (!e.stepId) continue;
    if (e.type === "step.started") open.add(e.stepId);
    else if (e.type === "step.finished" || e.type === "step.failed") open.delete(e.stepId);
  }
  return [...open].pop() ?? null;
}

const STATE_WORDS: Record<string, string> = {
  running: "Running", paused: "Paused", debugging: "Stopped at a step", success: "Finished", failed: "Failed", cancelled: "Stopped", stopped: "Stopped", timeout: "Timed out",
};

/** One event as a line a person reads: steps by their line number and name, logs, values set, the end. */
function line(e: RunEvent, stepName: (id: string) => string): { text: string; tone?: "bad" | "good" } | null {
  const d = e.data ?? {};
  const at = e.stepId ? stepName(e.stepId) + " · " : "";
  switch (e.type) {
    case "run.started": return { text: "Run started" + (d.totalSteps ? ` (${d.totalSteps} steps)` : "") };
    case "step.finished": return { text: at + "done" + (typeof d.durationMs === "number" ? ` in ${d.durationMs} ms` : "") };
    case "step.failed": return { text: at + "failed: " + (d.message ? runErrorText({ message: String(d.message), suggestedFix: d.suggestedFix ? String(d.suggestedFix) : undefined }) : String(d.code ?? "")), tone: "bad" };
    case "step.retry": return { text: at + "trying again" };
    case "log": return { text: at + String(d.message ?? "") + logFields(d.fields), tone: d.level === "error" ? "bad" : undefined };
    case "variable.set": return { text: at + varRef(String(d.name)) + " = " + showValue(d.value) };
    case "run.paused": return { text: "Paused" };
    case "run.resumed": return { text: "Resumed" };
    case "error_handler.started": return { text: "On error started for " + String(d.code ?? "the error"), tone: "bad" };
    case "error_handler.finished": return { text: d.status === "failed" ? "On error failed; the run fails with the original error" : "On error finished", tone: d.status === "failed" ? "bad" : undefined };
    case "run.finished": return { text: "Run " + (d.status === "success" ? "finished" : String(d.status)), tone: d.status === "success" ? "good" : "bad" };
    default: return null;   // step.started and other detail stay out of the way
  }
}

export function RunOutput({ run, stepName, onStop, onDebug }:
  { run: LiveRun | null; stepName: (id: string) => string; onStop: () => void; onDebug: (c: DebugCommand) => void }) {
  if (!run) return <p className="st-muted st-pad">Press Run to try the agent here. The output appears in this panel.</p>;
  const lines = run.events.map((e) => ({ e, l: line(e, stepName) })).filter((x) => x.l);
  const done = isFinished(run);
  return (
    <div className="st-run">
      <div className="st-run-head">
        <span className={`st-run-state is-${run.state}`}>{STATE_WORDS[run.state] ?? run.state}</span>
        <span className="st-muted">{(run.elapsed / 1000).toFixed(1)} s{run.debug ? " · debugging" : ""}</span>
        {run.stopped && <span>at {stepName(run.stopped.stepId)}{run.stopped.reason ? ` (${run.stopped.reason})` : ""}</span>}
        <span className="st-bar-fill" />
        {run.stopped && <>
          <Button kind="run" icon="play" onClick={() => onDebug("continue")} title={withKey("Continue to the next breakpoint", "run.debug")}>Continue</Button>
          <Button kind="secondary" onClick={() => onDebug("stepOver")} title={withKey("Run this step and stop at the next", "run.stepOver")}>Step over</Button>
          <Button kind="secondary" onClick={() => onDebug("stepInto")} title={withKey("Go into a block or child agent", "run.stepInto")}>Step into</Button>
          <Button kind="secondary" onClick={() => onDebug("stepOut")} title={withKey("Finish the block and stop after it", "run.stepOut")}>Step out</Button>
        </>}
        {!done && <Button kind="secondary" onClick={onStop} title={withKey("Stop the run", "run.stop")}>Stop</Button>}
      </div>
      <ol className="st-run-lines" aria-live="polite">
        {lines.map(({ e, l }) => <li key={e.seq} className={l!.tone ? "is-" + l!.tone : undefined}>{l!.text}</li>)}
      </ol>
      {done && run.result && <RunSummary result={run.result} stepName={stepName} />}
    </div>
  );
}

function RunSummary({ result, stepName }: { result: RunResult; stepName: (id: string) => string }) {
  const outputs = Object.entries(result.outputs ?? {});
  return (
    <div className="st-run-summary">
      {result.error && (
        <p className="st-run-error"><strong>{result.error.stepId ? stepName(result.error.stepId) + ": " : ""}{result.error.message}</strong>
          {" "}<span className="st-muted">({result.error.code}){result.error.suggestedFix ? " " + result.error.suggestedFix : ""}</span></p>
      )}
      {outputs.length > 0 && <>
        <h3 className="st-prop-section">Outputs</h3>
        <table className="st-table st-values"><tbody>
          {outputs.map(([k, v]) => <tr key={k}><th scope="row">{varRef(k)}</th><td>{showValue(v)}</td></tr>)}
        </tbody></table>
      </>}
    </div>
  );
}

/** One step's times in a run: how often it finished, and its total and average time (ms). */
export type StepTiming = { stepId: string; count: number; total: number; average: number };

/** The run's step.finished events per step, the slowest (most time in all) first; equal totals keep the run's order. */
export function stepTimings(run: LiveRun | null | undefined): StepTiming[] {
  const by = new Map<string, { count: number; total: number }>();
  for (const e of run?.events ?? []) {
    const ms = e.data?.durationMs;
    if (e.type !== "step.finished" || !e.stepId || typeof ms !== "number") continue;
    const t = by.get(e.stepId) ?? { count: 0, total: 0 };
    by.set(e.stepId, { count: t.count + 1, total: t.total + ms });
  }
  return [...by].map(([stepId, t]) => ({ stepId, ...t, average: t.total / t.count })).sort((a, b) => b.total - a.total);
}

const msText = (ms: number) => ms < 1000 ? Math.round(ms) + " ms" : (ms / 1000).toFixed(ms < 10000 ? 2 : 1) + " s";

/** The Run dock's Timing tab (Phase 1.6): the slowest steps first; a click on a step goes to it. */
export function StepTimings({ run, stepName, onStep }: { run: LiveRun | null; stepName: (id: string) => string; onStep: (id: string) => void }) {
  const rows = stepTimings(run);
  if (!run) return <p className="st-muted st-pad">Run or debug the agent: the time each step took shows here, the slowest first.</p>;
  if (!rows.length) return <p className="st-muted st-pad">No step has finished yet.</p>;
  return (
    <table className="st-table st-timing" aria-label="Step timings">
      <thead><tr><th scope="col">Step</th><th scope="col">Runs</th><th scope="col">Total</th><th scope="col">Average</th></tr></thead>
      <tbody>
        {rows.map((r) => <tr key={r.stepId} onClick={() => onStep(r.stepId)}>
          <td><button type="button" className="st-link" onClick={(e) => { e.stopPropagation(); onStep(r.stepId); }} title="Go to the step">{stepName(r.stepId)}</button></td>
          <td>{r.count}</td><td>{msText(r.total)}</td><td>{msText(r.average)}</td>
        </tr>)}
      </tbody>
    </table>
  );
}

export function DebugValues({ run }: { run: LiveRun | null }) {
  const vars = Object.entries(run?.stopped?.variables ?? {});
  if (!run?.stopped) return <p className="st-muted st-pad">Values show here while a debugged run is stopped at a step. Press Debug, with a breakpoint on a step (F9).</p>;
  return (
    <table className="st-table st-values"><tbody>
      {vars.map(([k, v]) => <tr key={k}><th scope="row">{varRef(k)}</th><td>{showValue(v)}</td></tr>)}
      {!vars.length && <tr><td className="st-empty">No values yet.</td></tr>}
    </tbody></table>
  );
}
