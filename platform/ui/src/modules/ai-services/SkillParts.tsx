import "./consoleApi";
import type { Guardrails, KnowledgeBase, SkillDefinition, SkillInput, SkillOutputField, TryChoices } from "./consoleApi";
import { Button, Field, IconButton, Select, TextInput } from "../../components";

/**
 * The parts of a Prompt Skill's Prompt tab (upgrade review 20 Dec 2026): the model (B10, B27: a model name an
 * administrator maps, or a connection, from lists), the inputs as a table (B9), the answer's fields (B8), the knowledge
 * base from a list (B10), the Safety section (B11) and the guardrails it follows (B19).
 */
export const INPUT_TYPES = ["text", "number", "boolean", "list", "dictionary", "file", "image", "any"];
export const OUTPUT_TYPES = ["text", "number", "boolean", "list", "object", "any"];

/** The model choice as one value: "task:NAME", "conn:NAME" or "" (the run's default). */
export const modelValue = (d: SkillDefinition) => d.model_task ? "task:" + d.model_task : d.connection ? "conn:" + d.connection : "";
export function withModel(d: SkillDefinition, v: string): SkillDefinition {
  const out = { ...d };
  delete out.model_task; delete out.connection;
  if (v.startsWith("task:")) out.model_task = v.slice(5);
  else if (v.startsWith("conn:")) out.connection = v.slice(5);
  return out;
}

/** B10, B27: model names first (switching the model behind a name needs no change here), then connections. */
export function ModelPicker({ id, c, d, onChange, disabled }: { id: string; c: TryChoices | null; d: SkillDefinition; onChange: (d: SkillDefinition) => void; disabled?: boolean }) {
  const v = modelValue(d);
  const tasks = c?.tasks ?? [];
  const conns = c?.connections ?? [];
  const known = !v || tasks.some((t) => "task:" + t.name === v) || conns.some((n) => "conn:" + n === v);
  const opts = [{ value: "", label: "The run's default connection" },
    ...tasks.map((t) => ({ value: "task:" + t.name, label: "Model name: " + t.name + (t.connection ? " (" + t.connection + ")" : "") })),
    ...conns.map((n) => ({ value: "conn:" + n, label: "Connection: " + n })),
    ...(known ? [] : [{ value: v, label: (v.startsWith("task:") ? "Model name: " : "Connection: ") + v.slice(5) + " (not available to you)" }])];
  const conn = v.startsWith("conn:") ? v.slice(5) : v.startsWith("task:") ? tasks.find((t) => "task:" + t.name === v)?.connection ?? "" : c?.default ?? "";
  const a = conn ? c?.about?.[conn] : undefined;
  const pictures = d.inputs.some((i) => i.type === "image");
  return <>
    <Select id={id} value={v} disabled={disabled} onChange={(e) => onChange(withModel(d, e.target.value))} options={opts} />
    {a && <p className="cc-none cc-ai-about">{modelWords(a)}</p>}
    {a?.known && pictures && !a.vision && <p className="cc-ai-warn" role="status">This model does not read pictures; choose one that does for the picture inputs.</p>}
  </>;
}

/** B28/B30: what a model can do, in words. */
export function modelWords(a: { known: boolean; vision?: boolean; json?: boolean; tools?: boolean; context?: number; own_network?: boolean }) {
  const parts = a.known ? [a.vision ? "reads pictures" : "text only", a.json ? "JSON answers" : "", a.tools ? "tools" : "",
    a.context ? Math.round(a.context / 1000) + "k tokens at once" : ""].filter(Boolean) : ["Not in the model catalogue"];
  if (a.own_network) parts.push("runs on your own network: prompts stay inside");
  return parts.join(" · ");
}

/** B9: the inputs as a table: name, type, required, example, description. Names the prompt uses are added when saved. */
export function InputsTable({ inputs, onChange, used, disabled }: { inputs: SkillInput[]; onChange: (l: SkillInput[]) => void; used: string[]; disabled?: boolean }) {
  const set = (i: number, p: Partial<SkillInput>) => onChange(inputs.map((x, k) => k === i ? { ...x, ...p } : x));
  const missing = used.filter((n) => !inputs.some((i) => i.name === n));
  return <div className="cc-ai-rows" role="group" aria-label="Inputs">
    <table className="cc-list-table cc-ai-edit">
      <thead><tr><th scope="col">Name</th><th scope="col">Type</th><th scope="col">Required</th><th scope="col">Example</th><th scope="col">Description</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
      <tbody>{inputs.map((x, i) => <tr key={i} className="is-static">
        <td><TextInput aria-label={"Input " + (i + 1) + " name"} value={x.name} disabled={disabled} onChange={(e) => set(i, { name: e.target.value.replace(/[^A-Za-z0-9_]/g, "") })} /></td>
        <td><Select aria-label={"Input " + (i + 1) + " type"} value={x.type ?? "text"} disabled={disabled} onChange={(e) => set(i, { type: e.target.value })} options={INPUT_TYPES.map((t) => ({ value: t, label: t }))} /></td>
        <td><input type="checkbox" aria-label={"Input " + (i + 1) + " required"} checked={!!x.required} disabled={disabled} onChange={(e) => set(i, { required: e.target.checked })} /></td>
        <td><TextInput aria-label={"Input " + (i + 1) + " example"} value={x.example ?? ""} disabled={disabled} onChange={(e) => set(i, { example: e.target.value })} /></td>
        <td><TextInput aria-label={"Input " + (i + 1) + " description"} value={x.description ?? ""} disabled={disabled} onChange={(e) => set(i, { description: e.target.value })} /></td>
        <td>{!disabled && <IconButton icon="close" label={"Remove input " + (x.name || i + 1)} onClick={() => onChange(inputs.filter((_, k) => k !== i))} />}</td>
      </tr>)}
      {!inputs.length && <tr className="is-static"><td colSpan={6} className="cc-none">No inputs. Write $name$ in the prompt, or add one.</td></tr>}</tbody>
    </table>
    {!disabled && <div className="cc-inline">
      <Button kind="secondary" onClick={() => onChange([...inputs, { name: "", type: "text" }])}>Add input</Button>
      {missing.length > 0 && <Button kind="plain" onClick={() => onChange([...inputs, ...missing.map((name) => ({ name, type: "text", required: true }))])}>Add the prompt's {missing.join(", ")}</Button>}
    </div>}
  </div>;
}

/** B8: the fields of a JSON answer, checked on every Try, test and run. */
export function OutputsTable({ fields, onChange, disabled }: { fields: SkillOutputField[]; onChange: (l: SkillOutputField[]) => void; disabled?: boolean }) {
  const set = (i: number, p: Partial<SkillOutputField>) => onChange(fields.map((x, k) => k === i ? { ...x, ...p } : x));
  return <div className="cc-ai-rows" role="group" aria-label="Answer fields">
    <table className="cc-list-table cc-ai-edit">
      <thead><tr><th scope="col">Field</th><th scope="col">Type</th><th scope="col">Required</th><th scope="col">Description</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
      <tbody>{fields.map((x, i) => <tr key={i} className="is-static">
        <td><TextInput aria-label={"Field " + (i + 1) + " name"} value={x.name} disabled={disabled} onChange={(e) => set(i, { name: e.target.value.replace(/[^A-Za-z0-9_.-]/g, "") })} /></td>
        <td><Select aria-label={"Field " + (i + 1) + " type"} value={x.type ?? "text"} disabled={disabled} onChange={(e) => set(i, { type: e.target.value })} options={OUTPUT_TYPES.map((t) => ({ value: t, label: t }))} /></td>
        <td><input type="checkbox" aria-label={"Field " + (i + 1) + " required"} checked={!!x.required} disabled={disabled} onChange={(e) => set(i, { required: e.target.checked })} /></td>
        <td><TextInput aria-label={"Field " + (i + 1) + " description"} value={x.description ?? ""} disabled={disabled} onChange={(e) => set(i, { description: e.target.value })} /></td>
        <td>{!disabled && <IconButton icon="close" label={"Remove field " + (x.name || i + 1)} onClick={() => onChange(fields.filter((_, k) => k !== i))} />}</td>
      </tr>)}
      {!fields.length && <tr className="is-static"><td colSpan={5} className="cc-none">Any JSON. Add fields so agents know the names and each answer is checked.</td></tr>}</tbody>
    </table>
    {!disabled && <Button kind="secondary" onClick={() => onChange([...fields, { name: "", type: "text", required: true }])}>Add field</Button>}
  </div>;
}

/** B10: the knowledge base from a list (an older skill's index path is kept and shown). */
export function KnowledgePicker({ id, kbs, d, onChange, disabled }: { id: string; kbs: KnowledgeBase[] | null; d: SkillDefinition; onChange: (d: SkillDefinition) => void; disabled?: boolean }) {
  const k = d.knowledge;
  const v = k?.base ? "base:" + k.base : k?.index ? "index:" + k.index : "";
  const set = (x: string) => {
    const out = { ...d };
    if (!x) delete out.knowledge;
    else out.knowledge = { ...(x.startsWith("base:") ? { base: x.slice(5) } : { index: x.slice(6) }), top_k: k?.top_k ?? 4, ...(k?.query ? { query: k.query } : {}) };
    onChange(out);
  };
  const opts = [{ value: "", label: "None: no documents" }, ...(kbs ?? []).map((b) => ({ value: "base:" + b.name, label: b.name + (b.passages ? " (" + b.passages + (b.passages === 1 ? " passage)" : " passages)") : " (empty)") }))];
  if (v && !opts.some((o) => o.value === v)) opts.push({ value: v, label: v.startsWith("index:") ? "Index file " + v.slice(6) : v.slice(5) + " (not found)" });
  return <Select id={id} value={v} disabled={disabled} onChange={(e) => set(e.target.value)} options={opts} />;
}

const num = (s: string) => s.trim() === "" ? undefined : Number(s);

/** B11 and B19: limits, personal data, the connections it may use, a monthly cost cap, and the guardrails it follows. */
export function SafetyFields({ d, onChange, c, guardrails, disabled }: { d: SkillDefinition; onChange: (d: SkillDefinition) => void; c: TryChoices | null; guardrails: Guardrails[] | null; disabled?: boolean }) {
  const set = (p: Partial<SkillDefinition>) => {
    const out: SkillDefinition = { ...d, ...p };
    for (const k of Object.keys(p) as (keyof SkillDefinition)[]) if (out[k] === undefined || (Array.isArray(out[k]) && !(out[k] as unknown[]).length) || out[k] === "") delete out[k];
    onChange(out);
  };
  const allowed = d.allowed_connections ?? [];
  const conns = [...new Set([...(c?.connections ?? []), ...allowed])];
  return <>
    <div className="cc-grid3">
      <Field label="Longest answer (tokens)" hint="Empty: 2,000">{(id) => <TextInput id={id} type="number" min={1} max={200000} disabled={disabled} value={d.max_tokens ?? ""} onChange={(e) => set({ max_tokens: num(e.target.value) })} />}</Field>
      <Field label="Time limit (seconds)" hint="Empty: the step's own">{(id) => <TextInput id={id} type="number" min={1} max={1800} disabled={disabled} value={d.timeout_seconds ?? ""} onChange={(e) => set({ timeout_seconds: num(e.target.value) })} />}</Field>
      <Field label="Monthly cost cap" hint="In the connections' price currency; empty: none">{(id) => <TextInput id={id} type="number" min={0} step="0.01" disabled={disabled} value={d.monthly_cost_cap ?? ""} onChange={(e) => set({ monthly_cost_cap: num(e.target.value) })} />}</Field>
    </div>
    <label className="st-check-line"><input type="checkbox" checked={!!d.as_tool} disabled={disabled} onChange={(e) => set({ as_tool: e.target.checked || undefined })} /> Offer to AI assistants as a tool (MCP), to people who may see the skill</label>
    <label className="st-check-line"><input type="checkbox" checked={d.mask_pii !== false} disabled={disabled} onChange={(e) => set({ mask_pii: e.target.checked ? undefined : false })} /> Mask personal data before the model sees it</label>
    <Field label="Guardrails" hint="Rules every answer follows (blocked topics and words, personal data, sources)">{(id) => <Select id={id} value={d.guardrail ?? ""} disabled={disabled}
      onChange={(e) => set({ guardrail: e.target.value || undefined })}
      options={[{ value: "", label: "None" }, ...(guardrails ?? []).map((g) => ({ value: g.name, label: g.name + (g.description ? " – " + g.description : "") })),
        ...(d.guardrail && !(guardrails ?? []).some((g) => g.name === d.guardrail) ? [{ value: d.guardrail, label: d.guardrail }] : [])]} />}</Field>
    <div role="group" aria-label="Connections it may use" className="cc-ai-checks">
      <span className="cc-ai-label">Connections it may use <span className="cc-none">(none ticked: any)</span></span>
      {conns.map((n) => <label key={n} className="st-check-line"><input type="checkbox" checked={allowed.includes(n)} disabled={disabled}
        onChange={(e) => set({ allowed_connections: e.target.checked ? [...allowed, n] : allowed.filter((x) => x !== n) })} /> {n}</label>)}
      {!conns.length && <span className="cc-none">No connections available to you.</span>}
    </div>
  </>;
}
