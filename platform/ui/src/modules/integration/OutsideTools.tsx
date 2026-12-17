import "./consoleApi";
import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, CrUser, RepoFolder } from "../../api/cr";
import type { OutsideTool, OutsideToolTest } from "./consoleApi";
import { Button, ChoiceFilter, Dialog, Field, HelpButton, Select, TextArea, TextInput, choiceHas, choiceText, choicesOf, type HelpTopic, PageError } from "../../components";
import { RefreshButton, RowMenu, rowClick, when } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";

/**
 * Manage > Connections > Outside tools (Phase 4.9b): MCP servers and A2A agents outside OOA that AI agent steps may use,
 * each kept for a folder (agents in it and below use it as mcp:NAME or a2a:NAME). The list follows the console's list
 * standard (search, filters, refresh, a row's ⋯ menu, deleting asked first in a bar); a dialog adds or changes an entry
 * and tests it. Seeing an entry needs View on its folder; managing needs Manage outside tools and Manage on the folder.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const KINDS: Record<OutsideTool["kind"], string> = { mcp: "MCP server", a2a: "A2A agent" };
const lines = (t: string) => t.split("\n").map((x) => x.trim()).filter(Boolean);

const HELP: HelpTopic = { title: "Outside tools", about: "MCP servers and A2A agents outside OOA that AI agent steps may use. Each is kept for a folder: "
  + "agents in that folder and in the folders below it may use it, by its name.",
  items: [
    { name: "Add outside tool", text: "A name, the kind (an MCP server, or an A2A agent), its address, the folder whose agents may use it, the token as a vault reference, "
      + "the tools it offers and the tools that need a person's approval. It needs the Manage outside tools permission and Manage access to the folder." },
    { name: "Name", text: "AI agent steps list it under Outside tools; tool rules of the AI guardrails policy name it as mcp:NAME or a2a:NAME." },
    { name: "Address", text: "Starts with https://. http:// is allowed only to this computer or a private network, and the outbound network policy applies." },
    { name: "Token", text: "Where the token is in the Credential vault (vault folder/credential/attribute). A run reads it as the run's user, who must use that vault folder." },
    { name: "Tools offered", text: "The MCP server's tools agents may use, one per line. Empty: every tool the server offers, which is flagged in the list; "
      + "Test connection lists them so you can choose." },
    { name: "Needs approval", text: "Tools a person must allow before each use (one per line, * for all). For an A2A agent: whether each message to it needs a person's approval." },
    { name: "Test connection", text: "Connects with the token and shows the MCP server's tools, or the A2A agent's card. The test is recorded in the Audit Trail." },
    { name: "Status", text: "Switched off: runs that ask for it stop with a clear message. Switch it on or off from its ⋯ menu or in the dialog." },
    { name: "Actions (⋯)", text: "Open, test, switch on or off, delete. Without Manage access only Open is there." },
  ] };

export function OutsideTools({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<OutsideTool[] | null>(null);
  const [canManage, setCanManage] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState("");
  const [kind, setKind] = useState("");
  const [state, setState] = useState("");
  const [dialog, setDialog] = useState<null | { t: OutsideTool | null }>(null);
  const [ask, setAsk] = useState<OutsideTool | null>(null);   // an entry to delete, asked first
  const load = useCallback(async () => {
    try { const r = await api.outsideTools(); setList(r.tools); setCanManage(r.can_manage); setError(null); } catch (e) { setError(message(e)); }
  }, [api]);
  useEffect(() => { load(); }, [load]);
  const shown = useMemo(() => (list ?? []).filter((t) => choiceHas(kind, t.kind) && choiceHas(state, t.enabled ? "on" : "off")
    && (!q.trim() || (t.name + " " + t.url + " " + t.folder + " " + (t.description ?? "")).toLowerCase().includes(q.trim().toLowerCase()))), [list, q, kind, state]);
  const act = (fn: () => Promise<unknown>, done: string) => fn().then(() => { onNotice(done); setAsk(null); load(); }, (e) => setError(message(e)));
  const test = (t: OutsideTool) => api.testOutsideTool(t.id).then((r) => r.ok ? onNotice(t.name + ": connected in " + r.ms + " ms" + (r.tools ? ", " + r.tools.length + " tool" + (r.tools.length === 1 ? "" : "s") : "") + ".")
    : setError(t.name + ": " + (r.message ?? "the test failed")), (e) => setError(message(e)));
  const rowMenu = (t: OutsideTool) => [
    { key: "open", label: t.can_manage ? "Edit" : "Open", onSelect: () => setDialog({ t }) },
    ...(t.can_manage ? [{ key: "test", label: "Test connection", onSelect: () => { test(t); } },
      { key: "state", label: t.enabled ? "Switch off" : "Switch on", onSelect: () => { act(() => api.setOutsideToolEnabled(t.id, !t.enabled), (t.enabled ? "Switched off " : "Switched on ") + t.name + "."); } },
      { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setAsk(t) }] : []),
  ];
  const cols = 9;

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-ot-title">
      <header className="cc-list-head">
        <PageTitle id="cc-ot-title" name="Outside tools" />
        <HelpButton topic={HELP} /><PageIntro k="page:outside-tools" />
        {list && <span className="cc-list-count">{list.length} outside tool{list.length === 1 ? "" : "s"} · {list.filter((t) => t.enabled).length} on</span>}
        <span className="ov-fill" />
        {canManage && <Button kind="primary" onClick={() => setDialog({ t: null })}>Add outside tool</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search outside tools" placeholder="Search names, addresses and folders" value={q} onChange={(e) => setQ(e.target.value)} /></span>
          <ChoiceFilter label="Kind" value={choicesOf(kind)} onChange={(v) => setKind(choiceText(v))} options={Object.entries(KINDS).map(([value, label]) => ({ value, label }))} />
          <ChoiceFilter label="Status" value={choicesOf(state)} onChange={(v) => setState(choiceText(v))} options={[{ value: "on", label: "On" }, { value: "off", label: "Off" }]} />
          {(q.trim() || kind || state) && <Button kind="plain" onClick={() => { setQ(""); setKind(""); setState(""); }}>Clear filters</Button>}
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Outside tools list tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {ask && <div className="cc-list-bulk" role="alert"><span>Delete the outside tool {ask.name}? AI agent steps that use it stop with a clear message until it is added again.</span>
          <Button kind="danger" onClick={() => act(() => api.deleteOutsideTool(ask.id), "Deleted the outside tool " + ask.name + ".")}>Delete</Button>
          <Button kind="plain" onClick={() => setAsk(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Outside tools list">
            <thead><tr><th scope="col">Status</th><th scope="col">Name</th><th scope="col">Kind</th><th scope="col">Folder</th><th scope="col">Address</th>
              <th scope="col">Tools</th><th scope="col">Needs approval</th><th scope="col">Last modified</th><th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {shown.map((t) => (
                <tr key={t.id} onClick={rowClick(() => setDialog({ t }))}>
                  <td><span className={"cc-pill is-" + (t.enabled ? "active" : "disabled")}><span className="cc-pill-dot" />{t.enabled ? "On" : "Off"}</span></td>
                  <td className="cc-clip" title={t.description || undefined}><strong>{t.name}</strong> <span className="ui-mono cc-mc-dim">{t.kind}:{t.name}</span></td>
                  <td>{KINDS[t.kind]}</td>
                  <td>{t.folder || <span className="cc-none">Every folder</span>}</td>
                  <td className="ui-mono cc-clip" title={t.url}>{t.url}</td>
                  <td>{t.kind === "a2a" ? "The agent" : t.tools.length ? t.tools.length + " named" : <span className="cc-pill is-pending" title="No tool list: agents may use every tool the server offers">Every tool</span>}</td>
                  <td>{t.approval_tools.includes("*") ? (t.kind === "a2a" ? "Each message" : "Every tool") : t.approval_tools.length ? t.approval_tools.join(", ") : <span className="cc-none">None</span>}</td>
                  <td>{when(t.updated ?? t.created)}{(t.updated_by ?? t.created_by) ? " by " + (t.updated_by ?? t.created_by) : ""}</td>
                  <td className="cc-list-menu"><RowMenu label={"Actions for " + t.name} items={rowMenu(t)} /></td>
                </tr>
              ))}
              {list && !shown.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{list.length ? "No outside tools match."
                : "No outside tools yet. Add an MCP server or an A2A agent here so that AI agent steps in its folder can use it."}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {list && <div className="cc-list-pager"><span>{shown.length} of {list.length}{q.trim() || kind || state ? " matching" : ""}</span></div>}
      </div>
      <p className="cc-list-hint">AI agent steps name these under Outside tools; the AI guardrails policy's tool rules can allow, log, ask about or block them as mcp:NAME and a2a:NAME.</p>
      {dialog && <OutsideToolForm key={dialog.t?.id ?? "new"} api={api} t={dialog.t} manage={dialog.t ? dialog.t.can_manage : canManage} user={user}
        onClose={() => setDialog(null)} onSaved={(text) => { onNotice(text); setDialog(null); load(); }} />}
    </section>
  );
}

/** Add or change an entry; a saved one can be tested here. */
function OutsideToolForm({ api, t, manage, onClose, onSaved }: { api: CrApi; t: OutsideTool | null; manage: boolean; user: CrUser; onClose: () => void; onSaved: (text: string) => void }) {
  const [folders, setFolders] = useState<RepoFolder[]>([]);
  useEffect(() => { api.repoFolders().then(setFolders, () => setFolders([])); }, [api]);
  const [v, setV] = useState({ name: t?.name ?? "", kind: t?.kind ?? "mcp", url: t?.url ?? "", folder: t?.folder ?? "", token: t?.token_ref ?? "",
    tools: (t?.tools ?? []).join("\n"), approval: (t?.approval_tools ?? []).filter((x) => x !== "*").join("\n"), allNeedApproval: (t?.approval_tools ?? []).includes("*"),
    description: t?.description ?? "", enabled: t?.enabled ?? true });
  const [error, setError] = useState<string | null>(null);
  const [tested, setTested] = useState<OutsideToolTest | null>(null);
  const set = (k: "name" | "kind" | "url" | "folder" | "token" | "tools" | "approval" | "description") => (e: { target: { value: string } }) => setV((o) => ({ ...o, [k]: e.target.value }));
  const body = () => ({ name: v.name.trim(), kind: v.kind, url: v.url.trim(), folder: v.folder, token_ref: v.token.trim() || null,
    tools: v.kind === "mcp" ? lines(v.tools) : [], approval_tools: v.allNeedApproval ? ["*"] : v.kind === "mcp" ? lines(v.approval) : [], description: v.description.trim(), enabled: v.enabled });
  const save = () => api.saveOutsideTool(t?.id ?? null, body()).then(() => onSaved((t ? "Saved " : "Added ") + "the outside tool " + v.name.trim() + "."), (e) => setError(message(e)));
  const test = () => { setTested(null); api.testOutsideTool(t!.id).then(setTested, (e) => setError(message(e))); };
  const known = folders.map((f) => f.path);
  return (
    <Dialog open title={t ? (manage ? "Edit outside tool " : "Outside tool ") + t.name : "Add outside tool"} width={680} onClose={onClose} footer={manage ? <>
      {t && <Button kind="secondary" onClick={test}>Test connection</Button>}
      <span className="st-bar-fill" />
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!v.name.trim() || !v.url.trim()} onClick={save}>{t ? "Save changes" : "Add outside tool"}</Button></> : <Button kind="primary" onClick={onClose}>Close</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <fieldset className="cc-ot-fields" disabled={!manage}>
        <div className="cc-grid2">
          <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={60} placeholder="crm" onChange={set("name")} />}</Field>
          <Field label="Kind">{(id) => <Select id={id} value={v.kind} onChange={set("kind")} options={Object.entries(KINDS).map(([value, label]) => ({ value, label }))} />}</Field>
          <Field label="Address">{(id) => <TextInput id={id} value={v.url} maxLength={500} placeholder={v.kind === "mcp" ? "https://tools.example.com/mcp" : "https://agents.example.com/quotes"} onChange={set("url")} />}</Field>
          <Field label="Folder whose agents may use it">{(id) => <Select id={id} value={v.folder} onChange={set("folder")}
            options={[{ value: "", label: "Every folder" }, ...known.map((f) => ({ value: f, label: f })), ...(v.folder && !known.includes(v.folder) ? [{ value: v.folder, label: v.folder }] : [])]} />}</Field>
          <Field label="Token: vault folder/credential/attribute (empty: none)">{(id) => <TextInput id={id} value={v.token} placeholder="Integrations/crm/token" onChange={set("token")} />}</Field>
          <label className="st-check-line"><input type="checkbox" checked={v.enabled} onChange={(e) => setV((o) => ({ ...o, enabled: e.target.checked }))} /> Switched on</label>
        </div>
        {v.kind === "mcp" ? <div className="cc-grid2">
          <Field label="Tools offered (one per line; empty: every tool)">{(id) => <TextArea id={id} rows={4} value={v.tools} placeholder="lookup_customer" onChange={set("tools")} />}</Field>
          <Field label="Tools that need approval (one per line)">{(id) => <TextArea id={id} rows={4} value={v.approval} disabled={v.allNeedApproval} placeholder="delete_customer" onChange={set("approval")} />}</Field>
        </div> : null}
        <label className="st-check-line"><input type="checkbox" checked={v.allNeedApproval} onChange={(e) => setV((o) => ({ ...o, allNeedApproval: e.target.checked }))} />
          {v.kind === "mcp" ? " Every tool needs a person's approval" : " Each message to it needs a person's approval"}</label>
        <Field label="Description">{(id) => <TextArea id={id} rows={2} value={v.description} maxLength={2000} placeholder="What it is for; AI agents read it to choose their tools." onChange={set("description")} />}</Field>
      </fieldset>
      {v.kind === "mcp" && !lines(v.tools).length && <p className="cc-list-hint">With no tool list, agents may use every tool the server offers, also tools it adds later. Name the tools to keep it to those.</p>}
      {tested && (tested.ok ? <div className="cc-ot-tested" role="status">
        <p><strong>Connected in {tested.ms} ms.</strong>{tested.server?.name ? " Server: " + tested.server.name + (tested.server.version ? " " + tested.server.version : "") + "." : ""}
          {tested.agent?.name ? " Agent: " + tested.agent.name + (tested.agent.version ? " " + tested.agent.version : "") + "." : ""}</p>
        {tested.tools && <p>Tools it offers: {tested.tools.join(", ") || "none"}.{manage && v.kind === "mcp" && tested.tools.length > 0 &&
          <> <Button kind="plain" onClick={() => setV((o) => ({ ...o, tools: tested.tools!.join("\n") }))}>Use these tools</Button></>}</p>}
        {tested.skills && <p>Skills: {tested.skills.join(", ") || "none"}.</p>}
      </div> : <p className="st-alert" role="alert">{tested.message}{tested.fix ? " " + tested.fix : ""}</p>)}
      {t && <p className="cc-list-hint">Added {when(t.created)}{t.created_by ? " by " + t.created_by : ""}{t.updated ? "; last changed " + when(t.updated) + (t.updated_by ? " by " + t.updated_by : "") : ""}.</p>}
    </Dialog>
  );
}
