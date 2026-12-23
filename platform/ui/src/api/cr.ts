import type { MsSignInStart, MsSignInState } from "../components/MicrosoftSignIn";
import { announceSessionEnd } from "./sessionEnd";

/**
 * The typed client for One CommandCenter API (the same routes today's console uses). The browser keeps the session
 * in an HttpOnly cookie; every change carries X-OOA-Request, which the server needs against cross-site requests.
 */
export type CrUser = { id: string; username: string; display_name: string; role: string; permissions: string[]; roles?: string[];
  must_change?: boolean; mfa_enabled?: boolean; mfa_setup_required?: boolean; leads_team?: boolean; announcement?: string; license_banner?: string;
  /** Settings: sign out after this many minutes without activity; and days left before the password must be changed (within the warning). */
  idle_minutes?: number; password_expires_in_days?: number;
  /** Settings: which One CommandCenter this is (shown in the top bar), and the time zone new schedules start with. */
  environment?: Environment; default_time_zone?: string;
  /** On the cloud (G4): the workspace name and the person's account on the company website. */ tenant?: string; account_url?: string };
/** This One CommandCenter's name and colour (Settings > General). */
export type Environment = { label: string; colour: string };
/** Signing in: the person, or (two-step sign-in) a token to send with the code. */
/** An API key: its scope is "all" (everything the person may do) or "repo" (the repository only, for build pipelines; Phase 4.1). */
export type ApiKey = { id: string; name: string; created?: string; expires?: string | null; last_used?: string | null; scope?: "all" | "repo" };
export type SignIn = { user?: CrUser; token?: string; mfa_required?: boolean; mfa_token?: string };
/** The Home page's figures (GET dashboard). */
export type Dashboard = {
  running: number; queued: number; waiting_person?: number; success_24h: number; failed_24h: number; success_rate_24h?: number | null; avg_duration_ms_24h?: number | null;
  devices_online: number; devices_total: number; bots: number; schedules: number; queue_items_waiting?: number; hours_saved_30d?: number; open_tasks?: number;
  my_recent_agents?: { path: string; latest_version: number; locked_by?: string | null; updated?: string }[];
  my_recent_runs?: { id: string; bot_path: string; status: string; created?: string; finished?: string }[];
  days?: { date: string; success: number; failed: number; stopped: number; active: number }[];
  /** monitor review X1: older runs are still being counted into the figures */
  counting?: boolean;
};
/** One work queue's insights for a period (GET analytics/queues). */
export type QueueInsight = { id: string; name: string; sla_minutes?: number | null; processing: boolean; bot_path?: string | null; pool_id?: string | null;
  counts: Record<string, number>; waiting: number; oldest_waiting?: string | null; overdue?: number; at_risk?: number; added: number; finished: number; success: number; failed: number;
  success_rate: number | null; in_time_rate: number | null; per_hour: number; avg_handling_ms: number | null; avg_wait_ms: number | null; runners_needed: number | null;
  errors: { code: string; items: number }[]; by_day: { day: string; added: number; finished: number }[] };
/** A SCIM token for an identity provider (the token itself is shown only when made). */
export type ScimToken = { id: string; name: string; created: string; created_by: string; last_used?: string | null };
/** An export bundle: each agent's exact version with a checksum (and the agents they call), to import in another One CommandCenter. */
export type AgentBundle = { format: string; format_version?: number; exported_at?: string; exported_by?: string; source?: string; checksum?: string; toolkits?: string[];
  agents: { path: string; bot_id?: string; name?: string; version: number; production?: boolean; included_as?: string; sha256?: string; content?: unknown }[] };
/** What happened to each agent of an import (or promotion): created, updated, skipped, failed or not imported. */
export type ImportResult = { ok: boolean; imported: number; results: { path: string; status: string; version?: number; error?: { code?: string; message: string } }[] };
/** The code analysis policy: each rule on or off, error or warning, its settings; and whether check-ins with errors are refused. */
export type CodePolicy = { enforce_at_checkin: boolean; rules: Record<string, { enabled: boolean; severity: "error" | "warning"; description: string; params: Record<string, unknown> }> };
/** A version's code analysis: errors, warnings and each finding. */
export type CodeReport = { path: string; version: number; errors: number; warnings: number; passed: boolean; analyzed?: string; analyzed_by?: string;
  violations: { rule: string; severity: "error" | "warning"; step?: string | null; message: string }[] };
/** A file kept in the repository (a template, workbook or list agents use); runners receive it before a run. */
export type RepoFile = { path: string; size: number; sha256?: string; content_type?: string; updated?: string; updated_by?: string; version: number; folder: string; access: string };
export type AlertKind = "run_failed" | "failure_rate" | "run_long" | "runner_offline" | "queue_overdue" | "ai_budget" | "agent_raised" | "schedule_missed"
  | "run_waiting" | "runner_old_version" | "pool_no_runner" | "trigger_events_kept" | "queue_held" | "run_succeeded" | "run_ended";
/** A notification in the bell (G2 N1): about a run, a runner or an alert; read is this person's own. */
export interface AppNotification {
  id: string; event: string; severity: "critical" | "error" | "warning" | "info" | "success"; title: string; message?: string | null; link?: string | null;
  alert_id?: string | null; created: string; cleared?: string | null; read: boolean;
}
export interface NotificationList { enabled: boolean; notifications?: AppNotification[]; unread?: number; more?: boolean }
/** How a person is told about one event (G2 N2): in the app, e-mail at once, in the summary; locked by an administrator. */
export interface NotificationChoice { in_app: boolean; email_now: boolean; summary: boolean; locked: boolean; from: "default" | "workspace" | "role" | "person" }
export type NotificationChannel = "in_app" | "email_now" | "summary";
export type SummaryEvery = "off" | "hourly" | "daily";
export interface NotificationPrefs { events: ({ event: string; label: string; severity: AppNotification["severity"] } & NotificationChoice)[]; channels: NotificationChannel[]; may_set_defaults: boolean;
  /** N3: whether e-mail can go out (an account picked), whether the person has an address, and their summary choice. */
  mail?: { ready: boolean; has_address: boolean; summary_every: SummaryEvery; summary_hour: number } }
export interface NotificationDefaults {
  events: { event: string; label: string; severity: AppNotification["severity"]; catalogue: NotificationChoice }[];
  rows: ({ scope: "workspace" | "role"; role: string | null; event: string; updated?: string; updated_by?: string } & NotificationChoice)[];
  channels: NotificationChannel[];
}
/** An alert a rule raised: open, acknowledged (seen) or cleared (its state ended, or its rule was deleted). */
export type Alert = { id: string; rule_id: string; rule_name?: string; kind: AlertKind; subject: string; subject_label?: string; message: string; severity: "warning" | "critical";
  status: "open" | "acknowledged" | "cleared"; raised: string; cleared?: string | null; acknowledged?: string | null; acknowledged_by?: string | null; link?: string | null;
  delivery?: { bell?: string[]; inbox?: string[]; emailed?: string[]; not_emailed?: string[]; note?: string; webhook?: string; teams?: string[]; not_teams?: string[]; teams_note?: string;
    /** Monitor review AL1: recipients left out because they may not see what the alert is about; outside channels told without details. */
    left_out?: string[]; without_details?: boolean; teams_waiting?: string[];
    /** AL8: why nobody was told (snoozed, quiet hours). */
    held?: string } | null;
  /** AL4: who is on it, and the acknowledgement's comment; AL8: when it went to the rule's escalation list. */
  taken_by?: string | null; ack_comment?: string | null; escalated?: string | null };
/** A feature module running in this One CommandCenter (Settings > This One CommandCenter). */
export type ModuleInfo = { id: string; name: string; version: string; schema: number };

/** My account (round 3, item 9). */
export type MyProfile = { username: string; display_name: string; first_name?: string; last_name?: string; email?: string; created?: string; last_login?: string;
  last_sign_in_from?: string; roles: string[]; permissions: string[]; teams: { name: string; lead: boolean }[]; license_seats: string[]; mfa_enabled: boolean;
  sign_in: string; password_expires?: string };
export type MySession = { id: string; created: string; expires: string; from: string; current: boolean };
export type MyDevices = { default_runner: string | null; hint?: string; can_choose?: boolean; can_connect?: boolean; credentials_set?: boolean;
  runners: { id: string; name: string; computer?: string; platform?: string; version?: string; last_seen?: string; status: string; shared: boolean; default: boolean;
    local?: boolean; login?: { state: "waiting" | "ok" | "applied" | "failed"; error?: string; at?: string } | null }[] };
export type CrError = { code: string; message: string; hint?: string; suggestedFix?: string;
  /** What the server adds about the error, such as the field at fault (apps, A20). */
  details?: Record<string, unknown> };
/** A run of an agent, as the runs list gives it; a running run carries its progress. */
/** Run review R10: failed runs with one error (its code, or the first words of its message). */
export type RunFailureGroup = { key: string; code?: string; message?: string; runs: number; agents: string[]; last?: string; run_ids: string[] };
/** Run review R10/X7: where a run came from (a schedule, trigger or work queue, and the queue item it worked). */
export type RunSource = { kind?: string; id?: string; name?: string; gone?: boolean; queue_item?: { id: string; queue_id: string; reference?: string | null; status: string } };
export type Run = { id: string; bot_path: string; version?: number; device_id?: string; device_name?: string | null; status: string;
  requested_by?: string; on_behalf_of?: string | null; run_as?: string | null; run_mode?: string; source?: string; created?: string; started?: string | null; finished?: string | null;
  duration_ms?: number | null; error?: string | null; pause_requested?: boolean; cancel_requested?: boolean; steps?: number | null;
  /** Run review R10/X7: read with one run. */ source_link?: RunSource;
  /** Run review R19: the pool it was sent to (a run with no runner yet waits for one of it). */ pool_id?: string | null;
  progress?: { total: number; finished: number; action?: string; step_id?: string }; inputs?: string | Record<string, unknown> | null; outputs?: string | Record<string, unknown> | null;
  /** Phase 3.7: the runner's type (serverless for serverless runs), steps found by a fallback locator, and what a suspended run waits for. */
  device_type?: string | null; healed_steps?: number | null; waiting_for?: { kind: RunWait["kind"]; ref?: string | null } | null };
/**
 * One model call a run made: what for, which model, tokens, time, what was masked and the tools it asked for. Phase 4.11:
 * its cost (from the connection's prices, in the connection's currency), the step and the sub-run it came from.
 */
export type AiCall = { ts: string; purpose?: string; provider?: string; model?: string; connection?: string; input_tokens?: number; output_tokens?: number;
  latency_ms?: number; masked?: Record<string, number> | null; tool_calls?: string[] | null; cost?: number; currency?: string; step_id?: string | null; sub_run_id?: string | null };
/** Amounts per currency ("" when the connection names none); amounts in different currencies are never added together. */
export type Costs = Record<string, number>;
/**
 * One span of a run's trace (Phase 4.11): the run itself, a child agent or an AI agent's tool run ("run"), or one pass of
 * a step ("step"), nested by parent. Times are in milliseconds since 1970. ai: the step's own AI calls.
 */
export type TraceSpan = { id: string; parent: string | null; depth: number; kind: "run" | "step"; run: string; step?: string; name: string;
  start: number | null; end: number | null; duration_ms: number | null; status: string | null; code?: string; retries?: number; healed?: string;
  ai?: { calls: number; input_tokens: number; output_tokens: number; cost: Costs }; ai_calls?: AiCall[] };
/**
 * "Why did this fail?" (Phase 4.12): the plain answer from the error catalogue, always; and a short explanation from the
 * person's allowed model, marked as AI-written, when AI is on (otherwise ai is null and ai_note says why).
 */
export type RunExplanation = { run_id: string; bot_path: string; status: string;
  plain: { code: string; message: string; meaning: string; fix: string; catalogue_fix?: string; in_catalogue: boolean; retryable?: boolean;
    step?: { id: string; action?: string }; child?: { run_id: string; step_id?: string } };
  ai: { text: string; ai_written: true; connection?: string | null; language: string } | null; ai_note?: string; log_lines_sent: number };
/** Phase 4.13: feedback on an AI answer; question and answer are kept as a snapshot with personal data masked. */
export type AiFeedbackInput = { kind: "chat" | "run_explain" | "studio_assistant" | "agent_step"; rating: 1 | -1; comment?: string; ref: string;
  run_id?: string; step_id?: string; connection?: string; question?: string; answer?: string };
/** A run's trace, built from its events: spans in the order they started, totals, and whether it was cut (very long runs). */
export type RunTraceData = { run: { id: string; bot_path: string; status: string; error_code?: string; duration_ms?: number | null }; spans: TraceSpan[];
  totals: { spans: number; steps: number; failed_steps: number; sub_runs: number; ai_calls: number; input_tokens: number; output_tokens: number; cost: Costs; duration_ms: number | null };
  truncated: boolean };
/**
 * One event a run reported (step started, finished or failed, a log line, a variable set). runId is the run that emitted
 * it: the run itself, or a child agent or an AI agent's tool run inside it (Phase 4 G-b), whose step ids may repeat the run's.
 */
export type RunEvent = { seq: number; type: string; ts?: number | string; stepId?: string; runId?: string; data?: Record<string, unknown> };
/** A page an optional module adds (Document Automation, for one): where its own pages are. */
export type ConsolePlugin = { id: string; name: string; description: string; path: string };
/** A machine running the OneRunner (a device), as GET devices gives it. */
export type Runner = { id: string; name: string; hostname?: string; os?: string; agent_version?: string; enabled: boolean;
  status: "online" | "offline" | "disabled"; last_seen?: string | null; registered?: string; registered_by?: string; log_level?: string;
  device_type?: string; session_state?: string | null; after_run?: string; lifespan?: string; up_to_date?: boolean; update_requested?: boolean | string | null;
  version_status?: string; default_users?: string[]; running?: number; toolkits?: string | null;
  /** Run review R17: runs waiting for it (and since when), and the last 24 hours' results. */
  queued?: number; oldest_queued?: string | null; succeeded_24h?: number; failed_24h?: number;
  nickname?: string | null; description?: string | null; maintenance?: "drain" | "stop" | null; maintenance_since?: string | null; maintenance_by?: string | null;
  cpu_pct?: number | null; mem_pct?: number | null; cpu_max?: number | null; mem_max?: number | null; cpu_limit?: number; mem_limit?: number; over_limit?: string };
/** Logs or a screen picture a runner sent when asked: waiting while asked and not answered, unanswered after 2 minutes. */
export type RunnerFile = { taken?: string; requested_by?: string | null; error?: string | null; content?: string | null; asked?: string; waiting?: boolean; unanswered?: boolean };
/** A user as the Users page lists them. */
export type CrPerson = { id: string; username: string; display_name?: string | null; first_name?: string | null; last_name?: string | null; description?: string | null;
  email?: string | null; role: string; roles?: string[]; enabled: boolean; must_change?: boolean; last_login?: string | null; created?: string | null;
  locked_until?: string | null; mfa_enabled?: boolean;
  /** Manage review P6/P9: where the account comes from (local, directory, sso), its status worked out on the server, and whether you may act on them. */
  source?: "local" | "directory" | "sso"; directory?: string | null; status?: string; may_act?: boolean; may_unlock?: boolean };
/** Manage review P9: one page of the Users list from the server (total: those that match; all, active, locked: everyone). */
export type CrUsersPage = { users?: CrPerson[]; total?: number; all?: number; active?: number; locked?: number };
/** Manage review P10: one line of a CSV import, as the preview or the import says it. */
export type CrImportRow = { line: number; username: string; display_name?: string; email?: string; role: string; further_roles: string[]; teams: string[];
  errors: string[]; status: "ready" | "error" | "created"; temporary_password?: string; mailed?: boolean };
export type CrImportResult = { rows: CrImportRow[]; ready: number; errors: number; created: number; ignored_columns: string[]; mail_set_up?: boolean };
/** A role: built-in (fixed, may be switched off in Settings) or custom; members hold it as main or further role. */
export type CrRole = { name: string; builtin: boolean; description?: string | null; permissions: string[]; switched_off?: boolean;
  members?: string[]; users?: number; created_by?: string | null; created?: string | null; version?: string };
/** A team: named team:NAME in folder permissions, vault folders and work queues. */
export type CrTeam = { id: string; name: string; description?: string | null; created?: string; created_by?: string;
  members: { username: string; team_role: "member" | "lead" }[]; used_in?: string[]; members_version?: string };
/** A vault folder (a locker) as the caller sees it: their place in it, members, credentials, an external vault link. */
export type VaultFolder = { name: string; description?: string | null; owners: string; consumers?: string | null; managers: string[]; participants: string[];
  my_role: "owner" | "manager" | "participant" | "consumer"; can_manage: boolean; created_by?: string;
  external?: { provider: string; url?: string; region?: string; allowed?: string[]; [k: string]: string | string[] | undefined } | null;
  credentials: { name: string; attribute: string; updated?: string; updated_by?: string }[];
  credential_info?: ({ name: string; owner?: string | null; user_attributes?: string[]; my_values?: string[] } & CredentialExpiry)[] };
/** A credential's expiry date (yyyy-MM-dd) and how near it is; none when it does not expire. */
export type CredentialExpiry = { expires?: string | null; days_left?: number | null; expired?: boolean; expiring_soon?: boolean };
/** Manage review V7: one row of the Credentials list as the server pages it. */
export type VaultCredentialRow = { locker: string; name: string; owner?: string | null; description?: string | null; attributes: string[]; user_attributes: string[];
  my_values: string[]; updated?: string | null; my_role: VaultFolder["my_role"]; external?: string | null; can_change: boolean; disabled?: boolean; needs_mine?: boolean } & CredentialExpiry;
export type VaultCredentialPage = { credentials: VaultCredentialRow[]; total: number; all: number; counts: { missing: number; expired: number; soon: number; disabled: number };
  facets: { folders: string[] } };
/** Manage review V6: where a credential is used, and a deleted credential that can still be restored. */
export type VaultUse = { kind: string; id: string; name: string; field: string };
export type DeletedCredential = { id: string; locker: string; name: string; deleted: string; deleted_by?: string | null; reason: string; purge_after: string; values: number; name_taken: boolean };
export type VaultCredential = { locker: string; name: string; owner?: string | null; description?: string | null; can_change: boolean; my_values: string[]; disabled?: boolean;
  attributes: { attribute: string; user_provided: boolean; description?: string | null; masked?: boolean; password_only?: boolean; updated?: string; updated_by?: string }[] } & CredentialExpiry;
/** A value the person must fill in themselves (a user-provided attribute of a credential their runs use). */
export type VaultRequest = { locker: string; name: string; attribute: string; description?: string | null; credential_description?: string | null; password_only?: boolean };
export type VaultStatus = { key_source: string; key_source_detail?: string; key_fingerprint: string; vault_folders: number; values: number; personal_values: number;
  external_links: number; can_rotate: boolean };
/** One audit record: who did what to which object, with what result, from where; hash-chained. */
export type AuditRecord = { seq: number; ts: string; actor: string; action: string; object_type?: string | null; object_id?: string | null;
  details?: string | null; result: string; ip?: string | null };
/** The license of this One CommandCenter (unlicensed, evaluation, active, expiring, grace, expired …) and its seats. */
export type LicenseInfo = { state: string; customer?: string; edition?: string; features?: string[]; id?: string; issued?: string; expires?: string; days_left?: number; evaluation_ends?: string;
  grace_days?: number; grace_until?: string; bound_to?: string; problem?: string; install_id?: string; requires_server_database?: boolean; database_steps?: string;
  seats?: Record<string, { total: number; used: number }> };
export type LicenseUsage = { seats: Record<string, { label: string; total: number; used: number; idle: number }>;
  holders: { name: string; principal: string; license_type: string; assigned?: string; last_active?: string | null; runs_30_days: number; idle: boolean }[];
  trend: { snap_day: string; license_type: string; used: number; total: number }[] };
/** A field of a task's form (made in Studio's form designer). */
export type TaskFormField = { id: string; type: string; label?: string; text?: string; placeholder?: string; options?: string[]; required?: boolean; help?: string;
  min?: number; max?: number; default?: unknown;
  /** Run review Q23: its value is masked where the task's data is shown. */ sensitive?: boolean };
/** A task a workflow gives a person or role: fill in a form, approve, or read a notice. */
export type HumanTask = { id: string; title: string; description?: string | null; kind: "form" | "approval" | "notification"; status: string; assignee?: string;
  claimed_by?: string | null; completed_by?: string | null; created?: string; due?: string | null; completed?: string | null; overdue?: boolean; can_act?: boolean; outcome?: string | null;
  /** Run review Q16/Q17: the comment given when it was done, or why it was cancelled. */ task_comment?: string | null;
  /** Run review Q18/Q20: priority from its workflow step, less than a quarter of its time left, and whose task it is when seen as a delegate. */
  priority?: number | null; at_risk?: boolean; delegated_from?: string | null;
  /** Run review Q22/Q24: whose task it is when the person acts for someone else; a shared task is taken when opened. */
  on_behalf_of?: string | null; take_on_open?: boolean;
  form?: { fields?: TaskFormField[]; submitLabel?: string } | null; data?: Record<string, unknown>; result?: Record<string, unknown> | null; workflow_run_id?: string; stage?: string | null; stages?: { id: string; name: string }[];
  /** Where it comes from: its workflow's name and the request's reference. */
  workflow?: string | null; reference?: string | null;
  /** An approval's own button labels, and whether rejecting needs a reason (the workflow step says; 26 Nov 2026). */
  approve_label?: string; reject_label?: string; reason_required?: boolean };
/** A holiday calendar: dates schedules skip, and (gap G34) the weekend agents' working-day steps skip too. */
export type HolidayCalendar = { name: string; dates: string[]; weekend?: string[]; updated?: string; updated_by?: string; used_by?: number };
/**
 * A schedule: an agent run on a runner, a pool or the run-as user's default runner, every N minutes, daily, weekly,
 * monthly (rule like "days=1,15,last" or "weekday=first MON;every=3;start=2026-11") or by a cron expression (rule).
 */
export type Schedule = { id: string; name: string; bot_path: string; device_id?: string | null; pool_id?: string | null; run_as?: string | null; kind: "once" | "every" | "daily" | "weekly" | "monthly" | "cron";
  every_minutes?: number | null; at_time?: string | null; days?: string | null; rule?: string | null; time_zone: string; holiday_calendar?: string | null; missed_runs?: string | null;
  /** allow, skip, wait_one (run review S12: keep one run waiting) or stop_previous (stop the run going on). */ overlap?: string | null;
  /** Run review S12: minutes after its time that a time counts as missed (empty: One CommandCenter's setting). */ missed_grace_minutes?: number | null;
  created_by?: string; next_run?: string | null; last_run?: string | null; enabled: boolean; inputs?: string | Record<string, unknown> | null;
  /** Run review S4: the latest due time that did not start a run, and why. */
  last_skipped?: string | null; last_skip_reason?: string | null;
  /** Run review S8/S9/S11: first and last day, daily window, retry of a failed start, owner told, priority. */
  starts_on?: string | null; ends_on?: string | null; window_from?: string | null; window_to?: string | null; start_retry_minutes?: number | null; notify_failed?: boolean | null; priority?: number | null;
  /** Run review S10: skip (default), skip_weekend, next or previous working day. */ calendar_action?: string | null;
  /** Its last run, and how that run ended (queued, running, success, failed or stopped). */
  last_run_id?: string | null; last_status?: string | null };
/** A draft schedule's next times: UTC (time), in its time zone (local, with the offset), and whether a holiday skips it. */
export type SchedulePreview = { kind: string; time_zone: string; rule?: string; next_runs: { time: string; local: string; holiday: boolean }[] };
/** 29 Nov 2026: runs of other schedules on the same runner or pool that this schedule's runs would overlap. */
export type ScheduleConflicts = { minutes: number; conflicts: { schedule_id: string; schedule: string; at: string; theirs_at: string }[] };
/** 29 Nov 2026: what a schedule did: the runs it started, and the times it did not start one. */
/** One of a schedule's next runs as it will happen (29 Nov 2026): skipped, or moved here from its own time. */
export type ScheduleUpcomingRun = { time: string; local: string; holiday: boolean; change?: "skipped" | "moved"; moved_from?: string; change_id?: string; reason?: string | null; by?: string };
export type ScheduleUpcoming = { can_change: boolean; time_zone: string; runs: ScheduleUpcomingRun[] };
export type ScheduleRunChange = { id?: string; next_run?: string | null; minutes?: number; conflicts: ScheduleConflicts["conflicts"] };
export type ScheduleTimeline = { runs: { schedule_id: string; schedule: string; bot_path: string; device_id?: string | null; pool_id?: string | null; at: string; minutes: number }[]; cut?: boolean };
export type ScheduleHistoryRow = { at: string; what: string; run_id?: string; status?: string; duration_ms?: number | null; error?: string | null; details?: string | null; by?: string };
/** A trigger: an event that starts an agent, watched on a runner or checked by One CommandCenter (evaluated_on). */
export type Trigger = { id: string; name: string; kind: string; bot_path: string; device_id?: string | null; run_as?: string | null; created_by?: string; enabled: boolean;
  status?: string | null; evaluated_on?: "runner" | "server" | null; windows_only?: boolean; fire_count?: number; last_fired?: string | null; last_error?: string | null;
  folder?: string | null; pattern?: string | null; config?: Record<string, unknown> | null;
  /** Run review S15: events whose run could not start, waiting to try again, and those set aside after the last try. */
  pending?: number; set_aside?: number;
  /** Run review S19/S21/S22: pool target, limits, events held for them, and until when the replaced webhook secret works. */
  pool_id?: string | null; max_running?: number | null; dedupe_minutes?: number | null; dedupe_field?: string | null; batch_seconds?: number | null;
  active_from?: string | null; active_to?: string | null; time_zone?: string | null; held?: number; old_secret_until?: string | null };
/** Run review S15: a trigger event whose run could not start (its data is kept encrypted and never shown). */
export type TriggerPendingEvent = { id: string; created: string; attempts: number; next_try?: string | null; last_error?: string | null; status: "retry" | "dead" | "held" | "batch" | "batching"; source?: string | null };
/** Run review X2: who may run agents as a person, and the schedules and triggers that run as them. */
export type RunAsGrant = { principal: string; granted_by?: string | null; granted?: string | null };
export type RunAsUse = { id: string; name: string; bot_path: string; created_by: string; type: "schedule" | "trigger"; allowed: boolean };
/** Run review X4: one item's result in a bulk action. */
export type BulkResult = { id: string; name?: string; ok: boolean; error?: string };
/** Phase 3.9: one time a trigger fired: the run it started (with that run's status, end and duration) or why it could not start (detail). */
export type TriggerFiring = { id: string; fired: string; outcome: "started" | "failed"; run_id?: string | null; source?: string | null; detail?: string | null;
  run_status?: string | null; run_finished?: string | null; duration_ms?: number | null };
/** A trigger's history page: total for the filter; started and failed over the days the history is kept (0 = always). */
export type TriggerHistory = { firings: TriggerFiring[]; total: number; started: number; failed: number; days: number };
/** A work queue: items an agent works one by one on a runner pool, with a service level and attempts per item. */
export type WorkQueue = { id: string; name: string; description?: string | null; bot_path?: string | null; pool_id?: string | null; sla_minutes?: number | null; max_attempts: number;
  model_id?: string | null; processing: boolean; run_as?: string | null; counts: Record<string, number>; overdue?: number; encrypt_data?: boolean | null;
  /** Run review Q3: the agent could not start; dispatch waits until this time and says why. */
  dispatch_error?: string | null; dispatch_held_until?: string | null;
  /** Retry policy (29 Nov 2026): wait before trying a failed item again, doubled each time up to the longest wait; dead-letter queue for items failing for good. */
  retry_delay_seconds?: number | null; retry_doubling?: boolean | null; retry_max_delay_seconds?: number | null; dead_letter_queue?: string | null;
  /** Run review Q2: the service-level clock pauses while an item is deferred. */
  sla_pause_deferred?: boolean | null;
  /** Run review Q10: at most this many runners, its share, the hours it starts items in, and the minutes before an item's deadline it goes first. */
  max_runners?: number | null; share_weight?: number | null; window_from?: string | null; window_to?: string | null; time_zone?: string | null; deadline_minutes?: number | null;
  /** Run review Q11: what the person may do here (view, add, process, delete, manage); Q13: the queue's reasons. */
  rights?: string[]; exception_reasons?: string[] | string | null; defer_reasons?: string[] | string | null };
export type WorkItem = { id: string; reference?: string | null; status: string; attempts: number; priority: number; created?: string; finished?: string | null; defer_until?: string | null;
  data: unknown; result?: unknown; error?: unknown; run_id?: string | null; tags?: string[]; error_kind?: "business" | "system" | null;
  /** Run review Q4/Q5: the runner that worked it, and the queue a dead-letter item came from. */
  device_id?: string | null; device_name?: string | null; moved_from?: string | null;
  /** Run review Q9/Q10: who last changed it, when, and its deadline. */
  updated?: string | null; updated_by?: string | null; deadline?: string | null;
  /** Run review Q13: why it failed or was deferred. */ reason?: string | null };
/** Run review Q9: a line of an item's history: an attempt (its run) or a change someone made. */
export type WorkItemEvent = { at: string; kind: "attempt" | "change"; run_id?: string; status?: string; runner?: string | null; error?: string | null; finished?: string | null;
  actor?: string | null; action?: string; detail?: string | null };
/** Run review Q18: tasks that also go to someone else while their person is away. */
export type TaskDelegation = { id: string; from_user: string; to_target: string; starts: string; ends: string; reason?: string | null };
/** Run review Q21: one step of a task's timeline. */
export type TaskEvent = { at: string; action: string; actor?: string | null; detail?: Record<string, unknown> };
/** Run review R28/R29: a lock of the catalogue, held or free, with its definition and last holder. */
export type LockEntry = { name: string; description?: string | null; defined: boolean; capacity: number; default_lease?: number | null; wait_limit?: number | null;
  held: number; waiting: number; last_run?: string | null; last_bot?: string | null; last_released?: string | null; last_comment?: string | null };
/** GET /api/help-links (Phase 3.10): the help addresses, "off" for a hidden Help item, the schema, and the installation id for administrators. */
/** What feedback can be about (G3): key and label, as the server offers them. */
export type FeedbackKinds = Record<string, string>;
export type HelpLinksInfo = { version: string; docs_base?: string; video_base?: string; links?: Record<string, { doc?: string; video?: string }>;
  release_notes_url?: string; support_url?: string; feedback_url?: string; schema?: number; install_id?: string };
/** An entry of What's new, in Studio's format. */
export type ConsoleNewsEntry = { date: string; title: string; text: string; doc?: string };
/** The fields every item of a queue has (its work item template). */
export type ItemModel = { id: string; name: string; description?: string | null; queues?: number; fields: { name: string; type: "text" | "number" | "boolean" | "date"; required?: boolean; display?: boolean }[] };
export type GlobalValue = { name: string; value: unknown; changeable: boolean; my_value?: unknown; updated?: string; updated_by?: string;
  /** Checked by the server: text, number, boolean, date, list, record, or any (values made before types). */
  type?: "text" | "number" | "boolean" | "date" | "list" | "record" | "any";
  /** Values per team (user group): runs of the team's members use them unless the person set their own. */
  team_values?: { team_id: string; team_name: string; value: unknown }[];
  /** Manage review SD9: what it is for, and how many teams have their own value (the paged list asks for team values on demand). */
  description?: string | null; team_count?: number };
/** Manage review SD5: an earlier version of a shared value or app connection (or data record). */
export type ItemVersion = { id: string; action: "earlier" | "create" | "update" | "delete" | "restore" | string; value: unknown; changed: string; changed_by?: string | null };
/** Manage review: what uses a thing, listed before it is deleted. */
/** hidden: how many more agents there are in folders the person may not see. */
export type UsedBy = { agents: string[]; hidden?: number };
/** Manage review CN10: a connection test: each check (vault reference, address) and the result. */
export type ConnectionTest = { ok: boolean; message: string; checks: { what: string; ok: boolean; message: string; status?: number }[] };
/** Manage review SD9: a CSV import's preview or result, row by row. */
export type GlobalsImport = { rows: { row: number; name: string; action?: "create" | "update"; error?: string }[]; saved: number; errors: number };
/** A subscription to One CommandCenter's events (Manage > Event subscriptions); the secret itself is never sent back. */
export type EventSubscription = { id: string; name: string; url: string; events: string[]; format: "json" | "splunk"; filters: string[]; enabled: boolean;
  has_secret: boolean; last_status?: string | null; last_error?: string | null; last_delivery?: string | null; failures: number; created?: string; created_by?: string;
  this_node?: { delivered: number; failed: number; dropped: number };
  /** Manage review PL8: paused after failing in a row (its deliveries wait), and the deliveries kept for it. */
  paused_at?: string | null; paused_reason?: string | null; deliveries?: { waiting: number; failed: number; delivered?: number } };
export type EventSubscriptionList = { subscriptions: EventSubscription[]; types: string[]; allow_http: boolean; allow_private: boolean; metrics_token: boolean; node?: string;
  allow_internal?: string; pause_after_failures?: number };
/** One delivery of an event to a subscription (PL8); pending covers waiting, being sent and between attempts. */
export type EventDelivery = { id: string; event_id: string; event_type: string; event_time: string; status: "pending" | "delivered" | "failed"; attempts: number;
  next_try?: string | null; last_status?: string | null; last_error?: string | null; created: string; delivered_at?: string | null };
export type EventDeliveryPage = { deliveries: EventDelivery[]; total: number; counts: { pending: number; delivered: number; failed: number }; keep_days?: number };
export type EventDeliveryDetail = EventDelivery & { data?: unknown; attempts_log: { at: string; status?: string | null; error?: string | null; duration_ms?: number | null; node?: string | null }[] };
/**
 * Trace export to an OpenTelemetry collector (Phase 4.11): on or off, the address, headers whose values are vault
 * references (never the values), and how sending goes on this node.
 */
export type TraceExportSettings = { enabled?: boolean; url?: string; headers?: { name: string; ref: string }[];
  this_node?: { sent: number; failed: number; dropped: number; waiting: number; last_status?: string | null; last_error?: string | null; last_at?: string | null } };
/** An environment lock a run holds (Run > Environment locks); expired: its lease ran out, so another run may take it. */
/** A suspended run's wait (long-running agents, G36): what it waits for, until when, and the run that carried on. */
export type RunWait = { id: string; run_id: string; bot_path: string; version?: number; step_id?: string | null; kind: "time" | "task" | "queue_item" | "callback" | "job";
  ref?: string | null; status: "waiting" | "resumed" | "timed_out" | "cancelled"; resume_at?: string | null; timeout_at?: string | null; created?: string;
  created_by?: string | null; run_as?: string | null; resumed_run_id?: string | null; finished?: string | null; device_name?: string | null; suspended?: string | null };
export type EnvironmentLock = { name: string; run_id: string; device_id?: string | null; device_name?: string | null; bot_path?: string | null; held_by?: string | null;
  acquired: string; expires: string; comment?: string | null; run_status?: string | null; expired?: boolean;
  /** Run review R26/R27/R29: runs waiting for it, whether it was likely left behind, and its place in a counted lock. */
  waiting?: number; waiters?: { run_id: string; bot_path?: string | null; device_name?: string | null; since: string }[]; orphaned?: boolean; place?: number };
export type SavedConnection = { name: string; package: string; description?: string | null; values?: Record<string, unknown>; credentials?: Record<string, string>; updated?: string; updated_by?: string;
  /** Manage review CN5: header values are hidden from people who may not change connections. CN10: last use and last test. */
  headers_hidden?: boolean; last_used?: string | null; last_test?: string | null; last_test_ok?: boolean | null; last_test_message?: string | null };
/** A toolkit that takes a connection, and the inputs one holds (credential: a vault reference). */
/** Mail accounts (MA-3): a vendor from the catalogue (server, regions, how it signs in). */
export type MailProvider = { id: string; name: string; kind: "graph" | "imap"; signIn: ("microsoft" | "microsoft_app" | "app_password" | "password")[]; audience?: string;
  domains: string[]; folders?: string; imap?: { host: string; port: number; ssl: boolean };
  /** N3: the outgoing server notification e-mails go through (a region may have its own host). */
  smtp?: { host: string; port: number; security: "starttls" | "ssl" | "none" }; regions?: { id: string; name: string; host: string; smtp?: string }[]; appPasswordUrl?: string; help?: string };
export type MailStatus = "new" | "working" | "sign_in_expired" | "wrong_password" | "failed";
export type MailAccount = { id: string; name: string; provider: string; provider_name: string; address: string; sign_in: string; settings: Record<string, unknown>;
  secret_ref?: string | null; ms_signin?: string | null; signed_in_as?: string | null; owner: string; allowed: string[]; rule_mode: "first" | "every"; interval_seconds: number;
  status: MailStatus; last_check?: string | null; last_error?: string | null; last_mail?: string | null; can_use: boolean; can_change: boolean; can_write: boolean; can_send?: boolean;
  used_by: { kind: string; target: string }[]; updated?: string; updated_by?: string };
export type MailDetect = { domain: string; provider: string | null; how: "domain" | "mx" | "none"; region?: string; mx?: string };
export type MailCondition = { field: string; op: string; value: string | string[] };
export type MailConditions = { match: "all" | "any"; when: MailCondition[]; except: MailCondition[] };
export type MailRule = { id: string; account_id: string; position: number; name: string; enabled: boolean; folder?: string | null; conditions: MailConditions; says: string;
  target_kind: string; target: string; target_name: string; read_what: "attachments" | "email" | "both"; after_read: string; owner: string; matched: number; last_matched?: string | null };
export type MailTry = { looked_at: number; matched: { subject: string; from: string; date: string }[]; taken_by_earlier: number; not_matched: { subject: string; from: string; date: string }[]; says: string };
export type ConnectionKind = { package: string; name: string; inputs: { name: string; description?: string; credential?: boolean }[]; sign_in?: boolean };
/** Agents that use a toolkit: the version each needs and resolves to (Manage review K3, K7). */
export type ToolkitUse = { installed: string; versions?: string[]; hidden?: number; agents: { path: string; version: number; required?: string | null; satisfied: boolean;
  resolves_to?: string | null; default_fits?: boolean; live_version?: number; live_required?: string | null }[] };
/** One version of your own toolkit: default, newest, how many agents resolve to it, and whether it should be signed again (K2, K5, K8). */
export type CustomToolkitVersion = { id: string; toolkit_id: string; version: string; name?: string; publisher: string; sha256: string; uploaded?: string; uploaded_by?: string;
  is_default?: boolean; newest?: boolean; used_by?: number; resign?: boolean; loaded?: boolean };
/** A setting's earlier values (Manage review PL3). */
export type SettingHistory = { name: string; value: unknown; default: unknown; history: { at: string; by: string; was: unknown; now: unknown }[] };
export type Toolkit = { id: string; name: string; version?: string; versions?: string[]; description?: string | null; publisher?: string | null; actions: number; conditions?: number;
  enabled: boolean; used_by: number; custom?: boolean };
export type ModelConnection = { name: string; provider: string; model?: string | null; model_type?: string | null; base_url?: string | null; key_ref?: string | null;
  description?: string | null; allowed_roles?: string[]; monthly_tokens?: number | null; tokens_this_month?: number; calls_per_minute?: number | null; calls_per_run?: number | null;
  pii_analyzer_url?: string | null; content_check?: string | null; updated?: string; updated_by?: string;
  /** The model catalogue (1 Dec 2026): where the provider keeps the data, prices per 1,000 tokens, the provider's retirement date (YYYY-MM-DD). */
  region?: string | null; price_in_per_1k?: number | null; price_out_per_1k?: number | null; currency?: string | null; retires_on?: string | null;
  /** 4.8: where the provider keeps the data (Q14), the one fallback connection (Q12), and the connections that name this one as theirs (from the server). */
  data_region?: string | null; fallback?: string | null; fallback_of?: string[];
  /** Worked out by the server: retiring within the warning time; a model on this computer or network. */
  retiring?: boolean; local?: boolean;
  /** Manage review CN2: shown to someone who may see but not change connections (no key or addresses). */
  hidden?: boolean };
/** Manage review CN6: what uses a model connection. */
export type ModelConnectionUse = { model_names: string[]; fallback_of: string[]; default: boolean; agents: string[]; hidden?: number };
/** Manage review CN7: where a deleted model name's callers would go. */
export type AliasAfterDelete = { alias: string; defaultConnection: string | null; provider?: string; local?: boolean; region?: string | null; data_region?: string | null };
/** A model name (alias) of the AI gateway: the name services ask for, its connection and fallbacks, and this month's use. */
export type ModelAlias = { alias: string; connection: string; fallbacks: string[]; description?: string | null; provider?: string; model?: string; local?: boolean; retiring?: boolean;
  missing?: boolean; updated?: string; updated_by?: string | null;
  /** Manage review CN7: kept as unavailable: its callers get an error instead of the default connection. */
  unavailable?: boolean;
  thisMonth?: { calls: number; tokens: number; cost: Record<string, number>; byConnection: Record<string, number>; askedBy: string[] } };
/** The gateway's default connection: the one chosen (may be empty: the first by name) and the one used now. */
export type ModelDefault = { chosen: string; defaultConnection: string | null };
export type AgentApi = { id: string; name: string; bot_path: string; device_id?: string | null; pool_id?: string | null; serverless?: boolean; timeout_seconds: number; enabled: boolean;
  created_by?: string; created?: string; last_used?: string | null; calls: number; url: string };
export type RepoAgent = { path: string; bot_id?: string; name?: string; description?: string | null; latest_version: number; production_version?: number | null; locked_by?: string | null;
  updated?: string; updated_by?: string; folder?: string; access?: string; labels?: { label: string; version: number }[]; deleted_at?: string; deleted_by?: string;
  platform?: "Windows" | "Any"; size?: number; analysis?: { errors: number; warnings: number } };
export type RepoFolder = { path: string; description?: string | null; agents: number; has_permissions?: boolean; access?: string };
/** The folders a person may open; above: the names of folders on the way that they may not; topAccess: what they may do at the top level. */
export type RepoFolderTree = { folders: RepoFolder[]; above: string[]; topAccess?: string };
export type FolderPermission = { principal: string; access: string };
export type RepoVersion = { version: number; comment?: string | null; author?: string; created?: string; labels: string[] };
export type ProductionRequest = { id: string; path: string; version: number; requested_by: string; requested?: string; comment?: string | null; status: string;
  can_decide?: boolean; own_version?: boolean; decided_by?: string | null; decided?: string | null; note?: string | null };
export type FlowVariable = { name: string; type?: string; direction?: string; required?: boolean; description?: string; default?: unknown; enum?: unknown[]; private?: boolean };
export type AgentTemplate = { id: string; source: string; name: string; description?: string; category: string; publisher: string; agents: string[]; folder?: string;
  /** Document Automation processes that install with it (as drafts). */
  processes?: string[];
  /** From the store's catalogue (Get from Store): its version, its page in the store, the product version it needs. */
  version?: string; page?: string; min_product?: string; compatible?: boolean;
  /** Installed here: which version, into which folder, and whether the catalogue has a newer one. */
  installed_version?: string; installed_folder?: string; update_available?: boolean;
  /** Manage review PL9: from the server's install record, the folders it went into with the exact agent paths still there. */
  installed?: boolean; installed_in?: TemplateInstall[] };
/** One install of a template: its folder, version, when and by whom, and the paths of its agents that are still there. */
export type TemplateInstall = { folder: string; version?: string; installed?: string; by?: string; paths: string[] };
/** Where the templates come from (manage review PL10): an uploaded catalogue file, the online catalogue, or off. */
export type TemplateCatalogue = { source: "uploaded" | "online" | "off"; created?: string; uploaded?: string; uploaded_by?: string; url?: string };
/** A person in the Licenses Allocation list (manage review PL6), with the person seats they hold. */
export type SeatPerson = { username: string; name: string; state: "enabled" | "disabled" | "missing"; seats: string[] };
/** Seats given or taken back for many people at once: what happened for each. */
export type SeatBulkResult = { results: { principal: string; status: "given" | "taken back" | "unchanged" | "failed"; error?: string }[]; changed: number; failed: number };
/** A toolkit in the store's list, with whether its publisher is trusted here and which versions are installed. */
export type StoreToolkit = { id: string; name: string; summary?: string; publisher: string; version: string; publisher_key?: string; fingerprint?: string;
  trusted: "yes" | "no" | "other_key"; reserved?: boolean; min_product?: string; compatible: boolean; sha256?: string; page?: string; installed: string[] };
/** How installing one of a template's Document Automation processes went. */
export type TemplateProcessResult = { name: string; folder?: string; status: "created" | "skipped" | "failed"; error?: string; note?: string };
/** Runners that share work: a run sent to a pool goes to its least busy online runner. */
export type RunnerPool = { id: string; name: string; description?: string | null; devices: string[]; created_by?: string; created?: string;
  owners?: string[]; consumers?: string[]; can_manage?: boolean;
  /** Run review R15: the schedules, API tasks and work queues that send work to it. */ used_by?: string[];
  /** Run review R19: when no runner is free, and how work is shared. */ when_none?: "wait" | "fail" | null; distribution?: "least_busy" | "in_order" | null };

/**
 * What went wrong when a request got no usable answer (improvement list 12 Nov 2026, item 11): the server not answering,
 * an answer that is not the API's (a proxy's error page), or an error status without the API's own error. Each says
 * what happened and what to do, instead of the browser's "Failed to fetch" or a bare status text.
 */
export function noAnswer(who: string, status: number, statusText = ""): { code: string; message: string; suggestedFix: string } {
  if (status === 0) return { code: "NET.UNREACHABLE", message: who + " is not answering", suggestedFix: "Check that it is running and that this computer can reach it (network, VPN, proxy), then try again." };
  const fix: Record<number, string> = {
    401: "Your sign-in has ended. Sign in again.",
    403: "You do not have permission for this. An administrator can give it to your role.",
    404: "It may have been moved or deleted. Reload the page.",
    408: "The request took too long. Try again.",
    413: "What was sent is too large. Send a smaller file or fewer items.",
    429: "Too many requests at once. Wait a moment and try again.",
    502: "A proxy or gateway between you and " + who + " could not reach it. Check that it is running, then try again.",
    503: who + " is starting or busy. Try again in a minute.",
    504: "A proxy or gateway gave up waiting for " + who + ". Try again; if it keeps happening, check the server's load.",
  };
  return { code: "HTTP." + status, message: who + " answered " + status + (statusText ? " (" + statusText + ")" : ""),
    suggestedFix: fix[status] ?? (status >= 500 ? "Something failed on the server. Try again; if it keeps happening, an administrator can look in the server log." : "Reload the page and try again.") };
}

/** The message with what to do about it, as one sentence pair. */
export function withFix(e: { message: string; suggestedFix?: string | null; hint?: string }): string {
  const fix = e.suggestedFix || e.hint;
  if (!fix || e.message.includes(fix)) return e.message;
  return e.message + (/[.!?]$/.test(e.message) ? " " : ". ") + fix;
}

export class CrFailure extends Error {
  // the message carries what to do about it, so every page that shows e.message shows the fix too (item 11)
  constructor(readonly status: number, readonly error: CrError) { super(withFix(error)); }
  get code() { return this.error.code; }
}

/** A renamed or moved folder: how many agents, and other things kept for the folder, went with it. */
export type FolderMoved = { path: string; agents: number; moved?: Record<string, number> };

export class CrApi {
  /** base: where the API is, "/api/" when the console is served by One CommandCenter. */
  constructor(readonly base = "/api/", readonly fetcher: typeof fetch = (...a) => fetch(...a)) {}

  /** A request to One CommandCenter's API, for the modules' parts of this client (modules/<id>/api.ts). */
  request<T>(method: string, route: string, body?: unknown): Promise<T> { return this.call<T>(method, route, body); }

  private async call<T>(method: string, route: string, body?: unknown): Promise<T> {
    const headers: Record<string, string> = {};
    if (method !== "GET") headers["X-OOA-Request"] = "1";
    if (body !== undefined) headers["Content-Type"] = "application/json";
    let res: Response;
    try { res = await this.fetcher(this.base + route, { method, credentials: "same-origin", headers, body: body === undefined ? undefined : JSON.stringify(body) }); }
    catch { throw new CrFailure(0, noAnswer("One CommandCenter", 0)); }
    const text = await res.text();
    let data: { error?: CrError } = {};
    try { data = text ? JSON.parse(text) : {}; }
    catch { throw new CrFailure(res.status, res.ok ? { code: "HTTP.NOT_JSON", message: "One CommandCenter answered with a page instead of data", suggestedFix: "A proxy or sign-in page may be in the way. Reload the page; if it keeps happening, check the address you use." } : noAnswer("One CommandCenter", res.status, res.statusText)); }
    if (res.status === 401 && data.error?.code === "CR.UNAUTHENTICATED") announceSessionEnd();   // RU-058: the shell shows Sign in
    if (!res.ok) throw new CrFailure(res.status, data.error ?? noAnswer("One CommandCenter", res.status, res.statusText));
    return data as T;
  }

  /** The signed-in person (CR.UNAUTHENTICATED when there is no session). */
  me() { return this.call<CrUser>("GET", "auth/me"); }
  /** Where help points and what Copy support details needs (Phase 3.10); install_id only for administrators and users.manage. */
  helpLinks() { return this.call<HelpLinksInfo>("GET", "help-links"); }
  /** Help > What's new in the console (Phase 3.10); an older server has none. */
  async whatsNew() { return (await this.call<{ entries?: ConsoleNewsEntry[] }>("GET", "whats-new")).entries ?? []; }
  login(username: string, password: string, accepted = false) { return this.call<SignIn>("POST", "auth/login", accepted ? { username, password, accepted } : { username, password }); }
  loginCode(mfaToken: string, code: string) { return this.call<SignIn>("POST", "auth/mfa", { mfa_token: mfaToken, code }); }
  async logout() { await this.call("POST", "auth/logout"); }
  /** Single sign-on offered on the sign-in page: OpenID Connect and SAML, each with its button text. */
  async ssoInfo() {
    const r = await this.call<{ enabled?: boolean; label?: string; saml?: { enabled?: boolean; label?: string }; notice?: { text: string; accept: boolean }; environment?: Environment; directory?: boolean }>("GET", "auth/sso");
    return { oidc: r.enabled ? r.label || "Sign in with your organisation account" : null, saml: r.saml?.enabled ? r.saml.label || "Sign in with SAML" : null,
      notice: r.notice ?? null, environment: r.environment ?? null, directory: !!r.directory };
  }
  /** Where a single sign-on starts; the person comes back to `back`, a page of this One CommandCenter. */
  ssoStart(kind: "oidc" | "saml", back: string) { return this.base + (kind === "oidc" ? "auth/sso/start" : "auth/saml/start") + "?return=" + encodeURIComponent(back); }
  async changePassword(current: string, next: string) { await this.call("POST", "auth/password", { current, new: next }); }
  /** Two-step sign-in: a new key for an authenticator app, then turning it on with a code (gives recovery codes once). */
  mfaSetup() { return this.call<{ secret: string; otpauth_uri: string }>("POST", "auth/mfa/setup"); }
  mfaEnable(code: string) { return this.call<{ recovery_codes: string[] }>("POST", "auth/mfa/enable", { code }); }
  /** Whether OneAgentStudio is offered on this computer (it lives beside One CommandCenter under ooa server). */
  async studio() { return !!(await this.call<{ studio?: string }>("GET", "health")).studio; }
  /** The optional modules installed, each filling a page of the menu. */
  async plugins() { return (await this.call<{ plugins?: ConsolePlugin[] }>("GET", "plugins")).plugins ?? []; }
  /** Run review R7b: a token that changes when a run the person may see changes (Agent activity reads its list again then). */
  runChanges() { return this.call<{ token: string }>("GET", "runs/changes"); }
  /** Run review R7: the figures on top of Agent activity in one call (kept a few seconds by the server). */
  runSummary() {
    return this.call<{ running: number; queued: number; failed: number; succeeded: number; ended: number; completed: number; waiting_person: number; suspended: number;
      schedules_on?: number; next?: { id: string; name: string; bot_path: string; next_run: string } }>("GET", "runs/summary");
  }
  /** Runs: filter=active (queued, running), progress (those and runs waiting for a person) or history (finished), with status (also waiting_person),
   * bot, device, user, source, kind (attended, unattended, headless, serverless), healed=1, q, from, to, limit, offset. */
  runs(params: Record<string, string>) { return this.call<{ runs: Run[]; total: number }>("GET", "runs?" + new URLSearchParams(params).toString()); }
  /** Run review R10: the failed runs a list's filters find, grouped by error. */
  runFailures(params: Record<string, string>) { return this.call<{ groups: RunFailureGroup[]; read: number; more: boolean }>("GET", "runs/failures?" + new URLSearchParams(params).toString()); }
  /** One run with its events (only those after event number `after`, to follow a run as it goes). */
  /** A run with its events after seq `after`, a page at a time (run review R2): more says another page waits. */
  run(id: string, after = 0) { return this.call<Run & { events: RunEvent[]; more?: boolean; last_seq?: number; events_total?: number; source_link?: RunSource }>("GET", "runs/" + encodeURIComponent(id) + (after ? "?after=" + after : "")); }
  /** The model calls a run made (recorded when it ends; prompts are never kept). */
  async runAiCalls(id: string) { return (await this.call<{ calls?: AiCall[] }>("GET", "runs/" + encodeURIComponent(id) + "/ai-calls")).calls ?? []; }
  /** Phase 4.11: the run's trace: nested spans with times, status, and each step's AI calls, tokens and cost. */
  runTrace(id: string) { return this.call<RunTraceData>("GET", "runs/" + encodeURIComponent(id) + "/trace"); }
  /** Phase 4.13: thumbs up (1) or down (-1) on an AI answer, with an optional comment; the same kind and ref again changes it. */
  aiFeedback(b: AiFeedbackInput) { return this.call<{ id: string; kind: string; rating: number; changed: boolean }>("POST", "ai/feedback", b); }
  /** Phase 4.12: why a run failed (lang: en, de, fr, es or ja; left out: the person's assistant language). */
  explainRun(id: string, lang?: string) { return this.call<RunExplanation>("POST", "runs/" + encodeURIComponent(id) + "/explain", lang ? { lang } : {}); }
  /** Readable names of the commands, e.g. "ooa.excel/open" to "Open workbook", for run logs. */
  async actionNames() { return (await this.call<{ actions?: Record<string, string> }>("GET", "catalog")).actions ?? {}; }
  /** Pause, resume or stop a run (stop ends a queued run at once, a running one after its current step). */
  async control(id: string, action: "pause" | "resume" | "stop") { await this.call("POST", "runs/" + encodeURIComponent(id) + "/" + action); }
  /** Runs the agent again on the same runner with the same inputs (its live version); returns the new run. */
  rerun(id: string) { return this.call<{ run_id: string; version?: number }>("POST", "runs/" + encodeURIComponent(id) + "/rerun"); }
  /** The agents in the repository and the runners, for the filters. */
  async agents() { return (await this.call<{ bots?: { path: string }[] }>("GET", "repo")).bots ?? []; }
  async runners() { return (await this.call<{ devices?: { id: string; name: string }[] }>("GET", "devices")).devices ?? []; }
  /** Runners with everything the Runners page shows. */
  async devices() { return (await this.call<{ devices?: Runner[] }>("GET", "devices")).devices ?? []; }
  /** Run review R22: runners searched, filtered, sorted and paged on the server, with the count per state of all of them. */
  devicesPage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<{ devices: Runner[]; total: number; counts: Record<string, number>; all: number }>("GET", "devices?" + new URLSearchParams(q));
  }
  /** Run review R21: one runner, read again while its details are open. */
  device(id: string) { return this.call<Runner>("GET", "devices/" + encodeURIComponent(id)); }
  /** Run review R23: several runners enabled or disabled in one call, a result for each (and the runs waiting on each disabled one). */
  setDevicesEnabled(ids: string[], enabled: boolean) {
    return this.call<{ changed: number; results: { id: string; name?: string; ok: boolean; error?: string; queued?: number }[] }>("POST", "devices/enabled", { ids, enabled });
  }
  /** Settings for several runners at once: log_level, device_type, after_run (only those given change). */
  async updateDevices(ids: string[], changes: { log_level?: string; device_type?: string; after_run?: string; cpu_max?: number; mem_max?: number }) {
    return this.call<{ updated: number }>("PATCH", "devices", { ids, ...changes });
  }
  /** Rename, or take out of service (enabled false: gets no work, cannot sign in) and back. */
  async patchDevice(id: string, b: { name?: string; enabled?: boolean; nickname?: string; description?: string }) { await this.call("PATCH", "devices/" + encodeURIComponent(id), b); }
  /** Maintenance: drain (runs finish) or stop (runs stopped); null ends it. The runners take no new work meanwhile. */
  maintenance(ids: string[], mode: "drain" | "stop" | null) { return this.call<{ updated: number; runs_stopped: number }>("POST", "devices/maintenance", { ids, mode }); }
  /** Ask a runner for its logs or a screen picture (sent with its next check-in), and read the latest it sent. */
  async askRunner(id: string, kind: "logs" | "screen") { await this.call("POST", "devices/" + encodeURIComponent(id) + "/" + kind); }
  runnerFile(id: string, kind: "logs" | "screen") { return this.call<RunnerFile>("GET", "devices/" + encodeURIComponent(id) + "/" + kind); }
  async deleteDevice(id: string) { await this.call("DELETE", "devices/" + encodeURIComponent(id)); }
  /** Ask runners to update their program when idle; and whether an update is available. */
  updateRunnerProgram(ids: string[]) { return this.call<{ version?: string; requested?: number }>("POST", "devices/update", { ids }); }
  runnerProgram() { return this.call<{ available: boolean; version?: string; auto?: boolean }>("GET", "devices/update"); }
  /** A one-time key to register a runner (shown once). */
  registrationKey(temporary: boolean) { return this.call<{ key: string; temporary?: boolean }>("POST", "devices/registration-key", { hours: 24, temporary }); }
  /** People who can sign in (users.manage), with their roles (main role first). */
  async users() {
    // manage review P9: every page (the server sends at most 1000 at a time), for pickers and older callers
    const all: CrPerson[] = [];
    for (let offset = 0; ; offset += 1000) {
      const r = await this.call<CrUsersPage>("GET", "users?limit=1000&offset=" + offset);
      all.push(...(r.users ?? []));
      if (typeof r.total !== "number" || all.length >= r.total || !(r.users ?? []).length) return all;
    }
  }
  /** Manage review P9: one page of people searched, filtered and sorted on the server (no total: an older server sent them all). */
  usersPage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<CrUsersPage>("GET", "users?" + new URLSearchParams(q));
  }
  /** Manage review P10: a CSV import; apply false only previews each line. mail: e-mail each new person their temporary password. */
  importUsers(csv: string, apply: boolean, mail: boolean) { return this.call<CrImportResult>("POST", "users/import", { csv, apply, mail }); }
  /** Manage review P10: one change for several people, with a reason. */
  bulkUsers(action: "set_role" | "add_role" | "add_team", ids: string[], value: string, reason: string) {
    return this.call<{ results: { id: string; username?: string; ok: boolean; error?: string }[]; done: number; failed: number }>("POST", "users/bulk", { action, ids, value, reason });
  }
  userDetail(id: string) { return this.call<CrPerson & { further_roles: string[]; teams?: { name: string; team_role?: string }[]; default_device?: string | null }>("GET", "users/" + encodeURIComponent(id)); }
  /** Creates a user; the temporary password is shown once, and they choose their own at the first sign-in. */
  createUser(username: string, displayName: string, role: string) { return this.call<{ username: string; temporary_password: string }>("POST", "users", { username, display_name: displayName, role }); }
  /** Run review part 2 (A7, M7): what stops working while this person is disabled (schedules, triggers, Agent APIs, apps...). */
  userOwns(id: string) { return this.call<{ owns: string[] }>("GET", "users/" + encodeURIComponent(id) + "/owns"); }
  async updateUser(id: string, changes: Partial<{ role: string; enabled: boolean; display_name: string; first_name: string; last_name: string; description: string; email: string; further_roles: string[] }>) {
    await this.call("PATCH", "users/" + encodeURIComponent(id), changes);
  }
  async deleteUser(id: string) { await this.call("DELETE", "users/" + encodeURIComponent(id)); }
  /** Manage review P2: a reason is required; the person is told by e-mail when it is set up (mailed). */
  resetPassword(id: string, reason: string) { return this.call<{ temporary_password: string; mailed?: boolean }>("POST", "users/" + encodeURIComponent(id) + "/reset-password", { reason }); }
  async resetTwoStep(id: string, reason: string) { await this.call("POST", "users/" + encodeURIComponent(id) + "/reset-mfa", { reason }); }
  async unlockUser(id: string) { await this.call("POST", "users/" + encodeURIComponent(id) + "/unlock"); }
  async setDefaultRunner(id: string, deviceId: string | null) { await this.call("PUT", "users/" + encodeURIComponent(id) + "/default-device", { device_id: deviceId }); }
  /** Each person's default runner (where their runs go as a run-as user). */
  async defaultRunners() { return (await this.call<{ users?: { username: string; device_id?: string | null; device_name?: string | null }[] }>("GET", "devices/runasusers")).users ?? []; }
  async roles() { return (await this.call<{ roles?: { name: string; builtin: boolean; description?: string; switched_off?: boolean }[] }>("GET", "roles")).roles ?? []; }
  /** Every role (built-in first) with its permissions and holders, and every permission there is. */
  rolesPage() { return this.call<{ roles: CrRole[]; permissions: string[] }>("GET", "roles"); }
  /** Manage review P7: changes a role, sending the version it was read at (a role changed since is refused). */
  async saveRole(name: string, description: string, permissions: string[], version?: string) { await this.call("PUT", "roles/" + encodeURIComponent(name), { description, permissions, version }); }
  /** Manage review P7: a new role; a name in use is refused. */
  async createRole(name: string, description: string, permissions: string[]) { await this.call("POST", "roles", { name, description, permissions }); }
  async deleteRole(name: string) { await this.call("DELETE", "roles/" + encodeURIComponent(name)); }
  /** Teams with members (leads first) and where rules name them; people without teams.manage see their own teams. */
  async teams() { return (await this.call<{ teams?: CrTeam[] }>("GET", "teams")).teams ?? []; }
  saveTeam(id: string | null, name: string, description: string) { return this.call<{ id: string; name: string }>(id ? "PUT" : "POST", "teams" + (id ? "/" + encodeURIComponent(id) : ""), { name, description }); }
  async deleteTeam(id: string) { await this.call("DELETE", "teams/" + encodeURIComponent(id)); }
  async setTeamMembers(id: string, members: { username: string; role: "member" | "lead" }[], version?: string) { await this.call("PUT", "teams/" + encodeURIComponent(id) + "/members", { members, version }); }
  /** Manage review P8: only the adds and removes, applied to the members as they are now. */
  async changeTeamMembers(id: string, add: { username: string; role: "member" | "lead" }[], remove: string[]) { await this.call("PATCH", "teams/" + encodeURIComponent(id) + "/members", { add, remove }); }
  // ---- Credential vault: folders (lockers), credentials, people's own values, external vaults, the master key ----
  async vaultFolders() { return (await this.call<{ lockers?: VaultFolder[] }>("GET", "lockers")).lockers ?? []; }
  async vaultRequests() { return (await this.call<{ requests?: VaultRequest[] }>("GET", "vault/requests")).requests ?? []; }
  credential(folder: string, name: string) { return this.call<VaultCredential>("GET", "vault/credential?" + new URLSearchParams({ locker: folder, name })); }
  /** Manage review V1: unticking Masked on a stored value removes it unless it is typed again (values_now); the answer names the values removed. */
  async saveCredentialDetails(folder: string, name: string, b: { description?: string; owner?: string; user_attributes?: string[]; expires?: string; disabled?: boolean;
    attributes_info?: Record<string, { description: string; masked: boolean; password_only: boolean }>; values_now?: Record<string, string> }) {
    return (await this.call<{ values_cleared?: string[] }>("PUT", "vault/credential?" + new URLSearchParams({ locker: folder, name }), b)).values_cleared ?? [];
  }
  /** Manage review V6: deleted with a reason, restorable for a while; in use, it is refused unless inUseOk. */
  deleteCredential(folder: string, name: string, reason: string, inUseOk = false) {
    return this.call<{ id: string; used_in: VaultUse[] }>("DELETE", "vault/credential?" + new URLSearchParams({ locker: folder, name, reason, ...(inUseOk ? { in_use_ok: "1" } : {}) }));
  }
  deleteCredentials(items: { locker: string; name: string }[], reason: string, inUseOk = false) {
    return this.call<{ deleted: { locker: string; name: string }[]; failed: { locker: string; name: string; code: string; message: string }[] }>("POST", "vault/credentials/delete", { items, reason, in_use_ok: inUseOk });
  }
  /** Manage review V7: one page of credentials searched, filtered and sorted on the server. */
  credentialsPage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<VaultCredentialPage>("GET", "vault/credentials?" + new URLSearchParams(q));
  }
  async credentialUses(folder: string, name: string) { return (await this.call<{ used_in?: VaultUse[] }>("GET", "vault/where-used?" + new URLSearchParams({ locker: folder, name }))).used_in ?? []; }
  deletedCredentials() { return this.call<{ deleted: DeletedCredential[]; days: number }>("GET", "vault/trash"); }
  async restoreCredential(id: string) { await this.call("POST", "vault/trash/restore", { id }); }
  async purgeDeletedCredential(id: string) { await this.call("DELETE", "vault/trash?" + new URLSearchParams({ id })); }
  /** Stores one attribute's value, encrypted; it is never shown again (masked values). */
  async setCredentialValue(folder: string, name: string, attribute: string, value: string) {
    await this.call("PUT", "lockers/" + encodeURIComponent(folder) + "/" + encodeURIComponent(name) + "/" + encodeURIComponent(attribute), { value });
  }
  /** An unmasked (not secret) value, for owners and managers; audited. */
  /** Manage review V1: the person's own password is typed again before a value that is not masked is shown. */
  credentialValue(folder: string, name: string, attribute: string, password: string) { return this.call<{ value: string }>("POST", "vault/value", { locker: folder, name, attribute, password }); }
  async setMyValue(folder: string, name: string, attribute: string, value: string) { await this.call("PUT", "vault/my-value", { locker: folder, name, attribute, value }); }
  async clearMyValue(folder: string, name: string, attribute: string) { await this.call("DELETE", "vault/my-value?" + new URLSearchParams({ locker: folder, name, attribute })); }
  async createVaultFolder(name: string, description: string, consumers: string) { await this.call("POST", "lockers", { name, description, consumers }); }
  async deleteVaultFolder(name: string) { await this.call("DELETE", "lockers/" + encodeURIComponent(name)); }
  async setVaultMembers(name: string, b: { owners: string; managers: string; participants: string; consumers: string }) { await this.call("PUT", "lockers/" + encodeURIComponent(name) + "/members", b); }
  async linkExternalVault(name: string, b: Record<string, string | string[]>) { await this.call("PUT", "lockers/" + encodeURIComponent(name) + "/external", b); }
  async unlinkExternalVault(name: string) { await this.call("DELETE", "lockers/" + encodeURIComponent(name) + "/external"); }
  testExternalVault(name: string, credential: string, attribute: string) {
    return this.call<{ ok: boolean; length?: number; code?: string; message?: string }>("POST", "lockers/" + encodeURIComponent(name) + "/test", { credential, attribute });
  }
  vaultStatus() { return this.call<VaultStatus>("GET", "vault/status"); }
  rotateVaultKey() { return this.call<{ re_encrypted: number; key_fingerprint: string }>("POST", "vault/rotate"); }
  /** The audit trail: q, actor, action (a trailing "." matches a prefix), object_type, object_id, result, from, to, sort, limit, offset. */
  audit(params: Record<string, string>) { return this.call<{ records: AuditRecord[]; total: number }>("GET", "audit?" + new URLSearchParams(params).toString()); }
  /** The same search as CSV (up to 50,000 records); the export is itself audited. */
  async auditCsv(params: Record<string, string>) { return (await this.auditExport(params)).text; }
  /**
   * Manage review AU3: the export with how many records match and whether it was cut (it stops at `cut` records);
   * it needs the audit.export permission.
   */
  async auditExport(params: Record<string, string>): Promise<{ text: string; matching: number | null; cut: number | null }> {
    const res = await this.fetcher(this.base + "audit/export?" + new URLSearchParams(params).toString(), { method: "GET", credentials: "same-origin" });
    const text = await res.text();
    if (!res.ok) { let e: CrError = { code: "HTTP." + res.status, message: res.statusText || "Export failed" }; try { e = JSON.parse(text).error ?? e; } catch { /* not JSON */ } throw new CrFailure(res.status, e); }
    const num = (h: string) => { const v = res.headers?.get(h); return v ? Number(v) : null; };
    return { text, matching: num("X-Ooa-Matching"), cut: num("X-Ooa-Cut") };
  }
  /**
   * Checks the hash chain: valid, how many records, and where it breaks when it does. Quick (from the last checkpoint,
   * audit.view) unless full (the whole history, audit.export).
   */
  auditVerify(full = false) {
    return this.call<{ valid: boolean; records: number; broken_at?: number; reason?: string; from_seq?: number; checkpoints?: number }>("GET", "audit/verify" + (full ? "?full=1" : ""));
  }
  /** Manage review AU4: the people (and System, runners) in the audit trail whose name holds q, for the Who filter. */
  async auditActors(q = "", limit = 200) { return (await this.call<{ actors: string[] }>("GET", "audit/actors?" + new URLSearchParams({ q, limit: String(limit) }).toString())).actors; }
  // ---- Licenses: the signed license, seats given to people and runners, usage over time ----
  async license() { return (await this.call<{ license?: LicenseInfo }>("GET", "license")).license ?? { state: "unlicensed" }; }
  async licenseAssignments() { return (await this.call<{ assignments?: { principal_type: "user" | "device"; principal: string; license_type: string }[] }>("GET", "license/assignments")).assignments ?? []; }
  licenseUsage(days = 90) { return this.call<LicenseUsage>("GET", "license/usage?days=" + days); }
  async installLicense(content: string) { await this.call("POST", "license", { content }); }
  /** Gives a seat to a person (user name) or a runner (device id), or takes it back. */
  async assignSeat(licenseType: string, principal: string, assigned: boolean) { await this.call("PUT", "license/assignments", { license_type: licenseType, principal, assigned }); }
  /** Manage review PL6: one page of people with their seats, searched, filtered (seat, state) and sorted on the server. */
  seatPeoplePage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<{ people?: SeatPerson[]; total?: number; all?: number; disabled_holders?: number; missing_holders?: number }>("GET", "license/allocation?" + new URLSearchParams(q));
  }
  /** Gives (assigned) or takes back a person seat for many people at once; each says what happened. */
  seatsBulk(licenseType: string, principals: string[], assigned: boolean) { return this.call<SeatBulkResult>("POST", "license/allocation/bulk", { license_type: licenseType, principals, assigned }); }
  // ---- Settings: every setting by key; saving sends only the ones changed ----
  settings() { return this.call<Record<string, string | number | null>>("GET", "settings"); }
  /** Saves settings; a change that weakens protection fails with CR.CONFIRM (details.exposures) until confirm carries your password. */
  async saveSettings(changes: Record<string, string | number>, confirm?: { password: string }) { await this.call("PUT", "settings", confirm ? { ...changes, _confirm: confirm } : changes); }
  /** A setting's earlier values from the audit trail, newest first, with its value and default now. */
  settingHistory(name: string) { return this.call<SettingHistory>("GET", "settings/history?name=" + encodeURIComponent(name)); }
  /** Puts a setting back to its default, or to an earlier value; guarded settings need confirm. */
  async resetSetting(name: string, to: { default: true } | { value: string | number | null }, confirm?: { password: string }) {
    await this.call("POST", "settings/reset", { name, ...to, ...(confirm ? { _confirm: confirm } : {}) });
  }
  /** The settings as a file for another environment (this install's address and folders left out). */
  exportSettings() { return this.call<{ format: string; exported: string; settings: Record<string, unknown> }>("GET", "settings/export"); }
  /** Imports an export: with dryRun only the changes are listed; guarded changes need confirm. */
  importSettings(file: Record<string, unknown>, dryRun: boolean, confirm?: { password: string }) {
    return this.call<{ changes: { name: string; was: string; now: string }[]; skipped: string[]; exposures: string[]; saved: boolean }>("POST", "settings/import",
      { ...file, ...(dryRun ? { dry_run: true } : {}), ...(confirm ? { _confirm: confirm } : {}) });
  }
  async syslogTest() { await this.call("POST", "settings/syslog-test"); }
  async siemTest() { await this.call("POST", "settings/siem-test"); }
  /** G43: a test Adaptive Card to the Teams channel; phone notifications for the signed-in person. */
  async teamsTest() { await this.call("POST", "settings/teams-test"); }
  pushStatus() { return this.call<PushStatus>("GET", "me/push"); }
  pushEnable() { return this.call<PushStatus>("POST", "me/push"); }
  async pushDisable() { await this.call("DELETE", "me/push"); }
  async pushTest() { await this.call("POST", "me/push/test"); }
  /** SCIM provisioning tokens (Settings > Single sign-on): listed without the token; a new one returns it this once. */
  async scimTokens() { return (await this.call<{ tokens?: ScimToken[] }>("GET", "settings/scim-tokens")).tokens ?? []; }
  makeScimToken(name: string) { return this.call<{ id: string; name: string; token: string }>("POST", "settings/scim-tokens", { name }); }
  async revokeScimToken(id: string) { await this.call("DELETE", "settings/scim-tokens/" + encodeURIComponent(id)); }
  /** Settings' directory test: the service account connects; with a name, who it finds, their groups and the role they get. */
  ldapTest(username: string) {
    return this.call<{ ok: boolean; server: string; found?: boolean; username?: string; display_name?: string; email?: string; groups?: string[]; role?: string | null }>("POST", "settings/ldap-test", { username });
  }
  mailTest(to: string) { return this.call<{ to: string }>("POST", "settings/mail-test", { to }); }
  gitStatus() { return this.call<{ configured: boolean; state?: string; at?: string; agents?: number; changed?: boolean; commit?: string; error?: string }>("GET", "git/status"); }
  /** Reads agents changed in Git back as new versions (G70). */
  gitPull() { return this.call<{ imported: { path: string; version: number; created: boolean }[]; conflicts: { path: string; why: string }[];
    problems: { path: string; error: string }[]; deleted_in_git: string[] }>("POST", "git/pull"); }
  gitSync() { return this.call<{ state?: string; at?: string; agents?: number; changed?: boolean; commit?: string; error?: string }>("POST", "git/sync"); }
  backups() { return this.call<{ folder: string; backups: { file?: string; created: string; size_mb: number }[]; state?: string; error?: string; key_note?: string }>("GET", "backups"); }
  backupNow() { return this.call<{ file: string; size_mb: number }>("POST", "backups"); }
  cluster() { return this.call<{ nodes: { node_id: string; leader?: boolean; this_node?: boolean }[] }>("GET", "cluster"); }
  purgeRuns(runDays: number, logDays: number) { return this.call<{ runs_removed: number; log_lines_removed: number }>("POST", "runs/purge", { run_days: runDays, log_days: logDays }); }
  database() { return this.call<Record<string, string | number | boolean | null>>("GET", "database"); }
  /** The feature modules running (docs/architecture/13-modules.md), each with its own version and database steps. */
  async modules() { return (await this.call<{ modules?: ModuleInfo[] }>("GET", "modules")).modules ?? []; }
  /** Human tasks from workflows: status open (open and claimed) or completed; all: everyone's (users.manage). */
  async tasks(status: "open" | "completed", all = false, q = "", sort = "") {
    return (await this.call<{ tasks?: HumanTask[] }>("GET", "tasks?status=" + status + (all ? "&all=true" : "") + (q ? "&q=" + encodeURIComponent(q) : "") + (sort ? "&sort=" + encodeURIComponent(sort) : ""))).tasks ?? [];
  }
  /** Run review Q19: claim, release, approve, reject or done for several tasks; a result for each. */
  async tasksBulk(ids: string[], action: "claim" | "release" | "approve" | "reject" | "done", comment?: string) {
    return (await this.call<{ results: { id: string; ok: boolean; error?: string }[] }>("POST", "tasks/bulk", { ids, action, ...(comment ? { comment } : {}) })).results;
  }
  /** Run review Q18: gives a task to another person or role, with a reason. */
  async forwardTask(id: string, to: string, reason: string) { await this.call("POST", "tasks/" + encodeURIComponent(id) + "/forward", { to, reason }); }
  async delegations() { return (await this.call<{ delegations?: TaskDelegation[] }>("GET", "tasks/delegations")).delegations ?? []; }
  delegate(b: { to: string; starts: string; ends: string; reason?: string }) { return this.call<{ id: string }>("POST", "tasks/delegations", b); }
  async endDelegation(id: string) { await this.call("DELETE", "tasks/delegations/" + encodeURIComponent(id)); }
  /** Run review Q21. */
  async taskTimeline(id: string) { return (await this.call<{ events?: TaskEvent[] }>("GET", "tasks/" + encodeURIComponent(id) + "/timeline")).events ?? []; }
  /** Run review Q24: says the person has the task open; returns who else has it open now. */
  async lookAtTask(id: string) { return (await this.call<{ others?: string[] }>("POST", "tasks/" + encodeURIComponent(id) + "/look", {})).others ?? []; }
  async claimTask(id: string, release = false) { await this.call("POST", "tasks/" + encodeURIComponent(id) + (release ? "/release" : "/claim")); }
  async completeTask(id: string, outcome: string, answers: Record<string, unknown>, comment: string) { await this.call("POST", "tasks/" + encodeURIComponent(id) + "/complete", { outcome, answers, comment }); }
  // ---- Schedules and holiday calendars ----
  async schedules() { return (await this.call<{ schedules?: Schedule[] }>("GET", "schedules")).schedules ?? []; }
  /** Run review X5b: one page of schedules searched, filtered and sorted on the server (no total: an older server sent them all). */
  schedulesPage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<{ schedules?: Schedule[]; total?: number; all?: number; enabled?: number; facets?: { agents: string[]; places: string[]; owners: string[] } }>("GET", "schedules?" + new URLSearchParams(q));
  }
  /** Run review X5b: one page of triggers searched, filtered and sorted on the server. */
  triggersPage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<{ triggers?: Trigger[]; total?: number; all?: number; listening?: number; errors?: number; kinds?: string[] }>("GET", "triggers?" + new URLSearchParams(q));
  }
  createSchedule(b: Record<string, unknown>) { return this.call<{ id: string; next_run?: string }>("POST", "schedules", b); }
  async updateSchedule(id: string, b: Record<string, unknown>) { await this.call("PUT", "schedules/" + encodeURIComponent(id), b); }
  async setScheduleEnabled(id: string, enabled: boolean) { await this.call("PATCH", "schedules/" + encodeURIComponent(id), { enabled }); }
  async deleteSchedule(id: string) { await this.call("DELETE", "schedules/" + encodeURIComponent(id)); }
  runSchedule(id: string) { return this.call<{ run_id: string }>("POST", "schedules/" + encodeURIComponent(id) + "/run"); }
  /** The next times a draft schedule would run (nothing is saved); each says whether its holiday calendar skips it. */
  previewSchedule(b: Record<string, unknown>) { return this.call<SchedulePreview>("POST", "schedules/preview", b); }
  scheduleConflicts(b: Record<string, unknown>) { return this.call<ScheduleConflicts>("POST", "schedules/conflicts", b); }
  /** A page of a schedule's history, newest first (run review S13: offset for More). */
  async scheduleHistory(id: string, limit = 30, offset = 0) { return (await this.call<{ history?: ScheduleHistoryRow[] }>("GET", "schedules/" + encodeURIComponent(id) + "/history?limit=" + limit + (offset ? "&offset=" + offset : ""))).history ?? []; }
  /** Run review S14: every schedule's runs from a day for 1-7 days, by runner, each taken as long as its agent's runs usually take. */
  scheduleTimeline(from: string, days: number) { return this.call<ScheduleTimeline>("GET", "schedules/timeline?from=" + encodeURIComponent(from) + "&days=" + days); }
  /** A schedule's next runs as they will happen, with one-run changes (skipped, moved). */
  scheduleUpcoming(id: string, count = 8) { return this.call<ScheduleUpcoming>("GET", "schedules/" + encodeURIComponent(id) + "/upcoming?count=" + count); }
  /** Skips one run or moves it to another time (check: only the overlaps a move would make; nothing is saved). */
  changeScheduleRun(id: string, b: { change: "skip" | "move"; at: string; to?: string; reason?: string; check?: boolean }) {
    return this.call<ScheduleRunChange>("POST", "schedules/" + encodeURIComponent(id) + "/run-changes", b);
  }
  undoScheduleRunChange(id: string, change: string) { return this.call<{ next_run?: string | null }>("DELETE", "schedules/" + encodeURIComponent(id) + "/run-changes/" + encodeURIComponent(change)); }
  bulkSchedules(ids: string[], action: "enable" | "disable" | "owner", owner?: string) { return this.call<{ changed: number; results?: BulkResult[] }>("POST", "schedules/bulk", { ids, action, ...(owner ? { owner } : {}) }); }
  /** Run review S13: the selected schedules moved to a runner or pool, given a holiday calendar, or a time zone. */
  bulkScheduleChange(ids: string[], action: "runner" | "calendar" | "time_zone", b: { device_id?: string | null; pool_id?: string | null; holiday_calendar?: string | null; time_zone?: string }) {
    return this.call<{ changed: number; results?: BulkResult[] }>("POST", "schedules/bulk", { ids, action, ...b });
  }
  async calendars() { return (await this.call<{ calendars?: HolidayCalendar[] }>("GET", "calendars")).calendars ?? []; }
  /** Saves a calendar's dates; its weekend too when given (days MON..SUN; an empty list means every day is a working day). */
  async saveCalendar(name: string, dates: string[], weekend?: string[]) {
    await this.call("PUT", "calendars/" + encodeURIComponent(name), weekend === undefined ? { dates } : { dates, weekend: weekend.length ? weekend : "NONE" });
  }
  async deleteCalendar(name: string) { await this.call("DELETE", "calendars/" + encodeURIComponent(name)); }
  /** Agents with their live (production) version, for choosing what a schedule, trigger or queue runs. */
  async liveAgents() { return ((await this.call<{ bots?: { path: string; production_version?: number | null }[] }>("GET", "repo")).bots ?? []).filter((b) => b.production_version && b.path.endsWith(".flow.json")); }
  // ---- Triggers: events on a runner (files, windows, processes, services, hotkeys) or checked by One CommandCenter ----
  async triggers() { return (await this.call<{ triggers?: Trigger[] }>("GET", "triggers")).triggers ?? []; }
  /** A webhook trigger answers with its address and secret, shown once. */
  createTrigger(b: Record<string, unknown>) { return this.call<{ id: string; url?: string; secret?: string }>("POST", "triggers", b); }
  async updateTrigger(id: string, b: Record<string, unknown>) { await this.call("PUT", "triggers/" + encodeURIComponent(id), b); }
  async pauseTrigger(id: string, pause: boolean) { await this.call("POST", "triggers/" + encodeURIComponent(id) + (pause ? "/pause" : "/resume")); }
  /** Checks One CommandCenter trigger now instead of waiting for its interval. */
  pollTrigger(id: string) { return this.call<{ fired?: number; error?: string | null; busy?: boolean; kept?: number }>("POST", "triggers/" + encodeURIComponent(id) + "/poll"); }
  /** Run review S22: a new webhook secret; the old one keeps working for the hours given. */
  replaceTriggerSecret(id: string, overlapHours: number) { return this.call<{ secret: string; url: string; old_until?: string }>("POST", "triggers/" + encodeURIComponent(id) + "/secret", { overlap_hours: overlapHours }); }
  async triggerPending(id: string) { return (await this.call<{ events?: TriggerPendingEvent[] }>("GET", "triggers/" + encodeURIComponent(id) + "/pending")).events ?? []; }
  actOnTriggerPending(id: string, eventId: string, action: "retry" | "discard") {
    return this.call<{ ok: boolean; started?: boolean }>("POST", "triggers/" + encodeURIComponent(id) + "/pending/" + encodeURIComponent(eventId) + "/" + action);
  }
  runAs(user: string) { return this.call<{ grants: RunAsGrant[]; used_by: RunAsUse[] }>("GET", "run-as/" + encodeURIComponent(user)); }
  grantRunAs(user: string, principal: string) { return this.call<{ ok: boolean }>("POST", "run-as/" + encodeURIComponent(user), { principal }); }
  revokeRunAs(user: string, principal: string) { return this.call<{ ok: boolean }>("DELETE", "run-as/" + encodeURIComponent(user) + "?principal=" + encodeURIComponent(principal)); }
  /** DA-1: "Sign in with Microsoft" for the Outlook trigger: whether it is offered, start, and poll. */
  async triggerMsSignInReady() { return (await this.call<{ ready: boolean }>("GET", "triggers/ms-signin")).ready; }
  triggerMsSignInStart() { return this.call<MsSignInStart>("POST", "triggers/ms-signin"); }
  triggerMsSignInPoll(id: string) { return this.call<MsSignInState>("GET", "triggers/ms-signin/" + encodeURIComponent(id)); }
  async deleteTrigger(id: string) { await this.call("DELETE", "triggers/" + encodeURIComponent(id)); }
  /** Run review S24: several triggers paused (disable), resumed (enable), deleted or given to another owner, a result for each. */
  bulkTriggers(ids: string[], action: "enable" | "disable" | "delete" | "owner", owner?: string) {
    return this.call<{ changed: number; results?: BulkResult[] }>("POST", "triggers/bulk", { ids, action, ...(owner ? { owner } : {}) });
  }
  /** Phase 3.9: the trigger's firings, newest first (limit, offset, outcome started or failed). */
  triggerHistory(id: string, params: Record<string, string>) { return this.call<TriggerHistory>("GET", "triggers/" + encodeURIComponent(id) + "/history?" + new URLSearchParams(params).toString()); }
  // ---- Work queues: queues, their items, item models (work item templates), members ----
  async queues() { return (await this.call<{ queues?: WorkQueue[] }>("GET", "queues")).queues ?? []; }
  queue(id: string) { return this.call<WorkQueue & { members: { principal: string; member_role: string }[]; model?: ItemModel | null }>("GET", "queues/" + encodeURIComponent(id)); }
  saveQueue(id: string | null, b: Record<string, unknown>) { return this.call<{ id: string }>(id ? "PUT" : "POST", "queues" + (id ? "/" + encodeURIComponent(id) : ""), b); }
  async deleteQueue(id: string) { await this.call("DELETE", "queues/" + encodeURIComponent(id)); }
  async setProcessing(id: string, on: boolean) { await this.call("POST", "queues/" + encodeURIComponent(id) + (on ? "/start" : "/stop")); }
  async setQueueMembers(id: string, members: { principal: string; role: string }[]) { await this.call("PUT", "queues/" + encodeURIComponent(id) + "/members", { members }); }
  /** extra (run review Q8): sort, error_kind, sla, created_from, created_to and f.<field> filters. */
  queueItems(id: string, status: string, q: string, limit = 200, tag = "", offset = 0, extra: Record<string, string> = {}) {
    const more = Object.fromEntries(Object.entries(extra).filter(([, v]) => v !== ""));
    return this.call<{ items: WorkItem[]; total: number }>("GET", "queues/" + encodeURIComponent(id) + "/items?" + new URLSearchParams({ status, q, limit: String(limit), ...(tag ? { tag } : {}), ...(offset ? { offset: String(offset) } : {}), ...more }));
  }
  /** Run review Q7: an action on every item matching the filter. */
  itemsActionMatching(id: string, action: "retry" | "defer" | "delete", filter: Record<string, string>, until?: string, reason?: string) {
    return this.call<{ changed: number; skipped: number; matched: number }>("POST", "queues/" + encodeURIComponent(id) + "/items/matching/" + action, { filter, ...(until ? { until } : {}), ...(reason ? { reason } : {}) });
  }
  /** Run review Q9. */
  async itemHistory(id: string, itemId: string) { return (await this.call<{ events?: WorkItemEvent[] }>("GET", "queues/" + encodeURIComponent(id) + "/items/" + encodeURIComponent(itemId) + "/history")).events ?? []; }
  queueItem(id: string, itemId: string) { return this.call<WorkItem>("GET", "queues/" + encodeURIComponent(id) + "/items/" + encodeURIComponent(itemId)); }
  async updateQueueItem(id: string, itemId: string, b: { data: unknown; reference: string | null; priority: number; updated?: string | null }) { await this.call("PUT", "queues/" + encodeURIComponent(id) + "/items/" + encodeURIComponent(itemId), b); }
  /** retry, defer (until a time, or until someone presses Retry) or delete several items. */
  /** Run review Q1: how many items changed, and how many were left as they were (in progress, or done). */
  itemsAction(id: string, action: "retry" | "defer" | "delete", ids: string[], until?: string, reason?: string) {
    return this.call<{ changed?: number; skipped?: number }>("POST", "queues/" + encodeURIComponent(id) + "/items/" + action, { ids, ...(until ? { until } : {}), ...(reason ? { reason } : {}) });
  }
  /** Adds and removes tags on items (G31). */
  tagItems(id: string, ids: string[], add: string[], remove: string[]) { return this.call<{ changed: number }>("POST", "queues/" + encodeURIComponent(id) + "/items/tag", { ids, add, remove }); }
  /** Releases items stuck in progress whose run has ended; attempts are kept (G31). */
  unlockItems(id: string, ids: string[]) { return this.call<{ unlocked: number }>("POST", "queues/" + encodeURIComponent(id) + "/items/unlock", { ids }); }
  /** Deletes items by status and age; only succeeded and failed ones unless force (G31). */
  purgeItems(id: string, b: { status: string; older_than_hours?: number; tags?: string[]; force?: boolean }) { return this.call<{ deleted: number }>("POST", "queues/" + encodeURIComponent(id) + "/items/purge", b); }
  /** Copies or moves items to another queue as new items (G31). */
  transferItems(id: string, how: "copy" | "move", toQueue: string, ids: string[]) { return this.call<{ count: number; skipped: number }>("POST", "queues/" + encodeURIComponent(id) + "/items/" + how, { to_queue: toQueue, ids }); }
  /** Changes the priority and data fields of up to 1000 items; items in progress are skipped (Phase 3.11). A null value clears a field. */
  changeItems(id: string, ids: string[], b: { priority?: number; set?: Record<string, unknown> }) { return this.call<{ changed: number; skipped: number }>("POST", "queues/" + encodeURIComponent(id) + "/items/change", { ids, ...b }); }
  addItems(id: string, items: unknown[]) { return this.call<{ added: number }>("POST", "queues/" + encodeURIComponent(id) + "/items", { items }); }
  addItemsCsv(id: string, csv: string) { return this.call<{ added: number }>("POST", "queues/" + encodeURIComponent(id) + "/items/csv", { csv }); }
  addItemsXlsx(id: string, file: string, sheet: string | null) { return this.call<{ added: number }>("POST", "queues/" + encodeURIComponent(id) + "/items/xlsx", { file, sheet }); }
  validateItem(id: string, itemId: string, b: { fields?: Record<string, unknown>; reject?: boolean; reason?: string }) { return this.call<{ changed?: string[] }>("POST", "queues/" + encodeURIComponent(id) + "/items/" + encodeURIComponent(itemId) + "/validate", b); }
  async itemsCsv(id: string, status: string) { return (await this.itemsExport(id, { status })).text; }
  /** Run review Q6: the items the list shows (status, search, tags), and whether the export was cut at its limit. */
  async itemsExport(id: string, f: { status?: string; q?: string; tag?: string }) {
    const qs = new URLSearchParams();
    for (const [k, v] of Object.entries(f)) if (v) qs.set(k, v);
    const res = await this.fetcher(this.base + "queues/" + encodeURIComponent(id) + "/items/export" + (qs.toString() ? "?" + qs : ""), { method: "GET", credentials: "same-origin" });
    const text = await res.text();
    if (!res.ok) throw new CrFailure(res.status, { code: "HTTP." + res.status, message: res.statusText || "Export failed" });
    const cut = res.headers?.get?.("X-Cut");
    return { text, cut: cut ? Number(cut) : null };
  }
  exportQueue(id: string, items: boolean) { return this.call<Record<string, unknown>>("GET", "queues/" + encodeURIComponent(id) + "/export" + (items ? "?items=true" : "")); }
  importQueue(definition: unknown, name: string | null) { return this.call<{ name: string; items: number; notes?: string[] }>("POST", "queues/import", { definition, name }); }
  async itemModels() { return (await this.call<{ models?: ItemModel[] }>("GET", "queue-models")).models ?? []; }
  async saveItemModel(id: string | null, b: { name: string; description: string; fields: ItemModel["fields"] }) { await this.call(id ? "PUT" : "POST", "queue-models" + (id ? "/" + encodeURIComponent(id) : ""), b); }
  async deleteItemModel(id: string) { await this.call("DELETE", "queue-models/" + encodeURIComponent(id)); }
  // ---- Workflows: processes chaining agents, people and decisions; their runs ----
  async liveWorkflows() { return ((await this.call<{ bots?: { path: string; production_version?: number | null }[] }>("GET", "repo")).bots ?? []).filter((b) => b.production_version && b.path.endsWith(".process.json")); }
  // ---- Shared Global values ($global.name), and each person's own value where people may change them ----
  async globals() { return (await this.call<{ globals?: GlobalValue[] }>("GET", "globals")).globals ?? []; }
  async saveGlobal(name: string, value: unknown, changeable: boolean, type?: string) { await this.call("PUT", "globals/" + encodeURIComponent(name), { value, changeable, ...(type ? { type } : {}) }); }
  async setTeamGlobal(name: string, teamId: string, value: unknown) { await this.call("PUT", "globals/" + encodeURIComponent(name) + "/teams/" + encodeURIComponent(teamId), { value }); }
  async clearTeamGlobal(name: string, teamId: string) { await this.call("DELETE", "globals/" + encodeURIComponent(name) + "/teams/" + encodeURIComponent(teamId)); }
  async deleteGlobal(name: string) { await this.call("DELETE", "globals/" + encodeURIComponent(name)); }
  /** Manage review SD2-SD5, SD9: a page of shared values; create apart from change; type changes confirmed; history, restore, where used, team values, CSV. */
  globalsPage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<{ globals?: GlobalValue[]; total?: number; all?: number; changeable?: number }>("GET", "globals?" + new URLSearchParams(q));
  }
  async createGlobal(b: { name: string; value: unknown; changeable: boolean; type?: string; description?: string }) { await this.call("POST", "globals", b); }
  async updateGlobal(name: string, b: { value: unknown; changeable: boolean; type?: string; description?: string; confirm_drop?: boolean }) {
    await this.call("PUT", "globals/" + encodeURIComponent(name), { ...b, mode: "existing" });
  }
  async globalTeams(name: string) { return (await this.call<{ team_values?: NonNullable<GlobalValue["team_values"]> }>("GET", "globals/" + encodeURIComponent(name) + "/teams")).team_values ?? []; }
  globalUsedBy(name: string) { return this.call<UsedBy>("GET", "globals/" + encodeURIComponent(name) + "/used-by"); }
  async globalHistory(name: string) { return (await this.call<{ versions?: ItemVersion[] }>("GET", "globals/" + encodeURIComponent(name) + "/history")).versions ?? []; }
  async restoreGlobal(name: string, version: string, confirmDrop = false) { await this.call("POST", "globals/" + encodeURIComponent(name) + "/restore", { version, confirm_drop: confirmDrop }); }
  /** Where the CSV of every shared value downloads from (the browser follows the link with the session). */
  globalsExportUrl() { return this.base + "globals/export"; }
  importGlobals(csv: string, apply: boolean) { return this.call<GlobalsImport>("POST", "globals/import", { csv, apply }); }
  async setMyGlobal(name: string, value: unknown) { await this.call("PUT", "globals/" + encodeURIComponent(name) + "/mine", { value }); }
  async clearMyGlobal(name: string) { await this.call("DELETE", "globals/" + encodeURIComponent(name) + "/mine"); }
  // ---- Saved connections: a connector's address and sign-in kept once; secrets are vault references ----
  // ---- Mail accounts (MA-3): mailboxes set up once, their rules and Not matched ----
  async mailAccounts() { return this.call<{ accounts: MailAccount[]; providers: MailProvider[] }>("GET", "mail-accounts"); }
  mailDetect(address: string) { return this.call<MailDetect>("GET", "mail-accounts/detect?address=" + encodeURIComponent(address)); }
  saveMailAccount(id: string | null, b: Record<string, unknown>) { return this.call<MailAccount>(id ? "PUT" : "POST", "mail-accounts" + (id ? "/" + encodeURIComponent(id) : ""), b); }
  async deleteMailAccount(id: string) { await this.call("DELETE", "mail-accounts/" + encodeURIComponent(id)); }
  testMailAccount(id: string) { return this.call<{ ok: boolean; status: MailStatus; message: string }>("POST", "mail-accounts/" + encodeURIComponent(id) + "/test"); }
  async mailSignInReady() { return (await this.call<{ ready: boolean }>("GET", "mail-accounts/ms-signin")).ready; }
  mailSignInStart(audience: string, write = false, send = false) {
    return this.call<MsSignInStart>("POST", "mail-accounts/ms-signin?audience=" + encodeURIComponent(audience) + (write ? "&write=true" : "") + (send ? "&send=true" : ""));
  }
  mailSignInPoll(id: string) { return this.call<MsSignInState>("GET", "mail-accounts/ms-signin/" + encodeURIComponent(id)); }
  mailRules(account: string) { return this.call<{ rules: MailRule[]; rule_mode: "first" | "every"; can_order: boolean }>("GET", "mail-accounts/" + encodeURIComponent(account) + "/rules"); }
  saveMailRule(account: string, id: string | null, b: Record<string, unknown>) {
    return this.call<MailRule>(id ? "PUT" : "POST", id ? "mail-rules/" + encodeURIComponent(id) : "mail-accounts/" + encodeURIComponent(account) + "/rules", b);
  }
  async deleteMailRule(id: string) { await this.call("DELETE", "mail-rules/" + encodeURIComponent(id)); }
  async orderMailRules(account: string, ids: string[]) { await this.call("PUT", "mail-accounts/" + encodeURIComponent(account) + "/rules/order", { ids }); }
  tryMailRule(account: string, b: { conditions: MailConditions; folder?: string; rule?: string }) { return this.call<MailTry>("POST", "mail-accounts/" + encodeURIComponent(account) + "/rules/try", b); }
  readMailAccount(account: string) { return this.call<{ read: number; delivered: number; unmatched: number; problems?: string[]; error?: string }>("POST", "mail-accounts/" + encodeURIComponent(account) + "/read"); }
  async mailUnmatched(account: string) { return (await this.call<{ emails: { id: string; received: string; sender: string; subject: string }[] }>("GET", "mail-accounts/" + encodeURIComponent(account) + "/unmatched")).emails; }
  async sendUnmatched(id: string, rule: string) { await this.call("POST", "mail-unmatched/" + encodeURIComponent(id) + "/send", { rule }); }
  async ignoreUnmatched(id: string) { await this.call("POST", "mail-unmatched/" + encodeURIComponent(id) + "/ignore"); }
  async savedConnections() { return (await this.call<{ connections?: SavedConnection[] }>("GET", "saved-connections")).connections ?? []; }
  async connectionKinds() { return (await this.call<{ kinds?: ConnectionKind[] }>("GET", "connection-kinds")).kinds ?? []; }
  async saveConnection(name: string, b: { package: string; description: string; values: Record<string, unknown>; credentials: Record<string, string> }) {
    await this.call("PUT", "saved-connections/" + encodeURIComponent(name), b);
  }
  async deleteConnection(name: string) { await this.call("DELETE", "saved-connections/" + encodeURIComponent(name)); }
  /** Manage review CN9, CN10, SD4, SD5: a page of app connections; a test before or after saving; where used; history and restore. */
  savedConnectionsPage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<{ connections?: SavedConnection[]; total?: number; all?: number; facets?: { packages: string[] } }>("GET", "saved-connections?" + new URLSearchParams(q));
  }
  async createConnection(name: string, b: { package: string; description: string; values: Record<string, unknown>; credentials: Record<string, string> }) {
    await this.call("PUT", "saved-connections/" + encodeURIComponent(name), { ...b, create: true });
  }
  testConnection(name: string | null, b?: { name?: string; package: string; values: Record<string, unknown>; credentials: Record<string, string> }) {
    return this.call<ConnectionTest>("POST", name ? "saved-connections/" + encodeURIComponent(name) + "/test" : "saved-connections/test", b ?? {});
  }
  connectionUsedBy(name: string) { return this.call<UsedBy>("GET", "saved-connections/" + encodeURIComponent(name) + "/used-by"); }
  async connectionHistory(name: string) { return (await this.call<{ versions?: ItemVersion[] }>("GET", "saved-connections/" + encodeURIComponent(name) + "/history")).versions ?? []; }
  async restoreConnection(name: string, version: string) { await this.call("POST", "saved-connections/" + encodeURIComponent(name) + "/restore", { version }); }
  // ---- Event subscriptions (G38): events posted to receivers; the metrics token for GET /metrics ----
  eventSubscriptions() { return this.call<EventSubscriptionList>("GET", "event-subscriptions"); }
  saveEventSubscription(id: string | null, b: Record<string, unknown>) {
    return this.call<EventSubscription & { secret?: string }>(id ? "PUT" : "POST", "event-subscriptions" + (id ? "/" + encodeURIComponent(id) : ""), b);
  }
  async setEventSubscriptionEnabled(id: string, enabled: boolean) { await this.call("PATCH", "event-subscriptions/" + encodeURIComponent(id), { enabled }); }
  async deleteEventSubscription(id: string) { await this.call("DELETE", "event-subscriptions/" + encodeURIComponent(id)); }
  testEventSubscription(id: string) { return this.call<{ ok: boolean; status?: number; error?: string; event_id: string }>("POST", "event-subscriptions/" + encodeURIComponent(id) + "/test"); }
  /** PL8: a subscription's deliveries, newest first, paged on the server; status pending, delivered or failed. */
  eventDeliveries(id: string, q: { status?: string; offset?: number; limit?: number } = {}) {
    const p = new URLSearchParams();
    if (q.status) p.set("status", q.status);
    p.set("offset", String(q.offset ?? 0)); p.set("limit", String(q.limit ?? 50));
    return this.call<EventDeliveryPage>("GET", "event-subscriptions/" + encodeURIComponent(id) + "/deliveries?" + p.toString());
  }
  eventDelivery(id: string, deliveryId: string) { return this.call<EventDeliveryDetail>("GET", "event-subscriptions/" + encodeURIComponent(id) + "/deliveries/" + encodeURIComponent(deliveryId)); }
  redeliverEvent(id: string, deliveryId: string) {
    return this.call<{ ok: boolean; redelivered: number }>("POST", "event-subscriptions/" + encodeURIComponent(id) + "/deliveries/" + encodeURIComponent(deliveryId) + "/redeliver");
  }
  redeliverFailedEvents(id: string) { return this.call<{ ok: boolean; redelivered: number }>("POST", "event-subscriptions/" + encodeURIComponent(id) + "/redeliver-failed"); }
  async resumeEventSubscription(id: string) { await this.call("POST", "event-subscriptions/" + encodeURIComponent(id) + "/resume"); }
  /** Phase 4.11: trace export (OTLP) as set, and how sending goes on this node. */
  traceExport() { return this.call<TraceExportSettings>("GET", "event-subscriptions/otlp"); }
  saveTraceExport(b: { enabled?: boolean; url?: string; headers?: { name: string; ref: string }[] }) { return this.call<TraceExportSettings>("PUT", "event-subscriptions/otlp", b); }
  testTraceExport() { return this.call<{ ok: boolean; status?: number; error?: string }>("POST", "event-subscriptions/otlp/test"); }
  makeMetricsToken() { return this.call<{ token: string }>("POST", "metrics-token"); }
  async deleteMetricsToken() { await this.call("DELETE", "metrics-token"); }
  // ---- Environment locks: named locks one run holds at a time; administrators give one back ----
  async runWaits(status = "waiting") { return (await this.call<{ waits?: RunWait[] }>("GET", "run-waits?" + new URLSearchParams({ status }))).waits ?? []; }
  /** Resumes a suspended run now; result (run review R13) is what the wait answers, such as { "approved": true }. */
  async resumeRunWait(id: string, result?: Record<string, unknown>) { return this.call<{ run_id: string }>("POST", "run-waits/" + encodeURIComponent(id) + "/resume", result ? { result } : {}); }
  /** Run review R13: suspended runs paged and filtered on the server (q, kind, soon in hours, offset, limit). */
  runWaitsPage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<{ waits: RunWait[]; total: number }>("GET", "run-waits?" + new URLSearchParams(q));
  }
  /** Run review R13: several suspended runs resumed (with one optional result) or stopped, a result for each. */
  runWaitsBulk(ids: string[], action: "resume" | "stop", result?: Record<string, unknown>) {
    return this.call<{ changed: number; results: BulkResult[] }>("POST", "run-waits/bulk", { ids, action, ...(result ? { result } : {}) });
  }
  async cancelRunWait(id: string) { await this.call("POST", "run-waits/" + encodeURIComponent(id) + "/cancel", {}); }
  async environmentLocks() { return (await this.call<{ locks?: EnvironmentLock[] }>("GET", "environment-locks")).locks ?? []; }
  /** Run review R30: with the reason, kept in the audit trail. */
  async releaseEnvironmentLock(name: string, reason = "") { await this.call("DELETE", "environment-locks?" + new URLSearchParams({ name, ...(reason ? { reason } : {}) })); }
  /** Run review R28/R29: the lock catalogue, definitions, and giving back several locks with a reason. */
  async lockCatalogue(f: { q?: string; state?: string } = {}) { return (await this.call<{ locks?: LockEntry[] }>("GET", "environment-locks/catalogue?" + new URLSearchParams(f as Record<string, string>))).locks ?? []; }
  async defineLock(b: { name: string; description?: string; capacity?: number | null; default_lease?: number | null; wait_limit?: number | null }) { await this.call("PUT", "environment-locks/definitions", b); }
  async undefineLock(name: string) { await this.call("DELETE", "environment-locks/definitions?" + new URLSearchParams({ name })); }
  releaseLocks(names: string[], reason: string) { return this.call<{ released: number }>("POST", "environment-locks/release", { names, reason }); }
  // ---- Agent ToolKits: packages of actions; usage, switching off, versions, signed custom toolkits ----
  async toolkits() { return (await this.call<{ toolkits?: Toolkit[] }>("GET", "toolkits")).toolkits ?? []; }
  async setToolkitEnabled(id: string, enabled: boolean) { await this.call("PATCH", "toolkits/" + encodeURIComponent(id), { enabled }); }
  async toolkitUsers(id: string) { return (await this.call<{ agents?: string[] }>("GET", "toolkits/" + encodeURIComponent(id) + "/used-by")).agents ?? []; }
  /** The agents that use a toolkit (only in folders you may see; hidden counts the others), each with the version it resolves to. */
  toolkitVersions(id: string) { return this.call<ToolkitUse>("GET", "toolkits/" + encodeURIComponent(id) + "/versions"); }
  updateToolkitRange(id: string, range: string) {
    return this.call<{ results: { path: string; status: string; version?: number; error?: { message?: string } }[] }>("POST", "toolkits/" + encodeURIComponent(id) + "/update-agents", { range });
  }
  async customToolkits() { return (await this.call<{ versions?: CustomToolkitVersion[] }>("GET", "toolkits/custom")).versions ?? []; }
  /** Deletes a version; confirm when agents that use it would move to another installed version (CR.CONFIRM names them). */
  deleteCustomToolkit(id: string, confirm = false) { return this.call<{ moved?: number }>("DELETE", "toolkits/custom/" + encodeURIComponent(id) + (confirm ? "?confirm=1" : "")); }
  /** Makes a version the default (agents with no version range get it). */
  setToolkitDefault(id: string) { return this.call<{ default: string; was?: string }>("POST", "toolkits/custom/" + encodeURIComponent(id) + "/default"); }
  /** Deletes versions no agent uses (never a toolkit's default or newest); each id gets its own result. */
  async deleteUnusedToolkits(ids: string[]) {
    return (await this.call<{ results?: { id: string; toolkit_id?: string; version?: string; status: string; error?: { message?: string } }[] }>("POST", "toolkits/custom/delete-unused", { ids })).results ?? [];
  }
  /** Uploads a signed toolkit jar; its publisher must be trusted. */
  async uploadToolkit(jar: ArrayBuffer) {
    const res = await this.fetcher(this.base + "toolkits/custom", { method: "POST", credentials: "same-origin", headers: { "X-OOA-Request": "1", "Content-Type": "application/java-archive" }, body: jar });
    const text = await res.text();
    const data = text ? JSON.parse(text) : {};
    if (!res.ok) throw new CrFailure(res.status, data.error ?? { code: "HTTP." + res.status, message: res.statusText || "Upload failed" });
    return data as { toolkit_id?: string; version?: string; name?: string; default?: string; default_kept?: boolean; major_jump?: boolean; unchanged?: boolean };
  }
  async publishers() { return (await this.call<{ publishers?: { publisher: string; public_key: string; fingerprint?: string; versions?: number; added_by?: string; added?: string }[] }>("GET", "toolkits/publishers")).publishers ?? []; }
  /** Trusts a publisher's key; replacing another key trusted under that name needs replace (CR.CONFIRM shows both fingerprints). */
  async trustPublisher(publisher: string, publicKey: string, replace = false) { await this.call("POST", "toolkits/publishers", replace ? { publisher, public_key: publicKey, replace } : { publisher, public_key: publicKey }); }
  async untrustPublisher(publisher: string) { await this.call("DELETE", "toolkits/publishers/" + encodeURIComponent(publisher)); }
  // ---- AI: model connections (provider, model, key from the vault, roles, budget, privacy) ----
  async modelConnections() { return (await this.call<{ connections?: ModelConnection[] }>("GET", "connections")).connections ?? []; }
  async saveModelConnection(name: string, b: Record<string, unknown>) { await this.call("PUT", "connections/" + encodeURIComponent(name), b); }
  async deleteModelConnection(name: string) { await this.call("DELETE", "connections/" + encodeURIComponent(name)); }
  /** Manage review CN9: a page of model connections; CN6: what uses one. */
  modelConnectionsPage(p: Record<string, string>) {
    const q = Object.fromEntries(Object.entries(p).filter(([, v]) => v !== ""));
    return this.call<{ connections?: ModelConnection[]; total?: number }>("GET", "connections?" + new URLSearchParams(q));
  }
  modelConnectionUsedBy(name: string) { return this.call<ModelConnectionUse>("GET", "connections/" + encodeURIComponent(name) + "/used-by"); }
  testModelConnection(b: Record<string, unknown>) { return this.call<{ ok: boolean; ms?: number; answer?: string; message?: string }>("POST", "connections/test", b); }
  /** Model names (the AI gateway's aliases), with this month's use and the default connection. */
  modelAliases() { return this.call<{ aliases: ModelAlias[]; default: ModelDefault }>("GET", "ai/v1/aliases"); }
  saveModelAlias(alias: string, b: { connection: string; fallbacks: string[]; description?: string }) { return this.call<ModelAlias>("PUT", "ai/v1/aliases/" + encodeURIComponent(alias), b); }
  async deleteModelAlias(alias: string) { await this.call("DELETE", "ai/v1/aliases/" + encodeURIComponent(alias)); }
  /** Manage review CN7: where a deleted model name's callers would go; keep a model name as unavailable instead. */
  aliasAfterDelete(alias: string) { return this.call<AliasAfterDelete>("GET", "ai/v1/aliases/" + encodeURIComponent(alias) + "/after-delete"); }
  async setAliasUnavailable(alias: string, unavailable: boolean) { await this.call("PUT", "ai/v1/aliases/" + encodeURIComponent(alias) + "/unavailable", { unavailable }); }
  saveModelDefault(connection: string) { return this.call<ModelDefault>("PUT", "ai/v1/default", { connection }); }
  // ---- Agent APIs: an agent behind its own address and token ----
  async agentApis() { return (await this.call<{ tasks?: AgentApi[] }>("GET", "apitasks")).tasks ?? []; }
  // ---- Agent repository: folders and their permissions, agents with versions, labels, live production and approvals ----
  async repo(folder?: string) { return (await this.call<{ bots?: RepoAgent[] }>("GET", "repo" + (folder ? "?folder=" + encodeURIComponent(folder) : ""))).bots ?? []; }
  async deletedAgents() { return (await this.call<{ bots?: RepoAgent[] }>("GET", "repo?deleted=true")).bots ?? []; }
  async repoFolders() { return (await this.repoFolderTree()).folders; }
  async repoFolderTree(): Promise<RepoFolderTree> {
    const r = await this.call<{ folders?: RepoFolder[]; above?: string[]; top_access?: string }>("GET", "repo/folders");
    return { folders: r.folders ?? [], above: r.above ?? [], topAccess: r.top_access };
  }
  createFolder(path: string, description: string) { return this.call<{ path: string }>("POST", "repo/folders", { path, description }); }
  renameFolder(from: string, to: string) { return this.call<FolderMoved>("POST", "repo/folders/rename", { from, to }); }
  async deleteFolder(path: string) { await this.call("DELETE", "repo/folders?path=" + encodeURIComponent(path)); }
  /** The list with its version: saving sends the version back, so a list someone else changed meanwhile is not overwritten. */
  async folderPermissions(folder: string) {
    const r = await this.call<{ permissions?: FolderPermission[]; version?: string }>("GET", "repo/permissions?folder=" + encodeURIComponent(folder));
    return { permissions: r.permissions ?? [], version: r.version };
  }
  async saveFolderPermissions(folder: string, permissions: FolderPermission[], version?: string) { await this.call("PUT", "repo/permissions", { folder, permissions, version }); }
  moveAgent(path: string, folder: string) { return this.call<{ path: string }>("POST", "repo/move", { path, folder }); }
  /** A copy straight into the repository: administrators only (builders use Copy to Private in OneAgentStudio). */
  copyAgent(path: string, to: string) { return this.call<{ path?: string }>("POST", "repo/copy", { path, to }); }
  deleteAgent(path: string, reason?: string) { return this.call<{ deleted: string; called_by?: string[] }>("POST", "repo/delete", reason ? { path, reason } : { path }); }
  async recoverAgent(path: string) { await this.call("POST", "repo/recover", { path }); }
  async undoCheckout(path: string) { await this.call("POST", "repo/undo-checkout", { path }); }
  async agentVersions(path: string) { return (await this.call<{ versions?: RepoVersion[] }>("GET", "repo/versions?path=" + encodeURIComponent(path))).versions ?? []; }
  agentFlow(path: string, version: number | "production" | "latest") {
    return this.call<{ flow: { id?: string; kind?: string; steps?: unknown[]; variables?: FlowVariable[] } & Record<string, unknown> }>("GET", "repo/bot?path=" + encodeURIComponent(path) + "&version=" + version);
  }
  dependencies(path: string) {
    return this.call<{ agents: { bot_id: string; path?: string | null; found: boolean; hidden?: boolean }[]; called_by: string[]; called_by_hidden?: number; toolkits: string[] }>("GET", "repo/dependencies?path=" + encodeURIComponent(path));
  }
  async setLabel(path: string, label: string, version: number) { await this.call("PUT", "repo/labels", { path, label, version }); }
  async removeLabel(path: string, label: string) { await this.call("DELETE", "repo/labels?path=" + encodeURIComponent(path) + "&label=" + encodeURIComponent(label)); }
  setProduction(path: string, version: number, comment?: string) { return this.call<{ production_request?: unknown }>("POST", "repo/production", { path, version, comment }); }
  productionRequests(status?: string) {
    return this.call<{ requests: ProductionRequest[]; approval_on: boolean }>("GET", "repo/production-requests" + (status ? "?status=" + status : ""));
  }
  async decideRequest(id: string, how: "approve" | "reject" | "withdraw", note: string) { await this.call("POST", "repo/production-requests/" + encodeURIComponent(id) + "/" + how, { note }); }
  /** run_window (item 1, 21 Nov 2026): "default" (Settings decide), "hidden", "small", "medium" or "large". */
  startRun(b: { bot_path: string; device_id?: string; pool_id?: string; inputs: Record<string, unknown>; mode?: string; priority?: number; callback_url?: string | null; run_window?: string }) { return this.call<{ run_id: string }>("POST", "runs", b); }
  /** One run per run-as user, each on that user's default runner, as that user (13 Nov 2026: from the classic console). */
  startRunsAs(b: { bot_path: string; run_as_users: string[]; inputs: Record<string, unknown>; mode?: string; priority?: number; callback_url?: string | null; run_window?: string }) {
    return this.call<{ started: number; runs: { run_as: string; run_id?: string; error?: { message: string } }[] }>("POST", "runs", b);
  }
  /** The person's own API keys (shown once when made), as the classic console's Your API keys. */
  async apiKeys() { return (await this.call<{ keys: ApiKey[] }>("GET", "apikeys")).keys; }
  // My account (round 3, item 9): a person's own profile, where they are signed in, and their runners
  myProfile() { return this.call<MyProfile>("GET", "me/profile"); }
  async mySessions() { return (await this.call<{ sessions: MySession[] }>("GET", "me/sessions")).sessions; }
  async endOtherSessions() { return (await this.call<{ ended: number }>("POST", "me/sessions/end-others", {})).ended; }
  myDevices() { return this.call<MyDevices>("GET", "me/devices"); }
  // stage B (My settings): edit the profile, choose the default runner, connect this computer, device credentials
  updateMyProfile(b: { first_name?: string; last_name?: string; email?: string }) { return this.call<MyProfile>("PUT", "me/profile", b); }
  async runnerChoices() { return (await this.call<{ runners: { id: string; name: string; computer: string }[] }>("GET", "me/runner-choices")).runners; }
  chooseDefaultRunner(deviceId: string) { return this.call<MyDevices>("PUT", "me/default-runner", { device_id: deviceId }); }
  connectKey() { return this.call<{ key: string; expires_in_hours: number; expires?: string; replaced?: number }>("POST", "me/connect-key", {}); }
  /** Round 4 A1: whether a ready runner installer can be made here, and its address for a key (a plain download link). */
  runnerPackageInfo() { return this.call<{ available: boolean; from?: string; why?: string }>("GET", "runner-package/info"); }
  runnerPackageUrl(key: string) { return this.base + "runner-package?key=" + encodeURIComponent(key); }
  setDeviceCredentials(b: { username: string; password: string; device_id?: string | null }) { return this.call<{ ok: boolean }>("PUT", "me/device-credentials", b); }
  removeDeviceCredentials(deviceId?: string | null) { return this.call<{ ok: boolean }>("DELETE", "me/device-credentials" + (deviceId ? "?device_id=" + encodeURIComponent(deviceId) : "")); }
  checkDeviceLogin(deviceId: string, apply = false) { return this.call<{ asked: boolean }>("POST", "me/devices/" + encodeURIComponent(deviceId) + (apply ? "/apply-login" : "/check-login"), {}); }
  createApiKey(name: string, days: number, scope: "all" | "repo" = "all") { return this.call<{ name?: string; key: string; scope?: string }>("POST", "apikeys", { name, days, scope }); }
  async revokeApiKey(id: string) { await this.call("DELETE", "apikeys/" + encodeURIComponent(id)); }
  // ---- Agent Templates: ready-made agents to install, share to the region, or load from a signed catalogue file ----
  templates() { return this.call<{ templates: AgentTemplate[]; categories: string[]; can_share?: boolean; can_arrange?: boolean; problem?: string | null; catalogue?: TemplateCatalogue }>("GET", "templates"); }
  /** The template folders (nested with /) and the folder of each template, by "source:id" ("" is the top). Administrators. */
  async saveTemplateFolders(folders: string[], placed: Record<string, string>) { await this.call("PUT", "templates/folders", { folders, placed }); }
  installTemplate(source: string, id: string, folder: string) {
    return this.call<{ ok: boolean; folder: string; results: { path: string; status: string; error?: { message?: string } }[]; processes?: TemplateProcessResult[]; processes_ok?: boolean }>(
      "POST", "templates/install", { source, id, folder });
  }
  /** Installs the catalogue's newer version as new versions of the agents in the same folder; live versions stay. */
  updateTemplate(source: string, id: string) {
    return this.call<{ ok: boolean; folder: string; version?: string; results: { path: string; status: string; error?: { message?: string } }[]; processes?: TemplateProcessResult[] }>(
      "POST", "templates/update", { source, id });
  }
  /** The store's toolkits (empty when the store is off). */
  storeToolkits() { return this.call<{ store: string | null; toolkits: StoreToolkit[] }>("GET", "toolkits/store"); }
  async shareTemplate(b: { path: string; name: string; description: string; category: string; processes?: string[] }) { await this.call("POST", "templates/share", b); }
  /** Document Automation's processes the person may see (none when it is not set up or not allowed). */
  async documentProcesses() {
    try { const f = await this.call<{ id: string; name: string; folder?: string; isInbox?: boolean }[]>("GET", "docflow/df/flows"); return Array.isArray(f) ? f : []; } catch { return []; }
  }
  /** older: go back to a catalogue made before the one in use (refused with TEMPLATES.OLDER otherwise). */
  uploadCatalogue(text: string, older = false) { return this.call<{ templates: number; created?: string }>("POST", "templates/catalogue", older ? { text, older } : { text }); }
  /** Removes the uploaded catalogue file: the templates come from the catalogue address in Settings again. */
  removeCatalogueFile() { return this.call<TemplateCatalogue>("DELETE", "templates/catalogue"); }
  async pools() { return (await this.call<{ pools?: RunnerPool[] }>("GET", "pools")).pools ?? []; }
  savePool(id: string | null, b: { name: string; description: string; devices: string[]; owners?: string[]; consumers?: string[]; when_none?: "wait" | "fail"; distribution?: "least_busy" | "in_order" }) {
    return this.call<{ id: string }>(id ? "PUT" : "POST", "pools" + (id ? "/" + encodeURIComponent(id) : ""), b);
  }
  async deletePool(id: string) { await this.call("DELETE", "pools/" + encodeURIComponent(id)); }
  /** Home's figures; the runs-per-day chart counts days in the given time zone. */
  // ---- Alerts: rules checked once a minute, and the alerts they raised ----
  /** A page of alerts (limit, offset); more says a next page exists (Phase 3.1). */
  alerts(params: Record<string, string>) { return this.call<{ alerts: Alert[]; open: number; more?: boolean }>("GET", "alerts?" + new URLSearchParams(params).toString()); }
  // ---- Notifications (G2 N1): the bell's list, each person's own; enabled false = switched off or not installed ----
  notifications(params: Record<string, string>) { return this.call<NotificationList>("GET", "notifications?" + new URLSearchParams(params).toString()); }
  /** Help > Send feedback (G3): whether the server offers the form (it has the support portal's key), and its kinds. */
  feedbackForm() { return this.call<{ form: boolean; why?: string; kinds?: FeedbackKinds }>("GET", "feedback"); }
  sendFeedback(b: { kind: string; text: string; page?: string }) { return this.call<{ sent: boolean; ticket?: string | null; url?: string }>("POST", "feedback", b); }
  notificationCount() { return this.call<{ enabled: boolean; unread?: number }>("GET", "notifications/count"); }
  readNotifications(b: { ids?: string[]; all?: boolean }) { return this.call<{ read: number }>("POST", "notifications/read", b); }
  notificationPrefs() { return this.call<NotificationPrefs>("GET", "notifications/preferences"); }
  setNotificationPref(b: { event?: string; reset?: boolean; summary_every?: SummaryEvery } & Partial<Record<NotificationChannel, boolean>>) { return this.call<NotificationPrefs>("PUT", "notifications/preferences", b); }
  notificationDefaults() { return this.call<NotificationDefaults>("GET", "notifications/preferences/defaults"); }
  setNotificationDefault(b: { scope: "workspace" | "role"; role?: string; event: string; locked?: boolean; reset?: boolean } & Partial<Record<NotificationChannel, boolean>>) {
    return this.call<NotificationDefaults>("PUT", "notifications/preferences/defaults", b);
  }
  async queueInsights(params: Record<string, string>) { return (await this.call<{ queues?: QueueInsight[] }>("GET", "analytics/queues?" + new URLSearchParams(params).toString())).queues ?? []; }
  /** Minutes of manual work one successful run of the agent saves; null uses the default in Settings. */
  async setMinutesSaved(path: string, minutes: number | null) { await this.call("POST", "repo/roi", { path, minutes_saved: minutes }); }
  /** An agent's savings: minutes a run, its own cost of an hour, runs a month expected; null uses the default (or none). */
  async setAgentSavings(path: string, b: { minutes_saved: number | null; hourly_cost: number | null; estimated_runs_month: number | null }) { await this.call("POST", "repo/roi", { path, ...b }); }
  async setQueueSavings(queueId: string, b: { minutes_saved: number | null; hourly_cost: number | null }) { await this.call("POST", "analytics/queue-savings", { queue_id: queueId, ...b }); }
  async setSavingsGoal(hours: number | null, money: number | null) { await this.call("POST", "analytics/goal", { hours, money }); }
  // ---- Agent repository: export and import, promotion, code analysis, repository files ----
  exportAgents(b: { paths: string[]; version: string; include_dependencies: boolean }) { return this.call<AgentBundle>("POST", "lifecycle/export", b); }
  importAgents(b: { bundle: AgentBundle; conflict: "skip" | "overwrite"; production: boolean; target_folder: string | null }) { return this.call<ImportResult>("POST", "lifecycle/import", b); }
  /** The addresses an administrator listed; agents are promoted nowhere else. */
  async promotionTargets() { return (await this.call<{ targets: string[] }>("GET", "lifecycle/targets")).targets; }
  promoteAgents(b: { paths: string[]; version: string; include_dependencies: boolean; target_url: string; api_key_ref: string; conflict: "skip" | "overwrite"; production: boolean }) {
    return this.call<{ ok: boolean; status: number; target: string; result?: Partial<ImportResult> & Record<string, unknown> }>("POST", "lifecycle/promote", b); }
  codeAnalysis(path: string) { return this.call<CodeReport>("GET", "repo/analysis?path=" + encodeURIComponent(path)); }
  analyzeAgent(path: string) { return this.call<CodeReport>("POST", "repo/analyze", { path }); }
  async codeAnalysisCsv() {
    const res = await this.fetcher(this.base + "repo/analysis/report", { method: "GET", credentials: "same-origin" });
    const text = await res.text();
    if (!res.ok) { let e: CrError = { code: "HTTP." + res.status, message: res.statusText || "Report failed" }; try { e = JSON.parse(text).error ?? e; } catch { /* not JSON */ } throw new CrFailure(res.status, e); }
    return text;
  }
  async repoFiles(folder?: string) { return (await this.call<{ files?: RepoFile[] }>("GET", "repo/files" + (folder ? "?folder=" + encodeURIComponent(folder) : ""))).files ?? []; }
  /** Where a repository file downloads from (the browser follows the link with the session). */
  repoFileUrl(path: string) { return this.base + "repo/files/content?path=" + encodeURIComponent(path); }
  async uploadRepoFile(path: string, file: Blob) {
    const res = await this.fetcher(this.base + "repo/files?path=" + encodeURIComponent(path), { method: "PUT", credentials: "same-origin",
      headers: { "X-OOA-Request": "1", "Content-Type": file.type || "application/octet-stream" }, body: file });
    const text = await res.text();
    let d: { version?: number; error?: CrError } = {};
    try { d = JSON.parse(text); } catch { /* not JSON */ }
    if (!res.ok) throw new CrFailure(res.status, d.error ?? { code: "HTTP." + res.status, message: res.statusText || "Upload failed" });
    return { version: d.version ?? 1 };
  }
  async deleteRepoFile(path: string) { await this.call("DELETE", "repo/files?path=" + encodeURIComponent(path)); }
  dashboard(timeZone?: string) { return this.call<Dashboard>("GET", "dashboard" + (timeZone ? "?tz=" + encodeURIComponent(timeZone) : "")); }
}

/** Phone notifications (G43): whether the server is set, whether this person turned them on, and their private topic. */
export type PushStatus = { available: boolean; enabled: boolean; server: string; topic?: string; subscribe_url?: string };
