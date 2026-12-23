import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, CrUser, LicenseInfo, LicenseUsage, Runner, SeatPerson } from "../api/cr";
import { Button, HelpButton, Pager, Select, TextArea, TextInput, type HelpTopic, PageError, useListState, useRowsPerPage } from "../components";
import { RefreshButton } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { csvCell } from "../components/csv";
import { listDay } from "../components/time";

/**
 * Manage > Licenses (reviewed 31 Oct 2026): tabs Overview (the license, its state and expiry, seats used of purchased with
 * an alert from 80 %, installing a license file offline), Allocation (seats to people and runners: device
 * licenses and user and robot licenses) and Usage (90 days, and idle seats to take back).
 * Laid out as the design plan's list pattern and Overview panels (applied 31 Oct 2026): the license state in the title
 * row, seats in a panel beside the license's facts, compact tables.
 * Review round 2 (1 Nov 2026): what each license type allows on hover (so Seats fits beside the license at 1366 px),
 * taking a seat back asks first, and installing over an installed license asks first.
 * Manage review PL6 (22 Dec 2026): Allocation's people are searched, filtered, sorted and paged by the server (it read at
 * most 1000 people and left out disabled holders); disabled people and seats under names no longer here show with a tag,
 * and seats are given or taken back for the people ticked, each reported.
 */
type Tab = "overview" | "allocation" | "usage";
const TYPES: [string, string, "user" | "device", string][] = [
  ["developer", "Developer", "user", "Checks in agents"],
  ["citizen_developer", "Citizen Developer", "user", "Checks in simpler agents"],
  ["attended_runner", "Attended Runner", "user", "Runs agents on their own runner"],
  ["unattended_runner", "Unattended Runner", "device", "A runner that takes scheduled, triggered, API and queue work"],
  ["nonproduction_runner", "Non-production Runner", "device", "A runner for development and test: runs started by hand or from Studio"],
];
/** Features a license can leave out (G45), in words. */
const FEATURE_NAMES: Record<string, string> = { workflows: "Workflows", ai_agents: "AI agents", event_subscriptions: "Event subscriptions", git_sync: "Git sync",
  insights_business: "Business insights", sso: "Single sign-on" };
/** What a holder can no longer do once a seat of the type is taken back. */
const LOSES: Record<string, string> = { developer: "They can no longer check in agents", citizen_developer: "They can no longer check in simpler agents",
  attended_runner: "They can no longer run agents on their own runner", unattended_runner: "It no longer takes scheduled, triggered, API and queue work",
  nonproduction_runner: "It no longer takes development and test runs" };
const STATE: Record<string, [string, string]> = { unlicensed: ["No license installed", "pending"], evaluation: ["Evaluation", "pending"], evaluation_ended: ["Evaluation ended", "failed"],
  active: ["Active", "success"], expiring: ["Expiring soon", "pending"], grace: ["Expired: grace period", "failed"], expired: ["Expired", "failed"], database_required: ["Needs SQL Server", "failed"] };
const typeName = (t: string) => TYPES.find(([k]) => k === t)?.[1] ?? t;
const when = listDay;
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

const HELP: HelpTopic = { title: "Licenses", about: "The license of this One CommandCenter and who holds which seat. "
  + "Its state and end date show beside the title.",
  items: [
    { name: "Overview", text: "The seats in use of those purchased, the license's facts, and installing a license file. "
      + "A warning shows when a license type is 80% used or the license ends within 30 days." },
    { name: "Allocation", text: "Give seats to people (Developer, Citizen Developer, Attended Runner) and to runners (Unattended Runner) with the tick boxes. "
      + "Giving a seat is one click; taking one back asks first. It needs the Manage users and roles permission." },
    { name: "Usage", text: "Seats in use each day over the last 90 days, and each holder's last activity, so idle seats can be taken back." },
    { name: "Search people and runners", text: "On Allocation: finds a person by user name or display name, or a runner by name or computer name." },
    { name: "Seat and Status filters", text: "On Allocation: show people with a seat of one type, with any seat or with none, and enabled, disabled or "
      + "no longer here (a seat still held under a user name that was deleted or renamed). Disabled holders still take a seat." },
    { name: "Give seat / Take back", text: "On Allocation: tick people, choose the license type and press Give seat or Take back…; each person's result "
      + "is listed. Giving stops at the seats left." },
    { name: "No seats left", text: "When every seat of a type is in use, the empty tick boxes are greyed out. Take back an idle seat or extend the license." },
    { name: "Install id", text: "The id of this One CommandCenter. Send it with a license request; a license issued for it works only here." },
  ] };
const HELP_SEATS: HelpTopic = { title: "Seats", about: "How many seats of each license type are in use, purchased and free. "
  + "Point at a type to see what it allows.",
  items: [
    { name: "Developer", text: "A person who checks in agents." },
    { name: "Citizen Developer", text: "A person who checks in simpler agents." },
    { name: "Attended Runner", text: "A person who runs agents on their own runner." },
    { name: "Unattended Runner", text: "A runner that takes scheduled, triggered, API and queue work." },
    { name: "Idle", text: "Seats whose holder has not signed in (a runner: not been online) and started no runs for 30 days. "
      + "Take them back on the Usage tab." },
  ] };
const HELP_INSTALL: HelpTopic = { title: "Install a license", about: "Install the license file you received, without needing an internet connection. "
  + "It needs the Change settings permission.",
  items: [
    { name: "License file", text: "Choose the file from your computer; its text fills the box below." },
    { name: "Or paste the license file text here", text: "Paste the text of the license file instead of choosing it." },
    { name: "Install license", text: "Checks and installs the license. When a license is already installed, it asks first, as the new one replaces it." },
  ] };
const HELP_USAGE: HelpTopic = { title: "Seat use", about: "Seats in use over the last 90 days and who holds each one.",
  items: [
    { name: "Last 90 days", text: "A small chart of the seats of each type in use each day." },
    { name: "Idle seats only", text: "Shows only holders who have not signed in (or runners not online) and started no runs for 30 days." },
    { name: "Take back…", text: "Frees an idle seat for someone else; it asks first. It needs the Manage users and roles permission." },
    { name: "Export CSV", text: "Saves the seat holders shown, with their last activity and runs, as a CSV file." },
  ] };

export function Licenses({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [tab, setTab] = useState<Tab>("overview");
  const [lic, setLic] = useState<LicenseInfo | null>(null);
  const [held, setHeld] = useState<Set<string>>(new Set());
  const [usage, setUsage] = useState<LicenseUsage | null>(null);
  const [rev, setRev] = useState(0);   // the people list reads again after each change
  const [runners, setRunners] = useState<Runner[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [takeBack, setTakeBack] = useState<{ type: string; principal: string; name: string } | null>(null);   // asked first
  const canAssign = user.permissions.includes("users.manage");
  const canInstall = user.permissions.includes("settings.manage");

  const load = useCallback(async () => {
    try {
      const [l, a, u, d] = await Promise.all([api.license(), api.licenseAssignments(), api.licenseUsage(90).catch(() => null), api.devices().catch(() => [])]);
      setLic(l); setHeld(new Set(a.map((x) => x.principal_type + "|" + x.principal + "|" + x.license_type))); setUsage(u); setRunners(d); setError(null); setRev((n) => n + 1);
    } catch (e) { setError(message(e)); }
  }, [api]);
  useEffect(() => { load(); }, [load]);

  const assign = (type: string, principal: string, on: boolean) => api.assignSeat(type, principal, on)
    .then(() => { onNotice((on ? "Gave a " : "Took back the ") + typeName(type) + " seat " + (on ? "to " : "from ") + principal + "."); load(); }, (e) => { setError(message(e)); load(); });
  /** Giving a seat is one click; taking one back asks first. */
  const change = (type: string, principal: string, on: boolean, name = principal) => on ? assign(type, principal, true) : setTakeBack({ type, principal, name });
  const askBar = takeBack && <div className="cc-list-bulk" role="alert">
    <span>Take back the {typeName(takeBack.type)} seat from {takeBack.name}? {LOSES[takeBack.type] ?? "The seat goes back to the free seats"} until {takeBack.type === "unattended_runner" ? "it gets" : "they get"} one again.</span>
    <Button kind="danger" onClick={() => { const t = takeBack; setTakeBack(null); assign(t.type, t.principal, false); }}>Take back</Button>
    <Button kind="plain" onClick={() => setTakeBack(null)}>Cancel</Button></div>;
  const seats = lic?.seats ?? {};
  const metered = Object.values(seats).some((s) => s && s.total > 0);   // a bar of seats used only where a number was bought
  const [stateText, stateCls] = STATE[lic?.state ?? ""] ?? [lic?.state ?? "", ""];
  const nearlyFull = TYPES.filter(([t]) => seats[t] && seats[t].total > 0 && seats[t].used / seats[t].total >= 0.8);

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-lic-title">
      <header className="cc-list-head">
        <PageTitle id="cc-lic-title" name="Licenses" />
        <HelpButton topic={HELP} /><PageIntro k="page:licenses" />
        {lic && <span className={"cc-pill is-" + stateCls}><span className="cc-pill-dot" />{stateText}</span>}
        {lic?.expires && <span className="cc-list-count">Valid until {lic.expires}{lic.days_left !== undefined && lic.days_left >= 0 ? " · " + lic.days_left + " days left" : ""}</span>}
        <span className="ov-fill" />
        <RefreshButton onClick={load} />
      </header><PageTabs />
      <div className="ov-tabs cc-list-tabs" role="tablist" aria-label="Licenses">
        {([["overview", "Overview"], ["allocation", "Allocation"], ["usage", "Usage"]] as const).map(([t, l]) =>
          <button key={t} type="button" role="tab" className="ov-tab" aria-selected={tab === t} onClick={() => setTab(t)}>{l}</button>)}
      </div>
      {error && <PageError text={error} />}
      {askBar}
      {!lic && !error && <p className="cc-none" role="status">Loading…</p>}

      {lic && tab === "overview" && <>
        {lic.problem && <p className="st-alert" role="alert">{lic.problem}</p>}
        {lic.days_left !== undefined && lic.days_left >= 0 && lic.days_left <= 30 && (lic.state === "active" || lic.state === "expiring") &&
          <p className={lic.days_left <= 7 ? "st-alert" : "st-notice"} role="status">The license ends in {lic.days_left} day{lic.days_left === 1 ? "" : "s"}, on {lic.expires}. Install the renewed license file below.</p>}
        {lic.requires_server_database && <p className="st-alert">Move to Microsoft SQL Server (or PostgreSQL) before licensing. {lic.database_steps}</p>}
        {nearlyFull.length > 0 && <p className="st-alert" role="status">Nearly full: {nearlyFull.map(([t, l]) => l + " (" + seats[t].used + " of " + seats[t].total + ")").join(", ")}. Take back idle seats on the Usage tab, or extend the license.</p>}
        <div className="ov-grid">
          <div className="ov-main">
            <section className="ov-panel" aria-labelledby="cc-lic-seats">
              <div className="ov-ph"><h2 id="cc-lic-seats">Seats</h2><HelpButton topic={HELP_SEATS} /></div>
              <div className="cc-list-scroll">
                <table className="cc-list-table" aria-label="Seats">
                  <thead><tr><th scope="col">License type</th><th scope="col">In use</th><th scope="col">Purchased</th><th scope="col">Free</th><th scope="col">Idle</th>{metered && <th scope="col">Used</th>}</tr></thead>
                  <tbody>{TYPES.map(([t, l, , what]) => {
                    const s = seats[t], idle = usage?.seats[t]?.idle;
                    const pct = s && s.total > 0 ? Math.min(100, Math.round(100 * s.used / s.total)) : 0;
                    return <tr key={t} className="is-static"><td title={what}><strong>{l}</strong></td><td>{s ? s.used : 0}</td><td>{s && s.total >= 0 ? s.total : "Unlimited"}</td>
                      <td>{s && s.total >= 0 ? Math.max(0, s.total - s.used) : <span className="cc-none">–</span>}</td><td>{idle ?? <span className="cc-none">–</span>}</td>
                      {metered && <td>{s && s.total > 0 && <span className="cc-meter" role="img" aria-label={pct + "% in use"}><span className={pct >= 100 ? "is-full" : pct >= 80 ? "is-high" : ""} style={{ width: pct + "%" }} /></span>}</td>}</tr>;
                  })}</tbody>
                </table>
              </div>
            </section>
            {canInstall && !lic.requires_server_database && <InstallLicense api={api} current={["unlicensed", "evaluation", "evaluation_ended"].includes(lic.state) ? null : lic}
              onInstalled={() => { onNotice("License installed."); load(); }} />}
          </div>
          <div className="ov-side">
            <section className="ov-panel" aria-labelledby="cc-lic-about">
              <div className="ov-ph"><h2 id="cc-lic-about">License</h2></div>
              <div className="cc-lic-body">
                {lic.state === "unlicensed" ? <p>No license is installed, so nothing is limited. Install the license file you received to apply its seats and expiry date.</p>
                  : lic.state === "evaluation" || lic.state === "evaluation_ended"
                    ? <p>{lic.state === "evaluation" ? "A 60-day evaluation: " + lic.days_left + " days left (until " + lic.evaluation_ends + "). " : "The 60-day evaluation ended on " + lic.evaluation_ends + ". "}
                      It allows 2 developers, 2 attended and 2 unattended runners; seats are given out on first use.</p>
                    : <dl className="cc-facts">
                      <dt>Licensed to</dt><dd>{lic.customer}</dd>
                      <dt>Edition</dt><dd>{lic.edition}</dd>
                      {lic.features && <><dt>Features</dt><dd>{lic.features.length ? lic.features.map((f) => FEATURE_NAMES[f] ?? f).join(", ") : "None beyond agents and runners"}</dd></>}
                      <dt>License id</dt><dd className="ui-mono">{lic.id}</dd>
                      <dt>Valid</dt><dd>{lic.issued} to {lic.expires}</dd>
                      {lic.grace_days !== undefined && <><dt>Grace period</dt><dd>{lic.grace_days} days, until {lic.grace_until}</dd></>}
                      {lic.bound_to && <><dt>Issued for</dt><dd>{lic.bound_to}</dd></>}
                    </dl>}
                {lic.install_id && <p className="cc-list-sub">Install id of this One CommandCenter: <code>{lic.install_id}</code>. Send it with a license request; a license issued for it works only here.</p>}
              </div>
            </section>
          </div>
        </div>
      </>}

      {lic && tab === "allocation" && <Allocation api={api} rev={rev} runners={runners} held={held} seats={seats} canAssign={canAssign} onAssign={change}
        onBulk={(t) => { onNotice(t); load(); }} onError={setError} />}

      {lic && tab === "usage" && (usage ? <Usage usage={usage} canAssign={canAssign} onTakeBack={(type, principal, name) => change(type, principal, false, name)} onNotice={onNotice} />
        : <p className="st-muted">Usage is not available.</p>)}
    </section>
  );
}

/** Install a license file: chosen from disk or pasted (offline, an on-premises license upload). */
function InstallLicense({ api, current, onInstalled }: { api: CrApi; current: LicenseInfo | null; onInstalled: () => void }) {
  const [text, setText] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [asking, setAsking] = useState(false);   // installing over an installed license, asked first
  const install = () => { setAsking(false); api.installLicense(text.trim()).then(() => { setText(""); onInstalled(); }, (e) => setError(message(e))); };
  return (
    <section className="ov-panel" aria-labelledby="cc-lic-install">
      <div className="ov-ph"><h2 id="cc-lic-install">Install a license</h2><HelpButton topic={HELP_INSTALL} /></div>
      <div className="cc-install">
        {error && <p className="st-alert" role="alert">{error}</p>}
        <input type="file" accept=".lic,.json,.txt" aria-label="License file" onChange={async (e) => { const f = e.target.files?.[0]; if (f) setText((await f.text()).trim()); }} />
        <TextArea aria-label="License file text" rows={3} placeholder="Or paste the license file text here" value={text} onChange={(e) => setText(e.target.value)} />
        {asking && current && <div className="cc-list-bulk" role="alert"><span>Install this license? It replaces the current one (license id {current.id}, valid until {current.expires}).</span>
          <Button kind="danger" onClick={install}>Install license</Button><Button kind="plain" onClick={() => setAsking(false)}>Cancel</Button></div>}
        {!asking && <span><Button kind="primary" disabled={!text.trim()} onClick={() => current ? setAsking(true) : install()}>Install license</Button></span>}
      </div>
    </section>
  );
}

const PERSON_TYPES = TYPES.filter(([, , k]) => k === "user");
const STATE_TAG: Record<string, string> = { disabled: "disabled", missing: "no longer here" };

/**
 * Seats to people (Developer, Citizen Developer, Attended Runner) and to runners (Unattended Runner). People are paged by
 * the server (filters in the address: #/licenses?q=&seat=&state=&sort=&page=); runners are few and listed whole.
 */
function Allocation({ api, rev, runners, held, seats, canAssign, onAssign, onBulk, onError }: { api: CrApi; rev: number; runners: Runner[]; held: Set<string>;
  seats: Record<string, { total: number; used: number }>; canAssign: boolean; onAssign: (type: string, principal: string, on: boolean, name?: string) => void;
  onBulk: (notice: string) => void; onError: (e: string | null) => void }) {
  const filters = useListState({ page: "licenses", keys: ["q", "seat", "state", "sort", "page"], text: ["q"] });
  const f = filters.values;
  const [size, setSize] = useRowsPerPage("license-people", 50);
  const [rows, setRows] = useState<SeatPerson[] | null>(null);
  const [counts, setCounts] = useState<{ total: number; all: number; disabled: number; missing: number }>({ total: 0, all: 0, disabled: 0, missing: 0 });
  const [selected, setSelected] = useState<string[]>([]);
  const [bulkType, setBulkType] = useState(PERSON_TYPES[0][0]);
  const [askBulk, setAskBulk] = useState(false);   // taking seats back from many asks first
  const [results, setResults] = useState<{ principal: string; status: string; error?: string }[] | null>(null);
  const params = { q: (f.q ?? "").trim(), seat: f.seat ?? "", state: f.state ?? "", sort: f.sort ?? "", offset: String((filters.page - 1) * size), limit: String(size) };
  const paramKey = JSON.stringify(params);
  const read = useCallback(() => api.seatPeoplePage(JSON.parse(paramKey)).then((r) => {
    const p = r.people ?? [];
    setRows(p); setSelected((x) => x.filter((n) => p.some((y) => y.username === n)));
    setCounts({ total: r.total ?? p.length, all: r.all ?? p.length, disabled: r.disabled_holders ?? 0, missing: r.missing_holders ?? 0 });
  }, (e) => { setRows([]); onError(message(e)); }), [api, paramKey]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { if (!params.q) { read(); return; } const t = setTimeout(read, 250); return () => clearTimeout(t); }, [read, rev]);   // eslint-disable-line react-hooks/exhaustive-deps

  const text = (f.q ?? "").trim().toLowerCase();
  const rs = runners.filter((r) => !text || (r.name + " " + (r.hostname ?? "")).toLowerCase().includes(text));
  const full = (t: string) => !!seats[t] && seats[t].total >= 0 && seats[t].used >= seats[t].total;
  const box = (type: string, kind: "user" | "device", principal: string, label: string, on: boolean) =>
    <input type="checkbox" aria-label={typeName(type) + " seat for " + label} checked={on} disabled={!canAssign || (!on && (full(type) || kind === "user" && rows?.find((p) => p.username === principal)?.state === "missing"))}
      title={!on && full(type) ? "No seats left" : undefined} onChange={(e) => onAssign(type, principal, e.target.checked, label)} />;
  const runnerTypes = TYPES.filter(([t, , k]) => k === "device" && (t === "unattended_runner" || (seats[t]?.total ?? 0) > 0 || (seats[t]?.used ?? 0) > 0));
  const bulk = (on: boolean) => { setAskBulk(false); api.seatsBulk(bulkType, selected, on).then((r) => {
    setResults(r.failed ? r.results.filter((x) => x.status === "failed") : null); setSelected([]);
    onBulk((on ? "Gave " : "Took back ") + r.changed + " " + typeName(bulkType) + " seat" + (r.changed === 1 ? "" : "s") + (r.failed ? "; " + r.failed + " could not be changed" : "") + ".");
  }, (e) => onError(message(e))); };
  const sortHead = (label: string, k: string) => { const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
    return <th key={k} scope="col" aria-sort={on ? (desc ? "descending" : "ascending") : "none"}><button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined}
      title={"Sort by " + label.toLowerCase()} onClick={() => filters.set({ sort: on && !desc ? "-" + k : on ? "" : k })}>{label}</button></th>; };
  const page = rows ?? [];
  return (
    <>
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search people and runners" placeholder="Search people and runners" value={f.q ?? ""} onChange={(e) => filters.set({ q: e.target.value })} /></span>
          <span className="cc-chip"><Select aria-label="Seat" value={f.seat ?? ""} onChange={(e) => filters.set({ seat: e.target.value })}
            options={[{ value: "", label: "Any or no seat" }, { value: "any", label: "Holds a seat" }, { value: "none", label: "Holds no seat" }, ...PERSON_TYPES.map(([t, l]) => ({ value: t, label: "Holds " + l }))]} /></span>
          <span className="cc-chip"><Select aria-label="Status" value={f.state ?? ""} onChange={(e) => filters.set({ state: e.target.value })}
            options={[{ value: "", label: "Every status" }, { value: "enabled", label: "Enabled" }, { value: "disabled", label: "Disabled" }, { value: "missing", label: "No longer here" }]} /></span>
          {(f.q || f.seat || f.state) && <Button kind="plain" onClick={() => filters.reset(["sort"])}>Clear filters</Button>}
        </div>
      </div>
      <section className="ov-panel" aria-labelledby="cc-lic-people">
        <div className="ov-ph"><h2 id="cc-lic-people">People</h2><span className="ov-cnt">{counts.total}</span>
          {(counts.disabled > 0 || counts.missing > 0) && <span className="cc-none">{[counts.disabled ? counts.disabled + " disabled " + (counts.disabled === 1 ? "person holds" : "people hold") + " seats" : "",
            counts.missing ? counts.missing + " seat holder" + (counts.missing === 1 ? " is" : "s are") + " no longer here" : ""].filter(Boolean).join(" · ")}</span>}</div>
        {canAssign && selected.length > 0 && <div className="cc-list-bulk" role="toolbar" aria-label="Seats for the people selected">
          <span>{selected.length} selected</span>
          <Select aria-label="License type for the people selected" value={bulkType} onChange={(e) => setBulkType(e.target.value)} options={PERSON_TYPES.map(([t, l]) => ({ value: t, label: l }))} />
          {askBulk ? <><span>Take back the {typeName(bulkType)} seat from {selected.length} {selected.length === 1 ? "person" : "people"}? {LOSES[bulkType]}.</span>
            <Button kind="danger" onClick={() => bulk(false)}>Take back</Button><Button kind="plain" onClick={() => setAskBulk(false)}>Cancel</Button></>
            : <><Button kind="secondary" onClick={() => bulk(true)}>Give seat</Button><Button kind="secondary" onClick={() => setAskBulk(true)}>Take back…</Button>
              <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button></>}
        </div>}
        {results && <div className="cc-list-bulk" role="status"><span>Not changed: {results.map((x) => x.principal + (x.error ? " (" + x.error + ")" : "")).join(" · ")}</span>
          <Button kind="plain" onClick={() => setResults(null)}>Close</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="People seats">
            <thead><tr>{canAssign && <th scope="col" className="cc-check"><input type="checkbox" aria-label="Select all" checked={page.length > 0 && page.every((p) => selected.includes(p.username))}
              onChange={(e) => setSelected(e.target.checked ? page.map((p) => p.username) : [])} /></th>}
              {sortHead("Person", "name")}
              {PERSON_TYPES.map(([t, l]) => <th key={t} scope="col">{l}{seats[t] && seats[t].total >= 0 ? " (" + seats[t].used + "/" + seats[t].total + ")" : ""}</th>)}
              {sortHead("Seats held", "seats")}</tr></thead>
            <tbody>
              {page.map((p) => <tr key={p.username} className={"is-static" + (selected.includes(p.username) ? " is-selected" : "")}>
                {canAssign && <td className="cc-check"><input type="checkbox" aria-label={"Select " + p.name} checked={selected.includes(p.username)}
                  onChange={(e) => setSelected(e.target.checked ? [...selected, p.username] : selected.filter((x) => x !== p.username))} /></td>}
                <td><strong>{p.name}</strong>{p.name !== p.username && <span className="cc-none"> ({p.username})</span>}
                  {STATE_TAG[p.state] && <span className={"cc-pill is-" + (p.state === "missing" ? "failed" : "disabled") + " cc-pill-inline"}>{STATE_TAG[p.state]}</span>}</td>
                {PERSON_TYPES.map(([t]) => <td key={t}>{box(t, "user", p.username, p.username, p.seats.includes(t))}</td>)}
                <td>{p.seats.length}</td></tr>)}
              {rows && !page.length && <tr className="is-static"><td colSpan={PERSON_TYPES.length + 3} className="cc-none">{counts.all ? "No people match." : "No people yet."}</td></tr>}
              {!rows && <tr className="is-static"><td colSpan={PERSON_TYPES.length + 3} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {rows && <Pager total={counts.total} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} />}
      </section>
      <section className="ov-panel" aria-labelledby="cc-lic-runners">
        <div className="ov-ph"><h2 id="cc-lic-runners">Runner machines</h2><span className="ov-cnt">{rs.length}</span></div>
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Runner seats">
            <thead><tr><th scope="col">Runner</th><th scope="col">Status</th>
              {runnerTypes.map(([t, name]) => <th key={t} scope="col">{name}{seats[t] && seats[t].total >= 0 ? " (" + seats[t].used + "/" + seats[t].total + ")" : ""}</th>)}</tr></thead>
            <tbody>
              {rs.map((r) => <tr key={r.id} className="is-static"><td><strong>{r.name}</strong></td><td>{r.status}</td>{runnerTypes.map(([t]) => <td key={t}>{box(t, "device", r.id, r.name, held.has("device|" + r.id + "|" + t))}</td>)}</tr>)}
              {!rs.length && <tr className="is-static"><td colSpan={2 + runnerTypes.length} className="cc-none">No runners.</td></tr>}
            </tbody>
          </table>
        </div>
      </section>
    </>
  );
}

/** 90 days of seats in use, and each holder's last activity: idle seats (no sign-in or runs for 30 days) can be taken back. */
function Usage({ usage, canAssign, onTakeBack, onNotice }: { usage: LicenseUsage; canAssign: boolean; onTakeBack: (type: string, principal: string, name: string) => void; onNotice: (t: string) => void }) {
  const [idleOnly, setIdleOnly] = useState(false);
  const holders = useMemo(() => usage.holders.filter((h) => !idleOnly || h.idle), [usage, idleOnly]);
  const spark = (type: string) => {
    const pts = usage.trend.filter((r) => r.license_type === type);
    const max = Math.max(1, ...pts.map((r) => Math.max(r.used, r.total))), w = 160, ht = 28;
    const line = pts.map((r, i) => (pts.length === 1 ? w : i * w / (pts.length - 1)).toFixed(1) + "," + (ht - 2 - (ht - 4) * r.used / max).toFixed(1)).join(" ");
    return <svg viewBox={"0 0 " + w + " " + ht} width={w} height={ht} role="img" aria-label={typeName(type) + " seats in use over " + pts.length + " days"}>
      {pts.length > 0 && <polyline points={line} fill="none" stroke="var(--ui-accent)" strokeWidth="2" />}</svg>;
  };
  const exportCsv = () => {
    const text = [["Holder", "User name or runner", "License", "Since", "Last active", "Runs (30 days)", "Idle"],
      ...holders.map((h) => [h.name, h.principal, typeName(h.license_type), when(h.assigned), when(h.last_active), String(h.runs_30_days), h.idle ? "yes" : "no"])].map((l) => l.map(csvCell).join(",")).join("\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    a.download = "license-use.csv";
    document.body.appendChild(a); a.click(); a.remove();
    onNotice("Exported " + holders.length + " seat holder" + (holders.length === 1 ? "" : "s") + ".");
  };
  return (
    <>
      <p className="cc-list-hint">Seats in use each day over the last 90 days, and who holds each one. A seat whose holder has not signed in (a runner: not been online) and started no runs for 30 days is idle: a candidate to take back.</p>
      <section className="ov-panel" aria-labelledby="cc-lic-use">
        <div className="ov-ph"><h2 id="cc-lic-use">Seat use</h2><HelpButton topic={HELP_USAGE} /></div>
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Seat use">
            <thead><tr><th scope="col">License type</th><th scope="col">In use</th><th scope="col">Idle</th><th scope="col">Last 90 days</th></tr></thead>
            <tbody>{Object.entries(usage.seats).map(([t, s]) => <tr key={t} className="is-static"><td><strong>{s.label}</strong></td><td>{s.used}{s.total >= 0 ? " of " + s.total : ""}</td><td>{s.idle}</td><td>{spark(t)}</td></tr>)}</tbody>
          </table>
        </div>
      </section>
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <label className={"cc-chip-check" + (idleOnly ? " is-on" : "")}><input type="checkbox" checked={idleOnly} onChange={(e) => setIdleOnly(e.target.checked)} /> Idle seats only</label>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="Seat holder actions">
          <Button kind="plain" onClick={exportCsv}>Export CSV</Button>
        </div>
      </div>
      <div className="cc-list-panel">
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Seat holders">
            <thead><tr><th scope="col">Holder</th><th scope="col">License</th><th scope="col">Since</th><th scope="col">Last active</th><th scope="col">Runs (30 days)</th><th scope="col"><span className="st-sr">Take back</span></th></tr></thead>
            <tbody>
              {holders.map((h) => <tr key={h.principal + h.license_type} className="is-static">
                <td><strong>{h.name}</strong>{h.name !== h.principal && <span className="cc-none"> ({h.principal})</span>}{h.idle && <span className="cc-pill is-pending cc-pill-inline">idle</span>}</td>
                <td>{typeName(h.license_type)}</td><td>{when(h.assigned)}</td><td>{h.last_active ? when(h.last_active) : "Never"}</td><td>{h.runs_30_days}</td>
                <td>{canAssign && h.idle && <Button kind="plain" onClick={() => onTakeBack(h.license_type, h.principal, h.name)}>Take back…</Button>}</td>
              </tr>)}
              {!holders.length && <tr className="is-static"><td colSpan={6} className="cc-none">{idleOnly ? "No idle seats." : "Nobody holds a seat yet."}</td></tr>}
            </tbody>
          </table>
        </div>
        <div className="cc-list-pager"><span>{holders.length} of {usage.holders.length} seat holder{usage.holders.length === 1 ? "" : "s"}</span></div>
      </div>
    </>
  );
}
