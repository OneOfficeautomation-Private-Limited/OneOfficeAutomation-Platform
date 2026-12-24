import "./consoleApi";
import type { AgentApiCalls, AgentApiFull } from "./consoleApi";
import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, CrUser, Runner, RunnerPool } from "../../api/cr";
import { Button, ChoiceFilter, Dialog, Field, HelpButton, Pager, PrincipalPicker, principalDirectory, Select, Tabs, TabPanel, TextArea, TextInput, addressQuery, choiceText, choicesOf, choiceHas,
  csvCell, listHref, pageRows, setAddressKeys, SidePanel, useListState, usePersistent, type HelpTopic, reportMinor, PageError } from "../../components";
import { RefreshButton, RowMenu, bulkProblems, rowClick, when } from "../../console/ListParts";
import { FolderIcon } from "../../console/Repository";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";

/**
 * Run > Start agents > Agent APIs (reviewed 31 Oct 2026): an
 * agent behind its own address and token, for other systems to call like a web service; the call runs the agent and
 * answers with its outputs. Each shows its agent, where it runs (a runner, a pool, or serverless on the Command
 * Center), how long a caller waits, calls and last use. The token is shown once, with an example call.
 * An Agent API is a kind of automation, so an agent becomes an Agent API from its menu in Automation too
 * (#/apitasks?new=<agent> opens Create with it chosen). Laid out as Automation (review round 2, 31 Oct 2026): the
 * agents' folders on the left, the Agent APIs in one table with their address to copy.
 *
 * Run review part 2 (22 Dec 2026): the server lists only the folders the person may see (A1); New token and Delete are
 * asked first with a reason, and a new token may overlap the old one (A2); token expiry, caller addresses and calls a
 * minute (A3); Change in place, with the owner the calls run as (A5, A7); History of calls with refusals and their
 * reasons (A6); filters in the address, selection with bulk on/off/delete and CSV (A9). #/apitasks?open=<id> opens one.
 */
const agentName = (p: string) => p.split("/").pop()!.replace(/\.flow\.json$/, "");
const folderOf = (p: string) => p.includes("/") ? p.slice(0, p.lastIndexOf("/")) : "";
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const LIST_KEYS = ["q", "state", "folder", "owner", "page"] as const;
const SIZE = 50;
/** How long the old token keeps working after a new one, as offered (minutes; 0 = it stops at once). */
const OVERLAPS: [number, string][] = [[0, "Stops at once"], [15, "15 minutes"], [60, "1 hour"], [240, "4 hours"], [1440, "1 day"], [10080, "7 days"]];

const HELP: HelpTopic = { title: "Agent APIs", about: "An agent behind its own address and token, for other systems to call like a web service: "
  + "the call runs the agent's live version and answers with its outputs.",
  items: [
    { name: "Create Agent API", text: "Choose a name, a live agent, where it runs and how long a caller waits for the result. "
      + "The token is shown once when you create it, with an example call. It needs the Manage Agent APIs permission and Run on the agent's folder." },
    { name: "Folders", text: "The folders of the agents behind the Agent APIs, as in Agents. Only the folders you may see are listed." },
    { name: "Runner", text: "A runner, a runner pool, or One CommandCenter itself (serverless). "
      + "Serverless suits agents that only call web services and work on data; they run for at most 5 minutes unless an administrator allows longer (Settings, up to 60)." },
    { name: "Waits up to", text: "How long a caller waits for the run to finish. "
      + "When it takes longer, the caller gets 202 with the run id and a poll address and asks again later. Callers that do not want to wait send Prefer: respond-async." },
    { name: "Owner", text: "The person the calls run as, with their permissions. Change it in place when someone leaves; a disabled owner stops every call." },
    { name: "Copy", text: "Copies the full address to call (with POST), to give to the system that calls it." },
    { name: "Status", text: "On or off; also shows when the owner is disabled or the token has expired." },
    { name: "Calls, Refused", text: "How many calls started a run, and how many were refused (wrong token, switched off, expired, address, limit)." },
    { name: "New token", text: "Makes a new token and shows it once. The old one stops at once, or keeps working for the overlap you choose so the caller can switch without a break." },
    { name: "Limits", text: "A token may expire on a date; calls may be allowed only from some addresses (203.0.113.7, 10.1.0.0/16, 2001:db8::/32) and limited to calls a minute." },
    { name: "Repeated calls", text: "A caller that sends an Idempotency-Key header gets the run of its first call with that key, for 24 hours, instead of a second run." },
    { name: "History", text: "Every call: when, from which address, the run it started and how it ended, or why it was refused. Kept 90 days." },
    { name: "Select", text: "Tick Agent APIs to switch them on or off or delete them together; each one's result is shown." },
    { name: "Actions (⋯)", text: "Open, copy the address, change, switch on or off, make a new token or delete. Changes need Run on the agent's folder." },
  ] };

/** The status words of an Agent API: off, owner disabled, token expired, or on. */
const statusOf = (t: AgentApiFull): ["active" | "disabled" | "pending", string] => !t.enabled ? ["disabled", "Off"]
  : t.owner_enabled === false ? ["pending", "Owner disabled"] : t.token_expired ? ["pending", "Token expired"] : ["active", "On"];

type Ask = { kind: "delete" | "token"; apis: AgentApiFull[] };

export function AgentApis({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<AgentApiFull[] | null>(null);
  const [runners, setRunners] = useState<Runner[]>([]);
  const [pools, setPools] = useState<RunnerPool[]>([]);
  const [error, setError] = useState<string | null>(null);
  const filters = useListState({ page: "apitasks", keys: LIST_KEYS, text: ["q"] });
  const f = filters.values;
  const [foldersHidden, setFoldersHidden] = usePersistent("panel.apis.folders.hidden", false);
  const manage = user.permissions.includes("apitasks.manage");
  const [dialog, setDialog] = useState<null | { kind: "new"; bot?: string } | { kind: "open"; id: string; tab?: string } | { kind: "token"; name: string; url: string; token: string; overlapUntil?: string | null }>(() => {
    const q = addressQuery(), bot = q.get("new"), open = q.get("open");
    return bot && manage ? { kind: "new", bot } : open ? { kind: "open", id: open } : null;
  });
  // run review A9: the list's filters stay in the address; only the one-off ?new= is taken out once read
  useEffect(() => { if (addressQuery().has("new")) setAddressKeys("apitasks", { new: null }); }, []);
  useEffect(() => { setAddressKeys("apitasks", { open: dialog?.kind === "open" ? dialog.id : null }); }, [dialog]);
  const [selected, setSelected] = useState<string[]>([]);
  const [ask, setAsk] = useState<Ask | null>(null);
  const load = useCallback(async () => {
    try {
      const [l, d, p] = await Promise.all([api.agentApiList(), api.devices().catch(() => []), api.pools().catch(() => [])]);
      setList(l); setRunners(d); setPools(p); setError(null);
      setSelected((s) => s.filter((id) => l.some((t) => t.id === id)));
    } catch (e) { setError(message(e)); }
  }, [api]);
  useEffect(() => { load(); }, [load]);
  const where = (t: AgentApiFull) => t.serverless ? "One CommandCenter (serverless)" : t.pool_id ? "Pool " + (pools.find((p) => p.id === t.pool_id)?.name ?? t.pool_id) : runners.find((r) => r.id === t.device_id)?.name ?? t.device_id ?? "";
  const folder = f.folder ?? "";
  const shown = useMemo(() => (list ?? []).filter((t) => (!f.q?.trim() || (t.name + " " + t.bot_path + " " + (t.owner ?? "")).toLowerCase().includes(f.q.trim().toLowerCase()))
    && (!folder || t.bot_path.startsWith(folder + "/")) && (!f.owner || t.owner === f.owner)
    && choiceHas(f.state ?? "", !t.enabled ? "off" : t.owner_enabled === false || t.token_expired ? "attention" : "on")), [list, f.q, f.state, f.owner, folder]);
  const rows = pageRows(shown, filters.page, SIZE);
  /** The agents' folders and every folder above them, so the tree has its parents. */
  const folders = useMemo(() => { const out = new Set<string>(); for (const t of list ?? []) { let x = folderOf(t.bot_path); while (x) { out.add(x); x = folderOf(x); } } return [...out].sort(); }, [list]);
  const owners = useMemo(() => [...new Set((list ?? []).map((t) => t.owner ?? "").filter(Boolean))].sort(), [list]);
  const count = (x: string) => (list ?? []).filter((t) => !x || t.bot_path.startsWith(x + "/")).length;
  const address = (t: AgentApiFull) => location.origin + t.url;
  const copy = (t: AgentApiFull) => (navigator.clipboard?.writeText(address(t)) ?? Promise.reject(new Error("Copying is not allowed here"))).then(() => onNotice("Copied the address of " + t.name + "."), () => setError("Copy it from the Agent API instead: " + address(t)));
  const chosen = (list ?? []).filter((t) => selected.includes(t.id));
  const open = dialog?.kind === "open" ? (list ?? []).find((t) => t.id === dialog.id) : undefined;

  const toggle = async (ts: AgentApiFull[], on: boolean) => {
    try {
      if (ts.length === 1) { await api.setAgentApiEnabled(ts[0].id, on); onNotice((on ? "Switched on " : "Switched off ") + ts[0].name + "."); }
      else { const r = await api.agentApisBulk(ts.map((t) => t.id), on ? "on" : "off"); onNotice((on ? "Switched on " : "Switched off ") + r.changed + " of " + ts.length + " Agent APIs." + bulkProblems(r.results)); }
      setSelected([]); load();
    } catch (e) { setError(message(e)); }
  };
  const exportCsv = () => {
    const text = [["Agent API", "Agent", "Folder", "Address", "Runs on", "Waits up to (s)", "Owner", "Status", "Token expires", "Allowed addresses", "Calls a minute", "Calls", "Refused", "Last call"],
      ...shown.map((t) => [t.name, t.bot_path, folderOf(t.bot_path), address(t), where(t), t.timeout_seconds, t.owner ?? "", statusOf(t)[1], t.token_expires ?? "",
        (t.allow_from ?? []).join(" "), t.per_minute || "", t.calls, t.refused ?? 0, t.last_used ?? ""])].map((l) => l.map(csvCell).join(",")).join("\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    a.download = "agent-apis.csv";
    document.body.appendChild(a); a.click(); a.remove();
    onNotice("Exported " + shown.length + " Agent API" + (shown.length === 1 ? "" : "s") + ".");
  };

  const rowMenu = (t: AgentApiFull) => [
    { key: "open", label: "Open", onSelect: () => setDialog({ kind: "open", id: t.id }) },
    { key: "copy", label: "Copy the address", onSelect: () => { copy(t); } },
    { key: "history", label: "History", onSelect: () => setDialog({ kind: "open", id: t.id, tab: "history" }) },
    ...(manage ? [{ key: "change", label: "Change…", onSelect: () => setDialog({ kind: "open", id: t.id, tab: "change" }) },
      { key: "state", label: t.enabled ? "Switch off" : "Switch on", onSelect: () => { toggle([t], !t.enabled); } },
      { key: "token", label: "New token…", onSelect: () => setAsk({ kind: "token", apis: [t] }) },
      { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setAsk({ kind: "delete", apis: [t] }) }] : []),
  ];
  const filtered = !!(f.q?.trim() || f.state || f.owner || folder);
  const cols = manage ? 12 : 11;

  return (
    <section className="st-page cc-home cc-explorer" aria-labelledby="cc-apis-title">
      <header className="cc-list-head">
        <PageTitle id="cc-apis-title" name="Agent APIs" />
        <HelpButton topic={HELP} /><PageIntro k="page:apitasks" />
        {list && <span className="cc-list-count">{list.length} Agent API{list.length === 1 ? "" : "s"} · {list.filter((t) => t.enabled).length} on</span>}
        <span className="ov-fill" />
        {manage && <Button kind="primary" onClick={() => setDialog({ kind: "new" })}>Create Agent API</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-explorer-body">
        {/* fix list 27 Nov, item 4: the folder pane folds to a strip, as Studio's (remembered) */}
        <SidePanel as="nav" title="Folders" side="left" collapsed={foldersHidden} onToggle={() => setFoldersHidden(!foldersHidden)} className="cc-tree-pane">
          <ul className="cc-tree">
            <li><div className={"cc-tree-row" + (folder === "" ? " is-on" : "")} style={{ paddingLeft: 6 }}><span className="cc-tree-chev" />
              <button type="button" className="cc-tree-name" aria-current={folder === "" ? "page" : undefined} onClick={() => filters.set({ folder: "" })}><FolderIcon open />All Agent APIs<span className="cc-tree-n">{count("")}</span></button></div>
              <ul>{folders.map((x) => <li key={x}><div className={"cc-tree-row" + (folder === x ? " is-on" : "")} style={{ paddingLeft: 6 + 16 * x.split("/").length }}><span className="cc-tree-chev" />
                <button type="button" className="cc-tree-name" title={x} aria-current={folder === x ? "page" : undefined} onClick={() => filters.set({ folder: x })}><FolderIcon /><span className="cc-tree-text">{x.split("/").pop()}</span><span className="cc-tree-n">{count(x)}</span></button></div></li>)}</ul></li>
          </ul>
          <p className="cc-pane-foot">The folders of the agents behind them that you may see, as in Agents.</p>
        </SidePanel>
        <div className="cc-files-pane">
          <div className="cc-pane-head"><span className="cc-crumbs-path"><FolderIcon open /><button type="button" className="cc-link" onClick={() => filters.set({ folder: "" })}>Agent APIs</button>
            {folder.split("/").filter(Boolean).map((c, i, a) => <span key={i}> › {i === a.length - 1 ? <strong>{c}</strong> : <button type="button" className="cc-link" onClick={() => filters.set({ folder: a.slice(0, i + 1).join("/") })}>{c}</button>}</span>)}</span></div>
          <div className="cc-list-tools cc-pane-tools">
            <div className="cc-list-filters" role="group" aria-label="Filters">
              <span className="cc-list-search"><TextInput type="search" aria-label="Search Agent APIs" placeholder="Search name, agent or owner" value={f.q ?? ""} onChange={(e) => filters.set({ q: e.target.value })} /></span>
              <ChoiceFilter label="Status" value={choicesOf(f.state ?? "")} onChange={(v) => filters.set({ state: choiceText(v) })}
                options={[{ value: "on", label: "On" }, { value: "off", label: "Off" }, { value: "attention", label: "Needs attention" }]} />
              <Select aria-label="Owner" value={f.owner ?? ""} onChange={(e) => filters.set({ owner: e.target.value })} options={[{ value: "", label: "Any owner" }, ...owners.map((o) => ({ value: o, label: o }))]} />
              {filtered && <Button kind="plain" onClick={() => filters.reset()}>Clear filters</Button>}
            </div>
            <div className="cc-list-right" role="toolbar" aria-label="Agent APIs list tools"><Button kind="plain" onClick={exportCsv} disabled={!shown.length}>Export CSV</Button><RefreshButton onClick={load} /></div>
          </div>
          {manage && chosen.length > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="Agent API actions">
            <strong>{chosen.length} selected</strong>
            <Button kind="secondary" onClick={() => toggle(chosen, true)}>Switch on</Button>
            <Button kind="secondary" onClick={() => toggle(chosen, false)}>Switch off</Button>
            <Button kind="secondary" onClick={() => setAsk({ kind: "delete", apis: chosen })}>Delete…</Button>
            <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button></div>}
          <div className="cc-list-scroll">
            <table className="cc-list-table" aria-label="Agent APIs list">
              <thead><tr>{manage && <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={rows.length > 0 && rows.every((t) => selected.includes(t.id))}
                onChange={(e) => setSelected(e.target.checked ? rows.map((t) => t.id) : [])} /></th>}
                <th scope="col">Status</th><th scope="col">Agent API</th><th scope="col">Agent</th><th scope="col">Folder</th><th scope="col">Address</th><th scope="col">Runner</th>
                <th scope="col">Owner</th><th scope="col" className="cc-num cc-wide-only">Waits up to</th><th scope="col" className="cc-num">Calls</th><th scope="col">Last call</th><th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
              <tbody>
                {rows.map((t) => {
                  const [cls, word] = statusOf(t);
                  return (
                    <tr key={t.id} className={selected.includes(t.id) ? "is-selected" : ""} onClick={rowClick(() => setDialog({ kind: "open", id: t.id }))}>
                      {manage && <td className="cc-check"><input type="checkbox" aria-label={"Select " + t.name} checked={selected.includes(t.id)}
                        onChange={(e) => setSelected(e.target.checked ? [...selected, t.id] : selected.filter((x) => x !== t.id))} /></td>}
                      <td><span className={"cc-pill is-" + cls}><span className="cc-pill-dot" />{word}</span></td>
                      <td><span className="cc-aico is-api" aria-hidden="true">API</span><strong>{t.name}</strong></td>
                      <td>{agentName(t.bot_path)}</td><td>{folderOf(t.bot_path) || <span className="cc-none">(top)</span>}</td>
                      <td className="cc-api-addr"><span className="ui-mono" title={"POST " + address(t)}>POST {t.url}</span>
                        <button type="button" className="ui-btn ui-btn-plain cc-api-copy" aria-label={"Copy the address of " + t.name} onClick={() => copy(t)}>Copy</button></td>
                      <td>{where(t)}</td><td>{t.owner ?? ""}</td><td className="cc-num cc-wide-only">{t.timeout_seconds} s</td>
                      <td className="cc-num" title={(t.refused ?? 0) + " refused"}>{t.calls}{t.refused ? <span className="cc-none"> · {t.refused} refused</span> : null}</td>
                      <td>{t.last_used ? when(t.last_used) : <span className="cc-none">Never</span>}</td>
                      <td className="cc-list-menu"><RowMenu label={"Actions for " + t.name} items={rowMenu(t)} /></td>
                    </tr>
                  );
                })}
                {list && !shown.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{list.length ? "No Agent APIs match." : <span className="cc-api-empty">
                  <strong>No Agent APIs yet.</strong> An Agent API puts one live agent behind its own address and token, so another system can run it like a web service and get its outputs back.
                  Make one with Create Agent API here, or from an agent's ⋯ menu in <a href="#/automation">Agents</a>.</span>}</td></tr>}
                {!list && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
              </tbody>
            </table>
          </div>
          {list && <Pager total={shown.length} page={filters.page} size={SIZE} onPage={filters.setPage} note={filtered ? "of " + list.length + " matching the filters" : undefined} />}
        </div>
      </div>
      {dialog?.kind === "new" && <NewApi api={api} runners={runners} pools={pools} preset={dialog.bot} onClose={() => setDialog(null)}
        onCreated={(r) => { onNotice("Created the Agent API " + r.name + "."); load(); setDialog({ kind: "token", ...r }); }} />}
      {dialog?.kind === "token" && <TokenShown name={dialog.name} url={dialog.url} token={dialog.token} overlapUntil={dialog.overlapUntil} onClose={() => setDialog(null)} />}
      {dialog?.kind === "open" && open && <OpenApi api={api} t={open} manage={manage} where={where(open)} runners={runners} pools={pools} tab={dialog.tab ?? "details"}
        onTab={(tab) => setDialog({ kind: "open", id: open.id, tab })} onClose={() => setDialog(null)}
        onToggle={() => { toggle([open], !open.enabled); setDialog(null); }} onAsk={(kind) => setAsk({ kind, apis: [open] })}
        onSaved={(n) => { onNotice("Saved " + n.name + "."); load(); }} />}
      {ask && <AskDialog api={api} ask={ask} onClose={() => setAsk(null)} onError={(e) => { setAsk(null); setError(e); }}
        onDone={(text, token) => {
          setAsk(null); onNotice(text); setSelected([]); load();
          if (token) setDialog({ kind: "token", name: ask.apis[0].name, url: ask.apis[0].url, token: token.token, overlapUntil: token.old_token_until });
          else if (ask.kind === "delete") setDialog(null);
        }} />}
    </section>
  );
}

/** A2: Delete and New token are asked first, with a reason kept in the audit; a new token may overlap the old one and may expire. */
function AskDialog({ api, ask, onClose, onDone, onError }: { api: CrApi; ask: Ask; onClose: () => void; onError: (e: string) => void;
  onDone: (text: string, token?: { token: string; old_token_until?: string | null }) => void }) {
  const [reason, setReason] = useState("");
  const [overlap, setOverlap] = useState("0");
  const [expires, setExpires] = useState("");
  const [busy, setBusy] = useState(false);
  const one = ask.apis.length === 1 ? ask.apis[0] : null;
  const names = one ? one.name : ask.apis.length + " Agent APIs";
  const go = async () => {
    setBusy(true);
    try {
      if (ask.kind === "token" && one) {
        const r = await api.newAgentApiToken(one.id, { overlap_minutes: Number(overlap), expires: expires || null, reason: reason.trim() || undefined });
        onDone("Made a new token for " + one.name + (r.old_token_until ? "; the old one works until " + when(r.old_token_until) : "; the old one has stopped") + ".", r);
      } else if (one) { await api.deleteAgentApi(one.id, reason.trim() || undefined); onDone("Deleted " + one.name + "."); }
      else { const r = await api.agentApisBulk(ask.apis.map((t) => t.id), "delete", reason.trim() || undefined); onDone("Deleted " + r.changed + " of " + ask.apis.length + " Agent APIs." + bulkProblems(r.results)); }
    } catch (e) { onError(message(e)); }
  };
  return (
    <Dialog open title={ask.kind === "delete" ? "Delete " + names + "?" : "New token for " + names + "?"} width={560} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind={ask.kind === "delete" ? "danger" : "primary"} disabled={busy} onClick={go}>{ask.kind === "delete" ? "Delete" : "Make new token"}</Button></>}>
      <p>{ask.kind === "delete"
        ? (one ? "The address stops working for every caller and its call history is removed. This cannot be undone." : "Their addresses stop working for every caller and their call history is removed. This cannot be undone.")
        : "The new token is shown once. Choose how long the current token keeps working, so the caller can switch over without a break."}</p>
      {ask.kind === "token" && <div className="cc-grid2">
        <Field label="Current token">{(id) => <Select id={id} value={overlap} onChange={(e) => setOverlap(e.target.value)} options={OVERLAPS.map(([m, l]) => ({ value: String(m), label: m ? "Keeps working for " + l : l }))} />}</Field>
        <Field label="New token expires (optional)">{(id) => <TextInput id={id} type="date" value={expires} onChange={(e) => setExpires(e.target.value)} />}</Field>
      </div>}
      <Field label="Reason (kept in the audit log)">{(id) => <TextInput id={id} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} />}</Field>
    </Dialog>
  );
}

/** One Agent API: its details, Change (A5, A3, A7) and History (A6). */
function OpenApi({ api, t, manage, where, runners, pools, tab, onTab, onClose, onToggle, onAsk, onSaved }: { api: CrApi; t: AgentApiFull; manage: boolean; where: string;
  runners: Runner[]; pools: RunnerPool[]; tab: string; onTab: (t: string) => void; onClose: () => void; onToggle: () => void; onAsk: (k: "delete" | "token") => void; onSaved: (t: AgentApiFull) => void }) {
  const tabs = [{ value: "details", label: "Details" }, ...(manage ? [{ value: "change", label: "Change" }] : []), { value: "history", label: "History" }];
  return (
    <Dialog open title={"Agent API " + t.name} width={760} onClose={onClose} footer={manage ? <>
      <Button kind="danger" onClick={() => onAsk("delete")}>Delete…</Button>
      <Button kind="secondary" onClick={onToggle}>{t.enabled ? "Switch off" : "Switch on"}</Button>
      <span className="st-bar-fill" />
      <Button kind="primary" onClick={() => onAsk("token")}>New token…</Button></> : null}>
      <Tabs label="Agent API" value={tabs.some((x) => x.value === tab) ? tab : "details"} onChange={onTab} tabs={tabs}>
        <TabPanel value="details">
          {t.owner_enabled === false && <p className="st-alert" role="alert">The owner {t.owner} is disabled, so every call is refused. Choose an active owner in Change.</p>}
          {t.token_expired && <p className="st-alert" role="alert">The token has expired. Make a new token, or change the expiry.</p>}
          <dl className="cc-facts">
            <dt>Address</dt><dd className="ui-mono">POST {location.origin + t.url}</dd>
            <dt>Agent</dt><dd>{t.bot_path} (its live version)</dd>
            <dt>Runs on</dt><dd>{where}</dd>
            <dt>Waits up to</dt><dd>{t.timeout_seconds} seconds, then answers 202 with the run id and a poll address</dd>
            <dt>Owner</dt><dd>{t.owner}{t.owner_enabled === false ? " (disabled)" : ""}; calls run as them, at high priority</dd>
            <dt>Token</dt><dd>{t.token_expires ? (t.token_expired ? "Expired " : "Expires ") + when(t.token_expires) : "Does not expire"}{t.old_token_until ? "; the previous token works until " + when(t.old_token_until) : ""}</dd>
            <dt>Callers</dt><dd>{t.allow_from?.length ? "Only from " + t.allow_from.join(", ") : "Any address"}{t.per_minute ? "; at most " + t.per_minute + " calls a minute" : ""}</dd>
            <dt>Calls</dt><dd>{t.calls}{t.refused ? ", " + t.refused + " refused" : ""}{t.last_used ? ", last " + when(t.last_used) : ""}</dd>
            <dt>Made</dt><dd>{t.created ? when(t.created) : ""}{t.created_by ? " by " + t.created_by : ""}{t.updated ? "; changed " + when(t.updated) + (t.updated_by ? " by " + t.updated_by : "") : ""}</dd>
          </dl>
        </TabPanel>
        {manage && <TabPanel value="change"><ChangeApi api={api} t={t} runners={runners} pools={pools} onSaved={onSaved} /></TabPanel>}
        <TabPanel value="history"><History api={api} t={t} /></TabPanel>
      </Tabs>
    </Dialog>
  );
}

/** A5/A3/A7: change in place; the address and token stay. */
function ChangeApi({ api, t, runners, pools, onSaved }: { api: CrApi; t: AgentApiFull; runners: Runner[]; pools: RunnerPool[]; onSaved: (t: AgentApiFull) => void }) {
  const start = () => ({ name: t.name, where: t.serverless ? "serverless" : t.pool_id ? "pool" : "runner", device: t.device_id ?? "", pool: t.pool_id ?? "", timeout: String(t.timeout_seconds),
    owner: t.owner ?? "", expires: t.token_expires ? t.token_expires.slice(0, 10) : "", allow: (t.allow_from ?? []).join("\n"), perMinute: t.per_minute ? String(t.per_minute) : "" });
  const [v, setV] = useState(start);
  useEffect(() => { setV(start()); }, [t.id]);   // eslint-disable-line react-hooks/exhaustive-deps
  const [error, setError] = useState<string | null>(null);
  const directory = useCallback(() => principalDirectory(api), [api]);
  const set = (k: keyof typeof v) => (e: { target: { value: string } }) => setV({ ...v, [k]: e.target.value });
  const save = () => {
    const b: Record<string, unknown> = { name: v.name.trim(), timeout_seconds: Number(v.timeout), owner: v.owner.trim(), allow_from: v.allow, per_minute: v.perMinute ? Number(v.perMinute) : 0 };
    if (v.where === "serverless") b.serverless = true; else { b.device_id = v.where === "runner" ? v.device : null; b.pool_id = v.where === "pool" ? v.pool : null; }
    const was = t.token_expires ? t.token_expires.slice(0, 10) : "";
    if (v.expires !== was) b.token_expires = v.expires || null;
    api.updateAgentApi(t.id, b).then((n) => { setError(null); onSaved(n); }, (e) => setError(message(e)));
  };
  return (
    <div>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} onChange={set("name")} />}</Field>
        <Field label="Owner (calls run as them)">{(id) => <PrincipalPicker id={id} label="Owner" single kinds={["user"]} bareUsers source={directory} value={v.owner} onChange={(x) => setV({ ...v, owner: x })} />}</Field>
      </div>
      <div role="radiogroup" aria-label="Runs on" className="cc-inline">
        {([["runner", "A runner"], ["pool", "A runner pool"], ["serverless", "One CommandCenter (serverless)"]] as const).map(([k, l]) =>
          <label key={k} className="st-check-line"><input type="radio" name="apiwhere-change" checked={v.where === k} onChange={() => setV({ ...v, where: k })} /> {l}</label>)}
      </div>
      <div className="cc-grid2">
        {v.where === "runner" && <Field label="Runner">{(id) => <Select id={id} value={v.device} onChange={set("device")} options={[{ value: "", label: "Choose a runner" }, ...runners.map((r) => ({ value: r.id, label: r.name + " (" + r.status + ")" }))]} />}</Field>}
        {v.where === "pool" && <Field label="Runner pool">{(id) => <Select id={id} value={v.pool} onChange={set("pool")} options={[{ value: "", label: "Choose a pool" }, ...pools.map((p) => ({ value: p.id, label: p.name }))]} />}</Field>}
        <Field label="Wait for the result up to (seconds, 1-300)">{(id) => <TextInput id={id} type="number" min={1} max={300} value={v.timeout} onChange={set("timeout")} />}</Field>
        <Field label="Token expires (empty: never)">{(id) => <TextInput id={id} type="date" value={v.expires} onChange={set("expires")} />}</Field>
        <Field label="Calls a minute (empty: no limit)">{(id) => <TextInput id={id} type="number" min={0} value={v.perMinute} onChange={set("perMinute")} />}</Field>
      </div>
      <Field label="Allowed caller addresses (one per line; empty: any)">{(id) => <TextArea id={id} rows={3} value={v.allow} placeholder={"203.0.113.7\n10.1.0.0/16\n2001:db8::/32"} onChange={set("allow")} />}</Field>
      <p className="cc-list-hint">The address and token stay as they are. The owner must be active, may start runs and has Run on the agent's folder.</p>
      <div className="cc-inline"><Button kind="primary" disabled={!v.name.trim() || !v.owner.trim()} onClick={save}>Save changes</Button></div>
    </div>
  );
}

const OUTCOME: Record<string, string> = { ok: "Ran", refused: "Refused", repeated: "Repeated (same key)" };

/** A6: the calls of one Agent API: runs with status and duration, refused calls with their reason, and the caller's address. */
function History({ api, t }: { api: CrApi; t: AgentApiFull }) {
  const [data, setData] = useState<AgentApiCalls | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [outcome, setOutcome] = useState("");
  const [page, setPage] = useState(1);
  const load = useCallback(() => {
    api.agentApiCalls(t.id, { outcome: outcome || undefined, offset: (page - 1) * SIZE, limit: SIZE }).then((d) => { setData(d); setError(null); }, (e) => setError(message(e)));
  }, [api, t.id, outcome, page]);
  useEffect(() => { load(); }, [load]);
  useEffect(() => { setPage(1); }, [outcome]);
  const c = data?.counts ?? {};
  return (
    <div>
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="History filters">
          <ChoiceFilter label="Outcome" value={choicesOf(outcome)} onChange={(x) => setOutcome(choiceText(x))} options={Object.entries(OUTCOME).map(([value, label]) => ({ value, label }))} />
          {data && <span className="cc-list-count">{c.ok ?? 0} ran · {c.refused ?? 0} refused{c.repeated ? " · " + c.repeated + " repeated" : ""}</span>}
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="History tools">
          <a className="st-link" href={listHref("activity", { tab: "completed", source: "api", bot: t.bot_path })}>Runs in Agent activity</a><RefreshButton onClick={load} /></div>
      </div>
      {!!data?.refused_by_reason.length && <p className="cc-list-hint">Refused: {data.refused_by_reason.map((r) => r.reason + " (" + r.n + ")").join(", ")}</p>}
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label={"Calls of " + t.name}>
          <thead><tr><th scope="col">When</th><th scope="col">Outcome</th><th scope="col">Run</th><th scope="col">Status</th><th scope="col" className="cc-num">Duration</th><th scope="col">Caller address</th></tr></thead>
          <tbody>
            {(data?.items ?? []).map((x) => (
              <tr key={x.id} className="is-static">
                <td>{when(x.called)}</td>
                <td>{OUTCOME[x.outcome] ?? x.outcome}{x.reason ? ": " + x.reason : ""}{x.idem_key ? <span className="cc-none"> · key</span> : null}</td>
                <td>{x.run_id ? <a className="st-link ui-mono" href={"#/activity?run=" + encodeURIComponent(x.run_id)}>{x.run_id}</a> : <span className="cc-none">—</span>}</td>
                <td>{x.status ?? ""}</td>
                <td className="cc-num">{x.duration_ms != null ? (x.duration_ms / 1000).toFixed(1) + " s" : ""}</td>
                <td className="ui-mono">{x.ip ?? ""}</td>
              </tr>
            ))}
            {data && !data.items.length && <tr className="is-static"><td colSpan={6} className="cc-none">{outcome ? "No calls match." : "No calls yet."}</td></tr>}
            {!data && !error && <tr className="is-static"><td colSpan={6} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
      {data && <Pager total={data.total} page={page} size={SIZE} onPage={setPage} note="kept 90 days" />}
    </div>
  );
}

function NewApi({ api, runners, pools, preset, onClose, onCreated }: { api: CrApi; runners: Runner[]; pools: RunnerPool[]; preset?: string; onClose: () => void;
  onCreated: (r: { name: string; url: string; token: string }) => void }) {
  const [agents, setAgents] = useState<string[]>([]);
  const [v, setV] = useState({ name: preset ? agentName(preset) : "", bot: preset ?? "", where: "runner", device: runners[0]?.id ?? "", pool: "", timeout: "60" });
  useEffect(() => { if (!v.device && runners[0]) setV((o) => ({ ...o, device: runners[0].id })); }, [runners]);   // eslint-disable-line react-hooks/exhaustive-deps
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.liveAgents().then((b) => { setAgents(b.map((x) => x.path)); setV((o) => ({ ...o, bot: o.bot || b[0]?.path || "" })); }, (e) => reportMinor("the list of agents", e)); }, [api]);
  const set = (k: keyof typeof v) => (e: { target: { value: string } }) => setV({ ...v, [k]: e.target.value });
  const create = () => api.createAgentApi(v.where === "serverless" ? { name: v.name.trim(), bot_path: v.bot, serverless: true, timeout_seconds: Number(v.timeout) }
    : { name: v.name.trim(), bot_path: v.bot, device_id: v.where === "runner" ? v.device : null, pool_id: v.where === "pool" ? v.pool : null, timeout_seconds: Number(v.timeout) })
    .then((r) => onCreated({ name: r.name ?? v.name.trim(), url: r.url, token: r.token }), (e) => setError(message(e)));
  return (
    <Dialog open title="Create Agent API" width={620} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!v.name.trim() || !v.bot} onClick={create}>Create Agent API</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} placeholder="Invoice lookup" onChange={set("name")} />}</Field>
        <Field label="Agent (its live version)">{(id) => <Select id={id} value={v.bot} onChange={set("bot")} options={agents.length ? agents.map((a) => ({ value: a, label: agentName(a) })) : [{ value: "", label: "No agent is live yet" }]} />}</Field>
      </div>
      <div role="radiogroup" aria-label="Runs on" className="cc-inline">
        {([["runner", "A runner"], ["pool", "A runner pool"], ["serverless", "One CommandCenter (serverless)"]] as const).map(([k, l]) =>
          <label key={k} className="st-check-line"><input type="radio" name="apiwhere" checked={v.where === k} onChange={() => setV({ ...v, where: k })} /> {l}</label>)}
      </div>
      {v.where === "runner" && <Field label="Runner">{(id) => <Select id={id} value={v.device} onChange={set("device")} options={runners.map((r) => ({ value: r.id, label: r.name + " (" + r.status + ")" }))} />}</Field>}
      {v.where === "pool" && <Field label="Runner pool">{(id) => <Select id={id} value={v.pool} onChange={set("pool")} options={[{ value: "", label: "Choose a pool" }, ...pools.map((p) => ({ value: p.id, label: p.name }))]} />}</Field>}
      {v.where === "serverless" && <p className="st-muted">Serverless suits agents that only call web services and work on data (REST, SOAP, cloud apps, Excel, PDF, JSON). They run for at most 5 minutes and four at a time, unless an administrator changes that in Settings (up to 60 minutes and 16 at a time), with files only in their own workspace.</p>}
      <Field label="Wait for the result up to (seconds, 1-300)">{(id) => <TextInput id={id} type="number" min={1} max={300} value={v.timeout} onChange={set("timeout")} />}</Field>
      <p className="cc-list-hint">Calls run as you (the owner), at high priority. When the agent takes longer than the wait, the caller gets 202 with the run id and asks again. Token expiry, caller addresses and a limit per minute are set in Change once it is made.</p>
    </Dialog>
  );
}

/** The address and token, shown once, with an example call. */
function TokenShown({ name, url, token, overlapUntil, onClose }: { name: string; url: string; token: string; overlapUntil?: string | null; onClose: () => void }) {
  const full = location.origin + url;
  return (
    <Dialog open title={"Agent API " + name + ": its token"} width={680} onClose={onClose} footer={<Button kind="primary" onClick={onClose}>Done</Button>}>
      <p>Give the address and token to the system that calls it. The token is shown only now; make a new one if it is lost.
        {overlapUntil ? " The previous token keeps working until " + when(overlapUntil) + "." : ""}</p>
      <code className="cc-key" aria-label="Address">{full}</code>
      <code className="cc-key" aria-label="Token">{token}</code>
      <h3 className="cc-log-title">Example</h3>
      <pre className="cc-codes">{'curl -X POST "' + full + '" -H "X-OOA-Task-Token: <token>" -H "Idempotency-Key: <your request id>" -H "Content-Type: application/json" -d \'{"inputs": {"text": "hello"}}\''}</pre>
      <p className="cc-list-hint">The answer is status, run_id, outputs and error: 200 when the run finished, 202 while it still runs (then GET the poll_url, {url.replace(/\/run$/, "/runs/")}&lt;run_id&gt;, with the same token).
        A retry with the same Idempotency-Key within 24 hours gets the first run instead of a second one. Send Prefer: respond-async to get 202 at once.</p>
    </Dialog>
  );
}
