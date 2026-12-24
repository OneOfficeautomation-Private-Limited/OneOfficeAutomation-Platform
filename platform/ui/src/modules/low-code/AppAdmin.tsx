import { useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import type { CrApi } from "../../api/cr";
import type { AppEmbed, AppImport, AppInfo, AppUsageReport } from "./consoleApi";
import { Button, Dialog, Field, PrincipalPicker, principalDirectory, principalTokens, Select, SidePanel, TextInput, usePersistent } from "../../components";
import { when } from "../../console/ListParts";
import { FolderIcon } from "../../console/Repository";

/**
 * Apps' administration (A12-A15): who may use and change an app, the folder tree of the list, export and import
 * between One CommandCenters, an app's usage, and embed links with an expiry, a narrower role and allowed fields.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/** Saves a blob as a file the person downloads. */
export function download(blob: Blob, name: string) {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob); a.download = name; a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 10_000);
}
const fileName = (name: string) => name.replace(/[^A-Za-z0-9 _-]/g, "").trim() || "app";

/** A12: who may use the app and who may change it: roles (built-in and your own), teams and people. */
export function AccessFields({ api, use, editors, onChange }: { api: CrApi; use: string[]; editors: string[]; onChange: (v: { use: string[]; editors: string[] }) => void }) {
  const who = useCallback(() => principalDirectory(api), [api]);
  return <>
    <Field label="Who may use it" hint={use.length ? undefined : "Nobody chosen: everyone signed in"}>{(id) =>
      <PrincipalPicker id={id} value={use.join(", ")} source={who} label="Who may use it" placeholder="Search people, teams and roles"
        onChange={(v) => onChange({ use: principalTokens(v), editors })} />}</Field>
    <Field label="Who may change it" hint={editors.length ? "Administrators may always change it" : "Nobody chosen: every app maker"}>{(id) =>
      <PrincipalPicker id={id} value={editors.join(", ")} source={who} label="Who may change it" placeholder="Search people, teams and roles"
        onChange={(v) => onChange({ use, editors: principalTokens(v) })} />}</Field>
  </>;
}

/** A folder as "/Finance/EU" whether it was saved as "Finance/EU", "/Finance/EU/" or so; "" for the top level. */
export const normFolder = (f?: string | null) => { const p = (f ?? "").split("/").map((x) => x.trim()).filter(Boolean); return p.length ? "/" + p.join("/") : ""; };
/** Whether an app in folder f shows when folder p is chosen ("" all, "/" the top level only): p and its subfolders. */
export const inFolder = (f: string | null | undefined, p: string) => { const n = normFolder(f); return !p ? true : p === "/" ? !n : n === normFolder(p) || n.startsWith(normFolder(p) + "/"); };

/** A13: the apps' folders as a tree ("" is the top); choosing one shows its apps and those of its subfolders. */
export function AppFolders({ apps, folder, onFolder }: { apps: AppInfo[]; folder: string; onFolder: (f: string) => void }) {
  const [hidden, setHidden] = usePersistent("panel.apps.folders.hidden", false);
  const [opened, setOpened] = usePersistent<string[]>("apps.opened", []);
  const all = useMemo(() => {
    const s = new Set<string>();
    for (const a of apps) { const parts = normFolder(a.folder).split("/").filter(Boolean); for (let i = 1; i <= parts.length; i++) s.add("/" + parts.slice(0, i).join("/")); }
    return [...s].sort();
  }, [apps]);
  const parent = (p: string) => p.slice(0, p.lastIndexOf("/"));
  const kids = (p: string) => all.filter((f) => parent(f) === p);
  const count = (p: string) => apps.filter((a) => inFolder(a.folder, p)).length;
  const isOpen = (p: string) => opened.includes(p) || folder === p || folder.startsWith(p + "/");
  const toggle = (p: string) => setOpened(opened.includes(p) ? opened.filter((x) => x !== p) : [...opened, p]);
  const node = (p: string, depth: number): ReactNode => {
    const children = kids(p), open = isOpen(p), name = p.split("/").pop();
    return <li key={p}>
      <div className={"cc-tree-row" + (folder === p ? " is-on" : "")} style={{ paddingLeft: 6 + 16 * depth }}>
        {children.length ? <button type="button" className="cc-tree-chev" aria-expanded={open} aria-label={(open ? "Close " : "Open ") + name} onClick={() => toggle(p)}>{open ? "▾" : "▸"}</button> : <span className="cc-tree-chev" />}
        <button type="button" className="cc-tree-name" title={name} aria-current={folder === p ? "page" : undefined} onClick={() => onFolder(p)}>
          <FolderIcon open={open && children.length > 0} /><span className="cc-tree-text">{name}</span><span className="cc-tree-n">{count(p)}</span></button>
      </div>
      {open && children.length > 0 && <ul>{children.map((c) => node(c, depth + 1))}</ul>}
    </li>;
  };
  return <SidePanel as="nav" title="Folders" side="left" collapsed={hidden} onToggle={() => setHidden(!hidden)} className="cc-tree-pane cc-app-folders"
    actions={<button type="button" className="cc-link" onClick={() => setOpened(all.filter((f) => kids(f).length))}>Open all</button>}>
    <ul className="cc-tree" aria-label="App folders">
      <li><div className={"cc-tree-row" + (folder === "" ? " is-on" : "")} style={{ paddingLeft: 6 }}><span className="cc-tree-chev" />
        <button type="button" className="cc-tree-name" aria-current={folder === "" ? "page" : undefined} onClick={() => onFolder("")}><FolderIcon open />Apps<span className="cc-tree-n">{apps.length}</span></button></div>
        <ul>{kids("").map((f) => node(f, 1))}</ul></li>
    </ul>
  </SidePanel>;
}

/** A14: the app as one file, with what it needs (agents, entities, buckets, work queues). */
export const exportApp = (api: CrApi, app: AppInfo) =>
  api.exportApp(app.id).then((file) => download(new Blob([JSON.stringify(file, null, 1)], { type: "application/json" }), fileName(app.name) + ".ooa-app.json"));

const NEED_WORDS: Record<string, string> = { agents: "Agents", entities: "Data store entities", buckets: "Storage buckets", queues: "Work queues" };

/** A14: imports an exported app as a draft: says first what it needs, what is missing here and who is left out. */
export function ImportApp({ api, onClose, onDone }: { api: CrApi; onClose: () => void; onDone: (made: AppInfo) => void }) {
  const [file, setFile] = useState<{ name: string; data: unknown } | null>(null);
  const [name, setName] = useState("");
  const [check, setCheck] = useState<AppImport | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const read = async (f: File | undefined) => {
    setCheck(null); setError(null); setFile(null);
    if (!f) return;
    try { const data = JSON.parse(await f.text()); setFile({ name: f.name, data }); const c = await api.importApp(data, "", true); setCheck(c); setName(c.name); }
    catch (e) { setError(e instanceof SyntaxError ? "That file is not an exported app." : message(e)); }
  };
  const go = () => { if (!file) return; setBusy(true); setError(null);
    api.importApp(file.data, name, false).then((r) => r.app ? onDone(r.app) : setError("The app was not made."), (e) => { setBusy(false); setError(message(e)); }); };
  const needs = Object.entries(check?.needs ?? {}).filter(([, l]) => l.length);
  return <Dialog open title="Import an app" width={620} onClose={onClose}
    footer={<><Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={busy || !check || !!check.missing.length || !name.trim()} onClick={go}>{busy ? "Importing…" : "Import as a draft"}</Button></>}>
    {error && <p className="st-alert" role="alert">{error}</p>}
    <p>Brings over an app exported from another One CommandCenter, such as from Dev to Production. It arrives as a draft: nobody sees it until you publish it.</p>
    <Field label="Exported app file">{(id) => <input id={id} type="file" accept=".json,application/json" onChange={(e) => read(e.target.files?.[0])} />}</Field>
    {check && <>
      <Field label="Name" hint={check.name_taken ? "An app already has this name here; give it another" : undefined}>{(id) =>
        <TextInput id={id} value={name} maxLength={120} onChange={(e) => setName(e.target.value)} />}</Field>
      {needs.length > 0 && <div role="region" aria-label="What it needs"><strong>It needs</strong>
        <ul className="cc-app-changes">{needs.map(([k, l]) => <li key={k}>{(NEED_WORDS[k] ?? k) + ": " + l.join(", ")}</li>)}</ul></div>}
      {check.missing.length > 0 ? <p className="st-alert" role="alert">Missing here: {check.missing.map((m) => m.kind + " " + m.name).join(", ")}. Bring those over first, then import the app.</p>
        : <p className="cc-list-bulk" role="status">Everything it needs is here.</p>}
      {check.dropped.length > 0 && <p className="cc-none">Left out, as they are not on this One CommandCenter: {check.dropped.join(", ")}.</p>}
    </>}
  </Dialog>;
}

/** A14: how an app was used in the last 30 days: presses per day, by whom, which buttons, and its embed links. */
export function AppUsage({ api, app, onClose }: { api: CrApi; app: AppInfo; onClose: () => void }) {
  const [u, setU] = useState<AppUsageReport | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.appUsage(app.id).then(setU, (e) => setError(message(e))); }, [api, app.id]);
  const max = Math.max(1, ...(u?.days ?? []).map((d) => d.presses));
  const top = (title: string, l: { name: string; presses: number }[]) => <div><h3 className="cc-log-title">{title}</h3>
    {l.length ? <table className="cc-list-table" aria-label={title}><tbody>{l.map((x) => <tr key={x.name} className="is-static"><td>{x.name}</td><td>{x.presses}</td></tr>)}</tbody></table>
      : <p className="cc-none">None yet.</p>}</div>;
  return <Dialog open title={"Usage of " + app.name} width={760} onClose={onClose} footer={<Button kind="plain" onClick={onClose}>Close</Button>}>
    {error && <p className="st-alert" role="alert">{error}</p>}
    {!u && !error && <p className="cc-none" role="status">Loading…</p>}
    {u && <>
      <p><strong>{u.total}</strong> button presses in the last 30 days{u.last ? "; the last " + when(u.last) : ""}.</p>
      {u.days.length > 0 && <div className="cc-app-bars" role="img" aria-label={"Presses per day: " + u.days.map((d) => d.day + " " + d.presses).join(", ")}>
        {u.days.map((d) => <span key={d.day} title={d.day + ": " + d.presses} style={{ height: Math.max(2, Math.round(60 * d.presses / max)) }} />)}</div>}
      <div className="cc-grid2">{top("Who pressed most", u.people)}{top("Buttons pressed most", u.buttons)}</div>
      {u.embeds.length > 0 && <>
        <h3 className="cc-log-title">Embed links</h3>
        <table className="cc-list-table" aria-label="Embed link use"><thead><tr><th scope="col">Link</th><th scope="col">Uses</th><th scope="col">Last used</th></tr></thead>
          <tbody>{u.embeds.map((e) => <tr key={e.name} className="is-static"><td>{e.name}</td><td>{e.uses ?? 0}</td><td>{e.last_used ? when(e.last_used) : "Never"}</td></tr>)}</tbody></table></>}
    </>}
  </Dialog>;
}

/**
 * An app's embed links (G68, A15): each names the sites that may show the app in a frame, and may stop on a date, act
 * with a narrower role than the publisher and fill only some fields; its key is shown once. The chat app package puts
 * the link in a tab of a chat tool.
 */
export function EmbedLinks({ api, app, onClose, onNotice }: { api: CrApi; app: AppInfo; onClose: () => void; onNotice: (t: string) => void }) {
  const [list, setList] = useState<AppEmbed[] | null>(null);
  const [v, setV] = useState({ name: "", origins: "", expires: "", act_as: "", allowed: [] as string[] });
  const [made, setMade] = useState<AppEmbed & { key: string; path: string } | null>(null);
  const [roles, setRoles] = useState<string[] | null>(null);
  const [fields, setFields] = useState<{ name: string; label: string }[]>([]);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(() => { api.appEmbeds(app.id).then(setList, (e) => setError(message(e))); }, [api, app.id]);
  useEffect(() => { load(); }, [load]);
  useEffect(() => { principalDirectory(api).then((d) => setRoles(d.roles), () => setRoles(null)); }, [api]);
  useEffect(() => { api.app(app.id).then((a) => setFields((a.definition?.pages ?? []).flatMap((p) => p.components).filter((c) => c.kind === "input" && c.name)
    .map((c) => ({ name: c.name!, label: c.label || c.name! }))), () => setFields([])); }, [api, app.id]);
  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const make = () => api.makeAppEmbed(app.id, { name: v.name.trim(), origins: v.origins.split(/[\s,]+/).filter(Boolean), ...(v.expires ? { expires: v.expires } : {}),
    ...(v.act_as ? { act_as: v.act_as } : {}), ...(v.allowed.length ? { allowed_fields: v.allowed } : {}) })
    .then((r) => { setMade(r); setV({ name: "", origins: "", expires: "", act_as: "", allowed: [] }); setError(null); load(); }, (e) => setError(message(e)));
  const remove = (e: AppEmbed) => api.deleteAppEmbed(app.id, e.id).then(() => { onNotice("Removed the embed link " + e.name + "; pages using it stop working."); load(); }, (x) => setError(message(x)));
  const chat = () => made && api.chatPackage(app.id, made.id, made.key, origin).then((blob) => download(blob, fileName(app.name) + " chat app.zip"), (e) => setError(message(e)));
  const today = new Date().toISOString().slice(0, 10);
  return (
    <Dialog open title={"Embed links for " + app.name} width={900} onClose={onClose} footer={<Button kind="plain" onClick={onClose}>Close</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="cc-none">An embed link shows this app inside another site (a CRM, a service desk, a chat tool, an intranet) without signing in.
        Whoever has the link can use the app, so give it an end date and the narrowest role that does the job.
        Add fields to the link's query to fill them in, such as ?customer=ACME.</p>
      {made && <div className="cc-list-bulk" role="status">
        <span>The link for {made.name}, shown this once: copy it now.</span>
        <TextInput readOnly mono aria-label="Embed link" value={origin + made.path} onFocus={(e) => e.currentTarget.select()} />
        <Button kind="secondary" onClick={chat} title="A package that adds the link as a tab in a chat tool that takes app packages">Chat app package</Button>
        <Button kind="plain" onClick={() => setMade(null)}>Done</Button>
      </div>}
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Embed links">
          <thead><tr><th scope="col">Link</th><th scope="col">Sites</th><th scope="col">Acts as</th><th scope="col">Fields</th><th scope="col">Ends</th>
            <th scope="col">Uses</th><th scope="col">Made</th><th scope="col">Last used</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
          <tbody>
            {(list ?? []).map((e) => <tr key={e.id} className="is-static"><td>{e.name}{e.expired && <span className="cc-tag">ended</span>}</td>
              <td className="cc-clip" title={e.origins.join(" ")}>{e.origins.join(" ")}</td>
              <td>{e.act_as || <span className="cc-none">The publisher</span>}</td>
              <td className="cc-clip">{e.allowed_fields?.length ? e.allowed_fields.join(", ") : <span className="cc-none">All</span>}</td>
              <td>{e.expires ? when(e.expires) : <span className="cc-none">Never</span>}</td>
              <td>{e.uses ?? 0}</td>
              <td title={e.created_by ? "By " + e.created_by : undefined}>{when(e.created)}{e.created_by ? " by " + e.created_by : ""}</td>
              <td>{e.last_used ? when(e.last_used) : "Never"}</td>
              <td><Button kind="plain" aria-label={"Remove " + e.name} onClick={() => remove(e)}>Remove</Button></td></tr>)}
            {list && !list.length && <tr className="is-static"><td colSpan={9} className="cc-none">No embed links yet.</td></tr>}
          </tbody>
        </table>
      </div>
      <h3 className="cc-log-title">New embed link</h3>
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={80} placeholder="CRM account page" onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
        <Field label="Sites that may show it" hint="https:// addresses, separated by spaces; *. for every subdomain">{(id) =>
          <TextInput id={id} value={v.origins} placeholder="https://crm.acme.example https://*.intranet.acme.example" onChange={(e) => setV({ ...v, origins: e.target.value })} />}</Field>
        <Field label="Stops working after" hint="Empty: never">{(id) => <TextInput id={id} type="date" min={today} value={v.expires} onChange={(e) => setV({ ...v, expires: e.target.value })} />}</Field>
        <Field label="Acts as" hint="A role narrower than the publisher's; both must allow what a button does">{(id) => roles
          ? <Select id={id} value={v.act_as} onChange={(e) => setV({ ...v, act_as: e.target.value })} options={[{ value: "", label: "The publisher" }, ...roles.map((r) => ({ value: r, label: r }))]} />
          : <TextInput id={id} value={v.act_as} placeholder="Role name" onChange={(e) => setV({ ...v, act_as: e.target.value })} />}</Field>
      </div>
      {fields.length > 0 && <fieldset className="cc-app-multi"><legend>Fields the site may fill <span className="cc-none">(none ticked: all)</span></legend>
        {fields.map((f) => <label key={f.name} className="st-check-line"><input type="checkbox" checked={v.allowed.includes(f.name)}
          onChange={(e) => setV({ ...v, allowed: e.target.checked ? [...v.allowed, f.name] : v.allowed.filter((x) => x !== f.name) })} /> {f.label}</label>)}</fieldset>}
      <p><Button kind="primary" disabled={!v.name.trim() || !v.origins.trim()} onClick={make}>Make the link</Button></p>
    </Dialog>
  );
}
