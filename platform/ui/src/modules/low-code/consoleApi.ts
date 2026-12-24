import { CrApi, CrFailure } from "../../api/cr";
import type { CrError } from "../../api/cr";

/**
 * low-code's part of the console's API client (docs/architecture/13-modules.md, phase 6): its methods are added
 * to CrApi when this file is loaded (its pages import it), so the kernel's client (api/cr.ts) carries no module's calls.
 */
export type AppEmbed = { id: string; app_id: string; name: string; origins: string[]; created: string; created_by?: string; last_used?: string | null;
  /** A15: when it stops working, the role it acts as (narrower than the publisher), the fields it may fill, how often it was used. */
  expires?: string | null; act_as?: string | null; allowed_fields?: string[]; uses?: number; expired?: boolean };
/** A15: a new embed link's settings. */
export type AppEmbedNew = { name: string; origins: string[]; expires?: string; act_as?: string; allowed_fields?: string[] };
/** A11: which records a list shows: a search, a page, a sort, and the page's field values its filters use. */
export type RecordsQuery = { q?: string; page?: number; sort?: string; desc?: boolean; values?: Record<string, unknown> };
export type RecordsPage = { records: { id: string; data: Record<string, unknown> }[]; total: number; fields: { name: string; type?: string }[];
  page_size?: number; sort?: string; desc?: boolean };
/** A14: what pressing an app's buttons looked like over the last days. */
export type AppUsageReport = { total: number; days: { day: string; presses: number }[]; people: { name: string; presses: number }[]; buttons: { name: string; presses: number }[];
  last?: string | null; embeds: { name: string; uses?: number; last_used?: string | null }[] };
/** A14: what importing an app would do (check), or did. */
export type AppImport = { name: string; name_taken: boolean; needs: Record<string, string[]>; missing: { kind: string; name: string }[]; dropped: string[]; app?: AppInfo };
/** A25: an app's own look and behaviour. */
export type AppSettings = { accent?: string; logo?: string; language?: string; after_submit?: string };
/** A11: a list's filter: an entity field compared with a fixed value or a page field ({field}). */
export type RecordsFilter = { field: string; op?: string; value?: string };
export type AppInfo = { id: string; name: string; description?: string | null; audience: string[]; published_by: string; updated?: string; definition?: AppDefinition; can_edit?: boolean;
  /** A13: the folder ("" at the top), draft or live, the published version (0 before the first) and button presses in the last 30 days. */
  folder?: string; status?: "draft" | "live"; version?: number; has_draft?: boolean; used_30d?: number; may_use?: string[]; updated_by?: string | null;
  /** A12: who may change it (role:, team:, user:); empty: every app maker. */
  editors?: string[];
  /** A6: true when the pages given are the unpublished draft (asked for with draft). */
  draft_shown?: boolean;
  /** Run review M7: the named owner ("" when none), whose rights the buttons use (owner, else publisher), and whether that account is active. */
  owner?: string; acts_as?: string; acts_as_active?: boolean;
  /** Run review M9 (My apps): the person's favourite, and when they last opened it. */
  favourite?: boolean; last_opened?: string | null };
/** Run review M9: a page of My apps, with the views' counts and the folders of the apps shared with the person. */
export type MyAppsPage = { apps: AppInfo[]; total: number; counts: { all: number; favourites: number; recent: number }; folders: string[] };
export type MyAppsQuery = { q?: string; folder?: string; view?: string; sort?: string; offset?: number; limit?: number };
/** Run review M3: a run the person started by pressing an app's button. */
export type AppSubmission = { run_id: string; app_id: string; app_name: string; button: string; created: string; status: string; ended?: string | null;
  outputs?: Record<string, unknown>; error?: string; can_open?: boolean };
/** A6: a published version of an app. */
export type AppVersion = { version: number; name: string; comment?: string | null; published: string; published_by: string; live?: boolean; definition?: AppDefinition };
export type DataEntity = { id: string; name: string; folder: string; description?: string | null; fields: DataField[]; records: number; updated?: string; updated_by?: string | null;
  /** Manage review SD1: what the person may do with it by its folder (absent from older servers: the permissions alone). */
  can_edit?: boolean; can_manage?: boolean };
/** Manage review SD8: one page of records from the server: search, sort (created, updated, id or a field; - first for descending) and paging. */
export type DataRecordsQuery = { q?: string; sort?: string; limit?: number; offset?: number };
/** Manage review SD5: a kept version of a record. */
export type DataRecordVersion = { id: string; action: "create" | "update" | "delete" | "restore" | "earlier" | string; value: Record<string, unknown> | null; changed?: string | null; changed_by?: string | null };
export type DataImportResult = { results: { row: number; ok: boolean; id?: string; error?: string }[]; created: number };
export type DataRecord = { id: string; data: Record<string, unknown>; created?: string; created_by?: string | null; updated?: string; updated_by?: string | null };
export type DataBucket = { id: string; name: string; folder: string; description?: string | null; max_mb: number; files: number; bytes: number; can_edit?: boolean; can_manage?: boolean };
export type BucketFile = { path: string; bytes: number; modified: string };
export type AppPage = { id: string; title: string; components: AppComponent[];
  /** A21: how wide the page is, and one or two columns of parts. */
  width?: "narrow" | "wide" | "full"; columns?: 1 | 2 };
export type AppDefinition = { pages: AppPage[]; settings?: AppSettings };
/** The business data store (G66): entities with typed fields and their records, and storage buckets of files. */
export type DataField = { name: string; type: string; required?: boolean; unique?: boolean; choices?: string[] };
export type AppComponent = { id: string; kind: string; text?: string; name?: string; label?: string; hint?: string; type?: string; required?: boolean; choices?: string[];
  style?: string; requires?: string[];
  /** A10: a button's question asked before it runs (up to 300 characters). */
  confirm?: string; after?: "clear" | "keep"; action?: AppAction; entity?: string; title?: string; columns?: string[]; sort?: string;
  /** A8: a field's settings by type: currency code, Other allowed, the entity's field to choose from, the bucket for files, a formula, a fixed value. */
  currency?: string; allow_other?: boolean; field?: string; bucket?: string; formula?: string; default?: string; decimals?: number;
  /** A9: a field's own checks, and conditions that show it or make it required. */
  min?: string; max?: string; min_length?: number; max_length?: number; pattern?: string; pattern_message?: string;
  show_when?: AppCondition; required_when?: AppCondition;
  /** A11: a Records list's filters, sort direction, rows a page, CSV export and buttons on each row. */
  filters?: RecordsFilter[]; descending?: boolean; limit?: number; export?: boolean; row_buttons?: AppComponent[];
  /** A20: show the agent's or record's values under the message. */
  show_outputs?: boolean;
  /** A21: in a two-column page, the part takes the whole width. */
  span?: boolean };
/** A9: a condition on another field of the page: equal (=), not equal (!=), empty, or filled (not_empty). */
export type AppCondition = { field: string; op?: "=" | "!=" | "empty" | "not_empty"; value?: string };
/** A8/A24: what the server offers: components, field types and button actions, each switched on or off. */
export type AppRegistryEntry = { key: string; label: string; on: boolean; unavailable?: string };
/** Low-code apps (G67): pages of components; a button's action is kept by the server, the browser sends only which button and the fields. */
export type AppAction = { kind: string; agent?: string; runner?: string; pool?: string; inputs?: Record<string, unknown>; entity?: string; values?: Record<string, unknown>;
  queue?: string; data?: Record<string, unknown>; page?: string; success?: string;
  /** A10: the record to change or delete ({field}), the address to open. */
  record?: string; url?: string;
  /** A10b: the workflow to start and its reference; the process, bucket and file ({field}) to send; the task, answer and comment. */
  workflow?: string; reference?: string; process?: string; bucket?: string; file?: string; task?: string; outcome?: string; comment?: string };

declare module "../../api/cr" {
  interface CrApi {
    /** mine (A16): only the apps shared with the person, as on Run > My apps. */
    apps(mine?: boolean): Promise<AppInfo[]>;
    /** draft: the unpublished draft's pages (for its makers), else the published ones. */
    app(id: string, draft?: boolean): Promise<AppInfo>;
    saveApp(id: string | null, body: {
      name: string;
      description?: string;
      folder?: string;
      audience: string[];
      /** A12: who may use it and who may change it (role:, team:, user:). */
      may_use?: string[]; editors?: string[];
      definition: AppDefinition;
      /** A6: true keeps the pages as a draft (users still get the published version); comment: the note of a publish. */
      draft?: boolean;
      comment?: string;
    }): Promise<AppInfo>;
    /** A6: the draft becomes the next version. */
    publishApp(id: string, comment: string): Promise<AppInfo>;
    discardAppDraft(id: string): Promise<AppInfo>;
    appVersions(id: string): Promise<AppVersion[]>;
    appVersion(id: string, version: number | "draft"): Promise<AppVersion>;
    /** Publishes an earlier version again, as the next version. */
    restoreAppVersion(id: string, version: number): Promise<AppInfo>;
    appEmbeds(id: string): Promise<AppEmbed[]>;
    makeAppEmbed(id: string, body: AppEmbedNew): Promise<AppEmbed & {
      key: string;
      path: string;
    }>;
    deleteAppEmbed(id: string, embed: string): Promise<void>;
    /** A chat app package (zip) whose tab shows the embed link; the key is needed again, as only its hash is kept. */
    chatPackage(id: string, embed: string, key: string, baseUrl: string): Promise<Blob>;
    /** A14: a copy of the app as a new draft, under the name given (the server picks "<name> (copy)" when empty). */
    duplicateApp(id: string, name: string): Promise<AppInfo>;
    deleteApp(id: string): Promise<void>;
    /** requestId (run review M6): the same id sent again is refused (APP.REPEATED), so a retry does not act twice. */
    appAct(id: string, component: string, fields: Record<string, unknown>, draft?: boolean, requestId?: string): Promise<{
      run_id?: string;
      record_id?: string;
      /** A10: the address an "Open a link" button opens. */
      link?: string;
      item_id?: string;
      page?: string;
      message?: string;
      outputs?: Record<string, unknown>;
      /** A1: the data store entities the button changed; Records lists of them load again. */
      refresh?: string[];
    }>;
    appRun(id: string, runId: string): Promise<{
      status: string;
      outputs?: Record<string, unknown>;
      error?: string;
    }>;
    /** A8: the server's field types (and components, actions), so the builder offers only what is switched on. */
    appRegistry(): Promise<{ components: AppRegistryEntry[]; field_types: AppRegistryEntry[]; actions: AppRegistryEntry[] }>;
    /** A8: the choices of a "choice from an entity" or "person" field. */
    appOptions(id: string, component: string, draft?: boolean): Promise<{ value: string; label: string }[]>;
    /** A8: a file for a file field; the field's value is the returned path. */
    appUpload(id: string, component: string, file: File, draft?: boolean): Promise<{ path: string; name: string; bytes: number }>;
    appRecords(id: string, component: string, query?: RecordsQuery, draft?: boolean): Promise<RecordsPage>;
    /** A11: a list as a CSV file (when its maker allowed it). */
    appRecordsCsv(id: string, component: string, query?: RecordsQuery, draft?: boolean): Promise<Blob>;
    /** A11: a row button of a list pressed on one record. */
    appActRow(id: string, component: string, rowButton: string, record: string, fields: Record<string, unknown>, draft?: boolean, requestId?: string): ReturnType<CrApi["appAct"]>;
    /** Run review M9: Run > My apps, searched, filtered and paged on the server. */
    myApps(query?: MyAppsQuery): Promise<MyAppsPage>;
    /** Run review M3: the person's own submissions, of one app or (null) of every app; status: open, success, failed, stopped. */
    appSubmissions(id: string | null, query?: { status?: string; offset?: number; limit?: number }): Promise<{ items: AppSubmission[]; total: number }>;
    favouriteApp(id: string, on: boolean): Promise<{ id: string; favourite: boolean }>;
    /** Run review M7: names the app's owner ("" goes back to the publisher). */
    setAppOwner(id: string, owner: string, reason?: string): Promise<AppInfo>;
    /** A14: the app as one file, with what it needs; import (check: only say what would happen). */
    exportApp(id: string): Promise<Record<string, unknown>>;
    importApp(file: unknown, name?: string, check?: boolean): Promise<AppImport>;
    appUsage(id: string): Promise<AppUsageReport>;
    /** A10b: the Document Automation processes an app may send documents to (none when that module is off). */
    appDocumentProcesses(): Promise<{ id: string; name: string; folder?: string; status?: string }[]>;
    dataEntities(): Promise<DataEntity[]>;
    saveDataEntity(id: string | null, body: {
      name: string;
      folder: string;
      description?: string;
      fields: DataField[];
    }): Promise<DataEntity>;
    deleteDataEntity(id: string): Promise<void>;
    dataRecords(entity: string, q?: string | DataRecordsQuery): Promise<{
      records: DataRecord[];
      total: number;
    }>;
    /** Manage review SD4: the agents that name an entity or bucket, for the delete prompt. */
    dataUsedBy(kind: "entities" | "buckets", id: string): Promise<{ agents: string[]; hidden?: number; records?: number }>;
    dataRecordsCsvUrl(entity: string, q?: DataRecordsQuery): string;
    importDataRecords(entity: string, rows: Record<string, string>[], dryRun: boolean): Promise<DataImportResult>;
    deleteDataRecords(entity: string, ids: string[]): Promise<{ deleted: number; missing: string[] }>;
    dataRecordHistory(entity: string, id: string): Promise<DataRecordVersion[]>;
    restoreDataRecord(entity: string, id: string, version: string): Promise<DataRecord>;
    saveDataRecord(entity: string, id: string | null, data: Record<string, unknown>): Promise<DataRecord>;
    deleteDataRecord(entity: string, id: string): Promise<void>;
    dataBuckets(): Promise<DataBucket[]>;
    saveDataBucket(id: string | null, body: {
      name: string;
      folder: string;
      description?: string;
      max_mb: number;
    }): Promise<DataBucket>;
    deleteDataBucket(id: string): Promise<void>;
    bucketFiles(bucket: string): Promise<BucketFile[]>;
    bucketFileUrl(bucket: string, path: string): string;
    uploadBucketFile(bucket: string, path: string, file: Blob): Promise<{
      error?: CrError;
      path?: string;
    }>;
    deleteBucketFile(bucket: string, path: string): Promise<void>;
  }
}

CrApi.prototype.apps = async function (mine = false) { return (await this.request<{ apps?: AppInfo[] }>("GET", "apps" + (mine ? "?mine=1" : ""))).apps ?? []; };
CrApi.prototype.app = function (id: string, draft = false) { return this.request<AppInfo>("GET", "apps/" + encodeURIComponent(id) + (draft ? "?draft=1" : "")); };
CrApi.prototype.publishApp = function (id: string, comment: string) { return this.request<AppInfo>("POST", "apps/" + encodeURIComponent(id) + "/publish", { comment: comment.trim() }); };
CrApi.prototype.discardAppDraft = function (id: string) { return this.request<AppInfo>("POST", "apps/" + encodeURIComponent(id) + "/discard", {}); };
CrApi.prototype.appVersions = async function (id: string) { return (await this.request<{ versions?: AppVersion[] }>("GET", "apps/" + encodeURIComponent(id) + "/versions")).versions ?? []; };
CrApi.prototype.appVersion = function (id: string, version: number | "draft") { return this.request<AppVersion>("GET", "apps/" + encodeURIComponent(id) + "/versions/" + version); };
CrApi.prototype.restoreAppVersion = function (id: string, version: number) { return this.request<AppInfo>("POST", "apps/" + encodeURIComponent(id) + "/versions/" + version + "/restore", {}); };
CrApi.prototype.saveApp = function (id: string | null, body: { name: string; description?: string; folder?: string; audience: string[]; may_use?: string[]; editors?: string[];
  definition: AppDefinition; draft?: boolean; comment?: string }) {
  return this.request<AppInfo>(id ? "PUT" : "POST", "apps" + (id ? "/" + encodeURIComponent(id) : ""), body); };
CrApi.prototype.appEmbeds = async function (id: string) { return (await this.request<{ embeds?: AppEmbed[] }>("GET", "apps/" + encodeURIComponent(id) + "/embeds")).embeds ?? []; };
CrApi.prototype.makeAppEmbed = function (id: string, body: AppEmbedNew) { return this.request<AppEmbed & { key: string; path: string }>("POST", "apps/" + encodeURIComponent(id) + "/embeds", body); };
CrApi.prototype.deleteAppEmbed = async function (id: string, embed: string) { await this.request("DELETE", "apps/" + encodeURIComponent(id) + "/embeds/" + encodeURIComponent(embed)); };
/** A chat app package (zip) whose tab shows the embed link; the key is needed again, as only its hash is kept. */
CrApi.prototype.chatPackage = async function (id: string, embed: string, key: string, baseUrl: string) {
  const res = await this.fetcher(this.base + "apps/" + encodeURIComponent(id) + "/embeds/" + encodeURIComponent(embed) + "/chat-package", { method: "POST", credentials: "same-origin",
    headers: { "X-OOA-Request": "1", "Content-Type": "application/json" }, body: JSON.stringify({ key, base_url: baseUrl }) });
  if (!res.ok) { let d: { error?: CrError } = {}; try { d = JSON.parse(await res.text()); } catch { /* not JSON */ } throw new CrFailure(res.status, d.error ?? { code: "HTTP." + res.status, message: res.statusText || "Failed" }); }
  return res.blob();
};
CrApi.prototype.duplicateApp = function (id: string, name: string) { return this.request<AppInfo>("POST", "apps/" + encodeURIComponent(id) + "/duplicate", { name: name.trim() }); };
CrApi.prototype.deleteApp = async function (id: string) { await this.request("DELETE", "apps/" + encodeURIComponent(id)); };
CrApi.prototype.appAct = function (id: string, component: string, fields: Record<string, unknown>, draft = false, requestId?: string) {
  return this.request<{ run_id?: string; record_id?: string; item_id?: string; page?: string; message?: string; outputs?: Record<string, unknown>; refresh?: string[]; link?: string }>("POST", "apps/" + encodeURIComponent(id) + "/act",
    { component, fields, ...(draft ? { draft: true } : {}), ...(requestId ? { request_id: requestId } : {}) }); };
const qs = (o: Record<string, string | number | undefined>) => { const p = new URLSearchParams();
  for (const [k, v] of Object.entries(o)) if (v !== undefined && v !== "" && !(k === "offset" && v === 0)) p.set(k, String(v));
  const t = p.toString(); return t ? "?" + t : ""; };
CrApi.prototype.myApps = async function (query: MyAppsQuery = {}) {
  const r = await this.request<Partial<MyAppsPage>>("GET", "apps/mine" + qs(query));
  return { apps: r.apps ?? [], total: r.total ?? 0, counts: r.counts ?? { all: 0, favourites: 0, recent: 0 }, folders: r.folders ?? [] }; };
CrApi.prototype.appSubmissions = async function (id: string | null, query: { status?: string; offset?: number; limit?: number } = {}) {
  const r = await this.request<{ items?: AppSubmission[]; total?: number }>("GET", (id ? "apps/" + encodeURIComponent(id) + "/submissions" : "apps/submissions") + qs(query));
  return { items: r.items ?? [], total: r.total ?? 0 }; };
CrApi.prototype.favouriteApp = function (id: string, on: boolean) { return this.request<{ id: string; favourite: boolean }>("PUT", "apps/" + encodeURIComponent(id) + "/favourite", { on }); };
CrApi.prototype.setAppOwner = function (id: string, owner: string, reason = "") { return this.request<AppInfo>("PUT", "apps/" + encodeURIComponent(id) + "/owner", { owner, ...(reason.trim() ? { reason: reason.trim() } : {}) }); };
CrApi.prototype.appRun = function (id: string, runId: string) { return this.request<{ status: string; outputs?: Record<string, unknown>; error?: string }>("GET", "apps/" + encodeURIComponent(id) + "/runs/" + encodeURIComponent(runId)); };
/** A11: a list's query as the server reads it: q, page, sort, desc, draft, and v.<field> for the page's values. */
export function recordsParams(query: RecordsQuery = {}, draft = false) {
  const p = new URLSearchParams();
  if (query.q?.trim()) p.set("q", query.q.trim());
  if (query.page && query.page > 1) p.set("page", String(query.page));
  if (query.sort) { p.set("sort", query.sort); p.set("desc", query.desc ? "1" : "0"); }
  for (const [k, v] of Object.entries(query.values ?? {})) if (v !== undefined && v !== null && v !== "" && typeof v !== "object") p.set("v." + k, String(v));
  if (draft) p.set("draft", "1");
  const t = p.toString();
  return t ? "?" + t : "";
}
CrApi.prototype.appRecords = function (id: string, component: string, query: RecordsQuery = {}, draft = false) {
  return this.request<RecordsPage>("GET", "apps/" + encodeURIComponent(id) + "/records/" + encodeURIComponent(component) + recordsParams(query, draft)); };
CrApi.prototype.appRecordsCsv = async function (id: string, component: string, query: RecordsQuery = {}, draft = false) {
  const res = await this.fetcher(this.base + "apps/" + encodeURIComponent(id) + "/records/" + encodeURIComponent(component) + "/csv" + recordsParams(query, draft), { credentials: "same-origin" });
  if (!res.ok) { let d: { error?: CrError } = {}; try { d = JSON.parse(await res.text()); } catch { /* not JSON */ } throw new CrFailure(res.status, d.error ?? { code: "HTTP." + res.status, message: res.statusText || "Failed" }); }
  return res.blob();
};
CrApi.prototype.appActRow = function (id: string, component: string, rowButton: string, record: string, fields: Record<string, unknown>, draft = false, requestId?: string) {
  return this.request("POST", "apps/" + encodeURIComponent(id) + "/act", { component, row_button: rowButton, record, fields, ...(draft ? { draft: true } : {}), ...(requestId ? { request_id: requestId } : {}) }); };
CrApi.prototype.exportApp = function (id: string) { return this.request<Record<string, unknown>>("GET", "apps/" + encodeURIComponent(id) + "/export"); };
CrApi.prototype.importApp = function (file: unknown, name?: string, check = false) {
  return this.request<AppImport>("POST", "apps/import", { file, ...(name?.trim() ? { name: name.trim() } : {}), ...(check ? { check: true } : {}) }); };
CrApi.prototype.appDocumentProcesses = async function () { return (await this.request<{ processes?: { id: string; name: string; folder?: string; status?: string }[] }>("GET", "apps/document-processes")).processes ?? []; };
CrApi.prototype.appUsage = function (id: string) { return this.request<AppUsageReport>("GET", "apps/" + encodeURIComponent(id) + "/usage"); };
CrApi.prototype.appRegistry = function () { return this.request("GET", "apps/registry"); };
CrApi.prototype.appOptions = async function (id: string, component: string, draft = false) {
  return (await this.request<{ options?: { value: string; label: string }[] }>("GET", "apps/" + encodeURIComponent(id) + "/options/" + encodeURIComponent(component) + (draft ? "?draft=1" : ""))).options ?? []; };
CrApi.prototype.appUpload = async function (id: string, component: string, file: File, draft = false) {
  const res = await this.fetcher(this.base + "apps/" + encodeURIComponent(id) + "/files/" + encodeURIComponent(component) + "?" + new URLSearchParams({ name: file.name, ...(draft ? { draft: "1" } : {}) }).toString(),
    { method: "PUT", credentials: "same-origin", headers: { "X-OOA-Request": "1", "Content-Type": "application/octet-stream" }, body: file });
  const text = await res.text();
  let d: { error?: CrError; path?: string; name?: string; bytes?: number } = {};
  try { d = JSON.parse(text); } catch { /* not JSON */ }
  if (!res.ok) throw new CrFailure(res.status, d.error ?? { code: "HTTP." + res.status, message: res.statusText || "Upload failed" });
  return { path: d.path ?? "", name: d.name ?? file.name, bytes: d.bytes ?? file.size };
};
CrApi.prototype.dataEntities = async function () { return (await this.request<{ entities?: DataEntity[] }>("GET", "data/entities")).entities ?? []; };
CrApi.prototype.saveDataEntity = function (id: string | null, body: { name: string; folder: string; description?: string; fields: DataField[] }) {
  return this.request<DataEntity>(id ? "PUT" : "POST", "data/entities" + (id ? "/" + encodeURIComponent(id) : ""), body); };
CrApi.prototype.deleteDataEntity = async function (id: string) { await this.request("DELETE", "data/entities/" + encodeURIComponent(id)); };
const recordsQuery = (q: string | DataRecordsQuery = "") => {
  const o: DataRecordsQuery = typeof q === "string" ? { q } : q;
  const p = new URLSearchParams();
  if (o.q?.trim()) p.set("q", o.q.trim());
  if (o.sort) { const desc = o.sort.startsWith("-"), k = o.sort.replace(/^-/, ""); if (["created", "updated", "id"].includes(k)) p.set("sort", o.sort); else { p.set("sort", k); if (desc) p.set("desc", "true"); } }
  if (o.limit != null) p.set("limit", String(o.limit));
  if (o.offset != null) p.set("offset", String(o.offset));
  const s = p.toString();
  return s ? "?" + s : "";
};
const recordsOf = (entity: string) => "data/entities/" + encodeURIComponent(entity) + "/records";
CrApi.prototype.dataRecords = function (entity: string, q: string | DataRecordsQuery = "") { return this.request<{ records: DataRecord[]; total: number }>("GET", recordsOf(entity) + recordsQuery(q)); };
CrApi.prototype.dataUsedBy = function (kind: "entities" | "buckets", id: string) { return this.request<{ agents: string[]; hidden?: number; records?: number }>("GET", "data/" + kind + "/" + encodeURIComponent(id) + "/used-by"); };
CrApi.prototype.dataRecordsCsvUrl = function (entity: string, q: DataRecordsQuery = {}) { return this.base + "data/entities/" + encodeURIComponent(entity) + "/records.csv" + recordsQuery({ q: q.q, sort: q.sort }); };
CrApi.prototype.importDataRecords = function (entity: string, rows: Record<string, string>[], dryRun: boolean) { return this.request<DataImportResult>("POST", recordsOf(entity) + "/import", { rows, dry_run: dryRun }); };
CrApi.prototype.deleteDataRecords = function (entity: string, ids: string[]) { return this.request<{ deleted: number; missing: string[] }>("POST", recordsOf(entity) + "/delete", { ids }); };
CrApi.prototype.dataRecordHistory = async function (entity: string, id: string) { return (await this.request<{ versions?: DataRecordVersion[] }>("GET", recordsOf(entity) + "/" + encodeURIComponent(id) + "/history")).versions ?? []; };
CrApi.prototype.restoreDataRecord = function (entity: string, id: string, version: string) { return this.request<DataRecord>("POST", recordsOf(entity) + "/" + encodeURIComponent(id) + "/restore", { version }); };
CrApi.prototype.saveDataRecord = function (entity: string, id: string | null, data: Record<string, unknown>) {
  return this.request<DataRecord>(id ? "PUT" : "POST", "data/entities/" + encodeURIComponent(entity) + "/records" + (id ? "/" + encodeURIComponent(id) : ""), { data }); };
CrApi.prototype.deleteDataRecord = async function (entity: string, id: string) { await this.request("DELETE", "data/entities/" + encodeURIComponent(entity) + "/records/" + encodeURIComponent(id)); };
CrApi.prototype.dataBuckets = async function () { return (await this.request<{ buckets?: DataBucket[] }>("GET", "data/buckets")).buckets ?? []; };
CrApi.prototype.saveDataBucket = function (id: string | null, body: { name: string; folder: string; description?: string; max_mb: number }) {
  return this.request<DataBucket>(id ? "PUT" : "POST", "data/buckets" + (id ? "/" + encodeURIComponent(id) : ""), body); };
CrApi.prototype.deleteDataBucket = async function (id: string) { await this.request("DELETE", "data/buckets/" + encodeURIComponent(id)); };
CrApi.prototype.bucketFiles = async function (bucket: string) { return (await this.request<{ files?: BucketFile[] }>("GET", "data/buckets/" + encodeURIComponent(bucket) + "/files")).files ?? []; };
CrApi.prototype.bucketFileUrl = function (bucket: string, path: string) { return this.base + "data/buckets/" + encodeURIComponent(bucket) + "/file?path=" + encodeURIComponent(path); };
CrApi.prototype.uploadBucketFile = async function (bucket: string, path: string, file: Blob) {
  const res = await this.fetcher(this.base + "data/buckets/" + encodeURIComponent(bucket) + "/files?path=" + encodeURIComponent(path), { method: "PUT", credentials: "same-origin",
    headers: { "X-OOA-Request": "1", "Content-Type": "application/octet-stream" }, body: file });
  const text = await res.text();
  let d: { error?: CrError; path?: string } = {};
  try { d = JSON.parse(text); } catch { /* not JSON */ }
  if (!res.ok) throw new CrFailure(res.status, d.error ?? { code: "HTTP." + res.status, message: res.statusText || "Upload failed" });
  return d;
};
CrApi.prototype.deleteBucketFile = async function (bucket: string, path: string) { await this.request("DELETE", "data/buckets/" + encodeURIComponent(bucket) + "/files?path=" + encodeURIComponent(path)); };
