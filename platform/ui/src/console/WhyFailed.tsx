import { useCallback, useEffect, useState, type ReactNode } from "react";
import type { CrApi, RunExplanation } from "../api/cr";

/**
 * "Why did this fail?" (Phase 4.12) in a failed run's error box: one click asks One CommandCenter, which answers from the
 * error catalogue (what the code means, what to do, the step) and, when AI is on and a model is allowed, adds a short
 * explanation from the model, shown under its own heading as AI-written. Asked again when the run changes.
 */
export function useWhyFailed(api: CrApi, runId: string) {
  const [answer, setAnswer] = useState<RunExplanation | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { setAnswer(null); setError(null); setBusy(false); }, [runId]);
  const ask = useCallback(() => {
    setBusy(true); setError(null);
    api.explainRun(runId).then((a) => setAnswer(a), (e) => setError(e instanceof Error ? e.message : String(e))).finally(() => setBusy(false));
  }, [api, runId]);
  return { answer, busy, error, ask };
}

/**
 * What the code means, as shown: the catalogue writes "…" where a value goes ("No element matches …"), and the run's
 * own message is that sentence with the value in it, so a line with a gap gives way to the message when there is one.
 */
const meaningText = (p: RunExplanation["plain"]) => p.meaning && !(p.meaning.includes("…") && p.message) ? p.meaning : p.message;

/** The answer under the error box's buttons: the catalogue's part, then the AI-written part (or why there is none). */
export function WhyFailedAnswer({ answer, error, label, feedback }: { answer: RunExplanation | null; error: string | null; label: (action: string) => string;
  /** Phase 4.13: the feedback buttons for the AI-written part. */
  feedback?: (a: RunExplanation) => ReactNode }) {
  if (error) return <p className="cc-err" role="alert">{error}</p>;
  if (!answer) return null;
  const p = answer.plain;
  return <section className="cc-why" aria-label="Why it failed">
    <h3>Why it failed</h3>
    <dl className="cc-why-facts">
      <dt>What it means</dt><dd>{meaningText(p)}</dd>
      <dt>What to do</dt><dd>{p.fix}</dd>
      {p.catalogue_fix && <><dt>Also</dt><dd>{p.catalogue_fix}</dd></>}
      {p.step && <><dt>Step</dt><dd><span className="ui-mono">{p.step.id}</span>{p.step.action ? " · " + label(p.step.action) : ""}</dd></>}
      {p.child && <><dt>Child agent</dt><dd>Failed in its run <a className="ui-mono" href={"#/activity?run=" + encodeURIComponent(p.child.run_id)}>{p.child.run_id}</a>
        {p.child.step_id ? <> at step <span className="ui-mono">{p.child.step_id}</span></> : null}</dd></>}
    </dl>
    {!p.in_catalogue && <p className="cc-none">This code is not in the error catalogue; the answer comes from the error itself.</p>}
    {answer.ai ? <div className="cc-why-ai" role="group" aria-label="AI-written explanation">
      <h4>AI-written explanation <span className="cc-tag">AI-written</span></h4>
      <p>{answer.ai.text}</p>
      <p className="cc-none">Written by an AI model from the error and the run's last {answer.log_lines_sent} log line{answer.log_lines_sent === 1 ? "" : "s"} (personal data masked). Check it before acting on it.</p>
      {feedback?.(answer)}
    </div> : answer.ai_note ? <p className="cc-none">{answer.ai_note}</p> : null}
  </section>;
}
