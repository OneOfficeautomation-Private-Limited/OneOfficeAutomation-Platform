import "./consoleApi";
import { useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import type { CrApi, CrUser } from "../../api/cr";
import type { AgentStats, BusinessAgentsPage, DashWidget, VariableProfile } from "./consoleApi";
import { Button, DateRange, HelpButton, Pager, Select, TextInput, rangeDays, rangeFrom, rangeParams, rangeShort, resolveRange, usePersistent, useListState, useRowsPerPage, type DateRangeValue, type HelpTopic, PageError } from "../../components";
import { RefreshButton, RowMenu, rowClick } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import { listTime } from "../../components/time";
import { takeFocus } from "../../components/takeFocus";

/**
 * Monitor > Business > Agents (item 7 step 2, 1 Nov 2026), Business dashboards: every agent whose
 * runs return values, each with a page of its own: a dashboard made from its values, its data profile and Compare (two agents, or one agent in two periods). "Make my own copy" turns the made dashboard into one
 * of the person's dashboards (needs insights.design). Only agents in folders the person may see.
 */
const CHOICES: DateRangeValue["key"][] = ["today", "yesterday", "7d", "30d", "90d", "365d", "month", "last-month", "custom"];
const name = (path: string) => path.split("/").pop()!.replace(/\.(flow|process)\.json$/, "");
const folderOf = (path: string) => path.split("/").slice(0, -1).join("/");
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const when = (t?: string | null) => t ? listTime(t) : "";
const day = (d: string) => new Date(d + "T12:00:00").toLocaleDateString(undefined, { weekday: "short", day: "numeric", month: "short" });
const num = (n?: number | null) => n == null ? "–" : n.toLocaleString(undefined, { maximumFractionDigits: 2 });
const rate = (x?: number | null) => x == null ? "–" : x + "%";
const ENDED: Record<string, string> = { success: "Succeeded", failed: "Failed", stopped: "Stopped" };
function dur(ms?: number | null) {
  if (ms == null) return "–";
  const s = Math.round(ms / 1000);
  return s < 60 ? s + " s" : s < 3600 ? Math.floor(s / 60) + " min " + (s % 60) + " s" : Math.floor(s / 3600) + " h " + Math.floor((s % 3600) / 60) + " min";
}
const shown = (v: unknown) => v == null || v === "" ? "" : typeof v === "object" ? JSON.stringify(v) : String(v);

const HELP: HelpTopic = { title: "Business: Agents", about: "Every agent whose runs return values (its outputs), with a dashboard made for it from those values. "
  + "Values marked KPI in OneAgentStudio come first.",
  items: [
    { name: "Values it records", text: "The outputs the agent's runs returned in the period; KPI-marked ones are shown first and bold." },
    { name: "With values", text: "How many of its runs returned at least one value." },
    { name: "Open an agent", text: "Click a row to see its dashboard, its data profile and Compare." },
  ] };
const HELP_PAGE: HelpTopic = { title: "An agent's business figures", about: "A dashboard made from the values the agent's runs return, kept up to date as new values appear.",
  items: [
    { name: "Dashboard", text: "Totals of its number values, the first one per day, how its runs ended, and each run's values (the latest 20)." },
    { name: "Data profile", text: "For each value: its kind, how many runs returned it, the smallest, largest, average and total, how many different values, "
      + "and how often each value occurs (the ten most common)." },
    { name: "Compare", text: "This agent against another agent, or against itself in the period before, side by side." },
    { name: "Make my own copy", text: "Saves the dashboard as one of yours under Business > Dashboards, to change and share. Needs permission to make dashboards." },
  ] };

function saveCsv(fileName: string, text: string) {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
  a.download = fileName;
  document.body.appendChild(a); a.click(); a.remove();
}

/**
 * Monitor review BU10 (22 Dec 2026): the list is searched, sorted and paged on the server (it loaded every agent), and
 * its search, period, sort and page are in the address, so Back and a shared link open the same list; Export CSV saves
 * every page.
 */
export function BusinessAgents({ api, user, onNotice, title, tabs }: { api: CrApi; user: CrUser; onNotice: (t: string) => void; title: string; tabs: ReactNode }) {
  const [saved, setSaved] = usePersistent<DateRangeValue>("business.agents.range", { key: "30d" });
  const list = useListState({ page: "business", keys: ["tab", "q", "range", "from", "to", "sort", "page", "open"], initial: { range: saved.key, from: saved.from ?? "", to: saved.to ?? "" }, text: ["q"] });
  const f = list.values;
  const range = useMemo(() => rangeFrom(f.range, f.from, f.to, { key: "30d" }), [f.range, f.from, f.to]);
  const setRange = (v: DateRangeValue) => { setSaved(v); list.set({ range: v.key, from: v.from ?? "", to: v.to ?? "" }); };
  const [size, setSize] = useRowsPerPage("business.agents");
  const page = Math.max(1, Number(f.page) || 1);
  const sortKey = (f.sort || "-values").replace(/^-/, ""), desc = (f.sort || "-values").startsWith("-");
  const [res, setRes] = useState<BusinessAgentsPage | null>(null);
  const [error, setError] = useState<string | null>(null);
  const params = useMemo(() => ({ ...rangeParams(range), ...(f.q.trim() ? { q: f.q.trim() } : {}), sort: sortKey, dir: desc ? "desc" : "asc" }), [range, f.q, sortKey, desc]);
  const load = useCallback(() => api.businessAgentsPage({ ...params, page: String(page), limit: String(size) }).then((r) => { setRes(r); setError(null); }, (e) => setError(message(e))), [api, params, page, size]);
  useEffect(() => { load(); }, [load]);
  const exportCsv = () => api.operationsCsv("business_agents", params).then((t) => saveCsv("business-agents-" + rangeShort(range).replace(/\W+/g, "-").toLowerCase() + ".csv", t), (e) => setError(message(e)));
  const rows = res?.agents ?? [];
  const open = f.open || null;
  const setOpen = (p: string | null) => list.set({ open: p ?? "", page: f.page });

  if (open) return <AgentBusiness api={api} user={user} path={open} range={range} onClose={() => setOpen(null)} onNotice={onNotice} />;
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-ba-title">
      <header className="cc-list-head">
        <PageTitle id="cc-ba-title" name={title} />
        <HelpButton topic={HELP} /><PageIntro k="page:business" />
      </header><PageTabs />
      {tabs}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput aria-label="Search agents" placeholder="Search agents or values" value={f.q} onChange={(e) => list.set({ q: e.target.value })} /></span>
          <DateRange label="Period" value={range} onChange={setRange} choices={CHOICES} />
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools"><Button kind="secondary" onClick={exportCsv}>Export CSV</Button><RefreshButton onClick={load} /></div>
      </div>
      {error && <PageError text={error} />}
      {!res && !error && <p className="st-muted cc-pad" role="status">Loading…</p>}
      {res && <div className="cc-list-panel"><div className="cc-list-scroll"><table className="cc-list-table" aria-label="Agents that record values">
        <thead><tr>{[["Agent", "agent"], ["Folder", ""], ["Values it records", ""], ["Runs", "runs"], ["With values", "values"], ["Last run", "last"]].map(([label, k]) => {
          const num = k === "runs" || k === "values";
          if (!k) return <th key={label} scope="col">{label}</th>;
          const on = sortKey === k;
          return <th key={label} scope="col" className={num ? "cc-num" : undefined} aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
            <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label.toLowerCase()}
              onClick={() => list.set({ sort: on && desc ? k : on ? "-" + k : k === "agent" ? k : "-" + k })}>{label}</button></th>; })}
          <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
        <tbody>{rows.map((a) => <tr key={a.bot_path} title="Open its dashboard" onClick={rowClick(() => setOpen(a.bot_path))}>
          <td><span className="cc-aico" aria-hidden="true">A</span>{name(a.bot_path)}</td><td>{folderOf(a.bot_path)}</td>
          <td className="cc-chips" title={a.values.join(", ")}>{a.values.slice(0, 3).map((v) => <span key={v} className={"cc-chip-s" + (a.kpis.includes(v) ? " is-kpi" : "")}>{v}</span>)}
            {a.values.length > 3 && <span className="cc-none"> +{a.values.length - 3} more</span>}</td>
          <td className="cc-num">{a.runs}</td><td className="cc-num">{a.runs_with_values}</td><td>{when(a.last_run)}</td>
          <td className="cc-list-menu"><RowMenu label={"Actions for " + name(a.bot_path)} items={[{ key: "open", label: "Dashboard, data profile and Compare", onSelect: () => setOpen(a.bot_path) },
            { key: "runs", label: "Its runs in Agent activity", onSelect: () => { location.hash = "#/activity?" + new URLSearchParams({ tab: "completed", bot: a.bot_path, period: range.key,
              ...(range.from ? { from: range.from } : {}), ...(range.to ? { to: range.to } : {}) }).toString(); } }]} /></td></tr>)}
          {!rows.length && <tr className="is-static"><td colSpan={7} className="cc-none">{f.q.trim() ? "No agent matches." : "No agent's runs returned values in the period."}</td></tr>}</tbody>
      </table></div>
      <Pager total={res.total} page={page} size={size} onPage={(n) => list.set({ page: n > 1 ? String(n) : "" })} onSize={(n) => { setSize(n); list.set({ page: "" }); }} /></div>}
    </section>
  );
}

type Tab = "dashboard" | "profile" | "compare";

/** One agent's own page: Dashboard, Data profile and Compare. */
function AgentBusiness({ api, user, path, range: initialRange, onClose, onNotice }: { api: CrApi; user: CrUser; path: string; range: DateRangeValue;
  onClose: () => void; onNotice: (t: string) => void }) {
  const [tab, setTab] = useState<Tab>("dashboard");
  const [range, setRange] = useState(initialRange);
  const days = Math.min(365, rangeDays(range) ?? 30);
  const [stats, setStats] = useState<AgentStats | null>(null);
  const [prof, setProf] = useState<VariableProfile | null>(null);
  const [error, setError] = useState<string | null>(null);
  const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const load = useCallback(() => {
    api.agentStatsFor({ path, ...rangeParams(range), tz }).then(setStats, (e) => setError(message(e)));
    api.agentVariablesFor({ path, ...rangeParams(range), tz }).then(setProf, (e) => setError(message(e)));
  }, [api, path, range, tz]);
  useEffect(() => { load(); }, [load]);
  const numbers = (prof?.variables ?? []).filter((v) => v.sum != null);
  const copy = async () => {
    const widgets: DashWidget[] = [
      ...numbers.slice(0, 4).map((v) => ({ title: v.variable + ", total", type: "number" as const, source: "output" as const, kpi: v.variable, bot: path, agg: "sum" as const, days })),
      ...(numbers[0] ? [{ title: numbers[0].variable + " per day", type: "line" as const, source: "output" as const, kpi: numbers[0].variable, bot: path, agg: "sum" as const, group: "day" as const, days }] : []),
      { title: "Success rate", type: "number", source: "runs", metric: "success_rate", bot: path, days }];
    try {
      await api.saveDashboard(null, { name: name(path) + " (my copy)", shared_with: [], widgets });
      onNotice("Saved as your dashboard " + name(path) + " (my copy), under Business > Dashboards.");
    } catch (e) { setError(message(e)); }
  };
  const tabs: [Tab, string][] = [["dashboard", "Dashboard"], ["profile", "Data profile"], ["compare", "Compare"]];
  return (
    <div className="cc-agent" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={"Business figures of " + name(path)}>
      <div className="cc-agent-head">
        <Button kind="plain" onClick={onClose}>‹ Business</Button>
        <h1><span className="cc-aico" aria-hidden="true">A</span>{name(path)}</h1><HelpButton topic={HELP_PAGE} />
        <span className="st-muted">{folderOf(path)}</span>
        <span className="ov-fill" />
        <DateRange label="Period" value={range} onChange={setRange} choices={CHOICES} />
        <RefreshButton onClick={load} />
        {user.permissions.includes("repo.view") && <Button kind="secondary" onClick={() => { location.hash = "#/automation?q=" + encodeURIComponent(name(path)); }}>Open in Agents</Button>}
        {user.permissions.includes("insights.design") && numbers.length > 0 && <Button kind="primary" onClick={copy}>Make my own copy</Button>}
      </div>
      <div className="ov-tabs cc-agent-tabs" role="tablist" aria-label="Business figures">
        {tabs.map(([k, l]) => <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => setTab(k)}>{l}</button>)}
      </div>
      {error && <PageError text={error} />}
      {(!stats || !prof) && !error && <p className="st-muted cc-pad" role="status">Loading…</p>}
      {stats && prof && tab === "dashboard" && <Dashboard stats={stats} prof={prof} />}
      {stats && prof && tab === "profile" && <Profile prof={prof} />}
      {stats && prof && tab === "compare" && <Compare api={api} path={path} range={range} stats={stats} prof={prof} />}
    </div>
  );
}

function Bars({ label, items, tone }: { label: string; items: { label: string; value: number; text?: string }[]; tone?: (l: string) => string | undefined }) {
  const max = Math.max(1e-9, ...items.map((x) => Math.abs(x.value)));
  if (!items.length) return <p className="st-muted">Nothing in the period.</p>;
  return <ul className="cc-hbars cc-ins-bars" aria-label={label}>{items.map((x) => <li key={x.label}><span className="cc-hbar-label" title={x.label}>{x.label}</span>
    <span className="cc-hbar-track"><span className={"cc-hbar-fill" + (tone?.(x.label) ? " " + tone(x.label) : "")} style={{ width: (100 * Math.abs(x.value) / max) + "%" }} /></span>
    <span className="cc-hbar-value">{x.text ?? num(x.value)}</span></li>)}</ul>;
}

function Dashboard({ stats, prof }: { stats: AgentStats; prof: VariableProfile }) {
  const t = stats.totals;
  const numbers = prof.variables.filter((v) => v.sum != null);
  const cols = prof.variables.slice(0, 6).map((v) => v.variable);
  const first = numbers[0];
  return <div className="cc-agent-tab">
    <div className="cc-sums cc-sums-flush" role="group" aria-label="Figures">
      <div className="cc-sum is-static"><strong>{prof.runs}</strong><span>Runs with outputs · of {t.runs}</span></div>
      {numbers.slice(0, 3).map((v) => <div key={v.variable} className="cc-sum is-static"><strong>{num(v.sum)}</strong><span>{v.variable} · total</span></div>)}
      <div className="cc-sum is-static"><strong>{dur(t.avg_ms)}</strong><span>Average run</span></div>
    </div>
    <div className="cc-ops-charts cc-ins-charts cc-charts-flush">
      <div className="cc-card cc-card-flat"><h2>Totals</h2><Bars label="Totals of its values" items={numbers.map((v) => ({ label: v.variable, value: v.sum ?? 0 }))} /></div>
      <div className="cc-card cc-card-flat"><h2>{first ? first.variable + " per day" : "Per day"}</h2>
        {first ? <Bars label={first.variable + " per day"} items={(first.by_day ?? []).slice(-14).map((d) => ({ label: day(d.day), value: d.sum }))} /> : <p className="st-muted">No number values.</p>}</div>
      <div className="cc-card cc-card-flat"><h2>Runs by how they ended</h2>
        <Bars label="Runs by how they ended" items={[["Succeeded", t.success], ["Failed", t.failed], ["Stopped", t.stopped]].map(([l, v]) => ({ label: l as string, value: v as number }))}
          tone={(l) => l === "Failed" ? "is-bad" : l === "Stopped" ? "is-warn" : undefined} /></div>
    </div>
    <div className="cc-list-panel"><div className="cc-list-scroll"><table className="cc-list-table" aria-label="Each run's values">
      <thead><tr><th scope="col">Run</th><th scope="col">Ended</th>{cols.map((c) => <th key={c} scope="col">{c}</th>)}</tr></thead>
      <tbody>{(prof.recent ?? []).map((r) => <tr key={r.id} title="Open the run in Agent activity" onClick={rowClick(() => { location.hash = "#/activity?run=" + encodeURIComponent(r.id); })}>
        <td className="ui-mono"><a href={"#/activity?run=" + encodeURIComponent(r.id)}>{r.id.slice(0, 12)}…</a></td><td>{(ENDED[r.status] ?? r.status) + " · " + when(r.created)}</td>
        {cols.map((c) => <td key={c} className="cc-clip" title={shown(r.outputs[c])}>{shown(r.outputs[c])}</td>)}</tr>)}
        {!prof.recent?.length && <tr className="is-static"><td colSpan={2 + cols.length} className="cc-none">No run returned values in the period.</td></tr>}</tbody>
    </table></div></div>
  </div>;
}

function Profile({ prof }: { prof: VariableProfile }) {
  return <div className="cc-agent-tab">
    <div className="cc-list-panel"><div className="cc-list-scroll"><table className="cc-list-table" aria-label="Data profile">
      <thead><tr>{["Value", "Kind"].map((h) => <th key={h} scope="col">{h}</th>)}{["Runs with it", "Smallest", "Largest", "Average", "Total", "Different values"].map((h) => <th key={h} scope="col" className="cc-num">{h}</th>)}
        <th scope="col">Most common</th></tr></thead>
      <tbody>{prof.variables.map((v) => <tr key={v.variable} className="is-static">
        <td><strong>{v.variable}</strong></td><td>{v.kind ?? ""}</td><td className="cc-num">{v.runs_with_value} of {v.runs}</td>
        <td className="cc-num">{num(v.min)}</td><td className="cc-num">{num(v.max)}</td><td className="cc-num">{num(v.avg)}</td><td className="cc-num">{num(v.sum)}</td><td className="cc-num">{v.distinct ?? ""}</td>
        <td className="cc-clip">{(v.common ?? []).slice(0, 3).map((c) => c.value + " (" + c.runs + ")").join(", ")}</td></tr>)}
        {!prof.variables.length && <tr className="is-static"><td colSpan={9} className="cc-none">No values in the period.</td></tr>}</tbody>
    </table></div></div>
    <div className="cc-ops-charts cc-ins-charts cc-charts-flush">
      {prof.variables.filter((v) => v.common?.length).slice(0, 3).map((v) => <div key={v.variable} className="cc-card cc-card-flat"><h2>{v.variable}: how often each value</h2>
        <Bars label={v.variable + ": how often each value"} items={(v.common ?? []).map((c) => ({ label: c.value, value: c.runs }))} /></div>)}
    </div>
  </div>;
}

/** This agent against another agent, or against itself in the period before. */
/**
 * Compare: this agent against any agent the viewer may see (monitor review BU10: found on the server, not only the
 * list's page), or against itself in the period before.
 */
function Compare({ api, path, range, stats, prof }: { api: CrApi; path: string; range: DateRangeValue; stats: AgentStats; prof: VariableProfile }) {
  const [find, setFind] = useState("");
  const [agents, setAgents] = useState<string[]>([]);
  const [other, setOther] = useState(path);
  const [when2, setWhen2] = useState<"same" | "before">("before");
  const [picked, setPicked] = useState(false);
  useEffect(() => {
    const t = setTimeout(() => api.businessAgentsPage({ ...rangeParams(range), ...(find.trim() ? { q: find.trim() } : {}), sort: "agent", limit: "100" })
      .then((r) => setAgents(r.agents.map((a) => a.bot_path)), () => setAgents([])), find ? 300 : 0);
    return () => clearTimeout(t);
  }, [api, range, find]);
  // the first other agent, until the person picks one
  useEffect(() => { if (!picked) { const first = agents.find((a) => a !== path); if (first) { setOther(first); setWhen2("same"); } } }, [agents, path, picked]);
  const [b, setB] = useState<{ stats: AgentStats; prof: VariableProfile } | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
    // the period before: as long as the chosen one, ending where it starts
    const r = resolveRange(range), end = r.to ?? new Date(), start = r.from ?? new Date(end.getTime() - 30 * 86_400_000), d = end.getTime() - start.getTime();
    const p: Record<string, string> = when2 === "same" ? { path: other, ...rangeParams(range), tz } : { path: other, from: new Date(start.getTime() - d).toISOString(), to: start.toISOString(), tz };
    setB(null);
    Promise.all([api.agentStatsFor(p), api.agentVariablesFor(p)]).then(([s, v]) => { setB({ stats: s, prof: v }); setError(null); }, (e) => setError(message(e)));
  }, [api, other, when2, range]);
  const label = (p: string, w: "same" | "before") => name(p) + (w === "before" ? " (the period before)" : "");
  const sideA = name(path), sideB = label(other, when2);
  const shared = useMemo(() => !b ? [] : prof.variables.filter((v) => v.sum != null).map((v) => [v, b.prof.variables.find((x) => x.variable === v.variable && x.sum != null)] as const).filter(([, x]) => x), [b, prof]);
  const diff = (x: number | null | undefined, y: number | null | undefined, unit = "") => x == null || y == null ? "" : x === y ? "same" : (x > y ? "+" : "") + num(x - y) + unit;
  const rows: [string, string, string, string][] = !b ? [] : [
    ["Runs", String(stats.totals.runs), String(b.stats.totals.runs), diff(stats.totals.runs, b.stats.totals.runs)],
    ["Success rate (of finished)", rate(stats.totals.success_rate), rate(b.stats.totals.success_rate), diff(stats.totals.success_rate, b.stats.totals.success_rate, " points")],
    ["Failed runs", String(stats.totals.failed), String(b.stats.totals.failed), diff(stats.totals.failed, b.stats.totals.failed)],
    ["Average run", dur(stats.totals.avg_ms), dur(b.stats.totals.avg_ms), stats.totals.avg_ms != null && b.stats.totals.avg_ms != null ? (stats.totals.avg_ms <= b.stats.totals.avg_ms ? dur(b.stats.totals.avg_ms - stats.totals.avg_ms) + " faster" : dur(stats.totals.avg_ms - b.stats.totals.avg_ms) + " slower") : ""],
    ["Runs with outputs", String(prof.runs), String(b.prof.runs), diff(prof.runs, b.prof.runs)],
    ["Most common error", stats.errors[0]?.code ?? "", b.stats.errors[0]?.code ?? "", ""],
    ...shared.map(([v, x]) => [v.variable + " · total", num(v.sum), num(x!.sum), diff(v.sum, x!.sum)] as [string, string, string, string])];
  return <div className="cc-agent-tab">
    <div className="cc-list-filters" role="group" aria-label="Compare with">
      <span>Compare {sideA} with</span>
      <TextInput aria-label="Find an agent to compare" placeholder="Find an agent" value={find} onChange={(e) => setFind(e.target.value)} />
      <Select aria-label="Other agent" value={other} onChange={(e) => { setPicked(true); setOther(e.target.value); }} options={[...new Set([path, other, ...agents])].map((a) => ({ value: a, label: a === path ? "This agent" : name(a) }))} />
      <Select aria-label="Its period" value={when2} onChange={(e) => setWhen2(e.target.value as "same" | "before")} options={[{ value: "same", label: "The same period" }, { value: "before", label: "The period before" }]} />
    </div>
    {error && <PageError text={error} />}
    {!b && !error && <p className="st-muted" role="status">Loading…</p>}
    {b && <div className="cc-list-panel"><div className="cc-list-scroll"><table className="cc-list-table" aria-label="Compare">
      <thead><tr><th scope="col">Figure</th><th scope="col" className="cc-num">{sideA}</th><th scope="col" className="cc-num">{sideB}</th><th scope="col" className="cc-num">Difference</th></tr></thead>
      <tbody>{rows.map(([f, x, y, d]) => <tr key={f} className="is-static"><td>{f}</td><td className="cc-num">{x}</td><td className="cc-num">{y}</td><td className="cc-num">{d}</td></tr>)}</tbody>
    </table></div></div>}
  </div>;
}
