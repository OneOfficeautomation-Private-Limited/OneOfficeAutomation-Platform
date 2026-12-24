import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import { KnowledgeBases } from "./KnowledgeBases";
import { Skills, nameProblem, templateTitle } from "./Skills";

afterEach(cleanup);

const person = (permissions: string[]) => ({ id: "1", username: "jane", display_name: "Jane", role: "bot_creator", permissions }) as unknown as CrUser;
const kb = { id: "kb_1", name: "Order policies", folder: "", passages: 3, documents: 2, bytes: 2048, created: "2026-12-17T08:00:00Z", created_by: "jane" };

function server(mayChange = true) {
  const calls: { method: string; url: string; body?: unknown }[] = [];
  let version = 1, shared = false;
  const skill = () => ({ name: "route_mail", owner: "jane", shared, version, may_change: mayChange, updated: "2026-12-17T08:00:00Z", updated_by: "jane",
    definition: { prompt: "Sort: $message$", output: "text", temperature: 0, inputs: [{ name: "message", description: "The customer's message" }] },
    versions: Array.from({ length: version }, (_, i) => ({ version: version - i, updated_by: "jane", updated: "2026-12-17T08:00:00Z" })) });
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
    if (url === "/api/skills" && method === "GET") return ok({ skills: [skill()] });
    if (url === "/api/skills/templates") return ok({ templates: [{ name: "template_route_request", title: "Route a customer message", description: "Put a message in a category." },
      { name: "template_my_own" }] });
    if (url === "/api/skills/route_mail" && method === "GET") return ok(skill());
    if (url === "/api/skills/route_mail" && method === "PUT") { version++; shared = body.shared; return ok({ name: "route_mail", version }); }
    if (url === "/api/ai-try/connections") return ok({ connections: ["local"], default: "local" });
    if (url === "/api/ai-try/skill/route_mail") return ok({ text: "Category: orders", input_tokens: 40, output_tokens: 4, sources: [], version, connection: "local" });
    if (url === "/api/knowledge-bases") return ok({ knowledge_bases: [kb] });
    if (url === "/api/ai-try/knowledge/kb_1") return ok({ connection: body.connection, results: [{ n: 1, source: "returns.md", passage: 1, score: 0.8312, text: "Goods may be returned within 30 days." }],
      ...(body.connection ? { answer: "30 days [1].", input_tokens: 90, output_tokens: 5 } : {}) });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

describe("Prompt Skills: names and templates (RU-078)", () => {
  it("tells what is wrong with a name while it is typed, with a name that would do", () => {
    expect(nameProblem("RU route support e-mails")).toBe("No spaces in a skill name: use _ instead, such as RU_route_support_e-mails.");
    expect(nameProblem("route.mail")).toContain("Not allowed in a skill name: .");
    expect(nameProblem("route_support-mails")).toBeNull();
    expect(nameProblem("")).toBeNull();
  });

  it("lists templates by their title, or their name in words", () => {
    expect(templateTitle({ name: "template_route_request", title: "Route a customer message" })).toBe("Route a customer message");
    expect(templateTitle({ name: "template_route_request" })).toBe("Route request");
  });

  it("shows the rule up front and refuses a name with spaces before the button is pressed", async () => {
    const { api } = server();
    render(<HelpProvider><Skills api={api} user={person(["skills.view", "skills.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByRole("button", { name: "From a template" }));
    const dialog = await screen.findByRole("dialog");
    expect(await within(dialog).findByText("Route a customer message")).toBeTruthy();
    expect(within(dialog).queryByText("template_route_request")).toBeNull();
    fireEvent.click(within(dialog).getAllByRole("button", { name: "Use" })[0]);
    expect(within(dialog).getByText(/^Letters, digits, _ and -, no spaces/)).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("Code name of your new skill"), { target: { value: "RU route support e-mails" } });
    expect(within(dialog).getByRole("alert").textContent).toContain("RU_route_support_e-mails");
    expect((within(dialog).getByRole("button", { name: "Make my skill" }) as HTMLButtonElement).disabled).toBe(true);
  });
});

describe("Prompt Skill page", () => {
  it("shows the new version, sharing and versions count in its header after Save (RU-077)", async () => {
    const { api } = server();
    render(<HelpProvider><Skills api={api} user={person(["skills.view", "skills.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByText("route_mail"));
    const page = await screen.findByRole("dialog", { name: "route_mail (v1)" });
    expect(within(page).getByText("Private")).toBeTruthy();
    expect(within(page).getByRole("tab", { name: "Versions (1)" })).toBeTruthy();
    fireEvent.click(within(page).getByRole("checkbox", { name: /Everyone/ }));
    await act(async () => { fireEvent.click(within(page).getByRole("button", { name: "Save as a new version" })); });
    const after = await screen.findByRole("dialog", { name: "route_mail (v2)" });
    expect(within(after).getByText("v2")).toBeTruthy();
    expect(within(after).getByText("Shared with everyone")).toBeTruthy();
    expect(within(after).getByRole("tab", { name: "Versions (2)" })).toBeTruthy();
  });

  it("tries the skill: its inputs, a model connection, Run once and the answer (RU-079)", async () => {
    const { api, calls } = server();
    render(<HelpProvider><Skills api={api} user={person(["skills.view", "skills.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByText("route_mail"));
    const page = await screen.findByRole("dialog", { name: "route_mail (v1)" });
    fireEvent.click(within(page).getByRole("tab", { name: "Try" }));
    fireEvent.change(within(page).getByLabelText("message"), { target: { value: "Where is my order?" } });
    await screen.findByRole("option", { name: "local" });
    await act(async () => { fireEvent.click(within(page).getByRole("button", { name: "Run once" })); });
    expect(await within(page).findByText("Category: orders")).toBeTruthy();
    expect(calls.find((c) => c.url === "/api/ai-try/skill/route_mail")!.body).toMatchObject({ values: { message: "Where is my order?" }, connection: "local",
      definition: { prompt: "Sort: $message$", inputs: [{ name: "message", description: "The customer's message" }] } });
  });

  it("has no Try tab for people who may not change skills", async () => {
    const { api } = server(false);
    render(<HelpProvider><Skills api={api} user={person(["skills.view"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByText("route_mail"));
    const page = await screen.findByRole("dialog", { name: "route_mail (v1)" });
    expect(within(page).queryByRole("tab", { name: "Try" })).toBeNull();
  });
});

describe("Knowledge base Ask box (RU-079)", () => {
  it("shows the passages found with their scores, and the answer with a model connection", async () => {
    const { api, calls } = server();
    render(<HelpProvider><KnowledgeBases api={api} user={person(["repo.view", "knowledge.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.keyDown(await screen.findByRole("button", { name: "Actions for Order policies" }), { key: "Enter" });
    fireEvent.click(await screen.findByRole("menuitem", { name: "Ask…" }));
    const dialog = await screen.findByRole("dialog", { name: "Ask Order policies" });
    fireEvent.change(within(dialog).getByLabelText("Question"), { target: { value: "How long to return goods?" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Ask" })); });
    const row = (await within(dialog).findByText("returns.md")).closest("tr")!;
    expect(within(row).getByText("0.83")).toBeTruthy();
    expect(within(dialog).queryByRole("button", { name: "[1]" })).toBeNull();
    expect(calls.find((c) => c.url === "/api/ai-try/knowledge/kb_1")!.body).toEqual({ question: "How long to return goods?", top_k: 5, connection: "" });
    await screen.findByRole("option", { name: "local" });
    fireEvent.change(within(dialog).getByLabelText("Model connection"), { target: { value: "local" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Ask" })); });
    const cite = await within(dialog).findByRole("button", { name: "[1]" });   // B23: numbered sources
    expect(cite.closest("p")!.textContent).toBe("30 days [1].");
    fireEvent.click(cite);
    expect(within(dialog).getByText("returns.md").closest("tr")!.className).toContain("is-cited");
  });
});
