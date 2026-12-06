import type { RunTraceData, TraceSpan } from "../api/cr";
import { costText } from "./ListParts";

/** What a sub-run is, from its id: an AI agent's tool run (….tool-N) or a child agent. */
export const subRunLabel = (run: string) => /\.tool-[^.]+$/.test(run) ? "AI agent tool" : "Child agent";

/** An error code that may break after its dots and underscores (BROWSER. / NOT_FOUND), so a narrow Step column wraps it in readable pieces. */
const codeBreaks = (code: string) => code.split(/(?<=[._])/).flatMap((part, i) => i ? [<wbr key={i} />, part] : [part]);

const STATUS: Record<string, string> = { success: "Done", failed: "Failed", running: "Running", stopped: "Did not finish" };

/**
 * The Trace tab of the run view (Phase 4.11, Q22: the run view's tab pattern, no new design): the run's spans as a
 * waterfall, nested (child agents and AI agent tool runs under their step, parallel branches in their parallel step),
 * each with its place in time, its time, and its AI tokens and cost; totals above. A step's name opens it in the Steps
 * tab. A trace holds no values: action names, step ids, times, statuses and AI figures only.
 */
export function TraceWaterfall({ trace, label, duration, onStep }: { trace: RunTraceData; label: (action: string) => string; duration: (ms?: number | null) => string;
  onStep: (run: string, step: string) => void }) {
  const t = trace.totals;
  const starts = trace.spans.map((s) => s.start).filter((v): v is number => v != null);
  const ends = trace.spans.map((s) => s.end ?? s.start).filter((v): v is number => v != null);
  const t0 = starts.length ? Math.min(...starts) : 0, t1 = ends.length ? Math.max(...ends) : t0;
  const width = Math.max(1, t1 - t0);
  const place = (s: TraceSpan) => {
    if (s.start == null) return null;
    const left = ((s.start - t0) / width) * 100, w = (((s.end ?? t1) - s.start) / width) * 100;
    return { left: Math.min(99.5, left) + "%", width: Math.max(0.5, Math.min(100 - left, w)) + "%" };
  };
  const tokens = t.input_tokens + t.output_tokens;
  return <>
    <p className="cc-trace-sum">
      {t.steps} step{t.steps === 1 ? "" : "s"}{t.failed_steps ? " (" + t.failed_steps + " failed)" : ""}
      {t.sub_runs ? " · " + t.sub_runs + " child agent or tool run" + (t.sub_runs === 1 ? "" : "s") : ""}
      {" · "}{t.ai_calls} AI call{t.ai_calls === 1 ? "" : "s"}
      {t.ai_calls ? " · " + t.input_tokens.toLocaleString() + " + " + t.output_tokens.toLocaleString() + " tokens (" + tokens.toLocaleString() + ") · cost " + costText(t.cost, "none recorded") : ""}
    </p>
    {trace.truncated && <p className="cc-none" role="note">This run reported more events than a trace shows: only its first 20,000 are in it.</p>}
    <table className="st-table cc-trace" aria-label="Trace">
      <thead><tr><th scope="col">Step</th><th scope="col">Timeline</th><th scope="col" className="cc-num">Time</th><th scope="col" className="cc-num">AI tokens</th><th scope="col" className="cc-num">AI cost</th></tr></thead>
      <tbody>{trace.spans.map((s) => {
        const status = s.status ?? "running", at = place(s);
        return <tr key={s.id} className={"is-" + status}>
          <td className="cc-trace-name is-wrap" style={{ paddingLeft: 8 + 14 * s.depth }}>
            {s.kind === "run"
              ? <strong>{s.depth === 0 ? "Run" : subRunLabel(s.run)}: {s.depth === 0 ? s.name.replace(/^.*\//, "").replace(/\.flow\.json$/, "") : s.name}</strong>
              : <button type="button" className="cc-link" title="Open this step in Steps" onClick={() => onStep(s.run, s.step!)}>
                  <span className="ui-mono">{s.step}</span> {label(s.name)}</button>}
            {status !== "success" && <span className={"cc-trace-state is-" + status}> · {STATUS[status] ?? status}{s.code ? <> {codeBreaks(s.code)}</> : null}</span>}
            {s.retries ? <span className="cc-none"> · retried {s.retries}×</span> : null}
          </td>
          <td className="cc-trace-lane"><div>{at && <span className={"cc-trace-bar is-" + status} style={at} title={STATUS[status] ?? status} />}</div></td>
          <td className="cc-num">{s.duration_ms != null ? duration(s.duration_ms) : ""}</td>
          <td className="cc-num">{s.ai ? (s.ai.input_tokens + s.ai.output_tokens).toLocaleString() : ""}</td>
          <td className="cc-num">{s.ai ? costText(s.ai.cost, "") : ""}</td>
        </tr>;
      })}</tbody>
    </table>
  </>;
}
