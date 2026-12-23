import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CrApi } from "../api/cr";
import { ConsoleApp } from "./ConsoleApp";
import { initials } from "./TopBar";
import { chooseIn, dayStartParam, filterButton, pickPeriod } from "../components/filterTestKit";
import { groupOf, MENU_SECTIONS } from "../shell/menu";

afterEach(() => { cleanup(); localStorage.clear(); });

const admin = { id: "1", username: "admin", display_name: "Asha Admin", role: "admin", roles: ["Administrator"], leads_team: false,
  permissions: ["repo.view", "runs.view", "chat.use", "devices.view", "locks.view", "schedules.view", "triggers.view", "queues.view", "globals.view", "toolkits.manage", "apitasks.manage",
    "analytics.view", "users.manage", "users.create", "users.edit", "users.delete", "users.reset", "roles.manage", "teams.manage", "audit.view", "audit.export", "settings.manage", "connections.manage", "skills.view", "insights.design", "insights.admin"] };
const viewer = { id: "2", username: "vic", display_name: "Vic Viewer", role: "viewer", permissions: ["repo.view", "runs.view", "devices.view"] };
const dashboard = { running: 2, queued: 1, success_24h: 40, failed_24h: 3, success_rate_24h: 93, avg_duration_ms_24h: 4200, devices_online: 1, devices_total: 2,
  bots: 12, schedules: 4, queue_items_waiting: 7, hours_saved_30d: 18, open_tasks: 2,
  my_recent_agents: [{ path: "Finance/Invoice intake.flow.json", latest_version: 3, updated: new Date().toISOString() }],
  my_recent_runs: [{ id: "r1", bot_path: "Finance/Invoice intake.flow.json", status: "failed", finished: new Date().toISOString() }],
  days: [{ date: "2026-10-29", success: 5, failed: 1, stopped: 0, active: 0 }, { date: "2026-10-30", success: 3, failed: 0, stopped: 1, active: 1 }] };

/** One CommandCenter with one session cookie: signed out at first; asks for a code when mfa is on. */
const runs = [
  { id: "r1", bot_path: "Finance/Invoice intake.flow.json", version: 3, device_id: "d1", device_name: "Runner A", status: "running", requested_by: "admin", source: "schedule:s1",
    created: "2026-10-30T08:00:00Z", started: "2026-10-30T08:00:05Z", progress: { total: 8, finished: 2, action: "ooa.excel/open" } },
  { id: "r2", bot_path: "HR/Onboard.flow.json", version: 1, device_id: "d1", device_name: "Runner A", status: "queued", requested_by: "vic", source: "manual", created: "2026-10-30T08:01:00Z" },
  { id: "r3", bot_path: "Finance/Invoice intake.flow.json", version: 3, device_id: "d1", device_name: "Runner A", status: "failed", requested_by: "admin", source: "manual",
    created: "2026-10-30T07:00:00Z", started: "2026-10-30T07:00:02Z", finished: "2026-10-30T07:01:02Z", duration_ms: 60000, steps: 3,
    error: JSON.stringify({ code: "EXCEL.NOT_FOUND", message: "No such file", stepId: "s1", suggestedFix: "Check the file is in the folder." }) },
  { id: "r4", bot_path: "HR/Onboard.flow.json", version: 1, device_id: "d1", device_name: "Runner A", status: "success", requested_by: "vic", source: "trigger:t1",
    created: "2026-10-29T07:00:00Z", started: "2026-10-29T07:00:02Z", finished: "2026-10-29T07:00:32Z", duration_ms: 30000, steps: 5 }];

const MAIL_ACCOUNT = { id: "mail_1", name: "AP invoices mailbox", provider: "microsoft365", provider_name: "Microsoft 365", address: "invoices@contoso.com", sign_in: "microsoft",
  settings: { sign_in: "microsoft" }, ms_signin: "ms" + "1".repeat(24), signed_in_as: "invoices@contoso.com", owner: "admin", allowed: ["team:finance"], rule_mode: "first",
  interval_seconds: 60, status: "working", last_check: "2026-11-15T10:58:00Z", can_use: true, can_change: true, used_by: [{ kind: "process", target: "ap" }, { kind: "trigger", target: "trg_1" }] };
const MAIL_PROVIDERS = [
  { id: "microsoft365", name: "Microsoft 365", kind: "graph", signIn: ["microsoft", "microsoft_app"], audience: "organizations", domains: [] },
  { id: "gmail", name: "Gmail, Google Workspace", kind: "graph", signIn: ["app_password"], domains: ["gmail.com"], imap: { host: "imap.gmail.com", port: 993, ssl: true },
    appPasswordUrl: "https://myaccount.google.com/apppasswords", help: "Google needs an app password for mail programs." },
  { id: "zoho", name: "Zoho Mail", kind: "imap", signIn: ["app_password", "password"], domains: ["zoho.com"], imap: { host: "imap.zoho.com", port: 993, ssl: true },
    regions: [{ id: "com", name: "zoho.com (United States)", host: "imap.zoho.com" }, { id: "in", name: "zoho.in (India)", host: "imap.zoho.in" }] },
  { id: "imap", name: "Other mail server", kind: "imap", signIn: ["password"], domains: [], imap: { host: "", port: 993, ssl: true } },
];

/** Run review part 2 (W3): the fake's Workflow runs page, filtered by its view as the server does, with the counts. */
function workflowRunsPage<T extends { status: string; late?: boolean; waiting_kind?: string }>(url: string, all: T[]) {
  const going = (r: { status: string }) => r.status === "running" || r.status === "waiting";
  const tests: Record<string, (r: T) => boolean> = { progress: going, finished: (r) => !going(r), person: (r) => going(r) && r.waiting_kind === "person",
    late: (r) => going(r) && !!r.late, today: () => false, failed: (r) => r.status === "failed", stuck: () => false };
  const view = new URLSearchParams(url.split("?")[1] ?? "").get("view") ?? "progress";
  const runs = all.filter(tests[view] ?? (() => true));
  return { runs, total: runs.length, workflows: ["Finance/Purchase approval.process.json"], counts: Object.fromEntries(Object.entries(tests).map(([k, t]) => [k, all.filter(t).length])) };
}

/** What lifecycle/targets answers: the addresses agents may be promoted to. */
let promotionTargets: string[] = [];

function fakeServer({ signedIn = null as typeof admin | typeof viewer | null, mfa = false, studio = true, plugins = [] as unknown[], sso = false, notice = false } = {}) {
  let user = signedIn;
  let logsAsked = false;
  promotionTargets = [];
  const calls: { method: string; route: string; body?: unknown; headers?: Record<string, string>; url?: string }[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const route = url.replace(/^\/api\//, "").replace(/\?.*$/, "");
    const body = typeof init.body === "string" ? JSON.parse(init.body) : init.body ? { file: (init.body as File).name } : undefined;   // an upload sends the file itself
    calls.push({ method: init.method ?? "GET", route, body, headers: init.headers as Record<string, string>, url });
    const ok = (v: unknown) => new Response(JSON.stringify(v), { status: 200 });
    const no = (status: number, code: string, message: string) => new Response(JSON.stringify({ error: { code, message } }), { status });
    if (route === "health") return ok(studio ? { status: "ok", studio: "/studio/" } : { status: "ok" });
    if (route === "auth/sso") return ok({ ...(sso ? { enabled: true, label: "Sign in with Contoso", saml: { enabled: true, label: "Sign in with SAML" } } : { enabled: false, saml: { enabled: false } }),
      ...(notice ? { notice: { text: "Authorised use only.", accept: true }, environment: { label: "Test", colour: "amber" } } : {}) });
    if (route === "auth/login") {
      if (body.password !== "right") return no(401, "CR.LOGIN_FAILED", "Wrong user name or password");
      if (mfa) return ok({ mfa_required: true, mfa_token: "m1" });
      user = admin; return ok({ token: "t", user });
    }
    if (route === "auth/mfa") { if (body.code !== "123456") return no(401, "CR.MFA_WRONG_CODE", "Wrong code"); user = admin; return ok({ token: "t", user }); }
    if (!user) return no(401, "CR.UNAUTHENTICATED", "Sign in first");
    if (route === "auth/me") return ok(user);
    if (route === "auth/logout") { user = null; return ok({ ok: true }); }
    if (route === "auth/password") {
      if (body.current !== "temp-1") return no(400, "CR.BAD_PASSWORD", "The current password is wrong");
      user = { ...user, must_change: false } as typeof user; return ok({ ok: true });
    }
    if (route === "auth/mfa/setup") return ok({ secret: "JBSWY3DPEHPK3PXP", otpauth_uri: "otpauth://totp/OOA:admin?secret=JBSWY3DPEHPK3PXP" });
    if (route === "auth/mfa/enable") {
      if (body.code !== "123456") return no(400, "CR.MFA_WRONG_CODE", "Wrong code");
      user = { ...user, mfa_setup_required: false } as typeof user; return ok({ recovery_codes: ["aaaa-1111", "bbbb-2222"] });
    }
    if (route === "dashboard") return ok(dashboard);
    // Phase 3.1: the alerts list is paged, so its search is done here (words in the message)
    if (route === "alerts") return ok({ open: 1, alerts: url.includes("status=cleared") || !"invoice intake failed".includes(new URLSearchParams(url.split("?")[1]).get("q")?.toLowerCase() ?? "") ? [] : [{ id: "al1", rule_id: "ar1", rule_name: "Any failure", kind: "run_failed", subject: "r3",
      message: "Invoice intake failed: EXCEL.NOT_FOUND No such file", severity: "critical", status: "open", raised: "2026-10-31T08:00:00Z", link: "#/activity?run=r3",
      delivery: { inbox: ["role:admin"], not_emailed: ["ops@example.com"], note: "E-mail is not set up" } }] });
    if (route === "alerts/acknowledge") return ok({ acknowledged: (body.ids as string[]).length });
    if (route === "alert-rules" && init.method === "POST") return ok({ id: "ar9" });
    if (route === "alert-rules") return ok({ rules: [
      { id: "ar1", name: "Any failure", kind: "run_failed", notify_to: ["role:admin", "ops@example.com"], severity: "critical", enabled: true, open: 1, last_checked: "2026-10-31T08:01:00Z" },
      { id: "ar2", name: "Backup failing", kind: "failure_rate", scope: "Finance/Invoice intake.flow.json", threshold: 50, window_minutes: 60, notify_to: ["user:admin"], severity: "warning", enabled: false, open: 0 }] });
    if (route === "alert-rules/ar1/test") return ok({ inbox: ["role:admin"], not_emailed: ["ops@example.com"], note: "E-mail is not set up (Manage > Settings > E-mail)" });
    if (/^alert-rules\/ar\d$/.test(route)) return ok({ ok: true });
    if (route === "analytics") {
      calls.push({ method: "GET", route: "analytics?" + (url.split("?")[1] ?? "") });
      const st = { runs: 5, success: 3, failed: 1, stopped: 1, active: 0, success_rate: 75, total_ms: 9000, avg_ms: 1800, p95_ms: 3000, max_ms: 3000 };
      return ok({ totals: st, duration_distribution: [], by_day: [], most_run: [], longest: [], by_runner: [], by_source: [], period: { runs_counted: 5, capped: false },
        most_failed: [{ ...st, bot_path: "Finance/Invoice intake.flow.json", failure_rate: 25, top_errors: ["EXCEL.NOT_FOUND (1)"] }],
        failure_reasons: [{ code: "EXCEL.NOT_FOUND", runs: 1, agents: 1, agent: "Finance/Invoice intake.flow.json", last: "2026-10-30T07:00:00Z" }],
        by_hour: { time_zone: "UTC", runs: Array.from({ length: 7 }, (_, d) => Array.from({ length: 24 }, (_, h) => d === 0 && h === 9 ? 4 : d === 2 && h === 14 ? 1 : 0)),
          failed: Array.from({ length: 7 }, (_, d) => Array.from({ length: 24 }, (_, h) => d === 0 && h === 9 ? 1 : 0)) },
        previous: { ...st, runs: 2, success: 1, failed: 1, success_rate: 50 } });
    }
    if (route === "analytics/capacity") {
      calls.push({ method: "GET", route: "analytics/capacity?" + (url.split("?")[1] ?? "") });
      return ok({ from: "2026-10-24T00:00:00Z", to: "2026-10-31T00:00:00Z", enabled_runners: 2, busy_ms: 36_000_000, use: 85, full_time_people: 1.8, avg_wait_ms: 120_000,
        p95_wait_ms: 900_000, waiting_now: 1, online: 1, offline: 1, schedules: 2, next_schedule: "2026-11-02T03:00:00Z", top_errors: [{ code: "AGENT.LOST", runs: 2 }],
        runners: [{ device_id: "d1", busy_ms: 30_000_000, runs: 12, use: 92, avg_wait_ms: 60_000, success: 9, failed: 2, stopped: 1, last_run: "2026-10-30T09:00:00Z", top_error: "AGENT.LOST" },
          { device_id: "d2", busy_ms: 6_000_000, runs: 3, use: 15, avg_wait_ms: null, success: 3, failed: 0, stopped: 0, last_run: null, top_error: null }],
        heat: { time_zone: "UTC", use: Array.from({ length: 7 }, (_, d) => Array.from({ length: 24 }, (_, h) => d === 0 && h === 9 ? 95 : d === 6 ? null : 0)) },
        by_day: [{ day: "2026-10-30", busy_ms: 18_000_000 }] });
    }
    if (route === "analytics/audit") {
      calls.push({ method: "GET", route: "analytics/audit?" + (url.split("?")[1] ?? "") });
      return ok({ from: "2026-10-02T00:00:00Z", to: "2026-11-01T00:00:00Z", time_zone: "UTC", entries: 136, capped: false, people: 3, sign_ins: 37, failed_sign_ins: 11,
        by_kind: [{ kind: "auth", entries: 37 }, { kind: "run", entries: 23 }], by_actor: [{ actor: "admin", entries: 83, is: "person" }, { actor: "agent:PRABHU", entries: 21, is: "runner" }],
        by_result: [{ result: "ok", entries: 122 }, { result: "failed", entries: 12 }, { result: "denied", entries: 2 }], by_day: [{ day: "2026-10-27", entries: 46 }],
        busiest_day: { day: "2026-10-27", entries: 46 },
        not_done: [{ seq: 9, ts: "2026-10-31T19:15:00Z", actor: "adminA", action: "auth.login", object_type: "user", object_id: "adminA", details: null, result: "failed" },
          { seq: 8, ts: "2026-10-27T19:49:00Z", actor: "agent:PRABHU", action: "credential.read", object_type: "credential", object_id: "testing/gmail/password", details: "{\"run\":\"r1\"}", result: "denied" }] });
    }
    if (route === "analytics/queues") {
      const base = { counts: { new: 3, retry: 1, in_progress: 0, review: 0, success: 10, failed: 2, deferred: 0 }, added: 6, finished: 5, success: 3, failed: 2, success_rate: 60,
        in_time_rate: 80, per_hour: 0.2, avg_handling_ms: 600_000, avg_wait_ms: 120_000, errors: [{ code: "FILE.NOT_FOUND", items: 2 }],
        by_day: [{ day: "2026-10-30", added: 3, finished: 2 }, { day: "2026-10-31", added: 3, finished: 3 }] };
      return ok({ queues: [
        { ...base, id: "q1", name: "Vendor invoices", sla_minutes: 240, processing: false, pool_id: "p1", waiting: 4, oldest_waiting: new Date(Date.now() - 3 * 3_600_000).toISOString(), overdue: 1, at_risk: 1, runners_needed: 1 },
        { ...base, id: "q2", name: "Claims", sla_minutes: 60, processing: true, pool_id: "p1", waiting: 10, oldest_waiting: null, overdue: 2, at_risk: 0, runners_needed: 3, errors: [] }] });
    }
    if (route === "analytics/value") return ok({ currency: "INR", hourly_cost: 600, default_minutes_saved: 0, successful_runs: 40, hours: 12.5, money: 7500, full_time_people: 0.3,
      previous_hours: 10, previous_money: 6000,
      agents: [{ bot_path: "Finance/Invoice intake.flow.json", runs: 30, minutes: 750, hours: 12.5, money: 7500, run_hours: 2.5, minutes_each: 25, own_value: true },
        { bot_path: "HR/Onboard.flow.json", runs: 10, minutes: 0, hours: 0, money: 0, run_hours: 0.5, minutes_each: 0, own_value: false }],
      folders: [{ folder: "Finance", runs: 30, minutes: 750, hours: 12.5, money: 7500, run_hours: 2.5 }, { folder: "HR", runs: 10, minutes: 0, hours: 0, money: 0, run_hours: 0.5 }],
      by_day: [{ day: "2026-10-30", runs: 40, minutes: 750, hours: 12.5, money: 7500, run_hours: 3 }] });
    if (route === "repo/roi") return ok({ ok: true });
    if (route === "dashboards" && init.method === "POST") return ok({ id: "db9" });
    if (route === "dashboards") return ok({ dashboards: [
      { id: "db1", name: "Finance", description: "Money in and out", owner: "admin", shared_with: ["role:viewer"], can_edit: true, widgets: [{ title: "Amount paid", type: "number", kpi: "amount", agg: "sum" }] },
      { id: "db2", name: "Ops board", owner: "vic", shared_with: ["*"], can_edit: false, widgets: [{ type: "line", source: "runs", metric: "runs", group: "day", days: 7 }] }] });
    if (route === "dashboards/db1/mail" && init.method === "POST") return ok({ id: "dm2" });
    if (route === "dashboards/db1/mail") return ok({ schedules: [{ id: "dm1", recipients: "role:finance,cfo@example.com", every: "week", weekday: "MON", at_time: "08:00",
      time_zone: "UTC", created_by: "admin", created: "2026-10-30T08:00:00Z", next_send: "2026-11-02T08:00:00Z", last_sent: null, last_error: "E-mail is not set up" }] });
    if (route === "dashboards/mail/dm1/send") return ok({ sent_to: 2 });
    if (route === "dashboards/kpis") return ok({ kpis: [{ bot_path: "Finance/Invoice intake.flow.json", name: "amount", n: 12 }, { bot_path: "Finance/Invoice intake.flow.json", name: "category", n: 12 }] });
    if (route === "dashboards/db1/data") return ok({ id: "db1", name: "Finance", widgets: [
      { title: "Amount paid", type: "number", kpi: "amount", agg: "sum", value: 1200 },
      { title: "Runs per day", type: "line", source: "runs", metric: "runs", group: "day", days: 7, points: [{ label: "2026-10-29", value: 3 }, { label: "2026-10-30", value: 5 }] },
      { title: "By category", type: "pie", kpi: "amount", agg: "sum", group: "value", by: "category", points: ["rent", "food", "travel", "tax", "misc"].map((l, i) => ({ label: l, value: 50 - 10 * i })) },
      { title: "Broken", type: "bars", kpi: "nope", error: "No KPI nope" }] });
    if (/^dashboards\/db\d(\/data)?$/.test(route)) return route.endsWith("/data") ? ok({ id: "db2", name: "Ops board", widgets: [] }) : ok({ ok: true });
    if (route === "analytics/agent") return ok({ bot_path: "Finance/Invoice intake.flow.json", totals: { runs: 5, success: 3, failed: 1, stopped: 1, active: 0, success_rate: 75, total_ms: 9000,
      avg_ms: 1800, p95_ms: 3000, max_ms: 3000 }, by_day: [], errors: [{ code: "EXCEL.NOT_FOUND", runs: 1 }], by_runner: [{ runner: "Runner A", runs: 5, success: 3, failed: 1, stopped: 1,
      active: 0, success_rate: 75, total_ms: 9000, avg_ms: 1800, p95_ms: 3000, max_ms: 3000 }], last_run: { id: "r4", status: "success", created: "2026-10-30T08:00:00Z" },
      last_failure: { id: "r3", created: "2026-10-30T07:00:00Z", code: "EXCEL.NOT_FOUND" } });
    if (route === "analytics/variables") return ok({ bot_path: "Finance/Invoice intake.flow.json", runs: 3, variables: [{ variable: "total", runs: 3, runs_with_value: 3, min: 10, max: 90, avg: 50,
      common: [{ value: "10", runs: 1 }], kind: "number", sum: 150, distinct: 3, by_day: [{ day: "2026-10-30", sum: 150 }] }],
      recent: [{ id: "r4", status: "success", created: "2026-10-30T08:00:00Z", outputs: { total: 90 } }] });
    if (route === "analytics/business-agents") return ok({ agents: [{ bot_path: "Finance/Invoice intake.flow.json", values: ["total", "vendor"], kpis: ["total"], runs: 5, runs_with_values: 3,
      last_run: "2026-10-30T08:00:00Z" }] });
    if (route === "analytics/export") { calls.push({ method: "GET", route: "analytics/export?" + (url.split("?")[1] ?? "") }); return new Response("agent,runs\r\n", { status: 200 }); }
    if (route === "plugins") return ok({ plugins });
    if (route === "docflow/version") return ok({ status: "newer", compatible: true, version: "3.2.0", tested: "3.1.0", minimum: "3.1.0", contract: "v1",
      message: "DocFlow 3.2.0 is newer than the version tested with this release (3.1.0)." });
    if (route === "repo/policy") return ok({ enforce_at_checkin: false, rules: {
      require_description: { enabled: true, severity: "warning", description: "Every agent says what it does", params: {} },
      max_steps: { enabled: true, severity: "error", description: "Agents stay small enough to read", params: { max: 200 } },
      blocked_actions: { enabled: false, severity: "error", description: "Commands nobody may use", params: { actions: ["ooa.shell/run"] } } } });
    if (route === "repo/analysis/report") return new Response("agent,version,rule\r\n", { status: 200 });
    const rulesOf = (enforce: boolean) => ({ enforce_at_checkin: enforce, rules: {
      require_description: { enabled: true, severity: "warning", description: "Every agent says what it does", params: {} },
      max_steps: { enabled: true, severity: "error", description: "Agents stay small enough to read", params: { max: 200 } } } });
    if (route === "policies" && (init.method ?? "GET") === "GET") return ok({ policies: [
      { id: "default", name: "Default code analysis", kind: "code", rules: rulesOf(false), folders: [], built_in: true, updated: "2026-10-31T08:00:00Z", updated_by: "admin" },
      { id: "pol1", name: "Finance: strict", kind: "code", rules: rulesOf(true), folders: ["Finance"], built_in: false, updated: "2026-11-01T08:00:00Z", updated_by: "admin" },
      { id: "pol3", name: "Finance AI", kind: "ai", rules: { mask: true, models: ["company-gpt"], content: "block" }, folders: ["Finance"], built_in: false }] });
    if (route.startsWith("policies")) return ok({ id: "pol2" });
    if (route === "repo/analysis") return ok({ path: "Finance/Invoice intake.flow.json", version: 3, errors: 1, warnings: 1, passed: false, analyzed: "2026-10-30T08:00:00Z",
      violations: [{ rule: "max_steps", severity: "error", step: "s9", message: "212 steps; the most allowed is 200" }, { rule: "require_description", severity: "warning", message: "The agent has no description" }] });
    if (route === "repo/analyze") return ok({ path: "Finance/Invoice intake.flow.json", version: 3, errors: 0, warnings: 0, passed: true, violations: [] });
    if (route === "repo/files" && (init.method ?? "GET") === "GET") return ok({ files: [
      { path: "Finance/rates.xlsx", size: 2048, version: 2, updated: "2026-10-30T08:00:00Z", updated_by: "admin", folder: "Finance", access: "manage" },
      { path: "Finance/Sub/codes.csv", size: 10, version: 1, folder: "Finance/Sub", access: "manage" }] });
    if (route === "repo/files" && init.method === "PUT") return ok({ version: 3 });
    if (route === "repo/files") return ok({ ok: true });
    if (route === "lifecycle/export") return ok({ format: "ooa.bundle", exported_by: "admin", agents: [{ path: "Finance/Invoice intake.flow.json", version: 3, production: true }] });
    if (route === "lifecycle/import") return ok({ ok: true, imported: 2, results: [{ path: "Imported/Finance/Invoice intake.flow.json", status: "created", version: 1 },
      { path: "Imported/Shared/Read PDF.flow.json", status: "created", version: 1 }] });
    if (route === "lifecycle/targets") return ok({ targets: promotionTargets });
    if (route === "lifecycle/promote") return ok({ ok: true, status: 200, target: "https://cc-prod.example.com", result: { ok: true, imported: 1,
      results: [{ path: "Finance/Invoice intake.flow.json", status: "updated", version: 4 }] } });
    if (route === "repo" && url.includes("deleted=true")) return ok({ bots: [{ path: "HR/Old offboard.flow.json", latest_version: 2, deleted_at: "2026-10-20T08:00:00Z", deleted_by: "admin" }] });
    if (route === "repo") {
      const folder = new URLSearchParams(url.split("?")[1]).get("folder");
      const bots = [
        { path: "Finance/Invoice intake.flow.json", bot_id: "inv-1", description: "Reads invoices", latest_version: 3, production_version: 3, access: "manage",
          labels: [{ label: "UAT", version: 3 }], updated: "2026-10-30T08:00:00Z", updated_by: "admin" },
        { path: "HR/Onboard.flow.json", latest_version: 2, production_version: 1, locked_by: "vic", access: "edit", updated: "2026-10-29T08:00:00Z" },
        { path: "Finance/Purchase approval.process.json", latest_version: 2, production_version: 2, access: "manage", updated: "2026-10-28T08:00:00Z" }];
      return ok({ bots: folder ? bots.filter((b) => b.path.startsWith(folder + "/")) : bots });
    }
    if (route === "repo/folders") return ok({ folders: [{ path: "Finance", agents: 2, has_permissions: true, access: "manage" }, { path: "HR", agents: 1, access: "edit" }] });
    if (route === "repo/permissions" && (init.method ?? "GET") === "GET") return ok({ folder: "Finance", permissions: [{ principal: "role:bot_runner", access: "run" }] });
    if (route === "repo/production-requests") return ok({ approval_on: true, requests: url.includes("status=pending") ? [
      { id: "q1", path: "HR/Onboard.flow.json", version: 2, requested_by: "vic", requested: "2026-10-31T07:00:00Z", comment: "New laptop step", status: "pending", can_decide: true },
      { id: "q2", path: "HR/Own.flow.json", version: 4, requested_by: "vic", requested: "2026-10-31T07:00:00Z", comment: "", status: "pending", can_decide: false, own_version: true }] : [
      { id: "q0", path: "Finance/Invoice intake.flow.json", version: 3, requested_by: "vic", status: "approved", decided_by: "admin", decided: "2026-10-30T08:00:00Z" }] });
    if (route === "repo/versions") return ok({ versions: [{ version: 3, labels: ["UAT"], comment: "Faster", author: "admin", created: "2026-10-30T08:00:00Z" },
      { version: 2, labels: [], comment: "First fix", author: "vic", created: "2026-10-20T08:00:00Z" }] });
    if (route === "repo/bot") return ok({ flow: { id: "inv-1", kind: "agent", steps: url.includes("version=2") ? [{ id: "s1", action: "ooa.excel/open", args: { path: "march.xlsx" } }] : [{ id: "s1", action: "ooa.excel/open", args: { path: "march.xlsx" } },
        { id: "s2", action: "core/if", args: { condition: { op: "gt", left: "$total", right: 1000 } }, children: [{ id: "s3", action: "core/log", args: { message: "big invoice" } }] }],
      variables: [{ name: "vendor", type: "String", direction: "input", required: true, description: "Who sent it" }, { name: "total", type: "Number", direction: "output" }] } });
    if (route === "repo/dependencies") return ok({ path: "Finance/Invoice intake.flow.json", agents: [{ bot_id: "pdf-1", path: "Shared/Read PDF.flow.json", found: true }, { bot_id: "hidden-1", path: null, found: true, hidden: true }], called_by: ["Finance/Month end.flow.json"], called_by_hidden: 2, toolkits: ["ooa.excel"] });
    if (route === "repo/production") return ok({ production_request: { id: "q2" } });
    if (route === "runs" && init.method === "POST") return body?.run_as_users ? ok({ started: 1, runs: [{ run_as: "admin", run_id: "r10" }] }) : ok({ run_id: "r9", version: 3 });
    if (route === "me/profile" && (init.method ?? "GET") === "GET") return ok({ username: "admin", display_name: "Asha Admin", email: "asha@example.com", roles: ["admin"], permissions: ["users.manage", "runs.view"],
      teams: [{ name: "Finance", lead: true }], license_seats: ["developer"], mfa_enabled: false, sign_in: "password", last_login: "2026-11-13T08:00:00Z", last_sign_in_from: "10.0.0.5" });
    if (route === "me/sessions") return ok({ sessions: [{ id: "a1", created: "2026-11-13T08:00:00Z", expires: "2026-11-13T20:00:00Z", from: "10.0.0.5", current: true },
      { id: "b2", created: "2026-11-12T08:00:00Z", expires: "2026-11-13T18:00:00Z", from: "10.0.0.9", current: false }] });
    if (route === "me/sessions/end-others") return ok({ ended: 1 });
    if (route === "me/profile" && init.method === "PUT") return ok({ username: "admin", display_name: "Asha Rao", first_name: "Asha", last_name: "Rao", email: body.email, roles: ["admin"], permissions: [], teams: [], license_seats: [], mfa_enabled: false, sign_in: "password" });
    if (route === "me/runner-choices") return ok({ runners: [{ id: "d1", name: "PC-1", computer: "pc-1" }, { id: "d2", name: "SHARED-1", computer: "shared-1" }] });
    if (route === "me/default-runner") return ok({ default_runner: body.device_id, can_choose: true, can_connect: true, credentials_set: false, runners: [{ id: body.device_id, name: "SHARED-1", status: "online", shared: true, default: true }] });
    if (route === "me/connect-key") return ok({ key: "ooareg_mine", expires_in_hours: 1 });
    if (route === "runner-package/info") return ok({ available: true, from: "this installation" });
    if (route === "me/device-credentials") return ok({ ok: true });
    if (route.startsWith("me/devices/") && route.endsWith("/check-login")) return ok({ asked: true });
    if (route === "me/devices") return ok({ can_choose: true, can_connect: true, credentials_set: calls.some((c) => c.route === "me/device-credentials"), default_runner: "d1", hint: "Your last run stopped because PC-1 stopped reporting.", runners: [{ id: "d1", name: "PC-1", computer: "pc-1", platform: "Windows 11", version: "0.2.0", last_seen: "2026-11-13T08:00:00Z", status: "offline", shared: false, default: true }] });
    if (route === "apikeys" && (init.method ?? "GET") === "GET") return ok({ keys: [{ id: "k1", name: "ERP sync", created: "2026-11-01T08:00:00Z", expires: null, last_used: null }] });
    if (route === "apikeys" && init.method === "POST") return ok({ name: body.name, key: "ooa_k_shown_once" });
    if (route.startsWith("apikeys/") && init.method === "DELETE") return ok({});
    if (/^repo\/(permissions|recover|delete|move|copy|labels|undo-checkout|folders|folders\/rename)$/.test(route) || /^repo\/production-requests\/q\d\/\w+$/.test(route)) return ok({ ok: true, path: "Finance", agents: 0 });
    if (route === "devices" && init.method === "PATCH") return ok({ updated: (body.ids as string[]).length, changes: 1 });
    if (route === "devices") return ok(runnersPage(url, [
      { id: "d1", name: "Runner A", hostname: "PC-A", os: "Windows 11", enabled: true, status: "online", device_type: "single_user", lifespan: "persistent", log_level: "info",
        default_users: ["admin"], running: 1, agent_version: "1.4.0", up_to_date: true, last_seen: new Date().toISOString(), registered: "2026-10-01T08:00:00Z", registered_by: "admin",
        cpu_pct: 93, mem_pct: 40, cpu_limit: 80, mem_limit: 0, over_limit: "CPU use 93% is above its limit of 80%" },
      { id: "d2", name: "Runner B", hostname: "VDI-7", os: "Windows Server 2022", enabled: true, status: "offline", device_type: "multi_user", lifespan: "temporary", log_level: "debug",
        default_users: [], running: 0, agent_version: "1.3.0", up_to_date: false, registered: "2026-10-02T08:00:00Z" }]));
    if (/^devices\/d\d$/.test(route)) return ok({ ok: true });
    if (route === "devices/enabled") return ok({ changed: (body.ids as string[]).length, results: (body.ids as string[]).map((id) => ({ id, ok: true })) });
    if (route === "devices/maintenance") return ok({ updated: (body.ids as string[]).length, runs_stopped: body.mode === "stop" ? 1 : 0 });
    if (/^devices\/d\d\/logs$/.test(route) && init.method === "POST") { logsAsked = true; return ok({ requested: true }); }
    if (/^devices\/d\d\/(logs|screen)$/.test(route)) return ok(logsAsked && route.endsWith("logs") ? { taken: "2026-10-30T09:00:00Z", requested_by: "admin", content: "== Runner log ==\nstarted" } : {});
    if (route === "pools" && init.method === "POST") return ok({ id: "p2" });
    if (route === "users" && init.method === "POST") return ok({ username: body.username, temporary_password: "Temp-9x7" });
    if (route === "users") return ok({ users: [
      { id: "u1", username: "admin", display_name: "Asha Admin", role: "admin", roles: ["admin"], enabled: true, mfa_enabled: true, last_login: new Date().toISOString(), email: "asha@example.com" },
      { id: "u2", username: "vic", display_name: "Vic Viewer", first_name: "Vic", last_name: "Rao", role: "viewer", roles: ["viewer", "bot_runner"], enabled: true,
        locked_until: new Date(Date.now() + 600_000).toISOString(), mfa_enabled: true },
      { id: "u3", username: "old", display_name: "Old Hand", role: "bot_runner", roles: ["bot_runner"], enabled: false }] });
    if (route === "users/u2" && (init.method ?? "GET") === "GET") return ok({ id: "u2", username: "vic", display_name: "Vic Viewer", first_name: "Vic", last_name: "Rao", role: "viewer",
      enabled: true, locked_until: new Date(Date.now() + 600_000).toISOString(), further_roles: ["bot_runner"], teams: [{ name: "finance", team_role: "member" }], default_device: null });
    if (/^users\/u\d$/.test(route)) return ok({ ok: true });
    if (/^users\/u\d\/reset-password$/.test(route)) return ok({ temporary_password: "Reset-4k2" });
    if (/^users\/u\d\/(unlock|reset-mfa|default-device)$/.test(route)) return ok({ ok: true });
    if (route === "devices/runasusers") return ok({ users: [{ username: "admin", device_id: "d1", device_name: "Runner A" }] });
    if (/^roles\/[a-z_]+$/.test(route)) return ok({ ok: true });
    if (route === "license" && (init.method ?? "GET") === "GET") return ok({ license: { state: "active", customer: "Acme", edition: "Enterprise", id: "LIC-1", issued: "2026-01-01", expires: "2027-01-01",
      days_left: 62, install_id: "inst-9", seats: { developer: { total: 5, used: 4 }, citizen_developer: { total: 0, used: 0 }, attended_runner: { total: 10, used: 2 }, unattended_runner: { total: 2, used: 1 } } } });
    if (route === "license" && init.method === "POST") return ok({ ok: true });
    if (route === "license/assignments" && init.method === "PUT") return ok({ ok: true });
    if (route === "license/allocation") return ok({ people: [{ username: "admin", name: "Asha Admin", state: "enabled", seats: ["developer"] }, { username: "vic", name: "vic", state: "enabled", seats: [] }], total: 2, all: 2 });
    if (route === "license/assignments") return ok({ assignments: [{ principal_type: "user", principal: "admin", license_type: "developer" }, { principal_type: "device", principal: "d1", license_type: "unattended_runner" }] });
    if (route === "license/usage") return ok({ seats: { developer: { label: "Developer", total: 5, used: 4, idle: 1 }, unattended_runner: { label: "Unattended Runner", total: 2, used: 1, idle: 0 } },
      holders: [{ name: "Old Hand", principal: "old", license_type: "developer", assigned: "2026-05-01T00:00:00Z", last_active: null, runs_30_days: 0, idle: true },
        { name: "Asha Admin", principal: "admin", license_type: "developer", assigned: "2026-05-01T00:00:00Z", last_active: "2026-10-31T00:00:00Z", runs_30_days: 9, idle: false }],
      trend: [{ snap_day: "2026-10-30", license_type: "developer", used: 4, total: 5 }] });
    if (route === "connections" && (init.method ?? "GET") === "GET") return ok({ connections: [{ name: "company-gpt", provider: "azure_openai", model: "gpt-x", key_ref: "ai/azure/key", allowed_roles: ["bot_creator"],
      monthly_tokens: 1000000, tokens_this_month: 900000, pii_analyzer_url: "https://presidio.internal", content_check: "moderation" }] });
    if (route === "connections/test") return ok({ ok: true, ms: 120, answer: "pong" });
    if (/^connections\//.test(route)) return ok({ ok: true });
    if (route === "skills") return ok({ skills: [{ name: "summarise", owner: "admin", shared: true, version: 2, description: "Short summary" }] });
    if (route === "skills/summarise" && (init.method ?? "GET") === "GET") return ok({ name: "summarise", owner: "admin", shared: true, version: 2, may_change: true,
      definition: { prompt: "Summarise ${text}", output: "text", temperature: 0.2, inputs: [{ name: "text" }] }, versions: [{ version: 2, updated_by: "admin", comment: "shorter" }, { version: 1 }] });
    if (route === "skills/summarise") return ok({ name: "summarise", version: 3 });
    // monitor review AG4/AG6: masked is {kind: count} as the server writes it; the calls list is its own paged route
    if (route === "governance" || route === "governance/calls") {
      const call = { id: "ai_0000000000000001", ts: "2026-10-31T08:00:00Z", bot_path: "Finance/Invoice intake.flow.json", requested_by: "admin", purpose: "summarise", provider: "azure_openai", model: "gpt-x",
        input_tokens: 80, output_tokens: 40, masked: { PERSON: 1 }, prompt_sha256: "abcdef1234567890", outcome: "success", run_id: "r1" };
      if (route === "governance/calls") return ok({ calls: [call], total: 1 });
      return ok({ totals: { calls: 12, input_tokens: 1000, output_tokens: 500, masked_calls: 3, tool_calls: 1, avg_latency_ms: 800, failed: 0, blocked: 0, error_rate: 0 },
        by_model: [{ provider: "azure_openai", model: "gpt-x", calls: 12, input_tokens: 1000, output_tokens: 500 }], by_agent: [{ bot_path: "Finance/Invoice intake.flow.json", calls: 12, tokens: 1500, input_tokens: 1000, output_tokens: 500 }],
        by_user: [], guardrails: { blocked_calls: 0, blocked_by_code: {}, masked_calls: 3, masked_by_kind: { PERSON: 3 }, steps_stopped: 0 },
        logging: { full: false, content_days: 30, calls_days: 0, may_see_content: true }, all_folders: true, recent: [call], calls_total: 1 });
    }
    if (route === "toolkits") return ok({ toolkits: [
      { id: "core", name: "Core", version: "1.0.0", actions: 40, enabled: true, used_by: 9 },
      { id: "excel", name: "Excel", version: "2.1.0", versions: ["2.1.0", "1.4.0"], actions: 30, enabled: true, used_by: 3, publisher: "ONEOFFICEAUTOMATION" },
      { id: "acme.sap", name: "Acme SAP", version: "0.3.0", actions: 5, enabled: false, used_by: 0, custom: true, publisher: "acme" }] });
    if (route === "toolkits/excel/versions") return ok({ installed: "2.1.0", agents: [{ path: "Finance/Invoice intake.flow.json", version: 3, required: "^1.0.0", satisfied: false }] });
    if (route === "toolkits/excel/update-agents") return ok({ results: [{ path: "Finance/Invoice intake.flow.json", status: "updated", version: 4 }] });
    if (route === "toolkits/store") return ok({ store: "https://store.oneofficeautomation.com", toolkits: [
      { id: "acme.excel", name: "Acme Excel", publisher: "acme", version: "1.2.0", publisher_key: "MCowBQYDK2VwAyEA", fingerprint: "ab12 cd34 ef56 7890", trusted: "yes", compatible: true, page: "https://store.oneofficeautomation.com/items/acme-excel", installed: ["1.0.0"] },
      { id: "beta.pdf", name: "Beta PDF", publisher: "beta", version: "2.0.0", publisher_key: "MCowBQYDK2VwAyEB", fingerprint: "1111 2222 3333 4444", trusted: "no", min_product: "0.1.0", compatible: true, page: "https://store.oneofficeautomation.com/items/beta-pdf", installed: [] },
      { id: "gamma.ocr", name: "Gamma OCR", publisher: "gamma", version: "3.0.0", publisher_key: "MCowBQYDK2VwAyEC", fingerprint: "9999 8888 7777 6666", trusted: "other_key", min_product: "99.0.0", compatible: false, installed: [] }] });
    if (route === "toolkits/publishers" && (init.method ?? "GET") === "GET") return ok({ publishers: [{ publisher: "acme", public_key: "MCowBQYDK2VwAyEA", added_by: "admin" }] });
    if (/^toolkits\/[\w.]+$/.test(route)) return ok({ ok: true });
    if (route === "mail-accounts/detect") return ok(String(url).includes("acme-trading") ? { domain: "acme-trading.com", provider: "gmail", how: "mx", mx: "aspmx.l.google.com" } : { domain: "x.example", provider: null, how: "none" });
    if (route === "mail-accounts" && init.method === "POST") return ok({ ...MAIL_ACCOUNT, id: "mail_2", name: body.name, provider: body.provider, provider_name: "Gmail, Google Workspace", address: body.address, status: "new", sign_in: "app_password", secret_ref: body.secret_ref });
    if (route === "mail-accounts") return ok({ accounts: [MAIL_ACCOUNT], providers: MAIL_PROVIDERS });
    if (route === "mail-accounts/mail_1/test") return ok({ ok: true, status: "working", message: "Reached the Inbox of invoices@contoso.com." });
    if (route === "mail-accounts/mail_1/rules") return ok({ rule_mode: "first", can_order: true, rules: [
      { id: "mrule_1", account_id: "mail_1", position: 1, name: "Supplier invoices", enabled: true, conditions: { match: "all", when: [], except: [] }, says: "from @acme.com · has a PDF file",
        target_kind: "process", target: "ap", target_name: "ap", read_what: "attachments", after_read: "none", owner: "admin", matched: 18 },
      { id: "mrule_2", account_id: "mail_1", position: 2, name: "Credit notes", enabled: true, conditions: { match: "all", when: [], except: [] }, says: "subject has credit note",
        target_kind: "trigger", target: "trg_1", target_name: "Tell AP lead", read_what: "attachments", after_read: "read", owner: "admin", matched: 3 }] });
    if (route === "mail-accounts/mail_1/rules/order") return ok({ ok: true });
    if (route === "mail-accounts/mail_1/rules/try") return ok({ looked_at: 120, says: "subject has statement", taken_by_earlier: 0, matched: [{ subject: "Your statement for October", from: "bank@hdfc.example", date: "2026-11-15" }], not_matched: [] });
    if (route === "mail-accounts/mail_1/unmatched") return ok({ emails: [{ id: "mun_1", received: "2026-11-15T11:00:00Z", sender: "sales@hooli.com", subject: "Quotation Q-2041" }] });
    if (route === "mail-accounts/mail_1/read") return ok({ read: 2, delivered: 1, unmatched: 1 });
    if (/^mail-unmatched\//.test(route)) return ok({ ok: true });
    if (route === "saved-connections") return ok({ connections: [{ name: "SNOW prod", package: "servicenow", description: "Incidents", values: { instance_url: "https://acme.service-now.com" },
      credentials: { password: "snow/api/password" }, updated: "2026-10-30T08:00:00Z", updated_by: "admin" }] });
    if (route === "connection-kinds") return ok({ kinds: [{ package: "servicenow", name: "ServiceNow", inputs: [{ name: "instance_url" }, { name: "username" }, { name: "password", credential: true }] },
      { package: "salesforce", name: "Salesforce", inputs: [{ name: "domain" }, { name: "token", credential: true }] }] });
    if (/^saved-connections\//.test(route)) return ok({ ok: true });
    if (route === "globals") return ok({ globals: [
      { name: "reports_folder", value: "D:/Reports", changeable: true, my_value: "C:/Mine", updated: "2026-10-30T08:00:00Z", updated_by: "admin" },
      { name: "max_amount", value: 1000, changeable: false, updated: "2026-10-30T08:00:00Z", updated_by: "admin" }] });
    if (/^globals\/\w+(\/mine)?$/.test(route)) return ok({ ok: true });
    if (route === "workflows/runs") return ok(workflowRunsPage(url, [
      { id: "w1", path: "Finance/Purchase approval.process.json", version: 2, status: "waiting", stage: "approve", stage_name: "Manager approval", reference: "PO-42", started_by: "vic", created: "2026-10-31T08:00:00Z", updated: "2026-10-31T08:01:00Z",
        waiting_on: "role:admin", waiting_kind: "person", due: "2026-10-31T09:00:00Z", late: true },
      { id: "w2", path: "Finance/Purchase approval.process.json", version: 2, status: "completed", stage: "Pay", reference: "PO-41", started_by: "vic", created: "2026-10-30T08:00:00Z", finished: "2026-10-30T09:00:00Z" },
      { id: "w3", path: "Finance/Purchase approval.process.json", version: 2, status: "failed", stage: "Pay", reference: "PO-40", started_by: "vic", created: "2026-10-29T08:00:00Z", finished: "2026-10-29T08:30:00Z",
        error: { code: "ERP.DOWN", message: "The ERP did not answer" } }]));
    if (route === "workflows/runs/w1") return ok({ id: "w1", path: "Finance/Purchase approval.process.json", version: 2, status: "waiting", stage: "approve", stage_name: "Manager approval", reference: "PO-42",
      created: "2026-10-31T08:00:00Z", data: { amount: 1200 }, history: [{ event: "agent_finished", stage: "budget", ts: "2026-10-31T08:00:30Z" }, { event: "task_created", stage: "approve", ts: "2026-10-31T08:01:00Z" }],
      tasks: [{ id: "k1", stage: "approve", kind: "approval", title: "Approve PO-42", assignee: "role:admin", status: "open", due: "2026-10-31T09:00:00Z" }],
      waiting_on: "role:admin", waiting_kind: "person", due: "2026-10-31T09:00:00Z", late: true,
      steps: [{ id: "budget", name: "Check budget", type: "bot" }, { id: "approve", name: "Manager approval", type: "approval" }, { id: "pay", name: "Pay", type: "bot" }], children: [], may_stop: true, may_cancel: true });
    if (/^workflows\/runs\/w1\/(cancel|remind|reassign|skip)$/.test(route)) return ok({ ok: true, tasks: 1 });
    if (route === "workflows/form") return ok({ form: { fields: [{ id: "amount", type: "number", label: "Amount", required: true }] } });
    if (route === "workflows/start") return ok({ id: "w1", reference: body.reference });
    if (route === "queues") return ok({ queues: [{ id: "q1", name: "Vendor invoices", bot_path: "Finance/Invoice intake.flow.json", pool_id: "p1", max_attempts: 2, sla_minutes: 240,
      processing: false, counts: { new: 3, retry: 1, in_progress: 0, success: 10, failed: 2, review: 1 }, overdue: 1 }] });
    if (route === "queues/q1") return ok({ id: "q1", name: "Vendor invoices", bot_path: "Finance/Invoice intake.flow.json", pool_id: "p1", max_attempts: 2, sla_minutes: 240, processing: false,
      counts: { new: 3, retry: 1, success: 10, failed: 2, review: 1 }, overdue: 1, members: [], model: null });
    if (route === "queues/q1/items") return ok({ total: 2, items: [
      { id: "i1", reference: "INV-1", status: "failed", attempts: 2, priority: 0, created: "2026-10-31T08:00:00Z", data: JSON.stringify({ vendor: "Acme" }), error: JSON.stringify({ code: "PDF.UNREADABLE" }),
        tags: ["north"], error_kind: "business" },
      { id: "i2", reference: "INV-2", status: "review", attempts: 1, priority: 0, created: "2026-10-31T08:05:00Z", data: "{}",
        result: JSON.stringify({ validation: { fields: { total: "120" }, confidence: { total: 0.4 }, min_confidence: 0.8 } }) }] });
    if (route === "queues/q1/items/unlock") return ok({ unlocked: 1 });
    if (route === "queues/q1/items/purge") return ok({ deleted: 4 });
    if (route === "queues/q1/items/copy" || route === "queues/q1/items/move") return ok({ count: 1, skipped: 0 });
    if (/^queues\/q1\/(start|stop|items\/(retry|defer|delete|tag)|items\/i\d\/validate)$/.test(route)) return ok({ ok: true, changed: ["total"] });
    if (route === "triggers/ms-signin" && init.method === "POST") return ok({ id: "ms" + "1".repeat(24), userCode: "TRIG-0001", verificationUri: "https://microsoft.com/devicelogin", expiresIn: 900, interval: 1 });
    if (route === "triggers/ms-signin") return ok({ ready: true });
    if (route.startsWith("triggers/ms-signin/")) return ok({ status: "signed_in", account: "ap@contoso.com" });
    if (route === "triggers" && init.method === "POST") return ok(body.kind === "webhook" ? { id: "t9", url: "/api/hooks/t9", secret: "whsec-1" } : { id: "t8" });
    if (route === "triggers") return ok({ triggers: [
      { id: "g1", name: "New invoices", kind: "file", bot_path: "Finance/Invoice intake.flow.json", device_id: "d1", enabled: true, evaluated_on: "runner", folder: "C:\\In", pattern: "*.pdf", fire_count: 3, last_fired: "2026-10-31T08:00:00Z", created_by: "admin" },
      { id: "g2", name: "Support mail", kind: "email", bot_path: "HR/Onboard.flow.json", device_id: "d1", enabled: true, evaluated_on: "server", status: "error", last_error: "Sign-in failed",
        config: { host: "imap.example.com", username: "support", mail_folder: "INBOX", interval_seconds: 60 }, created_by: "admin" }] });
    if (/^triggers\/g\d\/poll$/.test(route)) return ok({ fired: 2 });
    if (/^triggers\/g\d(\/(pause|resume))?$/.test(route)) return ok({ ok: true });
    if (route === "schedules" && init.method === "POST") return ok({ id: "s9", next_run: "2026-11-01T08:30:00Z" });
    if (route === "schedules") return ok({ schedules: [
      { id: "s1", name: "Nightly invoices", bot_path: "Finance/Invoice intake.flow.json", device_id: "d1", kind: "daily", at_time: "02:00", time_zone: "Asia/Kolkata", enabled: true,
        next_run: "2026-11-01T20:30:00Z", last_run: "2026-10-31T20:30:00Z", created_by: "admin", holiday_calendar: "India 2026", last_run_id: "r7", last_status: "failed" },
      { id: "s2", name: "Hourly onboarding", bot_path: "HR/Onboard.flow.json", pool_id: "p1", kind: "every", every_minutes: 60, time_zone: "UTC", enabled: false, created_by: "vic" },
      { id: "s3", name: "Month end", bot_path: "Finance/Invoice intake.flow.json", device_id: "d1", kind: "monthly", rule: "days=15,last;every=3;start=2026-11", at_time: "18:00", time_zone: "UTC", enabled: true, created_by: "admin" },
      { id: "s4", name: "Weekday mornings", bot_path: "Finance/Invoice intake.flow.json", device_id: "d1", kind: "cron", rule: "0 9 * * MON-FRI", time_zone: "UTC", enabled: true, created_by: "admin" }] });
    if (route === "schedules/bulk") return ok({ changed: (body.ids as string[]).length });
    if (route === "schedules/preview") return body.kind === "cron" && body.rule === "61 * * * *"
      ? new Response(JSON.stringify({ error: { code: "CR.BAD_SCHEDULE", message: "The minute 61 is not between 0 and 59 (in '61')" } }), { status: 400 })
      : ok({ kind: body.kind, time_zone: body.time_zone, rule: body.rule, next_runs: [
        { time: "2026-12-07T09:00:00Z", local: "2026-12-07T09:00Z", holiday: false }, { time: "2027-01-04T09:00:00Z", local: "2027-01-04T09:00Z", holiday: true }] });
    if (/^schedules\/s\d(\/run)?$/.test(route)) return ok(route.endsWith("/run") ? { run_id: "r9" } : { ok: true });
    if (route === "calendars") return ok({ calendars: [{ name: "India 2026", dates: ["2026-08-15", "2026-12-25"] }] });
    if (route === "tasks") return ok({ tasks: url.includes("status=completed") ? [
      { id: "k9", title: "Old approval", kind: "approval", status: "completed", assignee: "role:admin", outcome: "approved", completed_by: "admin", completed: "2026-10-30T10:00:00Z" }] : [
      { id: "k1", title: "Approve invoice 42", kind: "approval", status: "open", assignee: "role:admin", due: "2026-10-01T00:00:00Z", overdue: true, can_act: true, data: { amount: 1200, vendor: "Acme" },
        workflow: "Invoice approval", reference: "INV-42" },
      { id: "k2", title: "Vendor details", kind: "form", status: "open", assignee: "user:admin", can_act: true,
        form: { fields: [{ id: "iban", type: "text", label: "IBAN", required: true }, { id: "urgent", type: "checkbox", label: "Urgent" }], submitLabel: "Send" } }] });
    if (/^tasks\/k\d\/(claim|release|complete)$/.test(route)) return ok({ ok: true });
    if (route === "settings" && init.method === "PUT") return ok({ ok: true });
    if (route === "settings") return ok({ ldap_urls: "ldaps://dc1.example.com:636", announcement: "", session_hours: 8, mfa_required: 0, runner_auto_update: 0, switched_off_roles: "", syslog_target: "", mail_smtp_port: 587, public_url: "",
      run_retention_days: 90, run_log_retention_days: 30,
      // AI assistants (S2): the MCP settings, and One Chat's module settings for One Chat and Studio's assistant
      mcp_agents: "", mcp_runner: "", mcp_timeout_seconds: 120, mcp_documents: 1, mcp_oauth_audience: "", mcp_oauth_scope: "",
      chat_mode: "deterministic", chat_mode_by_role: "", chat_connection: "", chat_runner: "", chat_approvers: "role:admin", chat_models: "", chat_temperature: "0.2",
      chat_max_tokens: 2048, chat_language: "", chat_instructions: "", chat_skills: "", chat_own_instructions: 1, studio_connection: "", studio_models: "",
      studio_temperature: "0", studio_max_tokens: 4000, studio_language: "", studio_instructions: "", studio_skills: "", studio_own_instructions: 1,
      chat_tool_read: "always", chat_tool_agents: "always", chat_tool_admin_read: "never", chat_tool_admin_change: "never", chat_tool_admin_high: "never",
      chat_memory: "chat", chat_keep_hours: 8, chat_ktokens_per_person: 0, chat_timeout_seconds: 90, chat_mask_pii: 1, studio_ktokens_per_person: 0,
      studio_timeout_seconds: 300, studio_mask_pii: 0, mcp_runs_per_hour: 0,
      // S5: One Chat's engine
      chat_engine: "builtin", onechat_url: "", onechat_token_ref: "" });
    if (route.startsWith("onechat/version")) return ok({ contract: "v1", tested: "1.0.0", minimum: "1.0.0", version: null, status: "not_set_up", compatible: false,
      message: "The OneChat service has no token yet: set Service token (a vault reference), or OOA_ONECHAT_TOKEN.", engine: "builtin", url: "http://127.0.0.1:8086" });
    if (route === "assistants/options") return ok({ connections: [{ name: "company", provider: "anthropic", model: "claude" }, { name: "llama", provider: "openai_compatible", model: "llama3.1" }],
      skills: [{ name: "tone", description: "How to word answers" }], languages: { en: "English", de: "German" } });
    if (route.startsWith("assistants/me")) {
      const area = (m: string) => ({ mine: { model: m, language: "", instructions: init.method === "PUT" ? body.instructions : "" }, default_model: "company", models: ["llama"],
        language_fixed: "", own_instructions: true, company_instructions: "Always name the run id." });
      const notes = route === "assistants/me/memory/mem_1" ? [] : [{ id: "mem_1", note: "my vendor is Acme", created: "2026-11-20T09:00:00Z" }];
      return ok({ assistants: { chat: area(init.method === "PUT" ? body.model : ""), studio: area("") }, languages: { en: "English", de: "German" },
        memory: { mode: "across", notes } });
    }
    if (route === "settings/mail-test") return ok({ to: body.to });
    if (route === "settings/scim-tokens" && init.method === "POST") return ok({ id: "scim2", name: body.name, token: "scim_secret123" });
    if (route === "settings/scim-tokens") return ok({ tokens: [{ id: "scim1", name: "Entra ID", created: "2026-10-30T08:00:00Z", created_by: "admin", last_used: null }] });
    if (route === "settings/ldap-test") return ok({ ok: true, server: "ldaps://dc1.example.com:636", found: true, username: body.username, display_name: "Alice Ames",
      groups: ["Finance Automation"], role: "bot_runner" });
    if (route === "audit") {
      const q = new URLSearchParams(url.split("?")[1]);
      calls.push({ method: "GET", route: "audit?" + q.toString() });
      const all = [
        { seq: 12, ts: "2026-10-31T09:00:00Z", actor: "admin", action: "user.create", object_type: "user", object_id: "ravi", details: JSON.stringify({ role: "bot_creator" }), result: "ok", ip: "10.0.0.5" },
        { seq: 11, ts: "2026-10-31T08:00:00Z", actor: "vic", action: "auth.login", object_type: "user", object_id: "vic", details: null, result: "failed", ip: "10.0.0.9" }];
      const list = all.filter((a) => (!q.get("result") || q.get("result")!.split(",").includes(a.result)) && (!q.get("object_id") || a.object_id === q.get("object_id")));
      return ok({ records: list, total: list.length });
    }
    if (route === "audit/verify") return ok({ valid: true, records: 12 });
    if (route === "audit/export") return new Response("seq,actor\n12,admin\n", { status: 200 });
    if (route === "lockers" && (init.method ?? "GET") === "GET") return ok({ lockers: [
      { name: "finance", description: "Bank and ERP", owners: "admin", consumers: "role:bot_runner", managers: [], participants: ["team:finance"], my_role: "owner", can_manage: true,
        external: null, credentials: [{ name: "erp", attribute: "username", updated: "2026-10-30T08:00:00Z", updated_by: "admin" }, { name: "erp", attribute: "password", updated: "2026-10-30T08:00:00Z", updated_by: "admin" }],
        credential_info: [{ name: "erp", owner: "admin", user_attributes: [], my_values: [], expires: "2026-01-01", days_left: -307, expired: true, expiring_soon: false }, { name: "bank", owner: "admin", user_attributes: ["pin"], my_values: [] }] }] });
    if (route === "vault/requests") return ok({ requests: [{ locker: "finance", name: "bank", attribute: "pin", description: "Your bank PIN" }] });
    if (route === "vault/credential" && (init.method ?? "GET") === "GET") return ok({ locker: "finance", name: "erp", owner: "admin", description: "", can_change: true, my_values: [],
      attributes: [{ attribute: "password", user_provided: false, masked: true }, { attribute: "username", user_provided: false, masked: true }] });
    if (route === "vault/credential" || route === "vault/my-value" || /^lockers\//.test(route)) return ok({ ok: true });
    if (route === "teams" && init.method === "POST") return ok({ id: "t2", name: body.name });
    if (route === "teams") return ok({ teams: [
      { id: "t1", name: "finance", description: "Finance people", members: [{ username: "vic", team_role: "lead" }, { username: "old", team_role: "member" }], used_in: ["agent folder Finance", "vault folder Bank"] },
      { id: "t2", name: "ops", description: "", members: [], used_in: [] }] });
    if (/^teams\/t\d(\/members)?$/.test(route)) return ok({ ok: true });
    if (route === "roles") return ok({ permissions: ["repo.view", "repo.checkin", "runs.view", "runs.start", "users.manage", "audit.view"], roles: [
      { name: "admin", builtin: true, permissions: ["repo.view", "repo.checkin", "runs.view", "runs.start", "users.manage", "audit.view"], members: ["admin"], users: 1 },
      { name: "bot_creator", builtin: true, permissions: ["repo.view", "repo.checkin", "runs.view", "runs.start"], members: [], users: 0 },
      { name: "bot_runner", builtin: true, permissions: ["repo.view", "runs.view", "runs.start"], members: ["vic", "old"], users: 2 },
      { name: "viewer", builtin: true, permissions: ["repo.view", "runs.view"], members: ["vic"], users: 1, switched_off: false },
      { name: "auditor", builtin: false, description: "Reads the audit trail", permissions: ["audit.view", "runs.view"], members: [], users: 0, created_by: "admin" }] });
    if (route === "apitasks" && init.method === "POST") return ok({ id: "a2", url: "/api/apitasks/a2/run", token: "tok-new" });
    if (route === "apitasks") return ok({ tasks: [{ id: "a1", name: "Invoice lookup", bot_path: "Finance/Invoice intake.flow.json", pool_id: "p1", timeout_seconds: 60, enabled: true,
      calls: 7, last_used: "2026-10-31T08:00:00Z", url: "/api/apitasks/a1/run", created_by: "admin", created: "2026-10-01T08:00:00Z" }] });
    if (route === "apitasks/a1/token") return ok({ token: "tok-again" });
    if (/^apitasks\/a\d$/.test(route)) return ok({ ok: true });
    if (route === "templates") return ok({ can_share: true, can_arrange: true, categories: ["Finance", "IT"], problem: null, templates: [
      { id: "inv", source: "vendor", name: "Invoice intake", description: "Reads invoices into the ERP", category: "Finance", folder: "Finance", publisher: "ONEOFFICEAUTOMATION", agents: ["Invoice intake.flow.json", "Read PDF.flow.json"],
        installed: true, installed_in: [{ folder: "Finance", version: "1.0.0", paths: ["Finance/Invoice intake.flow.json", "Finance/Read PDF.flow.json"] }] },
      { id: "pw", source: "region", name: "Password reset", description: "Resets a user's password", category: "IT", folder: "IT", publisher: "Contoso", agents: ["Password reset.flow.json"] }] });
    if (route === "templates/folders") return ok({});
    if (route === "templates/install") return ok({ ok: true, folder: body.folder, results: [{ path: body.folder + "/Invoice intake.flow.json", status: "installed" }] });
    if (route === "templates/share") return ok({ ok: true });
    if (route === "templates/update") return ok({ ok: true, folder: "Finance", version: "1.1.0", results: [{ path: "Finance/Invoice intake.flow.json", status: "updated" }] });
    if (route === "pools") return ok({ pools: [{ id: "p1", name: "Finance pool", description: "Month end", devices: ["d1"], created_by: "admin" }] });
    if (route === "runs") {
      const q = new URLSearchParams(url.split("?")[1]);
      calls.push({ method: "GET", route: "runs?" + q.toString() });
      const list = runs.filter((r) => (["active", "progress"].includes(q.get("filter") ?? "") ? ["queued", "running"] : ["success", "failed", "stopped"]).includes(r.status)
        && (!q.get("status") || q.get("status")!.split(",").includes(r.status)));
      return ok({ runs: list.slice(0, Number(q.get("limit") ?? 100)), total: list.length });
    }
    if (route === "catalog") return ok({ actions: { "ooa.excel/open": "Open workbook" } });
    if (route === "runs/r3/ai-calls") return ok({ calls: [{ ts: "2026-10-30T07:00:12Z", purpose: "Read the invoice", model: "gpt-4o-mini", connection: "OpenAI", input_tokens: 120, output_tokens: 8, latency_ms: 900 }] });
    if (route === "runs/r3/rerun") return ok({ run_id: "r9", version: 3 });
    const m = /^runs\/([^/]+)(?:\/(\w+))?$/.exec(route);
    if (m && !m[2]) return ok({ ...(runs.find((r) => r.id === m[1]) ?? { id: m[1], bot_path: "Finance/Invoice intake.flow.json", version: 3, device_id: "d1", device_name: "Runner A",
      status: "queued", requested_by: "admin", source: "rerun", created: "2026-10-31T09:00:00Z" }),
      inputs: JSON.stringify({ file: "march.xlsx" }), events: m[1] !== "r3" ? [] : [
      { seq: 1, type: "step.started", stepId: "s1", ts: 100, data: { action: "ooa.excel/open" } },
      { seq: 2, type: "variable.set", ts: 100.5, data: { name: "rows", value: "0" } },
      { seq: 3, type: "step.failed", stepId: "s1", ts: 101.25, data: { action: "ooa.excel/open", code: "EXCEL.NOT_FOUND", message: "No such file" } }] });
    if (m && m[2]) return ok({ ok: true });
    return no(404, "CR.NOT_FOUND", "Unknown API route " + route);
  }) as unknown as typeof fetch;
  return { api: new CrApi("/api/", f), calls, endSession: () => { user = null; } };
}

/**
 * Opens a page as a person does (option B): the menu entry of its group, then its tab when it is not the group's first
 * page; a page in no group is an entry of its own.
 */
/** Chooses someone in a people, teams and roles picker: types to search, then clicks the choice. */
async function pickWho(scope: HTMLElement, label: string | RegExp, text: string, choice: string) {
  const box = within(scope).getByLabelText(label);
  fireEvent.focus(box);
  fireEvent.change(box, { target: { value: text } });
  fireEvent.mouseDown(await within(scope).findByRole("option", { name: choice }));
}

async function go(name: string) {
  const nav = await screen.findByRole("navigation", { name: "One CommandCenter" });
  const page = MENU_SECTIONS.flatMap((s) => s.pages).find((p) => p.label === name);
  const group = page && groupOf(page.id);
  // round 2 item 2 (M1): one section open at a time, so open the entry's section first when it is folded
  const sec = MENU_SECTIONS.find((x) => group ? x.id === group.section : x.pages.some((p) => p.label === name));
  if (sec && !within(nav).queryByRole("button", { name: group ? group.label : name })) {
    const head = within(nav).queryByRole("button", { name: sec.label });
    if (head && head.getAttribute("aria-expanded") === "false") fireEvent.click(head);
  }
  if (!group) { fireEvent.click(within(nav).getByRole("button", { name })); return; }
  fireEvent.click(within(nav).getByRole("button", { name: group.label }));
  const tabs = screen.queryByRole("navigation", { name: group.label });
  const tab = tabs && within(tabs).queryByRole("button", { name });
  if (tab && tab.getAttribute("aria-current") !== "page") fireEvent.click(tab);
}

/** Run review R22: the runners list as the server answers it: searched in a field, filtered by state and pool, sorted, with the count per state. */
function runnersPage(url: string, all: Record<string, unknown>[]) {
  const p = new URLSearchParams(url.split("?")[1] ?? "");
  const state = (d: Record<string, unknown>) => d.status === "disabled" ? "disabled" : d.maintenance ? "maintenance" : d.status === "offline" ? "offline" : d.over_limit ? "busy" : "online";
  const counts: Record<string, number> = {};
  for (const d of all) counts[state(d)] = (counts[state(d)] ?? 0) + 1;
  const st = (p.get("status") ?? "").split(",").filter(Boolean), pools = (p.get("pool") ?? "").split(",").filter(Boolean);
  const q = (p.get("q") ?? "").toLowerCase(), field = p.get("searchIn") ?? "name";
  const poolNames: Record<string, string> = { d1: "Finance pool" };
  const hay = (d: Record<string, unknown>) => String(field === "os" ? d.os : field === "nickname" ? d.nickname ?? "" : field === "users" ? (d.default_users as string[]).join(" ")
    : field === "type" ? String(d.device_type).replace("_", " ") : field === "lifespan" ? d.lifespan : field === "pools" ? poolNames[String(d.id)] ?? "" : d.name + " " + d.hostname).toLowerCase();
  const f = all.filter((d) => (!st.length || st.includes(state(d))) && (!pools.length || (pools.includes("p1") && d.id === "d1")) && (!q || hay(d).includes(q)));
  return { devices: f, total: f.length, counts, all: all.length };
}

describe("rebuilt One CommandCenter console", () => {
  it("shows the sign-in notice to accept before signing in, and warns before the password must change", async () => {
    const { api, calls } = fakeServer({ notice: true, sso: true });
    render(<ConsoleApp api={api} />);
    const form = await screen.findByRole("form", { name: "Sign in" });
    expect(within(await within(form).findByRole("note", { name: "Sign-in notice" })).getByText("Authorised use only.")).toBeTruthy();
    expect(within(form).getByTitle("This environment").textContent).toBe("Test");   // which One CommandCenter this is
    fireEvent.change(within(form).getByLabelText("User name"), { target: { value: "admin" } });
    fireEvent.change(within(form).getByLabelText("Password"), { target: { value: "right" } });
    expect((within(form).getByRole("button", { name: "Sign in" }) as HTMLButtonElement).disabled).toBe(true);
    expect(within(form).queryByRole("link", { name: "Sign in with Contoso" })).toBeNull();   // single sign-on waits for the tick too
    fireEvent.click(within(form).getByLabelText("I have read and accept this"));
    await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Sign in" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "auth/login", body: { username: "admin", password: "right", accepted: true } }));
    cleanup();
    // a password that must change within the warning: a notice with Change it now, which can be left for later
    const { api: api2 } = fakeServer({ signedIn: { ...admin, password_expires_in_days: 3, environment: { label: "Production", colour: "red" } } as typeof admin });
    render(<ConsoleApp api={api2} />);
    expect(await screen.findByText("Your password must be changed within 3 days.")).toBeTruthy();
    expect(screen.getByTitle("This environment").className).toBe("cc-env cc-env-red");
    fireEvent.click(screen.getByRole("button", { name: "Change it now" }));
    const change = await screen.findByRole("form", { name: "Choose your password" });
    fireEvent.click(within(change).getByRole("button", { name: "Not now" }));
    expect(await screen.findByText("Your password must be changed within 3 days.")).toBeTruthy();
  });

  it("signs in with the two-step code, lands on Build > Agents (no Home since 26 Nov 2026), and Monitor > Overview > Status has Home's figures", async () => {
    const { api, calls } = fakeServer({ mfa: true });
    render(<ConsoleApp api={api} />);
    const form = await screen.findByRole("form", { name: "Sign in" });
    fireEvent.change(within(form).getByLabelText("User name"), { target: { value: "admin" } });
    fireEvent.change(within(form).getByLabelText("Password"), { target: { value: "wrong" } });
    await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Sign in" })); });
    expect(await screen.findByText("Wrong user name or password")).toBeTruthy();
    fireEvent.change(within(form).getByLabelText("Password"), { target: { value: "right" } });
    await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Sign in" })); });
    fireEvent.change(await screen.findByLabelText("Code from your authenticator app"), { target: { value: "123456" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Continue" })); });
    const here = await screen.findByRole("navigation", { name: "You are here" });
    expect(here.textContent).toBe("Build›Agents");
    await go("Status");
    expect(await screen.findByRole("heading", { name: "Overview", level: 1 })).toBeTruthy();   // the menu entry's name (27 Nov 2026, board B1)
    expect(screen.getByText("Welcome, Asha Admin. Here is what your agents have been doing.")).toBeTruthy();
    const figures = await screen.findByRole("group", { name: "Figures" });
    expect(within(figures).getByRole("list", { name: "Runs · last 24 hours" })).toBeTruthy();   // round 2 item 1: two labelled strips
    expect(within(figures).getByRole("list", { name: "Platform" })).toBeTruthy();
    expect(within(figures).getByText("93%")).toBeTruthy();
    expect(within(figures).getByText("Work items waiting").closest("a")!.getAttribute("href")).toBe("#/queues?waiting=1");   // Phase 3.6: lists open filtered
    expect(within(figures).getByText("Succeeded").closest("a")!.getAttribute("href")).toBe("#/activity?tab=completed&status=success&period=24h");
    expect(within(figures).getByText("Hours saved (30 days)").closest("a")!.getAttribute("href")).toBe("#/business?tab=value&range=30d");   // monitor review OV2: opens Value
    expect(screen.getAllByText("Invoice intake", { selector: "li strong" })).toHaveLength(2);   // an agent and a run
    expect(screen.getByRole("img", { name: "Runs per day for the last 7 days" })).toBeTruthy();
    // every change carries the header the server needs against cross-site requests
    expect(calls.filter((c) => c.method === "POST").every((c) => c.headers?.["X-OOA-Request"] === "1")).toBe(true);
  });

  it("shows the menu in four sections by task (Setup left on 16 Dec 2026); every page opens here, with no OneAgentStudio page", async () => {
    render(<ConsoleApp api={fakeServer({ signedIn: admin }).api} />);
    const menu = await screen.findByRole("navigation", { name: "One CommandCenter" });
    for (const s of ["Build", "Run", "Manage", "Monitor"]) expect(within(menu).getByText(s)).toBeTruthy();
    expect(within(menu).queryByText("Setup")).toBeNull();   // installing is in the docs' checklist
    expect(within(menu).queryByRole("button", { name: "Home" })).toBeNull();   // no Home
    // one section open at a time; the page on screen (Build > Agents, where a person lands) opens its own
    const entries = () => within(menu).getAllByRole("button").filter((b) => b.classList.contains("st-menu-entry")).map((b) => b.textContent);
    const all: (string | null)[] = [];
    for (const s of ["Build", "Run", "Manage", "Monitor"]) {
      if (within(menu).getByRole("button", { name: s }).getAttribute("aria-expanded") !== "true") fireEvent.click(within(menu).getByRole("button", { name: s }));
      expect(within(menu).getByRole("button", { name: s }).getAttribute("aria-expanded")).toBe("true");
      all.push(...entries());   // opening one closes the one before
    }
    expect(all).toEqual(["Agents", "Document Automation", "Apps", "AI building blocks", "Ideas",
      "Agent activity", "Workflow runs", "Start agents", "Work queues", "Task inbox", "My apps", "Runners", "One Chat",
      "People", "Security", "Connections", "Shared data", "Agent ToolKits", "Platform",
      "Overview", "Operations", "Business", "Alerts", "AI governance"]);
    fireEvent.click(within(menu).getByRole("button", { name: "Monitor" }));   // the open one folds from its heading too
    expect(entries()).toEqual([]);
    expect(within(menu).queryAllByRole("link")).toEqual([]);   // every page is rebuilt here
    expect(within(menu).queryByText(/AgentStudio/)).toBeNull();   // only the agent editor carries that name
    fireEvent.keyDown(screen.getByRole("button", { name: "Help" }), { key: "Enter" });
    expect(within(await screen.findByRole("menu")).queryByRole("menuitem", { name: /^Classic console/ })).toBeNull();   // one console: the classic one was removed (13 Nov 2026)
  });

  it("lets a person edit their profile, choose their runner, connect their computer and set device credentials (round 3, item 9 B)", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    fireEvent.keyDown(await screen.findByRole("button", { name: /^Account: / }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^My account/ }));
    const dlg = await screen.findByRole("dialog", { name: "My account" });
    fireEvent.click(await within(dlg).findByRole("button", { name: "Edit profile" }));
    const form = within(dlg).getByRole("group", { name: "Edit profile" });
    fireEvent.change(within(form).getByLabelText("Contact e-mail"), { target: { value: "asha.rao@example.com" } });
    await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Save changes" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "me/profile", body: expect.objectContaining({ email: "asha.rao@example.com" }) }));
    expect(await within(dlg).findByText("asha.rao@example.com")).toBeTruthy();

    fireEvent.mouseDown(within(dlg).getByRole("tab", { name: "My devices" }));
    await act(async () => { fireEvent.click(await within(dlg).findByRole("button", { name: "Choose default runner" })); });
    const choose = within(dlg).getByRole("group", { name: "Choose default runner" });
    fireEvent.change(within(choose).getByLabelText("Default runner"), { target: { value: "d2" } });
    await act(async () => { fireEvent.click(within(choose).getByRole("button", { name: "Save changes" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "me/default-runner", body: { device_id: "d2" } }));

    await act(async () => { fireEvent.click(within(dlg).getByRole("button", { name: "Connect to my computer" })); });
    expect(await within(dlg).findByText(/agent register --url .* --key ooareg_mine/)).toBeTruthy();
    // round 4 A1: a ready installer with the address and key in it
    expect((await within(dlg).findByRole("link", { name: "Download the runner installer" })).getAttribute("href")).toBe("/api/runner-package?key=ooareg_mine");

    fireEvent.click(within(dlg).getByRole("button", { name: "Set credentials" }));
    const cred = within(dlg).getByRole("group", { name: "Device credentials" });
    fireEvent.change(within(cred).getByLabelText("Windows user name"), { target: { value: "PC-1\asha" } });
    fireEvent.change(within(cred).getByLabelText("Password"), { target: { value: "Windows-Pass-1" } });
    await act(async () => { fireEvent.click(within(cred).getByRole("button", { name: "Save changes" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "me/device-credentials", body: { username: "PC-1\asha", password: "Windows-Pass-1", device_id: null } }));
    expect(within(dlg).queryByDisplayValue("Windows-Pass-1")).toBeNull();   // never shown again
    await act(async () => { fireEvent.click(await within(dlg).findByRole("button", { name: "Check" })); });
    expect(calls.some((c) => c.method === "POST" && /^me\/devices\/d[12]\/check-login$/.test(c.route))).toBe(true);
  });

  it("offers Open OneAgentStudio on Agents and My devices only where this server does not serve Studio (S1)", async () => {
    for (const studio of [false, true]) {
      location.hash = "#/automation";
      const { api } = fakeServer({ signedIn: admin, studio });
      render(<ConsoleApp api={api} />);
      await screen.findByRole("heading", { name: "Agents" });
      await act(async () => { await new Promise((r) => setTimeout(r, 0)); });   // the health check has answered
      const link = screen.queryByRole("link", { name: "Open OneAgentStudio" });
      if (studio) expect(link).toBeNull();
      else {
        expect(link?.getAttribute("href")).toBe("http://localhost:8710/");
        expect(link?.getAttribute("target")).toBe("_blank");
        expect(link?.getAttribute("rel")).toContain("noopener");
        expect(screen.getByText(/Start OneAgentStudio from the Start menu first; it comes with the runner/)).toBeTruthy();
      }
      fireEvent.keyDown(screen.getByRole("button", { name: /^Account: / }), { key: "Enter" });
      fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^My devices/ }));
      const dlg = await screen.findByRole("dialog", { name: "My account" });
      await within(dlg).findByRole("button", { name: "Connect to my computer" });
      const mine = within(dlg).queryByRole("link", { name: "Open OneAgentStudio" });
      if (studio) expect(mine).toBeNull();
      else {
        expect(mine?.getAttribute("href")).toBe("http://localhost:8710/");
        expect(within(dlg).getByText(/Connect to my computer gives you the runner/)).toBeTruthy();
      }
      cleanup();
    }
    location.hash = "";
  });

  it("shows My account and My devices from the account icon (round 3, item 9); API keys and the password open from it", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    const account = await screen.findByRole("button", { name: /^Account: / });
    fireEvent.keyDown(account, { key: "Enter" });
    const menu = await screen.findByRole("menu");
    const items = within(menu).getAllByRole("menuitem").map((i) => i.textContent ?? "");
    expect(items.length).toBe(3);
    ["My account", "My devices", "Sign out"].forEach((l, n) => expect(items[n].startsWith(l)).toBe(true));
    fireEvent.click(within(menu).getByRole("menuitem", { name: /^My account/ }));
    const dlg = await screen.findByRole("dialog", { name: "My account" });
    expect(await within(dlg).findByText("asha@example.com")).toBeTruthy();
    expect(within(dlg).getByText("Finance (lead)")).toBeTruthy();
    expect(within(dlg).getByText("Developer")).toBeTruthy();   // the license seat
    await act(async () => { fireEvent.click(within(dlg).getByRole("button", { name: "Sign out everywhere else" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "me/sessions/end-others" }));
    expect(await within(dlg).findByText("Signed out 1 other session.")).toBeTruthy();
    fireEvent.mouseDown(within(dlg).getByRole("tab", { name: "My devices" }));
    expect(await within(dlg).findByText("PC-1")).toBeTruthy();
    expect(within(dlg).getByText(/stopped reporting/)).toBeTruthy();
    expect(within(dlg).getByText("Your default runner")).toBeTruthy();
    fireEvent.mouseDown(within(dlg).getByRole("tab", { name: "My profile" }));
    expect(await within(dlg).findByRole("button", { name: "Change password" })).toBeTruthy();
    fireEvent.click(within(dlg).getByRole("button", { name: "Your API keys" }));

    const keys = await screen.findByRole("dialog", { name: "Your API keys" });
    expect(await within(keys).findByText("ERP sync")).toBeTruthy();
    fireEvent.change(within(keys).getByLabelText("Name"), { target: { value: "Nightly" } });
    await act(async () => { fireEvent.click(within(keys).getByRole("button", { name: "Create key" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "apikeys", body: { name: "Nightly", days: 90, scope: "all" } }));
    expect(within(keys).getByText("ooa_k_shown_once")).toBeTruthy();   // shown once
    // Phase 4.1: a key's scope, in the list and when made (a build pipeline's key reaches the repository only)
    expect(within(within(keys).getByRole("table", { name: "Your API keys" })).getByText("Everything you may do")).toBeTruthy();
    fireEvent.change(within(keys).getByLabelText("Name"), { target: { value: "Pipeline" } });
    fireEvent.change(within(keys).getByLabelText("Scope"), { target: { value: "repo" } });
    await act(async () => { fireEvent.click(within(keys).getByRole("button", { name: "Create key" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "apikeys", body: { name: "Pipeline", days: 90, scope: "repo" } }));
  });

  it("shows only the pages a person may open, and signs out", async () => {
    const { api } = fakeServer({ signedIn: viewer });
    render(<ConsoleApp api={api} />);
    const menu = await screen.findByRole("navigation", { name: "One CommandCenter" });
    expect(within(menu).queryByText("Setup")).toBeNull();   // no install guide in the console
    fireEvent.click(within(menu).getByRole("button", { name: "Run" }));
    expect(within(menu).getByRole("button", { name: "Runners" })).toBeTruthy();
    fireEvent.click(within(menu).getByRole("button", { name: "Manage" }));
    expect(within(menu).getByRole("button", { name: "Security" })).toBeTruthy();   // the vault is for everyone
    expect(within(menu).queryByRole("button", { name: "People" })).toBeNull();   // Users, Roles, Teams: not for a viewer
    fireEvent.click(within(menu).getByRole("button", { name: "Monitor" }));   // Status (Home's figures) is open to everyone, as Home was
    expect(within(menu).getByRole("button", { name: "Overview" })).toBeTruthy();
    expect(within(menu).queryByRole("button", { name: "AI governance" })).toBeNull();
    fireEvent.click(within(menu).getByRole("button", { name: "Build" }));
    expect(within(menu).getByRole("button", { name: "Document Automation" })).toBeTruthy();   // now in Build (26 Nov 2026)
    expect(within(menu).queryByRole("link", { name: "Model connections" })).toBeNull();
    fireEvent.keyDown(screen.getByRole("button", { name: "Account: Vic Viewer" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Sign out" })); });
    expect(await screen.findByRole("form", { name: "Sign in" })).toBeTruthy();
  });

  it("RU-058: when the session has ended, every page gives way to a clear Sign in, and signing in opens the same page again", async () => {
    const { api, endSession } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await screen.findByRole("button", { name: "Account: Asha Admin" });
    await go("Runner machines");
    endSession();   // timed out on the server, or signed out in another tab
    await act(async () => { await go("Environment locks"); });   // the next request is refused
    const form = await screen.findByRole("form", { name: "Sign in" });
    expect(within(form).getByRole("status").textContent).toContain("Your session has ended");
    expect(screen.queryByRole("button", { name: "Account: Asha Admin" })).toBeNull();   // no old account or data left on screen
    expect(screen.queryByRole("navigation", { name: "One CommandCenter" })).toBeNull();
    fireEvent.change(within(form).getByLabelText("User name"), { target: { value: "admin" } });
    fireEvent.change(within(form).getByLabelText("Password"), { target: { value: "right" } });
    await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Sign in" })); });
    expect(await screen.findByRole("button", { name: "Account: Asha Admin" })).toBeTruthy();
    expect(location.hash).toContain("locks");
  });

  it("shows Build > Document Automation as a plug-in page: what it does when not installed, the module's page when it is", async () => {
    render(<ConsoleApp api={fakeServer({ signedIn: admin }).api} />);
    const menu = await screen.findByRole("navigation", { name: "One CommandCenter" });
    await go("Document Automation");
    expect(await screen.findByRole("heading", { name: "Not installed on this One CommandCenter" })).toBeTruthy();
    expect(screen.getByText("Not installed").closest(".cc-pill")).toBeTruthy();   // the title row's badge
    expect(within(menu).getByRole("button", { name: "Document Automation" }).getAttribute("aria-current")).toBe("page");
    cleanup();
    render(<ConsoleApp api={fakeServer({ signedIn: admin, plugins: [{ id: "document-automation", name: "Document Automation", description: "Learning instances and validation.", path: "/plugins/document-automation/" }] }).api} />);
    await go("Document Automation");
    // fix list 27 Nov, item 3c: once installed, its own pages open here, in the console's frame, at #/docautomation/<page>
    const tabs = await screen.findByRole("navigation", { name: "Document Automation" });
    expect(within(within(tabs).getByRole("group", { name: "Pages" })).getAllByRole("link").map((a) => a.getAttribute("href")))
      .toEqual(["#/docautomation/overview", "#/docautomation/inbox", "#/docautomation/processes"]);
    expect(screen.getByRole("heading", { name: "Document Automation", level: 1 })).toBeTruthy();
    expect(screen.queryByRole("banner", { name: /Document Automation/ })).toBeNull();
    // the service it uses, in its header: the version against the one this release is tested with
    const pill = (await screen.findByText(/DocFlow 3\.2\.0/)).closest(".cc-pill")!;
    expect(pill.textContent).toContain("Newer than tested");
    expect(pill.className).toContain("is-pending");
    location.hash = "";
  });

  it("shows Agent activity: a summary, In progress and Completed, filters, selected runs stopped or run again, columns, CSV", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "runs.stop", "runs.start"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Agent activity");
    const live = await screen.findByRole("table", { name: "Runs in progress" });
    expect(await within(live).findByText("Step 3 of 8: Open workbook")).toBeTruthy();   // the command's own name
    (document.activeElement as HTMLElement | null)?.blur();
    fireEvent.keyDown(document.body, { key: "/" });   // / from outside the page still goes to the list's search
    expect(document.activeElement?.getAttribute("aria-label")).toBe("Search runs");
    (document.activeElement as HTMLElement).blur();
    const sums = await screen.findByRole("group", { name: "Summary" });
    expect(within(sums).getByText("Ended in the last 24 hours · 50% completed")).toBeTruthy();
    expect(within(sums).getByText("Next scheduled: Invoice intake")).toBeTruthy();
    expect(within(live).getByText("Schedule")).toBeTruthy();
    expect(within(live).getByText("Waiting for the runner")).toBeTruthy();
    expect(screen.getByRole("tab", { name: /In progress/ }).textContent).toContain("2");
    fireEvent.click(within(live).getByLabelText("Select the run of Onboard"));
    const askedStop = vi.spyOn(window, "confirm").mockReturnValue(true);   // run review R9: Stop asks first, naming the runs
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Stop" })); });
    expect(askedStop.mock.calls[0][0]).toContain("Onboard");
    askedStop.mockRestore();
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "runs/r2/stop" }));
    expect(await screen.findByText("Stop asked for 1 run (after the current step).")).toBeTruthy();

    fireEvent.click(screen.getByRole("tab", { name: /Completed/ }));
    const done = await screen.findByRole("table", { name: "Completed runs" });
    expect(await within(done).findByText("EXCEL.NOT_FOUND: No such file")).toBeTruthy();   // why it ended, in the list
    expect(within(done).getAllByRole("row").some((r) => r.classList.contains("cc-au-day"))).toBe(false);   // one plain list, no date rows (round 2 item 6)
    expect(within(done).getAllByRole("columnheader").map((h) => h.textContent)).toEqual(["", "Status", "Agent", "Runner", "Started by", "Trigger", "Start time", "End time", "Duration", "Healed", "Error message", "Actions"]);
    // one line per run at 1366 px: the agent with its version and a row menu; Folder and Ended start under Columns
    expect(within(done).queryByRole("columnheader", { name: "Folder" })).toBeNull();
    expect(within(done).getByRole("columnheader", { name: "Error message" })).toBeTruthy();
    expect(within(done).getAllByTitle("EXCEL.NOT_FOUND: No such file")[0].classList.contains("cc-fill")).toBe(true);   // a long reason is cut; all of it on hover
    const first = within(done).getAllByRole("row").find((r) => !r.classList.contains("cc-au-day") && r.querySelector("td"))!;
    expect(first.querySelector(".cc-list-sub")).toBeNull();
    fireEvent.keyDown(within(first).getByRole("button", { name: /^Actions for the run of / }), { key: "Enter" });
    const menu = await screen.findByRole("menu");
    expect(within(menu).getByRole("menuitem", { name: "Run again" })).toBeTruthy();
    expect(within(menu).getByRole("menuitem", { name: "Open the agent in Agents" })).toBeTruthy();
    fireEvent.keyDown(menu, { key: "Escape" });
    expect(calls.some((c) => c.route.startsWith("runs?") && c.route.includes("filter=history") && c.route.includes("from="))).toBe(true);   // the last 90 days
    const agentCell = (name: string) => (_: string, el: Element | null) => el?.tagName === "TD" && !!el.textContent?.endsWith(name);
    expect(within(done).getAllByText(agentCell("Onboard v1")).length).toBeGreaterThan(0);
    chooseIn("Status", "Failed", "Stopped");   // several statuses at once (item 2d), as one comma list to the server
    expect(filterButton("Status").textContent).toContain("Failed, Stopped");
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("runs?") && c.route.includes("status=failed%2Cstopped"))).toBe(true));
    await waitFor(() => expect(within(screen.getByRole("table", { name: "Completed runs" })).queryByText(agentCell("Onboard v1"))).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "Columns" }));
    fireEvent.click(within(await screen.findByRole("dialog", { name: "Columns" })).getByLabelText("Duration"));
    fireEvent.click(screen.getByRole("button", { name: "Done" }));
    expect(within(screen.getByRole("table", { name: "Completed runs" })).queryByText("Duration")).toBeNull();
    const made: string[] = [];
    URL.createObjectURL = (() => { made.push("csv"); return "blob:x"; }) as typeof URL.createObjectURL;
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Export CSV" })); });
    expect(made).toEqual(["csv"]);
    expect(await screen.findByText("Exported 1 run.")).toBeTruthy();
  });

  it("shows runs waiting for a person in progress with their task, healed steps on completed runs, and the runner kind under Columns (Phase 3.7)", async () => {
    history.replaceState(null, "", "#/");   // an earlier test may leave a list address behind (Phase 3.1 keeps filters there)
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "runs.stop", "runs.start"] } as typeof admin });
    const waiting = { id: "r7", bot_path: "Finance/Approve.flow.json", version: 2, device_id: "d1", device_name: "Runner A", status: "suspended", requested_by: "admin", source: "manual",
      created: "2026-10-30T08:02:00Z", started: "2026-10-30T08:02:05Z", waiting_for: { kind: "task" as const, ref: "task_7" } };
    const plainRuns = api.runs.bind(api);
    api.runs = async (p: Record<string, string>) => {
      const r = await plainRuns(p);
      const statuses = p.status ? p.status.split(",") : [];
      if (p.filter === "progress" && (!statuses.length || statuses.includes("waiting_person")))
        return { runs: [...r.runs.filter((x) => !statuses.length || statuses.includes(x.status)), waiting], total: r.total + 1 };
      return { ...r, runs: r.runs.map((x) => x.id === "r4" ? { ...x, healed_steps: 2 } : x) };
    };
    render(<ConsoleApp api={api} />);
    await go("Agent activity");
    const live = await screen.findByRole("table", { name: "Runs in progress" });
    expect(await within(live).findByText("Waiting for a person")).toBeTruthy();
    const task = within(live).getByRole("link", { name: "Task task_7 to be done" });
    expect(task.getAttribute("href")).toBe("#/inbox?task=task_7");   // the task, in the Task inbox
    expect(within(live).getAllByRole("columnheader").map((h) => h.textContent)).toContain("Waiting for");
    expect(within(live).queryByRole("columnheader", { name: "Runner kind" })).toBeNull();   // under Columns
    expect(await screen.findByText(/· 1 waiting for a person/)).toBeTruthy();
    expect(calls.some((c) => c.route.startsWith("runs?") && c.route.includes("filter=progress"))).toBe(true);
    chooseIn("Status", "Waiting for a person");
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("runs?") && c.route.includes("filter=progress") && c.route.includes("status=waiting_person"))).toBe(true));
    fireEvent.keyDown(within(screen.getByRole("table", { name: "Runs in progress" })).getAllByRole("button", { name: /^Actions for the run of / }).at(-1)!, { key: "Enter" });
    const menu = await screen.findByRole("menu");
    expect(within(menu).getByRole("menuitem", { name: "Stop" })).toBeTruthy();   // it has not ended: stop, not run again
    expect(within(menu).queryByRole("menuitem", { name: "Run again" })).toBeNull();
    fireEvent.keyDown(menu, { key: "Escape" });

    fireEvent.click(screen.getByRole("tab", { name: /Completed/ }));
    const done = await screen.findByRole("table", { name: "Completed runs" });
    const healed = await within(done).findByText("2 steps");
    expect(healed.getAttribute("title")).toBe("Found by a fallback locator; update the captured objects");
    fireEvent.click(screen.getByRole("button", { name: "Columns" }));
    fireEvent.click(within(await screen.findByRole("dialog", { name: "Columns" })).getByLabelText("Runner kind"));
    fireEvent.click(screen.getByRole("button", { name: "Done" }));
    expect(within(screen.getByRole("table", { name: "Completed runs" })).getByRole("columnheader", { name: "Runner kind" })).toBeTruthy();
    expect(within(screen.getByRole("table", { name: "Completed runs" })).getAllByText("Unattended").length).toBeGreaterThan(0);   // no mode: Unattended
    fireEvent.click(screen.getByRole("button", { name: "More filters" }));
    chooseIn("Runner kind", "Serverless");
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("runs?") && c.route.includes("kind=serverless"))).toBe(true));
    fireEvent.click(screen.getByLabelText("Healed steps only"));
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("runs?") && c.route.includes("filter=history") && c.route.includes("healed=1"))).toBe(true));
  });

  it("opens Scheduled from the summary: each schedule's next run, soonest first; selected ones turned off or run now", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "runs.start", "schedules.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Agent activity");
    fireEvent.click(within(await screen.findByRole("group", { name: "Summary" })).getByText("Next scheduled: Invoice intake"));
    const list = await screen.findByRole("table", { name: "Scheduled runs" });
    await within(list).findByText("Nightly invoices");
    const rows = within(list).getAllByRole("row").slice(1).map((r) => r.textContent ?? "");
    expect(rows[0]).toContain("Nightly invoices");   // on, and soonest first
    expect(rows[1]).toContain("Not planned");         // off: last
    expect(within(list).getByText("Skips India 2026")).toBeTruthy();
    fireEvent.click(within(list).getByLabelText("Select the schedule Nightly invoices"));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Turn off" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "schedules/bulk", body: { ids: ["s1"], action: "disable" } }));
    fireEvent.click(within(list).getByLabelText("Select the schedule Nightly invoices"));
    const asked = vi.spyOn(window, "confirm").mockReturnValue(true);   // run review S7: Run now asks first
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Run now" })); });
    expect(asked).toHaveBeenCalled();
    asked.mockRestore();
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "schedules/s1/run" }));
    expect(await screen.findByRole("dialog", { name: "Run of Invoice intake" })).toBeTruthy();   // the run it started opens
    location.hash = "";
  });

  it("shows a run's details: why it ended and the fix, steps, the log with times, variables, inputs, AI calls; Run again opens the new run", async () => {
    location.hash = "#/activity?run=r3";
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "runs.start"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    const d = await screen.findByRole("dialog", { name: "Run of Invoice intake" });
    const why = await within(d).findByRole("note", { name: "Why it ended" });
    expect(why.textContent).toContain("Fix: Check the file is in the folder.");
    expect(within(within(d).getByRole("list", { name: "Steps" })).getByText("EXCEL.NOT_FOUND: No such file")).toBeTruthy();
    expect(await screen.findByRole("table", { name: /runs/i })).toBeTruthy();   // the run opens in a side panel; the list stays in view
    fireEvent.click(within(d).getByRole("tab", { name: /^Log/ }));
    expect(within(d).getByText("Failed Open workbook: EXCEL.NOT_FOUND No such file")).toBeTruthy();
    expect(within(d).getByText("+1.25s")).toBeTruthy();
    fireEvent.change(within(d).getByLabelText("Show in the log"), { target: { value: "vars" } });
    expect(within(d).getByText("rows = 0")).toBeTruthy();
    fireEvent.click(within(d).getByRole("tab", { name: "Inputs and outputs" }));
    expect(within(d).getByLabelText("Inputs").textContent).toContain('"file": "march.xlsx"');
    fireEvent.click(await within(d).findByRole("tab", { name: "AI calls (1)" }));
    expect(within(d).getByText("gpt-4o-mini (OpenAI)")).toBeTruthy();
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Run again" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "runs/r3/rerun" }));
    expect(await screen.findByText("Started again as run r9.")).toBeTruthy();
    expect(location.hash).toBe("#/activity?run=r9");
    fireEvent.click(within(screen.getByRole("dialog", { name: "Run of Invoice intake" })).getByRole("button", { name: "Close" }));
    expect(location.hash).toBe("#/activity");
    location.hash = "";
  });

  it("shows Monitor > Overview, dense and clean: one row of figures, what needs attention in tabs, the latest runs, side panels", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "alerts.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Dashboards");
    const figs = await screen.findByRole("group", { name: "Figures" });
    expect(await within(figs).findByText("1 / 2")).toBeTruthy();
    expect(within(figs).getByText("2 need attention")).toBeTruthy();
    expect(within(figs).getByText("75%")).toBeTruthy();
    expect(within(figs).getByText("1 overdue")).toBeTruthy();
    expect(within(figs).getByText("90% of budget")).toBeTruthy();
    expect(within(figs).getByText("900k").className).toContain("is-bad");   // 80% or more of the budget used
    expect(within(figs).getByRole("link", { name: /Open alerts/ }).getAttribute("href")).toBe("#/alerts");
    // what needs attention, in one list
    const needs = await screen.findByRole("list", { name: "What needs attention" });
    expect(within(needs).getByRole("link", { name: /^Invoice intake failed/ })).toBeTruthy();
    expect(within(needs).getByText("Busy: CPU use 93% is above its limit of 80%")).toBeTruthy();
    expect(within(needs).getByText("1 overdue")).toBeTruthy();
    expect(within(needs).getByRole("link", { name: "1 run failed in the last 24 hours" })).toBeTruthy();
    // the latest runs; nothing to set up (queues, connections, rules and hours saved all exist)
    const latest = screen.getByRole("table", { name: "Latest runs" });
    expect(within(latest).getAllByRole("link", { name: "Invoice intake" })[0].getAttribute("href")).toBe("#/activity?run=r3");
    // as in Agent activity: its status pills, and a row opens the run
    expect(latest.querySelector(".cc-pill.is-failed")).toBeTruthy();
    fireEvent.click((within(latest).getAllByRole("row")[1] as HTMLTableRowElement).cells[3]);
    expect(location.hash).toMatch(/^#\/activity\?run=/);
    location.hash = "#/insights";
    // item 11: one card per area, each opening its own page; the upcoming runs card names the next enabled one
    const more = await screen.findByRole("group", { name: "More detail" });
    const upcoming = within(more).getByRole("link", { name: /^Upcoming runs/ });
    expect(upcoming.getAttribute("href")).toBe("#/upcoming");
    expect(within(upcoming).getByText("Next: Nightly invoices")).toBeTruthy();
    expect(within(more).getByRole("link", { name: /^Runners/ }).getAttribute("href")).toBe("#/runner-status");
    expect(screen.queryByRole("list", { name: "Set up next" })).toBeNull();
    expect(screen.getByRole("link", { name: "Create alert rule" }).getAttribute("href")).toBe("#/alerts?new=1");
    // the period, then a failure reason opens Agent activity's Completed runs, filtered to it
    pickPeriod("Period", "Last 7 days");
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("analytics?") && c.route.includes(dayStartParam(6)))).toBe(true));
    fireEvent.click(screen.getByRole("tab", { name: /^Failed runs/ }));
    const link = within(screen.getByRole("table", { name: "Why runs failed" })).getByRole("link", { name: "EXCEL.NOT_FOUND" });
    expect(link.getAttribute("href")).toBe("#/activity?tab=completed&status=failed&q=EXCEL.NOT_FOUND&period=7d");
    await act(async () => { location.hash = link.getAttribute("href")!; });
    expect(await screen.findByRole("table", { name: "Completed runs" })).toBeTruthy();
    expect(filterButton("Status").textContent).toContain("Failed");
    expect(filterButton("Period").textContent).toContain("Last 7 days");
    expect((screen.getByLabelText("Search runs") as HTMLInputElement).value).toBe("EXCEL.NOT_FOUND");
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("runs?") && c.route.includes("status=failed") && c.route.includes("q=EXCEL.NOT_FOUND"))).toBe(true));
    expect(location.hash).toBe("#/activity?tab=completed&status=failed&period=7d&q=EXCEL.NOT_FOUND");   // the address keeps the list (Phase 3.1)
    location.hash = "";
  });

  it("shows Alerts: open alerts acknowledged, rules turned off, tested, made for a work queue and deleted", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "alerts.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Open alerts");
    const list = await screen.findByRole("table", { name: "Alerts list" });
    const alert = await within(list).findByRole("link", { name: "Invoice intake failed: EXCEL.NOT_FOUND No such file" });
    expect(alert.getAttribute("href")).toBe("#/activity?run=r3");
    expect(within(list).getByText("Inbox: role admin · Not e-mailed: ops@example.com")).toBeTruthy();
    // one line per alert, severity as a pill; search and severity filter the list
    expect(alert.closest("td")!.getAttribute("title")).toBe("Invoice intake failed: EXCEL.NOT_FOUND No such file");
    expect(list.querySelector(".cc-pill")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Search alerts"), { target: { value: "backup" } });
    expect(await within(list).findByText("No alerts match.")).toBeTruthy();
    expect(calls).toContainEqual(expect.objectContaining({ method: "GET", route: "alerts", url: expect.stringContaining("q=backup") }));
    fireEvent.click(screen.getByRole("button", { name: "Clear all" }));
    expect(await within(list).findByLabelText(/^Select the alert/)).toBeTruthy();
    fireEvent.click(within(list).getByLabelText(/^Select the alert/));
    await act(async () => { fireEvent.click(within(screen.getByRole("toolbar", { name: "Alert actions" })).getByRole("button", { name: "Acknowledge" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "alerts/acknowledge", body: { ids: ["al1"] } }));
    expect(await screen.findByText("Acknowledged 1 alert.")).toBeTruthy();

    // item 12: the rules are their own page
    fireEvent.click(screen.getByRole("link", { name: /rules? ›$/ }));
    expect(await screen.findByRole("heading", { name: "Alerts", level: 1 })).toBeTruthy();   // the entry's name; Alert rules is its tab
    // both pages carry the entry's title, so wait for the rules themselves, not the heading (CI's Windows machines are slower)
    expect(await screen.findByText("Too many runs fail · Invoice intake", {}, { timeout: 10000 })).toBeTruthy();
    const rules = screen.getByRole("table", { name: "Alert rules" });
    expect(within(rules).getByText("Too many runs fail · Invoice intake")).toBeTruthy();
    expect(within(rules).getByText("Failed share of finished runs: 50% · Over the last 60 min")).toBeTruthy();
    const menu = async (rule: string, item: string) => {
      fireEvent.keyDown(within(screen.getByRole("table", { name: "Alert rules" })).getByRole("button", { name: "Actions for " + rule }), { key: "Enter" });
      await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: item })); });
    };
    await menu("Any failure", "Send a test");
    expect(await screen.findByText(/^Test sent\. Inbox: role admin · Not e-mailed: ops@example\.com E-mail is not set up/)).toBeTruthy();
    await menu("Any failure", "Turn off");
    expect(calls).toContainEqual(expect.objectContaining({ method: "PATCH", route: "alert-rules/ar1", body: { enabled: false } }));

    fireEvent.click(screen.getByRole("button", { name: "Create alert rule" }));
    const d = await screen.findByRole("dialog", { name: "New alert rule" });
    fireEvent.change(within(d).getByLabelText("Name"), { target: { value: "Queue late" } });
    fireEvent.change(within(d).getByLabelText("Watch for"), { target: { value: "queue_overdue" } });
    await waitFor(() => expect(within(within(d).getByLabelText("In")).getByRole("option", { name: "Vendor invoices" })).toBeTruthy());
    fireEvent.change(within(d).getByLabelText("In"), { target: { value: "q1" } });
    fireEvent.change(within(d).getByLabelText("Overdue items, at least"), { target: { value: "3" } });
    fireEvent.change(within(d).getByLabelText("E-mail addresses"), { target: { value: "ops@example.com" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Make the rule" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "alert-rules", body: { name: "Queue late", kind: "queue_overdue", scope: "q1", severity: "warning",
      enabled: true, threshold: 3, window_minutes: null, notify_to: ["role:admin", "ops@example.com"], webhook_url: null } }));
    // 29 Nov 2026: a schedule that did not run, told in Teams through an address kept in the vault
    fireEvent.click(screen.getByRole("button", { name: "Create alert rule" }));
    const s = await screen.findByRole("dialog", { name: "New alert rule" });
    fireEvent.change(within(s).getByLabelText("Name"), { target: { value: "Schedules" } });
    fireEvent.change(within(s).getByLabelText("Watch for"), { target: { value: "schedule_missed" } });
    expect(within(within(s).getByLabelText("In")).getByRole("option", { name: "Any schedule" })).toBeTruthy();
    fireEvent.change(within(s).getByLabelText("Microsoft Teams (address in the vault)"), { target: { value: "ops/teams/url" } });
    await act(async () => { fireEvent.click(within(s).getByRole("button", { name: "Make the rule" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "alert-rules", body: expect.objectContaining({ name: "Schedules", kind: "schedule_missed",
      scope: null, notify_to: ["role:admin", "teams:ops/teams/url"] }) }));
    await menu("Backup failing", "Delete…");
    const ask = screen.getByRole("alert");
    expect(ask.textContent).toContain("Delete the alert rule Backup failing?");
    expect(calls.some((c) => c.method === "DELETE")).toBe(false);
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Delete" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "DELETE", route: "alert-rules/ar2" }));
    // a rule's alerts, on the Alerts tab
    await menu("Any failure", "Show its alerts");
    await waitFor(() => expect(calls.some((c) => c.route === "alerts" && c.method === "GET" && /[?&]rule=ar1/.test(c.url ?? "") && /[?&]status=all/.test(c.url ?? ""))).toBe(true));
    await waitFor(() => expect((screen.getByLabelText("Rule") as HTMLSelectElement).value).toBe("ar1"));
    expect((screen.getByLabelText("Status") as HTMLSelectElement).value).toBe("all");
    expect(location.hash).toBe("#/alerts?status=all&rule=ar1");   // Phase 3.1: the filters are in the address
    // the summary line names them; × takes one off
    const line = screen.getByRole("group", { name: "Filters in use" });
    expect(line.textContent).toContain("Rule: Any failure");
    fireEvent.click(within(line).getByRole("button", { name: "Remove Status: Every state" }));
    expect((screen.getByLabelText("Status") as HTMLSelectElement).value).toBe("open");
    expect(location.hash).toBe("#/alerts?rule=ar1");
    location.hash = "";
  });

  it("opens a list from a shared link with its filters set, named in the summary line, and the address kept as shared (Phase 3.1)", async () => {
    const open = async (hash: string) => {
      cleanup(); localStorage.clear();
      location.hash = hash;
      const server = fakeServer({ signedIn: admin });
      render(<ConsoleApp api={server.api} />);
      return server;
    };
    const summary = () => screen.getByRole("group", { name: "Filters in use" }).textContent ?? "";
    // failed runs of the last 24 hours
    let s = await open("#/activity?tab=completed&status=failed&period=24h");
    const completed = await screen.findByRole("table", { name: "Completed runs" });
    await waitFor(() => expect(s.calls.some((c) => c.route.startsWith("runs?") && c.route.includes("filter=history") && c.route.includes("status=failed") && c.route.includes("from="))).toBe(true));
    expect(await within(completed).findAllByText(/Invoice intake/)).not.toHaveLength(0);
    expect(within(completed).queryAllByText(/Onboard/)).toHaveLength(0);   // its run succeeded
    expect(summary()).toContain("Period: Last 24 hours");
    expect(summary()).toContain("Status: Failed");
    expect(location.hash).toBe("#/activity?tab=completed&status=failed&period=24h");
    // runs going now
    s = await open("#/activity?tab=progress&status=running");
    const progress = await screen.findByRole("table", { name: "Runs in progress" });
    await waitFor(() => expect(s.calls.some((c) => c.route.startsWith("runs?") && c.route.includes("filter=progress") && c.route.includes("offset=0") && c.route.includes("status=running"))).toBe(true));
    expect(await within(progress).findAllByText(/Invoice intake/)).not.toHaveLength(0);
    expect(within(progress).queryAllByText(/Onboard/)).toHaveLength(0);   // queued, not running
    expect(summary()).toContain("Status: Running");
    expect(location.hash).toBe("#/activity?status=running");   // In progress is the default tab, not written
    // the tab used last does not change a shared list: the link opens In progress for everyone
    cleanup(); localStorage.clear();
    localStorage.setItem("ooa.studio.activity.tab", JSON.stringify("completed"));
    location.hash = "#/activity?status=running";
    render(<ConsoleApp api={fakeServer({ signedIn: admin }).api} />);
    expect(await screen.findByRole("table", { name: "Runs in progress" })).toBeTruthy();
    // online runners: Runner A is busy (above its CPU limit), Runner B offline
    await open("#/devices?status=online");
    const runners = await screen.findByRole("table", { name: "Runners list" });
    await waitFor(() => expect(summary()).toContain("Showing 0 of 2 runners"));
    expect(summary()).toContain("Status: Online");
    expect(within(runners).queryByText("Runner B")).toBeNull();
    expect(location.hash).toBe("#/devices?status=online");
    // schedules that are on
    await open("#/schedules?state=on");
    const schedules = await screen.findByRole("table", { name: "Schedules list" });
    expect(await within(schedules).findByText("Nightly invoices")).toBeTruthy();
    expect(within(schedules).queryByText("Hourly onboarding")).toBeNull();
    expect(summary()).toContain("Showing 3 of 4 schedules");
    expect(summary()).toContain("Status: Enabled");
    expect(location.hash).toBe("#/schedules?state=on");
    // tasks I have taken: none here
    await open("#/inbox?mine=1");
    await screen.findByRole("table", { name: "Tasks to do" });
    await waitFor(() => expect(summary()).toContain("Showing 0 of 2 tasks"));
    expect(summary()).toContain("Taken by: me");
    expect((screen.getByLabelText("Taken by me") as HTMLInputElement).checked).toBe(true);
    expect(location.hash).toBe("#/inbox?mine=1");
    // agents only, not workflows
    await open("#/automation?type=agent");
    const agents = await screen.findByRole("table", { name: "Agents list" });
    expect(await within(agents).findByText("Invoice intake")).toBeTruthy();
    expect(within(agents).queryByText("Purchase approval")).toBeNull();
    expect(summary()).toContain("Type: Agents");
    expect(location.hash).toBe("#/automation?type=agent");
    location.hash = "";
  });

  it("shows Operations dashboards: figures against the period before, when runs start, failure reasons, CSVs and an agent's statistics", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Runs");
    const figs = await screen.findByRole("group", { name: "Figures" });
    expect(await within(figs).findByText("Runs · +150% on before")).toBeTruthy();
    // order: all runs, succeeded, in progress, failed, stopped
    expect(within(figs).getByText(/^Succeeded · \d+% · \+25 points on before$/)).toBeTruthy();
    expect(within(figs).getByText("In progress or waiting")).toBeTruthy();
    expect(within(figs).getByText("Stopped by someone")).toBeTruthy();
    expect(within(screen.getByRole("tablist", { name: "Operations" })).getAllByRole("tab").map((t) => t.textContent)).toEqual(["Agents", "Trends", "Runners", "Work queues", "Audit"]);
    // item 12: the charts are on their own tab, Trends; the lists stay on Agents
    expect(screen.queryByRole("heading", { name: "Runs by week" })).toBeNull();
    fireEvent.click(screen.getByRole("tab", { name: "Trends" }));
    expect(await screen.findByRole("heading", { name: "Runs by week" })).toBeTruthy();
    const heat = screen.getByRole("table", { name: "When runs start, by weekday and hour (UTC)" });
    const busy = within(heat).getByTitle("Mon 09:00 · 4 runs, 1 failed");
    expect(busy.className).toBe("cc-heat-l4 has-failed");
    expect(within(heat).getByTitle("Wed 14:00 · 1 run").className).toBe("cc-heat-l1");
    fireEvent.click(screen.getByRole("tab", { name: "Agents" }));
    // the lists in one tabbed panel, one line per row
    expect((await screen.findByRole("tab", { name: /^Agents run most/ })).getAttribute("aria-selected")).toBe("true");
    fireEvent.click(screen.getByRole("tab", { name: /^Why runs failed/ }));
    expect(within(screen.getByRole("table", { name: "Why runs failed" })).getByRole("link", { name: "EXCEL.NOT_FOUND" }).getAttribute("href"))
      .toBe("#/activity?tab=completed&status=failed&q=EXCEL.NOT_FOUND&period=30d");
    expect(screen.queryByRole("button", { name: /^CSV of/ })).toBeNull();   // no CSV of failure reasons
    fireEvent.click(screen.getByRole("tab", { name: /^Agents run most/ }));
    pickPeriod("Period", "Last 7 days");
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("analytics?") && c.route.includes(dayStartParam(6)) && c.route.includes("tz="))).toBe(true));
    URL.createObjectURL = (() => "blob:x") as typeof URL.createObjectURL;
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "CSV of agents run most" })); });
    expect(calls.some((c) => c.route.startsWith("analytics/export?") && c.route.includes("report=most_run") && c.route.includes(dayStartParam(6)))).toBe(true);
    fireEvent.click(screen.getByRole("tab", { name: /^Agents that fail most/ }));
    const failing = within(screen.getByRole("table", { name: "Agents that fail most" })).getByRole("row", { name: /Invoice intake/ }) as HTMLTableRowElement;
    expect(within(failing).getByText("Finance")).toBeTruthy();   // its folder
    fireEvent.click(failing.cells[2]);
    const d = await screen.findByRole("dialog", { name: "Statistics of Invoice intake" });
    expect(await within(d).findByText("10 – 90 (average 50)")).toBeTruthy();
    expect(within(d).getAllByRole("link").map((l) => l.getAttribute("href"))).toEqual(["#/activity?run=r4", "#/activity?run=r3",   // last run, last failure
      "#/activity?tab=completed&bot=Finance%2FInvoice+intake.flow.json"]);
    expect(calls.some((c) => c.route === "analytics/agent" && String((c as { url?: string }).url).includes(dayStartParam(6)))).toBe(true);   // the statistics cover the page's period
  });

  it("shows Operations > Audit dashboard, and opens the old Insights pages' addresses in their tabs", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    location.hash = "#/capacity";   // an old address: the Runners tab
    render(<ConsoleApp api={api} />);
    expect(await screen.findByRole("tab", { name: "Runners", selected: true })).toBeTruthy();
    expect(location.hash).toBe("#/operations?tab=runners");
    fireEvent.click(screen.getByRole("tab", { name: "Audit" }));
    const figs = (await screen.findByText("Sign-ins · 11 failed")).closest("[role=group]") as HTMLElement;
    expect(figs.getAttribute("aria-label")).toBe("Figures");
    expect(within(figs).getByText("Not done · 12 failed, 2 denied")).toBeTruthy();
    // a bar sets the filter
    fireEvent.click(within(screen.getByRole("list", { name: "Audit entries by activity" })).getByRole("button", { name: "Sign-ins" }));
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("analytics/audit?") && c.route.includes("kind=auth"))).toBe(true));
    const notDone = screen.getByRole("table", { name: "Failed and denied" });
    expect(within(notDone).getByText("Runner PRABHU")).toBeTruthy();
    expect(within(notDone).getByText("run: r1")).toBeTruthy();
    // a row opens the Audit trail with its filters
    await act(async () => { fireEvent.click((within(notDone).getAllByRole("row")[1] as HTMLTableRowElement).cells[0]); });
    expect(location.hash).toContain("#/audit?");
    expect(location.hash).toContain("actor=adminA");
    expect(location.hash).toContain("area=auth.");
    location.hash = "";
  });

  it("shows Runner capacity utilisation: time in use, waits, each runner with its pools, when runners are busy, advice when short", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Runs");
    fireEvent.click(within(await screen.findByRole("tablist", { name: "Operations" })).getByRole("tab", { name: "Runners" }));
    expect(location.hash).toBe("#/operations?tab=runners");
    const figs = (await screen.findByText("Online now · of 2 switched on")).closest("[role=group]") as HTMLElement;   // runners: online, offline, scheduled
    expect(within(figs).getByText("Offline now")).toBeTruthy();
    expect(within(figs).getByText(/^Schedules on · next /)).toBeTruthy();
    expect(within(screen.getByRole("list", { name: "Most common errors on runners" })).getByRole("link", { name: "AGENT.LOST" })).toBeTruthy();
    expect(within(figs).getByText("85%").className).toBe("cc-err");
    expect(within(figs).getByText("Busy · as 1.8 full-time people (40 h a week)")).toBeTruthy();
    expect(within(figs).getByText(/average wait 2 min 0 s, 95% within 15 min 0 s$/)).toBeTruthy();
    expect(screen.getByRole("note").textContent).toContain("Runners are busy most of the time and runs wait 15 min 0 s or more to start");
    const each = screen.getByRole("table", { name: "Each runner" });
    const a = within(each).getByRole("row", { name: /Runner A/ });
    expect(within(a).getByText("Busy (limit)")).toBeTruthy();
    expect(within(a).getByText("Finance pool")).toBeTruthy();
    expect(within(a).getByText("92%", { exact: false }).closest("td")!.className).toBe("cc-err");
    expect(within(within(each).getByRole("row", { name: /Runner B/ })).getByText("Offline")).toBeTruthy();
    const heat = screen.getByRole("table", { name: "Runner time in use, by weekday and hour (UTC)" });
    expect(within(heat).getByTitle("Mon 09:00 · 95% in use").className).toBe("cc-heat-l4");
    expect(within(heat).getByTitle("Sun 09:00 · not in the period").className).toBe("cc-heat-l0");
    pickPeriod("Period", "Last 30 days");
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("analytics/capacity?") && c.route.includes(dayStartParam(29)))).toBe(true));
    // a runner's state as a pill; its row opens the runner on Runner machines
    expect(within(a).getByText("Busy (limit)").closest(".cc-pill")!.className).toContain("is-failed");
    await act(async () => { fireEvent.click((a as HTMLTableRowElement).cells[3]); });
    expect(await screen.findByRole("dialog", { name: "Runner Runner A" })).toBeTruthy();
    expect(location.hash).toBe("#/devices");
    location.hash = "";
  });

  it("shows Work queue insights: waiting, overdue and at risk, speed, runners needed against the pool, and advice", async () => {
    const { api } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Runs");
    fireEvent.click(within(await screen.findByRole("tablist", { name: "Operations" })).getByRole("tab", { name: "Work queues" }));
    const figs = (await screen.findByText("Finished · 60% completed · last 7 days")).closest("[role=group]") as HTMLElement;
    expect(within(figs).getByText("14")).toBeTruthy();
    expect(within(figs).getByText("3").className).toBe("cc-err");
    expect(within(figs).getByText("Finished · 60% completed · last 7 days")).toBeTruthy();
    const advice = await screen.findByRole("list", { name: "Advice" });
    expect(within(advice).getByText("Vendor invoices: processing is off and 4 items wait. Turn processing on in Work queues.")).toBeTruthy();
    expect(within(advice).getByText("Claims: clearing what waits within 60 minutes needs 3 runners; its pool has 1. Add runners to the pool.")).toBeTruthy();
    const table = screen.getByRole("table", { name: "Queues" });
    expect(within(within(table).getByRole("row", { name: /Claims/ })).getByText("3 of 1")).toBeTruthy();
    expect(within(within(table).getByRole("row", { name: /Vendor invoices/ })).getByText("3 h 0 min")).toBeTruthy();   // oldest waiting
    // one line per queue: processing as a pill first, the target time on hover; a row shows its details below
    const vendor = within(table).getByRole("row", { name: /Vendor invoices/ }) as HTMLTableRowElement;
    expect(within(vendor).getByText("Off").closest(".cc-pill")).toBeTruthy();
    fireEvent.click(vendor.cells[3]);
    expect(within(screen.getByRole("table", { name: "Why items failed in Vendor invoices" })).getByText("FILE.NOT_FOUND")).toBeTruthy();
    expect(within(screen.getByRole("list", { name: "Added and finished per day in Vendor invoices" })).getByText("3 added · 2 finished")).toBeTruthy();
    // Open the queue goes to its own page in Work queues
    fireEvent.keyDown(within(table).getByRole("button", { name: "Actions for Vendor invoices" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Open the queue" })); });
    expect(await screen.findByRole("dialog", { name: "Work queue Vendor invoices" })).toBeTruthy();
    expect(location.hash).toBe("#/queues?queue=q1");   // the open queue stays in the address
    location.hash = "";
  });

  it("shows Value: hours and money saved against the period before, by agent and folder in tabs, minutes saved changed in a dialog", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "repo.production"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Business");
    fireEvent.click(within(await screen.findByRole("tablist", { name: "Business" })).getByRole("tab", { name: "Value" }));
    const figs = await screen.findByRole("group", { name: "Figures" });
    expect(within(figs).getByText("Hours saved · +25% on before")).toBeTruthy();
    expect(within(figs).getByText(/7,500/)).toBeTruthy();
    expect(within(screen.getByRole("list", { name: "Advice" })).getByText(/1 agent has no minutes saved of its own and the default is 0/)).toBeTruthy();
    // By agent and By folder in one tabbed panel; a folder row shows its agents
    fireEvent.click(screen.getByRole("tab", { name: /^By folder/ }));
    const folders = screen.getByRole("table", { name: "Value by folder" });
    expect(within(folders).getByText("5×")).toBeTruthy();   // 12.5 hours saved for 2.5 hours run
    fireEvent.click(within(folders).getByText("HR"));
    const agents = screen.getByRole("table", { name: "Value by agent" });
    expect(within(agents).getAllByRole("row")).toHaveLength(2);   // the heading and Onboard
    expect(within(agents).getByText("0 (default)", { exact: false })).toBeTruthy();
    // minutes saved changed in a small dialog, from the agent's menu
    fireEvent.keyDown(within(agents).getByRole("button", { name: "Actions for Onboard" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Change savings…" }));
    const d = await screen.findByRole("dialog", { name: "Savings of Onboard" });
    fireEvent.change(within(d).getByLabelText("Minutes of manual work one successful run saves"), { target: { value: "15" } });
    fireEvent.change(within(d).getByLabelText("Runs a month expected"), { target: { value: "40" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "repo/roi", body: { path: "HR/Onboard.flow.json", minutes_saved: 15, hourly_cost: null, estimated_runs_month: 40 } }));
    expect(await screen.findByText("Saved the savings of Onboard.")).toBeTruthy();
  });

  it("shows Business > Agents dashboards: an agent's own dashboard, data profile and Compare, and a copy as one's own", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Business");   // Agents is its first tab
    const list = await screen.findByRole("table", { name: "Agents that record values" });
    const row = within(list).getByRole("row", { name: /Invoice intake/ }) as HTMLTableRowElement;
    expect(within(row).getByText("total").className).toBe("cc-chip-s is-kpi");   // KPI-marked first, in bold
    fireEvent.click(row.cells[0]);
    const page = await screen.findByRole("dialog", { name: "Business figures of Invoice intake" });
    expect(await within(page).findByText("total · total")).toBeTruthy();
    expect(within(within(page).getByRole("table", { name: "Each run's values" })).getByText("90")).toBeTruthy();
    fireEvent.click(within(page).getByRole("tab", { name: "Data profile" }));
    const profile = within(page).getByRole("table", { name: "Data profile" });
    expect(within(profile).getByText("3 of 3")).toBeTruthy();
    expect(within(profile).getByText("150")).toBeTruthy();
    fireEvent.click(within(page).getByRole("tab", { name: "Compare" }));
    expect(await within(page).findByRole("table", { name: "Compare" })).toBeTruthy();
    expect((within(page).getByLabelText("Its period") as HTMLSelectElement).value).toBe("before");   // the only agent: itself in the period before
    await act(async () => { fireEvent.click(within(page).getByRole("button", { name: "Make my own copy" })); });
    const saved = calls.find((c) => c.method === "POST" && c.route === "dashboards")!.body as { name: string; widgets: { source: string; kpi?: string; bot?: string }[] };
    expect(saved.name).toBe("Invoice intake (my copy)");
    expect(saved.widgets[0]).toMatchObject({ source: "output", kpi: "total", bot: "Finance/Invoice intake.flow.json" });
    fireEvent.click(within(page).getByRole("button", { name: "‹ Business" }));
    expect(await screen.findByRole("table", { name: "Agents that record values" })).toBeTruthy();
  });

  it("opens a page fresh from the menu, even the page already open with a detail view on it (14 Nov 2026)", async () => {
    render(<ConsoleApp api={fakeServer({ signedIn: admin }).api} />);
    await go("Users");
    fireEvent.click(await screen.findByText("admin", { selector: "td *, td" }));
    const close = await screen.findByRole("button", { name: /Close/ });
    expect(close).toBeTruthy();                                                  // the person's view is open
    const menu = screen.getByRole("navigation", { name: "One CommandCenter" });
    fireEvent.click(within(menu).getByRole("button", { name: "People" }));      // the page already open (Manage > People, 26 Nov 2026)
    await waitFor(() => expect(screen.queryByRole("button", { name: /^Close/ })).toBeNull());
    expect(screen.getByRole("table")).toBeTruthy();                             // back at the list
  });

  it("prints a dashboard, e-mails it on a schedule, and names it in the address", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Business");
    fireEvent.click(within(await screen.findByRole("tablist", { name: "Business" })).getByRole("tab", { name: "Business dashboards" }));
    expect(await screen.findByRole("article", { name: "Amount paid" })).toBeTruthy();
    expect(location.hash).toBe("#/business?tab=dashboards&dashboard=db1");   // a link to this dashboard
    fireEvent.keyDown(screen.getByRole("button", { name: "More for Finance" }), { key: "Enter" });
    expect(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Print or save as PDF" })).toBeTruthy();
    fireEvent.click(within(screen.getByRole("menu")).getByRole("menuitem", { name: "E-mail it on a schedule…" }));
    const d = await screen.findByRole("dialog", { name: "E-mail Finance on a schedule" });
    const rows = within(await within(d).findByRole("table", { name: "E-mail schedules" })).getAllByRole("row");
    expect(rows[1].textContent).toContain("Each Monday at 08:00 (UTC)");
    expect(rows[1].textContent).toContain("Failed: E-mail is not set up");
    await pickWho(d, "To", "asha", "User: admin, Asha Admin");   // found by the display name
    fireEvent.change(within(d).getByLabelText("How often"), { target: { value: "day" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Add the e-mail" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "dashboards/db1/mail", body: expect.objectContaining({ recipients: "user:admin", every: "day", at_time: "08:00" }) }));
    location.hash = "";
  });

  it("shows Agents on one page: Public on the left, Private on the right for people who build agents", async () => {
    render(<ConsoleApp api={fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "repo.checkin"] } as typeof admin }).api} />);
    await go("Agents");
    const where = await screen.findByRole("tablist", { name: "Where" });
    expect(within(where).getAllByRole("tab").map((t) => t.textContent)).toEqual(["Public", "Private"]);
    // fix list 27 Nov, item 3b (P1): Private opens in this page, in the console's frame, not as Studio's own page
    await waitFor(() => expect(within(where).getByRole("tab", { name: "Private" }).tagName).toBe("BUTTON"));
    // fix list 27 Nov, item 4: the Folders pane folds to a strip and back, and the page remembers it
    fireEvent.click(screen.getByRole("button", { name: "Hide folders" }));
    expect(screen.getByRole("navigation", { name: "Folders" }).className).toContain("ui-panel-strip");
    fireEvent.click(screen.getByRole("button", { name: "Show folders" }));
    expect(screen.getByRole("navigation", { name: "Folders" }).className).toContain("cc-tree-pane");
    const create = screen.getByRole("button", { name: "Create" });
    await act(async () => { create.focus(); fireEvent.keyDown(create, { key: "ArrowDown" }); });
    expect(await screen.findByRole("menuitem", { name: /^New agent/ })).toBeTruthy();   // made in Private (#private/new)
    cleanup();
    render(<ConsoleApp api={fakeServer({ signedIn: viewer }).api} />);   // no right to build agents: Private is shown, off
    await go("Agents");
    expect(within(await screen.findByRole("tablist", { name: "Where" })).getByRole("tab", { name: "Private" }).getAttribute("aria-disabled")).toBe("true");
    expect(screen.queryByRole("button", { name: "Create" })).toBeNull();   // nothing a viewer may create
  });

  it("opens Create trigger for an agent and event from OneAgentStudio's command list", async () => {
    location.hash = "#/triggers?new=email&bot=" + encodeURIComponent("Finance/Invoice intake.flow.json");
    render(<ConsoleApp api={fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "triggers.view", "triggers.manage"] } as typeof admin }).api} />);
    const d = await screen.findByRole("dialog", { name: /trigger/i });
    expect(within(d).getByDisplayValue("New email (IMAP mailbox)")).toBeTruthy();
    location.hash = "";
  });

  it("opens a click trigger with the element captured in OneAgentStudio filled in, and offers key-press triggers", async () => {
    location.hash = "#/triggers?" + new URLSearchParams({ new: "mouse_clicked", bot: "Finance/Invoice intake.flow.json", window: "Invoice - ERP", process: "erp.exe",
      element_name: "Submit", element_type: "Button", automation_id: "btnSubmit", unknown: "ignored" }).toString();
    render(<ConsoleApp api={fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "triggers.view", "triggers.manage"] } as typeof admin }).api} />);
    const d = await screen.findByRole("dialog", { name: /trigger/i });
    expect(within(d).getByDisplayValue("Mouse click on an element or window")).toBeTruthy();
    expect((within(d).getByLabelText("Window title pattern") as HTMLInputElement).value).toBe("Invoice - ERP");
    expect((within(d).getByLabelText("Element type (optional)") as HTMLInputElement).value).toBe("Button");
    expect((within(d).getByLabelText("Automation id (optional)") as HTMLInputElement).value).toBe("btnSubmit");
    expect((within(d).getByLabelText("Mouse button (left, right, middle or any)") as HTMLInputElement).value).toBe("left");
    expect(within(d).getByRole("option", { name: "Key pressed in a window" })).toBeTruthy();
    expect(within(d).getByText(/never screen contents/)).toBeTruthy();
    location.hash = "";
    fireEvent.change(within(d).getByLabelText("Event"), { target: { value: "key_pressed" } });
    expect(within(d).getByText(/Typed text is never recorded/)).toBeTruthy();
    expect((within(d).getByLabelText("Ignore repeats within (milliseconds)") as HTMLInputElement).value).toBe("500");
  });

  it("moves through a list with the keys, opens a row with Enter, and shows the shortcuts with ?", async () => {
    render(<ConsoleApp api={fakeServer({ signedIn: admin }).api} />);
    await go("Business");
    const list = await screen.findByRole("table", { name: "Agents that record values" });
    const main = document.querySelector("main")!;
    fireEvent.keyDown(main, { key: "/" });   // the list's search
    expect(document.activeElement).toBe(screen.getByLabelText("Search agents"));
    fireEvent.keyDown(document.activeElement!, { key: "ArrowDown" });   // the first row
    const row = within(list).getAllByRole("row")[1];
    expect(document.activeElement).toBe(row);
    fireEvent.keyDown(row, { key: "Enter" });
    expect(await screen.findByRole("dialog", { name: "Business figures of Invoice intake" })).toBeTruthy();
    // ? (not in a text field) shows every shortcut of the console
    fireEvent.keyDown(document.body, { key: "?", shiftKey: true });
    const d = await screen.findByRole("dialog", { name: "Keyboard shortcuts" });
    expect(within(within(d).getByRole("region", { name: "Lists" })).getByText("Go to the list's search")).toBeTruthy();
  });

  it("shows Dashboards with widgets made in a form: ready-made ones, a pie of the largest parts, a CSV per widget, copies and deletes", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Business");
    fireEvent.click(within(await screen.findByRole("tablist", { name: "Business" })).getByRole("tab", { name: "Business dashboards" }));
    expect(await screen.findByText("Yours · shared with role:viewer")).toBeTruthy();
    expect(within(await screen.findByRole("article", { name: "Amount paid" })).getByText("1,200")).toBeTruthy();
    expect(screen.getByRole("img", { name: "Runs per day: from 3 (2026-10-29) to 5 (2026-10-30)" })).toBeTruthy();
    const parts = screen.getByRole("list", { name: "Parts of By category" });
    expect(within(parts).getAllByRole("listitem").map((li) => li.textContent)).toEqual(["rent50 · 33%", "food40 · 27%", "travel30 · 20%", "Others30 · 20%"]);
    expect(within(screen.getByRole("article", { name: "Broken" })).getByText("No KPI nope")).toBeTruthy();
    const made: string[] = [];
    URL.createObjectURL = (() => { made.push("csv"); return "blob:x"; }) as typeof URL.createObjectURL;
    fireEvent.click(screen.getByRole("button", { name: "CSV of Amount paid" }));
    expect(made).toEqual(["csv"]);

    fireEvent.click(screen.getByRole("button", { name: "New dashboard" }));
    const d = await screen.findByRole("dialog", { name: "New dashboard" });
    fireEvent.change(within(d).getByLabelText("Start from"), { target: { value: "ops" } });
    expect(within(within(d).getByRole("table", { name: "Widgets" })).getAllByRole("row")).toHaveLength(4);
    fireEvent.click(within(d).getByRole("button", { name: "Add a widget" }));
    const w = await screen.findByRole("dialog", { name: "Widget" });
    fireEvent.change(within(w).getByLabelText("Show as"), { target: { value: "pie" } });
    fireEvent.change(within(w).getByLabelText("Figure from"), { target: { value: "kpi" } });
    fireEvent.change(within(w).getByLabelText("Business figure"), { target: { value: "amount" } });
    fireEvent.change(within(w).getByLabelText("Split by"), { target: { value: "value" } });
    fireEvent.change(within(w).getByLabelText("The value of"), { target: { value: "category" } });
    fireEvent.click(within(w).getByRole("button", { name: "Done" }));
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    const saved = calls.find((c) => c.method === "POST" && c.route === "dashboards");
    expect(saved?.body).toEqual(expect.objectContaining({ name: "Operations at a glance", shared_with: [] }));
    expect((saved?.body as { widgets: unknown[] }).widgets[4]).toEqual({ type: "pie", source: "kpi", days: 30, kpi: "amount", agg: "sum", group: "value", by: "category" });

    fireEvent.change(await screen.findByRole("combobox", { name: "Dashboard" }), { target: { value: "db2" } });
    expect(await screen.findByText("Made by vic · shared with *")).toBeTruthy();
    const more = async (board: string, item: string) => {
      fireEvent.keyDown(screen.getByRole("button", { name: "More for " + board }), { key: "Enter" });
      const m = await screen.findByRole("menu");
      fireEvent.click(within(m).getByRole("menuitem", { name: item }));
      return m;
    };
    fireEvent.keyDown(screen.getByRole("button", { name: "More for Ops board" }), { key: "Enter" });
    expect(within(await screen.findByRole("menu")).queryByRole("menuitem", { name: "Edit" })).toBeNull();   // only its maker changes it
    fireEvent.click(within(screen.getByRole("menu")).getByRole("menuitem", { name: "Copy as mine" }));
    const c = await screen.findByRole("dialog", { name: "Copy Ops board" });
    expect((within(c).getByLabelText("Name") as HTMLInputElement).value).toBe("Ops board (copy)");
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Save" })); });
    expect(calls.filter((x) => x.method === "POST" && x.route === "dashboards")).toHaveLength(2);

    fireEvent.change(screen.getByRole("combobox", { name: "Dashboard" }), { target: { value: "db1" } });
    await more((screen.getByRole("combobox", { name: "Dashboard" }) as HTMLSelectElement).selectedOptions[0].textContent!, "Delete…");
    const ask = screen.getByRole("alert");
    expect(ask.textContent).toMatch(/^Delete the dashboard /);
    expect(calls.some((x) => x.method === "DELETE")).toBe(false);
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Delete" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "DELETE", route: "dashboards/db1" }));
  });

  it("exports, promotes and imports agents, keeps the code analysis policy and an agent's findings, and the files of a folder", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "repo.checkin", "repo.delete", "lifecycle.export", "lifecycle.import"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Agents");
    const agentsList = await screen.findByRole("table", { name: "Agents list" });
    expect(await within(agentsList).findAllByRole("button", { name: /^Actions for / })).not.toHaveLength(0);
    const made: string[] = [];
    URL.createObjectURL = (() => { made.push("file"); return "blob:x"; }) as typeof URL.createObjectURL;

    // export two agents, then promote them to another One CommandCenter
    fireEvent.keyDown(screen.getAllByRole("button", { name: "Manage" }).find((b) => !b.closest("nav"))!, { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Export or promote" }));
    const ex = await screen.findByRole("dialog", { name: "Export or promote agents" });
    const pick = await within(ex).findByRole("group", { name: "Agents to export" });
    // the repository's folder tree (item 1, docs/research/input-help-check.md): a folder's box ticks all its agents
    const tree = within(pick).getByRole("tree", { name: "Agents and folders" });
    const finance = within(tree).getByLabelText("All of Finance") as HTMLInputElement;
    fireEvent.click(finance);
    const financeRow = finance.closest("[role=treeitem]") as HTMLElement;
    const inFinance = Number(/(\d+) agents?/.exec(financeRow.textContent ?? "")![1]);
    expect(inFinance).toBeGreaterThan(0);
    expect(within(ex).getByText(inFinance + " ticked")).toBeTruthy();
    fireEvent.click(finance);
    expect(within(ex).getByText("0 ticked")).toBeTruthy();
    // searching narrows the tree to the matches
    fireEvent.change(within(ex).getByLabelText("Search agents to export"), { target: { value: "zzz-no-such-agent" } });
    expect(within(pick).getByText("No agents match.")).toBeTruthy();
    fireEvent.change(within(ex).getByLabelText("Search agents to export"), { target: { value: "" } });
    fireEvent.click(within(pick).getByLabelText(/^Invoice intake/));
    if (inFinance > 1) expect((within(pick).getByLabelText("All of Finance") as HTMLInputElement).indeterminate).toBe(true);
    fireEvent.click(within(ex).getByRole("button", { name: "Promote to another One CommandCenter" }));
    await screen.findByText(/No address is listed yet/);
    expect(within(ex).queryByLabelText("Its address")).toBeNull();
    promotionTargets = ["https://cc-test.example.com", "https://cc-prod.example.com"];
    fireEvent.click(within(ex).getByRole("button", { name: "Promote to another One CommandCenter" }));
    fireEvent.click(within(ex).getByRole("button", { name: "Promote to another One CommandCenter" }));
    fireEvent.change(await within(ex).findByLabelText("Its address"), { target: { value: "https://cc-prod.example.com" } });
    fireEvent.change(within(ex).getByLabelText("Its API key (vault reference)"), { target: { value: "Prod/cc-key/token" } });
    fireEvent.change(within(ex).getByLabelText("If an agent is already there"), { target: { value: "overwrite" } });
    await act(async () => { fireEvent.click(within(ex).getByRole("button", { name: "Promote" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "lifecycle/promote", body: { paths: ["Finance/Invoice intake.flow.json"], version: "production",
      include_dependencies: true, target_url: "https://cc-prod.example.com", api_key_ref: "Prod/cc-key/token", conflict: "overwrite", production: false } }));
    expect(within(within(ex).getByRole("table", { name: "Promotion results" })).getByText("New version")).toBeTruthy();
    await act(async () => { fireEvent.click(within(ex).getByRole("button", { name: "Download bundle" })); });
    expect(made).toEqual(["file"]);
    expect(await screen.findByText("Exported 1 agent to a bundle file.")).toBeTruthy();

    // import: what the bundle holds and where each agent goes, before anything happens
    fireEvent.keyDown(screen.getAllByRole("button", { name: "Manage" }).find((b) => !b.closest("nav"))!, { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Import" }));
    const im = await screen.findByRole("dialog", { name: "Import agents" });
    const bundle = { format: "ooa.bundle", exported_by: "vic", agents: [{ path: "Finance/Invoice intake.flow.json", version: 3, production: true }, { path: "Shared/Read PDF.flow.json", version: 1, included_as: "dependency" }] };
    const file = new File([JSON.stringify(bundle)], "agents.ooabundle.json", { type: "application/json" });
    Object.defineProperty(file, "text", { value: () => Promise.resolve(JSON.stringify(bundle)) });
    await act(async () => { fireEvent.change(within(im).getByLabelText("Bundle file"), { target: { files: [file] } }); });
    const inside = await within(im).findByRole("table", { name: "In the bundle" });
    expect(within(inside).getByText("Yes: skipped")).toBeTruthy();   // Invoice intake is here already
    expect(within(inside).getByText("Called by another")).toBeTruthy();
    // the target folder is chosen from the tree, or typed (a new name makes the folder)
    fireEvent.click(within(im).getByRole("button", { name: "Choose…" }));
    const folders = await within(im).findByRole("tree", { name: "Folders" });
    fireEvent.click(within(folders).getByText("Finance"));
    expect((within(im).getByLabelText("Put them under folder") as HTMLInputElement).value).toBe("Finance");
    fireEvent.change(within(im).getByLabelText("Put them under folder"), { target: { value: "Imported" } });
    expect(within(inside).getByText("Imported/Shared/Read PDF.flow.json")).toBeTruthy();
    await act(async () => { fireEvent.click(within(im).getByRole("button", { name: "Import" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "lifecycle/import", body: { bundle, conflict: "skip", production: false, target_folder: "Imported" } }));
    expect(await screen.findByText("Imported 2 agents.")).toBeTruthy();
    fireEvent.click(within(im).getByRole("button", { name: "Done" }));

    // the code analysis policies moved to Manage > Policies; the Manage menu points there
    fireEvent.keyDown(screen.getAllByRole("button", { name: "Manage" }).find((b) => !b.closest("nav"))!, { key: "Enter" });
    expect(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /Code analysis policies/ })).toBeTruthy();
    fireEvent.keyDown(within(screen.getByRole("menu")).getAllByRole("menuitem")[0], { key: "Escape" });

    // an agent's own findings, analysed again
    fireEvent.click(within(screen.getByRole("table", { name: "Agents list" })).getByText("Invoice intake"));
    const d = await screen.findByRole("dialog", { name: "Invoice intake" });
    fireEvent.click(within(d).getByRole("tab", { name: "Findings" }));
    expect(within(await within(d).findByRole("table", { name: "Findings" })).getByText("212 steps; the most allowed is 200")).toBeTruthy();
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Analyse again" })); });
    expect(within(d).getByText("No errors")).toBeTruthy();
    fireEvent.click(within(d).getByRole("button", { name: /close/i }));

    // the files of the Finance folder (not those of its subfolders): upload, download, delete
    fireEvent.click(within(screen.getByRole("navigation", { name: "Folders" })).getByRole("button", { name: /^Finance/ }));
    const files = await screen.findByRole("table", { name: "Files" });
    expect(within(files).getByText("rates.xlsx")).toBeTruthy();
    expect(within(files).queryByText("codes.csv")).toBeNull();
    expect(within(files).getByRole("link", { name: "Download" }).getAttribute("href")).toBe("/api/repo/files/content?path=Finance%2Frates.xlsx");
    await act(async () => { fireEvent.change(screen.getByLabelText("File to upload"), { target: { files: [new File(["x"], "rates.xlsx")] } }); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "repo/files" }));
    expect(await screen.findByText("Uploaded Finance/rates.xlsx (version 3).")).toBeTruthy();
    fireEvent.click(within(files).getByRole("button", { name: "Delete" }));
    await act(async () => { fireEvent.click(within(files).getByRole("button", { name: "Delete" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "DELETE", route: "repo/files" }));
  });

  it("shows the frame of the design plan's step 1: where you are, one search, open alerts, help; a menu that finds a page, keeps one section open and collapses from the bottom", async () => {
    location.hash = "";
    render(<ConsoleApp api={fakeServer({ signedIn: admin }).api} />);
    // Console A (13 Nov 2026): where you are is a line above the page title, not in the top bar; a person lands on Build > Agents
    expect((await screen.findByRole("link", { name: "Open alerts: 1" })).getAttribute("href")).toBe("#/alerts");
    expect((await screen.findByRole("navigation", { name: "You are here" })).textContent).toBe("Build›Agents");
    // fix list 27 Nov round 2, item 1 (A2): the round ‹, the logo (white lettering, no plate) and the product's name; no company name in the bar
    expect(document.querySelector(".cc-top .st-brand")!.textContent).toBe("One CommandCenter");
    expect(within(document.querySelector(".cc-top .st-brand") as HTMLElement).getByAltText("ONEOFFICEAUTOMATION").className).toBe("st-brand-logo");
    expect(document.querySelector(".cc-top .st-brand .st-menu-round")).toBeTruthy();   // the same round button as at the menu's foot
    expect(document.querySelector(".st-company, .st-brand-plate")).toBeNull();
    // the account: the person's initials in a badge, then their name
    const account = screen.getByRole("button", { name: "Account: " + admin.display_name });
    expect(account.querySelector(".cc-user-badge")!.textContent).toBe(initials(admin.display_name));
    expect(account.querySelector(".cc-user-name")!.textContent).toBe(admin.display_name);
    await go("Users");
    await waitFor(() => expect(screen.getByRole("navigation", { name: "You are here" }).textContent).toBe("Manage›People›Users"));   // section › menu entry › page (27 Nov 2026)
    const menu = screen.getByRole("navigation", { name: "One CommandCenter" });
    // 26 Nov 2026: Users, Roles and Teams are one entry, People, with the three pages as tabs above the page
    expect(within(menu).getByRole("button", { name: "People" }).getAttribute("aria-current")).toBe("page");
    const people = screen.getByRole("navigation", { name: "People" });
    fireEvent.click(within(people).getByRole("button", { name: "Roles" }));
    await waitFor(() => expect(screen.getByRole("navigation", { name: "You are here" }).textContent).toBe("Manage›People›Roles"));
    // item 2: the section of the page on screen folds from its heading like the others, and opens again when a page in it is chosen
    const adminHead = within(menu).getByRole("button", { name: "Manage" });
    fireEvent.click(adminHead);
    expect(adminHead.getAttribute("aria-expanded")).toBe("false");
    expect(within(menu).queryByRole("button", { name: "People" })).toBeNull();
    fireEvent.click(adminHead);
    expect(adminHead.getAttribute("aria-expanded")).toBe("true");
    // option B still holds in Run: a group's entry is current on any of its pages, and its pages are tabs above the page
    await go("Schedules");
    const scheduling = screen.getByRole("navigation", { name: "Start agents" });
    expect(within(scheduling).getAllByRole("button").map((b) => b.textContent)).toEqual(["Schedules", "Triggers", "Agent APIs", "Upcoming runs"]);
    expect(within(menu).getByRole("button", { name: "Start agents" }).getAttribute("aria-current")).toBe("page");
    expect(within(menu).queryByRole("button", { name: "Triggers" })).toBeNull();   // pages are tabs, not menu entries
    expect(within(menu).queryByText("Favourites")).toBeNull();   // taken out on 1 Nov 2026
    // round 3 (T1): the menu folds from ☰ on the top bar; its edge still sets the width; since 27 Nov 2026 a round ‹ at its foot folds it too
    const foot = within(menu).getByRole("button", { name: "Collapse menu" });
    fireEvent.click(foot);
    expect(menu.className).toContain("is-mini");
    expect(within(document.querySelector(".cc-top") as HTMLElement).getByRole("button", { name: "Expand menu" }).getAttribute("aria-expanded")).toBe("false");   // the ☰ follows
    fireEvent.click(within(menu).getByRole("button", { name: "Expand menu" }));
    expect(menu.className).not.toContain("is-mini");
    expect(within(menu).queryByRole("group", { name: "Menu width" })).toBeNull();
    expect(menu.style.width).toBe("232px");
    const fold = within(document.querySelector(".cc-top") as HTMLElement).getByRole("button", { name: "Collapse menu" });
    expect(fold.getAttribute("aria-expanded")).toBe("true");
    fireEvent.click(fold);
    expect(menu.className).toContain("is-mini");
    fireEvent.click(within(document.querySelector(".cc-top") as HTMLElement).getByRole("button", { name: "Expand menu" }));
    expect(menu.className).not.toContain("is-mini");
    expect(screen.getByRole("separator", { name: "Menu width" })).toBeTruthy();   // the edge can be dragged too
    fireEvent.change(within(menu).getByLabelText("Find a page"), { target: { value: "queue" } });
    const found = within(menu).getByRole("list", { name: "Pages found" });
    expect(within(found).getAllByRole("button").map((b) => b.textContent)).toEqual(["Work queuesRun"]);
    fireEvent.click(within(found).getByRole("button", { name: /^Work queues/ }));
    await waitFor(() => expect(screen.getByRole("navigation", { name: "You are here" }).textContent).toBe("Run›Work queues"));

    // one search: pages and agents; an agent opens the repository searched for it
    const search = screen.getByLabelText("Search pages and agents");
    fireEvent.focus(search);
    fireEvent.change(search, { target: { value: "invoice" } });
    // G5: the results are a list the arrow keys move through; an agent opens the repository searched for it
    const results = await screen.findByRole("listbox", { name: "Search results" });
    fireEvent.click(await within(results).findByRole("option", { name: /^Invoice intake/ }));
    expect(location.hash).toBe("#/automation?q=Invoice%20intake");
    fireEvent.focus(search);
    fireEvent.change(search, { target: { value: "audit" } });
    fireEvent.click(within(await screen.findByRole("listbox", { name: "Search results" })).getByRole("option", { name: /^Audit trail/ }));
    await waitFor(() => expect(screen.getByRole("navigation", { name: "You are here" }).textContent).toBe("Manage›Security›Audit trail"));
    location.hash = "";
  });

  it("shows Runners: search in a chosen field, filters, settings for selected runners, out of service, details, pools", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "devices.manage", "pools.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Runner machines");
    const list = await screen.findByRole("table", { name: "Runners list" });
    expect(await within(list).findByText("Runner B")).toBeTruthy();
    expect(within(list).getByText("Finance pool")).toBeTruthy();
    expect(screen.getByText(/of 2 available \(.*offline/)).toBeTruthy();   // run review R16: counted by the state each row shows
    expect(within(list).getByRole("button", { name: "Actions for Runner B" })).toBeTruthy();   // the list pattern: a menu per row
    // the first columns are what an operator watches; the rest wait in Columns, and the version says when an update is out
    expect(within(list).queryByRole("columnheader", { name: "Platform" })).toBeNull();
    expect(within(list).queryByRole("columnheader", { name: "Program" })).toBeNull();
    expect(within(within(list).getByText("Runner B").closest("tr")!).getByText(/update available/)).toBeTruthy();
    expect(screen.queryByRole("toolbar", { name: "Runner actions" })).toBeNull();   // the bar shows only while runners are ticked
    // search in a chosen field, then a status filter
    fireEvent.change(screen.getByLabelText("Search in"), { target: { value: "os" } });
    fireEvent.change(screen.getByLabelText("Search runners"), { target: { value: "server" } });
    await waitFor(() => expect(within(list).queryByText("Runner A")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "Clear all" }));
    chooseIn("Status", "Online");
    await waitFor(() => expect(within(list).queryByText("Runner B")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "Clear all" }));
    // settings for the selected runners: only what is chosen changes
    fireEvent.click(await within(list).findByLabelText("Select Runner B"));
    fireEvent.click(screen.getByRole("button", { name: "Update settings" }));
    const settings = await screen.findByRole("dialog", { name: "Update 1 runner" });
    fireEvent.change(within(settings).getByLabelText("Log level"), { target: { value: "warning" } });
    await act(async () => { fireEvent.click(within(settings).getByRole("button", { name: "Save" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PATCH", route: "devices", body: { ids: ["d2"], log_level: "warning" } }));
    // above its CPU limit: busy, taking no new work
    expect(within(list).getByText("Busy")).toBeTruthy();
    // maintenance: no new work; the runs going on now are stopped, or finish
    fireEvent.click(await within(list).findByLabelText("Select Runner B"));
    fireEvent.click(screen.getByRole("button", { name: "Maintenance" }));
    const mt = await screen.findByRole("dialog", { name: "Maintenance" });
    fireEvent.click(within(mt).getByLabelText(/Stop the runs going on now/));
    await act(async () => { fireEvent.click(within(mt).getByRole("button", { name: "Start maintenance" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "devices/maintenance", body: { ids: ["d2"], mode: "stop" } }));
    expect(await screen.findByText("Maintenance on 1 runner; stopping 1 run.")).toBeTruthy();
    fireEvent.click(await within(list).findByLabelText("Select Runner B"));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Disable" })); });
    // run review R23: one call for all the selected runners, a result for each
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "devices/enabled", body: { ids: ["d2"], enabled: false } }));
    expect(await screen.findByText("Disabled 1 of 1 runner.")).toBeTruthy();
    // a runner's details by topic
    fireEvent.click(within(list).getByText("Runner B"));
    const details = await screen.findByRole("dialog", { name: "Runner Runner B" });
    expect(within(details).getByText(/Temporary: removed by itself/)).toBeTruthy();
    expect(within(details).getByText("Update available")).toBeTruthy();
    // its logs on request
    const logs = within(details).getByRole("region", { name: "Logs" });
    await act(async () => { fireEvent.click(within(logs).getByRole("button", { name: "Collect logs" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "devices/d2/logs" }));
    expect(await within(logs).findByRole("button", { name: "Download logs" })).toBeTruthy();
    expect(within(details).getByRole("region", { name: "Screen" })).toBeTruthy();
    fireEvent.change(within(details).getByLabelText("Nickname"), { target: { value: "Night shift" } });
    await act(async () => { fireEvent.click(within(details).getByRole("button", { name: "Save details" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PATCH", route: "devices/d2", body: { nickname: "Night shift", description: "" } }));
    fireEvent.click(within(details).getByRole("button", { name: "Close" }));
    // a pool made from the selected runners
    fireEvent.click(await within(list).findByLabelText("Select Runner A"));
    fireEvent.click(screen.getByRole("button", { name: "Make a pool" }));
    const pool = await screen.findByRole("dialog", { name: "New runner pool" });
    expect((within(pool).getByLabelText(/Runner A/) as HTMLInputElement).checked).toBe(true);
    fireEvent.change(within(pool).getByLabelText("Name"), { target: { value: "HR pool" } });
    // run review R20: the users are picked from the roles
    const usersBox = within(pool).getByRole("combobox", { name: /^Users/ });
    fireEvent.focus(usersBox);
    fireEvent.change(usersBox, { target: { value: "bot_run" } });
    fireEvent.mouseDown(await within(pool).findByRole("option", { name: /^Role: bot_runner/ }));
    await act(async () => { fireEvent.click(within(pool).getByRole("button", { name: "Save" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "pools", body: { name: "HR pool", description: "", devices: ["d1"], owners: [], consumers: ["bot_runner"], when_none: "wait", distribution: "least_busy" } }));
    fireEvent.click(screen.getByRole("tab", { name: /Runner pools/ }));
    const pools = await screen.findByRole("table", { name: "Runner pools list" });
    expect(within(pools).getByText((_, el) => el?.tagName === "TD" && el.textContent === "0 of 1 · 1 busy")).toBeTruthy();   // R16: Runner A is over its limits
    expect(within(pools).getByText("1 runner").getAttribute("title")).toBe("Runner A");   // counted, named on hover
    fireEvent.keyDown(within(pools).getByRole("button", { name: "Actions for Finance pool" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Show its runners" }));
    expect((await screen.findByRole("button", { name: "Pool: Finance pool" }))).toBeTruthy();
  });

  it("asks the server once at start, with its own client: no request loop", async () => {
    const { calls, api } = fakeServer({ signedIn: admin });
    const real = globalThis.fetch;
    // the console's own client (no api given) uses the page's fetch
    globalThis.fetch = ((url: string, init?: RequestInit) => (api as unknown as { fetcher: typeof fetch }).fetcher(url, init ?? {})) as typeof fetch;
    try {
      render(<ConsoleApp />);
      expect(await screen.findByRole("navigation", { name: "One CommandCenter" })).toBeTruthy();
      await new Promise((r) => setTimeout(r, 300));
      expect(calls.filter((c) => c.route === "auth/me").length).toBe(1);
      expect(calls.filter((c) => c.route === "dashboard").length).toBeLessThanOrEqual(1);
    } finally { globalThis.fetch = real; }
  });

  it("shows Users: filters, enable or disable selected, details with Unlock, create with a one-time password", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Users");
    const list = await screen.findByRole("table", { name: "Users list" });
    expect(await within(list).findByText("Locked")).toBeTruthy();
    expect(within(list).getAllByText("Agent operator").length).toBeGreaterThan(0);   // roles by their names, one chip each
    expect(within(list).getByText("Runner A")).toBeTruthy();              // the default runner
    expect(screen.queryByRole("toolbar", { name: "User actions" })).toBeNull();   // the bulk bar shows only while rows are ticked
    expect(screen.getByText(/^1–\d+ of \d+$/)).toBeTruthy();            // the pager under the table
    chooseIn("Status", "Disabled");
    await waitFor(() => expect(within(list).queryByText("vic")).toBeNull());
    fireEvent.click(within(list).getByLabelText("Select old"));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Enable" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PATCH", route: "users/u3", body: { enabled: true } }));
    expect(await screen.findByText("Enabled 1 user.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Clear all" }));
    // a person opens as their own page: Details (general details, roles), then Sign-in and security
    fireEvent.click(await within(list).findByText("vic"));
    const d = await screen.findByRole("dialog", { name: "User vic" });
    expect(screen.queryByRole("table", { name: "Users list" })).toBeNull();
    await within(d).findByLabelText("E-mail");
    fireEvent.change(within(d).getByLabelText("E-mail"), { target: { value: "vic@example.com" } });
    fireEvent.click(within(d).getByLabelText("Agent builder"));
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save changes" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PATCH", route: "users/u2", body: { email: "vic@example.com", further_roles: ["bot_runner", "bot_creator"] } }));
    fireEvent.click(within(d).getByRole("tab", { name: "Sign-in and security" }));
    expect(await within(d).findByText(/finance/)).toBeTruthy();   // their teams
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Unlock" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "users/u2/unlock" }));
    // a reset asks first
    fireEvent.click(within(d).getByRole("button", { name: "Reset password…" }));
    expect(within(d).getByRole("alert").textContent).toContain("Reset the password of vic?");
    expect(calls.some((c) => c.route === "users/u2/reset-password")).toBe(false);
    // manage review P2: a reason is required first
    expect((within(within(d).getByRole("alert")).getByRole("button", { name: "Reset" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(within(d).getByRole("alert")).getByLabelText("Reason"), { target: { value: "Ticket 7" } });
    await act(async () => { fireEvent.click(within(within(d).getByRole("alert")).getByRole("button", { name: "Reset" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "users/u2/reset-password", body: { reason: "Ticket 7" } }));
    expect(within(await screen.findByRole("dialog", { name: "Temporary password for vic" })).getByText("Reset-4k2")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Done" }));
    fireEvent.click(within(d).getByRole("button", { name: "Close" }));
    // create a user: the temporary password is shown once
    fireEvent.click(screen.getByRole("button", { name: "Create user" }));
    const c = await screen.findByRole("dialog", { name: "Create user" });
    fireEvent.change(within(c).getByLabelText(/User name/), { target: { value: "ravi" } });
    fireEvent.change(within(c).getByLabelText("Main role"), { target: { value: "bot_creator" } });
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create user" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "users", body: { username: "ravi", display_name: "", role: "bot_creator" } }));
    expect(within(await screen.findByRole("dialog", { name: "Temporary password for ravi" })).getByText("Temp-9x7")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Done" }));
    // the row menu: the same actions as the details, from the list
    const users = screen.getByRole("table", { name: "Users list" });
    fireEvent.keyDown(within(users).getByRole("button", { name: "Actions for vic" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Reset two-step sign-in…" }));
    expect(screen.getByRole("alert").textContent).toContain("Reset two-step sign-in for vic?");
    fireEvent.change(within(screen.getByRole("alert")).getByLabelText("Reason"), { target: { value: "Lost phone" } });
    await act(async () => { fireEvent.click(within(screen.getByRole("alert")).getByRole("button", { name: "Reset" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "users/u2/reset-mfa", body: { reason: "Lost phone" } }));
  });

  it("shows Roles in the list pattern: kinds, a permission matrix by area, built-in roles read-only and copied, custom roles saved and deleted", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Roles");
    const list = await screen.findByRole("table", { name: "Roles list" });
    expect(await within(list).findByText("Agent operator")).toBeTruthy();
    expect(within(list).getAllByText("Built-in")).toHaveLength(4);
    expect(within(list).getAllByRole("img", { name: "Built-in" })).toHaveLength(4);   // a lock, no tick box
    expect(within(list).getByText("Runs agents and works on queue items")).toBeTruthy();
    expect(within(list).getByText("3 of 6", { exact: false })).toBeTruthy();
    expect(screen.getByText("4 built-in · 1 custom")).toBeTruthy();
    expect(screen.queryByRole("toolbar", { name: "Role actions" })).toBeNull();   // only while custom roles are ticked
    fireEvent.change(screen.getByLabelText("Grants"), { target: { value: "audit.view" } });
    await waitFor(() => expect(within(list).queryByText("Agent operator")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "Clear filters" }));
    // a built-in role is read-only; copying it starts a new role with its permissions
    fireEvent.click(await within(list).findByText("Agent operator"));
    const b = await screen.findByRole("dialog", { name: "Built-in role Agent operator" });
    expect((within(b).getByLabelText("Start runs") as HTMLInputElement).disabled).toBe(true);
    expect(screen.queryByRole("table", { name: "Roles list" })).toBeNull();   // a role opens as its own page
    expect(within(b).queryByRole("group", { name: "All or none in Runs" })).toBeNull();
    fireEvent.click(within(b).getByRole("tab", { name: "Held by (2)" }));
    const held = within(b).getByRole("table", { name: "Held by" });
    expect(within(held).getAllByRole("row").slice(1).map((tr) => tr.textContent)).toEqual(["VIvic", "OLold"]);
    fireEvent.click(within(b).getByRole("button", { name: "Copy as a new role" }));
    const c = await screen.findByRole("dialog", { name: "Create role" });
    expect((within(c).getByLabelText("Start runs") as HTMLInputElement).checked).toBe(true);
    expect((within(c).getByLabelText("Start from") as HTMLSelectElement).value).toBe("bot_runner");
    expect(within(c).getByText("No high-risk permissions")).toBeTruthy();
    fireEvent.change(within(c).getByLabelText(/^Name/), { target: { value: "night_runner" } });
    fireEvent.click(within(c).getByLabelText("Check in agents"));
    // a high-risk permission is counted, then All / None per area
    fireEvent.click(within(c).getByLabelText(/^Manage users and roles/));
    expect(within(c).getByText("1 high-risk permission")).toBeTruthy();
    fireEvent.click(within(within(c).getByRole("group", { name: "All or none in Administration" })).getByRole("button", { name: "None" }));
    expect(within(c).getByText("No high-risk permissions")).toBeTruthy();
    // Find a permission narrows the matrix
    fireEvent.change(within(c).getByLabelText("Find a permission"), { target: { value: "audit" } });
    expect(within(c).queryByLabelText("Start runs")).toBeNull();
    fireEvent.change(within(c).getByLabelText("Find a permission"), { target: { value: "" } });
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create role" })); });
    // manage review P7: a new role is created (a name in use is refused, not overwritten)
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "roles",
      body: { name: "night_runner", description: "Copy of Agent operator", permissions: ["repo.view", "runs.view", "runs.start", "repo.checkin"] } }));
    // custom roles can be selected and deleted from the bar that shows while they are ticked; deleting asks first
    const roles = await screen.findByRole("table", { name: "Roles list" });
    fireEvent.click(await within(roles).findByLabelText("Select auditor"));
    const bar = screen.getByRole("toolbar", { name: "Role actions" });
    fireEvent.click(within(bar).getByRole("button", { name: "Delete" }));
    const ask = screen.getByRole("alert");
    expect(ask.textContent).toContain("Delete auditor?");
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Delete" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "DELETE", route: "roles/auditor" }));
    // a person in Held by opens on their page in Users
    fireEvent.click(await within(screen.getByRole("table", { name: "Roles list" })).findByText("Agent operator"));
    fireEvent.click(await screen.findByRole("tab", { name: "Held by (2)" }));
    await act(async () => { fireEvent.click(within(screen.getByRole("table", { name: "Held by" })).getByText("vic")); });
    expect(await screen.findByRole("dialog", { name: "User vic" })).toBeTruthy();
    expect(location.hash).toBe("#/users");
    location.hash = "";
  });

  it("shows Teams: leads, members and where each team is used; members changed, a team created", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Teams");
    const list = await screen.findByRole("table", { name: "Teams list" });
    expect(await within(list).findByText("agent folder Finance, vault folder Bank")).toBeTruthy();
    expect(within(list).getByText("team:finance")).toBeTruthy();
    expect(screen.getByText("2 teams · 2 people in them")).toBeTruthy();   // the list pattern: a count, a ⋯ menu per row
    expect(within(list).getByRole("button", { name: "Actions for ops" })).toBeTruthy();
    // a team opens as its own page: its members, a person added and one removed from their menu
    fireEvent.click(within(list).getByText("finance"));
    const d = await screen.findByRole("dialog", { name: "Team finance" });
    expect(screen.queryByRole("table", { name: "Teams list" })).toBeNull();
    fireEvent.change(within(d).getByLabelText("Person to add"), { target: { value: "admin" } });
    fireEvent.click(within(d).getByRole("button", { name: "Add" }));
    fireEvent.keyDown(within(d).getByRole("button", { name: "Actions for old" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Remove from the team" }));
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save changes" })); });
    // manage review P8: only what changed is sent, so another person's change at the same time is kept
    expect(calls).toContainEqual(expect.objectContaining({ method: "PATCH", route: "teams/t1/members", body: { add: [{ username: "admin", role: "member" }], remove: ["old"] } }));
    fireEvent.click(screen.getByRole("button", { name: "Create team" }));
    const c = await screen.findByRole("dialog", { name: "Create team" });
    fireEvent.change(within(c).getByLabelText(/^Name/), { target: { value: "hr" } });
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create team" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "teams", body: { name: "hr", description: "" } }));
    // deleting asks first
    fireEvent.keyDown(within(await screen.findByRole("table", { name: "Teams list" })).getByRole("button", { name: "Actions for ops" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    const ask = screen.getByRole("alert");
    expect(ask.textContent).toContain("Delete the team ops?");
    expect(calls.some((x) => x.method === "DELETE")).toBe(false);
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Delete" })); });
    expect(calls.some((x) => x.method === "DELETE" && x.route === "teams/t2")).toBe(true);
  });

  it("marks expired credentials, filters them, and sets a credential's expiry date in its details (gap G30)", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "lockers.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Credential vault");
    const list = await screen.findByRole("table", { name: "Credentials list" });
    expect(await within(list).findByText("Expired 2026-01-01")).toBeTruthy();
    expect(screen.getByText(/1 expired/)).toBeTruthy();
    fireEvent.click(screen.getByLabelText("Expired or expiring"));
    await waitFor(() => expect(within(list).queryByText("bank")).toBeNull());
    fireEvent.click(within(list).getByText("erp"));
    const d = await screen.findByRole("dialog", { name: "Credential finance/erp" });
    fireEvent.click(await within(d).findByRole("tab", { name: "Details" }));
    fireEvent.change(within(d).getByLabelText(/^Expires on/), { target: { value: "2027-01-31" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save details" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "vault/credential", body: expect.objectContaining({ expires: "2027-01-31" }) }));
  });

  it("shows the Credential vault: credentials, vault folders, my requests; flags saved, a credential created, members changed", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "lockers.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Credential vault");
    const list = await screen.findByRole("table", { name: "Credentials list" });
    expect(await within(list).findByText("pin (yours missing)")).toBeTruthy();
    // Delete shows in a bar only while credentials are ticked
    expect(screen.queryByRole("toolbar", { name: "Credential actions" })).toBeNull();
    fireEvent.click(within(list).getByLabelText("Select finance/erp"));
    expect(within(screen.getByRole("toolbar", { name: "Credential actions" })).getByText("1 selected")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Clear selection" }));
    fireEvent.click(screen.getByLabelText("Needs my own value"));
    await waitFor(() => expect(within(list).queryByText("erp")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "Clear all" }));
    // a credential: clear Masked on the user name, so owners can look it up
    fireEvent.click(await within(list).findByText("erp"));
    const d = await screen.findByRole("dialog", { name: "Credential finance/erp" });
    fireEvent.click(await within(d).findByLabelText("Masked: username"));
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save details" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "vault/credential", body: expect.objectContaining({
      attributes_info: { password: { description: "", masked: true, password_only: false }, username: { description: "", masked: false, password_only: false } } }) }));
    // deleting a credential asks first: why, and where it is used (manage review V6)
    fireEvent.keyDown(within(d).getByRole("button", { name: "More for finance/erp" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    const ask = await screen.findByRole("dialog", { name: "Delete finance/erp" });
    expect(ask.textContent).toContain("with all values");
    fireEvent.click(within(ask).getByRole("button", { name: "Cancel" }));
    expect(calls.some((c) => c.method === "DELETE")).toBe(false);
    fireEvent.click(within(d).getByRole("button", { name: "Close" }));
    // create a credential: a shared user name and each person's own password
    fireEvent.click(screen.getByRole("button", { name: "Create credential" }));
    const c = await screen.findByRole("dialog", { name: "Create credential" });
    fireEvent.change(within(c).getByLabelText("Credential name"), { target: { value: "crm" } });
    fireEvent.change(within(c).getByLabelText("Value of attribute 1"), { target: { value: "svc-crm" } });
    fireEvent.click(within(c).getByLabelText("Attribute 2 is each person's own"));
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create credential" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "lockers/finance/crm/username", body: { value: "svc-crm" } }));
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "vault/credential", body: { description: "", user_attributes: ["password"] } }));
    // vault folders: members by place
    fireEvent.click(screen.getByRole("tab", { name: /Vault folders/ }));
    fireEvent.click(within(await screen.findByRole("table", { name: "Vault folders list" })).getByText("finance"));
    const f = await screen.findByRole("dialog", { name: "Vault folder finance" });
    expect(within(within(f).getByRole("table", { name: "Credentials in the folder" })).getByText("erp")).toBeTruthy();
    fireEvent.click(within(f).getByRole("tab", { name: "Members" }));
    expect(within(within(f).getByRole("list", { name: "Participants: chosen" })).getByText("Team: finance")).toBeTruthy();
    await pickWho(f, /^Managers/, "vic", "User: vic, Vic Viewer");
    await act(async () => { fireEvent.click(within(f).getByRole("button", { name: "Save members" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "lockers/finance/members",
      body: { owners: "admin", managers: "user:vic", participants: "team:finance", consumers: "role:bot_runner" } }));
    fireEvent.click(within(f).getByRole("button", { name: "Close" }));
    // my requests: a person's own value
    fireEvent.click(screen.getByRole("tab", { name: /My requests/ }));
    fireEvent.change(await screen.findByLabelText("Your pin for finance/bank"), { target: { value: "1234" } });
    await act(async () => { fireEvent.click(within(screen.getByRole("table", { name: "My requests list" })).getByRole("button", { name: "Save" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "vault/my-value", body: { locker: "finance", name: "bank", attribute: "pin", value: "1234" } }));
  });

  it("shows the Audit trail: last 24 hours first, filters, a record in full, related records, export, history check", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Audit trail");
    const list = await screen.findByRole("table", { name: "Audit records" });
    // what happened in plain words beside its code, rows grouped by day, history checkpoints left out by default
    expect(await within(list).findByText("Created a user")).toBeTruthy();
    expect(within(list).getByText("Signed in")).toBeTruthy();
    expect(within(list).getAllByRole("row").some((r) => /^(Today|Yesterday) · |^\w{3},? \w/.test(r.textContent ?? ""))).toBe(true);   // a day heading, whatever today is
    expect(calls.some((c) => c.route.startsWith("audit?") && c.route.includes("from=") && c.route.includes("checkpoints=hide"))).toBe(true);   // the last 24 hours
    fireEvent.click(screen.getByRole("button", { name: "More filters" }));   // 13 Nov 2026: Who and Result are under More filters
    chooseIn("Result", "Failed", "Refused");
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("audit?") && c.route.includes("result=failed%2Cdenied"))).toBe(true));
    await waitFor(() => expect(within(list).queryByText("user.create")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "Clear all" }));
    // a record opens in a side panel beside the list, with its details by name
    fireEvent.click(await within(list).findByText("user.create"));
    const d = await screen.findByRole("dialog", { name: "Audit record 12" });
    expect(within(d).getByText(/from 10\.0\.0\.5/)).toBeTruthy();
    // beside an open record the list keeps only time, who, what happened and result
    expect(within(list).getAllByRole("columnheader").map((h) => h.textContent)).toEqual(["Event time", "User", "What happened", "Result", "Actions"]);
    expect(within(within(d).getByRole("region", { name: "Details" })).getByText("bot_creator")).toBeTruthy();
    expect(screen.getByRole("table", { name: "Audit records" })).toBeTruthy();   // the list stays in view
    fireEvent.click(within(d).getByRole("button", { name: "Older ›" }));
    expect(await screen.findByRole("dialog", { name: "Audit record 11" })).toBeTruthy();
    fireEvent.click(within(screen.getByRole("dialog", { name: "Audit record 11" })).getByRole("button", { name: "‹ Newer" }));
    const back = await screen.findByRole("dialog", { name: "Audit record 12" });
    fireEvent.click(within(back).getByRole("button", { name: "Every record about this user" }));
    await waitFor(() => expect(calls.some((c) => c.route.startsWith("audit?") && c.route.includes("object_id=ravi"))).toBe(true));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Check history" })); });
    expect(await screen.findByText(/^History intact · 12 records checked at \d\d:\d\d$/)).toBeTruthy();
    URL.createObjectURL = (() => "blob:x") as typeof URL.createObjectURL;
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Export CSV" })); });
    expect(calls.some((c) => c.route === "audit/export")).toBe(true);
  });

  it("shows Licenses: the license and seats with a nearly-full alert, allocation to people and runners, idle seats taken back", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Licenses");
    expect(await screen.findByText("Acme")).toBeTruthy();
    expect(screen.getByText(/Nearly full: Developer \(4 of 5\)/)).toBeTruthy();
    expect(screen.getByRole("region", { name: "Seats" })).toBeTruthy();   // seats beside the license's facts, as Overview's panels
    expect(screen.getByRole("region", { name: "License" })).toBeTruthy();
    expect(within(screen.getByRole("table", { name: "Seats" })).getByText("Developer").closest("td")!.getAttribute("title")).toBe("Checks in agents");
    // installing over the installed license asks first
    fireEvent.change(screen.getByLabelText("License file text"), { target: { value: "{\"license\": 1}" } });
    fireEvent.click(screen.getByRole("button", { name: "Install license" }));
    expect(screen.getByRole("alert").textContent).toContain("It replaces the current one");
    expect(calls.some((c) => c.route.startsWith("license") && c.method === "POST")).toBe(false);
    fireEvent.click(within(screen.getByRole("alert")).getByRole("button", { name: "Cancel" }));
    // allocation: a seat for a person; the runner already holds one
    fireEvent.click(screen.getByRole("tab", { name: "Allocation" }));
    const people = await screen.findByRole("table", { name: "People seats" });
    await act(async () => { fireEvent.click(within(people).getByLabelText("Attended Runner seat for vic")); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "license/assignments", body: { license_type: "attended_runner", principal: "vic", assigned: true } }));
    expect((within(screen.getByRole("table", { name: "Runner seats" })).getByLabelText("Unattended Runner seat for Runner A") as HTMLInputElement).checked).toBe(true);
    // usage: idle seats only, and take one back
    fireEvent.click(screen.getByRole("tab", { name: "Usage" }));
    fireEvent.click(await screen.findByLabelText("Idle seats only"));
    const holders = screen.getByRole("table", { name: "Seat holders" });
    await waitFor(() => expect(within(holders).queryByText("Asha Admin")).toBeNull());
    // taking a seat back asks first
    fireEvent.click(within(holders).getByRole("button", { name: "Take back…" }));
    const ask = screen.getByRole("alert");
    expect(ask.textContent).toContain("Take back the Developer seat from");
    expect(ask.textContent).toContain("can no longer check in agents");
    expect(calls.some((c) => c.route === "license/assignments" && (c.body as { assigned?: boolean } | undefined)?.assigned === false)).toBe(false);
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Take back" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "license/assignments", body: { license_type: "developer", principal: "old", assigned: false } }));
  });

  it("shows Policies: the default and folder policies, a policy's rules saved, a new one for a folder, deleting asked first", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Policies");
    const list = await screen.findByRole("table", { name: "Policies list" });
    const def = (await within(list).findByText("Default code analysis")).closest("tr")!;
    expect(def.textContent).toContain("Every folder without its own");
    const strict = within(list).getByText("Finance: strict").closest("tr")!;
    expect(strict.textContent).toContain("errors stop check-in");
    // a policy's own page: a rule's severity changed and saved
    fireEvent.click(strict.cells[0]);
    const page = await screen.findByRole("dialog", { name: "Finance: strict" });
    fireEvent.change(within(page).getByLabelText("Severity of Require description"), { target: { value: "error" } });
    await act(async () => { fireEvent.click(within(page).getByRole("button", { name: "Save changes" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "policies/pol1", body: expect.objectContaining({ name: "Finance: strict", folders: ["Finance"],
      rules: { enforce_at_checkin: true, rules: { require_description: { enabled: true, severity: "error", params: {} }, max_steps: { enabled: true, severity: "error", params: { max: 200 } } } } }) }));
    // a new policy for HR (Finance already has one of this kind, so it is not offered)
    fireEvent.keyDown(await screen.findByRole("button", { name: "Create policy ▾" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /Code analysis policy/ }));
    const made = await screen.findByRole("dialog", { name: "Create code analysis policy" });
    fireEvent.change(await within(made).findByLabelText("Name"), { target: { value: "HR rules" } });
    fireEvent.click(within(made).getByRole("tab", { name: "Folders (0)" }));
    const folder = within(made).getByLabelText("Folder to add") as HTMLSelectElement;
    expect([...folder.options].map((o) => o.value)).toEqual(["", "HR"]);
    fireEvent.change(folder, { target: { value: "HR" } });
    fireEvent.click(within(made).getByRole("button", { name: "Add folder" }));
    await act(async () => { fireEvent.click(within(made).getByRole("button", { name: "Create policy" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "policies", body: expect.objectContaining({ name: "HR rules", kind: "code", folders: ["HR"] }) }));
    // AI guardrails: masking, the models allowed and the content check, for HR (Finance already has guardrails)
    const list1 = await screen.findByRole("table", { name: "Policies list" });
    expect(within(list1).getByText("Finance AI").closest("tr")!.textContent).toContain("masks personal data · 1 model allowed · blocks harmful answers");
    fireEvent.keyDown(screen.getByRole("button", { name: "Create policy ▾" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /AI guardrails policy/ }));
    const guard = await screen.findByRole("dialog", { name: "Create AI guardrails policy" });
    fireEvent.change(within(guard).getByLabelText("Name"), { target: { value: "HR AI" } });
    expect((within(guard).getByLabelText("Mask personal data before it reaches a model") as HTMLInputElement).checked).toBe(true);
    fireEvent.click(await within(guard).findByRole("checkbox", { name: /company-gpt/ }));
    fireEvent.change(within(guard).getByLabelText("Content check"), { target: { value: "log" } });
    // Phase 4.7a: the prompt-injection check, tool rules in order (a new one asks a person first) and the approvers
    fireEvent.change(within(guard).getByLabelText("Prompt injection"), { target: { value: "block" } });
    expect(within(guard).getByText(/No tool rules/)).toBeTruthy();
    fireEvent.click(within(guard).getByRole("button", { name: "Add rule" }));
    fireEvent.change(within(guard).getByLabelText("Tool of rule 1"), { target: { value: "Finance/Payments/" } });
    expect((within(guard).getByLabelText("What to do, rule 1") as HTMLSelectElement).value).toBe("ask");
    fireEvent.click(within(guard).getByRole("button", { name: "Add rule" }));
    fireEvent.change(within(guard).getByLabelText("Tool of rule 2"), { target: { value: "mcp:*" } });
    fireEvent.change(within(guard).getByLabelText("What to do, rule 2"), { target: { value: "block" } });
    fireEvent.click(within(guard).getByRole("button", { name: "Move rule 2 up" }));
    expect((within(guard).getByLabelText("Tool of rule 1") as HTMLInputElement).value).toBe("mcp:*");
    fireEvent.change(within(guard).getByLabelText(/^Approvers/), { target: { value: "role:supervisor" } });
    // 4.8d: allowed data regions, an open list (any other region can be added)
    expect(within(guard).getByText("None ticked: any data region.")).toBeTruthy();
    fireEvent.change(within(guard).getByLabelText("Other data region"), { target: { value: " Gulf Cooperation Council " } });
    fireEvent.click(within(guard).getByRole("button", { name: "Add region" }));
    expect((within(guard).getByRole("checkbox", { name: /Gulf Cooperation Council/ }) as HTMLInputElement).checked).toBe(true);
    fireEvent.click(within(guard).getByRole("tab", { name: "Folders (0)" }));
    expect([...(within(guard).getByLabelText("Folder to add") as HTMLSelectElement).options].map((o) => o.value)).toEqual(["", "HR"]);
    fireEvent.change(within(guard).getByLabelText("Folder to add"), { target: { value: "HR" } });
    fireEvent.click(within(guard).getByRole("button", { name: "Add folder" }));
    await act(async () => { fireEvent.click(within(guard).getByRole("button", { name: "Create policy" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "policies", body: expect.objectContaining({ name: "HR AI", kind: "ai", folders: ["HR"],
      rules: { mask: true, models: ["company-gpt"], content: "log", injection: "block",
        tool_rules: [{ tool: "mcp:*", action: "block" }, { tool: "Finance/Payments/", action: "ask" }], approvers: "role:supervisor", data_regions: ["Gulf Cooperation Council"] } }) }));
    // deleting asks first; the default cannot be deleted
    const list2 = await screen.findByRole("table", { name: "Policies list" });
    fireEvent.keyDown(within(list2).getByRole("button", { name: "Actions for Default code analysis" }), { key: "Enter" });
    expect(within(await screen.findByRole("menu")).queryByRole("menuitem", { name: "Delete…" })).toBeNull();
    fireEvent.keyDown(within(screen.getByRole("menu")).getAllByRole("menuitem")[0], { key: "Escape" });
    fireEvent.keyDown(within(list2).getByRole("button", { name: "Actions for Finance: strict" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    const ask = await screen.findByRole("alert");
    expect(ask.textContent).toContain("Delete the policy Finance: strict?");
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Delete" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "DELETE", route: "policies/pol1" }));
  });

  it("shows Settings: sections, only the changed values saved, a search across settings, a section's own test", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Settings");
    const nav = await screen.findByRole("navigation", { name: "Settings sections" });
    fireEvent.click(within(nav).getByRole("button", { name: "Sign-in and security" }));
    const sec = screen.getByRole("region", { name: "Sign-in and security" });
    // each group's ⓘ opens the Help panel beside the page with how to use every setting in it; the same ⓘ or Esc closes it
    fireEvent.click(within(sec).getByRole("button", { name: "Help: Sign-in and security: Sessions" }));
    const help = screen.getByRole("complementary", { name: "Help: Sign-in and security: Sessions" });
    expect(within(help).getByText("Sign-in session length")).toBeTruthy();
    expect(within(help).getByText(/asks for their password again/)).toBeTruthy();
    expect(within(sec).getByRole("button", { name: "Help: Sign-in and security: Sessions" }).getAttribute("aria-expanded")).toBe("true");
    fireEvent.keyDown(window, { key: "Escape" });
    expect(screen.queryByRole("complementary", { name: /^Help/ })).toBeNull();
    // the save bar shows only while something is changed; a changed row says what it was
    expect(within(sec).queryByRole("group", { name: "Changes in Sign-in and security" })).toBeNull();
    fireEvent.change(within(sec).getByLabelText("Sign-in session length"), { target: { value: "10" } });
    expect(within(sec).getByText("was 8")).toBeTruthy();
    fireEvent.change(within(sec).getByLabelText("Two-step sign-in"), { target: { value: "1" } });
    expect(within(sec).getByText("was Optional (each person decides)")).toBeTruthy();
    fireEvent.click(within(sec).getByRole("switch", { name: "Viewer in use" }));
    // a section is its own page (item 14): the section menu at the top says which sections have changes not saved
    expect((screen.getByLabelText("Go to section") as HTMLSelectElement).selectedOptions[0].textContent).toBe("Sign-in and security (3 not saved)");
    const bar = within(sec).getByRole("group", { name: "Changes in Sign-in and security" });
    expect(within(bar).getByText("3 changes")).toBeTruthy();
    await act(async () => { fireEvent.click(within(bar).getByRole("button", { name: "Save Sign-in and security" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "settings", body: { session_hours: 10, mfa_required: 1, switched_off_roles: "viewer" } }));
    // search across every section (names, hints and keys); a change in the results saves there
    fireEvent.change(screen.getByLabelText("Search settings"), { target: { value: "syslog" } });
    const found = await screen.findByRole("region", { name: "Settings found" });
    expect(within(found).getByLabelText(/Syslog target/)).toBeTruthy();
    fireEvent.change(within(found).getByLabelText(/Syslog target/), { target: { value: "siem.example.com:514" } });
    await act(async () => { fireEvent.click(within(found).getByRole("button", { name: "Save E-mail, proxy and SIEM" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "settings", body: { syslog_target: "siem.example.com:514" } }));
    fireEvent.click(within(screen.getByRole("region", { name: "Settings found" })).getByRole("button", { name: "Open E-mail, proxy and SIEM" }));
    const mail = await screen.findByRole("region", { name: "E-mail, proxy and SIEM" });
    fireEvent.change(within(mail).getByLabelText("Send a test e-mail to"), { target: { value: "me@example.com" } });
    await act(async () => { fireEvent.click(within(mail).getByRole("button", { name: "Send a test e-mail" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "settings/mail-test", body: { to: "me@example.com" } }));
    // the directory test: who it finds, their groups and the role they get
    fireEvent.change(screen.getByLabelText("Go to section"), { target: { value: "sso" } });
    const sso = await screen.findByRole("region", { name: "Single sign-on" });
    expect(within(sso).getByLabelText(/Directory addresses/)).toBeTruthy();
    fireEvent.change(within(sso).getByLabelText("A user name to look up in the directory"), { target: { value: "alice" } });
    await act(async () => { fireEvent.click(within(sso).getByRole("button", { name: "Test the directory" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "settings/ldap-test", body: { username: "alice" } }));
    expect(await screen.findByText("alice (Alice Ames) is in Finance Automation; they get the role bot_runner.")).toBeTruthy();
    // SCIM: the address, the tokens, a new one shown once
    const scim = within(sso).getByRole("region", { name: "SCIM provisioning" });
    expect(within(scim).getByText(/\/scim\/v2$/)).toBeTruthy();
    expect(within(within(scim).getByRole("table", { name: "SCIM tokens" })).getByText("Entra ID")).toBeTruthy();
    fireEvent.change(within(scim).getByLabelText("Name of the new SCIM token"), { target: { value: "Okta" } });
    await act(async () => { fireEvent.click(within(scim).getByRole("button", { name: "Make a SCIM token" })); });
    expect((within(scim).getByLabelText("The new SCIM token") as HTMLInputElement).value).toBe("scim_secret123");
    // removing old runs asks first, with the saved numbers (not ones typed but not saved)
    fireEvent.click(screen.getByRole("button", { name: "‹ All settings" }));
    fireEvent.click(within(await screen.findByRole("navigation", { name: "Settings sections" })).getByRole("button", { name: "Data retention and backups" }));
    const data = await screen.findByRole("region", { name: "Data retention and backups" });
    fireEvent.change(within(data).getByLabelText("Keep runs for"), { target: { value: "7" } });
    fireEvent.click(within(data).getByRole("button", { name: "Remove old runs now…" }));
    const ask = within(data).getByRole("alert");
    expect(ask.textContent).toContain("Remove runs older than 90 days and step logs older than 30 days? This cannot be undone.");
    expect(calls.some((c) => c.route === "runs/purge")).toBe(false);
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Remove" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "runs/purge", body: { run_days: 90, log_days: 30 } }));
  });

  it("shows AI assistants in Settings as three tabs with their own Save, and each person's choices in My account (S2, layout A)", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Settings");
    fireEvent.click(within(await screen.findByRole("navigation", { name: "Settings sections" })).getByRole("button", { name: "AI assistants" }));
    const sec = await screen.findByRole("region", { name: "AI assistants" });
    const tabs = within(sec).getByRole("tablist", { name: "AI assistants" });
    expect(within(tabs).getAllByRole("tab").map((t) => t.textContent)).toEqual(["SStudio assistant", "COne Chat", "MOutside assistants (MCP)"]);
    // One Chat: its settings have a screen at last; the models and skills to tick come from the server
    fireEvent.mouseDown(within(tabs).getByRole("tab", { name: /One Chat/ }));
    fireEvent.change(await within(sec).findByLabelText("How chat understands requests"), { target: { value: "hybrid" } });
    const models = await within(sec).findByRole("group", { name: "Models people may choose" });
    fireEvent.click(within(models).getByRole("checkbox", { name: /llama/ }));
    fireEvent.change(within(sec).getByLabelText("Company instructions"), { target: { value: "Always name the run id." } });
    fireEvent.click(within(within(sec).getByRole("group", { name: "Prompt skills it may use" })).getByRole("checkbox", { name: /tone/ }));
    expect(within(tabs).getByRole("tab", { name: /One Chat/ }).textContent).toContain("4");   // changed, not saved yet
    await act(async () => { fireEvent.click(within(sec).getByRole("button", { name: "Save One Chat" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "settings",
      body: { chat_mode: "hybrid", chat_models: "llama", chat_instructions: "Always name the run id.", chat_skills: "tone" } }));
    // S3: the tool rules, Always / Ask first / Never side by side
    const agents = within(sec).getByRole("radiogroup", { name: "Run agents" });
    fireEvent.click(within(agents).getByRole("radio", { name: "Ask first" }));
    fireEvent.click(within(within(sec).getByRole("radiogroup", { name: "Administration: look up" })).getByRole("radio", { name: "Always" }));
    await act(async () => { fireEvent.click(within(sec).getByRole("button", { name: "Save One Chat" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "settings", body: { chat_tool_agents: "ask", chat_tool_admin_read: "always" } }));
    // S4: memory, how long chats are kept, limits and privacy
    fireEvent.change(within(sec).getByLabelText("Memory"), { target: { value: "across" } });
    fireEvent.change(within(sec).getByLabelText("Keep chats for"), { target: { value: "720" } });
    fireEvent.change(within(sec).getByLabelText("Tokens per person"), { target: { value: "500" } });
    await act(async () => { fireEvent.click(within(sec).getByRole("button", { name: "Save One Chat" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "settings", body: { chat_memory: "across", chat_keep_hours: 720, chat_ktokens_per_person: 500 } }));
    // S5: the engine, and the OneChat service's state under the tab's note
    const status = await within(sec).findByRole("status", { name: "OneChat service" });
    expect(status.textContent).toContain("Engine: Built in");
    expect(await within(status).findByText("Not set up")).toBeTruthy();
    expect(calls).toContainEqual(expect.objectContaining({ method: "GET", route: "onechat/version", url: "/api/onechat/version?fresh=1" }));
    fireEvent.click(within(within(sec).getByRole("radiogroup", { name: "Chat engine" })).getByRole("radio", { name: "OneChat service" }));
    fireEvent.change(within(sec).getByLabelText("OneChat address"), { target: { value: "http://onechat.example:8086" } });
    fireEvent.change(within(sec).getByLabelText("Service token"), { target: { value: "onechat/service/token" } });
    await act(async () => { fireEvent.click(within(sec).getByRole("button", { name: "Save One Chat" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "settings",
      body: { chat_engine: "service", onechat_url: "http://onechat.example:8086", onechat_token_ref: "onechat/service/token" } }));
    // Studio assistant: its own Save sends only its own changes
    fireEvent.mouseDown(within(tabs).getByRole("tab", { name: /Studio assistant/ }));
    expect(await within(sec).findByText(/Development only/)).toBeTruthy();
    fireEvent.change(within(sec).getByLabelText("Creativity"), { target: { value: "0.3" } });
    fireEvent.change(within(sec).getByLabelText("Model"), { target: { value: "company" } });
    await act(async () => { fireEvent.click(within(sec).getByRole("button", { name: "Save Studio assistant" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "settings", body: { studio_connection: "company", studio_temperature: 0.3 } }));
    fireEvent.mouseDown(within(tabs).getByRole("tab", { name: /Outside assistants/ }));
    expect(await within(sec).findByLabelText("Agents offered as tools")).toBeTruthy();
    // My account > AI assistants: the person's own model and instructions, under the company's
    fireEvent.keyDown(screen.getByRole("button", { name: /^Account: / }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^My account/ }));
    const dlg = await screen.findByRole("dialog", { name: "My account" });
    fireEvent.mouseDown(within(dlg).getByRole("tab", { name: "AI assistants" }));
    expect(await within(dlg).findByText("Always name the run id.")).toBeTruthy();
    fireEvent.change(within(dlg).getByLabelText("My model"), { target: { value: "llama" } });
    fireEvent.change(within(dlg).getByLabelText("My own instructions"), { target: { value: "Amounts in euros." } });
    fireEvent.click(within(dlg).getByRole("switch", { name: "Always ask me before an agent runs or something changes" }));
    await act(async () => { fireEvent.click(within(dlg).getByRole("button", { name: "Save" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "assistants/me/chat", body: { model: "llama", language: "", instructions: "Amounts in euros.", ask_first: true } }));
    expect(await within(dlg).findByText("Your choices for One Chat are saved.")).toBeTruthy();
    // S4: the notes One Chat remembers, each with Forget
    const notes = within(dlg).getByRole("list", { name: "Notes One Chat remembers" });
    expect(notes.textContent).toContain("my vendor is Acme");
    await act(async () => { fireEvent.click(within(notes).getAllByRole("button", { name: "Forget" })[0]); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "DELETE", route: "assistants/me/memory/mem_1" }));
    expect(await within(dlg).findByText("No notes.")).toBeTruthy();
  });

  it("shows the Task inbox: one line per task with where it comes from and its state, take it from the row, overdue filter, approve with a comment, a form with a required field", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Task inbox");
    const list = await screen.findByRole("table", { name: "Tasks to do" });
    expect(await within(list).findByText("Overdue")).toBeTruthy();   // a red pill
    expect(screen.getByText(/to do · 1 overdue/)).toBeTruthy();   // the count
    const k1 = within(list).getByText("Approve invoice 42").closest("tr")!;
    expect(within(k1).getByText("Invoice approval · INV-42")).toBeTruthy();   // where it comes from
    expect(within(k1).getByText("Waiting")).toBeTruthy();
    expect(within(k1).getByText("Role admin")).toBeTruthy();   // who it is given to, in words (not role:admin)
    expect(within(within(list).getByText("Vendor details").closest("tr")!).getByText("admin")).toBeTruthy();   // user:admin
    fireEvent.keyDown(within(within(list).getByText("Vendor details").closest("tr")!).getByRole("button", { name: "Actions for Vendor details" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Take it" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "tasks/k2/claim" }));
    expect(screen.queryByRole("dialog", { name: "Vendor details" })).toBeNull();   // the menu does not open the task too
    fireEvent.click(screen.getByLabelText("Overdue only"));
    await waitFor(() => expect(within(list).queryByText("Vendor details")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "Clear all" }));
    // an approval: the workflow's data, a comment, Approve
    fireEvent.click(within(list).getByText("Approve invoice 42"));
    const a = await screen.findByRole("dialog", { name: "Approve invoice 42" });
    expect(within(within(a).getByRole("region", { name: "What to decide" })).getByText("Acme")).toBeTruthy();
    expect(screen.getByRole("table", { name: "Tasks to do" })).toBeTruthy();   // a side panel: the list stays in view
    fireEvent.change(within(a).getByLabelText("Comment (optional)"), { target: { value: "ok by me" } });
    await act(async () => { fireEvent.click(within(a).getByRole("button", { name: "Approve" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "tasks/k1/complete", body: { outcome: "approved", answers: {}, comment: "ok by me" } }));
    // a form: the required field first
    fireEvent.click(await within(list).findByText("Vendor details"));
    const fm = await screen.findByRole("dialog", { name: "Vendor details" });
    fireEvent.click(within(fm).getByRole("button", { name: "Send" }));
    expect(within(fm).getByText("Fill in: IBAN")).toBeTruthy();
    fireEvent.change(within(fm).getByLabelText("IBAN *"), { target: { value: "DE89" } });
    await act(async () => { fireEvent.click(within(fm).getByRole("button", { name: "Send" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "tasks/k2/complete", body: { outcome: "submitted", answers: { iban: "DE89", urgent: false }, comment: "" } }));
    fireEvent.click(screen.getByRole("tab", { name: /Done/ }));
    expect(await within(await screen.findByRole("table", { name: "Tasks done" })).findByText("Approved")).toBeTruthy();
  });

  it("shows Schedules: what runs where and when, enable selected, a schedule copied for new timing, a weekly one created", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "schedules.manage", "runs.start"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Schedules");
    const list = await screen.findByRole("table", { name: "Schedules list" });
    expect(await within(list).findByText("Daily at 02:00 (Asia/Kolkata), not on India 2026")).toBeTruthy();
    expect(within(list).getByText("Pool Finance pool")).toBeTruthy();
    // the last run says how it ended and opens in Agent activity; one never run says so
    const last = within(within(list).getByText("Nightly invoices").closest("tr")!).getByRole("link", { name: /Failed/ });
    expect(last.getAttribute("href")).toBe("#/activity?run=r7");
    expect(within(within(list).getByText("Hourly onboarding").closest("tr")!).getByText("Never")).toBeTruthy();
    fireEvent.click(within(list).getByLabelText("Select Hourly onboarding"));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Enable" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "schedules/bulk", body: { ids: ["s2"], action: "enable" } }));
    // a schedule: its timing changes by a copy
    fireEvent.click(within(list).getByText("Nightly invoices"));
    const e = await screen.findByRole("dialog", { name: "Schedule Nightly invoices" });
    fireEvent.click(within(e).getByRole("button", { name: "Copy as a new schedule" }));
    const c = await screen.findByRole("dialog", { name: "Copy of Nightly invoices" });
    fireEvent.change(within(c).getByLabelText("Repeat"), { target: { value: "weekly" } });
    fireEvent.click(within(c).getByLabelText("Fri"));
    fireEvent.change(await within(c).findByLabelText(/^vendor/), { target: { value: "Acme" } });   // a required input of the agent, as its own field
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create schedule" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "schedules", body: expect.objectContaining({
      name: "Nightly invoices (copy)", bot_path: "Finance/Invoice intake.flow.json", inputs: { vendor: "Acme" }, kind: "weekly", at_time: "02:00", days: "MON,TUE,WED,THU", device_id: "d1", pool_id: null, holiday_calendar: "India 2026" }) }));
  });

  it("makes monthly and cron schedules (G35): days of the month or an ordinal weekday, every N months, a cron expression, and the next runs shown", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "schedules.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Schedules");
    const list = await screen.findByRole("table", { name: "Schedules list" });
    expect(await within(list).findByText(/^Every 3 months on day 15 and the last day at 18:00( \(UTC\))?$/)).toBeTruthy();
    expect(within(list).getByText(/^Cron 0 9 \* \* MON-FRI( \(UTC\))?$/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Create schedule" }));
    const c = await screen.findByRole("dialog", { name: "Create schedule" });
    fireEvent.change(within(c).getByLabelText("Name"), { target: { value: "First Monday" } });
    fireEvent.change(await within(c).findByLabelText(/^vendor/), { target: { value: "Acme" } });
    fireEvent.change(within(c).getByLabelText("Runner"), { target: { value: "d1" } });
    fireEvent.change(within(c).getByLabelText("Repeat"), { target: { value: "monthly" } });
    // days of the month: 1 is chosen; add 15 and the last day, run on the last day when a month is shorter
    const days = within(c).getByRole("group", { name: "Days of the month" });
    expect(within(days).getByRole("button", { name: "Day 1" }).getAttribute("aria-pressed")).toBe("true");
    fireEvent.click(within(days).getByRole("button", { name: "Day 15" }));
    fireEvent.click(within(days).getByRole("button", { name: "Last day" }));
    fireEvent.change(within(c).getByLabelText("A day the month does not have"), { target: { value: "last" } });
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ route: "schedules/preview", body: expect.objectContaining({ kind: "monthly", rule: "days=1,15,last;missing=last", at_time: "08:30" }) })));
    // then an ordinal weekday, every 3 months
    fireEvent.click(within(c).getByLabelText("A weekday of the month"));
    fireEvent.change(within(c).getByLabelText("Which"), { target: { value: "first" } });
    fireEvent.change(within(c).getByLabelText("Weekday"), { target: { value: "MON" } });
    fireEvent.change(within(c).getByLabelText("Every (months)"), { target: { value: "3" } });
    await within(c).findByRole("list", { name: "Next runs" });
    // A9: the preview is fetched after a short pause, so the earlier (days of the month) preview may still be shown
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ route: "schedules/preview", body: expect.objectContaining({ kind: "monthly", rule: "weekday=first MON;every=3" }) })));
    await waitFor(() => expect(within(within(c).getByRole("list", { name: "Next runs" })).getByText("Mon, 7 Dec 2026 09:00")).toBeTruthy());
    const shown = within(c).getByRole("list", { name: "Next runs" });
    expect(within(shown).getAllByRole("listitem")).toHaveLength(2);
    expect(within(shown).getByText("holiday, skipped")).toBeTruthy();
    // Create is enabled once the agent list has loaded (slow on CI's machines)
    await waitFor(() => expect((within(c).getByRole("button", { name: "Create schedule" }) as HTMLButtonElement).disabled).toBe(false));
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create schedule" })); });
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "schedules", body: expect.objectContaining({ name: "First Monday", kind: "monthly", rule: "weekday=first MON;every=3", at_time: "08:30" }) })));

    // a cron expression: a wrong one says what is wrong before saving
    fireEvent.click(screen.getByRole("button", { name: "Create schedule" }));
    const k = await screen.findByRole("dialog", { name: "Create schedule" });
    fireEvent.change(within(k).getByLabelText("Runner"), { target: { value: "d1" } });
    fireEvent.change(await within(k).findByLabelText(/^vendor/), { target: { value: "Acme" } });
    fireEvent.change(within(k).getByLabelText("Repeat"), { target: { value: "cron" } });
    expect((within(k).getByLabelText("Cron expression") as HTMLInputElement).value).toBe("0 9 * * MON-FRI");
    fireEvent.change(within(k).getByLabelText("Cron expression"), { target: { value: "61 * * * *" } });
    expect(await within(k).findByText("The minute 61 is not between 0 and 59 (in '61')")).toBeTruthy();
    fireEvent.change(within(k).getByLabelText("Cron expression"), { target: { value: "0 0 9 ? * MON#1" } });
    await within(k).findByRole("list", { name: "Next runs" });
    // the preview is fetched after a short pause: wait until the earlier error is gone before saving
    await waitFor(() => expect(within(k).queryByText("The minute 61 is not between 0 and 59 (in '61')")).toBeNull());
    // Create is enabled once the agent list has loaded (slow on CI's machines)
    await waitFor(() => expect((within(k).getByRole("button", { name: "Create schedule" }) as HTMLButtonElement).disabled).toBe(false));
    await act(async () => { fireEvent.click(within(k).getByRole("button", { name: "Create schedule" })); });
    await waitFor(() => expect(calls.filter((x) => x.method === "POST" && x.route === "schedules")).toHaveLength(2));
    const sent = calls.filter((x) => x.method === "POST" && x.route === "schedules").pop()!;
    expect(sent.body).toEqual(expect.objectContaining({ kind: "cron", rule: "0 0 9 ? * MON#1" }));
    expect((sent.body as Record<string, unknown>).at_time).toBeUndefined();
  });

  it("shows event Triggers: one line each, where each listens, its health and last problem, Check now; a webhook created shows its secret once", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "triggers.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Triggers");
    const list = await screen.findByRole("table", { name: "Triggers list" });
    expect(await within(list).findByText("One CommandCenter")).toBeTruthy();
    expect(within(list).getByText("Error")).toBeTruthy();
    // the last problem and the last firing in columns of their own
    const mail = within(list).getByText("Support mail").closest("tr")!;
    expect(within(mail).getByText("Sign-in failed").closest("td")).toBeTruthy();
    expect(within(mail).getByText("Never")).toBeTruthy();
    expect(within(within(list).getByText("New invoices").closest("tr")!).getByText("3")).toBeTruthy();
    chooseIn("Health", "Error");
    await waitFor(() => expect(within(list).queryByText("New invoices")).toBeNull());
    fireEvent.keyDown(within(list).getByRole("button", { name: "Actions for Support mail" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Check now" })); });
    expect(await screen.findByText("Checked Support mail: 2 new.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Clear all" }));
    fireEvent.click(screen.getByRole("button", { name: "Create trigger" }));
    const c = await screen.findByRole("dialog", { name: "Create trigger" });
    fireEvent.change(within(c).getByLabelText("Event"), { target: { value: "webhook" } });
    fireEvent.change(within(c).getByLabelText("Name"), { target: { value: "Orders hook" } });
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create trigger" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "triggers", body: expect.objectContaining({ name: "Orders hook", bot_path: "Finance/Invoice intake.flow.json", device_id: "d1", kind: "webhook", pool_id: null, run_as: null, max_running: 0 }) }));
    const hook = await screen.findByRole("dialog", { name: "Webhook created" });
    expect(within(hook).getByText("whsec-1")).toBeTruthy();
  });

  it("starts an agent from a mail account's emails: New email (any mail account) with its rule and Try the rule (MA-4)", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "triggers.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Triggers");
    await screen.findByRole("table", { name: "Triggers list" });
    fireEvent.click(screen.getByRole("button", { name: "Create trigger" }));
    const c = await screen.findByRole("dialog", { name: "Create trigger" });
    fireEvent.change(within(c).getByLabelText("Event"), { target: { value: "mail" } });
    const box = within(c).getByRole("group", { name: "Mail account and rule" });
    await waitFor(() => expect((within(box).getByLabelText("Mail account") as HTMLSelectElement).value).toBe("mail_1"));
    fireEvent.click(within(box).getByRole("button", { name: "Condition" }));
    fireEvent.change(within(box).getByLabelText("condition 1 field"), { target: { value: "subject" } });
    fireEvent.change(within(box).getByLabelText("condition 1 value"), { target: { value: "statement" } });
    await act(async () => { fireEvent.click(within(box).getByRole("button", { name: "Try on the latest emails" })); });
    expect(await within(box).findByText("Your statement for October")).toBeTruthy();
    fireEvent.change(within(c).getByLabelText("Name"), { target: { value: "Statements in" } });
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create trigger" })); });
    expect(calls.find((x) => x.method === "POST" && x.route === "triggers")?.body).toMatchObject({ kind: "mail", name: "Statements in", mail_account: "mail_1",
      conditions: { match: "all", when: [{ field: "subject", op: "contains", value: "statement" }], except: [] } });
  });

  it("signs an Outlook trigger in with Microsoft; your own app and a token reference are advanced (DA-1)", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "triggers.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Triggers");
    await screen.findByRole("table", { name: "Triggers list" });
    fireEvent.click(screen.getByRole("button", { name: "Create trigger" }));
    const c = await screen.findByRole("dialog", { name: "Create trigger" });
    fireEvent.change(within(c).getByLabelText("Event"), { target: { value: "outlook" } });
    const account = within(c).getByRole("group", { name: "Microsoft account" });
    const signInButton = await within(account).findByRole("button", { name: "Sign in with Microsoft" });
    expect(within(c).queryByLabelText("Your own app: tenant id")).toBeNull();
    fireEvent.click(within(account).getByRole("button", { name: "Show advanced settings" }));
    expect(within(c).getByLabelText("Your own app: tenant id")).toBeTruthy();
    expect(within(c).getByLabelText("Or a Graph access token (vault reference)")).toBeTruthy();
    fireEvent.click(within(account).getByRole("button", { name: "Hide advanced settings" }));
    fireEvent.click(signInButton);
    const signIn = await screen.findByRole("dialog", { name: "Sign in with Microsoft" });
    expect(await within(signIn).findByText("TRIG-0001")).toBeTruthy();
    expect(await within(account).findByText("Signed in as ap@contoso.com", {}, { timeout: 3000 })).toBeTruthy();
    expect(screen.queryByRole("dialog", { name: "Sign in with Microsoft" })).toBeNull();
    expect(within(account).queryByRole("button", { name: "Show advanced settings" })).toBeNull();
    fireEvent.change(within(c).getByLabelText("Name"), { target: { value: "AP mail" } });
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create trigger" })); });
    const sent = calls.find((x) => x.method === "POST" && x.route === "triggers")!;
    expect(sent.body).toMatchObject({ kind: "outlook", name: "AP mail", ms_signin: "ms" + "1".repeat(24), mail_folder: "inbox" });
    expect(Object.keys(sent.body as object)).not.toContain("tenant_id");
  });

  it("shows Work queues: counts, items past the service level; a queue's own page with status chips, one line per item, details and members; retry, validate, start processing", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "queues.work", "queues.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Work queues");
    const list = await screen.findByRole("table", { name: "Work queues list" });
    expect(await within(list).findByText("1 past it")).toBeTruthy();
    expect(within(list).getByText("4")).toBeTruthy();   // waiting: new and retry
    expect(within(list).getByRole("button", { name: "Actions for Vendor invoices" })).toBeTruthy();
    fireEvent.click(within(list).getByText("Vendor invoices"));
    const view = await screen.findByRole("dialog", { name: "Work queue Vendor invoices" });
    expect(screen.queryByRole("table", { name: "Work queues list" })).toBeNull();   // its own page, in place of the list
    const first = await within(view).findByRole("table", { name: "Work items" });
    expect(await within(first).findByText(/PDF.UNREADABLE/)).toBeTruthy();
    expect(within(first).getByText('{"vendor":"Acme"}')).toBeTruthy();   // the data in a column of its own
    expect(within(view).getByRole("tab", { name: "Work items (17)" })).toBeTruthy();
    const failedChip = within(within(view).getByRole("group", { name: "Items by status" })).getByRole("button", { name: /^Failed/ });
    fireEvent.click(failedChip);
    expect(failedChip.getAttribute("aria-pressed")).toBe("true");
    fireEvent.click(within(view).getByRole("tab", { name: "Details" }));
    expect(within(view).getByText("Attempts per item")).toBeTruthy();
    fireEvent.click(within(view).getByRole("tab", { name: "Members (0)" }));
    expect(within(view).getByText(/No members/)).toBeTruthy();
    fireEvent.click(within(view).getByRole("tab", { name: "Work items (17)" }));
    fireEvent.click(within(within(view).getByRole("group", { name: "Items by status" })).getByRole("button", { name: /^All/ }));
    const items = await within(view).findByRole("table", { name: "Work items" });
    await within(items).findByText("INV-1");
    fireEvent.click(within(items).getByLabelText("Select INV-1"));
    await act(async () => { fireEvent.click(within(view).getByRole("button", { name: "Retry" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "queues/q1/items/retry", body: { ids: ["i1"] } }));
    // an item the agent was unsure of: correct and approve
    fireEvent.click(within(items).getByText("INV-2"));
    const v = await screen.findByRole("dialog", { name: "Validate INV-2" });
    fireEvent.change(within(v).getByLabelText(/total \(40 %, unsure\)/), { target: { value: "125" } });
    await act(async () => { fireEvent.click(within(v).getByRole("button", { name: "Approve" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "queues/q1/items/i2/validate", body: { fields: { total: "125" } } }));
    await act(async () => { fireEvent.click(within(view).getByRole("button", { name: "Start processing" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "queues/q1/start" }));
  });

  it("opens Work queues from the Home figure with only the queues that have waiting items, most first (Phase 3.6)", async () => {
    history.replaceState(null, "", "#/queues?waiting=1");
    const { api } = fakeServer({ signedIn: admin });
    const base = api.queues.bind(api);
    api.queues = async () => [...await base(), { id: "q2", name: "Exceptions", max_attempts: 1, processing: false, counts: {} },
      { id: "q3", name: "Refunds", max_attempts: 1, processing: false, counts: { new: 9 } }];
    render(<ConsoleApp api={api} />);
    const table = await screen.findByRole("table", { name: "Work queues list" });
    await within(table).findByText("Refunds");
    expect(within(table).queryByText("Exceptions")).toBeNull();   // nothing waiting
    const names = within(table).getAllByRole("row").map((r) => r.textContent ?? "").filter((t) => /Refunds|Vendor invoices/.test(t));
    expect(names[0]).toContain("Refunds");   // 9 waiting before 4
    expect(screen.getByRole("group", { name: "Filters in use" }).textContent).toContain("Has waiting items");
    fireEvent.click(screen.getByLabelText("Has waiting items"));
    await within(table).findByText("Exceptions");
    await waitFor(() => expect(location.hash).toBe("#/queues"));
  });

  it("shows a queue's tags and exception kinds, filters by tag, and unlocks, tags, copies, moves and deletes finished items (G31)", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "queues.work", "queues.manage"] } as typeof admin });
    const base = api.queues.bind(api);
    api.queues = async () => [...await base(), { id: "q2", name: "Exceptions", max_attempts: 1, processing: false, counts: {} }];
    render(<ConsoleApp api={api} />);
    await go("Work queues");
    fireEvent.click(within(await screen.findByRole("table", { name: "Work queues list" })).getByText("Vendor invoices"));
    const view = await screen.findByRole("dialog", { name: "Work queue Vendor invoices" });
    const items = await within(view).findByRole("table", { name: "Work items" });
    await within(items).findByText("INV-1");
    expect(within(items).getByText("north")).toBeTruthy();
    expect(within(items).getByText("Business")).toBeTruthy();
    // filter by tag
    fireEvent.change(within(view).getByLabelText("Filter by tag"), { target: { value: "north" } });
    await waitFor(() => expect(calls.some((c) => c.route === "queues/q1/items" && (c.url ?? "").includes("tag=north"))).toBe(true));
    // unlock, tags, copy and move the ticked items
    fireEvent.click(within(items).getByLabelText("Select INV-1"));
    await act(async () => { fireEvent.click(within(view).getByRole("button", { name: "Unlock" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "queues/q1/items/unlock", body: { ids: ["i1"] } }));
    fireEvent.click(await within(items).findByLabelText("Select INV-1"));
    fireEvent.click(within(view).getByRole("button", { name: "Tags…" }));
    const tags = await screen.findByRole("dialog", { name: "Tags" });
    fireEvent.change(within(tags).getByLabelText("Add tags"), { target: { value: "urgent, late" } });
    await act(async () => { fireEvent.click(within(tags).getByRole("button", { name: "Save tags" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "queues/q1/items/tag", body: { ids: ["i1"], add: ["urgent", "late"], remove: [] } }));
    fireEvent.click(await within(items).findByLabelText("Select INV-1"));
    fireEvent.click(within(view).getByRole("button", { name: "Move to…" }));
    const move = await screen.findByRole("dialog", { name: "Move items" });
    await waitFor(() => expect(within(move).getByRole("option", { name: "Exceptions" })).toBeTruthy());
    fireEvent.change(within(move).getByLabelText("To the queue"), { target: { value: "q2" } });
    await act(async () => { fireEvent.click(within(move).getByRole("button", { name: "Move items" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "queues/q1/items/move", body: { to_queue: "q2", ids: ["i1"] } }));
    // delete finished items from the queue's menu
    fireEvent.keyDown(within(view).getByRole("button", { name: "More for Vendor invoices" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete finished items…" }));
    const purge = await screen.findByRole("dialog", { name: "Delete finished items" });
    fireEvent.change(within(purge).getByLabelText("Items"), { target: { value: "failed" } });
    fireEvent.change(within(purge).getByLabelText("Older than (hours, empty for any age)"), { target: { value: "24" } });
    await act(async () => { fireEvent.click(within(purge).getByRole("button", { name: "Delete" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "queues/q1/items/purge", body: { status: "failed", older_than_hours: 24 } }));
    // the encryption switch in the queue's settings, and its line in Details
    fireEvent.click(within(view).getByRole("tab", { name: "Details" }));
    expect(within(view).getByText("Not encrypted")).toBeTruthy();
    fireEvent.click(within(view).getByRole("button", { name: "Edit settings" }));
    const form = await screen.findByRole("dialog", { name: "Work queue Vendor invoices" });
    fireEvent.click(within(form).getByRole("switch", { name: "Encrypt item data" }));
    await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Save changes" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "queues/q1", body: expect.objectContaining({ encrypt_data: true }) }));
  });

  it("shows Run > Workflow runs: counts, where each run is and who it waits on, late; a run's steps and diagram; remind, skip, cancel; start with the start form", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "runs.start", "runs.stop"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Workflow runs");
    const list = await screen.findByRole("table", { name: "Workflow runs in progress" });
    const row = (await within(list).findByText("PO-42")).closest("tr")!;
    expect(within(row).getByText("Manager approval")).toBeTruthy();
    expect(within(row).getByText("admin")).toBeTruthy();   // waiting on, without the role: prefix
    expect(within(row).getByText("Late")).toBeTruthy();
    // the counts filter the list
    const counts = screen.getByRole("group", { name: "Counts" });
    expect(within(counts).getByRole("button", { name: /Failed/ }).textContent).toContain("1");
    fireEvent.click(within(counts).getByRole("button", { name: /Failed/ }));
    expect(await within(screen.getByRole("table", { name: "Finished workflow runs" })).findByText("PO-40")).toBeTruthy();
    expect(screen.queryByText("PO-41")).toBeNull();
    fireEvent.click(within(counts).getByRole("button", { name: /Failed/ }));
    expect(within(list).queryByText("PO-41")).toBeNull();
    // a menu per run: Cancel from the list, asked first
    fireEvent.keyDown(await within(list).findByRole("button", { name: "Actions for PO-42" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Cancel run…" }));
    expect(screen.getByRole("alert").textContent).toContain("Cancel the run PO-42?");
    fireEvent.click(screen.getByRole("button", { name: "Keep it" }));
    expect(screen.queryByRole("dialog", { name: "Workflow run PO-42" })).toBeNull();   // the menu does not open the run too
    // finished runs say why they ended
    fireEvent.click(screen.getByRole("tab", { name: /^Finished/ }));
    expect(await within(screen.getByRole("table", { name: "Finished workflow runs" })).findByText("ERP.DOWN: The ERP did not answer")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: /^In progress/ }));
    fireEvent.click(await within(screen.getByRole("table", { name: "Workflow runs in progress" })).findByText("PO-42"));
    const run = await screen.findByRole("dialog", { name: "Workflow run PO-42" });
    // every step: done, now (late, with who has it), to come
    const steps = await within(run).findByRole("list", { name: "Steps" });
    expect(within(steps).getAllByRole("listitem").map((l) => l.className)).toEqual(["cc-wf-step is-done", "cc-wf-step is-now", "cc-wf-step is-todo"]);
    expect(within(steps).getByText("now · late · admin")).toBeTruthy();
    fireEvent.click(within(run).getByRole("tab", { name: "Diagram" }));
    expect(within(run).getByRole("button", { name: "2 Manager approval, Approval, now" })).toBeTruthy();
    fireEvent.click(within(run).getByRole("tab", { name: /^History/ }));
    expect(within(run).getByText("Task given")).toBeTruthy();
    fireEvent.click(within(run).getByRole("tab", { name: /^People's tasks/ }));
    expect(within(run).getByText("Approve PO-42")).toBeTruthy();
    // operators: remind, and skip with a reason
    await act(async () => { fireEvent.click(within(run).getByRole("button", { name: "Remind" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "workflows/runs/w1/remind" }));
    fireEvent.click(within(run).getByRole("button", { name: "Skip step…" }));
    const skip = within(run).getByRole("group", { name: "Skip step" });
    expect((within(skip).getByRole("button", { name: "Skip step" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(skip).getByLabelText(/^Why skip/), { target: { value: "Approved by phone" } });
    await act(async () => { fireEvent.click(within(skip).getByRole("button", { name: "Skip step" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "workflows/runs/w1/skip", body: { reason: "Approved by phone", stage: "approve" } }));
    fireEvent.click(within(run).getByRole("button", { name: "Cancel run…" }));
    fireEvent.change(within(run).getByLabelText("Why cancel this run?"), { target: { value: "Duplicate" } });
    await act(async () => { fireEvent.click(within(run).getByRole("button", { name: "Cancel run" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "workflows/runs/w1/cancel", body: { reason: "Duplicate" } }));
    fireEvent.click(within(run).getByRole("button", { name: "Close" }));
    fireEvent.click(screen.getByRole("button", { name: "Start a workflow" }));
    const st = await screen.findByRole("dialog", { name: "Start a workflow" });
    fireEvent.change(await within(st).findByLabelText("Amount *"), { target: { value: "500" } });
    fireEvent.change(within(st).getByLabelText(/^Reference/), { target: { value: "PO-43" } });
    await act(async () => { fireEvent.click(within(st).getByRole("button", { name: "Start" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "workflows/start", body: { path: "Finance/Purchase approval.process.json", data: { amount: 500 }, reference: "PO-43" } }));
  });

  it("shows Shared Global values with types, your own value, and a typed value created", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "globals.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Shared Global values");
    const list = await screen.findByRole("table", { name: "Shared values list" });
    expect(await within(list).findByText("$global.max_amount")).toBeTruthy();
    expect(within(list).getByText("Number")).toBeTruthy();
    // a menu per value: your own value, the name to copy, Delete asked first
    fireEvent.keyDown(within(list).getByRole("button", { name: "Actions for $global.max_amount" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    expect(screen.getByRole("alert").textContent).toContain("Delete $global.max_amount?");
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(calls.some((c) => c.method === "DELETE" && c.route === "globals/max_amount")).toBe(false);
    fireEvent.keyDown(within(list).getByRole("button", { name: "Actions for $global.reports_folder" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Set my own value" }));
    const mine = await screen.findByRole("dialog", { name: "Your value of reports_folder" });
    await act(async () => { fireEvent.click(within(mine).getByRole("button", { name: "Use the shared one" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "DELETE", route: "globals/reports_folder/mine" }));
    fireEvent.click(screen.getByRole("button", { name: "Create value" }));
    const c = await screen.findByRole("dialog", { name: "Create shared value" });
    fireEvent.change(within(c).getByLabelText(/^Name/), { target: { value: "retries" } });
    fireEvent.change(within(c).getByLabelText("Type"), { target: { value: "number" } });
    fireEvent.change(within(c).getByLabelText("Value"), { target: { value: "x" } });
    fireEvent.click(within(c).getByRole("button", { name: "Create value" }));
    expect(within(c).getByText("The value is not a number.")).toBeTruthy();
    fireEvent.change(within(c).getByLabelText("Value"), { target: { value: "3" } });
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create value" })); });
    // manage review SD2: a new value is created (POST), never written over an existing one
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "globals", body: { name: "retries", value: 3, changeable: false, type: "number", description: "" } }));  // the server checks the type too
  });

  it("keeps mail accounts once: health and details, Test now, the vendor from the address, the password from the vault, rules and Not matched (MA-3)", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "globals.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("App connections");
    const list = await screen.findByRole("table", { name: "Mail accounts" });
    expect(within(list).getByText("Working")).toBeTruthy();
    const detail = screen.getByRole("complementary", { name: "Mail account AP invoices mailbox" });
    expect(within(detail).getByText("Microsoft 365 · Sign in with Microsoft")).toBeTruthy();
    expect(within(detail).getByText("team:finance")).toBeTruthy();
    expect(within(detail).getByText("Process ap, Trigger trg_1")).toBeTruthy();
    await act(async () => { fireEvent.click(within(detail).getByRole("button", { name: "Test now" })); });
    expect(await screen.findByText("Reached the Inbox of invoices@contoso.com.")).toBeTruthy();

    // its rules in order, how they apply, and Not matched sent on by hand
    fireEvent.click(within(detail).getByRole("button", { name: "Mail rules" }));
    const rules = await screen.findByRole("dialog", { name: "Mail rules: AP invoices mailbox" });
    const order = await within(rules).findByRole("table", { name: "Rules in order" });
    expect(within(order).getAllByRole("row").slice(1).map((r) => r.textContent)).toEqual(["1Supplier invoicesfrom @acme.com · has a PDF fileProcess apLeave it18", "2Credit notessubject has credit noteTrigger Tell AP leadMark as read3"]);
    await act(async () => { fireEvent.click(within(order).getByRole("button", { name: "Move Credit notes up" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "mail-accounts/mail_1/rules/order", body: { ids: ["mrule_2", "mrule_1"] } }));
    const waiting = within(rules).getByRole("region", { name: "Not matched" });
    fireEvent.change(within(waiting).getByLabelText("Send Quotation Q-2041 to"), { target: { value: "mrule_1" } });
    await act(async () => { fireEvent.click(within(waiting).getByRole("button", { name: "Send" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "mail-unmatched/mun_1/send", body: { rule: "mrule_1" } }));
    await act(async () => { fireEvent.click(within(rules).getByRole("button", { name: "Check now" })); });
    expect(await screen.findByText("2 new emails, 1 sent on, 1 not matched.")).toBeTruthy();
    fireEvent.click(within(rules).getByRole("button", { name: "Done" }));

    // a new account: the address finds the vendor; the app password comes from the vault
    fireEvent.click(screen.getByRole("button", { name: "New mail account" }));
    const d = await screen.findByRole("dialog", { name: "New mail account" });
    const add = within(d).getByRole("button", { name: "Add mail account" }) as HTMLButtonElement;
    fireEvent.change(within(d).getByLabelText("Email address"), { target: { value: "invoices@acme-trading.com" } });
    await waitFor(() => expect(within(d).getByRole("button", { name: /Gmail, Google Workspace/ }).getAttribute("aria-pressed")).toBe("true"), { timeout: 2000 });
    expect(within(d).getByText(/Found: Gmail, Google Workspace, from where acme-trading.com's mail goes \(aspmx.l.google.com\)/)).toBeTruthy();
    expect(within(d).getByRole("link", { name: /Make an app password at Gmail, Google Workspace/ })).toBeTruthy();
    expect(within(d).getByText(/Server imap.gmail.com, port 993, SSL\/TLS/)).toBeTruthy();
    expect(add.disabled).toBe(true);                                                     // no password chosen yet
    fireEvent.change(await within(d).findByLabelText("Vault folder"), { target: { value: "finance" } });
    fireEvent.change(within(d).getByLabelText("Credential"), { target: { value: "erp" } });
    fireEvent.change(within(d).getByLabelText("Attribute"), { target: { value: "password" } });
    expect(add.disabled).toBe(false);
    await act(async () => { fireEvent.click(add); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "mail-accounts",
      body: expect.objectContaining({ name: "invoices@acme-trading.com", provider: "gmail", address: "invoices@acme-trading.com", sign_in: "app_password", secret_ref: "finance/erp/password" }) }));
    expect(await screen.findByText("Added the mail account invoices@acme-trading.com.")).toBeTruthy();
  });

  it("shows Connections with settings and vault references, and creates one by its toolkit's inputs", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "globals.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("App connections");
    fireEvent.click(await screen.findByRole("tab", { name: "Toolkit connections" }));   // MA-3: mail accounts come first
    const list = await screen.findByRole("table", { name: "Connections list" });
    expect(await within(list).findByText("password → snow/api/password")).toBeTruthy();
    // one line per connection, its description on hover; a menu per connection with Delete asked first
    expect(within(list).getByText("SNOW prod").getAttribute("title")).toBe("Incidents");
    expect(within(list).queryByText("Incidents")).toBeNull();
    fireEvent.keyDown(within(list).getByRole("button", { name: "Actions for SNOW prod" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    expect(screen.getByRole("alert").textContent).toContain("Delete the connection SNOW prod?");
    expect(screen.queryByRole("dialog")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(calls.some((c) => c.method === "DELETE")).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "Create connection" }));
    const c = await screen.findByRole("dialog", { name: "Create connection" });
    fireEvent.change(within(c).getByLabelText("Name"), { target: { value: "SF" } });
    fireEvent.change(within(c).getByLabelText("Toolkit"), { target: { value: "salesforce" } });
    fireEvent.change(within(c).getByLabelText("domain"), { target: { value: "acme.my.salesforce.com" } });
    fireEvent.change(within(c).getByLabelText("token (vault reference)"), { target: { value: "sf/api/token" } });
    await act(async () => { fireEvent.click(within(c).getByRole("button", { name: "Create connection" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "saved-connections/SF",
      body: { package: "salesforce", description: "", values: { domain: "acme.my.salesforce.com" }, credentials: { token: "sf/api/token" }, create: true } }));   // manage review: a new name only
  });

  it("shows Agent ToolKits: versions and usage, a warning before switching off, agents updated to a new version range", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "repo.checkin"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Agent ToolKits");
    const list = await screen.findByRole("table", { name: "Toolkits list" });
    expect(await within(list).findByText("2.1.0, 1.4.0 (default 2.1.0)")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Source"), { target: { value: "own" } });
    await waitFor(() => expect(within(list).queryByText("Excel")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "Clear filters" }));
    // one line per toolkit, its id on hover; switching only from the menu, switching off asked first
    expect((await within(list).findByText("Excel")).closest("td")!.getAttribute("title")).toBe("excel");
    expect(within(list).queryByRole("button", { name: "Switch off" })).toBeNull();
    fireEvent.keyDown(within(list).getByRole("button", { name: "Actions for Excel" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Switch off…" }));
    const off = await screen.findByRole("dialog", { name: "Switch off Excel" });
    expect(within(off).getByText(/3 agents use Excel/)).toBeTruthy();
    await act(async () => { fireEvent.click(within(off).getByRole("button", { name: "Switch off" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PATCH", route: "toolkits/excel", body: { enabled: false } }));
    // a toolkit opens as its own page: the agents that use it, updating them, its details
    fireEvent.click(within(list).getByText("Excel"));
    const v = await screen.findByRole("dialog", { name: "Toolkit Excel" });
    expect(screen.queryByRole("table", { name: "Toolkits list" })).toBeNull();
    const agents = within(v).getByRole("table", { name: "Agents using the toolkit" });
    expect(await within(agents).findByText("^1.0.0")).toBeTruthy();
    expect(within(agents).getByText("Finance")).toBeTruthy();
    expect(within(v).getByText(/1 needs another version/)).toBeTruthy();
    await act(async () => { fireEvent.click(within(v).getByRole("button", { name: "Update agents" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "toolkits/excel/update-agents", body: { range: "^2.0.0" } }));
    fireEvent.click(within(v).getByRole("tab", { name: "Details" }));
    expect(within(v).getByText("Versions installed")).toBeTruthy();
    fireEvent.click(within(v).getByRole("button", { name: "Close" }));
    // Stop trusting a publisher is asked first
    fireEvent.click(await screen.findByRole("button", { name: "Trusted publishers" }));
    const pubs = await screen.findByRole("dialog", { name: "Trusted publishers" });
    fireEvent.click(await within(pubs).findByRole("button", { name: "Stop trusting…" }));
    expect(within(pubs).getByRole("alert").textContent).toContain("Stop trusting acme?");
    expect(calls.some((c) => c.method === "DELETE" && c.route === "toolkits/publishers/acme")).toBe(false);
    await act(async () => { fireEvent.click(within(within(pubs).getByRole("alert")).getByRole("button", { name: "Stop trusting" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "DELETE", route: "toolkits/publishers/acme" }));
  });

  it("gets toolkits from the store: trust state, fingerprint confirmed before trusting, works-with, links to the store page (Get from Store, 3 Dec 2026)", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Agent ToolKits");
    fireEvent.click(await screen.findByRole("button", { name: "From the store" }));
    const d = await screen.findByRole("dialog", { name: "Toolkits from the store" });
    const t = await within(d).findByRole("table", { name: "Toolkits in the store" });
    const excel = within(t).getByText("Acme Excel").closest("tr")!;
    expect(within(excel).getByText("Trusted")).toBeTruthy();
    expect(within(excel).getByText("1.0.0")).toBeTruthy();
    expect(within(excel).getByRole("link", { name: "Open in store ↗" }).getAttribute("href")).toBe("https://store.oneofficeautomation.com/items/acme-excel");
    expect(within(excel).getByRole("link", { name: "Open in store ↗" }).getAttribute("rel")).toContain("noopener");
    expect(within(excel).queryByRole("button", { name: /Trust publisher/ })).toBeNull();
    const ocr = within(t).getByText("Gamma OCR").closest("tr")!;
    expect(within(ocr).getByText("Needs 99.0.0 or later")).toBeTruthy();
    expect(within(ocr).getByText("Other key trusted")).toBeTruthy();
    // trusting is confirmed with the fingerprint; nothing is sent before
    fireEvent.click(within(within(t).getByText("Beta PDF").closest("tr")!).getByRole("button", { name: "Trust publisher…" }));
    expect(within(d).getByRole("alert").textContent).toContain("1111 2222 3333 4444");
    expect(calls.some((c) => c.method === "POST" && c.route === "toolkits/publishers")).toBe(false);
    await act(async () => { fireEvent.click(within(within(d).getByRole("alert")).getByRole("button", { name: "Trust" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "toolkits/publishers", body: { publisher: "beta", public_key: "MCowBQYDK2VwAyEB" } }));
    // another key already trusted under the name: said so, and the button says it replaces it
    fireEvent.click(within(ocr).getByRole("button", { name: "Replace key…" }));
    expect(within(d).getByRole("alert").textContent).toContain("trusted here with another key");
    fireEvent.click(within(within(d).getByRole("alert")).getByRole("button", { name: "Cancel" }));
    // download in the store, then upload as before
    fireEvent.click(within(d).getByRole("button", { name: "Upload toolkit" }));
    expect(await screen.findByRole("dialog", { name: "Upload toolkit" })).toBeTruthy();
  });

  it("shows a store template's publisher, store page, version and update; one needing a newer product cannot be installed (Get from Store, 3 Dec 2026)", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "lifecycle.import"] } as typeof admin });
    api.templates = async () => ({ can_share: false, can_arrange: false, categories: ["Finance"], problem: null, templates: [
      { id: "inv", source: "vendor", name: "Invoice intake", category: "Finance", publisher: "Sample Partner Ltd", agents: ["Invoice intake.flow.json"], version: "1.1.0",
        page: "https://store.oneofficeautomation.com/items/invoice-intake", compatible: true, installed_version: "1.0.0", installed_folder: "Finance", update_available: true },
      { id: "fut", source: "vendor", name: "Future thing", category: "Finance", publisher: "ONEOFFICEAUTOMATION", agents: ["Future thing.flow.json"], version: "1.0.0", min_product: "99.0.0", compatible: false }] });
    render(<ConsoleApp api={api} />);
    await go("Templates");
    const list = await screen.findByRole("table", { name: "Templates" });
    const row = (await within(list).findByText("Invoice intake")).closest("tr")!;
    expect(within(row).getByText("Sample Partner Ltd")).toBeTruthy();
    expect(within(row).getByText("1.1.0")).toBeTruthy();
    expect(within(row).getByText("Update available")).toBeTruthy();
    expect(within(within(list).getByText("Future thing").closest("tr")!).getByText("Needs 99.0.0+")).toBeTruthy();
    fireEvent.click(within(list).getByText("Future thing"));
    const fut = await screen.findByRole("dialog", { name: "About Future thing" });
    expect((within(fut).getByRole("button", { name: "Install" }) as HTMLButtonElement).disabled).toBe(true);
    expect(within(fut).getByText(/Needs ONEOFFICEAUTOMATION 99.0.0 or later/)).toBeTruthy();
    fireEvent.click(within(fut).getByRole("button", { name: "Close" }));
    fireEvent.click(within(await screen.findByRole("table", { name: "Templates" })).getByText("Invoice intake"));
    const about = await screen.findByRole("dialog", { name: "About Invoice intake" });
    expect(within(about).getByRole("link", { name: "View in store ↗" }).getAttribute("href")).toBe("https://store.oneofficeautomation.com/items/invoice-intake");
    fireEvent.click(within(about).getByRole("button", { name: "Update to 1.1.0…" }));
    const up = await screen.findByRole("dialog", { name: "Update Invoice intake" });
    expect(within(up).getByText(/The live versions do not change/)).toBeTruthy();
    await act(async () => { fireEvent.click(within(up).getByRole("button", { name: "Update" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "templates/update", body: { source: "vendor", id: "inv" } }));
  });

  it("opens Build > Agents from an old Setup address (#/setup), as the install guide left the console (16 Dec 2026)", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    history.replaceState(null, "", "#/setup");
    render(<ConsoleApp api={api} />);
    await waitFor(() => expect(location.hash).toBe("#/automation"));
    expect(calls.some((c) => c.route === "setup" || c.route.startsWith("setup/"))).toBe(false);
  });

  it("fills in a new connection from the OneChat flow assistant preset and keeps the choice shown (S6)", async () => {
    const { api } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await screen.findByRole("navigation", { name: "One CommandCenter" });
    await go("Model connections");
    await screen.findByRole("table", { name: "Model connections list" });
    fireEvent.click(screen.getAllByRole("button", { name: "Create connection" })[0]);
    const d = await screen.findByRole("dialog", { name: "Create model connection" });
    fireEvent.change(within(d).getByLabelText("Start from"), { target: { value: "onechat" } });
    expect((within(d).getByLabelText("Start from") as HTMLSelectElement).value).toBe("onechat");
    expect((within(d).getByLabelText("Model or deployment") as HTMLInputElement).value).toBe("ooa-flow-assistant");
    expect((within(d).getByLabelText("Provider") as HTMLSelectElement).value).toBe("openai_compatible");
    expect(within(d).getByRole("note").textContent).toContain("A OneChat model");
  });

  it("shows the AI pages: model connections with budget and test, a prompt skill saved as a new version, AI governance by model and agent", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "skills.manage"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await screen.findByRole("navigation", { name: "One CommandCenter" });
    await go("Model connections");
    const mc = await screen.findByRole("table", { name: "Model connections list" });
    expect(await within(mc).findByText("Masks personal data, Checks answers")).toBeTruthy();
    expect(within(mc).getByRole("img", { name: "90% of the budget" })).toBeTruthy();
    // a menu per connection: Test connection from the row, Delete asked first
    fireEvent.keyDown(within(mc).getByRole("button", { name: "Actions for company-gpt" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Test connection" })); });
    expect(await screen.findByText("company-gpt: connected in 120 ms: pong.")).toBeTruthy();
    fireEvent.keyDown(within(mc).getByRole("button", { name: "Actions for company-gpt" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    expect(screen.getByRole("alert").textContent).toContain("Delete the model connection company-gpt?");
    fireEvent.click(within(screen.getByRole("alert")).getByRole("button", { name: "Cancel" }));
    expect(calls.some((c) => c.method === "DELETE" && c.route.startsWith("connections/"))).toBe(false);
    fireEvent.click(within(mc).getByText("company-gpt"));
    const d = await screen.findByRole("dialog", { name: "Model connection company-gpt" });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Test connection" })); });
    expect(await within(d).findByText("Connected in 120 ms: pong")).toBeTruthy();
    fireEvent.click(within(d).getByRole("button", { name: "Cancel" }));
    await go("Prompt skills");
    fireEvent.click(await within(await screen.findByRole("table", { name: "Skills list" })).findByText("summarise"));
    const sk = await screen.findByRole("dialog", { name: "summarise (v2)" });
    expect((within(sk).getByLabelText("Input 1 name") as HTMLInputElement).value).toBe("text");   // the prompt's input, in the inputs table
    fireEvent.change(within(sk).getByLabelText(/^Prompt/), { target: { value: "Summarise ${text} for ${reader}" } });
    await act(async () => { fireEvent.click(within(sk).getByRole("button", { name: "Save as a new version" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "skills/summarise", body: expect.objectContaining({
      definition: expect.objectContaining({ prompt: "Summarise ${text} for ${reader}", output: "text", temperature: 0.2,
        inputs: [{ name: "text" }, { name: "reader", type: "text" }] }) }) }));
    // a skill opens as its own page, with its versions; deleting from the list asks first
    expect(screen.queryByRole("table", { name: "Skills list" })).toBeNull();
    fireEvent.click(within(sk).getByRole("tab", { name: /^Versions/ }));
    expect(within(sk).getByRole("table", { name: "Versions list" })).toBeTruthy();
    fireEvent.click(within(sk).getByRole("button", { name: "Close" }));
    const skills = await screen.findByRole("table", { name: "Skills list" });
    expect(within(skills).getByText("summarise").closest("td")!.getAttribute("title")).toBe("Short summary");
    fireEvent.keyDown(within(skills).getByRole("button", { name: "Actions for summarise" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    expect(screen.getByRole("alert").textContent).toContain("Delete summarise and its versions?");
    fireEvent.click(within(screen.getByRole("alert")).getByRole("button", { name: "Cancel" }));
    expect(calls.some((c) => c.method === "DELETE" && c.route === "skills/summarise")).toBe(false);
    await go("AI governance");
    expect(await screen.findByText("Calls with personal data masked")).toBeTruthy();
    expect(await within(screen.getByRole("table", { name: "Recent AI calls" })).findByText("Person 1")).toBeTruthy();
    // By agent in the same panel; an agent's row shows its calls (the agent filter, in the address)
    fireEvent.click(screen.getByRole("tab", { name: /^By agent/ }));
    fireEvent.click(within(screen.getByRole("table", { name: "By agent" })).getByText("Invoice intake"));
    expect(screen.getByRole("tab", { name: /^Calls/ }).getAttribute("aria-selected")).toBe("true");
    expect(screen.getByText("Agent: Invoice intake")).toBeTruthy();
  });

  it("shows Agent APIs: where each runs and its calls; a new one shows its token once with an example call", async () => {
    const { api, calls } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    await go("Agent APIs");
    const list = await screen.findByRole("table", { name: "Agent APIs list" });
    expect(await within(list).findByText("Pool Finance pool")).toBeTruthy();
    // laid out as Automation: the agents' folders on the left, the address in its row with Copy
    expect(within(screen.getByRole("navigation", { name: "Folders" })).getByRole("button", { name: /^Finance/ })).toBeTruthy();
    expect(within(list).getByRole("button", { name: "Copy the address of Invoice lookup" })).toBeTruthy();
    fireEvent.click(within(list).getByText("Invoice lookup"));
    const d = await screen.findByRole("dialog", { name: "Agent API Invoice lookup" });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Switch off" })); });
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ method: "PATCH", route: "apitasks/a1", body: { enabled: false } })));   // the call may land after the click under load
    fireEvent.click(screen.getByRole("button", { name: "Create Agent API" }));
    const n = await screen.findByRole("dialog", { name: "Create Agent API" });
    fireEvent.change(within(n).getByLabelText("Name"), { target: { value: "Lookup" } });
    await waitFor(() => expect((within(n).getByLabelText("Agent (its live version)") as HTMLSelectElement).value).toBe("Finance/Invoice intake.flow.json"));
    fireEvent.click(within(n).getByLabelText("One CommandCenter (serverless)"));
    await act(async () => { fireEvent.click(within(n).getByRole("button", { name: "Create Agent API" })); });
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "apitasks", body: expect.objectContaining({ name: "Lookup", serverless: true, timeout_seconds: 60 }) })));
    const t = await screen.findByRole("dialog", { name: "Agent API Lookup: its token" });
    expect(within(t).getByLabelText("Token").textContent).toBe("tok-new");
    expect(within(t).getByText(/curl -X POST/).textContent).not.toContain("tok-new");   // the example never repeats the token
    fireEvent.click(within(t).getByRole("button", { name: "Done" }));
    // an Agent API is a kind of automation: Automation marks the agent, and its menu leads to its Agent API
    await go("Agents");
    const agents = await screen.findByRole("table", { name: "Agents list" });
    const row = (await within(agents).findByText("Invoice intake")).closest("tr")!;
    expect(await within(row).findByText("API")).toBeTruthy();
  });

  it("opens Create Agent API with the agent chosen when Agents sends it (#/apitasks?new=)", async () => {
    location.hash = "#/apitasks?new=" + encodeURIComponent("Finance/Invoice intake.flow.json");
    const { api } = fakeServer({ signedIn: admin });
    render(<ConsoleApp api={api} />);
    const n = await screen.findByRole("dialog", { name: "Create Agent API" });
    expect((within(n).getByLabelText("Name") as HTMLInputElement).value).toBe("Invoice intake");
    await waitFor(() => expect((within(n).getByLabelText("Agent (its live version)") as HTMLSelectElement).value).toBe("Finance/Invoice intake.flow.json"));
    expect(location.hash).toBe("#/apitasks");
    location.hash = "";
  });

  it("shows Templates (Manage > Platform) laid out as Agents: a folder tree, folders made and templates moved, install into a folder; an agent shared as a template from its own menu", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "lifecycle.import", "lifecycle.export"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Templates");
    const list = await screen.findByRole("table", { name: "Templates" });   // laid out as Automation: a category tree and one table
    expect(await within(list).findByText("Shared by Contoso")).toBeTruthy();
    fireEvent.click(within(screen.getByRole("navigation", { name: "Folders" })).getByRole("button", { name: /^Finance/ }));
    await waitFor(() => expect(within(list).queryByText("Password reset")).toBeNull());
    // administrators arrange the templates in folders of their own, as in Automation
    fireEvent.keyDown(screen.getByRole("button", { name: "Create" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "New folder in Finance" }));
    const nf = await screen.findByRole("dialog", { name: "New folder" });
    fireEvent.change(within(nf).getByLabelText(/^Folder/), { target: { value: "Finance/Invoices/2026" } });
    await act(async () => { fireEvent.click(within(nf).getByRole("button", { name: "Create folder" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "templates/folders",
      body: { folders: ["Finance", "IT", "Finance/Invoices", "Finance/Invoices/2026"], placed: { "vendor:inv": "Finance", "region:pw": "IT" } } }));
    fireEvent.click(within(screen.getByRole("navigation", { name: "Folders" })).getByRole("button", { name: /^Finance/ }));
    fireEvent.keyDown(within(within(list).getByText("Invoice intake").closest("tr")!).getByRole("button", { name: "Actions for Invoice intake" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Move to folder…" }));
    const mv = await screen.findByRole("dialog", { name: "Move Invoice intake" });
    fireEvent.change(within(mv).getByLabelText("To the folder"), { target: { value: "IT" } });
    await act(async () => { fireEvent.click(within(mv).getByRole("button", { name: "Move" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "templates/folders", body: { folders: ["Finance", "IT"], placed: { "vendor:inv": "IT", "region:pw": "IT" } } }));
    fireEvent.keyDown(screen.getByRole("button", { name: "Actions for the folder Finance" }), { key: "Enter" });
    expect(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Rename or move folder" })).toBeTruthy();
    expect(within(screen.getByRole("menu")).queryByRole("menuitem", { name: "Delete folder…" })).toBeNull();   // it holds a template
    fireEvent.keyDown(screen.getByRole("menu"), { key: "Escape" });
    // already in Automation (Finance): the row says where; its page lists what is inside and installs it again
    const row = within(list).getByText("Invoice intake").closest("tr")!;
    expect(within(row).getByText("Installed")).toBeTruthy();
    expect(within(row).getAllByText("Finance").length).toBeGreaterThan(0);
    fireEvent.click(within(row).getByText("Invoice intake"));
    const about = await screen.findByRole("dialog", { name: "About Invoice intake" });
    expect(within(about).getByText("Read PDF")).toBeTruthy();
    fireEvent.click(within(about).getByRole("button", { name: "Install again into…" }));
    const i = await screen.findByRole("dialog", { name: "Install Invoice intake" });
    fireEvent.change(within(i).getByLabelText("Folder"), { target: { value: "Finance/From templates" } });
    await act(async () => { fireEvent.click(within(i).getByRole("button", { name: "Install" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "templates/install", body: { source: "vendor", id: "inv", folder: "Finance/From templates" } }));
    fireEvent.click(within(screen.getByRole("dialog", { name: "About Invoice intake" })).getByRole("button", { name: "Close" }));
    // review round (26 Nov 2026): no Share here any more; a developer shares a live agent from its menu in Build > Agents
    fireEvent.keyDown(screen.getAllByRole("button", { name: "Manage" }).find((b) => !b.closest("nav"))!, { key: "Enter" });
    expect(within(await screen.findByRole("menu")).queryByRole("menuitem", { name: /Share/ })).toBeNull();
    fireEvent.keyDown(screen.getByRole("menu"), { key: "Escape" });
    await go("Agents");
    const agents = await screen.findByRole("table", { name: "Agents list" });
    fireEvent.keyDown(within(within(agents).getByText("Invoice intake").closest("tr")!).getByRole("button", { name: "Actions for Invoice intake" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Share as template…" }));
    const sh = await screen.findByRole("dialog", { name: "Share as template" });
    await waitFor(() => expect((within(sh).getByLabelText("Agent") as HTMLSelectElement).value).toBe("Finance/Invoice intake.flow.json"));
    await act(async () => { fireEvent.click(within(sh).getByRole("button", { name: "Share" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "templates/share", body: { path: "Finance/Invoice intake.flow.json", name: "Invoice intake", description: "", category: "Finance" } }));
  });

  it("shows Agents in the public workspace: a folder tree pane, files and folders, folder permissions, an agent's versions compared, a version asked to go live, a run, approvals, recovery", async () => {
    const { api, calls } = fakeServer({ signedIn: { ...admin, permissions: [...admin.permissions, "repo.checkin", "repo.delete", "repo.permissions", "runs.start"] } as typeof admin });
    render(<ConsoleApp api={api} />);
    await go("Agents");
    const list = await screen.findByRole("table", { name: "Agents list" });
    expect(await within(list).findByText("By vic")).toBeTruthy();
    // the columns are the same as the Private workspace's Public tab; the folder because subfolders are included
    expect(within(list).getAllByRole("columnheader").map((h) => h.textContent)).toEqual(["Name", "Folder", "Type", "Version", "Live", "Checked out", "Last modified", "Actions"]);
    fireEvent.click(screen.getByRole("button", { name: "Columns" }));
    fireEvent.click(within(await screen.findByRole("group", { name: "Columns shown" })).getByLabelText("Code analysis"));
    fireEvent.click(screen.getByRole("button", { name: "Done" }));
    expect(within(list).getByRole("columnheader", { name: "Code analysis" })).toBeTruthy();
    // the Automation page: the folder tree pane, and subfolders listed first in the files-and-folders pane
    expect(screen.getByRole("heading", { name: "Agents" })).toBeTruthy();
    expect(within(list).getAllByRole("row").some((r) => r.classList.contains("cc-folder-row"))).toBe(true);
    expect(screen.getByLabelText("Include subfolders")).toBeTruthy();
    expect(within(list).getByText("Workflow")).toBeTruthy();
    fireEvent.click(within(screen.getByRole("navigation", { name: "Folders" })).getByRole("button", { name: /^Finance/ }));
    await waitFor(() => expect(within(list).queryByText("Onboard")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "Folder permissions" }));
    const perm = await screen.findByRole("dialog", { name: "Permissions of Finance" });
    expect(await within(perm).findByLabelText("Access of Role: bot_runner")).toBeTruthy();
    // people, teams and roles from one box; nobody has to type a name exactly
    const who = within(perm).getByLabelText("Add people, teams or roles");
    fireEvent.focus(who);
    fireEvent.change(who, { target: { value: "vic" } });
    fireEvent.mouseDown(await within(perm).findByRole("option", { name: /^User: vic/ }));
    fireEvent.change(within(perm).getByLabelText("Access"), { target: { value: "edit" } });
    fireEvent.click(within(perm).getByRole("button", { name: "Add" }));
    await act(async () => { fireEvent.click(within(perm).getByRole("button", { name: "Save" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", route: "repo/permissions", body: { folder: "Finance",
      permissions: [{ principal: "role:bot_runner", access: "run" }, { principal: "user:vic", access: "edit" }] } }));

    fireEvent.click(within(list).getByText("Invoice intake"));
    const d = await screen.findByRole("dialog", { name: "Invoice intake" });
    // the agent line by line: numbered steps, a block that closes, the chosen line's settings
    const steps = await within(d).findByRole("list", { name: "Steps" });
    expect(within(steps).getByText("Open workbook")).toBeTruthy();
    expect(within(steps).getByText("$total is greater than 1000")).toBeTruthy();
    // as OneAgentStudio's step list: START, numbered lines, END; a block folds
    expect([...steps.querySelectorAll(".st-step-n")].map((n) => n.textContent)).toEqual(["1", "2", "3"]);
    expect(steps.querySelector(".st-start")).toBeTruthy();
    fireEvent.click(within(steps).getByRole("button", { name: "Fold line 2" }));
    expect(steps.querySelectorAll(".st-step-n")).toHaveLength(2);
    expect(within(steps).getByText("1 step folded")).toBeTruthy();
    fireEvent.click(within(steps).getByText("Open workbook"));
    expect(within(within(d).getByRole("complementary", { name: "The selected line" })).getByText("march.xlsx")).toBeTruthy();
    fireEvent.click(within(d).getByRole("tab", { name: "Inputs and details" }));
    expect(await within(d).findByText("Who sent it")).toBeTruthy();
    fireEvent.click(within(d).getByRole("tab", { name: "Dependencies" }));
    expect(await within(d).findByText("ooa.excel")).toBeTruthy();
    expect(within(d).getByText("2 agents in folders you cannot see")).toBeTruthy();
    expect(within(d).getByText("hidden-1").title).toBe("In a folder you cannot see");
    fireEvent.click(within(d).getByRole("tab", { name: /^Versions/ }));
    const versions = within(d).getByRole("table", { name: "Versions" });
    fireEvent.click(await within(versions).findByLabelText("Select v2"));
    fireEvent.click(within(versions).getByLabelText("Select v3"));
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Compare" })); });
    // Phase 2.9: the steps compared by id (v3 adds an If with a Log inside), and the raw files with Show as text
    const cmp = await screen.findByRole("dialog", { name: "v2 to v3 of Invoice intake" });
    expect(within(cmp).getByRole("status").textContent).toBe("Steps: 2 added");
    expect(within(within(cmp).getByRole("list", { name: "Step changes" })).getByRole("button", { name: /^Line 3, .*, added$/ })).toBeTruthy();
    fireEvent.click(within(cmp).getByRole("button", { name: "Show as text" }));
    expect(within(cmp).getByText(/line\(s\) added, 0 removed/)).toBeTruthy();
    fireEvent.click(within(cmp).getByRole("button", { name: "Show the steps" }));
    fireEvent.click(within(cmp).getByRole("button", { name: /^Line 2, .*, added$/ }));   // opens the step in its version's view
    expect(screen.queryByRole("dialog", { name: "v2 to v3 of Invoice intake" })).toBeNull();
    expect(within(d).getByRole("tab", { name: /^Steps/ }).getAttribute("aria-selected")).toBe("true");
    expect((within(d).getByLabelText("Version shown") as HTMLSelectElement).value).toBe("3");
    fireEvent.click(within(d).getByRole("tab", { name: /^Versions/ }));
    fireEvent.click(within(within(d).getByRole("table", { name: "Versions" })).getByRole("button", { name: "Ask to make live" }));
    fireEvent.change(within(d).getByLabelText(/Ask for v2 to go live/), { target: { value: "Roll back" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Ask" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "repo/production", body: { path: "Finance/Invoice intake.flow.json", version: 2, comment: "Roll back" } }));

    fireEvent.click(within(await screen.findByRole("table", { name: "Agents list" })).getByText("Invoice intake"));   // back in the folder: the list is drawn again
    fireEvent.click(within(await screen.findByRole("dialog", { name: "Invoice intake" })).getByRole("button", { name: "Run" }));
    const run = await screen.findByRole("dialog", { name: "Run Invoice intake" });
    fireEvent.change(await within(run).findByLabelText(/^vendor/), { target: { value: "Acme" } });
    await waitFor(() => expect((within(run).getByLabelText("Run on") as HTMLSelectElement).value).toBe("d:d1"));
    await act(async () => { fireEvent.click(within(run).getByRole("button", { name: "Run" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "runs", body: { bot_path: "Finance/Invoice intake.flow.json", device_id: "d1", inputs: { vendor: "Acme" }, mode: "unattended", priority: 0, callback_url: null } }));
    // 13 Nov 2026 (item 8, from the classic console): run-as users, run mode, priority and a result callback
    if (!screen.queryByRole("dialog", { name: "Invoice intake" })) fireEvent.click(within(await screen.findByRole("table", { name: "Agents list" })).getByText("Invoice intake"));
    fireEvent.click(within(await screen.findByRole("dialog", { name: "Invoice intake" })).getByRole("button", { name: "Run" }));
    const run2 = await screen.findByRole("dialog", { name: "Run Invoice intake" });
    fireEvent.change(await within(run2).findByLabelText(/^vendor/), { target: { value: "Acme" } });
    fireEvent.change(within(run2).getByLabelText("Run on"), { target: { value: "users" } });
    fireEvent.click(await within(run2).findByRole("checkbox", { name: /admin/ }));
    fireEvent.change(within(run2).getByLabelText("Priority on the runner"), { target: { value: "5" } });
    fireEvent.change(within(run2).getByLabelText("Callback URL"), { target: { value: "https://example.com/done" } });
    await act(async () => { fireEvent.click(within(run2).getByRole("button", { name: "Run" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "runs", body: { bot_path: "Finance/Invoice intake.flow.json", run_as_users: ["admin"], inputs: { vendor: "Acme" }, mode: "unattended", priority: 5, callback_url: "https://example.com/done" } }));

    fireEvent.keyDown(screen.getAllByRole("button", { name: "Manage" }).find((b) => !b.closest("nav"))!, { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Production approvals (2 waiting)" }));
    const ap = await screen.findByRole("dialog", { name: "Production approvals" });
    expect(await within(ap).findByText("You checked in this version; someone else decides.")).toBeTruthy();
    await act(async () => { fireEvent.click(await within(ap).findByRole("button", { name: "Approve" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "repo/production-requests/q1/approve" }));
    fireEvent.click(within(ap).getByRole("button", { name: /close/i }));
    fireEvent.keyDown(screen.getAllByRole("button", { name: "Manage" }).find((b) => !b.closest("nav"))!, { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Deleted agents" }));
    const del = await screen.findByRole("dialog", { name: "Deleted agents" });
    await act(async () => { fireEvent.click(await within(del).findByRole("button", { name: "Recover" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", route: "repo/recover", body: { path: "HR/Old offboard.flow.json" } }));
  });

  it("asks for a new password at the first sign-in, then two-step setup when required, before anything else", async () => {
    const { calls, api } = fakeServer({ signedIn: { ...admin, must_change: true, mfa_setup_required: true } as typeof admin });
    render(<ConsoleApp api={api} />);
    const form = await screen.findByRole("form", { name: "Choose your password" });
    expect(screen.queryByRole("navigation", { name: "One CommandCenter" })).toBeNull();
    fireEvent.change(within(form).getByLabelText("Current password"), { target: { value: "temp-1" } });
    fireEvent.change(within(form).getByLabelText("New password"), { target: { value: "Own-Passw0rd-1" } });
    fireEvent.change(within(form).getByLabelText("New password again"), { target: { value: "Own-Passw0rd-2" } });
    fireEvent.click(within(form).getByRole("button", { name: "Save and continue" }));
    expect(await within(form).findByText("The new passwords do not match.")).toBeTruthy();
    fireEvent.change(within(form).getByLabelText("New password again"), { target: { value: "Own-Passw0rd-1" } });
    await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Save and continue" })); });
    expect(calls).toContainEqual(expect.objectContaining({ route: "auth/password", body: { current: "temp-1", new: "Own-Passw0rd-1" } }));
    // then two-step sign-in, required by the administrator
    const setup = await screen.findByRole("form", { name: "Set up two-step sign-in" });
    expect(await within(setup).findByText("JBSWY3DPEHPK3PXP")).toBeTruthy();
    fireEvent.change(within(setup).getByLabelText("2. The 6-digit code the app shows"), { target: { value: "123456" } });
    await act(async () => { fireEvent.click(within(setup).getByRole("button", { name: "Turn on" })); });
    const codes = await screen.findByRole("region", { name: "Recovery codes" });
    expect(within(codes).getByText(/aaaa-1111/)).toBeTruthy();
    await act(async () => { fireEvent.click(within(codes).getByRole("button", { name: "I have saved them" })); });
    expect(await screen.findByRole("navigation", { name: "One CommandCenter" })).toBeTruthy();
  });

  it("offers single sign-on on the sign-in page, coming back to the page the person was on", async () => {
    render(<ConsoleApp api={fakeServer({ sso: true }).api} />);
    const form = await screen.findByRole("form", { name: "Sign in" });
    const oidc = await within(form).findByRole("link", { name: "Sign in with Contoso" });
    expect(oidc.getAttribute("href")).toBe("/api/auth/sso/start?return=" + encodeURIComponent(location.pathname + location.hash));
    expect(within(form).getByRole("link", { name: "Sign in with SAML" }).getAttribute("href")).toContain("/api/auth/saml/start?return=");
    expect(within(form).getByLabelText("Password")).toBeTruthy();   // local accounts still sign in with a password
  });
});
