import { useCallback, useEffect, useState } from "react";
import type { CrApi, CrUser, RunWait } from "../api/cr";
import { Button, ChoiceFilter, Pager, TextInput, PageError } from "../components";
import { RefreshButton, rowClick, when } from "./ListParts";

/**
 * Agent activity > Suspended (gap G36, long-running agents): runs that ended for now to wait for a time, a Task inbox
 * task, a work item, another run or a call to their callback URL, with what each waits for and until when. A new run
 * carries on from the waiting step when the wait is over. People who may stop runs (runs.stop) resume one at once or
 * stop it (which cancels its wait), asked first; both are audited by One CommandCenter.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const agentName = (path: string) => path.split("/").pop()!.replace(/\.(flow|process)\.json$/, "");

/** What a wait is for, in words (a wait from the waits list, or a run's waiting_for in Agent activity). */
export function waitsFor(w: Pick<RunWait, "kind" | "ref"> & { resume_at?: string | null }) {
  switch (w.kind) {
    case "time": return "A time: " + when(w.resume_at ?? w.ref ?? "");
    case "task": return "Task " + (w.ref ?? "") + " to be done";
    case "queue_item": return "Work item " + (w.ref ?? "") + " to end";
    case "job": return "Run " + (w.ref ?? "") + " to end";
    case "callback": return "A call to its callback URL";
    default: return w.kind;
  }
}

const KIND_LABEL: Record<string, string> = { time: "A time", task: "A task", queue_item: "A work item", job: "Another run", callback: "A callback" };
const SIZE = 50;

/** A result typed as a JSON object, or null when the text is empty; an error message when it is not an object. */
export function resultOf(text: string): { value: Record<string, unknown> | null } | { error: string } {
  if (!text.trim()) return { value: null };
  try {
    const v = JSON.parse(text);
    return v && typeof v === "object" && !Array.isArray(v) ? { value: v as Record<string, unknown> } : { error: "The result is a JSON object, such as {\"approved\": true}." };
  } catch { return { error: "The result is not valid JSON: write it as {\"approved\": true}." }; }
}

/**
 * Run review R13: the suspended runs paged, searched and filtered on the server (what they wait for, times out within
 * 24 hours), selected for Resume now or Stop on many at once, and Resume now with an optional result for the wait.
 */
export function SuspendedRuns({ api, user, onNotice, onOpen }: { api: CrApi; user: CrUser; onNotice: (t: string) => void; onOpen: (runId: string) => void }) {
  const [list, setList] = useState<RunWait[] | null>(null);
  const [total, setTotal] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState("");
  const [kinds, setKinds] = useState<string[]>([]);
  const [soon, setSoon] = useState(false);
  const [page, setPage] = useState(1);
  const [selected, setSelected] = useState<string[]>([]);
  const [ask, setAsk] = useState<{ waits: RunWait[]; what: "resume" | "stop" } | null>(null);
  const [result, setResult] = useState("");
  const control = user.permissions.includes("runs.stop");
  const key = JSON.stringify({ q: q.trim(), kind: kinds.join(","), soon: soon ? "24" : "", sort: soon ? "soon" : "", offset: String((page - 1) * SIZE), limit: String(SIZE) });
  const load = useCallback(async () => {
    try {
      const r = await api.runWaitsPage(JSON.parse(key));
      setList(r.waits); setTotal(r.total); setError(null);
      setSelected((s) => s.filter((id) => r.waits.some((w) => w.id === id)));
    } catch (e) { setError(message(e)); }
  }, [api, key]);
  useEffect(() => { const t = setTimeout(load, q.trim() ? 250 : 0); const every = setInterval(() => { if (!ask) load(); }, 10000); return () => { clearTimeout(t); clearInterval(every); }; }, [load]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { setPage(1); }, [q, kinds, soon]);
  const shown = list ?? [];
  const chosen = shown.filter((w) => selected.includes(w.id));
  const parsed = resultOf(result);
  const act = async ({ waits, what }: { waits: RunWait[]; what: "resume" | "stop" }) => {
    if ("error" in parsed && what === "resume") { setError(parsed.error); return; }
    const value = "value" in parsed ? parsed.value ?? undefined : undefined;
    try {
      if (waits.length === 1) {
        const w = waits[0];
        if (what === "resume") { const r = await api.resumeRunWait(w.id, value); onNotice("Resumed " + agentName(w.bot_path) + " as run " + r.run_id + "."); }
        else { await api.cancelRunWait(w.id); onNotice("Stopped the suspended run of " + agentName(w.bot_path) + "; its wait is cancelled."); }
      } else {
        const r = await api.runWaitsBulk(waits.map((w) => w.id), what, value);
        const bad = r.results.filter((x) => !x.ok);
        onNotice((what === "resume" ? "Resumed " : "Stopped ") + r.changed + " of " + waits.length + " suspended runs." + (bad.length ? " Not done: " + bad.map((x) => x.id + " (" + x.error + ")").join(", ") + "." : ""));
      }
      setAsk(null); setResult(""); setSelected([]); load();
    } catch (e) { setAsk(null); setError(message(e)); }
  };
  const cols = control ? 8 : 6;
  const names = (ws: RunWait[]) => ws.length === 1 ? agentName(ws[0].bot_path) : ws.length + " suspended runs";

  return (
    <>
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search suspended runs" placeholder="Search agent, run id or user" value={q} onChange={(e) => setQ(e.target.value)} /></span>
          <ChoiceFilter label="Waits for" value={kinds} onChange={setKinds} options={Object.entries(KIND_LABEL).map(([value, label]) => ({ value, label }))} />
          <label className={"cc-chip st-check-line" + (soon ? " is-on" : "")}><input type="checkbox" checked={soon} onChange={(e) => setSoon(e.target.checked)} /> Times out within 24 hours</label>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {control && chosen.length > 0 && !ask && <div className="cc-list-bulk" role="toolbar" aria-label="Suspended run actions">
          <strong>{chosen.length} selected</strong>
          <Button kind="secondary" onClick={() => setAsk({ waits: chosen, what: "resume" })}>Resume now</Button>
          <Button kind="secondary" onClick={() => setAsk({ waits: chosen, what: "stop" })}>Stop</Button>
          <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button></div>}
        {ask && <div className="cc-list-bulk cc-wait-ask" role="alert">
          <span>{ask.what === "resume" ? "Resume " + names(ask.waits) + " now? A new run carries on from the waiting step as if the wait were over."
            : "Stop " + (ask.waits.length === 1 ? "the suspended run of " + names(ask.waits) : names(ask.waits)) + "? " + (ask.waits.length === 1 ? "Its wait is" : "Their waits are") + " cancelled and " + (ask.waits.length === 1 ? "it" : "they") + " will not carry on."}</span>
          {ask.what === "resume" && <span className="cc-wait-result"><TextInput aria-label="Result for the wait (optional JSON)" mono placeholder='Result, optional: {"approved": true}' value={result}
            onChange={(e) => setResult(e.target.value)} />{"error" in parsed && <span className="cc-err" role="note">{parsed.error}</span>}</span>}
          <Button kind={ask.what === "stop" ? "danger" : "primary"} disabled={ask.what === "resume" && "error" in parsed} onClick={() => act(ask)}>{ask.what === "resume" ? "Resume now" : "Stop"}</Button>
          <Button kind="plain" onClick={() => { setAsk(null); setResult(""); }}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Suspended runs">
            <thead><tr>{control && <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={shown.length > 0 && shown.every((w) => selected.includes(w.id))}
              onChange={(e) => setSelected(e.target.checked ? shown.map((w) => w.id) : [])} /></th>}
              <th scope="col">Agent</th><th scope="col">Waits for</th><th scope="col">Since</th><th scope="col">Times out</th>
              <th scope="col">Started by</th><th scope="col">Runner</th>{control && <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th>}</tr></thead>
            <tbody>
              {shown.map((w) => (
                <tr key={w.id} className={selected.includes(w.id) ? "is-selected" : ""} onClick={rowClick(() => onOpen(w.run_id))}>
                  {control && <td className="cc-check"><input type="checkbox" aria-label={"Select " + agentName(w.bot_path) + " (" + w.run_id + ")"} checked={selected.includes(w.id)}
                    onChange={(e) => setSelected(e.target.checked ? [...selected, w.id] : selected.filter((x) => x !== w.id))} /></td>}
                  <td className="cc-clip" title={w.bot_path + " · run " + w.run_id + (w.step_id ? " · at step " + w.step_id : "")}>
                    <strong>{agentName(w.bot_path)}</strong>{w.version ? <span className="cc-none"> v{w.version}</span> : null}</td>
                  <td className="cc-clip">{waitsFor(w)}</td>
                  <td>{when(w.suspended ?? w.created)}</td>
                  <td>{w.timeout_at ? when(w.timeout_at) : <span className="cc-none">Never</span>}</td>
                  <td>{(w.created_by ?? "") + (w.run_as && w.run_as !== w.created_by ? " as " + w.run_as : "")}</td>
                  <td>{w.device_name ?? ""}</td>
                  {control && <td className="cc-list-menu">
                    <Button kind="secondary" aria-label={"Resume " + agentName(w.bot_path) + " now"} onClick={() => setAsk({ waits: [w], what: "resume" })}>Resume now</Button>{" "}
                    <Button kind="plain" aria-label={"Stop the suspended run of " + agentName(w.bot_path)} onClick={() => setAsk({ waits: [w], what: "stop" })}>Stop</Button></td>}
                </tr>
              ))}
              {list && !shown.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{q.trim() || kinds.length || soon ? "No suspended runs match." : "No run is suspended now."}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {list && <Pager total={total} page={page} size={SIZE} onPage={setPage} note="refreshes every 10 seconds" />}
      </div>
    </>
  );
}
