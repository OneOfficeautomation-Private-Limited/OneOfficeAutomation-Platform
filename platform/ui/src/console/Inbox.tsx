import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { CrApi, CrUser, HumanTask, TaskDelegation, TaskEvent, TaskFormField } from "../api/cr";
import { Button, ChoiceFilter, Dialog, Field, HelpButton, Select, choiceText, choicesOf, choiceHas, TextArea, TextInput, type HelpTopic, PageError,
  FilterSummary, GroupBy, Pager, chipsOf, groupChoice, groupedRows, pageRows, useFolded, useListState, useRowsPerPage, type GroupChoice } from "../components";
import { RefreshButton, RowMenu, rowClick, when, CloseView, bulkProblems } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { takeFocus } from "../components/takeFocus";
import { enumWord } from "../studio/enumWords";

/**
 * Run > Task inbox (reviewed 31 Oct 2026): tabs To do and Done; filters by kind, overdue and a search; administrators can see everyone's
 * tasks. A task opens with its form, approval or notice, the workflow's data, a comment, and Take it / Give back so two
 * people do not work on the same task. The list refreshes every 30 seconds.
 * Laid out as the design plan's step 8 (approved on the canvas 31 Oct 2026): the list pattern with a tile per kind and
 * Overdue as a pill, and a task in a side panel beside the list (where it comes from, what to decide, the actions).
 * Review round 2 (31 Oct 2026), a task list (status, request, reference): one line per task, where it comes from
 * (its workflow and the request's reference) and its state in columns of their own, and a row menu.
 */
type Tab = "open" | "completed";
const KIND: Record<string, string> = { form: "Fill in", approval: "Approve", notification: "Notice", document_review: "Review document" };
/** The tile of each kind of task: a letter on its colour (white text at least 4.5:1). */
const TILE: Record<string, [string, string]> = { approval: ["A", "#1d6b38"], form: ["F", "#2f6fde"], notification: ["N", "#475569"], document_review: ["D", "#6d28d9"] };
const OUTCOME: Record<string, string> = { submitted: "Submitted", approved: "Approved", rejected: "Rejected", done: "Read", cancelled: "Cancelled" };
/** Who closed a task: a person, or (for a cancelled one) what cancelled it. */
const BY: Record<string, string> = { workflow: "The workflow", ideas: "Ideas" };
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/** What a permission lets people do, for "Given to everyone who may ..." (others show the permission's name). */
const PERMISSION_TASK: Record<string, string> = { "docs.review": "review documents", "docs.manage": "change Document Automation", "runs.start": "start agents" };

/** Who a task is given to, in words: user:NAME, role:ROLE, role:* and perm:PERMISSION, comma separated. */
export function assigneeText(assignee: string | null | undefined): string {
  const parts = String(assignee ?? "").split(",").map((a) => a.trim()).filter(Boolean);
  if (!parts.length) return "Nobody yet";
  return parts.map((a) => a === "role:*" ? "Everyone"
    : a.startsWith("role:") ? "Role " + a.slice(5)
    : a.startsWith("perm:") ? "Everyone who may " + (PERMISSION_TASK[a.slice(5)] ?? "use " + a.slice(5))
    : a.startsWith("user:") ? a.slice(5) : a).join(", ");
}

const HELP: HelpTopic = { title: "Task inbox", about: "Work that workflows give you or your role: forms to fill in, approvals and notices. "
  + "Click a task to open it beside the list; the list refreshes every 30 seconds.",
  items: [
    { name: "To do", text: "Tasks waiting for you or your role, with when they are due. Overdue tasks are marked." },
    { name: "Done", text: "Tasks that were finished, with the outcome (such as Approved or Submitted), who did it and when." },
    { name: "Kind", text: "Show only forms to fill in, approvals or notices." },
    { name: "Overdue only, Taken by me", text: "On To do: show only tasks past their due time, or only the tasks you have taken." },
    { name: "Everyone's tasks", text: "Shows the tasks of every person and role, not only yours. It needs the Manage users and roles permission." },
    { name: "Comes from", text: "The workflow that gave the task and the reference of its request." },
    { name: "Status", text: "Waiting until someone takes the task, then Taken by that person, so two people do not work on the same task." },
    { name: "Actions (⋯)", text: "Open the task, take it, or give it back so others can take it." },
    { name: "Filters and Group by", text: "The line above the list names each filter in use: × takes one off, Clear all shows every task again. "
      + "Group by puts the tasks under a heading per kind, who they are given to, or overdue, with a count. The address keeps them, so a link opens the same list." },
  ] };
/** Group by, one line each (Phase 3.1). */
const TASK_GROUPS: GroupChoice<HumanTask>[] = [
  { key: "kind", label: "Kind", value: (t) => KIND[t.kind] ?? t.kind },
  { key: "assignee", label: "Assigned to", value: (t) => assigneeText(t.assignee) },
  { key: "overdue", label: "Overdue", value: (t) => t.overdue ? "Overdue" : "Not overdue" },
];
const HELP_TASK: HelpTopic = { title: "A task", about: "One task beside the list: where it comes from, what to decide or fill in, and the actions open to you.",
  items: [
    { name: "What to decide, Workflow data", text: "The data the workflow passed with the task, to help you decide or fill in the form." },
    { name: "Take it", text: "Marks the task as yours, so others who share it see it is being worked on. Do it first when the task goes to a role." },
    { name: "Give back", text: "Puts the task back as waiting, for someone else to take." },
    { name: "Comment (optional)", text: "A note saved with your answer, for example why you rejected it." },
    { name: "Approve, Reject", text: "For an approval: your decision goes back to the workflow, which then goes on." },
    { name: "Submit", text: "For a form: sends your answers to the workflow. Fields marked * must be filled in first." },
    { name: "Mark as read", text: "For a notice: says you have seen it and moves it to Done." },
  ] };

export function Inbox({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  // the list in the address (Phase 3.1): #/inbox?tab=completed&q=…&kind=approval&overdue=1&mine=1&all=1&group=kind&page=2
  const filters = useListState({ page: "inbox", keys: ["tab", "q", "kind", "overdue", "mine", "all", "group", "page", "sort"], defaults: { tab: "open" }, text: ["q"] });
  const f = filters.values;
  const setF = (patch: Record<string, string>) => filters.set(patch);
  const tab: Tab = f.tab === "completed" ? "completed" : "open";
  const admin = user.permissions.includes("users.manage");
  const all = admin && f.all === "1";
  const [tasks, setTasks] = useState<HumanTask[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState<HumanTask | null>(null);
  const [size, setSize] = useRowsPerPage("inbox", 50);
  const group = groupChoice(TASK_GROUPS, f.group);
  const [folded, fold] = useFolded(f.group);

  // run review Q20: the search runs on the server (title, description and the task's data), and the sort too
  const search = (f.q ?? "").trim(), sort = f.sort ?? "";
  const load = useCallback(async () => {
    try { setTasks(search || sort ? await api.tasks(tab, all, search, sort) : await api.tasks(tab, all)); setError(null); } catch (e) { setError(message(e)); }
  }, [api, tab, all, search, sort]);
  useEffect(() => { if (!search) { load(); return; } const t = setTimeout(load, 250); return () => clearTimeout(t); }, [load, search]);
  // run review Q19: tasks ticked for one action
  const [picked, setPicked] = useState<Set<string>>(new Set());
  const [bulkComment, setBulkComment] = useState("");
  const [away, setAway] = useState(false);
  useEffect(() => { setPicked(new Set()); }, [tab, all]);
  useEffect(() => { const t = setInterval(() => { if (!open) load(); }, 30_000); return () => clearInterval(t); }, [load, open]);
  // #/inbox?task=<id> (a run waiting for a person, in Agent activity): that task opens once the list has it
  const linkedTask = useRef(new URLSearchParams(location.hash.split("?")[1] ?? "").get("task"));
  useEffect(() => {
    const id = linkedTask.current;
    if (!id || !tasks) return;
    linkedTask.current = null;
    const t = tasks.find((x) => x.id === id);
    if (t) setOpen(t);
  }, [tasks]);

  const shown = useMemo(() => {
    return (tasks ?? []).filter((t) => choiceHas(f.kind, t.kind) && (tab !== "open" || ((!f.overdue || !!t.overdue) && (!f.mine || t.claimed_by === user.username))));
  }, [tasks, f.q, f.kind, f.overdue, f.mine, tab, user.username]);
  const page = pageRows(shown, filters.page, size);

  const overdue = (tasks ?? []).filter((t) => t.overdue).length;
  const chips = chipsOf(filters, [{ key: "q", label: "Search", text: (v) => v }, { key: "kind", label: "Kind", options: Object.entries(KIND).map(([value, label]) => ({ value, label })) },
    ...(tab === "open" ? [{ key: "overdue", label: "Overdue", text: () => "only" }, { key: "mine", label: "Taken by", text: () => "me" }] : []),
    ...(admin ? [{ key: "all", label: "Tasks", text: () => "everyone's" }] : [])]);
  const claim = (t: HumanTask, release: boolean) => api.claimTask(t.id, release).then(() => { onNotice(release ? "Gave back " + t.title + "." : "Took " + t.title + ": others no longer see it as open."); load(); }, (e) => setError(message(e)));
  const rowMenu = (t: HumanTask) => [
    { key: "open", label: "Open", onSelect: () => setOpen(t) },
    ...(t.can_act && t.status === "open" && t.kind !== "notification" ? [{ key: "take", label: "Take it", onSelect: () => claim(t, false) }] : []),
    ...(t.can_act && t.status === "claimed" ? [{ key: "back", label: "Give back", onSelect: () => claim(t, true) }] : []),
  ];
  const pickedTasks = (tasks ?? []).filter((t) => picked.has(t.id));
  const bulk = async (action: "claim" | "release" | "approve" | "reject" | "done", label: string) => {
    if ((action === "approve" || action === "reject") && !confirm(label + " " + pickedTasks.length + " task" + (pickedTasks.length === 1 ? "" : "s") + "?")) return;
    try {
      const r = await api.tasksBulk([...picked], action, bulkComment.trim() || undefined);
      const results = r.map((x) => ({ id: x.id, name: (tasks ?? []).find((t) => t.id === x.id)?.title, ok: x.ok, error: x.error }));
      onNotice(label + ": " + r.filter((x) => x.ok).length + " of " + r.length + "." + bulkProblems(results));
      setPicked(new Set()); setBulkComment(""); load();
    } catch (e) { setError(message(e)); }
  };
  const comesFrom = (t: HumanTask) => [t.workflow, t.reference].filter(Boolean).join(" · ");
  const tile = (k: string) => { const [m, c] = TILE[k] ?? ["?", "#475569"]; return <span className="cc-task-tile" style={{ background: c }} title={KIND[k] ?? k} aria-hidden="true">{m}</span>; };

  return (
    <section className={"st-page cc-home cc-list" + (open ? " has-run" : "")} aria-labelledby="cc-inbox-title">
      <header className="cc-list-head">
        <PageTitle id="cc-inbox-title" name="Task inbox" />
        <HelpButton topic={HELP} /><PageIntro k="page:inbox" />
        {tasks && <span className="cc-list-count">{tab === "open" ? tasks.length + " to do" + (overdue ? " · " + overdue + " overdue" : "") : tasks.length + " done"}</span>}
        <span className="ov-fill" />
      </header><PageTabs />
      <div className="ov-tabs cc-list-tabs" role="tablist" aria-label="Task inbox">
        {(["open", "completed"] as const).map((t) => <button key={t} type="button" role="tab" className="ov-tab" aria-selected={tab === t} onClick={() => { if (t !== tab) { setF(t === "open" ? { tab: t } : { tab: t, overdue: "", mine: "" }); setTasks(null); } setOpen(null); }}>
          {t === "open" ? "To do" : "Done"}{tab === t && tasks && <span className="ov-cnt">{tasks.length}</span>}</button>)}
      </div>
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search tasks" placeholder="Search tasks" value={f.q ?? ""} onChange={(e) => setF({ q: e.target.value })} /></span>
          <ChoiceFilter label="Kind" value={choicesOf(f.kind)} onChange={(v) => setF({ kind: choiceText(v) })} options={Object.entries(KIND).map(([value, label]) => ({ value, label }))} />
          {tab === "open" && <>
            <label className={"cc-chip-check" + (f.overdue ? " is-on" : "")}><input type="checkbox" checked={!!f.overdue} onChange={(e) => setF({ overdue: e.target.checked ? "1" : "" })} /> Overdue only</label>
            <label className={"cc-chip-check" + (f.mine ? " is-on" : "")}><input type="checkbox" checked={!!f.mine} onChange={(e) => setF({ mine: e.target.checked ? "1" : "" })} /> Taken by me</label>
          </>}
          {admin && <label className={"cc-chip-check" + (all ? " is-on" : "")}><input type="checkbox" checked={all} onChange={(e) => setF({ all: e.target.checked ? "1" : "" })} /> Everyone's tasks</label>}
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Task inbox list tools">
          <Select aria-label="Sort tasks" value={sort} onChange={(e) => setF({ sort: e.target.value })}
            options={[{ value: "", label: tab === "open" ? "Sort: Due first" : "Sort: Newest first" }, { value: "-priority", label: "Sort: Priority" }, { value: "-created", label: "Sort: Newest made" },
              { value: "created", label: "Sort: Oldest made" }, { value: "title", label: "Sort: Title" }]} />
          <GroupBy choices={TASK_GROUPS} value={group?.key ?? ""} onChange={(g) => setF({ group: g })} />
          <Button kind="secondary" onClick={() => setAway(true)}>While I am away</Button>
          <RefreshButton onClick={load} />
        </div>
      </div>
      <div className="cc-list-panel">
        {tab === "open" && picked.size > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="Selected tasks">
          <span>{picked.size} selected</span>
          <Button kind="secondary" onClick={() => bulk("claim", "Took")}>Take</Button>
          <Button kind="secondary" onClick={() => bulk("release", "Gave back")}>Give back</Button>
          {pickedTasks.every((t) => t.kind === "approval") && <>
            <TextInput aria-label="Comment for the selected approvals" placeholder="Comment (optional)" value={bulkComment} onChange={(e) => setBulkComment(e.target.value)} />
            <Button kind="danger" onClick={() => bulk("reject", "Rejected")}>Reject</Button><Button kind="primary" onClick={() => bulk("approve", "Approved")}>Approve</Button></>}
          {pickedTasks.every((t) => t.kind === "notification") && <Button kind="primary" onClick={() => bulk("done", "Marked as read")}>Mark as read</Button>}
          <Button kind="plain" onClick={() => setPicked(new Set())}>Clear</Button>
        </div>}
        <FilterSummary table={tab === "open" ? "Tasks to do" : "Tasks done"} shown={shown.length} total={tasks?.length ?? null} noun={["task", "tasks"]} chips={chips} onClear={() => filters.reset(["tab", "group"])} />
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label={tab === "open" ? "Tasks to do" : "Tasks done"}>
            <thead><tr>{tab === "open" && <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all shown tasks" checked={page.length > 0 && page.every((t) => picked.has(t.id))}
              onChange={(e) => setPicked(e.target.checked ? new Set([...picked, ...page.filter((t) => t.can_act).map((t) => t.id)]) : new Set())} /></th>}
              <th scope="col">Task</th><th scope="col">Comes from</th>{tab === "open" && <th scope="col">Status</th>}<th scope="col">Assigned to</th>
              {tab === "open" ? <><th scope="col">Due</th><th scope="col">Created</th></> : <><th scope="col">Outcome</th><th scope="col">Done by</th><th scope="col">Done</th></>}
              <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {groupedRows({ rows: page, choice: group, folded, onFold: fold, span: tab === "open" ? 8 : 7, row: (t) => (
                <tr key={t.id} className={open?.id === t.id ? "is-open" : undefined} onClick={rowClick(() => setOpen(t))}>
                  {tab === "open" && <td className="cc-check"><input type="checkbox" aria-label={"Select " + t.title} disabled={!t.can_act} checked={picked.has(t.id)}
                    onChange={(e) => { const n = new Set(picked); if (e.target.checked) n.add(t.id); else n.delete(t.id); setPicked(n); }} /></td>}
                  <td className="cc-main-text" title={t.description ?? undefined}>{tile(t.kind)}<strong>{t.title}</strong><span className="st-sr"> ({KIND[t.kind] ?? t.kind})</span>
                    {t.priority ? <span className="cc-pill is-pending" title="Priority from its workflow step">P{t.priority}</span> : null}</td>
                  <td>{comesFrom(t) || <span className="cc-none">–</span>}</td>
                  {tab === "open" && <td>{t.claimed_by ? <span className="cc-pill is-active"><span className="cc-pill-dot" />Taken by {t.claimed_by === user.username ? "you" : t.claimed_by}</span> : <span className="cc-pill is-stopped">Waiting</span>}</td>}
                  <td className="cc-clip cc-cap" title={t.assignee ? assigneeText(t.assignee) : undefined}>{assigneeText(t.assignee)}{t.delegated_from ? <span className="cc-none"> · for {t.delegated_from} (delegated)</span> : null}</td>
                  {tab === "open" ? <><td>{t.overdue && <span className="cc-pill is-failed"><span className="cc-pill-dot" />Overdue</span>}{t.at_risk && <span className="cc-pill is-pending" title="Less than a quarter of its time is left"><span className="cc-pill-dot" />Due soon</span>} {t.due ? when(t.due) : <span className="cc-none">–</span>}</td><td>{when(t.created)}</td></>
                    : <><td title={t.task_comment ?? undefined}>{OUTCOME[t.outcome ?? ""] ?? OUTCOME[t.status] ?? t.outcome ?? t.status}{t.task_comment ? <span className="cc-none"> · {t.task_comment.length > 60 ? t.task_comment.slice(0, 60) + "…" : t.task_comment}</span> : null}</td><td>{BY[t.completed_by ?? ""] ?? t.completed_by ?? ""}</td><td>{when(t.completed)}</td></>}
                  <td className="cc-list-menu"><RowMenu label={"Actions for " + t.title} items={rowMenu(t)} /></td>
                </tr>
              ) })}
              {tasks && !shown.length && <tr className="is-static"><td colSpan={8} className="cc-none">{tasks.length ? "No tasks match." : tab === "open" ? "Nothing waiting for you." : "No completed tasks yet."}</td></tr>}
              {!tasks && !error && <tr className="is-static"><td colSpan={8} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {tasks && <Pager total={shown.length} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} note="refreshes every 30 seconds" />}
      </div>
      {open && <TaskDialog key={open.id} api={api} task={open} onClose={() => setOpen(null)} onDone={(t) => { onNotice(t); setOpen(null); load(); }} />}
      {away && <AwayDialog api={api} onClose={() => setAway(false)} onNotice={onNotice} />}
    </section>
  );
}

/** A task: its form (or approval, or notice), the workflow's data, a comment, and the actions open to the person. */
function TaskDialog({ api, task: t, onClose, onDone }: { api: CrApi; task: HumanTask; onClose: () => void; onDone: (t: string) => void }) {
  // a form to fill in; for an approval, the form the workflow shows the approver (read-only, with the run's values)
  const fields = (t.kind === "form" || t.kind === "approval" ? t.form?.fields ?? [] : []);
  const readOnly = t.kind === "approval";
  const [answers, setAnswers] = useState<Record<string, unknown>>(() => Object.fromEntries(fields.filter((x) => x.id).map((x) => [x.id, (t.result ?? {})[x.id] ?? (readOnly ? (t.data ?? {})[x.id] : undefined) ?? x.default ?? (x.type === "checkbox" ? false : "")])));
  const [comment, setComment] = useState("");
  const [error, setError] = useState<string | null>(null);
  const act = !!t.can_act;
  const missing = readOnly ? [] : fields.filter((x) => x.required && (answers[x.id] === "" || answers[x.id] === undefined)).map((x) => x.label ?? x.id);
  const submit = (outcome: string) => {
    if (outcome !== "rejected" && missing.length) { setError("Fill in: " + missing.join(", ")); return; }
    if (outcome === "rejected" && t.reason_required && !comment.trim()) { setError("Say why you reject it: this approval asks for a reason."); return; }
    if (t.on_behalf_of && !comment.trim()) { setError("Say why you act on this task for them."); return; }
    api.completeTask(t.id, outcome, answers, comment).then(() => onDone((OUTCOME[outcome] ?? "Done") + ": " + t.title + "."), (e) => setError(message(e)));
  };
  const claim = (release: boolean) => api.claimTask(t.id, release).then(() => onDone(release ? "Gave back " + t.title + "." : "Took " + t.title + ": others no longer see it as open."), (e) => setError(message(e)));
  // run review Q18: forward to another person or role, with a reason; Q21: what happened to the task
  const [fwd, setFwd] = useState<{ to: string; reason: string } | null>(null);
  const [history, setHistory] = useState<TaskEvent[] | null>(null);
  // run review Q24: a shared task is taken when opened (its step may say not), and the panel says who else has it open
  const [others, setOthers] = useState<string[]>([]);
  const took = useRef(false);
  const [taken, setTaken] = useState(false);
  useEffect(() => {
    if (took.current || !t.take_on_open || !act || t.status !== "open" || t.on_behalf_of) return;
    took.current = true;
    api.claimTask(t.id).then(() => setTaken(true), () => { /* someone took it first: the list says so on refresh */ });
  }, [api, t, act]);
  useEffect(() => {
    let live = true;
    const look = () => Promise.resolve().then(() => api.lookAtTask(t.id)).then((o) => { if (live) setOthers(o); }, () => { /* seen by others: optional */ });
    look(); const i = setInterval(look, 30_000);
    return () => { live = false; clearInterval(i); };
  }, [api, t.id]);
  const forward = () => fwd && api.forwardTask(t.id, fwd.to.trim(), fwd.reason.trim()).then(() => onDone("Forwarded " + t.title + " to " + fwd.to.trim() + "."), (e) => setError(message(e)));
  // run review Q23: the data with the form's labels; the server leaves out internal keys and masks sensitive fields
  const labelOf = new Map((t.form?.fields ?? []).filter((x) => x.id).map((x) => [x.id, x]));
  const data = Object.entries(t.data ?? {});
  const shown = (k: string, v: unknown) => { const x = labelOf.get(k);
    if (typeof v === "boolean") return v ? "Yes" : "No";
    if (x?.type === "date" && typeof v === "string" && /^\d{4}-\d{2}-\d{2}/.test(v)) return new Date(v.length === 10 ? v + "T00:00:00" : v).toLocaleDateString();
    return typeof v === "object" && v !== null ? JSON.stringify(v) : String(v ?? ""); };
  useEffect(() => {
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") onClose(); };
    window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key);
  }, [onClose]);
  const [m, c] = TILE[t.kind] ?? ["?", "#475569"];
  return (
    <aside className="cc-run-panel cc-task-panel" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={t.title}>
      <div className="cc-run-head">
        <span className="cc-task-tile" style={{ background: c }} aria-hidden="true">{m}</span>
        <h2>{t.title}</h2>
        <HelpButton topic={HELP_TASK} />
        {t.overdue && <span className="cc-pill is-failed"><span className="cc-pill-dot" />Overdue</span>}
        <span className="ov-fill" />
        <CloseView onClick={onClose} />
      </div>
      <div className="cc-run-body">
        {t.stages && t.stages.length > 1 && <StageBar stages={t.stages} current={t.stage ?? null} done={!!t.completed} />}
        {error && <p className="st-alert" role="alert">{error}</p>}
        <p className="cc-task-from">{KIND[t.kind] ?? t.kind}{t.workflow_run_id ? <>, from the workflow run <span className="ui-mono">{t.workflow_run_id}</span></> : null}.
          Given to {assigneeText(t.assignee).replace(/^(Everyone|Role) /, (m) => m.toLowerCase())}{t.created ? " on " + when(t.created) : ""}; {t.claimed_by ? "taken by " + t.claimed_by : "nobody has taken it yet"}.
          {t.due && <> Due {when(t.due)}{t.overdue ? " (overdue)" : ""}.</>}
          {t.completed && <> {t.status === "cancelled" ? "Cancelled" : "Done"} {when(t.completed)}{t.completed_by ? " by " + (BY[t.completed_by] ?? t.completed_by).replace(/^The /, "the ") : ""}{t.outcome && t.status !== "cancelled" ? " · " + (OUTCOME[t.outcome] ?? t.outcome) : ""}.</>}</p>
        {t.task_comment && <p className="cc-task-comment"><strong>{t.status === "cancelled" ? "Why: " : "Comment: "}</strong>{t.task_comment}</p>}
        {t.description && <p>{t.description}</p>}
        {data.length > 0 && <section aria-label={t.kind === "approval" ? "What to decide" : "Workflow data"}>
          <h3 className="cc-au-sec">{t.kind === "approval" ? "What to decide" : "Workflow data"}</h3>
          <table className="cc-au-kv"><tbody>{data.map(([k, v]) => <tr key={k}><th scope="row" title={k}>{labelOf.get(k)?.label || enumWord(k)}</th><td>{shown(k, v)}</td></tr>)}</tbody></table>
        </section>}
        {fields.length > 0 && <div className="cc-taskform" role="group" aria-label="Form">
          {fields.map((x) => <FormField key={x.id || x.label} field={x} value={answers[x.id]} disabled={!act || readOnly} onChange={(v) => setAnswers({ ...answers, [x.id]: v })} />)}
        </div>}
        {t.on_behalf_of && act && <p className="st-alert" role="note">This task is {assigneeText(t.on_behalf_of).replace(/^(Everyone|Role) /, (m) => m.toLowerCase())}'s. You act on their behalf: say why in the comment; the record says so.</p>}
        {others.length > 0 && <p className="cc-none" role="status">Also open for {others.join(", ")}.</p>}
        {taken && <p className="cc-none" role="status">You took this task when you opened it, so others see it is being worked on. Give back to let them have it.</p>}
        {act && t.kind !== "notification" && <Field label={t.on_behalf_of ? "Why you act for them (needed)" : t.kind === "approval" && t.reason_required ? "Comment (needed when you reject)" : "Comment (optional)"}>{(id) => <TextArea id={id} rows={2} value={comment} onChange={(e) => setComment(e.target.value)} />}</Field>}
        {act && t.status === "open" && t.kind !== "notification" && <p className="cc-none">Take it first if others share this task: they then see it as being worked on.</p>}
        {fwd && <div className="cc-grid2" role="group" aria-label="Forward">
          <Field label="To (user name, or role:name)">{(id) => <TextInput id={id} value={fwd.to} onChange={(e) => setFwd({ ...fwd, to: e.target.value })} />}</Field>
          <Field label="Why (kept in the audit trail)">{(id) => <TextInput id={id} value={fwd.reason} onChange={(e) => setFwd({ ...fwd, reason: e.target.value })} />}</Field>
          <span><Button kind="primary" disabled={!fwd.to.trim() || !fwd.reason.trim()} onClick={forward}>Forward</Button> <Button kind="plain" onClick={() => setFwd(null)}>Cancel</Button></span>
        </div>}
        <section aria-label="History">
          <h3 className="cc-au-sec">History {!history && <button type="button" className="st-link" onClick={() => api.taskTimeline(t.id).then(setHistory, (e) => setError(message(e)))}>Show</button>}</h3>
          {history && <ol className="cc-timeline">{history.map((e, i) => <li key={i}><span className="cc-none">{when(e.at)}</span> {STEP[e.action] ?? e.action}{e.actor ? " by " + e.actor : ""}{stepDetail(e)}</li>)}</ol>}
        </section>
      </div>
      {act && <div className="cc-run-foot">
        {t.status === "open" && !taken && t.kind !== "notification" && <Button kind="secondary" onClick={() => claim(false)}>Take it</Button>}
        {(t.status === "claimed" || taken) && <Button kind="secondary" onClick={() => claim(true)}>Give back</Button>}
        {!fwd && t.kind !== "notification" && <Button kind="secondary" onClick={() => setFwd({ to: "", reason: "" })}>Forward…</Button>}
        <span className="ov-fill" />
        {t.kind === "approval" ? <><Button kind="danger" onClick={() => submit("rejected")}>{t.reject_label || "Reject"}</Button><Button kind="primary" onClick={() => submit("approved")}>{t.approve_label || "Approve"}</Button></>
          : t.kind === "form" ? <Button kind="primary" onClick={() => submit("submitted")}>{t.form?.submitLabel || "Submit"}</Button>
            : <Button kind="primary" onClick={() => submit("done")}>Mark as read</Button>}
      </div>}
    </aside>
  );
}

/** One field of a task form: text, multi-line, password, number, date, e-mail, drop-down, choice, tick box, heading or paragraph. */
export function FormField({ field: x, value, disabled, onChange }: { field: TaskFormField; value: unknown; disabled: boolean; onChange: (v: unknown) => void }) {
  if (x.type === "heading") return <h3 className="cc-log-title">{x.label}</h3>;
  if (x.type === "paragraph") return <p className="st-muted">{x.text}</p>;
  const label = (x.label || x.id) + (x.required ? " *" : "");
  if (x.type === "checkbox") return <label className="st-check-line"><input type="checkbox" checked={value === true || value === "true"} disabled={disabled} onChange={(e) => onChange(e.target.checked)} /> {label}</label>;
  if (x.type === "radio") return <fieldset className="cc-radio" disabled={disabled}><legend>{label}</legend>
    {(x.options ?? []).map((o) => <label key={o} className="st-check-line"><input type="radio" name={"tf-" + x.id} checked={value === o} onChange={() => onChange(o)} /> {o}</label>)}</fieldset>;
  return <Field label={label} hint={x.help}>{(id) => x.type === "multiline" ? <TextArea id={id} rows={3} value={String(value ?? "")} placeholder={x.placeholder} disabled={disabled} onChange={(e) => onChange(e.target.value)} />
    : x.type === "dropdown" ? <Select id={id} value={String(value ?? "")} disabled={disabled} onChange={(e) => onChange(e.target.value)} options={[{ value: "", label: "(choose)" }, ...(x.options ?? []).map((o) => ({ value: o, label: o }))]} />
      : <TextInput id={id} type={x.type === "number" ? "number" : x.type === "date" ? "date" : x.type === "email" ? "email" : x.type === "password" ? "password" : "text"} autoComplete={x.type === "password" ? "off" : undefined} min={x.min} max={x.max} placeholder={x.placeholder}
        value={String(value ?? "")} disabled={disabled} onChange={(e) => onChange(x.type === "number" && e.target.value !== "" ? Number(e.target.value) : e.target.value)} />}</Field>;
}

/**
 * Where the request is (G48, as a business process flow's stage bar): the workflow's stages in order, the ones before
 * this task done, this one current. Read-only: the workflow moves on when the task is completed.
 */
export function StageBar({ stages, current, done }: { stages: { id: string; name: string }[]; current: string | null; done: boolean }) {
  const at = stages.findIndex((s) => s.id === current);
  return (
    <ol className="cc-stagebar" aria-label="Stages of this request">
      {stages.map((s, i) => {
        const state = at < 0 ? "next" : i < at || (done && i === at) ? "done" : i === at ? "current" : "next";
        return <li key={s.id} className={"is-" + state} aria-current={state === "current" ? "step" : undefined}>
          <span className="cc-stagebar-mark" aria-hidden="true">{state === "done" ? "✓" : i + 1}</span>
          <span>{s.name}</span><span className="st-sr">{state === "done" ? " (done)" : state === "current" ? " (this task)" : " (to come)"}</span></li>;
      })}
    </ol>
  );
}

/** Run review Q21: how each step of a task's timeline reads. */
const STEP: Record<string, string> = { "task.create": "Made", "task.claim": "Taken", "task.release": "Given back", "task.forward": "Forwarded", "task.reassign": "Reassigned",
  "task.complete": "Done", "task.escalate": "Escalated", "task.remind": "Reminded" };
function stepDetail(e: TaskEvent): string {
  const d = e.detail ?? {};
  if (e.action === "task.create" && d.assignee) return " for " + assigneeText(String(d.assignee));
  if ((e.action === "task.forward" || e.action === "task.reassign") && d.to) return " to " + assigneeText(String(d.to)) + (d.reason ? ": " + String(d.reason) : "");
  if (e.action === "task.complete") return (d.outcome ? " · " + (OUTCOME[String(d.outcome)] ?? String(d.outcome)) : "") + (d.comment ? ": " + String(d.comment) : "");
  return "";
}

/** Run review Q18: while the person is away, their tasks also go to someone else, from one day to another. */
function AwayDialog({ api, onClose, onNotice }: { api: CrApi; onClose: () => void; onNotice: (t: string) => void }) {
  const [list, setList] = useState<TaskDelegation[] | null>(null);
  const today = new Date().toISOString().slice(0, 10);
  const [v, setV] = useState({ to: "", starts: today, ends: today, reason: "" });
  const [error, setError] = useState<string | null>(null);
  const read = useCallback(() => api.delegations().then(setList, (e) => setError(message(e))), [api]);
  useEffect(() => { read(); }, [read]);
  const add = () => api.delegate({ to: v.to.trim(), starts: v.starts, ends: v.ends, ...(v.reason.trim() ? { reason: v.reason.trim() } : {}) })
    .then(() => { onNotice("Your tasks also go to " + v.to.trim() + " from " + v.starts + " to " + v.ends + "."); setV({ ...v, to: "", reason: "" }); read(); }, (e) => setError(message(e)));
  return <Dialog open title="While I am away" width={620} onClose={onClose} footer={<Button kind="primary" onClick={onClose}>Done</Button>}>
    {error && <p className="st-alert" role="alert">{error}</p>}
    <p className="st-muted">Your tasks also go to another person or a role for the days you choose; they see whose task it is. You keep seeing them too.</p>
    <table className="cc-list-table" aria-label="Delegations">
      <thead><tr><th scope="col">To</th><th scope="col">From</th><th scope="col">Until</th><th scope="col">Why</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
      <tbody>
        {(list ?? []).map((d) => <tr key={d.id} className="is-static"><td>{assigneeText(d.to_target)}</td><td>{d.starts}</td><td>{d.ends}</td><td>{d.reason ?? ""}</td>
          <td><Button kind="plain" onClick={() => api.endDelegation(d.id).then(() => { onNotice("Ended the delegation to " + assigneeText(d.to_target) + "."); read(); }, (e) => setError(message(e)))}>End</Button></td></tr>)}
        {list && !list.length && <tr className="is-static"><td colSpan={5} className="cc-none">None.</td></tr>}
      </tbody>
    </table>
    <div className="cc-grid4">
      <Field label="To (user name, or role:name)">{(id) => <TextInput id={id} value={v.to} onChange={(e) => setV({ ...v, to: e.target.value })} />}</Field>
      <Field label="First day">{(id) => <TextInput id={id} type="date" value={v.starts} onChange={(e) => setV({ ...v, starts: e.target.value })} />}</Field>
      <Field label="Last day">{(id) => <TextInput id={id} type="date" value={v.ends} onChange={(e) => setV({ ...v, ends: e.target.value })} />}</Field>
      <Field label="Why (optional)">{(id) => <TextInput id={id} value={v.reason} onChange={(e) => setV({ ...v, reason: e.target.value })} />}</Field>
    </div>
    <Button kind="secondary" disabled={!v.to.trim() || !v.starts || !v.ends} onClick={add}>Add</Button>
  </Dialog>;
}
