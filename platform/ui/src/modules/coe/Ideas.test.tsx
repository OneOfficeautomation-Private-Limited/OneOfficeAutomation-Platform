import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { CrApi } from "../../api/cr";
import { HelpProvider } from "../../components";
import { MENU_SECTIONS } from "../../shell/menu";
import { Ideas } from "./Ideas";
import { matches } from "./ideaParts";
import type { Idea, Stage } from "./consoleApi";

afterEach(cleanup);
beforeEach(() => { history.replaceState(null, "", "#/ideas"); });

const st = (key: string, name: string, kind: Stage["kind"], moves: Stage["moves"] = [], extra: Partial<Stage> = {}): Stage =>
  ({ key, name, kind, colour: "blue", acts: "assess", actors: "", assignee: "", approval: false, approvers: "", limit_days: 5, checks: [], moves, ...extra });
const stages: Stage[] = [
  st("submitted", "Submitted", "open", [{ to: "assessing", action: "forward" }]), st("assessing", "Assessing", "open", [{ to: "approved", action: "forward" }, { to: "rejected", action: "reject" }]),
  st("approved", "Approved", "approved"), st("building", "Building", "building"), st("sit", "SIT", "testing", [], { checks: ["test_passed"] }),
  st("uat", "UAT", "testing", [], { checks: ["signed_off"], assignee: "owner" }), st("live", "Live", "live"), st("rejected", "Rejected", "closed"),
  st("on_hold", "On hold", "closed"), st("withdrawn", "Withdrawn", "closed"), st("decommissioned", "Decommissioned", "closed")];

const base = { description: "", department: "Finance", submitted: "2026-11-05T08:00:00Z", votes: 0, voted: false, hours_year: 0, score: null, mine: false, submitted_by: "ann",
  stage_entered: "2026-12-10T08:00:00Z", days_in_stage: 3 };
const toApproved = { action: "forward" as const, to: "approved", name: "Approved" }, reject = { action: "reject" as const, to: "rejected", name: "Rejected" };
const ideas = [
  { ...base, id: "i1", title: "Post supplier invoices", status: "assessing", stage_kind: "open", stage_name: "Assessing", score: 82, hours_year: 1200, votes: 3, assignee: "user:me",
    assigned_to_me: true, due: "2026-12-12", overdue: 2, actions: [toApproved, reject, { action: "reassign", to: "assessing", name: "" }] },
  { ...base, id: "i2", title: "Reconcile bank statements", status: "assessing", stage_kind: "open", stage_name: "Assessing", department: "Treasury", score: 64,
    actions: [toApproved, reject] },
  { ...base, id: "i3", title: "Vendor master updates", status: "sit", stage_kind: "testing", stage_name: "SIT", builder: "bob", owner: "olga",
    last_test: { stage: "sit", round_no: 1, result: "failed", tester: "rita", tested_at: "2026-12-15T10:00:00Z", passed: 14, failed: 4 }, actions: [] },
  { ...base, id: "i4", title: "Old fax intake", status: "decommissioned", stage_kind: "closed", stage_name: "Decommissioned", updated_by: "admin", actions: [] },
] as unknown as Idea[];

const detail = (i: Idea) => ({ ...i, comment_list: [], file_list: [], history: [{ to_stage: "submitted", by_user: "ann", moved_at: "2026-11-05T08:00:00Z", action: "forward", reason: "Suggested" }],
  tests: [], plan: {}, timeline: [{ key: "submitted", name: "Submitted", kind: "open", colour: "blue", actual_in: "2026-11-05", actual_out: "2026-11-06", current: false, late: 0 },
    { key: "assessing", name: "Assessing", kind: "open", colour: "amber", actual_in: "2026-11-06", planned_end: "2026-11-10", current: true, late: 2 }],
  can_edit_process: false, can_assess: true, can_deliver: true, can_assign: true, can_plan: true, can_test: false,
  score_parts: { score: 82, parts: [{ part: "automatable", value: 87, weight: 50 }, { part: "benefit", value: 77, weight: 30 }, { part: "ease", value: 60, weight: 20 }], missing: [] } });

function server() {
  const calls: { method: string; url: string; body?: unknown }[] = [];
  const f = (async (url: string, init: RequestInit = {}) => {
    const method = init.method ?? "GET";
    const body = init.body && typeof init.body === "string" ? JSON.parse(init.body) : undefined;
    calls.push({ method, url, body });
    const ok = (x: unknown) => new Response(JSON.stringify(x), { status: 200 });
    if (url === "/api/ideas" && method === "GET") return ok({ ideas, can_manage: false, can_assess: true, can_suggest: true, can_configure: false, statuses: stages.map((s) => s.key),
      stages, me: "me", my_principals: ["user:me", "role:bot_creator"], views: [], departments: [{ name: "Finance" }, { name: "Treasury" }],
      scoring: { questions: [], complexity: [], weight_automatable: 50, weight_benefit: 30, weight_ease: 20, hours_scale: "log", hours_full: 10000, hours_weight: 1, complexity_default: "medium" } });
    const m = /^\/api\/ideas\/(i\d)$/.exec(url);
    if (m && method === "GET") return ok(detail(ideas.find((i) => i.id === m[1])!));
    if (url.endsWith("/move") || url.endsWith("/bulk-move")) return ok(url.endsWith("bulk-move") ? { results: (body.ids as string[]).map((id) => ({ id, ok: true })) } : ideas[0]);
    if (url.startsWith("/api/ideas/similar")) return ok({ ideas: [{ id: "i1", title: "Post supplier invoices", status: "assessing", submitted_by: "ann", similarity: 67 }] });
    if (url === "/api/repo") return ok({ bots: [] });
    if (["/api/users", "/api/teams", "/api/roles"].includes(url)) return ok({ users: [], teams: [], roles: [] });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

async function show() {
  const s = server();
  render(<HelpProvider><Ideas api={s.api} onNotice={() => {}} /></HelpProvider>);
  await screen.findByRole("navigation", { name: "Stages" });
  return s;
}
const rail = () => screen.getByRole("navigation", { name: "Stages" });

describe("Automation ideas page", () => {
  it("is in the Build menu for everyone signed in", () => {
    const build = MENU_SECTIONS.find((s) => s.id === "build")!;
    expect(build.pages).toContainEqual({ id: "ideas", label: "Automation ideas" });
  });

  it("has a stage rail grouped Intake to Closed, with counts, late counts, and Decommissioned", async () => {
    await show();
    for (const g of ["Intake", "Delivery", "Testing", "Live", "Closed"]) expect(within(rail()).getAllByText(g).length).toBeGreaterThan(0);
    const assessing = within(rail()).getByRole("button", { name: /Assessing/ });
    expect(assessing.textContent).toContain("2");
    expect(assessing.textContent).toContain("1 late");
    expect(within(rail()).getByRole("button", { name: /Decommissioned/ }).textContent).toContain("1");
    expect(within(rail()).getByRole("button", { name: /Assigned to me/ }).textContent).toContain("1");
  });

  it("shows one stage at a time with its own filters and columns, kept in the address", async () => {
    await show();
    fireEvent.click(within(rail()).getByRole("button", { name: /^SIT/ }));
    const table = await screen.findByRole("table", { name: "SIT list" });
    expect(within(table).getByText("Vendor master updates")).toBeTruthy();
    expect(within(table).queryByText("Post supplier invoices")).toBeNull();
    for (const col of ["Last round", "Tester", "Business owner", "In stage since", "Due"]) expect(within(table).getByRole("button", { name: col })).toBeTruthy();
    const filters = screen.getByRole("group", { name: "SIT filters" });
    expect(within(filters).getByRole("button", { name: /^Tester:/ })).toBeTruthy();
    expect(within(filters).getByRole("button", { name: /^In stage since:/ })).toBeTruthy();
    expect(location.hash).toContain("stage=sit");
  });

  it("filters a stage by search and late only", async () => {
    await show();
    fireEvent.click(within(rail()).getByRole("button", { name: /^Assessing/ }));
    const table = await screen.findByRole("table", { name: "Assessing list" });
    expect(within(table).getAllByRole("row")).toHaveLength(3);
    fireEvent.click(screen.getByRole("checkbox", { name: "Late only" }));
    expect(within(table).queryByText("Reconcile bank statements")).toBeNull();
    expect(within(table).getByText("Post supplier invoices")).toBeTruthy();
  });

  it("moves several selected ideas at once with an action they all allow", async () => {
    const s = await show();
    fireEvent.click(within(rail()).getByRole("button", { name: /^Assessing/ }));
    await screen.findByRole("table", { name: "Assessing list" });
    fireEvent.click(screen.getByRole("checkbox", { name: "Select all shown" }));
    const bar = screen.getByRole("region", { name: "Selected ideas" });
    expect(within(bar).queryByRole("button", { name: "Reassign…" })).toBeNull();   // only i1 allows it
    await act(async () => { fireEvent.click(within(bar).getByRole("button", { name: "Move to Approved" })); });
    await waitFor(() => expect(s.calls.find((c) => c.url === "/api/ideas/bulk-move")?.body).toEqual({ ids: ["i1", "i2"], stage: "approved" }));
  });

  it("opens an idea with its actions, score, stage dates, and a reason for Reject", async () => {
    const s = await show();
    fireEvent.click(within(rail()).getByRole("button", { name: /^Assessing/ }));
    fireEvent.click(await screen.findByText("Post supplier invoices"));
    await screen.findByRole("heading", { name: "Post supplier invoices", level: 1 });
    expect(screen.getByRole("button", { name: "Move to Approved" })).toBeTruthy();
    expect(screen.getByText("82")).toBeTruthy();
    expect(screen.getByText("2 days late")).toBeTruthy();
    const more = screen.getByRole("button", { name: "More actions ▾" });
    await act(async () => { more.focus(); fireEvent.keyDown(more, { key: "ArrowDown" }); });
    fireEvent.click(await screen.findByRole("menuitem", { name: "Reject…" }));
    const dialog = await screen.findByRole("dialog");
    const go = within(dialog).getByRole("button", { name: "Reject" });
    expect((go as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText("Reason"), { target: { value: "Being replaced by the new ERP" } });
    await act(async () => { fireEvent.click(go); });
    await waitFor(() => expect(s.calls.find((c) => c.url === "/api/ideas/i1/move")?.body).toEqual({ stage: "rejected", reason: "Being replaced by the new ERP" }));
  });

  it("warns of similar ideas while suggesting one", async () => {
    await show();
    fireEvent.click(screen.getByRole("button", { name: "Suggest an idea" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("What should be automated"), { target: { value: "Supplier invoices posting" } });
    expect(await within(dialog).findByText(/Similar ideas already suggested/, {}, { timeout: 2000 })).toBeTruthy();
    expect(within(dialog).getByRole("button", { name: "Post supplier invoices" })).toBeTruthy();
  });

  it("matches ideas assigned to the person through a team or role", () => {
    const i = { ...ideas[1], assignee: "role:bot_creator" } as Idea;
    expect(matches(i, { assignee: "me" }, ["user:me", "role:bot_creator"])).toBe(true);
    expect(matches(i, { assignee: "me" }, ["user:me"])).toBe(false);
    expect(matches(ideas[1], { assignee: "none" }, [])).toBe(true);
    expect(matches(ideas[0], { score: "80" }, [])).toBe(true);
    expect(matches(ideas[1], { score: "80" }, [])).toBe(false);
  });
});
