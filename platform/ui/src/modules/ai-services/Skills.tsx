import "./consoleApi";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { CrApi, CrUser } from "../../api/cr";
import type { Guardrails, KnowledgeBase, PromptSkill, SkillDefinition, SkillFull, SkillDraft, SkillTemplate, TryChoices } from "./consoleApi";
import { SkillTry, message } from "./TryParts";
import { InputsTable, KnowledgePicker, ModelPicker, OutputsTable, SafetyFields } from "./SkillParts";
import { SkillTests, SkillUseTab, SkillVersions, testWords } from "./SkillTabs";
import { AiOverviewStrip, GuardrailsDialog, SkillAssistantDialog } from "./AiExtras";
import { Button, Dialog, Field, HelpButton, Pager, PrincipalPicker, Select, TextArea, TextInput, principalDirectory, principalLabel, principalTokens,
  pageRows, useRowsPerPage, type HelpTopic, PageError } from "../../components";
import { ROLE_NAMES } from "../../console/roleNames";
import { RefreshButton, RowMenu, rowClick, when, CloseView } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { HelpLinks } from "../../shell/HelpLinks";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import { takeFocus } from "../../components/takeFocus";

/**
 * Build > Prompt skills (reviewed 31 Oct 2026; upgrade review 20 Dec 2026, B1-B32): reviewed prompts that agents run with
 * the Prompt Skills toolkit. The list shows each skill's display name and code name (B20), model, sharing, live version,
 * runs in 30 days and last test (B21), with search, a filter and pages like every list (B2). A skill opens as its own
 * page, with the same header as the list (B3): Prompt (model and knowledge base from lists, inputs and answer fields as
 * tables, Safety, guardrails, sharing), Try (the text being edited), Tests, Versions and Use.
 */
/** The input names a prompt uses: $name$, as Studio writes variables, or the older ${name} (both are filled when the skill runs). */
export const found = (prompt: string) =>
  [...new Set([...prompt.matchAll(/\$\{([A-Za-z_][A-Za-z0-9_]*)\}|\$([A-Za-z_][A-Za-z0-9_]*)\$/g)].map((m) => m[1] ?? m[2]))];

/** A skill's name: what agents call it by (the server's own rule). */
export const SKILL_NAME = /^[A-Za-z0-9_-]{1,80}$/;
export const SKILL_NAME_RULE = "Letters, digits, _ and -, no spaces, up to 80. Agents call the skill by this name.";
/** RU-078: what is wrong with a skill name while it is typed (null: fine, or nothing typed yet), told before any button is pressed. */
export function nameProblem(name: string): string | null {
  const n = name.trim();
  if (!n || SKILL_NAME.test(n)) return null;
  if (n.length > 80) return "Up to 80 characters: this one has " + n.length + ".";
  const better = n.replace(/\s+/g, "_").replace(/[^A-Za-z0-9_-]/g, "").slice(0, 80);
  if (/\s/.test(n)) return "No spaces in a skill name: use _ instead, such as " + better + ".";
  return "Not allowed in a skill name: " + [...new Set(n.replace(/[A-Za-z0-9_-]/g, ""))].join(" ") + ". Use letters, digits, _ and -" + (better ? ", such as " + better : "") + ".";
}
/** A code name from a display name (B20): "Route support e-mails" is route_support_e-mails. */
export const codeName = (display: string) => display.trim().toLowerCase().replace(/\s+/g, "_").replace(/[^a-z0-9_-]/g, "").slice(0, 80);
/** A template's title for people (RU-078): its own, else its name in words (template_route_request: Route request). */
export const templateTitle = (t: SkillTemplate) => t.title
  || (t.name.replace(/^template_/, "").replace(/[_-]+/g, " ").trim().replace(/^./, (x) => x.toUpperCase()) || t.name);
/** The model a skill uses, in words (B21). */
export const modelWords = (s: { model_task?: string; connection?: string }) => s.model_task ? s.model_task + " (model name)" : s.connection || "Run's default";
/** Who a skill is shared with, in words (B14). */
/** Who may use a skill, in words; built-in roles by the names people read (Agent operator, not bot_runner). */
export const shareWords = (s: PromptSkill) => s.shared ? "Everyone" : s.share?.length
  ? s.share.map((t) => t.startsWith("role:") && ROLE_NAMES[t.slice(5)] ? "Role: " + ROLE_NAMES[t.slice(5)] : principalLabel(t)).join(", ") : "Only " + s.owner;

/** The bar that asks before a skill and its versions are deleted. */
function AskDelete({ name, onYes, onNo }: { name: string; onYes: () => void; onNo: () => void }) {
  return <div className="cc-list-bulk" role="alert"><span>Delete {name} and its versions? Agents that run it will fail.</span>
    <Button kind="danger" onClick={onYes}>Delete</Button><Button kind="plain" onClick={onNo}>Cancel</Button></div>;
}

/** Saves a skill's export as a file (B13). */
function download(name: string, data: unknown, md?: boolean) {
  const url = URL.createObjectURL(new Blob([md ? String(data) : JSON.stringify(data, null, 2)], { type: md ? "text/markdown" : "application/json" }));
  const a = document.createElement("a");
  a.href = url; a.download = md ? "SKILL.md" : name + ".skill.json"; a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

const HELP: HelpTopic = { title: "Prompt skills",
  about: "Reviewed prompts that agents run with the Prompt Skills toolkit, so everyone uses the same tested prompt. A skill is private until "
    + "shared, and every save is a new version.",
  items: [
    { name: "Create skill", text: "Opens a new skill's page where you write its prompt and choose its answer. Needs permission to manage prompt skills." },
    { name: "From a template", text: "Lists ready-made skills by category; pick one with Use, give your copy a name and change it as you like." },
    { name: "Import", text: "Makes a skill from a file exported from another One CommandCenter (Export in a skill's menu), or from a SKILL.md file made by other AI tools." },
    { name: "Draft with AI…", text: "Describe the task in your own words; a model drafts the skill (prompt, inputs, answer). Nothing is saved until you check it and create it." },
    { name: "Guardrails", text: "Named rule sets skills follow on every run: blocked topics and words, masking, required sources, answer rules." },
    { name: "Overview", text: "The line above the list: model connections ready for you, this month's AI calls and cost; Details shows budgets, use by person and folder, and the data rules." },
    { name: "Show", text: "Every skill, only yours, only those shared with others, only templates, or only those whose last test failed." },
    { name: "Model", text: "A model name (set by an administrator in Model names, so the model behind it changes in one place) or a model connection." },
    { name: "Runs and Last test", text: "How many runs called the skill in the last 30 days, and the result of its tests the last time they ran." },
    { name: "Duplicate…, Export, Copy the name", text: "Make a copy under a new name; save the skill as a file; copy its code name for a Run Prompt Skill step." },
    { name: "Delete…", text: "Deletes the skill and all its versions after you confirm. Agents that run it will then fail." },
  ] };

const HELP_SKILL: HelpTopic = { title: "Prompt skill",
  about: "One skill: what the model is told and asked, what it answers, its tests and every saved version. Saving makes a new version.",
  items: [
    { name: "Display name and Code name", text: "People read the display name. Agents call the skill by its code name (letters, digits, _ and -), which cannot change once made." },
    { name: "Model", text: "A model name is the best choice: an administrator maps it to a connection, so switching models needs no change here. Or pick a connection, or leave it to the run." },
    { name: "Prompt and Instructions", text: "Write $name$ where a value the agent passes in goes. Instructions (system) are standing rules sent first." },
    { name: "Inputs", text: "Each value the agent passes in: its type, whether it is required, an example (shown in Try) and a description." },
    { name: "Answer", text: "Text or JSON. For JSON, list the fields: every Try, test and run checks the answer has them." },
    { name: "Knowledge base", text: "Ground the answers in a knowledge base's documents: the best passages are given to the model with the prompt." },
    { name: "Safety", text: "The longest answer, a time limit, personal data masked, the connections it may use, a monthly cost cap and the guardrails it follows." },
    { name: "Share with", text: "Everyone, or chosen roles, teams and people. Only their agents may run it." },
    { name: "Try", text: "Runs the skill as it is on the page, saved or not, once. The answer is not kept." },
    { name: "Tests", text: "Sample inputs with what the answer must contain, equal or match; an AI check lets a model mark it. Run them on two connections to compare." },
    { name: "Versions", text: "Open, compare and restore versions, and choose the live one agents get." },
    { name: "Use", text: "The agents that run it, their runs in 30 days and every model call with its tokens and cost." },
  ] };

export function Skills({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<PromptSkill[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState("");
  const [who, setWho] = useState("");
  const [at, setAt] = useState(1);
  const [size, setSize] = useRowsPerPage("skills", 50);
  const [page, setPage] = useState<null | { name: string | null; draft?: SkillDraft }>(null);
  const [assist, setAssist] = useState(false);   // B36
  const [rails, setRails] = useState(false);     // B19   // a skill's own page (name null: a new one), in place of the list
  const [templates, setTemplates] = useState(false);
  const [dup, setDup] = useState<PromptSkill | null>(null);
  const [ask, setAsk] = useState<PromptSkill | null>(null);   // a skill to delete, asked first
  const file = useRef<HTMLInputElement>(null);
  const can = (p: string) => user.permissions.includes(p);
  const load = useCallback(async () => { try { setList(await api.skills()); setError(null); } catch (e) { setError(message(e)); } }, [api]);
  useEffect(() => { load(); }, [load]);
  const shown = useMemo(() => (list ?? []).filter((s) => (!q.trim() || (s.name + " " + (s.display_name ?? "") + " " + (s.description ?? "")).toLowerCase().includes(q.trim().toLowerCase()))
    && (!who || (who === "mine" ? s.owner === user.username : who === "shared" ? s.shared || !!s.share?.length : who === "failing" ? !!s.last_test?.failed : !!s.template))), [list, q, who, user.username]);
  useEffect(() => setAt(1), [q, who]);
  const canChange = (s: PromptSkill) => can("skills.manage") && (s.owner === user.username || can("skills.all"));
  const copy = (s: PromptSkill) => (navigator.clipboard?.writeText(s.name) ?? Promise.reject(new Error("no clipboard")))
    .then(() => onNotice("Copied " + s.name + "."), () => setError("Copying is not allowed here: choose " + s.name + " on the Prompt Skills step."));
  const del = (s: PromptSkill) => api.deleteSkill(s.name).then(() => { onNotice("Deleted " + s.name + "."); setAsk(null); load(); }, (e) => setError(message(e)));
  const exp = (s: PromptSkill) => api.exportSkill(s.name).then((f) => download(s.name, f), (e) => setError(message(e)));
  const expMd = (s: PromptSkill) => api.exportSkillMd(s.name).then((f) => download(s.name, f.content, true), (e) => setError(message(e)));   // B37
  const imp = (f: File | undefined) => {
    if (!f) return;
    f.text().then((t) => /\.md$/i.test(f.name) || t.startsWith("---") ? api.importSkillMd(t) : api.importSkill(JSON.parse(t) as Record<string, unknown>)).then((r) => { onNotice("Imported " + r.name + " as version " + r.version + "."); load(); setPage({ name: r.name }); },
      (e) => setError(e instanceof SyntaxError ? "The file " + f.name + " is not a skill export (not JSON)." : message(e)));
    if (file.current) file.current.value = "";
  };
  const rowMenu = (s: PromptSkill) => [{ key: "open", label: "Open", onSelect: () => setPage({ name: s.name }) },
    ...(can("skills.manage") ? [{ key: "dup", label: "Duplicate…", onSelect: () => setDup(s) }] : []),
    { key: "export", label: "Export", onSelect: () => { exp(s); } },
    { key: "export-md", label: "Export as SKILL.md", onSelect: () => { expMd(s); } },
    { key: "copy", label: "Copy the name", onSelect: () => { copy(s); } },
    ...(canChange(s) ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setAsk(s) }] : [])];

  if (page) return (
    <section className="st-page cc-home cc-explorer" aria-label="Prompt skill">
      <SkillPage key={page.name ?? "new"} api={api} name={page.name} draft={page.draft} user={user} onClose={() => { setPage(null); load(); }}
        onSaved={(t, name) => { onNotice(t); load(); setPage({ name }); }} onDeleted={(t) => { onNotice(t); setPage(null); load(); }}
        onDuplicate={(s) => setDup(s)} onExport={(s) => exp(s)} onExportMd={(s) => expMd(s)} />
      {dup && <DuplicateDialog api={api} s={dup} onClose={() => setDup(null)} onMade={(n) => { onNotice("Made " + n + "."); setDup(null); load(); setPage({ name: n }); }} />}
    </section>
  );
  const cols = 8;
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-sk-title">
      <header className="cc-list-head">
        <PageTitle id="cc-sk-title" name="Prompt skills" />
        <HelpButton topic={HELP} /><PageIntro k="page:skills" />
        {list && <span className="cc-list-count">{list.length} skill{list.length === 1 ? "" : "s"}</span>}
        <span className="ov-fill" />
        {can("skills.manage") && <>
          <input ref={file} type="file" accept=".json,.md,application/json,text/markdown" hidden aria-label="Skill file to import" onChange={(e) => imp(e.target.files?.[0])} />
          <Button kind="secondary" onClick={() => file.current?.click()}>Import</Button>
          <Button kind="secondary" onClick={() => setRails(true)}>Guardrails</Button>
          <Button kind="secondary" onClick={() => setTemplates(true)}>From a template</Button>
          <Button kind="secondary" onClick={() => setAssist(true)}>Draft with AI…</Button>
          <Button kind="primary" onClick={() => setPage({ name: null })}>Create skill</Button></>}
      </header><PageTabs />
      <AiOverviewStrip api={api} />
      {assist && <SkillAssistantDialog api={api} onClose={() => setAssist(false)} onDraft={(d) => { setAssist(false); setPage({ name: null, draft: d }); }} />}
      {rails && <GuardrailsDialog api={api} manage={can("ai_guardrails.manage")} onClose={() => setRails(false)} />}
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
      <div className="cc-list-filters" role="group" aria-label="Filters">
        <span className="cc-list-search"><TextInput type="search" aria-label="Search skills" placeholder="Search skills" value={q} onChange={(e) => setQ(e.target.value)} /></span>
        <span className="cc-chip"><Select aria-label="Show" value={who} onChange={(e) => setWho(e.target.value)} options={[{ value: "", label: "Every skill" }, { value: "mine", label: "Mine" },
          { value: "shared", label: "Shared" }, { value: "template", label: "Templates" }, { value: "failing", label: "Last test failed" }]} /></span>
      </div>
      <div className="cc-list-right" role="toolbar" aria-label="List tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {ask && <AskDelete name={ask.name} onYes={() => del(ask)} onNo={() => setAsk(null)} />}
        <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Skills list">
          <thead><tr><th scope="col">Skill</th><th scope="col">Model</th><th scope="col">Shared with</th><th scope="col">Version</th><th scope="col">Runs (30 days)</th>
            <th scope="col">Last test</th><th scope="col">Last modified</th><th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>
            {pageRows(shown, at, size).map((s) => (
              <tr key={s.name} onClick={rowClick(() => setPage({ name: s.name }))}>
                <td className="cc-clip" title={s.description || undefined}><span className="cc-ai-name">{s.display_name || s.name}</span>
                  {s.display_name && <span className="cc-none cc-ai-code">{s.name}</span>}{s.template && <span className="cc-tag">template</span>}
                  {s.description && <div className="cc-none cc-clip">{s.description}</div>}</td>
                <td className="cc-clip">{modelWords(s)}</td>
                <td className="cc-clip">{shareWords(s)}</td>
                <td>v{s.version}{s.live_version && s.live_version !== s.version ? " (live v" + s.live_version + ")" : ""}</td>
                <td>{s.runs_30d ?? 0}{s.agents_30d ? <span className="cc-none"> · {s.agents_30d} agent{s.agents_30d === 1 ? "" : "s"}</span> : null}</td>
                <td>{s.last_test ? <span className={"cc-pill is-" + (s.last_test.failed ? "failed" : "active")}><span className="cc-pill-dot" />{testWords(s.last_test)}</span> : <span className="cc-none">Not tested</span>}</td>
                <td>{when(s.updated)}{s.updated_by ? " by " + s.updated_by : ""}</td>
                <td className="cc-list-menu"><RowMenu label={"Actions for " + s.name} items={rowMenu(s)} /></td>
              </tr>
            ))}
            {list && !shown.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{list.length ? "No skills match." : "No prompt skills yet. Start from a template."}</td></tr>}
            {!list && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
        {list && <div className="cc-list-pager"><Pager total={shown.length} page={at} size={size} onPage={setAt} onSize={(n) => { setSize(n); setAt(1); }} /></div>}</div>
      {templates && <Templates api={api} onClose={() => setTemplates(false)} onMade={(n) => { onNotice("Made " + n + " from a template."); setTemplates(false); load(); setPage({ name: n }); }} />}
      {dup && <DuplicateDialog api={api} s={dup} onClose={() => setDup(null)} onMade={(n) => { onNotice("Made " + n + "."); setDup(null); load(); setPage({ name: n }); }} />}
    </section>
  );
}

/** B13: a copy of a skill under a new name, private to the person making it. */
function DuplicateDialog({ api, s, onClose, onMade }: { api: CrApi; s: PromptSkill; onClose: () => void; onMade: (name: string) => void }) {
  const [name, setName] = useState(s.name + "_copy");
  const [error, setError] = useState<string | null>(null);
  return <Dialog open title={"Duplicate " + (s.display_name || s.name)} onClose={onClose} footer={<>
    <Button kind="plain" onClick={onClose}>Cancel</Button>
    <Button kind="primary" disabled={!SKILL_NAME.test(name.trim())} onClick={() => api.duplicateSkill(s.name, name.trim()).then((r) => onMade(r.name), (e) => setError(message(e)))}>Duplicate</Button></>}>
    {error && <p className="st-alert" role="alert">{error}</p>}
    <Field label="Code name of the copy" hint={SKILL_NAME_RULE}>{(id) => <TextInput id={id} value={name} maxLength={120} aria-invalid={!!nameProblem(name)} onChange={(e) => setName(e.target.value)} />}</Field>
    {nameProblem(name) && <p className="ui-inputs-error" role="alert">{nameProblem(name)}</p>}
    <p className="cc-none">The copy starts at version 1 with the newest version's prompt and its tests, private to you.</p>
  </Dialog>;
}

type Meta = { name: string; display: string; description: string; shared: boolean; share: string; template: boolean; comment: string; temperature: string };
const EMPTY: SkillDefinition = { prompt: "", output: "text", temperature: 0.2, inputs: [] };

/** A skill's own page: Prompt, Try, Tests, Versions and Use. */
function SkillPage({ api, name, draft, user, onClose, onSaved, onDeleted, onDuplicate, onExport, onExportMd }: { api: CrApi; name: string | null; draft?: SkillDraft; user: CrUser; onClose: () => void;
  onSaved: (t: string, name: string) => void; onDeleted: (t: string) => void; onDuplicate: (s: PromptSkill) => void; onExport: (s: PromptSkill) => void; onExportMd: (s: PromptSkill) => void }) {
  const [s, setS] = useState<SkillFull | null>(null);
  const [tab, setTab] = useState<"prompt" | "try" | "tests" | "versions" | "use">("prompt");
  const [loads, setLoads] = useState(0);   // RU-077: read again after Save, so the header shows the new version, sharing and versions
  const [d, setD] = useState<SkillDefinition>(draft?.draft.definition ?? EMPTY);
  const [m, setM] = useState<Meta>({ name: "", display: draft?.draft.display_name ?? "", description: draft?.draft.description ?? "", shared: false, share: "", template: false,
    comment: draft ? "Drafted with AI" : "", temperature: String(draft?.draft.definition.temperature ?? 0.2) });
  const [improve, setImprove] = useState(false);   // B36
  const [saved, setSaved] = useState("");
  const [draftRun, setDraftRun] = useState<{ id: string; def: string } | null>(null);
  const [c, setC] = useState<TryChoices | null>(null);
  const [kbs, setKbs] = useState<KnowledgeBase[] | null>(null);
  const [rails, setRails] = useState<Guardrails[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [asking, setAsking] = useState(false);
  const [note, setNote] = useState<string | null>(draft ? "Drafted with AI" + (draft.notes ? ": " + draft.notes : ".") + " Check it, try it, then create it." : null);
  const who = useCallback(() => principalDirectory(api), [api]);
  useEffect(() => {
    api.tryConnections().then(setC, () => setC({ connections: [], default: "" }));
    api.knowledgeBases().then(setKbs, () => setKbs([]));
    api.guardrailSets().then(setRails, () => setRails([]));
  }, [api]);
  useEffect(() => {
    if (!name) return;
    api.skill(name).then((x) => { setS(x); setD(x.definition);
      const mm = { name: x.name, display: x.display_name ?? "", description: x.description ?? "", shared: x.shared, share: (x.share ?? []).join(", "), template: !!x.template, comment: "",
        temperature: String(x.definition.temperature ?? 0.2) };
      setM(mm); setSaved(JSON.stringify([x.definition, mm])); },
    (e) => setError(message(e)));
  }, [api, name, loads]);
  const close = <CloseView onClick={onClose} to="the skills" />;
  if (name && !s) return <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label="Prompt skill"><div className="cc-agent-head"><h1>{name}</h1><span className="ov-fill" />{close}</div>
    {error ? <p className="st-alert" role="alert">{error}</p> : <p className="cc-none cc-agent-pad" role="status">Loading…</p>}</div>;
  const can = (p: string) => user.permissions.includes(p);
  const editable = s ? !!s.may_change : can("skills.manage");
  const setMeta = (k: keyof Meta) => (e: { target: { value: string } }) => setM({ ...m, [k]: e.target.value });
  const uses = found(d.prompt);
  /** The definition as it will be saved: temperature from its field, the prompt's $names$ added to the inputs, empty parts left out. */
  const definition = (): SkillDefinition => {
    const inputs = d.inputs.filter((i) => i.name.trim());
    for (const n of uses) if (!inputs.some((i) => i.name === n)) inputs.push({ name: n, type: "text" });
    const out: SkillDefinition = { ...d, inputs, temperature: Number(m.temperature || 0) };
    if (!out.system?.trim()) delete out.system;
    if (out.output !== "json" || !out.outputs?.filter((f) => f.name.trim()).length) delete out.outputs;
    else out.outputs = out.outputs.filter((f) => f.name.trim());
    return out;
  };
  const def = definition();
  const edited = JSON.stringify([d, m]) !== saved;
  const code = (s?.name ?? (m.name.trim() || codeName(m.display))).trim();
  const save = () => {
    const share = principalTokens(m.share);
    api.saveSkill(code, { description: m.description, definition: def, shared: m.shared, template: m.template, comment: m.comment || null, display_name: m.display.trim(), share,
      test_run: draftRun && draftRun.def === JSON.stringify(def) ? draftRun.id : null })
      .then((r) => { setError(null); onSaved("Saved " + r.name + " v" + r.version + ".", r.name); if (s) setLoads((n) => n + 1); }, (e) => setError(message(e)));
  };
  const remove = () => { setAsking(false); api.deleteSkill(s!.name).then(() => onDeleted("Deleted " + s!.name + "."), (e) => setError(message(e))); };
  const changed = (t: string) => { setError(null); setLoads((n) => n + 1); setNote(t); };
  const live = s ? s.live ?? s.version : null;
  const tabs: [typeof tab, string][] = [["prompt", "Prompt"], ...(editable ? [["try", "Try"] as [typeof tab, string]] : []),
    ...(s ? [["tests", "Tests"], ["versions", "Versions (" + (s.versions?.length ?? 1) + ")"], ["use", "Use"]] as [typeof tab, string][] : [])];
  return (
    <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={s ? s.name + " (v" + s.version + ")" : "Create prompt skill"}>
      <div className="cc-agent-head">
        <span className="cc-crumbs-path"><button type="button" className="cc-link" onClick={onClose}>Prompt skills</button> ›</span>
        <h1>{s ? s.display_name || s.name : "Create skill"}</h1>
        <HelpButton topic={HELP_SKILL} /><HelpLinks k="page:skills" />
        {s && <><span className="cc-none">v{s.version}{live !== s.version ? " · live v" + live : ""}</span>
          <span className={"cc-pill is-" + (s.shared || s.share?.length ? "active" : "disabled")}><span className="cc-pill-dot" />{s.shared ? "Shared with everyone" : s.share?.length ? "Shared" : "Private"}</span>
          <span className="cc-none">{s.owner === user.username ? "Yours" : "Owned by " + s.owner}{!editable ? " · read only" : ""}{edited && editable ? " · not saved" : ""}</span></>}
        <span className="ov-fill" />
        {editable && <Button kind="secondary" onClick={() => setImprove(true)}>{s || d.prompt.trim() ? "Improve with AI…" : "Draft with AI…"}</Button>}
        {editable && <Button kind="primary" disabled={!SKILL_NAME.test(code) || !d.prompt.trim() || (!!s && !edited)} onClick={save}>{s ? "Save as a new version" : "Create skill"}</Button>}
        {s && <RowMenu label={"More for " + s.name} items={[
          ...(can("skills.manage") ? [{ key: "dup", label: "Duplicate…", onSelect: () => onDuplicate(s) }] : []),
          { key: "export", label: "Export", onSelect: () => onExport(s) },
          { key: "export-md", label: "Export as SKILL.md", onSelect: () => onExportMd(s) },
          ...(editable ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setAsking(true) }] : [])]} />}
        {close}
      </div>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {note && <p className="cc-ai-note" role="status">{note}</p>}
      {asking && s && <AskDelete name={s.name} onYes={remove} onNo={() => setAsking(false)} />}
      {improve && <SkillAssistantDialog api={api} current={s || d.prompt.trim() ? def : undefined} onClose={() => setImprove(false)} onDraft={(x) => {
        setImprove(false); setD(x.draft.definition); setTab("prompt");
        setM({ ...m, display: m.display || x.draft.display_name, description: m.description || x.draft.description, temperature: String(x.draft.definition.temperature ?? m.temperature),
          comment: m.comment || "Improved with AI" });
        setNote((s ? "Suggested changes" : "Drafted with AI") + (x.notes ? ": " + x.notes : ".") + " Nothing is saved yet: check it and try it."); }} />}
      <div className="ov-tabs cc-list-tabs cc-agent-tabs" role="tablist" aria-label="About this skill">
        {tabs.map(([k, l]) => <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{l}</button>)}
      </div>
      {tab === "prompt" && <div className="cc-agent-tab">
        <div className="cc-grid3">
          <Field label="Display name" hint="What people read">{(id) => <TextInput id={id} value={m.display} disabled={!editable} maxLength={120} placeholder="Route support e-mails"
            onChange={setMeta("display")} />}</Field>
          <div><Field label="Code name" hint={s ? "Agents call the skill by this name" : SKILL_NAME_RULE}>{(id) => <TextInput id={id} value={s ? s.name : m.name} disabled={!!s}
            placeholder={codeName(m.display) || "route_support_emails"} maxLength={120} aria-invalid={!!nameProblem(m.name)} onChange={setMeta("name")} />}</Field>
            {!s && nameProblem(m.name) && <p className="ui-inputs-error" role="alert">{nameProblem(m.name)}</p>}</div>
          <Field label="Model">{(id) => <ModelPicker id={id} c={c} d={d} onChange={setD} disabled={!editable} />}</Field>
        </div>
        {c?.may_manage && !c.tasks?.length && <p className="cc-none">Tip: add model names in <a href="#/aliases">Model names</a>, so skills ask for a name (such as careful-extract) and the model behind it changes in one place.</p>}
        <Field label="Description">{(id) => <TextInput id={id} value={m.description} disabled={!editable} maxLength={500} onChange={setMeta("description")} />}</Field>
        <Field label="Instructions for the model (system)">{(id) => <TextArea id={id} rows={3} value={d.system ?? ""} disabled={!editable} onChange={(e) => setD({ ...d, system: e.target.value })} />}</Field>
        <Field label="Prompt (write $name$ for each value the agent passes in)">{(id) => <TextArea id={id} rows={6} value={d.prompt} disabled={!editable} onChange={(e) => setD({ ...d, prompt: e.target.value })} />}</Field>
        <h3 className="cc-log-title">Inputs</h3>
        <InputsTable inputs={d.inputs ?? []} used={uses} disabled={!editable} onChange={(inputs) => setD({ ...d, inputs })} />
        <h3 className="cc-log-title">Answer</h3>
        <div className="cc-grid3">
          <Field label="Answer">{(id) => <Select id={id} value={d.output} disabled={!editable} onChange={(e) => setD({ ...d, output: e.target.value as "text" | "json" })}
            options={[{ value: "text", label: "Text" }, { value: "json", label: "JSON" }]} />}</Field>
          <Field label="Temperature (0 = steady, 2 = varied)">{(id) => <TextInput id={id} type="number" step="0.1" min={0} max={2} value={m.temperature} disabled={!editable} onChange={setMeta("temperature")} />}</Field>
        </div>
        {d.output === "json" && <OutputsTable fields={d.outputs ?? []} disabled={!editable} onChange={(outputs) => setD({ ...d, outputs })} />}
        <h3 className="cc-log-title">Ground answers in documents</h3>
        <div className="cc-grid3">
          <Field label="Knowledge base">{(id) => <KnowledgePicker id={id} kbs={kbs} d={d} onChange={setD} disabled={!editable} />}</Field>
          <Field label="Passages given to the model">{(id) => <TextInput id={id} type="number" min={1} max={20} value={d.knowledge?.top_k ?? 4} disabled={!editable || !d.knowledge}
            onChange={(e) => d.knowledge && setD({ ...d, knowledge: { ...d.knowledge, top_k: Math.min(20, Math.max(1, Number(e.target.value) || 4)) } })} />}</Field>
          {d.knowledge && <Field label="Search for (empty: the prompt; $name$ allowed)">{(id) => <TextInput id={id} value={d.knowledge?.query ?? ""} disabled={!editable}
            onChange={(e) => { const k = { ...d.knowledge! }; if (e.target.value) k.query = e.target.value; else delete k.query; setD({ ...d, knowledge: k }); }} />}</Field>}
        </div>
        <details className="cc-ai-section" open={!!(d.guardrail || d.max_tokens || d.monthly_cost_cap || d.allowed_connections?.length || d.mask_pii === false)}>
          <summary>Safety and guardrails</summary>
          <SafetyFields d={d} onChange={setD} c={c} guardrails={rails} disabled={!editable} />
        </details>
        <h3 className="cc-log-title">Who may use it</h3>
        <label className="st-check-line"><input type="checkbox" checked={m.shared} disabled={!editable} onChange={(e) => setM({ ...m, shared: e.target.checked })} /> Everyone: every agent may use it</label>
        {!m.shared && <Field label="Share with" hint="Roles, teams and people whose agents may run it; nobody chosen keeps it yours">{(id) =>
          <PrincipalPicker id={id} label="Share with" source={who} value={m.share} disabled={!editable} onChange={(x) => setM({ ...m, share: x })} />}</Field>}
        {can("skills.all") && <label className="st-check-line"><input type="checkbox" checked={m.template} onChange={(e) => setM({ ...m, template: e.target.checked })} /> Template: offered as a starting point</label>}
        {editable && <Field label="What changed (optional)">{(id) => <TextInput id={id} value={m.comment} onChange={setMeta("comment")} />}</Field>}
      </div>}
      {tab === "try" && <SkillTry api={api} name={s?.name ?? null} definition={def} edited={edited} />}
      {tab === "tests" && s && <SkillTests api={api} name={s.name} definition={def} editable={editable} onDraftRun={(id) => setDraftRun(id ? { id, def: JSON.stringify(def) } : null)} />}
      {tab === "versions" && s && <SkillVersions api={api} s={s} editable={editable} onChanged={changed} onError={setError} />}
      {tab === "use" && s && <SkillUseTab api={api} name={s.name} />}
    </div>
  );
}

/** The template gallery (B18): built-in templates and the organisation's, by category. */
function Templates({ api, onClose, onMade }: { api: CrApi; onClose: () => void; onMade: (name: string) => void }) {
  const [list, setList] = useState<SkillTemplate[] | null>(null);
  const [pick, setPick] = useState<string | null>(null);
  const [name, setName] = useState("");
  const [cat, setCat] = useState("");
  const [q, setQ] = useState("");
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.skillTemplates().then(setList, (e) => setError(message(e))); }, [api]);
  const cats = [...new Set((list ?? []).map((t) => t.category || "Other"))].sort();
  const shown = (list ?? []).filter((t) => (!cat || (t.category || "Other") === cat) && (!q.trim() || (templateTitle(t) + " " + (t.description ?? "")).toLowerCase().includes(q.trim().toLowerCase())));
  return (
    <Dialog open title="Start from a template" width={760} onClose={onClose} footer={pick ? <>
      <Button kind="plain" onClick={() => setPick(null)}>Back</Button>
      <Button kind="primary" disabled={!SKILL_NAME.test(name.trim())} onClick={() => api.skillFromTemplate(pick, name.trim()).then((s) => onMade(s.name), (e) => setError(message(e)))}>Make my skill</Button></> : null}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {pick ? <div>
          <p className="cc-none">From the template {templateTitle(list?.find((t) => t.name === pick) ?? { name: pick })}.</p>
          <Field label="Code name of your new skill" hint={SKILL_NAME_RULE}>{(id) => <TextInput id={id} value={name} maxLength={120} aria-invalid={!!nameProblem(name)}
            onChange={(e) => setName(e.target.value)} />}</Field>
          {nameProblem(name) && <p className="ui-inputs-error" role="alert">{nameProblem(name)}</p>}</div>
        : <>
          <div className="cc-inline">
            <TextInput type="search" aria-label="Search templates" placeholder="Search templates" value={q} onChange={(e) => setQ(e.target.value)} />
            <Select aria-label="Category" value={cat} onChange={(e) => setCat(e.target.value)} options={[{ value: "", label: "Every category" }, ...cats.map((x) => ({ value: x, label: x }))]} />
          </div>
          <table className="st-table" aria-label="Templates"><tbody>
          {shown.map((t) => <tr key={t.name}><td><strong>{templateTitle(t)}</strong><div className="cc-none">{t.category || "Other"}</div></td><td>{t.description ?? ""}</td>
            <td><Button kind="secondary" onClick={() => { setPick(t.name); setName(t.name.replace(/^template_/, "")); }}>Use</Button></td></tr>)}
          {list && !shown.length && <tr><td className="st-muted">{list.length ? "No templates match." : "No templates yet."}</td></tr>}
        </tbody></table></>}
    </Dialog>
  );
}
