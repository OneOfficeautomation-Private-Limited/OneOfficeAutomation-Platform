import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import { OutsideTools } from "./OutsideTools";

afterEach(cleanup);

const TOOLS = [
  { id: "otl1", name: "crm", kind: "mcp", url: "https://crm.example.com/mcp", token_ref: "Finance/crm/token", folder: "Finance", tools: ["lookup_customer"],
    approval_tools: ["delete_customer"], description: "The customer system.", enabled: true, created_by: "admin", created: "2026-12-05T09:00:00Z", can_manage: true },
  { id: "otl2", name: "open-mcp", kind: "mcp", url: "http://10.0.0.5/mcp", folder: "", tools: [], approval_tools: [], enabled: false, created: "2026-12-05T09:00:00Z", can_manage: true },
  { id: "otl3", name: "quotes", kind: "a2a", url: "https://agents.example.com/quotes", folder: "Sales", tools: [], approval_tools: ["*"], enabled: true,
    created: "2026-12-05T09:00:00Z", can_manage: false },
];

function server() {
  const calls: { method: string; url: string; body?: unknown }[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    const ok = (o: unknown) => new Response(JSON.stringify(o), { status: 200 });
    if (url === "/api/outside-tools" && method === "GET") return ok({ tools: TOOLS, can_manage: true });
    if (url === "/api/repo/folders") return ok({ folders: [{ path: "Finance", agents: 2 }, { path: "Sales", agents: 1 }] });
    if (url === "/api/outside-tools" && method === "POST") return ok({ id: "otl9", ...body, can_manage: true });
    if (url === "/api/outside-tools/otl1/test") return ok({ ok: true, ms: 42, server: { name: "crm", version: "2" }, tools: ["lookup_customer", "update_customer"] });
    if (url.startsWith("/api/outside-tools/") && (method === "PUT" || method === "PATCH" || method === "DELETE")) return ok({ ok: true });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}
const admin = { id: "1", username: "admin", display_name: "Admin", role: "admin", permissions: ["repo.view", "outside_tools.manage"] } as unknown as CrUser;

describe("Manage > Outside tools (Phase 4.9b)", () => {
  it("lists MCP servers and A2A agents by folder, flags a server with no tool list, and filters", async () => {
    const { api } = server();
    render(<HelpProvider><OutsideTools api={api} user={admin} onNotice={() => {}} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "Outside tools list" });
    const crm = (await within(table).findByText("crm")).closest("tr")!;
    expect(crm.textContent).toContain("mcp:crm");
    expect(crm.textContent).toContain("1 named");
    expect(crm.textContent).toContain("delete_customer");
    const open = within(table).getByText("open-mcp").closest("tr")!;
    expect(open.textContent).toContain("Every tool");
    expect(open.textContent).toContain("Every folder");
    expect(within(table).getByText("quotes").closest("tr")!.textContent).toContain("Each message");
    // only what the person may manage has the managing actions
    fireEvent.keyDown(within(table).getByRole("button", { name: "Actions for quotes" }), { key: "Enter" });
    expect(within(await screen.findByRole("menu")).queryByRole("menuitem", { name: "Delete…" })).toBeNull();
    fireEvent.keyDown(within(screen.getByRole("menu")).getAllByRole("menuitem")[0], { key: "Escape" });
    fireEvent.change(screen.getByLabelText("Search outside tools"), { target: { value: "sales" } });
    expect(within(table).queryByText("crm")).toBeNull();
    expect(within(table).getByText("quotes")).toBeTruthy();
  });

  it("adds an MCP server for a folder with its token as a vault reference, and tests a saved one", async () => {
    const { api, calls } = server();
    render(<HelpProvider><OutsideTools api={api} user={admin} onNotice={() => {}} /></HelpProvider>);
    await screen.findByRole("table", { name: "Outside tools list" });
    fireEvent.click(screen.getByRole("button", { name: "Add outside tool" }));
    const d = await screen.findByRole("dialog", { name: "Add outside tool" });
    fireEvent.change(within(d).getByLabelText("Name"), { target: { value: "erp" } });
    fireEvent.change(within(d).getByLabelText("Address"), { target: { value: " https://erp.example.com/mcp " } });
    await within(d).findByRole("option", { name: "Finance" });
    fireEvent.change(within(d).getByLabelText("Folder whose agents may use it"), { target: { value: "Finance" } });
    fireEvent.change(within(d).getByLabelText(/^Token/), { target: { value: "Finance/erp/token" } });
    expect(within(d).getByText(/With no tool list, agents may use every tool/)).toBeTruthy();
    fireEvent.change(within(d).getByLabelText(/^Tools offered/), { target: { value: "find_order\n\nfind_invoice" } });
    fireEvent.change(within(d).getByLabelText(/^Tools that need approval/), { target: { value: "cancel_order" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Add outside tool" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", url: "/api/outside-tools", body: { name: "erp", kind: "mcp", url: "https://erp.example.com/mcp",
      folder: "Finance", token_ref: "Finance/erp/token", tools: ["find_order", "find_invoice"], approval_tools: ["cancel_order"], description: "", enabled: true } }));

    // a saved entry: Test connection shows the server's tools, and they can be taken as the list
    const table = await screen.findByRole("table", { name: "Outside tools list" });
    fireEvent.click(within(table).getByText("crm").closest("tr")!.cells[1]);
    const edit = await screen.findByRole("dialog", { name: "Edit outside tool crm" });
    await act(async () => { fireEvent.click(within(edit).getByRole("button", { name: "Test connection" })); });
    expect(await within(edit).findByText(/Connected in 42 ms/)).toBeTruthy();
    fireEvent.click(within(edit).getByRole("button", { name: "Use these tools" }));
    expect((within(edit).getByLabelText(/^Tools offered/) as HTMLTextAreaElement).value).toBe("lookup_customer\nupdate_customer");
  });
});
