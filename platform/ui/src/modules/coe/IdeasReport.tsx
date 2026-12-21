import "./consoleApi";
import { useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import { PageError } from "../../components";
import type { IdeasReport as Report, Stage } from "./consoleApi";
import { colourOf, num } from "./ideaParts";

const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/**
 * The ideas report (C13, C15, U5): ideas by stage (how many, hours and value a year, how many are late, the average days
 * spent there against the limit, how often ideas were sent back, the test pass rate), and live automations' expected
 * hours against those saved in the last 30 days.
 */
export function IdeasReport({ api, stages, onStage }: { api: CrApi; stages: Stage[]; onStage: (key: string) => void }) {
  const [r, setR] = useState<Report | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.ideasReport().then(setR, (e) => setError(message(e))); }, [api]);
  if (error) return <PageError text={error} />;
  if (!r) return <p className="cc-none cc-idea-pad" role="status">Loading…</p>;
  const most = Math.max(1, ...r.stages.map((s) => s.count));
  const percent = r.expected_hours_month ? Math.round(r.saved_hours_30_days / r.expected_hours_month * 100) : null;
  return <div className="cc-idea-report">
    <div className="cc-pane-head"><h2>Report</h2><span className="cc-none">ideas you can see, today</span></div>
    <div className="cc-idea-tiles">
      <div><span>Ideas</span><strong>{num(r.stages.reduce((a, s) => a + s.count, 0))}</strong></div>
      <div><span>Late</span><strong className={r.stages.some((s) => s.late) ? "cc-idea-late" : undefined}>{num(r.stages.reduce((a, s) => a + s.late, 0))}</strong></div>
      <div><span>Live automations</span><strong>{num(r.live.length)}</strong></div>
      <div><span>Saved in 30 days</span><strong>{r.saved_hours_30_days} h</strong><em>{percent != null ? percent + "% of the " + r.expected_hours_month + " h expected" : "nothing expected yet"}</em></div>
    </div>
    <div className="cc-idea-scroll"><table className="cc-list-table" aria-label="Ideas by stage">
      <thead><tr><th scope="col">Stage</th><th scope="col" className="cc-idea-barcol">Ideas</th><th scope="col">Late</th><th scope="col">Hours a year</th>
        <th scope="col">{"Value a year" + (r.currency ? " (" + r.currency + ")" : "")}</th><th scope="col" title="Average days ideas spent in the stage, and the stage's time limit">Days (limit)</th>
        <th scope="col">Sent back</th><th scope="col">Tests passed</th></tr></thead>
      <tbody>{r.stages.map((s) => <tr key={s.key} className="is-static">
        <td><button type="button" className="cc-link" onClick={() => onStage(s.key)}>
          <span className="cc-idea-dot" style={{ background: colourOf(stages.find((x) => x.key === s.key)?.colour ?? s.colour) }} aria-hidden="true" />{s.name}</button></td>
        <td className="cc-idea-barcol"><span className="cc-idea-hbar" style={{ width: Math.round(s.count / most * 100) + "%", background: colourOf(s.colour) }} aria-hidden="true" /> {s.count}</td>
        <td className={s.late ? "cc-idea-late" : undefined}>{s.late || ""}</td><td>{s.hours_year ? num(s.hours_year) : ""}</td><td>{s.value_year ? num(s.value_year) : ""}</td>
        <td className={s.average_days != null && s.limit_days && s.average_days > s.limit_days ? "cc-idea-late" : undefined}>
          {s.average_days ?? ""}{s.limit_days ? (s.average_days != null ? " " : "") + "(" + s.limit_days + ")" : ""}</td><td>{s.sent_back || ""}</td>
        <td>{s.test_rounds ? s.test_pass_percent + "% of " + s.test_rounds : ""}</td></tr>)}</tbody>
    </table></div>
    <h3 className="cc-idea-h3">Live automations: expected against saved</h3>
    {!r.live.length ? <p className="cc-none">No idea is live yet.</p> :
      <div className="cc-idea-scroll"><table className="cc-list-table" aria-label="Live automations">
        <thead><tr><th scope="col">Idea</th><th scope="col">Department</th><th scope="col">Agent</th><th scope="col">Expected a month</th><th scope="col">Saved (30 days)</th><th scope="col">Runs</th></tr></thead>
        <tbody>{r.live.map((l) => <tr key={l.id} className="is-static"><td>{l.title}</td><td>{l.department ?? ""}</td><td>{l.bot_path?.replace(/\.flow\.json$/, "") ?? ""}</td>
          <td>{l.expected_hours_month != null ? l.expected_hours_month + " h" : ""}</td>
          <td className={l.below_expected ? "cc-idea-late" : undefined}>{l.hours_saved_30_days != null ? l.hours_saved_30_days + " h" : ""}{l.below_expected ? " · below " + r.flag_below_percent + "%" : ""}</td>
          <td>{l.runs_30_days ?? ""}</td></tr>)}</tbody>
      </table></div>}
  </div>;
}
