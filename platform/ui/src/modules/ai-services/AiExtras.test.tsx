import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import { Skills } from "./Skills";

/** AI building blocks phase 4 (B17, B19, B36, B37, B38, B40) on the Prompt skills page, against a stand-in server. */
afterEach(cleanup);

const person = (permissions: string[]) => ({ id: "1", username: "jane", display_name: "Jane", role: "bot_creator", permissions }) as unknown as CrUser;

function server() {
  const calls: { method: string; url: string; body?: Record<string, unknown> }[] = [];
  const guardrails = [{ id: "g1", name: "Customer replies", description: "No legal advice", used_by: ["route_mail"],
    rules: { blocked_topics: ["legal advice"], blocked_words: [], mask_pii: true, require_citations: false, answer_rules: "" } }];
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
    if (url === "/api/skills" && method === "GET") return ok({ skills: [{ name: "route_mail", display_name: "Route support e-mails", owner: "jane", shared: false, version: 1, updated: "" }] });
    if (url === "/api/ai-overview") return ok({ connections: [{ name: "local", used_tokens: 850, budget_tokens: 1000, percent: 85, warn: true, yours: true }], connections_ready: 1, skills: 4,
      knowledge_bases: 2, month: { from: "2026-12-01", calls: 37, tokens: 1234, cost: { EUR: 0.42, USD: 2 } }, by_person: [{ person: "jane", calls: 37, tokens: 1234, cost: { EUR: 0.42, USD: 2 } }],
      by_folder: [{ folder: "Finance", calls: 30, tokens: 1000, cost: {} }], everyone: false, data_rules: { ai_calls_kept_days: 90, skills_masking: 1 }, may_manage: false });
    if (url === "/api/skills/assistant") return ok({ draft: { display_name: "Sort e-mails", description: "Sorts an e-mail.", definition: { prompt: "Sort: $mail$", output: "text", temperature: 0,
      inputs: [{ name: "mail", type: "text", required: true }] } }, tests: [], notes: "Kept it short.", connection: "local" });
    if (url === "/api/skills/import") return ok({ name: "pdf_tips", version: 1 });
    if (url === "/api/skills/pdf_tips") return ok({ name: "pdf_tips", owner: "jane", shared: false, version: 1, may_change: true, definition: { prompt: "$task$", output: "text", temperature: 0.2, inputs: [] } });
    if (url === "/api/ai-guardrails" && method === "GET") return ok({ guardrails });
    if (url === "/api/ai-guardrails" && method === "POST") { guardrails.push({ id: "g2", ...body, used_by: [] }); return ok({ id: "g2", ...body }); }
    if (url === "/api/ai-try/connections") return ok({ connections: ["local"], default: "local", tasks: [] });
    if (url === "/api/knowledge-bases") return ok({ knowledge_bases: [] });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no " + url } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

const show = (api: CrApi, perms = ["skills.view", "skills.manage"]) => render(<HelpProvider><Skills api={api} user={person(perms)} onNotice={() => {}} /></HelpProvider>);

describe("The AI overview strip (B17, B34, B40)", () => {
  it("shows what is ready, this month's use and a budget warning; Details by person and folder", async () => {
    const { api } = server();
    show(api);
    const strip = await screen.findByRole("region", { name: "AI overview" });
    expect(strip.textContent).toContain("1 model connection ready for you");
    expect(strip.textContent).toContain("This month (yours): 37 AI calls");
    expect(strip.textContent).toContain("cost EUR 0.42 + USD 2.00");
    expect(strip.textContent).toContain("local has used 85% of its monthly budget");
    fireEvent.click(within(strip).getByRole("button", { name: "Details" }));
    const d = await screen.findByRole("dialog", { name: "AI use this month" });
    expect(within(d).getByRole("table", { name: "Use by folder" }).textContent).toContain("Finance");
    expect(d.textContent).toContain("AI calls are kept 90 days");
  });
});

describe("The skill assistant (B36)", () => {
  it("drafts a skill from a description and opens it unsaved", async () => {
    const { api, calls } = server();
    show(api);
    fireEvent.click(await screen.findByRole("button", { name: "Draft with AI…" }));
    const d = await screen.findByRole("dialog", { name: "Draft a skill with AI" });
    fireEvent.change(within(d).getByLabelText(/What should the skill do/), { target: { value: "Sort customer e-mails" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Draft it" })); });
    expect(calls.find((c) => c.url === "/api/skills/assistant")!.body).toEqual({ task: "Sort customer e-mails" });
    const page = await screen.findByRole("dialog", { name: "Create prompt skill" });
    expect(within(page).getByDisplayValue("Sort e-mails")).toBeTruthy();
    expect(within(page).getByDisplayValue("Sort: $mail$")).toBeTruthy();
    expect(within(page).getByRole("status").textContent).toContain("Kept it short.");
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
  });
});

describe("SKILL.md and guardrails (B37, B19)", () => {
  it("imports a SKILL.md file", async () => {
    const { api, calls } = server();
    show(api);
    await screen.findByText("Route support e-mails");
    const input = screen.getByLabelText("Skill file to import") as HTMLInputElement;
    const file = new File(["---\nname: pdf-tips\ndescription: PDF tips\n---\n\nRead every page.\n"], "SKILL.md", { type: "text/markdown" });
    await act(async () => { fireEvent.change(input, { target: { files: [file] } }); });
    await screen.findByRole("dialog", { name: "pdf_tips (v1)" });
    expect(String(calls.find((c) => c.url === "/api/skills/import")!.body!.file)).toContain("name: pdf-tips");
  });

  it("lists guardrails with what uses them and makes new ones", async () => {
    const { api, calls } = server();
    show(api, ["skills.view", "skills.manage", "ai_guardrails.manage"]);
    fireEvent.click(await screen.findByRole("button", { name: "Guardrails" }));
    const d = await screen.findByRole("dialog", { name: "Guardrails" });
    const row = (await within(d).findByText("Customer replies")).closest("tr")!;
    expect(row.textContent).toContain("1 blocked topics");
    expect(within(row).getByRole("button", { name: "Delete" }).hasAttribute("disabled")).toBe(true);
    fireEvent.click(within(d).getByRole("button", { name: "New guardrails" }));
    const e = await screen.findByRole("dialog", { name: "New guardrails" });
    fireEvent.change(within(e).getByLabelText(/^Name/), { target: { value: "Internal" } });
    fireEvent.change(within(e).getByLabelText(/Blocked words/), { target: { value: "secret\n\nconfidential" } });
    await act(async () => { fireEvent.click(within(e).getByRole("button", { name: "Save" })); });
    expect(calls.find((c) => c.method === "POST" && c.url === "/api/ai-guardrails")!.body).toMatchObject({ name: "Internal", rules: { blocked_words: ["secret", "confidential"], mask_pii: true } });
    expect(await screen.findByText("Internal")).toBeTruthy();
  });
});

describe("The model catalogue in words (B28, B30)", () => {
  it("says what a model can do and when it stays on the own network", async () => {
    const { modelWords } = await import("./SkillParts");
    expect(modelWords({ known: true, vision: true, json: true, tools: false, context: 128000 })).toBe("reads pictures · JSON answers · 128k tokens at once");
    expect(modelWords({ known: false, own_network: true })).toBe("Not in the model catalogue · runs on your own network: prompts stay inside");
  });
});
