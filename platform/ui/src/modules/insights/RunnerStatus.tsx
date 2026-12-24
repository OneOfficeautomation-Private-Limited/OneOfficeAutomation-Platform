import "./consoleApi";
import { useCallback, useEffect, useState } from "react";
import type { CrApi, Runner } from "../../api/cr";
import type { RunnerHistory } from "./consoleApi";
import { Button, Dialog, HelpButton, Pager, TextInput, pageRows, useListState, useRowsPerPage, type HelpTopic, PageError } from "../../components";
import { RefreshButton, RowMenu } from "../../console/ListParts";
import { time, trouble } from "./Overview";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";

/**
 * Monitor > Runner status (item 11, docs/research/input-help-check.md): every runner on its own page, not
 * squeezed into a side panel of Overview. Its state, what it is running, why it needs attention, its load and version;
 * Runner machines is where runners are managed.
 *
 * Monitor review OP7 (22 Dec 2026): the search, Only those needing attention, the sort and the page are in the address;
 * the list is paged and sorted; Export CSV saves it (recorded in the audit trail); a runner opens in Runner machines
 * already found; Online history shows when it was online and offline (from the samples kept every 5 minutes); the
 * refresh pauses while the tab is hidden. The page needs the Runners permission, as the list it shows does.
 */
const HELP: HelpTopic = { title: "Runner status", about: "How every runner is doing now: online or not, what it runs, and what needs a look.",
  items: [
    { name: "Status", text: "Online, Offline, Out of service (taken out for maintenance) or Switched off." },
    { name: "Needs attention", text: "Why a runner needs a look: offline, out of service, over a limit or its OneRunner out of date." },
    { name: "Only those needing attention", text: "Shows just the runners with something to look at." },
    { name: "Online history", text: "When the runner was online and offline over the last 7 days, from the samples kept while it is seen." },
    { name: "Runner machines", text: "Where runners are added, changed, switched off and updated." },
  ] };

const STATE = (d: Runner) => d.status === "disabled" ? ["Switched off", "disabled"] : d.maintenance ? ["Out of service", "pending"]
  : d.status === "online" ? ["Online", "active"] : ["Offline", "failed"];
const nameOf = (d: Runner) => d.nickname || d.name;
const COLS: [string, string, boolean][] = [["Runner", "name", false], ["Status", "status", false], ["Needs attention", "", false], ["Running", "running", true],
  ["CPU", "cpu", true], ["Memory", "mem", true], ["OneRunner", "", false], ["Last seen", "seen", false]];
const SORT: Record<string, (d: Runner) => string | number> = {
  name: (d) => nameOf(d).toLowerCase(), status: (d) => STATE(d)[0], running: (d) => d.running ?? 0,
  cpu: (d) => d.cpu_pct ?? -1, mem: (d) => d.mem_pct ?? -1, seen: (d) => d.last_seen ?? "" };

function saveCsv(fileName: string, text: string) {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
  a.download = fileName;
  document.body.appendChild(a); a.click(); a.remove();
}

export function RunnerStatus({ api }: { api: CrApi }) {
  const [runners, setRunners] = useState<Runner[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const list = useListState({ page: "runner-status", keys: ["q", "attention", "sort", "page"], text: ["q"] });
  const f = list.values;
  const [size, setSize] = useRowsPerPage("runner-status");
  const [history, setHistory] = useState<Runner | null>(null);
  const load = useCallback(() => api.devices().then((r) => { setRunners(r); setError(null); }, (e) => setError(e instanceof Error ? e.message : String(e))), [api]);
  useEffect(() => {
    load();
    const t = setInterval(() => { if (document.visibilityState !== "hidden") load(); }, 30000);
    const back = () => { if (document.visibilityState === "visible") load(); };
    document.addEventListener("visibilitychange", back);
    return () => { clearInterval(t); document.removeEventListener("visibilitychange", back); };
  }, [load]);
  const text = f.q.trim().toLowerCase();
  const all = runners ?? [];
  const sortKey = f.sort.replace(/^-/, ""), desc = f.sort.startsWith("-");
  const key = SORT[sortKey];
  const matching = all.filter((d) => (!text || (d.nickname + " " + d.name + " " + (d.hostname ?? "")).toLowerCase().includes(text)) && (!f.attention || trouble(d)));
  if (key) matching.sort((a, b) => { const x = key(a), y = key(b); const c = x < y ? -1 : x > y ? 1 : 0; return desc ? -c : c; });
  const page = Math.max(1, Number(f.page) || 1);
  const shown = pageRows(matching, page, size);
  const online = all.filter((d) => d.status === "online").length, attention = all.filter((d) => trouble(d)).length;
  const exportCsv = () => api.operationsCsv("runner_status", {}).then((t) => saveCsv("runner-status.csv", t), (e) => setError(e instanceof Error ? e.message : String(e)));
  const machines = (d: Runner) => "#/devices?" + new URLSearchParams({ q: d.name }).toString();
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-rs-title">
      <header className="cc-list-head">
        <PageTitle id="cc-rs-title" name="Runner status" />
        <HelpButton topic={HELP} /><PageIntro k="page:runner-status" />
        {runners && <span className="cc-list-count">{online} of {all.filter((d) => d.status !== "disabled").length} online · {attention} need{attention === 1 ? "s" : ""} attention</span>}
        <span className="ov-fill" />
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search runners" placeholder="Search runners" value={f.q} onChange={(e) => list.set({ q: e.target.value })} /></span>
          <label className="st-check-line"><input type="checkbox" checked={!!f.attention} onChange={(e) => list.set({ attention: e.target.checked ? "1" : "" })} /> Only those needing attention</label>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools"><Button kind="secondary" onClick={exportCsv}>Export CSV</Button><RefreshButton onClick={load} /></div>
      </div>
      {!runners && !error && <p className="cc-none" role="status">Loading…</p>}
      {runners && <div className="cc-list-panel"><div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Runners">
          <thead><tr>{COLS.map(([label, k, n]) => { if (!k) return <th key={label} scope="col">{label}</th>;
            const on = sortKey === k;
            return <th key={label} scope="col" className={n ? "n" : undefined} aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
              <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label.toLowerCase()}
                onClick={() => list.set({ sort: on && !desc ? "-" + k : on ? "" : k })}>{label}</button></th>; })}
            <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>{shown.map((d) => { const [label, pill] = STATE(d), why = trouble(d);
            return <tr key={d.id}>
              <td><a href={machines(d)} title={"Open in Runner machines" + (d.hostname ? " · " + d.hostname : "")}>{nameOf(d)}</a></td>
              <td><span className={"cc-pill is-" + pill}><span className="cc-pill-dot" />{label}</span></td>
              <td className={why ? "ov-bad" : undefined}>{why ?? "–"}</td>
              <td className="n">{d.running ?? 0}</td>
              <td className="n">{d.cpu_pct != null ? Math.round(d.cpu_pct) + "%" : ""}</td>
              <td className="n">{d.mem_pct != null ? Math.round(d.mem_pct) + "%" : ""}</td>
              <td>{d.agent_version ?? ""}{d.up_to_date === false ? " (out of date)" : ""}</td>
              <td>{time(d.last_seen)}</td>
              <td className="cc-list-menu"><RowMenu label={"Actions for " + nameOf(d)} items={[{ key: "history", label: "Online history", onSelect: () => setHistory(d) },
                { key: "open", label: "Open in Runner machines", onSelect: () => { location.hash = machines(d); } },
                { key: "runs", label: "Its runs in Agent activity", onSelect: () => { location.hash = "#/activity?" + new URLSearchParams({ tab: "completed", device: d.id }).toString(); } }]} /></td>
            </tr>; })}</tbody>
        </table>
        {!shown.length && <p className="cc-none">{all.length ? "No runner matches." : "No runners yet."}</p>}
      </div>
      <Pager total={matching.length} page={page} size={size} onPage={(n) => list.set({ page: n > 1 ? String(n) : "" })} onSize={(n) => { setSize(n); list.set({ page: "" }); }} note="refreshes every 30 seconds" /></div>}
      {history && <OnlineHistory api={api} runner={history} onClose={() => setHistory(null)} />}
    </section>
  );
}

/** A runner's online and offline spans over the last 7 days, newest first. */
function OnlineHistory({ api, runner, onClose }: { api: CrApi; runner: Runner; onClose: () => void }) {
  const [h, setH] = useState<RunnerHistory | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.runnerHistory(runner.id, { days: "7" }).then(setH, (e) => setError(e instanceof Error ? e.message : String(e))); }, [api, runner.id]);
  const span = (a: string, b: string) => { const m = Math.round((Date.parse(b) - Date.parse(a)) / 60000); return m < 60 ? m + " min" : m < 1440 ? Math.floor(m / 60) + " h " + (m % 60) + " min" : Math.floor(m / 1440) + " d " + Math.floor((m % 1440) / 60) + " h"; };
  return <Dialog open onClose={onClose} title={"Online history: " + nameOf(runner)} footer={<Button kind="primary" onClick={onClose}>Close</Button>}>
    {error && <PageError text={error} />}
    {!h && !error && <p className="st-muted" role="status">Loading…</p>}
    {h && !h.kept && <p className="cc-none">No samples were kept for this runner in the last 7 days.</p>}
    {h && h.kept && <>
      <p>Online {h.online_share}% of the last 7 days.</p>
      <div className="cc-list-scroll"><table className="cc-list-table" aria-label="Online and offline times">
        <thead><tr><th scope="col">State</th><th scope="col">From</th><th scope="col">To</th><th scope="col" className="n">For</th></tr></thead>
        <tbody>{[...h.spans].reverse().map((s) => <tr key={s.from} className="is-static">
          <td><span className={"cc-pill is-" + (s.state === "online" ? "active" : "failed")}><span className="cc-pill-dot" />{s.state === "online" ? "Online" : "Offline"}</span></td>
          <td>{time(s.from)}</td><td>{time(s.to)}</td><td className="n">{span(s.from, s.to)}</td></tr>)}</tbody>
      </table></div>
    </>}
  </Dialog>;
}
