import { readTextFile } from "../components/textFile";
import { useCallback, useEffect, useState } from "react";
import { CrFailure, type CrApi, type CrTeam, type CrUser, type GlobalValue, type GlobalsImport } from "../api/cr";
import { Button, Dialog, Field, HelpButton, Pager, Select, TextArea, TextInput, type HelpTopic, PageError, useListState, useRowsPerPage } from "../components";
import { UsedByLine, VersionHistory } from "./VersionHistory";
import { RefreshButton, RowMenu, rowClick, when } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { varRef } from "../studio/variables";
import { PageTabs, PageTitle } from "../shell/PageFrame";

/**
 * Manage > Shared Global values (reviewed 31 Oct 2026): each value with its type (text, number, true/false, list or
 * record), whether people may set their own ("can be changed"), and your own value. Agents read a
 * value as $global.name; a person's runs use their own value where they set one.
 * Review round 2 (31 Oct 2026): a menu per value (Edit, Set my own value, Copy the name, Delete asked first), your value on
 * one line, and rows you cannot open shown as such.
 */
type Kind = "text" | "number" | "boolean" | "date" | "json";
const KIND: Record<Kind, string> = { text: "Text", number: "Number", boolean: "True/false", date: "Date", json: "List or record (JSON)" };
const guess = (v: unknown): Kind => typeof v === "number" ? "number" : typeof v === "boolean" ? "boolean" : typeof v === "string" ? "text" : "json";
/** The value's kind: its type as the server checks it (gap round 2), else guessed from the value (values made before types). */
const kindOf = (v: unknown, type?: GlobalValue["type"]): Kind => type === "list" || type === "record" ? "json" : type && type !== "any" ? type as Kind : guess(v);
/** The type the server checks for a kind and value. */
const typeOf = (kind: Kind, value: unknown) => kind === "json" ? (Array.isArray(value) ? "list" : "record") : kind;
const show = (v: unknown) => v === undefined ? "" : typeof v === "string" ? v : JSON.stringify(v);
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const HELP: HelpTopic = { title: "Shared Global values", about: "Values every agent can read as $global.name, such as a folder or an address, "
  + "kept in one place. Where people may change a value, their runs use their own value.",
  items: [
    { name: "Create value", text: "Give it a name (letters, digits and _), a type and a value. The name cannot change later. "
      + "It needs the Manage shared global values permission." },
    { name: "Type", text: "Text, a number, true/false, or a list or record written as JSON, such as [1, 2] or {\"a\": 1}." },
    { name: "People may change", text: "When on, each person may set their own value and runs that run as them use it. "
      + "Turning it off removes everyone's own values." },
    { name: "Your value", text: "Your own value of a value people may change, or Uses the shared one when you have not set one." },
    { name: "Team values", text: "A value for a team (user group): runs that run as one of its members use it, unless the person set their own. "
      + "When someone is in several teams with a value, the first team by name counts." },
    { name: "Set my own value", text: "Type your own value; Use the shared one goes back to the shared value." },
    { name: "Show", text: "Every value, only those people may change, or only those you set your own value of." },
    { name: "Actions (⋯)", text: "Edit, set your own value, copy the name as $global.name to use in an agent, see earlier versions, or delete. "
      + "A value agents read cannot be deleted until they stop reading it; deleting removes everyone's own values too." },
    { name: "Earlier versions", text: "The last 50 values, who set them and when; Restore puts one back (also after a delete)." },
    { name: "Changing the type", text: "Team and personal values that no longer fit are counted first, and removed only when you confirm." },
    { name: "Export CSV and Import CSV", text: "Move shared values between environments: name, type, value, changeable, description. Import shows a preview first." },
  ] };

/** The value typed in, read by its kind; throws with a reason when it does not fit. */
function read(kind: Kind, text: string): unknown {
  if (kind === "text") return text;
  if (kind === "number") { if (text.trim() === "" || isNaN(Number(text))) throw new Error("The value is not a number."); return Number(text); }
  if (kind === "boolean") return text === "true";
  if (kind === "date") { if (!/^\d{4}-\d{2}-\d{2}(T[\d:.]+(Z|[+-]\d{2}:\d{2})?)?$/.test(text.trim())) throw new Error("The value is not a date (yyyy-MM-dd)."); return text.trim(); }
  try { return JSON.parse(text); } catch { throw new Error("The value is not JSON (a list like [1, 2] or a record like {\"a\": 1})."); }
}

const COLS: [string, string][] = [["Name in agents", "name"], ["Type", "type"], ["Value", ""], ["People may change", ""], ["Your value", ""], ["Last modified", "updated"]];

export function Globals({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<GlobalValue[] | null>(null);
  const [srv, setSrv] = useState<null | { total: number; all: number; changeable: number }>(null);
  const [error, setError] = useState<string | null>(null);
  // manage review SD9: search, filters, sort and page in the address and on the server
  const filters = useListState({ page: "globals", keys: ["q", "only", "type", "sort", "page"], text: ["q"] });
  const f = filters.values;
  const [size, setSize] = useRowsPerPage("globals", 50);
  const [dialog, setDialog] = useState<null | { kind: "edit"; g: GlobalValue | null } | { kind: "mine"; g: GlobalValue } | { kind: "history"; g: GlobalValue } | { kind: "import" }>(null);
  const manage = user.permissions.includes("globals.manage");
  const [ask, setAsk] = useState<GlobalValue | null>(null);   // a value to delete, asked first
  const params = { q: (f.q ?? "").trim(), only: f.only ?? "", type: f.type ?? "", sort: f.sort ?? "", offset: String((filters.page - 1) * size), limit: String(size) };
  const paramKey = JSON.stringify(params);
  const load = useCallback(async () => {
    try {
      const r = await api.globalsPage(JSON.parse(paramKey));
      setList(r.globals ?? []); setError(null);
      setSrv(typeof r.total === "number" ? { total: r.total, all: r.all ?? r.total, changeable: r.changeable ?? 0 } : null);
    } catch (e) { setError(message(e)); }
  }, [api, paramKey]);
  useEffect(() => { if (!params.q) { load(); return; } const t = setTimeout(load, 300); return () => clearTimeout(t); }, [load]);   // eslint-disable-line react-hooks/exhaustive-deps
  const rows = list ?? [];

  const openOf = (g: GlobalValue) => manage ? { kind: "edit" as const, g } : g.changeable ? { kind: "mine" as const, g } : null;
  const copy = (g: GlobalValue) => (navigator.clipboard?.writeText(varRef("global." + g.name)) ?? Promise.reject(new Error("no clipboard")))
    .then(() => onNotice("Copied $global." + g.name + "."), () => setError("Copying is not allowed here: type $global." + g.name + " in the agent."));
  const del = (g: GlobalValue) => api.deleteGlobal(g.name).then(() => { onNotice("Deleted $global." + g.name + "."); setAsk(null); load(); }, (e) => setError(message(e)));
  const rowMenu = (g: GlobalValue) => [
    ...(manage ? [{ key: "edit", label: "Edit", onSelect: () => setDialog({ kind: "edit", g }) }] : []),
    ...(g.changeable ? [{ key: "mine", label: "Set my own value", onSelect: () => setDialog({ kind: "mine", g }) }] : []),
    { key: "copy", label: "Copy the name", onSelect: () => { copy(g); } },
    ...(manage ? [{ key: "history", label: "Earlier versions", onSelect: () => setDialog({ kind: "history", g }) },
      { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setAsk(g) }] : []),
  ];

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-glob-title">
      <header className="cc-list-head">
        <PageTitle id="cc-glob-title" name="Shared Global values" />
        <HelpButton topic={HELP} /><PageIntro k="page:globals" />
        {srv && <span className="cc-list-count">{srv.all} shared value{srv.all === 1 ? "" : "s"} · {srv.changeable} people may change</span>}
        <span className="ov-fill" />
        {manage && <Button kind="primary" onClick={() => setDialog({ kind: "edit", g: null })}>Create value</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
      <div className="cc-list-filters" role="group" aria-label="Filters">
        <span className="cc-list-search"><TextInput type="search" aria-label="Search shared values" placeholder="Search names, values and descriptions" value={f.q ?? ""} onChange={(e) => filters.set({ q: e.target.value })} /></span>
        <span className="cc-chip"><Select aria-label="Show" value={f.only ?? ""} onChange={(e) => filters.set({ only: e.target.value })} options={[{ value: "", label: "Every value" }, { value: "changeable", label: "People may change" }, { value: "mine", label: "I set my own" }]} /></span>
        <span className="cc-chip"><Select aria-label="Type" value={f.type ?? ""} onChange={(e) => filters.set({ type: e.target.value })}
          options={[{ value: "", label: "Every type" }, ...["text", "number", "boolean", "date", "list", "record", "any"].map((t) => ({ value: t, label: t === "boolean" ? "True/false" : t === "any" ? "Not typed" : t[0].toUpperCase() + t.slice(1) }))]} /></span>
      </div>
      <div className="cc-list-right" role="toolbar" aria-label="List tools">
        <a className="ui-btn ui-btn-plain" href={api.globalsExportUrl()} download="shared-values.csv">Export CSV</a>
        {manage && <Button kind="plain" onClick={() => setDialog({ kind: "import" })}>Import CSV</Button>}
        <RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {ask && <div className="cc-list-bulk" role="alert"><span>Delete $global.{ask.name}? Everyone's own values of it go too.<UsedByLine noun="value" load={() => api.globalUsedBy(ask.name)} /></span>
          <Button kind="danger" onClick={() => del(ask)}>Delete</Button><Button kind="plain" onClick={() => setAsk(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Shared values list">
          <thead><tr>{COLS.map(([label, k]) => { if (!k || !srv) return <th key={label} scope="col">{label}</th>;
            const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
            return <th key={label} scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
              <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label.toLowerCase()}
                onClick={() => filters.set({ sort: on && !desc ? "-" + k : on ? "" : k })}>{label}</button></th>; })}
            <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>
            {rows.map((g) => (
              <tr key={g.name} className={openOf(g) ? undefined : "is-static"} onClick={rowClick(() => setDialog(openOf(g)))}>
                <td className="ui-mono" title={g.description || undefined}>$global.{g.name}</td><td>{KIND[kindOf(g.value, g.type)]}</td>
                <td className="ui-mono cc-break">{show(g.value)}{(g.team_count ?? g.team_values?.length) ? <span className="cc-none"> · {g.team_count ?? g.team_values?.length} team value{(g.team_count ?? g.team_values?.length) === 1 ? "" : "s"}</span> : null}</td>
                <td>{g.changeable ? "Yes" : "No"}</td>
                <td className="cc-clip">{!g.changeable ? <span className="cc-none">–</span> : g.my_value === undefined ? <span className="cc-none">Uses the shared one</span> : <span className="ui-mono">{show(g.my_value)}</span>}</td>
                <td>{when(g.updated)}{g.updated_by ? " by " + g.updated_by : ""}</td>
                <td className="cc-list-menu"><RowMenu label={"Actions for $global." + g.name} items={rowMenu(g)} /></td>
              </tr>
            ))}
            {list && !rows.length && <tr className="is-static"><td colSpan={7} className="cc-none">{(srv?.all ?? 0) ? "No values match." : "No shared values yet. Press Create value to keep a setting (an address, a folder, a limit) that every agent reads as $global.name$."}</td></tr>}
            {!list && !error && <tr className="is-static"><td colSpan={7} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
        {list && <Pager total={srv ? srv.total : rows.length} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} />}</div>
      {dialog?.kind === "edit" && <EditGlobal key={dialog.g?.name ?? "new"} api={api} g={dialog.g} onClose={() => setDialog(null)} onSaved={(t) => { onNotice(t); setDialog(null); load(); }} />}
      {dialog?.kind === "mine" && <MyValue api={api} g={dialog.g} onClose={() => setDialog(null)} onSaved={(t) => { onNotice(t); setDialog(null); load(); }} />}
      {dialog?.kind === "history" && <Dialog open title={"Earlier versions of $global." + dialog.g.name} width={720} onClose={() => setDialog(null)} footer={<Button kind="plain" onClick={() => setDialog(null)}>Close</Button>}>
        <VersionHistory load={() => api.globalHistory(dialog.g.name)} restore={(v) => api.restoreGlobal(dialog.g.name, v.id, true)} show={(v) => show((v as { value?: unknown } | null)?.value)}
          onRestored={() => { onNotice("Restored $global." + dialog.g.name + "."); setDialog(null); load(); }} />
      </Dialog>}
      {dialog?.kind === "import" && <ImportGlobals api={api} onClose={() => setDialog(null)} onDone={(t) => { onNotice(t); setDialog(null); load(); }} />}
    </section>
  );
}

/** SD9: shared values from a CSV file (the export's columns): a preview row by row, then the rows without errors are saved. */
function ImportGlobals({ api, onClose, onDone }: { api: CrApi; onClose: () => void; onDone: (t: string) => void }) {
  const [text, setText] = useState("");
  const [preview, setPreview] = useState<GlobalsImport | null>(null);
  const [error, setError] = useState<string | null>(null);
  const read = (file?: File) => { if (file) readTextFile(file).then((t) => { setText(t); setPreview(null); }, (e) => setError(message(e))); };
  const check = () => api.importGlobals(text, false).then((r) => { setPreview(r); setError(null); }, (e) => setError(message(e)));
  const apply = () => api.importGlobals(text, true).then((r) => r.errors ? (setPreview(r), setError(r.errors + " row(s) were not saved; " + r.saved + " saved.")) : onDone("Imported " + r.saved + " shared value(s)."), (e) => setError(message(e)));
  const good = preview ? preview.rows.filter((r) => !r.error).length : 0;
  return <Dialog open title="Import shared values" width={680} onClose={onClose} footer={<>
    <span className="st-bar-fill" /><Button kind="plain" onClick={onClose}>Cancel</Button>
    <Button kind="secondary" disabled={!text.trim()} onClick={check}>Preview</Button>
    <Button kind="primary" disabled={!preview || !good} onClick={apply}>Import {good} row{good === 1 ? "" : "s"}</Button></>}>
    {error && <p className="st-alert" role="alert">{error}</p>}
    <p className="cc-list-hint">Columns: name, type, value, changeable, description (as Export CSV writes them). A name that exists is changed; a new one is created.</p>
    <Field label="CSV file">{(id) => <input id={id} type="file" accept=".csv,text/csv" onChange={(e) => read(e.target.files?.[0])} />}</Field>
    <Field label="Or paste the CSV">{(id) => <TextArea id={id} rows={5} value={text} onChange={(e) => { setText(e.target.value); setPreview(null); }} />}</Field>
    {preview && <table className="cc-list-table" aria-label="Import preview"><thead><tr><th scope="col">Row</th><th scope="col">Name</th><th scope="col">What happens</th></tr></thead>
      <tbody>{preview.rows.map((r) => <tr key={r.row} className="is-static"><td>{r.row}</td><td className="ui-mono">{r.name}</td>
        <td>{r.error ? <span className="cc-err">{r.error}</span> : r.action === "create" ? "Created" : "Changed"}</td></tr>)}</tbody></table>}
  </Dialog>;
}

/** One value's input by its kind: text, number, true/false or JSON. */
function ValueInput({ kind, text, onChange, label }: { kind: Kind; text: string; onChange: (t: string) => void; label: string }) {
  return <Field label={label}>{(id) => kind === "boolean" ? <Select id={id} value={text === "true" ? "true" : "false"} onChange={(e) => onChange(e.target.value)} options={[{ value: "true", label: "True" }, { value: "false", label: "False" }]} />
    : kind === "date" ? <TextInput id={id} type="date" value={text.slice(0, 10)} onChange={(e) => onChange(e.target.value)} />
    : kind === "json" ? <TextArea id={id} rows={4} value={text} placeholder='["a", "b"]  or  {"a": 1}' onChange={(e) => onChange(e.target.value)} />
      : <TextInput id={id} type={kind === "number" ? "number" : "text"} value={text} onChange={(e) => onChange(e.target.value)} />}</Field>;
}

function EditGlobal({ api, g, onClose, onSaved }: { api: CrApi; g: GlobalValue | null; onClose: () => void; onSaved: (t: string) => void }) {
  const [name, setName] = useState(g?.name ?? "");
  const [kind, setKind] = useState<Kind>(g ? kindOf(g.value, g.type) : "text");
  const [text, setText] = useState(g ? (kindOf(g.value, g.type) === "json" ? JSON.stringify(g.value, null, 2) : show(g.value)) : "");
  const [changeable, setChangeable] = useState(g?.changeable ?? false);
  const [description, setDescription] = useState(g?.description ?? "");
  const [error, setError] = useState<string | null>(null);
  const [confirm, setConfirm] = useState(false);
  // SD3: a change that would remove team or personal values (a new type, or no own values any more) is confirmed first, with the server's count
  const [drop, setDrop] = useState<string | null>(null);
  const save = (confirmDrop = false) => { try {
    const v = read(kind, text), b = { value: v, changeable, type: typeOf(kind, v), description: description.trim() };
    (g ? api.updateGlobal(g.name, { ...b, confirm_drop: confirmDrop }) : api.createGlobal({ name: name.trim(), ...b }))
      .then(() => onSaved("Saved $global." + name.trim() + "."), (e) => { if (e instanceof CrFailure && e.code === "CR.CONFIRM") { setDrop(e.error.message); setError(null); } else setError(message(e)); });
  } catch (e) { setError(message(e)); } };
  return (
    <Dialog open title={g ? "Shared value " + g.name : "Create shared value"} width={560} onClose={onClose} footer={<>
      {g && <Button kind="danger" onClick={() => setConfirm(true)}>Delete</Button>}
      <span className="st-bar-fill" /><Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!/^[A-Za-z_][A-Za-z0-9_]{0,79}$/.test(name.trim())} onClick={() => save()}>{g ? "Save changes" : "Create value"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {drop && <div className="st-alert" role="alert"><span>{drop}.</span>
        <Button kind="danger" onClick={() => { setDrop(null); save(true); }}>Save and remove them</Button><Button kind="plain" onClick={() => setDrop(null)}>Keep them</Button></div>}
      {confirm && <div className="st-alert" role="alert"><span>Delete {g!.name}? Everyone's own values of it go too.<UsedByLine noun="value" load={() => api.globalUsedBy(g!.name)} /></span>
        <Button kind="danger" onClick={() => api.deleteGlobal(g!.name).then(() => onSaved("Deleted $global." + g!.name + "."), (e) => setError(message(e)))}>Delete</Button>
        <Button kind="plain" onClick={() => setConfirm(false)}>Cancel</Button></div>}
      <div className="cc-grid2">
        <Field label="Name (letters, digits and _)">{(id) => <TextInput id={id} value={name} disabled={!!g} placeholder="reports_folder" onChange={(e) => setName(e.target.value)} />}</Field>
        <Field label="Type">{(id) => <Select id={id} value={kind} onChange={(e) => { setKind(e.target.value as Kind); setText(e.target.value === "boolean" ? "false" : ""); }} options={Object.entries(KIND).map(([value, label]) => ({ value, label }))} />}</Field>
      </div>
      <ValueInput kind={kind} text={text} onChange={setText} label="Value" />
      <Field label="Description (what it is for)">{(id) => <TextInput id={id} value={description} maxLength={500} onChange={(e) => setDescription(e.target.value)} />}</Field>
      <label className="st-check-line"><input type="checkbox" checked={changeable} onChange={(e) => setChangeable(e.target.checked)} /> People may set their own value (their runs use it instead)</label>
      {g?.changeable && !changeable && <p className="st-muted">Turning this off removes everyone's own values.</p>}
      <p className="cc-list-hint">Agents read it as <code>$global.{name || "name"}</code>.</p>
      {g && <TeamValues api={api} g={g} kind={kind} onError={setError} />}
    </Dialog>
  );
}

/** Values per team (user group) of a shared value: added, changed or removed at once. */
function TeamValues({ api, g, kind, onError }: { api: CrApi; g: GlobalValue; kind: Kind; onError: (e: string | null) => void }) {
  const [teams, setTeams] = useState<CrTeam[]>([]);
  const [rows, setRows] = useState(g.team_values ?? []);
  // SD9: the list counts team values; the dialog asks for them
  useEffect(() => { if (!g.team_values) api.globalTeams(g.name).then(setRows, (e) => onError(message(e))); }, [api, g]);   // eslint-disable-line react-hooks/exhaustive-deps
  const [team, setTeam] = useState("");
  const [text, setText] = useState(kind === "boolean" ? "false" : "");
  useEffect(() => { api.teams().then(setTeams, () => setTeams([])); }, [api]);
  const free = teams.filter((t) => !rows.some((r) => r.team_id === t.id));
  const add = () => { try {
    const v = read(kind, text);
    api.setTeamGlobal(g.name, team, v).then(() => { setRows([...rows, { team_id: team, team_name: teams.find((t) => t.id === team)?.name ?? team, value: v }]); setTeam(""); setText(kind === "boolean" ? "false" : ""); onError(null); },
      (e) => onError(message(e)));
  } catch (e) { onError(message(e)); } };
  const remove = (id: string) => api.clearTeamGlobal(g.name, id).then(() => setRows(rows.filter((r) => r.team_id !== id)), (e) => onError(message(e)));
  return <fieldset className="cc-guard-models"><legend>Team values</legend>
    <p className="cc-list-hint">Runs of a team's members use its value, unless the person set their own.</p>
    <ul className="cc-policy-folders" aria-label="Team values">
      {rows.map((r) => <li key={r.team_id}><span className="cc-tag">{r.team_name}</span> <span className="ui-mono">{show(r.value)}</span> <Button kind="plain" onClick={() => remove(r.team_id)}>Remove</Button></li>)}
      {!rows.length && <li className="cc-none">No team values: everyone uses the shared value (or their own).</li>}
    </ul>
    {free.length > 0 && <div className="cc-inline">
      <Select aria-label="Team" value={team} onChange={(e) => setTeam(e.target.value)} options={[{ value: "", label: "Choose a team" }, ...free.map((t) => ({ value: t.id, label: t.name }))]} />
      {team && <ValueInput kind={kind} text={text} onChange={setText} label="Team's value" />}
      <Button kind="secondary" disabled={!team} onClick={add}>Add team value</Button>
    </div>}
  </fieldset>;
}

/** A person's own value of a value people may change; their runs use it instead of the shared one. */
function MyValue({ api, g, onClose, onSaved }: { api: CrApi; g: GlobalValue; onClose: () => void; onSaved: (t: string) => void }) {
  const kind = kindOf(g.value, g.type);
  const start = g.my_value !== undefined ? g.my_value : g.value;
  const [text, setText] = useState(kind === "json" ? JSON.stringify(start, null, 2) : show(start));
  const [error, setError] = useState<string | null>(null);
  const save = () => { try { api.setMyGlobal(g.name, read(kind, text)).then(() => onSaved("Saved your value of $global." + g.name + "."), (e) => setError(message(e))); } catch (e) { setError(message(e)); } };
  return (
    <Dialog open title={"Your value of " + g.name} width={520} onClose={onClose} footer={<>
      {g.my_value !== undefined && <Button kind="secondary" onClick={() => api.clearMyGlobal(g.name).then(() => onSaved("Your runs use the shared $global." + g.name + " again."), (e) => setError(message(e)))}>Use the shared one</Button>}
      <span className="st-bar-fill" /><Button kind="primary" onClick={save}>Save my value</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="cc-list-hint">Shared value: <span className="ui-mono">{show(g.value)}</span>. Runs that run as you use your value instead.</p>
      <ValueInput kind={kind} text={text} onChange={setText} label={"Your value (" + KIND[kind].toLowerCase() + ")"} />
    </Dialog>
  );
}
