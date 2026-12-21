import { useState } from "react";
import type { CrApi, FlowVariable } from "../../api/cr";
import "./consoleApi";
import type { AppComponent, AppDefinition, DataEntity, DataField } from "./consoleApi";
import { Button, Dialog, Field, TextInput } from "../../components";
import { EntityPicker, useEntities } from "./AppRecords";
import { AgentChoice, BucketChoice, ProcessChoice } from "./pickers";

/** A17: what a new app starts from: its name and first pages, changed in the builder before it is saved. */
export type AppStart = { name: string; definition: AppDefinition };

type Kind = "blank" | "entity" | "agent" | "document" | "template";
const KINDS: [Kind, string, string][] = [
  ["blank", "Blank", "A heading, one field and a button, to build on"],
  ["entity", "From a data store entity", "A field for each of the entity's fields, a button that adds a record and a list of the records"],
  ["agent", "From an agent's inputs", "A field for each input of the agent, and a button that runs it and shows what it gives back"],
  ["document", "From a Document Automation process", "A file upload and a button that sends the file to the process"],
  ["template", "From a template", "A ready-made app for a common job"],
];

const page = (title: string, components: AppComponent[]): AppDefinition => ({ pages: [{ id: "main", title, components }] });
/** A field name the server takes: a letter, then letters, digits and _. */
export const fieldName = (s: string, i: number) => { const n = s.replace(/[^A-Za-z0-9_]/g, "_").replace(/^[^A-Za-z]+/, ""); return n || "field" + (i + 1); };
const humane = (s: string) => { const t = s.replace(/[_-]+/g, " ").replace(/([a-z])([A-Z])/g, "$1 $2").trim(); return t.charAt(0).toUpperCase() + t.slice(1); };

/** The field of a data store field: its type, choices and whether it is required. */
export function fieldOfEntity(f: DataField, i: number): AppComponent {
  const type = ({ number: "number", integer: "number", decimal: "number", boolean: "boolean", date: "date", datetime: "date", email: "email", choice: "choice" } as Record<string, string>)[f.type] ?? "text";
  return { id: "input" + (i + 1), kind: "input", name: fieldName(f.name, i), label: humane(f.name), type, ...(f.required ? { required: true } : {}),
    ...(type === "choice" && f.choices?.length ? { choices: f.choices, allow_other: false } : {}) };
}

/** The field of an agent's input variable. */
export function fieldOfInput(v: FlowVariable, i: number): AppComponent {
  const t = (v.type ?? "").toLowerCase();
  const type = t === "number" || t === "integer" || t === "decimal" ? "number" : t === "boolean" ? "boolean" : t === "date" || t === "datetime" ? "date"
    : v.enum?.length ? "choice" : "text";
  return { id: "input" + (i + 1), kind: "input", name: fieldName(v.name, i), label: humane(v.name), type, ...(v.required ? { required: true } : {}),
    ...(v.description ? { hint: v.description.slice(0, 200) } : {}), ...(type === "choice" ? { choices: v.enum!.map(String) } : {}),
    ...(v.default !== undefined && v.default !== null && typeof v.default !== "object" ? { default: String(v.default) } : {}) };
}

export function fromEntity(e: DataEntity): AppStart {
  const inputs = e.fields.map(fieldOfEntity);
  return { name: e.name, definition: page(e.name, [
    { id: "heading1", kind: "heading", text: "New " + e.name.toLowerCase() },
    ...inputs,
    { id: "button1", kind: "button", label: "Save", action: { kind: "create_record", entity: e.name,
      values: Object.fromEntries(e.fields.map((f, i) => [f.name, "{" + inputs[i].name + "}"])), success: "Saved." } },
    { id: "result1", kind: "result" },
    { id: "records1", kind: "records", entity: e.name, title: e.name, columns: e.fields.slice(0, 6).map((f) => f.name), limit: 25 },
  ]) };
}

export function fromAgent(path: string, vars: FlowVariable[], pool: string): AppStart {
  const name = path.replace(/\.flow\.json$/, "").split("/").pop() ?? "Agent";
  const inputs = vars.map(fieldOfInput);
  return { name, definition: page(name, [
    { id: "heading1", kind: "heading", text: name },
    ...inputs,
    { id: "button1", kind: "button", label: "Run", show_outputs: true, action: { kind: "run_agent", agent: path, pool,
      inputs: Object.fromEntries(vars.map((v, i) => [v.name, "{" + inputs[i].name + "}"])), success: "Done." } },
    { id: "result1", kind: "result" },
  ]) };
}

export function fromProcess(process: string, bucket: string): AppStart {
  return { name: "Send to " + process, definition: page("Send a document", [
    { id: "heading1", kind: "heading", text: "Send a document to " + process },
    { id: "input1", kind: "input", name: "document", label: "Document", type: "file", bucket, required: true, hint: "A PDF, an image or a Word or Excel file" },
    { id: "button1", kind: "button", label: "Send", requires: ["document"], action: { kind: "send_document", process, bucket, file: "{document}", success: "Sent: it is read in the background." } },
    { id: "result1", kind: "result" },
  ]) };
}

/** Built-in templates; their buttons still need a target (an entity, a workflow), which the builder asks for. */
export const TEMPLATES: { key: string; label: string; about: string; make: () => AppStart }[] = [
  { key: "request", label: "Request form", about: "Who asks, what for and by when; saved as a record", make: () => ({ name: "Request form", definition: page("Request", [
    { id: "heading1", kind: "heading", text: "New request" },
    { id: "input1", kind: "input", name: "requester", label: "Your name", type: "text", required: true },
    { id: "input2", kind: "input", name: "email", label: "E-mail address", type: "email", required: true },
    { id: "input3", kind: "input", name: "details", label: "What do you need?", type: "textarea", required: true },
    { id: "input4", kind: "input", name: "needed_by", label: "Needed by", type: "date" },
    { id: "button1", kind: "button", label: "Send the request", action: { kind: "create_record", entity: "",
      values: { requester: "{requester}", email: "{email}", details: "{details}", needed_by: "{needed_by}" }, success: "Thank you, the request is in." } },
    { id: "result1", kind: "result" }]) }) },
  { key: "approval", label: "Approval request", about: "An amount and a reason that start an approval workflow", make: () => ({ name: "Approval request", definition: page("Approval", [
    { id: "heading1", kind: "heading", text: "Ask for approval" },
    { id: "input1", kind: "input", name: "reference", label: "Reference", type: "text", required: true },
    { id: "input2", kind: "input", name: "amount", label: "Amount", type: "number" },
    { id: "input3", kind: "input", name: "reason", label: "Reason", type: "textarea", required: true },
    { id: "button1", kind: "button", label: "Ask for approval", action: { kind: "start_workflow", workflow: "", reference: "{reference}",
      data: { reference: "{reference}", amount: "{amount}", reason: "{reason}" }, success: "Sent for approval." } },
    { id: "result1", kind: "result" }]) }) },
  { key: "lookup", label: "Look-up page", about: "A search box and the records that match it", make: () => ({ name: "Look-up", definition: page("Look up", [
    { id: "heading1", kind: "heading", text: "Look up" },
    { id: "input1", kind: "input", name: "search", label: "Search", type: "text", hint: "Part of the name" },
    { id: "records1", kind: "records", entity: "", title: "Matches", limit: 25, filters: [{ field: "name", op: "contains", value: "{search}" }] }]) }) },
];

/** A17: the Create app choice: blank, or a start made from what is already here. */
export function StartChoice({ api, onClose, onChosen }: { api: CrApi; onClose: () => void; onChosen: (s: AppStart | null) => void }) {
  const [kind, setKind] = useState<Kind>("blank");
  const entities = useEntities(api);
  const [entity, setEntity] = useState("");
  const [agent, setAgent] = useState("");
  const [pool, setPool] = useState("");
  const [process, setProcess] = useState("");
  const [bucket, setBucket] = useState("");
  const [template, setTemplate] = useState(TEMPLATES[0].key);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const ready = kind === "blank" || kind === "template" || (kind === "entity" && !!entity) || (kind === "agent" && !!agent) || (kind === "document" && !!process && !!bucket);
  const go = async () => {
    setError(null);
    if (kind === "blank") return onChosen(null);
    if (kind === "template") return onChosen(TEMPLATES.find((t) => t.key === template)!.make());
    if (kind === "entity") {
      const e = entities?.find((x) => x.name.toLowerCase() === entity.toLowerCase() || x.id === entity);
      if (!e) { setError("Choose an entity from the list."); return; }
      if (!e.fields.length) { setError(e.name + " has no fields yet: add them in Manage > Data store first."); return; }
      return onChosen(fromEntity(e));
    }
    if (kind === "document") return onChosen(fromProcess(process, bucket));
    setBusy(true);
    try {
      const r = await api.agentFlow(agent, "production");
      onChosen(fromAgent(agent, (r.flow.variables ?? []).filter((v) => (v.direction === "input" || v.direction === "in_out") && !v.private), pool));
    } catch (e) { setError(e instanceof Error ? e.message : String(e)); }
    finally { setBusy(false); }
  };
  return <Dialog open onClose={onClose} title="Create app" width={620} footer={<>
    <Button kind="secondary" onClick={onClose}>Cancel</Button>
    <Button kind="primary" disabled={!ready || busy} onClick={go}>{busy ? "Reading the agent…" : "Continue"}</Button></>}>
    <fieldset className="cc-app-start"><legend>Start from</legend>
      {KINDS.map(([k, label, about]) => <label key={k} className="st-check-line"><input type="radio" name="cc-app-start" checked={kind === k} onChange={() => setKind(k)} />
        <span><strong>{label}</strong> <span className="cc-none">{about}</span></span></label>)}
    </fieldset>
    {kind === "entity" && <EntityPicker value={entity} entities={entities} onChange={setEntity} />}
    {kind === "agent" && <>
      <AgentChoice api={api} value={agent} onChange={setAgent} />
      <Field label="Runner pool" hint="Optional now; the button needs a pool or a runner before it is saved">{(id) => <TextInput id={id} value={pool} onChange={(e) => setPool(e.target.value)} />}</Field></>}
    {kind === "document" && <>
      <ProcessChoice api={api} value={process} onChange={setProcess} />
      <BucketChoice api={api} value={bucket} onChange={setBucket} /></>}
    {kind === "template" && <fieldset className="cc-app-start"><legend>Template</legend>
      {TEMPLATES.map((t) => <label key={t.key} className="st-check-line"><input type="radio" name="cc-app-template" checked={template === t.key} onChange={() => setTemplate(t.key)} />
        <span><strong>{t.label}</strong> <span className="cc-none">{t.about}</span></span></label>)}</fieldset>}
    {error && <p className="st-alert" role="alert">{error}</p>}
    <p className="cc-none">Everything can be changed in the builder before the app is saved.</p>
  </Dialog>;
}
