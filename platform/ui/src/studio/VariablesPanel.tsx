import { errorText } from "../api/client";
import { createContext, useContext, useEffect, useRef, useState, type KeyboardEvent } from "react";
import { createPortal } from "react-dom";
import type { AgentSummary, Builtins, Flow, FlowVariable, PackageManifest, StudioApi } from "../api/client";
import { Button, Dialog, Field, Icon, Menu, PathRow, Select, TextArea, TextInput, VaultPicker, usePersistent, usePopupPlace, type VaultRef } from "../components";
import { PathBrowse } from "./FieldKinds";
import { parseLoose, showValue } from "./flowEdit";
import { plainValue } from "./toolkits";
import {
  compatible, directionOf, GROUPS, guessType, isInput, isOutput, parseTime, parseTimeSpan, saveVariable, SYS_HELP, TYPE_STYLE, typeWord, varRef, TYPES, uniqueName, usageCount, type Direction,
} from "./variables";
import { renamedIo } from "./variables";
import { RenameCallers, type OpenTabsHost } from "./RenameCallers";

/**
 * What a new variable starts as, and what to change once it is made (put it in the field that asked): a change to
 * the agent with the variable in it, so both land as one edit (one undo).
 */
export type NewVariable = { type?: string; name?: string; direction?: Direction; description?: string; then?: (name: string, flow: Flow) => Flow };

/**
 * The open agent's variables for every field below it: the {x} picker, the output and credential choosers, and
 * "+ New variable" (which opens the variable editor and hands the new name back).
 */
export type VarsCtx = { api: StudioApi; flow: Flow; builtins: Builtins; agents: AgentSummary[]; edit: (next: Flow) => void; newVariable: (preset: NewVariable) => void;
  /** The toolkits' catalogue: their conditions and loop types for the condition builder and Loop (C1, C2). */
  packages?: PackageManifest[];
  /** A message under the top bar; an error when something failed. */
  notice?: (text: string) => void; fail?: (e: unknown) => void;
  /** Asks where to capture or record (an open browser tab, a new page, a desktop application); null when cancelled. */
  where?: (mode: "capture" | "record", named?: { title?: string; url?: string }) => Promise<WhereChoice | null>;
  /** Opens the agent a Run agent step runs, with the way back. */
  openChild?: (stepId: string) => void;
  /** Opens a workspace item (an object repository) in a tab. */
  openPath?: (path: string) => void;
  /** Phase 2.11: the open agent's workspace path, and the other agents open in tabs (a renamed input or output updates its callers). */
  path?: string; tabs?: OpenTabsHost };
/** Where a capture or a recording happens. */
/** Where to capture or record: a tab, a new page, or (target desktop) an application window by its title and program. */
export type WhereChoice = { tab_id?: number; endpoint?: string; tab_title?: string; tab_url?: string; url?: string; browser?: string; target?: "desktop";
  window_title?: string; process?: string };
export const VarsContext = createContext<VarsCtx | null>(null);
export const useVars = () => useContext(VarsContext);

export function TypeBadge({ type }: { type: string }) {
  const st = TYPE_STYLE[type] ?? TYPE_STYLE.Any;
  return <span className="st-type-badge" style={{ background: st.color }} title={type + ": " + st.hint} aria-hidden="true">{st.short}</span>;
}

const preview = (v: unknown) => plainValue(v, 42);   // lists joined, calculations as their text
const usedAs = (v: FlowVariable) => GROUPS.find((g) => g.dir === (v.direction ?? "local"))?.label ?? "";

/**
 * Insert a value (14 Nov 2026, item C): a preview of the field with the value in it, then the
 * agent's own variables of the field's type first (text takes any), then the platform's system values with what each
 * holds, then the shared $global values; the rest one click away; or make a new variable of that type. A click (or
 * Enter) puts the value in the field.
 */
export function VarPicker({ want, onPick, onNew, onClose, nameHint, anchor, typed: fromDollar, previewOf }:
  { want?: string; onPick: (ref: string) => void; onNew?: (ref: string, flow: Flow) => Flow; onClose: () => void; nameHint?: string; anchor?: DOMRect;
    /** Opened by typing $ in the field: the next keys go on narrowing the list, and @ first shows the Shared Global values only. */
    typed?: boolean;
    /** The field's text with a value put in (the preview); without it the value alone is shown. */
    previewOf?: (ref: string) => string }) {
  const ctx = useVars();
  const [query, setQ] = useState("");
  const [shown, setShown] = useState<string | null>(null);
  // "@" first (typing $@ in a field): the Shared Global values only
  const globalsOnly = query.startsWith("@");
  const q = globalsOnly ? query.slice(1) : query;
  const [all, setAll] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  // under the field (above it when there is no room below), moved in from the window's edges: the menus' rule (3b)
  const at = usePopupPlace(box, anchor, { side: "bottom", align: "start" }).style;
  // L4-04: only once it is in its place: until then it is hidden, and a hidden field takes no focus
  const placed = at.visibility !== "hidden";
  useEffect(() => { if (placed) box.current?.querySelector("input")?.focus(); }, [placed]);
  // closes on a click outside it
  useEffect(() => {
    // (the {x} button that opened it toggles it itself)
    const away = (e: MouseEvent) => { const t = e.target as HTMLElement; if (box.current && !box.current.contains(t) && !t.closest?.(".st-x-btn")) onClose(); };
    document.addEventListener("mousedown", away);
    return () => document.removeEventListener("mousedown", away);
  }, [onClose]);
  if (!ctx) return null;
  const f = q.trim().toLowerCase();
  const typed = want && want !== "Any" ? want : undefined;
  const fits = (t: string) => all || typed === "String" || compatible(typed, t);
  const vars = globalsOnly ? [] : (ctx.flow.variables ?? []).filter((v) => !f || v.name.toLowerCase().includes(f));
  const good = vars.filter((v) => fits(v.type));
  const hidden = all ? 0 : vars.length - good.length;
  const builtin = (prefix: string, values: Record<string, unknown>) => Object.entries(values)
    .filter(([k, val]) => (!f || (prefix + k).toLowerCase().includes(f)) && fits(guessType(val)));
  const sys = globalsOnly ? [] : builtin("sys.", ctx.builtins.sys), glob = builtin("global.", ctx.builtins.global);
  const keys = (e: KeyboardEvent) => {
    const items = [...(box.current?.querySelectorAll<HTMLElement>(".st-vp-item") ?? [])];
    const i = items.indexOf(document.activeElement as HTMLElement);
    if (e.key === "Escape") { e.preventDefault(); e.stopPropagation(); onClose(); }
    else if (e.key === "ArrowDown") { e.preventDefault(); (items[i + 1] ?? items[0])?.focus(); }
    else if (e.key === "ArrowUp") { e.preventDefault(); if (i <= 0) box.current?.querySelector("input")?.focus(); else items[i - 1].focus(); }
    else if (e.key === "Enter" && (e.target as HTMLElement).tagName === "INPUT" && items[0]) { e.preventDefault(); items[0].click(); }
  };
  const item = (ref: string, type: string, note: string) => (
    <button key={ref} type="button" role="option" aria-selected="false" className="st-vp-item" onClick={() => onPick(ref)}
      onMouseEnter={() => setShown(ref)} onFocus={() => setShown(ref)}>
      <TypeBadge type={type} /><span className="st-vp-ref ui-mono">{ref}</span>
      {note && <span className="st-vp-note">{note}</span>}
    </button>
  );
  const previewText = shown ? (previewOf ? previewOf(shown) : shown) : previewOf ? previewOf("") : "";
  return createPortal(
    <div className="st-vp" role="dialog" aria-label="Insert a value" ref={box} onKeyDown={keys} style={at}>
      <div className="st-vp-top"><strong>Insert a value</strong>
        <button type="button" className="st-x-btn" aria-label="Close" onClick={onClose}><Icon name="close" size={12} stroke={2.4} /></button></div>
      <div className="st-vp-preview" aria-label="Preview"><span className="st-vp-preview-label">Preview</span>
        <code className="ui-mono">{previewText || "(empty)"}</code></div>
      <TextInput type="search" aria-label="Find a variable" placeholder={fromDollar ? "Type to narrow; @ for Shared Global values" : "Find a variable (@ for Shared Global values)"}
        value={query} onChange={(e) => setQ(e.target.value)} />
      <div className="st-vp-list" role="listbox" aria-label="Variables">
        {good.length > 0 && <div className="st-vp-head">{typed && typed !== "String" && !all ? "Your " + typeWord(typed) + " variables" : "Your variables"}</div>}
        {good.map((v) => item(varRef(v.name), v.type, v.direction && v.direction !== "local" ? usedAs(v).toLowerCase() : ""))}
        {sys.length > 0 && <div className="st-vp-head">System values</div>}
        {sys.map(([k, val]) => item(varRef("sys." + k), guessType(val), SYS_HELP[k] ?? preview(val)))}
        {glob.length > 0 && <div className="st-vp-head">Shared Global values</div>}
        {glob.map(([k, val]) => item(varRef("global." + k), guessType(val), preview(val)))}
        {!good.length && !sys.length && !glob.length && <p className="st-vp-empty">{globalsOnly ? "No Shared Global values match (they are managed in One CommandCenter)."
          : typed && !all ? "No " + typeWord(typed) + " variables yet." : "No variables match."}</p>}
      </div>
      <div className="st-vp-foot">
        {hidden > 0 && <Button kind="plain" onClick={() => setAll(true)}>Show all ({hidden} of another type)</Button>}
        <Button kind="plain" icon="plus" onClick={() => { onClose(); ctx.newVariable({ type: typed ?? "String", name: nameHint, then: onNew && ((n, fl) => onNew(varRef(n), fl)) }); }}>
          New variable{typed ? " (" + typeWord(typed) + ")" : ""}</Button>
      </div>
    </div>, document.body);
}

/** A default value in the shape of its type: a yes/no choice, a number, a date, list items, keys and values, or JSON. */
function ValueEditor({ type, value, onChange, options }: { type: string; value: unknown; onChange: (v: unknown) => void; options?: unknown[] }) {
  if (options?.length) return <Select aria-label="Default value" value={value === undefined ? "" : String(value)}
    onChange={(e) => onChange(e.target.value === "" ? undefined : options.find((x) => String(x) === e.target.value))}
    options={[{ value: "", label: "(none)" }, ...options.map((o) => ({ value: String(o), label: String(o) }))]} />;
  if (type === "Boolean") return <Select aria-label="Default value" value={value === true ? "true" : value === false ? "false" : ""}
    onChange={(e) => onChange(e.target.value === "" ? undefined : e.target.value === "true")}
    options={[{ value: "", label: "(none)" }, { value: "true", label: "True" }, { value: "false", label: "False" }]} />;
  if (type === "Number") return <TextInput aria-label="Default value" inputMode="decimal" placeholder="42 or 3.5" defaultValue={value === undefined ? "" : showValue(value)}
    onChange={(e) => { const t = e.target.value.trim(); const n = Number(t); onChange(t === "" ? undefined : Number.isFinite(n) ? n : t); }} />;
  if (type === "DateTime") return <TextInput aria-label="Default value" type="datetime-local" step="1"
    defaultValue={typeof value === "string" ? value.slice(0, 19) : ""} onChange={(e) => onChange(e.target.value ? (e.target.value.length === 16 ? e.target.value + ":00" : e.target.value) : undefined)} />;
  if (type === "Time") return <TextInput aria-label="Default value" type="time" step="1"
    defaultValue={typeof value === "string" ? parseTime(value) ?? value : ""} onChange={(e) => onChange(e.target.value ? parseTime(e.target.value) ?? e.target.value : undefined)} />;
  if (type === "TimeSpan") return <TimeSpanEditor value={typeof value === "string" ? value : value === undefined ? "" : showValue(value)} onChange={onChange} />;
  if (type === "Image" || type === "Binary") return <TextInput aria-label="Default value" defaultValue={typeof value === "string" ? value : value === undefined ? "" : plainValue(value)}
    placeholder={type === "Image" ? "pictures/logo.png (read when the agent starts)" : "data/file.pdf or Base64 text"}
    onChange={(e) => onChange(e.target.value === "" ? undefined : e.target.value)} />;
  if (type === "List") return <ListEditor value={Array.isArray(value) ? value : []} onChange={(l) => onChange(l.length ? l : undefined)} />;
  if (type === "Dictionary" || type === "Record") return <PairsEditor value={value && typeof value === "object" && !Array.isArray(value) ? value as Record<string, unknown> : {}}
    onChange={(o) => onChange(Object.keys(o).length ? o : undefined)} />;
  if (type === "Table" || type === "Any") return <TextArea aria-label="Default value" rows={3} defaultValue={value === undefined ? "" : JSON.stringify(value, null, 2)}
    placeholder={type === "Table" ? '{"columns": ["Name"], "rows": [["Ada"]]}' : "Text, a number, true/false or JSON"} onChange={(e) => onChange(parseLoose(e.target.value))} />;
  if (type === "File") return <FileDefault value={value === undefined ? "" : showValue(value)} onChange={onChange} />;
  if (type === "Credential") return <CredentialDefault value={value} onChange={onChange} />;
  return <TextInput aria-label="Default value" defaultValue={value === undefined ? "" : showValue(value)}
    placeholder={type === "File" ? "data/orders.csv or C:\\Folder\\file.xlsx" : type === "Window" ? "Window title, e.g. *Notepad" : ""}
    onChange={(e) => onChange(e.target.value === "" ? undefined : e.target.value)} />;
}

/**
 * A Credential variable's default (real-world tests finding 7): one vault reference, read from the vault when the agent
 * starts without a value for it. The secret itself is never kept in the agent.
 */
function CredentialDefault({ value, onChange }: { value: unknown; onChange: (v: unknown) => void }) {
  const ctx = useVars();
  const [list, setList] = useState<VaultRef[] | null | undefined>(ctx ? undefined : null);
  useEffect(() => { if (ctx) ctx.api.crCredentials().then((r) => setList(r.connected ? r.credentials : null), () => setList(null)); }, [ctx]);
  const ref = value && typeof value === "object" && typeof (value as { $credential?: unknown }).$credential === "string" ? (value as { $credential: string }).$credential : null;
  return <VaultPicker value={ref} list={list} onChange={(r) => onChange(r ? { $credential: r } : undefined)} />;
}

/** A File variable's default (pickers, 14 Nov 2026): typed, or chosen with Browse… on this computer. */
function FileDefault({ value, onChange }: { value: string; onChange: (v: unknown) => void }) {
  const [text, setText] = useState(value);
  const set = (t: string) => { setText(t); onChange(t === "" ? undefined : t); };
  return <PathRow>
    <TextInput aria-label="Default value" value={text} placeholder={"data/orders.csv or C:\\Folder\\file.xlsx"} onChange={(e) => set(e.target.value)} />
    <PathBrowse folder={false} repo={false} start={text.trim().startsWith("$") ? "" : text} onPick={(p) => set(p)} />
  </PathRow>;
}

/** A length of time typed as people write it (2h 15m, 01:30:00); kept as ISO 8601 (PT2H15M), which the runner reads. */
function TimeSpanEditor({ value, onChange }: { value: string; onChange: (v: unknown) => void }) {
  const [text, setText] = useState(value);
  const iso = text.trim() ? parseTimeSpan(text) : undefined;
  return (
    <div className="st-ve">
      <TextInput aria-label="Default value" value={text} placeholder="2h 15m, 1d 3h, 01:30:00 or PT2H15M"
        onChange={(e) => { const t = e.target.value; setText(t); onChange(t.trim() === "" ? undefined : parseTimeSpan(t) ?? t); }} />
      {text.trim() !== "" && <span className={iso ? "st-muted" : "st-error"} role={iso ? undefined : "alert"}>{iso ? "Saved as " + iso : "Not a length of time: write it like 2h 15m or 01:30:00."}</span>}
    </div>
  );
}

export function ListEditor({ value, onChange }: { value: unknown[]; onChange: (v: unknown[]) => void }) {
  const [items, setItems] = useState<string[]>(value.map(showValue));
  const put = (next: string[]) => { setItems(next); onChange(next.filter((x) => x !== "").map((x) => parseLoose(x))); };
  return (
    <div className="st-ve">
      {items.map((it, i) => <div key={i} className="st-ve-row"><span className="st-ve-n">{i + 1}</span>
        <TextInput aria-label={"Item " + (i + 1)} value={it} onChange={(e) => put(items.map((x, j) => j === i ? e.target.value : x))} />
        <Button kind="plain" aria-label={"Remove item " + (i + 1)} onClick={() => put(items.filter((_, j) => j !== i))}>Remove</Button></div>)}
      {!items.length && <p className="st-muted">No items yet.</p>}
      <Button kind="secondary" icon="plus" onClick={() => setItems([...items, ""])}>Item</Button>
    </div>
  );
}

export function PairsEditor({ value, onChange }: { value: Record<string, unknown>; onChange: (v: Record<string, unknown>) => void }) {
  const [pairs, setPairs] = useState<[string, string][]>(Object.entries(value).map(([k, v]) => [k, showValue(v)]));
  const put = (next: [string, string][]) => { setPairs(next); onChange(Object.fromEntries(next.filter(([k]) => k.trim()).map(([k, v]) => [k.trim(), parseLoose(v) ?? ""]))); };
  return (
    <div className="st-ve">
      {pairs.map(([k, v], i) => <div key={i} className="st-ve-row">
        <TextInput aria-label={"Key " + (i + 1)} placeholder="key" value={k} onChange={(e) => put(pairs.map((p, j) => j === i ? [e.target.value, p[1]] : p))} />
        <TextInput aria-label={"Value " + (i + 1)} placeholder="value" value={v} onChange={(e) => put(pairs.map((p, j) => j === i ? [p[0], e.target.value] : p))} />
        <Button kind="plain" aria-label={"Remove key " + (k || i + 1)} onClick={() => put(pairs.filter((_, j) => j !== i))}>Remove</Button></div>)}
      {!pairs.length && <p className="st-muted">No keys yet.</p>}
      <Button kind="secondary" icon="plus" onClick={() => setPairs([...pairs, ["", ""]])}>Key</Button>
    </div>
  );
}

/**
 * Create or change a variable: name (a rename updates every use), type, Use as input and Use as output, required,
 * the allowed values of an input, its default in the shape of its type, a business figure for outputs, and what it holds.
 */
export function VariableDialog({ flow, existing, preset, onSave, onClose }:
  { flow: Flow; existing?: FlowVariable; preset?: NewVariable; onSave: (flow: Flow, name: string) => void; onClose: () => void }) {
  const [v, setV] = useState<FlowVariable>(() => existing ? structuredClone(existing)
    : { name: uniqueName(flow, preset?.name ?? "new_variable"), type: preset?.type ?? "String", direction: preset?.direction === "local" ? undefined : preset?.direction,
        description: preset?.description });
  const [allowed, setAllowed] = useState((existing?.enum ?? []).join(", "));
  const [error, setError] = useState<string | null>(null);
  const [defKey, setDefKey] = useState(0);   // a new type starts a fresh default editor
  const put = (patch: Partial<FlowVariable>) => setV({ ...v, ...patch });
  const setUse = (input: boolean, output: boolean) => put({ direction: directionOf(input, output) });
  const options = isInput(v) && ["String", "Number"].includes(v.type) ? allowed.split(",").map((x) => x.trim()).filter(Boolean)
    .map((x) => v.type === "Number" && Number.isFinite(Number(x)) ? Number(x) : x) : [];
  const save = () => {
    try {
      const out: FlowVariable = { ...v, name: v.name.trim(), enum: options.length ? options : undefined };
      if (out.enum && out.default !== undefined && !out.enum.includes(out.default)) delete out.default;
      if (!out.enum) delete out.enum;
      const next = saveVariable(flow, out, existing?.name);
      onSave(next, out.name);
    } catch (e) { setError(errorText(e)); }
  };
  const uses = existing ? usageCount(flow, existing.name) : 0;
  return (
    <Dialog open onClose={onClose} title={existing ? "Variable $" + existing.name : "New variable"} width={620}
      footer={<><Button kind="secondary" onClick={onClose}>Cancel</Button><span className="st-bar-fill" />
        <Button kind="primary" onClick={save}>{existing ? "Save changes" : preset?.then ? "Create and use" : "Create variable"}</Button></>}>
      <form className="st-form" onSubmit={(e) => { e.preventDefault(); save(); }}>
        <Field label="Name" hint={"Use it in any field as $" + (v.name || "name") + (existing && uses ? `. Renaming updates its ${uses} use${uses > 1 ? "s" : ""} in this agent.` : ".")}>{(id) =>
          <TextInput id={id} mono value={v.name} spellCheck={false} onChange={(e) => put({ name: e.target.value.replace(/^\$/, "") })} />}</Field>
        <Field label="Type" hint={(TYPE_STYLE[v.type] ?? TYPE_STYLE.Any).hint}>{(id) =>
          <Select id={id} value={v.type} onChange={(e) => { setV({ ...v, type: e.target.value, default: undefined }); setAllowed(""); setDefKey(defKey + 1); }}
            options={TYPES.map((t) => ({ value: t, label: t + " · " + TYPE_STYLE[t].hint }))} />}</Field>
        <fieldset className="st-fieldset">
          <legend>Use</legend>
          <label className="st-check-line"><input type="checkbox" checked={isInput(v)} onChange={(e) => setUse(e.target.checked, isOutput(v))} /> Use as input: given when the agent starts (by a person, a schedule or a parent agent)</label>
          <label className="st-check-line"><input type="checkbox" checked={isOutput(v)} onChange={(e) => setUse(isInput(v), e.target.checked)} /> Use as output: returned when the agent ends</label>
          {isInput(v) && <label className="st-check-line"><input type="checkbox" checked={!!v.required} onChange={(e) => put({ required: e.target.checked || undefined })} /> Required: the agent cannot start without a value</label>}
          {isOutput(v) && !v.private && ["Number", "String", "Boolean"].includes(v.type) && <label className="st-check-line"><input type="checkbox" checked={!!v.kpi}
            onChange={(e) => put({ kpi: e.target.checked || undefined })} /> Business figure: each successful run records it for One CommandCenter dashboards</label>}
          {v.type !== "Credential" && <label className="st-check-line"><input type="checkbox" checked={!!v.private}
            onChange={(e) => put(e.target.checked ? { private: true, kpi: undefined } : { private: undefined })} /> Private: never shown in logs or run history</label>}
        </fieldset>
        {isInput(v) && ["String", "Number"].includes(v.type) && <Field label="Allowed values" hint="Optional: the only values a caller may give, separated by commas.">{(id) =>
          <TextInput id={id} value={allowed} onChange={(e) => setAllowed(e.target.value)} />}</Field>}
        <div className="ui-field ui-field-above">
          <span className="st-label">Default value</span>
          <ValueEditor key={v.type + defKey + options.join()} type={v.type} value={v.default} options={options} onChange={(d) => setV((cur) => ({ ...cur, default: d }))} />
          <div className="ui-field-hint">{v.type === "Credential" ? "Optional: a credential from the vault, read when the agent starts" + (isInput(v) ? " without a value for it" : "") + ". The secret is never kept in the agent." : isInput(v) ? "Used when the caller gives no value." : "The value it starts with. Empty for none."}</div>
        </div>
        <Field label="Description" hint="People running the agent and AI agents read this.">{(id) =>
          <TextArea id={id} rows={2} value={v.description ?? ""} onChange={(e) => put({ description: e.target.value })} />}</Field>
        {error && <p role="alert" className="st-error">{error}</p>}
        <button type="submit" hidden />
      </form>
    </Dialog>
  );
}

/** The table view's columns (Phase 1.7), each sortable. */
type VarColumn = "name" | "type" | "use" | "required" | "default" | "last" | "uses";
const USE_WORD: Record<string, string> = { input: "Input", in_out: "In and out", output: "Output", local: "Inside" };
const DIR_ORDER = GROUPS.map((g) => g.dir as string);

/** Phase 2.12: the lock beside a private variable's name. */
function PrivateMark() {
  return <span className="st-var-private" role="img" aria-label="Private" title="Private: never shown in logs or run history"><Icon name="lock" size={12} /></span>;
}

/**
 * The variables as a table (Phase 1.7): one row per variable with its name, type, use, required, default, last-run value
 * and uses; a click on a column's heading sorts by it (again: the other way), a click on a row opens the variable.
 */
function VariablesTable({ vars, uses, last, onOpen }: { vars: FlowVariable[]; uses: (v: FlowVariable) => number; last: Map<string, unknown>; onOpen: (v: FlowVariable) => void }) {
  const [sort, setSort] = usePersistent<{ by: VarColumn; up: boolean }>("variables.sort", { by: "name", up: true });
  const cell = (v: FlowVariable, by: VarColumn): string | number => by === "name" ? v.name.toLowerCase() : by === "type" ? v.type
    : by === "use" ? DIR_ORDER.indexOf(v.direction ?? "local") : by === "required" ? (v.required ? 0 : 1)
    : by === "default" ? (v.default === undefined ? "" : preview(v.default)) : by === "last" ? (last.has(v.name) ? preview(last.get(v.name)) : "") : uses(v);
  const sorted = [...vars].sort((a, b) => {
    const x = cell(a, sort.by), y = cell(b, sort.by);
    const d = typeof x === "number" && typeof y === "number" ? x - y : String(x).localeCompare(String(y), undefined, { numeric: true });
    return (sort.up ? d : -d) || a.name.localeCompare(b.name);
  });
  const head = (by: VarColumn, label: string) => {
    const on = sort.by === by;
    return <th scope="col" aria-sort={on ? (sort.up ? "ascending" : "descending") : "none"}>
      <button type="button" className="st-var-th" onClick={() => setSort(on ? { by, up: !sort.up } : { by, up: true })} title={"Sort by " + label.toLowerCase()}>
        {label}{on && <span aria-hidden="true">{sort.up ? " ▲" : " ▼"}</span>}</button></th>;
  };
  return (
    <div className="st-var-table-wrap">
      <table className="st-table st-var-table" aria-label="Variables">
        <thead><tr>{head("name", "Name")}{head("type", "Type")}{head("use", "In/out")}{head("required", "Required")}{head("default", "Default")}{head("last", "Last run")}{head("uses", "Uses")}</tr></thead>
        <tbody>
          {sorted.map((v) => {
            const n = uses(v);
            return <tr key={v.name} onClick={() => onOpen(v)} title={(v.description ? v.description + "\n" : "") + "Click to change"}>
              <td><button type="button" className="st-link ui-mono st-var-name" onClick={(e) => { e.stopPropagation(); onOpen(v); }} aria-label={"Change " + varRef(v.name)} title={varRef(v.name)}>{varRef(v.name)}</button>
                {v.private && <PrivateMark />}</td>
              <td>{v.type}</td>
              <td>{USE_WORD[v.direction ?? "local"]}</td>
              <td>{v.required ? "Yes" : ""}</td>
              <td><span className="st-var-val">{v.default === undefined ? "" : preview(v.default)}</span></td>
              <td><span className="st-var-val">{last.has(v.name) ? preview(last.get(v.name)) : ""}</span></td>
              <td className={n ? undefined : "st-uses is-none"}>{n || "unused"}</td>
            </tr>;
          })}
          {!sorted.length && <tr><td colSpan={7} className="st-empty">No matches.</td></tr>}
        </tbody>
      </table>
    </div>
  );
}

/**
 * The agent's variables, grouped by use (inputs, inputs and outputs, outputs, inside the agent), each with its type,
 * default or last value, and how often it is used, or as a sortable table (remembered); then the platform's System
 * values and the Shared Global values.
 */
export function VariablesPanel({ flow, builtins, last, onEdit, onRefresh }:
  { flow: Flow; builtins: Builtins; last: Map<string, unknown>; onEdit: (next: Flow) => void; onRefresh: () => void }) {
  const ctx = useVars();
  const [q, setQ] = useState("");
  const [editing, setEditing] = useState<FlowVariable | null>(null);
  const [asking, setAsking] = useState<FlowVariable | null>(null);   // a variable in use, asked before it is deleted
  const [renamed, setRenamed] = useState<{ from: string; to: string } | null>(null);   // Phase 2.11: callers to update
  const [layout, setLayout] = usePersistent<"list" | "table">("variables.view", "list");   // Phase 1.7
  const f = q.trim().toLowerCase();
  const vars = (flow.variables ?? []).filter((v) => !f || v.name.toLowerCase().includes(f) || v.type.toLowerCase().includes(f) || (v.description ?? "").toLowerCase().includes(f));
  // review round 2 (1 Nov 2026): a variable in use is asked about in a bar in the panel, not the browser's own pop-up;
  // an unused one goes at once (Ctrl+Z brings it back)
  const drop = (v: FlowVariable) => { setAsking(null); onEdit({ ...flow, variables: (flow.variables ?? []).filter((x) => x.name !== v.name) }); };
  const remove = (v: FlowVariable) => { if (usageCount(flow, v.name)) setAsking(v); else drop(v); };
  const duplicate = (v: FlowVariable) => onEdit({ ...flow, variables: [...(flow.variables ?? []), { ...structuredClone(v), name: uniqueName(flow, v.name + "_copy") }] });
  const row = (v: FlowVariable) => {
    const uses = usageCount(flow, v.name);
    const meta = [v.type, v.required ? "required" : null, v.default !== undefined ? "= " + preview(v.default) : null,
      last.has(v.name) ? "last run: " + preview(last.get(v.name)) : null].filter(Boolean).join(" · ");
    return (
      <li key={v.name} className="st-var-row">
        <button type="button" className="st-var-main" onClick={() => setEditing(v)} title={(v.description ? v.description + "\n" : "") + "Click to change"}>
          <TypeBadge type={v.type} />
          <span className="st-var-text"><span className="st-var ui-mono">{varRef(v.name)}{v.private && <PrivateMark />}</span><span className="st-var-meta">{meta}</span></span>
          <span className={"st-uses" + (uses ? "" : " is-none")}>{uses ? uses + (uses === 1 ? " use" : " uses") : "unused"}</span>
        </button>
        <Menu label={varRef(v.name) + " menu"} align="end" items={[
          { key: "change", label: "Change…", onSelect: () => setEditing(v) },
          { key: "copy", label: "Copy", description: "A copy named $" + uniqueName(flow, v.name + "_copy"), onSelect: () => duplicate(v) },
          { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => remove(v) },
        ]} trigger={<button type="button" className="st-tool" aria-label={"Actions for $" + v.name} title="Actions"><Icon name="more" size={16} stroke={3} /></button>} />
      </li>
    );
  };
  const builtin = (title: string, prefix: string, values: Record<string, unknown>, note: string) => {
    const rows = Object.entries(values).filter(([k]) => !f || (prefix + k).toLowerCase().includes(f));
    return (
      <details className="st-var-builtins">
        <summary><span>{title}</span><span className="st-count">{rows.length}</span></summary>
        <p className="st-muted st-var-note">{note}</p>
        {rows.length ? <ul className="st-vars">{rows.map(([k, val]) => <li key={k} className="st-var-row is-builtin">
          <span className="st-var-main"><TypeBadge type={guessType(val)} /><span className="st-var-text"><span className="st-var ui-mono">{prefix + k + "$"}</span><span className="st-var-meta">{preview(val)}</span></span></span>
        </li>)}</ul> : <p className="st-muted st-var-note">None defined.</p>}
      </details>
    );
  };
  return (
    <div className="st-variables">
      <div className="st-var-bar">
        <TextInput type="search" aria-label="Search variables" placeholder="Search variables" value={q} onChange={(e) => setQ(e.target.value)} />
        <div className="st-seg" role="radiogroup" aria-label="Show variables as">
          {([["list", "List"], ["table", "Table"]] as const).map(([k, t]) => <button key={k} type="button" role="radio" aria-checked={layout === k} className="st-seg-btn"
            onClick={() => setLayout(k)}>{t}</button>)}
        </div>
        <Button kind="primary" icon="plus" onClick={() => ctx?.newVariable({})}>New</Button>
      </div>
      {asking && <div className="st-ask" role="alert"><span>${asking.name} is used {usageCount(flow, asking.name)} time{usageCount(flow, asking.name) === 1 ? "" : "s"} in this agent. Delete it anyway?</span>
        <Button kind="danger" onClick={() => drop(asking)}>Delete</Button><Button kind="plain" onClick={() => setAsking(null)}>Cancel</Button></div>}
      {!(flow.variables ?? []).length ? (
        <div className="st-var-empty"><strong>No variables yet</strong>
          <p>Variables hold values while the agent runs. Inputs are given when it starts; outputs are returned at the end.</p></div>
      ) : layout === "table" ? <VariablesTable vars={vars} uses={(v) => usageCount(flow, v.name)} last={last} onOpen={setEditing} />
      : GROUPS.map((g) => {
        const list = vars.filter((v) => (v.direction ?? "local") === g.dir);
        if (g.dir === "in_out" && !list.length) return null;
        return (
          <section key={g.dir} className="st-var-group" aria-label={g.label}>
            <div className="st-var-group-head"><strong>{g.label}</strong><span className="st-count">{list.length}</span><span className="st-muted">{g.hint}</span>
              <Button kind="plain" icon="plus" aria-label={"New " + g.label.toLowerCase() + " variable"} onClick={() => ctx?.newVariable({ direction: g.dir })}>Add</Button></div>
            {list.length ? <ul className="st-vars">{list.map(row)}</ul> : <p className="st-muted st-var-note">{f ? "No matches." : "None."}</p>}
          </section>
        );
      })}
      {builtin("System variables", "$sys.", builtins.sys, "Read-only values from the platform at run time, such as today's date or the machine name.")}
      {builtin("Shared Global values", "$global.", builtins.global, "Shared by all agents; managed in One CommandCenter under Shared Global values.")}
      <div className="st-pad"><Button kind="plain" onClick={onRefresh}>Refresh system and shared values</Button></div>
      {editing && <VariableDialog flow={flow} existing={editing} onClose={() => setEditing(null)} onSave={(next, name) => {
        onEdit(next); setEditing(null);
        // Phase 2.11: a renamed input or output: the agents that run this one are offered the new name too
        const r = renamedIo(editing, { ...editing, name });
        if (r && ctx?.path) setRenamed(r);
      }} />}
      {renamed && ctx?.path && <RenameCallers api={ctx.api} path={ctx.path} agentId={flow.id} from={renamed.from} to={renamed.to} tabs={ctx.tabs}
        onClose={() => setRenamed(null)} onDone={(t) => { setRenamed(null); ctx.notice?.(t); }} />}
    </div>
  );
}
