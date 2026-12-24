import { useCallback, useEffect, useMemo, useState } from "react";
import { CrFailure, type CrApi, type CrUser, type CustomToolkitVersion, type StoreToolkit, type Toolkit } from "../api/cr";
import { Button, ChoiceFilter, Dialog, Field, HelpButton, Select, choiceText, choicesOf, choiceHas, TextArea, TextInput, type HelpTopic, PageError } from "../components";
import { RowMenu, rowClick, when, CloseView } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { takeFocus } from "../components/takeFocus";

/**
 * Manage > Agent ToolKits (reviewed 31 Oct 2026): each toolkit with its versions (default first), actions, how many agents use it and
 * whether it is on. Switching off warns how many agents stop. A toolkit opens with the agents that
 * use it and the version range each requires, and updates them to a new range (such as the default
 * version). Your own toolkits are signed jars from trusted publishers.
 * Review round 2 (31 Oct 2026): one line per toolkit (its id on hover), switching only from the menu, a toolkit opening as
 * its own page (Agents that use it, Details), and Stop trusting and deleting a version asked first.
 * Get from Store (3 Dec 2026): From the store lists the store's toolkits with whether their publisher is trusted here and
 * which versions are installed; a toolkit is downloaded on its store page (an account there) and uploaded here as before,
 * and a publisher is trusted from the list only after comparing the key's fingerprint with the store's.
 * Manage review (22 Dec 2026): agents listed only from folders you may see (K3); a version is deleted only when no agent
 * would be left without one, and agents that would move are named first (K4); a new upload does not become the default,
 * Set as default promotes it (K5); replacing a publisher's key shows both fingerprints, installed versions keep theirs (K6);
 * a range counts as met when any installed version meets it (K7); per-version use, Unused only and bulk delete (K8).
 */
const agentName = (p: string) => p.split("/").pop()!.replace(/\.flow\.json$/, "");
const folderOf = (p: string) => p.split("/").slice(0, -1).join("/");
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const versionsOf = (t: Toolkit) => t.versions ? t.versions.join(", ") + " (default " + t.version + ")" : t.version ?? "";
type MenuItem = { key: string; label: string; onSelect: () => void };

const HELP: HelpTopic = { title: "Agent ToolKits",
  about: "Every toolkit of actions agents can use, how many agents use it, and whether it is on. Several versions of your own toolkits stay installed side "
    + "by side.",
  items: [
    { name: "State, Source and Used by agents", text: "Filter the list to toolkits that are on or off, built-in or your own, and those at least one agent "
      + "uses." },
    { name: "Versions", text: "The versions installed, with the default one new agents get." },
    { name: "Open", text: "Opens the toolkit's own page with the agents that use it and its details. Clicking the row does the same." },
    { name: "Switch off… and Switch on", text: "In the row's ⋯ menu. While a toolkit is off, agents that use it cannot be checked in or run; you are asked "
      + "first when agents use it. The core toolkit is always on. Needs permission to manage toolkits." },
    { name: "Create toolkit", text: "Installs a toolkit jar built with the toolkit SDK and signed by a trusted publisher. Older versions stay installed for "
      + "agents that need them." },
    { name: "From the store", text: "The toolkits in the store, with their publisher, version, the product version they need, whether the publisher is "
      + "trusted here and the versions installed. Open in store downloads the jar (you sign in to the store); then Upload toolkit installs it here. "
      + "Without internet access, download it on another computer. The store's address is in Settings (General)." },
    { name: "Trust publisher…", text: "In From the store: trusts a publisher's key so its toolkits can be uploaded. Compare the fingerprint shown with the one "
      + "on the publisher's page in the store before you confirm. Nothing is trusted without your confirmation." },
    { name: "Trusted publishers", text: "The publishers whose signatures are accepted on uploaded toolkits, with each key's fingerprint. Trusting a new key "
      + "for a publisher asks first and shows both fingerprints; installed versions keep the key they were checked with. A publisher can be removed "
      + "once none of its versions is installed." },
    { name: "Your toolkit versions", text: "Every version of your own toolkits: the default, how many agents use it, its publisher, upload date and SHA-256. "
      + "Set as default gives a version to agents that ask for no version. A new upload never becomes the default by itself. Re-sign recommended "
      + "means the version was signed in the old format; ask its publisher for a new build. Unused only and Delete unused clean up versions no "
      + "agent uses (the default and the newest are kept)." },
  ] };

const HELP_TOOLKIT: HelpTopic = { title: "Agent toolkit",
  about: "One toolkit: the agents that use it with the versions they need, and its details.",
  items: [
    { name: "Agents that use it", text: "Each agent in folders you may see, with the version range it requires and the installed version it gets. Click an "
      + "agent to find it in Agents." },
    { name: "Require in every agent that uses it", text: "Type a version range, such as ^2.0.0, and press Update agents. Each agent gets a new version with "
      + "that range; its live version stays until you choose the new one. Needs permission to check in agents." },
    { name: "Gets version", text: "The installed version the agent runs with. None means no installed version meets its range; update its range or "
      + "upload a version that meets it." },
    { name: "Details", text: "The toolkit's id, the versions installed, its actions and conditions, publisher and state." },
    { name: "Switch off… or Switch on", text: "Stops or allows checking in and running the agents that use it. Needs permission to manage toolkits." },
  ] };

export function Toolkits({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<Toolkit[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [f, setF] = useState<Record<string, string>>({});
  const [openId, setOpenId] = useState<string | null>(null);   // a toolkit's own page, in place of the list
  const [dialog, setDialog] = useState<null | { kind: "off"; t: Toolkit } | { kind: "upload" | "publishers" | "versions" | "store" }>(null);
  const manage = user.permissions.includes("toolkits.manage");
  const load = useCallback(async () => { try { setList(await api.toolkits()); setError(null); } catch (e) { setError(message(e)); } }, [api]);
  useEffect(() => { load(); }, [load]);
  const shown = useMemo(() => (list ?? []).filter((t) => (!f.q?.trim() || (t.name + " " + t.id + " " + (t.description ?? "")).toLowerCase().includes(f.q.trim().toLowerCase()))
    && choiceHas(f.state, t.enabled ? "on" : "off") && (!f.source || (f.source === "own") === !!t.custom) && (!f.used || t.used_by > 0)), [list, f]);
  const toggle = (t: Toolkit) => api.setToolkitEnabled(t.id, !t.enabled).then(() => { onNotice((t.enabled ? "Switched off " : "Switched on ") + t.name + "."); setDialog(null); load(); }, (e) => setError(message(e)));
  /** Switching on happens at once; switching off a toolkit agents use asks first. */
  const switchIt = (t: Toolkit) => { if (t.enabled && t.used_by) setDialog({ kind: "off", t }); else toggle(t); };
  const canSwitch = (t: Toolkit) => manage && t.id !== "core";
  const switchItem = (t: Toolkit): MenuItem[] => canSwitch(t) ? [{ key: "switch", label: t.enabled ? "Switch off…" : "Switch on", onSelect: () => switchIt(t) }] : [];
  const offDialog = dialog?.kind === "off" && <Dialog open title={"Switch off " + dialog.t.name} width={460} onClose={() => setDialog(null)} footer={<>
    <Button kind="plain" onClick={() => setDialog(null)}>Cancel</Button><Button kind="danger" onClick={() => toggle(dialog.t)}>Switch off</Button></>}>
    <p>{dialog.t.used_by} agent{dialog.t.used_by === 1 ? " uses" : "s use"} {dialog.t.name}. They will stop running until it is switched on again.</p></Dialog>;

  const opened = openId ? list?.find((t) => t.id === openId) : undefined;
  if (opened) return (
    <section className="st-page cc-home cc-explorer" aria-label="Agent toolkit">
      <ToolkitView key={opened.id} api={api} t={opened} canUpdate={user.permissions.includes("repo.checkin")}
        onSwitch={canSwitch(opened) ? () => switchIt(opened) : undefined} onClose={() => { setOpenId(null); load(); }} onNotice={onNotice} />
      {offDialog}
    </section>
  );
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-tk-title">
      <header className="cc-list-head">
        <PageTitle id="cc-tk-title" name="Agent ToolKits" />
        <HelpButton topic={HELP} /><PageIntro k="page:toolkits" />
        {list && <span className="cc-list-count">{list.length} toolkit{list.length === 1 ? "" : "s"} · {list.filter((t) => t.enabled).length} on · {list.filter((t) => t.custom).length} your own</span>}
        <span className="ov-fill" />
        {manage && <>          <Button kind="secondary" onClick={() => setDialog({ kind: "store" })}>From the store</Button>
          <Button kind="secondary" onClick={() => setDialog({ kind: "publishers" })}>Trusted publishers</Button>
          <Button kind="secondary" onClick={() => setDialog({ kind: "versions" })}>Your toolkit versions</Button>
          <Button kind="primary" onClick={() => setDialog({ kind: "upload" })}>Create toolkit</Button></>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
      <div className="cc-list-filters" role="group" aria-label="Filters">
        <span className="cc-list-search"><TextInput type="search" aria-label="Search toolkits" placeholder="Search toolkits" value={f.q ?? ""} onChange={(e) => setF({ ...f, q: e.target.value })} /></span>
        <ChoiceFilter label="Status" value={choicesOf(f.state)} onChange={(v) => setF({ ...f, state: choiceText(v) })} options={[{ value: "on", label: "On" }, { value: "off", label: "Off" }]} />
        <span className="cc-chip"><Select aria-label="Source" value={f.source ?? ""} onChange={(e) => setF({ ...f, source: e.target.value })} options={[{ value: "", label: "Built-in and your own" }, { value: "builtin", label: "Built-in" }, { value: "own", label: "Your own" }]} /></span>
        <label className="cc-chip-check"><input type="checkbox" checked={!!f.used} onChange={(e) => setF({ ...f, used: e.target.checked ? "1" : "" })} /> Used by agents</label>
        {Object.values(f).some(Boolean) && <Button kind="plain" onClick={() => setF({})}>Clear filters</Button>}
      </div>
      </div>
      <div className="cc-list-panel"><div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Toolkits list">
          <thead><tr><th scope="col">Status</th><th scope="col">Toolkit</th><th scope="col">Versions</th><th scope="col">Actions</th><th scope="col">Used by</th><th scope="col">Published by</th>
            <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>
            {shown.map((t) => (
              <tr key={t.id} onClick={rowClick(() => setOpenId(t.id))}>
                <td><span className={"cc-pill is-" + (t.enabled ? "active" : "disabled")}><span className="cc-pill-dot" />{t.enabled ? "On" : "Off"}</span></td>
                <td title={t.id + (t.description ? " · " + t.description : "")}><strong>{t.name}</strong>{t.custom && <span className="cc-tag">your own</span>}</td>
                <td>{versionsOf(t)}</td>
                <td>{t.actions}{t.conditions ? " + " + t.conditions + " conditions" : ""}</td>
                <td>{t.used_by ? t.used_by + " agent" + (t.used_by === 1 ? "" : "s") : "None"}</td>
                <td>{t.publisher ?? ""}</td>
                <td className="cc-list-menu"><RowMenu label={"Actions for " + t.name} items={[{ key: "open", label: "Open", onSelect: () => setOpenId(t.id) }, ...switchItem(t)]} /></td>
              </tr>
            ))}
            {list && !shown.length && <tr className="is-static"><td colSpan={7} className="cc-none">No toolkits match.</td></tr>}
            {!list && !error && <tr className="is-static"><td colSpan={7} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
        {list && <div className="cc-list-pager"><span>{shown.length} of {list.length}</span></div>}</div>
      <p className="cc-list-hint">Switching a toolkit off stops agents that use it from being checked in or run. The core toolkit is always on.</p>
      {offDialog}
      {dialog?.kind === "upload" && <Upload api={api} onClose={() => setDialog(null)} onDone={(t) => { onNotice(t); setDialog(null); load(); }} />}
      {dialog?.kind === "publishers" && <Publishers api={api} onClose={() => setDialog(null)} onNotice={onNotice} />}
      {dialog?.kind === "store" && <FromStore api={api} onClose={() => { setDialog(null); load(); }} onNotice={onNotice} onUpload={() => setDialog({ kind: "upload" })} />}
      {dialog?.kind === "versions" && <CustomVersions api={api} onClose={() => { setDialog(null); load(); }} onNotice={onNotice} />}
    </section>
  );
}

/** A toolkit's own page: the agents that use it with the version range each requires, updating them to a new range, and its details. */
function ToolkitView({ api, t, canUpdate, onSwitch, onClose, onNotice }: { api: CrApi; t: Toolkit; canUpdate: boolean;
  onSwitch?: () => void; onClose: () => void; onNotice: (t: string) => void }) {
  const [tab, setTab] = useState<"agents" | "details">(t.used_by ? "agents" : "details");
  const [v, setV] = useState<Awaited<ReturnType<CrApi["toolkitVersions"]>> | null>(null);
  const [range, setRange] = useState("");
  const [results, setResults] = useState<{ path: string; status: string; version?: number; error?: { message?: string } }[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const read = useCallback(() => {
    if (!t.used_by) return;
    api.toolkitVersions(t.id).then((x) => { setV(x); setRange((r) => r || "^" + String(x.installed).split(".")[0] + ".0.0"); }, (e) => setError(message(e)));
  }, [api, t.id, t.used_by]);
  useEffect(() => { read(); }, [read]);
  const update = () => api.updateToolkitRange(t.id, range.trim()).then((r) => { setResults(r.results); onNotice("Updated " + r.results.filter((x) => x.status === "updated").length + " agent(s) to " + range.trim() + "."); read(); }, (e) => setError(message(e)));
  const misfit = v?.agents.filter((a) => !a.satisfied).length ?? 0;
  const hidden = v?.hidden ?? 0;
  const close = <CloseView onClick={onClose} to="the toolkits" />;
  return (
    <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={"Toolkit " + t.name}>
      <div className="cc-agent-head">
        <span className="cc-crumbs-path"><button type="button" className="cc-link" onClick={onClose}>Agent ToolKits</button> ›</span>
        <h1>{t.name}</h1>
        <HelpButton topic={HELP_TOOLKIT} />
        <span className={"cc-pill is-" + (t.enabled ? "active" : "disabled")}><span className="cc-pill-dot" />{t.enabled ? "On" : "Off"}</span>
        <span className="cc-none"><span className="ui-mono">{t.id}</span> · default {t.version} · {t.actions} actions{t.conditions ? " + " + t.conditions + " conditions" : ""} · {t.used_by ? t.used_by + " agent" + (t.used_by === 1 ? " uses" : "s use") + " it" : "no agent uses it"}
          {misfit ? <> · <span className="cc-risk">{misfit} need{misfit === 1 ? "s" : ""} another version</span></> : null}</span>
        <span className="ov-fill" />
        {onSwitch && <Button kind="secondary" onClick={onSwitch}>{t.enabled ? "Switch off…" : "Switch on"}</Button>}
        {close}
      </div>
      {error && <PageError text={error} />}
      <div className="ov-tabs cc-list-tabs cc-agent-tabs" role="tablist" aria-label="About this toolkit">
        {([["agents", "Agents that use it (" + t.used_by + ")"], ["details", "Details"]] as const).map(([k, l]) =>
          <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{l}</button>)}
      </div>
      {tab === "agents" && <>
        {canUpdate && v && <div className="cc-list-tools cc-pane-tools"><div className="cc-list-filters cc-tk-update" role="group" aria-label="Update agents">
          <label htmlFor="cc-tk-range">Require in every agent that uses it</label>
          <TextInput id="cc-tk-range" className="ui-mono" value={range} onChange={(e) => setRange(e.target.value)} />
          <Button kind="primary" disabled={!range.trim()} onClick={update}>Update agents</Button>
          <span className="cc-none" title="Agents checked out by others are left as they are.">Each agent gets a new version with the range; its live version stays until you choose the new one.</span>
        </div></div>}
        {hidden > 0 && <p className="cc-list-hint">{hidden} more agent{hidden === 1 ? "" : "s"} in folders you cannot see use{hidden === 1 ? "s" : ""} it.</p>}
        {results && <div className="cc-list-bulk" role="status"><span>{results.map((x) => agentName(x.path) + ": " + x.status + (x.version ? " (v" + x.version + ")" : "") + (x.error?.message ? " – " + x.error.message : "")).join(" · ")}</span>
          <Button kind="plain" onClick={() => setResults(null)}>Close</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Agents using the toolkit">
            <thead><tr><th scope="col">Agent</th><th scope="col">Folder</th><th scope="col" className="cc-num">Latest</th><th scope="col">Requires</th><th scope="col">Gets version</th></tr></thead>
            <tbody>
              {(v?.agents ?? []).map((a) => <tr key={a.path} title="Open the agent in Agents" onClick={() => { location.hash = "#/automation?q=" + encodeURIComponent(agentName(a.path)); }}>
                <td><span className="cc-aico" aria-hidden="true">A</span>{agentName(a.path)}</td><td>{folderOf(a.path)}</td><td className="cc-num">v{a.version}</td>
                <td className="ui-mono">{a.required || "Any version"}</td>
                <td>{a.satisfied ? <span title={a.default_fits === false ? "Not the default version; an installed version meets the range" : undefined}>{a.resolves_to ?? "Yes"}</span>
                  : <span className="cc-pill is-failed"><span className="cc-pill-dot" />None installed</span>}</td></tr>)}
              {!t.used_by && <tr className="is-static"><td colSpan={5} className="cc-none">No agent uses it.</td></tr>}
              {!!t.used_by && !v && !error && <tr className="is-static"><td colSpan={5} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
      </>}
      {tab === "details" && <div className="cc-agent-tab">
        {t.description && <p>{t.description}</p>}
        <dl className="cc-facts cc-facts-wide">
          <dt>Id</dt><dd className="ui-mono">{t.id}</dd>
          <dt>Versions installed</dt><dd>{versionsOf(t)}</dd>
          <dt>Actions</dt><dd>{t.actions}{t.conditions ? " and " + t.conditions + " conditions" : ""}</dd>
          <dt>Publisher</dt><dd>{t.publisher ?? "–"}{t.custom ? " (your own toolkit)" : ""}</dd>
          <dt>Status</dt><dd>{t.enabled ? "On" : "Off"}{t.id === "core" ? " (always on)" : ""}</dd>
        </dl>
      </div>}
    </div>
  );
}

/** What an upload did: installed, or already there; whether the default stayed, and a warning on a major version jump (K5). */
export function uploadNotice(r: Awaited<ReturnType<CrApi["uploadToolkit"]>>, file: string) {
  const name = (r.name ?? r.toolkit_id ?? file) + (r.version ? " " + r.version : "");
  if (r.unchanged) return name + " is already installed.";
  if (!r.default_kept) return "Installed " + name + ".";
  return "Installed " + name + ". The default stays " + r.default + (r.major_jump ? "; this is a new major version, so check the agents before you make it the default" : "")
    + ". Set it as the default in Your toolkit versions when agents should get it.";
}

/** Upload a signed toolkit jar; it must be signed by a trusted publisher. */
function Upload({ api, onClose, onDone }: { api: CrApi; onClose: () => void; onDone: (t: string) => void }) {
  const [file, setFile] = useState<File | null>(null);
  const [error, setError] = useState<string | null>(null);
  return (
    <Dialog open title="Upload toolkit" width={520} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!file} onClick={async () => { try { const r = await api.uploadToolkit(await file!.arrayBuffer()); onDone(uploadNotice(r, file!.name)); } catch (e) { setError(message(e)); } }}>Upload</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="cc-list-hint">A toolkit jar built with the toolkit SDK and signed by a trusted publisher, such as one downloaded from the store. Older versions stay installed for the agents that need them; the default version stays until you set another in Your toolkit versions.</p>
      <input type="file" accept=".jar" aria-label="Toolkit jar" onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
    </Dialog>
  );
}

const TRUST: Record<StoreToolkit["trusted"], [string, string]> = { yes: ["Trusted", "success"], no: ["Not trusted", "stopped"], other_key: ["Other key trusted", "failed"] };

/**
 * The store's toolkits: download on the toolkit's store page, then Upload toolkit. Trusting a publisher from here shows the
 * key's fingerprint to compare with the store's page; a different key already trusted under that name is never replaced
 * without saying so.
 */
function FromStore({ api, onClose, onNotice, onUpload }: { api: CrApi; onClose: () => void; onNotice: (t: string) => void; onUpload: () => void }) {
  const [data, setData] = useState<Awaited<ReturnType<CrApi["storeToolkits"]>> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [ask, setAsk] = useState<StoreToolkit | null>(null);   // a publisher to trust, confirmed first
  const read = useCallback(() => api.storeToolkits().then((d) => { setData(d); setError(null); }, (e) => setError(message(e))), [api]);
  useEffect(() => { read(); }, [read]);
  const trust = (t: StoreToolkit) => api.trustPublisher(t.publisher, t.publisher_key!, t.trusted === "other_key").then(() => { onNotice("Trusted " + t.publisher + "."); setAsk(null); read(); }, (e) => setError(message(e)));
  const list = data?.toolkits ?? [];
  return (
    <Dialog open title="Toolkits from the store" width={920} onClose={onClose} footer={<><Button kind="plain" onClick={onClose}>Close</Button><Button kind="primary" onClick={onUpload}>Upload toolkit</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="cc-list-hint">Open a toolkit in the store to download it (you sign in there), then Upload toolkit. Only toolkits from publishers trusted here can be uploaded.
        {data?.store ? <> Store: <span className="ui-mono">{data.store}</span>.</> : null}</p>
      {data && !data.store && <p className="st-alert">The store is off in Settings (General).</p>}
      {ask && <div className="st-alert cc-inline" role="alert"><span>
        {ask.trusted === "other_key" ? <>{ask.publisher} is trusted here with another key. Trusting this one replaces it: new uploads must be signed with this key; installed versions keep the key they were checked with. </> : <>Trust {ask.publisher}? </>}
        Compare the fingerprint <strong className="ui-mono">{ask.fingerprint}</strong> with the one on the publisher's page in the store first.</span>
        <Button kind={ask.trusted === "other_key" ? "danger" : "primary"} onClick={() => trust(ask)}>{ask.trusted === "other_key" ? "Replace the key" : "Trust"}</Button>
        <Button kind="plain" onClick={() => setAsk(null)}>Cancel</Button></div>}
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Toolkits in the store">
          <thead><tr><th scope="col">Toolkit</th><th scope="col">Published by</th><th scope="col">Version</th><th scope="col">Works with</th><th scope="col">Publisher here</th><th scope="col">Installed here</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>
            {list.map((t) => { const [label, pill] = TRUST[t.trusted]; return (
              <tr key={t.id} className="is-static">
                <td title={t.id + (t.summary ? " · " + t.summary : "")}><strong>{t.name}</strong><div className="cc-none ui-mono">{t.id}</div></td>
                <td>{t.publisher}{t.fingerprint && <div className="cc-none ui-mono" title="Key fingerprint">{t.fingerprint}</div>}</td>
                <td>{t.version}</td>
                <td>{t.compatible ? (t.min_product ? t.min_product + " or later" : "Any version") : <span className="cc-risk" title="Upgrade ONEOFFICEAUTOMATION to install it">Needs {t.min_product} or later</span>}</td>
                <td>{t.reserved ? <span className="cc-none" title="Comes with the product">Built in</span> : <span className={"cc-pill is-" + pill}><span className="cc-pill-dot" />{label}</span>}</td>
                <td>{t.installed.length ? t.installed.join(", ") : <span className="cc-none">–</span>}</td>
                <td style={{ whiteSpace: "nowrap" }}>
                  {t.page && <a className="cc-link" href={t.page} target="_blank" rel="noopener noreferrer">Open in store ↗</a>}
                  {!t.reserved && t.trusted !== "yes" && t.publisher_key && <> <Button kind="plain" onClick={() => setAsk(t)}>{t.trusted === "other_key" ? "Replace key…" : "Trust publisher…"}</Button></>}
                </td>
              </tr>); })}
            {data && data.store && !list.length && <tr className="is-static"><td colSpan={7} className="cc-none">No toolkits in the store yet.</td></tr>}
            {!data && !error && <tr className="is-static"><td colSpan={7} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
    </Dialog>
  );
}

/**
 * Publishers whose signatures are trusted for uploaded toolkits, with each key's fingerprint. A new key for a publisher
 * already trusted is asked first with both fingerprints (K6); a publisher with installed versions cannot be removed.
 */
function Publishers({ api, onClose, onNotice }: { api: CrApi; onClose: () => void; onNotice: (t: string) => void }) {
  const [list, setList] = useState<Awaited<ReturnType<CrApi["publishers"]>> | null>(null);
  const [name, setName] = useState("");
  const [key, setKey] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [replace, setReplace] = useState<string | null>(null);   // the server's message naming both fingerprints, asked first
  const read = useCallback(() => api.publishers().then(setList, (e) => setError(message(e))), [api]);
  const [ask, setAsk] = useState<string | null>(null);   // a publisher to stop trusting, asked first
  useEffect(() => { read(); }, [read]);
  const trust = (again: boolean) => api.trustPublisher(name.trim(), key.trim(), again).then(() => {
    onNotice((again ? "Replaced the key of " : "Trusted ") + name.trim() + "."); setName(""); setKey(""); setReplace(null); setError(null); read();
  }, (e) => { if (e instanceof CrFailure && e.code === "CR.CONFIRM") setReplace(e.error.message); else setError(message(e)); });
  return (
    <Dialog open title="Trusted publishers" width={720} onClose={onClose} footer={<Button kind="primary" disabled={!name.trim() || !key.trim()} onClick={() => trust(false)}>Trust publisher</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {replace && <div className="st-alert cc-inline" role="alert"><span>{replace}. New uploads must be signed with the new key; installed versions keep the key they were checked with.</span>
        <Button kind="danger" onClick={() => trust(true)}>Replace the key</Button>
        <Button kind="plain" onClick={() => setReplace(null)}>Cancel</Button></div>}
      {ask && <div className="st-alert cc-inline" role="alert"><span>Stop trusting {ask}? New uploads signed by it are refused.</span>
        <Button kind="danger" onClick={() => api.untrustPublisher(ask).then(() => { onNotice("Stopped trusting " + ask + "."); setAsk(null); read(); }, (e) => setError(message(e)))}>Stop trusting</Button>
        <Button kind="plain" onClick={() => setAsk(null)}>Cancel</Button></div>}
      <table className="st-table" aria-label="Publishers">
        <thead><tr><th scope="col">Publisher</th><th scope="col">Key fingerprint</th><th scope="col" className="cc-num">Versions</th><th scope="col">Trusted</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
        <tbody>
        {(list ?? []).map((p) => <tr key={p.publisher}><td>{p.publisher}</td><td className="ui-mono" title={p.public_key}>{p.fingerprint || p.public_key.slice(0, 24)}</td>
          <td className="cc-num">{p.versions ?? 0}</td><td>{when(p.added)}{p.added_by ? " by " + p.added_by : ""}</td>
          <td>{p.versions ? <span className="cc-none" title="Delete its versions in Your toolkit versions first">In use</span>
            : <Button kind="plain" onClick={() => setAsk(p.publisher)}>Stop trusting…</Button>}</td></tr>)}
        {list && !list.length && <tr><td colSpan={5} className="st-muted">No trusted publishers yet.</td></tr>}
      </tbody></table>
      <Field label="Publisher">{(id) => <TextInput id={id} value={name} placeholder="acme" onChange={(e) => setName(e.target.value)} />}</Field>
      <Field label="Public key">{(id) => <TextArea id={id} rows={3} value={key} onChange={(e) => setKey(e.target.value)} />}</Field>
    </Dialog>
  );
}

/**
 * The versions of your own toolkits: default, newest, how many agents use each, and whether it should be signed again.
 * Set as default (K5); delete asks first when agents would move to another version (K4); Unused only and Delete unused (K8).
 */
function CustomVersions({ api, onClose, onNotice }: { api: CrApi; onClose: () => void; onNotice: (t: string) => void }) {
  const [list, setList] = useState<CustomToolkitVersion[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [unused, setUnused] = useState(false);
  const [chosen, setChosen] = useState<string[]>([]);
  const read = useCallback(() => api.customToolkits().then((l) => { setList(l); setChosen([]); }, (e) => setError(message(e))), [api]);
  const [ask, setAsk] = useState<{ v: CustomToolkitVersion; moving?: string } | null>(null);   // a version to delete, asked first
  useEffect(() => { read(); }, [read]);
  const canClean = (v: CustomToolkitVersion) => !v.used_by && !v.is_default && !v.newest;
  const shown = (list ?? []).filter((v) => !unused || canClean(v));
  const del = (v: CustomToolkitVersion, confirm: boolean) => api.deleteCustomToolkit(v.id, confirm).then(() => {
    onNotice("Deleted " + v.toolkit_id + " " + v.version + "."); setAsk(null); read();
  }, (e) => { if (e instanceof CrFailure && e.code === "CR.CONFIRM") setAsk({ v, moving: e.error.message }); else { setAsk(null); setError(message(e)); } });
  const makeDefault = (v: CustomToolkitVersion) => api.setToolkitDefault(v.id).then(() => { onNotice(v.toolkit_id + " " + v.version + " is now the default."); read(); }, (e) => setError(message(e)));
  const bulk = () => api.deleteUnusedToolkits(chosen).then((r) => {
    const done = r.filter((x) => x.status === "deleted").length, kept = r.filter((x) => x.status !== "deleted");
    onNotice("Deleted " + done + " version" + (done === 1 ? "" : "s") + "." + (kept.length ? " Kept: " + kept.map((x) => (x.version ?? x.id) + (x.error?.message ? " (" + x.error.message + ")" : "")).join("; ") : ""));
    read();
  }, (e) => setError(message(e)));
  const toggle = (id: string, on: boolean) => setChosen((c) => on ? [...c, id] : c.filter((x) => x !== id));
  return (
    <Dialog open title="Your toolkit versions" width={980} onClose={onClose} footer={null}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {ask && <div className="st-alert cc-inline" role="alert"><span>{ask.moving ? ask.moving : "Delete " + ask.v.toolkit_id + " " + ask.v.version + "? It is refused while an agent needs it, and you are asked again if agents would move to another version."}</span>
        <Button kind="danger" onClick={() => del(ask.v, !!ask.moving)}>{ask.moving ? "Delete anyway" : "Delete"}</Button>
        <Button kind="plain" onClick={() => setAsk(null)}>Cancel</Button></div>}
      <div className="cc-list-filters" role="group" aria-label="Filters">
        <label className="cc-chip-check"><input type="checkbox" checked={unused} onChange={(e) => { setUnused(e.target.checked); setChosen([]); }} /> Unused only</label>
        <span className="ov-fill" />
        {chosen.length > 0 && <Button kind="danger" onClick={bulk}>Delete unused ({chosen.length})</Button>}
      </div>
      <table className="st-table" aria-label="Your toolkit versions">
        <thead><tr><th scope="col"><span className="st-sr">Choose</span></th><th scope="col">Toolkit</th><th scope="col">Version</th><th scope="col" className="cc-num">Used by</th><th scope="col">Published by</th>
          <th scope="col">Uploaded</th><th scope="col">SHA-256</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
        <tbody>
          {shown.map((v) => <tr key={v.id}>
            <td>{canClean(v) && <input type="checkbox" aria-label={"Choose " + v.toolkit_id + " " + v.version} checked={chosen.includes(v.id)} onChange={(e) => toggle(v.id, e.target.checked)} />}</td>
            <td>{v.name || v.toolkit_id}</td>
            <td>{v.version}{v.is_default && <span className="cc-tag">default</span>}{v.resign && <span className="cc-tag" title="Signed in the old format, which covers only the toolkit class">re-sign recommended</span>}
              {v.loaded === false && <span className="cc-risk" title="It did not load when One CommandCenter started; see the audit trail"> not loaded</span>}</td>
            <td className="cc-num">{v.used_by ?? 0}</td><td>{v.publisher}</td><td>{when(v.uploaded)}{v.uploaded_by ? " by " + v.uploaded_by : ""}</td>
            <td className="ui-mono">{v.sha256.slice(0, 12)}</td>
            <td style={{ whiteSpace: "nowrap" }}>{!v.is_default && v.loaded !== false && <Button kind="plain" onClick={() => makeDefault(v)}>Set as default</Button>}
              <Button kind="plain" onClick={() => setAsk({ v })}>Delete…</Button></td></tr>)}
          {list && !shown.length && <tr className="is-static"><td colSpan={8} className="cc-none">{unused ? "Every version is in use, the default or the newest." : "No toolkits uploaded yet."}</td></tr>}
        </tbody>
      </table>
    </Dialog>
  );
}
