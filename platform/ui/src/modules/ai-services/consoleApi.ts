import { CrApi } from "../../api/cr";

/**
 * ai-services's part of the console's API client (docs/architecture/13-modules.md, phase 6): its methods are added
 * to CrApi when this file is loaded (its pages import it), so the kernel's client (api/cr.ts) carries no module's calls.
 */
export type KnowledgeBase = { id: string; name: string; folder: string; description?: string; passages: number; documents: number; bytes: number;
  created: string; created_by: string; updated?: string; updated_by_agent?: string; updated_by_run?: string };
export type PromptSkill = { name: string; description?: string | null; owner: string; shared: boolean; template?: boolean; version: number; updated?: string; updated_by?: string };
export type SkillDefinition = { prompt: string; system?: string; output: "text" | "json"; temperature: number; connection?: string; inputs: { name: string; description?: string }[];
  knowledge?: { index: string; top_k?: number; query?: string } };
/** A passage a knowledge search found (RU-079): its number, document, place in it, score (0 to 1) and text. */
export type Passage = { n: number; source: string; passage: number; score: number; text: string };
export type SkillTryResult = { text: string; json?: unknown; input_tokens: number; output_tokens: number; sources: Passage[]; version: number; connection: string };
export type KnowledgeAskResult = { results: Passage[]; answer?: string; input_tokens?: number; output_tokens?: number; connection: string };
export type SkillTemplate = { name: string; title?: string; description?: string };

declare module "../../api/cr" {
  interface CrApi {
    knowledgeBases(): Promise<KnowledgeBase[]>;
    saveKnowledgeBase(id: string | null, body: {
      name: string;
      folder: string;
      description: string;
    }): Promise<KnowledgeBase>;
    deleteKnowledgeBase(id: string): Promise<void>;
    skills(): Promise<PromptSkill[]>;
    skill(name: string): Promise<PromptSkill & {
      definition: SkillDefinition;
      versions?: {
        version: number;
        updated_by?: string;
        updated?: string;
        comment?: string | null;
      }[];
    }>;
    saveSkill(name: string, b: {
      description: string;
      definition: SkillDefinition;
      shared: boolean;
      template: boolean;
      comment: string | null;
    }): Promise<{
      name: string;
      version: number;
    }>;
    deleteSkill(name: string): Promise<void>;
    skillTemplates(): Promise<SkillTemplate[]>;
    /** RU-079: the model connections this person may try with, and their default. */
    tryConnections(): Promise<{ connections: string[]; default: string }>;
    trySkill(name: string, b: { values: Record<string, string>; connection: string }): Promise<SkillTryResult>;
    askKnowledgeBase(id: string, b: { question: string; top_k: number; connection: string }): Promise<KnowledgeAskResult>;
    skillFromTemplate(template: string, name: string): Promise<{
      name: string;
    }>;
  }
}

CrApi.prototype.knowledgeBases = async function () { return (await this.request<{ knowledge_bases?: KnowledgeBase[] }>("GET", "knowledge-bases")).knowledge_bases ?? []; };
CrApi.prototype.saveKnowledgeBase = function (id: string | null, body: { name: string; folder: string; description: string }) {
  return this.request<KnowledgeBase>(id ? "PUT" : "POST", "knowledge-bases" + (id ? "/" + encodeURIComponent(id) : ""), body); };
CrApi.prototype.deleteKnowledgeBase = async function (id: string) { await this.request("DELETE", "knowledge-bases/" + encodeURIComponent(id)); };
// ---- Prompt Skills (reviewed prompt templates, versioned) and AI governance (every AI call) ----

CrApi.prototype.skills = async function () { return (await this.request<{ skills?: PromptSkill[] }>("GET", "skills")).skills ?? []; };
CrApi.prototype.skill = function (name: string) { return this.request<PromptSkill & { definition: SkillDefinition; versions?: { version: number; updated_by?: string; updated?: string; comment?: string | null }[] }>("GET", "skills/" + encodeURIComponent(name)); };
CrApi.prototype.saveSkill = function (name: string, b: { description: string; definition: SkillDefinition; shared: boolean; template: boolean; comment: string | null }) { return this.request<{ name: string; version: number }>("PUT", "skills/" + encodeURIComponent(name), b); };
CrApi.prototype.deleteSkill = async function (name: string) { await this.request("DELETE", "skills/" + encodeURIComponent(name)); };
CrApi.prototype.skillTemplates = async function () { return (await this.request<{ templates?: SkillTemplate[] }>("GET", "skills/templates")).templates ?? []; };
CrApi.prototype.tryConnections = function () { return this.request<{ connections: string[]; default: string }>("GET", "ai-try/connections"); };
CrApi.prototype.trySkill = function (name: string, b: { values: Record<string, string>; connection: string }) { return this.request<SkillTryResult>("POST", "ai-try/skill/" + encodeURIComponent(name), b); };
CrApi.prototype.askKnowledgeBase = function (id: string, b: { question: string; top_k: number; connection: string }) { return this.request<KnowledgeAskResult>("POST", "ai-try/knowledge/" + encodeURIComponent(id), b); };

CrApi.prototype.skillFromTemplate = function (template: string, name: string) { return this.request<{ name: string }>("POST", "skills/from-template", { template, name }); };
