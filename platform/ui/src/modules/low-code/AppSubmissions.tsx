import "./consoleApi";
import { useCallback, useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { AppSubmission } from "./consoleApi";
import { PageError, Pager, Select } from "../../components";
import { RefreshButton, when } from "../../console/ListParts";

/**
 * Run review M3/M4 (21 Dec 2026): My submissions, the runs a person started by pressing apps' buttons, newest first,
 * paged on the server: when, the button, how it is going or how it ended, its outputs or error, and the run itself
 * for those who may see it. One app's (appId) or every app's (null). Open ones refresh every 10 seconds.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const OPEN = ["queued", "running", "paused", "suspended"];
const STATUS_WORD: Record<string, string> = { queued: "Waiting for a runner", running: "Running", paused: "Paused", suspended: "Waiting", success: "Finished",
  failed: "Failed", stopped: "Stopped", unknown: "Not known" };
const PILL: Record<string, string> = { success: "is-success", failed: "is-failed", stopped: "is-stopped" };
const STATUS_OPTIONS = [{ value: "", label: "Any status" }, { value: "open", label: "Still running" }, { value: "success", label: "Finished" },
  { value: "failed", label: "Failed" }, { value: "stopped", label: "Stopped" }];
const SIZE = 25;

export const statusWord = (s: string) => STATUS_WORD[s] ?? s;

function Outputs({ o }: { o?: Record<string, unknown> }) {
  const e = Object.entries(o ?? {});
  if (!e.length) return <span className="cc-none">None</span>;
  const text = e.map(([k, v]) => k + ": " + (typeof v === "object" ? JSON.stringify(v) : String(v))).join("; ");
  return <span className="cc-clip" title={text}>{text}</span>;
}

export function AppSubmissionsList({ api, appId, status, onStatus, page, onPage }: { api: CrApi; appId: string | null;
  /** The status filter and the page number, kept by the page that shows the list (in its address). */
  status: string; onStatus: (s: string) => void; page: number; onPage: (n: number) => void }) {
  const [list, setList] = useState<AppSubmission[] | null>(null);
  const [total, setTotal] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(() => api.appSubmissions(appId, { status: status || undefined, offset: (page - 1) * SIZE, limit: SIZE })
    .then((r) => { setList(r.items); setTotal(r.total); setError(null); }, (e) => setError(message(e))), [api, appId, status, page]);
  useEffect(() => { load(); }, [load]);
  const open = (list ?? []).some((s) => OPEN.includes(s.status));
  useEffect(() => { if (!open) return; const t = setInterval(load, 10_000); return () => clearInterval(t); }, [open, load]);
  const cols = appId ? 5 : 6;
  return (
    <div className="cc-list-panel" aria-label="My submissions">
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Submission filters">
          <Select aria-label="Status" value={status} onChange={(e) => onStatus(e.target.value)} options={STATUS_OPTIONS} />
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="My submissions tools"><RefreshButton onClick={load} /></div>
      </div>
      {error && <PageError text={error} />}
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="My submissions">
          <thead><tr><th scope="col">Sent</th>{!appId && <th scope="col">App</th>}<th scope="col">Button</th><th scope="col">Status</th>
            <th scope="col">Result</th><th scope="col">Run</th></tr></thead>
          <tbody>
            {(list ?? []).map((s) => <tr key={s.run_id} className="is-static">
              <td title={s.created}>{when(s.created)}</td>
              {!appId && <td>{s.app_name}</td>}
              <td>{s.button || <span className="cc-none">—</span>}</td>
              <td><span className={"cc-pill " + (PILL[s.status] ?? "is-pending")}><span className="cc-pill-dot" />{statusWord(s.status)}</span>
                {s.ended && <span className="cc-none"> · {when(s.ended)}</span>}</td>
              <td className="cc-fill">{s.error ? <span className="cc-clip" title={s.error}>{s.error}</span> : OPEN.includes(s.status) ? <span className="cc-none">Not yet</span> : <Outputs o={s.outputs} />}</td>
              <td>{s.can_open ? <a className="cc-link" href={"#/activity?run=" + encodeURIComponent(s.run_id)}>Open run</a> : <span className="cc-none" title={s.run_id}>{s.run_id}</span>}</td>
            </tr>)}
            {list && !list.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{status ? "No submissions match." : "Nothing sent yet. Runs you start with an app's buttons are listed here."}</td></tr>}
            {!list && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
      {list && <Pager total={total} page={page} size={SIZE} onPage={onPage} note={open ? "refreshes every 10 seconds" : undefined} />}
    </div>
  );
}
