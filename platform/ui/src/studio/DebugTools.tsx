import { useEffect, useState, useSyncExternalStore } from "react";
import { errorText } from "../api/client";
import type { EvalResult, Flow, StudioApi } from "../api/client";
import { Button, IconButton, TextInput } from "../components";
import { parseLoose, showValue } from "./flowEdit";
import type { LiveRun } from "./RunPanel";
import { varRef } from "./variables";

/*
 * Phase 2.6: the debugger's Watch list and Evaluate box, and changing a variable at a pause, in the Output dock.
 * Every value comes from the Studio server already masked (private variables, credentials and the run's secrets show
 * as ****); nothing here decides what may be shown.
 */

/** The Watch list of each agent, kept in this browser (P1) and shared by the Watch tab and "Add to Watch". */
const listeners = new Set<() => void>();
const cache = new Map<string, string[]>();
const storeKey = (agent: string) => "ooa.studio.debug.watch." + agent;

function readWatch(agent: string): string[] {
  if (!cache.has(agent)) {
    let v: string[] = [];
    try { const raw = localStorage.getItem(storeKey(agent)); if (raw) { const p = JSON.parse(raw); if (Array.isArray(p)) v = p.map(String); } } catch { /* not remembered */ }
    cache.set(agent, v);
  }
  return cache.get(agent)!;
}

export function writeWatch(agent: string, list: string[]) {
  cache.set(agent, list);
  try { localStorage.setItem(storeKey(agent), JSON.stringify(list)); } catch { /* not remembered; still works */ }
  listeners.forEach((l) => l());
}

/** Forgets the cached lists (tests clear localStorage between cases). */
export function resetWatchCache() { cache.clear(); }

export function useWatchList(agent: string): [string[], (next: string[]) => void] {
  const list = useSyncExternalStore((l) => { listeners.add(l); return () => listeners.delete(l); }, () => readWatch(agent));
  return [list, (next) => writeWatch(agent, next)];
}

/** A key that changes each time the run stops again (a new step, or new events since the last stop). */
const pauseKey = (run: LiveRun | null) => run?.stopped ? run.id + ":" + run.stopped.stepId + ":" + run.events.length : "";

function Result({ r }: { r: EvalResult }) {
  if (r.error) return <span className="st-eval-error">{r.error.message}</span>;
  return <span className="ui-mono">{r.value === null ? "null" : showValue(r.value)}</span>;
}

/** The Watch tab: expressions worked out again at every pause; add, remove and reorder them. */
export function WatchPanel({ api, run, agent }: { api: StudioApi; run: LiveRun | null; agent: string }) {
  const [list, setList] = useWatchList(agent);
  const [draft, setDraft] = useState("");
  const [results, setResults] = useState<Record<string, EvalResult>>({});
  const key = pauseKey(run);
  const joined = list.join("\n");
  useEffect(() => {
    if (!key || !run || !list.length) { setResults({}); return; }
    let live = true;
    api.evaluate(run.id, list).then((rs) => { if (live) setResults(Object.fromEntries(rs.map((r) => [r.expression, r]))); },
      (e) => { if (live) setResults(Object.fromEntries(list.map((x) => [x, { expression: x, error: { code: "", message: errorText(e) } }]))); });
    return () => { live = false; };
  }, [key, joined]);   // eslint-disable-line react-hooks/exhaustive-deps
  const add = () => { const t = draft.trim(); if (t && !list.includes(t)) setList([...list, t]); setDraft(""); };
  const move = (i: number, d: number) => { const n = [...list]; [n[i], n[i + d]] = [n[i + d], n[i]]; setList(n); };
  return (
    <div className="st-watch" role="region" aria-label="Watch">
      <form className="st-pad st-row-tight" onSubmit={(e) => { e.preventDefault(); add(); }}>
        <TextInput mono aria-label="Expression to watch" placeholder="Add an expression, for example $total * 2" value={draft} onChange={(e) => setDraft(e.target.value)} />
        <Button kind="secondary" type="submit" disabled={!draft.trim()}>Add</Button>
      </form>
      {!list.length ? <p className="st-muted st-pad">No expressions yet. They are worked out each time a debugged run stops.</p>
        : <table className="st-table st-values" aria-label="Watched expressions"><tbody>
          {list.map((x, i) => <tr key={x}>
            <th scope="row" className="ui-mono">{x}</th>
            <td>{!run?.stopped ? <span className="st-muted">Not stopped</span> : results[x] ? <Result r={results[x]} /> : <span className="st-muted">…</span>}</td>
            <td className="st-watch-tools">
              <IconButton icon="up" label={"Move " + x + " up"} disabled={i === 0} onClick={() => move(i, -1)} />
              <IconButton icon="down" label={"Move " + x + " down"} disabled={i === list.length - 1} onClick={() => move(i, 1)} />
              <IconButton icon="close" label={"Remove " + x} onClick={() => setList(list.filter((y) => y !== x))} />
            </td>
          </tr>)}
        </tbody></table>}
    </div>
  );
}

/**
 * The Debug values tab: an Evaluate box at the top (Enter works it out; "Add to Watch" keeps it), then the values at
 * the pause, each changeable (not credentials, and not values shown as ****).
 */
export function DebugValuesPanel({ api, run, agent, flow }: { api: StudioApi; run: LiveRun | null; agent: string; flow: Flow }) {
  const [list, setList] = useWatchList(agent);
  const [expr, setExpr] = useState("");
  const [result, setResult] = useState<EvalResult | null>(null);
  const [editing, setEditing] = useState<{ name: string; text: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const key = pauseKey(run);
  useEffect(() => { setResult(null); setEditing(null); setError(null); }, [key]);
  if (!run?.stopped) return <p className="st-muted st-pad">Values show here while a debugged run is stopped at a step. Press Debug, with a breakpoint on a step (F9).</p>;
  const vars = Object.entries(run.stopped.variables ?? {});
  const typeOf = (name: string) => (flow.variables ?? []).find((v) => v.name === name)?.type;
  const evaluate = () => {
    const t = expr.trim();
    if (!t) return;
    api.evaluate(run.id, [t]).then((rs) => setResult(rs[0] ?? null), (e) => setResult({ expression: t, error: { code: "", message: errorText(e) } }));
  };
  const save = () => {
    if (!editing) return;
    const value = typeOf(editing.name) === "String" ? editing.text : parseLoose(editing.text) ?? null;
    api.setDebugVariable(run.id, editing.name, value).then(() => { setEditing(null); setError(null); }, (e) => setError(errorText(e)));
  };
  return (
    <div className="st-debug-values">
      <form className="st-pad st-row-tight" onSubmit={(e) => { e.preventDefault(); evaluate(); }}>
        <TextInput mono aria-label="Expression to evaluate" placeholder="Evaluate, for example $rows[0].name" value={expr} onChange={(e) => setExpr(e.target.value)} />
        <Button kind="secondary" type="submit" disabled={!expr.trim()}>Evaluate</Button>
        <Button kind="plain" disabled={!expr.trim() || list.includes(expr.trim())} onClick={() => setList([...list, expr.trim()])}>Add to Watch</Button>
      </form>
      {result && <p className="st-pad st-eval-result" role="status" aria-label="Result"><Result r={result} /></p>}
      {error && <p className="st-pad st-eval-error" role="alert">{error}</p>}
      <table className="st-table st-values" aria-label="Values at the pause"><tbody>
        {vars.map(([k, v]) => {
          const locked = typeOf(k) === "Credential" || v === "****";
          return <tr key={k}><th scope="row">{varRef(k)}</th>
            <td>{editing?.name === k
              ? <form className="st-row-tight" onSubmit={(e) => { e.preventDefault(); save(); }}>
                  <TextInput mono autoFocus aria-label={"New value of " + varRef(k)} value={editing.text} onChange={(e) => setEditing({ name: k, text: e.target.value })}
                    onKeyDown={(e) => { if (e.key === "Escape") setEditing(null); }} />
                  <Button kind="secondary" type="submit">Set</Button>
                  <Button kind="plain" onClick={() => setEditing(null)}>Cancel</Button>
                </form>
              : <span className="ui-mono">{showValue(v)}</span>}</td>
            <td className="st-watch-tools">{!locked && editing?.name !== k &&
              <Button kind="plain" onClick={() => setEditing({ name: k, text: v === null || v === undefined ? "" : showValue(v) })} aria-label={"Change " + varRef(k)}>Change</Button>}</td>
          </tr>;
        })}
        {!vars.length && <tr><td className="st-empty">No values yet.</td></tr>}
      </tbody></table>
    </div>
  );
}
