import "./consoleApi";
import { useCallback, useEffect, useMemo, useState } from "react";
import type { CodePolicy, CrApi, CrUser, ModelConnection, RepoFolder } from "../../api/cr";
import type { Policy, PolicyVersion } from "./consoleApi";
import { Button, ChoiceFilter, DateRange, HelpButton, Menu, Select, choiceText, choicesOf, choiceHas, TextArea, TextInput, rangeParams, useListState, type DateRangeValue, type HelpTopic, PageError } from "../../components";
import { RefreshButton, RowMenu, rowClick, CloseView } from "../../console/ListParts";
import { CodeRules, codeReportCsv, ruleText, rulesToSave } from "../../console/RepoTools";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import { listDay, listTime } from "../../components/time";
import { takeFocus } from "../../components/takeFocus";

/**
 * Manage > Policies (item 5, drawn on the design canvas and approved 1 Nov 2026): named policies given
 * to folders. A folder uses its own policy of a kind, or the nearest folder's above it; one of each kind per folder.
 * Code analysis policies hold the rules agents are checked against at check-in, and whether errors stop it; folders with
 * none use Default code analysis (the policy that was a dialog under Automation). Seeing needs repo.view; changing,
 * settings.manage. A policy opens as its own page (Rules, Folders); deleting asks first in a bar.
 * Step 2 (1 Nov 2026): AI guardrails policies, sent with every run of an agent in their folders: personal data always
 * masked, only the model connections ticked, and answers checked for harmful content (logged, or the step stopped).
 */
type Toxicity = { action: "off" | "log" | "block"; level: "low" | "medium" | "high"; terms: string[] };
/** Phase 4.7 (Q11): a tool-call rule; the first that matches a tool decides, no match allows it. */
type ToolRule = { tool: string; action: "allow" | "log" | "block" | "ask" };
type Guardrails = { mask: boolean; mask_kinds?: string[]; models: string[]; content: "off" | "log" | "block"; toxicity?: Toxicity;
  injection?: "off" | "log" | "block"; tool_rules?: ToolRule[]; approvers?: string; data_regions?: string[] };
const TOOL_ACTIONS: Record<ToolRule["action"], string> = { allow: "Allow", log: "Allow and log", ask: "Ask a person first", block: "Block (the step stops)" };
const TOXICITY_LEVELS: Record<Toxicity["level"], string> = { high: "High: threats, self-harm and hate", medium: "Medium: also insults and explicit content", low: "Low: also swearing" };
/** The kinds of personal data a policy can mask (LlmClient.MASK_KINDS). */
const MASK_KINDS: [string, string][] = [["names", "Names and places (with a Presidio analyzer set on the model connection)"], ["contacts", "E-mail addresses and phone numbers"],
  ["payment", "Card numbers and bank accounts (IBAN)"], ["government", "Government ids (social security numbers)"], ["network", "IP addresses"]];
const ENTITY: Record<string, string> = { EMAIL: "E-mail addresses", PHONE: "Phone numbers", CREDIT_CARD: "Card numbers", IBAN: "Bank accounts (IBAN)", US_SSN: "Social security numbers",
  IP_ADDRESS: "IP addresses", PERSON: "Names", LOCATION: "Places" };
const CONTENT: Record<string, string> = { off: "Off", log: "Log only", block: "Block" };
const KINDS: Record<string, string> = { code: "Code analysis", ai: "AI guardrails" };

const HELP: HelpTopic = {
  title: "Policies",
  about: "Rules agents follow, set once and given to folders. A folder uses its own policy, or the nearest folder's above it; one policy of each kind per folder.",
  items: [
    { name: "Default code analysis", text: "The rules for every folder without its own code analysis policy. It cannot be deleted; change its rules to change the default." },
    { name: "Create policy", text: "Makes a code analysis policy (its rules, whether errors stop check-in) or AI guardrails (masking, models allowed, content check), and the folders it applies to." },
    { name: "AI guardrails", text: "Apply to every AI step of the agents in their folders when they run: personal data masked, only the models ticked, answers checked for harmful content." },
    { name: "Folders it applies to", text: "Agents in these folders and in the folders below them follow the policy." },
    { name: "What it does", text: "How many rules are on, and whether errors stop check-in." },
    { name: "Kind", text: "Shows only one kind of policy." },
    { name: "Report (CSV)", text: "Every agent checked against its folder's policy, one line per finding." },
    { name: "Delete…", text: "In a row's ⋯ menu, after asking: the folders then follow the nearest policy above them, or the default." },
    { name: "Missing folders", text: "A policy names a folder that is no longer in the repository: it applies to nothing there. Renaming or moving a folder keeps its policies." },
  ] };
const HELP_POLICY: HelpTopic = {
  title: "Policy",
  about: "One policy: what it checks and where it applies.",
  items: [
    { name: "Rules", text: "Each rule used or not, an error or a warning, and its setting (for example the most steps an agent may have)." },
    { name: "Refuse check-ins that have errors", text: "An agent with a finding marked Error cannot be checked in to these folders; warnings are only shown." },
    { name: "Mask personal data", text: "AI guardrails: contact details, ID, account and card numbers are replaced before they reach a model, and put back in the answer. AI steps cannot switch it off." },
    { name: "Models agents may use", text: "AI guardrails: only the model connections ticked; a step asking for another, or with a model typed on it, stops with a clear message. None ticked: any model." },
    { name: "Content check", text: "AI guardrails: Log only notes a harmful answer in the run log; Block stops the step. It uses the model provider's moderation service (OpenAI and Azure OpenAI)." },
    { name: "Prompt injection", text: "AI guardrails: checks what reaches an AI agent (its goal and instructions, outside tools' descriptions, every tool result) for text that tries to take it over. Log only notes it in the run; Block stops the step. It runs on the runner, without any outside service." },
    { name: "Tool rules", text: "AI guardrails: what an AI agent may do with each tool: allow, allow and log, ask a person first, or block. The first rule that matches a tool decides; a tool no rule matches is allowed." },
    { name: "Approvers", text: "AI guardrails: who is asked when a tool rule says Ask a person first, or a tool needs approval, and the AI agent step names nobody (user:NAME or role:NAME)." },
    { name: "Allowed data regions", text: "AI guardrails: the data regions (where the provider keeps the data, set on each model connection) the folder's AI steps may use. "
      + "A connection outside them, or with no data region, goes to its fallback in an allowed region, or the step stops. None ticked: any data region." },
    { name: "Folders", text: "Add the folders the policy applies to; sub-folders follow it too. A folder can have one policy of each kind." },
    { name: "Save changes", text: "Saves the policy. It is used from the next check-in or analysis; every change is recorded in the Audit trail. If someone else saved it since you opened it, nothing is overwritten: open it again." },
    { name: "Versions", text: "Every saved state of the policy, who saved it and why (a folder moved, a restore). Restore saves an earlier version as the newest; folders that no longer exist are left out." },
  ] };

const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const when = listDay;
const summary = (p: Policy) => {
  if (p.kind === "ai") {
    const g = p.rules as unknown as Guardrails;
    return [g.mask ? (g.mask_kinds && g.mask_kinds.length < MASK_KINDS.length ? "masks " + g.mask_kinds.length + " kinds of personal data" : "masks personal data") : "no masking", g.models?.length ? g.models.length + " model" + (g.models.length === 1 ? "" : "s") + " allowed" : "any model",
      g.content === "block" ? "blocks harmful answers" : g.content === "log" ? "logs harmful answers" : "no content check",
      ...(g.injection === "block" ? ["blocks prompt injection"] : g.injection === "log" ? ["logs prompt injection"] : []),
      ...(g.tool_rules?.length ? [g.tool_rules.length + " tool rule" + (g.tool_rules.length === 1 ? "" : "s")] : []),
      ...(g.data_regions?.length ? ["data in " + g.data_regions.join(", ")] : [])].join(" · ");
  }
  const on = Object.values(p.rules.rules ?? {}).filter((r) => r.enabled).length, all = Object.keys(p.rules.rules ?? {}).length;
  return on + " of " + all + " rules on · " + (p.rules.enforce_at_checkin ? "errors stop check-in" : "findings shown only");
};

export function Policies({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<Policy[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  // the search and Kind filter live in the address (Manage review PO3), so Back, reload and shared links keep them
  const filters = useListState({ page: "policies", keys: ["q", "kind"], text: ["q"] });
  const q = filters.values.q ?? "", kind = filters.values.kind ?? "";
  const [open, setOpen] = useState<Policy | "code" | "ai" | null>(null);
  const [asking, setAsking] = useState<Policy | null>(null);
  const edit = user.permissions.includes("settings.manage");
  const load = useCallback(() => { api.policies().then((l) => { setList(l); setError(null); }, (e) => setError(message(e))); }, [api]);
  useEffect(() => { load(); }, [load]);
  const text = q.trim().toLowerCase();
  const shown = (list ?? []).filter((p) => choiceHas(kind, p.kind) && (!text || (p.name + " " + p.folders.join(" ")).toLowerCase().includes(text)));
  const remove = async (p: Policy) => {
    setAsking(null);
    try { await api.deletePolicy(p.id); onNotice("Deleted the policy " + p.name + "."); load(); } catch (e) { setError(message(e)); }
  };
  const menu = (p: Policy) => [{ key: "open", label: "Open", onSelect: () => setOpen(p) },
    ...(edit && !p.built_in ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setAsking(p) }] : [])];
  if (open) return <PolicyPage api={api} policy={typeof open === "string" ? null : open} kind={typeof open === "string" ? open : open.kind} edit={edit}
    taken={(list ?? []).filter((p) => typeof open === "string" || p.id !== open.id)}
    onClose={() => { setOpen(null); load(); }} onSaved={(t) => { onNotice(t); setOpen(null); load(); }} onDelete={(p) => { setOpen(null); setAsking(p); }} />;
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-policies-title">
      <header className="cc-list-head">
        <PageTitle id="cc-policies-title" name="Policies" />
        <HelpButton topic={HELP} /><PageIntro k="page:policies" />
        {list && <span className="cc-list-count">{list.length} polic{list.length === 1 ? "y" : "ies"} · rules agents follow, given to folders</span>}
        <span className="ov-fill" />
        {edit && <Menu label="Create policy" title="Create policy" trigger={<Button kind="primary">Create policy ▾</Button>}
          items={[{ key: "code", label: "Code analysis policy", description: "Rules agents are checked against at check-in", onSelect: () => setOpen("code") },
            { key: "ai", label: "AI guardrails policy", description: "Masking, models allowed and content check for AI steps", onSelect: () => setOpen("ai") }]} />}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search policies" placeholder="Search policies" value={q} onChange={(e) => filters.set({ q: e.target.value })} /></span>
          <ChoiceFilter label="Kind" value={choicesOf(kind)} onChange={(v) => filters.set({ kind: choiceText(v) })} options={Object.entries(KINDS).map(([value, label]) => ({ value, label }))} />
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Policies list tools">
          <Button kind="plain" onClick={() => codeReportCsv(api).catch((e) => setError(message(e)))}>Report (CSV)</Button>
          <RefreshButton onClick={load} />
        </div>
      </div>
      <div className="cc-list-panel">
        {asking && <div className="cc-list-bulk" role="alert"><span>Delete the policy {asking.name}? {asking.folders.length ? "Its folders then follow the nearest policy above them, or the default." : ""}</span>
          <Button kind="danger" onClick={() => remove(asking)}>Delete</Button><Button kind="plain" onClick={() => setAsking(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Policies list">
            <thead><tr><th scope="col">Name</th><th scope="col">Kind</th><th scope="col">Folders it applies to</th><th scope="col">What it does</th><th scope="col">Last modified</th>
              <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {shown.map((p) => <tr key={p.id} onClick={rowClick(() => setOpen(p))}>
                <td><strong>{p.name}</strong></td>
                <td><span className={"cc-pill is-" + (p.kind === "code" ? "active" : "pending")}>{KINDS[p.kind]}</span></td>
                <td>{p.built_in ? <span className="cc-none">Every folder without its own</span> : p.folders.length ? p.folders.map((f) => <span key={f} className="cc-tag">{f}</span>) : <span className="cc-none">None yet</span>}
                  {!!p.missing_folders?.length && <span className="cc-pill is-failed" title={"No longer in the repository: " + p.missing_folders.join(", ")}>{p.missing_folders.length} missing</span>}</td>
                <td>{summary(p)}</td>
                <td>{when(p.updated)}{p.updated_by ? ", " + p.updated_by : ""}</td>
                <td className="cc-list-menu"><RowMenu label={"Actions for " + p.name} items={menu(p)} /></td>
              </tr>)}
              {list && !shown.length && <tr className="is-static"><td colSpan={6} className="cc-none">No policies match.</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={6} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
      </div>
      <p className="cc-list-hint">A folder uses its own policy, or the nearest folder's above it. Folders with no code analysis policy use Default code analysis; with no AI guardrails, AI steps keep their own settings.</p>
    </section>
  );
}

/** A policy's own page: Rules (and its name), Folders; the default policy keeps its name and covers every other folder. */
function PolicyPage({ api, policy, kind, edit, taken, onClose, onSaved, onDelete }:
  { api: CrApi; policy: Policy | null; kind: "code" | "ai"; edit: boolean; taken: Policy[]; onClose: () => void; onSaved: (t: string) => void; onDelete: (p: Policy) => void }) {
  const [tab, setTab] = useState<"rules" | "folders" | "stopped" | "versions">("rules");
  const [name, setName] = useState(policy?.name ?? "");
  const [description, setDescription] = useState(policy?.description ?? "");
  const [folders, setFolders] = useState<string[]>(policy?.folders ?? []);
  const [pol, setPol] = useState<CodePolicy | null>(policy && kind === "code" ? policy.rules : null);
  const [guard, setGuard] = useState<Guardrails>(policy && kind === "ai" ? policy.rules as unknown as Guardrails : { mask: true, models: [], content: "off" });
  const [models, setModels] = useState<ModelConnection[]>([]);
  const [text, setText] = useState<Record<string, string>>(policy && kind === "code" ? ruleText(policy.rules) : {});
  const [repoFolders, setRepoFolders] = useState<RepoFolder[]>([]);
  const [adding, setAdding] = useState("");
  const [error, setError] = useState<string | null>(null);
  const builtIn = !!policy?.built_in;
  // a new code analysis policy starts from the default rules; AI guardrails list the model connections to choose from
  useEffect(() => { if (!policy && kind === "code") api.codePolicy().then((p) => { setPol(p); setText(ruleText(p)); }, (e) => setError(message(e))); }, [api, policy, kind]);
  useEffect(() => { if (kind === "ai") api.modelConnections().then(setModels, () => setModels([])); }, [api, kind]);
  useEffect(() => { api.repoFolders().then(setRepoFolders, () => setRepoFolders([])); }, [api]);
  // a folder that already has a policy of this kind is not offered
  const used = useMemo(() => new Set(taken.filter((p) => p.kind === kind).flatMap((p) => p.folders)), [taken, kind]);
  const offer = repoFolders.map((f) => f.path).filter((f) => !folders.includes(f) && !used.has(f));
  const save = async () => {
    if (kind === "code" && !pol) return;
    try {
      await api.savePolicy(policy?.id ?? null, { name: name.trim(), kind, description, folders, rules: kind === "code" ? rulesToSave(pol!, text) : guard,
        ...(policy?.version ? { version: policy.version } : {}) });
      onSaved((policy ? "Saved the policy " : "Created the policy ") + name.trim() + ".");
    } catch (e) { setError(message(e)); }
  };
  const title = policy ? policy.name : kind === "code" ? "Create code analysis policy" : "Create AI guardrails policy";
  return (
    <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={title}>
      <div className="cc-agent-head">
        <span className="cc-crumbs-path"><button type="button" className="cc-link" onClick={onClose}>Policies</button> ›</span>
        <h1>{title}</h1>
        <HelpButton topic={HELP_POLICY} />
        <span className={"cc-pill is-" + (kind === "code" ? "active" : "pending")}>{KINDS[kind]}</span>
        <span className="ov-fill" />
        {edit && <Button kind="primary" disabled={(kind === "code" && !pol) || (!builtIn && !name.trim())} onClick={save}>{policy ? "Save changes" : "Create policy"}</Button>}
        {edit && policy && !builtIn && <RowMenu label={"More for " + policy.name} items={[{ key: "delete", label: "Delete…", onSelect: () => onDelete(policy) }]} />}
        <CloseView onClick={onClose} to="the policies" />
      </div>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="ov-tabs cc-list-tabs cc-agent-tabs" role="tablist" aria-label="About this policy">
        {([["rules", "Rules"], ["folders", builtIn ? "Folders" : "Folders (" + folders.length + ")"], ...(kind === "ai" && policy ? [["stopped", "What it stopped"]] as const : []),
          ...(policy && !builtIn ? [["versions", "Versions"]] as const : [])] as const).map(([k, l]) =>
          <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{l}</button>)}
      </div>
      {tab === "rules" && <div className="cc-agent-tab">
        {!builtIn && <div className="cc-role-fields">
          <label className="cc-role-field">Name<TextInput value={name} disabled={!edit} maxLength={120} onChange={(e) => setName(e.target.value)} /></label>
          <label className="cc-role-field">What it is for<TextInput value={description} disabled={!edit} maxLength={500} onChange={(e) => setDescription(e.target.value)} /></label>
        </div>}
        {builtIn && <p className="cc-list-hint">The rules for every folder without its own code analysis policy.</p>}
        {!edit && <p className="cc-list-hint">Only people who may change settings can change policies.</p>}
        {kind === "ai" ? <div className="cc-guard" role="group" aria-label="AI guardrails">
          <label className="st-check-line"><input type="checkbox" disabled={!edit} checked={guard.mask} onChange={(e) => setGuard({ ...guard, mask: e.target.checked })} /> Mask personal data before it reaches a model</label>
          <p className="cc-list-hint">Contact details, ID, account and card numbers are replaced with placeholders, and put back in the answer. AI steps cannot switch it off.</p>
          {guard.mask && <fieldset className="cc-guard-models"><legend>Personal data to mask</legend>
            {MASK_KINDS.map(([k, l]) => { const on = !guard.mask_kinds || guard.mask_kinds.includes(k);
              return <label key={k} className="st-check-line"><input type="checkbox" disabled={!edit} checked={on}
                onChange={(e) => { const now = guard.mask_kinds ?? MASK_KINDS.map(([x]) => x); setGuard({ ...guard, mask_kinds: e.target.checked ? [...now, k] : now.filter((x) => x !== k) }); }} /> {l}</label>; })}
            {guard.mask_kinds && !guard.mask_kinds.length && <p className="cc-err">Tick at least one, or switch masking off.</p>}
          </fieldset>}
          <fieldset className="cc-guard-models"><legend>Models agents may use</legend>
            {models.map((m) => <label key={m.name} className="st-check-line"><input type="checkbox" disabled={!edit} checked={guard.models.includes(m.name)}
              onChange={(e) => setGuard({ ...guard, models: e.target.checked ? [...guard.models, m.name] : guard.models.filter((x) => x !== m.name) })} /> {m.name} <span className="cc-none">({m.provider}{m.model ? ", " + m.model : ""})</span></label>)}
            {!models.length && <p className="cc-none">No model connections yet.</p>}
            <p className="cc-list-hint">{guard.models.length ? "Any other model stops the step with a clear message." : "None ticked: any model."}</p>
          </fieldset>
          <DataRegions chosen={guard.data_regions ?? []} models={models} edit={edit} onChange={(data_regions) => setGuard({ ...guard, data_regions })} />
          <label className="cc-role-field">Content check<Select disabled={!edit} value={guard.content} onChange={(e) => setGuard({ ...guard, content: e.target.value as Guardrails["content"] })}
            options={Object.entries(CONTENT).map(([value, label]) => ({ value, label }))} /></label>
          <p className="cc-list-hint">Checks answers for harmful content with the provider's moderation service: Log only notes it in the run log, Block stops the step.</p>
          {(() => { const tox: Toxicity = guard.toxicity ?? { action: "off", level: "medium", terms: [] }; const setTox = (t: Partial<Toxicity>) => setGuard({ ...guard, toxicity: { ...tox, ...t } });
            return <fieldset className="cc-guard-models"><legend>Toxicity check</legend>
              <label className="cc-role-field">Prompts and answers<Select disabled={!edit} value={tox.action} onChange={(e) => setTox({ action: e.target.value as Toxicity["action"] })}
                options={Object.entries(CONTENT).map(([value, label]) => ({ value, label }))} /></label>
              {tox.action !== "off" && <>
                <label className="cc-role-field">Act from<Select disabled={!edit} value={tox.level} onChange={(e) => setTox({ level: e.target.value as Toxicity["level"] })}
                  options={Object.entries(TOXICITY_LEVELS).map(([value, label]) => ({ value, label }))} /></label>
                <label className="cc-role-field">Blocked terms (one per line)<TextArea rows={3} disabled={!edit} value={tox.terms.join("\n")}
                  onChange={(e) => setTox({ terms: e.target.value.split("\n").map((t) => t.trim()).filter(Boolean) })} /></label>
              </>}
              <p className="cc-list-hint">Rates every AI step's prompt and answer with any model provider, without sending them anywhere else: Log only notes it in the run log, Block stops the step. Blocked terms always count as high.</p>
            </fieldset>; })()}
          <label className="cc-role-field">Prompt injection<Select disabled={!edit} value={guard.injection ?? "off"} onChange={(e) => setGuard({ ...guard, injection: e.target.value as Guardrails["injection"] })}
            options={Object.entries(CONTENT).map(([value, label]) => ({ value, label }))} /></label>
          <p className="cc-list-hint">Checks an AI agent's goal and instructions, the descriptions of outside tools and every tool result for text that tries to take the agent over
            (new instructions, asking for its instructions, a new role, hidden text, sending data to an address). Log only notes it in the run; Block stops the step. Nothing is sent anywhere else.</p>
          <ToolRules rules={guard.tool_rules ?? []} edit={edit} onChange={(tool_rules) => setGuard({ ...guard, tool_rules })} />
          <label className="cc-role-field">Approvers (user:NAME or role:NAME, separated by commas)<TextInput disabled={!edit} value={guard.approvers ?? ""} placeholder="role:supervisor"
            onChange={(e) => setGuard({ ...guard, approvers: e.target.value })} /></label>
          <p className="cc-list-hint">Asked in their Task inbox when a tool rule says Ask a person first, or a tool needs approval, and the AI agent step names no approvers of its own.</p>
        </div>
          : pol ? <CodeRules pol={pol} text={text} edit={edit} onPol={setPol} onText={setText} /> : <p className="cc-none" role="status">Loading…</p>}
      </div>}
      {tab === "stopped" && policy && <Stopped api={api} policy={policy} />}
      {tab === "versions" && policy && <Versions api={api} policy={policy} edit={edit} onRestored={onSaved} />}
      {tab === "folders" && <div className="cc-agent-tab">
        {builtIn ? <p>Every folder without its own code analysis policy.</p> : <>
          <p className="cc-list-hint">Agents in these folders, and in the folders below them, follow this policy{kind === "ai" ? " when they run" : ""}.</p>
          {!!policy?.missing_folders?.length && <p className="st-alert" role="status">No longer in the repository: {policy.missing_folders.join(", ")}. The policy applies to nothing there; remove them, or make the folder again.</p>}
          <ul className="cc-policy-folders" aria-label="Folders it applies to">
            {folders.map((f) => <li key={f}><span className="cc-tag">{f}</span>{edit && <Button kind="plain" onClick={() => setFolders(folders.filter((x) => x !== f))}>Remove</Button>}</li>)}
            {!folders.length && <li className="cc-none">No folders yet: the policy applies nowhere until you add one.</li>}
          </ul>
          {edit && <div className="cc-inline">
            <Select aria-label="Folder to add" value={adding} onChange={(e) => setAdding(e.target.value)}
              options={[{ value: "", label: offer.length ? "Choose a folder" : "No other folders" }, ...offer.map((f) => ({ value: f, label: f }))]} />
            <Button kind="secondary" disabled={!adding} onClick={() => { setFolders([...folders, adding]); setAdding(""); }}>Add folder</Button>
          </div>}
        </>}
      </div>}
    </div>
  );
}

/**
 * 4.8 (Q14): the data regions a folder's AI steps may use: those the model connections name, any already chosen, and any
 * other typed (an open list; names are compared without regard to case).
 */
function DataRegions({ chosen, models, edit, onChange }: { chosen: string[]; models: ModelConnection[]; edit: boolean; onChange: (r: string[]) => void }) {
  const [other, setOther] = useState("");
  const same = (a: string, b: string) => a.toLowerCase() === b.toLowerCase();
  const named = [...new Set(models.map((m) => m.data_region).filter((r): r is string => !!r))];
  const all = [...named, ...chosen.filter((c) => !named.some((n) => same(n, c)))];
  const add = () => { const r = other.trim(); if (r && !chosen.some((c) => same(c, r))) onChange([...chosen, r]); setOther(""); };
  return <fieldset className="cc-guard-models"><legend>Allowed data regions</legend>
    {all.map((r) => { const used = models.filter((m) => m.data_region && same(m.data_region, r)).map((m) => m.name);
      return <label key={r} className="st-check-line"><input type="checkbox" disabled={!edit} checked={chosen.some((c) => same(c, r))}
        onChange={(e) => onChange(e.target.checked ? [...chosen, r] : chosen.filter((c) => !same(c, r)))} /> {r} <span className="cc-none">({used.length ? used.join(", ") : "no model connection yet"})</span></label>; })}
    {!all.length && <p className="cc-none">No model connection names a data region yet.</p>}
    {edit && <div className="cc-inline">
      <TextInput aria-label="Other data region" value={other} maxLength={60} placeholder="Other region" onChange={(e) => setOther(e.target.value)}
        onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); add(); } }} />
      <Button kind="secondary" disabled={!other.trim()} onClick={add}>Add region</Button>
    </div>}
    <p className="cc-list-hint">{chosen.length ? "A call to a model connection outside these regions, or with no data region, goes to its fallback in one of them, or the step stops."
      : "None ticked: any data region."}</p>
  </fieldset>;
}

/** Q11: the tool rules of an AI guardrails policy, in order; the first that matches a tool decides. */
function ToolRules({ rules, edit, onChange }: { rules: ToolRule[]; edit: boolean; onChange: (r: ToolRule[]) => void }) {
  const set = (i: number, r: Partial<ToolRule>) => onChange(rules.map((x, j) => j === i ? { ...x, ...r } : x));
  const move = (i: number, by: number) => { const r = [...rules]; const [x] = r.splice(i, 1); r.splice(i + by, 0, x); onChange(r); };
  return <fieldset className="cc-guard-models"><legend>Tool rules</legend>
    <table className="st-table" aria-label="Tool rules">
      <thead><tr><th scope="col">Order</th><th scope="col">Tool</th><th scope="col">What to do</th><th scope="col"><span className="st-sr">Change</span></th></tr></thead>
      <tbody>{rules.map((r, i) => <tr key={i}>
        <td>{i + 1}</td>
        <td><TextInput disabled={!edit} aria-label={"Tool of rule " + (i + 1)} value={r.tool} placeholder="Finance/Payments/" onChange={(e) => set(i, { tool: e.target.value })} /></td>
        <td><Select disabled={!edit} aria-label={"What to do, rule " + (i + 1)} value={r.action} onChange={(e) => set(i, { action: e.target.value as ToolRule["action"] })}
          options={Object.entries(TOOL_ACTIONS).map(([value, label]) => ({ value, label }))} /></td>
        <td className="cc-inline">{edit && <>
          <Button kind="plain" disabled={i === 0} aria-label={"Move rule " + (i + 1) + " up"} onClick={() => move(i, -1)}>Up</Button>
          <Button kind="plain" disabled={i === rules.length - 1} aria-label={"Move rule " + (i + 1) + " down"} onClick={() => move(i, 1)}>Down</Button>
          <Button kind="plain" aria-label={"Remove rule " + (i + 1)} onClick={() => onChange(rules.filter((_, j) => j !== i))}>Remove</Button></>}</td>
      </tr>)}
        {!rules.length && <tr><td colSpan={4} className="cc-none">No tool rules: AI agents may use every tool their step gives them.</td></tr>}</tbody>
    </table>
    {edit && <Button kind="secondary" onClick={() => onChange([...rules, { tool: "", action: "ask" }])}>Add rule</Button>}
    <p className="cc-list-hint">The first rule that matches a tool decides; a tool no rule matches is allowed. A tool is an agent id, an agent path, a folder (end it with /),
      mcp:NAME or a2a:NAME (an outside tool), mcp:* or a2a:* (all of them), knowledge (knowledge searches), form (forms shown to a person), or * for every tool.
      Block stops the step; Ask a person first waits for the approvers' answer, and no answer is no.</p>
  </fieldset>;
}

/** Manage review PO3: a policy's saved states, newest first; Restore saves one as the newest. */
function Versions({ api, policy, edit, onRestored }: { api: CrApi; policy: Policy; edit: boolean; onRestored: (t: string) => void }) {
  const [list, setList] = useState<PolicyVersion[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.policyVersions(policy.id).then((l) => { setList(l); setError(null); }, (e) => setError(message(e))); }, [api, policy.id]);
  const restore = async (v: PolicyVersion) => {
    try {
      const r = await api.restorePolicyVersion(policy.id, v.version);
      onRestored("Restored version " + v.version + " of the policy " + r.name + "." + (r.left_out?.length ? " Left out (no longer in the repository): " + r.left_out.join(", ") + "." : ""));
    } catch (e) { setError(message(e)); }
  };
  const latest = list?.[0]?.version;
  return <div className="cc-agent-tab">
    {error && <PageError text={error} />}
    <table className="st-table" aria-label="Policy versions"><thead><tr><th scope="col">Version</th><th scope="col">Saved</th><th scope="col">By</th><th scope="col">Name</th>
      <th scope="col">Folders</th><th scope="col">Note</th><th scope="col"><span className="st-sr">Restore</span></th></tr></thead>
      <tbody>{(list ?? []).map((v) => <tr key={v.version}><td>{v.version}{v.version === latest ? " (current)" : ""}</td><td>{listTime(v.saved)}</td>
        <td>{v.saved_by ?? ""}</td><td>{v.name}</td><td>{v.folders.join(", ") || <span className="cc-none">None</span>}</td><td>{v.note ?? ""}</td>
        <td>{edit && v.version !== latest && <Button kind="plain" aria-label={"Restore version " + v.version} onClick={() => restore(v)}>Restore</Button>}</td></tr>)}
        {list && !list.length && <tr><td colSpan={7} className="cc-none">No versions kept yet.</td></tr>}
        {!list && !error && <tr><td colSpan={7} className="cc-none" role="status">Loading…</td></tr>}</tbody></table>
  </div>;
}

/** Why an AI guardrails policy stopped a step, by the error code (Phase 4.7 adds toxicity, prompt injection and tool rules; 4.8 data regions). */
const STOP_WHY: Record<string, string> = { "AI.MODEL_NOT_ALLOWED": "A model not allowed", "AI.CONTENT_FLAGGED": "An answer flagged as harmful",
  "AI.TOXIC_PROMPT": "Toxic language in a prompt", "AI.TOXIC_ANSWER": "Toxic language in an answer", "AI.PROMPT_INJECTION": "Prompt injection",
  "AI.TOOL_BLOCKED": "A tool blocked by a tool rule", "AI.REGION_NOT_ALLOWED": "A data region not allowed" };

/** An AI guardrails policy's What it stopped: the steps it stopped and the personal data it masked, over a period. */
function Stopped({ api, policy }: { api: CrApi; policy: Policy }) {
  const [range, setRange] = useState<DateRangeValue>({ key: "30d" });
  const [s, setS] = useState<Awaited<ReturnType<CrApi["policyStopped"]>> | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { setS(null); api.policyStopped(policy.id, rangeParams(range)).then((r) => { setS(r); setError(null); }, (e) => setError(message(e))); }, [api, policy.id, range]);
  const masked = s ? Object.entries(s.masked).sort((a, b) => b[1] - a[1]) : [];
  return <div className="cc-agent-tab">
    <div className="cc-list-filters" role="group" aria-label="Period">
      <DateRange label="Period" value={range} onChange={setRange} choices={["today", "yesterday", "7d", "30d", "90d", "365d", "month", "last-month", "custom"]} />
    </div>
    {error && <PageError text={error} />}
    {!s && !error && <p className="cc-none" role="status">Loading…</p>}
    {s && <>
      <div className="cc-sums cc-sums-flush" role="group" aria-label="What it stopped">
        <div className="cc-sum is-static"><strong className={s.stopped_total ? "cc-err" : undefined}>{s.stopped_total}</strong><span>Steps stopped</span></div>
        <div className="cc-sum is-static"><strong>{s.calls_masked}</strong><span>AI calls with personal data masked</span></div>
        <div className="cc-sum is-static"><strong>{masked.reduce((n, [, v]) => n + v, 0)}</strong><span>Pieces of personal data masked</span></div>
      </div>
      {masked.length > 0 && <table className="st-table" aria-label="Personal data masked"><thead><tr><th scope="col">Kind</th><th scope="col">Masked</th></tr></thead>
        <tbody>{masked.map(([k, v]) => <tr key={k}><td>{ENTITY[k] ?? k}</td><td>{v}</td></tr>)}</tbody></table>}
      <table className="st-table" aria-label="Steps stopped"><thead><tr><th scope="col">Event time</th><th scope="col">Agent</th><th scope="col">Why</th><th scope="col">Run</th></tr></thead>
        <tbody>{s.stopped.map((x) => <tr key={x.run_id}><td>{listTime(x.created)}</td><td>{x.agent.replace(/\.(flow|process)\.json$/, "")}</td>
          <td title={x.message}>{STOP_WHY[x.code] ?? x.code}</td>
          <td><a href={"#/activity?run=" + encodeURIComponent(x.run_id)}>{x.run_id.slice(0, 12)}…</a></td></tr>)}
          {!s.stopped.length && <tr><td colSpan={4} className="cc-none">Nothing stopped in the period.</td></tr>}</tbody></table>
    </>}
  </div>;
}
