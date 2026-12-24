import { readTextFile } from "../../components/textFile";
import "./consoleApi";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { CrApi, CrUser } from "../../api/cr";
import type { BucketFile, DataBucket, DataEntity, DataField, DataImportResult, DataRecord, DataRecordVersion } from "./consoleApi";
import { Button, Dialog, Field, HelpButton, Pager, Select, TabPanel, Tabs, TextInput, parseCsv, useListState, useRowsPerPage, type HelpTopic, PageError } from "../../components";
import type { ListState } from "../../components/useListState";
import { RefreshButton, RowMenu, rowClick, when } from "../../console/ListParts";
import { hiddenAgents } from "../../console/VersionHistory";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";

/**
 * Manage > Data store (gap G66): entities (tables of business records
 * whose fields an administrator defines) and storage buckets (file areas runs read and write). Agents use both with
 * the Data store toolkit. data.view sees, data.edit changes records and files, data.manage defines entities and buckets.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

const HELP: HelpTopic = { title: "Data store", about: "Business records and files that agents read and write while they run, kept in One CommandCenter.",
  items: [
    { name: "Entities", text: "Tables of records, such as suppliers or cases. An administrator defines the fields: text, number, yes/no, date (yyyy-MM-dd) "
      + "or a choice from a list, each required or not and unique or not. Agents use Create, Update, Get, Query and Delete record." },
    { name: "Storage buckets", text: "Named file areas. Agents upload, download, list and delete files while they run; repository files, by contrast, are read-only to runs." },
    { name: "Folder", text: "An entity or bucket with a folder is only for agents in that folder or below it. Empty: every agent may use it. "
      + "People need View on the folder to see it, Edit to change its records and files, and Manage to change or delete it." },
    { name: "Records", text: "Search, sort by a column and page through the records; the address keeps them. Export CSV gives the records that match; "
      + "Import CSV checks every row first and shows its errors. History shows each record's last 50 changes; Restore puts one back, also after a delete." },
    { name: "Who may do what", text: "See the data store; Change data store records and files; Define data store entities and buckets (administrators). "
      + "Changes made here are written to the audit trail." },
  ] };

const TYPE_LABEL: Record<string, string> = { text: "Text", number: "Number", boolean: "Yes/no", date: "Date", choice: "Choice" };
const size = (b: number) => b < 1024 ? b + " B" : b < 1048576 ? (b / 1024).toFixed(1) + " KB" : (b / 1048576).toFixed(1) + " MB";
const show = (v: unknown) => v === true ? "Yes" : v === false ? "No" : v == null ? "" : String(v);

export function DataStore({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  // manage review SD8: the tab, the open entity, its search, sort and page live in the address (#/data?tab=entities&entity=ent_1&q=acme)
  const list = useListState({ page: "data", keys: ["tab", "entity", "q", "sort", "page"], text: ["q"], defaults: { tab: "entities" } });
  const tab = list.values.tab || "entities";
  const can = { edit: user.permissions.includes("data.edit"), manage: user.permissions.includes("data.manage") };
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-data-title">
      <header className="cc-list-head">
        <PageTitle id="cc-data-title" name="Data store" />
        <HelpButton topic={HELP} /><PageIntro k="page:data" />
        <span className="ov-fill" />
      </header><PageTabs />
      <Tabs label="Data store" value={tab} onChange={(t) => list.set({ tab: t, entity: "", q: "", sort: "" })} tabs={[{ value: "entities", label: "Entities" }, { value: "buckets", label: "Storage buckets" }]}>
        <TabPanel value="entities"><Entities api={api} can={can} list={list} onNotice={onNotice} /></TabPanel>
        <TabPanel value="buckets"><Buckets api={api} can={can} onNotice={onNotice} /></TabPanel>
      </Tabs>
    </section>
  );
}

type Can = { edit: boolean; manage: boolean };

/** What the person may do with an entity or bucket: their permissions, narrowed by its folder when the server says (SD1). */
const canFor = (can: Can, x: { can_edit?: boolean; can_manage?: boolean }): Can => ({ edit: x.can_edit ?? can.edit, manage: x.can_manage ?? can.manage });

/** The agents that use an entity or bucket, asked before it is deleted (manage review SD4). */
function UsedBy({ api, kind, id }: { api: CrApi; kind: "entities" | "buckets"; id: string }) {
  const [agents, setAgents] = useState<string[] | null>(null);
  const [hidden, setHidden] = useState(0);
  useEffect(() => { api.dataUsedBy(kind, id).then((r) => { setHidden(r.hidden ?? 0); setAgents(r.agents); }, () => setAgents([])); }, [api, kind, id]);
  if (agents === null) return <span className="cc-none" role="status"> Checking where it is used…</span>;
  if (!agents.length && !hidden) return <span className="cc-none"> No agent names it.</span>;
  return <span> Used by {agents.length + hidden} agent{agents.length + hidden === 1 ? "" : "s"}: <span className="ui-mono">{agents.slice(0, 5).join(", ")}{agents.length > 5 ? " and " + (agents.length - 5) + " more" : ""}</span>{hiddenAgents(hidden, agents.length > 0)}. Change them first.</span>;
}

function Entities({ api, can, list: addr, onNotice }: { api: CrApi; can: Can; list: ListState; onNotice: (t: string) => void }) {
  const [list, setList] = useState<DataEntity[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<DataEntity | "new" | null>(null);
  const [deleting, setDeleting] = useState<DataEntity | null>(null);
  const load = useCallback(async () => { try { setList(await api.dataEntities()); setError(null); } catch (e) { setError(message(e)); } }, [api]);
  useEffect(() => { load(); }, [load]);
  const open = addr.values.entity ? (list ?? []).find((e) => e.id === addr.values.entity) : undefined;
  if (open) return <Records api={api} entity={open} can={canFor(can, open)} list={addr} onBack={() => { addr.set({ entity: "", q: "", sort: "" }); load(); }} onNotice={onNotice} />;
  const remove = (e: DataEntity) => api.deleteDataEntity(e.id).then(() => { onNotice("Deleted the entity " + e.name + " and its records."); setDeleting(null); load(); },
    (x) => { setDeleting(null); setError(message(x)); });
  return (
    <>
      {error && <PageError text={error} />}
      {list && addr.values.entity && !open && <p className="st-alert" role="alert">That entity is not in the list: it was deleted, or you may not see its folder.</p>}
      <div className="cc-list-tools">
        <div className="cc-list-filters">{list && <span className="cc-list-count">{list.length} entit{list.length === 1 ? "y" : "ies"}</span>}</div>
        <div className="cc-list-right" role="toolbar" aria-label="Entity tools">
          {can.manage && <Button kind="primary" onClick={() => setEditing("new")}>New entity</Button>}
          <RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {deleting && <div className="cc-list-bulk" role="alert"><span>Delete the entity {deleting.name} and its {deleting.records} records?<UsedBy api={api} kind="entities" id={deleting.id} /></span>
          <Button kind="danger" onClick={() => remove(deleting)}>Delete</Button><Button kind="plain" onClick={() => setDeleting(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Entities list">
            <thead><tr>{["Entity", "Folder", "Fields", "Records", "Last modified"].map((h) => <th key={h} scope="col">{h}</th>)}
              {can.manage && <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th>}</tr></thead>
            <tbody>
              {(list ?? []).map((e) => (
                <tr key={e.id} onClick={rowClick(() => addr.set({ entity: e.id, q: "", sort: "" }))}>
                  <td title={e.description ?? undefined}>{e.name}</td>
                  <td>{e.folder || "Every folder"}</td>
                  <td className="cc-clip" title={e.fields.map((f) => f.name).join(", ")}>{e.fields.map((f) => f.name).join(", ")}</td>
                  <td>{e.records.toLocaleString()}</td>
                  <td>{when(e.updated)}</td>
                  {can.manage && <td className="cc-list-menu">{canFor(can, e).manage && <RowMenu label={"Actions for " + e.name} items={[
                    { key: "edit", label: "Edit fields", onSelect: () => setEditing(e) },
                    { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setDeleting(e) }]} />}</td>}
                </tr>
              ))}
              {list && !list.length && <tr className="is-static"><td colSpan={6} className="cc-none">No entities yet.{can.manage ? " Make one with New entity." : ""}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={6} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
      </div>
      {editing && <EntityDialog api={api} entity={editing === "new" ? null : editing} onClose={() => setEditing(null)}
        onSaved={(t) => { onNotice(t); setEditing(null); load(); }} />}
    </>
  );
}

function EntityDialog({ api, entity, onClose, onSaved }: { api: CrApi; entity: DataEntity | null; onClose: () => void; onSaved: (t: string) => void }) {
  const [v, setV] = useState({ name: entity?.name ?? "", folder: entity?.folder ?? "", description: entity?.description ?? "" });
  const [fields, setFields] = useState<(DataField & { choicesText?: string })[]>(entity?.fields.map((f) => ({ ...f, choicesText: (f.choices ?? []).join(", ") }))
    // RU-067: field 1 starts empty; "name" is only a hint, so typing does not give "namecustomer".
    ?? [{ name: "", type: "text", required: true, unique: true }]);
  const [error, setError] = useState<string | null>(null);
  const setField = (i: number, f: Partial<DataField & { choicesText?: string }>) => setFields(fields.map((x, j) => j === i ? { ...x, ...f } : x));
  const save = () => api.saveDataEntity(entity?.id ?? null, { name: v.name.trim(), folder: v.folder.trim(), description: v.description,
    fields: fields.map(({ choicesText, ...f }) => ({ ...f, name: f.name.trim(), ...(f.type === "choice" ? { choices: (choicesText ?? "").split(",").map((c) => c.trim()).filter(Boolean) } : {}) })) })
    .then(() => onSaved((entity ? "Saved " : "Made the entity ") + v.name.trim() + "."), (e) => setError(message(e)));
  return (
    <Dialog open title={entity ? "Entity " + entity.name : "New entity"} width={760} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!v.name.trim() || !fields.length} onClick={save}>{entity ? "Save" : "Make the entity"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={80} placeholder="Suppliers" onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
        <Field label="Only for agents in folder" hint="Empty: every agent">{(id) => <TextInput id={id} value={v.folder} placeholder="Finance" onChange={(e) => setV({ ...v, folder: e.target.value })} />}</Field>
      </div>
      <Field label="Description">{(id) => <TextInput id={id} value={v.description} maxLength={500} onChange={(e) => setV({ ...v, description: e.target.value })} />}</Field>
      <h3 className="cc-log-title">Fields</h3>
      {entity && <p className="cc-none">Records keep their values when fields change; a value that no longer fits is checked the next time the record is saved.</p>}
      <table className="cc-list-table" aria-label="Fields">
        <thead><tr><th scope="col">Field</th><th scope="col">Type</th><th scope="col">Required</th><th scope="col">Unique</th><th scope="col">Choices</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
        <tbody>
          {fields.map((f, i) => (
            <tr key={i} className="is-static">
              <td><TextInput aria-label={"Field " + (i + 1) + " name"} value={f.name} maxLength={60} placeholder={i === 0 ? "name" : undefined}
                onChange={(e) => setField(i, { name: e.target.value })} /></td>
              <td><Select aria-label={"Field " + (i + 1) + " type"} value={f.type} onChange={(e) => setField(i, { type: e.target.value })}
                options={Object.entries(TYPE_LABEL).map(([value, label]) => ({ value, label }))} /></td>
              <td><input type="checkbox" aria-label={"Field " + (i + 1) + " required"} checked={!!f.required} onChange={(e) => setField(i, { required: e.target.checked })} /></td>
              <td><input type="checkbox" aria-label={"Field " + (i + 1) + " unique"} checked={!!f.unique} onChange={(e) => setField(i, { unique: e.target.checked })} /></td>
              <td>{f.type === "choice" && <TextInput aria-label={"Field " + (i + 1) + " choices"} placeholder="Open, Closed" value={f.choicesText ?? ""} onChange={(e) => setField(i, { choicesText: e.target.value })} />}</td>
              <td><Button kind="plain" aria-label={"Remove field " + (f.name || i + 1)} onClick={() => setFields(fields.filter((_, j) => j !== i))}>Remove</Button></td>
            </tr>
          ))}
        </tbody>
      </table>
      <p><Button kind="secondary" onClick={() => setFields([...fields, { name: "", type: "text", required: false, unique: false }])}>Add field</Button></p>
    </Dialog>
  );
}

/** A value that follows another after it has stopped changing for a while (the records search asks the server 300 ms after typing stops). */
function useSettled<T>(value: T, ms = 300): T {
  const [v, setV] = useState(value);
  useEffect(() => { const t = setTimeout(() => setV(value), ms); return () => clearTimeout(t); }, [value, ms]);
  return v;
}

const SYSTEM_COLS: [string, string][] = [["Id", "id"], ["Last modified", "updated"]];

/**
 * An entity's records (manage review SD8): searched, sorted and paged on the server, with the state in the address,
 * CSV export and import (checked first, with an error per row), bulk delete, and each record's history with restore (SD5).
 */
function Records({ api, entity, can, list, onBack, onNotice }: { api: CrApi; entity: DataEntity; can: Can; list: ListState; onBack: () => void; onNotice: (t: string) => void }) {
  const [data, setData] = useState<{ records: DataRecord[]; total: number } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<DataRecord | "new" | null>(null);
  const [deleting, setDeleting] = useState<DataRecord[] | null>(null);
  const [history, setHistory] = useState<string | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [undo, setUndo] = useState<{ id: string; version: string } | null>(null);
  const [importing, setImporting] = useState<{ file: string; rows: Record<string, string>[] } | null>(null);
  const picker = useRef<HTMLInputElement>(null);
  const [size, setSize] = useRowsPerPage("data-records", 50);
  const f = list.values;
  const q = useSettled((f.q ?? "").trim());
  const sort = f.sort ?? "";
  const params = JSON.stringify({ q, sort, limit: size, offset: (list.page - 1) * size });
  const load = useCallback(async () => {
    try { const d = await api.dataRecords(entity.id, JSON.parse(params)); setData(d); setSelected((x) => x.filter((id) => d.records.some((r) => r.id === id))); setError(null); }
    catch (e) { setError(message(e)); }
  }, [api, entity.id, params]);
  useEffect(() => { load(); }, [load]);
  const page = data?.records ?? [];
  const remove = async (rows: DataRecord[]) => {
    try {
      if (rows.length === 1) {
        await api.deleteDataRecord(entity.id, rows[0].id);
        const v = (await api.dataRecordHistory(entity.id, rows[0].id).catch(() => []))[0];
        setUndo(v && v.action === "delete" ? { id: rows[0].id, version: v.id } : null);
        onNotice("Deleted the record " + rows[0].id + ".");
      } else {
        const r = await api.deleteDataRecords(entity.id, rows.map((x) => x.id));
        setUndo(null);
        onNotice("Deleted " + r.deleted + " record" + (r.deleted === 1 ? "" : "s") + (r.missing.length ? "; " + r.missing.length + " were already gone" : "") + ".");
      }
      setDeleting(null); setSelected([]); load();
    } catch (e) { setDeleting(null); setError(message(e)); }
  };
  const restore = (u: { id: string; version: string }) => api.restoreDataRecord(entity.id, u.id, u.version)
    .then(() => { onNotice("The record " + u.id + " is back."); setUndo(null); load(); }, (e) => setError(message(e)));
  const read = async (file: File | undefined) => {
    if (!file) return;
    try {
      const t = parseCsv(await readTextFile(file));
      const rows = t.rows.filter((r) => r.some((c) => c.trim())).map((r) => Object.fromEntries(t.columns.map((c, i) => [c.trim(), r[i] ?? ""]).filter(([c]) => c && !["id", "created", "updated"].includes(c))));
      if (!rows.length) { setError("The file has no rows under its header row."); return; }
      setImporting({ file: file.name, rows });
    } catch (e) { setError(message(e)); }
  };
  const header = (label: string, key: string) => {
    const on = sort.replace(/^-/, "") === key, desc = on && sort.startsWith("-");
    return <th key={key} scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
      <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label}
        onClick={() => list.set({ sort: on && !desc ? "-" + key : on ? "" : key, page: "" })}>{label}</button></th>;
  };
  const cols = entity.fields.length + 3 + (can.edit ? 1 : 0);
  return (
    <>
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <Button kind="plain" onClick={onBack}>← Entities</Button>
          <strong>{entity.name}</strong>
          <span className="cc-list-search"><TextInput type="search" aria-label="Search records" placeholder="Search records" value={f.q ?? ""} onChange={(e) => list.set({ q: e.target.value })} /></span>
          {data && <span className="cc-list-count">{data.total.toLocaleString()} record{data.total === 1 ? "" : "s"}</span>}
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Record tools">
          {can.edit && <Button kind="primary" onClick={() => setEditing("new")}>Add record</Button>}
          {can.edit && <><input ref={picker} type="file" accept=".csv,text/csv" hidden aria-label="CSV file to import" onChange={(e) => { read(e.target.files?.[0]); e.target.value = ""; }} />
            <Button kind="secondary" onClick={() => picker.current?.click()}>Import CSV</Button></>}
          <a className="ui-btn ui-btn-secondary" href={api.dataRecordsCsvUrl(entity.id, { q, sort })} download>Export CSV</a>
          <RefreshButton onClick={load} /></div>
      </div>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-list-panel">
        {undo && <div className="cc-list-bulk" role="status"><span>Deleted the record {undo.id}.</span><Button kind="secondary" onClick={() => restore(undo)}>Undo</Button>
          <Button kind="plain" onClick={() => setUndo(null)}>Close</Button></div>}
        {!deleting && selected.length > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="Selected records"><span>{selected.length} selected</span>
          <Button kind="danger" onClick={() => setDeleting(page.filter((r) => selected.includes(r.id)))}>Delete…</Button>
          <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button></div>}
        {deleting && <div className="cc-list-bulk" role="alert"><span>{deleting.length === 1 ? "Delete the record " + deleting[0].id + "?" : "Delete " + deleting.length + " records?"} Each can be put back from its history.</span>
          <Button kind="danger" onClick={() => remove(deleting)}>Delete</Button><Button kind="plain" onClick={() => setDeleting(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label={entity.name + " records"}>
            <thead><tr>
              {can.edit && <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={page.length > 0 && page.every((r) => selected.includes(r.id))}
                onChange={(e) => setSelected(e.target.checked ? page.map((r) => r.id) : [])} /></th>}
              {header(SYSTEM_COLS[0][0], SYSTEM_COLS[0][1])}
              {entity.fields.map((x) => header(x.name, x.name))}
              {header(SYSTEM_COLS[1][0], SYSTEM_COLS[1][1])}
              <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {page.map((r) => (
                <tr key={r.id} onClick={rowClick(() => can.edit && setEditing(r))} className={(selected.includes(r.id) ? "is-selected " : "") + (can.edit ? "" : "is-static")}>
                  {can.edit && <td className="cc-check"><input type="checkbox" aria-label={"Select " + r.id} checked={selected.includes(r.id)}
                    onChange={(e) => setSelected(e.target.checked ? [...selected, r.id] : selected.filter((x) => x !== r.id))} /></td>}
                  <td className="cc-mono">{r.id}</td>
                  {entity.fields.map((x) => <td key={x.name} className="cc-clip">{show(r.data[x.name])}</td>)}
                  <td title={r.updated_by ?? undefined}>{when(r.updated)}</td>
                  <td className="cc-list-menu"><RowMenu label={"Actions for record " + r.id} items={[
                    ...(can.edit ? [{ key: "edit", label: "Edit", onSelect: () => setEditing(r) }] : []),
                    { key: "history", label: "History", onSelect: () => setHistory(r.id) },
                    ...(can.edit ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setDeleting([r]) }] : [])]} /></td>
                </tr>
              ))}
              {data && !page.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{q ? "No records match." : "No records yet."}</td></tr>}
              {!data && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {data && <Pager total={data.total} page={list.page} size={size} onPage={list.setPage} onSize={setSize} />}
      </div>
      {editing && <RecordDialog api={api} entity={entity} record={editing === "new" ? null : editing} onClose={() => setEditing(null)}
        onSaved={(t) => { onNotice(t); setEditing(null); load(); }} />}
      {history && <HistoryDialog api={api} entity={entity} id={history} canEdit={can.edit} onClose={() => setHistory(null)} onRestored={(t) => { onNotice(t); setHistory(null); load(); }} />}
      {importing && <ImportDialog api={api} entity={entity} file={importing.file} rows={importing.rows} onClose={() => setImporting(null)} onDone={(t) => { onNotice(t); setImporting(null); load(); }} />}
    </>
  );
}

const ACTION_LABEL: Record<string, string> = { create: "Added", update: "Changed", delete: "Deleted", restore: "Put back", earlier: "Before versions were kept" };

/** A record's kept versions, newest first, each with its values; Restore puts one back (manage review SD5). */
function HistoryDialog({ api, entity, id, canEdit, onClose, onRestored }: { api: CrApi; entity: DataEntity; id: string; canEdit: boolean; onClose: () => void; onRestored: (t: string) => void }) {
  const [versions, setVersions] = useState<DataRecordVersion[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.dataRecordHistory(entity.id, id).then(setVersions, (e) => setError(message(e))); }, [api, entity.id, id]);
  const restore = (v: DataRecordVersion) => api.restoreDataRecord(entity.id, id, v.id).then(() => onRestored("Put back the version of " + when(v.changed) + " of record " + id + "."), (e) => setError(message(e)));
  return (
    <Dialog open title={"History of record " + id} width={760} onClose={onClose} footer={<Button kind="plain" onClick={onClose}>Close</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="cc-list-hint">The last 50 changes are kept. Restore puts a version's values back; a deleted record comes back with the same id.</p>
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Versions">
          <thead><tr><th scope="col">When</th><th scope="col">What</th><th scope="col">By</th><th scope="col">Values</th><th scope="col"><span className="st-sr">Restore</span></th></tr></thead>
          <tbody>
            {(versions ?? []).map((v, i) => (
              <tr key={v.id} className="is-static">
                <td>{when(v.changed)}</td><td>{ACTION_LABEL[v.action] ?? v.action}</td><td>{v.changed_by ?? <span className="cc-none">–</span>}</td>
                <td className="cc-clip" title={JSON.stringify(v.value)}>{entity.fields.map((x) => v.value && v.value[x.name] != null ? x.name + ": " + show(v.value[x.name]) : null).filter(Boolean).join("; ")}</td>
                <td>{canEdit && (i > 0 || v.action === "delete") && <Button kind="plain" aria-label={"Restore the version of " + when(v.changed)} onClick={() => restore(v)}>Restore</Button>}</td>
              </tr>
            ))}
            {versions && !versions.length && <tr className="is-static"><td colSpan={5} className="cc-none">No changes kept yet.</td></tr>}
            {!versions && !error && <tr className="is-static"><td colSpan={5} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
    </Dialog>
  );
}

/** CSV rows checked on the server first (nothing added), shown with an error per row; then the rows that pass are added. */
function ImportDialog({ api, entity, file, rows, onClose, onDone }: { api: CrApi; entity: DataEntity; file: string; rows: Record<string, string>[]; onClose: () => void; onDone: (t: string) => void }) {
  const [check, setCheck] = useState<DataImportResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => { api.importDataRecords(entity.id, rows, true).then(setCheck, (e) => setError(message(e))); }, [api, entity.id, rows]);
  const good = check ? check.results.filter((r) => r.ok).length : 0;
  const bad = check ? check.results.filter((r) => !r.ok) : [];
  const columns = Object.keys(rows[0] ?? {});
  const unknown = columns.filter((c) => !entity.fields.some((x) => x.name.toLowerCase() === c.toLowerCase()));
  const add = () => { setBusy(true); api.importDataRecords(entity.id, rows, false).then((r) => {
    const failed = r.results.filter((x) => !x.ok).length;
    onDone("Added " + r.created + " record" + (r.created === 1 ? "" : "s") + " from " + file + (failed ? "; " + failed + " row" + (failed === 1 ? "" : "s") + " had errors and were left out" : "") + ".");
  }, (e) => { setBusy(false); setError(message(e)); }); };
  return (
    <Dialog open title={"Import " + file + " into " + entity.name} width={820} onClose={onClose} footer={<>
      <span className="st-bar-fill" /><Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!check || !good || busy} onClick={add}>{"Add " + good + " record" + (good === 1 ? "" : "s")}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="cc-list-hint">{rows.length} row{rows.length === 1 ? "" : "s"}. {check ? good + " can be added, " + bad.length + " ha" + (bad.length === 1 ? "s" : "ve") + " errors." : "Checking…"}
        {unknown.length > 0 && " Columns the entity does not have: " + unknown.join(", ") + "."}</p>
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Rows to import">
          <thead><tr><th scope="col">Row</th>{columns.map((c) => <th key={c} scope="col">{c}</th>)}<th scope="col">Check</th></tr></thead>
          <tbody>
            {rows.slice(0, 50).map((r, i) => { const res = check?.results[i];
              return <tr key={i} className="is-static"><td>{i + 1}</td>{columns.map((c) => <td key={c} className="cc-clip">{r[c]}</td>)}
                <td className={res && !res.ok ? "cc-bad" : undefined}>{!res ? "" : res.ok ? "OK" : res.error}</td></tr>; })}
          </tbody>
        </table>
      </div>
      {rows.length > 50 && <p className="cc-none">The first 50 rows are shown.{bad.filter((b) => b.row > 50).length ? " Errors further down: " + bad.filter((b) => b.row > 50).slice(0, 10).map((b) => "row " + b.row + ": " + b.error).join("; ") : ""}</p>}
    </Dialog>
  );
}

function RecordDialog({ api, entity, record, onClose, onSaved }: { api: CrApi; entity: DataEntity; record: DataRecord | null; onClose: () => void; onSaved: (t: string) => void }) {
  const [v, setV] = useState<Record<string, string | boolean>>(() => Object.fromEntries(entity.fields.map((f) => {
    const x = record?.data[f.name];
    return [f.name, f.type === "boolean" ? x === true : x == null ? "" : String(x)];
  })));
  const [error, setError] = useState<string | null>(null);
  const save = () => api.saveDataRecord(entity.id, record?.id ?? null, Object.fromEntries(entity.fields.map((f) => [f.name, v[f.name] === "" ? null : v[f.name]])))
    .then((r) => onSaved((record ? "Saved the record " : "Added the record ") + r.id + "."), (e) => setError(message(e)));
  return (
    <Dialog open title={record ? "Record " + record.id : "New " + entity.name + " record"} width={620} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" onClick={save}>{record ? "Save" : "Add"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {entity.fields.map((f) => (
        <Field key={f.name} label={f.name + (f.required ? " (required)" : "")} hint={TYPE_LABEL[f.type] + (f.unique ? ", unique" : "")}>
          {(id) => f.type === "boolean"
            ? <input id={id} type="checkbox" checked={v[f.name] === true} onChange={(e) => setV({ ...v, [f.name]: e.target.checked })} />
            : f.type === "choice"
              ? <Select id={id} value={String(v[f.name])} onChange={(e) => setV({ ...v, [f.name]: e.target.value })}
                  options={[{ value: "", label: "(none)" }, ...(f.choices ?? []).map((c) => ({ value: c, label: c }))]} />
              : <TextInput id={id} type={f.type === "number" ? "number" : f.type === "date" ? "date" : "text"} value={String(v[f.name])}
                  onChange={(e) => setV({ ...v, [f.name]: e.target.value })} />}
        </Field>
      ))}
    </Dialog>
  );
}

function Buckets({ api, can, onNotice }: { api: CrApi; can: Can; onNotice: (t: string) => void }) {
  const [list, setList] = useState<DataBucket[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<DataBucket | "new" | null>(null);
  const [deleting, setDeleting] = useState<DataBucket | null>(null);
  const [open, setOpen] = useState<DataBucket | null>(null);
  const load = useCallback(async () => { try { setList(await api.dataBuckets()); setError(null); } catch (e) { setError(message(e)); } }, [api]);
  useEffect(() => { load(); }, [load]);
  if (open) return <BucketFiles api={api} bucket={open} can={canFor(can, open)} onBack={() => { setOpen(null); load(); }} onNotice={onNotice} />;
  const remove = (b: DataBucket) => api.deleteDataBucket(b.id).then(() => { onNotice("Deleted the bucket " + b.name + " and its files."); setDeleting(null); load(); },
    (x) => { setDeleting(null); setError(message(x)); });
  return (
    <>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-list-tools">
        <div className="cc-list-filters">{list && <span className="cc-list-count">{list.length} bucket{list.length === 1 ? "" : "s"}</span>}</div>
        <div className="cc-list-right" role="toolbar" aria-label="Bucket tools">
          {can.manage && <Button kind="primary" onClick={() => setEditing("new")}>New bucket</Button>}
          <RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {deleting && <div className="cc-list-bulk" role="alert"><span>Delete the bucket {deleting.name} and its {deleting.files} files?<UsedBy api={api} kind="buckets" id={deleting.id} /></span>
          <Button kind="danger" onClick={() => remove(deleting)}>Delete</Button><Button kind="plain" onClick={() => setDeleting(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Storage buckets list">
            <thead><tr>{["Bucket", "Folder", "Files", "Size", "Largest file"].map((h) => <th key={h} scope="col">{h}</th>)}
              {can.manage && <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th>}</tr></thead>
            <tbody>
              {(list ?? []).map((b) => (
                <tr key={b.id} onClick={rowClick(() => setOpen(b))}>
                  <td title={b.description ?? undefined}>{b.name}</td>
                  <td>{b.folder || "Every folder"}</td>
                  <td>{b.files}</td>
                  <td>{size(b.bytes)}</td>
                  <td>{b.max_mb} MB</td>
                  {can.manage && <td className="cc-list-menu">{canFor(can, b).manage && <RowMenu label={"Actions for " + b.name} items={[
                    { key: "edit", label: "Edit", onSelect: () => setEditing(b) },
                    { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setDeleting(b) }]} />}</td>}
                </tr>
              ))}
              {list && !list.length && <tr className="is-static"><td colSpan={6} className="cc-none">No buckets yet.{can.manage ? " Make one with New bucket." : ""}</td></tr>}
            </tbody>
          </table>
        </div>
      </div>
      {editing && <BucketDialog api={api} bucket={editing === "new" ? null : editing} onClose={() => setEditing(null)} onSaved={(t) => { onNotice(t); setEditing(null); load(); }} />}
    </>
  );
}

function BucketDialog({ api, bucket, onClose, onSaved }: { api: CrApi; bucket: DataBucket | null; onClose: () => void; onSaved: (t: string) => void }) {
  const [v, setV] = useState({ name: bucket?.name ?? "", folder: bucket?.folder ?? "", description: bucket?.description ?? "", max_mb: String(bucket?.max_mb ?? 25) });
  const [error, setError] = useState<string | null>(null);
  const save = () => api.saveDataBucket(bucket?.id ?? null, { name: v.name.trim(), folder: v.folder.trim(), description: v.description, max_mb: Number(v.max_mb) })
    .then(() => onSaved((bucket ? "Saved " : "Made the bucket ") + v.name.trim() + "."), (e) => setError(message(e)));
  return (
    <Dialog open title={bucket ? "Bucket " + bucket.name : "New storage bucket"} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!v.name.trim()} onClick={save}>{bucket ? "Save" : "Make the bucket"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={80} placeholder="Invoices" onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
      <Field label="Only for agents in folder" hint="Empty: every agent">{(id) => <TextInput id={id} value={v.folder} onChange={(e) => setV({ ...v, folder: e.target.value })} />}</Field>
      <Field label="Description">{(id) => <TextInput id={id} value={v.description} maxLength={500} onChange={(e) => setV({ ...v, description: e.target.value })} />}</Field>
      <Field label="Largest file (MB)">{(id) => <TextInput id={id} type="number" min={1} max={200} value={v.max_mb} onChange={(e) => setV({ ...v, max_mb: e.target.value })} />}</Field>
    </Dialog>
  );
}

function BucketFiles({ api, bucket, can, onBack, onNotice }: { api: CrApi; bucket: DataBucket; can: Can; onBack: () => void; onNotice: (t: string) => void }) {
  const [files, setFiles] = useState<BucketFile[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState("");
  const [deleting, setDeleting] = useState<BucketFile | null>(null);
  const picker = useRef<HTMLInputElement>(null);
  const load = useCallback(async () => { try { setFiles(await api.bucketFiles(bucket.id)); setError(null); } catch (e) { setError(message(e)); } }, [api, bucket.id]);
  useEffect(() => { load(); }, [load]);
  const shown = useMemo(() => (files ?? []).filter((f) => !q.trim() || f.path.toLowerCase().includes(q.trim().toLowerCase())), [files, q]);
  const upload = async (list: FileList | null) => {
    if (!list) return;
    try { for (const f of Array.from(list)) await api.uploadBucketFile(bucket.id, f.name, f); onNotice("Uploaded " + list.length + " file" + (list.length === 1 ? "" : "s") + " to " + bucket.name + "."); load(); }
    catch (e) { setError(message(e)); }
  };
  const remove = (f: BucketFile) => api.deleteBucketFile(bucket.id, f.path).then(() => { onNotice("Deleted " + f.path + "."); setDeleting(null); load(); },
    (e) => { setDeleting(null); setError(message(e)); });
  return (
    <>
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <Button kind="plain" onClick={onBack}>← Buckets</Button>
          <strong>{bucket.name}</strong>
          <span className="cc-list-search"><TextInput type="search" aria-label="Search files" placeholder="Search files" value={q} onChange={(e) => setQ(e.target.value)} /></span>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="File tools">
          {can.edit && <><input ref={picker} type="file" multiple hidden aria-label="Files to upload" onChange={(e) => { upload(e.target.files); e.target.value = ""; }} />
            <Button kind="primary" onClick={() => picker.current?.click()}>Upload</Button></>}
          <RefreshButton onClick={load} /></div>
      </div>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-list-panel">
        {deleting && <div className="cc-list-bulk" role="alert"><span>Delete {deleting.path} from {bucket.name}?</span>
          <Button kind="danger" onClick={() => remove(deleting)}>Delete</Button><Button kind="plain" onClick={() => setDeleting(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label={bucket.name + " files"}>
            <thead><tr><th scope="col">File</th><th scope="col">Size</th><th scope="col">Last modified</th><th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {shown.map((f) => (
                <tr key={f.path} className="is-static">
                  <td className="cc-clip">{f.path}</td><td>{size(f.bytes)}</td><td>{when(f.modified)}</td>
                  <td className="cc-list-menu"><span className="cc-inline"><a className="ui-btn ui-btn-plain" href={api.bucketFileUrl(bucket.id, f.path)} download>Download</a>
                    {can.edit && <Button kind="plain" aria-label={"Delete " + f.path} onClick={() => setDeleting(f)}>Delete</Button>}</span></td>
                </tr>
              ))}
              {files && !shown.length && <tr className="is-static"><td colSpan={4} className="cc-none">{files.length ? "No files match." : "No files yet."}</td></tr>}
            </tbody>
          </table>
        </div>
      </div>
    </>
  );
}
