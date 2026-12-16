import { CrApi } from "../../api/cr";

/** An outside tool (Phase 4.9): an MCP server or an A2A agent that AI agents in its folder may use. */
export type OutsideTool = { id: string; name: string; kind: "mcp" | "a2a"; url: string; token_ref?: string | null; folder: string; tools: string[];
  approval_tools: string[]; description?: string | null; enabled: boolean; created_by?: string; created?: string; updated_by?: string | null; updated?: string | null; can_manage: boolean };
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
    newAgentApiToken(id: string): Promise<{
      token: string;
    }>;
    setAgentApiEnabled(id: string, enabled: boolean): Promise<void>;
    deleteAgentApi(id: string): Promise<void>;
    outsideTools(): Promise<{ tools: OutsideTool[]; can_manage: boolean }>;
    saveOutsideTool(id: string | null, b: Record<string, unknown>): Promise<OutsideTool>;
    setOutsideToolEnabled(id: string, enabled: boolean): Promise<void>;
    deleteOutsideTool(id: string): Promise<void>;
    testOutsideTool(id: string): Promise<OutsideToolTest>;
  }
}

CrApi.prototype.createAgentApi = function (b: Record<string, unknown>) { return this.request<{ id: string; name?: string; url: string; token: string }>("POST", "apitasks", b); };
CrApi.prototype.newAgentApiToken = function (id: string) { return this.request<{ token: string }>("POST", "apitasks/" + encodeURIComponent(id) + "/token"); };
CrApi.prototype.setAgentApiEnabled = async function (id: string, enabled: boolean) { await this.request("PATCH", "apitasks/" + encodeURIComponent(id), { enabled }); };
CrApi.prototype.deleteAgentApi = async function (id: string) { await this.request("DELETE", "apitasks/" + encodeURIComponent(id)); };
CrApi.prototype.outsideTools = function () { return this.request<{ tools: OutsideTool[]; can_manage: boolean }>("GET", "outside-tools"); };
CrApi.prototype.saveOutsideTool = function (id: string | null, b: Record<string, unknown>) {
  return this.request<OutsideTool>(id ? "PUT" : "POST", "outside-tools" + (id ? "/" + encodeURIComponent(id) : ""), b);
};
CrApi.prototype.setOutsideToolEnabled = async function (id: string, enabled: boolean) { await this.request("PATCH", "outside-tools/" + encodeURIComponent(id), { enabled }); };
CrApi.prototype.deleteOutsideTool = async function (id: string) { await this.request("DELETE", "outside-tools/" + encodeURIComponent(id)); };
CrApi.prototype.testOutsideTool = function (id: string) { return this.request<OutsideToolTest>("POST", "outside-tools/" + encodeURIComponent(id) + "/test"); };
