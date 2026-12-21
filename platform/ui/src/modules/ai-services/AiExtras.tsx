import "./consoleApi";
import { useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { AiOverviewData, GuardrailRules, Guardrails, SkillDefinition, SkillDraft } from "./consoleApi";
import { Button, Dialog, Field, Select, TextArea, TextInput } from "../../components";
import { when } from "../../console/ListParts";
import { message, useConnections } from "./TryParts";

/**
 * AI building blocks upgrade, phase 4 (21 Dec 2026): the overview strip over the skills list (B17, with budgets B34,
 * data rules B35 and use by person and folder B40), the skill assistant (B36) and the Guardrails page (B19).
 */
const n0 = (n: number) => n.toLocaleString();
const money = (n: number) => Number(n || 0).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 });

/** B17: what is ready and this month's AI use, in one line; Details opens the budgets, data rules and use by person and folder. */
export function AiOverviewStrip({ api }: { api: CrApi }) {
  const [o, setO] = useState<AiOverviewData | null>(null);
  const [open, setOpen] = useState(false);
  useEffect(() => { api.aiOverview().then(setO, () => setO(null)); }, [api]);
  if (!o) return null;
  const warn = o.connections.filter((c) => c.warn);
  return <div className="cc-ai-strip" role="region" aria-label="AI overview">
    <span><b>{o.connections_ready}</b> {o.may_manage ? <a href="#/connections">model connection{o.connections_ready === 1 ? "" : "s"}</a> : "model connection" + (o.connections_ready === 1 ? "" : "s")} ready for you</span>
    <span><b>{o.skills}</b> skill{o.skills === 1 ? "" : "s"}</span>
    <span><b>{o.knowledge_bases}</b> <a href="#/knowledge">knowledge base{o.knowledge_bases === 1 ? "" : "s"}</a></span>
    <span>This month{o.everyone ? "" : " (yours)"}: <b>{n0(o.month.calls)}</b> AI calls, <b>{n0(o.month.tokens)}</b> tokens, cost <b>{money(o.month.cost)}</b></span>
    {o.everyone && <span><a href="#/ai-agents">AI agents</a> · <a href="#/governance">AI governance</a></span>}
    {warn.length > 0 && <span className="cc-ai-warn" role="status">{warn.map((c) => c.name + " has used " + c.percent + "% of its monthly budget").join("; ")}</span>}
    {o.connections_ready === 0 && <span className="cc-ai-warn">{o.may_manage ? <a href="#/connections">Add a model connection</a> : "Ask an administrator for a model connection"}</span>}
    <span className="ov-fill" />
    <Button kind="plain" onClick={() => setOpen(true)}>Details</Button>
    {open && <Dialog open title="AI use this month" width={760} onClose={() => setOpen(false)} footer={<Button kind="plain" onClick={() => setOpen(false)}>Close</Button>}>
      <h3 className="cc-log-title">Model connections and their monthly budgets</h3>
      <table className="cc-list-table" aria-label="Budgets"><thead><tr><th scope="col">Connection</th><th scope="col">Tokens used</th><th scope="col">Budget</th><th scope="col">Used</th></tr></thead>
        <tbody>{o.connections.map((c) => <tr key={c.name} className="is-static"><td>{c.name}{c.yours ? "" : <span className="cc-none"> (not yours)</span>}</td><td>{n0(c.used_tokens)}</td>
          <td>{c.budget_tokens ? n0(c.budget_tokens) : <span className="cc-none">None</span>}</td><td className={c.warn ? "cc-ai-warn" : undefined}>{c.percent == null ? "" : c.percent + "%"}</td></tr>)}
          {!o.connections.length && <tr className="is-static"><td colSpan={4} className="cc-none">No model connections.</td></tr>}</tbody></table>
      <h3 className="cc-log-title">By person{o.everyone ? "" : " (only you: reading everyone's needs the Audit Trail permission)"}</h3>
      <UseTable rows={o.by_person.map((r) => ({ k: r.person, ...r }))} head="Person" />
      <h3 className="cc-log-title">By agent folder</h3>
      <UseTable rows={o.by_folder.map((r) => ({ k: r.folder, ...r }))} head="Folder" />
      <h3 className="cc-log-title">Data rules</h3>
      <p className="cc-none">{o.data_rules.ai_calls_kept_days > 0 ? "AI calls are kept " + o.data_rules.ai_calls_kept_days + " days, then deleted." : "AI calls are kept until deleted (Settings: ai_call_retention_days)."}
        {" "}{o.data_rules.skills_masking} skill{o.data_rules.skills_masking === 1 ? " masks" : "s mask"} personal data explicitly; others follow their connection's masking. Prompts and answers stay in this One CommandCenter; only the model connection's provider sees them.</p>
    </Dialog>}
  </div>;
}

function UseTable({ rows, head }: { rows: { k: string; calls: number; tokens: number; cost: number }[]; head: string }) {
  return <table className="cc-list-table" aria-label={"Use by " + head.toLowerCase()}><thead><tr><th scope="col">{head}</th><th scope="col">Calls</th><th scope="col">Tokens</th><th scope="col">Cost</th></tr></thead>
    <tbody>{rows.map((r) => <tr key={r.k} className="is-static"><td>{r.k}</td><td>{n0(r.calls)}</td><td>{n0(r.tokens)}</td><td>{money(r.cost)}</td></tr>)}
      {!rows.length && <tr className="is-static"><td colSpan={4} className="cc-none">No AI calls this month.</td></tr>}</tbody></table>;
}

/** B36: describe the task (or how to improve the open skill); the model drafts it; the draft fills the page, nothing is saved. */
export function SkillAssistantDialog({ api, current, onDraft, onClose }: { api: CrApi; current?: SkillDefinition; onDraft: (d: SkillDraft) => void; onClose: () => void }) {
  const { c } = useConnections(api);
  const [task, setTask] = useState("");
  const [conn, setConn] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const go = () => { setBusy(true); setError(null);
    api.draftSkill({ task: task.trim(), ...(current ? { definition: current } : {}), ...(conn ? { connection: conn } : {}) })
      .then(onDraft, (e) => setError(message(e))).finally(() => setBusy(false)); };
  return <Dialog open title={current ? "Improve with AI" : "Draft a skill with AI"} width={640} onClose={onClose}
    footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={busy || (!current && !task.trim()) || !c?.connections.length} onClick={go}>{busy ? "Drafting…" : current ? "Suggest changes" : "Draft it"}</Button></>}>
    {error && <p className="st-alert" role="alert">{error}</p>}
    <Field label={current ? "What should be better (optional)" : "What should the skill do?"} hint={current ? "Such as: answer in the customer's language; shorter answers" : "In your own words, with the inputs it gets and the answer you want"}>
      {(id) => <TextArea id={id} rows={5} maxLength={4000} value={task} placeholder={current ? "" : "Sort a customer e-mail into orders, returns or complaints, and say why."} onChange={(e) => setTask(e.target.value)} />}</Field>
    <Field label="Model connection">{(id) => <Select id={id} value={conn} onChange={(e) => setConn(e.target.value)}
      options={[{ value: "", label: c?.default ? "Default (" + c.default + ")" : "Default" }, ...(c?.connections ?? []).map((n) => ({ value: n, label: n }))]} />}</Field>
    <p className="cc-none">The draft fills the page; nothing is saved until you save. Check it and try it first. The request is kept in AI governance.</p>
  </Dialog>;
}

const EMPTY_RULES: GuardrailRules = { blocked_topics: [], blocked_words: [], mask_pii: true, require_citations: false, answer_rules: "" };
const lines = (t: string) => t.split(/\r?\n/).map((x) => x.trim()).filter(Boolean);

/** B19: the guardrail sets skills choose: list, edit, delete (a set in use keeps its name). */
export function GuardrailsDialog({ api, manage, onClose }: { api: CrApi; manage: boolean; onClose: () => void }) {
  const [list, setList] = useState<Guardrails[] | null>(null);
  const [edit, setEdit] = useState<Guardrails | "new" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const load = () => api.guardrailSets().then((l) => { setList(l); setError(null); }, (e) => setError(message(e)));
  useEffect(() => { load(); }, [api]);   // eslint-disable-line react-hooks/exhaustive-deps
  const del = (g: Guardrails) => api.deleteGuardrails(g.id).then(load, (e) => setError(message(e)));
  if (edit) return <GuardrailEditor api={api} g={edit === "new" ? null : edit} onClose={() => setEdit(null)} onSaved={() => { setEdit(null); load(); }} />;
  return <Dialog open title="Guardrails" width={820} onClose={onClose}
    footer={<>{manage && <Button kind="secondary" onClick={() => setEdit("new")}>New guardrails</Button>}<Button kind="plain" onClick={onClose}>Close</Button></>}>
    <p className="cc-none">Rules a skill follows on every run: topics and words never asked or answered, personal data masked, sources required, and rules for the answer. A skill chooses a set under Safety.</p>
    {error && <p className="st-alert" role="alert">{error}</p>}
    <table className="cc-list-table" aria-label="Guardrails list"><thead><tr><th scope="col">Guardrails</th><th scope="col">Rules</th><th scope="col">Used by skills</th><th scope="col">Changed</th>
      <th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
      <tbody>{(list ?? []).map((g) => { const r = g.rules ?? EMPTY_RULES;
        return <tr key={g.id} className="is-static"><td><span className="cc-ai-name">{g.name}</span>{g.description && <div className="cc-none cc-clip">{g.description}</div>}</td>
          <td>{[r.blocked_topics.length ? r.blocked_topics.length + " blocked topics" : "", r.blocked_words.length ? r.blocked_words.length + " blocked words" : "",
            r.mask_pii ? "masks personal data" : "", r.require_citations ? "sources required" : "", r.answer_rules ? "answer rules" : ""].filter(Boolean).join(", ") || <span className="cc-none">None</span>}</td>
          <td className="cc-clip">{g.used_by?.length ? g.used_by.join(", ") : <span className="cc-none">None</span>}</td>
          <td>{g.updated ? when(g.updated) + (g.updated_by ? " by " + g.updated_by : "") : ""}</td>
          <td className="cc-ai-rowbtns">{manage && <><Button kind="plain" onClick={() => setEdit(g)}>Edit</Button>
            <Button kind="plain" disabled={!!g.used_by?.length} title={g.used_by?.length ? "Skills use these guardrails" : undefined} onClick={() => del(g)}>Delete</Button></>}</td></tr>; })}
        {list && !list.length && <tr className="is-static"><td colSpan={5} className="cc-none">No guardrails yet.</td></tr>}
        {!list && !error && <tr className="is-static"><td colSpan={5} className="cc-none" role="status">Loading…</td></tr>}</tbody></table>
  </Dialog>;
}

function GuardrailEditor({ api, g, onClose, onSaved }: { api: CrApi; g: Guardrails | null; onClose: () => void; onSaved: () => void }) {
  const r = g?.rules ?? EMPTY_RULES;
  const [v, setV] = useState({ name: g?.name ?? "", description: g?.description ?? "", topics: r.blocked_topics.join("\n"), words: r.blocked_words.join("\n"),
    mask: r.mask_pii, cite: r.require_citations, rules: r.answer_rules });
  const [error, setError] = useState<string | null>(null);
  const save = () => api.saveGuardrails(g?.id ?? null, { name: v.name.trim(), description: v.description.trim(),
    rules: { blocked_topics: lines(v.topics), blocked_words: lines(v.words), mask_pii: v.mask, require_citations: v.cite, answer_rules: v.rules } }).then(onSaved, (e) => setError(message(e)));
  return <Dialog open title={g ? "Guardrails " + g.name : "New guardrails"} width={720} onClose={onClose}
    footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!v.name.trim()} onClick={save}>Save</Button></>}>
    {error && <p className="st-alert" role="alert">{error}</p>}
    <div className="cc-grid3">
      <Field label="Name" hint={g?.used_by?.length ? "Skills use it by this name" : "Skills choose it by this name"}>{(id) => <TextInput id={id} value={v.name} maxLength={80} onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
      <Field label="What it is for">{(id) => <TextInput id={id} value={v.description} maxLength={1000} onChange={(e) => setV({ ...v, description: e.target.value })} />}</Field>
    </div>
    <div className="cc-grid3">
      <Field label="Blocked topics" hint="One a line; asked about or answered: refused">{(id) => <TextArea id={id} rows={5} value={v.topics} onChange={(e) => setV({ ...v, topics: e.target.value })} />}</Field>
      <Field label="Blocked words" hint="One a line">{(id) => <TextArea id={id} rows={5} value={v.words} onChange={(e) => setV({ ...v, words: e.target.value })} />}</Field>
      <Field label="Answer rules" hint="Told to the model on every call">{(id) => <TextArea id={id} rows={5} maxLength={4000} value={v.rules} onChange={(e) => setV({ ...v, rules: e.target.value })} />}</Field>
    </div>
    <label className="st-check-line"><input type="checkbox" checked={v.mask} onChange={(e) => setV({ ...v, mask: e.target.checked })} /> Mask personal data before the model sees it</label>
    <label className="st-check-line"><input type="checkbox" checked={v.cite} onChange={(e) => setV({ ...v, cite: e.target.checked })} /> Answers from documents must cite their sources</label>
  </Dialog>;
}
