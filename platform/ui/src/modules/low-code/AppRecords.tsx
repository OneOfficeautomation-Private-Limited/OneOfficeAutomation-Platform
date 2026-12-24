import { useEffect, useMemo, useState, type ReactNode } from "react";
import type { CrApi } from "../../api/cr";
import type { AppComponent, DataEntity, RecordsFilter, RecordsPage } from "./consoleApi";
import { Button, Field, Pager, Select, TextInput } from "../../components";

/**
 * A Records list on an app's page (A11) and its settings in the builder (A11, A22): the app's own filters (fixed, or
 * from a field of the page), sorting both ways by any column, pages, CSV export when its maker allows it, and buttons
 * on each row that do what a page's buttons do, on that row's record ({row_id}, {row_<field>}).
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/** A column title in words: the app's label for that field, else the stored name made readable (credit_limit: Credit limit). */
export const columnTitle = (name: string, labels: Record<string, string> = {}) => labels[name]
  ?? (name.replace(/([a-z0-9])([A-Z])/g, "$1 $2").replace(/[_-]+/g, " ").trim().toLowerCase().replace(/^./, (x) => x.toUpperCase()) || name);

type RecordsApi = { appRecords: CrApi["appRecords"]; appRecordsCsv: CrApi["appRecordsCsv"] };
/** A row button pressed on a record: the list, the button and the record's id. */
export type RowPress = (list: AppComponent, button: AppComponent, recordId: string) => void;

/** A value as people read it: yes/no, lists joined, dates and numbers in the person's way (A19). */
export function shownValue(v: unknown, locale?: string): string {
  if (v === null || v === undefined) return "";
  if (typeof v === "boolean") return v ? "Yes" : "No";
  if (Array.isArray(v)) return v.map((x) => shownValue(x, locale)).join(", ");
  if (typeof v === "number") return v.toLocaleString(locale);
  if (typeof v === "string" && /^\d{4}-\d{2}-\d{2}$/.test(v)) { const d = new Date(v + "T00:00:00"); return isNaN(d.getTime()) ? v : d.toLocaleDateString(locale); }
  if (typeof v === "object") return JSON.stringify(v);
  return String(v);
}

/** The page's field names a list's filters use ({customer}), so it loads again only when those change. */
const filterRefs = (c: AppComponent) => [...new Set((c.filters ?? []).flatMap((f) => [...String(f.value ?? "").matchAll(/\{([A-Za-z][A-Za-z0-9_]*)\}/g)].map((m) => m[1])))];

export function AppRecords({ api, appId, c, labels, stamp, draft, fields, onRow, busy, locale }: { api: RecordsApi; appId: string; c: AppComponent; labels: Record<string, string>;
  stamp: number; draft?: boolean; fields: Record<string, unknown>; onRow?: RowPress; busy?: boolean; locale?: string }) {
  const [data, setData] = useState<RecordsPage | null>(null);
  const [q, setQ] = useState("");
  const [page, setPage] = useState(1);
  const [sort, setSort] = useState<{ by: string; desc: boolean } | null>(null);   // null: the list's own order
  const [asking, setAsking] = useState<{ button: AppComponent; id: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const refs = useMemo(() => filterRefs(c), [c]);
  const values = useMemo(() => Object.fromEntries(refs.map((k) => [k, fields[k]])), [refs, fields]);   // eslint-disable-line react-hooks/exhaustive-deps
  const valuesKey = JSON.stringify(values);
  // stamp changes when a button changed this list's entity (A1): the list loads again as it is
  useEffect(() => {
    const t = setTimeout(() => api.appRecords(appId, c.id, { q, page, sort: sort?.by, desc: sort?.desc, values }, draft).then((d) => { setData(d); setError(null); }, (e) => setError(message(e))), q ? 250 : 0);
    return () => clearTimeout(t);
  }, [api, appId, c.id, q, page, sort, valuesKey, stamp, draft]);   // eslint-disable-line react-hooks/exhaustive-deps
  const cols = c.columns?.length ? c.columns : (data?.fields ?? []).map((f) => f.name);
  const rowButtons = c.row_buttons ?? [];
  const sortBy = sort?.by ?? data?.sort ?? "", desc = sort ? sort.desc : !!data?.desc;
  const size = data?.page_size ?? c.limit ?? 100;
  const exportCsv = () => api.appRecordsCsv(appId, c.id, { q, sort: sort?.by, desc: sort?.desc, values }, draft).then((blob) => {
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob); a.download = (c.title || c.entity || "records").replace(/[^A-Za-z0-9 _-]/g, "") + ".csv"; a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 10_000);
  }, (e) => setError(message(e)));
  const press = (b: AppComponent, id: string) => { if (b.confirm) setAsking({ button: b, id }); else onRow?.(c, b, id); };
  const title = c.title || c.entity || "Records";
  return (
    <div className="cc-app-records">
      {c.title && <h3 className="cc-log-title">{c.title}</h3>}
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-inline">
        <span className="cc-list-search"><TextInput type="search" aria-label={"Search " + title} placeholder="Search" value={q} onChange={(e) => { setQ(e.target.value); setPage(1); }} /></span>
        {c.export && <Button kind="secondary" onClick={exportCsv}>Export CSV</Button>}
      </div>
      {asking && <div className="cc-app-ask" role="alertdialog" aria-label={asking.button.label || "Go"}>
        <p>{asking.button.confirm}</p>
        <span className="cc-inline"><Button kind="primary" disabled={busy} onClick={() => { const a = asking; setAsking(null); onRow?.(c, a.button, a.id); }}>{"Yes, " + (asking.button.label || "go").toLowerCase()}</Button>
          <Button kind="secondary" onClick={() => setAsking(null)}>No</Button></span></div>}
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label={title}>
          <thead><tr>{cols.map((k) => <th key={k} scope="col" aria-sort={sortBy === k ? (desc ? "descending" : "ascending") : "none"}>
            <button type="button" className="cc-sort" data-dir={sortBy === k ? (desc ? "desc" : "asc") : undefined}
              onClick={() => { setSort({ by: k, desc: sortBy === k ? !desc : false }); setPage(1); }}>{columnTitle(k, labels)}</button></th>)}
            {rowButtons.length > 0 && <th scope="col"><span className="st-sr">Actions</span></th>}</tr></thead>
          <tbody>{(data?.records ?? []).map((r) => <tr key={r.id} className="is-static">
            {cols.map((k) => <td key={k} className="cc-clip">{shownValue(r.data[k], locale)}</td>)}
            {rowButtons.length > 0 && <td className="cc-app-rowbtns">{rowButtons.map((b) => <Button key={b.id} kind={b.style === "primary" ? "primary" : "secondary"} disabled={busy || !onRow}
              aria-label={(b.label || "Go") + " " + String(r.data[cols[0]] ?? r.id)} onClick={() => press(b, r.id)}>{b.label || "Go"}</Button>)}</td>}
          </tr>)}
            {data && !data.records.length && <tr className="is-static"><td colSpan={Math.max(1, cols.length + (rowButtons.length ? 1 : 0))} className="cc-none">
              {q || refs.length ? "No records match." : "No records."}</td></tr>}</tbody>
        </table>
      </div>
      {data && data.total > size && <Pager total={data.total} page={page} size={size} onPage={setPage} />}
    </div>
  );
}

const OPS: [string, string][] = [["=", "is"], ["!=", "is not"], ["contains", "contains"], ["starts_with", "starts with"], [">", "is more than"], [">=", "is at least"],
  ["<", "is less than"], ["<=", "is at most"], ["empty", "is empty"], ["not_empty", "is filled in"]];

/** A22: the data store's entities, read once for the builder; null when they cannot be read (names are then typed). */
export function useEntities(api: Pick<CrApi, "dataEntities">) {
  const [list, setList] = useState<DataEntity[] | null | undefined>(undefined);
  useEffect(() => { api.dataEntities().then(setList, () => setList(null)); }, [api]);
  return list;
}

/** A22: an entity chosen from the list (an unknown name is kept and marked); typed when the list cannot be read. */
export function EntityPicker({ label = "Entity", value, entities, onChange }: { label?: string; value: string; entities: DataEntity[] | null | undefined; onChange: (v: string) => void }) {
  const known = !value || !entities || entities.some((e) => e.name.toLowerCase() === value.toLowerCase() || e.id === value);
  return <Field label={label} hint={!known ? "No entity is called " + value + "; choose one from the list" : undefined}>{(id) => entities
    ? <Select id={id} value={value} onChange={(e) => onChange(e.target.value)} options={[{ value: "", label: "Choose an entity" },
      ...entities.map((e) => ({ value: e.name, label: e.name + (e.folder ? " (" + e.folder + ")" : "") })), ...(!known ? [{ value, label: value + " (not found)" }] : [])]} />
    : <TextInput id={id} value={value} onChange={(e) => onChange(e.target.value)} />}</Field>;
}

/** The fields of the entity named, for the pickers. */
export const entityFields = (entities: DataEntity[] | null | undefined, name?: string) =>
  (entities ?? []).find((e) => e.name.toLowerCase() === (name ?? "").toLowerCase() || e.id === name)?.fields ?? [];

/** The settings of a Records list in the builder (A11, A22). buttonEditor draws a row button's own settings. */
export function RecordsEditor({ c, entities, pageFields, onChange, buttonEditor }: { c: AppComponent; entities: DataEntity[] | null | undefined; pageFields: string[];
  onChange: (c: AppComponent) => void; buttonEditor: (b: AppComponent, onChange: (b: AppComponent) => void) => ReactNode }) {
  const fields = entityFields(entities, c.entity);
  const names = fields.map((f) => f.name);
  const filters = c.filters ?? [];
  const setFilter = (i: number, f: Partial<RecordsFilter>) => onChange({ ...c, filters: filters.map((x, j) => j === i ? { ...x, ...f } : x) });
  const buttons = c.row_buttons ?? [];
  const [open, setOpen] = useState<string | null>(null);
  const newButton = (): AppComponent => { let i = 1; while (buttons.some((b) => b.id === "row" + i)) i++;
    return { id: "row" + i, kind: "button", label: "Open", style: "secondary", after: "keep", action: { kind: "update_record", entity: c.entity ?? "", record: "{row_id}", values: {} } }; };
  const fieldList = <datalist id={"cc-recf-" + c.id}>{pageFields.map((f) => <option key={f} value={"{" + f + "}"} />)}</datalist>;
  return <div className="cc-app-recedit">
    <EntityPicker value={c.entity ?? ""} entities={entities} onChange={(x) => onChange({ ...c, entity: x, columns: [], sort: "", filters: [] })} />
    <Field label="Title">{(id) => <TextInput id={id} value={c.title ?? ""} onChange={(e) => onChange({ ...c, title: e.target.value })} />}</Field>
    {names.length > 0 ? <fieldset className="cc-app-multi"><legend>Columns <span className="cc-none">(none ticked: every field)</span></legend>
      {names.map((n) => <label key={n} className="st-check-line"><input type="checkbox" checked={(c.columns ?? []).includes(n)}
        onChange={(e) => onChange({ ...c, columns: e.target.checked ? [...(c.columns ?? []), n] : (c.columns ?? []).filter((x) => x !== n) })} /> {n}</label>)}</fieldset>
      : <Field label="Columns" hint="Names separated by commas; empty: every field">{(id) => <TextInput id={id} value={(c.columns ?? []).join(", ")}
        onChange={(e) => onChange({ ...c, columns: e.target.value.split(",").map((x) => x.trim()).filter(Boolean) })} />}</Field>}
    <div className="cc-appb-pair">
      <Field label="Sort by">{(id) => names.length ? <Select id={id} value={c.sort ?? ""} onChange={(e) => onChange({ ...c, sort: e.target.value })}
        options={[{ value: "", label: "Newest first" }, ...names.map((n) => ({ value: n, label: n }))]} />
        : <TextInput id={id} value={c.sort ?? ""} onChange={(e) => onChange({ ...c, sort: e.target.value })} />}</Field>
      <Field label="Order">{(id) => <Select id={id} value={c.descending ? "desc" : "asc"} onChange={(e) => onChange({ ...c, descending: e.target.value === "desc" || undefined })}
        options={[{ value: "asc", label: "A to Z, low to high" }, { value: "desc", label: "Z to A, high to low" }]} />}</Field>
    </div>
    <div className="cc-appb-pair">
      <Field label="Rows a page">{(id) => <TextInput id={id} type="number" min={1} max={500} placeholder="100" value={c.limit ?? ""}
        onChange={(e) => onChange({ ...c, limit: e.target.value === "" ? undefined : Math.max(1, Math.min(500, Math.round(Number(e.target.value)))) })} />}</Field>
      <label className="st-check-line cc-app-check"><input type="checkbox" checked={!!c.export} onChange={(e) => onChange({ ...c, export: e.target.checked || undefined })} /> People may export it as CSV</label>
    </div>
    <h3 className="cc-appb-sub">Filters</h3>
    {fieldList}
    {filters.map((f, i) => <div key={i} className="cc-app-filter" role="group" aria-label={"Filter " + (i + 1)}>
      {names.length ? <Select aria-label={"Filter " + (i + 1) + ": field"} value={f.field} onChange={(e) => setFilter(i, { field: e.target.value })}
        options={[{ value: "", label: "Field" }, ...names.map((n) => ({ value: n, label: n }))]} />
        : <TextInput aria-label={"Filter " + (i + 1) + ": field"} value={f.field} onChange={(e) => setFilter(i, { field: e.target.value })} />}
      <Select aria-label={"Filter " + (i + 1) + ": test"} value={f.op ?? "="} onChange={(e) => setFilter(i, { op: e.target.value })} options={OPS.map(([value, label]) => ({ value, label }))} />
      {!["empty", "not_empty"].includes(f.op ?? "=") && <TextInput aria-label={"Filter " + (i + 1) + ": value"} list={"cc-recf-" + c.id} placeholder="A value or {field}" value={f.value ?? ""}
        onChange={(e) => setFilter(i, { value: e.target.value })} />}
      <button type="button" className="cc-link" aria-label={"Remove filter " + (i + 1)} onClick={() => onChange({ ...c, filters: filters.filter((_, j) => j !== i) })}>Remove</button>
    </div>)}
    <p className="cc-appb-note">{filters.length ? "A filter whose {field} is still empty is left out, so the list shows everything until it is typed." : "No filters: the list shows every record."}</p>
    <Button kind="plain" onClick={() => onChange({ ...c, filters: [...filters, { field: "", op: "=", value: "" }] })}>+ Add a filter</Button>
    <h3 className="cc-appb-sub">Buttons on each row</h3>
    {buttons.map((b, i) => <div key={b.id} className="cc-app-rowedit" role="group" aria-label={"Row button " + (b.label || b.id)}>
      <div className="cc-inline"><button type="button" className="cc-link" aria-expanded={open === b.id} onClick={() => setOpen(open === b.id ? null : b.id)}>{(open === b.id ? "▾ " : "▸ ") + (b.label || b.id)}</button>
        <span className="ov-fill" />
        <button type="button" className="cc-link" aria-label={"Remove row button " + (b.label || b.id)} onClick={() => onChange({ ...c, row_buttons: buttons.filter((_, j) => j !== i) })}>Remove</button></div>
      {open === b.id && buttonEditor(b, (x) => onChange({ ...c, row_buttons: buttons.map((y, j) => j === i ? x : y) }))}
    </div>)}
    <p className="cc-appb-note">A row button acts on its row: {"{row_id}"} is the record, {"{row_<field>}"} its values, such as {"{row_status}"}.</p>
    {buttons.length < 10 && <Button kind="plain" onClick={() => { const b = newButton(); onChange({ ...c, row_buttons: [...buttons, b] }); setOpen(b.id); }}>+ Add a row button</Button>}
  </div>;
}
