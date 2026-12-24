import "./consoleApi";
import { useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import type { CrApi } from "../../api/cr";
import { Button, ChoiceFilter, DateRange, Dialog, Field, FilterSummary, HelpButton, Pager, Select, SidePanel, TextInput, addressQuery, choiceText, choicesOf,
  pageRows, rangeLabel, setAddressKeys, useListState, usePersistent, useRowsPerPage, type HelpTopic, PageError } from "../../components";
import { RefreshButton, RowMenu, rowClick, when } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import type { Idea, IdeaAction, IdeaList, Stage } from "./consoleApi";
import { ActionDialog, SuggestDialog } from "./IdeaDialogs";
import { IdeaPage, StagePill } from "./IdeaPage";
import { IdeasReport } from "./IdeasReport";
import { IdeasSettings } from "./IdeasSettings";
import { FILTER_KEYS, GROUPS, actionLabel, colourOf, day, matches, num, peopleChoices, plural, rangeOf, rangeText, stageFilters, withWho, type FilterKey, type Filters } from "./ideaParts";

/**
 * Build > Automation ideas (gap G65; the workflow of 21 Dec 2026, layout E). A rail of stages on the left, grouped
 * Intake, Delivery, Testing, Live and Closed with their counts and late counts; the stage picked shows only its ideas,
 * with its own filters, columns and bulk actions. "All stages" shows the board; "Assigned to me" what waits for the
 * person. Every filter is kept in the address, so a filtered stage can be saved as a view or sent as a link.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

const HELP: HelpTopic = { title: "Automation ideas", about: "Suggest a process to automate and vote for the ideas you would use. "
  + "Each idea goes through the workflow: assessed and scored, approved, built, tested in SIT and UAT, and live. Each stage has someone working on it.",
  items: [
    { name: "Stages", text: "Pick a stage on the left to see only its ideas, with filters and columns for that stage. All stages shows the board; Assigned to me shows what waits for you." },
    { name: "Actions", text: "Open an idea to move it on, send it back, reject it, put it on hold, reassign it or withdraw it. Sending back, rejecting and holding need a reason, kept in the idea's history." },
    { name: "Score", text: "0 to 100, from the assessment questions, the hours saved and how easy it is to build. The questions and weights are in Workflow settings." },
    { name: "Stage dates", text: "Each idea has planned dates for its stages, filled in when it is approved, and the actual dates it moved. Late ideas are marked in red." },
    { name: "SIT and UAT", text: "Testers record test rounds in SIT; the business owner signs off in UAT. The person who built it cannot sign it off." },
  ] };

const PAGE = "ideas";
const LIST_KEYS = ["view", "stage", ...FILTER_KEYS, "sort", "desc", "page"] as const;

export function Ideas({ api, onNotice }: { api: CrApi; onNotice: (t: string) => void }) {
  const [data, setData] = useState<IdeaList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState<string | null>(() => addressQuery().get("idea"));
  const [suggesting, setSuggesting] = useState(false);
  const filters = useListState({ page: PAGE, keys: LIST_KEYS, text: ["q"], active: !open });
  const load = useCallback(async () => { try { setData(await api.ideas()); setError(null); } catch (e) { setError(message(e)); } }, [api]);
  useEffect(() => { load(); }, [load]);
  useEffect(() => {
    const sync = () => { if (location.hash.startsWith("#/" + PAGE)) setOpen(addressQuery().get("idea")); };
    window.addEventListener("hashchange", sync);
    return () => window.removeEventListener("hashchange", sync);
  }, []);
  const openIdea = (id: string | null) => { setOpen(id); setAddressKeys(PAGE, { idea: id }); };
  const v = filters.values;
  const stages = data?.stages ?? [];
  const stage = stages.find((s) => s.key === v.stage) ?? null;
  const view = v.view || (stage ? "stage" : "board");
  const go = (patch: Record<string, string | null>) => { filters.reset(); filters.set(patch); };

  if (open && data) return <IdeaPage api={api} id={open} list={data} onBack={() => openIdea(null)} onNotice={onNotice} onChanged={load} />;
  return (
    <section className="st-page cc-home cc-list cc-explorer cc-ideas" aria-labelledby="cc-ideas-title">
      <header className="cc-list-head">
        <PageTitle id="cc-ideas-title" name="Automation ideas" />
        <HelpButton topic={HELP} /><PageIntro k="page:ideas" />
        {data && <span className="cc-list-count">{plural(data.ideas.length, "idea")}</span>}
        <span className="ov-fill" />
        {data?.features?.report !== false && <Button kind={view === "report" ? "primary" : "secondary"} onClick={() => go({ view: "report" })}>Report</Button>}
        {data?.can_configure && <Button kind={view === "settings" ? "primary" : "secondary"} onClick={() => go({ view: "settings" })}>Workflow settings</Button>}
        {data?.can_suggest !== false && <Button kind="primary" onClick={() => setSuggesting(true)}>Suggest an idea</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-explorer-body">
        {data && <StageRail data={data} view={view} stage={v.stage} onPick={go} onDeleteView={(id) => api.deleteIdeaView(id).then(load, (e) => setError(message(e)))} />}
        <div className="cc-files-pane">
          {!data && !error && <p className="cc-none cc-idea-pad" role="status">Loading…</p>}
          {data && view === "report" && <IdeasReport api={api} stages={stages} onStage={(k) => go({ stage: k })} />}
          {data && view === "settings" && <IdeasSettings api={api} onSaved={(t) => { onNotice(t); load(); }} />}
          {data && view === "board" && <Board api={api} data={data} filters={filters} onOpen={openIdea} onStage={(k) => go({ stage: k })} onChanged={load} onNotice={onNotice} />}
          {data && (view === "stage" || view === "mine" || view === "my") &&
            <StageList key={view + (stage?.key ?? "")} api={api} data={data} stage={view === "stage" ? stage : null} mode={view as "stage" | "mine" | "my"} filters={filters}
              onOpen={openIdea} onChanged={load} onNotice={onNotice} onError={setError} />}
        </div>
      </div>
      {suggesting && data && <SuggestDialog api={api} departments={data.departments ?? []} currency={data.currency} onClose={() => setSuggesting(false)}
        onOpen={(id) => { setSuggesting(false); openIdea(id); }}
        onSaved={(id, title) => { setSuggesting(false); onNotice("Thanks: suggested " + title + "."); load(); openIdea(id); }} />}
    </section>
  );
}

/** The stage rail (layout E): the board, Assigned to me, My ideas, then each group's stages with counts and late counts, then saved views. */
function StageRail({ data, view, stage, onPick, onDeleteView }: { data: IdeaList; view: string; stage: string; onPick: (p: Record<string, string | null>) => void;
  onDeleteView: (id: string) => void }) {
  const [hidden, setHidden] = usePersistent("panel.ideas.stages.hidden", false);
  const stages = data.stages ?? [];
  const count = (k: string) => data.ideas.filter((i) => i.status === k).length;
  const late = (k: string) => data.ideas.filter((i) => i.status === k && (i.overdue ?? 0) > 0).length;
  const low = (k: string) => data.ideas.filter((i) => i.status === k && i.below_expected).length;
  const mine = data.ideas.filter((i) => i.assigned_to_me && i.stage_kind !== "closed").length;
  const row = (key: string, on: boolean, label: ReactNode, n: ReactNode, pick: Record<string, string | null>, dot?: string) =>
    <li key={key}><div className={"cc-tree-row" + (on ? " is-on" : "")} style={{ paddingLeft: 8 }}>
      <button type="button" className="cc-tree-name" aria-current={on ? "page" : undefined} onClick={() => onPick(pick)}>
        {dot && <span className="cc-idea-dot" style={{ background: dot }} aria-hidden="true" />}<span className="cc-tree-text">{label}</span><span className="cc-tree-n">{n}</span></button></div></li>;
  return <SidePanel as="nav" title="Stages" side="left" collapsed={hidden} onToggle={() => setHidden(!hidden)} className="cc-tree-pane cc-idea-rail">
    <ul className="cc-tree" aria-label="Stages">
      {row("board", view === "board", "All stages (board)", data.ideas.length, { view: "board" })}
      {row("mine", view === "mine", "Assigned to me", <strong>{mine}</strong>, { view: "mine" })}
      {row("my", view === "my", "My ideas", data.ideas.filter((i) => i.mine).length, { view: "my" })}
      {GROUPS.map((g) => { const ss = stages.filter((s) => g.kinds.includes(s.kind)); if (!ss.length) return null;
        return <li key={g.name}><div className="cc-idea-group">{g.name}</div><ul>{ss.map((s) => {
          const l = late(s.key), w = s.kind === "live" ? low(s.key) : 0;
          return row(s.key, view === "stage" && stage === s.key, s.name, <>{count(s.key)}{l ? <span className="cc-idea-late"> · {l} late</span> : null}
            {w ? <span className="cc-idea-late"> · {w} low</span> : null}</>, { stage: s.key }, colourOf(s.colour)); })}</ul></li>; })}
      {(data.views ?? []).length > 0 && <li><div className="cc-idea-group">My views</div><ul>{data.views!.map((sv) =>
        <li key={sv.id}><div className="cc-tree-row" style={{ paddingLeft: 8 }}>
          <a className="cc-tree-name" href={"#/" + PAGE + "?" + sv.query} onClick={() => setTimeout(() => window.dispatchEvent(new HashChangeEvent("hashchange")), 0)}><span className="cc-tree-text">{sv.name}</span></a>
          <button type="button" className="cc-tree-chev" aria-label={"Delete the view " + sv.name} title="Delete this view" onClick={() => onDeleteView(sv.id)}>×</button></div></li>)}</ul></li>}
    </ul>
  </SidePanel>;
}

type ListFilters = ReturnType<typeof useListState>;

/** The filter bar: search and the filters of every stage, then the stage's own; each a pick list with counts. */
function FilterBar({ data, list, filters, keys, label }: { data: IdeaList; list: Idea[]; filters: ListFilters; keys: FilterKey[]; label: string }) {
  const v = filters.values;
  const choice = (k: FilterKey, name: string, options: { value: string; label: string }[]) =>
    <ChoiceFilter key={k} label={name} options={options} value={choicesOf(v[k])} onChange={(x) => filters.set({ [k]: choiceText(x) })} search={options.length > 6} />;
  const single = (k: FilterKey, name: string, options: { value: string; label: string }[]) =>
    <Select key={k} aria-label={name} value={v[k] ?? ""} onChange={(e) => filters.set({ [k]: e.target.value })} options={[{ value: "", label: name + ": Any" }, ...options]} />;
  const depts = peopleChoices(list, (i) => i.department).map((o) => ({ ...o, label: o.label.replace(/^User: /, "") }));
  const assignees = [{ value: "me", label: "Me" }, { value: "none", label: "Nobody yet" }, ...peopleChoices(list, (i) => i.assignee)];
  const parts: Record<FilterKey, () => ReactNode> = {
    q: () => null, dept: () => choice("dept", "Department", depts), assignee: () => choice("assignee", "With", assignees),
    owner: () => choice("owner", "Business owner", peopleChoices(list, (i) => i.owner)),
    overdue: () => <label key="overdue" className="cc-idea-check"><input type="checkbox" checked={v.overdue === "1"} onChange={(e) => filters.set({ overdue: e.target.checked ? "1" : "" })} /> Late only</label>,
    since: () => <span key="since" className="cc-idea-named"><span>In stage since</span>
      <DateRange label="In stage since" value={rangeOf(v.since)} onChange={(x) => filters.set({ since: rangeText(x) })} /></span>,
    due: () => <span key="due" className="cc-idea-named"><span>Due</span>
      <DateRange label="Due" ahead value={rangeOf(v.due)} onChange={(x) => filters.set({ due: rangeText(x) })} choices={["today", "next7", "next30", "custom"]} /></span>,
    by: () => choice("by", "Suggested by", peopleChoices(list, (i) => i.submitted_by)),
    score: () => single("score", "Score", [{ value: "80", label: "80 or more" }, { value: "60", label: "60 to 79" }, { value: "low", label: "Under 60" }, { value: "none", label: "Not scored" }]),
    complexity: () => choice("complexity", "Complexity", (data.scoring?.complexity ?? []).map((l) => ({ value: l.key, label: l.name }))),
    approval: () => single("approval", "Approval", [{ value: "pending", label: "Waiting" }, { value: "approved", label: "Approved" }, { value: "rejected", label: "Not approved" }, { value: "none", label: "None asked" }]),
    builder: () => choice("builder", "Builder", peopleChoices(list, (i) => i.builder)),
    tester: () => choice("tester", "Tester", peopleChoices(list, (i) => i.last_test?.tester)),
    result: () => single("result", "Last round", [{ value: "passed", label: "Passed" }, { value: "failed", label: "Failed" }, { value: "none", label: "None yet" }]),
    low: () => <label key="low" className="cc-idea-check"><input type="checkbox" checked={v.low === "1"} onChange={(e) => filters.set({ low: e.target.checked ? "1" : "" })} /> Below expected only</label>,
    agent: () => single("agent", "Agent", [{ value: "1", label: "Linked" }, { value: "0", label: "Not linked" }]),
  };
  return <div className="cc-list-filters" role="group" aria-label={label}>
    <span className="cc-list-search"><TextInput type="search" aria-label="Search" placeholder="Search title, department, people" value={v.q} list="cc-idea-titles"
      onChange={(e) => filters.set({ q: e.target.value })} /></span>
    <datalist id="cc-idea-titles">{list.map((i) => <option key={i.id} value={i.title} />)}</datalist>
    {(["dept", "assignee", "owner", ...keys, "since", "due", "overdue"] as FilterKey[]).filter((k, n, a) => a.indexOf(k) === n).map((k) => parts[k]())}
  </div>;
}

const FILTER_NAMES: Record<FilterKey, string> = { q: "Search", dept: "Department", assignee: "With", owner: "Business owner", overdue: "Late only", since: "In stage since", due: "Due",
  by: "Suggested by", score: "Score", complexity: "Complexity", approval: "Approval", builder: "Builder", tester: "Tester", result: "Last round", low: "Below expected", agent: "Agent" };

type Col = { key: string; name: string; full?: string; cell: (i: Idea) => ReactNode; title?: (i: Idea) => string | undefined; sort?: (i: Idea) => string | number };

/** The columns a stage shows (layout E): those of every stage, then the stage's own. */
function columnsFor(stage: Stage | null, mode: string, stages: Stage[]): Col[] {
  const lateText = (i: Idea) => i.due ? <span className={i.overdue ? "cc-idea-late" : undefined}>{day(i.due)}{i.overdue ? " · late" : ""}</span> : "";
  const name = (k: string) => stages.find((s) => s.key === k);
  const cols: Col[] = [
    { key: "title", name: "Idea", cell: (i) => <strong>{i.title}</strong>, title: (i) => i.description ?? undefined, sort: (i) => i.title.toLowerCase() },
  ];
  // testing and live stages have more columns of their own: there the department is a filter only, so the list fits at 1366 px
  if (stage?.kind !== "testing" && stage?.kind !== "live") cols.push({ key: "department", name: "Department", cell: (i) => i.department ?? "", sort: (i) => i.department ?? "" });
  if (!stage) cols.push({ key: "stage", name: "Stage", cell: (i) => <StagePill stage={name(i.status)} name={i.stage_name ?? i.status} />, sort: (i) => stages.findIndex((s) => s.key === i.status) });
  cols.push({ key: "assignee", name: "With", cell: (i) => withWho(i.assignee), sort: (i) => i.assignee ?? "" });
  const kind = stage?.kind;
  if (kind === "open" || kind === "approved" || !stage) cols.push({ key: "score", name: "Score", cell: (i) => i.score ?? <span title="Not scored yet">–</span>, sort: (i) => i.score ?? -1 });
  if (kind === "open") cols.push({ key: "votes", name: "Votes", cell: (i) => i.votes, sort: (i) => i.votes },
    { key: "submitted_by", name: "Suggested by", cell: (i) => i.submitted_by, sort: (i) => i.submitted_by });
  if (kind === "open" || kind === "approved") cols.push({ key: "hours", name: "Hours a year", cell: (i) => i.hours_year ? num(i.hours_year) : "", sort: (i) => i.hours_year,
    title: (i) => i.value_year != null ? "Value a year: " + num(i.value_year) + " " + (i.currency ?? "") : undefined });
  if (kind === "approved") cols.push({ key: "approval", name: "Approval", cell: (i) => i.pending_stage ? "Waiting" : i.approval_state === "approved" ? "Approved" + (i.approval_by ? " by " + i.approval_by : "") : "", sort: (i) => i.approval_state ?? "" });
  if (kind === "building") cols.push({ key: "builder", name: "Builder", cell: (i) => i.builder ?? "", sort: (i) => i.builder ?? "" },
    { key: "target", name: "Target date", cell: (i) => day(i.target_date), sort: (i) => i.target_date ?? "" },
    { key: "agent", name: "Agent", cell: (i) => i.bot_path ? i.bot_path.replace(/\.flow\.json$/, "") : <span className="cc-none">Not linked</span>, sort: (i) => i.bot_path ?? "" });
  // one column for the last test round (its number, result and counts), so a testing stage fits at 1366 px
  if (kind === "testing") cols.push({ key: "result", name: "Last round", cell: (i) => !i.last_test ? <span className="cc-none">None yet</span> : <span className={i.last_test.result === "failed" ? "cc-idea-late" : undefined}>
      {i.last_test.round_no}: {i.last_test.result === "passed" ? "passed" : "failed"}{i.last_test.passed != null ? ", " + i.last_test.passed + " of " + ((i.last_test.passed ?? 0) + (i.last_test.failed ?? 0)) : ""}</span>,
      title: (i) => i.last_test ? "Round " + i.last_test.round_no : undefined, sort: (i) => (i.last_test?.result ?? "") + String(i.last_test?.round_no ?? 0).padStart(4, "0") },
    { key: "tester", name: "Tester", cell: (i) => i.last_test?.tester ?? "", sort: (i) => i.last_test?.tester ?? "" },
    { key: "owner", name: "Owner", full: "Business owner", cell: (i) => i.owner ?? "", sort: (i) => i.owner ?? "" });
  if (kind === "live") cols.push({ key: "agent", name: "Agent", cell: (i) => i.bot_path ? i.bot_path.replace(/\.flow\.json$/, "") : "", sort: (i) => i.bot_path ?? "" },
    { key: "expected", name: "Expected a month", cell: (i) => i.expected_hours_month != null ? i.expected_hours_month + " h" : "", sort: (i) => i.expected_hours_month ?? 0 },
    { key: "saved", name: "Saved (30 days)", cell: (i) => i.hours_saved_30_days != null ? <span className={i.below_expected ? "cc-idea-late" : undefined}>{i.hours_saved_30_days} h{i.below_expected ? " · low" : ""}</span> : "",
      sort: (i) => i.hours_saved_30_days ?? 0 });
  if (kind === "closed") cols.push({ key: "closed_by", name: "Closed by", cell: (i) => i.updated_by ?? "", sort: (i) => i.updated_by ?? "" },
    { key: "closed_on", name: "Closed on", cell: (i) => day(i.stage_entered), sort: (i) => i.stage_entered ?? "" });
  else {
    // the date the idea came into the stage and how many days ago, in one column
    cols.push({ key: "since", name: "Since", full: "In stage since", cell: (i) => i.stage_entered ? day(i.stage_entered) + " · " + plural(i.days_in_stage ?? 0, "day") : "",
      title: (i) => stage ? "In " + stage.name + " for " + plural(i.days_in_stage ?? 0, "day") : undefined, sort: (i) => i.stage_entered ?? "" });
    if (kind !== "live") cols.push({ key: "due", name: "Due", cell: lateText, sort: (i) => i.due ?? "9999" });
  }
  if (mode === "my") cols.push({ key: "suggested", name: "Suggested", cell: (i) => when(i.submitted), sort: (i) => i.submitted });
  return cols;
}

/** The ideas of one stage (or those assigned to the person, or theirs), with the stage's filters, columns and bulk actions. */
function StageList({ api, data, stage, mode, filters, onOpen, onChanged, onNotice, onError }: { api: CrApi; data: IdeaList; stage: Stage | null; mode: "stage" | "mine" | "my";
  filters: ListFilters; onOpen: (id: string) => void; onChanged: () => void; onNotice: (t: string) => void; onError: (e: string) => void }) {
  const [picked, setPicked] = useState<string[]>([]);
  const [acting, setActing] = useState<{ ids: string[]; action: IdeaAction; title: string } | null>(null);
  const [saving, setSaving] = useState(false);
  const [hiddenCols, setHiddenCols] = useState<string[]>(data.hidden_columns ?? []);
  const [size, setSize] = useRowsPerPage("ideas", 50);
  const stages = data.stages ?? [];
  const first = stages[0]?.key === stage?.key;
  const principals = useMemo(() => data.my_principals ?? [], [data.my_principals]);
  const base = useMemo(() => data.ideas.filter((i) => mode === "stage" ? i.status === stage?.key : mode === "mine" ? i.assigned_to_me && i.stage_kind !== "closed" : i.mine),
    [data, stage, mode]);
  const f = filters.values as Filters;
  const all = columnsFor(stage, mode, stages);
  const cols = all.filter((c) => c.key === "title" || !hiddenCols.includes(c.key));
  const sortCol = all.find((c) => c.key === filters.values.sort) ?? all.find((c) => c.key === (stage?.kind === "open" && !first ? "score" : "due")) ?? all[0];
  // with no sort chosen: highest score first while assessing, else the soonest due
  const desc = filters.values.sort ? filters.values.desc === "1" : sortCol.key === "score";
  const shown = useMemo(() => {
    const l = base.filter((i) => matches(i, f, principals));
    const by = sortCol.sort ?? (() => 0);
    return [...l].sort((a, b) => { const x = by(a), y = by(b); return (desc ? -1 : 1) * (x < y ? -1 : x > y ? 1 : 0); });
  }, [base, filters.values, data.my_principals, sortCol.key, desc, stage, mode]);   // eslint-disable-line react-hooks/exhaustive-deps
  // ideas filtered out are no longer selected (state changes only when something was dropped)
  useEffect(() => setPicked((p) => { const keep = p.filter((id) => shown.some((i) => i.id === id)); return keep.length === p.length ? p : keep; }), [shown]);
  const keys = stageFilters(stage, first);
  // the actions every picked idea allows (the server checks each one again)
  const common = useMemo(() => {
    const sel = shown.filter((i) => picked.includes(i.id));
    if (!sel.length) return [];
    const key = (a: IdeaAction) => a.action + ">" + a.to;
    return (sel[0].actions ?? []).filter((a) => sel.every((i) => (i.actions ?? []).some((b) => key(b) === key(a))));
  }, [shown, picked]);
  const bulk = (a: IdeaAction) => {
    if (a.action === "forward" || a.action === "resume")
      api.bulkIdeas(picked, { stage: a.to }).then((r) => { const bad = r.results.filter((x) => !x.ok);
        if (bad.length) onError((r.results.length - bad.length) + " moved; " + bad.length + " not: " + bad.map((b) => b.error).slice(0, 2).join(" "));
        else onNotice(actionLabel(a) + ": " + plural(picked.length, "idea") + "."); setPicked([]); onChanged(); }, (e) => onError(message(e)));
    else setActing({ ids: picked, action: a, title: plural(picked.length, "idea") });
  };
  const exportCsv = () => api.ideasCsv(shown.map((i) => i.id)).then((b) => { const a = document.createElement("a"); a.href = URL.createObjectURL(b);
    a.download = "automation-ideas.csv"; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 1000); }, (e) => onError(message(e)));
  const title = mode === "mine" ? "Assigned to me" : mode === "my" ? "My ideas" : stage?.name ?? "";
  const vote = (i: Idea) => api.voteIdea(i.id).then(onChanged, (e) => onError(message(e)));
  const allPicked = shown.length > 0 && shown.every((i) => picked.includes(i.id));
  return <>
    <div className="cc-pane-head cc-idea-head">
      {stage && <span className="cc-idea-dot is-big" style={{ background: colourOf(stage.colour) }} aria-hidden="true" />}
      <h2>{title}</h2>
      <span className="cc-none">{plural(base.length, "idea")}
        {stage?.assignee ? " · default assignee: " + (stage.assignee === "builder" ? "the builder" : stage.assignee === "owner" ? "the business owner" : stage.assignee === "submitter" ? "the person who suggested it" : withWho(stage.assignee)) : ""}
        {stage?.limit_days ? " · limit " + plural(stage.limit_days, "day") : ""}</span>
      <span className="ov-fill" />
      <ChoiceFilter label="Columns" any="All" options={all.filter((c) => c.key !== "title").map((c) => ({ value: c.key, label: "Hide " + c.name }))} value={hiddenCols}
        onChange={(x) => { setHiddenCols(x); api.ideaColumns(x).catch(() => { /* kept for this visit */ }); }} />
      <Button kind="secondary" onClick={() => setSaving(true)}>Save as view</Button>
      {data.features?.export !== false && <Button kind="secondary" disabled={!shown.length} onClick={exportCsv}>Export CSV</Button>}
      <RefreshButton onClick={onChanged} />
    </div>
    <div className="cc-list-tools"><FilterBar data={data} list={base} filters={filters} keys={keys} label={title + " filters"} /></div>
    <div className="cc-list-panel">
      <FilterSummary table={title} shown={shown.length} total={base.length} noun={["idea", "ideas"]} onClear={() => filters.reset(["view", "stage", "sort", "desc"])}
        chips={FILTER_KEYS.filter((k) => f[k]).map((k) => ({ key: k, label: FILTER_NAMES[k] + (k === "overdue" || k === "low" ? ""
          : ": " + (k === "since" || k === "due" ? rangeLabel(rangeOf(f[k]!)) : (f[k] ?? "").split("\n").map((x) => x === "me" ? "Me" : x === "none" ? "None" : x.replace(/^user:/, "")).join(", "))),
          onRemove: () => filters.set({ [k]: "" }) }))} />
      {picked.length > 0 && <div className="cc-list-bulk" role="region" aria-label="Selected ideas"><strong>{picked.length} selected</strong>
        {common.map((a) => <Button key={a.action + a.to} kind={a.action === "forward" ? "primary" : "secondary"} onClick={() => bulk(a)}>{actionLabel(a)}</Button>)}
        {!common.length && <span className="cc-none">No action fits every selected idea.</span>}
        <Button kind="plain" onClick={() => setPicked([])}>Clear selection</Button></div>}
      <div className="cc-list-scroll">
        <table className="cc-list-table cc-idea-table" aria-label={title + " list"}>
          <thead><tr><th scope="col" className="cc-idea-pick"><input type="checkbox" aria-label="Select all shown" checked={allPicked}
            onChange={(e) => setPicked(e.target.checked ? shown.map((i) => i.id) : [])} /></th>
            {cols.map((c) => <th key={c.key} scope="col" aria-sort={sortCol.key === c.key ? (desc ? "descending" : "ascending") : undefined}>
              <button type="button" className="cc-idea-sort" title={c.full} aria-label={c.full} data-dir={sortCol.key === c.key ? (desc ? "desc" : "asc") : undefined}
                onClick={() => filters.set({ sort: c.key, desc: (sortCol.key === c.key ? !desc : false) ? "1" : "" })}>{c.name}</button></th>)}
            <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>
            {pageRows(shown, filters.page, size).map((i) => <tr key={i.id} onClick={rowClick(() => onOpen(i.id))} aria-selected={picked.includes(i.id)}>
              <td className="cc-idea-pick"><input type="checkbox" aria-label={"Select " + i.title} checked={picked.includes(i.id)}
                onChange={(e) => setPicked(e.target.checked ? [...picked, i.id] : picked.filter((x) => x !== i.id))} /></td>
              {cols.map((c) => <td key={c.key} className={c.key === "title" ? "cc-idea-titlecell" : undefined} title={c.title?.(i)}>{c.cell(i)}</td>)}
              <td className="cc-list-menu"><RowMenu label={"Actions for " + i.title} items={[
                { key: "open", label: "Open", onSelect: () => onOpen(i.id) },
                { key: "vote", label: i.voted ? "Take back your vote" : "Vote for it", onSelect: () => vote(i) },
                ...(i.actions ?? []).map((a, n) => ({ key: a.action + a.to, label: actionLabel(a), separatorBefore: n === 0,
                  onSelect: () => a.action === "forward" || a.action === "resume" ? api.moveIdea(i.id, a.to).then(() => { onNotice(actionLabel(a) + ": " + i.title + "."); onChanged(); }, (e) => onError(message(e)))
                    : setActing({ ids: [i.id], action: a, title: i.title }) }))]} /></td>
            </tr>)}
            {!shown.length && <tr className="is-static"><td colSpan={cols.length + 2} className="cc-none">{base.length ? "No ideas match. Clear the filters to see them all."
              : mode === "mine" ? "Nothing waits for you." : mode === "my" ? "You have not suggested an idea yet." : "No ideas in " + title + "."}</td></tr>}
          </tbody>
        </table>
      </div>
      <Pager total={shown.length} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} />
    </div>
    {acting && <ActionDialog api={api} ids={acting.ids} title={acting.title} action={acting.action} onClose={() => setActing(null)}
      onDone={(t) => { setActing(null); setPicked([]); onNotice(t); onChanged(); }} />}
    {saving && <SaveView api={api} onClose={() => setSaving(false)} onSaved={(n) => { setSaving(false); onNotice("Saved the view " + n + "."); onChanged(); }} />}
  </>;
}

function SaveView({ api, onClose, onSaved }: { api: CrApi; onClose: () => void; onSaved: (name: string) => void }) {
  const [name, setName] = useState("");
  const [error, setError] = useState<string | null>(null);
  const q = addressQuery(); q.delete("idea"); q.delete("page");
  const go = () => api.saveIdeaView(name.trim(), q.toString()).then(() => onSaved(name.trim()), (e) => setError(message(e)));
  return <Dialog open title="Save as view" width={480} onClose={onClose}
    footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!name.trim()} onClick={go}>Save</Button></>}>
    {error && <p className="st-alert" role="alert">{error}</p>}
    <p>The stage, filters and sort as they are now. The view shows under My views; saving one with the same name replaces it.</p>
    <Field label="Name">{(id) => <TextInput id={id} value={name} maxLength={80} autoFocus placeholder="Finance ideas late in SIT" onChange={(e) => setName(e.target.value)}
      onKeyDown={(e) => { if (e.key === "Enter" && name.trim()) go(); }} />}</Field>
  </Dialog>;
}

/** All stages at once (C9 A + workflow): a column per stage, closed stages folded at the end; the common filters apply. */
function Board({ api, data, filters, onOpen, onStage, onChanged, onNotice }: { api: CrApi; data: IdeaList; filters: ListFilters; onOpen: (id: string) => void;
  onStage: (k: string) => void; onChanged: () => void; onNotice: (t: string) => void }) {
  const [acting, setActing] = useState<{ ids: string[]; action: IdeaAction; title: string } | null>(null);
  const stages = data.stages ?? [];
  const f = filters.values as Filters;
  const shown = data.ideas.filter((i) => matches(i, f, data.my_principals ?? []));
  const openStages = stages.filter((s) => s.kind !== "closed"), closed = stages.filter((s) => s.kind === "closed");
  const act = (i: Idea, a: IdeaAction) => a.action === "forward" || a.action === "resume"
    ? api.moveIdea(i.id, a.to).then(() => { onNotice(actionLabel(a) + ": " + i.title + "."); onChanged(); }, (e) => onNotice(message(e)))
    : setActing({ ids: [i.id], action: a, title: i.title });
  return <>
    <div className="cc-list-tools"><FilterBar data={data} list={data.ideas} filters={filters} keys={[]} label="Board filters" /></div>
    <div className="cc-idea-board" role="list" aria-label="Ideas by stage">
      {openStages.map((s) => { const items = shown.filter((i) => i.status === s.key);
        return <section key={s.key} className="cc-idea-col" role="listitem" aria-label={s.name + ": " + plural(items.length, "idea")}>
          <h3 style={{ borderTopColor: colourOf(s.colour) }}><button type="button" className="cc-link" onClick={() => onStage(s.key)}>{s.name}</button><span>{items.length}</span></h3>
          <ul>{items.map((i) => <li key={i.id} className="cc-idea-card2" onClick={rowClick(() => onOpen(i.id))}>
            <div className="cc-idea-ct"><button type="button" className="cc-idea-open" onClick={() => onOpen(i.id)}>{i.title}</button>
              <RowMenu label={"Actions for " + i.title} items={[{ key: "open", label: "Open", onSelect: () => onOpen(i.id) },
                ...(i.actions ?? []).map((a, n) => ({ key: a.action + a.to, label: actionLabel(a), separatorBefore: n === 0, onSelect: () => act(i, a) }))]} /></div>
            <span className="cc-none">{[i.department, i.score != null ? "score " + i.score : null, i.votes ? "▲ " + i.votes : null].filter(Boolean).join(" · ")}</span>
            <span>With <strong>{withWho(i.assignee)}</strong>{i.overdue ? <span className="cc-idea-late"> · {plural(i.overdue, "day")} late</span> : i.due ? " · due " + day(i.due) : ""}</span>
          </li>)}{!items.length && <li className="cc-none cc-idea-empty">None</li>}</ul>
        </section>; })}
    </div>
    <p className="cc-idea-closedline">Closed: {closed.map((s, n) => <span key={s.key}>{n ? " · " : ""}<button type="button" className="cc-link" onClick={() => onStage(s.key)}>
      {s.name} ({shown.filter((i) => i.status === s.key).length})</button></span>)}</p>
    {acting && <ActionDialog api={api} ids={acting.ids} title={acting.title} action={acting.action} onClose={() => setActing(null)}
      onDone={(t) => { setActing(null); onNotice(t); onChanged(); }} />}
  </>;
}

/**
 * RU-081: the agent built is picked from the repository's agents (type to search, grouped by folder), not typed, so a
 * wrong path cannot be saved quietly; the server checks it too. A typed path only when the list cannot be read.
 */
export function AgentBuilt({ api, value, onChange }: { api: CrApi; value: string; onChange: (v: string) => void }) {
  const [list, setList] = useState<string[] | null | undefined>(undefined);
  useEffect(() => { api.agents().then((b) => setList(b.map((x) => x.path).filter((p) => p.endsWith(".flow.json")).sort()), () => setList(null)); }, [api]);
  const hint = "Its runs show the hours saved.";
  if (list === null) return <Field label="Agent built" hint={"Its path, such as Finance/Invoices.flow.json. " + hint}>{(id) =>
    <TextInput id={id} value={value} maxLength={400} onChange={(e) => onChange(e.target.value)} />}</Field>;
  const name = (p: string) => p.replace(/\.flow\.json$/, "").split("/").pop()!;
  const options = [{ value: "", label: "None" },
    ...(list ?? []).map((p) => ({ value: p, label: name(p), description: p, group: p.includes("/") ? p.slice(0, p.lastIndexOf("/")) : undefined })),
    ...(value && list && !list.includes(value) ? [{ value, label: name(value) + " (not in the repository)", description: value }] : [])];
  return <Field label="Agent built" hint={hint}>{(id) =>
    <Select id={id} searchable kind="agents" noun="agents" value={value} onChange={(e) => onChange(e.target.value)} options={options} />}</Field>;
}
