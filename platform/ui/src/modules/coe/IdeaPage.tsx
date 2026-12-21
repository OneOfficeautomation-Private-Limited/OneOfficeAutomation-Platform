import "./consoleApi";
import { useEffect, useRef, useState } from "react";
import type { CrApi } from "../../api/cr";
import { Button, Field, Menu, PageError, PrincipalPicker, Select, TextArea, TextInput, type MenuItem } from "../../components";
import { when } from "../../console/ListParts";
import type { IdeaAction, IdeaDetail, IdeaList, Stage } from "./consoleApi";
import { AgentBuilt } from "./Ideas";
import { ActionDialog, DepartmentField, PlanDialog, TestDialog, usePeople } from "./IdeaDialogs";
import { ACTION_PAST, actionLabel, colourOf, day, num, plural, withWho } from "./ideaParts";

const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const str = (n?: number | null) => n == null ? "" : String(n);
const asNum = (s: string) => s.trim() === "" ? null : Number(s);
const PART_NAMES = { automatable: "How automatable", benefit: "Benefit", ease: "Ease of building" } as const;

/** A stage's name chip in its colour. */
export function StagePill({ stage, name }: { stage?: Stage | null; name: string }) {
  return <span className="cc-idea-stage" style={{ borderColor: colourOf(stage?.colour), color: colourOf(stage?.colour) }}>
    <span className="cc-idea-dot" style={{ background: colourOf(stage?.colour) }} />{name}</span>;
}

/**
 * One idea (C16, layout A): the actions the person may take now on top, then the idea in sections (process, value,
 * assessment, delivery, stage dates, tests, comments, files, history) with the score and the people beside them. Each
 * part is changed by the people who may (the server keeps the rest as it was).
 */
export function IdeaPage({ api, id, list, onBack, onNotice, onChanged }: { api: CrApi; id: string; list: IdeaList; onBack: () => void;
  onNotice: (t: string) => void; onChanged: () => void }) {
  const [d, setD] = useState<IdeaDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [acting, setActing] = useState<IdeaAction | null>(null);
  const [testing, setTesting] = useState(false);
  const [planning, setPlanning] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const load = () => api.idea(id).then((x) => { setD(x); setError(null); }, (e) => setError(message(e)));
  useEffect(() => { setD(null); load(); }, [id]);   // eslint-disable-line react-hooks/exhaustive-deps
  const stages = list.stages ?? [];
  const stageOf = (k?: string | null) => stages.find((s) => s.key === k) ?? null;
  const changed = (text: string) => { onNotice(text); load(); onChanged(); };
  if (error && !d) return <section className="st-page cc-home cc-idea-page"><Button kind="plain" onClick={onBack}>← All ideas</Button><PageError text={error} /></section>;
  if (!d) return <section className="st-page cc-home cc-idea-page"><p className="cc-none" role="status">Loading…</p></section>;
  const stage = stageOf(d.status);
  const actions = d.actions ?? [];
  const forward = actions.filter((a) => a.action === "forward" || a.action === "resume");
  const others = actions.filter((a) => a.action !== "forward" && a.action !== "resume");
  const signOff = !!stage?.checks.includes("signed_off");
  const run = (a: IdeaAction) => {
    if (a.action === "forward" || a.action === "resume") api.moveIdea(d.id, a.to).then(() => changed(actionLabel(a) + ": " + d.title + "."), (e) => setError(message(e)));
    else setActing(a);
  };
  const items: MenuItem[] = [
    ...others.map((a) => ({ key: a.action + a.to, label: actionLabel(a), onSelect: () => run(a) })),
    ...(d.can_plan ? [{ key: "plan", label: "Change planned dates…", separatorBefore: others.length > 0, onSelect: () => setPlanning(true) }] : []),
    ...(list.can_build && list.features?.start_building !== false && !d.bot_path && (d.stage_kind === "open" || d.stage_kind === "approved")
      ? [{ key: "build", label: "Start building", onSelect: () => { api.startBuildingIdea(d.id).then((x) => { setD(x); onChanged(); onNotice("Made the agent " + x.bot_path + " and linked it."); }, (e) => setError(message(e))); } }] : []),
    ...(list.can_manage || (d.mine && d.status === stages[0]?.key) ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setDeleting(true) }] : []),
  ];
  return (
    <section className="st-page cc-home cc-idea-page" aria-labelledby="cc-idea-title">
      <div className="cc-idea-top">
        <Button kind="plain" onClick={onBack}>← All ideas</Button>
        <h1 id="cc-idea-title" className="cc-idea-title">{d.title}</h1>
        <StagePill stage={stage} name={d.stage_name ?? d.status} />
        <span className="ov-fill" />
        <Button kind={d.voted ? "secondary" : "plain"} aria-pressed={d.voted} onClick={() => api.voteIdea(d.id).then(() => { load(); onChanged(); }, (e) => setError(message(e)))}>
          ▲ {d.votes} {d.voted ? "Voted" : "Vote"}</Button>
        {d.can_test && <Button kind={forward.length ? "secondary" : "primary"} onClick={() => setTesting(true)}>{signOff ? "Sign off…" : "Record test round…"}</Button>}
        {forward.map((a) => <Button key={a.action + a.to} kind="primary" onClick={() => run(a)}>{actionLabel(a)}</Button>)}
        {items.length > 0 && <Menu label={"More actions for " + d.title} items={items} align="end"
          trigger={<button type="button" className="ui-btn ui-btn-secondary">More actions ▾</button>} />}
      </div>
      <p className="cc-idea-sub">With <strong>{withWho(d.assignee)}</strong>
        {d.stage_entered ? " · in " + (d.stage_name ?? d.status) + " since " + day(d.stage_entered) + " (" + plural(d.days_in_stage ?? 0, "day") + ")" : ""}
        {d.due ? <> · due {day(d.due)}{d.overdue ? <strong className="cc-idea-late"> · {plural(d.overdue, "day")} late</strong> : null}</> : null}
        {d.pending_stage ? <strong> · waiting for approval to {stageOf(d.pending_stage)?.name ?? d.pending_stage}</strong> : null}
        {" · suggested by " + d.submitted_by + " " + when(d.submitted)}</p>
      {error && <PageError text={error} />}
      {deleting && <div className="cc-list-bulk" role="alert"><span>Delete the idea {d.title}? Its comments, files, test rounds and history go with it.</span>
        <Button kind="danger" onClick={() => api.deleteIdea(d.id).then(() => { onNotice("Deleted the idea " + d.title + "."); onChanged(); onBack(); }, (e) => { setDeleting(false); setError(message(e)); })}>Delete</Button>
        <Button kind="plain" onClick={() => setDeleting(false)}>Cancel</Button></div>}
      <div className="cc-idea-cols">
        <div className="cc-idea-main">
          <IdeaForm key={d.updated + d.status} api={api} d={d} list={list} onSaved={(t) => changed(t)} />
          <Timeline d={d} stages={stages} onPlan={d.can_plan ? () => setPlanning(true) : undefined} />
          {(stage?.kind === "testing" || d.tests.length > 0) && <Tests d={d} stages={stages} />}
          {list.features?.comments !== false && <Comments api={api} d={d} onDone={(x, t) => { setD(x); if (t) onNotice(t); }} onError={setError} />}
          {list.features?.attachments !== false && <Files api={api} d={d} list={list} onDone={setD} onError={setError} />}
          <History d={d} stages={stages} />
        </div>
        <aside className="cc-idea-side" aria-label="Score and people">
          <ScoreCard d={d} />
          <div className="cc-idea-card"><h2>Value</h2>
            <dl className="cc-idea-dl">
              <dt>Hours a year</dt><dd>{d.hours_year ? num(d.hours_year) : "Not known yet"}</dd>
              {d.value_year != null && <><dt>Value a year</dt><dd>{num(d.value_year)} {d.currency}</dd></>}
              {d.money_year != null && <><dt>Money saved a year</dt><dd>{num(d.money_year)} {d.currency}</dd></>}
              {d.bot_path && <><dt>Saved (30 days)</dt><dd>{d.hours_saved_30_days != null ? d.hours_saved_30_days + " h of " + (d.expected_hours_month ?? "?") + " expected" : "No runs yet"}
                {d.below_expected && <strong className="cc-idea-late"> · below expected</strong>}</dd></>}
            </dl></div>
          <div className="cc-idea-card"><h2>People</h2>
            <dl className="cc-idea-dl">
              <dt>With</dt><dd>{withWho(d.assignee)}</dd>
              <dt>Business owner</dt><dd>{d.owner ?? "Not named"}</dd>
              <dt>Builder</dt><dd>{d.builder ?? "Not named"}</dd>
              <dt>Suggested by</dt><dd>{d.submitted_by}</dd>
              {d.approval_state && <><dt>Approval</dt><dd>{d.approval_state === "pending" ? "Waiting" : d.approval_state === "approved" ? "Approved" : "Not approved"}
                {d.approval_by ? " by " + d.approval_by : ""}{d.approval_comment ? ": " + d.approval_comment : ""}</dd></>}
            </dl></div>
        </aside>
      </div>
      {acting && <ActionDialog api={api} ids={[d.id]} title={d.title} action={acting} onClose={() => setActing(null)} onDone={(t) => { setActing(null); changed(t); }} />}
      {testing && <TestDialog api={api} idea={d} stageName={stage?.name ?? d.status} signOff={signOff} onClose={() => setTesting(false)}
        onDone={(x, t) => { setTesting(false); setD(x); onNotice(t); onChanged(); }} />}
      {planning && <PlanDialog api={api} idea={d} stages={stages} onClose={() => setPlanning(false)} onDone={(x) => { setPlanning(false); setD(x); onNotice("Saved the planned dates."); onChanged(); }} />}
    </section>
  );
}

/** The score and how it is made (C5): each part's points and weight; the questions still to mark. */
function ScoreCard({ d }: { d: IdeaDetail }) {
  const p = d.score_parts;
  return <div className="cc-idea-card cc-idea-score"><h2>Score</h2>
    <p className="cc-idea-big">{d.score ?? "–"}<span> / 100</span></p>
    {p?.parts.map((x) => <div key={x.part} className="cc-idea-bar"><span>{PART_NAMES[x.part]}</span>
      <span className="cc-idea-track" role="img" aria-label={PART_NAMES[x.part] + ": " + (x.value ?? "not marked") + " of 100, weight " + x.weight + "%"}>
        <span style={{ width: (x.value ?? 0) + "%" }} /></span><span>{x.value == null ? "–" : Math.round(x.value)} · {Math.round(x.weight)}%</span></div>)}
    {p && p.missing.length > 0 && <p className="cc-none">To mark: {p.missing.join(", ")}</p>}
  </div>;
}

/** The idea's fields, each part open to the people who may change it; one Save. */
function IdeaForm({ api, d, list, onSaved }: { api: CrApi; d: IdeaDetail; list: IdeaList; onSaved: (t: string) => void }) {
  const [v, setV] = useState({ title: d.title, description: d.description ?? "", department: d.department ?? "", process_owner: d.process_owner ?? "",
    volume_month: str(d.volume_month), minutes_each: str(d.minutes_each), inputs: d.inputs ?? "", money_year: str(d.money_year), error_rate: str(d.error_rate),
    compliance_risk: str(d.compliance_risk), customer_impact: str(d.customer_impact), complexity: d.complexity ?? "", hourly_cost: str(d.hourly_cost),
    notes: d.notes ?? "", bot_path: d.bot_path ?? "", target_date: d.target_date ?? "", owner: d.owner ?? "", builder: d.builder ?? "" });
  const [marks, setMarks] = useState<Record<string, string>>(() => {
    const m: Record<string, string> = { rules: str(d.rules_score), structured: str(d.structured_score), stable: str(d.stable_score) };
    for (const [k, x] of Object.entries(d.marks ?? {})) m[k] = String(x);
    return m;
  });
  const [error, setError] = useState<string | null>(null);
  const [dirty, setDirty] = useState(false);
  const people = usePeople(api);
  const set = (k: keyof typeof v) => (e: { target: { value: string } }) => { setDirty(true); setV({ ...v, [k]: e.target.value }); };
  const setTo = (k: keyof typeof v, x: string) => { setDirty(true); setV({ ...v, [k]: x }); };
  const questions = list.scoring?.questions ?? [];
  const levels = list.scoring?.complexity ?? [];
  const markOptions = [{ value: "", label: "Not marked" }, ...[1, 2, 3, 4, 5].map((n) => ({ value: String(n), label: String(n) }))];
  const any = d.can_edit_process || d.can_assess || d.can_deliver || d.can_assign;
  const save = () => {
    const m: Record<string, number | null> = {};
    for (const q of questions) if (!["customer_impact", "compliance_risk"].includes(q.key)) m[q.key] = asNum(marks[q.key] ?? "");
    api.saveIdea(d.id, { title: v.title.trim(), description: v.description, department: v.department, process_owner: v.process_owner,
      volume_month: asNum(v.volume_month), minutes_each: asNum(v.minutes_each), inputs: v.inputs, money_year: asNum(v.money_year), error_rate: asNum(v.error_rate),
      compliance_risk: asNum(v.compliance_risk), customer_impact: asNum(v.customer_impact),
      ...(d.can_assess ? { marks: m as Record<string, number>, complexity: v.complexity || null, hourly_cost: asNum(v.hourly_cost), notes: v.notes } : {}),
      ...(d.can_deliver ? { bot_path: v.bot_path, target_date: v.target_date || null } : {}),
      ...(d.can_assign ? { owner: v.owner || null, builder: v.builder || null } : {}) })
      .then(() => { setDirty(false); onSaved("Saved " + v.title.trim() + "."); }, (e) => setError(message(e)));
  };
  const one = (s: string) => s ? "user:" + s : "";
  return <form className="cc-idea-form" onSubmit={(e) => { e.preventDefault(); save(); }} aria-label="The idea">
    {error && <p className="st-alert" role="alert">{error}</p>}
    <section className="cc-idea-card"><h2>The process</h2>
      <fieldset disabled={!d.can_edit_process} className="cc-fieldset">
        <Field label="What should be automated">{(id) => <TextInput id={id} value={v.title} maxLength={200} onChange={set("title")} />}</Field>
        <Field label="How it is done today">{(id) => <TextArea id={id} rows={3} maxLength={4000} value={v.description} onChange={set("description")} />}</Field>
        <div className="cc-idea-grid3">
          <DepartmentField value={v.department} departments={list.departments ?? []} onChange={(x) => setTo("department", x)} />
          <Field label="Who runs the process">{(id) => <TextInput id={id} value={v.process_owner} maxLength={120} onChange={set("process_owner")} />}</Field>
          <Field label="What it needs to start">{(id) => <TextInput id={id} value={v.inputs} maxLength={1000} placeholder="For example: period, company code" onChange={set("inputs")} />}</Field>
          <Field label="Cases a month">{(id) => <TextInput id={id} type="number" min={0} value={v.volume_month} onChange={set("volume_month")} />}</Field>
          <Field label="Minutes each by hand">{(id) => <TextInput id={id} type="number" min={0} value={v.minutes_each} onChange={set("minutes_each")} />}</Field>
          <Field label={"Money saved a year" + (list.currency ? " (" + list.currency + ")" : "")}>{(id) => <TextInput id={id} type="number" min={0} value={v.money_year} onChange={set("money_year")} />}</Field>
          <Field label="Errors today (%)">{(id) => <TextInput id={id} type="number" min={0} max={100} value={v.error_rate} onChange={set("error_rate")} />}</Field>
          <Field label="Compliance risk (1-5)">{(id) => <Select id={id} value={v.compliance_risk} onChange={set("compliance_risk")} options={markOptions} />}</Field>
          <Field label="Effect on customers (1-5)">{(id) => <Select id={id} value={v.customer_impact} onChange={set("customer_impact")} options={markOptions} />}</Field>
        </div>
      </fieldset>
    </section>
    {(d.can_assess || d.score != null || d.notes) && <section className="cc-idea-card"><h2>Assessment</h2>
      <fieldset disabled={!d.can_assess} className="cc-fieldset">
        <div className="cc-idea-grid3">
          {questions.filter((q) => !["customer_impact", "compliance_risk"].includes(q.key)).map((q) =>
            <Field key={q.key} label={q.name + " (1-5)"} hint={q.help_5 ? "5: " + q.help_5 : undefined}>{(id) =>
              <Select id={id} value={marks[q.key] ?? ""} onChange={(e) => { setDirty(true); setMarks({ ...marks, [q.key]: e.target.value }); }} options={markOptions} />}</Field>)}
          <Field label="Complexity to build">{(id) => <Select id={id} value={v.complexity} onChange={set("complexity")}
            options={[{ value: "", label: "Not judged" }, ...levels.map((l) => ({ value: l.key, label: l.name }))]} />}</Field>
          <Field label={"Cost of an hour" + (list.currency ? " (" + list.currency + ")" : "")} hint="Empty: the department's, or the one in Settings">{(id) =>
            <TextInput id={id} type="number" min={0} value={v.hourly_cost} onChange={set("hourly_cost")} />}</Field>
        </div>
        {d.notes !== undefined && <Field label="Team notes" hint="Seen by the automation team only.">{(id) => <TextArea id={id} rows={2} maxLength={4000} value={v.notes} onChange={set("notes")} />}</Field>}
      </fieldset>
    </section>}
    <section className="cc-idea-card"><h2>Delivery</h2>
      <div className="cc-idea-grid3">
        <Field label="Business owner" hint="Signs off UAT.">{(id) => <PrincipalPicker id={id} value={one(v.owner)} kinds={["user"]} single disabled={!d.can_assign} source={people}
          label="Business owner" onChange={(x) => setTo("owner", x.replace(/^user:/, ""))} />}</Field>
        <Field label="Builder">{(id) => <PrincipalPicker id={id} value={one(v.builder)} kinds={["user"]} single disabled={!d.can_assign} source={people}
          label="Builder" onChange={(x) => setTo("builder", x.replace(/^user:/, ""))} />}</Field>
        <Field label="Target date">{(id) => <TextInput id={id} type="date" value={v.target_date} disabled={!d.can_deliver} onChange={set("target_date")} />}</Field>
      </div>
      <fieldset disabled={!d.can_deliver} className="cc-fieldset"><AgentBuilt api={api} value={v.bot_path} onChange={(p) => setTo("bot_path", p)} /></fieldset>
    </section>
    {any && <div className="cc-idea-save"><Button kind="primary" type="submit" disabled={!dirty || !v.title.trim()}>Save changes</Button>
      {dirty && <span className="cc-none">Not saved yet</span>}</div>}
  </form>;
}

/** Stage dates (W8): each stage's actual dates, the planned ones in grey, late marked. */
function Timeline({ d, stages, onPlan }: { d: IdeaDetail; stages: Stage[]; onPlan?: () => void }) {
  return <section className="cc-idea-card"><div className="cc-idea-h"><h2>Stage dates</h2><span className="cc-none">actual in dark, planned in grey</span><span className="ov-fill" />
    {onPlan && <button type="button" className="cc-link" onClick={onPlan}>Change planned dates…</button>}</div>
    <ol className="cc-idea-tl">{d.timeline.map((t) => {
      const c = colourOf(stages.find((s) => s.key === t.key)?.colour ?? t.colour);
      const future = !t.actual_in;
      return <li key={t.key} className={(t.current ? "is-now " : "") + (future ? "is-plan" : "")} style={{ borderTopColor: c, borderTopStyle: future ? "dashed" : "solid" }}
        aria-current={t.current ? "step" : undefined}>
        <strong>{t.name}{t.current ? " · now" : ""}</strong>
        {t.actual_in && <span>{day(t.actual_in)}{t.actual_out ? " – " + day(t.actual_out) : t.current ? " – now" : ""}</span>}
        {(t.planned_start || t.planned_end) && <span className="cc-idea-planned">{future ? "planned " : "planned "}{t.planned_start ? day(t.planned_start) : ""}{t.planned_end ? " – " + day(t.planned_end) : ""}</span>}
        {t.late > 0 ? <span className="cc-idea-late">{plural(t.late, "day")} late</span> : t.actual_out && t.planned_end ? <span>on time</span> : null}
      </li>; })}</ol>
  </section>;
}

function Tests({ d, stages }: { d: IdeaDetail; stages: Stage[] }) {
  return <section className="cc-idea-card"><h2>Test rounds</h2>
    {!d.tests.length ? <p className="cc-none">No rounds recorded yet.</p> :
      <table className="cc-list-table" aria-label="Test rounds"><thead><tr><th scope="col">Stage</th><th scope="col">Round</th><th scope="col">Result</th>
        <th scope="col">Passed</th><th scope="col">Failed</th><th scope="col">By</th><th scope="col">When</th><th scope="col">Notes</th></tr></thead>
        <tbody>{d.tests.map((t, i) => <tr key={i} className="is-static"><td>{stages.find((s) => s.key === t.stage)?.name ?? t.stage}</td><td>{t.round_no}</td>
          <td><span className={"cc-pill is-" + (t.result === "passed" ? "success" : "failed")}><span className="cc-pill-dot" />{t.result === "passed" ? "Passed" : "Failed"}</span></td>
          <td>{num(t.passed)}</td><td>{num(t.failed)}</td><td>{t.tester}</td><td>{when(t.tested_at)}</td><td className="cc-idea-note">{t.notes ?? ""}</td></tr>)}</tbody></table>}
  </section>;
}

function Comments({ api, d, onDone, onError }: { api: CrApi; d: IdeaDetail; onDone: (d: IdeaDetail, text?: string) => void; onError: (e: string) => void }) {
  const [text, setText] = useState("");
  const send = () => api.commentIdea(d.id, text).then((x) => { setText(""); onDone(x, x.mentioned?.length ? "Told " + x.mentioned.join(", ") + "." : undefined); }, (e) => onError(message(e)));
  return <section className="cc-idea-card"><h2>Comments ({d.comment_list.length})</h2>
    <ul className="cc-idea-comments">{d.comment_list.map((c) => <li key={c.id}><strong>{c.author}</strong> <span className="cc-none">{when(c.created)}</span>
      <p>{c.body}</p></li>)}</ul>
    <div className="cc-idea-say"><TextArea aria-label="Add a comment" rows={2} maxLength={4000} placeholder="Add a comment; @name tells someone" value={text} onChange={(e) => setText(e.target.value)} />
      <Button kind="secondary" disabled={!text.trim()} onClick={send}>Comment</Button></div>
  </section>;
}

function Files({ api, d, list, onDone, onError }: { api: CrApi; d: IdeaDetail; list: IdeaList; onDone: (d: IdeaDetail) => void; onError: (e: string) => void }) {
  const input = useRef<HTMLInputElement>(null);
  const kb = (b: number) => b >= 1048576 ? (b / 1048576).toFixed(1) + " MB" : Math.max(1, Math.round(b / 1024)) + " KB";
  return <section className="cc-idea-card"><div className="cc-idea-h"><h2>Files ({d.file_list.length})</h2><span className="ov-fill" />
    <Button kind="secondary" onClick={() => input.current?.click()}>Add file…</Button>
    <input ref={input} type="file" hidden aria-label="Add a file" onChange={(e) => { const f = e.target.files?.[0]; e.target.value = "";
      if (f) api.uploadIdeaFile(d.id, f).then(onDone, (x) => onError(message(x))); }} /></div>
    {!d.file_list.length ? <p className="cc-none">No files. Add process maps, screenshots or test evidence{list.files?.max_mb ? " (up to " + list.files.max_mb + " MB each)" : ""}.</p> :
      <ul className="cc-idea-files">{d.file_list.map((f) => <li key={f.id}><a href={api.ideaFileUrl(d.id, f.id)} download={f.name}>{f.name}</a>
        <span className="cc-none"> {kb(f.bytes)} · {f.uploaded_by} {when(f.uploaded)}</span>
        <button type="button" className="cc-link" aria-label={"Delete " + f.name} onClick={() => api.deleteIdeaFile(d.id, f.id).then(onDone, (x) => onError(message(x)))}>Delete</button></li>)}</ul>}
  </section>;
}

function History({ d, stages }: { d: IdeaDetail; stages: Stage[] }) {
  const name = (k?: string | null) => !k ? "" : stages.find((s) => s.key === k)?.name ?? k;
  return <section className="cc-idea-card"><h2>History</h2>
    <ol className="cc-idea-history">{[...d.history].reverse().map((h, i) => <li key={i}>
      <span className="cc-none">{when(h.moved_at)}</span> <strong>{h.by_user}</strong>{" "}
      {h.from_stage === h.to_stage ? (ACTION_PAST[h.action ?? ""] ?? "Note") : (ACTION_PAST[h.action ?? ""] ?? "Moved") + (h.from_stage ? " from " + name(h.from_stage) : "") + " to " + name(h.to_stage)}
      {h.reason && !Object.values(ACTION_PAST).includes(h.reason) ? <>: <q>{h.reason}</q></> : null}</li>)}</ol>
  </section>;
}
