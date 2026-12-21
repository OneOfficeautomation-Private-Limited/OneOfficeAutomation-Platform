import "./consoleApi";
import { useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { KnowledgeAskResult, Passage, SkillDefinition, SkillTryResult, TryChoices } from "./consoleApi";
import { Button, Dialog, Field, Select, TextArea, TextInput } from "../../components";

/**
 * RU-079 (decision D2): the Try box of a Prompt Skill and the Ask box of a knowledge base, so what was built is checked
 * from its page: values in, the model's answer out; a question in, the passages found (with their scores) and, with a
 * model connection, the answer from them. The server runs the same actions agents run, with the person's own model
 * connections, and keeps each try in the Audit Trail.
 * Upgrade review 20 Dec 2026: B1 (no connection: say how to get one), B4 (real similarity, weak passages, no good match),
 * B6 (the text being edited is tried, not only the saved version) and B8 (what is wrong with the answer's shape).
 */
export const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/** The model connections and model names this person may use. */
export function useConnections(api: CrApi) {
  const [c, setC] = useState<TryChoices | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.tryConnections().then(setC, (e) => setError(message(e))); }, [api]);
  return { c, error };
}

/** B1: no model connection may be used here: what to do about it, with the page to do it on for those who may. */
export function NoConnection({ c }: { c: TryChoices | null }) {
  if (!c || c.connections.length) return null;
  return <p className="cc-ai-info" role="status">
    No model connection is available to you, so nothing can be tried yet.{" "}
    {c.may_manage
      ? <>Add one, or allow your role on one, in <a href="#/connections">Model connections</a>.</>
      : <>Ask an administrator to add one in Connections &gt; Model connections, or to allow your role on one.</>}
  </p>;
}

/** The connection choice of a Try or a test run: the person's connections, with a note when there are none. */
export function ConnectionSelect({ id, c, value, onChange, none }: { id: string; c: TryChoices | null; value: string; onChange: (v: string) => void; none?: string }) {
  return <Select id={id} value={value} onChange={(e) => onChange(e.target.value)}
    options={[{ value: "", label: none ?? (c ? (c.connections.length ? "Choose a connection" : "None available to you") : "Loading…") },
      ...(c?.connections ?? []).map((n) => ({ value: n, label: n }))]} />;
}

/** The passages a search found, best first, with their real similarity (B4); weak ones are marked. */
export function Passages({ list, label, marked }: { list: Passage[]; label: string; marked?: number | null }) {
  if (!list.length) return <p className="cc-none">No passage matched.</p>;
  return <div className="cc-list-scroll cc-try-passages">
    <table className="cc-list-table cc-ai-found" aria-label={label}>
      <thead><tr><th scope="col">#</th><th scope="col">Document</th><th scope="col">Similarity</th><th scope="col">Passage</th></tr></thead>
      <tbody>{list.map((p) => <tr key={p.n} id={"cc-passage-" + p.n} className={"is-static" + (p.weak ? " is-weak" : "") + (marked === p.n ? " is-cited" : "")}>
        <td>[{p.n}]</td><td className="cc-clip" title={p.source + " · passage " + p.passage}>{p.source}</td>
        <td>{Number(p.similarity ?? p.score).toFixed(2)}{p.weak && <span className="cc-tag">weak</span>}</td>
        <td className="cc-try-text">{p.text}</td></tr>)}</tbody>
    </table>
  </div>;
}

/**
 * B23: an answer with its numbered sources: each [n] is a button that marks passage n below; Copy copies the answer
 * with a list of the sources it cites.
 */
export function CitedAnswer({ text, sources, onCite }: { text: string; sources: Passage[]; onCite: (n: number) => void }) {
  const [copied, setCopied] = useState(false);
  const parts = text.split(/(\[\d{1,2}\])/g);
  const cited = [...new Set([...text.matchAll(/\[(\d{1,2})\]/g)].map((m) => Number(m[1])))].filter((n) => sources.some((s) => s.n === n));
  const copy = () => {
    const list = cited.map((n) => { const s = sources.find((x) => x.n === n)!; return "[" + n + "] " + s.source + ", passage " + s.passage; }).join("\n");
    (navigator.clipboard?.writeText(text + (list ? "\n\nSources:\n" + list : "")) ?? Promise.reject(new Error("no clipboard"))).then(() => setCopied(true), () => setCopied(false));
  };
  return <div className="cc-ai-answer">
    <p className="cc-try-answer">{parts.map((p, i) => { const m = /^\[(\d{1,2})\]$/.exec(p); const n = m ? Number(m[1]) : 0;
      return m && sources.some((s) => s.n === n) ? <button key={i} type="button" className="cc-ai-cite" title={"Show passage " + n} onClick={() => onCite(n)}>[{n}]</button> : <span key={i}>{p}</span>; })}</p>
    <div className="cc-inline"><Button kind="plain" onClick={copy}>{copied ? "Copied" : "Copy the answer"}</Button>
      {cited.length > 0 && <span className="cc-none">Cites {cited.map((n) => sources.find((s) => s.n === n)!.source).filter((v, i, a) => a.indexOf(v) === i).join(", ")}</span>}</div>
  </div>;
}

/**
 * The Try tab of a skill's page (B6): runs the definition being edited, saved or not, once with the values typed. The
 * answer is not kept; what is wrong with its shape (B8) is shown with it.
 */
export function SkillTry({ api, name, definition, edited }: { api: CrApi; name: string | null; definition: SkillDefinition; edited: boolean }) {
  const { c, error: listError } = useConnections(api);
  const [values, setValues] = useState<Record<string, string>>({});
  const [connection, setConnection] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<SkillTryResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const task = c?.tasks?.find((t) => t.name === definition.model_task);
  const own = task?.connection ?? definition.connection;
  // empty with a model name: the server picks the name's connection (or a fallback) the person may use
  const chosen = connection ?? (definition.model_task ? "" : own && c?.connections.includes(own) ? own : c?.default ?? "");
  const run = () => {
    setBusy(true); setError(null); setResult(null);
    api.trySkill(name ?? "draft", { values, connection: chosen, definition }).then(setResult, (e) => setError(message(e))).finally(() => setBusy(false));
  };
  const inputs = definition.inputs ?? [];
  const ready = !!chosen || !!definition.model_task;
  return <div className="cc-agent-tab cc-try" aria-label="Try the skill" role="region">
    <p className="cc-none">Runs {edited || !name ? "the skill as it is on the Prompt tab now, saved or not" : "the skill as saved"}, once, with the values below. The answer is not kept.</p>
    {listError && <p className="st-alert" role="alert">{listError}</p>}
    <NoConnection c={c} />
    <div className="cc-grid2">
      {inputs.map((i) => <Field key={i.name} label={i.name + (i.required ? " *" : "")} hint={i.description}>{(id) =>
        <TextArea id={id} rows={2} value={values[i.name] ?? ""} placeholder={i.example} onChange={(e) => setValues({ ...values, [i.name]: e.target.value })} />}</Field>)}
    </div>
    {!inputs.length && <p className="cc-none">This skill takes no inputs.</p>}
    <div className="cc-inline">
      <Field label="Model connection">{(id) => <ConnectionSelect id={id} c={c} value={chosen} onChange={setConnection}
        none={definition.model_task ? "The model name " + definition.model_task + (task ? " (" + task.connection + ")" : "") : undefined} />}</Field>
      <Button kind="primary" disabled={busy || !ready || !definition.prompt.trim()} onClick={run}>{busy ? "Running…" : "Run once"}</Button>
    </div>
    {error && <p className="st-alert" role="alert">{error}</p>}
    {result && <div role="status" aria-label="Answer">
      <h3 className="cc-log-title">Answer <span className="cc-none">({result.connection} · {result.input_tokens} tokens in, {result.output_tokens} out{result.version === "draft" ? " · not saved yet" : " · version " + result.version})</span></h3>
      {!!result.problems?.length && <p className="st-alert" role="alert">The answer does not have the declared shape: {result.problems.join("; ")}.</p>}
      <pre className="cc-try-answer">{result.json !== undefined && result.json !== null ? JSON.stringify(result.json, null, 2) : result.text}</pre>
      {result.sources.length > 0 && <Passages list={result.sources} label="Passages given to the model" />}
    </div>}
  </div>;
}

/** Asking a knowledge base from its page: the passages found and their similarity; with a model connection, the answer too. */
export function KnowledgeAsk({ api, kb, onClose }: { api: CrApi; kb: { id: string; name: string; passages: number }; onClose: () => void }) {
  const { c, error: listError } = useConnections(api);
  const [question, setQuestion] = useState("");
  const [topK, setTopK] = useState("5");
  const [connection, setConnection] = useState("");
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<KnowledgeAskResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [marked, setMarked] = useState<number | null>(null);
  const cite = (n: number) => { setMarked(n); document.getElementById("cc-passage-" + n)?.scrollIntoView?.({ block: "nearest" }); };
  const ask = () => {
    setBusy(true); setError(null); setResult(null);
    api.askKnowledgeBase(kb.id, { question: question.trim(), top_k: Math.min(20, Math.max(1, Number(topK) || 5)), connection })
      .then(setResult, (e) => setError(message(e))).finally(() => setBusy(false));
  };
  return (
    <Dialog open title={"Ask " + kb.name} width={860} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Close</Button>
      <Button kind="primary" disabled={busy || !question.trim()} onClick={ask}>{busy ? "Asking…" : "Ask"}</Button></>}>
      {listError && <p className="st-alert" role="alert">{listError}</p>}
      <Field label="Question">{(id) => <TextArea id={id} rows={2} maxLength={2000} value={question} placeholder="How many days do customers have to return goods?"
        onChange={(e) => setQuestion(e.target.value)} />}</Field>
      <div className="cc-grid2">
        <Field label="Passages to find" hint="1 to 20">{(id) => <TextInput id={id} type="number" min={1} max={20} value={topK} onChange={(e) => setTopK(e.target.value)} />}</Field>
        <Field label="Model connection" hint="Empty: the passages only, no model asked">{(id) => <ConnectionSelect id={id} c={c} value={connection} onChange={setConnection} none="None: passages only" />}</Field>
      </div>
      {!kb.passages && <p className="cc-none">This knowledge base has no passages yet: add documents and refresh it first.</p>}
      {error && <p className="st-alert" role="alert">{error}</p>}
      {result && <div role="status" aria-label="Found">
        {result.no_good_match && <p className="cc-ai-info">No good match: no passage reaches the base's cut-off of {Number(result.min_similarity ?? 0).toFixed(2)}
          {connection ? ", so the model was not asked" : ""}. Change the cut-off in the base's settings if good passages are marked weak.</p>}
        {result.answer !== undefined && result.answer !== null && <><h3 className="cc-log-title">Answer <span className="cc-none">({result.connection} · {result.input_tokens} tokens in, {result.output_tokens} out)</span></h3>
          <CitedAnswer text={result.answer} sources={result.results ?? []} onCite={cite} /></>}
        <h3 className="cc-log-title">Passages found</h3>
        <Passages list={result.results ?? []} label="Passages found" marked={marked} />
      </div>}
    </Dialog>
  );
}
