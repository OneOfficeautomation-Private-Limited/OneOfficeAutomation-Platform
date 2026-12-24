import "./consoleApi";
import { useCallback, useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { GovCall, AiGovernance } from "./consoleApi";
import { Button, ChoiceFilter, DateRange, Dialog, FilterSummary, HelpButton, Pager, Select, TextInput, addressQuery, chipsOf, choiceParam, choiceText, choicesOf, periodChip, rangeFrom,
  rangeParams, usePersistent, useListState, useRowsPerPage, type DateRangeValue, type HelpTopic, PageError } from "../../components";
import { RefreshButton, rowClick } from "../../console/ListParts";
import { PageIntro } from "../../shell/PageIntro";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import { listTime } from "../../components/time";
import { enumWord } from "../../studio/enumWords";

/**
 * Monitor > AI governance (prompt logs and audit, reviewed 31 Oct 2026; review round 2, 1 Nov 2026). Monitor review
 * (22 Dec 2026): every figure and list keeps to the folders the person may see (AG1); the calls list is paged on the
 * server with its filters, sort and page in the address (AG6, AG8); the CSV export is made on the server with
 * audit.export (AG2); the logging state is shown and logged prompts open only with ai_prompts.view (AG3); masking reads
 * "Email 2, Name 1" (AG4); costs per the currency kept with each call (AG5); outcomes and error rate (AG7); a guardrails
 * tab (AG10), By person, and a budget tab (AG9).
 */
const agentName = (p?: string | null) => (p ?? "").split("/").pop()!.replace(/\.flow\.json$/, "");
const n = (v?: number | null) => Number(v ?? 0).toLocaleString();
const pct = (v?: number | null) => v == null ? "—" : (Math.round(v * 1000) / 10) + "%";
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const money = (v: number) => v.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 4 });
/** Cost per currency; "" is a currency not known (a call recorded before connections named one), kept apart. */
export const govCost = (cost?: Record<string, number> | null) =>
  Object.entries(cost ?? {}).map(([c, v]) => c ? c + " " + money(v) : money(v) + " (unknown currency)").join(" + ") || "—";
const kindName = (k: string) => { const s = k.replace(/_/g, " ").toLowerCase().trim(); return s ? s[0].toUpperCase() + s.slice(1) : s; };
/** AG4: what was masked, as "Email 2, Name 1" (older calls kept a list of kinds). */
export function maskedText(m: GovCall["masked"]): string {
  if (!m) return "";
  if (typeof m === "string") { try { return maskedText(JSON.parse(m)); } catch { return m; } }
  if (Array.isArray(m)) return m.map((k) => kindName(String(k))).join(", ");
  return Object.entries(m).map(([k, v]) => kindName(k) + " " + v).join(", ");
}
/** The AI steps' approvals in the Task inbox (AG10); a link only for people who see every task there. */
const APPROVALS_LINK = "#/inbox?tab=completed&all=1&q=" + encodeURIComponent("AI agent: allow");
type Approvals = NonNullable<NonNullable<AiGovernance["guardrails"]>["approvals"]>;
function approvalSums(a: Approvals) {
  const sums: [number, string][] = [[a.asked, "Approvals AI steps asked for"], [a.refused, "Approvals refused"], [a.unanswered, "Approvals not answered"]];
  return sums.map(([v, label]) => a.tasks_link
    ? <a key={label} className="cc-sum" href={APPROVALS_LINK}><strong>{n(v)}</strong><span>{label}</span></a>
    : <div key={label} className="cc-sum is-static"><strong>{n(v)}</strong><span>{label}</span></div>);
}
const toolsText = (t: GovCall["tool_calls"]) => { if (!t) return ""; if (Array.isArray(t)) return t.join(", "); try { const v = JSON.parse(t); return Array.isArray(v) ? v.join(", ") : t; } catch { return t; } };
const OUTCOMES: [string, string][] = [["success", "Succeeded"], ["failed", "Failed"], ["blocked", "Blocked"]];
const OUTCOME_PILL: Record<string, string> = { success: "success", failed: "failed", blocked: "stopped" };
type Tab = "calls" | "agents" | "people" | "models" | "guardrails" | "budget";
const KEYS = ["range", "from", "to", "q", "outcome", "model", "agent", "connection", "user", "purpose", "folder", "tab", "sort", "page"] as const;
const FILTERS = ["q", "outcome", "model", "agent", "connection", "user", "purpose", "folder"];
const SORTABLE: [string, string | null][] = [["Event time", "ts"], ["Agent", "agent"], ["User", "user"], ["Purpose", "purpose"], ["Model", "model"], ["Outcome", "outcome"],
  ["Tokens", "tokens"], ["Cost", "cost"], ["Masked", null], ["Tools used", null], ["Fingerprint", null]];
/** Shown on wide screens only (above 1440 px); Export CSV always has them. */
const WIDE = ["Tools used", "Fingerprint"];
/** What a call was for, in words: studio_assistant reads Studio assistant; a skill keeps its own name after its kind. */
export const purposeText = (p?: string | null) => { const [kind, ...rest] = (p ?? "").split(":"); return kind ? enumWord(kind) + (rest.length ? ": " + rest.join(":") : "") : ""; };

const HELP: HelpTopic = { title: "AI governance", about: "Every AI model call made by agents and services, in the folders you may see: which model, how many tokens, "
  + "how it ended, what was masked and which tools the AI used. Prompts are kept only as a fingerprint unless full logging is on.",
  items: [
    { name: "Period", text: "Pick the last 7, 30 or 90 days, the last year, a month or dates you choose; the figures and lists cover that period. The address keeps the period and filters." },
    { name: "Folders", text: "You see the calls of agents in folders you may view. Calls made outside a run (the AI gateway, One Chat, the Studio assistant) are shown to people who may see every folder." },
    { name: "Outcome", text: "Succeeded, Failed (the model or its connection gave an error) or Blocked (a guardrail, budget or call limit stopped it). The error rate is the share that failed." },
    { name: "Calls with personal data masked", text: "Calls where personal data was hidden from the model before it was sent, with what was hidden, such as Email 2, Name 1." },
    { name: "Calls", text: "One line per call, newest first, a page at a time. Click a column title to sort; click a call to open the run that made it." },
    { name: "Fingerprint", text: "A fingerprint (SHA-256) of the prompt, so the same prompt can be recognised without the prompt itself being kept." },
    { name: "Full logging", text: "When an administrator turns on full AI logging, the masked prompt and answer of each call are kept for the days set in Settings. Only people with the See prompt content permission can open them; each look is recorded." },
    { name: "By agent, By person, By model", text: "Calls, outcomes, tokens and cost. The top 20 are listed, the rest in one row. Click a row to see its calls." },
    { name: "Guardrails", text: "Calls blocked, personal data masked by kind, agent steps a guardrail stopped, and approvals AI agent steps asked for in the Task inbox: how many were asked, refused and not answered. Policies sets the guardrails." },
    { name: "Budget", text: "This month's use of each model connection with a token budget: share used, the forecast to the month's end at this pace, money spent and models that retire soon. Budget months run in UTC." },
    { name: "Export CSV", text: "Saves every call the filters find over the whole period (up to 100,000) as a CSV file. Needs the Export audit records permission; the export is recorded." },
  ] };

export function Governance({ api, onNotice, permissions }: { api: CrApi; onNotice: (t: string) => void; permissions?: string[] }) {
  // without the signed-in person's permissions (a page test) everything shows; the server checks each call anyway
  const canExport = !permissions || permissions.includes("audit.export");
  const [stored, setStored] = usePersistent<DateRangeValue>("governance.range", { key: "30d" });
  const list = useListState({ page: "governance", keys: KEYS, defaults: { range: "30d", tab: "calls" }, text: ["q", "folder"],
    initial: addressQuery().has("range") ? {} : { range: stored.key, from: stored.key === "custom" ? stored.from ?? "" : "", to: stored.key === "custom" ? stored.to ?? "" : "" } });
  const f = list.values;
  const range = rangeFrom(f.range, f.from, f.to, { key: "30d" });
  useEffect(() => { if (range.key !== stored.key || (range.from ?? "") !== (stored.from ?? "") || (range.to ?? "") !== (stored.to ?? "")) setStored(range); }, [f.range, f.from, f.to]);   // eslint-disable-line react-hooks/exhaustive-deps
  const tab = (f.tab || "calls") as Tab;
  const [size, setSize] = useRowsPerPage("governance", 50);
  const [g, setG] = useState<AiGovernance | null>(null);
  const [calls, setCalls] = useState<{ calls: GovCall[]; total: number } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [more, setMore] = useState(() => !!(f.connection || f.purpose || f.folder || f.user));
  const [content, setContent] = useState<{ call: GovCall; text: { prompt?: string; answer?: string } | null } | null>(null);

  const filterKey = ["range", "from", "to", ...FILTERS].map((k) => f[k]).join("\u0001");
  const params = useCallback(() => {
    const p: Record<string, string> = { ...rangeParams(range) };
    for (const k of FILTERS) if (f[k]?.trim()) p[k] = k === "outcome" ? choiceParam(f[k]) : f[k].trim();
    return p;
  }, [filterKey]);   // eslint-disable-line react-hooks/exhaustive-deps
  const loadFigures = useCallback(async () => { try { setG(await api.governance(params())); setError(null); } catch (e) { setError(message(e)); } }, [api, params]);
  const offset = (list.page - 1) * size;
  const loadCalls = useCallback(async () => {
    try { setCalls(await api.aiCalls({ ...params(), ...(f.sort ? { sort: f.sort } : {}), limit: String(size), offset: String(offset) })); setError(null); }
    catch (e) { setError(message(e)); }
  }, [api, params, f.sort, size, offset]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { const t = setTimeout(loadFigures, 250); return () => clearTimeout(t); }, [loadFigures]);
  useEffect(() => { const t = setTimeout(loadCalls, 250); return () => clearTimeout(t); }, [loadCalls]);
  const refresh = () => { loadFigures(); loadCalls(); };

  const t = g?.totals ?? {};
  const logging = g?.logging;
  const show = (patch: Record<string, string>) => list.set({ ...patch, tab: "calls" });
  const exportCsv = async () => {
    try {
      const text = await api.aiCallsCsv(params());
      const a = document.createElement("a");
      a.href = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
      a.download = "ai-calls.csv"; document.body.appendChild(a); a.click(); a.remove();
      onNotice("Exported " + Math.max(0, text.split("\r\n").filter(Boolean).length - 1).toLocaleString() + " AI call(s) of the period (the export is recorded).");
    } catch (e) { setError(message(e)); }
  };
  const openContent = async (c: GovCall) => {
    try { setContent({ call: c, text: (await api.aiCallContent(c.id)).content }); } catch (e) { setError(message(e)); }
  };
  const chips = chipsOf(list, [
    { key: "range", label: "Period", text: () => periodChip(range), also: ["from", "to"] },
    { key: "q", label: "Search", text: (v) => v },
    { key: "outcome", label: "Outcome", options: OUTCOMES.map(([value, label]) => ({ value, label })) },
    { key: "model", label: "Model", text: (v) => v },
    { key: "agent", label: "Agent", text: (v) => agentName(v) },
    { key: "connection", label: "Connection", text: (v) => v },
    { key: "user", label: "User", text: (v) => v },
    { key: "purpose", label: "Purpose", text: purposeText },
    { key: "folder", label: "Folder", text: (v) => v },
  ]);
  const figures: [string, string, (() => void) | null][] = [
    [n(t.calls), "AI calls", () => list.set({ outcome: "", tab: "calls" })],
    [n((t.input_tokens ?? 0) + (t.output_tokens ?? 0)), "Tokens", null],
    [govCost(t.cost), "Cost (from the connections' prices)", null],
    [pct(t.error_rate), "Error rate (" + n(t.failed) + " failed)", () => show({ outcome: "failed" })],
    [n(t.blocked), "Calls blocked", () => show({ outcome: "blocked" })],
    [n(t.masked_calls), "Calls with personal data masked", () => list.set({ tab: "guardrails" })],
    [n(t.tool_calls), "Calls where the AI used tools", null],
    [t.avg_latency_ms ? (Number(t.avg_latency_ms) / 1000).toFixed(1) + " s" : "—", "Average answer time", null]];
  const tabs: [Tab, string, number | null][] = g ? [["calls", "Calls", calls?.total ?? g.calls_total ?? null], ["agents", "By agent", (g.by_agent ?? []).length], ["people", "By person", (g.by_user ?? []).length],
    ["models", "By model", (g.by_model ?? []).length], ["guardrails", "Guardrails", null], ...(g.budget ? [["budget", "Budget", g.budget.connections.length] as [Tab, string, number]] : [])] : [];
  const facet = (k: "models" | "connections" | "users" | "purposes" | "agents", cur: string) => [...new Set([...(g?.facets?.[k] ?? []), ...(cur ? [cur] : [])])];
  const sortHead = (label: string, k: string | null) => {
    if (!k) return <th key={label} scope="col" className={WIDE.includes(label) ? "cc-wide-only" : undefined}>{label}</th>;
    const on = (f.sort ?? "").replace(/^-/, "") === k, desc = on && (f.sort ?? "").startsWith("-");
    return <th key={label} scope="col" className={k === "tokens" || k === "cost" ? "cc-num" : undefined} aria-sort={on ? (desc ? "descending" : "ascending") : "none"}>
      <button type="button" className="cc-sort" data-dir={on ? (desc ? "desc" : "asc") : undefined} title={"Sort by " + label.toLowerCase()}
        onClick={() => list.set({ sort: on && !desc ? "-" + k : on ? "" : k })}>{label}</button></th>;
  };
  const groupTable = (label: string, key: "bot_path" | "requested_by", rows: NonNullable<AiGovernance["by_agent"]> | NonNullable<AiGovernance["by_user"]>, pick: (v: string) => void) =>
    <table className="cc-list-table" aria-label={label}>
      <thead><tr><th scope="col">{key === "bot_path" ? "Agent" : "Person"}</th><th scope="col" className="cc-num">Calls</th><th scope="col" className="cc-num">Failed</th><th scope="col" className="cc-num">Blocked</th>
        <th scope="col" className="cc-num">Tokens</th><th scope="col" className="cc-num">Cost</th></tr></thead>
      <tbody>{rows.map((x, i) => {
        const v = (x as Record<string, unknown>)[key] as string | null;
        return <tr key={i} className={x.other ? "is-static" : undefined} title={x.other ? undefined : "Show these calls"} onClick={rowClick(() => { if (!x.other && v) pick(v); })}>
          <td>{x.other ? (x.label ?? "Others") + " (" + n(x.count) + ")" : <>{key === "bot_path" && <span className="cc-aico" aria-hidden="true">A</span>}{key === "bot_path" ? agentName(v) : v ?? "—"}</>}</td>
          <td className="cc-num">{n(x.calls)}</td><td className="cc-num">{n(x.failed)}</td><td className="cc-num">{n(x.blocked)}</td><td className="cc-num">{n(x.tokens)}</td><td className="cc-num">{govCost(x.cost)}</td></tr>; })}
        {!rows.length && <tr className="is-static"><td colSpan={6} className="cc-none">No calls.</td></tr>}</tbody>
    </table>;
  const rows = calls?.calls ?? [];
  const mayContent = logging?.may_see_content ?? false;
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-gov-title">
      <header className="cc-list-head">
        <PageTitle id="cc-gov-title" name="AI governance" />
        <HelpButton topic={HELP} /><PageIntro k="page:governance" />
        {g && <span className="cc-list-count">{n(t.calls)} AI calls in the period</span>}
        {logging && <span className={"cc-pill is-" + (logging.full ? "warning" : "disabled")} title={logging.full ? "The masked prompt and answer of each call are kept" : "Only a fingerprint of each prompt is kept"}>
          <span className="cc-pill-dot" />{logging.full ? "Full logging: on, kept " + (logging.content_days > 0 ? logging.content_days + " days" : "as long as the calls") : "Full logging: off"}</span>}
        {g && g.all_folders === false && <span className="cc-none">Your folders only</span>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <DateRange label="Period" value={range} onChange={(v) => list.set({ range: v.key, from: v.from ?? "", to: v.to ?? "" })}
            choices={["today", "yesterday", "7d", "30d", "90d", "365d", "month", "last-month", "custom"]} />
          <span className="cc-list-search"><TextInput type="search" aria-label="Search calls" placeholder="Search calls" title="Search by agent, user, purpose, model or error" value={f.q ?? ""} onChange={(e) => list.set({ q: e.target.value })} /></span>
          <ChoiceFilter label="Outcome" value={choicesOf(f.outcome)} onChange={(v) => list.set({ outcome: choiceText(v) })} options={OUTCOMES.map(([value, label]) => ({ value, label }))} />
          <Select aria-label="Model" value={f.model ?? ""} onChange={(e) => list.set({ model: e.target.value })}
            options={[{ value: "", label: "Any model" }, ...facet("models", f.model).map((m) => ({ value: m, label: m }))]} />
          <Button kind="plain" aria-expanded={more} onClick={() => setMore(!more)}>{more ? "Fewer filters" : "More filters"}</Button>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools">
          {canExport && <Button kind="plain" onClick={exportCsv}>Export CSV</Button>}
          <RefreshButton onClick={refresh} />
        </div>
      </div>
      {more && <div className="cc-list-filters cc-au-more" role="group" aria-label="More filters">
        <Select aria-label="Agent" value={f.agent ?? ""} onChange={(e) => list.set({ agent: e.target.value })}
          options={[{ value: "", label: "Any agent" }, ...facet("agents", f.agent).map((a) => ({ value: a, label: agentName(a) }))]} />
        <Select aria-label="Connection" value={f.connection ?? ""} onChange={(e) => list.set({ connection: e.target.value })}
          options={[{ value: "", label: "Any connection" }, ...facet("connections", f.connection).map((c) => ({ value: c, label: c }))]} />
        <Select aria-label="User" value={f.user ?? ""} onChange={(e) => list.set({ user: e.target.value })}
          options={[{ value: "", label: "Anyone" }, ...facet("users", f.user).map((u) => ({ value: u, label: u }))]} />
        <Select aria-label="Purpose" value={f.purpose ?? ""} onChange={(e) => list.set({ purpose: e.target.value })}
          options={[{ value: "", label: "Any purpose" }, ...facet("purposes", f.purpose).map((p) => ({ value: p, label: purposeText(p) }))]} />
        <TextInput aria-label="Folder" placeholder="Folder, e.g. Finance/AP" value={f.folder ?? ""} onChange={(e) => list.set({ folder: e.target.value })} />
      </div>}
      <FilterSummary table="Recent AI calls" shown={calls?.total ?? null} noun={["call", "calls"]} chips={chips} onClear={() => list.reset(["tab"])} />
      {!g && !error && <p className="st-muted" role="status">Loading…</p>}
      {g && <>
        <div className="cc-sums" role="group" aria-label="Figures">{figures.map(([v, l, go]) => go
          ? <button key={l} type="button" className="cc-sum" onClick={go} title="Show these calls"><strong className={v.length > 14 ? "cc-sum-text cc-sum-long" : undefined}>{v}</strong><span>{l}</span></button>
          : <div key={l} className="cc-sum is-static"><strong className={v.length > 14 ? "cc-sum-text cc-sum-long" : undefined}>{v}</strong><span>{l}</span></div>)}</div>
        <div className="cc-list-panel cc-ops-lists">
          <div className="ov-tabs" role="tablist" aria-label="Calls">
            {tabs.map(([k, l, c]) => <button key={k} type="button" role="tab" className="ov-tab" aria-selected={tab === k} onClick={() => list.set({ tab: k })}>{l}{c != null && <span className="ov-cnt">{c}</span>}</button>)}
            {tab === "calls" && f.agent && <span className="cc-val-only">Only {agentName(f.agent)} <button type="button" className="cc-link" onClick={() => list.set({ agent: "" })}>Show every agent</button></span>}
            <span className="ov-fill" />
          </div>
          <div className="cc-list-scroll">
            {tab === "calls" && <table className="cc-list-table" aria-label="Recent AI calls">
              <thead><tr>{SORTABLE.map(([l, k]) => sortHead(l, k))}{mayContent && <th scope="col"><span className="st-sr">Prompt</span></th>}</tr></thead>
              <tbody>
                {rows.map((c) => <tr key={c.id} className={c.run_id ? undefined : "is-static"} title={c.run_id ? "Open the run that made this call" : undefined}
                  onClick={rowClick(() => { if (c.run_id) location.hash = "#/activity?run=" + encodeURIComponent(c.run_id); })}>
                  <td title={new Date(c.ts).toLocaleString()}>{listTime(c.ts)}</td><td><span className="cc-aico" aria-hidden="true">A</span>{agentName(c.bot_path)}</td><td>{c.requested_by ?? ""}</td>
                  <td className="cc-clip" title={purposeText(c.purpose) || undefined}>{purposeText(c.purpose)}</td>
                  <td className="cc-clip" title={[c.model, c.provider ? enumWord(c.provider) : "", c.connection ? "connection " + c.connection : ""].filter(Boolean).join(" · ") || undefined}>{c.model || (c.provider ? enumWord(c.provider) : "")}</td>
                  <td><span className={"cc-pill is-" + OUTCOME_PILL[c.outcome ?? "success"]} title={[c.error_code, c.attempt && c.attempt > 1 ? "attempt " + c.attempt : ""].filter(Boolean).join(", ") || undefined}>
                    <span className="cc-pill-dot" />{(OUTCOMES.find(([k]) => k === (c.outcome ?? "success")) ?? OUTCOMES[0])[1]}</span>{c.error_code ? <span className="cc-none"> {c.error_code}</span> : null}</td>
                  <td className="cc-num">{n((c.input_tokens ?? 0) + (c.output_tokens ?? 0))}</td>
                  <td className="cc-num">{c.cost != null ? govCost({ [c.currency ?? ""]: c.cost }) : "—"}</td>
                  <td className="cc-clip" title={maskedText(c.masked) || undefined}>{maskedText(c.masked) || "—"}</td>
                  <td className="ui-mono cc-clip cc-wide-only" title={toolsText(c.tool_calls) || undefined}>{toolsText(c.tool_calls) || "—"}</td>
                  <td className="ui-mono cc-wide-only" title={c.prompt_sha256}>{(c.prompt_sha256 ?? "").slice(0, 12)}</td>
                  {mayContent && <td>{c.has_content ? <button type="button" className="cc-link" onClick={() => openContent(c)}>Prompt</button> : null}</td>}</tr>)}
                {calls && !rows.length && <tr className="is-static"><td colSpan={mayContent ? 12 : 11} className="cc-none">No AI calls match in this period.</td></tr>}
              </tbody>
            </table>}
            {tab === "agents" && groupTable("By agent", "bot_path", g.by_agent ?? [], (v) => show({ agent: v }))}
            {tab === "people" && groupTable("By person", "requested_by", g.by_user ?? [], (v) => show({ user: v }))}
            {tab === "models" && <table className="cc-list-table" aria-label="By model">
              <thead><tr><th scope="col">Provider</th><th scope="col">Model</th><th scope="col" className="cc-num">Calls</th><th scope="col" className="cc-num">Error rate</th><th scope="col" className="cc-num">Blocked</th>
                <th scope="col" className="cc-num">Tokens in</th><th scope="col" className="cc-num">Tokens out</th><th scope="col" className="cc-num">Answer time</th><th scope="col" className="cc-num">Cost</th></tr></thead>
              <tbody>{(g.by_model ?? []).map((x) => <tr key={x.provider + "/" + x.model} title="Show this model's calls" onClick={rowClick(() => { if (x.model) show({ model: x.model }); })}>
                <td>{enumWord(x.provider)}</td><td>{x.model ?? ""}</td><td className="cc-num">{n(x.calls)}</td><td className="cc-num">{pct(x.error_rate)}</td><td className="cc-num">{n(x.blocked)}</td>
                <td className="cc-num">{n(x.input_tokens)}</td><td className="cc-num">{n(x.output_tokens)}</td>
                <td className="cc-num">{x.avg_latency_ms ? (x.avg_latency_ms / 1000).toFixed(1) + " s" : "—"}</td><td className="cc-num">{govCost(x.cost)}</td></tr>)}
                {!(g.by_model ?? []).length && <tr className="is-static"><td colSpan={9} className="cc-none">No calls.</td></tr>}</tbody>
            </table>}
            {tab === "guardrails" && g.guardrails && <div className="cc-gov-guard">
              <div className="cc-sums" role="group" aria-label="Guardrails">
                <button type="button" className="cc-sum" onClick={() => show({ outcome: "blocked" })}><strong>{n(g.guardrails.blocked_calls)}</strong><span>Calls blocked</span></button>
                <div className="cc-sum is-static"><strong>{n(g.guardrails.masked_calls)}</strong><span>Calls with personal data masked</span></div>
                <a className="cc-sum" href="#/policies"><strong>{n(g.guardrails.steps_stopped)}</strong><span>Agent steps a guardrail stopped</span></a>
                {g.guardrails.approvals && approvalSums(g.guardrails.approvals)}
              </div>
              <table className="cc-list-table" aria-label="Masked by kind">
                <thead><tr><th scope="col">Personal data masked</th><th scope="col" className="cc-num">Times</th></tr></thead>
                <tbody>{Object.entries(g.guardrails.masked_by_kind).map(([k, v]) => <tr key={k} className="is-static"><td>{kindName(k)}</td><td className="cc-num">{n(v)}</td></tr>)}
                  {!Object.keys(g.guardrails.masked_by_kind).length && <tr className="is-static"><td colSpan={2} className="cc-none">Nothing was masked in this period.</td></tr>}</tbody>
              </table>
              {Object.keys(g.guardrails.blocked_by_code).length > 0 && <table className="cc-list-table" aria-label="Blocked by reason">
                <thead><tr><th scope="col">Blocked because</th><th scope="col" className="cc-num">Calls</th></tr></thead>
                <tbody>{Object.entries(g.guardrails.blocked_by_code).map(([k, v]) => <tr key={k} className="is-static"><td className="ui-mono">{k || "—"}</td><td className="cc-num">{n(v)}</td></tr>)}</tbody>
              </table>}
            </div>}
            {tab === "budget" && g.budget && <>
              <p className="cc-none">{"Budget month " + g.budget.month + ", counted in " + g.budget.zone + ". The forecast carries this month's pace to the month's end."}</p>
              <table className="cc-list-table" aria-label="Budget">
                <thead><tr><th scope="col">Connection</th><th scope="col">Model</th><th scope="col" className="cc-num">Budget (tokens)</th><th scope="col" className="cc-num">Used</th><th scope="col" className="cc-num">Used %</th>
                  <th scope="col" className="cc-num">Forecast</th><th scope="col" className="cc-num">Money</th><th scope="col">Retires</th></tr></thead>
                <tbody>{g.budget.connections.map((b) => <tr key={b.connection} title="Show this connection's calls" onClick={rowClick(() => show({ connection: b.connection }))}>
                  <td>{b.connection}</td><td className="cc-clip">{b.model ?? ""}</td><td className="cc-num">{b.monthly_tokens ? n(b.monthly_tokens) : "No budget"}</td><td className="cc-num">{n(b.used_tokens)}</td>
                  <td className="cc-num">{b.used_pct == null ? "—" : b.used_pct + "%"}</td>
                  <td className="cc-num"><span className={b.forecast_pct != null && b.forecast_pct >= 100 ? "cc-gov-over" : undefined}>{n(b.forecast_tokens)}{b.forecast_pct != null ? " (" + b.forecast_pct + "%)" : ""}</span></td>
                  <td className="cc-num">{govCost(b.cost)}</td><td>{b.retires_on ? (b.retiring ? <span className="cc-pill is-warning"><span className="cc-pill-dot" />{b.retires_on}</span> : b.retires_on) : "—"}</td></tr>)}
                  {!g.budget.connections.length && <tr className="is-static"><td colSpan={8} className="cc-none">No connection has a budget or was used this month.</td></tr>}</tbody>
              </table></>}
          </div>
          {tab === "calls" && calls && <Pager total={calls.total} page={list.page} size={size} onPage={list.setPage} onSize={setSize} />}
        </div>
      </>}
      {content && <Dialog open title={"Prompt and answer, " + new Date(content.call.ts).toLocaleString()} width={720} resizable onClose={() => setContent(null)}
        footer={<Button kind="primary" onClick={() => setContent(null)}>Close</Button>}>
        {content.text ? <>
          <h3 className="cc-aiagent-h">Prompt (as the model saw it, masked)</h3><pre className="cc-gov-pre">{content.text.prompt ?? ""}</pre>
          <h3 className="cc-aiagent-h">Answer</h3><pre className="cc-gov-pre">{content.text.answer ?? ""}</pre>
          <p className="cc-none">Opening a prompt is recorded in the audit trail.</p></>
          : <p className="cc-none">The prompt and answer of this call are no longer kept.</p>}
      </Dialog>}
    </section>
  );
}
