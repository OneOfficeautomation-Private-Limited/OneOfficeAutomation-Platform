import "./consoleApi";
import { useCallback, useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import { Button, Dialog, Field, PrincipalPicker, Select, TextArea, TextInput, principalDirectory } from "../../components";
import type { Department, IdeaAction, IdeaDetail, Stage } from "./consoleApi";
import { NEEDS_REASON, actionLabel, day } from "./ideaParts";

const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const asNum = (s: string) => s.trim() === "" ? null : Number(s);
export const OTHER = "\u0000other";

/** The people, teams and roles to pick from, read once per page. */
export function usePeople(api: CrApi) {
  return useCallback(() => principalDirectory(api as unknown as Parameters<typeof principalDirectory>[0]), [api]);
}

/** A department: picked from Settings' list, or Other (typed); a free box when the list is empty. */
export function DepartmentField({ value, departments, onChange, label = "Department" }: { value: string; departments: Department[]; onChange: (v: string) => void; label?: string }) {
  const names = departments.map((d) => d.name);
  const [other, setOther] = useState(!!value && !names.includes(value));
  if (!names.length) return <Field label={label}>{(id) => <TextInput id={id} value={value} maxLength={120} placeholder="For example, Finance" onChange={(e) => onChange(e.target.value)} />}</Field>;
  return <Field label={label}>{(id) => <span className="cc-idea-other">
    <Select id={id} value={other ? OTHER : value} onChange={(e) => { const v = e.target.value; setOther(v === OTHER); onChange(v === OTHER ? "" : v); }}
      options={[{ value: "", label: "Not given" }, ...names.map((n) => ({ value: n, label: n })), { value: OTHER, label: "Other…" }]} />
    {other && <TextInput aria-label={label + ": other"} placeholder="Type the department" value={value} maxLength={120} onChange={(e) => onChange(e.target.value)} />}
  </span>}</Field>;
}

/**
 * Suggest an idea (C12): what to automate, how it is done today and what it would save; ideas with a similar title are
 * shown while typing, so a duplicate is voted for instead. Benefits besides hours (C11) are optional.
 */
export function SuggestDialog({ api, departments, currency, onClose, onSaved, onOpen }: { api: CrApi; departments: Department[]; currency?: string;
  onClose: () => void; onSaved: (id: string, title: string) => void; onOpen: (id: string) => void }) {
  const [v, setV] = useState({ title: "", description: "", department: "", process_owner: "", volume_month: "", minutes_each: "", inputs: "", money_year: "",
    error_rate: "", compliance_risk: "", customer_impact: "" });
  const [like, setLike] = useState<{ id: string; title: string; similarity: number }[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = (k: keyof typeof v) => (e: { target: { value: string } }) => setV({ ...v, [k]: e.target.value });
  useEffect(() => {
    const t = v.title.trim();
    if (t.length < 6) { setLike([]); return; }
    const h = setTimeout(() => api.similarIdeas(t).then(setLike, () => setLike([])), 400);
    return () => clearTimeout(h);
  }, [api, v.title]);
  const marks = [{ value: "", label: "Not given" }, ...[1, 2, 3, 4, 5].map((n) => ({ value: String(n), label: String(n) + (n === 1 ? " (low)" : n === 5 ? " (high)" : "") }))];
  const save = () => { setBusy(true); api.saveIdea(null, { title: v.title.trim(), description: v.description, department: v.department, process_owner: v.process_owner,
    volume_month: asNum(v.volume_month), minutes_each: asNum(v.minutes_each), inputs: v.inputs, money_year: asNum(v.money_year), error_rate: asNum(v.error_rate),
    compliance_risk: asNum(v.compliance_risk), customer_impact: asNum(v.customer_impact) })
    .then((i) => onSaved(i.id, i.title), (e) => { setBusy(false); setError(message(e)); }); };
  return (
    <Dialog open title="Suggest an automation idea" width={760} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!v.title.trim() || busy} onClick={save}>{busy ? "Suggesting…" : "Suggest"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <Field label="What should be automated">{(id) => <TextInput id={id} value={v.title} maxLength={200} autoFocus placeholder="Post supplier invoices from the shared mailbox" onChange={set("title")} />}</Field>
      {like.length > 0 && <div className="cc-idea-like" role="status"><strong>Similar ideas already suggested.</strong> Vote for one of them if it is the same:
        <ul>{like.map((l) => <li key={l.id}><button type="button" className="cc-link" onClick={() => onOpen(l.id)}>{l.title}</button> ({l.similarity}% alike)</li>)}</ul></div>}
      <Field label="How it is done today" hint="The steps, the systems used, and what goes wrong.">{(id) => <TextArea id={id} rows={3} maxLength={4000} value={v.description} onChange={set("description")} />}</Field>
      <div className="cc-grid2">
        <DepartmentField value={v.department} departments={departments} onChange={(d) => setV({ ...v, department: d })} />
        <Field label="Who runs the process">{(id) => <TextInput id={id} value={v.process_owner} maxLength={120} onChange={set("process_owner")} />}</Field>
        <Field label="Cases a month">{(id) => <TextInput id={id} type="number" min={0} value={v.volume_month} onChange={set("volume_month")} />}</Field>
        <Field label="Minutes each by hand">{(id) => <TextInput id={id} type="number" min={0} value={v.minutes_each} onChange={set("minutes_each")} />}</Field>
      </div>
      <Field label="What it needs to start" hint="The inputs, comma-separated, such as period, company code. They become the agent's inputs.">{(id) =>
        <TextInput id={id} value={v.inputs} maxLength={1000} onChange={set("inputs")} />}</Field>
      <details className="cc-idea-more"><summary>Other benefits (optional)</summary>
        <div className="cc-grid2">
          <Field label={"Money saved a year" + (currency ? " (" + currency + ")" : "")} hint="Besides the hours: fees, fines, postage…">{(id) => <TextInput id={id} type="number" min={0} value={v.money_year} onChange={set("money_year")} />}</Field>
          <Field label="Errors today (% of cases)">{(id) => <TextInput id={id} type="number" min={0} max={100} value={v.error_rate} onChange={set("error_rate")} />}</Field>
          <Field label="Compliance risk (1-5)">{(id) => <Select id={id} value={v.compliance_risk} onChange={set("compliance_risk")} options={marks} />}</Field>
          <Field label="Effect on customers (1-5)">{(id) => <Select id={id} value={v.customer_impact} onChange={set("customer_impact")} options={marks} />}</Field>
        </div>
      </details>
    </Dialog>
  );
}

/**
 * One workflow action on one or several ideas: a reason when the action needs one (kept in the history and told to the
 * people involved), or the person, team or role for Reassign.
 */
export function ActionDialog({ api, ids, title, action, onClose, onDone }: { api: CrApi; ids: string[]; title: string; action: IdeaAction;
  onClose: () => void; onDone: (text: string) => void }) {
  const [reason, setReason] = useState("");
  const [who, setWho] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const people = usePeople(api);
  const assign = action.action === "reassign";
  const needs = NEEDS_REASON.has(action.action);
  const label = actionLabel(action).replace(/…$/, "");
  const go = async () => {
    setBusy(true);
    try {
      if (ids.length === 1) {
        if (assign) await api.assignIdea(ids[0], who, reason);
        else await api.moveIdea(ids[0], action.to, reason);
        onDone(assign ? "Gave " + title + " to " + (who ? who.replace(/^user:/, "") : "the stage's team") + "." : label + ": " + title + ".");
      } else {
        const r = await api.bulkIdeas(ids, assign ? { assignee: who, reason } : { stage: action.to, reason });
        const bad = r.results.filter((x) => !x.ok);
        if (bad.length) { setBusy(false); setError((r.results.length - bad.length) + " done; " + bad.length + " not: " + bad.map((b) => b.error).filter(Boolean).slice(0, 3).join(" ")); return; }
        onDone(label + ": " + ids.length + " ideas.");
      }
    } catch (e) { setBusy(false); setError(message(e)); }
  };
  return (
    <Dialog open title={label + (ids.length > 1 ? " (" + ids.length + " ideas)" : ": " + title)} width={560} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button>
        <Button kind={action.action === "reject" || action.action === "decommission" ? "danger" : "primary"} disabled={busy || (needs && !reason.trim())} onClick={go}>{busy ? "Saving…" : label}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {assign && <Field label="Give it to" hint="A person, a team or a role. Leave it empty to give it back to the stage's team.">{(id) =>
        <PrincipalPicker id={id} value={who} onChange={setWho} single source={people} label="Give it to" placeholder="Type a name" />}</Field>}
      {action.action === "decommission" && <p>The automation stops counting as live: its savings stop from today. Retire or delete its agent in Automation if it should no longer run.</p>}
      <Field label={needs ? "Reason" : "Note (optional)"} hint="Kept in the idea's history and told to the people involved.">{(id) =>
        <TextArea id={id} rows={3} maxLength={1000} value={reason} autoFocus={!assign} onChange={(e) => setReason(e.target.value)} />}</Field>
    </Dialog>
  );
}

/** A test round in SIT or UAT (W6): passed or failed, how many tests, and what failed. */
export function TestDialog({ api, idea, stageName, signOff, onClose, onDone }: { api: CrApi; idea: IdeaDetail; stageName: string; signOff: boolean;
  onClose: () => void; onDone: (d: IdeaDetail, text: string) => void }) {
  const [v, setV] = useState({ result: "passed" as "passed" | "failed", passed: "", failed: "", notes: "" });
  const [error, setError] = useState<string | null>(null);
  const round = idea.tests.filter((t) => t.stage === idea.status).length + 1;
  const go = () => api.recordIdeaTest(idea.id, { result: v.result, passed: asNum(v.passed), failed: asNum(v.failed), notes: v.notes })
    .then((d) => onDone(d, (signOff ? "Signed off " : "Recorded round " + round + " of ") + idea.title + "."), (e) => setError(message(e)));
  return (
    <Dialog open title={(signOff ? "Sign off " : "Record test round " + round + " in " + stageName + ": ") + idea.title} width={560} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button>
        <Button kind="primary" disabled={v.result === "failed" && !v.notes.trim()} onClick={go}>{signOff && v.result === "passed" ? "Sign off" : "Record"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <fieldset className="cc-fieldset cc-idea-radio"><legend>{signOff ? "Does it do what the business needs?" : "Result"}</legend>
        <label><input type="radio" name="result" checked={v.result === "passed"} onChange={() => setV({ ...v, result: "passed" })} /> {signOff ? "Yes: signed off" : "Passed"}</label>
        <label><input type="radio" name="result" checked={v.result === "failed"} onChange={() => setV({ ...v, result: "failed" })} /> {signOff ? "No: not yet" : "Failed"}</label>
      </fieldset>
      <div className="cc-grid2">
        <Field label="Tests passed">{(id) => <TextInput id={id} type="number" min={0} value={v.passed} onChange={(e) => setV({ ...v, passed: e.target.value })} />}</Field>
        <Field label="Tests failed">{(id) => <TextInput id={id} type="number" min={0} value={v.failed} onChange={(e) => setV({ ...v, failed: e.target.value })} />}</Field>
      </div>
      <Field label={v.result === "failed" ? "What failed" : "Notes (optional)"} hint="Put screenshots and test evidence in the idea's files.">{(id) =>
        <TextArea id={id} rows={3} maxLength={2000} value={v.notes} onChange={(e) => setV({ ...v, notes: e.target.value })} />}</Field>
    </Dialog>
  );
}

/** Planned stage dates (W8): a start and a due date for each stage still to come; a change to dates already planned needs a reason. */
export function PlanDialog({ api, idea, stages, onClose, onDone }: { api: CrApi; idea: IdeaDetail; stages: Stage[]; onClose: () => void; onDone: (d: IdeaDetail) => void }) {
  const open = stages.filter((s) => s.kind !== "closed");
  const [plan, setPlan] = useState<Record<string, { start?: string; end?: string }>>(() => Object.fromEntries(open.map((s) => [s.key, { ...(idea.plan[s.key] ?? {}) }])));
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  const had = Object.keys(idea.plan).length > 0;
  const set = (k: string, part: "start" | "end", v: string) => setPlan({ ...plan, [k]: { ...plan[k], [part]: v || undefined } });
  const go = () => {
    const out: Record<string, { start?: string; end?: string } | null> = {};
    for (const s of open) { const p = plan[s.key]; out[s.key] = p && (p.start || p.end) ? p : null; }
    api.planIdea(idea.id, out, reason).then(onDone, (e) => setError(message(e)));
  };
  return (
    <Dialog open title={"Planned dates: " + idea.title} width={620} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={had && !reason.trim()} onClick={go}>Save dates</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <table className="cc-list-table cc-idea-plan" aria-label="Planned dates">
        <thead><tr><th scope="col">Stage</th><th scope="col">Start</th><th scope="col">Due</th><th scope="col">Actual</th></tr></thead>
        <tbody>{open.map((s) => { const t = idea.timeline.find((x) => x.key === s.key);
          return <tr key={s.key} className="is-static"><td>{s.name}</td>
            <td><TextInput type="date" aria-label={s.name + " start"} value={plan[s.key]?.start ?? ""} onChange={(e) => set(s.key, "start", e.target.value)} /></td>
            <td><TextInput type="date" aria-label={s.name + " due"} value={plan[s.key]?.end ?? ""} onChange={(e) => set(s.key, "end", e.target.value)} /></td>
            <td className="cc-none">{t?.actual_in ? day(t.actual_in) + (t.actual_out ? " – " + day(t.actual_out) : " – now") : ""}</td></tr>; })}</tbody>
      </table>
      <Field label={had ? "Why the dates change" : "Note (optional)"} hint="Kept in the idea's history.">{(id) =>
        <TextInput id={id} value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} />}</Field>
    </Dialog>
  );
}
