import { CrApi, CrFailure, type CrError } from "../../api/cr";
import type { CodePolicy } from "../../api/cr";

/**
 * governance's part of the console's API client (docs/architecture/13-modules.md, phase 6): its methods are added
 * to CrApi when this file is loaded (its pages import it), so the kernel's client (api/cr.ts) carries no module's calls.
 */
/** A policy under Manage > Policies (1 Nov 2026): code analysis rules or AI guardrails, given to folders; "default" is the default code analysis. */
export type Policy = { id: string; name: string; kind: "code" | "ai"; description?: string; rules: CodePolicy & Record<string, unknown>; folders: string[]; built_in: boolean;
  updated?: string; updated_by?: string;
  /** Manage review PO1/PO3: the policy's version (a save sends it back), folders it names that no longer exist, folders another policy holds. */
  version?: number; missing_folders?: string[]; folder_clashes?: string[] };
/** A saved state of a policy (Manage review PO3), newest first. */
export type PolicyVersion = { version: number; name: string; kind: string; description?: string; rules: Record<string, unknown>; folders: string[]; saved: string;
  saved_by?: string; note?: string };
/** How a call ended (monitor review AG7). */
export type AiOutcome = "success" | "failed" | "blocked";
/** One AI call. Monitor review: masked is {kind: count} (older calls: a list of kinds; nothing masked: null), the currency is the one kept with the call ("" unknown). */
export type GovCall = { id: string; ts: string; bot_path: string; requested_by?: string; purpose?: string; provider?: string; model?: string; input_tokens?: number; output_tokens?: number;
  latency_ms?: number | null; masked?: Record<string, number> | string[] | string | null; tool_calls?: string[] | string | null; prompt_sha256?: string; run_id?: string | null; step_id?: string | null;
  connection?: string | null; cost?: number; currency?: string; outcome?: AiOutcome; error_code?: string | null; attempt?: number | null; caller?: string | null;
  /** Full logging kept the prompt and answer (only for people with ai_prompts.view). */
  has_content?: boolean };
/** Figures of a model, agent or person: calls by outcome, tokens and cost per currency. */
export type AiFigures = { calls: number; success?: number; failed?: number; blocked?: number; error_rate?: number | null; input_tokens: number; output_tokens: number; cost?: Record<string, number> };
/** A connection in the budget panel (AG9): this month's use, forecast, money and retirement. */
export type AiBudgetRow = { connection: string; provider?: string; model?: string | null; monthly_tokens: number | null; used_tokens: number; used_pct: number | null;
  forecast_tokens: number; forecast_pct: number | null; cost: Record<string, number>; retires_on: string | null; retiring: boolean };
/** AI calls over a period. Phase 4.11: cost per currency; monitor review: outcomes, guardrails, budget, logging state, filter values and the first page of calls. */
export type AiGovernance = { totals?: Partial<AiFigures> & { masked_calls?: number; tool_calls?: number; avg_latency_ms?: number | null };
  by_model?: (AiFigures & { provider: string; model?: string; avg_latency_ms?: number | null })[];
  by_agent?: (AiFigures & { bot_path: string | null; tokens: number; other?: boolean; label?: string; count?: number })[];
  by_user?: (AiFigures & { requested_by: string | null; tokens: number; other?: boolean; label?: string; count?: number })[];
  guardrails?: { blocked_calls: number; blocked_by_code: Record<string, number>; masked_calls: number; masked_by_kind: Record<string, number>; steps_stopped: number;
    /** approvals AI agent steps asked for in the period and folders; tasks_link: the viewer sees every task in the Task inbox */
    approvals?: { asked: number; approved: number; refused: number; unanswered: number; tasks_link: boolean } };
  facets?: { models: string[]; connections: string[]; users: string[]; purposes: string[]; agents: string[] };
  budget?: { zone: string; month: string; month_start: string; month_end: string; connections: AiBudgetRow[] } | null;
  logging?: { full: boolean; content_days: number; calls_days: number; may_see_content: boolean };
  all_folders?: boolean;
  recent?: GovCall[]; calls_total?: number };

/** Monitor > AI agents (Phase 4.13): a live agent with AI agent steps and its figures over the period. */
export type AiAgentRow = { path: string; name: string; folder: string; version: number; steps: string[]; connections: string[];
  runs: number; succeeded: number; failed: number; success_rate: number | null; ai_calls: number; input_tokens: number; output_tokens: number; cost: Record<string, number>;
  feedback: { up: number; down: number }; last_run: { id: string; status: string; created: string } | null; findings: { errors: number; warnings: number } | null };
/** One AI agent step's figures: its own calls, the runs it took part in and the failures there. */
export type AiAgentStep = { step_id: string; connection?: string | null; provider?: string | null; model?: string | null; tools: number; sensitive_tools: number;
  max_steps?: number | null; max_tokens_total?: number | null; max_duration_seconds?: number | null; runs: number; failed: number; success_rate: number | null;
  ai_calls: number; input_tokens: number; output_tokens: number; cost: Record<string, number>; feedback: { up: number; down: number } };
export type AiAgentDetail = AiAgentRow & { days: number; steps_version?: number; step_details: AiAgentStep[];
  comments: { ts: string; username: string; kind: string; rating: number; comment: string; step_id?: string | null; run_id?: string | null }[] };

declare module "../../api/cr" {
  interface CrApi {
    governance(params: Record<string, string>): Promise<AiGovernance>;
    /** Monitor review AG6: one page of AI calls (filters, sort, limit, offset) with the total. */
    aiCalls(params: Record<string, string>): Promise<{ calls: GovCall[]; total: number }>;
    /** AG2: the calls the filters find over the whole period as CSV (audit.export; audited). */
    aiCallsCsv(params: Record<string, string>): Promise<string>;
    /** AG3: the prompt and answer full logging kept for one call (ai_prompts.view; audited). */
    aiCallContent(id: string): Promise<{ id: string; content: { prompt?: string; answer?: string } | null }>;
    /** Monitor > AI agents: the live AI agents over the last days (30); AG8: q, sort, limit, offset, with the total and sums. */
    aiAgents(days: number, params?: Record<string, string>): Promise<{ days: number; agents: AiAgentRow[]; total?: number;
      sums?: { agents: number; runs: number; ai_calls: number; cost: Record<string, number>; feedback: { up: number; down: number } } }>;
    /** AG8: the AI agents list as CSV (audit.export). */
    aiAgentsCsv(days: number, params?: Record<string, string>): Promise<string>;
    /** One AI agent with its steps' figures and the latest feedback comments. */
    aiAgent(path: string, days: number): Promise<AiAgentDetail>;
    codePolicy(): Promise<CodePolicy>;
    policies(): Promise<Policy[]>;
    /** What an AI guardrails policy stopped (steps, latest first) and masked (by kind) over the last days. */
    policyStopped(id: string, params: Record<string, string>): Promise<{
      stopped: {
        run_id: string;
        agent: string;
        created: string;
        code: string;
        message: string;
      }[];
      stopped_total: number;
      masked: Record<string, number>;
      calls_masked: number;
    }>;
    savePolicy(id: string | null, b: {
      name?: string;
      kind?: string;
      description?: string;
      folders?: string[];
      rules: unknown;
      version?: number;
    }): Promise<Policy>;
    deletePolicy(id: string): Promise<void>;
    /** Every saved state of a policy, newest first. */
    policyVersions(id: string): Promise<PolicyVersion[]>;
    /** Saves an earlier version as the newest; folders that no longer exist are left out (left_out). */
    restorePolicyVersion(id: string, version: number): Promise<Policy & { left_out?: string[] }>;
    saveCodePolicy(b: {
      enforce_at_checkin: boolean;
      rules: Record<string, {
        enabled: boolean;
        severity: string;
        params: Record<string, unknown>;
      }>;
    }): Promise<CodePolicy>;
  }
}

/** AI calls over a period: from and to (ISO times), or the last days (30). */
CrApi.prototype.governance = function (params: Record<string, string>) { return this.request<AiGovernance>("GET", "governance?" + new URLSearchParams(params).toString()); };
CrApi.prototype.aiCalls = function (params: Record<string, string>) { return this.request<{ calls: GovCall[]; total: number }>("GET", "governance/calls?" + new URLSearchParams(params).toString()); };
/** A CSV route's text, or its error as the other calls raise it. */
async function csvText(api: CrApi, route: string): Promise<string> {
  const res = await api.fetcher(api.base + route, { method: "GET", credentials: "same-origin" });
  const text = await res.text();
  if (!res.ok) { let e: CrError = { code: "HTTP." + res.status, message: res.statusText || "Export failed" }; try { e = JSON.parse(text).error ?? e; } catch { /* not JSON */ } throw new CrFailure(res.status, e); }
  return text;
}
CrApi.prototype.aiCallsCsv = function (params: Record<string, string>) { return csvText(this, "governance/export?" + new URLSearchParams(params).toString()); };
CrApi.prototype.aiCallContent = function (id: string) { return this.request<{ id: string; content: { prompt?: string; answer?: string } | null }>("GET", "governance/calls/" + encodeURIComponent(id) + "/content"); };
CrApi.prototype.aiAgents = function (days: number, params: Record<string, string> = {}) {
  return this.request("GET", "ai-agents?" + new URLSearchParams({ ...params, days: String(days) }).toString());
};
CrApi.prototype.aiAgentsCsv = function (days: number, params: Record<string, string> = {}) { return csvText(this, "ai-agents/export?" + new URLSearchParams({ ...params, days: String(days) }).toString()); };
CrApi.prototype.aiAgent = function (path: string, days: number) { return this.request<AiAgentDetail>("GET", "ai-agents?" + new URLSearchParams({ path, days: String(days) }).toString()); };
CrApi.prototype.codePolicy = function () { return this.request<CodePolicy>("GET", "repo/policy"); };
CrApi.prototype.policies = async function () { return (await this.request<{ policies?: Policy[] }>("GET", "policies")).policies ?? []; };
/** What an AI guardrails policy stopped (steps, latest first) and masked (by kind) over the last days. */

CrApi.prototype.policyStopped = function (id: string, params: Record<string, string>) {
  return this.request<{ stopped: { run_id: string; agent: string; created: string; code: string; message: string }[]; stopped_total: number; masked: Record<string, number>; calls_masked: number }>(
    "GET", "policies/" + encodeURIComponent(id) + "/stopped?" + new URLSearchParams(params).toString());
};
CrApi.prototype.savePolicy = function (id: string | null, b: { name?: string; kind?: string; description?: string; folders?: string[]; rules: unknown; version?: number }) {
  return id ? this.request<Policy>("PUT", "policies/" + encodeURIComponent(id), b) : this.request<Policy>("POST", "policies", b);
};
CrApi.prototype.deletePolicy = async function (id: string) { await this.request("DELETE", "policies/" + encodeURIComponent(id)); };
CrApi.prototype.policyVersions = async function (id: string) {
  return (await this.request<{ versions?: PolicyVersion[] }>("GET", "policies/" + encodeURIComponent(id) + "/versions")).versions ?? [];
};
CrApi.prototype.restorePolicyVersion = function (id: string, version: number) {
  return this.request<Policy & { left_out?: string[] }>("POST", "policies/" + encodeURIComponent(id) + "/versions/" + version + "/restore", {});
};
CrApi.prototype.saveCodePolicy = function (b: { enforce_at_checkin: boolean; rules: Record<string, { enabled: boolean; severity: string; params: Record<string, unknown> }> }) { return this.request<CodePolicy>("PUT", "repo/policy", b); };
