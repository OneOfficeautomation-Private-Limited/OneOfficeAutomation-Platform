import "./consoleApi";
import { useCallback, useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { AiAgentDetail, AiAgentRow } from "./consoleApi";
import { DateRange, HelpButton, PageError, rangeDays, usePersistent, type DateRangeValue, type HelpTopic } from "../../components";
import { CloseView, RefreshButton, costText, rowClick } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";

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

export function AiAgentsPage({ api }: { api: CrApi }) {
  const [range, setRange] = usePersistent<DateRangeValue>("ai-agents.range", { key: "30d" });
  // the period as whole days, as the server counts it back from now
  const days = PERIOD_DAYS[range.key] ?? rangeDays(range) ?? 30;
  const [rows, setRows] = useState<AiAgentRow[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const load = useCallback(() => api.aiAgents(days).then((r) => { setRows(r.agents); setError(null); }, (e) => setError(message(e))), [api, days]);
  useEffect(() => { load(); }, [load]);
  const sum = (k: "runs" | "ai_calls") => (rows ?? []).reduce((a, r) => a + r[k], 0);
  const cost = (rows ?? []).reduce<Record<string, number>>((a, r) => { for (const [c, v] of Object.entries(r.cost ?? {})) a[c] = Math.round(((a[c] ?? 0) + v) * 1e6) / 1e6; return a; }, {});
  const up = (rows ?? []).reduce((a, r) => a + r.feedback.up, 0), down = (rows ?? []).reduce((a, r) => a + r.feedback.down, 0);
  const figures: [string, string][] = [[n(rows?.length), "Live AI agents"], [n(sum("runs")), "Runs"], [n(sum("ai_calls")), "AI calls"], [costText(cost), "Cost (from the connections' prices)"],
    [n(up) + " / " + n(down), "Feedback up / down"]];
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-aiagents-title">
      <header className="cc-list-head">
        <PageTitle id="cc-aiagents-title" name="AI agents" />
        <HelpButton topic={HELP} /><PageIntro k="page:ai-agents" />
        {rows && <span className="cc-list-count">{n(rows.length)} live AI agent{rows.length === 1 ? "" : "s"}</span>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <DateRange label="Period" value={range} onChange={setRange} choices={["7d", "30d", "90d", "365d"]} />
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools"><RefreshButton onClick={load} /></div>
      </div>
      {!rows && !error && <p className="st-muted" role="status">Loading…</p>}
      {rows && <>
        <div className="cc-sums" role="group" aria-label="Figures">{figures.map(([v, l]) => <div key={l} className="cc-sum is-static"><strong>{v}</strong><span>{l}</span></div>)}</div>
        <div className="cc-list-panel"><div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="AI agents">
            <thead><tr>{["Agent", "Folder", "AI steps", "Model connection", "Runs", "Success rate", "AI calls", "Tokens", "Cost", "Feedback", "Last run", "Findings"].map((h) =>
              <th key={h} scope="col" className={["Runs", "Success rate", "AI calls", "Tokens", "Cost"].includes(h) ? "cc-num" : undefined}>{h}</th>)}</tr></thead>
            <tbody>
              {rows.map((r) => <tr key={r.path} className={open === r.path ? "is-selected" : undefined} title="Open this agent's steps" onClick={rowClick(() => setOpen(r.path))}>
                <td><button type="button" className="cc-link" onClick={() => setOpen(r.path)}>{r.name}</button></td>
                <td>{r.folder || "—"}</td><td>{r.steps.length}</td><td className="cc-clip" title={connections(r.connections)}>{connections(r.connections)}</td>
                <td className="cc-num">{n(r.runs)}</td><td className="cc-num">{rate(r.success_rate)}</td><td className="cc-num">{n(r.ai_calls)}</td>
                <td className="cc-num">{n(r.input_tokens + r.output_tokens)}</td><td className="cc-num">{costText(r.cost)}</td>
                <td><span aria-label={r.feedback.up + " up, " + r.feedback.down + " down"}>{"+" + r.feedback.up + " / −" + r.feedback.down}</span></td>
                <td>{r.last_run ? <a className="cc-link" href={"#/activity?run=" + encodeURIComponent(r.last_run.id)} onClick={(e) => e.stopPropagation()}>
                  {(STATUS[r.last_run.status] ?? r.last_run.status) + ", " + new Date(r.last_run.created).toLocaleDateString()}</a> : "—"}</td>
                <td>{r.findings ? (r.findings.errors + r.findings.warnings ? findingsText(r.findings) : "None") : "—"}</td>
              </tr>)}
              {!rows.length && <tr className="is-static"><td colSpan={12} className="cc-none">No live agent has AI agent steps, or none in folders you may see.</td></tr>}
            </tbody>
          </table>
        </div></div>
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
    <aside className="cc-run-panel" role="dialog" aria-modal="false" aria-label={"AI agent " + (d?.name ?? path)}>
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
            <dt>Period</dt><dd>Last {d.days} days</dd>
            <dt>Runs</dt><dd>{n(d.runs)} ({rate(d.success_rate)} succeeded)</dd>
            <dt>AI calls</dt><dd>{n(d.ai_calls)} · {n(d.input_tokens + d.output_tokens)} tokens · {costText(d.cost)}</dd>
            <dt>Feedback</dt><dd>{d.feedback.up} up, {d.feedback.down} down</dd>
            <dt>Findings</dt><dd>{d.findings ? findingsText(d.findings) : "Not analysed"}</dd>
          </dl>
          <h3 className="cc-aiagent-h">AI agent steps</h3>
          <table className="cc-list-table cc-aiagent-steps" aria-label="AI agent steps">
            <thead><tr><th scope="col">Step</th><th scope="col">Model</th><th scope="col">Tools</th><th scope="col">Limits</th><th scope="col" className="cc-num">Runs</th>
              <th scope="col" className="cc-num">Success</th><th scope="col" className="cc-num">AI calls</th><th scope="col" className="cc-num">Tokens</th><th scope="col" className="cc-num">Cost</th><th scope="col">Feedback</th></tr></thead>
            <tbody>{d.step_details.map((s) => <tr key={s.step_id} className="is-static">
              <td className="ui-mono">{s.step_id}</td>
              <td className="cc-clip" title={[s.connection, s.provider, s.model].filter(Boolean).join(" · ") || undefined}>{s.connection || s.model || "Default model"}</td>
              <td>{s.tools}{s.sensitive_tools ? " (" + s.sensitive_tools + (s.sensitive_tools === 1 ? " needs" : " need") + " approval)" : ""}</td><td>{limits(s)}</td>
              <td className="cc-num">{n(s.runs)}</td><td className="cc-num">{rate(s.success_rate)}</td><td className="cc-num">{n(s.ai_calls)}</td>
              <td className="cc-num">{n(s.input_tokens + s.output_tokens)}</td><td className="cc-num">{costText(s.cost)}</td><td>{"+" + s.feedback.up + " / −" + s.feedback.down}</td>
            </tr>)}</tbody>
          </table>
          <h3 className="cc-aiagent-h">Latest feedback comments</h3>
          {d.comments.length ? <ul className="cc-aiagent-comments" aria-label="Latest feedback comments">
            {d.comments.map((c, i) => <li key={i}><span className={"cc-aiagent-rating" + (c.rating > 0 ? " is-up" : " is-down")}>{c.rating > 0 ? "Up" : "Down"}</span>
              <span>{c.comment}</span>
              <span className="cc-none">{new Date(c.ts).toLocaleString()} · {c.username}{c.step_id ? " · step " + c.step_id : ""}
                {c.run_id ? <> · <a className="cc-link" href={"#/activity?run=" + encodeURIComponent(c.run_id)}>run</a></> : null}</span></li>)}
          </ul> : <p className="cc-none">No comments yet. People add them with the thumbs on an AI agent step's answer in the run view.</p>}
        </>}
      </div>
    </aside>
  );
}
