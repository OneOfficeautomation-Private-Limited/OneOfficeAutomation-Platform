import "./consoleApi";
import { useCallback, useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { SkillCall, SkillDefinition, SkillFull, SkillTest, SkillTestRun, SkillTestSummary, SkillUse } from "./consoleApi";
import { Button, Field, IconButton, Select, TextArea, TextInput } from "../../components";
import { when } from "../../console/ListParts";
import { ConnectionSelect, NoConnection, message, useConnections } from "./TryParts";

/**
 * A Prompt Skill's Tests, Versions and Use tabs (upgrade review 20 Dec 2026): B7 tests with the answer expected, kept
 * per skill and run on the text being edited or a saved version; B31 an AI check and two connections side by side;
 * B12 versions opened, compared, restored and one chosen as live; B13 the agents that use it; B32 its model calls.
 */
export const CHECKS = [
  { value: "contains", label: "Contains" }, { value: "equals", label: "Equals" }, { value: "matches", label: "Matches the pattern" },
  { value: "json_field", label: "JSON field equals" }, { value: "ai_check", label: "AI check (a model marks it)" }];

/** A test result in words: "3 of 4 passed". */
export const testWords = (t: SkillTestSummary | null | undefined) => !t ? "" : t.failed ? t.passed + " of " + (t.passed + t.failed) + " passed" : "All " + t.passed + " passed";

export function SkillTests({ api, name, definition, editable, onDraftRun }: { api: CrApi; name: string; definition: SkillDefinition; editable: boolean;
  onDraftRun: (id: string | null) => void }) {
  const { c } = useConnections(api);
  const [tests, setTests] = useState<SkillTest[] | null>(null);
  const [saved, setSaved] = useState("");
  const [runs, setRuns] = useState<SkillTestSummary[]>([]);
  const [conn, setConn] = useState<string | null>(null);
  const [other, setOther] = useState("");
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<SkillTestRun[]>([]);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(() => {
    api.skillTests(name).then((t) => { setTests(t); setSaved(JSON.stringify(t)); }, (e) => setError(message(e)));
    api.skillTestRuns(name).then(setRuns, () => setRuns([]));
  }, [api, name]);
  useEffect(load, [load]);
  const inputs = definition.inputs ?? [];
  const chosen = conn ?? (definition.model_task ? "" : definition.connection && c?.connections.includes(definition.connection) ? definition.connection : c?.default ?? "");
  const set = (i: number, p: Partial<SkillTest>) => setTests((tests ?? []).map((t, k) => k === i ? { ...t, ...p } : t));
  const changed = tests != null && JSON.stringify(tests) !== saved;
  const save = () => api.saveSkillTests(name, tests ?? []).then((t) => { setTests(t); setSaved(JSON.stringify(t)); setError(null); return t; }, (e) => { setError(message(e)); throw e; });
  const run = async () => {
    setBusy(true); setError(null); setResult([]);
    try {
      if (changed) await save();
      const body = (connection: string) => ({ connection, ...(editable ? { definition } : {}) });
      const first = await api.runSkillTests(name, body(chosen));
      const both = [first];
      if (other) both.push(await api.runSkillTests(name, body(other)));
      setResult(both);
      onDraftRun(editable ? first.id : null);
      api.skillTestRuns(name).then(setRuns, () => undefined);
    } catch (e) { setError(message(e)); } finally { setBusy(false); }
  };
  return <div className="cc-agent-tab" role="region" aria-label="Tests">
    <p className="cc-none">Sample inputs with the answer expected. Run them after every change or before switching the model. {editable
      ? "They run on the skill as it is on the Prompt tab; a run is kept with the version you save next."
      : "They run on the saved version."}</p>
    <NoConnection c={c} />
    {error && <p className="st-alert" role="alert">{error}</p>}
    <div className="cc-list-scroll">
      <table className="cc-list-table cc-ai-edit" aria-label="Tests list">
        <thead><tr><th scope="col">Test</th>{inputs.map((i) => <th key={i.name} scope="col">{i.name}</th>)}<th scope="col">Check</th><th scope="col">Expected</th>
          <th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
        <tbody>
          {(tests ?? []).map((t, i) => <tr key={t.id ?? "n" + i} className="is-static">
            <td><TextInput aria-label={"Test " + (i + 1) + " name"} value={t.name} disabled={!editable} onChange={(e) => set(i, { name: e.target.value })} /></td>
            {inputs.map((x) => <td key={x.name}><TextArea rows={1} aria-label={"Test " + (i + 1) + " " + x.name} value={t.inputs[x.name] ?? ""} disabled={!editable}
              onChange={(e) => set(i, { inputs: { ...t.inputs, [x.name]: e.target.value } })} /></td>)}
            <td><Select aria-label={"Test " + (i + 1) + " check"} value={t.check} disabled={!editable} onChange={(e) => set(i, { check: e.target.value })} options={CHECKS} />
              {t.check === "json_field" && <TextInput aria-label={"Test " + (i + 1) + " field"} placeholder="field, such as category" value={t.field ?? ""} disabled={!editable}
                onChange={(e) => set(i, { field: e.target.value })} />}</td>
            <td><TextArea rows={1} aria-label={"Test " + (i + 1) + " expected"} value={t.expected} disabled={!editable}
              placeholder={t.check === "ai_check" ? "What a good answer does, such as Names the order number" : ""} onChange={(e) => set(i, { expected: e.target.value })} /></td>
            <td>{editable && <IconButton icon="close" label={"Remove test " + (t.name || i + 1)} onClick={() => setTests((tests ?? []).filter((_, k) => k !== i))} />}</td>
          </tr>)}
          {tests && !tests.length && <tr className="is-static"><td colSpan={inputs.length + 4} className="cc-none">No tests yet. Add one with inputs and the answer you expect.</td></tr>}
          {!tests && !error && <tr className="is-static"><td colSpan={inputs.length + 4} className="cc-none" role="status">Loading…</td></tr>}
        </tbody>
      </table>
    </div>
    <div className="cc-inline cc-ai-bar">
      {editable && <Button kind="secondary" onClick={() => setTests([...(tests ?? []), { name: "Test " + ((tests?.length ?? 0) + 1), inputs: {}, check: "contains", expected: "" }])}>Add test</Button>}
      {editable && <Button kind="secondary" disabled={!changed} onClick={() => { save().catch(() => undefined); }}>Save tests</Button>}
      <span className="ov-fill" />
      <Field label="Run with">{(id) => <ConnectionSelect id={id} c={c} value={chosen} onChange={setConn}
        none={definition.model_task ? "The model name " + definition.model_task : undefined} />}</Field>
      <Field label="Compare with (optional)">{(id) => <ConnectionSelect id={id} c={c} value={other} onChange={setOther} none="No second connection" />}</Field>
      {editable && <Button kind="primary" disabled={busy || !tests?.length || (!chosen && !definition.model_task)} onClick={run}>{busy ? "Running…" : "Run tests"}</Button>}
    </div>
    {result.length > 0 && <div role="status" aria-label="Test results" className="cc-list-scroll">
      <table className="cc-list-table">
        <thead><tr><th scope="col">Test</th>{result.map((r, k) => <th key={k} scope="col">{r.connection ?? "Run " + (k + 1)}: {testWords(r)}</th>)}</tr></thead>
        <tbody>{result[0].results.map((t, i) => <tr key={t.id} className="is-static"><td>{t.name}</td>
          {result.map((r, k) => { const x = r.results[i]; return <td key={k} className="cc-try-text">
            <span className={"cc-pill is-" + (x?.passed ? "active" : "failed")}><span className="cc-pill-dot" />{x?.passed ? "Passed" : "Failed"}</span>
            {x && !x.passed && <div className="cc-none">{x.reason}</div>}
            {x?.answer && <details><summary>Answer</summary><pre className="cc-try-answer">{x.answer}</pre></details>}</td>; })}</tr>)}</tbody>
      </table>
    </div>}
    {runs.length > 0 && <>
      <h3 className="cc-log-title">Earlier runs</h3>
      <table className="cc-list-table" aria-label="Earlier test runs"><thead><tr><th scope="col">When</th><th scope="col">Version</th><th scope="col">Connection</th><th scope="col">Result</th></tr></thead>
        <tbody>{runs.slice(0, 10).map((r) => <tr key={r.id} className="is-static"><td>{when(r.ts)}</td><td>{r.version ? "v" + r.version : "Not saved"}</td><td>{r.connection ?? ""}</td><td>{testWords(r)}</td></tr>)}</tbody></table></>}
  </div>;
}

/** B12: every version, with its test result; open, compare with the newest, restore as a new version, choose the live one. */
export function SkillVersions({ api, s, editable, onChanged, onError }: { api: CrApi; s: SkillFull; editable: boolean; onChanged: (t: string) => void; onError: (t: string) => void }) {
  const [open, setOpen] = useState<{ v: number; def: SkillDefinition } | null>(null);
  const newest = s.newest_version ?? s.version;
  const live = s.live_version ?? null;
  const show = (v: number) => api.skill(s.name, v).then((x) => setOpen({ v, def: x.definition }), (e) => onError(message(e)));
  const versions = s.versions?.length ? s.versions : [{ version: s.version, updated_by: s.updated_by, updated: s.updated, comment: null, test: null }];
  return <div className="cc-agent-tab" role="region" aria-label="Versions">
    <p className="cc-none">Agents get {live ? <>version {live} (chosen as live)</> : <>the newest version</>}, unless a step names a version (skill@3).
      {editable && live && <> <button type="button" className="cc-link" onClick={() => api.setSkillLive(s.name, null).then(() => onChanged("Agents now get the newest version of " + s.name + "."), (e) => onError(message(e)))}>Follow the newest version</button></>}</p>
    <div className="cc-list-scroll">
      <table className="cc-list-table" aria-label="Versions list">
        <thead><tr><th scope="col">Version</th><th scope="col">Saved by</th><th scope="col">When</th><th scope="col">What changed</th><th scope="col">Tests</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
        <tbody>{versions.map((x) => <tr key={x.version} className="is-static">
          <td>v{x.version}{(live ?? newest) === x.version && <span className="cc-tag">live</span>}</td><td>{x.updated_by ?? ""}</td><td>{when(x.updated)}</td>
          <td className="cc-clip" title={x.comment ?? undefined}>{x.comment ?? <span className="cc-none">–</span>}</td><td>{testWords(x.test) || <span className="cc-none">Not tested</span>}</td>
          <td className="cc-ai-rowbtns">
            <Button kind="plain" onClick={() => show(x.version)}>Open</Button>
            {editable && live !== x.version && <Button kind="plain" onClick={() => api.setSkillLive(s.name, x.version).then(() => onChanged("Agents now get version " + x.version + " of " + s.name + "."), (e) => onError(message(e)))}>Make live</Button>}
            {editable && x.version !== newest && <Button kind="plain" onClick={() => api.restoreSkill(s.name, x.version).then((r) => onChanged("Restored version " + x.version + " as version " + r.version + "."), (e) => onError(message(e)))}>Restore</Button>}
          </td></tr>)}</tbody>
      </table>
    </div>
    {open && <div className="cc-ai-compare" role="region" aria-label={"Version " + open.v + " and the newest"}>
      <div className="cc-inline"><h3 className="cc-log-title">Version {open.v} beside version {newest}</h3><span className="ov-fill" /><Button kind="plain" onClick={() => setOpen(null)}>Close</Button></div>
      <div className="cc-grid2">
        <DefinitionView title={"Version " + open.v} d={open.def} other={s.definition} />
        <DefinitionView title={"Version " + newest + " (newest)"} d={s.definition} other={open.def} />
      </div>
    </div>}
  </div>;
}

/** A definition as read-only text, its parts that differ from the other one marked. */
function DefinitionView({ title, d, other }: { title: string; d: SkillDefinition; other: SkillDefinition }) {
  const parts: [string, unknown, unknown][] = [["Model", d.model_task ? "Model name " + d.model_task : d.connection || "The run's default", other.model_task ? "Model name " + other.model_task : other.connection || "The run's default"],
    ["Instructions", d.system ?? "", other.system ?? ""], ["Prompt", d.prompt, other.prompt], ["Answer", d.output + ", temperature " + d.temperature, other.output + ", temperature " + other.temperature],
    ["Inputs", (d.inputs ?? []).map((i) => i.name).join(", "), (other.inputs ?? []).map((i) => i.name).join(", ")],
    ["Answer fields", (d.outputs ?? []).map((i) => i.name).join(", "), (other.outputs ?? []).map((i) => i.name).join(", ")],
    ["Knowledge", d.knowledge?.base ?? d.knowledge?.index ?? "", other.knowledge?.base ?? other.knowledge?.index ?? ""], ["Guardrails", d.guardrail ?? "", other.guardrail ?? ""]];
  return <div><h4>{title}</h4>
    <dl className="cc-ai-def">{parts.map(([k, a, b]) => <div key={k} className={JSON.stringify(a) !== JSON.stringify(b) ? "is-changed" : ""}><dt>{k}</dt><dd>{String(a) || "–"}</dd></div>)}</dl></div>;
}

/** B13, B32: the agents that run the skill, its runs in 30 days, and its model calls (never the prompts or answers). */
export function SkillUseTab({ api, name }: { api: CrApi; name: string }) {
  const [use, setUse] = useState<SkillUse | null>(null);
  const [calls, setCalls] = useState<SkillCall[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    api.skillUsedBy(name).then(setUse, (e) => setError(message(e)));
    api.skillCalls(name).then((r) => setCalls(r.calls), (e) => setError(message(e)));
  }, [api, name]);
  const money = (n?: number | null) => n == null ? "" : Number(n).toFixed(4);
  return <div className="cc-agent-tab" role="region" aria-label="Use">
    {error && <p className="st-alert" role="alert">{error}</p>}
    <h3 className="cc-log-title">Agents that run it</h3>
    <table className="cc-list-table" aria-label="Agents that run it"><thead><tr><th scope="col">Agent</th><th scope="col">Its version</th><th scope="col">Skill version</th><th scope="col">Runs (30 days)</th><th scope="col">Last run</th></tr></thead>
      <tbody>{(use?.agents ?? []).map((a) => { const r = use?.runs.find((x) => x.bot_path === a.path); return <tr key={a.path + a.which} className="is-static">
        <td className="cc-clip">{a.path}</td><td>v{a.version} ({a.which})</td><td>{a.pinned_version ? "v" + a.pinned_version + " (named in the step)" : "Live"}</td><td>{r?.runs ?? 0}</td><td>{r?.last ? when(r.last) : ""}</td></tr>; })}
        {use && !use.agents.length && <tr className="is-static"><td colSpan={5} className="cc-none">No agent runs it yet. Add a Run Prompt Skill step naming {name}.</td></tr>}</tbody></table>
    <h3 className="cc-log-title">Model calls (30 days{calls && calls.length >= 100 ? ", the newest 100" : ""})</h3>
    <div className="cc-list-scroll">
      <table className="cc-list-table" aria-label="Model calls"><thead><tr><th scope="col">When</th><th scope="col">From</th><th scope="col">Connection</th><th scope="col">Model</th>
        <th scope="col">Tokens in / out</th><th scope="col">Time</th><th scope="col">Cost</th></tr></thead>
        <tbody>{(calls ?? []).map((x, i) => <tr key={i} className="is-static"><td>{when(x.ts)}</td>
          <td className="cc-clip">{x.from_page ? "Try or test by " + (x.by ?? "") : x.agent}{x.pinned_version ? " (v" + x.pinned_version + ")" : ""}</td>
          <td>{x.connection ?? ""}{x.model_name ? " (" + x.model_name + ")" : ""}</td><td className="cc-clip">{x.model ?? ""}</td>
          <td>{x.input_tokens ?? 0} / {x.output_tokens ?? 0}</td><td>{x.ms != null ? (x.ms / 1000).toFixed(1) + " s" : ""}</td><td>{money(x.cost)}</td></tr>)}
          {calls && !calls.length && <tr className="is-static"><td colSpan={7} className="cc-none">No model calls in the last 30 days.</td></tr>}</tbody></table>
    </div>
    <p className="cc-none">The prompts and answers are never kept; every call is in AI governance with its cost.</p>
  </div>;
}
