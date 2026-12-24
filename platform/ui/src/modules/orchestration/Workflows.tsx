import "./consoleApi";
import { useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import type { CrApi, CrUser, TaskFormField } from "../../api/cr";
import type { WorkflowRun, WorkflowRunsPage, WorkflowStepInfo } from "./consoleApi";
import { AgentInputs, Button, ChoiceFilter, choiceParam, choiceText, choicesOf, DateRange, Dialog, Field, FilterSummary, HelpButton, Pager, PrincipalPicker, principalDirectory, Select, TextInput,
  addressQuery, chipsOf, csvCell, periodChip, rangeFrom, rangeParams, setAddressKeys, useListState, useRowsPerPage, type HelpTopic, reportMinor, PageError } from "../../components";
import { RefreshButton, RowMenu, rowClick, when, CloseView } from "../../console/ListParts";
import { FormField } from "../../console/Inbox";
import { PageIntro } from "../../shell/PageIntro";
import { WorkflowDiagram, type StepState } from "./WorkflowDiagram";
import type { Step } from "./flow";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import { takeFocus } from "../../components/takeFocus";

/**
 * Run > Workflow runs (review round, 26 Nov 2026; until then Build > Workflow): workflows are designed in OneAgentStudio (Build), and here they are started and followed.
 * Counts (waiting on a person, late, finished today, failed, stuck) filter the list; each run shows the step it is on, who
 * or what it waits on, and when that is due (Late in red). A run opens beside the list with its steps (done, now, to
 * come; a parallel step's branches inside), the diagram coloured the same way, its history, people's tasks and data.
 * Operators remind the people a run waits on, give its task to someone else, or skip the step (with a reason), each
 * recorded in the audit trail; Cancel stops it.
 *
 * Run review part 2 (W1-W11): only runs of folders the person may see; the list paged, searched, sorted, filtered
 * and counted on the server, kept in the address (#/workflows?view=failed&workflow=…&period=7d&page=2); several runs
 * selected for Remind, Reassign or Cancel with a result per run; CSV; Cancel (with a reason) shown only to the person
 * who started the run or to operators; a failed run's step tried again, or an ended run started again with its data.
 */
type View = "progress" | "finished" | "person" | "late" | "today" | "failed" | "stuck";
const STATUS: Record<string, string> = { running: "Running", waiting: "Waiting", completed: "Completed", failed: "Failed", cancelled: "Cancelled" };
const EVENT: Record<string, string> = { agent_started: "Agent started", agent_finished: "Agent finished", agent_failed: "Agent failed", agent_stopped: "Agent stopped", task_created: "Task given",
  task_completed: "Task done", approved: "Approved", approved_partly: "Approved (more needed)", rejected: "Rejected", decided: "Decided", notified: "Notified", waiting: "Waiting", waited: "Wait over",
  failed: "Failed", cancelled: "Cancelled", ended: "Ended", split: "Branches started", joined: "Branches joined", branch_failed: "A branch failed", subflow_started: "Sub-workflow started",
  subflow_finished: "Sub-workflow finished", escalated: "Escalated (late)", reminded: "Reminded", reassigned: "Reassigned", skipped: "Step skipped",
  retried: "Failed step tried again", restarted: "Started again as a new run", restarted_from: "Started again from an earlier run" };
const flowName = (p: string) => p.split("/").pop()!.replace(/\.process\.json$/, "");
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const going = (r: WorkflowRun) => r.status === "running" || r.status === "waiting";
const PILL: Record<string, string> = { running: "active", waiting: "pending", completed: "success", failed: "failed", cancelled: "stopped" };
const who = (w?: string | null) => (w ?? "").split(",").map((x) => x.trim().replace(/^(user|role|perm):/, "")).filter(Boolean).join(", ");
/** What a run waits on, in words: people by name, a time as a local time, an agent's run without its id. */
const waitsOn = (r: WorkflowRun) => r.waiting_kind === "agent" ? "its agent's run"
  : r.waiting_kind === "time" && r.waiting_on ? "until " + when(r.waiting_on.replace(/^until /, "")) : who(r.waiting_on);
const why = (r: WorkflowRun) => r.error ? (r.error.code ? r.error.code + ": " : "") + (r.error.message ?? "") : "";
const plural = (n: number, one: string, many: string) => n + " " + (n === 1 ? one : many);

/** The list in the address: view (a tab or a count), filters, sort and page. */
const LIST_KEYS = ["view", "q", "workflow", "status", "period", "from", "to", "sort", "page"] as const;
const COUNTS: [View, string][] = [["person", "Waiting on a person"], ["late", "Late"], ["today", "Finished today"], ["failed", "Failed"], ["stuck", "Stuck"]];
const VIEWS: View[] = ["progress", "finished", "person", "late", "today", "failed", "stuck"];
const rangeOf = (f: Record<string, string>) => rangeFrom(f.period, f.from, f.to, { key: "any" });

const HELP: HelpTopic = { title: "Workflow runs",
  about: "Workflows chain agents, people and decisions. Design them in OneAgentStudio (Build) and put them live, then start and follow them here; "
    + "people get their steps in the Task inbox. You see the runs of folders you may see. The list refreshes every 10 seconds.",
  items: [
    { name: "Start a workflow", text: "Choose a live workflow, fill in its start form or give starting data as JSON, and add a reference to find the "
      + "request again (the workflow's run title gives one when you leave it empty). Needs permission to start runs in the workflow's folder." },
    { name: "Counts", text: "Waiting on a person, Late, Finished today, Failed and Stuck (the server could not move the run on): click one to show only those runs; click it again to show all in progress." },
    { name: "Search and filters", text: "Search the reference, run id, workflow, step or who started it; narrow by workflow, status and when the run started. The address keeps them, so a link opens the same list." },
    { name: "Now at and Waiting on", text: "The step the run is on, and the people its open task is with (or the runner, agent, time or branches it waits for)." },
    { name: "Due", text: "When the open task is due; Late in red once that has passed. A step can remind people or hand the task on by itself when late." },
    { name: "Open", text: "Opens the run beside the list: its steps, diagram, history, people's tasks and data (sensitive fields masked). Clicking the row does the same." },
    { name: "Select runs", text: "Tick runs to remind the people they wait on, give their tasks to someone else, or cancel them with a reason, all at once. Each run is checked on its own; the notice says which were not done and why." },
    { name: "Remind, Reassign and Skip step", text: "For operators (permission to stop runs in the workflow's folder): tell the people again, give the open task to someone else, or "
      + "leave the step and go on (with a reason). Each is kept in the run's history and the audit trail." },
    { name: "Retry failed step, Restart", text: "For operators: a failed run goes back to the step it failed at and carries on with its data; Restart starts an ended run again as a new run with the data it began with. Both ask for a reason." },
    { name: "Cancel run…", text: "Stops a run that is still going, with a reason. Shown to the person who started it and to operators. Its open tasks are withdrawn from the Task inbox." },
    { name: "Export CSV", text: "Saves the runs that match (or the ones selected) as a CSV file." },
  ] };

const HELP_RUN: HelpTopic = { title: "Workflow run",
  about: "One run of a workflow: its steps, what happened at each, the tasks given to people and its data. It refreshes every 5 seconds.",
  items: [
    { name: "Steps", text: "Every step of the workflow: done, the one it is on now (with who has its task), failed, skipped or still to come. A parallel step lists its branches." },
    { name: "Diagram", text: "The same steps drawn as in OneAgentStudio, coloured by what happened." },
    { name: "History", text: "Everything that happened in order: agents started and finished, tasks given and done, approvals, decisions, escalations, retries." },
    { name: "People's tasks", text: "The tasks given to people in this run, who has each, when each is due, and how and when it was done." },
    { name: "Data", text: "The run's data as it is now, with the labels of the workflow's forms. Fields marked sensitive, or named like a password or token, are masked." },
  ] };

/** A question asked before acting on runs: the action, the runs, and the reason or person it needs. */
type Ask = { what: "cancel" | "retry" | "restart" | "remind" | "reassign"; runs: WorkflowRun[] };
const ASK_TEXT: Record<Ask["what"], { verb: string; reason: "required" | "optional" | "none" }> = {
  cancel: { verb: "Cancel", reason: "required" }, retry: { verb: "Retry failed step", reason: "required" }, restart: { verb: "Restart", reason: "required" },
  remind: { verb: "Remind", reason: "none" }, reassign: { verb: "Reassign", reason: "optional" } };

export function Workflows({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const list = useListState({ page: "workflows", keys: LIST_KEYS, defaults: { view: "progress" }, text: ["q"] });
  const f = list.values;
  const view: View = VIEWS.includes(f.view as View) ? f.view as View : "progress";
  const [size, setSize] = useRowsPerPage("workflows", 50);
  const [data, setData] = useState<WorkflowRunsPage | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [dialog, setDialog] = useState<null | { kind: "start" } | { kind: "run"; id: string }>(() => {
    const id = addressQuery().get("run");   // #/workflows?run=<id> (the bell's notice of a stuck run) opens that run
    return id ? { kind: "run", id } : null;
  });
  useEffect(() => { setAddressKeys("workflows", { run: dialog?.kind === "run" ? dialog.id : null }); }, [dialog]);
  const [ask, setAsk] = useState<Ask | null>(null);
  const [reason, setReason] = useState("");
  const [to, setTo] = useState("");
  const can = (p: string) => user.permissions.includes(p);
  const operator = can("runs.stop");
  const params = { view, q: (f.q ?? "").trim(), workflow: choiceParam(f.workflow), status: choiceParam(f.status), sort: f.sort ?? "", ...rangeParams(rangeOf(f)),
    offset: String((list.page - 1) * size), limit: String(size) };
  const paramKey = JSON.stringify(params);
  const load = useCallback(async () => {
    try {
      const d = await api.workflowRunsPage(JSON.parse(paramKey));
      setData(d); setError(null);
      setSelected((s) => s.filter((id) => d.runs.some((r) => r.id === id)));
    } catch (e) { setError(message(e)); }
  }, [api, paramKey]);
  useEffect(() => { const t = setTimeout(load, params.q ? 250 : 0); return () => clearTimeout(t); }, [load]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { const t = setInterval(() => { if (!dialog && !ask) load(); }, 10_000); return () => clearInterval(t); }, [load, dialog, ask]);
  const runs = data?.runs ?? [];
  const counts = data?.counts ?? {};
  const chosen = runs.filter((r) => selected.includes(r.id));
  const label = (r: WorkflowRun) => r.reference || flowName(r.path);
  const mayCancel = (r: WorkflowRun) => going(r) && (operator || r.started_by === user.username);   // W10: as the server allows
  const rowMenu = (r: WorkflowRun) => [{ key: "open", label: "Open", onSelect: () => setDialog({ kind: "run", id: r.id }) },
    ...(operator && r.status === "failed" ? [{ key: "retry", label: "Retry failed step…", onSelect: () => setAsk({ what: "retry", runs: [r] }) }] : []),
    ...(operator && !going(r) ? [{ key: "restart", label: "Restart with same data…", onSelect: () => setAsk({ what: "restart", runs: [r] }) }] : []),
    ...(mayCancel(r) ? [{ key: "cancel", label: "Cancel run…", separatorBefore: true, onSelect: () => setAsk({ what: "cancel", runs: [r] }) }] : [])];
  const progress = view === "progress" || view === "person" || view === "late" || view === "stuck";
  const flows = data?.workflows ?? [];
  const chips = chipsOf(list, [
    { key: "q", label: "Search", text: (v) => v },
    { key: "workflow", label: "Workflow", options: flows.map((p) => ({ value: p, label: flowName(p) })) },
    { key: "status", label: "Status", options: Object.entries(STATUS).map(([value, label]) => ({ value, label })) },
    { key: "period", label: "Started", text: () => periodChip(rangeOf(f)), also: ["from", "to"] },
  ]);
  const sortTh = (k: string, l: string) => {
    const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
    return <th scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
      <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + l.toLowerCase()}
        onClick={() => list.set({ sort: on && !desc ? "-" + k : on ? "" : k, page: "" })}>{l}</button></th>;
  };

  const act = async (a: Ask) => {
    const spec = ASK_TEXT[a.what], r0 = a.runs[0];
    if (spec.reason === "required" && !reason.trim()) return;
    try {
      if (a.runs.length > 1 && (a.what === "cancel" || a.what === "remind" || a.what === "reassign")) {
        const res = await api.workflowRunsBulk(a.runs.map((r) => r.id), a.what, reason.trim() || undefined, to.trim() || undefined);
        const bad = res.results.filter((x) => !x.ok);
        onNotice(spec.verb + ": done on " + res.done + " of " + plural(a.runs.length, "run", "runs") + "."
          + (bad.length ? " Not done: " + bad.map((x) => (x.reference ?? x.id) + " (" + x.error + ")").join(", ") + "." : ""));
      } else if (a.what === "cancel") { await api.cancelWorkflow(r0.id, reason.trim()); onNotice("Cancelled the run " + label(r0) + "."); }
      else if (a.what === "retry") { const x = await api.retryWorkflow(r0.id, reason.trim()); onNotice("The run " + label(r0) + " tries its step " + x.stage + " again."); }
      else if (a.what === "restart") { const x = await api.restartWorkflow(r0.id, reason.trim()); onNotice("Started " + label(r0) + " again as run " + x.id + "."); setDialog({ kind: "run", id: x.id }); }
      else if (a.what === "remind") { const x = await api.remindWorkflow(r0.id); onNotice("Reminded the people with " + plural(x.tasks, "open task", "open tasks") + "."); }
      else { await api.reassignWorkflow(r0.id, to.trim(), reason.trim() || undefined); onNotice("Gave the task of " + label(r0) + " to " + who(to) + "."); }
      setAsk(null); setReason(""); setTo(""); setSelected([]); load();
    } catch (e) { setError(message(e)); }
  };

  const exportCsv = async () => {
    // the runs selected, else every run that matches (up to 500), not only this page
    const rows = chosen.length ? chosen : await api.workflowRunsPage({ ...params, offset: "0", limit: "500" }).then((d) => d.runs, (e) => { setError(message(e)); return [] as WorkflowRun[]; });
    const head = ["Run id", "Reference", "Workflow", "Version", "Status", "Step", "Waiting on", "Due", "Started by", "Start time", "End time", "Error"];
    const lines = rows.map((r) => [r.id, r.reference ?? "", flowName(r.path), String(r.version), STATUS[r.status] ?? r.status, r.stage_name ?? r.stage ?? "", waitsOn(r),
      r.due ?? "", r.started_by ?? "", r.created, r.finished ?? "", why(r) || (r.clock_error ?? "")]);
    const text = [head, ...lines].map((l) => l.map(csvCell).join(",")).join("\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    a.download = "workflow-runs.csv";
    document.body.appendChild(a); a.click(); a.remove();
    onNotice("Exported " + plural(rows.length, "workflow run", "workflow runs") + ".");
  };

  const askSpec = ask ? ASK_TEXT[ask.what] : null;
  const askNames = ask ? (ask.runs.length === 1 ? "the run " + label(ask.runs[0]) : plural(ask.runs.length, "run", "runs")) : "";
  const askText = !ask ? "" : ask.what === "cancel" ? "Cancel " + askNames + "? Open tasks are withdrawn."
    : ask.what === "retry" ? "Try the failed step of " + askNames + " again? It carries on with its data as it is."
    : ask.what === "restart" ? "Start " + askNames + " again as a new run, with the data it began with?"
    : ask.what === "remind" ? "Remind the people " + askNames + " wait" + (ask.runs.length === 1 ? "s" : "") + " on?"
    : "Give the open tasks of " + askNames + " to someone else?";
  const cols = operator ? 9 : 8;

  return (
    <section className={"st-page cc-home cc-list" + (dialog?.kind === "run" ? " has-run" : "")} aria-labelledby="cc-wf-title">
      <header className="cc-list-head">
        <PageTitle id="cc-wf-title" name="Workflow runs" />
        <HelpButton topic={HELP} /><PageIntro k="page:workflows" />
        {data && <span className="cc-list-count">{counts.progress ?? 0} in progress</span>}
        <span className="ov-fill" />
        {can("runs.start") && <Button kind="primary" onClick={() => setDialog({ kind: "start" })}>Start a workflow</Button>}
      </header><PageTabs />
      <div className="ov-tabs cc-list-tabs" role="tablist" aria-label="Workflow runs">
        {(["progress", "finished"] as const).map((t) => <button key={t} type="button" role="tab" className="ov-tab" aria-selected={view === t} onClick={() => { list.set({ view: t }); setSelected([]); }}>
          {t === "progress" ? "In progress" : "Finished"}{data && <span className="ov-cnt">{counts[t] ?? 0}</span>}</button>)}
      </div>
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
      <div className="cc-list-filters" role="group" aria-label="Filters">
        <span className="cc-list-search"><TextInput type="search" aria-label="Search workflow runs" placeholder="Search reference, run id, workflow, step, who started it" value={f.q ?? ""} onChange={(e) => list.set({ q: e.target.value })} /></span>
        {flows.length > 1 && <ChoiceFilter label="Workflow" value={choicesOf(f.workflow)} onChange={(v) => list.set({ workflow: choiceText(v) })} options={flows.map((p) => ({ value: p, label: flowName(p) }))} />}
        <ChoiceFilter label="Status" value={choicesOf(f.status)} onChange={(v) => list.set({ status: choiceText(v) })} options={Object.entries(STATUS).map(([value, label]) => ({ value, label }))} />
        <DateRange label="Started" value={rangeOf(f)} choices={["today", "yesterday", "7d", "30d", "90d", "month", "last-month", "any", "custom"]}
          onChange={(v) => list.set({ period: v.key === "any" ? "" : v.key, from: v.from ?? "", to: v.to ?? "" })} />
        <span className="cc-wf-counts" role="group" aria-label="Counts">
          {COUNTS.map(([k, l]) => <button key={k} type="button" className={"cc-wf-count" + (view === k ? " is-on" : "") + (k === "late" || k === "failed" || k === "stuck" ? " is-bad" : "")} aria-pressed={view === k}
            onClick={() => { list.set({ view: view === k ? "progress" : k }); setSelected([]); }}>{l} <strong>{data ? counts[k] ?? 0 : "–"}</strong></button>)}
        </span>
      </div>
      <div className="cc-list-right" role="toolbar" aria-label="List tools">
        <Button kind="plain" onClick={exportCsv}>{chosen.length ? "Export selected" : "Export CSV"}</Button>
        <RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
      <FilterSummary table={progress ? "Workflow runs in progress" : "Finished workflow runs"} shown={data ? data.total : null} noun={["run", "runs"]} chips={chips} onClear={() => list.reset(["view"])} />
      {operator && chosen.length > 0 && !ask && <div className="cc-list-bulk" role="toolbar" aria-label="Workflow run actions">
        <strong>{chosen.length} selected</strong>
        {chosen.some(going) && <>
          <Button kind="secondary" onClick={() => setAsk({ what: "remind", runs: chosen.filter(going) })}>Remind</Button>
          <Button kind="secondary" onClick={() => setAsk({ what: "reassign", runs: chosen.filter(going) })}>Reassign…</Button>
          <Button kind="secondary" onClick={() => setAsk({ what: "cancel", runs: chosen.filter(going) })}>Cancel…</Button></>}
        <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button></div>}
      {ask && askSpec && <div className="cc-list-bulk cc-wf-ask" role="alert">
        <span>{askText}</span>
        {ask.what === "reassign" && <span className="cc-wf-ask-to"><PrincipalPicker label="Give the open tasks to" kinds={["user", "role"]} source={() => principalDirectory(api)} value={to} onChange={setTo} /></span>}
        {askSpec.reason !== "none" && <TextInput aria-label={askSpec.reason === "required" ? "Reason" : "Reason (optional)"} placeholder={askSpec.reason === "required" ? "Reason (required)" : "Reason (optional)"}
          maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />}
        <Button kind={ask.what === "cancel" ? "danger" : "primary"} disabled={(askSpec.reason === "required" && !reason.trim()) || (ask.what === "reassign" && !to.trim())} onClick={() => act(ask)}>
          {ask.what === "cancel" ? "Cancel run" + (ask.runs.length > 1 ? "s" : "") : askSpec.verb}</Button>
        <Button kind="plain" onClick={() => { setAsk(null); setReason(""); setTo(""); }}>{ask.what === "cancel" ? "Keep it" : "Back"}</Button></div>}
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label={progress ? "Workflow runs in progress" : "Finished workflow runs"}>
          <thead><tr>{operator && <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={runs.length > 0 && runs.every((r) => selected.includes(r.id))}
            onChange={(e) => setSelected(e.target.checked ? runs.map((r) => r.id) : [])} /></th>}
            {sortTh("status", "Status")}{sortTh("reference", "Reference")}{sortTh("workflow", "Workflow")}<th scope="col">{progress ? "Now at" : "Last step"}</th>
            {progress ? <><th scope="col">Waiting on</th>{sortTh("created", "Start time")}<th scope="col">Due</th></>
              : <>{sortTh("started_by", "Started by")}{sortTh("created", "Start time")}{sortTh("finished", "End time")}<th scope="col">Error message</th></>}
            <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>
            {runs.map((r) => (
              <tr key={r.id} className={(dialog?.kind === "run" && dialog.id === r.id ? "is-open" : "") + (selected.includes(r.id) ? " is-selected" : "") || undefined} onClick={rowClick(() => setDialog({ kind: "run", id: r.id }))}>
                {operator && <td className="cc-check"><input type="checkbox" aria-label={"Select " + label(r)} checked={selected.includes(r.id)}
                  onChange={(e) => setSelected(e.target.checked ? [...selected, r.id] : selected.filter((x) => x !== r.id))} /></td>}
                <td><span className={"cc-pill is-" + (PILL[r.status] ?? "pending")}><span className="cc-pill-dot" />{STATUS[r.status] ?? r.status}</span>
                  {r.clock_error && going(r) && <> <span className="cc-pill is-failed" title={r.clock_error}><span className="cc-pill-dot" />Stuck</span></>}</td>
                <td className="ui-mono">{r.reference ?? <span className="cc-none">–</span>}</td>
                <td><span className="cc-aico is-workflow" aria-hidden="true">W</span><strong>{flowName(r.path)}</strong> <span className="cc-none">v{r.version}</span></td>
                <td>{r.stage_name ?? r.stage ?? <span className="cc-none">–</span>}</td>
                {progress ? <><td>{r.waiting_on ? waitsOn(r) : <span className="cc-none">–</span>}</td><td>{when(r.created)}</td>
                  <td>{r.due ? (r.late ? <span className="cc-pill is-failed" title={"Due " + when(r.due)}><span className="cc-pill-dot" />Late</span> : when(r.due)) : <span className="cc-none">–</span>}</td></>
                  : <><td>{r.started_by ?? ""}</td><td>{when(r.created)}</td><td>{when(r.finished)}</td>
                    <td>{why(r) ? <span className="cc-run-why" title={why(r)}>{why(r)}</span> : <span className="cc-none">–</span>}</td></>}
                <td className="cc-list-menu"><RowMenu label={"Actions for " + label(r)} items={rowMenu(r)} /></td>
              </tr>
            ))}
            {data && !runs.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{chips.length || !["progress", "finished"].includes(view) ? "No runs match." : view === "progress" ? "No workflow is running." : "No finished workflow runs."}</td></tr>}
            {!data && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
      {data && <Pager total={data.total} page={list.page} size={size} onPage={list.setPage} onSize={(n) => { setSize(n); list.setPage(1); }} note="refreshes every 10 seconds" />}
      </div>
      {dialog?.kind === "start" && <StartWorkflow api={api} onClose={() => setDialog(null)} onStarted={(t, id) => { onNotice(t); load(); setDialog({ kind: "run", id }); }} />}
      {dialog?.kind === "run" && <RunView key={dialog.id} api={api} id={dialog.id} onClose={() => { setDialog(null); load(); }} onNotice={onNotice} onOpen={(id) => setDialog({ kind: "run", id })} />}
    </section>
  );
}

/** Start a workflow: its start form when it has one, else data as JSON; a reference to find the request again. */
function StartWorkflow({ api, onClose, onStarted }: { api: CrApi; onClose: () => void; onStarted: (t: string, id: string) => void }) {
  const [flows, setFlows] = useState<string[] | null>(null);
  const [path, setPath] = useState("");
  const [fields, setFields] = useState<TaskFormField[]>([]);
  const [answers, setAnswers] = useState<Record<string, unknown>>({});
  const [data0, setData0] = useState<Record<string, unknown>>({});
  const [bad, setBad] = useState<string | null>(null);
  const [reference, setReference] = useState("");
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.liveWorkflows().then((b) => { setFlows(b.map((x) => x.path)); setPath(b[0]?.path ?? ""); }, (e) => setError(message(e))); }, [api]);
  useEffect(() => {
    setFields([]); setAnswers({});
    if (path) api.workflowForm(path).then((f) => setFields((f.form?.fields ?? []).filter((x) => x.id && x.type !== "heading" && x.type !== "paragraph")), (e) => reportMinor("the workflow's form", e));
  }, [api, path]);
  const start = () => {
    if (!fields.length && bad) { setError(bad); return; }
    const data: Record<string, unknown> = fields.length ? answers : data0;
    const missing = fields.filter((x) => x.required && (answers[x.id] === undefined || answers[x.id] === "")).map((x) => x.label ?? x.id);
    if (missing.length) { setError("Fill in: " + missing.join(", ")); return; }
    api.startWorkflow(path, data, reference.trim() || null).then((r) => onStarted("Started " + flowName(path) + (r.reference ? " (" + r.reference + ")" : "") + ".", r.id), (e) => setError(message(e)));
  };
  return (
    <Dialog open title="Start a workflow" width={620} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!path || (!fields.length && !!bad)} onClick={start}>Start</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {flows && !flows.length ? <p className="st-muted">No workflow is live yet. In OneAgentStudio create a Workflow, check it in and put it in production.</p> : <>
        <Field label="Workflow (its live version)">{(id) => <Select id={id} value={path} onChange={(e) => setPath(e.target.value)} options={(flows ?? []).map((p) => ({ value: p, label: flowName(p) }))} />}</Field>
        {fields.length ? <div className="cc-taskform" role="group" aria-label="Start form">{fields.map((x) => <FormField key={x.id} field={x} value={answers[x.id]} disabled={false} onChange={(v) => setAnswers({ ...answers, [x.id]: v })} />)}</div>
          : <AgentInputs label="Starting data (optional)" inputs={null} value={data0} onChange={setData0} onJsonError={setBad} />}
        <Field label="Reference (to find this request again)">{(id) => <TextInput id={id} value={reference} placeholder="PO-2026-0042" onChange={(e) => setReference(e.target.value)} />}</Field>
        <p className="st-muted">Steps use this data as $name. Agent steps run as you on any online runner; people's steps and approvals go to the Task inbox.</p>
      </>}
    </Dialog>
  );
}

/** The state of every step in a run, from its history: done, now, failed, skipped; the rest is still to come. */
export function stepStates(r: WorkflowRun, steps: WorkflowStepInfo[]): Record<string, StepState> {
  const out: Record<string, StepState> = {};
  const walk = (l: WorkflowStepInfo[]) => { for (const s of l) { out[s.id] = "todo"; for (const b of s.branches ?? []) walk(b.steps); } };
  walk(steps);
  const runs = [r, ...(r.children ?? [])];
  for (const x of runs) for (const e of x.history ?? []) if (e.stage && out[e.stage] !== undefined) out[e.stage] = e.event === "skipped" ? "skipped" : "done";
  for (const x of runs) {
    if (x.stage && out[x.stage] !== undefined && going(x)) out[x.stage] = "now";
    const at = (x.error as { stage?: string } | null | undefined)?.stage;
    if (x.status === "failed" && at && out[at] !== undefined) out[at] = "failed";
  }
  return out;
}

/** A run: its steps, diagram, history, tasks and data; Remind, Reassign, Skip step, Retry, Restart and Cancel as the person may. */
function RunView({ api, id, onClose, onNotice, onOpen }: { api: CrApi; id: string; onClose: () => void; onNotice: (t: string) => void; onOpen: (id: string) => void }) {
  const [r, setR] = useState<WorkflowRun | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [act, setAct] = useState<null | "reassign" | "skip" | "cancel" | "retry" | "restart">(null);
  const [to, setTo] = useState("");
  const [reason, setReason] = useState("");
  const read = useCallback(() => api.workflowRun(id).then(setR, (e) => setError(message(e))), [api, id]);
  useEffect(() => { read(); const t = setInterval(read, 5000); return () => clearInterval(t); }, [read]);
  const [tab, setTab] = useState<"steps" | "diagram" | "timeline" | "tasks" | "data">("steps");
  useEffect(() => {
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") onClose(); };
    window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key);
  }, [onClose]);
  const states = useMemo(() => r ? stepStates(r, r.steps ?? []) : {}, [r]);
  const title = r ? "Workflow run " + (r.reference || r.id) : "Workflow run";
  const panel = (body: ReactNode, foot: ReactNode) => (
    <aside className="cc-run-panel" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={title}>
      <div className="cc-run-head">
        {r && <span className={"cc-pill is-" + (PILL[r.status] ?? "pending")}><span className="cc-pill-dot" />{STATUS[r.status] ?? r.status}</span>}
        <h2>{r ? flowName(r.path) + (r.reference ? " · " + r.reference : "") : "Workflow run"}</h2>
        <HelpButton topic={HELP_RUN} />
        <span className="ov-fill" />
        <CloseView onClick={onClose} />
      </div>
      <div className="cc-run-body">{error && <p className="st-alert" role="alert">{error}</p>}{body}</div>
      {foot && <div className="cc-run-foot">{foot}</div>}
    </aside>
  );
  if (!r) return panel(error ? null : <p className="cc-none" role="status">Loading…</p>, null);
  const operator = !!r.may_stop;
  const openTasks = (r.tasks ?? []).filter((t) => t.status === "open" || t.status === "claimed");
  const forPeople = r.waiting_kind === "person" || r.waiting_kind === "children";
  const done = (m: string) => { onNotice(m); setAct(null); setTo(""); setReason(""); setError(null); read(); };
  const fail = (e: unknown) => setError(message(e));
  const labels = new Map((r.fields ?? []).map((x) => [x.id, x]));
  const value = (k: string, v: unknown) => { const x = labels.get(k);
    if (typeof v === "boolean") return v ? "Yes" : "No";
    if (x?.type === "date" && typeof v === "string" && /^\d{4}-\d{2}-\d{2}/.test(v)) return new Date(v.length === 10 ? v + "T00:00:00" : v).toLocaleDateString();
    return typeof v === "object" && v !== null ? JSON.stringify(v) : String(v ?? ""); };
  const stepRow = (s: WorkflowStepInfo, n: number): ReactNode => {
    const st = states[s.id] ?? "todo";
    const tasks = (r.tasks ?? []).filter((t) => t.stage === s.id && (t.status === "open" || t.status === "claimed"));
    const branchRun = (r.children ?? []).find((c) => c.stage === s.id && going(c));
    const whoHas = st === "now" ? who(tasks.map((t) => t.claimed_by ?? t.assignee).join(",")) || (branchRun ? waitsOn(branchRun) : "") || (s.id === r.stage ? waitsOn(r) : "") : "";
    const state = ({ done: "done", now: r.late && s.id === r.stage ? "now · late" : "now", failed: "failed here", todo: "to come", skipped: "skipped" } as Record<StepState, string>)[st];
    return <li key={s.id} className={"cc-wf-step is-" + st}>
      <span className="cc-wf-dot" aria-hidden="true">{st === "done" ? "✓" : st === "failed" ? "!" : st === "skipped" ? "–" : n}</span>
      <span className="cc-wf-name">{s.name}</span>
      <span className="cc-none">{state}{whoHas ? " · " + whoHas : ""}</span>
      {s.branches && <ol className="cc-wf-branches">{s.branches.map((b, i) => <li key={i}><span className="cc-wf-branch">{b.name}</span><ol className="cc-wf-steps">{b.steps.map((x, j) => stepRow(x, j + 1))}</ol></li>)}</ol>}
    </li>;
  };
  /** A reason box with its button (Skip step, Cancel run, Retry failed step, Restart). */
  const withReason = (name: string, ask: string, note: string, button: string, kind: "danger" | "primary", go: (why: string) => Promise<unknown>) =>
    <div className="cc-wf-act" role="group" aria-label={name}>
      <Field label={ask}>{(fid) => <TextInput id={fid} value={reason} maxLength={500} placeholder="Reason (required)" onChange={(e) => setReason(e.target.value)} />}</Field>
      <p className="st-muted">{note}</p>
      <div className="cc-wf-act-buttons"><Button kind="plain" onClick={() => { setAct(null); setReason(""); }}>Back</Button>
        <Button kind={kind} disabled={!reason.trim()} onClick={() => go(reason.trim()).catch(fail)}>{button}</Button></div>
    </div>;
  return panel(<>
      <dl className="cc-facts cc-facts-wide">
        <dt>Workflow</dt><dd>{flowName(r.path)} v{r.version}</dd>
        {r.reference && <><dt>Reference</dt><dd>{r.reference}</dd></>}
        <dt>Status</dt><dd>{STATUS[r.status] ?? r.status}{r.stage_name ? " · " + r.stage_name : ""}{r.waiting_on ? " · waiting on " + waitsOn(r) : ""}</dd>
        {r.due && <><dt>Due</dt><dd className={r.late ? "cc-err" : undefined}>{when(r.due)}{r.late ? " (late)" : ""}</dd></>}
        <dt>Started</dt><dd>{when(r.created)}{r.started_by ? " by " + r.started_by : ""}</dd>
        {r.finished && <><dt>Finished</dt><dd>{when(r.finished)}</dd></>}
        {r.error && <><dt>Error</dt><dd className="cc-err">{(r.error.code ?? "") + " " + (r.error.message ?? "")}</dd></>}
        {r.clock_error && going(r) && <><dt>Stuck</dt><dd className="cc-err">The server cannot move this run on{r.clock_error_at ? " (since " + when(r.clock_error_at) + ")" : ""}: {r.clock_error}. It tries again every few seconds.</dd></>}
        <dt>Run id</dt><dd className="ui-mono">{r.id}</dd>
      </dl>
      <div className="ov-tabs cc-list-tabs cc-run-tabs" role="tablist" aria-label="Run details">
        {([["steps", "Steps"], ["diagram", "Diagram"], ["timeline", "History (" + (r.history ?? []).length + ")"], ["tasks", "People's tasks (" + (r.tasks ?? []).length + ")"], ["data", "Data"]] as const).map(([k, l]) =>
          <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{l}</button>)}
      </div>
      {tab === "steps" && <ol className="cc-wf-steps" aria-label="Steps">{(r.steps ?? []).map((s, i) => stepRow(s, i + 1))}</ol>}
      {tab === "diagram" && <div className="cc-wf-diagram"><WorkflowDiagram stages={toSteps(r.steps ?? [])} states={states} brief label="This run's steps" /></div>}
      {tab === "timeline" && <ol className="cc-run-steps" aria-label="History">
        {(r.history ?? []).map((e, i) => { const bad = e.event.endsWith("failed") || e.event === "rejected"; const wait = e.event === "task_created" || e.event === "waiting";
          const other = e.detail && typeof e.detail.run === "string" && (e.event === "restarted" || e.event === "restarted_from") ? e.detail.run as string : null;
          return <li key={i} className={bad ? "is-failed" : undefined}>
            <span className={"cc-run-ic is-" + (bad ? "failed" : wait ? "running" : "done")} aria-hidden="true">{bad ? "!" : wait ? "…" : "✓"}</span>
            <span className="cc-none">{new Date(e.ts).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}</span>
            <span className="cc-run-step"><strong>{EVENT[e.event] ?? e.event}</strong>{e.stage ? " · " + e.stage : ""}
              {e.detail && <span className="cc-run-err cc-wf-detail">{Object.entries(e.detail).map(([k, v]) => k + ": " + (typeof v === "object" ? JSON.stringify(v) : String(v))).join("; ")}</span>}
              {other && <> <button type="button" className="cc-link" onClick={() => onOpen(other)}>Open run {other}</button></>}</span>
            <span />
          </li>; })}
        {!(r.history ?? []).length && <li className="cc-none">Nothing has happened yet.</li>}
      </ol>}
      {tab === "tasks" && ((r.tasks ?? []).length ? <table className="cc-list-table" aria-label="People's tasks"><thead><tr><th scope="col">Task</th><th scope="col">Step</th><th scope="col">Assigned to</th><th scope="col">Status</th><th scope="col">Due</th><th scope="col">Done</th></tr></thead>
        <tbody>{r.tasks!.map((t) => <tr key={t.id} className="is-static"><td>{t.title}</td><td>{t.stage ?? ""}</td><td>{who(t.claimed_by ?? t.assignee)}</td><td>{t.outcome ?? t.status}</td><td>{when(t.due)}</td><td>{when(t.completed)}</td></tr>)}</tbody></table>
        : <p className="cc-none">No one has been given a task in this run.</p>)}
      {tab === "data" && (Object.keys(r.data ?? {}).length ? <table className="cc-au-kv" aria-label="Data"><tbody>{Object.entries(r.data ?? {}).map(([k, v]) =>
        <tr key={k}><th scope="row" title={k}>{labels.get(k)?.label || k}</th><td>{value(k, v)}</td></tr>)}</tbody></table> : <p className="cc-none">No data.</p>)}
      {act === "reassign" && <div className="cc-wf-act" role="group" aria-label="Reassign">
        <Field label="Give the open task to">{(fid) => <PrincipalPicker id={fid} label="Give the open task to" kinds={["user", "role"]} source={() => principalDirectory(api)} value={to} onChange={setTo} />}</Field>
        <Field label="Reason (optional)">{(fid) => <TextInput id={fid} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} />}</Field>
        <div className="cc-wf-act-buttons"><Button kind="plain" onClick={() => setAct(null)}>Back</Button>
          <Button kind="primary" disabled={!to.trim()} onClick={() => api.reassignWorkflow(r.id, to, reason.trim() || undefined).then(() => done("Gave the task to " + who(to) + "."), fail)}>Reassign</Button></div>
      </div>}
      {act === "skip" && withReason("Skip step", "Why skip " + (r.stage_name ?? "this step") + "?", "Its open task is withdrawn and the run goes on to the next step. The reason is kept in the history and the audit trail.",
        "Skip step", "danger", (w) => api.skipWorkflowStep(r.id, w, r.stage).then(() => done("Skipped " + (r.stage_name ?? "the step") + ".")))}
      {act === "cancel" && withReason("Cancel run", "Why cancel this run?", "Its open tasks are withdrawn from the Task inbox. The reason is kept in the history and the audit trail.",
        "Cancel run", "danger", (w) => api.cancelWorkflow(r.id, w).then(() => done("Cancelled the run " + (r.reference || r.id) + ".")))}
      {act === "retry" && withReason("Retry failed step", "Why try the failed step again?", "The run goes back to the step it failed at and carries on with its data as it is now.",
        "Retry failed step", "primary", (w) => api.retryWorkflow(r.id, w).then(() => done("The run tries its failed step again.")))}
      {act === "restart" && withReason("Restart", "Why start the run again?", "A new run of the workflow's live version starts with the data this run began with, and the same reference.",
        "Restart", "primary", (w) => api.restartWorkflow(r.id, w).then((x) => { done("Started again as run " + x.id + "."); onOpen(x.id); }))}
    </>, <>
      {openTasks.length > 0 && <a className="ui-btn ui-btn-secondary cc-btn-link" href="#/inbox">Open its task</a>}
      {operator && going(r) && !act && <>
        {forPeople && <Button kind="secondary" onClick={() => api.remindWorkflow(r.id).then((x) => done("Reminded the people with " + x.tasks + " open task(s)."), fail)}>Remind</Button>}
        {forPeople && <Button kind="secondary" onClick={() => setAct("reassign")}>Reassign…</Button>}
        <Button kind="secondary" onClick={() => setAct("skip")}>Skip step…</Button>
      </>}
      {operator && !act && r.status === "failed" && !r.parent_id && <Button kind="secondary" onClick={() => setAct("retry")}>Retry failed step…</Button>}
      {operator && !act && !going(r) && !r.parent_id && <Button kind="secondary" onClick={() => setAct("restart")}>Restart with same data…</Button>}
      <span className="ov-fill" />
      {going(r) && r.may_cancel && !act && <Button kind="danger" onClick={() => setAct("cancel")}>Cancel run…</Button>}
    </>);
}

/** The run's step list as the diagram takes it. */
function toSteps(steps: WorkflowStepInfo[]): Step[] {
  return steps.map((s) => ({ id: s.id, name: s.name, type: s.type, ...(s.branches ? { branches: s.branches.map((b) => ({ name: b.name, stages: toSteps(b.steps) })) } : {}) }));
}
