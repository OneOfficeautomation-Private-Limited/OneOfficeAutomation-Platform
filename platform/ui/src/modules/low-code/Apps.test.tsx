import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import { MENU_SECTIONS } from "../../shell/menu";
import { Apps } from "./Apps";

// the open app is kept in the address (A2): each test starts on the list
afterEach(() => { cleanup(); history.replaceState(null, "", "#/apps"); });

const definition = { pages: [{ id: "main", title: "Refunds", components: [
  { id: "h", kind: "heading", text: "Ask for a refund" },
  { id: "c", kind: "input", name: "customer", label: "Customer", type: "text", required: true },
  { id: "run", kind: "button", label: "Refund now", requires: ["customer"], action: { kind: "run_agent" } },
  { id: "list", kind: "records", entity: "Requests", title: "Requests" },
  { id: "r", kind: "result" }] }] };
const app = { id: "app_1", name: "Refunds", description: "Ask for refunds", audience: [], published_by: "cara", updated: "2026-11-06T08:00:00Z" };

function server(apps = [app]) {
  const calls: { method: string; url: string; body?: unknown }[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
    if (url === "/api/apps" && method === "GET") return ok({ apps });
    if (url === "/api/pools") return ok({ pools: [{ id: "pool_7", name: "Night pool", devices: [] }] });
    if (url === "/api/devices") return ok({ devices: [{ id: "dev_42", name: "PRABHU" }] });
    if (url === "/api/apps" && method === "POST") return ok({ ...app, id: "app_2", name: body.name });
    if (url === "/api/apps/app_1") return ok({ ...app, definition });
    if (url === "/api/apps/app_1/act") return ok({ run_id: "run_9", message: "Refund started for ACME." });
    if (url === "/api/apps/app_1/runs/run_9") return ok({ status: "success", outputs: { refund_id: "RF-77" } });
    if (url.startsWith("/api/apps/app_1/records/list")) return ok({ records: [{ id: "rec_1", data: { customer: "Globex", credit_limit: 500 } }], total: 1,
      fields: [{ name: "customer" }, { name: "credit_limit" }] });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

const person = (permissions: string[]) => ({ id: "1", username: "vic", display_name: "Vic", role: "viewer", permissions }) as unknown as CrUser;

describe("Apps", () => {
  it("is in the Build menu for everyone signed in", () => {
    expect(MENU_SECTIONS.find((s) => s.id === "build")!.pages).toContainEqual({ id: "apps", label: "Apps" });
  });

  it("opens an app, waits for its required field, runs its button and shows the agent's outputs", async () => {
    const { api, calls } = server();
    render(<HelpProvider><Apps api={api} user={person([])} onNotice={() => {}} /></HelpProvider>);
    expect(screen.queryByRole("button", { name: "Create app" })).toBeNull();
    fireEvent.click(await screen.findByText("Refunds"));
    expect(await screen.findByText("Ask for a refund")).toBeTruthy();
    expect(await screen.findByText("Globex")).toBeTruthy();
    const go = screen.getByRole("button", { name: "Refund now" }) as HTMLButtonElement;
    expect(go.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("Customer (required)"), { target: { value: "ACME" } });
    await act(async () => { fireEvent.click(go); });
    expect(await screen.findByText("Refund started for ACME.")).toBeTruthy();
    expect(screen.getByText("RF-77")).toBeTruthy();
    expect(calls.find((c) => c.url === "/api/apps/app_1/act")!.body).toEqual({ component: "run", fields: { customer: "ACME" } });
  });

  it("lets app makers make an app from components", async () => {
    const { api, calls } = server();
    render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByRole("button", { name: "Create app" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Requests" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Text" }));
    fireEvent.click(within(dialog).getByRole("checkbox", { name: "Agent runners" }));
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Publish" })); });
    const post = calls.find((c) => c.method === "POST" && c.url === "/api/apps")!.body as { name: string; audience: string[]; definition: { pages: { components: { kind: string }[] }[] } };
    expect(post.name).toBe("Requests");
    expect(post.audience).toEqual(["bot_runner"]);
    expect(post.definition.pages[0].components.map((c) => c.kind)).toEqual(["heading", "input", "button", "result", "text"]);
  });

  it("titles a records list's columns in words: the app's field labels, else the name made readable (RU-082)", async () => {
    const { api } = server();
    render(<HelpProvider><Apps api={api} user={person([])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByText("Refunds"));
    await screen.findByText("Globex");
    const heads = within(screen.getByRole("table", { name: "Requests" })).getAllByRole("columnheader").map((h) => h.textContent);
    expect(heads).toEqual(["Customer", "Credit limit"]);
  });

  it("adds a new part after the part being worked on, or where Place says (RU-075)", async () => {
    const { api, calls } = server();
    render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByRole("button", { name: "Create app" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Requests" } });
    const parts = within(dialog).getByRole("list", { name: "Components" });
    fireEvent.focus(within(parts).getAllByLabelText("Text")[0]);          // working on the heading
    fireEvent.click(within(dialog).getByRole("button", { name: "Text" }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Field" })); // follows the new text
    fireEvent.change(within(dialog).getByLabelText("Place"), { target: { value: "top" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Heading" }));
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Publish" })); });
    const post = calls.find((c) => c.method === "POST" && c.url === "/api/apps")!.body as { definition: { pages: { components: { id: string }[] }[] } };
    expect(post.definition.pages[0].components.map((c) => c.id)).toEqual(["heading2", "heading1", "text1", "input2", "input1", "button1", "result1"]);
  });

  it("picks where a button's agent runs from the pools and runners by name, keeping the id (RU-075)", async () => {
    const { api, calls } = server();
    render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByRole("button", { name: "Create app" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Requests" } });
    fireEvent.change(within(dialog).getByLabelText("Does"), { target: { value: "run_agent" } });
    const runsOn = await within(dialog).findByLabelText("Runs on") as HTMLSelectElement;
    await screen.findByRole("option", { name: "PRABHU" });
    expect(within(dialog).queryByLabelText("Runner id")).toBeNull();
    fireEvent.change(runsOn, { target: { value: "runner:dev_42" } });
    fireEvent.change(runsOn, { target: { value: "pool:pool_7" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Publish" })); });
    const post = calls.find((c) => c.method === "POST" && c.url === "/api/apps")!.body as { definition: { pages: { components: { kind: string; action?: object }[] }[] } };
    expect(post.definition.pages[0].components.find((c) => c.kind === "button")!.action).toMatchObject({ kind: "run_agent", pool: "pool_7", runner: "" });
  });

  it("names the real button when there are no apps (RU-076)", async () => {
    const { api } = server([]);
    render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
    expect(await screen.findByText("No apps yet. Make one with Create app.")).toBeTruthy();
  });

  describe("upgrades of 20 Dec (A1-A5, A13, A14)", () => {
    const more = [
      { ...app, status: "live", version: 3, used_30d: 12, folder: "/Finance" },
      { id: "app_2", name: "Credit check", description: "Check a customer's credit", audience: [], published_by: "cara", status: "draft", version: 0, used_30d: 0, folder: "" },
      { id: "app_3", name: "Onboarding", description: "New staff", audience: [], published_by: "cara", status: "live", version: 1, used_30d: 4, folder: "/HR" }];
    const saveDef = { pages: [{ id: "main", title: "Orders", components: [
      { id: "c", kind: "input", name: "customer", label: "Customer", type: "text" },
      { id: "save", kind: "button", label: "Save", action: { kind: "create_record", entity: "Requests" } },
      { id: "list", kind: "records", entity: "Requests", title: "Requests" },
      { id: "other", kind: "records", entity: "Invoices", title: "Invoices" }, { id: "r", kind: "result" }] }, { id: "two", title: "Second", components: [{ id: "t", kind: "text", text: "Page two" }] }] };
    function server2() {
      const calls: { method: string; url: string; body?: unknown }[] = [];
      const f = (async (url: string, init: RequestInit) => {
        const method = init.method ?? "GET";
        const body = init.body ? JSON.parse(String(init.body)) : undefined;
        calls.push({ method, url, body });
        const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
        if (url === "/api/apps" && method === "GET") return ok({ apps: more });
        if (url === "/api/apps/app_1" && method === "GET") return ok({ ...more[0], definition: saveDef });
        if (url === "/api/apps/app_1/act") return ok({ record_id: "rec_2", message: "Saved.", refresh: ["Requests"] });
        if (url.startsWith("/api/apps/app_1/records/")) return ok({ records: [], total: 0, fields: [{ name: "customer" }] });
        if (url === "/api/apps/app_2/duplicate") return ok({ ...more[1], id: "app_9", name: body.name, status: "draft", definition: saveDef });
        if (url === "/api/pools" || url === "/api/devices") return ok({ pools: [], devices: [] });
        return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
      }) as typeof fetch;
      return { api: new CrApi("/api/", f), calls };
    }
    const rows = () => within(screen.getByRole("table", { name: "Apps list" })).getAllByRole("row").slice(1).map((r) => within(r).getAllByRole("cell")[0].textContent);

    it("searches by name or description, filters by status and folder, and sorts both ways (A13)", async () => {
      const { api } = server2();
      render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
      await screen.findByText("Credit check");
      expect(rows()).toEqual(["Credit check", "Onboarding · /HR", "Refunds · /Finance"]);
      fireEvent.change(screen.getByLabelText("Search apps"), { target: { value: "credit" } });
      expect(rows()).toEqual(["Credit check"]);
      fireEvent.change(screen.getByLabelText("Search apps"), { target: { value: "" } });
      fireEvent.change(screen.getByRole("combobox", { name: "Status" }), { target: { value: "live" } });
      expect(rows()).toEqual(["Onboarding · /HR", "Refunds · /Finance"]);
      fireEvent.change(screen.getByRole("combobox", { name: "Folder" }), { target: { value: "/HR" } });
      expect(rows()).toEqual(["Onboarding · /HR"]);
      fireEvent.click(screen.getByRole("button", { name: /Clear/ }));
      fireEvent.click(screen.getByRole("button", { name: /Used \(30 days\)/ }));
      expect(rows()[0]).toBe("Credit check");
      fireEvent.click(screen.getByRole("button", { name: /Used \(30 days\)/ }));
      expect(rows()[0]).toBe("Refunds · /Finance");
      expect(within(screen.getByRole("table", { name: "Apps list" })).getByText("Draft")).toBeTruthy();
      expect(document.querySelectorAll("#cc-app-names option").length).toBe(3);
    });

    it("copies an app under a new name as a draft and opens the copy in the builder (A14)", async () => {
      const { api, calls } = server2();
      const notices: string[] = [];
      render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={(t) => notices.push(t)} /></HelpProvider>);
      fireEvent.keyDown(await screen.findByRole("button", { name: "Actions for Credit check" }), { key: "Enter" });
      fireEvent.click(await screen.findByRole("menuitem", { name: "Copy…" }));
      const dialog = await screen.findByRole("dialog", { name: "Copy Credit check" });
      const name = within(dialog).getByLabelText("Name of the copy") as HTMLInputElement;
      expect(name.value).toBe("Credit check (copy)");
      fireEvent.change(name, { target: { value: "Credit check India" } });
      await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Copy and open" })); });
      expect(calls.find((c) => c.url === "/api/apps/app_2/duplicate")!.body).toEqual({ name: "Credit check India" });
      expect(await screen.findByRole("dialog", { name: "App Credit check India" })).toBeTruthy();
      expect(notices).toContain("Made the draft Credit check India. Change it, then publish.");
    });

    it("keeps the open app and page in the address, refreshes its entity's lists after a button, and clears the fields (A1, A2, A5)", async () => {
      const { api, calls } = server2();
      history.replaceState(null, "", "#/apps?app=app_1&app_page=main");
      render(<HelpProvider><Apps api={api} user={person([])} onNotice={() => {}} /></HelpProvider>);
      const box = await screen.findByLabelText("Customer") as HTMLInputElement;
      await screen.findByRole("table", { name: "Invoices" });
      const fetched = (id: string) => calls.filter((c) => c.url.startsWith("/api/apps/app_1/records/" + id)).length;
      expect([fetched("list"), fetched("other")]).toEqual([1, 1]);
      fireEvent.change(box, { target: { value: "ACME" } });
      await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); });
      expect(await screen.findByText("Saved.")).toBeTruthy();
      expect([fetched("list"), fetched("other")]).toEqual([2, 1]);
      expect(box.value).toBe("");
      fireEvent.click(screen.getByRole("tab", { name: "Second" }));
      expect(location.hash).toBe("#/apps?app=app_1&app_page=two");
      fireEvent.click(screen.getByRole("button", { name: "← Apps" }));
      expect(location.hash).toBe("#/apps");
    });

    it("names no other vendor in the embed links and uses made-up addresses (A3)", async () => {
      const { api } = server2();
      const f = api as unknown as { appEmbeds: () => Promise<unknown[]> };
      f.appEmbeds = async () => [];
      render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
      fireEvent.keyDown(await screen.findByRole("button", { name: "Actions for Onboarding" }), { key: "Enter" });
      fireEvent.click(await screen.findByRole("menuitem", { name: "Embed links…" }));
      const dialog = await screen.findByRole("dialog", { name: "Embed links for Onboarding" });
      expect(dialog.textContent).toMatch(/a CRM, a service desk, a chat tool, an intranet/);
      expect(dialog.innerHTML).not.toMatch(/salesforce|servicenow|teams|force\.com|microsoft/i);
    });
  });
});
