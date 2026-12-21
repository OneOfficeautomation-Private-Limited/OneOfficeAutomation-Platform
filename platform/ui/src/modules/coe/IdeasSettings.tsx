import "./consoleApi";
import { useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import { Button, ChoiceFilter, Field, PageError, PrincipalPicker, Select, TabPanel, Tabs, TextInput } from "../../components";
import type { ComplexityLevel, Department, IdeaSettings, MoveAction, ScoreQuestion, ScoringRules, Stage, StageKind } from "./consoleApi";
import { usePeople } from "./IdeaDialogs";
import { STAGE_COLOURS, colourOf } from "./ideaParts";

const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const KINDS: { value: StageKind; label: string }[] = [{ value: "open", label: "Intake (open)" }, { value: "approved", label: "Approved" }, { value: "building", label: "Building" },
  { value: "testing", label: "Testing" }, { value: "live", label: "Live" }, { value: "closed", label: "Closed" }];
/** Who works on a stage: by the permission they hold (short labels, so the box fits beside the others). */
const ACTS = [{ value: "assess", label: "Assessors" }, { value: "build", label: "Builders" }, { value: "test", label: "Testers" },
  { value: "manage", label: "Idea managers" }, { value: "", label: "Assignee and people named" }];
const ACTIONS: { value: MoveAction; label: string }[] = [{ value: "forward", label: "Move on" }, { value: "back", label: "Send back" }, { value: "reject", label: "Reject" },
  { value: "hold", label: "Put on hold" }, { value: "withdraw", label: "Withdraw" }, { value: "decommission", label: "Decommission" }, { value: "reopen", label: "Reopen" }];
const CHECKS = [{ value: "score", label: "Scored" }, { value: "agent", label: "Agent linked" }, { value: "test_passed", label: "Test round passed" },
  { value: "signed_off", label: "Signed off by the business owner" }];
const FEATURES: [string, string][] = [["board", "The board of all stages"], ["comments", "Comments"], ["attachments", "Files on ideas"], ["approvals", "Approvals in the Task inbox"],
  ["start_building", "Start building (makes the agent)"], ["suggest", "Everyone may suggest"], ["report", "Report"], ["export", "Export CSV"]];

/**
 * Workflow settings (C3-C6, C11, X2; the workflow plan W1-W8, R4-R5): the stages and their moves, the scoring, departments
 * and money, who sees ideas, the features, and files. Each tab saves its own part; "Put the defaults back" restores it.
 */
export function IdeasSettings({ api, onSaved }: { api: CrApi; onSaved: (t: string) => void }) {
  const [s, setS] = useState<IdeaSettings | null>(null);
  const [tab, setTab] = useState("workflow");
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.ideaSettings().then(setS, (e) => setError(message(e))); }, [api]);
  const save = (patch: Partial<IdeaSettings>, what: string) => api.saveIdeaSettings(patch).then((x) => { setS(x); setError(null); onSaved("Saved " + what + "."); },
    (e) => setError(message(e)));
  if (!s) return error ? <PageError text={error} /> : <p className="cc-none cc-idea-pad" role="status">Loading…</p>;
  return <div className="cc-idea-settings">
    <div className="cc-pane-head"><h2>Workflow settings</h2><span className="cc-none">for everyone; changes are kept in the audit trail</span></div>
    {error && <PageError text={error} />}
    <Tabs label="Settings" value={tab} onChange={setTab} tabs={[{ value: "workflow", label: "Stages and moves" }, { value: "scoring", label: "Scoring" },
      { value: "value", label: "Departments and money" }, { value: "access", label: "Access and features" }, { value: "files", label: "Files" }]}>
      <TabPanel value="workflow"><Workflow key={JSON.stringify(s.stages)} api={api} stages={s.stages ?? []} onSave={(x) => save({ stages: x }, "the stages")} onReset={() => save({ stages: null as never }, "the default stages")} /></TabPanel>
      <TabPanel value="scoring"><Scoring key={JSON.stringify(s.scoring)} rules={s.scoring!} onSave={(x) => save({ scoring: x }, "the scoring")} onReset={() => save({ scoring: null as never }, "the default scoring")} /></TabPanel>
      <TabPanel value="value"><Value key={JSON.stringify([s.departments, s.money])} s={s} onSave={(p) => save(p, "the departments and money")} /></TabPanel>
      <TabPanel value="access"><Access key={JSON.stringify([s.access, s.features])} s={s} onSave={(p) => save(p, "access and features")} /></TabPanel>
      <TabPanel value="files"><FilesPart key={JSON.stringify(s.files)} s={s} onSave={(p) => save(p, "the file rules")} /></TabPanel>
    </Tabs>
  </div>;
}

function Foot({ onSave, onReset, disabled }: { onSave: () => void; onReset?: () => void; disabled?: boolean }) {
  return <div className="cc-idea-save"><Button kind="primary" disabled={disabled} onClick={onSave}>Save</Button>
    {onReset && <Button kind="plain" onClick={onReset}>Put the defaults back</Button>}</div>;
}

/** The stages in order (left) and the stage picked (right): its kind, colour, who works on it, its default assignee, time limit, exit checks, approval and moves. */
function Workflow({ api, stages: start, onSave, onReset }: { api: CrApi; stages: Stage[]; onSave: (s: Stage[]) => void; onReset: () => void }) {
  const [stages, setStages] = useState<Stage[]>(start);
  const [at, setAt] = useState(0);
  const people = usePeople(api);
  const s = stages[at];
  const put = (patch: Partial<Stage>) => setStages(stages.map((x, n) => n === at ? { ...x, ...patch } : x));
  const moveRow = (d: number) => { const n = at + d; if (n < 0 || n >= stages.length) return; const c = [...stages]; [c[at], c[n]] = [c[n], c[at]]; setStages(c); setAt(n); };
  const add = () => { const key = "stage_" + (stages.length + 1); setStages([...stages, { key, name: "New stage", colour: "blue", kind: "open", acts: "assess", actors: "", assignee: "",
    approval: false, approvers: "", limit_days: null, checks: [], moves: [] }]); setAt(stages.length); };
  const remove = () => { const key = s.key; setStages(stages.filter((_, n) => n !== at).map((x) => ({ ...x, moves: x.moves.filter((m) => m.to !== key) }))); setAt(Math.max(0, at - 1)); };
  const assigneeKind = ["builder", "owner", "submitter"].includes(s?.assignee ?? "") ? s.assignee : s?.assignee ? "who" : "";
  const others = stages.filter((x) => x.key !== s?.key);
  return <div className="cc-idea-wf">
    <div className="cc-idea-wf-list">
      <ol aria-label="Stages in order">{stages.map((x, n) => <li key={x.key + n}><button type="button" className="cc-idea-wf-item" aria-current={n === at ? "true" : undefined} onClick={() => setAt(n)}>
        <span className="cc-idea-dot" style={{ background: colourOf(x.colour) }} aria-hidden="true" />{x.name}<span className="cc-none">{KINDS.find((k) => k.value === x.kind)?.label.split(" ")[0]}</span></button></li>)}</ol>
      <div className="cc-idea-row"><Button kind="secondary" onClick={add}>Add stage</Button>
        <Button kind="plain" disabled={at === 0} onClick={() => moveRow(-1)} aria-label="Move the stage up">↑</Button>
        <Button kind="plain" disabled={at === stages.length - 1} onClick={() => moveRow(1)} aria-label="Move the stage down">↓</Button></div>
      <p className="cc-none">New ideas start in the first stage. Ideas in a removed stage keep it until someone moves them.</p>
    </div>
    {s && <div className="cc-idea-wf-edit">
      <div className="cc-idea-grid3">
        <Field label="Name">{(id) => <TextInput id={id} value={s.name} maxLength={60} onChange={(e) => put({ name: e.target.value })} />}</Field>
        <Field label="Kind" hint="How the rail, the report and Start building treat it">{(id) => <Select id={id} value={s.kind} onChange={(e) => put({ kind: e.target.value as StageKind })} options={KINDS} />}</Field>
        <Field label="Colour">{(id) => <Select id={id} value={s.colour} onChange={(e) => put({ colour: e.target.value })}
          options={[...Object.keys(STAGE_COLOURS).map((c) => ({ value: c, label: c[0].toUpperCase() + c.slice(1) })), ...(s.colour.startsWith("#") ? [{ value: s.colour, label: s.colour }] : [])]} />}</Field>
        <Field label="Worked on by" hint="By permission: Assess, Build, Test or Manage">{(id) => <Select id={id} value={s.acts} onChange={(e) => put({ acts: e.target.value as Stage["acts"] })} options={ACTS} />}</Field>
        <Field label="Time limit (days)" hint="Empty: none. Planned dates use it.">{(id) => <TextInput id={id} type="number" min={1} value={s.limit_days ?? ""}
          onChange={(e) => put({ limit_days: e.target.value ? Number(e.target.value) : null })} />}</Field>
        <Field label="Exit checks" hint="Met before it moves on">{() => <ChoiceFilter label="Checks" any="None" options={CHECKS} value={s.checks} onChange={(x) => put({ checks: x })} />}</Field>
      </div>
      <Field label="Also worked on by" hint="People, teams or roles who work on this stage. With none named, everyone with the permission above may.">{(id) =>
        <PrincipalPicker id={id} value={s.actors} onChange={(x) => put({ actors: x })} source={people} label="Also worked on by" />}</Field>
      <div className="cc-grid2">
        <Field label="Who an idea goes to when it comes in">{(id) => <Select id={id} value={assigneeKind} onChange={(e) => put({ assignee: e.target.value === "who" ? "role:admin" : e.target.value })}
          options={[{ value: "", label: "Nobody: the stage's team picks it up" }, { value: "builder", label: "The idea's builder" }, { value: "owner", label: "The business owner" },
            { value: "submitter", label: "The person who suggested it" }, { value: "who", label: "A person, team or role…" }]} />}</Field>
        {assigneeKind === "who" && <Field label="Give it to">{(id) => <PrincipalPicker id={id} value={s.assignee} single onChange={(x) => put({ assignee: x })} source={people} label="Give it to" />}</Field>}
      </div>
      <label className="cc-idea-check"><input type="checkbox" checked={s.approval} onChange={(e) => put({ approval: e.target.checked })} /> An approval is needed before an idea comes into this stage (in the Task inbox)</label>
      {s.approval && <Field label="Approvers" hint="Nobody approves their own request.">{(id) => <PrincipalPicker id={id} value={s.approvers === "owner" ? "" : s.approvers}
        onChange={(x) => put({ approvers: x })} source={people} label="Approvers" />}</Field>}
      <h3 className="cc-idea-h3">Moves from {s.name}</h3>
      <table className="cc-list-table" aria-label={"Moves from " + s.name}>
        <thead><tr><th scope="col">To</th><th scope="col">As</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
        <tbody>{s.moves.map((m, n) => <tr key={n} className="is-static">
          <td><Select aria-label="To" value={m.to} onChange={(e) => put({ moves: s.moves.map((x, k) => k === n ? { ...x, to: e.target.value } : x) })}
            options={others.map((o) => ({ value: o.key, label: o.name }))} /></td>
          <td><Select aria-label="As" value={m.action} onChange={(e) => put({ moves: s.moves.map((x, k) => k === n ? { ...x, action: e.target.value as MoveAction } : x) })} options={ACTIONS} /></td>
          <td><button type="button" className="cc-link" onClick={() => put({ moves: s.moves.filter((_, k) => k !== n) })}>Remove</button></td></tr>)}
          {!s.moves.length && <tr className="is-static"><td colSpan={3} className="cc-none">No moves: ideas stay here (managers can still move them, with a reason).</td></tr>}</tbody>
      </table>
      <div className="cc-idea-row"><Button kind="secondary" disabled={!others.some((o) => !s.moves.some((m) => m.to === o.key))}
        onClick={() => { const to = others.find((o) => !s.moves.some((m) => m.to === o.key)); if (to) put({ moves: [...s.moves, { to: to.key, action: "forward" }] }); }}>Add move</Button>
        <span className="ov-fill" /><Button kind="danger" disabled={stages.length < 2} onClick={remove}>Remove stage</Button></div>
    </div>}
    <div className="cc-idea-wf-foot"><Foot onSave={() => onSave(stages)} onReset={onReset} /></div>
  </div>;
}

function Scoring({ rules, onSave, onReset }: { rules: ScoringRules; onSave: (r: ScoringRules) => void; onReset: () => void }) {
  const [r, setR] = useState<ScoringRules>(rules);
  const q = (n: number, p: Partial<ScoreQuestion>) => setR({ ...r, questions: r.questions.map((x, k) => k === n ? { ...x, ...p } : x) });
  const l = (n: number, p: Partial<ComplexityLevel>) => setR({ ...r, complexity: r.complexity.map((x, k) => k === n ? { ...x, ...p } : x) });
  const total = r.weight_automatable + r.weight_benefit + r.weight_ease;
  return <div className="cc-idea-pad">
    <div className="cc-idea-grid3">
      <Field label="Weight: how automatable" hint={total ? Math.round(r.weight_automatable / total * 100) + "% of the score" : undefined}>{(id) => <TextInput id={id} type="number" min={0} value={r.weight_automatable} onChange={(e) => setR({ ...r, weight_automatable: Number(e.target.value) })} />}</Field>
      <Field label="Weight: benefit" hint={total ? Math.round(r.weight_benefit / total * 100) + "%" : undefined}>{(id) => <TextInput id={id} type="number" min={0} value={r.weight_benefit} onChange={(e) => setR({ ...r, weight_benefit: Number(e.target.value) })} />}</Field>
      <Field label="Weight: ease of building" hint={total ? Math.round(r.weight_ease / total * 100) + "%" : undefined}>{(id) => <TextInput id={id} type="number" min={0} value={r.weight_ease} onChange={(e) => setR({ ...r, weight_ease: Number(e.target.value) })} />}</Field>
      <Field label="Hours count">{(id) => <Select id={id} value={r.hours_scale} onChange={(e) => setR({ ...r, hours_scale: e.target.value as "log" | "linear" })}
        options={[{ value: "log", label: "Less for each extra hour" }, { value: "linear", label: "The same for each hour" }]} />}</Field>
      <Field label="Hours a year for full marks">{(id) => <TextInput id={id} type="number" min={1} value={r.hours_full} onChange={(e) => setR({ ...r, hours_full: Number(e.target.value) })} />}</Field>
    </div>
    <h3 className="cc-idea-h3">Questions (marked 1 to 5)</h3>
    <table className="cc-list-table" aria-label="Scoring questions"><thead><tr><th scope="col">Question</th><th scope="col">Counts for</th><th scope="col">Weight</th><th scope="col">1 means</th><th scope="col">5 means</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
      <tbody>{r.questions.map((x, n) => <tr key={n} className="is-static">
        <td><TextInput aria-label="Question" value={x.name} maxLength={60} onChange={(e) => q(n, { name: e.target.value })} /></td>
        <td><Select aria-label="Counts for" value={x.part} onChange={(e) => q(n, { part: e.target.value as "automatable" | "benefit" })} options={[{ value: "automatable", label: "How automatable" }, { value: "benefit", label: "Benefit" }]} /></td>
        <td><TextInput aria-label="Weight" type="number" min={1} value={x.weight} onChange={(e) => q(n, { weight: Number(e.target.value) })} /></td>
        <td><TextInput aria-label="1 means" value={x.help_1 ?? ""} maxLength={120} onChange={(e) => q(n, { help_1: e.target.value })} /></td>
        <td><TextInput aria-label="5 means" value={x.help_5 ?? ""} maxLength={120} onChange={(e) => q(n, { help_5: e.target.value })} /></td>
        <td><button type="button" className="cc-link" disabled={r.questions.length < 2} onClick={() => setR({ ...r, questions: r.questions.filter((_, k) => k !== n) })}>Remove</button></td></tr>)}</tbody></table>
    <div className="cc-idea-row"><Button kind="secondary" onClick={() => setR({ ...r, questions: [...r.questions, { key: "", name: "New question", weight: 1, part: "automatable" }] })}>Add question</Button></div>
    <h3 className="cc-idea-h3">Complexity to build</h3>
    <table className="cc-list-table" aria-label="Complexity levels"><thead><tr><th scope="col">Level</th><th scope="col">Ease (0-100)</th><th scope="col">Default</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
      <tbody>{r.complexity.map((x, n) => <tr key={n} className="is-static">
        <td><TextInput aria-label="Level" value={x.name} maxLength={40} onChange={(e) => l(n, { name: e.target.value })} /></td>
        <td><TextInput aria-label="Ease" type="number" min={0} max={100} value={x.ease} onChange={(e) => l(n, { ease: Number(e.target.value) })} /></td>
        <td><input type="radio" name="cc-idea-default-level" aria-label={"Default: " + x.name} checked={r.complexity_default === x.key} onChange={() => setR({ ...r, complexity_default: x.key })} /></td>
        <td><button type="button" className="cc-link" disabled={r.complexity.length < 2} onClick={() => setR({ ...r, complexity: r.complexity.filter((_, k) => k !== n) })}>Remove</button></td></tr>)}</tbody></table>
    <div className="cc-idea-row"><Button kind="secondary" onClick={() => setR({ ...r, complexity: [...r.complexity, { key: "", name: "New level", ease: 50 }] })}>Add level</Button></div>
    <Foot onSave={() => onSave(r)} onReset={onReset} />
  </div>;
}

function Value({ s, onSave }: { s: IdeaSettings; onSave: (p: Partial<IdeaSettings>) => void }) {
  const [deps, setDeps] = useState<Department[]>(s.departments ?? []);
  const [money, setMoney] = useState({ hourly_cost: s.money?.hourly_cost ?? null, currency: s.money?.currency ?? "", flag_below_percent: s.money?.flag_below_percent ?? 25 });
  return <div className="cc-idea-pad">
    <div className="cc-idea-grid3">
      <Field label="Currency" hint="A three-letter code, such as EUR, INR or USD">{(id) => <TextInput id={id} value={money.currency} maxLength={3} onChange={(e) => setMoney({ ...money, currency: e.target.value.toUpperCase() })} />}</Field>
      <Field label="Cost of an hour" hint="When the idea and its department give none">{(id) => <TextInput id={id} type="number" min={0} value={money.hourly_cost ?? ""}
        onChange={(e) => setMoney({ ...money, hourly_cost: e.target.value ? Number(e.target.value) : null })} />}</Field>
      <Field label="Flag live ideas saving under (%)" hint="Of the hours expected; 0 turns the flag off">{(id) => <TextInput id={id} type="number" min={0} max={100} value={money.flag_below_percent}
        onChange={(e) => setMoney({ ...money, flag_below_percent: Number(e.target.value) })} />}</Field>
    </div>
    <h3 className="cc-idea-h3">Departments</h3>
    <p className="cc-none">The list people pick from (Other is always offered). A department's cost of an hour is used for its ideas.</p>
    <table className="cc-list-table" aria-label="Departments"><thead><tr><th scope="col">Department</th><th scope="col">Cost of an hour</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
      <tbody>{deps.map((d, n) => <tr key={n} className="is-static">
        <td><TextInput aria-label="Department" value={d.name} maxLength={120} onChange={(e) => setDeps(deps.map((x, k) => k === n ? { ...x, name: e.target.value } : x))} /></td>
        <td><TextInput aria-label="Cost of an hour" type="number" min={0} value={d.hourly_cost ?? ""} onChange={(e) => setDeps(deps.map((x, k) => k === n ? { ...x, hourly_cost: e.target.value ? Number(e.target.value) : null } : x))} /></td>
        <td><button type="button" className="cc-link" onClick={() => setDeps(deps.filter((_, k) => k !== n))}>Remove</button></td></tr>)}
        {!deps.length && <tr className="is-static"><td colSpan={3} className="cc-none">None: people type the department.</td></tr>}</tbody></table>
    <div className="cc-idea-row"><Button kind="secondary" onClick={() => setDeps([...deps, { name: "", hourly_cost: null }])}>Add department</Button></div>
    <Foot onSave={() => onSave({ departments: deps.filter((d) => d.name.trim()), money })} />
  </div>;
}

function Access({ s, onSave }: { s: IdeaSettings; onSave: (p: Partial<IdeaSettings>) => void }) {
  const [a, setA] = useState(s.access ?? { visibility: "all" as const, separation: true });
  const [f, setF] = useState<Record<string, boolean>>(s.features ?? {});
  return <div className="cc-idea-pad">
    <Field label="Who sees ideas">{(id) => <Select id={id} value={a.visibility} onChange={(e) => setA({ ...a, visibility: e.target.value as "all" | "teams" })}
      options={[{ value: "all", label: "Everyone who may see ideas sees all of them" }, { value: "teams", label: "People see their teams' ideas, their own and those they work on" }]} />}</Field>
    <p className="cc-none">People who assess or manage ideas always see them all. The permissions See, Suggest, Assess, Build, Test, Manage and Configure automation ideas are given to roles in Roles.</p>
    <label className="cc-idea-check"><input type="checkbox" checked={a.separation} onChange={(e) => setA({ ...a, separation: e.target.checked })} /> Separate duties: nobody approves their own idea or signs off what they built</label>
    <h3 className="cc-idea-h3">Features</h3>
    <div className="cc-idea-feats">{FEATURES.map(([k, label]) => <label key={k} className="cc-idea-check"><input type="checkbox" checked={f[k] !== false} onChange={(e) => setF({ ...f, [k]: e.target.checked })} /> {label}</label>)}</div>
    <Foot onSave={() => onSave({ access: a, features: f })} />
  </div>;
}

function FilesPart({ s, onSave }: { s: IdeaSettings; onSave: (p: Partial<IdeaSettings>) => void }) {
  const files = (s.files ?? {}) as { max_mb?: number; types?: string };
  const [mb, setMb] = useState(String(files.max_mb ?? 10));
  const [types, setTypes] = useState(String(files.types ?? ""));
  return <div className="cc-idea-pad"><div className="cc-grid2">
    <Field label="Largest file (MB)">{(id) => <TextInput id={id} type="number" min={1} value={mb} onChange={(e) => setMb(e.target.value)} />}</Field>
    <Field label="File types allowed" hint="Extensions, comma-separated">{(id) => <TextInput id={id} value={types} onChange={(e) => setTypes(e.target.value)} />}</Field>
  </div><Foot onSave={() => onSave({ files: { max_mb: Number(mb), types } })} /></div>;
}
