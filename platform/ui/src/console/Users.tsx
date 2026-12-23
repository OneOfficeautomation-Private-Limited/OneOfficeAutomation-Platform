import { readTextFile } from "../components/textFile";
import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, CrImportResult, CrPerson, CrUser, Runner } from "../api/cr";
import { Button, ChoiceFilter, Dialog, Field, HelpButton, Select, choiceText, choicesOf, choiceHas, TextArea, TextInput, usePersistent, type HelpTopic, PageError,
  FilterSummary, GroupBy, Pager, addressQuery, chipsOf, groupChoice, groupedRows, pageRows, setAddressKeys, useFolded, useListState, useRowsPerPage, type GroupChoice } from "../components";
import { RefreshButton, RowMenu, rowClick, when, CloseView } from "./ListParts";
import { ROLE_NAMES, roleName } from "./roleNames";
import { PageIntro } from "../shell/PageIntro";
import { HelpLinks } from "../shell/HelpLinks";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { csvCell } from "../components/csv";
import { RunAsGrants } from "./RunAsGrants";
import { takeFocus } from "../components/takeFocus";

/**
 * Manage > Users (reviewed 31 Oct 2026): search in a chosen field, status and role filters, a column chooser;
 * for the selected people: enable, disable, delete, export. A person's details open from their row, in order
 * (general details, roles, default runner), with Unlock and the password and two-step resets. Create
 * user shows the temporary password once; they choose their own at the first sign-in.
 * Laid out as the design plan's list pattern (step 3, approved on the canvas): a title row with a count, one toolbar
 * (search, filter chips, Columns, Export, refresh), Enable / Disable / Delete in a blue bar only while rows are ticked,
 * a compact table with one status pill style and a ⋯ menu per row, and a pager under it.
 * Review round 2 (1 Nov 2026): a person opens as their own page (Details; Sign-in and security), and
 * resetting a password or two-step sign-in asks first, from the list and from the page.
 * Manage review (22 Dec 2026): the list is searched, filtered, sorted and paged on the server (P9), with a Source column
 * (P6); Import CSV with a preview (P10); the bulk bar also sets a role, adds a role or adds to a team, with a reason (P10);
 * resets ask for a reason (P2); actions follow the split permissions (P11), and your own roles stay as they are (P1).
 */
type Col = { key: string; label: string; cell: (u: CrPerson, runner: string) => string };

/** The status shown: disabled, locked (after failed sign-ins), new password needed, or active. */
const stateOf = (u: CrPerson) => !u.enabled ? "disabled" : u.locked_until && new Date(u.locked_until).getTime() > Date.now() ? "locked" : u.must_change ? "pending" : "active";
const STATUS: Record<string, string> = { active: "Active", pending: "New password needed", locked: "Locked", disabled: "Disabled" };
/** Manage review P6: where an account comes from. */
const SOURCE: Record<string, string> = { local: "Local", directory: "Directory", sso: "Single sign-on" };
function ago(t?: string | null) {
  if (!t) return "";
  const s = Math.max(0, Math.round((Date.now() - new Date(t).getTime()) / 1000));
  return s < 60 ? "just now" : s < 3600 ? Math.floor(s / 60) + " min ago" : s < 86_400 ? Math.floor(s / 3600) + " h ago" : Math.floor(s / 86_400) + " days ago";
}
const fullName = (u: CrPerson) => [u.first_name, u.last_name].filter(Boolean).join(" ");

const COLS: Col[] = [
  { key: "status", label: "Status", cell: (u) => STATUS[stateOf(u)] },
  { key: "username", label: "User name", cell: (u) => u.username },
  { key: "display", label: "Display name", cell: (u) => u.display_name ?? "" },
  { key: "name", label: "Name", cell: fullName },
  { key: "email", label: "E-mail", cell: (u) => u.email ?? "" },
  { key: "roles", label: "Roles", cell: (u) => (u.roles ?? [u.role]).map(roleName).join(", ") },
  { key: "source", label: "Source", cell: (u) => SOURCE[u.source ?? "local"] ?? "" },
  { key: "runner", label: "Default runner", cell: (_u, runner) => runner },
  { key: "mfa", label: "Two-step sign-in", cell: (u) => u.mfa_enabled ? "On" : "Off" },
  { key: "login", label: "Last sign-in", cell: (u) => u.last_login ? ago(u.last_login) : "Never" },
  { key: "created", label: "Created", cell: (u) => when(u.created) },
  { key: "description", label: "Description", cell: (u) => u.description ?? "" },
];
/** Manage review P9: the server's sort key of each column that can be sorted. */
const SORT_KEY: Record<string, string> = { status: "status", username: "username", display: "display", name: "name", email: "email", roles: "role", source: "source", login: "login", created: "created" };
/** The fields the search box can look in. */
const SEARCH_IN: [string, string][] = [["any", "Any field"], ["username", "User name"], ["name", "Name"], ["email", "E-mail"], ["description", "Description"]];
/** Group by, one line each (Phase 3.1); Role is the main role. */
const USER_GROUPS: GroupChoice<CrPerson>[] = [
  { key: "role", label: "Role", value: (u) => roleName(u.role) },
  { key: "status", label: "Status", value: (u) => STATUS[stateOf(u)] },
];
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

const HELP: HelpTopic = { title: "Users",
  about: "The people who can sign in to One CommandCenter, their roles, and the runner their runs go to. Click a person to open their own page.",
  items: [
    { name: "Create user", text: "Give a user name, display name, e-mail and main role. A temporary password is shown once; give it to them securely, and "
      + "they choose their own at the first sign-in." },
    { name: "Search in", text: "Choose the field the search box looks in: any field, user name, name, e-mail or description." },
    { name: "Status", text: "Active; New password needed when they still have a temporary password; Locked after too many failed sign-ins; or Disabled, "
      + "when they cannot sign in." },
    { name: "Role", text: "Shows only the people who have the chosen role, as main role or further role." },
    { name: "Enable, Disable and Delete", text: "Tick people to act on several at once. Delete removes their sign-ins, API keys, team places and own vault "
      + "values; people who still own schedules, triggers, Agent APIs or vault folders are kept, so disable them or hand those over first." },
    { name: "Unlock", text: "In the row's ⋯ menu for a locked person: lets them try to sign in again straight away." },
    { name: "Reset password… and Reset two-step sign-in…", text: "Gives the person a new temporary password, or makes them set up two-step sign-in again at "
      + "their next sign-in. Give a reason: the audit trail keeps it, and the person is told by e-mail when e-mail is set up. People with more permissions "
      + "than you are reset by an administrator." },
    { name: "Import CSV…", text: "Creates many people from a CSV file. Check the file first: each line says what is wrong with it; Import creates the lines "
      + "without errors and shows their temporary passwords once (and e-mails them, when you choose so and e-mail is set up)." },
    { name: "Set role…, Add role… and Add to team…", text: "For the ticked people, with a reason the audit trail keeps. Each person is checked on their own; "
      + "people you may not change stay as they are and are named afterwards." },
    { name: "Source", text: "Local accounts, accounts from the directory (their main role, and for an identity provider also whether they are enabled, "
      + "is set there), or accounts linked to single sign-on." },
    { name: "Columns", text: "Chooses which columns the list shows, for example Default runner, Two-step sign-in or Last sign-in." },
    { name: "Export CSV", text: "Saves the people shown, or only the selected ones, as a CSV file." },
    { name: "Filters and Group by", text: "The line above the list names each filter in use: × takes one off, Clear all shows everyone again. "
      + "Group by puts the people under a heading per main role or status, with a count. The address keeps them, so a link opens the same list." },
  ] };

const HELP_USER: HelpTopic = { title: "User",
  about: "One person: their details, roles and default runner, then how they sign in. Change what you need and press Save changes.",
  items: [
    { name: "General details", text: "Display name, e-mail, first and last name and a description. The e-mail links the person to single sign-on." },
    { name: "Main role and further roles", text: "A person has every permission of each of their roles. Administrator can only be a main role, and you "
      + "cannot change your own main role." },
    { name: "Default runner", text: "The runner that runs started as this person go to, for example from schedules that run as them. Shown when you may see "
      + "runners." },
    { name: "Sign-in and security", text: "Their status, last sign-in, teams, whether two-step sign-in is on, and whether they still have a temporary "
      + "password." },
    { name: "Reset password… and Reset two-step sign-in…", text: "Gives them a new temporary password, shown once, or makes them set up two-step sign-in "
      + "again. You are asked first." },
    { name: "Unlock", text: "Shown while the person is locked after failed sign-ins; lets them sign in again straight away." },
    { name: "Disable and Enable", text: "A disabled person cannot sign in, but keeps everything they own. You cannot disable yourself." },
    { name: "Delete…", text: "In the ⋯ menu: deletes the person after you confirm; the audit trail keeps their name. You cannot delete yourself." },
  ] };

/**
 * Run review part 2 (A7, M7): before people are disabled, what stops working while they are (schedules and triggers
 * that run as them, Agent APIs, work queues, apps whose buttons use their rights); asked once, true to go ahead.
 */
export async function mayDisable(api: CrApi, people: CrPerson[]) {
  const lines: string[] = [];
  for (const u of people) {
    const owns = await api.userOwns(u.id).then((r) => r.owns ?? [], () => [] as string[]);
    if (owns.length) lines.push(u.username + ": " + owns.slice(0, 10).join(", ") + (owns.length > 10 ? " and " + (owns.length - 10) + " more" : ""));
  }
  return !lines.length || confirm("These stop working while " + (people.length === 1 ? "this person is" : "these people are") + " disabled:\n\n"
    + lines.join("\n") + "\n\nHand them to someone else first, or disable anyway?");
}

export function Users({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [hidden, setHidden] = usePersistent<string[]>("users.hidden", ["display", "created", "description"]);
  const [people, setPeople] = useState<CrPerson[] | null>(null);
  // manage review P9: what the server says about the whole list (null: an older server sent everyone, filtered here)
  const [srv, setSrv] = useState<null | { total: number; all: number; active: number; locked: number }>(null);
  const [runnerOf, setRunnerOf] = useState<Record<string, string>>({});
  const [roles, setRoles] = useState<string[]>([]);
  const [teams, setTeams] = useState<string[]>([]);
  const [runners, setRunners] = useState<Runner[]>([]);
  const [error, setError] = useState<string | null>(null);
  // the list in the address (Phase 3.1): #/users?searchIn=email&q=…&status=locked&role=admin&source=sso&sort=-login&group=role&page=2
  const list = useListState({ page: "users", keys: ["searchIn", "q", "status", "role", "source", "sort", "group", "page"], defaults: { searchIn: "any" }, text: ["q"] });
  const f = list.values;
  const searchIn = SEARCH_IN.some(([k]) => k === f.searchIn) ? f.searchIn : "any";
  const [pageSize, setPageSize] = useRowsPerPage("users", 25);
  const group = groupChoice(USER_GROUPS, f.group);
  const [folded, fold] = useFolded(f.group);
  const [selected, setSelected] = useState<string[]>([]);
  const [dialog, setDialog] = useState<null | { kind: "columns" | "create" | "delete" | "import" } | { kind: "password"; username: string; password: string; mailed?: boolean }
    | { kind: "bulk"; action: BulkAction }>(null);
  const [openId, setOpenId] = useState<string | null>(null);   // a person's own page, in place of the list
  // #/users?user=<name> (a role's Held by) opens that person (their page reads them by name)
  const [linked, setLinked] = useState(() => addressQuery().get("user"));
  const [ask, setAsk] = useState<Ask | null>(null);   // a reset, asked first
  const can = (p: string) => user.permissions.includes(p);
  const canRunners = can("devices.view");

  const params = { q: (f.q ?? "").trim(), searchIn, status: f.status ?? "", role: f.role ?? "", source: f.source ?? "", sort: f.sort ?? "", group: f.group ?? "",
    offset: String((list.page - 1) * pageSize), limit: String(pageSize) };
  const paramKey = JSON.stringify(params);
  const load = useCallback(async () => {
    try {
      const [p, r, t] = await Promise.all([api.usersPage(JSON.parse(paramKey)), api.roles().catch(() => []), can("teams.manage") ? api.teams().catch(() => []) : Promise.resolve([])]);
      const u = p.users ?? [];
      setPeople(u); setRoles(r.filter((x) => !x.switched_off).map((x) => x.name)); setTeams(t.map((x) => x.name)); setError(null);
      setSrv(typeof p.total === "number" ? { total: p.total, all: p.all ?? p.total, active: p.active ?? 0, locked: p.locked ?? 0 } : null);
      setSelected((s) => s.filter((id) => u.some((x) => x.id === id)));
      if (canRunners) {
        const [d, dr] = await Promise.all([api.devices().catch(() => []), api.defaultRunners().catch(() => [])]);
        setRunners(d); setRunnerOf(Object.fromEntries(dr.filter((x) => x.device_name).map((x) => [x.username, x.device_name!])));
      }
    } catch (e) { setError(message(e)); }
  }, [api, canRunners, paramKey]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { if (!params.q) { load(); return; } const t = setTimeout(load, 250); return () => clearTimeout(t); }, [load]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    if (!linked || !people) return;
    setOpenId(people.find((x) => x.username === linked)?.id ?? linked);   // not on this page: their page reads them by name
    setLinked(null);
    setAddressKeys("users", { user: null });   // the address keeps the list's own keys
  }, [linked, people]);

  const shown = useMemo(() => {
    if (srv) return people ?? [];
    const text = (f.q ?? "").trim().toLowerCase();
    const fields = (u: CrPerson) => searchIn === "any" ? [u.username, u.display_name, fullName(u), u.email, u.description].join(" ")
      : searchIn === "name" ? fullName(u) + " " + (u.display_name ?? "") : String((u as Record<string, unknown>)[searchIn] ?? "");
    return (people ?? []).filter((u) => (!text || fields(u).toLowerCase().includes(text))
      && choiceHas(f.status, stateOf(u)) && (!f.role || choicesOf(f.role).some((r) => (u.roles ?? [u.role]).includes(r))) && choiceHas(f.source, u.source ?? "local"));
  }, [people, srv, f.q, f.status, f.role, f.source, searchIn]);
  const page = srv ? shown : pageRows(shown, list.page, pageSize);
  const matching = srv ? srv.total : shown.length;
  const chosen = (people ?? []).filter((u) => selected.includes(u.id));
  const cols = COLS.filter((c) => !hidden.includes(c.key) && (c.key !== "runner" || canRunners));
  const setFilter = (k: string, v: string) => list.set({ [k]: v });
  const chips = chipsOf(list, [
    { key: "q", label: "Search", text: (v) => (searchIn === "any" ? "" : (SEARCH_IN.find(([k]) => k === searchIn)?.[1] ?? "") + " has ") + v },
    { key: "status", label: "Status", options: Object.entries(STATUS).map(([value, label]) => ({ value, label })) },
    { key: "role", label: "Role", text: (v) => choicesOf(v).map(roleName).join(", ") },
    { key: "source", label: "Source", options: Object.entries(SOURCE).map(([value, label]) => ({ value, label })) },
  ]);

  /** One action on each selected person; counts what worked and shows the first failure. */
  const each = async (what: string, fn: (u: CrPerson) => Promise<unknown>) => {
    let done = 0, failed: string | null = null;
    for (const u of chosen) { try { await fn(u); done++; } catch (e) { failed ??= u.username + ": " + message(e); } }
    onNotice(what + " " + done + " user" + (done === 1 ? "" : "s") + ".");
    setError(failed); setSelected([]); load();
  };
  // manage review P9: the CSV holds everyone the filters find, read page by page from the server
  const exportCsv = async () => {
    let rows: CrPerson[] = chosen.length ? chosen : shown;
    if (!chosen.length && srv) {
      rows = [];
      try {
        for (let offset = 0; offset < srv.total; offset += 1000) rows.push(...((await api.usersPage({ ...params, offset: String(offset), limit: "1000" })).users ?? []));
      } catch (e) { setError(message(e)); return; }
    }
    const text = [COLS.map((c) => c.label), ...rows.map((u) => COLS.map((c) => c.cell(u, runnerOf[u.username] ?? "")))].map((l) => l.map(csvCell).join(",")).join("\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    a.download = "users.csv";
    document.body.appendChild(a); a.click(); a.remove();
    onNotice("Exported " + rows.length + " user" + (rows.length === 1 ? "" : "s") + ".");
  };

  const all = srv ? srv.all : people?.length ?? 0;
  const active = srv ? srv.active : (people ?? []).filter((u) => u.enabled).length;
  const locked = srv ? srv.locked : (people ?? []).filter((u) => stateOf(u) === "locked").length;
  const reset = (a: Ask, reason: string) => { setAsk(null); if (a.kind === "password") api.resetPassword(a.id, reason).then((p) => { onNotice("Reset the password of " + a.username + "."); setDialog({ kind: "password", username: a.username, password: p.temporary_password, mailed: p.mailed }); load(); },
    (e) => setError(message(e))); else one("Two-step sign-in reset for " + a.username + "; they set it up again.", () => api.resetTwoStep(a.id, reason)); };
  const one = (what: string, fn: () => Promise<unknown>) => fn().then(() => { onNotice(what); load(); }, (e) => setError(message(e)));
  const disable = async (us: CrPerson[]) => (await mayDisable(api, us)) ? us : [];
  const mayReset = can("users.reset"), mayEdit = can("users.edit"), mayDelete = can("users.delete"), mayCreate = can("users.create");
  const rowMenu = (u: CrPerson) => [
    { key: "open", label: "Open", onSelect: () => setOpenId(u.id) },
    ...(mayReset && stateOf(u) === "locked" ? [{ key: "unlock", label: "Unlock", onSelect: () => one("Unlocked " + u.username + ".", () => api.unlockUser(u.id)) }] : []),
    ...(mayReset ? [{ key: "password", label: "Reset password…", onSelect: () => setAsk({ kind: "password", id: u.id, username: u.username }) }] : []),
    ...(mayReset && u.mfa_enabled ? [{ key: "twostep", label: "Reset two-step sign-in…", onSelect: () => setAsk({ kind: "twostep", id: u.id, username: u.username }) }] : []),
    ...(mayEdit ? [{ key: "enable", label: u.enabled ? "Disable" : "Enable", onSelect: () => { (u.enabled ? disable([u]) : Promise.resolve([u])).then((go) => { if (go.length) one((u.enabled ? "Disabled " : "Enabled ") + u.username + ".", () => api.updateUser(u.id, { enabled: !u.enabled })); }); } }] : []),
    ...(mayDelete ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => { setSelected([u.id]); setDialog({ kind: "delete" }); } }] : []),
  ];
  const cell = (c: Col, u: CrPerson) => {
    if (c.key === "status") return <span className={"cc-pill is-" + stateOf(u)}><span className="cc-pill-dot" />{STATUS[stateOf(u)]}</span>;
    if (c.key === "username") return <strong>{u.username}</strong>;
    if (c.key === "roles") return (u.roles ?? [u.role]).map((r) => <span key={r} className="cc-role">{roleName(r)}</span>);
    const v = c.cell(u, runnerOf[u.username] ?? "");
    return v || <span className="cc-none">–</span>;
  };

  const passwordDialog = dialog?.kind === "password" && (
    <Dialog open title={"Temporary password for " + dialog.username} width={480} onClose={() => setDialog(null)} footer={<Button kind="primary" onClick={() => setDialog(null)}>Done</Button>}>
      <p>Give it to {dialog.username} securely. They choose their own password at their first sign-in. It is shown only now.
        {dialog.mailed ? " They were told by e-mail that it was reset (the e-mail does not hold the password)." : ""}</p>
      <code className="cc-key" aria-label="Temporary password">{dialog.password}</code>
    </Dialog>
  );
  if (openId) return (
    <section className="st-page cc-home cc-explorer" aria-label="User">
      <UserPage key={openId} api={api} id={openId} self={user.username} selfAdmin={user.role === "admin"} roles={roles} runners={canRunners ? runners : null}
        perms={user.permissions} onClose={() => { setOpenId(null); load(); }} onChanged={(t) => onNotice(t)} onPassword={(username, password, mailed) => setDialog({ kind: "password", username, password, mailed })} />
      {passwordDialog}
    </section>
  );
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-users-title">
      <header className="cc-list-head">
        <PageTitle id="cc-users-title" name="Users" />
        <HelpButton topic={HELP} /><PageIntro k="page:users" />
        {people && <span className="cc-list-count">{all} {all === 1 ? "person" : "people"} · {active} active{locked ? " · " + locked + " locked" : ""}</span>}
        <span className="ov-fill" />
        {mayCreate && <Button kind="secondary" onClick={() => setDialog({ kind: "import" })}>Import CSV…</Button>}
        {mayCreate && <Button kind="primary" onClick={() => setDialog({ kind: "create" })}>Create user</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <Select aria-label="Search in" value={searchIn} onChange={(e) => list.set({ searchIn: e.target.value })} options={SEARCH_IN.map(([value, label]) => ({ value, label }))} />
          <span className="cc-list-search"><TextInput type="search" aria-label="Search users" placeholder="Search users" value={f.q ?? ""} onChange={(e) => setFilter("q", e.target.value)} /></span>
          <ChoiceFilter label="Status" value={choicesOf(f.status)} onChange={(v) => setFilter("status", choiceText(v))} options={Object.entries(STATUS).map(([value, label]) => ({ value, label }))} />
          {roles.length > 0 && <ChoiceFilter label="Role" value={choicesOf(f.role)} onChange={(v) => setFilter("role", choiceText(v))} options={roles.map((r) => ({ value: r, label: roleName(r) }))} />}
          <ChoiceFilter label="Source" value={choicesOf(f.source)} onChange={(v) => setFilter("source", choiceText(v))} options={Object.entries(SOURCE).map(([value, label]) => ({ value, label }))} />
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Users list tools">
          <GroupBy choices={USER_GROUPS} value={group?.key ?? ""} onChange={(g) => list.set({ group: g })} />
          <Button kind="plain" onClick={() => setDialog({ kind: "columns" })}>Columns</Button>
          <Button kind="plain" onClick={exportCsv}>{chosen.length ? "Export selected" : "Export CSV"}</Button>
          <RefreshButton onClick={load} />
        </div>
      </div>
      <div className="cc-list-panel">
        <FilterSummary table="Users list" shown={matching} total={people ? all : null} noun={["person", "people"]} chips={chips} onClear={() => list.reset(["searchIn", "group", "sort"])} />
        {ask && <AskBar ask={ask} onYes={(reason) => reset(ask, reason)} onNo={() => setAsk(null)} />}
        {chosen.length > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="User actions">
          <strong>{chosen.length} selected</strong>
          {mayEdit && chosen.some((u) => !u.enabled) && <Button kind="secondary" onClick={() => each("Enabled", (u) => api.updateUser(u.id, { enabled: true }))}>Enable</Button>}
          {mayEdit && chosen.some((u) => u.enabled) && <Button kind="secondary" onClick={() => { disable(chosen.filter((u) => u.enabled)).then((go) => { if (go.length) each("Disabled", (u) => api.updateUser(u.id, { enabled: false })); }); }}>Disable</Button>}
          {mayEdit && <Button kind="secondary" onClick={() => setDialog({ kind: "bulk", action: "set_role" })}>Set role…</Button>}
          {mayEdit && <Button kind="secondary" onClick={() => setDialog({ kind: "bulk", action: "add_role" })}>Add role…</Button>}
          {can("teams.manage") && <Button kind="secondary" onClick={() => setDialog({ kind: "bulk", action: "add_team" })}>Add to team…</Button>}
          {mayDelete && <Button kind="danger" onClick={() => setDialog({ kind: "delete" })}>Delete</Button>}
          <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button>
        </div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Users list">
            <thead><tr>
              <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={page.length > 0 && page.every((u) => selected.includes(u.id))}
                onChange={(e) => setSelected(e.target.checked ? page.map((u) => u.id) : [])} /></th>
              {cols.map((c) => {
                const k = SORT_KEY[c.key];
                if (!k || !srv) return <th key={c.key} scope="col">{c.label}</th>;
                const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
                return <th key={c.key} scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
                  <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + c.label.toLowerCase()}
                    onClick={() => list.set({ sort: on && !desc ? "-" + k : on ? "" : k, page: "" })}>{c.label}</button></th>;
              })}
              <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th>
            </tr></thead>
            <tbody>
              {groupedRows({ rows: page, choice: group, folded, onFold: fold, span: cols.length + 2, row: (u) => (
                <tr key={u.id} className={selected.includes(u.id) ? "is-selected" : ""} onClick={rowClick(() => setOpenId(u.id))}>
                  <td className="cc-check"><input type="checkbox" aria-label={"Select " + u.username} checked={selected.includes(u.id)}
                    onChange={(e) => setSelected(e.target.checked ? [...selected, u.id] : selected.filter((x) => x !== u.id))} /></td>
                  {cols.map((c) => <td key={c.key}>{cell(c, u)}</td>)}
                  <td className="cc-list-menu"><RowMenu label={"Actions for " + u.username} items={rowMenu(u)} /></td>
                </tr>
              ) })}
              {people && !shown.length && <tr className="is-static"><td colSpan={cols.length + 2} className="cc-none">No users match these filters.</td></tr>}
              {!people && !error && <tr className="is-static"><td colSpan={cols.length + 2} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {people && <Pager total={matching} page={list.page} size={pageSize} onPage={list.setPage} onSize={setPageSize} />}
      </div>
      {people && all === 1 && mayCreate && <p className="cc-list-hint">You are the only person here. <button type="button" className="cc-link" onClick={() => setDialog({ kind: "create" })}>Create a user</button> for each colleague,
        or turn on single sign-on in <a href="#/settings">Settings</a>.</p>}

      {dialog?.kind === "columns" && (
        <Dialog open title="Columns" width={360} onClose={() => setDialog(null)} footer={<Button kind="primary" onClick={() => setDialog(null)}>Done</Button>}>
          <div className="cc-cols" role="group" aria-label="Columns shown">
            {COLS.filter((c) => c.key !== "runner" || canRunners).map((c) => <label key={c.key} className="st-check-line"><input type="checkbox" checked={!hidden.includes(c.key)} disabled={c.key === "username"}
              onChange={(e) => setHidden(e.target.checked ? hidden.filter((k) => k !== c.key) : [...hidden, c.key])} /> {c.label}</label>)}
          </div>
        </Dialog>
      )}
      {dialog?.kind === "delete" && (
        <Dialog open title="Delete users" width={460} onClose={() => setDialog(null)} footer={<>
          <Button kind="plain" onClick={() => setDialog(null)}>Cancel</Button>
          <Button kind="danger" onClick={() => { setDialog(null); each("Deleted", (u) => api.deleteUser(u.id)); }}>Delete</Button></>}>
          <p>Delete {chosen.map((u) => u.username).join(", ")}? Their sign-ins, API keys, team places, run-as grants and own vault values go; the audit trail keeps their name.
            People who still own schedules, triggers, Agent APIs or vault folders are kept: disable them instead, or hand those over first.</p>
        </Dialog>
      )}
      {dialog?.kind === "bulk" && <BulkChange api={api} action={dialog.action} people={chosen} roles={roles} teams={teams} onClose={() => setDialog(null)}
        onDone={(t, failed) => { setDialog(null); onNotice(t); setError(failed); setSelected([]); load(); }} />}
      {dialog?.kind === "import" && <ImportUsers api={api} onClose={() => { setDialog(null); load(); }} onNotice={onNotice} />}
      {dialog?.kind === "create" && <CreateUser api={api} roles={roles} onClose={() => setDialog(null)}
        onCreated={(username, password) => { setDialog({ kind: "password", username, password }); load(); }} />}
      {passwordDialog}
    </section>
  );
}

/** Manage review P10: the changes the bulk bar makes, with a reason the audit trail keeps. */
type BulkAction = "set_role" | "add_role" | "add_team";
const BULK_TITLE: Record<BulkAction, string> = { set_role: "Set the main role", add_role: "Add a further role", add_team: "Add to a team" };

/** One change for the selected people; each is checked on its own, so one that cannot be changed does not stop the rest. */
function BulkChange({ api, action, people, roles, teams, onClose, onDone }: { api: CrApi; action: BulkAction; people: CrPerson[]; roles: string[]; teams: string[];
  onClose: () => void; onDone: (notice: string, failed: string | null) => void }) {
  const choices = action === "add_team" ? teams.map((t) => ({ value: t, label: t })) : roles.filter((r) => action === "set_role" || r !== "admin").map((r) => ({ value: r, label: roleName(r) }));
  const [value, setValue] = useState(choices[0]?.value ?? "");
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  const go = () => api.bulkUsers(action, people.map((u) => u.id), value, reason.trim()).then((r) => {
    const bad = r.results.filter((x) => !x.ok);
    onDone(BULK_TITLE[action] + ": changed " + r.done + " of " + people.length + ".", bad.length ? bad.map((x) => (x.username ?? x.id) + ": " + x.error).slice(0, 5).join("; ") : null);
  }, (e) => setError(message(e)));
  return (
    <Dialog open title={BULK_TITLE[action] + " for " + people.length + (people.length === 1 ? " person" : " people")} width={480} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!value || !reason.trim()} onClick={go}>Apply</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <Field label={action === "add_team" ? "Team" : "Role"}>{(id) => choices.length ? <Select id={id} value={value} onChange={(e) => setValue(e.target.value)} options={choices} />
        : <span id={id} className="cc-none">{action === "add_team" ? "There are no teams yet." : "There are no roles you may give."}</span>}</Field>
      <Field label="Reason (kept in the audit trail)">{(id) => <TextInput id={id} value={reason} maxLength={500} placeholder="For example the request or ticket it comes from" onChange={(e) => setReason(e.target.value)} />}</Field>
      <p className="st-muted">{people.map((u) => u.username).slice(0, 12).join(", ")}{people.length > 12 ? " and " + (people.length - 12) + " more" : ""}. Each person is checked on their own:
        people you may not change are left as they are and named afterwards.</p>
    </Dialog>
  );
}

/** Manage review P10: import people from a CSV file. A preview checks every line first; Import creates the lines without errors. */
function ImportUsers({ api, onClose, onNotice }: { api: CrApi; onClose: () => void; onNotice: (t: string) => void }) {
  const [csv, setCsv] = useState("");
  const [mail, setMail] = useState(true);
  const [result, setResult] = useState<CrImportResult | null>(null);
  const [done, setDone] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const run = (apply: boolean) => api.importUsers(csv, apply, mail).then((r) => {
    setResult(r); setError(null);
    if (apply) { setDone(true); onNotice("Imported " + r.created + " user" + (r.created === 1 ? "" : "s") + "."); }
  }, (e) => setError(message(e)));
  const rows = result?.rows ?? [];
  return (
    <Dialog open title="Import users from CSV" width={820} onClose={onClose} help={<HelpLinks k="dialog:user" label="Users" />} footer={done
      ? <Button kind="primary" onClick={onClose}>Done</Button>
      : <><Button kind="plain" onClick={onClose}>Cancel</Button>
        <Button kind="secondary" disabled={!csv.trim()} onClick={() => run(false)}>Check the file</Button>
        <Button kind="primary" disabled={!result || !result.ready} onClick={() => run(true)}>Import {result?.ready ?? 0} user{result?.ready === 1 ? "" : "s"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {!done && <>
        <p className="st-muted">The first line names the columns: User name (required), Display name, E-mail, First name, Last name, Description, Role, Further roles
          and Teams. Separate several roles or teams with ; . Lines without a role get Viewer.</p>
        <label className="cc-inline st-muted">CSV file: <input type="file" accept=".csv,text/csv,text/plain" aria-label="CSV file" onChange={(e) => {
          const file = e.target.files?.[0];
          if (file) readTextFile(file).then((t) => { setCsv(t); setResult(null); });
        }} /></label>
        <Field label="Or paste the lines">{(id) => <TextArea id={id} rows={4} value={csv} onChange={(e) => { setCsv(e.target.value); setResult(null); }} />}</Field>
        <label className="st-check-line"><input type="checkbox" checked={mail} onChange={(e) => setMail(e.target.checked)} /> E-mail each new person with an address their temporary password
          {result && result.mail_set_up === false ? " (e-mail is not set up, so nobody is sent one)" : ""}</label>
      </>}
      {result && <>
        <p role="status">{done ? "Created " + result.created + "; " + (rows.length - result.created) + " line" + (rows.length - result.created === 1 ? "" : "s") + " left out. The temporary passwords are shown only now."
          : result.ready + " of " + rows.length + " line" + (rows.length === 1 ? "" : "s") + " can be imported" + (result.errors ? "; " + result.errors + " have errors and are left out." : ".")}
          {result.ignored_columns.length ? " Columns not used: " + result.ignored_columns.join(", ") + "." : ""}</p>
        <div className="cc-list-scroll" style={{ maxHeight: 320 }}>
          <table className="cc-list-table" aria-label="Import preview">
            <thead><tr><th scope="col">Line</th><th scope="col">User name</th><th scope="col">E-mail</th><th scope="col">Roles</th><th scope="col">Teams</th>
              <th scope="col">{done ? "Temporary password" : "Check"}</th></tr></thead>
            <tbody>
              {rows.map((r) => <tr key={r.line} className="is-static">
                <td>{r.line}</td><td><strong>{r.username || "–"}</strong></td><td>{r.email || <span className="cc-none">–</span>}</td>
                <td>{[r.role, ...r.further_roles].map(roleName).join(", ")}</td><td>{r.teams.join(", ") || <span className="cc-none">–</span>}</td>
                <td>{r.errors.length ? <span className="cc-err">{r.errors.join("; ")}</span>
                  : r.temporary_password ? <><code className="cc-key" aria-label={"Temporary password of " + r.username}>{r.temporary_password}</code>{r.mailed ? " (e-mailed)" : ""}</> : "Ready"}</td>
              </tr>)}
            </tbody>
          </table>
        </div>
      </>}
    </Dialog>
  );
}

/** Create user: the user name, display name and main role; the rest is set in their details afterwards. */
function CreateUser({ api, roles, onClose, onCreated }: { api: CrApi; roles: string[]; onClose: () => void; onCreated: (username: string, password: string) => void }) {
  const [username, setUsername] = useState("");
  const [display, setDisplay] = useState("");
  const [role, setRole] = useState("viewer");
  const [email, setEmail] = useState("");
  const [error, setError] = useState<string | null>(null);
  const create = async () => {
    try {
      const r = await api.createUser(username.trim(), display.trim(), role);
      if (email.trim()) {
        const made = await api.userDetail(r.username);
        await api.updateUser(made.id, { email: email.trim() });
      }
      onCreated(r.username, r.temporary_password);
    } catch (e) { setError(message(e)); }
  };
  return (
    <Dialog open title="Create user" width={520} onClose={onClose} help={<HelpLinks k="dialog:user" label="Users" />} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={username.trim().length < 3} onClick={create}>Create user</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <h3 className="cc-log-title">General details</h3>
      <Field label="User name (3-80 letters, digits, . _ @ -)">{(id) => <TextInput id={id} value={username} maxLength={80} autoComplete="off" onChange={(e) => setUsername(e.target.value)} />}</Field>
      <Field label="Display name">{(id) => <TextInput id={id} value={display} maxLength={100} onChange={(e) => setDisplay(e.target.value)} />}</Field>
      <Field label="E-mail (links single sign-on)">{(id) => <TextInput id={id} type="email" value={email} maxLength={200} onChange={(e) => setEmail(e.target.value)} />}</Field>
      <h3 className="cc-log-title">Role</h3>
      <Field label="Main role">{(id) => <Select id={id} value={role} onChange={(e) => setRole(e.target.value)} options={(roles.length ? roles : Object.keys(ROLE_NAMES)).map((r) => ({ value: r, label: roleName(r) }))} />}</Field>
      <p className="st-muted">A temporary password is made and shown once; they choose their own at the first sign-in. Further roles, names and the default runner are in their details.</p>
    </Dialog>
  );
}

/** What a reset does, asked before it happens. */
type Ask = { kind: "password" | "twostep"; id: string; username: string };
const askText = (a: Ask) => a.kind === "password" ? "Reset the password of " + a.username + "? Their current password stops working; you get a temporary one to give them."
  : "Reset two-step sign-in for " + a.username + "? They set it up again at their next sign-in.";

/** The bar that asks before a reset, with what to do on yes; manage review P2: a reason is required (the audit trail keeps it, the person is told). */
function AskBar({ ask, onYes, onNo }: { ask: Ask; onYes: (reason: string) => void; onNo: () => void }) {
  const [reason, setReason] = useState("");
  return <div className="cc-list-bulk" role="alert"><span>{askText(ask)}</span>
    <TextInput aria-label="Reason" placeholder="Reason (required)" value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} />
    <Button kind="danger" disabled={!reason.trim()} onClick={() => onYes(reason.trim())}>Reset</Button><Button kind="plain" onClick={onNo}>Cancel</Button></div>;
}

/** A person's own page: their details, roles and default runner to change; then sign-in and security. */
function UserPage({ api, id, self, selfAdmin, roles, runners, perms, onClose, onChanged, onPassword }:
  { api: CrApi; id: string; self: string; selfAdmin: boolean; roles: string[]; runners: Runner[] | null; perms: string[]; onClose: () => void; onChanged: (t: string) => void;
    onPassword: (username: string, password: string, mailed?: boolean) => void }) {
  type Detail = Awaited<ReturnType<CrApi["userDetail"]>>;
  const [u, setU] = useState<Detail | null>(null);
  const [tab, setTab] = useState<"details" | "security" | "runas">("details");
  const [form, setForm] = useState({ display_name: "", first_name: "", last_name: "", email: "", description: "", role: "", further: [] as string[], runner: "" });
  const [error, setError] = useState<string | null>(null);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [ask, setAsk] = useState<Ask | null>(null);
  const read = useCallback(() => api.userDetail(id).then((d) => {
    setU(d);
    setForm({ display_name: d.display_name ?? "", first_name: d.first_name ?? "", last_name: d.last_name ?? "", email: d.email ?? "", description: d.description ?? "",
      role: d.role, further: d.further_roles ?? [], runner: d.default_device ?? "" });
  }, (e) => setError(message(e))), [api, id]);
  useEffect(() => { read(); }, [read]);
  const run = async (fn: () => Promise<unknown>, done: string) => { try { await fn(); setError(null); onChanged(done); await read(); } catch (e) { setError(message(e)); } };
  const close = <CloseView onClick={onClose} to="the users" />;
  if (!u) return <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label="User"><div className="cc-agent-head"><h1>User</h1><span className="ov-fill" />{close}</div>
    {error ? <p className="st-alert" role="alert">{error}</p> : <p className="cc-none cc-agent-pad" role="status">Loading…</p>}</div>;

  const changes: Record<string, unknown> = {};
  for (const k of ["display_name", "first_name", "last_name", "email", "description"] as const) if (form[k] !== (u[k] ?? "")) changes[k] = form[k];
  if (form.role !== u.role) changes.role = form.role;
  if ([...form.further].sort().join() !== [...(u.further_roles ?? [])].sort().join()) changes.further_roles = form.further;
  const runnerChanged = runners !== null && form.runner !== (u.default_device ?? "");
  const dirty = Object.keys(changes).length > 0 || runnerChanged;
  const save = () => run(async () => {
    if (Object.keys(changes).length) await api.updateUser(u.id, changes as Parameters<CrApi["updateUser"]>[1]);
    if (runnerChanged) await api.setDefaultRunner(u.id, form.runner || null);
  }, "Saved " + u.username + ".");
  const state = stateOf(u);
  const isSelf = u.username === self;
  const set = (k: keyof typeof form) => (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value });
  const reset = (a: Ask, reason: string) => { setAsk(null); if (a.kind === "password") api.resetPassword(u.id, reason).then((p) => { onChanged("Reset the password of " + u.username + "."); onPassword(u.username, p.temporary_password, p.mailed); read(); }, (e) => setError(message(e)));
    else run(() => api.resetTwoStep(u.id, reason), "Two-step sign-in reset for " + u.username + "; they set it up again."); };
  // manage review P1/P11: what you may do here follows your permissions, and whether this person is within them (may_act)
  const mayAct = u.may_act !== false;
  const mayUnlock = perms.includes("users.reset") && (u.may_unlock ?? mayAct);   // unlocking gives no access, so more people may do it
  const mayReset = perms.includes("users.reset") && mayAct, mayEdit = perms.includes("users.edit") && mayAct;
  // your own roles are for another administrator to change; the directory sets the main role of the people it provides (P6)
  const ownRolesLocked = isSelf && !selfAdmin;
  const directoryRole = u.directory === "ldap" || u.directory === "scim", directoryEnabled = u.directory === "scim";
  const more = [...(mayReset ? [{ key: "password", label: "Reset password…", onSelect: () => setAsk({ kind: "password", id: u.id, username: u.username }) }] : []),
    ...(mayReset && u.mfa_enabled ? [{ key: "twostep", label: "Reset two-step sign-in…", onSelect: () => setAsk({ kind: "twostep", id: u.id, username: u.username }) }] : []),
    ...(mayUnlock && state === "locked" ? [{ key: "unlock", label: "Unlock", onSelect: () => { run(() => api.unlockUser(u.id), "Unlocked " + u.username + "."); } }] : []),
    ...(!isSelf && mayAct && perms.includes("users.delete") ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setConfirmDelete(true) }] : [])];

  return (
    <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={"User " + u.username}>
      <div className="cc-agent-head">
        <span className="cc-crumbs-path"><button type="button" className="cc-link" onClick={onClose}>Users</button> ›</span>
        <h1>{u.username}</h1>
        <HelpButton topic={HELP_USER} />
        <span className={"cc-pill is-" + state}><span className="cc-pill-dot" />{STATUS[state]}</span>
        <span className="cc-none">{[u.display_name || fullName(u), [u.role, ...(u.further_roles ?? [])].map(roleName).join(", ")].filter(Boolean).join(" · ")}</span>
        <span className="ov-fill" />
        {!isSelf && mayEdit && !directoryEnabled && <Button kind="secondary" onClick={() => { (u.enabled ? mayDisable(api, [u]) : Promise.resolve(true)).then((go) => { if (go) run(() => api.updateUser(u.id, { enabled: !u.enabled }), (u.enabled ? "Disabled " : "Enabled ") + u.username + "."); }); }}>{u.enabled ? "Disable" : "Enable"}</Button>}
        {more.length > 0 && <RowMenu label={"More for " + u.username} items={more} />}
        {close}
      </div>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {ask && <AskBar ask={ask} onYes={(reason) => reset(ask, reason)} onNo={() => setAsk(null)} />}
      {!mayAct && <p className="cc-list-hint" role="note">{u.username} has permissions you do not have, so only an administrator may change them, reset their sign-in or delete them.</p>}
      {confirmDelete && <div className="cc-list-bulk" role="alert"><span>Delete {u.username}? The audit trail keeps their name.</span>
        <Button kind="danger" onClick={() => run(() => api.deleteUser(u.id), "Deleted " + u.username + ".").then(onClose)}>Delete</Button>
        <Button kind="plain" onClick={() => setConfirmDelete(false)}>Cancel</Button></div>}
      <div className="ov-tabs cc-list-tabs cc-agent-tabs" role="tablist" aria-label="About this person">
        {([["details", "Details"], ["security", "Sign-in and security"], ["runas", "Run as"]] as const).map(([k, l]) =>
          <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{l}</button>)}
      </div>
      {tab === "runas" && <RunAsGrants api={api} username={u.username} />}
      {tab === "details" && <div className="cc-agent-tab cc-user-form">
        <h3 className="cc-log-title">General details</h3>
        <div className="cc-grid2">
          <Field label="Display name">{(fid) => <TextInput id={fid} value={form.display_name} maxLength={100} onChange={set("display_name")} />}</Field>
          <Field label="E-mail">{(fid) => <TextInput id={fid} type="email" value={form.email} maxLength={200} onChange={set("email")} />}</Field>
          <Field label="First name">{(fid) => <TextInput id={fid} value={form.first_name} maxLength={100} onChange={set("first_name")} />}</Field>
          <Field label="Last name">{(fid) => <TextInput id={fid} value={form.last_name} maxLength={100} onChange={set("last_name")} />}</Field>
        </div>
        <Field label="Description">{(fid) => <TextArea id={fid} rows={2} value={form.description} maxLength={500} onChange={set("description")} />}</Field>
        <h3 className="cc-log-title">Roles</h3>
        <Field label="Main role">{(fid) => <Select id={fid} value={form.role} disabled={isSelf || directoryRole || !mayEdit} onChange={set("role")} options={roles.map((r) => ({ value: r, label: roleName(r) }))} />}</Field>
        {directoryRole && <p className="st-muted">The main role comes from the person's groups in the directory; change it there. Further roles can be given here.</p>}
        <div className="cc-cols" role="group" aria-label="Further roles">
          {roles.filter((r) => r !== "admin" && r !== form.role).map((r) => <label key={r} className="st-check-line"><input type="checkbox" checked={form.further.includes(r)} disabled={ownRolesLocked || !mayEdit}
            onChange={(e) => setForm({ ...form, further: e.target.checked ? [...form.further, r] : form.further.filter((x) => x !== r) })} /> {roleName(r)}</label>)}
        </div>
        <p className="st-muted">A person has every permission of each of their roles. Administrator can only be a main role.{ownRolesLocked ? " Your own roles are changed by an administrator." : ""}</p>
        {runners && <>
          <h3 className="cc-log-title">Default runner</h3>
          <Field label="Runs started as this person go to">{(fid) => <Select id={fid} value={form.runner} onChange={set("runner")}
            options={[{ value: "", label: "No default runner" }, ...runners.map((d) => ({ value: d.id, label: d.name + (d.status === "online" ? "" : " (" + d.status + ")") }))]} />}</Field>
        </>}
        {mayEdit && <span><Button kind="primary" disabled={!dirty} onClick={save}>Save changes</Button></span>}
      </div>}
      {tab === "security" && <div className="cc-agent-tab">
        <dl className="cc-facts cc-facts-wide">
          <dt>Status</dt><dd>{STATUS[state]}{state === "locked" ? " until " + when(u.locked_until) : ""}</dd>
          <dt>Last sign-in</dt><dd>{u.last_login ? when(u.last_login) : "Never"}</dd>
          <dt>Created</dt><dd>{when(u.created)}</dd>
          <dt>Source</dt><dd>{SOURCE[u.source ?? "local"] ?? "Local"}{u.directory ? " (" + u.directory + ")" : ""}</dd>
          <dt>Teams</dt><dd>{u.teams?.length ? u.teams.map((t) => t.name + (t.team_role === "lead" ? " (lead)" : "")).join(", ") : "None"}</dd>
          <dt>Two-step sign-in</dt><dd>{u.mfa_enabled ? "On" : "Off"}</dd>
          <dt>Password</dt><dd>{u.must_change ? "A temporary one: they choose their own at the next sign-in" : "Their own"}</dd>
        </dl>
        {(mayReset || (mayUnlock && state === "locked")) && <span className="cc-inline">
          {mayReset && <Button kind="secondary" onClick={() => setAsk({ kind: "password", id: u.id, username: u.username })}>Reset password…</Button>}
          {mayReset && u.mfa_enabled && <Button kind="secondary" onClick={() => setAsk({ kind: "twostep", id: u.id, username: u.username })}>Reset two-step sign-in…</Button>}
          {mayUnlock && state === "locked" && <Button kind="secondary" onClick={() => run(() => api.unlockUser(u.id), "Unlocked " + u.username + ".")}>Unlock</Button>}
        </span>}
      </div>}
    </div>
  );
}
