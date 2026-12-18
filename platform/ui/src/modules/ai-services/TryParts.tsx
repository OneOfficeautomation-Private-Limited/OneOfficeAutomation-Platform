import "./consoleApi";
import { useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { KnowledgeAskResult, Passage, SkillDefinition, SkillTryResult } from "./consoleApi";
import { Button, Dialog, Field, Select, TextArea, TextInput } from "../../components";

/**
 * RU-079 (decision D2): the Try box of a Prompt Skill and the Ask box of a knowledge base, so what was built is checked
 * from its page: values in, the model's answer out; a question in, the passages found (with their scores) and, with a
 * model connection, the answer from them. The server runs the same actions agents run, with the person's own model
 * connections, and keeps each try in the Audit Trail.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/** The model connections this person may use; "none" offers passages only (the Ask box). */
function useConnections(api: CrApi) {
  const [c, setC] = useState<{ connections: string[]; default: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.tryConnections().then(setC, (e) => setError(message(e))); }, [api]);
  return { c, error };
}

/** The passages a search found, best first, with their scores. */
export function Passages({ list, label }: { list: Passage[]; label: string }) {
  if (!list.length) return <p className="cc-none">No passage matched.</p>;
  return <div className="cc-list-scroll cc-try-passages">
    <table className="cc-list-table" aria-label={label}>
      <thead><tr><th scope="col">#</th><th scope="col">Document</th><th scope="col">Score</th><th scope="col">Passage</th></tr></thead>
      <tbody>{list.map((p) => <tr key={p.n} className="is-static">
        <td>{p.n}</td><td className="cc-clip" title={p.source + " · passage " + p.passage}>{p.source}</td><td>{Number(p.score).toFixed(2)}</td>
        <td className="cc-try-text">{p.text}</td></tr>)}</tbody>
    </table>
  </div>;
}

/** The Try tab of a skill's page: one field per input of the saved version, a model connection, Run once, and the answer. */
export function SkillTry({ api, name, version, definition }: { api: CrApi; name: string; version: number; definition: SkillDefinition }) {
  const { c, error: listError } = useConnections(api);
  const [values, setValues] = useState<Record<string, string>>({});
  const [connection, setConnection] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<SkillTryResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const chosen = connection ?? (definition.connection && c?.connections.includes(definition.connection) ? definition.connection : c?.default ?? "");
  const run = () => {
    setBusy(true); setError(null); setResult(null);
    api.trySkill(name, { values, connection: chosen }).then(setResult, (e) => setError(message(e))).finally(() => setBusy(false));
  };
  const inputs = definition.inputs ?? [];
  return <div className="cc-agent-tab cc-try" aria-label="Try the skill" role="region">
    <p className="cc-none">Runs version {version} as saved once, with the values below; save first to try changes. The answer is not kept.</p>
    {listError && <p className="st-alert" role="alert">{listError}</p>}
    <div className="cc-grid2">
      {inputs.map((i) => <Field key={i.name} label={i.name} hint={i.description}>{(id) =>
        <TextArea id={id} rows={2} value={values[i.name] ?? ""} onChange={(e) => setValues({ ...values, [i.name]: e.target.value })} />}</Field>)}
    </div>
    {!inputs.length && <p className="cc-none">This skill takes no inputs.</p>}
    <div className="cc-inline">
      <Field label="Model connection">{(id) => <Select id={id} value={chosen} onChange={(e) => setConnection(e.target.value)}
        options={[{ value: "", label: c ? (c.connections.length ? "Choose a connection" : "None available to you") : "Loading…" }, ...(c?.connections ?? []).map((n) => ({ value: n, label: n }))]} />}</Field>
      <Button kind="primary" disabled={busy || !chosen} onClick={run}>{busy ? "Running…" : "Run once"}</Button>
    </div>
    {error && <p className="st-alert" role="alert">{error}</p>}
    {result && <div role="status" aria-label="Answer">
      <h3 className="cc-log-title">Answer <span className="cc-none">({result.connection} · {result.input_tokens} tokens in, {result.output_tokens} out)</span></h3>
      <pre className="cc-try-answer">{result.json !== undefined && result.json !== null ? JSON.stringify(result.json, null, 2) : result.text}</pre>
      {result.sources.length > 0 && <Passages list={result.sources} label="Passages given to the model" />}
    </div>}
  </div>;
}

/** Asking a knowledge base from its page: the passages found and their scores; with a model connection, the answer too. */
export function KnowledgeAsk({ api, kb, onClose }: { api: CrApi; kb: { id: string; name: string; passages: number }; onClose: () => void }) {
  const { c, error: listError } = useConnections(api);
  const [question, setQuestion] = useState("");
  const [topK, setTopK] = useState("5");
  const [connection, setConnection] = useState("");
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<KnowledgeAskResult | null>(null);
  const [error, setError] = useState<string | null>(null);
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
        <Field label="Model connection" hint="Empty: the passages only, no model asked">{(id) => <Select id={id} value={connection} onChange={(e) => setConnection(e.target.value)}
          options={[{ value: "", label: "None: passages only" }, ...(c?.connections ?? []).map((n) => ({ value: n, label: n }))]} />}</Field>
      </div>
      {!kb.passages && <p className="cc-none">This knowledge base has no passages yet: fill it with an agent's Build index step first.</p>}
      {error && <p className="st-alert" role="alert">{error}</p>}
      {result && <div role="status" aria-label="Found">
        {result.answer !== undefined && <><h3 className="cc-log-title">Answer <span className="cc-none">({result.connection} · {result.input_tokens} tokens in, {result.output_tokens} out)</span></h3>
          <pre className="cc-try-answer">{result.answer}</pre></>}
        <h3 className="cc-log-title">Passages found</h3>
        <Passages list={result.results ?? []} label="Passages found" />
      </div>}
    </Dialog>
  );
}
