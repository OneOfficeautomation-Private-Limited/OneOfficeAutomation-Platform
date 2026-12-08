import { errorText } from "../api/client";
import { useEffect, useRef, useState, type ReactNode } from "react";
import type { Flow, FsEntry, FsListing, OpenWindow, OutsideToolEntry, StudioApi, VaultCredentialRef } from "../api/client";
import { BrowseButton, Button, Icon, IconButton, PathRow, PickerDialog, Select, TextInput, type BrowseSource } from "../components";
import { showValue } from "./flowEdit";
import { RepoFileBrowser, withRepoFile } from "./RepoFiles";
import { CommitInput } from "./ValueSources";
import { FileRuleEditor, isSelection } from "./FileRules";
import { ListEditor, PairsEditor, useVars } from "./VariablesPanel";

/**
 * Step fields by kind (docs/research/input-help-check.md): the help each kind of field gives besides typing. A value
 * or a variable for yes/no, dates, lists and dictionaries; Browse for files and folders; the vault for credentials;
 * the open windows for a window. Each one changes the shared field control, so every command with such a field has it.
 */

type FieldProps = { id: string; name: string; value: unknown; fallback: string; onCommit: (v: unknown) => void; apply: (text: string, flow: Flow) => Flow };

const isVarText = (v: unknown) => typeof v === "string" && /^\s*\$/.test(v);
const isCalc = (v: unknown) => !!v && typeof v === "object" && !Array.isArray(v) && typeof (v as { expr?: unknown }).expr === "string" && Object.keys(v as object).length === 1;

/** A choice of where a value comes from, as a row of buttons (Yes / No / Variable, Value / Variable, ...). */
function SourceSwitch<T extends string>({ label, value, options, onChange }: { label: string; value: T; options: [T, string][]; onChange: (v: T) => void }) {
  return <div className="st-seg" role="radiogroup" aria-label={label}>
    {options.map(([k, t]) => <button key={k} type="button" role="radio" aria-checked={value === k} className="st-seg-btn" onClick={() => onChange(k)}>{t}</button>)}
  </div>;
}

/** The variable side of a field: the text box with the variable list ({x}, Ctrl+Space or $). */
function VariableBox({ id, name, value, want, placeholder, onCommit, apply }: { id: string; name: string; value: unknown; want: string; placeholder: string;
  onCommit: (v: unknown) => void; apply: (text: string, flow: Flow) => Flow }) {
  const text = isCalc(value) ? (value as { expr: string }).expr : typeof value === "string" ? value : "";
  return <CommitInput key={"var" + text} id={id} mono want={want} initial={text} placeholder={placeholder} nameHint={name}
    onCommit={(t) => onCommit(t.trim() === "" ? undefined : t.trim())} apply={apply} />;
}

// ------------------------------------------------------------------ yes / no

/** Words in an option's name that say it replaces or removes something (a ticked box turns red), or adds something (green). */
const DANGER_WORDS = /(^|_)(overwrite|replace|replace_existing|delete|remove|force|permanent|permanently|purge|clear|kill|discard|drop|wipe|truncate|expunge|unlink|destroy)(_|$)/;
const ADD_WORDS = /(^|_)(create|add|insert|append)(_|$)/;

/** How a ticked Yes/No option is coloured: the toolkit's own tone, else from its name. */
export const toneOf = (name: string, tone?: string): "danger" | "add" | "plain" =>
  tone === "danger" || tone === "add" || tone === "plain" ? tone : DANGER_WORDS.test(name) ? "danger" : ADD_WORDS.test(name) ? "add" : "plain";

/**
 * A Yes/No option as one tick box with its label in words (picked design A, 21 Nov 2026): red when ticked if it
 * replaces or removes something, green if it adds or creates, blue otherwise, with a word tag so colour is never the
 * only signal. {x} switches it to a Boolean variable and back. Left alone it shows the command's default, unticked or
 * ticked, without storing anything.
 */
export function TickField({ id, name, label, value, defaultValue, tone, info, onCommit, apply }: { id: string; name: string; label: string; value: unknown;
  defaultValue?: unknown; tone?: string; info?: string; onCommit: (v: unknown) => void; apply: (text: string, flow: Flow) => Flow }) {
  const literal = value === undefined || typeof value === "boolean";
  const [asVariable, setAsVariable] = useState(!literal);
  const [help, setHelp] = useState(false);
  const checked = typeof value === "boolean" ? value : defaultValue === true;
  const kind = toneOf(name, tone);
  const words = label.replace(/ \*$/, "");
  return <div className="st-tick-field">
    {asVariable
      ? <div className="st-tick-row"><label htmlFor={id} className="st-tick-label">{words}</label>
          <VariableBox id={id} name={name} value={value} want="Boolean" placeholder="$isReady$" onCommit={onCommit} apply={apply} />
          <button type="button" className="st-tick-x" title="Back to a tick box" aria-label={"Use a tick box for " + words}
            onClick={() => { setAsVariable(false); if (!literal) onCommit(undefined); }}>&#9745;</button></div>
      : <div className={"st-tick-row tone-" + kind + (checked ? " is-on" : "")}>
          <input id={id} type="checkbox" className="st-tick" checked={checked} onChange={(e) => onCommit(e.target.checked)}
            title={value === undefined ? "Default: " + (defaultValue === true ? "on" : "off") : undefined} />
          <label htmlFor={id} className="st-tick-label">{words}</label>
          {checked && kind === "danger" && <span className="st-tick-tag tone-danger">replaces</span>}
          {checked && kind === "add" && <span className="st-tick-tag tone-add">adds</span>}
          {info && <button type="button" className="ui-info" aria-label={"About " + words} aria-expanded={help} title={info} onClick={() => setHelp(!help)}>i</button>}
          <span className="st-tick-gap" />
          <button type="button" className="st-tick-x" title="Take it from a variable" aria-label={"Take " + words + " from a variable"} onClick={() => setAsVariable(true)}>{"{x}"}</button>
        </div>}
    {help && info && !asVariable && <div className="ui-field-hint st-tick-help" role="note">{info}</div>}
  </div>;
}

/** Yes, No, or a Boolean variable, for places that have no label row of their own (a tick box with the field's name). */
export function BoolField({ id, name, value, fallback, onCommit, apply }: FieldProps) {
  const label = name.charAt(0).toUpperCase() + name.slice(1).replace(/_/g, " ");
  return <TickField id={id} name={name} label={label} value={value} defaultValue={/on|yes|true/i.test(fallback) ? true : undefined} onCommit={onCommit} apply={apply} />;
}

// ------------------------------------------------------------------ date and time

const ISO = /^\d{4}-\d{2}-\d{2}(T\d{2}:\d{2}(:\d{2})?)?$/;

/** A date and time from a calendar, or a variable (or text such as an expression). */
export function DateField({ id, name, value, onCommit, apply }: FieldProps) {
  const literal = typeof value === "string" && ISO.test(value.trim());
  const [mode, setMode] = useState<"date" | "variable">(value === undefined || literal ? "date" : "variable");
  return <div className="st-source">
    <SourceSwitch label="Date and time or a variable" value={mode} options={[["date", "Date and time"], ["variable", "Variable"]]} onChange={setMode} />
    {mode === "date"
      ? <TextInput id={id} aria-label="Date and time" type="datetime-local" step="1" key={"d" + String(literal ? value : "")}
          defaultValue={literal ? String(value).slice(0, 19) : ""}
          onChange={(e) => onCommit(e.target.value ? (e.target.value.length === 16 ? e.target.value + ":00" : e.target.value) : undefined)} />
      : <VariableBox id={id} name={name} value={value} want="DateTime" placeholder="$dueDate$" onCommit={onCommit} apply={apply} />}
  </div>;
}

// ------------------------------------------------------------------ list, dictionary, table

/** A list or dictionary typed in item by item (or key by key), or a variable; a table as JSON. Kept when the editor is left. */
export function CollectionField({ id, name, type, value, onCommit, apply }: FieldProps & { type: "List" | "Dictionary" | "Table" }) {
  const isValue = value !== undefined && typeof value === "object" && !isCalc(value);
  const [mode, setMode] = useState<"value" | "variable">(isValue || value === undefined ? "value" : "variable");
  const latest = useRef<unknown>(value);
  const keep = () => { if (JSON.stringify(latest.current) !== JSON.stringify(value)) onCommit(latest.current); };
  const editor: ReactNode = type === "List"
    ? <ListEditor value={Array.isArray(value) ? value : []} onChange={(l) => { latest.current = l.length ? l : undefined; }} />
    : type === "Dictionary"
      ? <PairsEditor value={isValue && !Array.isArray(value) ? value as Record<string, unknown> : {}} onChange={(o) => { latest.current = Object.keys(o).length ? o : undefined; }} />
      : <CommitInput id={id} mono initial={isValue ? JSON.stringify(value) : ""} placeholder='{"columns": ["Name"], "rows": [["Ada"]]}'
          onCommit={(t) => { try { onCommit(t.trim() ? JSON.parse(t) : undefined); } catch { onCommit(t); } }} />;
  return <div className="st-source">
    <SourceSwitch label={type + " or a variable"} value={mode} options={[["value", type], ["variable", "Variable"]]} onChange={setMode} />
    {mode === "value"
      ? <div className="st-source-value" onBlur={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node | null)) keep(); }}>{editor}</div>
      : <VariableBox id={id} name={name} value={value} want={type} placeholder={"$my" + type + "$"} onCommit={onCommit} apply={apply} />}
  </div>;
}

// ------------------------------------------------------------------ files and folders

/**
 * A path typed in (with the variable list), or chosen with Browse… on its right, as AA's file fields (pickers, 14 Nov
 * 2026): on this computer, or (files) one kept in One CommandCenter (F1, as AA's Control Room file), which is also added
 * to the agent's files, so the runner gets it before the run.
 */
export function FileField({ id, name, value, fallback, onCommit, apply, folder, rules = false }: FieldProps & { folder: boolean; rules?: boolean }) {
  const vars = useVars();
  const text = typeof value === "string" ? value : value === undefined || isSelection(value) ? "" : showValue(value);
  const inRepo = !!vars?.flow.files?.includes(text);
  // one file field everywhere (design picked 21 Nov 2026): an exact path, name rules (a regular expression is one
  // kind of rule), or a variable; a field of a command that works on many files offers the rules
  const [mode, setMode] = useState<"path" | "rule" | "variable">(isSelection(value) ? "rule" : isVarText(value) ? "variable" : "path");
  const choose = (m: typeof mode) => {
    setMode(m);
    if (m === "rule" && !isSelection(value)) onCommit({ $files: { folder: text && !isVarText(text) ? text.replace(/[\\/][^\\/]*\.[^\\/]+$/, "") : "", rules: [{ what: "name", op: "starts", value: "" }], all: true } });
    if (m !== "rule" && isSelection(value)) onCommit(undefined);
  };
  if (rules && !folder) return <div className="st-file-field">
    <SourceSwitch label="Exact path, name rule or a variable" value={mode} options={[["path", "Exact path"], ["rule", "Name rule"], ["variable", "Variable"]]} onChange={choose} />
    {mode === "rule" && isSelection(value)
      ? <FileRuleEditor id={id} value={value.$files} onCommit={(s) => onCommit({ $files: s })}
          browse={(start, pick) => <PathBrowse folder start={start} repo={false} onPick={(p) => pick(p)} />} />
      : mode === "variable"
        ? <VariableBox id={id} name={name} value={value} want="File" placeholder="$file$" onCommit={onCommit} apply={apply} />
        : <PathRow>
            <CommitInput key={"f" + text} id={id} initial={text} placeholder={fallback || "C:\\Folder\\file.xlsx"} want="File" nameHint={name}
              onCommit={(t) => onCommit(t === "" ? undefined : t)} apply={apply} />
            <PathBrowse folder={false} start={text} onPick={(p, fromRepo) => {
              if (fromRepo && vars && apply) vars.edit(withRepoFile(apply(p, vars.flow), p)); else onCommit(p);
            }} />
          </PathRow>}
    {inRepo && mode === "path" && <div className="ui-field-hint">A file from One CommandCenter: the runner gets it with the agent.</div>}
  </div>;
  return <div className="st-file-field">
    <PathRow>
      <CommitInput key={"f" + text} id={id} initial={text} placeholder={fallback || (folder ? "C:\\Folder or $folder$" : "C:\\Folder\\file.xlsx or $file$")} want="File"
        nameHint={name} onCommit={(t) => onCommit(t === "" ? undefined : t)} apply={apply} />
      <PathBrowse folder={folder} start={isVarText(text) ? "" : text} onPick={(p, fromRepo) => {
        if (fromRepo && vars && apply) vars.edit(withRepoFile(apply(p, vars.flow), p)); else onCommit(p);
      }} />
    </PathRow>
    {inRepo && <div className="ui-field-hint">A file from One CommandCenter: the runner gets it with the agent.</div>}
  </div>;
}

/**
 * Whether a File field takes a folder (Browse… then chooses a folder): its name ends in folder, directory or dir, or
 * it belongs to a Folder command (address: the command, condition or loop type, e.g. ooa.folder/exists).
 */
export const isFolderField = (address: string, name: string) =>
  /(^|_)(folder|directory|dir)$/.test(name) || (address.includes("ooa.folder/") && name !== "shortcut");

/**
 * Browse… for a path (pickers, 14 Nov 2026): This computer (OneAgentStudio runs here) and, for a file in an agent being
 * edited, One CommandCenter. The caller decides what a chosen path does; fromRepo says it came from One CommandCenter.
 */
export function PathBrowse({ folder, start, onPick, api, repo = true }:
  { folder: boolean; start: string; onPick: (path: string, fromRepo: boolean) => void; api?: StudioApi; repo?: boolean }) {
  const vars = useVars();
  const [open, setOpen] = useState<"here" | "repo" | null>(null);
  const studio = api ?? vars?.api;
  // item 4 (21 Nov 2026): Windows' own Open / Select folder dialog; the in-page list only when Windows cannot show it
  const here = () => {
    if (!studio?.fsPick) { setOpen("here"); return; }
    studio.fsPick(folder, start).then((r) => { if (r.path) onPick(r.path, false); }, () => setOpen("here"));
  };
  const sources: BrowseSource[] = [{ key: "here", label: "This computer", description: folder ? "A folder on this computer (Windows' dialog)" : "A file on this computer (Windows' dialog)", onSelect: here }];
  if (!folder && repo && vars) sources.push({ key: "repo", label: "One CommandCenter", description: "A file kept there: the runner gets it with the agent", onSelect: () => setOpen("repo") });
  return <>
    <BrowseButton sources={sources} />
    {open === "here" && <FileBrowser api={api} folder={folder} start={start} onPick={(p) => { setOpen(null); onPick(p, false); }} onClose={() => setOpen(null)} />}
    {open === "repo" && <RepoFileBrowser onClose={() => setOpen(null)} onPick={(p) => { setOpen(null); onPick(p, true); }} />}
  </>;
}

/**
 * Browse this computer's folders (OneAgentStudio runs here): drives, the home folder and the workspace first; a file
 * is chosen with a click, a folder with "Use this folder".
 */
export function FileBrowser({ folder, start, onPick, onClose, api: given }: { folder: boolean; start: string; onPick: (path: string) => void; onClose: () => void; api?: StudioApi }) {
  const vars = useVars();
  const api = given ?? vars?.api;
  const [at, setAt] = useState<FsListing | null>(null);
  const [error, setError] = useState<string | null>(null);
  const go = (path: string) => {
    if (!api) return;
    setError(null);
    api.fsList(path).then(setAt, (e) => setError(errorText(e)));
  };
  useEffect(() => { go(start ? start.replace(/[\\/][^\\/]*\.[^\\/]+$/, "") : ""); }, []);   // eslint-disable-line react-hooks/exhaustive-deps
  const entries: FsEntry[] = at?.entries ?? [];
  const [q, setQ] = useState("");
  const f = q.trim().toLowerCase();
  const shown = f ? entries.filter((e) => e.name.toLowerCase().includes(f)) : entries;
  const here = at?.path ? at.path.split(/[\\/]/).filter(Boolean).pop() ?? at.path : "Places";
  // item 3 of the fix list of 27 Nov 2026, round 2 (3c): the shared picker layout; the places on the left
  return (
    <PickerDialog id="this-computer" title={folder ? "Choose a folder" : "Choose a file"} width={760} height={520} onClose={onClose}
      chosen={at?.path || undefined} chooseLabel="Use this folder" canChoose={!!at?.path} onChoose={() => at?.path && onPick(at.path)}
      top={error && <p className="st-alert" role="alert">{error}</p>}
      search={{ value: q, onChange: setQ, label: "Find in " + here }}
      count={shown.length + (shown.length === 1 ? " item" : " items")}
      sideLabel="Places"
      side={<div className="st-fs-places">
        {(at?.places ?? []).map((p) => <button key={p.path} type="button" className="st-fs-place" title={p.path} onClick={() => { setQ(""); go(p.path); }}>
          <Icon name="folder" size={14} /><span>{p.name}</span></button>)}
      </div>}>
      {at?.path && <div className="st-row-tight st-fs-where">
        <IconButton icon="up" label="Up one folder" disabled={!at.parent} onClick={() => { setQ(""); if (at.parent) go(at.parent); }} />
        <span className="ui-mono" title={at.path}>{at.path}</span></div>}
      <ul className="st-fs-list" role="listbox" aria-label={at?.path ? "In " + at.path : "Places"}>
        {shown.map((e) => <li key={e.path}>
          <button type="button" role="option" aria-selected="false" className={"st-fs-item" + (e.dir ? " is-dir" : "")} disabled={!e.dir && folder} title={e.path}
            onClick={() => { if (e.dir) { setQ(""); go(e.path); } else onPick(e.path); }}><Icon name={e.dir ? "folder" : "doc"} size={14} />{e.name}</button></li>)}
        {at && !shown.length && <li className="st-muted">{f ? "Nothing matches." : "Nothing here."}</li>}
      </ul>
    </PickerDialog>
  );
}

// ------------------------------------------------------------------ credentials

const vaultRef = (v: unknown) => v && typeof v === "object" && typeof (v as { $credential?: unknown }).$credential === "string" ? (v as { $credential: string }).$credential : null;

/**
 * A credential straight from the vault (folder, credential and attribute, chosen from One CommandCenter's vault when
 * OneAgentStudio is connected to it, or typed), or a Credential variable mapped when the agent runs.
 */
export function CredentialField({ id, name, value, onCommit, apply }: FieldProps) {
  const vars = useVars();
  const ref = vaultRef(value);
  const [mode, setMode] = useState<"vault" | "variable">(ref || value === undefined ? "vault" : "variable");
  const [list, setList] = useState<VaultCredentialRef[] | null>(null);
  useEffect(() => { if (mode === "vault" && vars && list === null) vars.api.crCredentials().then((r) => setList(r.credentials), () => setList([])); }, [mode, vars, list]);
  // the three parts typed one by one (without One CommandCenter's list): kept here until all three are there
  const [parts, setParts] = useState<[string, string, string]>(() => { const [f = "", c = "", a = ""] = (ref ?? "").split("/"); return [f, c, a]; });
  const [folder, cred, attr] = parts;
  const set = (f: string, c: string, a: string) => {
    setParts([f, c, a]);
    if (f.trim() && c.trim() && a.trim()) onCommit({ $credential: f.trim() + "/" + c.trim() + "/" + a.trim() });
    else if (ref) onCommit(undefined);
  };
  const key = (r: VaultCredentialRef) => r.locker + "/" + r.name + "/" + r.attribute;
  return <div className="st-source">
    <SourceSwitch label="Vault or a variable" value={mode} options={[["vault", "Vault"], ["variable", "Variable"]]} onChange={setMode} />
    {mode === "vault" ? <>
      {list && list.length > 0 && <Select id={id} aria-label="Credential from the vault" value={ref ?? ""} kind="vault" noun="credentials"
        onChange={(e) => { const [f, c, a] = e.target.value.split("/"); if (e.target.value) set(f, c, a); else onCommit(undefined); }}
        options={[{ value: "", label: "Choose a credential…" }, ...list.map((r) => ({ value: key(r), label: r.locker + " / " + r.name + " / " + r.attribute })),
          ...(ref && !list.some((r) => key(r) === ref) ? [{ value: ref, label: ref.replace(/\//g, " / ") + " (not in the list)" }] : [])]} />}
      {list && !list.length && <div className="st-source st-vault-parts" role="group" aria-label="Vault reference">
        <CommitInput label="Vault folder" initial={folder ?? ""} placeholder="Folder" onCommit={(t) => set(t, cred ?? "", attr ?? "")} />
        <CommitInput label="Credential" initial={cred ?? ""} placeholder="Credential" onCommit={(t) => set(folder ?? "", t, attr ?? "")} />
        <CommitInput label="Attribute" initial={attr ?? ""} placeholder="password" onCommit={(t) => set(folder ?? "", cred ?? "", t)} />
      </div>}
      {list && !list.length && <span className="st-muted st-source-note">Connect to One CommandCenter to choose from its vault.</span>}
    </> : <VariableBox id={id} name={name} value={value} want="Credential" placeholder="$password$" onCommit={onCommit} apply={apply} />}
  </div>;
}

// ------------------------------------------------------------------ windows

/** AI steps whose "connection" names a model connection (I1, batch 9). */
export const MODEL_STEPS = /^ooa\.(genai|ai_skills|ai_agent|idp|ai_screen|web_agent|knowledge)\//;

/**
 * I1 (batch 9): the model connection of an AI step, picked from the saved ones. Empty means the organisation's default
 * (shown with its name), which the runner uses when the step sets no model of its own; a name or a variable can still
 * be typed.
 */
export function ModelConnectionField({ id, name, value, onCommit, apply }: FieldProps) {
  const vars = useVars();
  const [conns, setConns] = useState<{ default: string; names: string[] } | null>(null);
  useEffect(() => {
    if (!vars) return;
    vars.api.modelConnections().then((c) => setConns({ default: c.default, names: c.connections.map((x) => x.name) }), () => setConns({ default: "", names: [] }));
  }, [vars]);
  const text = typeof value === "string" ? value : value === undefined ? "" : showValue(value);
  const known = conns?.names ?? [];
  if (text.startsWith("$") || (text && conns && !known.includes(text) && text !== "default"))
    return <CommitInput key={"mc" + text} id={id} initial={text} want="String" nameHint={name} onCommit={(t) => onCommit(t === "" ? undefined : t)} apply={apply} />;
  return <Select id={id} value={text === "default" ? "" : text} onChange={(e) => onCommit(e.target.value === "" ? undefined : e.target.value)}
    options={[{ value: "", label: conns === null ? "Reading the model connections…" : conns.default ? "Default (" + conns.default + ")" : "No default: choose one or set up here" },
      ...known.map((n) => ({ value: n, label: n }))]} />;
}

/**
 * An AI agent step's Outside tools, ticked from One CommandCenter's registry (the ones the person may see, with their
 * kind and folder). A name that is not in it can still be added (Other name), and a variable holding the list still works.
 */
export function OutsideToolsField({ id, name, value, onCommit, apply }: FieldProps) {
  const vars = useVars();
  const [reg, setReg] = useState<OutsideToolEntry[] | null>(null);
  const [other, setOther] = useState("");
  const [mode, setMode] = useState<"value" | "variable">(value === undefined || Array.isArray(value) ? "value" : "variable");
  useEffect(() => { if (vars) vars.api.crOutsideTools().then(setReg, () => setReg([])); }, [vars]);
  // List or Variable, as the step's other list fields: a variable holding the names is typed in the variable box
  const source = <SourceSwitch label="Outside tools or a variable" value={mode} options={[["value", "List"], ["variable", "Variable"]]} onChange={setMode} />;
  if (mode === "variable")
    return <div className="st-source">{source}
      <VariableBox id={id} name={name} value={Array.isArray(value) ? undefined : value} want="List" placeholder="$toolNames$" onCommit={onCommit} apply={apply} />
    </div>;
  const chosen = (Array.isArray(value) ? value : []).map(String);
  const set = (names: string[]) => onCommit(names.length ? names : undefined);
  const listed = reg ?? [];
  const rows = [...listed.map((t) => ({ name: t.name, note: (t.kind === "a2a" ? "A2A agent" : "MCP server") + (t.folder ? " · " + t.folder : "") + (t.enabled ? "" : " · off") })),
    ...chosen.filter((n) => !listed.some((t) => t.name === n)).map((n) => ({ name: n, note: "not in the registry" }))];
  const add = () => { const n = other.trim(); if (n && !chosen.includes(n)) set([...chosen, n]); setOther(""); };
  return <div className="st-source" id={id} role="group" aria-label="Outside tools">
    {source}
    {reg === null ? <p className="st-muted">Reading One CommandCenter's outside tools…</p>
      : !listed.length && <p className="st-muted">No outside tools to pick: sign in to One CommandCenter, or add a name.</p>}
    {rows.map((t) => <label key={t.name} className="st-row-tight">
      <input type="checkbox" checked={chosen.includes(t.name)} onChange={(e) => set(e.target.checked ? [...chosen, t.name] : chosen.filter((x) => x !== t.name))} />
      <span className="ui-mono">{t.name}</span> <span className="st-muted">{t.note}</span></label>)}
    <div className="st-row-tight">
      <TextInput aria-label="Other outside tool name" placeholder="Other name" value={other} onChange={(e) => setOther(e.target.value)}
        onKeyDown={(e) => { if (e.key === "Enter") add(); }} />
      <Button kind="secondary" onClick={add} disabled={!other.trim()}>Add</Button>
    </div>
  </div>;
}

/** The fallbacks a window lookup understands (WindowPackage.WINDOW_ORDER), in the order they are tried. */
const WINDOW_ALTERNATIVES: { key: string; label: string; hint: string; number?: boolean }[] = [
  { key: "title_pattern", label: "Title pattern", hint: "Invoice*- Excel" },
  { key: "class_name", label: "Window class", hint: "XLMAIN" },
  { key: "process_name", label: "Program name", hint: "excel.exe" },
  { key: "index", label: "Index (with the class)", hint: "0", number: true },
];

/**
 * W3: the Window toolkit's alternatives as named fields instead of a key/value list, stored the same way
 * ({title_pattern, class_name, process_name, index}); a variable holding them still works.
 */
export function WindowAlternativesField({ id, name, value, onCommit, apply }: FieldProps) {
  if (value !== undefined && (typeof value !== "object" || Array.isArray(value)))
    return <CommitInput id={id} initial={showValue(value)} want="Dictionary" nameHint={name} onCommit={(t) => onCommit(t === "" ? undefined : t)} apply={apply} />;
  const cur = (value ?? {}) as Record<string, unknown>;
  const put = (key: string, v: unknown) => {
    const next = { ...cur };
    if (v === undefined || v === "") delete next[key]; else next[key] = v;
    onCommit(Object.keys(next).length ? next : undefined);
  };
  return <div className="st-source" id={id}>
    {WINDOW_ALTERNATIVES.map((a) => <label key={a.key} className="st-row-tight st-alt-field">
      <span className="st-alt-label">{a.label}</span>
      <CommitInput key={a.key + showValue(cur[a.key])} label={a.label} initial={cur[a.key] === undefined ? "" : showValue(cur[a.key])} placeholder={a.hint}
        want={a.number ? "Number" : "String"} nameHint={a.key}
        onCommit={(t) => put(a.key, t === "" ? undefined : a.number && /^\d+$/.test(t.trim()) ? Number(t.trim()) : t)} apply={apply} />
    </label>)}
  </div>;
}

/**
 * Fields that name a window: every "window" field, and the title of the Window toolkit's commands and conditions
 * (W1), which pick from the open windows the same way.
 */
export function isWindowTitle(action: string, name: string, spec?: { "x-ooa-label"?: unknown }) {
  return name === "window" || spec?.["x-ooa-label"] === "Window" || (name === "title" && action.startsWith("ooa.window/"));
}

/**
 * A window title typed in (text in it, * and ? wildcards, or re: and a regular expression), or chosen from the windows
 * open on this computer. The title has the whole width; the picker sits under it (U1), so a long title stays readable.
 */
/**
 * A printer by name (G2, AA parity): typed or a $variable, or chosen from the printers of this computer, the default
 * marked. On a runner the same name must exist there.
 */
export function PrinterField({ id, name, value, fallback, onCommit, apply }: Omit<FieldProps, "apply"> & { apply?: FieldProps["apply"] }) {
  const vars = useVars();
  const [list, setList] = useState<{ printers: string[]; default_printer: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const text = typeof value === "string" ? value : value === undefined ? "" : showValue(value);
  const load = () => { if (!vars) return; setBusy(true); vars.api.printers().then(setList, () => setList({ printers: [], default_printer: "" })).finally(() => setBusy(false)); };
  return <div className="st-source st-window-field">
    <CommitInput key={"p" + text} id={id} initial={text} placeholder={fallback || "Printer name or $printer$"} want="String" nameHint={name}
      onCommit={(t) => onCommit(t === "" ? undefined : t)} apply={apply} />
    <div className="st-row-tight">
      <Button kind="secondary" disabled={busy || !vars} onClick={load}>{busy ? "Looking…" : list ? "Refresh" : "Printers"}</Button>
      {list && <Select aria-label="Printers of this computer" value="" onChange={(e) => e.target.value && onCommit(e.target.value)}
        options={[{ value: "", label: list.printers.length ? "Choose a printer…" : "No printers found" },
          ...list.printers.map((p) => ({ value: p, label: p + (p === list.default_printer ? " (default)" : "") }))]} />}
    </div>
  </div>;
}

export function WindowField({ id, name, value, fallback, onCommit, apply }: Omit<FieldProps, "apply"> & { apply?: FieldProps["apply"] }) {
  const vars = useVars();
  const [open, setOpen] = useState<OpenWindow[] | null>(null);
  const [busy, setBusy] = useState(false);
  const text = typeof value === "string" ? value : value === undefined ? "" : showValue(value);
  const load = () => { if (!vars) return; setBusy(true); vars.api.windows().then((w) => setOpen(w.filter((x) => x.title)), () => setOpen([])).finally(() => setBusy(false)); };
  return <div className="st-source st-window-field">
    <CommitInput key={"w" + text} id={id} initial={text} placeholder={fallback || "*Notepad"} want="String" nameHint={name}
      onCommit={(t) => onCommit(t === "" ? undefined : t)} apply={apply} />
    <div className="st-row-tight">
      <Button kind="secondary" disabled={busy || !vars} onClick={load}>{busy ? "Looking…" : open ? "Refresh" : "Open windows"}</Button>
      {open && <Select aria-label="Open windows" value="" onChange={(e) => e.target.value && onCommit(e.target.value)}
        options={[{ value: "", label: open.length ? "Choose an open window…" : "No windows found" },
          ...open.map((w) => ({ value: w.title!, label: w.title! + (w.process ? " (" + w.process + ")" : w.browser ? " (" + w.browser + ")" : "") }))]} />}
    </div>
  </div>;
}
