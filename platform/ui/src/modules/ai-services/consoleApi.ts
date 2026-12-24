import { CrApi } from "../../api/cr";

/**
 * ai-services's part of the console's API client (docs/architecture/13-modules.md, phase 6): its methods are added
 * to CrApi when this file is loaded (its pages import it), so the kernel's client (api/cr.ts) carries no module's calls.
 */
export type KnowledgeSettings = { passage_size: number; overlap: number; embedding_connection?: string | null; file_types: string[]; min_similarity: number; refresh: string; rerank?: boolean };
export type KnowledgeBase = { id: string; name: string; folder: string; description?: string; passages: number; documents: number; bytes: number;
  created: string; created_by: string; updated?: string; updated_by_agent?: string; updated_by_run?: string; settings?: KnowledgeSettings };
/** The last test run of a skill (B7, B21): when, how many passed and failed, and on which version. */
export type SkillTestSummary = { id: string; version?: number | null; passed: number; failed: number; ts?: string; connection?: string };
export type PromptSkill = { name: string; description?: string | null; owner: string; shared: boolean; template?: boolean; version: number; updated?: string; updated_by?: string;
  /** B20: the name people read (the code name stays what agents call). */
  display_name?: string; live_version?: number | null; share?: string[];
  /** B21: the model (a model name, else a connection), use in 30 days and the last test. */
  connection?: string; model_task?: string; output?: string; guardrail?: string; runs_30d?: number; agents_30d?: number; last_test?: SkillTestSummary | null };
/** B9: an input with its type, whether it is required, an example and a description. */
export type SkillInput = { name: string; type?: string; required?: boolean; example?: string; description?: string; default?: string };
/** B8: a field of the answer. */
export type SkillOutputField = { name: string; type?: string; required?: boolean; description?: string };
export type SkillDefinition = { prompt: string; system?: string; output: "text" | "json"; temperature: number; connection?: string; inputs: SkillInput[];
  /** B27: a model name an administrator maps to a connection (Connections > Model names). */
  model_task?: string;
  /** B38: offered to AI assistants as a tool (MCP). */
  as_tool?: boolean;
  knowledge?: { index?: string; base?: string; top_k?: number; query?: string };
  outputs?: SkillOutputField[]; output_schema?: unknown;
  /** B11: the Safety section. */
  max_tokens?: number; timeout_seconds?: number; mask_pii?: boolean; allowed_connections?: string[]; monthly_cost_cap?: number;
  /** B19: the guardrails it follows. */
  guardrail?: string };
export type SkillVersion = { version: number; updated_by?: string; updated?: string; comment?: string | null; test?: SkillTestSummary | null };
export type SkillFull = PromptSkill & { definition: SkillDefinition; versions?: SkillVersion[]; newest_version?: number; live?: number; may_change?: boolean };
/** A passage a knowledge search found (RU-079): its number, document, place in it, score (0 to 1) and text; B4: its real similarity and whether it is weak. */
export type Passage = { n: number; source: string; passage: number; score: number; text: string; similarity?: number; weak?: boolean };
export type SkillTryResult = { text: string; json?: unknown; input_tokens: number; output_tokens: number; sources: Passage[]; version: number | "draft"; connection: string; problems?: string[] };
export type KnowledgeAskResult = { results: Passage[]; answer?: string; input_tokens?: number; output_tokens?: number; connection: string; min_similarity?: number; no_good_match?: boolean };
export type SkillTemplate = { name: string; title?: string; description?: string; category?: string; built_in?: boolean };
/** B7, B31: a test of a skill. check: equals, contains, matches (a pattern), json_field, ai_check (a second call marks it). */
export type SkillTest = { id?: string; name: string; inputs: Record<string, string>; check: string; expected: string; field?: string };
export type SkillTestResult = { id: string; name: string; passed: boolean; reason: string; answer: string };
export type SkillTestRun = SkillTestSummary & { results: SkillTestResult[]; by?: string };
/** B10, B27: what a skill may pick: the connections the person may use, and the model names. */
/** B28/B30: what a connection's model can do (from the model catalogue, kept as data) and whether it stays on the own network. */
export type ModelAbout = { known: boolean; vision?: boolean; json?: boolean; tools?: boolean; context?: number; model?: string; own_network?: boolean };
export type TryChoices = { connections: string[]; default: string; tasks?: { name: string; description: string; connection: string; model: string }[]; may_manage?: boolean;
  about?: Record<string, ModelAbout> };
export type SkillUse = { skill: string; days: number; runs_total: number; agents: { path: string; version: number; which: string; pinned_version?: number | null }[];
  runs: { bot_path: string; runs: number; last?: string }[] };
/** B32: one model call of a skill, as AI governance keeps it (never the prompt or the answer). */
export type SkillCall = { ts: string; agent: string; run_id?: string | null; from_page: boolean; by?: string; pinned_version?: string | null; connection?: string;
  model_name?: string | null; provider?: string; model?: string; input_tokens?: number; output_tokens?: number; ms?: number | null; cost?: number | null };
/** A knowledge base's sources and documents (B15, B24, B25). */
export type KbRefresh = { at: string; by?: string; how?: string; ok: boolean; passages?: number; documents?: number; skipped?: unknown[]; by_meaning?: boolean; code?: string; error?: string; fix?: string };
export type KbSources = { id: string; name: string; files: { name: string; bytes: number; modified?: string }[]; web_pages: { url: string; added?: string; by?: string }[];
  records: { entity: string; max: number; added?: string; by?: string }[]; documents: { source: string; passages: number; characters: number; folder: string }[];
  last_refresh?: KbRefresh | null; settings: KnowledgeSettings; web_pages_allowed: boolean; records_allowed: boolean; entities: string[] };
export type GuardrailRules = { blocked_topics: string[]; blocked_words: string[]; mask_pii: boolean; require_citations: boolean; answer_rules: string };
export type Guardrails = { id: string; name: string; description: string; used_by?: string[]; rules?: GuardrailRules; owner?: string; updated?: string; updated_by?: string };
/** B17, B34, B35, B40: the overview strip. */
export type AiOverviewData = { connections: { name: string; used_tokens: number; budget_tokens: number; percent: number | null; warn: boolean; yours: boolean }[];
  connections_ready: number; skills: number; knowledge_bases: number; month: { from: string; calls: number; tokens: number; cost: Record<string, number> };
  by_person: { person: string; calls: number; tokens: number; cost: Record<string, number> }[]; by_folder: { folder: string; calls: number; tokens: number; cost: Record<string, number> }[];
  everyone: boolean; data_rules: { ai_calls_kept_days: number; skills_masking: number }; may_manage: boolean };
/** B36: a skill drafted by the assistant. */
export type SkillDraft = { draft: { display_name: string; description: string; definition: SkillDefinition }; tests: SkillTest[]; notes: string; connection: string };

declare module "../../api/cr" {
  interface CrApi {
    knowledgeBases(): Promise<KnowledgeBase[]>;
    saveKnowledgeBase(id: string | null, body: {
      name: string;
      folder: string;
      description: string;
    }): Promise<KnowledgeBase>;
    deleteKnowledgeBase(id: string): Promise<void>;
    kbSources(id: string): Promise<KbSources>;
    addKbFile(id: string, name: string, content: string): Promise<KbSources>;
    addKbPage(id: string, url: string): Promise<KbSources>;
    addKbRecords(id: string, entity: string, max: number): Promise<KbSources>;
    removeKbSource(id: string, b: { kind: "file" | "page" | "records"; name?: string; url?: string; entity?: string }): Promise<KbSources>;
    removeKbDocument(id: string, source: string): Promise<KbSources>;
    setKbDocumentFolder(id: string, source: string, folder: string): Promise<KbSources>;
    kbPassages(id: string, source: string): Promise<{ seq: number; text: string }[]>;
    refreshKb(id: string): Promise<KbSources>;
    saveKbSettings(id: string, s: Partial<KnowledgeSettings>): Promise<unknown>;
    skills(): Promise<PromptSkill[]>;
    skill(name: string, version?: number): Promise<SkillFull>;
    saveSkill(name: string, b: {
      description: string;
      definition: SkillDefinition;
      shared: boolean;
      template: boolean;
      comment: string | null;
      display_name?: string;
      share?: string[];
      test_run?: string | null;
    }): Promise<{
      name: string;
      version: number;
    }>;
    setSkillLive(name: string, version: number | null): Promise<unknown>;
    restoreSkill(name: string, version: number): Promise<{ name: string; version: number }>;
    duplicateSkill(name: string, newName: string): Promise<{ name: string; version: number }>;
    exportSkill(name: string): Promise<Record<string, unknown>>;
    importSkill(file: Record<string, unknown>, name?: string): Promise<{ name: string; version: number }>;
    skillUsedBy(name: string): Promise<SkillUse>;
    skillCalls(name: string): Promise<{ calls: SkillCall[]; days: number }>;
    skillTests(name: string): Promise<SkillTest[]>;
    saveSkillTests(name: string, tests: SkillTest[]): Promise<SkillTest[]>;
    skillTestRuns(name: string): Promise<SkillTestSummary[]>;
    runSkillTests(name: string, b: { connection: string; definition?: SkillDefinition; version?: number }): Promise<SkillTestRun>;
    guardrailSets(): Promise<Guardrails[]>;
    saveGuardrails(id: string | null, g: { name: string; description: string; rules: GuardrailRules }): Promise<Guardrails>;
    deleteGuardrails(id: string): Promise<void>;
    aiOverview(): Promise<AiOverviewData>;
    draftSkill(b: { task: string; definition?: SkillDefinition; connection?: string }): Promise<SkillDraft>;
    exportSkillMd(name: string): Promise<{ file_name: string; content: string }>;
    importSkillMd(text: string, name?: string): Promise<{ name: string; version: number }>;
    deleteSkill(name: string): Promise<void>;
    skillTemplates(): Promise<SkillTemplate[]>;
    /** RU-079: the model connections this person may try with, and their default. */
    tryConnections(): Promise<TryChoices>;
    trySkill(name: string, b: { values: Record<string, string>; connection: string; definition?: SkillDefinition }): Promise<SkillTryResult>;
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
const kbp = (id: string, rest: string) => "knowledge-bases/" + encodeURIComponent(id) + "/" + rest;
CrApi.prototype.kbSources = function (id: string) { return this.request<KbSources>("GET", kbp(id, "sources")); };
CrApi.prototype.addKbFile = function (id: string, name: string, content: string) { return this.request<KbSources>("POST", kbp(id, "sources/file"), { name, content }); };
CrApi.prototype.addKbPage = function (id: string, url: string) { return this.request<KbSources>("POST", kbp(id, "sources/page"), { url }); };
CrApi.prototype.addKbRecords = function (id: string, entity: string, max: number) { return this.request<KbSources>("POST", kbp(id, "sources/records"), { entity, max }); };
CrApi.prototype.removeKbSource = function (id: string, b) { return this.request<KbSources>("POST", kbp(id, "sources/remove"), b); };
CrApi.prototype.removeKbDocument = function (id: string, source: string) { return this.request<KbSources>("POST", kbp(id, "documents/remove"), { source }); };
CrApi.prototype.setKbDocumentFolder = function (id: string, source: string, folder: string) { return this.request<KbSources>("POST", kbp(id, "documents/folder"), { source, folder }); };
CrApi.prototype.kbPassages = async function (id: string, source: string) { return (await this.request<{ passages?: { seq: number; text: string }[] }>("GET", kbp(id, "passages?source=" + encodeURIComponent(source)))).passages ?? []; };
CrApi.prototype.refreshKb = function (id: string) { return this.request<KbSources>("POST", kbp(id, "refresh"), {}); };
CrApi.prototype.saveKbSettings = function (id: string, s) { return this.request("PUT", kbp(id, "settings"), s); };
// ---- Prompt Skills (reviewed prompt templates, versioned) and AI governance (every AI call) ----

CrApi.prototype.skills = async function () { return (await this.request<{ skills?: PromptSkill[] }>("GET", "skills")).skills ?? []; };
CrApi.prototype.skill = function (name: string, version?: number) { return this.request<SkillFull>("GET", "skills/" + encodeURIComponent(name) + (version ? "?version=" + version : "")); };
CrApi.prototype.saveSkill = function (name, b) { return this.request<{ name: string; version: number }>("PUT", "skills/" + encodeURIComponent(name), b); };
const sk = (name: string, rest: string) => "skills/" + encodeURIComponent(name) + "/" + rest;
CrApi.prototype.setSkillLive = function (name: string, version: number | null) { return this.request("PUT", sk(name, "live"), { version }); };
CrApi.prototype.restoreSkill = function (name: string, version: number) { return this.request<{ name: string; version: number }>("POST", sk(name, "restore"), { version }); };
CrApi.prototype.duplicateSkill = function (name: string, newName: string) { return this.request<{ name: string; version: number }>("POST", sk(name, "duplicate"), { name: newName }); };
CrApi.prototype.exportSkill = function (name: string) { return this.request<Record<string, unknown>>("GET", sk(name, "export")); };
CrApi.prototype.importSkill = function (file: Record<string, unknown>, name?: string) { return this.request<{ name: string; version: number }>("POST", "skills/import", name ? { file, name } : { file }); };
CrApi.prototype.skillUsedBy = function (name: string) { return this.request<SkillUse>("GET", sk(name, "used-by")); };
CrApi.prototype.skillCalls = function (name: string) { return this.request<{ calls: SkillCall[]; days: number }>("GET", sk(name, "calls")); };
CrApi.prototype.skillTests = async function (name: string) { return (await this.request<{ tests?: SkillTest[] }>("GET", sk(name, "tests"))).tests ?? []; };
CrApi.prototype.saveSkillTests = async function (name: string, tests: SkillTest[]) { return (await this.request<{ tests?: SkillTest[] }>("PUT", sk(name, "tests"), { tests })).tests ?? []; };
CrApi.prototype.skillTestRuns = async function (name: string) { return (await this.request<{ runs?: SkillTestSummary[] }>("GET", sk(name, "test-runs"))).runs ?? []; };
CrApi.prototype.runSkillTests = function (name: string, b) { return this.request<SkillTestRun>("POST", "ai-try/tests/" + encodeURIComponent(name), b); };
CrApi.prototype.saveGuardrails = function (id: string | null, g) { return this.request<Guardrails>(id ? "PUT" : "POST", "ai-guardrails" + (id ? "/" + encodeURIComponent(id) : ""), g); };
CrApi.prototype.deleteGuardrails = async function (id: string) { await this.request("DELETE", "ai-guardrails/" + encodeURIComponent(id)); };
CrApi.prototype.aiOverview = function () { return this.request<AiOverviewData>("GET", "ai-overview"); };
CrApi.prototype.draftSkill = function (b) { return this.request<SkillDraft>("POST", "skills/assistant", b); };
CrApi.prototype.exportSkillMd = function (name: string) { return this.request<{ file_name: string; content: string }>("GET", sk(name, "export") + "?as=md"); };
CrApi.prototype.importSkillMd = function (text: string, name?: string) { return this.request<{ name: string; version: number }>("POST", "skills/import", name ? { file: text, name } : { file: text }); };
CrApi.prototype.guardrailSets = async function () { return (await this.request<{ guardrails?: Guardrails[] }>("GET", "ai-guardrails")).guardrails ?? []; };
CrApi.prototype.deleteSkill = async function (name: string) { await this.request("DELETE", "skills/" + encodeURIComponent(name)); };
CrApi.prototype.skillTemplates = async function () { return (await this.request<{ templates?: SkillTemplate[] }>("GET", "skills/templates")).templates ?? []; };
CrApi.prototype.tryConnections = function () { return this.request<TryChoices>("GET", "ai-try/connections"); };
CrApi.prototype.trySkill = function (name: string, b: { values: Record<string, string>; connection: string; definition?: SkillDefinition }) { return this.request<SkillTryResult>("POST", "ai-try/skill/" + encodeURIComponent(name), b); };
CrApi.prototype.askKnowledgeBase = function (id: string, b: { question: string; top_k: number; connection: string }) { return this.request<KnowledgeAskResult>("POST", "ai-try/knowledge/" + encodeURIComponent(id), b); };

CrApi.prototype.skillFromTemplate = function (template: string, name: string) { return this.request<{ name: string }>("POST", "skills/from-template", { template, name }); };
