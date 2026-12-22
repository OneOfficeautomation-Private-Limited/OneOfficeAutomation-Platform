import { CrApi } from "../../api/cr";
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
/** AI calls over a period. Phase 4.11: cost per currency (from each connection's prices) in the totals, per model and per agent, and on each recent call. */
export type AiGovernance = { totals?: { calls?: number; input_tokens?: number; output_tokens?: number; masked_calls?: number; tool_calls?: number; avg_latency_ms?: number | null; cost?: Record<string, number> };
  by_model?: { provider: string; model?: string; calls: number; input_tokens: number; output_tokens: number; cost?: Record<string, number> }[];
  by_agent?: { bot_path: string; calls: number; tokens: number; cost?: Record<string, number> }[];
  recent?: { ts: string; bot_path: string; requested_by?: string; purpose?: string; provider?: string; model?: string; input_tokens?: number; output_tokens?: number; masked?: string; tool_calls?: string; prompt_sha256?: string; run_id?: string;
    connection?: string; cost?: number; currency?: string }[] };

/** Monitor > AI agents (Phase 4.13): a live agent with AI agent steps and its figures over the period. */
export type AiAgentRow = { path: string; name: string; folder: string; version: number; steps: string[]; connections: string[];
  runs: number; succeeded: number; failed: number; success_rate: number | null; ai_calls: number; input_tokens: number; output_tokens: number; cost: Record<string, number>;
  feedback: { up: number; down: number }; last_run: { id: string; status: string; created: string } | null; findings: { errors: number; warnings: number } | null };
/** One AI agent step's figures: its own calls, the runs it took part in and the failures there. */
export type AiAgentStep = { step_id: string; connection?: string | null; provider?: string | null; model?: string | null; tools: number; sensitive_tools: number;
  max_steps?: number | null; max_tokens_total?: number | null; max_duration_seconds?: number | null; runs: number; failed: number; success_rate: number | null;
  ai_calls: number; input_tokens: number; output_tokens: number; cost: Record<string, number>; feedback: { up: number; down: number } };
export type AiAgentDetail = AiAgentRow & { days: number; step_details: AiAgentStep[];
  comments: { ts: string; username: string; kind: string; rating: number; comment: string; step_id?: string | null; run_id?: string | null }[] };

declare module "../../api/cr" {
  interface CrApi {
    governance(params: Record<string, string>): Promise<AiGovernance>;
    /** Monitor > AI agents: the live AI agents over the last days (30). */
    aiAgents(days: number): Promise<{ days: number; agents: AiAgentRow[] }>;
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
CrApi.prototype.aiAgents = function (days: number) { return this.request<{ days: number; agents: AiAgentRow[] }>("GET", "ai-agents?days=" + days); };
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
