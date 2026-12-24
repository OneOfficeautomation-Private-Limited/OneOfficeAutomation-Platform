import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../api/cr";
import { HelpProvider } from "../components";
import { MENU_GROUPS, MENU_SECTIONS } from "../shell/menu";
import { ModelConnections, isLocal, priceText } from "./ModelConnections";
import { ModelNames } from "./ModelNames";

afterEach(cleanup);

const CONNECTIONS = [
  { name: "claude-docs", provider: "aws_bedrock", model: "claude-sonnet-4-5", region: "eu-central-1", price_in_per_1k: 0.003, price_out_per_1k: 0.015, currency: "USD",
    tokens_this_month: 820400, monthly_tokens: 2000000, local: false, retiring: false, key_ref: "ai/bedrock/key" },
  { name: "gemini-flash", provider: "google_vertex", model: "gemini-2.5-flash", region: "europe-west4", price_in_per_1k: 0.0003, price_out_per_1k: 0.0025, currency: "USD",
    retires_on: "2027-01-15", retiring: true, local: false, content_check: "moderation" },
  { name: "local-qwen", provider: "openai_compatible", model: "qwen3:8b", base_url: "http://127.0.0.1:11434/v1", local: true, retiring: false },
];
const ALIASES = [
  { alias: "document-extract", connection: "claude-docs", fallbacks: ["gemini-flash", "local-qwen"], description: "Reads fields", provider: "aws_bedrock", model: "claude-sonnet-4-5",
    local: false, retiring: false, updated: "2026-12-01T09:00:00Z", updated_by: "admin",
    thisMonth: { calls: 12480, tokens: 3104200, cost: { USD: 41.2 }, byConnection: { "claude-docs": 12471, "gemini-flash": 9 }, askedBy: ["Document Automation"] } },
];

function server() {
  const calls: { method: string; url: string; body?: unknown }[] = [];
  let def = { chosen: "", defaultConnection: "claude-docs" };
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    const ok = (o: unknown) => new Response(JSON.stringify(o), { status: 200 });
    if (url === "/api/connections") return ok({ connections: CONNECTIONS });
    if (url === "/api/ai/v1/aliases") return ok({ aliases: ALIASES, default: def });
    if (url === "/api/ai/v1/default" && method === "PUT") { def = { chosen: body.connection, defaultConnection: body.connection || "claude-docs" }; return ok(def); }
    if (url.startsWith("/api/ai/v1/aliases/") && method === "PUT") return ok({ alias: decodeURIComponent(url.split("/").pop()!), ...body });
    if (url.startsWith("/api/connections/") && method === "PUT") return ok({ ok: true });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}
const admin = { id: "1", username: "admin", display_name: "Admin", role: "admin", permissions: ["connections.manage"] } as unknown as CrUser;

describe("Model connections: the model catalogue (1 Dec 2026)", () => {
  it("works out prices per million tokens and whether a model runs locally, as the server does", () => {
    expect(priceText({ price_in_per_1k: 0.0004, price_out_per_1k: 0.0016, currency: "USD" })).toBe("USD 0.40 / 1.60");
    expect(priceText({ price_in_per_1k: 0, price_out_per_1k: 0 })).toBe("Free");
    expect(priceText({})).toBe("Not set");
    expect(isLocal("openai_compatible", "http://192.168.1.20:8000/v1")).toBe(true);
    expect(isLocal("openai_compatible", "https://api.example.com/v1")).toBe(false);
    expect(isLocal("openai", "http://127.0.0.1/v1")).toBe(false);
  });

  it("shows where each runs, its prices and retirement, warns about retiring models, and keeps Roles and Key under Columns", async () => {
    const { api } = server();
    render(<HelpProvider><ModelConnections api={api} user={admin} onNotice={() => {}} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "Model connections list" });
    expect(await within(table).findByText("USD 3.00 / 15.00")).toBeTruthy();
    expect(within(table).getByText("eu-central-1", { exact: false })).toBeTruthy();
    expect(within(table).getAllByText("Local").length).toBe(1);
    expect(within(table).getByText("Stays on this network")).toBeTruthy();
    expect(within(table).queryByRole("columnheader", { name: "Key" })).toBeNull();
    const strip = await screen.findByRole("status", { name: "Models retiring soon" });
    expect(strip.textContent).toContain("gemini-flash retires on");
    expect(strip.textContent).toContain("(a fallback of document-extract)");
    fireEvent.click(screen.getByRole("button", { name: "Columns" }));
    fireEvent.click(screen.getByLabelText("Key"));
    fireEvent.click(screen.getByRole("button", { name: "Done" }));
    expect(within(table).getByRole("columnheader", { name: "Key" })).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Where it runs"), { target: { value: "local" } });
    expect(within(table).queryByText("claude-docs")).toBeNull();
  });

  it("saves the catalogue from the form: prices typed per million are sent per 1,000 tokens", async () => {
    const { api, calls } = server();
    render(<HelpProvider><ModelConnections api={api} user={admin} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByRole("button", { name: "Create connection" }));
    fireEvent.change(screen.getByLabelText("Name"), { target: { value: "new-one" } });
    fireEvent.change(screen.getByLabelText("Provider region: the provider's own name for it"), { target: { value: "West Europe" } });
    // 4.8: the data region from the suggestions or Other, and a fallback among the other connections
    // more than twelve choices: the searchable list, picked like a person does
    fireEvent.focus(screen.getByLabelText("Data region: where the provider keeps the data"));
    fireEvent.mouseDown(screen.getByRole("option", { name: "Other…" }));
    fireEvent.change(screen.getByLabelText("Data region name"), { target: { value: "Gulf Cooperation Council" } });
    const fb = screen.getByLabelText("Fallback connection") as HTMLSelectElement;
    expect([...fb.options].map((o) => o.value)).toEqual(["", "claude-docs", "gemini-flash", "local-qwen"]);
    fireEvent.change(fb, { target: { value: "local-qwen" } });
    fireEvent.change(screen.getByLabelText("Price per million tokens in"), { target: { value: "0.40" } });
    fireEvent.change(screen.getByLabelText("Price per million tokens out"), { target: { value: "1.60" } });
    fireEvent.change(screen.getByLabelText(/^Retires on/), { target: { value: "2027-06-30" } });
    fireEvent.click(screen.getByRole("button", { name: "Create connection" }));
    await screen.findByRole("table", { name: "Model connections list" });
    const put = calls.find((c) => c.method === "PUT" && c.url === "/api/connections/new-one")!;
    expect(put.body).toMatchObject({ region: "West Europe", currency: "USD", price_in_per_1k: "0.0004", price_out_per_1k: "0.0016", retires_on: "2027-06-30",
      data_region: "Gulf Cooperation Council", fallback: "local-qwen" });
  });
});

describe("Model names (1 Dec 2026)", () => {
  it("is a page of Connections in the Manage menu, for people who manage connections", () => {
    expect(MENU_SECTIONS.find((s) => s.id === "manage")!.pages).toContainEqual({ id: "aliases", label: "Model names", perm: "connections.view|connections.manage" });
    expect(MENU_GROUPS.find((g) => g.id === "g-connections")!.pages).toEqual(["savedconn", "connections", "aliases", "outside-tools"]);
  });

  it("lists each name's chain, where it runs, who asked and this month's calls, and opens one beside the list", async () => {
    const { api } = server();
    render(<HelpProvider><ModelNames api={api} user={admin} onNotice={() => {}} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "Model names" });
    const row = (await within(table).findByText("document-extract")).closest("tr")!;
    expect(row.textContent).toContain("claude-docs› gemini-flash› local-qwen");
    expect(row.textContent).toContain("Cloud then Local");
    expect(row.textContent).toContain("Document Automation");
    expect(row.textContent).toContain("12,480");
    expect(within(row).getByText("Retiring")).toBeTruthy();            // gemini-flash, a fallback, retires soon
    fireEvent.click(within(row).getByText("document-extract"));
    const panel = await screen.findByRole("region", { name: "document-extract" });
    expect(panel.textContent).toContain("12,480 calls · 3,104,200 tokens · USD 41.20");
    expect(panel.textContent).toContain("Calls per connection: claude-docs 12,471 · gemini-flash 9");
    expect(within(panel).getByLabelText("Fallback 1")).toBeTruthy();
  });

  it("saves a name with its fallbacks in order, and the default connection", async () => {
    const { api, calls } = server();
    const notices: string[] = [];
    render(<HelpProvider><ModelNames api={api} user={admin} onNotice={(t) => notices.push(t)} /></HelpProvider>);
    await screen.findByRole("table", { name: "Model names" });
    fireEvent.change(await screen.findByLabelText("Default connection"), { target: { value: "local-qwen" } });
    await screen.findByDisplayValue(/local-qwen/);
    expect(calls.some((c) => c.method === "PUT" && c.url === "/api/ai/v1/default" && (c.body as { connection: string }).connection === "local-qwen")).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "New model name" }));
    const panel = await screen.findByRole("region", { name: "New model name" });
    fireEvent.change(within(panel).getByLabelText(/^Name services ask for/), { target: { value: "document-classify" } });
    fireEvent.change(within(panel).getByLabelText("First choice"), { target: { value: "local-qwen" } });
    fireEvent.click(within(panel).getByRole("button", { name: "Add a fallback" }));
    fireEvent.click(within(panel).getByRole("button", { name: "Save" }));
    await screen.findByText("document-extract");
    const put = calls.find((c) => c.method === "PUT" && c.url === "/api/ai/v1/aliases/document-classify")!;
    expect(put.body).toMatchObject({ connection: "local-qwen", fallbacks: ["claude-docs"] });
  });
});
