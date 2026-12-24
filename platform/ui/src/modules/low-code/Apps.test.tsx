import { createEvent, act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import { MENU_SECTIONS } from "../../shell/menu";
import { Apps, diffDefinitions } from "./Apps";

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
    if (url === "/api/roles") return ok({ roles: [{ name: "bot_runner", builtin: true }, { name: "viewer", builtin: true }] });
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


/** A17: Create app asks what to start from; Blank is chosen first. */
async function createBlank() {
  fireEvent.click(await screen.findByRole("button", { name: "Create app" }));
  fireEvent.click(within(await screen.findByRole("dialog", { name: "Create app" })).getByRole("button", { name: "Continue" }));
}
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
    fireEvent.change(screen.getByLabelText("Customer *"), { target: { value: "ACME" } });
    await act(async () => { fireEvent.click(go); });
    expect(await screen.findByText("Refund started for ACME.")).toBeTruthy();
    expect(screen.getByText("RF-77")).toBeTruthy();
    expect(calls.find((c) => c.url === "/api/apps/app_1/act")!.body).toEqual({ request_id: expect.any(String), component: "run", fields: { customer: "ACME" } });
  });

  it("lets app makers make an app from components", async () => {
    const { api, calls } = server();
    render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
    await createBlank();
    const dialog = await screen.findByRole("region", { name: "New app" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Requests" } });
    // A12: shared with a role through the people, teams and roles picker
    const who = within(dialog).getByRole("combobox", { name: "Who may use it" });
    fireEvent.focus(who); fireEvent.change(who, { target: { value: "bot_r" } });
    fireEvent.mouseDown(await screen.findByRole("option", { name: /bot_runner/ }));
    fireEvent.click(within(within(dialog).getByRole("group", { name: "Add a part" })).getByRole("button", { name: "Text" }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Publish…" }));
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Publish" })); });
    const post = calls.find((c) => c.method === "POST" && c.url === "/api/apps")!.body as { name: string; may_use: string[]; definition: { pages: { components: { kind: string }[] }[] } };
    expect(post.name).toBe("Requests");
    expect(post.may_use).toEqual(["role:bot_runner"]);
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

  it("adds a new part after the chosen part, or where it is dropped; moves, copies, deletes and undoes (RU-075, A7)", async () => {
    const { api, calls } = server();
    render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
    await createBlank();
    const dialog = await screen.findByRole("region", { name: "New app" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Requests" } });
    const outline = within(dialog).getByRole("list", { name: "Parts on this page" });
    const palette = within(dialog).getByRole("group", { name: "Add a part" });
    fireEvent.click(within(outline).getByRole("button", { name: "Heading Request" }));   // working on the heading
    expect(within(dialog).getByRole("tab", { name: "Part" }).getAttribute("aria-selected")).toBe("true");
    fireEvent.click(within(palette).getByRole("button", { name: "Text" }));
    fireEvent.click(within(palette).getByRole("button", { name: "Field" }));   // follows the new text
    // a heading dragged from the left and dropped above the first part
    const page = within(dialog).getByRole("region", { name: "The page as its users see it" });
    const dt = { types: ["application/x-ooa-app-part"], getData: (t: string) => t === "application/x-ooa-app-part" ? "heading" : "", setData: () => {}, setDragImage: () => {} };
    const first = within(page).getByRole("group", { name: "Heading Request" });
    const over = createEvent.dragOver(first, { dataTransfer: dt });
    Object.defineProperty(over, "clientY", { value: -5 });   // above the middle of the first part (jsdom has no DragEvent position)
    fireEvent(first, over);
    expect(within(page).getByText("Drop here")).toBeTruthy();
    fireEvent.drop(page, { dataTransfer: dt });
    // Copy then Delete the new heading, Undo the delete, then Undo the copy: back to one new heading
    fireEvent.click(within(dialog).getByRole("button", { name: "Copy" }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Remove heading3" }));
    expect(within(outline).getAllByRole("button").map((b) => b.textContent)).toEqual(["Heading New heading", "Heading Request", "Text New text", "Field New field", "Field Customer", "Button Submit", "Result"]);
    fireEvent.click(within(dialog).getByRole("button", { name: "Undo" }));
    expect(within(outline).getAllByRole("button")).toHaveLength(8);
    fireEvent.click(within(dialog).getByRole("button", { name: "Undo" }));
    expect(within(outline).getAllByRole("button")).toHaveLength(7);
    fireEvent.click(within(dialog).getByRole("button", { name: "Redo" }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Undo" }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Publish…" }));
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Publish" })); });
    const post = calls.find((c) => c.method === "POST" && c.url === "/api/apps")!.body as { definition: { pages: { components: { id: string }[] }[] } };
    expect(post.definition.pages[0].components.map((c) => c.id)).toEqual(["heading2", "heading1", "text1", "input2", "input1", "button1", "result1"]);
  });

  it("picks where a button's agent runs from the pools and runners by name, keeping the id (RU-075)", async () => {
    const { api, calls } = server();
    render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
    await createBlank();
    const dialog = await screen.findByRole("region", { name: "New app" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Requests" } });
    fireEvent.click(within(within(dialog).getByRole("list", { name: "Parts on this page" })).getByRole("button", { name: "Button Submit" }));
    fireEvent.change(within(dialog).getByLabelText("Does"), { target: { value: "run_agent" } });
    const runsOn = await within(dialog).findByLabelText("Runs on") as HTMLSelectElement;
    await screen.findByRole("option", { name: "PRABHU" });
    expect(within(dialog).queryByLabelText("Runner id")).toBeNull();
    fireEvent.change(runsOn, { target: { value: "runner:dev_42" } });
    fireEvent.change(runsOn, { target: { value: "pool:pool_7" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Publish…" }));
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
      fireEvent.click(screen.getByRole("button", { name: /^HR/ }));   // the folder tree (A13)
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
      expect(await screen.findByRole("region", { name: "App Credit check India" })).toBeTruthy();
      expect(notices).toContain("Made the draft Credit check India. Change it, then publish.");
    });

    it("keeps the open app and page in the address, refreshes its entity's lists after a button, and clears the fields (A1, A2, A5)", async () => {
      const { api, calls } = server2();
      history.replaceState(null, "", "#/apps?app=app_1&app_page=main");
      render(<HelpProvider><Apps api={api} user={person([])} onNotice={() => {}} /></HelpProvider>);
      const box = await screen.findByLabelText("Customer") as HTMLInputElement;
      await screen.findByRole("table", { name: "Invoices" });
      const fetched = (id: string) => calls.filter((c) => c.url.startsWith("/api/apps/app_1/records/" + id)).length;
      await waitFor(() => expect([fetched("list"), fetched("other")]).toEqual([1, 1]));
      fireEvent.change(box, { target: { value: "ACME" } });
      await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); });
      expect(await screen.findByText("Saved.")).toBeTruthy();
      await waitFor(() => expect([fetched("list"), fetched("other")]).toEqual([2, 1]));
      expect((screen.getByLabelText("Customer") as HTMLInputElement).value).toBe("");   // drawn afresh after the clear (A8)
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

  describe("drafts, preview and versions (A6)", () => {
    const v1 = { pages: [{ id: "main", title: "Orders", components: [
      { id: "c", kind: "input", name: "customer", label: "Customer", type: "text" },
      { id: "save", kind: "button", label: "Save", action: { kind: "create_record", entity: "Requests" } }] }] };
    const v2 = { pages: [{ id: "main", title: "Orders", components: [
      { id: "save", kind: "button", label: "Save request", action: { kind: "create_record", entity: "Requests" } },
      { id: "c", kind: "input", name: "customer", label: "Customer", type: "text", required: true },
      { id: "a", kind: "input", name: "amount", label: "Amount", type: "number" }] }, { id: "help", title: "Help", components: [] }] };
    const live = { id: "app_1", name: "Orders", description: "", audience: [], published_by: "cara", status: "live", version: 2, has_draft: true, used_30d: 0, folder: "", can_edit: true };

    it("says in words what changed between two versions", () => {
      expect(diffDefinitions(v1 as never, v2 as never)).toEqual([
        "Changed the button “Save request” on the page Orders: its label",
        "Changed the field “Customer” on the page Orders: its required setting",
        "Added the field “Amount” on the page Orders",
        "Moved parts on the page Orders",
        "Added the page Help (0 parts)"]);
      expect(diffDefinitions(v2 as never, v1 as never)).toContain("Removed the page Help");
      expect(diffDefinitions(v1 as never, v1 as never)).toEqual([]);
    });

    function server3() {
      const calls: { method: string; url: string; body?: unknown }[] = [];
      const f = (async (url: string, init: RequestInit) => {
        const method = init.method ?? "GET";
        const body = init.body ? JSON.parse(String(init.body)) : undefined;
        calls.push({ method, url, body });
        const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
        if (url === "/api/apps" && method === "GET") return ok({ apps: [live] });
        if (url === "/api/apps/app_1?draft=1") return ok({ ...live, definition: v2, draft_shown: true });
        if (url === "/api/apps/app_1" && method === "GET") return ok({ ...live, definition: v1 });
        if (url === "/api/apps/app_1" && method === "PUT") return ok({ ...live, version: body.draft ? 2 : 3, definition: body.definition });
        if (url === "/api/apps/app_1/act") return ok({ message: "Saved.", refresh: ["Requests"] });
        if (url.startsWith("/api/apps/app_1/records/")) return ok({ records: [], total: 0, fields: [] });
        if (url === "/api/apps/app_1/versions") return ok({ versions: [
          { version: 2, name: "Orders", comment: "Renamed the button", published: "2026-12-20T10:00:00Z", published_by: "cara", live: true },
          { version: 1, name: "Orders", comment: null, published: "2026-12-19T10:00:00Z", published_by: "cara", live: false }] });
        if (url === "/api/apps/app_1/versions/1") return ok({ version: 1, definition: v1 });
        if (url === "/api/apps/app_1/versions/draft") return ok({ version: "draft", definition: v2 });
        if (url === "/api/apps/app_1/versions/1/restore") return ok({ ...live, version: 3 });
        if (url === "/api/pools" || url === "/api/devices") return ok({ pools: [], devices: [] });
        return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no " + url } }), { status: 404 });
      }) as typeof fetch;
      return { api: new CrApi("/api/", f), calls };
    }
    const menu = async (item: string) => {
      fireEvent.keyDown(await screen.findByRole("button", { name: "Actions for Orders" }), { key: "Enter" });
      fireEvent.click(await screen.findByRole("menuitem", { name: item }));
    };

    it("opens the draft in the builder, saves drafts, and publishes with a note", async () => {
      const { api, calls } = server3();
      const notices: string[] = [];
      render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={(t) => notices.push(t)} /></HelpProvider>);
      await menu("Edit");
      const dialog = await screen.findByRole("region", { name: "App Orders" });
      expect(within(dialog).getByText(/You are changing a draft. People using the app still see version 2/)).toBeTruthy();
      expect(within(dialog).getByRole("group", { name: "Field Amount" })).toBeTruthy();   // the draft's pages, not version 2's
      await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Save draft" })); });
      expect(calls.filter((c) => c.method === "PUT").at(-1)!.body).toMatchObject({ draft: true });
      expect(notices).toContain("Saved the draft of Orders.");
      expect(screen.getByRole("region", { name: "App Orders" })).toBeTruthy();   // stays open
      fireEvent.click(within(dialog).getByRole("button", { name: "Publish…" }));
      fireEvent.change(within(dialog).getByLabelText("What changed"), { target: { value: "Added Amount" } });
      await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Publish as version 3" })); });
      const pub = calls.filter((c) => c.method === "PUT").at(-1)!.body as Record<string, unknown>;
      expect([pub.draft, pub.comment]).toEqual([undefined, "Added Amount"]);
      expect(notices).toContain("Published Orders as version 3.");
    });

    it("previews the draft with a banner, and its buttons and lists use the draft", async () => {
      const { api, calls } = server3();
      render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
      await menu("Preview the draft");
      expect(await screen.findByText("Preview of the draft.")).toBeTruthy();
      expect(location.hash).toContain("app_draft=1");
      fireEvent.change(await screen.findByLabelText("Customer *"), { target: { value: "ACME" } });
      await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save request" })); });
      expect(calls.find((c) => c.url === "/api/apps/app_1/act")!.body).toMatchObject({ draft: true });
    });

    it("lists versions with their notes, compares two, and restores an older one", async () => {
      const { api, calls } = server3();
      const notices: string[] = [];
      render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={(t) => notices.push(t)} /></HelpProvider>);
      await menu("Versions…");
      const dialog = await screen.findByRole("dialog", { name: "Versions of Orders" });
      expect(await within(dialog).findByText("Renamed the button")).toBeTruthy();
      expect(within(dialog).getByText("No note")).toBeTruthy();
      expect((within(dialog).getByLabelText("From") as HTMLSelectElement).value).toBe("1");
      expect((within(dialog).getByLabelText("To") as HTMLSelectElement).value).toBe("draft");
      await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Compare" })); });
      expect(await within(dialog).findByText("Added the field “Amount” on the page Orders")).toBeTruthy();
      fireEvent.click(within(dialog).getByRole("button", { name: "Restore…" }));
      await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Restore" })); });
      expect(calls.some((c) => c.method === "POST" && c.url === "/api/apps/app_1/versions/1/restore")).toBe(true);
      expect(notices).toContain("Published version 1 of Orders again, as version 3.");
    });
  });

  describe("field types (A8)", () => {
    const fieldsDef = { pages: [{ id: "main", title: "Order", components: [
      { id: "q", kind: "input", name: "qty", label: "Quantity", type: "number" },
      { id: "p", kind: "input", name: "price", label: "Price", type: "currency", currency: "EUR" },
      { id: "t", kind: "input", name: "total", label: "Total", type: "calculated", formula: "{qty} * {price}", decimals: 2 },
      { id: "rg", kind: "input", name: "region", label: "Region", type: "choice", choices: ["North", "South"], allow_other: true },
      { id: "tg", kind: "input", name: "tags", label: "Tags", type: "multi_choice", choices: ["Urgent", "VIP"], allow_other: true },
      { id: "ow", kind: "input", name: "owner", label: "Owner", type: "user" },
      { id: "cu", kind: "input", name: "cust", label: "Customer", type: "entity_choice", entity: "Customers", field: "name" },
      { id: "dc", kind: "input", name: "doc", label: "Order form", type: "file", bucket: "Docs" },
      { id: "sr", kind: "input", name: "src", type: "hidden", default: "crm" },
      { id: "nt", kind: "input", name: "note", label: "Note", type: "readonly", default: "Checked by finance" },
      { id: "send", kind: "button", label: "Send", action: { kind: "create_record", entity: "Orders", values: {} } }] }] };
    const orders = { id: "app_3", name: "Orders", description: "", audience: [], status: "live", version: 1, can_edit: true, updated: "2026-12-20T08:00:00Z" };
    function server4() {
      const calls: { method: string; url: string; body?: unknown }[] = [];
      const f = (async (url: string, init: RequestInit) => {
        const method = init.method ?? "GET";
        const body = typeof init.body === "string" ? JSON.parse(init.body) : init.body;
        calls.push({ method, url, body });
        const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
        if (url === "/api/apps" && method === "GET") return ok({ apps: [orders] });
        if (url === "/api/apps" && method === "POST") return ok({ ...orders, id: "app_9", name: (body as { name: string }).name });
        if (url === "/api/apps/registry") return ok({ components: [], actions: [], field_types: [{ key: "text", label: "Text", on: true }, { key: "currency", label: "Amount of money", on: true },
          { key: "entity_choice", label: "Choice from a data store entity", on: true }, { key: "calculated", label: "Calculated", on: true }, { key: "file", label: "File upload", on: false }] });
        if (url === "/api/data/entities") return ok({ entities: [{ id: "e1", name: "Customers", folder: "/", fields: [{ name: "name", type: "text" }, { name: "credit_limit", type: "number" }], records: 2 }] });
        if (url.startsWith("/api/apps/app_3?") || url === "/api/apps/app_3") return ok({ ...orders, definition: fieldsDef });
        if (url === "/api/apps/app_3/options/ow") return ok({ options: [{ value: "cara", label: "Cara Diaz" }] });
        if (url === "/api/apps/app_3/options/cu") return ok({ options: [{ value: "Globex", label: "Globex" }] });
        if (url.startsWith("/api/apps/app_3/files/dc?")) return ok({ path: "apps/app_3/2026-12-20/x1-form.pdf", name: "form.pdf", bytes: 3 });
        if (url === "/api/apps/app_3/act") return ok({ message: "Saved." });
        return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
      }) as typeof fetch;
      return { api: new CrApi("/api/", f), calls };
    }

    it("shows each type as its own input and sends values the server can check", async () => {
      const { api, calls } = server4();
      render(<HelpProvider><Apps api={api} user={person([])} onNotice={() => {}} /></HelpProvider>);
      fireEvent.click(await screen.findByText("Orders"));
      const form = await screen.findByRole("form", { name: "Order" });
      fireEvent.change(within(form).getByLabelText("Quantity"), { target: { value: "3" } });
      fireEvent.change(within(form).getByLabelText("Price"), { target: { value: "2.5" } });
      expect(within(form).getByText("EUR")).toBeTruthy();
      expect(within(form).getByLabelText("Total").textContent).toBe("7.50");   // worked out while typing
      fireEvent.change(within(form).getByLabelText("Region"), { target: { value: "\u0000other" } });
      fireEvent.change(within(form).getByLabelText("Region: other"), { target: { value: "East" } });
      fireEvent.click(within(form).getByRole("checkbox", { name: "Urgent" }));
      fireEvent.change(within(form).getByLabelText("Tags: other answers"), { target: { value: "Gold" } });
      await within(form).findByRole("option", { name: "Cara Diaz" });
      fireEvent.change(within(form).getByLabelText("Owner"), { target: { value: "cara" } });
      await within(form).findByRole("option", { name: "Globex" });
      fireEvent.change(within(form).getByLabelText("Customer"), { target: { value: "Globex" } });
      await act(async () => { fireEvent.change(within(form).getByLabelText("Order form"), { target: { files: [new File(["abc"], "form.pdf")] } }); });
      expect(await within(form).findByText("Uploaded form.pdf")).toBeTruthy();
      expect(within(form).getByLabelText("Note").textContent).toBe("Checked by finance");
      expect(within(form).queryByText(/crm/)).toBeNull();   // a hidden value is not shown
      await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Send" })); });
      expect(calls.find((c) => c.url === "/api/apps/app_3/act")!.body).toEqual({ request_id: expect.any(String), component: "send", fields: {
        qty: "3", price: "2.5", region: "East", tags: ["Urgent", "Gold"], owner: "cara", cust: "Globex", doc: "apps/app_3/2026-12-20/x1-form.pdf" } });
    });

    it("offers the server's switched-on types in the builder, with each type's settings", async () => {
      const { api, calls } = server4();
      render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
      await createBlank();
      const b = await screen.findByRole("region", { name: "New app" });
      fireEvent.change(within(b).getByLabelText("Name"), { target: { value: "Prices" } });
      fireEvent.click(within(within(b).getByRole("list", { name: "Parts on this page" })).getByRole("button", { name: "Field Customer" }));
      const type = await within(b).findByRole("option", { name: "Amount of money" });
      expect(within(type.parentElement!).queryByRole("option", { name: "File upload" })).toBeNull();   // switched off on this server
      fireEvent.change(within(b).getByLabelText("Type"), { target: { value: "currency" } });
      fireEvent.change(within(b).getByLabelText("Currency"), { target: { value: "inr" } });
      expect((within(b).getByLabelText("Currency") as HTMLInputElement).value).toBe("INR");
      fireEvent.change(within(b).getByLabelText("Type"), { target: { value: "entity_choice" } });
      await within(b).findByRole("option", { name: "Customers" });
      fireEvent.change(within(b).getByLabelText("Entity"), { target: { value: "Customers" } });
      fireEvent.change(within(b).getByLabelText("Its field"), { target: { value: "credit_limit" } });
      fireEvent.click(within(b).getByRole("button", { name: "Publish…" }));
      await act(async () => { fireEvent.click(within(b).getByRole("button", { name: "Publish" })); });
      const post = calls.find((c) => c.method === "POST" && c.url === "/api/apps")!.body as { definition: { pages: { components: Record<string, unknown>[] }[] } };
      expect(post.definition.pages[0].components.find((c) => c.id === "input1")).toMatchObject({ type: "entity_choice", currency: "INR", entity: "Customers", field: "credit_limit" });
    });
  });

  describe("field checks and conditions (A9)", () => {
    const def9 = { pages: [{ id: "main", title: "Leave", components: [
      { id: "k", kind: "input", name: "kind", label: "Kind", type: "choice", choices: ["Holiday", "Sick"], default: "Holiday" },
      { id: "d", kind: "input", name: "days", label: "Days", type: "number", min: "1", max: "30", required: true },
      { id: "n", kind: "input", name: "note", label: "Doctor's note", type: "text", show_when: { field: "kind", value: "Sick" }, required_when: { field: "days", op: "not_empty" },
        pattern: "[A-Z]{2}[0-9]{4}", pattern_message: "is two letters and four digits" },
      { id: "go", kind: "button", label: "Ask", action: { kind: "create_record", entity: "Leave", values: { d: "{days}", n: "{note}" } } },
      { id: "r", kind: "result" }] }] };
    const leave = { id: "app_4", name: "Leave", description: "", audience: [], status: "live", version: 1, can_edit: true, updated: "2026-12-20T08:00:00Z" };
    function server5() {
      const calls: { method: string; url: string; body?: unknown }[] = [];
      const f = (async (url: string, init: RequestInit) => {
        const method = init.method ?? "GET";
        const body = typeof init.body === "string" ? JSON.parse(init.body) : init.body;
        calls.push({ method, url, body });
        const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
        if (url === "/api/apps" && method === "GET") return ok({ apps: [leave] });
        if (url === "/api/apps" && method === "POST") return ok({ ...leave, id: "app_9", name: (body as { name: string }).name });
        if (url === "/api/apps/app_4") return ok({ ...leave, definition: def9 });
        if (url === "/api/apps/app_4/act") return ok({ message: "Asked." });
        if (url === "/api/apps/registry") return ok({ components: [], actions: [], field_types: [{ key: "text", label: "Text", on: true }, { key: "number", label: "Number", on: true }] });
        return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
      }) as typeof fetch;
      return { api: new CrApi("/api/", f), calls };
    }

    it("opens with defaults, shows a field only when its condition holds, and stops a press with the field's own message", async () => {
      const { api, calls } = server5();
      render(<HelpProvider><Apps api={api} user={person([])} onNotice={() => {}} /></HelpProvider>);
      fireEvent.click(await screen.findByText("Leave"));
      const form = await screen.findByRole("form", { name: "Leave" });
      expect((within(form).getByLabelText("Kind") as HTMLSelectElement).value).toBe("Holiday");
      expect(within(form).queryByLabelText(/Doctor's note/)).toBeNull();
      fireEvent.click(within(form).getByRole("button", { name: "Ask" }));   // Days is required and empty
      expect(within(form).getByText("Days is required.")).toBeTruthy();
      expect(calls.some((c) => c.url === "/api/apps/app_4/act")).toBe(false);
      fireEvent.change(within(form).getByLabelText("Days *"), { target: { value: "40" } });
      expect(within(form).getByText("Days is at most 30.")).toBeTruthy();
      fireEvent.change(within(form).getByLabelText("Days *"), { target: { value: "3" } });
      fireEvent.change(within(form).getByLabelText("Kind"), { target: { value: "Sick" } });
      const note = within(form).getByLabelText("Doctor's note *");   // shown now, and required once Days is filled in
      fireEvent.change(note, { target: { value: "AB12" } });
      expect(within(form).getByText("Doctor's note is two letters and four digits.")).toBeTruthy();
      fireEvent.change(note, { target: { value: "AB1234" } });
      await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Ask" })); });
      expect(calls.find((c) => c.url === "/api/apps/app_4/act")!.body).toEqual({ request_id: expect.any(String), component: "go", fields: { kind: "Sick", days: "3", note: "AB1234" } });
      expect((within(form).getByLabelText("Kind") as HTMLSelectElement).value).toBe("Holiday");   // cleared back to the default
    });

    it("sets checks and conditions in the builder", async () => {
      const { api, calls } = server5();
      render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
      await createBlank();
      const b = await screen.findByRole("region", { name: "New app" });
      fireEvent.change(within(b).getByLabelText("Name"), { target: { value: "Leave 2" } });
      fireEvent.click(within(b).getByRole("button", { name: "Field" }));   // added at the end: input2 (field1)
      fireEvent.change(within(b).getByLabelText("Type"), { target: { value: "number" } });
      fireEvent.change(within(b).getByLabelText("Lowest"), { target: { value: "1" } });
      fireEvent.change(within(b).getByLabelText("Default value"), { target: { value: "2" } });
      fireEvent.change(within(b).getByLabelText("Show only when"), { target: { value: "customer" } });
      fireEvent.change(within(b).getByLabelText("Show only when: test"), { target: { value: "not_empty" } });
      expect(within(b).getByText("Shown only when Customer is filled in")).toBeTruthy();
      fireEvent.click(within(within(b).getByRole("list", { name: "Parts on this page" })).getByRole("button", { name: "Field Customer" }));
      fireEvent.change(within(b).getByLabelText("Most characters"), { target: { value: "40" } });
      fireEvent.change(within(b).getByLabelText("Pattern"), { target: { value: "[A-Za-z ]+" } });
      fireEvent.change(within(b).getByLabelText("Message when it does not match"), { target: { value: "has letters only" } });
      fireEvent.click(within(b).getByRole("button", { name: "Publish…" }));
      await act(async () => { fireEvent.click(within(b).getByRole("button", { name: "Publish" })); });
      const comps = (calls.find((c) => c.method === "POST" && c.url === "/api/apps")!.body as { definition: { pages: { components: Record<string, unknown>[] }[] } }).definition.pages[0].components;
      expect(comps.find((c) => c.id === "input1")).toMatchObject({ max_length: 40, pattern: "[A-Za-z ]+", pattern_message: "has letters only" });
      expect(comps.find((c) => c.id === "input2")).toMatchObject({ type: "number", min: "1", default: "2", show_when: { field: "customer", op: "not_empty" } });
    });
  });

  describe("more button actions (A10)", () => {
    const def10 = { pages: [{ id: "main", title: "Orders", components: [
      { id: "o", kind: "input", name: "order_id", label: "Order", type: "text" },
      { id: "del", kind: "button", label: "Delete", confirm: "Delete this order? It cannot be undone.", action: { kind: "delete_record", entity: "Orders", record: "{order_id}" } },
      { id: "web", kind: "button", label: "Track", style: "secondary", after: "keep", action: { kind: "open_link", url: "https://track.acme.example/{order_id}" } },
      { id: "r", kind: "result" }] }] };
    const orders = { id: "app_5", name: "Orders", description: "", audience: [], status: "live", version: 1, can_edit: true, updated: "2026-12-20T08:00:00Z" };
    function server6() {
      const calls: { method: string; url: string; body?: unknown }[] = [];
      const f = (async (url: string, init: RequestInit) => {
        const method = init.method ?? "GET";
        const body = typeof init.body === "string" ? JSON.parse(init.body) : init.body;
        calls.push({ method, url, body });
        const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
        if (url === "/api/apps" && method === "GET") return ok({ apps: [orders] });
        if (url === "/api/apps" && method === "POST") return ok({ ...orders, id: "app_9", name: (body as { name: string }).name });
        if (url === "/api/apps/app_5") return ok({ ...orders, definition: def10 });
        if (url === "/api/apps/app_5/act") return ok((body as { component: string }).component === "web"
          ? { link: "https://track.acme.example/A-17" } : { message: "Deleted.", refresh: [] });
        if (url === "/api/apps/registry") return ok({ components: [], field_types: [], actions: [
          { key: "run_agent", label: "Run an agent", on: true }, { key: "update_record", label: "Change a data store record", on: true },
          { key: "open_link", label: "Open a link", on: true }, { key: "add_queue_item", label: "Add a work item", on: false },
          { key: "start_workflow", label: "Start a workflow", on: true, unavailable: "not open to apps yet" }] });
        return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
      }) as typeof fetch;
      return { api: new CrApi("/api/", f), calls };
    }

    it("asks a button's question first, and opens a link button's address in a new tab", async () => {
      const { api, calls } = server6();
      const open = vi.spyOn(window, "open").mockImplementation(() => null);
      render(<HelpProvider><Apps api={api} user={person([])} onNotice={() => {}} /></HelpProvider>);
      fireEvent.click(await screen.findByText("Orders"));
      const form = await screen.findByRole("form", { name: "Orders" });
      fireEvent.change(within(form).getByLabelText("Order"), { target: { value: "A-17" } });
      fireEvent.click(within(form).getByRole("button", { name: "Delete" }));
      const ask = within(form).getByRole("alertdialog", { name: "Delete" });
      expect(within(ask).getByText("Delete this order? It cannot be undone.")).toBeTruthy();
      fireEvent.click(within(ask).getByRole("button", { name: "No" }));
      expect(calls.some((c) => c.url === "/api/apps/app_5/act")).toBe(false);
      fireEvent.click(within(form).getByRole("button", { name: "Delete" }));
      await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Yes, delete" })); });
      expect(calls.filter((c) => c.url === "/api/apps/app_5/act").map((c) => c.body)).toEqual([{ request_id: expect.any(String), component: "del", fields: { order_id: "A-17" } }]);
      fireEvent.change(within(form).getByLabelText("Order"), { target: { value: "A-17" } });
      await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Track" })); });
      expect(open).toHaveBeenCalledWith("https://track.acme.example/A-17", "_blank", "noopener,noreferrer");
      expect(within(form).getByRole("link", { name: "https://track.acme.example/A-17" })).toBeTruthy();   // in case the browser blocked the tab
      open.mockRestore();
    });

    it("offers the server's actions in the builder, says which are not available, and sets change-a-record", async () => {
      const { api, calls } = server6();
      render(<HelpProvider><Apps api={api} user={person(["apps.manage"])} onNotice={() => {}} /></HelpProvider>);
      await createBlank();
      const b = await screen.findByRole("region", { name: "New app" });
      fireEvent.change(within(b).getByLabelText("Name"), { target: { value: "Orders 2" } });
      fireEvent.click(within(within(b).getByRole("list", { name: "Parts on this page" })).getByRole("button", { name: /^Button/ }));
      const does = within(b).getByLabelText("Does") as HTMLSelectElement;
      await waitFor(() => expect([...does.options].map((o) => o.textContent)).toEqual(["Run an agent", "Change a data store record", "Open a link"]));
      expect(within(b).getByText(/Not available here yet: Start a workflow \(not open to apps yet\)/)).toBeTruthy();
      fireEvent.change(does, { target: { value: "update_record" } });
      fireEvent.change(within(b).getByLabelText("Entity"), { target: { value: "Requests" } });
      fireEvent.change(within(b).getByLabelText("Record"), { target: { value: "{customer}" } });
      fireEvent.change(within(b).getByLabelText("Ask first"), { target: { value: "Change it?" } });
      fireEvent.click(within(b).getByRole("button", { name: "Publish…" }));
      await act(async () => { fireEvent.click(within(b).getByRole("button", { name: "Publish" })); });
      const comps = (calls.find((c) => c.method === "POST" && c.url === "/api/apps")!.body as { definition: { pages: { components: Record<string, unknown>[] }[] } }).definition.pages[0].components;
      expect(comps.find((c) => c.kind === "button")).toMatchObject({ confirm: "Change it?", action: { kind: "update_record", entity: "Requests", record: "{customer}" } });
    });
  });
});
