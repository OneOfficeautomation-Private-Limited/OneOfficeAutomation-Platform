import { useState, type ReactNode } from "react";
import { Button } from "../../../components";
import type { Combo, ComboResult, SetRun, SetRunRow } from "../api";
import { HINTS } from "../help";
import { Chip, FilterBar, FilterSelect, Hint } from "../ui";
import { bestOf, day, live, money, pct, secs, value } from "./format";

type Name = (engine: string) => string;
const comboName = (c: { ocr: string; extraction: string }, name: Name) => `${name(c.ocr)} + ${name(c.extraction)}`;

/** How far a run is (1 Dec 2026, board "DDI · Test lab A"): readings done of all, the document and combination under way, time left. */
export function progressOf(run: SetRun, items: number) {
  const per = items || Math.max(0, ...run.results.map((r) => r.documentsPlanned ?? r.documents ?? 0));
  // a combination skipped because its engine is not ready reads nothing and is left out of the total; after a Stop the
  // total stays what was planned, and the combinations not started (also "skipped") read nothing
  const stopped = run.status === "stopped" || run.status === "stopping";
  const unready = stopped ? 0 : run.results.filter((r) => r.skipped && !r.stopped).length;
  const total = per * (run.combos.length - unready);
  const counted = run.results.reduce((n, r) => n + (r.inProgress || r.stopped ? r.documents ?? 0 : r.skipped ? 0 : r.documents ?? per), 0);
  const done = run.rows?.length ? run.rows.length : counted;   // each document read, by every combination
  const at = run.results.findIndex((r) => r.inProgress);
  const combo = at >= 0 ? at + 1 : Math.min(run.results.length + 1, run.combos.length);
  const current = at >= 0 ? (run.results[at].documents ?? 0) + 1 : 1;
  // the seconds a document has taken so far (the combination under way first: a local AI model is far slower than OCR)
  const rows = run.rows ?? [];
  const now = rows.filter((r) => at >= 0 && r.label === run.results[at].label);
  const sample = now.length ? now : rows;
  const each = sample.length ? sample.reduce((n, r) => n + r.seconds, 0) / sample.length : null;
  const left = each === null ? null : Math.max(0, total - done) * each;
  return { per, total, done: Math.min(done, total), combo, current: Math.min(current, per || current), left };
}

const minutes = (s: number | null) => s === null ? "working out the time left" : s < 90 ? "about a minute left" : s < 3600 ? `about ${Math.round(s / 60)} min left`
  : `about ${Math.floor(s / 3600)} h ${Math.round((s % 3600) / 60)} min left`;

/** A run's results: progress and Stop while it runs, one row per engine combination (the best marked once all are done), accuracy per field, and the documents. */
export function RunResults({ run, name, fieldLabel, items = 0, onStop, stopping = false }: { run: SetRun; name: Name; fieldLabel: (key: string) => string;
  /** Documents in the set (each combination reads them all). */
  items?: number;
  /** Stop the run (absent: no Stop button). */
  onStop?: () => void; stopping?: boolean }) {
  const results = run.results;
  const p = progressOf(run, items);
  const isStopping = stopping || run.status === "stopping";
  const under = run.combos[p.combo - 1];
  return (
    <div className="df-stack">
      {live(run) && (
        <section className="df-run-strip" role="status" aria-label="Run in progress">
          <div className="df-head-row">
            <Chip tone="info">{isStopping ? "Stopping" : "Running"}</Chip>
            <b>{isStopping ? `Finishing document ${p.current} of ${p.per}, then stopping`
              : `Reading document ${p.current} of ${p.per} with combination ${p.combo} of ${run.combos.length}${under ? ": " + comboName(under, name) : ""}`}</b>
            <span className="df-grow" />
            <span className="df-muted">Started {day(run.createdAt)}{run.startedBy ? " by " + run.startedBy : ""}</span>
            {onStop && <Button kind="danger" disabled={isStopping} onClick={onStop}>{isStopping ? "Stopping…" : "Stop"}</Button>}
          </div>
          <div className="df-head-row">
            <span className="df-bar" role="progressbar" aria-label="Readings done" aria-valuemin={0} aria-valuemax={p.total} aria-valuenow={p.done}>
              <span style={{ width: p.total ? `${Math.round((100 * p.done) / p.total)}%` : "0%" }} /></span>
            <span style={{ whiteSpace: "nowrap" }}><b>{p.done} of {p.total}</b> readings · {minutes(p.left)}</span>
          </div>
          <div className="df-small">Stop finishes the document being read, keeps what is done and marks the run Stopped. This page updates by itself.</div>
        </section>
      )}
      {run.status === "stopped" && (
        <div className="df-card df-pad" role="status"><Chip tone="mute">Stopped</Chip> Stopped at {p.done} of {p.total} readings{run.finishedAt ? " · " + day(run.finishedAt) : ""}; the results so far are kept.</div>
      )}
      {run.status === "failed" && <div className="df-alert" role="alert"><b>The run stopped.</b> {run.error}</div>}
      {(results.length > 0 || live(run)) && <Summary results={results} waiting={live(run) ? run.combos.slice(results.length) : []} final={run.status === "completed"} running={live(run)} name={name} started={run.createdAt} />}
      {results.some((r) => r.byField && Object.keys(r.byField).length) && <ByField results={results} name={name} fieldLabel={fieldLabel} />}
      {(run.rows?.length ?? 0) > 0 && <Rows rows={run.rows!} name={name} fieldLabel={fieldLabel} />}
    </div>
  );
}

const Best = () => <span className="df-best"><Chip tone="ok" dot={false}>Best</Chip></span>;

function Summary({ results, waiting, final, running, name, started }: { results: ComboResult[]; waiting: Combo[]; final: boolean; running: boolean; name: Name; started: string }) {
  // Best only once every combination is done: figures part-way through would mislead
  const none = () => new Set<ComboResult>();
  const best = final ? {
    accuracy: bestOf(results, (r) => r.fieldAccuracy), straight: bestOf(results, (r) => r.straightThrough),
    wrong: bestOf(results, (r) => r.wronglyAutoApprovedRate, true), cost: bestOf(results, (r) => r.costPer1000PagesUsd, true),
    speed: bestOf(results, (r) => r.secondsPerPage, true),
  } : { accuracy: none(), straight: none(), wrong: none(), cost: none(), speed: none() };
  const sofar = (r: ComboResult) => r.inProgress || r.stopped ? <span className="df-small"> of {r.documents ?? 0}</span> : null;
  const progress = (r: ComboResult) => r.inProgress ? <Chip tone="info" dot={false}>Reading · {r.documents ?? 0} of {r.documentsPlanned ?? "?"}</Chip>
    : r.stopped ? <Chip tone="mute" dot={false}>Stopped · {r.documents ?? 0} of {r.documentsPlanned ?? "?"}</Chip>
    : r.skipped ? <Chip tone="mute" dot={false}>Skipped</Chip> : <Chip tone="ok" dot={false}>Done · {r.documents ?? 0}</Chip>;
  const cell = (text: ReactNode, isBest: boolean, tone?: string) =>
    <td className={`df-right df-num${tone ? " " + tone : ""}`}>{text}{isBest && <Best />}</td>;
  return (
    <section className="df-card" aria-label="Results by combination" style={{ overflow: "hidden" }}>
      <FilterBar><b>Results by combination</b><span className="df-muted">run {day(started)}{running ? " · so far; Best is marked when every combination is done" : ""}</span></FilterBar>
      <div className="df-table-wrap">
        <table className="df-table" style={{ minWidth: 820 }}>
          <thead><tr><th>Engines (OCR + fields)</th><th className="df-right">Field accuracy</th><th className="df-right">Straight through</th>
            <th className="df-right">Wrongly auto-approved<Hint about="Wrongly auto-approved" text={HINTS.wronglyAutoApproved} /></th>
            <th className="df-right">Cost per 1,000 pages</th><th className="df-right">Seconds per page</th><th>Progress</th></tr></thead>
          <tbody>
            {results.map((r) => (
              <tr key={r.label}>
                <td><b>{comboName(r, name)}</b>{r.errors ? <div className="df-small df-text-bad">{r.errors} document{r.errors > 1 ? "s" : ""} could not be read</div> : null}</td>
                {r.skipped ? <td colSpan={5} className="df-muted">Skipped: {r.skipped}</td> : <>
                  {cell(<>{pct(r.fieldAccuracy)}{sofar(r)}</>, best.accuracy.has(r))}
                  {cell(<>{pct(r.straightThrough)}{sofar(r)}</>, best.straight.has(r))}
                  {cell(<>{r.wronglyAutoApproved ?? 0} <span className="df-small">({pct(r.wronglyAutoApprovedRate)})</span></>, best.wrong.has(r), r.wronglyAutoApproved ? "df-text-bad" : undefined)}
                  {cell(<>{money(r.costPer1000PagesUsd)}{r.costKnown === false && <span className="df-small" title="An engine has no list price"> + contract</span>}</>, best.cost.has(r))}
                  {cell(secs(r.secondsPerPage), best.speed.has(r))}
                </>}
                <td>{progress(r)}</td>
              </tr>
            ))}
            {waiting.map((c, i) => (
              <tr key={"w" + i}><td><b>{comboName(c, name)}</b></td>{[0, 1, 2, 3, 4].map((k) => <td key={k} className="df-right df-muted">—</td>)}
                <td><Chip tone="mute" dot={false}>Waiting</Chip></td></tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}

function ByField({ results, name, fieldLabel }: { results: ComboResult[]; name: Name; fieldLabel: (key: string) => string }) {
  const ran = results.filter((r) => !r.skipped && r.byField);
  const fields = [...new Set(ran.flatMap((r) => Object.keys(r.byField!)))];
  return (
    <section className="df-card" aria-label="Accuracy per field" style={{ overflow: "hidden" }}>
      <FilterBar><b>Accuracy per field</b></FilterBar>
      <div className="df-table-wrap">
        <table className="df-table">
          <thead><tr><th>Field</th>{ran.map((r) => <th key={r.label} className="df-right">{comboName(r, name)}</th>)}</tr></thead>
          <tbody>
            {fields.map((f) => {
              const best = bestOf(ran, (r) => r.byField![f]);
              return (
                <tr key={f}>
                  <td>{fieldLabel(f)}</td>
                  {ran.map((r) => {
                    const v = r.byField![f];
                    return <td key={r.label} className={`df-right df-num${v !== undefined && v < 0.9 ? " df-text-bad" : ""}`}>{pct(v)}{best.has(r) && best.size < ran.length && <Best />}</td>;
                  })}
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </section>
  );
}

const outcome = (r: SetRunRow) =>
  r.error ? <Chip tone="bad">Could not read: {r.error}</Chip>
    : r.wronglyAutoApproved ? <Chip tone="bad">Wrongly auto-approved</Chip>
    : r.straightThrough ? <Chip tone="ok">Straight through</Chip> : <Chip tone="warn">To review</Chip>;

function Rows({ rows, name, fieldLabel }: { rows: SetRunRow[]; name: Name; fieldLabel: (key: string) => string }) {
  const [show, setShow] = useState<"wrong" | "all">("wrong");
  const wrong = (r: SetRunRow) => !!r.error || Object.values(r.fields).some((f) => !f.ok);
  const shown = rows.filter((r) => show === "all" || wrong(r));
  return (
    <section className="df-card" aria-label="Documents read" style={{ overflow: "hidden" }}>
      <FilterBar count={`${shown.length} of ${rows.length} readings`}>
        <b>Documents read</b>
        <FilterSelect label="Show" value={show} onChange={setShow} options={[{ value: "wrong", label: "Only with a wrong field" }, { value: "all", label: "All" }]} />
      </FilterBar>
      {shown.length ? (
        <div className="df-table-wrap">
          <table className="df-table" style={{ minWidth: 820 }}>
            <thead><tr><th>Document</th><th>Engines</th><th>Wrong fields</th><th>Result</th><th className="df-right">Time</th></tr></thead>
            <tbody>
              {shown.map((r) => {
                const bad = Object.entries(r.fields).filter(([, f]) => !f.ok);
                return (
                  <tr key={r.itemId + r.label} className={r.wronglyAutoApproved ? "df-row-flag" : undefined}>
                    <td><b>{r.fileName}</b>{r.tags.length > 0 && <div className="df-small">{r.tags.join(", ")}</div>}</td>
                    <td className="df-muted">{comboName(r, name)}</td>
                    <td>{bad.length ? <ul className="df-wrong">{bad.map(([k, f]) => (
                      <li key={k}><b>{fieldLabel(k)}</b>: right <span className="df-num" dir="auto">{value(f.want)}</span>, read <span className="df-num df-text-bad" dir="auto">{value(f.got)}</span></li>
                    ))}</ul> : <span className="df-muted">None</span>}</td>
                    <td>{outcome(r)}</td>
                    <td className="df-right df-num">{secs(r.seconds)}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      ) : <div className="df-empty">Every field was read right.</div>}
    </section>
  );
}
