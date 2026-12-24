import { useCallback, useEffect, useMemo, useState } from "react";
import type { CredentialExpiry, CrApi, CrUser, DeletedCredential, VaultCredential, VaultCredentialPage, VaultCredentialRow, VaultFolder, VaultRequest, VaultStatus, VaultUse } from "../api/cr";
import { Button, ChoiceFilter, Dialog, Field, FilterSummary, HelpButton, Pager, PrincipalPicker, principalDirectory, Select, choiceText, choicesOf, choiceHas, chipsOf, pageRows,
  TextInput, type HelpTopic, PageError, useListState, useRowsPerPage } from "../components";
import { RefreshButton, RowMenu, rowClick, when, CloseView } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { HelpLinks } from "../shell/HelpLinks";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { csvCell } from "../components/csv";
import { takeFocus } from "../components/takeFocus";

/**
 * Manage > Credential vault (reviewed 31 Oct 2026): tabs Credentials, Vault folders (lockers)
 * and My requests (values each person fills in for their own runs). Values are encrypted and never shown again unless
 * marked not secret; agents get them only while running, and every use is audited. A folder can read its values live
 * from a company vault (HashiCorp, Azure Key Vault, AWS Secrets Manager, CyberArk).
 * Laid out as the design plan's list pattern (applied 31 Oct 2026): a count, tabs, one toolbar, Delete in a bar only
 * while rows are ticked, a ⋯ menu per row.
 * Review round 2 (1 Nov 2026): a credential and a vault folder open as their own pages (Attributes, Details, Your values;
 * Credentials, Members, Company vault), and deleting a credential or a folder and unlinking the company vault ask first.
 * Gap G30 (4 Nov 2026): a credential's expiry date, set in its Details, shown in the list with expired and expiring
 * soon (14 days or fewer) marked; agents check it with ooa.vault and may save new values when Settings allows.
 */
type Tab = "credentials" | "folders" | "requests" | "deleted";
const EXT: Record<string, string> = { hashicorp: "HashiCorp Vault", azure_keyvault: "Azure Key Vault", aws_secrets_manager: "AWS Secrets Manager", cyberark_ccp: "CyberArk Central Credential Provider",
  delinea: "Delinea Secret Server", beyondtrust: "BeyondTrust Password Safe", arcon: "ARCON PAM" };
const EXT_FIELDS: Record<string, [string, string, string][]> = {
  hashicorp: [["url", "Vault address", "https://vault.example.com:8200"], ["mount", "KV v2 mount", "secret"], ["namespace", "Namespace (Enterprise, optional)", ""]],
  azure_keyvault: [["url", "Key Vault address", "https://my-vault.vault.azure.net"], ["tenant_id", "Tenant id", ""], ["client_id", "Application (client) id", ""]],
  aws_secrets_manager: [["region", "Region", "eu-west-1"], ["access_key_id", "Access key id", "AKIA..."], ["endpoint", "Endpoint (optional, e.g. VPC endpoint)", ""]],
  cyberark_ccp: [["url", "Central Credential Provider address", "https://ccp.example.com"], ["app_id", "Application id", ""], ["safe", "Safe", ""], ["folder", "Folder (optional)", ""]],
  // round 4 A3: credential names are the secret's name or #id (Delinea), SYSTEM/ACCOUNT (BeyondTrust), SERVER/TARGETTYPE/USER[/HOST] (ARCON)
  delinea: [["url", "Secret Server address", "https://secretserver.example.com/SecretServer"], ["username", "User name", ""]],
  beyondtrust: [["url", "Password Safe address", "https://pws.example.com"], ["username", "Run as user", ""]],
  arcon: [["url", "GetTargetDevicePassKey address", "https://pam.example.com/api/ServicePassword/GetTargetDevicePassKey"], ["token_url", "Token address", "https://pam.example.com/api/token"],
    ["client_id", "Client id (optional)", ""], ["username", "ARCON user name", ""], ["open_hours", "Open for hours (default 1)", "1"]] };
const EXT_SECRET: Record<string, string> = { hashicorp: "Token", azure_keyvault: "Client secret", aws_secrets_manager: "Secret access key", cyberark_ccp: "Password (optional)", delinea: "Password", beyondtrust: "API key",
  arcon: "Password (or {\"client_secret\": \"...\", \"password\": \"...\"})" };
const PLACE: Record<string, string> = { owner: "Owner", manager: "Manager", participant: "Participant", consumer: "Consumer" };
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const list_ = (v?: string | string[] | null) => (Array.isArray(v) ? v : String(v ?? "").split(",")).map((x) => x.trim()).filter(Boolean);

/**
 * Manage review V7: the Credentials tab is a server page (search, filters, sort and the page in the address, as
 * Schedules). An older server without the page call gets the rows built from the folder list, filtered here.
 */
function rowsOf(folders: VaultFolder[]): VaultCredentialRow[] {
  const out: VaultCredentialRow[] = [];
  for (const f of folders) {
    const info = Object.fromEntries((f.credential_info ?? []).map((c) => [c.name, c]));
    const names = new Set([...f.credentials.map((c) => c.name), ...Object.keys(info)]);
    for (const n of names) {
      const cs = f.credentials.filter((c) => c.name === n);
      const last = [...cs].sort((a, b) => String(b.updated).localeCompare(String(a.updated)))[0];
      const ua = info[n]?.user_attributes ?? [], mine = info[n]?.my_values ?? [];
      out.push({ ...(info[n] ?? {}), locker: f.name, name: n, attributes: cs.map((c) => c.attribute), user_attributes: ua, my_values: mine, owner: info[n]?.owner ?? "",
        updated: last?.updated, my_role: f.my_role, external: f.external?.provider ?? null, can_change: writer(f) || (f.my_role === "participant" && info[n]?.owner === undefined),
        needs_mine: ua.some((a) => !mine.includes(a)) });
    }
  }
  return out.sort((a, b) => (a.locker + "/" + a.name).localeCompare(b.locker + "/" + b.name));
}
const writer = (f: VaultFolder) => f.my_role === "owner" || f.my_role === "manager";
const needsCare = (e: CredentialExpiry) => !!e.expires && (!!e.expired || !!e.expiring_soon);
/** A credential's expiry date, marked when it has expired or expires within 14 days. */
function Expiry({ e }: { e: CredentialExpiry }) {
  if (!e.expires) return <span className="cc-none">Never</span>;
  const days = e.days_left ?? 0;
  if (e.expired) return <span className="cc-own is-expired" title={"Expired on " + e.expires}>Expired {e.expires}</span>;
  if (e.expiring_soon) return <span className="cc-own is-missing" title={"Expires on " + e.expires}>{days === 0 ? "Expires today" : "In " + days + " day" + (days === 1 ? "" : "s")} ({e.expires})</span>;
  return <span>{e.expires}</span>;
}

const HELP: HelpTopic = { title: "Credential vault",
  about: "Encrypted vault folders that keep the passwords, keys and other values agents need. Values are never shown again after saving; "
    + "agents get them only while running, and every use is recorded in the Audit trail.",
  items: [
    { name: "Credentials", text: "Every credential you can see, with its vault folder, attributes and owner. Agents name a value as "
      + "folder/credential/attribute." },
    { name: "Each person's own", text: "Attributes each person fills in for their own runs, such as their own password. Needs my own value shows the ones "
      + "you have not filled in yet." },
    { name: "Create credential", text: "Choose a vault folder you manage or take part in, name the credential and add its attributes, each with a value or "
      + "left for each person to fill in." },
    { name: "Vault folders", text: "The folders you own or use, with your place in each, its owners and consumers, and whether its values come from a "
      + "company vault." },
    { name: "Create vault folder", text: "Makes a folder that you own; say which roles, teams or people are its consumers. Needs permission to own vault "
      + "folders or manage the vault." },
    { name: "My requests", text: "Values credentials ask you to fill in for runs that run as you. Type each one and press Save; you can change it later on "
      + "the credential's page." },
    { name: "Vault key", text: "Where the master key comes from, its fingerprint, and rotating it, which encrypts every stored value again. For those who "
      + "manage the vault." },
    { name: "Delete…", text: "Asks why, shows where the credentials are used, then deletes them with all their values. They can be restored from Deleted "
      + "for the days Settings keeps them. Allowed in folders you manage, or for credentials you own." },
    { name: "Deleted", text: "Credentials deleted in folders you manage (or by you), with who deleted them and why. Restore puts one back with its values "
      + "while its name is free; after the days Settings keeps them they are removed for good." },
    { name: "Turned off", text: "A credential turned off in its Details is never given to a run; the run fails with VAULT.DISABLED." },
    { name: "Expires", text: "When the credential stops working, for example a password that must be changed every 90 days. Expired ones and those "
      + "expiring within 14 days are marked; Expired or expiring shows only those. Set it in the credential's Details." },
    { name: "Export CSV", text: "Saves the credentials shown as a CSV file: names and attributes only, never values." },
  ] };

const HELP_CREDENTIAL: HelpTopic = { title: "Credential",
  about: "One credential: its attributes and values, its details and, when it has any, the values you keep for yourself. Agents name a value as "
    + "folder/credential/attribute.",
  items: [
    { name: "Attributes", text: "Each attribute with its value. Type a new value and press Change to replace it; the old value is never shown." },
    { name: "Masked", text: "On by default: the value is never shown. Clear it only for values that are not secret, such as a user name: a stored value is "
      + "removed when Masked is cleared, so type it again. Owners and managers then look it up with Show after typing their own password; each look is recorded." },
    { name: "Password fields only", text: "Agents may type this value into password fields only, so it cannot end up in ordinary text." },
    { name: "Details", text: "The description, the owner, the expiry date, and which attributes each person fills in for themselves, separated by commas. "
      + "Only folder owners and managers change the owner." },
    { name: "Expires on", text: "The date the credential stops working; empty when it does not expire. Agents read it with Check credential expiry, "
      + "and an agent that saves a new value can set the next date." },
    { name: "Your values", text: "Your own value of each such attribute. A run reads it from whoever the run runs as, or whoever started it. Clear mine "
      + "removes yours." },
    { name: "Save details", text: "Keeps what you changed in descriptions, Masked, Password fields only and Details." },
    { name: "Where used", text: "The agents, triggers, mail accounts, model connections and outside tools that name this credential." },
    { name: "Delete…", text: "In the ⋯ menu: asks why, then deletes the credential with all its values. Agents that use it fail until it is restored "
      + "(Deleted tab) or made again." },
  ] };

const HELP_FOLDER: HelpTopic = { title: "Vault folder",
  about: "One vault folder: its credentials, who may do what with them, and an optional link to your company vault.",
  items: [
    { name: "Credentials", text: "The credentials in the folder. Click one to open it." },
    { name: "Members", text: "Owners can do everything; managers add, change and delete every credential; participants add credentials and change their own; "
      + "consumers' agents may use the credentials. Write people, roles or teams as user:jane, role:bot_runner or team:finance." },
    { name: "Save members", text: "Keeps the member lists you changed. Only those who manage the folder can change them." },
    { name: "Company vault", text: "Reads the folder's values live from HashiCorp Vault, Azure Key Vault, AWS Secrets Manager or CyberArk. "
      + "Agents still ask this folder, so members and the Audit trail work as before." },
    { name: "Link, Test reading and Unlink…", text: "Fill in the provider's address and secret, then Link. When the provider, address or sign-in name "
      + "changes, type the secret again: it is never sent to a new place. Test reading checks one secret can be read without showing it. Unlink makes agents "
      + "use values kept here again." },
    { name: "Allowed secret names", text: "The names this folder may read from the company vault, one per line; a prefix ends in * (finance/*). Empty: any "
      + "name the service account can read." },
    { name: "Delete folder…", text: "In the ⋯ menu once the folder is empty: deletes it with its members and company vault link." },
  ] };

export function Vault({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  // the list in the address (manage review V7): #/credentials?tab=deleted&q=…&folder=…&mine=1&expiry=1&off=1&sort=-expires&page=2
  const filters = useListState({ page: "credentials", keys: ["tab", "q", "folder", "mine", "expiry", "off", "sort", "page"], text: ["q"] });
  const f = filters.values;
  const setF = (patch: Record<string, string>) => filters.set(patch);
  const tab = (["credentials", "folders", "requests", "deleted"].includes(f.tab) ? f.tab : "credentials") as Tab;
  const [size, setSize] = useRowsPerPage("credentials", 50);
  const [folders, setFolders] = useState<VaultFolder[] | null>(null);
  const [requests, setRequests] = useState<VaultRequest[]>([]);
  const [list, setList] = useState<VaultCredentialRow[] | null>(null);
  const [srv, setSrv] = useState<null | Omit<VaultCredentialPage, "credentials">>(null);
  const [error, setError] = useState<string | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [dialog, setDialog] = useState<null | { kind: "create-credential" | "create-folder" | "key" }>(null);
  // a credential's or a vault folder's own page, in place of the list
  const [page, setPage] = useState<null | { kind: "credential"; folder: string; name: string } | { kind: "folder"; folder: string }>(null);
  const [asking, setAsking] = useState<VaultCredentialRow[] | null>(null);   // deleting these, asked first (reason, where used)
  const can = (p: string) => user.permissions.includes(p);

  const params = { q: (f.q ?? "").trim(), folder: f.folder ?? "", mine: f.mine ?? "", expiry: f.expiry ?? "", off: f.off ?? "", sort: f.sort ?? "",
    offset: String((filters.page - 1) * size), limit: String(size) };
  const paramKey = JSON.stringify(params);
  const load = useCallback(async () => {
    try {
      const [fs, rq, pg] = await Promise.all([api.vaultFolders(), api.vaultRequests().catch(() => []),
        api.credentialsPage ? api.credentialsPage(JSON.parse(paramKey)).catch(() => null) : Promise.resolve(null)]);
      setFolders(fs); setRequests(rq); setError(null);
      if (pg && typeof pg.total === "number") { setList(pg.credentials); setSrv({ total: pg.total, all: pg.all, counts: pg.counts, facets: pg.facets }); }
      else { setList(rowsOf(fs)); setSrv(null); }
    } catch (e) { setError(message(e)); }
  }, [api, paramKey]);
  useEffect(() => { if (!params.q) { load(); return; } const t = setTimeout(load, 250); return () => clearTimeout(t); }, [load]);   // eslint-disable-line react-hooks/exhaustive-deps

  const key = (r: VaultCredentialRow) => r.locker + "/" + r.name;
  const shown = useMemo(() => {
    if (srv) return list ?? [];
    const text = (f.q ?? "").trim().toLowerCase();
    return (list ?? []).filter((r) => (!text || (key(r) + " " + r.attributes.join(" ") + " " + r.user_attributes.join(" ") + " " + (r.owner ?? "")).toLowerCase().includes(text))
      && choiceHas(f.folder, r.locker) && (!f.mine || !!r.needs_mine) && (!f.expiry || needsCare(r)) && (!f.off || !!r.disabled));
  }, [list, srv, f.q, f.folder, f.mine, f.expiry, f.off]);
  const rows = srv ? shown : pageRows(shown, filters.page, size);
  const matching = srv ? srv.total : shown.length;
  const chosen = (list ?? []).filter((r) => selected.includes(key(r)));
  const canDelete = (r: VaultCredentialRow) => r.can_change;
  const exportCsv = async () => {
    const all = srv ? await api.credentialsPage({ ...params, offset: "0", limit: "500" }).then((r) => r.credentials, (e) => { setError(message(e)); return [] as VaultCredentialRow[]; }) : shown;
    const text = [["Credential", "Vault folder", "Attributes", "Each person's own", "Owner", "Expires", "Turned off", "Updated"],
      ...all.map((r) => [r.name, r.locker, r.attributes.join(" "), r.user_attributes.join(" "), r.owner ?? "", r.expires ?? "", r.disabled ? "yes" : "", when(r.updated ?? undefined)])]
      .map((l) => l.map(csvCell).join(",")).join("\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    a.download = "credentials.csv";
    document.body.appendChild(a); a.click(); a.remove();
    onNotice("Exported " + all.length + " credential" + (all.length === 1 ? "" : "s") + " (names only, never values).");
  };
  const canCreateCredential = (folders ?? []).some((x) => writer(x) || x.my_role === "participant");
  const folderOf = (n: string) => (folders ?? []).find((x) => x.name === n);
  const pageFolder = page ? folderOf(page.folder) : undefined;
  if (page && pageFolder) return (
    <section className="st-page cc-home cc-explorer" aria-label="Credential vault">
      {page.kind === "credential"
        ? <CredentialPage key={page.folder + "/" + page.name} api={api} folder={pageFolder} name={page.name} onClose={() => { setPage(null); load(); }} onChanged={(t) => { onNotice(t); load(); }} />
        : <FolderPage key={page.folder} api={api} folder={pageFolder} onClose={() => { setPage(null); load(); }} onOpen={(n) => setPage({ kind: "credential", folder: page.folder, name: n })}
          onChanged={(t, close) => { onNotice(t); if (close) setPage(null); load(); }} />}
    </section>
  );
  const allCount = srv ? srv.all : (list ?? []).length;
  const counts = srv ? srv.counts : { missing: (list ?? []).filter((r) => r.needs_mine).length, expired: (list ?? []).filter((r) => r.expired).length,
    soon: (list ?? []).filter((r) => !r.expired && r.expiring_soon).length, disabled: (list ?? []).filter((r) => r.disabled).length };
  const folderNames = srv ? srv.facets.folders : (folders ?? []).map((x) => x.name);
  const chips = chipsOf(filters, [{ key: "q", label: "Search", text: (v) => v }, { key: "folder", label: "Folder" },
    { key: "mine", label: "Needs my own value", text: () => "yes" }, { key: "expiry", label: "Expired or expiring", text: () => "yes" }, { key: "off", label: "Turned off", text: () => "yes" }]);
  const COLS: [string, string | null][] = [["Credential", "name"], ["Vault folder", "folder"], ["Attributes", null], ["Each person's own", null], ["Owner", "owner"], ["Expires", "expires"], ["Last modified", "updated"]];

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-vault-title">
      <header className="cc-list-head">
        <PageTitle id="cc-vault-title" name="Credential vault" />
        <HelpButton topic={HELP} /><PageIntro k="page:credentials" />
        {list && <span className="cc-list-count">{allCount} credential{allCount === 1 ? "" : "s"} · {(folders ?? []).length} vault folder{(folders ?? []).length === 1 ? "" : "s"}{counts.missing ? " · " + counts.missing + " need your own value" : ""}{counts.expired ? " · " + counts.expired + " expired" : ""}{counts.soon ? " · " + counts.soon + " expiring soon" : ""}{counts.disabled ? " · " + counts.disabled + " turned off" : ""}</span>}
        <span className="ov-fill" />
        {can("lockers.manage") && <Button kind="secondary" onClick={() => setDialog({ kind: "key" })}>Vault key</Button>}
        {tab === "folders" && (can("lockers.manage") || can("lockers.own")) && <Button kind="primary" onClick={() => setDialog({ kind: "create-folder" })}>Create vault folder</Button>}
        {tab === "credentials" && canCreateCredential && <Button kind="primary" onClick={() => setDialog({ kind: "create-credential" })}>Create credential</Button>}
      </header><PageTabs />
      <div className="ov-tabs cc-list-tabs" role="tablist" aria-label="Credential vault">
        {([["credentials", "Credentials", allCount], ["folders", "Vault folders", folders?.length ?? 0], ["requests", "My requests", requests.length], ["deleted", "Deleted", null]] as const).map(([t, l, n]) =>
          <button key={t} type="button" role="tab" className="ov-tab" aria-selected={tab === t} onClick={() => { setF({ tab: t === "credentials" ? "" : t }); setSelected([]); }}>{l}{folders && n !== null && <span className="ov-cnt">{n}</span>}</button>)}
      </div>
      {error && <PageError text={error} />}

      {tab === "credentials" && <>
        <div className="cc-list-tools">
          <div className="cc-list-filters" role="group" aria-label="Filters">
            <span className="cc-list-search"><TextInput type="search" aria-label="Search credentials" placeholder="Search credentials, owners, descriptions" value={f.q ?? ""} onChange={(e) => setF({ q: e.target.value })} /></span>
            <ChoiceFilter label="Folder" value={choicesOf(f.folder)} onChange={(v) => setF({ folder: choiceText(v) })} options={folderNames.map((x) => ({ value: x, label: x }))} />
            <label className={"cc-chip-check" + (f.mine ? " is-on" : "")}><input type="checkbox" checked={!!f.mine} onChange={(e) => setF({ mine: e.target.checked ? "1" : "" })} /> Needs my own value</label>
            <label className={"cc-chip-check" + (f.expiry ? " is-on" : "")}><input type="checkbox" checked={!!f.expiry} onChange={(e) => setF({ expiry: e.target.checked ? "1" : "" })} /> Expired or expiring</label>
            <label className={"cc-chip-check" + (f.off ? " is-on" : "")}><input type="checkbox" checked={!!f.off} onChange={(e) => setF({ off: e.target.checked ? "1" : "" })} /> Turned off</label>
          </div>
          <div className="cc-list-right" role="toolbar" aria-label="Credentials list tools">
            <Button kind="plain" onClick={exportCsv}>Export CSV</Button>
            <RefreshButton onClick={load} />
          </div>
        </div>
        <FilterSummary table="Credentials list" shown={matching} total={list ? allCount : null} noun={["credential", "credentials"]} chips={chips} onClear={() => filters.reset(["tab"])} />
        <div className="cc-list-panel">
          {asking && asking.length > 0 && <DeleteCredentials api={api} rows={asking} onClose={() => setAsking(null)}
            onDone={(t) => { setAsking(null); setSelected([]); onNotice(t); load(); }} />}
          {chosen.length > 0 && !asking && <div className="cc-list-bulk" role="toolbar" aria-label="Credential actions">
            <strong>{chosen.length} selected</strong>
            <Button kind="danger" disabled={!chosen.every(canDelete)} onClick={() => setAsking(chosen)}>Delete…</Button>
            {!chosen.every(canDelete) && <span>You may delete only credentials in folders you manage, or your own.</span>}
            <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button>
          </div>}
          <div className="cc-list-scroll">
            <table className="cc-list-table" aria-label="Credentials list">
              <thead><tr><th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={rows.length > 0 && rows.every((r) => selected.includes(key(r)))}
                onChange={(e) => setSelected(e.target.checked ? rows.map(key) : [])} /></th>
                {COLS.map(([label, k]) => { if (!k || !srv) return <th key={label} scope="col">{label}</th>;
                  const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
                  return <th key={label} scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
                    <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label.toLowerCase()}
                      onClick={() => setF({ sort: on && !desc ? "-" + k : on ? "" : k, page: "" })}>{label}</button></th>; })}
                <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={key(r)} className={selected.includes(key(r)) ? "is-selected" : ""} onClick={rowClick(() => setPage({ kind: "credential", folder: r.locker, name: r.name }))}>
                    <td className="cc-check"><input type="checkbox" aria-label={"Select " + key(r)} checked={selected.includes(key(r))}
                      onChange={(e) => setSelected(e.target.checked ? [...selected, key(r)] : selected.filter((x) => x !== key(r)))} /></td>
                    <td><strong>{r.name}</strong>{r.disabled && <span className="cc-tag" title="Never given to a run until it is turned on again">Turned off</span>}</td>
                    <td>{r.locker}{r.external && <span className="cc-tag" title="Values are read live from the company vault">{EXT[r.external] ?? r.external}</span>}</td>
                    <td>{r.attributes.length ? r.attributes.map((a) => <span key={a} className="cc-role">{a}</span>) : <span className="cc-none">–</span>}</td>
                    <td>{r.user_attributes.length ? r.user_attributes.map((a) => <span key={a} className={"cc-own " + (r.my_values.includes(a) ? "is-set" : "is-missing")}>{a + (r.my_values.includes(a) ? " (yours set)" : " (yours missing)")}</span>)
                      : <span className="cc-none">–</span>}</td>
                    <td>{r.owner || <span className="cc-none">–</span>}</td>
                    <td><Expiry e={r} /></td>
                    <td>{r.updated ? when(r.updated) : <span className="cc-none">–</span>}</td>
                    <td className="cc-list-menu"><RowMenu label={"Actions for " + key(r)} items={[
                      { key: "open", label: "Open", onSelect: () => setPage({ kind: "credential", folder: r.locker, name: r.name }) },
                      { key: "delete", label: "Delete…", disabled: !canDelete(r), separatorBefore: true, onSelect: () => setAsking([r]) }]} /></td>
                  </tr>
                ))}
                {list && !rows.length && <tr className="is-static"><td colSpan={9} className="cc-none">{allCount ? "No credentials match." : "No credentials you can see yet. Press Create credential to keep a password, key or token safely; agents read it from here, never from their steps."}</td></tr>}
                {!list && !error && <tr className="is-static"><td colSpan={9} className="cc-none" role="status">Loading…</td></tr>}
              </tbody>
            </table>
          </div>
          {list && <Pager total={matching} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} />}
        </div>
      </>}

      {tab === "folders" && (
        <div className="cc-list-panel">
          <div className="cc-list-scroll">
            <table className="cc-list-table" aria-label="Vault folders list">
              <thead><tr><th scope="col">Vault folder</th><th scope="col">Description</th><th scope="col">Your place</th><th scope="col">Owners</th>
                <th scope="col">Consumers</th><th scope="col">Credentials</th><th scope="col">Company vault</th>
                <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
              <tbody>
                {(folders ?? []).map((x) => (
                  <tr key={x.name} onClick={rowClick(() => setPage({ kind: "folder", folder: x.name }))}>
                    <td><strong>{x.name}</strong></td><td>{x.description || <span className="cc-none">–</span>}</td>
                    <td><span className="cc-role">{PLACE[x.my_role]}</span></td><td>{list_(x.owners).join(", ")}</td>
                    <td>{list_(x.consumers).length ? list_(x.consumers).map((c) => <code key={c} className="cc-code">{c}</code>) : <span className="cc-none">None</span>}</td>
                    <td>{new Set(x.credentials.map((c) => c.name)).size}</td>
                    <td>{x.external ? EXT[x.external.provider] ?? x.external.provider : <span className="cc-none">Not linked</span>}</td>
                    <td className="cc-list-menu"><RowMenu label={"Actions for " + x.name} items={[
                      { key: "open", label: "Open", onSelect: () => setPage({ kind: "folder", folder: x.name }) },
                      { key: "show", label: "Show its credentials", onSelect: () => { filters.reset(); setF({ folder: x.name }); } }]} /></td>
                  </tr>
                ))}
                {folders && !folders.length && <tr className="is-static"><td colSpan={8} className="cc-none">No vault folders you own or use yet.</td></tr>}
              </tbody>
            </table>
          </div>
          {folders && <div className="cc-list-pager"><span>{folders.length} vault folder{folders.length === 1 ? "" : "s"}</span></div>}
        </div>
      )}

      {tab === "requests" && <Requests api={api} requests={requests} onSaved={(t) => { onNotice(t); load(); }} />}
      {tab === "deleted" && <Deleted api={api} onChanged={(t) => { onNotice(t); load(); }} />}

      {dialog?.kind === "create-credential" && <CreateCredential api={api} folders={(folders ?? []).filter((x) => writer(x) || x.my_role === "participant")}
        onClose={() => setDialog(null)} onCreated={(t) => { onNotice(t); setDialog(null); load(); }} />}
      {dialog?.kind === "create-folder" && <CreateFolder api={api} onClose={() => setDialog(null)} onCreated={(t) => { onNotice(t); setDialog(null); setF({ tab: "folders" }); load(); }} />}
      {dialog?.kind === "key" && <VaultKey api={api} onClose={() => setDialog(null)} onNotice={onNotice} />}
    </section>
  );
}

const KIND: Record<string, string> = { agent: "Agent", trigger: "Trigger", mail_account: "Mail account", model_connection: "Model connection", setting: "Setting", outside_tool: "Outside tool" };

/** Where on the thing the credential is named, in words. */
const FIELD: Record<string, string> = { steps: "Its steps", settings: "Its settings", secret_ref: "Password or secret", key_ref: "Key", token_ref: "Token", git_token_ref: "Git token" };
const fieldWords = (f: string) => FIELD[f] ?? (f.charAt(0).toUpperCase() + f.slice(1)).replace(/_/g, " ");

/** Where credentials are used: each use with what it is. */
function UsesList({ uses }: { uses: VaultUse[] }) {
  if (!uses.length) return <p className="cc-none">Not used by any agent, trigger, mail account, model connection or outside tool.</p>;
  return <table className="cc-list-table" aria-label="Where used"><thead><tr><th scope="col">Kind</th><th scope="col">Name</th><th scope="col">Field</th></tr></thead>
    <tbody>{uses.map((u) => <tr key={u.kind + ":" + u.id} className="is-static"><td>{KIND[u.kind] ?? u.kind}</td><td>{u.name}</td><td>{fieldWords(u.field)}</td></tr>)}</tbody></table>;
}

/**
 * Manage review V6: deleting credentials asks why and shows where each is used first; one server call deletes them all
 * (in use ones only after "Delete anyway"), and they can be restored from Deleted.
 */
function DeleteCredentials({ api, rows, onClose, onDone }: { api: CrApi; rows: VaultCredentialRow[]; onClose: () => void; onDone: (t: string) => void }) {
  const [uses, setUses] = useState<Record<string, VaultUse[]> | null>(null);
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const k = (r: { locker: string; name: string }) => r.locker + "/" + r.name;
  useEffect(() => {
    Promise.all(rows.map((r) => api.credentialUses(r.locker, r.name).then((u) => [k(r), u] as const, () => [k(r), [] as VaultUse[]] as const)))
      .then((all) => setUses(Object.fromEntries(all)));
  }, [api, rows]);
  const inUse = uses ? rows.filter((r) => (uses[k(r)] ?? []).length > 0) : [];
  const go = async () => {
    setBusy(true);
    try {
      const r = await api.deleteCredentials(rows.map((x) => ({ locker: x.locker, name: x.name })), reason.trim(), inUse.length > 0);
      if (r.failed.length) setError(r.failed.map((x) => x.locker + "/" + x.name + ": " + x.message).join("; "));
      else onDone("Deleted " + r.deleted.length + " credential" + (r.deleted.length === 1 ? "" : "s") + ". Restore from Deleted if needed.");
      if (r.failed.length && r.deleted.length) onDone("Deleted " + r.deleted.length + "; " + r.failed.length + " could not be deleted.");
    } catch (e) { setError(message(e)); }
    setBusy(false);
  };
  return (
    <Dialog open title={rows.length === 1 ? "Delete " + k(rows[0]) : "Delete " + rows.length + " credentials"} width={620} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="danger" disabled={!reason.trim() || !uses || busy} onClick={go}>{inUse.length ? "Delete anyway" : "Delete"}</Button></>}>
      {error && <PageError text={error} />}
      <p>Deletes {rows.length === 1 ? "the credential" : "the credentials"} with all values, everyone's own values too. Agents that use them fail until they are restored from Deleted or made again.</p>
      <Field label="Why (kept in the audit trail)">{(id) => <TextInput id={id} value={reason} maxLength={1000} onChange={(e) => setReason(e.target.value)} placeholder="replaced by the new service account" />}</Field>
      {!uses ? <p className="cc-none" role="status">Looking for where they are used…</p>
        : inUse.length ? <><p className="st-alert" role="alert">{inUse.length === 1 ? k(inUse[0]) + " is" : inUse.length + " credentials are"} still used:</p>
          {inUse.map((r) => <div key={k(r)}><strong>{k(r)}</strong><UsesList uses={uses[k(r)] ?? []} /></div>)}</>
        : <p className="st-muted">Not used by any agent, trigger, mail account, model connection or outside tool.</p>}
    </Dialog>
  );
}

/** Manage review V6: credentials deleted in folders the person manages (or by them), restorable for the days Settings keeps them. */
function Deleted({ api, onChanged }: { api: CrApi; onChanged: (t: string) => void }) {
  const [rows, setRows] = useState<DeletedCredential[] | null>(null);
  const [days, setDays] = useState(30);
  const [error, setError] = useState<string | null>(null);
  const [purging, setPurging] = useState<DeletedCredential | null>(null);
  const read = useCallback(() => api.deletedCredentials().then((r) => { setRows(r.deleted); setDays(r.days); setError(null); }, (e) => setError(message(e))), [api]);
  useEffect(() => { read(); }, [read]);
  const act = (fn: () => Promise<unknown>, done: string) => fn().then(() => { onChanged(done); read(); }, (e) => setError(message(e)));
  return (
    <>
      <p className="cc-list-hint">Deleted credentials keep their values for {days} days; Restore puts one back while its name is free.</p>
      {error && <PageError text={error} />}
      {purging && <AskBar text={"Remove " + purging.locker + "/" + purging.name + " for good now? It cannot be restored afterwards."} yes="Remove for good"
        onYes={() => { const p = purging; setPurging(null); act(() => api.purgeDeletedCredential(p.id), "Removed " + p.locker + "/" + p.name + " for good."); }} onNo={() => setPurging(null)} />}
      <div className="cc-list-panel">
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Deleted credentials list">
            <thead><tr><th scope="col">Credential</th><th scope="col">Deleted</th><th scope="col">By</th><th scope="col">Why</th><th scope="col">Values</th><th scope="col">Removed for good</th>
              <th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {(rows ?? []).map((d) => (
                <tr key={d.id} className="is-static">
                  <td><strong>{d.locker}/{d.name}</strong></td><td>{when(d.deleted)}</td><td>{d.deleted_by ?? ""}</td><td className="cc-clip">{d.reason}</td><td>{d.values}</td><td>{when(d.purge_after)}</td>
                  <td><span className="cc-inline">
                    <Button kind="secondary" disabled={d.name_taken} title={d.name_taken ? "A credential with this name exists again" : undefined}
                      onClick={() => act(() => api.restoreCredential(d.id), "Restored " + d.locker + "/" + d.name + " with its values.")}>Restore</Button>
                    <Button kind="plain" onClick={() => setPurging(d)}>Remove for good…</Button></span></td>
                </tr>
              ))}
              {rows && !rows.length && <tr className="is-static"><td colSpan={7} className="cc-none">No deleted credentials you can restore.</td></tr>}
              {!rows && !error && <tr className="is-static"><td colSpan={7} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
      </div>
    </>
  );
}

/** Values each person stores for themselves, asked for by the credentials their runs use (user-provided attributes). */
function Requests({ api, requests, onSaved }: { api: CrApi; requests: VaultRequest[]; onSaved: (t: string) => void }) {
  const [values, setValues] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const k = (q: VaultRequest) => q.locker + "/" + q.name + "/" + q.attribute;
  return (
    <>
      <p className="cc-list-hint">Agents that run as you read these values from the vault. Fill them in once; you can change them later in the credential's details.</p>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-list-panel">
        <div className="cc-list-scroll">
          <table className="cc-list-table cc-list-form" aria-label="My requests list">
            <thead><tr><th scope="col">Credential</th><th scope="col">Attribute</th><th scope="col">Your value</th><th scope="col"><span className="st-sr">Save</span></th></tr></thead>
            <tbody>
              {requests.map((q) => (
                <tr key={k(q)} className="is-static">
                  <td><code className="cc-code">{q.locker}/{q.name}</code>{q.credential_description && <div className="cc-list-sub">{q.credential_description}</div>}</td>
                  <td>{q.attribute}{q.password_only && <span className="cc-tag">password fields only</span>}{q.description && <div className="cc-list-sub">{q.description}</div>}</td>
                  <td><TextInput type="password" autoComplete="new-password" aria-label={"Your " + q.attribute + " for " + q.locker + "/" + q.name} value={values[k(q)] ?? ""}
                    onChange={(e) => setValues({ ...values, [k(q)]: e.target.value })} /></td>
                  <td><Button kind="primary" disabled={!values[k(q)]} onClick={() => api.setMyValue(q.locker, q.name, q.attribute, values[k(q)])
                    .then(() => { setValues({ ...values, [k(q)]: "" }); onSaved("Saved your " + q.attribute + " for " + q.locker + "/" + q.name + "."); }, (e) => setError(message(e)))}>Save</Button></td>
                </tr>
              ))}
              {!requests.length && <tr className="is-static"><td colSpan={4} className="cc-none">Nothing to fill in.</td></tr>}
            </tbody>
          </table>
        </div>
      </div>
    </>
  );
}

/** The one vault naming rule (RU-028, RU-060): the same as One CommandCenter, the runner and validate check. */
export const VAULT_NAME = /^[A-Za-z0-9_.-]{1,80}$/;
export const VAULT_NAME_RULE = "Letters, digits, . _ and - (no spaces, at most 80). Agents use it in folder/credential/attribute.";
/** What is wrong with a vault name as it is being typed, or "" when it is right or still empty. */
export function vaultNameProblem(v: string): string {
  const t = v.trim();
  if (!t || VAULT_NAME.test(t)) return "";
  return /\s/.test(t) ? "No spaces: use - or _ instead." : t.length > 80 ? "At most 80 characters." : "Only letters, digits, . _ and - are allowed.";
}

/** Create credential: a folder, a name and its attributes, each with a value or left for each person to fill in. */
function CreateCredential({ api, folders, onClose, onCreated }: { api: CrApi; folders: VaultFolder[]; onClose: () => void; onCreated: (t: string) => void }) {
  const [folder, setFolder] = useState(folders[0]?.name ?? "");
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [expires, setExpires] = useState("");
  const [attrs, setAttrs] = useState<{ attribute: string; value: string; own: boolean }[]>([{ attribute: "username", value: "", own: false }, { attribute: "password", value: "", own: false }]);
  const [error, setError] = useState<string | null>(null);
  const set = (i: number, patch: Partial<(typeof attrs)[number]>) => setAttrs(attrs.map((a, j) => j === i ? { ...a, ...patch } : a));
  const ok = VAULT_NAME.test(name.trim()) && attrs.length > 0 && attrs.every((a) => VAULT_NAME.test(a.attribute.trim()) && (a.own || a.value));
  const badAttr = attrs.map((a) => vaultNameProblem(a.attribute)).find((x) => x);
  const create = async () => {
    try {
      const shared = attrs.filter((a) => !a.own);
      for (const a of shared) await api.setCredentialValue(folder, name.trim(), a.attribute.trim(), a.value);
      const own = attrs.filter((a) => a.own).map((a) => a.attribute.trim());
      if (own.length || description || expires) await api.saveCredentialDetails(folder, name.trim(), { description, user_attributes: own, ...(expires ? { expires } : {}) });
      onCreated("Created the credential " + folder + "/" + name.trim() + ". Its values are encrypted.");
    } catch (e) { setError(message(e)); }
  };
  return (
    <Dialog open title="Create credential" width={640} onClose={onClose} help={<HelpLinks k="dialog:credential" label="Credentials" />} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!ok || !folder} onClick={create}>Create credential</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-grid2">
        <Field label="Vault folder">{(id) => <Select id={id} value={folder} onChange={(e) => setFolder(e.target.value)} options={folders.map((x) => ({ value: x.name, label: x.name }))} />}</Field>
        <Field label="Credential name" hint={vaultNameProblem(name) || VAULT_NAME_RULE}>{(id) => <TextInput id={id} value={name} placeholder="vendor_api" maxLength={80} aria-invalid={!!vaultNameProblem(name)} onChange={(e) => setName(e.target.value)} />}</Field>
      </div>
      <div className="cc-grid2">
        <Field label="Description">{(id) => <TextInput id={id} value={description} maxLength={500} onChange={(e) => setDescription(e.target.value)} />}</Field>
        <Field label="Expires on (optional)">{(id) => <TextInput id={id} type="date" value={expires} onChange={(e) => setExpires(e.target.value)} />}</Field>
      </div>
      <h3 className="cc-log-title">Attributes</h3>
      <table className="st-table" aria-label="Attributes">
        <thead><tr><th scope="col">Attribute</th><th scope="col">Value</th><th scope="col">Each person's own</th><th scope="col"><span className="st-sr">Remove</span></th></tr></thead>
        <tbody>
          {attrs.map((a, i) => (
            <tr key={i}>
              <td><TextInput aria-label={"Attribute " + (i + 1)} value={a.attribute} maxLength={80} aria-invalid={!!vaultNameProblem(a.attribute)} onChange={(e) => set(i, { attribute: e.target.value })} /></td>
              <td><TextInput type="password" autoComplete="new-password" aria-label={"Value of attribute " + (i + 1)} value={a.value} disabled={a.own}
                placeholder={a.own ? "each person fills in their own" : ""} onChange={(e) => set(i, { value: e.target.value })} /></td>
              <td><input type="checkbox" aria-label={"Attribute " + (i + 1) + " is each person's own"} checked={a.own} onChange={(e) => set(i, { own: e.target.checked, value: "" })} /></td>
              <td><Button kind="plain" disabled={attrs.length === 1} onClick={() => setAttrs(attrs.filter((_, j) => j !== i))}>Remove</Button></td>
            </tr>
          ))}
        </tbody>
      </table>
      {badAttr && <p className="st-alert" role="alert">Attribute names: {badAttr}</p>}
      <Button kind="plain" onClick={() => setAttrs([...attrs, { attribute: "", value: "", own: false }])}>Add attribute</Button>
      <p className="st-muted">Agents refer to an attribute as {folder || "folder"}/{name || "credential"}/attribute. Values are masked and never shown again; mark a value as not secret in the credential's details afterwards. Each person's own values appear in their My requests.</p>
    </Dialog>
  );
}

/** The bar that asks before something that cannot be undone. */
function AskBar({ text, yes, onYes, onNo }: { text: string; yes: string; onYes: () => void; onNo: () => void }) {
  return <div className="cc-list-bulk" role="alert"><span>{text}</span>
    <Button kind="danger" onClick={onYes}>{yes}</Button><Button kind="plain" onClick={onNo}>Cancel</Button></div>;
}

/** A credential's own page: its attributes (values, masked, password fields only), its details, and the caller's own values. */
function CredentialPage({ api, folder, name, onClose, onChanged }: { api: CrApi; folder: VaultFolder; name: string; onClose: () => void; onChanged: (t: string) => void }) {
  const [c, setC] = useState<VaultCredential | null>(null);
  const [tab, setTab] = useState<"attributes" | "details" | "mine" | "uses">("attributes");
  const [info, setInfo] = useState<Record<string, { description: string; masked: boolean; password_only: boolean }>>({});
  const [meta, setMeta] = useState({ description: "", owner: "", own: "", expires: "", disabled: false });
  // manage review V1: Show asks for the person's own password first
  const [reveal, setReveal] = useState<null | { attribute: string; password: string }>(null);
  const [uses, setUses] = useState<VaultUse[] | null>(null);
  const [values, setValues] = useState<Record<string, string>>({});
  const [shown, setShown] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [asking, setAsking] = useState(false);
  const ref = folder.name + "/" + name;
  const read = useCallback(() => api.credential(folder.name, name).then((x) => {
    setC(x);
    setInfo(Object.fromEntries(x.attributes.filter((a) => !a.user_provided).map((a) => [a.attribute, { description: a.description ?? "", masked: a.masked !== false, password_only: !!a.password_only }])));
    setMeta({ description: x.description ?? "", owner: x.owner ?? "", own: x.attributes.filter((a) => a.user_provided).map((a) => a.attribute).join(", "), expires: x.expires ?? "", disabled: !!x.disabled });
  }, (e) => setError(message(e))), [api, folder.name, name]);
  useEffect(() => { read(); }, [read]);
  useEffect(() => { if (tab === "uses" && uses === null) api.credentialUses(folder.name, name).then(setUses, (e) => setError(message(e))); }, [tab, uses, api, folder.name, name]);
  const run = async (fn: () => Promise<unknown>, done: string) => { try { await fn(); setError(null); onChanged(done); await read(); } catch (e) { setError(message(e)); } };
  const close = <CloseView onClick={onClose} to="the vault" />;
  if (!c) return <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={"Credential " + ref}><div className="cc-agent-head"><h1>{ref}</h1><span className="ov-fill" />{close}</div>
    {error ? <p className="st-alert" role="alert">{error}</p> : <p className="cc-none cc-agent-pad" role="status">Loading…</p>}</div>;
  const ownerEditable = writer(folder);
  const own = c.attributes.filter((a) => a.user_provided);
  // manage review V1: a stored value whose Masked is cleared is removed, unless it is typed again here
  const stored = (a: string) => !!c.attributes.find((x) => x.attribute === a && !x.user_provided && x.updated);
  const unmasking = Object.entries(info).filter(([a, i]) => !i.masked && c.attributes.find((x) => x.attribute === a)?.masked !== false && stored(a)).map(([a]) => a);
  const save = () => run(async () => {
    const cleared = await api.saveCredentialDetails(folder.name, name, { description: meta.description, user_attributes: list_(meta.own), attributes_info: info,
      ...(c.can_change && meta.disabled !== !!c.disabled ? { disabled: meta.disabled } : {}),
      ...(c.can_change && meta.expires !== (c.expires ?? "") ? { expires: meta.expires } : {}),
      ...(unmasking.some((a) => values["again:" + a]) ? { values_now: Object.fromEntries(unmasking.filter((a) => values["again:" + a]).map((a) => [a, values["again:" + a]])) } : {}),
      ...(ownerEditable && meta.owner.trim() && meta.owner.trim() !== c.owner ? { owner: meta.owner.trim() } : {}) });
    setValues(Object.fromEntries(Object.entries(values).filter(([k]) => !k.startsWith("again:"))));
    if (cleared?.length) setError("Masked was cleared, so the stored value of " + cleared.join(", ") + " was removed. Type it again to keep one.");
  }, "Saved the details of " + ref + ".");
  const show = (attribute: string, password: string) => api.credentialValue(folder.name, name, attribute, password)
    .then((v) => { setShown({ ...shown, [attribute]: v.value }); setReveal(null); setError(null); }, (e) => setError(message(e)));
  const row: VaultCredentialRow = { locker: folder.name, name, attributes: [], user_attributes: [], my_values: [], my_role: folder.my_role, can_change: c.can_change };
  const tabs: ["attributes" | "details" | "mine" | "uses", string][] = [["attributes", "Attributes (" + c.attributes.length + ")"], ["details", "Details"],
    ...(own.length ? [["mine", "Your values"] as ["mine", string]] : []), ["uses", "Where used"]];
  return (
    <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={"Credential " + ref}>
      <div className="cc-agent-head">
        <span className="cc-crumbs-path"><button type="button" className="cc-link" onClick={onClose}>Credential vault</button> ›</span>
        <h1>{ref}</h1>
        <HelpButton topic={HELP_CREDENTIAL} />
        {folder.external && <span className="cc-tag" title="Values are read live from the company vault">{EXT[folder.external.provider] ?? folder.external.provider}</span>}
        <span className="cc-none">{c.owner ? "Owner " + c.owner : "No owner"}{own.length ? " · " + own.length + " each person's own" : ""}</span>
        {c.disabled && <span className="cc-tag" title="Never given to a run until it is turned on again">Turned off</span>}
        {c.expires && <span>Expires: <Expiry e={c} /></span>}
        <span className="ov-fill" />
        {(c.can_change || ownerEditable) && <Button kind="primary" onClick={save}>Save details</Button>}
        {c.can_change && <RowMenu label={"More for " + ref} items={[{ key: "delete", label: "Delete…", onSelect: () => setAsking(true) }]} />}
        {close}
      </div>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {asking && <DeleteCredentials api={api} rows={[row]} onClose={() => setAsking(false)} onDone={(t) => { setAsking(false); onChanged(t); onClose(); }} />}
      <div className="ov-tabs cc-list-tabs cc-agent-tabs" role="tablist" aria-label="About this credential">
        {tabs.map(([k, l]) => <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{l}</button>)}
      </div>
      {tab === "attributes" && <>
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Attributes">
            <thead><tr><th scope="col">Attribute</th><th scope="col">Value</th><th scope="col">Description</th><th scope="col">Masked</th><th scope="col">Password fields only</th><th scope="col">Last modified</th></tr></thead>
            <tbody>
              {c.attributes.map((a) => {
                const i = info[a.attribute];
                return (
                  <tr key={a.attribute} className="is-static">
                    <td className="ui-mono">{a.attribute}</td>
                    <td>{a.user_provided ? "Each person's own" + (c.my_values.includes(a.attribute) ? " (yours is set)" : " (yours is not set)")
                      : <span className="cc-inline">
                        {c.can_change && <TextInput type="password" autoComplete="new-password" aria-label={"New value of " + a.attribute} placeholder="new value" value={values[a.attribute] ?? ""}
                          onChange={(e) => setValues({ ...values, [a.attribute]: e.target.value })} />}
                        {c.can_change && values[a.attribute] && <Button kind="secondary" onClick={() => run(() => api.setCredentialValue(folder.name, name, a.attribute, values[a.attribute]).then(() => setValues({ ...values, [a.attribute]: "" })), "Changed " + ref + "/" + a.attribute + ".")}>Change</Button>}
                        {!c.can_change && "Encrypted"}
                        {i && !i.masked && a.masked === false && ownerEditable && (shown[a.attribute] !== undefined ? <code>{shown[a.attribute]}</code>
                          : reveal?.attribute === a.attribute ? <>
                            <TextInput type="password" autoComplete="current-password" aria-label="Your password, to show the value" placeholder="your password" value={reveal.password}
                              onChange={(e) => setReveal({ attribute: a.attribute, password: e.target.value })} onKeyDown={(e) => { if (e.key === "Enter" && reveal.password) show(a.attribute, reveal.password); }} />
                            <Button kind="secondary" disabled={!reveal.password} onClick={() => show(a.attribute, reveal.password)}>Show value</Button>
                            <Button kind="plain" onClick={() => setReveal(null)}>Cancel</Button></>
                          : <Button kind="plain" onClick={() => setReveal({ attribute: a.attribute, password: "" })}>Show</Button>)}
                        {c.can_change && unmasking.includes(a.attribute) && <TextInput type="password" autoComplete="new-password" aria-label={"Type " + a.attribute + " again"}
                          placeholder="type it again to keep it" value={values["again:" + a.attribute] ?? ""} onChange={(e) => setValues({ ...values, ["again:" + a.attribute]: e.target.value })} />}
                      </span>}</td>
                    <td>{i ? <TextInput aria-label={"Description of " + a.attribute} value={i.description} disabled={!c.can_change} onChange={(e) => setInfo({ ...info, [a.attribute]: { ...i, description: e.target.value } })} /> : ""}</td>
                    <td>{i && <input type="checkbox" aria-label={"Masked: " + a.attribute} checked={i.masked} disabled={!c.can_change} onChange={(e) => setInfo({ ...info, [a.attribute]: { ...i, masked: e.target.checked } })} />}</td>
                    <td>{i && <input type="checkbox" aria-label={"Password fields only: " + a.attribute} checked={i.password_only} disabled={!c.can_change} onChange={(e) => setInfo({ ...info, [a.attribute]: { ...i, password_only: e.target.checked } })} />}</td>
                    <td>{a.updated ? when(a.updated) + (a.updated_by ? " by " + a.updated_by : "") : ""}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
        {unmasking.length > 0 && <p className="st-alert" role="alert">Clearing Masked removes the stored value of {unmasking.join(", ")} when you save, so a secret can never be read this way. Type the value again beside it to keep one.</p>}
        <p className="cc-list-hint cc-qi-foot">Masked values are never shown (the default). Clear Masked only for values that are not secret, such as a user name; owners and managers then look them up with Show after typing their own password, and each look is audited. Password fields only: agents may type the value into password fields only.</p>
      </>}
      {tab === "details" && <div className="cc-agent-tab">
        <div className="cc-grid2">
          <Field label="Description">{(id) => <TextInput id={id} value={meta.description} disabled={!c.can_change} onChange={(e) => setMeta({ ...meta, description: e.target.value })} />}</Field>
          <Field label="Owner">{(id) => <TextInput id={id} value={meta.owner} disabled={!ownerEditable} onChange={(e) => setMeta({ ...meta, owner: e.target.value })} />}</Field>
          <Field label="Expires on (empty: does not expire)">{(id) => <TextInput id={id} type="date" value={meta.expires} disabled={!c.can_change} onChange={(e) => setMeta({ ...meta, expires: e.target.value })} />}</Field>
        </div>
        <label className="cc-chip-check"><input type="checkbox" checked={meta.disabled} disabled={!c.can_change} onChange={(e) => setMeta({ ...meta, disabled: e.target.checked })} /> Turned off: never given to a run</label>
        <Field label="Each person's own attributes (separated by commas)">{(id) => <TextInput id={id} value={meta.own} disabled={!c.can_change} placeholder="password" onChange={(e) => setMeta({ ...meta, own: e.target.value })} />}</Field>
        <p className="cc-list-hint">Agents name it as {ref}/attribute. Changes here are kept when you choose Save details.</p>
      </div>}
      {tab === "mine" && <div className="cc-agent-tab">
        {own.map((a) => (
          <span key={a.attribute} className="cc-inline cc-myvalue">
            <TextInput type="password" autoComplete="new-password" aria-label={"Your " + a.attribute} value={values["mine:" + a.attribute] ?? ""}
              placeholder={c.my_values.includes(a.attribute) ? "your value is set; type to replace" : "your " + a.attribute} onChange={(e) => setValues({ ...values, ["mine:" + a.attribute]: e.target.value })} />
            <Button kind="secondary" disabled={!values["mine:" + a.attribute]} onClick={() => run(() => api.setMyValue(folder.name, name, a.attribute, values["mine:" + a.attribute])
              .then(() => setValues({ ...values, ["mine:" + a.attribute]: "" })), "Saved your " + a.attribute + ".")}>Save mine</Button>
            {c.my_values.includes(a.attribute) && <Button kind="plain" onClick={() => run(() => api.clearMyValue(folder.name, name, a.attribute), "Cleared your " + a.attribute + ".")}>Clear mine</Button>}
          </span>
        ))}
        <p className="st-muted">A run reads a person's own attribute from whoever it runs as (the run-as user, or whoever started it).</p>
      </div>}
      {tab === "uses" && <div className="cc-agent-tab">{uses ? <UsesList uses={uses} /> : <p className="cc-none" role="status">Loading…</p>}</div>}
    </div>
  );
}

/** A vault folder's own page: its credentials, its members by place (owners, managers, participants, consumers), and its company vault link. */
function FolderPage({ api, folder: l, onClose, onOpen, onChanged }: { api: CrApi; folder: VaultFolder; onClose: () => void; onOpen: (name: string) => void; onChanged: (t: string, close: boolean) => void }) {
  const [tab, setTab] = useState<"credentials" | "members" | "external">("credentials");
  const who = useCallback(() => principalDirectory(api), [api]);
  const [m, setM] = useState({ owners: list_(l.owners).join(", "), managers: l.managers.join(", "), participants: l.participants.join(", "), consumers: list_(l.consumers).join(", ") });
  const e0 = l.external ?? { provider: "hashicorp" };
  const [provider, setProvider] = useState(e0.provider);
  const [ext, setExt] = useState<Record<string, string>>(Object.fromEntries(Object.entries(e0).filter(([k, v]) => k !== "provider" && k !== "allowed" && typeof v === "string")) as Record<string, string>);
  const [secret, setSecret] = useState("");
  const [allowed, setAllowed] = useState((e0.allowed ?? []).join("\n"));
  // manage review V4: a new provider, address or sign-in name needs the secret typed again
  const PLACE_KEYS = ["url", "token_url", "endpoint", "region", "tenant_id", "client_id", "access_key_id", "app_id", "username", "namespace"];
  const placeChanged = !!l.external && (provider !== l.external.provider || PLACE_KEYS.some((k) => (ext[k] ?? "").trim() !== String(l.external?.[k] ?? "")));
  const [test, setTest] = useState({ credential: "", attribute: "password", result: "" });
  const [error, setError] = useState<string | null>(null);
  const [asking, setAsking] = useState<null | "delete" | "unlink">(null);
  const run = async (fn: () => Promise<unknown>, done: string, close = false) => { try { await fn(); setError(null); onChanged(done, close); } catch (e) { setError(message(e)); } };
  const names = [...new Set(l.credentials.map((c) => c.name))].sort();
  const close = <CloseView onClick={onClose} to="the vault" />;
  const more = [...(l.can_manage && !names.length ? [{ key: "delete", label: "Delete folder…", onSelect: () => setAsking("delete" as const) }] : [])];
  return (
    <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={"Vault folder " + l.name}>
      <div className="cc-agent-head">
        <span className="cc-crumbs-path"><button type="button" className="cc-link" onClick={onClose}>Credential vault</button> ›</span>
        <h1>{l.name}</h1>
        <HelpButton topic={HELP_FOLDER} />
        <span className="cc-role">{PLACE[l.my_role]}</span>
        <span className="cc-none">{names.length} credential{names.length === 1 ? "" : "s"}{l.external ? " · read live from " + (EXT[l.external.provider] ?? l.external.provider) : ""}{l.description ? " · " + l.description : ""}</span>
        <span className="ov-fill" />
        {l.can_manage && tab === "members" && <Button kind="primary" onClick={() => run(() => api.setVaultMembers(l.name, m), "Saved the members of " + l.name + ".")}>Save members</Button>}
        {more.length > 0 && <RowMenu label={"More for " + l.name} items={more} />}
        {close}
      </div>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {asking === "delete" && <AskBar text={"Delete the vault folder " + l.name + "? It is empty; its members and company vault link go with it."} yes="Delete folder"
        onYes={() => { setAsking(null); run(() => api.deleteVaultFolder(l.name), "Deleted the vault folder " + l.name + ".", true); }} onNo={() => setAsking(null)} />}
      {asking === "unlink" && <AskBar text={"Unlink " + l.name + " from " + (EXT[l.external?.provider ?? ""] ?? "the company vault") + "? Agents stop reading its values from there; values kept here are used again, if any."} yes="Unlink"
        onYes={() => { setAsking(null); run(() => api.unlinkExternalVault(l.name), "Unlinked " + l.name + " from the company vault."); }} onNo={() => setAsking(null)} />}
      <div className="ov-tabs cc-list-tabs cc-agent-tabs" role="tablist" aria-label="About this vault folder">
        {([["credentials", "Credentials (" + names.length + ")"], ["members", "Members"], ...(l.can_manage ? [["external", "Company vault"]] : [])] as ["credentials" | "members" | "external", string][]).map(([k, lb]) =>
          <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{lb}</button>)}
      </div>
      {tab === "credentials" && <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Credentials in the folder">
          <thead><tr><th scope="col">Credential</th><th scope="col">Attributes</th></tr></thead>
          <tbody>{names.map((n) => <tr key={n} title="Open the credential" onClick={rowClick(() => onOpen(n))}>
            <td><strong>{n}</strong></td><td className="cc-clip">{l.credentials.filter((c) => c.name === n).map((c) => c.attribute).join(", ")}</td></tr>)}
            {!names.length && <tr className="is-static"><td colSpan={2} className="cc-none">No credentials in this folder yet.</td></tr>}</tbody>
        </table>
      </div>}
      {tab === "members" && <div className="cc-agent-tab">
        <Field label="Owners: everything, members included">{(id) => <PrincipalPicker id={id} label="Owners" kinds={["user"]} bareUsers source={who} value={m.owners} disabled={!l.can_manage} onChange={(x) => setM({ ...m, owners: x })} />}</Field>
        <Field label="Managers: add, change and delete every credential">{(id) => <PrincipalPicker id={id} label="Managers" source={who} value={m.managers} disabled={!l.can_manage} onChange={(x) => setM({ ...m, managers: x })} />}</Field>
        <Field label="Participants: see the folder, add credentials and change their own">{(id) => <PrincipalPicker id={id} label="Participants" source={who} value={m.participants} disabled={!l.can_manage} onChange={(x) => setM({ ...m, participants: x })} />}</Field>
        <Field label="Consumers: their agents may use the credentials">{(id) => <PrincipalPicker id={id} label="Consumers" source={who} value={m.consumers} disabled={!l.can_manage} onChange={(x) => setM({ ...m, consumers: x })} />}</Field>
        <p className="st-muted">Managers, participants and consumers can be people, teams or roles.</p>
      </div>}
      {tab === "external" && l.can_manage && <div className="cc-agent-tab">
        <p className="st-muted">Keep the secrets in your company vault: agents still ask this folder, so members and the Audit trail work as before, and the value is read live from there as credential/attribute.</p>
        <Field label="Provider">{(id) => <Select id={id} value={provider} onChange={(e) => setProvider(e.target.value)} options={Object.entries(EXT).map(([value, label]) => ({ value, label }))} />}</Field>
        <div className="cc-grid2">
          {EXT_FIELDS[provider].map(([k, label, ph]) => <Field key={k} label={label}>{(id) => <TextInput id={id} value={ext[k] ?? ""} placeholder={ph} onChange={(e) => setExt({ ...ext, [k]: e.target.value })} />}</Field>)}
          <Field label={EXT_SECRET[provider]} hint={placeChanged ? "Where it signs in changed: type the secret again." : undefined}>{(id) => <TextInput id={id} type="password" autoComplete="new-password" value={secret}
            placeholder={l.external && !placeChanged ? "(unchanged)" : ""} aria-invalid={placeChanged && !secret} onChange={(e) => setSecret(e.target.value)} />}</Field>
        </div>
        <Field label="Allowed secret names (one per line; a prefix ends in *)" hint={allowed.trim() ? undefined : "Empty: any secret the service account can read. Name the ones this folder needs."}>{(id) =>
          <textarea id={id} className="st-input" rows={3} value={allowed} placeholder={"finance/*\nerp-service"} onChange={(e) => setAllowed(e.target.value)} />}</Field>
        <span className="cc-inline">
          <Button kind="secondary" disabled={placeChanged && !secret} onClick={() => run(() => api.linkExternalVault(l.name, { provider, ...Object.fromEntries(EXT_FIELDS[provider].filter(([k]) => ext[k]?.trim()).map(([k]) => [k, ext[k].trim()])),
            allowed: allowed.split("\n").map((x) => x.trim()).filter(Boolean), ...(secret ? { secret } : {}) })
            .then(() => setSecret("")), "Linked " + l.name + " to " + EXT[provider] + ".")}>{l.external ? "Save link" : "Link"}</Button>
          {l.external && <Button kind="plain" onClick={() => setAsking("unlink")}>Unlink…</Button>}
        </span>
        {l.external && <div className="cc-inline cc-test">
          <TextInput aria-label="Secret name to test" placeholder="credential (secret name)" value={test.credential} onChange={(e) => setTest({ ...test, credential: e.target.value })} />
          <TextInput aria-label="Field to test" value={test.attribute} onChange={(e) => setTest({ ...test, attribute: e.target.value })} />
          <Button kind="secondary" disabled={!test.credential} onClick={() => api.testExternalVault(l.name, test.credential, test.attribute).then((r) =>
            setTest({ ...test, result: r.ok ? "Found (" + r.length + " characters). The value is not shown." : r.code + ": " + r.message }), (e) => setError(message(e)))}>Test reading</Button>
          {test.result && <span role="status">{test.result}</span>}
        </div>}
      </div>}
    </div>
  );
}

/** Create vault folder: you become its owner; consumers' agents may use its credentials. */
function CreateFolder({ api, onClose, onCreated }: { api: CrApi; onClose: () => void; onCreated: (t: string) => void }) {
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [consumers, setConsumers] = useState("");
  const who = useCallback(() => principalDirectory(api), [api]);
  const [error, setError] = useState<string | null>(null);
  return (
    <Dialog open title="Create vault folder" width={520} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!VAULT_NAME.test(name.trim())} onClick={() => api.createVaultFolder(name.trim(), description, consumers).then(() => onCreated("Created the vault folder " + name.trim() + "; you are its owner."), (e) => setError(message(e)))}>Create vault folder</Button></>}>
      {error && <PageError text={error} />}
      <Field label="Name" hint={vaultNameProblem(name) || VAULT_NAME_RULE}>{(id) => <TextInput id={id} value={name} placeholder="finance" maxLength={80} aria-invalid={!!vaultNameProblem(name)} onChange={(e) => setName(e.target.value)} />}</Field>
      <Field label="Description">{(id) => <TextInput id={id} value={description} onChange={(e) => setDescription(e.target.value)} />}</Field>
      <Field label="Consumers: their agents may use it">{(id) => <PrincipalPicker id={id} label="Consumers" source={who} value={consumers} onChange={setConsumers} />}</Field>
    </Dialog>
  );
}

/** The master key: where it comes from, its fingerprint, and rotating it (every stored value encrypted again). */
function VaultKey({ api, onClose, onNotice }: { api: CrApi; onClose: () => void; onNotice: (t: string) => void }) {
  const [st, setSt] = useState<VaultStatus | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [confirm, setConfirm] = useState(false);
  const read = useCallback(() => api.vaultStatus().then(setSt, (e) => setError(message(e))), [api]);
  useEffect(() => { read(); }, [read]);
  const rotate = () => api.rotateVaultKey().then((r) => { setConfirm(false); onNotice("Key rotated: " + r.re_encrypted + " values encrypted again. New fingerprint " + r.key_fingerprint + "."); read(); }, (e) => setError(message(e)));
  return (
    <Dialog open title="Vault key" width={560} onClose={onClose} footer={st?.can_rotate ? (confirm
      ? <><span>Rotate now? Agents keep working; every value is encrypted again.</span><Button kind="plain" onClick={() => setConfirm(false)}>Cancel</Button><Button kind="danger" onClick={rotate}>Rotate key</Button></>
      : <Button kind="danger" onClick={() => setConfirm(true)}>Rotate key</Button>) : null}>
      {error && <PageError text={error} />}
      {!st ? !error && <p className="st-muted" role="status">Loading…</p> : <>
        <dl className="cc-facts">
          <dt>Key from</dt><dd>{st.key_source === "file" ? "Key file in the data folder" : st.key_source === "environment" ? "OOA_MASTER_KEY environment variable" : st.key_source_detail}</dd>
          <dt>Fingerprint</dt><dd className="ui-mono">{st.key_fingerprint}</dd>
          <dt>Vault folders</dt><dd>{st.vault_folders}</dd>
          <dt>Credentials</dt><dd>{st.values}</dd>
          <dt>People's own values</dt><dd>{st.personal_values}</dd>
          <dt>Company vault links</dt><dd>{st.external_links}</dd>
        </dl>
        <p className="st-muted">{st.can_rotate ? "Rotating makes a new master key and encrypts every stored value again with it, in one transaction. The old key file is kept beside the new one until you remove it; back it up with the database."
          : "The key is kept outside the data folder, so it cannot be changed here. Stop One CommandCenter, run ooa vault rekey --new-key-env VAR, put the new key where the old one is kept, and start again."}</p>
      </>}
    </Dialog>
  );
}
