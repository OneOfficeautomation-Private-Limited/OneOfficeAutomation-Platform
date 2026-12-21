import { CrApi, CrFailure, type CrError } from "../../api/cr";

/**
 * coe's part of the console's API client (docs/architecture/13-modules.md, phase 6): its methods are added
 * to CrApi when this file is loaded (its pages import it), so the kernel's client (api/cr.ts) carries no module's calls.
 * The Ideas workflow (21 Dec 2026): stages with allowed moves, assignees, test rounds, stage dates, reports and settings.
 */
export type StageKind = "open" | "approved" | "building" | "testing" | "live" | "closed";
export type MoveAction = "forward" | "back" | "reject" | "hold" | "withdraw" | "decommission" | "reopen";
export type StageMove = { to: string; action: MoveAction };
/** A stage of the workflow, as Workflow settings keep it. */
export type Stage = { key: string; name: string; colour: string; kind: StageKind; acts: "" | "assess" | "build" | "test" | "manage"; actors: string;
  assignee: string; approval: boolean; approvers: string; limit_days?: number | null; checks: string[]; moves: StageMove[] };
/** What the person may do to an idea now (the server works it out). */
export type IdeaAction = { action: MoveAction | "resume" | "reassign" | "move"; to: string; name: string };
/** A scoring question: marked 1 to 5; "automatable" questions must all be marked for a score, "benefit" ones add to the benefit. */
export type ScoreQuestion = { key: string; name: string; help_1?: string; help_5?: string; weight: number; part: "automatable" | "benefit" };
export type ComplexityLevel = { key: string; name: string; ease: number };
export type ScoringRules = { questions: ScoreQuestion[]; weight_automatable: number; weight_benefit: number; weight_ease: number;
  hours_scale: "log" | "linear"; hours_full: number; hours_weight: number; complexity: ComplexityLevel[]; complexity_default: string };
export type ScoreParts = { score?: number | null; parts: { part: "automatable" | "benefit" | "ease"; value?: number | null; weight: number }[]; missing: string[]; complexity?: string };
export type Department = { name: string; hourly_cost?: number | null };
export type TestRound = { id?: string; stage: string; round_no: number; passed?: number | null; failed?: number | null; result: "passed" | "failed";
  notes?: string | null; tester: string; tested_at: string };
export type HistoryEntry = { from_stage?: string | null; to_stage: string; reason?: string | null; by_user: string; moved_at: string; action?: string | null };
export type TimelineStage = { key: string; name: string; kind: StageKind; colour: string; actual_in?: string | null; actual_out?: string | null;
  planned_start?: string | null; planned_end?: string | null; current: boolean; late: number; days?: number | null };
export type IdeaComment = { id: string; body: string; author: string; created: string };
export type IdeaFile = { id: string; name: string; content_type?: string; bytes: number; uploaded_by: string; uploaded: string };

/** An automation idea, as the list and the idea's page show it; the score, savings and dates are worked out by the server. */
export type Idea = { id: string; title: string; description?: string | null; department?: string | null; process_owner?: string | null; status: string;
  volume_month?: number | null; minutes_each?: number | null; hourly_cost?: number | null; complexity?: string | null; rules_score?: number | null;
  structured_score?: number | null; stable_score?: number | null; bot_path?: string | null; notes?: string | null; submitted_by: string; submitted: string;
  updated?: string; updated_by?: string | null; votes: number; voted: boolean; mine: boolean; hours_year: number; value_year?: number | null; score?: number | null;
  runs_30_days?: number; hours_saved_30_days?: number | null;
  owner?: string | null; builder?: string | null; target_date?: string | null; money_year?: number | null; error_rate?: number | null;
  compliance_risk?: number | null; customer_impact?: number | null; marks?: Record<string, number>; inputs?: string | null;
  pending_stage?: string | null; approval_state?: string | null; approval_by?: string | null; approval_at?: string | null; approval_comment?: string | null;
  assignee?: string | null; stage_entered?: string | null; hold_from?: string | null; days_in_stage?: number; due?: string | null; overdue?: number;
  stage_kind?: StageKind; stage_name?: string; currency?: string; cost_of_hour?: number | null; expected_hours_month?: number | null; below_expected?: boolean;
  score_parts?: ScoreParts;
  assigned_to_me?: boolean; actions?: IdeaAction[]; may_act?: boolean; can_edit?: boolean; comments?: number; files?: number; last_test?: TestRound | null };
/** One idea with what its page needs. */
export type IdeaDetail = Idea & { comment_list: IdeaComment[]; file_list: IdeaFile[]; history: HistoryEntry[]; tests: TestRound[];
  plan: Record<string, { start?: string; end?: string }>; timeline: TimelineStage[]; can_edit_process: boolean; can_assess: boolean; can_deliver: boolean;
  can_assign: boolean; can_plan: boolean; can_test: boolean };
export type SavedView = { id: string; name: string; query: string };
export type IdeaList = { ideas: Idea[]; can_manage: boolean; can_assess?: boolean; can_configure?: boolean; can_suggest?: boolean; can_build?: boolean;
  statuses: string[]; stages?: Stage[]; scoring?: ScoringRules; departments?: Department[]; currency?: string; features?: Record<string, boolean>;
  access?: { visibility: "all" | "teams"; separation: boolean }; flag_below_percent?: number; me?: string; my_principals?: string[];
  views?: SavedView[]; hidden_columns?: string[] | null; files?: { types?: string[]; max_mb?: number } & Record<string, unknown> };
export type IdeaSettings = Record<string, unknown> & { stages?: Stage[]; scoring?: ScoringRules; departments?: Department[];
  money?: { hourly_cost?: number | null; currency?: string; flag_below_percent?: number }; features?: Record<string, boolean>;
  access?: { visibility: "all" | "teams"; separation: boolean }; files?: Record<string, unknown> };
export type StageReport = { key: string; name: string; kind: StageKind; colour: string; count: number; hours_year: number; value_year: number; late: number;
  average_days?: number | null; limit_days?: number | null; sent_back: number; test_rounds: number; test_pass_percent?: number | null };
export type IdeasReport = { stages: StageReport[]; live: { id: string; title: string; department?: string | null; bot_path?: string | null; expected_hours_month?: number | null;
  hours_saved_30_days?: number | null; runs_30_days?: number; below_expected?: boolean }[]; expected_hours_month: number; saved_hours_30_days: number; currency?: string;
  flag_below_percent?: number };

declare module "../../api/cr" {
  interface CrApi {
    ideas(): Promise<IdeaList>;
    idea(id: string): Promise<IdeaDetail>;
    saveIdea(id: string | null, body: Partial<Idea> & { reason?: string }): Promise<Idea>;
    voteIdea(id: string): Promise<Idea>;
    deleteIdea(id: string): Promise<void>;
    /** Moves an idea along the workflow (forward, send back, reject, hold, resume, withdraw, decommission, reopen). */
    moveIdea(id: string, stage: string, reason?: string): Promise<Idea>;
    /** Several ideas at once: a stage, or an assignee; each result says whether it went through. */
    bulkIdeas(ids: string[], change: { stage?: string; assignee?: string; reason?: string }): Promise<{ results: { id: string; ok: boolean; error?: string }[] }>;
    assignIdea(id: string, assignee: string, reason?: string): Promise<IdeaDetail>;
    recordIdeaTest(id: string, round: { result: "passed" | "failed"; passed?: number | null; failed?: number | null; notes?: string }): Promise<IdeaDetail>;
    planIdea(id: string, plan: Record<string, { start?: string; end?: string } | null>, reason?: string): Promise<IdeaDetail>;
    commentIdea(id: string, text: string): Promise<IdeaDetail & { mentioned?: string[] }>;
    deleteIdeaComment(id: string, comment: string): Promise<IdeaDetail>;
    uploadIdeaFile(id: string, file: File): Promise<IdeaDetail>;
    deleteIdeaFile(id: string, file: string): Promise<IdeaDetail>;
    ideaFileUrl(id: string, file: string): string;
    startBuildingIdea(id: string): Promise<IdeaDetail>;
    similarIdeas(title: string): Promise<{ id: string; title: string; status: string; submitted_by: string; similarity: number }[]>;
    ideaSettings(): Promise<IdeaSettings>;
    saveIdeaSettings(patch: Partial<IdeaSettings>): Promise<IdeaSettings>;
    saveIdeaView(name: string, query: string): Promise<{ views: SavedView[] }>;
    deleteIdeaView(id: string): Promise<{ views: SavedView[] }>;
    ideaColumns(hidden: string[]): Promise<{ hidden_columns: string[] }>;
    ideasReport(): Promise<IdeasReport>;
    ideasCsv(ids: string[]): Promise<Blob>;
  }
}

const at = (id: string) => "ideas/" + encodeURIComponent(id);
CrApi.prototype.ideas = async function () { return this.request<IdeaList>("GET", "ideas"); };
CrApi.prototype.idea = async function (id: string) { return this.request<IdeaDetail>("GET", at(id)); };
CrApi.prototype.saveIdea = async function (id: string | null, body: Partial<Idea> & { reason?: string }) { return this.request<Idea>(id ? "PUT" : "POST", id ? at(id) : "ideas", body); };
CrApi.prototype.voteIdea = async function (id: string) { return this.request<Idea>("POST", at(id) + "/vote"); };
CrApi.prototype.deleteIdea = async function (id: string) { await this.request("DELETE", at(id)); };
CrApi.prototype.moveIdea = async function (id: string, stage: string, reason?: string) { return this.request<Idea>("POST", at(id) + "/move", { stage, reason: reason || undefined }); };
CrApi.prototype.bulkIdeas = async function (ids: string[], change: { stage?: string; assignee?: string; reason?: string }) {
  return this.request<{ results: { id: string; ok: boolean; error?: string }[] }>("POST", "ideas/bulk-move", { ids, ...change }); };
CrApi.prototype.assignIdea = async function (id: string, assignee: string, reason?: string) { return this.request<IdeaDetail>("POST", at(id) + "/assign", { assignee, reason: reason || undefined }); };
CrApi.prototype.recordIdeaTest = async function (id: string, round: { result: "passed" | "failed"; passed?: number | null; failed?: number | null; notes?: string }) {
  return this.request<IdeaDetail>("POST", at(id) + "/tests", round); };
CrApi.prototype.planIdea = async function (id: string, plan: Record<string, { start?: string; end?: string } | null>, reason?: string) {
  return this.request<IdeaDetail>("PUT", at(id) + "/plan", { plan, reason: reason || undefined }); };
CrApi.prototype.commentIdea = async function (id: string, text: string) { return this.request<IdeaDetail & { mentioned?: string[] }>("POST", at(id) + "/comments", { text }); };
CrApi.prototype.deleteIdeaComment = async function (id: string, comment: string) { return this.request<IdeaDetail>("DELETE", at(id) + "/comments/" + encodeURIComponent(comment)); };
CrApi.prototype.uploadIdeaFile = async function (id: string, file: File) {
  const res = await this.fetcher(this.base + at(id) + "/files?" + new URLSearchParams({ name: file.name }).toString(),
    { method: "POST", credentials: "same-origin", headers: { "X-OOA-Request": "1", "Content-Type": file.type || "application/octet-stream" }, body: file });
  const text = await res.text();
  let d: IdeaDetail & { error?: CrError } = {} as IdeaDetail;
  try { d = JSON.parse(text); } catch { /* not JSON */ }
  if (!res.ok) throw new CrFailure(res.status, d.error ?? { code: "HTTP." + res.status, message: res.statusText || "Upload failed" });
  return d;
};
CrApi.prototype.deleteIdeaFile = async function (id: string, file: string) { return this.request<IdeaDetail>("DELETE", at(id) + "/files/" + encodeURIComponent(file)); };
CrApi.prototype.ideaFileUrl = function (id: string, file: string) { return this.base + at(id) + "/files/" + encodeURIComponent(file); };
CrApi.prototype.startBuildingIdea = async function (id: string) { return this.request<IdeaDetail>("POST", at(id) + "/start-building"); };
CrApi.prototype.similarIdeas = async function (title: string) {
  return (await this.request<{ ideas?: { id: string; title: string; status: string; submitted_by: string; similarity: number }[] }>("GET", "ideas/similar?title=" + encodeURIComponent(title))).ideas ?? []; };
CrApi.prototype.ideaSettings = async function () { return this.request<IdeaSettings>("GET", "ideas/settings"); };
CrApi.prototype.saveIdeaSettings = async function (patch: Partial<IdeaSettings>) { return this.request<IdeaSettings>("PUT", "ideas/settings", patch); };
CrApi.prototype.saveIdeaView = async function (name: string, query: string) { return this.request<{ views: SavedView[] }>("POST", "ideas/views", { name, query }); };
CrApi.prototype.deleteIdeaView = async function (id: string) { return this.request<{ views: SavedView[] }>("DELETE", "ideas/views/" + encodeURIComponent(id)); };
CrApi.prototype.ideaColumns = async function (hidden: string[]) { return this.request<{ hidden_columns: string[] }>("PUT", "ideas/columns", { hidden }); };
CrApi.prototype.ideasReport = async function () { return this.request<IdeasReport>("GET", "ideas/report"); };
CrApi.prototype.ideasCsv = async function (ids: string[]) {
  const res = await this.fetcher(this.base + "ideas/export", { method: "POST", credentials: "same-origin", headers: { "X-OOA-Request": "1", "Content-Type": "application/json" },
    body: JSON.stringify({ ids }) });
  if (!res.ok) { let d: { error?: CrError } = {}; try { d = JSON.parse(await res.text()); } catch { /* not JSON */ } throw new CrFailure(res.status, d.error ?? { code: "HTTP." + res.status, message: res.statusText || "Failed" }); }
  return res.blob();
};
