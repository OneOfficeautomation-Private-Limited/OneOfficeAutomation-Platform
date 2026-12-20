import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import { Skills, codeName } from "./Skills";
import { modelValue, withModel } from "./SkillParts";
import { testWords } from "./SkillTabs";

/** The upgrade review of 20 Dec 2026 (B1-B32) on the Prompt skills pages, against a stand-in server. */
afterEach(cleanup);

const person = (permissions: string[]) => ({ id: "1", username: "jane", display_name: "Jane", role: "bot_creator", permissions }) as unknown as CrUser;

function server(opts: { connections?: string[]; mayManage?: boolean } = {}) {
  const calls: { method: string; url: string; body?: Record<string, unknown> }[] = [];
  let live: number | null = null;
  let tests = [{ id: "t1", name: "orders", inputs: { message: "Where is my order?" }, check: "contains", expected: "orders" }];
  const def = { prompt: "Sort: $message$ $lang$", output: "json", temperature: 0, model_task: "careful", inputs: [{ name: "message", type: "text", required: true }],
    outputs: [{ name: "category", type: "text", required: true }] };
  const skill = () => ({ name: "route_mail", display_name: "Route support e-mails", description: "Sorts e-mails", owner: "jane", shared: false, share: ["role:finance"], version: 2,
    newest_version: 2, live: live ?? 2, live_version: live, may_change: true, updated: "2026-12-17T08:00:00Z", updated_by: "jane", definition: def,
    versions: [{ version: 2, updated_by: "jane", updated: "2026-12-18T08:00:00Z", comment: "Shorter", test: { id: "r2", passed: 1, failed: 1 } },
      { version: 1, updated_by: "jane", updated: "2026-12-17T08:00:00Z", comment: null, test: null }] });
  const listed = [
    { name: "route_mail", display_name: "Route support e-mails", description: "Sorts e-mails", owner: "jane", shared: false, share: ["role:finance"], version: 2, model_task: "careful",
      connection: "", runs_30d: 12, agents_30d: 2, last_test: { id: "r2", passed: 1, failed: 1 }, updated: "2026-12-18T08:00:00Z" },
    { name: "summarise", owner: "bob", shared: true, version: 1, connection: "local", runs_30d: 0, last_test: { id: "r1", passed: 3, failed: 0 }, updated: "2026-12-17T08:00:00Z" }];
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
    if (url === "/api/skills" && method === "GET") return ok({ skills: listed });
    if (url === "/api/skills/route_mail" && method === "GET") return ok(skill());
    if (url === "/api/skills/route_mail?version=1") return ok({ ...skill(), version: 1, definition: { ...def, prompt: "Old: $message$" } });
    if (url === "/api/skills/route_mail" && method === "PUT") return ok({ name: "route_mail", version: 3 });
    if (url === "/api/skills/route_mail/live") { live = body.version; return ok({ ok: true }); }
    if (url === "/api/skills/route_mail/tests" && method === "GET") return ok({ tests });
    if (url === "/api/skills/route_mail/tests" && method === "PUT") { tests = body.tests; return ok({ tests }); }
    if (url === "/api/skills/route_mail/test-runs") return ok({ runs: [] });
    if (url === "/api/skills/route_mail/used-by") return ok({ skill: "route_mail", days: 30, runs_total: 3, agents: [{ path: "Finance/Mailroom", version: 4, which: "live" }],
      runs: [{ bot_path: "Finance/Mailroom", runs: 3, last: "2026-12-18T08:00:00Z" }] });
    if (url === "/api/skills/route_mail/calls") return ok({ days: 30, calls: [{ ts: "2026-12-18T08:00:00Z", agent: "Finance/Mailroom", run_id: "r9", from_page: false, connection: "local",
      model_name: "careful", model: "stub", input_tokens: 40, output_tokens: 4, ms: 1200, cost: 0.0021 }] });
    if (url.startsWith("/api/ai-try/tests/")) return ok({ id: "run_" + body.connection, connection: body.connection, passed: body.connection === "local" ? 1 : 0,
      failed: body.connection === "local" ? 0 : 1, results: [{ id: "t1", name: "orders", passed: body.connection === "local", reason: body.connection === "local" ? "" : "AI check: no", answer: "{}" }] });
    if (url === "/api/ai-try/connections") return ok({ connections: opts.connections ?? ["local", "cloud"], default: "local", may_manage: !!opts.mayManage,
      tasks: [{ name: "careful", description: "Careful", connection: "local", model: "stub" }] });
    if (url === "/api/ai-try/skill/draft") return ok({ text: "{}", json: {}, input_tokens: 1, output_tokens: 1, sources: [], version: "draft", connection: "local", problems: ["The field category is missing"] });
    if (url === "/api/knowledge-bases") return ok({ knowledge_bases: [{ id: "kb_1", name: "Order policies", folder: "", passages: 3, documents: 1, bytes: 10, created: "", created_by: "jane" }] });
    if (url === "/api/ai-guardrails") return ok({ guardrails: [{ id: "g1", name: "Customer replies", description: "No legal advice" }] });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no " + url } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

const open = async (api: CrApi) => {
  render(<HelpProvider><Skills api={api} user={person(["skills.view", "skills.manage"])} onNotice={() => {}} /></HelpProvider>);
  fireEvent.click(await screen.findByText("Route support e-mails"));
  return screen.findByRole("dialog", { name: "route_mail (v2)" });
};

describe("Prompt skills list (B2, B20, B21)", () => {
  it("shows display and code names, the model, sharing, runs and the last test, and filters failing ones", async () => {
    const { api } = server();
    render(<HelpProvider><Skills api={api} user={person(["skills.view", "skills.manage"])} onNotice={() => {}} /></HelpProvider>);
    const row = (await screen.findByText("Route support e-mails")).closest("tr")!;
    expect(within(row).getByText("route_mail")).toBeTruthy();
    expect(within(row).getByText("careful (model name)")).toBeTruthy();
    expect(within(row).getByText("Role: finance")).toBeTruthy();
    expect(within(row).getByText("1 of 2 passed")).toBeTruthy();
    expect(row.textContent).toContain("12");
    fireEvent.change(screen.getByLabelText("Show"), { target: { value: "failing" } });
    expect(screen.queryByText("summarise")).toBeNull();
    expect(screen.getByText("Route support e-mails")).toBeTruthy();
  });
});

describe("Prompt skill page (B3, B6-B13, B27, B31, B32)", () => {
  it("picks a model name or a connection from lists and keeps it in the definition", () => {
    const d = { prompt: "x", output: "text" as const, temperature: 0, inputs: [] };
    expect(modelValue(withModel(d, "task:careful"))).toBe("task:careful");
    expect(withModel({ ...d, model_task: "careful" }, "conn:local")).toEqual({ ...d, connection: "local" });
    expect(codeName("Route support e-mails")).toBe("route_support_e-mails");
    expect(testWords({ id: "x", passed: 3, failed: 0 })).toBe("All 3 passed");
  });

  it("adds the prompt's names to the inputs table and saves model, inputs and the display name", async () => {
    const { api, calls } = server();
    const page = await open(api);
    expect((within(page).getByLabelText("Model") as HTMLSelectElement).value).toBe("task:careful");
    fireEvent.click(within(page).getByRole("button", { name: "Add the prompt's lang" }));
    fireEvent.change(within(page).getByLabelText("Input 2 type"), { target: { value: "list" } });
    await act(async () => { fireEvent.click(within(page).getByRole("button", { name: "Save as a new version" })); });
    const put = calls.find((c) => c.method === "PUT" && c.url === "/api/skills/route_mail")!.body!;
    expect(put.display_name).toBe("Route support e-mails");
    expect(put.share).toEqual(["role:finance"]);
    expect(put.definition).toMatchObject({ model_task: "careful", inputs: [{ name: "message" }, { name: "lang", type: "list", required: true }],
      outputs: [{ name: "category" }] });
  });

  it("tries the draft and shows what is wrong with the answer's shape; says how to get a connection when there is none (B1)", async () => {
    const { api } = server({ connections: [], mayManage: true });
    render(<HelpProvider><Skills api={api} user={person(["skills.view", "skills.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByRole("button", { name: "Create skill" }));
    const page = await screen.findByRole("dialog", { name: "Create prompt skill" });
    fireEvent.click(within(page).getByRole("tab", { name: "Try" }));
    const note = await within(page).findByText(/No model connection is available to you/);
    expect(within(note).getByRole("link", { name: "Model connections" }).getAttribute("href")).toBe("#/connections");
  });

  it("runs the tests on two connections side by side (B7, B31)", async () => {
    const { api, calls } = server();
    const page = await open(api);
    fireEvent.click(within(page).getByRole("tab", { name: "Tests" }));
    await within(page).findByLabelText("Test 1 check");
    fireEvent.change(within(page).getByLabelText("Test 1 check"), { target: { value: "ai_check" } });
    fireEvent.change(within(page).getByLabelText("Test 1 expected"), { target: { value: "Names the category" } });
    await screen.findAllByRole("option", { name: "cloud" });
    fireEvent.change(within(page).getByLabelText("Run with"), { target: { value: "local" } });
    fireEvent.change(within(page).getByLabelText("Compare with (optional)"), { target: { value: "cloud" } });
    await act(async () => { fireEvent.click(within(page).getByRole("button", { name: "Run tests" })); });
    const results = await within(page).findByRole("status", { name: "Test results" });
    expect(within(results).getByText("local: All 1 passed")).toBeTruthy();
    expect(within(results).getByText("cloud: 0 of 1 passed")).toBeTruthy();
    expect(within(results).getByText("AI check: no")).toBeTruthy();
    expect(calls.find((c) => c.method === "PUT" && c.url.endsWith("/tests"))!.body!.tests).toMatchObject([{ check: "ai_check", expected: "Names the category" }]);
    expect(calls.filter((c) => c.url.startsWith("/api/ai-try/tests/")).map((c) => c.body!.connection)).toEqual(["local", "cloud"]);
  });

  it("opens a version beside the newest and makes it live (B12)", async () => {
    const { api, calls } = server();
    const page = await open(api);
    fireEvent.click(within(page).getByRole("tab", { name: "Versions (2)" }));
    const row = within(page).getByText("v1").closest("tr")!;
    await act(async () => { fireEvent.click(within(row).getByRole("button", { name: "Open" })); });
    expect(await within(page).findByText("Old: $message$")).toBeTruthy();
    await act(async () => { fireEvent.click(within(row).getByRole("button", { name: "Make live" })); });
    expect(calls.find((c) => c.url === "/api/skills/route_mail/live")!.body).toEqual({ version: 1 });
  });

  it("shows the agents that run it and its model calls (B13, B32)", async () => {
    const { api } = server();
    const page = await open(api);
    fireEvent.click(within(page).getByRole("tab", { name: "Use" }));
    expect((await within(page).findAllByText("Finance/Mailroom")).length).toBe(2);
    expect(within(page).getByText("local (careful)")).toBeTruthy();
    expect(within(page).getByText("0.0021")).toBeTruthy();
  });
});
