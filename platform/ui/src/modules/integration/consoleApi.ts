import { CrApi, type AgentApi } from "../../api/cr";

/**
 * Run review part 2 (A2-A9): an Agent API as the console has it now: its owner (calls run as them) and whether they are
 * active, who made it, token expiry and overlap, caller addresses, calls a minute and refused calls.
 */
export type AgentApiFull = AgentApi & { owner?: string; owner_enabled?: boolean; folder?: string; updated?: string | null; updated_by?: string | null;
  token_expires?: string | null; token_expired?: boolean; old_token_until?: string | null; allow_from?: string[]; per_minute?: number | null; refused?: number };
/** One call of an Agent API (A6): the run it started (status, duration) or why it was refused, and the caller's address. */
export type AgentApiCall = { id: string; called: string; ip?: string | null; outcome: "ok" | "refused" | "repeated"; reason?: string | null; run_id?: string | null;
  idem_key?: string | null; status?: string | null; duration_ms?: number | null };
export type AgentApiCalls = { items: AgentApiCall[]; total: number; counts: Record<string, number>; refused_by_reason: { reason: string; n: number }[]; source: string };
export type AgentApiBulk = { changed: number; results: { id: string; name?: string; ok: boolean; error?: string }[] };

/** An outside tool (Phase 4.9): an MCP server or an A2A agent that AI agents in its folder may use. */
export type OutsideTool = { id: string; name: string; kind: "mcp" | "a2a"; url: string; token_ref?: string | null; folder: string; tools: string[];
  approval_tools: string[]; description?: string | null; enabled: boolean; created_by?: string; created?: string; updated_by?: string | null; updated?: string | null; can_manage: boolean;
  /** Manage review CN10/CN3: the last test and its result, when a run last used it, and whether a new address waits for a good test. */
  last_used?: string | null; last_test?: string | null; last_test_ok?: boolean | null; last_test_message?: string | null; needs_test?: boolean };
/** Manage review CN9: one page of outside tools searched, filtered and sorted on the server. */
export type OutsideToolsPage = { tools: OutsideTool[]; total?: number; all?: number; can_manage: boolean };
/** What Test connection found: an MCP server's name and tools, or an A2A agent's card; or why it failed. */
export type OutsideToolTest = { ok: boolean; ms?: number; server?: { name?: string; version?: string }; tools?: string[];
  agent?: { name?: string; version?: string; description?: string }; skills?: string[]; code?: string; message?: string; fix?: string };

/**
 * integration's part of the console's API client (docs/architecture/13-modules.md, phase 6): its methods are added
 * to CrApi when this file is loaded (its pages import it), so the kernel's client (api/cr.ts) carries no module's calls.
 */
declare module "../../api/cr" {
  interface CrApi {
    createAgentApi(b: Record<string, unknown>): Promise<{
      id: string;
      name?: string;
      url: string;
      token: string;
    }>;
    newAgentApiToken(id: string, b?: { overlap_minutes?: number; expires?: string | null; reason?: string }): Promise<{
      token: string; old_token_until?: string | null; token_expires?: string | null;
    }>;
    setAgentApiEnabled(id: string, enabled: boolean, reason?: string): Promise<void>;
    deleteAgentApi(id: string, reason?: string): Promise<void>;
    agentApiList(): Promise<AgentApiFull[]>;
    agentApi(id: string): Promise<AgentApiFull>;
    updateAgentApi(id: string, b: Record<string, unknown>): Promise<AgentApiFull>;
    agentApisBulk(ids: string[], action: "on" | "off" | "delete", reason?: string): Promise<AgentApiBulk>;
    agentApiCalls(id: string, p?: { outcome?: string; offset?: number; limit?: number }): Promise<AgentApiCalls>;
    outsideTools(): Promise<{ tools: OutsideTool[]; can_manage: boolean }>;
    saveOutsideTool(id: string | null, b: Record<string, unknown>): Promise<OutsideTool>;
    setOutsideToolEnabled(id: string, enabled: boolean): Promise<void>;
    deleteOutsideTool(id: string): Promise<void>;
    testOutsideTool(id: string): Promise<OutsideToolTest>;
    outsideToolsPage(p: Record<string, string>): Promise<OutsideToolsPage>;
    testOutsideToolDraft(b: Record<string, unknown>): Promise<OutsideToolTest>;
    outsideToolUsedBy(id: string): Promise<string[]>;
  }
}

CrApi.prototype.createAgentApi = function (b: Record<string, unknown>) { return this.request<{ id: string; name?: string; url: string; token: string }>("POST", "apitasks", b); };
CrApi.prototype.newAgentApiToken = function (id: string, b?: { overlap_minutes?: number; expires?: string | null; reason?: string }) {
  return this.request<{ token: string; old_token_until?: string | null; token_expires?: string | null }>("POST", "apitasks/" + encodeURIComponent(id) + "/token", b ?? {});
};
CrApi.prototype.setAgentApiEnabled = async function (id: string, enabled: boolean, reason?: string) { await this.request("PATCH", "apitasks/" + encodeURIComponent(id), { enabled, ...(reason ? { reason } : {}) }); };
CrApi.prototype.deleteAgentApi = async function (id: string, reason?: string) {
  await this.request("DELETE", "apitasks/" + encodeURIComponent(id) + (reason ? "?reason=" + encodeURIComponent(reason) : ""));
};
CrApi.prototype.agentApiList = async function () { return (await this.request<{ tasks?: AgentApiFull[] }>("GET", "apitasks")).tasks ?? []; };
CrApi.prototype.agentApi = function (id: string) { return this.request<AgentApiFull>("GET", "apitasks/" + encodeURIComponent(id)); };
CrApi.prototype.updateAgentApi = function (id: string, b: Record<string, unknown>) { return this.request<AgentApiFull>("PUT", "apitasks/" + encodeURIComponent(id), b); };
CrApi.prototype.agentApisBulk = function (ids: string[], action: "on" | "off" | "delete", reason?: string) {
  return this.request<AgentApiBulk>("POST", "apitasks/bulk", { ids, action, ...(reason ? { reason } : {}) });
};
CrApi.prototype.agentApiCalls = function (id: string, p: { outcome?: string; offset?: number; limit?: number } = {}) {
  const q = new URLSearchParams(Object.entries(p).filter(([, v]) => v !== undefined && v !== "").map(([k, v]) => [k, String(v)])).toString();
  return this.request<AgentApiCalls>("GET", "apitasks/" + encodeURIComponent(id) + "/calls" + (q ? "?" + q : ""));
};
CrApi.prototype.outsideTools = function () { return this.request<{ tools: OutsideTool[]; can_manage: boolean }>("GET", "outside-tools"); };
CrApi.prototype.saveOutsideTool = function (id: string | null, b: Record<string, unknown>) {
  return this.request<OutsideTool>(id ? "PUT" : "POST", "outside-tools" + (id ? "/" + encodeURIComponent(id) : ""), b);
};
CrApi.prototype.setOutsideToolEnabled = async function (id: string, enabled: boolean) { await this.request("PATCH", "outside-tools/" + encodeURIComponent(id), { enabled }); };
CrApi.prototype.deleteOutsideTool = async function (id: string) { await this.request("DELETE", "outside-tools/" + encodeURIComponent(id)); };
CrApi.prototype.testOutsideTool = function (id: string) { return this.request<OutsideToolTest>("POST", "outside-tools/" + encodeURIComponent(id) + "/test"); };
CrApi.prototype.outsideToolsPage = function (p: Record<string, string>) {
  const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
  return this.request<OutsideToolsPage>("GET", "outside-tools?" + new URLSearchParams(q));
};
CrApi.prototype.testOutsideToolDraft = function (b: Record<string, unknown>) { return this.request<OutsideToolTest>("POST", "outside-tools/test", b); };
CrApi.prototype.outsideToolUsedBy = async function (id: string) { return (await this.request<{ used_by?: string[] }>("GET", "outside-tools/" + encodeURIComponent(id) + "/used-by")).used_by ?? []; };
