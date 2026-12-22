import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, CrUser } from "../../api/cr";
import { Button, ChoiceFilter, DateRange, Dialog, Field, FilterSummary, HelpButton, PageError, Pager, TextInput, chipsOf, choiceParam, choiceText, choicesOf, csvCell,
  rangeLabel, resolveRange, useListState, useRowsPerPage, type DateRangeValue, type HelpTopic, type RangeKey } from "../../components";
import { RefreshButton, RowMenu } from "../../console/ListParts";
import { name, time } from "./Overview";
import type { UpcomingPage, UpcomingRun } from "./consoleApi";
import "./consoleApi";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";

/**
 * Run > Upcoming runs (run review part 2, U1-U8): every run schedules will start in a range, worked out on the server
 * (GET schedules/upcoming), with one-run changes and holiday calendars marked, runs on the same runner at the same
 * minute flagged, optionally the times workflow Wait steps go on, and schedules whose time passed without a run listed
 * apart as missed. People who may manage schedules skip or move one run (with a reason), undo that, or pause the
 * schedule from here. Filters, range and page live in the address; the list refreshes every minute.
 */
const HELP: HelpTopic = { title: "Upcoming runs", about: "Every run your schedules will start, soonest first, and the runs that were missed.",
  items: [
    { name: "How far ahead", text: "Today, tomorrow, the next 7 or 30 days, or dates you choose (at most 31 days)." },
    { name: "Mark", text: "Skipped or moved: one run was changed by hand. Holiday: the schedule's holiday calendar skips or moves it. Same time: another run starts on the same runner in the same minute." },
    { name: "Workflow waits", text: "Also list when workflows waiting at a Wait step go on." },
    { name: "Missed", text: "Schedules whose time passed without starting a run (for example while One CommandCenter was stopped)." },
    { name: "Skip, move, pause", text: "Change one run without changing the schedule's timing, or pause the whole schedule. Needs the right to manage schedules." },
    { name: "Timeline", text: "Schedules > Timeline shows the same runs by runner, a day or week at a time." },
  ] };
const MARKS = [{ value: "none", label: "Runs as planned" }, { value: "skipped", label: "Skipped" }, { value: "moved", label: "Moved" }, { value: "holiday", label: "Holiday" }];
const SOURCES = [{ value: "schedule", label: "Schedules" }, { value: "workflow", label: "Workflow waits" }];
const RANGES: RangeKey[] = ["today", "tomorrow", "next7", "next30", "custom"];
const MARK_PILL: Record<string, [string, string]> = { skipped: ["Skipped", "stopped"], moved: ["Moved", "pending"], holiday: ["Holiday", "stopped"], missed: ["Missed", "failed"] };
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const localInput = (iso: string) => { const d = new Date(iso); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 16); };

type Ask = { kind: "skip" | "move" | "undo" | "pause"; r: UpcomingRun };

export function UpcomingRuns({ api, user, onNotice }: { api: CrApi; user?: CrUser; onNotice?: (t: string) => void }) {
  const filters = useListState({ page: "upcoming", keys: ["range", "from", "to", "q", "where", "source", "mark", "waits", "page"], text: ["q"], defaults: { range: "next7" } });
  const f = filters.values;
  const setF = (patch: Record<string, string>) => filters.set(patch);
  const [size, setSize] = useRowsPerPage("upcoming", 50);
  const [data, setData] = useState<UpcomingPage | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [ask, setAsk] = useState<Ask | null>(null);
  const range: DateRangeValue = { key: (f.range || "next7") as RangeKey, from: f.from || undefined, to: f.to || undefined };
  const notice = (t: string) => onNotice?.(t);
  const params = useMemo(() => {
    const { from, to } = resolveRange(range);
    const p: Record<string, string> = { offset: String((filters.page - 1) * size), limit: String(size) };
    if (from) p.from = from.toISOString();
    if (to) p.to = to.toISOString();
    if (f.q?.trim()) p.q = f.q.trim();
    if (f.where) p.where = choiceParam(f.where);
    if (f.source) p.source = choiceParam(f.source);
    if (f.mark) p.mark = choiceParam(f.mark);
    if (f.waits === "1") p.waits = "1";
    return p;
  }, [f.range, f.from, f.to, f.q, f.where, f.source, f.mark, f.waits, filters.page, size]);   // eslint-disable-line react-hooks/exhaustive-deps
  const key = JSON.stringify(params);
  const load = useCallback(() => api.upcomingRuns(JSON.parse(key)).then((d) => { setData(d); setError(null); }, (e) => setError(message(e))), [api, key]);
  useEffect(() => { load(); }, [load]);
  // U6: refreshes every minute, but not while a change is being asked for
  useEffect(() => { const every = setInterval(() => { if (!ask) load(); }, 60_000); return () => clearInterval(every); }, [load, ask]);

  const items = data?.items ?? [];
  // U4: runs on one runner (not a pool, which has several) starting in the same minute
  const clash = useMemo(() => {
    const seen = new Map<string, number>();
    const k = (r: UpcomingRun) => r.where + "@" + r.at.slice(0, 16);
    for (const r of items) if (r.source === "schedule" && r.where?.startsWith("runner:") && r.mark !== "skipped" && r.mark !== "holiday") seen.set(k(r), (seen.get(k(r)) ?? 0) + 1);
    return (r: UpcomingRun) => r.source === "schedule" && r.mark !== "skipped" && r.mark !== "holiday" && (seen.get(k(r)) ?? 0) > 1;
  }, [items]);
  const clashes = items.filter(clash).length;
  const manage = data?.can_manage ?? !!user?.permissions.includes("schedules.manage");
  const places = data?.places ?? [];
  const chips = chipsOf(filters, [{ key: "q", label: "Search", text: (v) => v }, { key: "where", label: "Runs on", options: places },
    { key: "source", label: "Source", options: SOURCES }, { key: "mark", label: "Mark", options: MARKS }, { key: "waits", label: "Workflow waits", text: () => "shown" }]);

  const exportCsv = async () => {
    try {
      const rows: UpcomingRun[] = [];
      for (let offset = 0; offset < 5000; offset += 500) {
        const d = await api.upcomingRuns({ ...JSON.parse(key), offset: String(offset), limit: "500" });
        rows.push(...d.items);
        if (rows.length >= d.total || !d.items.length) break;
      }
      const text = [["Time", "Agent", "Schedule", "Runs on", "Priority", "Run as", "Mark", "Reason", "Source"],
        ...rows.map((r) => [r.at, r.bot_path, r.schedule ?? r.stage ?? "", r.where_name ?? "", r.priority ?? "", r.run_as ?? "", r.mark ?? "", r.reason ?? "", r.source])]
        .map((l) => l.map(csvCell).join(",")).join("\n");
      const a = document.createElement("a");
      a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
      a.download = "upcoming-runs.csv";
      document.body.appendChild(a); a.click(); a.remove();
      notice("Exported " + rows.length + " run" + (rows.length === 1 ? "" : "s") + ".");
    } catch (e) { setError(message(e)); }
  };

  const rowMenu = (r: UpcomingRun) => [
    { key: "open", label: "Open the schedule", onSelect: () => { location.hash = "#/schedules?open=" + encodeURIComponent(r.schedule_id ?? ""); } },
    ...(r.may_change && r.can_change_one && (!r.mark || r.mark === "holiday") ? [
      { key: "skip", label: "Skip this run…", onSelect: () => setAsk({ kind: "skip", r }) },
      { key: "move", label: "Move this run…", onSelect: () => setAsk({ kind: "move", r }) }] : []),
    ...(r.may_change && r.change_id && (r.mark === "skipped" || r.mark === "moved") ? [{ key: "undo", label: "Undo the change…", onSelect: () => setAsk({ kind: "undo", r }) }] : []),
    ...(r.may_change ? [{ key: "pause", label: "Pause the schedule…", separatorBefore: true, onSelect: () => setAsk({ kind: "pause", r }) }] : []),
  ];

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-up-title">
      <header className="cc-list-head">
        <PageTitle id="cc-up-title" name="Upcoming runs" />
        <HelpButton topic={HELP} /><PageIntro k="page:upcoming" />
        {data && <span className="cc-list-count">{data.total}{data.more ? "+" : ""} run{data.total === 1 ? "" : "s"} {rangeLabel(range).replace(/^(Next|Today|Tomorrow|Any|This|Last)/, (x) => x.toLowerCase())}{clashes ? " · " + clashes + " at the same time on one runner" : ""}</span>}
        <span className="ov-fill" />
        <a className="ui-btn ui-btn-secondary cc-btn-link" href="#/schedules?view=timeline">Timeline</a>
      </header><PageTabs />
      {error && <PageError text={error} />}
      {data && data.missed.length > 0 && <div className="cc-list-panel" role="region" aria-label="Missed runs">
        <p className="cc-list-note"><strong>Missed:</strong> {data.missed.length} schedule{data.missed.length === 1 ? "" : "s"} did not start a run at {data.missed.length === 1 ? "its" : "their"} time.</p>
        <table className="cc-list-table" aria-label="Missed runs">
          <thead><tr><th scope="col">Was due</th><th scope="col">Agent</th><th scope="col">Schedule</th><th scope="col">Runs on</th></tr></thead>
          <tbody>{data.missed.map((r) => <tr key={r.schedule_id}>
            <td>{time(r.at)}</td><td title={r.bot_path}>{name(r.bot_path)}</td>
            <td><a href={"#/schedules?open=" + encodeURIComponent(r.schedule_id ?? "")}>{r.schedule}</a></td><td>{r.where_name}</td></tr>)}</tbody>
        </table></div>}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <DateRange label="How far ahead" ahead value={range} choices={RANGES}
            onChange={(v) => setF({ range: v.key === "next7" ? "" : v.key, from: v.key === "custom" ? v.from ?? "" : "", to: v.key === "custom" ? v.to ?? "" : "" })} />
          <span className="cc-list-search"><TextInput type="search" aria-label="Search upcoming runs" placeholder="Search schedules, agents, run as" value={f.q ?? ""} onChange={(e) => setF({ q: e.target.value })} /></span>
          {places.length > 1 && <ChoiceFilter label="Runs on" value={choicesOf(f.where)} onChange={(v) => setF({ where: choiceText(v) })} options={places} />}
          <ChoiceFilter label="Mark" value={choicesOf(f.mark)} onChange={(v) => setF({ mark: choiceText(v) })} options={MARKS} />
          <label className={"cc-chip st-check-line" + (f.waits === "1" ? " is-on" : "")}><input type="checkbox" checked={f.waits === "1"} onChange={(e) => setF({ waits: e.target.checked ? "1" : "", source: "" })} /> Workflow waits</label>
          {f.waits === "1" && <ChoiceFilter label="Source" value={choicesOf(f.source)} onChange={(v) => setF({ source: choiceText(v) })} options={SOURCES} />}
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools">
          <Button kind="plain" onClick={exportCsv}>Export CSV</Button>
          <RefreshButton onClick={load} />
        </div>
      </div>
      <FilterSummary table="Upcoming runs" shown={data?.total ?? null} noun={["run", "runs"]} chips={chips} onClear={() => filters.reset(["range", "from", "to"])} />
      {!data && !error && <p className="cc-none" role="status">Loading…</p>}
      {data && <div className="cc-list-panel"><div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Upcoming runs">
          <thead><tr><th scope="col">Time</th><th scope="col">Agent</th><th scope="col">Schedule</th><th scope="col">Runs on</th><th scope="col">Priority</th>
            <th scope="col">Run as</th><th scope="col">Mark</th><th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>{items.map((r) => {
            const pill = r.mark ? MARK_PILL[r.mark] : clash(r) ? ["Same time", "pending"] : null;
            const why = [r.reason, r.moved_from ? "moved from " + time(r.moved_from) : "", r.moves_to ? "moves to " + time(r.moves_to) : "", r.by ? "by " + r.by : ""].filter(Boolean).join(" · ");
            return <tr key={(r.schedule_id ?? r.workflow_run_id) + "@" + r.at} className="is-static">
              <td>{time(r.at)}</td>
              <td className="cc-clip" title={r.bot_path}><strong>{name(r.bot_path)}</strong></td>
              <td className="cc-clip">{r.source === "workflow" ? <a href="#/workflows" title={"Workflow run " + r.workflow_run_id}>Wait step{r.stage ? ": " + r.stage : ""}</a>
                : <a href={"#/schedules?open=" + encodeURIComponent(r.schedule_id ?? "")}>{r.schedule}</a>}</td>
              <td className="cc-clip">{r.source === "workflow" ? "" : r.where_name}</td>
              <td>{r.priority ?? ""}</td>
              <td>{r.run_as ?? ""}</td>
              <td title={why || undefined}>{pill ? <span className={"cc-pill is-" + pill[1]}><span className="cc-pill-dot" />{pill[0]}</span> : null}{why ? <span className="cc-none"> {why}</span> : null}</td>
              <td className="cc-list-menu">{r.source === "schedule" && <RowMenu label={"Actions for " + (r.schedule ?? "") + " at " + time(r.at)} items={rowMenu(r)} />}</td>
            </tr>; })}</tbody>
        </table>
        {!items.length && <p className="cc-none">{chips.length ? "No runs match the filters." : "No runs in this period."}</p>}
      </div>
      <Pager total={data.total} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize}
        note={(data.more ? "only the first " + data.total + " runs are worked out; choose a shorter range · " : "") + "refreshes every minute"} /></div>}
      {ask && <ChangeRun api={api} ask={ask} manage={manage} onClose={() => setAsk(null)} onDone={(t) => { notice(t); setAsk(null); load(); }} />}
    </section>
  );
}

/** U3: skip or move one run (with a reason, a move checked for overlaps first), undo that, or pause the schedule; asked first. */
function ChangeRun({ api, ask, manage, onClose, onDone }: { api: CrApi; ask: Ask; manage: boolean; onClose: () => void; onDone: (t: string) => void }) {
  const { kind, r } = ask;
  const [reason, setReason] = useState("");
  const [to, setTo] = useState(() => localInput(new Date(new Date(r.at).getTime() + 3_600_000).toISOString()));
  const [overlaps, setOverlaps] = useState<string[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const sid = r.schedule_id ?? "";
  const title = { skip: "Skip one run", move: "Move one run", undo: "Undo the change", pause: "Pause the schedule" }[kind];
  const go = async () => {
    setBusy(true); setError(null);
    try {
      if (kind === "skip") { await api.changeScheduleRun(sid, { change: "skip", at: r.at, reason: reason.trim() || undefined }); onDone("Skipped the run of " + r.schedule + " at " + time(r.at) + "."); }
      else if (kind === "move") {
        const when = new Date(to);
        if (isNaN(when.getTime())) { setError("Pick the new time."); return; }
        if (overlaps === null) {
          const c = await api.changeScheduleRun(sid, { change: "move", at: r.at, to: when.toISOString(), check: true });
          const found = (c.conflicts ?? []).map((x) => x.schedule + " at " + time(x.theirs_at));
          if (found.length) { setOverlaps(found); return; }
        }
        await api.changeScheduleRun(sid, { change: "move", at: r.at, to: when.toISOString(), reason: reason.trim() || undefined });
        onDone("Moved the run of " + r.schedule + " to " + time(when.toISOString()) + ".");
      }
      else if (kind === "undo") { await api.undoScheduleRunChange(sid, r.change_id ?? ""); onDone("The run of " + r.schedule + " is back at its own time."); }
      else { await api.setScheduleEnabled(sid, false); onDone("Paused " + r.schedule + ". Enable it again in Schedules."); }
    } catch (e) { setError(message(e)); } finally { setBusy(false); }
  };
  return (
    <Dialog open title={title} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind={kind === "pause" ? "danger" : "primary"} disabled={busy || !manage || (kind !== "undo" && kind !== "pause" && reason.trim().length > 500)} onClick={go}>
        {kind === "move" && overlaps?.length ? "Move anyway" : title.split(" ")[0]}</Button></>}>
      <p>{kind === "pause" ? "Pause " + r.schedule + "? None of its runs start until it is enabled again in Schedules."
        : kind === "undo" ? "Put the run of " + r.schedule + " back at its own time (" + time(r.moved_from ?? r.at) + ")?"
        : (kind === "skip" ? "Skip" : "Move") + " the run of " + r.schedule + " at " + time(r.at) + "? The schedule's timing stays as it is."}</p>
      {kind === "move" && <Field label="New time">{(id) => <TextInput id={id} type="datetime-local" value={to} onChange={(e) => { setTo(e.target.value); setOverlaps(null); }} />}</Field>}
      {(kind === "skip" || kind === "move") && <Field label="Reason (kept in the schedule's history)">{(id) => <TextInput id={id} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} />}</Field>}
      {overlaps && overlaps.length > 0 && <p className="st-alert" role="alert">At the new time it overlaps on the same runner or pool: {overlaps.join(", ")}.</p>}
      {error && <p className="st-alert" role="alert">{error}</p>}
    </Dialog>
  );
}
