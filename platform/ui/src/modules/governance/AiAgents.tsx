import "./consoleApi";
import { useCallback, useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { AiAgentDetail } from "./consoleApi";
import { Button, DateRange, HelpButton, PageError, Pager, TextInput, addressQuery, rangeDays, useListState, usePersistent, useRowsPerPage, type DateRangeValue, type HelpTopic } from "../../components";
import { CloseView, RefreshButton, rowClick } from "../../console/ListParts";
import { govCost } from "./Governance";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import { listDay, listTime } from "../../components/time";
import { takeFocus } from "../../components/takeFocus";

/**
 * Monitor > AI agents (Phase 4.13, without evaluation scores): each live agent with AI agent steps, with its folder,
 * steps, model connection, runs and success rate, AI calls, tokens, cost, people's feedback on its answers, its last run
 * and its code analysis findings over a period (30 days unless chosen). A click opens a panel with the same figures
 * per AI agent step and the latest feedback comments. The list pattern of AI governance; no new design.
 */
const n = (v?: number | null) => Number(v ?? 0).toLocaleString();
const count = (v: number, one: string) => n(v) + " " + one + (v === 1 ? "" : "s");
const findingsText = (f: { errors: number; warnings: number }) => count(f.errors, "error") + ", " + count(f.warnings, "warning");
const rate = (v: number | null) => v == null ? "—" : Math.round(v * 100) + "%";
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const connections = (c: string[]) => c.map((x) => x || "Default model").join(", ") || "—";
const PERIOD_DAYS: Record<string, number> = { "7d": 7, "30d": 30, "90d": 90, "365d": 365 };
const STATUS: Record<string, string> = { success: "Succeeded", failed: "Failed", stopped: "Stopped", running: "Running", queued: "Queued" };

const HELP: HelpTopic = { title: "AI agents", about: "Each live agent that has AI agent steps, with how it did over the period and what people said about its answers.",
  items: [
    { name: "Which agents", text: "Agents whose live version has at least one AI agent step, in folders you may see." },
    { name: "Success rate", text: "Of the runs that ended in the period, the share that succeeded. Stopped runs are not counted." },
    { name: "AI calls, tokens and cost", text: "Every AI model call of the agent's runs in the period, including its AI agents' tool runs. Cost comes from the model connections' prices; different currencies are shown side by side." },
    { name: "Feedback", text: "Thumbs up and down people gave its AI agent steps' answers in the run view." },
    { name: "Findings", text: "Code analysis errors and warnings of the live version." },
    { name: "A step's figures", text: "Click an agent: each AI agent step with its model, tools, limits, its own AI calls, the runs it took part in, the failures there, and the latest comments." },
  ] };

const COLS: [string, string | null][] = [["Agent", "name"], ["Folder", "folder"], ["AI steps", null], ["Model connection", null], ["Runs", "runs"], ["Success rate", "success_rate"],
  ["AI calls", "ai_calls"], ["Tokens", "tokens"], ["Cost", "cost"], ["Feedback", "feedback"], ["Last run", "last_run"], ["Findings", null]];
const NUM = ["Runs", "Success rate", "AI calls", "Tokens", "Cost"];
/** Shown on wide screens only (above 1440 px): the agent's own panel has them, and the list fits a laptop without them. */
const WIDE = ["AI steps", "Tokens", "Feedback"];

export function AiAgentsPage({ api, onNotice, permissions }: { api: CrApi; onNotice?: (t: string) => void; permissions?: string[] }) {
  // without the signed-in person's permissions (a page test) everything shows; the server checks each call anyway
  const canExport = !permissions || permissions.includes("audit.export");
  const [stored, setStored] = usePersistent<DateRangeValue>("ai-agents.range", { key: "30d" });
  // monitor review AG8: the period, search, sort and page in the address
  const list = useListState({ page: "ai-agents", keys: ["range", "q", "sort", "page"], defaults: { range: "30d" }, text: ["q"],
    initial: addressQuery().has("range") ? {} : { range: stored.key } });
  const f = list.values;
  const range: DateRangeValue = { key: (PERIOD_DAYS[f.range] ? f.range : "30d") as DateRangeValue["key"] };
  useEffect(() => { if (range.key !== stored.key) setStored(range); }, [f.range]);   // eslint-disable-line react-hooks/exhaustive-deps
  // the period as whole days, as the server counts it back from now
  const days = PERIOD_DAYS[range.key] ?? rangeDays(range) ?? 30;
  const [size, setSize] = useRowsPerPage("ai-agents", 50);
  const [data, setData] = useState<Awaited<ReturnType<CrApi["aiAgents"]>> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const params = useCallback(() => {
    const p: Record<string, string> = {};
    if (f.q?.trim()) p.q = f.q.trim();
    if (f.sort) p.sort = f.sort;
    return p;
  }, [f.q, f.sort]);
  const load = useCallback(() => api.aiAgents(days, { ...params(), limit: String(size), offset: String((list.page - 1) * size) })
    .then((r) => { setData(r); setError(null); }, (e) => setError(message(e))), [api, days, params, size, list.page]);
  useEffect(() => { const t = setTimeout(load, 200); return () => clearTimeout(t); }, [load]);
  const rows = data?.agents ?? null;
  const total = data ? (typeof data.total === "number" ? data.total : data.agents.length) : 0;
  const sums = data?.sums;
  const sum = (k: "runs" | "ai_calls") => sums ? sums[k] : (rows ?? []).reduce((a, r) => a + r[k], 0);
  const cost = sums?.cost ?? (rows ?? []).reduce<Record<string, number>>((a, r) => { for (const [c, v] of Object.entries(r.cost ?? {})) a[c] = Math.round(((a[c] ?? 0) + v) * 1e6) / 1e6; return a; }, {});
  const up = sums?.feedback.up ?? (rows ?? []).reduce((a, r) => a + r.feedback.up, 0), down = sums?.feedback.down ?? (rows ?? []).reduce((a, r) => a + r.feedback.down, 0);
  const figures: [string, string][] = [[n(total), "Live AI agents"], [n(sum("runs")), "Runs"], [n(sum("ai_calls")), "AI calls"], [govCost(cost), "Cost (from the connections' prices)"],
    [n(up) + " / " + n(down), "Feedback up / down"]];
  const exportCsv = async () => {
    try {
      const text = await api.aiAgentsCsv(days, params());
      const a = document.createElement("a");
      a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
      a.download = "ai-agents.csv"; document.body.appendChild(a); a.click(); a.remove();
      onNotice?.("Exported the AI agents list (the export is recorded).");
    } catch (e) { setError(message(e)); }
  };
  const head = (label: string, k: string | null) => {
    const cls = [NUM.includes(label) ? "cc-num" : "", WIDE.includes(label) ? "cc-wide-only" : ""].filter(Boolean).join(" ") || undefined;
    if (!k) return <th key={label} scope="col" className={cls}>{label}</th>;
    const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
    return <th key={label} scope="col" className={cls} aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
      <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label.toLowerCase()}
        onClick={() => list.set({ sort: on && !desc ? "-" + k : on ? "" : k })}>{label}</button></th>;
  };
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-aiagents-title">
      <header className="cc-list-head">
        <PageTitle id="cc-aiagents-title" name="AI agents" />
        <HelpButton topic={HELP} /><PageIntro k="page:ai-agents" />
        {rows && <span className="cc-list-count">{n(total)} live AI agent{total === 1 ? "" : "s"}</span>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <DateRange label="Period" value={range} onChange={(v) => list.set({ range: v.key })} choices={["7d", "30d", "90d", "365d"]} />
          <span className="cc-list-search"><TextInput type="search" aria-label="Search AI agents" placeholder="Search name or folder" value={f.q ?? ""} onChange={(e) => list.set({ q: e.target.value })} /></span>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools">
          {canExport && <Button kind="plain" onClick={exportCsv}>Export CSV</Button>}
          <RefreshButton onClick={load} />
        </div>
      </div>
      {!rows && !error && <p className="st-muted" role="status">Loading…</p>}
      {rows && <>
        <div className="cc-sums" role="group" aria-label="Figures">{figures.map(([v, l]) => <div key={l} className="cc-sum is-static"><strong>{v}</strong><span>{l}</span></div>)}</div>
        <div className="cc-list-panel"><div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="AI agents">
            <thead><tr>{COLS.map(([h, k]) => head(h, k))}</tr></thead>
            <tbody>
              {rows.map((r) => <tr key={r.path} className={open === r.path ? "is-selected" : undefined} title="Open this agent's steps" onClick={rowClick(() => setOpen(r.path))}>
                <td><button type="button" className="cc-link" onClick={() => setOpen(r.path)}>{r.name}</button></td>
                <td className="cc-clip cc-cap" title={r.folder || undefined}>{r.folder || "—"}</td><td className="cc-wide-only">{r.steps.length}</td><td className="cc-clip" title={connections(r.connections)}>{connections(r.connections)}</td>
                <td className="cc-num">{n(r.runs)}</td><td className="cc-num">{rate(r.success_rate)}</td><td className="cc-num">{n(r.ai_calls)}</td>
                <td className="cc-num cc-wide-only">{n(r.input_tokens + r.output_tokens)}</td><td className="cc-num">{govCost(r.cost)}</td>
                <td className="cc-wide-only"><span aria-label={r.feedback.up + " up, " + r.feedback.down + " down"}>{"+" + r.feedback.up + " / −" + r.feedback.down}</span></td>
                <td>{r.last_run ? <a className="cc-link" href={"#/activity?run=" + encodeURIComponent(r.last_run.id)} onClick={(e) => e.stopPropagation()}>
                  {(STATUS[r.last_run.status] ?? r.last_run.status) + ", " + listDay(r.last_run.created)}</a> : "—"}</td>
                <td>{r.findings ? (r.findings.errors + r.findings.warnings ? findingsText(r.findings) : "None") : "—"}</td>
              </tr>)}
              {!rows.length && <tr className="is-static"><td colSpan={12} className="cc-none">{f.q ? "No AI agent matches the search." : "No live agent has AI agent steps, or none in folders you may see."}</td></tr>}
            </tbody>
          </table>
        </div>
        <Pager total={total} page={list.page} size={size} onPage={list.setPage} onSize={setSize} /></div>
      </>}
      {open && <AiAgentPanel api={api} path={open} days={days} onClose={() => setOpen(null)} />}
    </section>
  );
}

/** One AI agent: each AI agent step's model, tools, limits and figures, then the latest feedback comments. */
function AiAgentPanel({ api, path, days, onClose }: { api: CrApi; path: string; days: number; onClose: () => void }) {
  const [d, setD] = useState<AiAgentDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    let stop = false;
    setD(null); setError(null);
    api.aiAgent(path, days).then((x) => { if (!stop) setD(x); }, (e) => { if (!stop) setError(message(e)); });
    return () => { stop = true; };
  }, [api, path, days]);
  useEffect(() => {
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") onClose(); };
    window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key);
  }, [onClose]);
  const limits = (s: AiAgentDetail["step_details"][number]) => [s.max_steps != null ? count(s.max_steps, "model turn") : "", s.max_tokens_total != null ? n(s.max_tokens_total) + " tokens" : "",
    s.max_duration_seconds ? s.max_duration_seconds + " s" : ""].filter(Boolean).join(", ") || "Defaults";
  return (
    <aside className="cc-run-panel" ref={takeFocus} tabIndex={-1} role="dialog" aria-modal="false" aria-label={"AI agent " + (d?.name ?? path)}>
      <div className="cc-run-head">
        <h2>{d?.name ?? path}</h2>
        <span className="ov-fill" />
        <CloseView onClick={onClose} />
      </div>
      <div className="cc-run-body">
        {error && <PageError text={error} />}
        {!d && !error && <p className="cc-none" role="status">Loading…</p>}
        {d && <>
          <dl className="cc-facts cc-facts-wide">
            <dt>Agent</dt><dd>{d.path} (version {d.version})</dd>
            <dt>Period</dt><dd>Last {d.days} days (comments too)</dd>
            <dt>Runs</dt><dd>{n(d.runs)} ({rate(d.success_rate)} succeeded)</dd>
            <dt>AI calls</dt><dd>{n(d.ai_calls)} · {n(d.input_tokens + d.output_tokens)} tokens · {govCost(d.cost)}</dd>
            <dt>Feedback</dt><dd>{d.feedback.up} up, {d.feedback.down} down</dd>
            <dt>Findings</dt><dd>{d.findings ? findingsText(d.findings) : "Not analysed"}</dd>
          </dl>
          <h3 className="cc-aiagent-h">AI agent steps <span className="cc-none">(runs of version {d.steps_version ?? d.version} that ended)</span></h3>
          <table className="cc-list-table cc-aiagent-steps" aria-label="AI agent steps">
            <thead><tr><th scope="col">Step</th><th scope="col">Model</th><th scope="col">Tools</th><th scope="col">Limits</th><th scope="col" className="cc-num">Runs</th>
              <th scope="col" className="cc-num">Success</th><th scope="col" className="cc-num">AI calls</th><th scope="col" className="cc-num">Tokens</th><th scope="col" className="cc-num">Cost</th><th scope="col">Feedback</th></tr></thead>
            <tbody>{d.step_details.map((s) => <tr key={s.step_id} className="is-static">
              <td className="ui-mono">{s.step_id}</td>
              <td className="cc-clip" title={[s.connection, s.provider, s.model].filter(Boolean).join(" · ") || undefined}>{s.connection || s.model || "Default model"}</td>
              <td>{s.tools}{s.sensitive_tools ? " (" + s.sensitive_tools + (s.sensitive_tools === 1 ? " needs" : " need") + " approval)" : ""}</td><td>{limits(s)}</td>
              <td className="cc-num">{n(s.runs)}</td><td className="cc-num">{rate(s.success_rate)}</td><td className="cc-num">{n(s.ai_calls)}</td>
              <td className="cc-num">{n(s.input_tokens + s.output_tokens)}</td><td className="cc-num">{govCost(s.cost)}</td><td>{"+" + s.feedback.up + " / −" + s.feedback.down}</td>
            </tr>)}</tbody>
          </table>
          <h3 className="cc-aiagent-h">Latest feedback comments</h3>
          {d.comments.length ? <ul className="cc-aiagent-comments" aria-label="Latest feedback comments">
            {d.comments.map((c, i) => <li key={i}><span className={"cc-aiagent-rating" + (c.rating > 0 ? " is-up" : " is-down")}>{c.rating > 0 ? "Up" : "Down"}</span>
              <span>{c.comment}</span>
              <span className="cc-none">{listTime(c.ts)} · {c.username}{c.step_id ? " · step " + c.step_id : ""}
                {c.run_id ? <> · <a className="cc-link" href={"#/activity?run=" + encodeURIComponent(c.run_id)}>run</a></> : null}</span></li>)}
          </ul> : <p className="cc-none">No comments yet. People add them with the thumbs on an AI agent step's answer in the run view.</p>}
        </>}
      </div>
    </aside>
  );
}
