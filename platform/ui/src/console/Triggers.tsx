import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, CrUser, Runner, RunnerPool, Trigger, TriggerHistory, TriggerPendingEvent } from "../api/cr";
import { Button, ChoiceFilter, Dialog, Field, HelpButton, MicrosoftSignInDialog, Select, choiceText, choicesOf, choiceHas, TextInput, type HelpTopic, reportMinor, PageError,
  FilterSummary, GroupBy, Pager, chipsOf, groupChoice, groupedRows, pageRows, useFolded, useListState, useRowsPerPage, type GroupChoice } from "../components";
import { RefreshButton, RowMenu, rowClick, when, bulkProblems } from "./ListParts";
import { csvCell } from "../components/csv";
import { ADVANCED_FIELDS, DOCUMENT_KINDS, KINDS, TRIGGER_GROUPS as GROUPS, type F } from "../shell/triggerKinds";
import { PageIntro } from "../shell/PageIntro";
import { HelpLinks } from "../shell/HelpLinks";
import { AfterReading, EMPTY_CONDITIONS, RuleBuilder, RuleTry } from "./MailAccounts";
import type { MailAccount, MailConditions } from "../api/cr";
import { PageTabs, PageTitle } from "../shell/PageFrame";

/**
 * Run > Triggers, event triggers (reviewed 31 Oct 2026): each trigger with its event, where it listens (a runner, or One CommandCenter,
 * so no runner waits), its health (listening, paused, error) with the last firing, and Check now for the
 * One CommandCenter ones. Create in sections: event, its settings, agent, runner and run-as. Refreshes every 30 seconds.
 * Laid out as the design plan's list pattern (applied 31 Oct 2026): a count with errors, chips, a ⋯ menu per row.
 * Review round 2 (31 Oct 2026): one line per trigger, the last problem and the last firing in columns of their own
 * (Check now is in the row's menu), and the agent with its icon.
 */
const kindName = (k: string) => KINDS[k]?.label ?? k;
const agentName = (p: string) => p.split("/").pop()!.replace(/\.flow\.json$/, "");
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const health = (t: Trigger) => t.status === "error" || t.last_error ? "error" : t.enabled ? "listening" : "paused";
const HEALTH: Record<string, string> = { listening: "Listening", paused: "Paused", error: "Error" };
function details(t: Trigger) {
  const c = (t.config ?? {}) as Record<string, string | number | boolean>;
  if (t.kind === "webhook") return "POST " + location.origin + "/api/hooks/" + t.id;
  if (t.folder) return t.folder + " / " + (t.pattern || "*") + (c.recursive ? " (with sub-folders)" : "");
  if (c.title) return "Title: " + c.title;
  if (t.kind === "key_pressed") return String(c.key) + (c.window || c.process ? " in " + [c.window, c.process].filter(Boolean).join(" / ") : " in any window");
  if (t.kind === "mouse_clicked") return c.button + " click in " + [c.window, c.process].filter(Boolean).join(" / ")
    + (c.element_name || c.element_type || c.automation_id ? " on " + [c.element_type, c.element_name, c.automation_id].filter(Boolean).join(" ") : "");
  if (c.process || c.service || c.hotkey) return String(c.process ?? c.service ?? c.hotkey);
  if (t.kind === "email") return c.username + " @ " + c.host + " / " + c.mail_folder + " every " + c.interval_seconds + " s";
  if (t.kind === "mail") return String(c.mail_account_name ?? c.mail_account) + (c.folder ? " / " + c.folder : "") + ": its rule (Mail rules) decides which emails";
  if (t.kind === "outlook") return (c.mailbox || c.ms_account || "the token's mailbox") + " / " + c.mail_folder + " every " + c.interval_seconds + " s";
  if (t.kind === "servicenow") return c.instance_url + " " + c.table + (c.query ? " where " + c.query : "") + " every " + c.interval_seconds + " s";
  if (t.kind === "http_poll") return String(c.url ?? "") + " every " + c.interval_seconds + " s";
  if (DOCUMENT_KINDS.includes(t.kind)) return (c.process ? "Process " + c.process : "Any process") + (c.doc_type ? ", " + c.doc_type : "");
  return "";
}

const HELP: HelpTopic = { title: "Triggers",
  about: "Start an agent when something happens: files, windows, processes, services, hotkeys, key presses and clicks on a runner; new e-mail, ServiceNow records and web data "
    + "checked by One CommandCenter; a webhook call; or a document event in Document Automation. The list refreshes every 30 seconds.",
  items: [
    { name: "Create trigger", text: "Pick the event and fill in its settings, then the agent (its live version runs) and the runner it runs on. Runner "
      + "events are watched on that runner. Needs permission to manage triggers." },
    { name: "Key presses and clicks", text: "Windows runners only. A key-press trigger listens for one named key or combination (such as F9 or "
      + "CTRL+ENTER), optionally only in one window; typed text is never recorded. A click trigger listens in one window, or on one element captured "
      + "in OneAgentStudio. Repeats within the debounce time are ignored." },
    { name: "Vault references", text: "Passwords and tokens are never typed into a trigger: give a vault reference such as mail/imap/password. The "
      + "trigger's owner must be a consumer of that vault folder." },
    { name: "Webhook", text: "After creating a webhook trigger you see its address and secret once. Call the address with POST and send the secret in the "
      + "X-OOA-Secret header." },
    { name: "Listens on and Health", text: "Show only triggers watched on a runner or by One CommandCenter, and only those listening, paused or with an "
      + "error." },
    { name: "Last problem", text: "The latest error the trigger met, for example a mailbox it could not open. Hover to read it in full; click it to open the trigger's History." },
    { name: "Times fired", text: "How often the trigger started its agent. Click it to open the trigger's History." },
    { name: "History", text: "Each time the trigger fired, newest first: whether the agent started, its run (click to open it), the run's status and "
      + "duration, or why it could not start. Kept for the days set in Settings (90 at first). The event's own data is not kept; the run keeps its inputs." },
    { name: "Open", text: "Shows the trigger's event and settings; you can change its name, owner and run-as person, pause it or delete it. "
      + "To change the event or its settings, create a new trigger and delete this one." },
    { name: "On Document Automation", text: "Document processed, needs review, review approved or rejected, delivery failed, review overdue: Document "
      + "Automation tells One CommandCenter at once. Leave Process empty for any process. The trigger's owner must be able to see the process's folder." },
    { name: "Check now", text: "For triggers One CommandCenter checks: looks for new mail, records or items straight away instead of waiting for the next "
      + "check." },
    { name: "Pause and Resume", text: "A paused trigger keeps its settings but does not start the agent until you resume it." },
    { name: "Filters and Group by", text: "The line above the list names each filter in use: × takes one off, Clear all shows every trigger again. "
      + "Group by puts the triggers under a heading per event, agent or health, with a count. The address keeps them, so a link opens the same list." },
  ] };

/** Group by, one line each (Phase 3.1). */
const GROUP_BY: GroupChoice<Trigger>[] = [
  { key: "kind", label: "Event", value: (t) => kindName(t.kind) },
  { key: "agent", label: "Agent", value: (t) => agentName(t.bot_path) },
  { key: "health", label: "Health", value: (t) => HEALTH[health(t)] },
];
/** Run review X5b: the columns, with the server's sort key where the list can be sorted by it. */
const TCOLS: [string, string, string][] = [["Status", "health", ""], ["Trigger", "name", ""], ["Event", "kind", ""], ["Listens on", "", "cc-wide-only"], ["Agent", "agent", ""],
  ["Details", "", "cc-fill"], ["Times fired", "count", "cc-num cc-wide-only"], ["Last fired", "fired", ""], ["Last problem", "", ""]];
const WHERE = [{ value: "runner", label: "A runner" }, { value: "server", label: "One CommandCenter" }];
/** Run review S23: a setting's name as its form calls it (the stored key when the form has none). */
const fieldLabel = (kind: string, key: string) => KINDS[kind]?.fields.find((fd) => fd[0] === key)?.[1].replace(/ \(optional\)$/, "") ?? key.replace(/_/g, " ");
const secretKey = (k: string) => /secret|password|token/i.test(k) && !k.endsWith("_ref");

export function Triggers({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<Trigger[] | null>(null);
  const [runners, setRunners] = useState<Runner[]>([]);
  const [error, setError] = useState<string | null>(null);
  // the list in the address (Phase 3.1): #/triggers?q=…&where=server&health=error&group=kind&page=2 (new=… still opens Create trigger)
  const filters = useListState({ page: "triggers", keys: ["q", "where", "health", "kind", "group", "sort", "page", "open"], text: ["q"] });
  const [selected, setSelected] = useState<string[]>([]);
  // run review X5b: what the server says about the whole list (null: an older server sent every trigger, filtered here)
  const [srv, setSrv] = useState<null | { total: number; all: number; listening: number; errors: number; kinds: string[] }>(null);
  const [bulk, setBulk] = useState<null | "owner" | "delete">(null);
  const f = filters.values;
  const setF = (patch: Record<string, string>) => filters.set(patch);
  const [size, setSize] = useRowsPerPage("triggers", 50);
  const group = groupChoice(GROUP_BY, f.group);
  const [folded, fold] = useFolded(f.group);
  // OneAgentStudio's command list opens #/triggers?new=<event>&bot=<agent>: Create trigger, for that agent and event
  // a click trigger from OneAgentStudio also brings the captured element's settings (window, process, element_name, ...)
  const [dialog, setDialog] = useState<null | { kind: "new"; event?: string; bot?: string; preset?: Record<string, string> } | { kind: "edit"; t: Trigger; tab?: EditTab } | { kind: "hook"; url: string; secret: string }>(() => {
    const q = new URLSearchParams(location.hash.split("?")[1] ?? "");
    const ev = q.get("new");
    if (!ev || !KINDS[ev]) return null;
    const preset: Record<string, string> = {};
    for (const fd of KINDS[ev].fields) { const v = q.get(fd[0]); if (v !== null && fd[4] !== "check") preset[fd[0]] = v; }
    return { kind: "new", event: ev, bot: q.get("bot") ?? undefined, preset };
  });
  // run review X7: #/triggers?open=<id> (a run's "Came from" link) opens that trigger once the list is read
  useEffect(() => {
    if (!f.open || !list) return;
    const id = f.open;
    setF({ open: "" });
    const t = list.find((x) => x.id === id);
    const gone = () => setError("That trigger is not in the list: it was deleted, or you may not see its folder.");
    if (t) setDialog({ kind: "edit", t });
    else if (srv) api.triggers().then((all) => { const x = all.find((y) => y.id === id); if (x) setDialog({ kind: "edit", t: x }); else gone(); }, (e) => setError(message(e)));
    else gone();
  }, [f.open, list]);   // eslint-disable-line react-hooks/exhaustive-deps
  const manage = user.permissions.includes("triggers.manage");

  // run review X5b: search, filters, sort and the page go to the server
  const params = { q: (f.q ?? "").trim(), where: f.where ?? "", health: f.health ?? "", kind: f.kind ?? "", group: f.group ?? "", sort: f.sort ?? "",
    offset: String((filters.page - 1) * size), limit: String(size) };
  const paramKey = JSON.stringify(params);
  const load = useCallback(async () => {
    try {
      const [r, d] = await Promise.all([api.triggersPage(JSON.parse(paramKey)), api.devices().catch(() => [])]);
      const t = r.triggers ?? [];
      setList(t); setRunners(d); setError(null);
      setSrv(typeof r.total === "number" ? { total: r.total, all: r.all ?? r.total, listening: r.listening ?? 0, errors: r.errors ?? 0, kinds: r.kinds ?? [] } : null);
      setSelected((x) => x.filter((id) => t.some((y) => y.id === id)));
    } catch (e) { setError(message(e)); }
  }, [api, paramKey]);
  useEffect(() => { if (!params.q) { load(); return; } const t = setTimeout(load, 250); return () => clearTimeout(t); }, [load]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { const t = setInterval(() => { if (!dialog && !bulk) load(); }, 30_000); return () => clearInterval(t); }, [load, dialog, bulk]);

  const runnerName = (id?: string | null) => id ? runners.find((r) => r.id === id)?.name ?? id : "";
  const shown = useMemo(() => {
    if (srv) return list ?? [];
    const text = (f.q ?? "").trim().toLowerCase();
    return (list ?? []).filter((t) => (!text || (t.name + " " + t.bot_path + " " + kindName(t.kind) + " " + details(t)).toLowerCase().includes(text))
      && (!f.where || t.evaluated_on === f.where) && choiceHas(f.health, health(t)) && choiceHas(f.kind, t.kind));
  }, [list, srv, f.q, f.where, f.health, f.kind]);
  const matching = srv ? srv.total : shown.length;
  const chosen = (list ?? []).filter((t) => selected.includes(t.id));
  const kinds = (srv ? srv.kinds : [...new Set((list ?? []).map((t) => t.kind))]).sort((a, b) => kindName(a).localeCompare(kindName(b))).map((k) => ({ value: k, label: kindName(k) }));
  // run review S24: one call for the selected triggers, a result for each
  const bulkAct = (action: "enable" | "disable" | "delete" | "owner", owner?: string) => api.bulkTriggers(chosen.map((t) => t.id), action, owner).then((r) => {
    const verb = { enable: "Resumed", disable: "Paused", delete: "Deleted", owner: "Gave" }[action];
    onNotice(verb + " " + r.changed + " of " + chosen.length + " trigger" + (chosen.length === 1 ? "" : "s") + (owner ? " to " + owner : "") + "." + bulkProblems(r.results));
    setSelected([]); setBulk(null); load();
  });
  const exportCsv = async () => {
    const rows = chosen.length ? chosen : srv ? await api.triggersPage({ ...params, offset: "0", limit: "1000" }).then((r) => r.triggers ?? [], (e) => { setError(message(e)); return [] as Trigger[]; }) : shown;
    const text = [["Trigger", "Status", "Event", "Listens on", "Agent", "Details", "Owner", "Run as", "Times fired", "Last fired", "Last problem"],
      ...rows.map((t) => [t.name, HEALTH[health(t)], kindName(t.kind), t.evaluated_on === "server" ? "One CommandCenter" : runnerName(t.device_id), t.bot_path, details(t),
        t.created_by ?? "", t.run_as ?? "", String(t.fire_count ?? 0), t.last_fired ? when(t.last_fired) : "", t.last_error ?? ""])].map((l) => l.map(csvCell).join(",")).join("\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    a.download = "triggers.csv";
    document.body.appendChild(a); a.click(); a.remove();
    onNotice("Exported " + rows.length + " trigger" + (rows.length === 1 ? "" : "s") + ".");
  };
  const page = srv ? shown : pageRows(shown, filters.page, size);
  const act = (fn: () => Promise<unknown>, done: string) => fn().then(() => { onNotice(done); load(); }, (e) => setError(message(e)));

  const chips = chipsOf(filters, [{ key: "q", label: "Search", text: (v) => v }, { key: "where", label: "Listens on", options: WHERE },
    { key: "health", label: "Health", options: Object.entries(HEALTH).map(([value, label]) => ({ value, label })) }, { key: "kind", label: "Event", options: kinds }]);
  const errors = srv ? srv.errors : (list ?? []).filter((t) => health(t) === "error").length;
  const listening = srv ? srv.listening : (list ?? []).filter((t) => health(t) === "listening").length;
  const allCount = srv ? srv.all : list?.length ?? 0;
  const checkNow = (t: Trigger) => api.pollTrigger(t.id).then((x) => {
    onNotice(x.busy ? t.name + " is being checked already; its new items start from that check." : x.error ? x.error + (x.kept ? " " + x.kept + " kept to try again (see Waiting to start)." : "")
      : "Checked " + t.name + ": " + (x.fired ?? 0) + " new.");
    load();
  }, (e) => setError(message(e)));
  const rowMenu = (t: Trigger) => [
    { key: "open", label: "Open", onSelect: () => setDialog({ kind: "edit", t }) },
    ...(manage && t.evaluated_on === "server" && t.enabled && !DOCUMENT_KINDS.includes(t.kind) ? [{ key: "check", label: "Check now", onSelect: () => { checkNow(t); } }] : []),
    ...(manage ? [{ key: "pause", label: t.enabled ? "Pause" : "Resume", onSelect: () => { act(() => api.pauseTrigger(t.id, t.enabled), (t.enabled ? "Paused " : "Resumed ") + t.name + "."); } }] : []),
  ];

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-trig-title">
      <header className="cc-list-head">
        <PageTitle id="cc-trig-title" name="Triggers" />
        <HelpButton topic={HELP} /><PageIntro k="page:triggers" />
        {list && <span className="cc-list-count">{allCount} trigger{allCount === 1 ? "" : "s"} · {listening} listening{errors ? " · " + errors + " with an error" : ""}</span>}
        <span className="ov-fill" />
        {manage && <Button kind="primary" onClick={() => setDialog({ kind: "new" })}>Create trigger</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search triggers" placeholder="Search triggers, agents, events" value={f.q ?? ""} onChange={(e) => setF({ q: e.target.value })} /></span>
          <span className={"cc-chip" + (f.where ? " is-on" : "")}><Select aria-label="Listens on" value={f.where ?? ""} onChange={(e) => setF({ where: e.target.value })}
            options={[{ value: "", label: "Listens on: Anywhere" }, ...WHERE.map((w) => ({ value: w.value, label: "Listens on: " + w.label }))]} /></span>
          <ChoiceFilter label="Health" value={choicesOf(f.health)} onChange={(v) => setF({ health: choiceText(v) })} options={Object.entries(HEALTH).map(([value, label]) => ({ value, label }))} />
          {kinds.length > 1 && <ChoiceFilter label="Event" value={choicesOf(f.kind)} onChange={(v) => setF({ kind: choiceText(v) })} options={kinds} />}
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Triggers list tools">
          <GroupBy choices={GROUP_BY} value={group?.key ?? ""} onChange={(g) => setF({ group: g })} />
          <Button kind="plain" onClick={exportCsv}>{chosen.length ? "Export selected" : "Export CSV"}</Button>
          <RefreshButton onClick={load} />
        </div>
      </div>
      <div className="cc-list-panel">
        <FilterSummary table="Triggers list" shown={matching} total={list ? allCount : null} noun={["trigger", "triggers"]} chips={chips} onClear={() => filters.reset(["group"])} />
        {chosen.length > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="Trigger actions">
          <strong>{chosen.length} selected</strong>
          {manage && <>
            {chosen.some((t) => t.enabled) && <Button kind="secondary" onClick={() => bulkAct("disable").catch((e) => setError(message(e)))}>Pause</Button>}
            {chosen.some((t) => !t.enabled) && <Button kind="secondary" onClick={() => bulkAct("enable").catch((e) => setError(message(e)))}>Resume</Button>}
            <Button kind="secondary" onClick={() => setBulk("owner")}>Change owner</Button>
            <Button kind="danger" onClick={() => setBulk("delete")}>Delete</Button>
          </>}
          <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button>
        </div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Triggers list">
            <thead><tr><th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={page.length > 0 && page.every((t) => selected.includes(t.id))}
              onChange={(e) => setSelected(e.target.checked ? page.map((t) => t.id) : [])} /></th>
              {TCOLS.map(([label, k, cls]) => { if (!k || !srv) return <th key={label} scope="col" className={cls || undefined}>{label}</th>;
                const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
                return <th key={label} scope="col" className={cls || undefined} aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
                  <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label.toLowerCase()}
                    onClick={() => setF({ sort: on && !desc ? "-" + k : on ? "" : k, page: "" })}>{label}</button></th>; })}
              <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {groupedRows({ rows: page, choice: group, folded, onFold: fold, span: 11, row: (t) => (
                <tr key={t.id} className={selected.includes(t.id) ? "is-selected" : ""} onClick={rowClick(() => setDialog({ kind: "edit", t }))}>
                  <td className="cc-check"><input type="checkbox" aria-label={"Select " + t.name} checked={selected.includes(t.id)}
                    onChange={(e) => setSelected(e.target.checked ? [...selected, t.id] : selected.filter((x) => x !== t.id))} /></td>
                  <td title={t.last_error ?? undefined}><span className={"cc-pill is-" + (health(t) === "listening" ? "active" : health(t) === "error" ? "failed" : "disabled")}><span className="cc-pill-dot" />{HEALTH[health(t)]}</span></td>
                  <td><strong>{t.name}</strong>{t.run_as && <span className="cc-none"> · runs as {t.run_as}</span>}</td>
                  <td>{kindName(t.kind)}</td>
                  <td className="cc-wide-only">{t.evaluated_on === "server" ? "One CommandCenter" : runnerName(t.device_id) + (t.windows_only ? " (Windows)" : "")}</td>
                  <td><span className="cc-aico" aria-hidden="true">A</span>{agentName(t.bot_path)}</td>
                  <td className="cc-clip cc-fill ui-mono" title={details(t)}>{details(t)}</td>
                  <td className="cc-num cc-wide-only"><button type="button" className="st-link" aria-label={"History of " + t.name + ": fired " + (t.fire_count ?? 0) + " times"}
                    onClick={() => setDialog({ kind: "edit", t, tab: "history" })}>{t.fire_count ?? 0}</button></td>
                  <td>{t.last_fired ? when(t.last_fired) : <span className="cc-none">Never</span>}</td>
                  <td>{t.last_error ? <button type="button" className="st-link cc-err cc-clip cc-trig-problem" title={t.last_error}
                    onClick={() => setDialog({ kind: "edit", t, tab: "history" })}>{t.last_error}</button> : <span className="cc-none">–</span>}</td>
                  <td className="cc-list-menu"><RowMenu label={"Actions for " + t.name} items={rowMenu(t)} /></td>
                </tr>
              ) })}
              {list && !shown.length && <tr className="is-static"><td colSpan={11} className="cc-none">{allCount ? "No triggers match." : "No triggers yet. Press Create trigger to start an agent when a file arrives, an e-mail comes in or another system calls."}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={11} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {list && <Pager total={matching} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} note="refreshes every 30 seconds" />}
      </div>
      {dialog?.kind === "new" && <NewTrigger api={api} runners={runners} event={dialog.event} agent={dialog.bot} preset={dialog.preset} onClose={() => setDialog(null)}
        onCreated={(t, hook) => { onNotice(t); load(); setDialog(hook ? { kind: "hook", ...hook } : null); }} />}
      {dialog?.kind === "edit" && <EditTrigger key={dialog.t.id} api={api} t={dialog.t} tab={dialog.tab} manage={manage} where={dialog.t.evaluated_on === "server" ? "One CommandCenter" : runnerName(dialog.t.device_id)}
        onClose={() => setDialog(null)} onSaved={(t) => { onNotice(t); setDialog(null); load(); }} />}
      {bulk === "owner" && <TriggerOwner count={chosen.length} onClose={() => setBulk(null)} onSave={(o) => bulkAct("owner", o)} />}
      {bulk === "delete" && (
        <Dialog open title="Delete triggers" width={440} onClose={() => setBulk(null)} footer={<>
          <Button kind="plain" onClick={() => setBulk(null)}>Cancel</Button>
          <Button kind="danger" onClick={() => bulkAct("delete").catch((e) => { setBulk(null); setError(message(e)); })}>Delete {chosen.length}</Button></>}>
          <p>Delete {chosen.map((t) => t.name).join(", ")}? Runs they started go on; events waiting to start are dropped.</p>
        </Dialog>
      )}
      {dialog?.kind === "hook" && (
        <Dialog open title="Webhook created" width={560} onClose={() => setDialog(null)} footer={<Button kind="primary" onClick={() => setDialog(null)}>Done</Button>}>
          <p>Call this address with POST. Send the secret in the X-OOA-Secret header. The secret is shown only now.</p>
          <code className="cc-key" aria-label="Webhook address">{location.origin + dialog.url}</code>
          <code className="cc-key" aria-label="Webhook secret">{dialog.secret}</code>
        </Dialog>
      )}
    </section>
  );
}

/** Run review S19: events watched on a runner (the "On the runner" group): they need that runner. */
const RUNNER_KINDS = new Set(GROUPS.find(([g]) => g === "On the runner")?.[1] ?? []);

/** Run review S21: the trigger's limits, as typed. */
type Limits = { max: string; dedupe: string; field: string; batch: string; from: string; to: string; tz: string };
const limitsOf = (t?: Trigger): Limits => ({ max: t?.max_running ? String(t.max_running) : "", dedupe: t?.dedupe_minutes ? String(t.dedupe_minutes) : "", field: t?.dedupe_field ?? "",
  batch: t?.batch_seconds ? String(t.batch_seconds) : "", from: t?.active_from ?? "", to: t?.active_to ?? "", tz: t?.time_zone ?? "" });
const limitsBody = (l: Limits) => ({ max_running: l.max ? Number(l.max) : 0, dedupe_minutes: l.dedupe ? Number(l.dedupe) : 0, dedupe_field: l.field.trim() || null,
  batch_seconds: l.batch ? Number(l.batch) : 0, active_from: l.from || null, active_to: l.to || null, time_zone: l.tz.trim() || null });

/** Run review S21: runs at once, duplicates, gathering events into one run, and the hours it starts runs in. */
function LimitFields({ l, disabled, onChange }: { l: Limits; disabled?: boolean; onChange: (x: Partial<Limits>) => void }) {
  return <div className="cc-grid4">
    <Field label="Runs at once (empty: no limit)">{(id) => <TextInput id={id} type="number" min={0} max={100} value={l.max} disabled={disabled} onChange={(e) => onChange({ max: e.target.value })} />}</Field>
    <Field label="Ignore the same event for (minutes)">{(id) => <TextInput id={id} type="number" min={0} max={10080} value={l.dedupe} disabled={disabled} onChange={(e) => onChange({ dedupe: e.target.value })} />}</Field>
    <Field label="Same event means the same">{(id) => <TextInput id={id} value={l.field} disabled={disabled || !l.dedupe} placeholder="Whole event, or a field as payload.id" onChange={(e) => onChange({ field: e.target.value })} />}</Field>
    <Field label="Gather events for one run (seconds)">{(id) => <TextInput id={id} type="number" min={0} max={3600} value={l.batch} disabled={disabled} onChange={(e) => onChange({ batch: e.target.value })} />}</Field>
    <Field label="Starts runs from">{(id) => <TextInput id={id} type="time" value={l.from} disabled={disabled} onChange={(e) => onChange({ from: e.target.value })} />}</Field>
    <Field label="Until">{(id) => <TextInput id={id} type="time" value={l.to} disabled={disabled} onChange={(e) => onChange({ to: e.target.value })} />}</Field>
    <Field label="Time zone of the hours">{(id) => <TextInput id={id} value={l.tz} disabled={disabled || !l.from} placeholder="UTC" onChange={(e) => onChange({ tz: e.target.value })} />}</Field>
  </div>;
}
const LIMITS_HINT = "Events held by the limits or the hours wait in Waiting to start and start when they may. Gathered events start one run; "
  + "the agent gets them all in its input events (and their number in event_count).";

/** Create trigger in sections: the event and its settings, then the agent, the runner and run-as. */
function NewTrigger({ api, runners, event, agent, preset, onClose, onCreated }: { api: CrApi; runners: Runner[]; event?: string; agent?: string; preset?: Record<string, string>; onClose: () => void;
  onCreated: (t: string, hook?: { url: string; secret: string }) => void }) {
  const [agents, setAgents] = useState<string[]>([]);
  const [kind, setKind] = useState(event ?? "file");
  const [name, setName] = useState("");
  const [bot, setBot] = useState(agent ?? "");
  const [device, setDevice] = useState(runners[0]?.id ?? "");
  const [pool, setPool] = useState("");
  const [pools, setPools] = useState<RunnerPool[]>([]);
  const [runAs, setRunAs] = useState("");
  const [limits, setLimits] = useState<Limits>(() => limitsOf());
  const [values, setValues] = useState<Record<string, string | boolean>>(preset ?? {});
  const [error, setError] = useState<string | null>(null);
  // DA-1: an Outlook trigger signs in with Microsoft; your own app or a token reference is advanced (or shown when the sign-in is not offered)
  const [ms, setMs] = useState<{ id: string; account: string } | null>(null);
  const [msReady, setMsReady] = useState<boolean | null>(null);
  const [signingIn, setSigningIn] = useState(false);
  const [advanced, setAdvanced] = useState(false);
  // MA-4: New email (any mail account): an account set up once, a folder, and this trigger's rule
  const [mailAccounts, setMailAccounts] = useState<MailAccount[] | null>(null);
  const [mailAccount, setMailAccount] = useState("");
  const [mailFolder, setMailFolder] = useState("");
  const [conditions, setConditions] = useState<MailConditions>(EMPTY_CONDITIONS);
  const [afterRead, setAfterRead] = useState("none");
  useEffect(() => {
    if (kind !== "mail" || mailAccounts) return;
    api.mailAccounts().then((d) => { const usable = d.accounts.filter((a) => a.can_use); setMailAccounts(usable); setMailAccount((cur) => cur || usable[0]?.id || ""); }, () => setMailAccounts([]));
  }, [api, kind, mailAccounts]);
  useEffect(() => { api.pools().then(setPools, (e) => reportMinor("the runner pools", e)); }, [api]);
  useEffect(() => { api.liveAgents().then((b) => { setAgents(b.map((x) => x.path)); setBot((o) => o || b[0]?.path || ""); }, (e) => reportMinor("the list of agents", e)); }, [api]);
  useEffect(() => { if (kind === "outlook" && msReady === null) api.triggerMsSignInReady().then(setMsReady, () => setMsReady(false)); }, [api, kind, msReady]);
  const hidden = ms || (msReady !== false && !advanced) ? ADVANCED_FIELDS[kind] ?? [] : [];
  const onRunner = RUNNER_KINDS.has(kind);   // run review S19: events watched on a runner need that runner
  const fields = KINDS[kind].fields.filter((fd) => !hidden.includes(fd[0]));
  const val = (fd: F) => values[fd[0]] ?? (fd[4] === "check" ? !!fd[5] : fd[3] ?? "");
  const create = async () => {
    const b: Record<string, unknown> = { name: name.trim() || "Trigger", bot_path: bot, device_id: device || null, pool_id: pool || null, kind, run_as: runAs.trim() || null, ...limitsBody(limits) };
    if (kind === "outlook" && ms) b.ms_signin = ms.id;
    if (kind === "mail") { b.mail_account = mailAccount; b.conditions = conditions; b.after_read = afterRead; if (mailFolder.trim()) b.folder = mailFolder.trim(); }
    for (const fd of fields) {
      const v = val(fd);
      if (fd[4] === "check") b[fd[0]] = !!v;
      else if (String(v).trim() !== "") b[fd[0]] = fd[4] === "number" ? Number(v) : String(v).trim();
    }
    try { const r = await api.createTrigger(b); onCreated("Created the trigger " + b.name + ".", r.secret && r.url ? { url: r.url, secret: r.secret } : undefined); } catch (e) { setError(message(e)); }
  };
  return (
    <Dialog open title="Create trigger" width={680} onClose={onClose} help={<HelpLinks k="dialog:trigger" label="Triggers" />} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={!bot || (!device && onRunner) || (kind === "mail" && !mailAccount)} onClick={create}>Create trigger</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <h3 className="cc-log-title">Event</h3>
      <Field label="Event">{(id) => <select id={id} className="ui-input ui-select" value={kind} onChange={(e) => { setKind(e.target.value); setValues({}); setMs(null); }}>
        {GROUPS.map(([g, ks]) => <optgroup key={g} label={g}>{ks.map((k) => <option key={k} value={k}>{kindName(k)}</option>)}</optgroup>)}</select>}</Field>
      <p className="st-muted">{KINDS[kind].help}</p>
      {kind === "outlook" && <div className="ui-ms-account" role="group" aria-label="Microsoft account">
        <b>Microsoft account</b>
        {ms ? <span className="ui-ms-account-row"><span className="cc-pill is-success">Signed in as {ms.account}</span>
            <button type="button" className="st-link" onClick={() => setMs(null)}>Sign out</button></span>
          : msReady === null ? <span className="st-muted">Checking…</span>
          : msReady ? <span className="ui-ms-account-row"><Button kind="primary" onClick={() => setSigningIn(true)}>Sign in with Microsoft</Button>
              <span className="st-muted">With the mailbox's account, or one that may read the shared mailbox. Your Microsoft 365 administrator approves One CommandCenter once.</span></span>
          : <span className="st-muted">Sign in with Microsoft is not set up on this server: an administrator adds the Microsoft app ID in Manage &gt; Settings &gt; E-mail, proxy and SIEM. Until then, give your own app or a token reference below.</span>}
        {!ms && msReady && <span><button type="button" className="st-link" aria-expanded={advanced} onClick={() => setAdvanced(!advanced)}>{advanced ? "Hide advanced settings" : "Show advanced settings"}</button>
          {!advanced && <span className="st-muted"> · your own Microsoft app, or a Graph token</span>}</span>}
      </div>}
      {kind === "mail" && <div className="mail-trigger" role="group" aria-label="Mail account and rule">
        <div className="cc-grid2">
          <Field label="Mail account">{(id) => <Select id={id} value={mailAccount} onChange={(e) => setMailAccount(e.target.value)}
            options={mailAccounts?.length ? mailAccounts.map((a) => ({ value: a.id, label: a.name + " · " + a.address })) : [{ value: "", label: mailAccounts ? "No mail account you may use yet" : "Loading…" }]} />}</Field>
          <Field label="Folder (optional)">{(id) => <TextInput id={id} value={mailFolder} placeholder="Inbox" onChange={(e) => setMailFolder(e.target.value)} />}</Field>
        </div>
        <RuleBuilder value={conditions} onChange={setConditions} />
        <AfterReading value={afterRead} onChange={setAfterRead} canWrite={!!mailAccounts?.find((a) => a.id === mailAccount)?.can_write} />
        <RuleTry disabled={!mailAccount} tryRule={() => api.tryMailRule(mailAccount, { conditions, folder: mailFolder.trim() || undefined })} />
      </div>}
      {signingIn && <MicrosoftSignInDialog start={() => api.triggerMsSignInStart()} poll={(id) => api.triggerMsSignInPoll(id)} onClose={() => setSigningIn(false)}
        onDone={(id, account) => { setSigningIn(false); setMs({ id, account }); }} />}
      <div className="cc-grid2">{fields.map((fd) => fd[4] === "check"
        ? <label key={fd[0]} className="st-check-line"><input type="checkbox" checked={!!val(fd)} onChange={(e) => setValues({ ...values, [fd[0]]: e.target.checked })} /> {fd[1]}</label>
        : <Field key={fd[0]} label={fd[1]}>{(id) => <TextInput id={id} type={fd[4] === "number" ? "number" : "text"} placeholder={fd[2]} value={String(val(fd))} onChange={(e) => setValues({ ...values, [fd[0]]: e.target.value })} />}</Field>)}</div>
      <h3 className="cc-log-title">What runs</h3>
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={name} placeholder="New invoices" onChange={(e) => setName(e.target.value)} />}</Field>
        <Field label="Agent (its live version)">{(id) => <Select id={id} value={bot} onChange={(e) => setBot(e.target.value)} options={agents.length ? agents.map((a) => ({ value: a, label: agentName(a) })) : [{ value: "", label: "No agent is live yet" }]} />}</Field>
        <Field label={onRunner ? "Runner (the event is watched here; the agent runs here)" : "Runner (the agent runs here)"}>{(id) => <Select id={id} value={device} onChange={(e) => setDevice(e.target.value)}
          options={[...(onRunner ? [] : [{ value: "", label: pool ? "None: a runner of the pool" : "The run-as person's default runner" }]),
            ...(runners.length ? runners.map((r) => ({ value: r.id, label: r.name + " (" + r.status + ")" })) : [{ value: "", label: "No runners" }])]} />}</Field>
        <Field label={device ? "Pool when the runner is off or disabled" : "Runner pool"}>{(id) => <Select id={id} value={pool} onChange={(e) => setPool(e.target.value)}
          options={[{ value: "", label: "None" }, ...pools.map((p) => ({ value: p.id, label: p.name }))]} />}</Field>
        <Field label="Run as (empty: you, the owner)">{(id) => <TextInput id={id} value={runAs} placeholder="User name; needs that person's grant" onChange={(e) => setRunAs(e.target.value)} />}</Field>
      </div>
      <h3 className="cc-log-title">Limits</h3>
      <LimitFields l={limits} onChange={(x) => setLimits((o) => ({ ...o, ...x }))} />
      <p className="st-muted">{LIMITS_HINT}</p>
      <p className="st-muted">Passwords and tokens are never typed here: give vault references such as mail/imap/password. The trigger's owner must be a consumer of that vault folder.</p>
    </Dialog>
  );
}

type EditTab = "details" | "history" | "waiting";

/**
 * A trigger in two tabs: Details (its event and settings shown, and what can change in place: name, owner, run-as;
 * pause and delete) and History (Phase 3.9: each time it fired).
 */
function EditTrigger({ api, t, tab: firstTab, manage, where, onClose, onSaved }: { api: CrApi; t: Trigger; tab?: EditTab; manage: boolean; where: string; onClose: () => void;
  onSaved: (t: string) => void }) {
  const [tab, setTab] = useState<EditTab>(firstTab ?? "details");
  const [v, setV] = useState({ name: t.name, owner: t.created_by ?? "", runAs: t.run_as ?? "", device: t.device_id ?? "", pool: t.pool_id ?? "" });
  const [limits, setLimits] = useState<Limits>(() => limitsOf(t));
  const [pools, setPools] = useState<RunnerPool[]>([]);
  const [runners, setRunners] = useState<Runner[]>([]);
  const [secret, setSecret] = useState<{ secret: string; old_until?: string } | null>(null);
  const [overlap, setOverlap] = useState("24");
  useEffect(() => { if (!manage) return; api.pools().then(setPools, () => setPools([])); api.devices().then(setRunners, () => setRunners([])); }, [api, manage]);
  const [error, setError] = useState<string | null>(null);
  const [confirm, setConfirm] = useState(false);
  const onRunner = t.evaluated_on === "runner";
  // run review S23: the event's settings changed in place (not a New email trigger: its rule lives with the mail account)
  const [changeSettings, setChangeSettings] = useState(false);
  const fields = KINDS[t.kind]?.fields ?? [];
  const start = useMemo(() => {
    const c = (t.config ?? {}) as Record<string, unknown>, o: Record<string, string | boolean> = {};
    for (const fd of fields) {
      const raw = fd[0] === "folder" ? t.folder : fd[0] === "pattern" ? t.pattern : c[fd[0]];
      o[fd[0]] = fd[4] === "check" ? raw === true || raw === "true" : secretKey(fd[0]) ? "" : raw == null ? "" : String(raw);
    }
    return o;
  }, [t]);   // eslint-disable-line react-hooks/exhaustive-deps
  const [settings, setSettings] = useState<Record<string, string | boolean>>(start);
  const save = () => {
    const b: Record<string, unknown> = { name: v.name.trim(), run_as: v.runAs.trim() || null, ...limitsBody(limits) };
    if (changeSettings) {
      const config: Record<string, unknown> = {};
      for (const fd of fields) {
        const x = settings[fd[0]];
        if (x === start[fd[0]]) continue;   // only what was changed; a secret left empty is kept
        config[fd[0]] = fd[4] === "check" ? !!x : fd[4] === "number" && String(x).trim() !== "" ? Number(x) : String(x).trim();
      }
      if (Object.keys(config).length) b.config = config;
    }
    if (v.device !== (t.device_id ?? "") || v.pool !== (t.pool_id ?? "")) { b.device_id = v.device || null; b.pool_id = v.pool || null; }
    if (v.owner.trim() && v.owner.trim() !== t.created_by) b.owner = v.owner.trim();
    api.updateTrigger(t.id, b).then(() => onSaved("Saved " + v.name.trim() + "."), (e) => setError(message(e)));
  };
  const c = Object.entries(t.config ?? {}).filter(([k]) => !/secret|password|token/i.test(k) || k.endsWith("_ref"));
  return (
    <Dialog open title={"Trigger " + t.name} width={720} onClose={onClose} help={<HelpLinks k="dialog:trigger" label="Triggers" />} footer={manage ? <>
      <Button kind="danger" onClick={() => setConfirm(true)}>Delete</Button>
      <Button kind="secondary" onClick={() => api.pauseTrigger(t.id, t.enabled).then(() => onSaved((t.enabled ? "Paused " : "Resumed ") + t.name + "."), (e) => setError(message(e)))}>{t.enabled ? "Pause" : "Resume"}</Button>
      <span className="st-bar-fill" />{tab === "details" && <Button kind="primary" onClick={save}>Save changes</Button>}</> : null}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {confirm && <div className="st-alert" role="alert"><span>Delete the trigger {t.name}?</span>
        <Button kind="danger" onClick={() => api.deleteTrigger(t.id).then(() => onSaved("Deleted " + t.name + "."), (e) => setError(message(e)))}>Delete</Button>
        <Button kind="plain" onClick={() => setConfirm(false)}>Cancel</Button></div>}
      <div className="ov-tabs cc-list-tabs cc-run-tabs" role="tablist" aria-label="About this trigger">
        {([["details", "Details"], ["history", "History"], ["waiting", "Waiting to start" + ((t.pending ?? 0) + (t.set_aside ?? 0) ? " (" + ((t.pending ?? 0) + (t.set_aside ?? 0)) + ")" : "")]] as const).map(([k, l]) =>
          <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{l}</button>)}
      </div>
      {tab === "history" && <History api={api} id={t.id} />}
      {tab === "waiting" && <Waiting api={api} id={t.id} manage={manage} />}
      {tab === "details" && <>
      <dl className="cc-facts">
        <dt>Event</dt><dd>{kindName(t.kind)}</dd>
        <dt>Listens on</dt><dd>{where}</dd>
        <dt>Agent</dt><dd>{t.bot_path}</dd>
        <dt>Health</dt><dd>{HEALTH[health(t)]}{t.last_error ? ": " + t.last_error : ""}</dd>
        <dt>Fired</dt><dd>{t.fire_count ?? 0} times{t.last_fired ? ", last " + when(t.last_fired) : ""}</dd>
        {t.folder && <><dt>Folder</dt><dd className="ui-mono">{t.folder} / {t.pattern || "*"}</dd></>}
        {c.map(([k, val]) => [<dt key={k + "t"}>{fieldLabel(t.kind, k)}</dt>, <dd key={k + "d"} className="ui-mono">{typeof val === "boolean" ? (val ? "Yes" : "No") : String(val)}</dd>])}
      </dl>
      {manage && t.kind !== "mail" && fields.length > 0 && <label className="cc-switch"><input type="checkbox" role="switch" aria-label="Change the event's settings" checked={changeSettings} onChange={(e) => setChangeSettings(e.target.checked)} />
        <span className="cc-switch-track" aria-hidden="true" />Change the event's settings</label>}
      {changeSettings && <div className="cc-grid2" role="group" aria-label="The event's settings">{fields.map((fd) => fd[4] === "check"
        ? <label key={fd[0]} className="st-check-line"><input type="checkbox" checked={!!settings[fd[0]]} onChange={(e) => setSettings({ ...settings, [fd[0]]: e.target.checked })} /> {fd[1]}</label>
        : <Field key={fd[0]} label={fd[1]}>{(id) => <TextInput id={id} type={fd[4] === "number" ? "number" : "text"} placeholder={secretKey(fd[0]) ? "Unchanged" : fd[2]} value={String(settings[fd[0]] ?? "")}
            onChange={(e) => setSettings({ ...settings, [fd[0]]: e.target.value })} />}</Field>)}</div>}
      {t.kind === "mail" && <p className="st-muted">A New email trigger's rule is changed in Mail accounts, under the account's rules. To change the event, create a new trigger and delete this one.</p>}
      {t.kind !== "mail" && <p className="st-muted">To change the event itself, create a new trigger and delete this one.</p>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} disabled={!manage} onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
        <Field label="Owner (it fires with the owner's permissions)">{(id) => <TextInput id={id} value={v.owner} disabled={!manage} onChange={(e) => setV({ ...v, owner: e.target.value })} />}</Field>
        <Field label="Run as (empty: the owner)">{(id) => <TextInput id={id} value={v.runAs} disabled={!manage} onChange={(e) => setV({ ...v, runAs: e.target.value })} />}</Field>
        {manage && <Field label="Runner">{(id) => <Select id={id} value={v.device} onChange={(e) => setV({ ...v, device: e.target.value })}
          options={[...(onRunner ? [] : [{ value: "", label: v.pool ? "None: a runner of the pool" : "The run-as person's default runner" }]),
            ...runners.map((r) => ({ value: r.id, label: r.name + " (" + r.status + ")" })), ...(v.device && !runners.some((r) => r.id === v.device) ? [{ value: v.device, label: v.device }] : [])]} />}</Field>}
        {manage && <Field label={v.device ? "Pool when the runner is off or disabled" : "Runner pool"}>{(id) => <Select id={id} value={v.pool} onChange={(e) => setV({ ...v, pool: e.target.value })}
          options={[{ value: "", label: "None" }, ...pools.map((p) => ({ value: p.id, label: p.name })), ...(v.pool && !pools.some((p) => p.id === v.pool) ? [{ value: v.pool, label: v.pool }] : [])]} />}</Field>}
      </div>
      <h3 className="cc-log-title">Limits</h3>
      <LimitFields l={limits} disabled={!manage} onChange={(x) => setLimits((o) => ({ ...o, ...x }))} />
      <p className="st-muted">{LIMITS_HINT}</p>
      {t.kind === "webhook" && manage && <>
        <h3 className="cc-log-title">Webhook secret</h3>
        {secret ? <div role="status">
            <p>The new secret, shown only now{secret.old_until ? "; the old secret works until " + when(secret.old_until) : "; the old secret no longer works"}.</p>
            <code className="cc-key" aria-label="New webhook secret">{secret.secret}</code></div>
          : <div className="cc-inline">
            <Select aria-label="The old secret keeps working" value={overlap} onChange={(e) => setOverlap(e.target.value)}
              options={[{ value: "0", label: "The old secret stops at once" }, { value: "1", label: "The old secret works 1 more hour" }, { value: "24", label: "The old secret works 24 more hours" }, { value: "168", label: "The old secret works 7 more days" }]} />
            <Button kind="secondary" onClick={() => { if (confirm_("Replace the secret of " + t.name + "? Senders need the new secret" + (overlap === "0" ? " at once." : "."))) api.replaceTriggerSecret(t.id, Number(overlap)).then(setSecret, (e) => setError(message(e))); }}>Replace secret</Button>
            {t.old_secret_until && <span className="st-muted">The previous secret works until {when(t.old_secret_until)}.</span>}
          </div>}
      </>}
      </>}
    </Dialog>
  );
}

const WAIT_STATUS: Record<string, string> = { retry: "Tries again", dead: "Set aside", held: "Held by a limit or the hours", batch: "Gathered for one run", batching: "Starting" };
const confirm_ = (text: string) => window.confirm(text);

/**
 * Run review S15: the events the trigger saw whose agent could not start. Each is tried again after 1, 5, 15 and 60
 * minutes, then set aside until someone tries it again or discards it. The event itself is kept encrypted and not shown.
 */
export function Waiting({ api, id, manage }: { api: CrApi; id: string; manage: boolean }) {
  const [rows, setRows] = useState<TriggerPendingEvent[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const read = useCallback(() => api.triggerPending(id).then((r) => { setRows(r); setError(null); }, (e) => setError(message(e))), [api, id]);
  useEffect(() => { read(); }, [read]);
  const act = (e: TriggerPendingEvent, action: "retry" | "discard") => api.actOnTriggerPending(id, e.id, action)
    .then((r) => { setNote(action === "discard" ? "Discarded the event." : r.started ? "The agent started." : "The agent still could not start; the event waits for its next try."); read(); }, (x) => setError(message(x)));
  return <div role="tabpanel" aria-label="Waiting to start">
    {error && <p className="st-alert" role="alert">{error}</p>}
    {note && <p className="st-muted" role="status">{note}</p>}
    <p className="st-muted">Events the trigger saw whose agent could not start. Each is tried again after 1, 5, 15 and 60 minutes, then set aside until you try it again or discard it.</p>
    <div className="cc-list-panel"><div className="cc-list-scroll">
      <table className="cc-list-table" aria-label="Events waiting to start">
        <thead><tr><th scope="col">Seen</th><th scope="col">State</th><th scope="col">Tries</th><th scope="col">Next try</th><th scope="col">Problem</th>{manage && <th scope="col"><span className="st-sr">Actions</span></th>}</tr></thead>
        <tbody>
          {rows?.map((e) => <tr key={e.id} className="is-static">
            <td>{when(e.created)}</td>
            <td><span className={"cc-pill is-" + (e.status === "dead" ? "failed" : "pending")}><span className="cc-pill-dot" />{WAIT_STATUS[e.status] ?? e.status}</span></td>
            <td className="cc-num">{e.attempts}</td>
            <td>{e.status === "retry" && e.next_try ? when(e.next_try) : <span className="cc-none">–</span>}</td>
            <td>{e.last_error ? <span className="cc-err cc-clip cc-trig-problem" title={e.last_error}>{e.last_error}</span> : <span className="cc-none">–</span>}</td>
            {manage && <td><span className="cc-inline"><Button kind="plain" onClick={() => act(e, "retry")}>Try now</Button>
              <Button kind="plain" onClick={() => { if (confirm("Discard this event? Its agent will not run for it.")) act(e, "discard"); }}>Discard</Button></span></td>}
          </tr>)}
          {rows && !rows.length && <tr className="is-static"><td colSpan={manage ? 6 : 5} className="cc-none">Nothing is waiting: every event started its agent.</td></tr>}
          {!rows && !error && <tr className="is-static"><td colSpan={manage ? 6 : 5} className="cc-none" role="status">Loading…</td></tr>}
        </tbody>
      </table>
    </div></div>
  </div>;
}

const HISTORY_PAGE = 50;
const RUN_STATUS: Record<string, string> = { queued: "Queued", running: "Running", success: "Completed", failed: "Failed", stopped: "Stopped", suspended: "Suspended" };
const OUTCOME_NAME: Record<string, string> = { started: "Started", failed: "Failed", held: "Held", duplicate: "Duplicate, ignored" };
const RUN_PILL: Record<string, string> = { queued: "pending", running: "active", success: "success", failed: "failed", stopped: "stopped", suspended: "pending" };
function duration(ms?: number | null) {
  if (ms == null) return "";
  const s = Math.round(ms / 1000);
  return s < 60 ? s + " s" : s < 3600 ? Math.floor(s / 60) + " min " + (s % 60) + " s" : Math.floor(s / 3600) + " h " + Math.floor((s % 3600) / 60) + " min";
}

/** A trigger's history (Phase 3.9): each time it fired, newest first, with its run or why it could not start. */
function History({ api, id }: { api: CrApi; id: string }) {
  const [outcome, setOutcome] = useState("");
  const [offset, setOffset] = useState(0);
  const [data, setData] = useState<TriggerHistory | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    const p: Record<string, string> = { limit: String(HISTORY_PAGE), offset: String(offset) };
    if (outcome) p.outcome = outcome;
    api.triggerHistory(id, p).then((d) => { setData(d); setError(null); }, (e) => setError(message(e)));
  }, [api, id, outcome, offset]);
  return <div role="tabpanel" aria-label="History">
    {error && <p className="st-alert" role="alert">{error}</p>}
    <div className="cc-list-tools cc-pane-tools">
      <div className="cc-list-filters" role="group" aria-label="History filters">
        <span className={"cc-chip" + (outcome ? " is-on" : "")}><Select aria-label="Outcome" value={outcome} onChange={(e) => { setOutcome(e.target.value); setOffset(0); }}
          options={[{ value: "", label: "Outcome: Any" }, { value: "started", label: "Outcome: Started" }, { value: "failed", label: "Outcome: Failed" },
            { value: "held", label: "Outcome: Held" }, { value: "duplicate", label: "Outcome: Duplicate" }]} /></span>
      </div>
      {data && <span className="cc-list-count">Started {data.started} · Failed {data.failed} {data.days ? "in the last " + data.days + " days" : "in all"}</span>}
    </div>
    <div className="cc-list-panel">
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Trigger history">
          <thead><tr><th scope="col">Time</th><th scope="col">Outcome</th><th scope="col">Run</th><th scope="col">Run status</th><th scope="col">Duration</th><th scope="col">Problem</th></tr></thead>
          <tbody>
            {data?.firings.map((r) => <tr key={r.id} className="is-static">
              <td>{when(r.fired)}</td>
              <td><span className={"cc-pill is-" + (r.outcome === "started" ? "success" : r.outcome === "failed" ? "failed" : "pending")}><span className="cc-pill-dot" />{OUTCOME_NAME[r.outcome] ?? r.outcome}</span></td>
              <td>{r.run_id ? <a className="st-link ui-mono" href={"#/activity?run=" + encodeURIComponent(r.run_id)}>{r.run_id}</a> : <span className="cc-none">–</span>}</td>
              <td>{r.run_status ? <span className={"cc-pill is-" + (RUN_PILL[r.run_status] ?? "pending")}><span className="cc-pill-dot" />{RUN_STATUS[r.run_status] ?? r.run_status}</span>
                : <span className="cc-none">{r.run_id ? "Removed" : "–"}</span>}</td>
              <td>{duration(r.duration_ms)}</td>
              <td>{r.detail ? <span className="cc-err cc-clip cc-trig-problem" title={r.detail}>{r.detail}</span> : <span className="cc-none">–</span>}</td>
            </tr>)}
            {data && !data.firings.length && <tr className="is-static"><td colSpan={6} className="cc-none">{outcome ? "No firings match." : "The trigger has not fired yet."}</td></tr>}
            {!data && !error && <tr className="is-static"><td colSpan={6} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
      {data && <Pager total={data.total} page={Math.floor(offset / HISTORY_PAGE) + 1} size={HISTORY_PAGE} onPage={(n) => setOffset((n - 1) * HISTORY_PAGE)} />}
    </div>
  </div>;
}

/** Run review S24: the selected triggers given to another owner; their runs then use that person's permissions. */
function TriggerOwner({ count, onClose, onSave }: { count: number; onClose: () => void; onSave: (owner: string) => Promise<void> }) {
  const [owner, setOwner] = useState("");
  const [error, setError] = useState<string | null>(null);
  return (
    <Dialog open title="Change owner" width={420} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!owner.trim()} onClick={() => onSave(owner.trim()).catch((e) => setError(message(e)))}>Change owner</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <Field label={"New owner (user name) for " + count + " trigger" + (count === 1 ? "" : "s")}>{(id) => <TextInput id={id} value={owner} onChange={(e) => setOwner(e.target.value)} />}</Field>
      <p className="st-muted">Triggers fire with the owner's permissions and vault access.</p>
    </Dialog>
  );
}
