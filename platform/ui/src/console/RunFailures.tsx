import { useEffect, useState } from "react";
import type { BulkResult, CrApi, RunFailureGroup } from "../api/cr";
import { Button, Dialog } from "../components";
import { bulkProblems, when } from "./ListParts";

const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const name = (path: string) => path.split("/").pop()!.replace(/\.(flow|process)\.json$/, "");

/**
 * Run review R10 (21 Dec 2026): the failed runs the Completed list's filters find, grouped by error, newest group
 * first by size. Each group shows the agents it hit and when it last happened; Show lists its runs, and Run again
 * starts them again (at most 500 a group, asked first, with a result per run).
 */
export function RunFailures({ api, params, canStart, onShow, onClose, onNotice }: { api: CrApi; params: Record<string, string>; canStart: boolean;
  onShow: (text: string) => void; onClose: () => void; onNotice: (t: string) => void }) {
  const [data, setData] = useState<{ groups: RunFailureGroup[]; read: number; more: boolean } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const load = () => api.runFailures(params).then(setData, (e) => setError(message(e)));
  useEffect(() => { load(); }, []);   // eslint-disable-line react-hooks/exhaustive-deps

  const again = async (g: RunFailureGroup) => {
    if (!confirm("Run again the " + g.run_ids.length + " failed run" + (g.run_ids.length === 1 ? "" : "s") + " with " + (g.code ?? "this error") + "?"
      + (g.runs > g.run_ids.length ? " (the newest " + g.run_ids.length + " of " + g.runs + ")" : ""))) return;
    setBusy(g.key);
    const results: BulkResult[] = [];
    for (const id of g.run_ids) {
      try { await api.rerun(id); results.push({ id, ok: true }); } catch (e) { results.push({ id, ok: false, error: message(e) }); }
    }
    setBusy(null);
    onNotice("Started again " + results.filter((r) => r.ok).length + " run" + (results.length === 1 ? "" : "s") + "." + bulkProblems(results));
  };

  return (
    <Dialog open title="Failures by error" width={860} onClose={onClose} footer={<Button kind="primary" onClick={onClose}>Close</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {!data && !error && <p className="cc-none">Reading the failed runs…</p>}
      {data && <>
        <p className="cc-list-hint">{data.read.toLocaleString()} failed run{data.read === 1 ? "" : "s"} in this filter{data.more ? " (the newest 5,000; narrow the filter to see older ones)" : ""}, in {data.groups.length} group{data.groups.length === 1 ? "" : "s"}.</p>
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Failures by error">
            <thead><tr><th scope="col">Error</th><th scope="col" className="cc-num">Runs</th><th scope="col">Agents</th><th scope="col">Last</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {data.groups.map((g) => <tr key={g.key} className="is-static">
                <td className="cc-fill" title={g.message ?? undefined}><strong>{g.code ?? "No code"}</strong>{g.message ? <span className="cc-none"> {g.message.length > 60 ? g.message.slice(0, 60) + "…" : g.message}</span> : null}</td>
                <td className="cc-num">{g.runs.toLocaleString()}</td>
                <td title={g.agents.join(", ")}>{g.agents.slice(0, 2).map(name).join(", ")}{g.agents.length > 2 ? " and " + (g.agents.length - 2) + " more" : ""}</td>
                <td>{when(g.last)}</td>
                <td className="cc-actions">
                  <Button kind="plain" onClick={() => onShow(g.code ?? g.key)}>Show</Button>
                  {canStart && <Button kind="secondary" disabled={busy !== null} onClick={() => { again(g); }}>{busy === g.key ? "Starting…" : "Run again"}</Button>}
                </td>
              </tr>)}
              {!data.groups.length && <tr className="is-static"><td colSpan={5} className="cc-none">No failed runs in this filter.</td></tr>}
            </tbody>
          </table>
        </div>
      </>}
    </Dialog>
  );
}
