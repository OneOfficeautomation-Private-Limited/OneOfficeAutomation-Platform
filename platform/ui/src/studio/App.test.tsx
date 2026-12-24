import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { StudioApi } from "../api/client";
import { App } from "./App";
import { fitZoom } from "./EditorView";
import { chooseIn } from "../components/filterTestKit";
import { choose, valueOf } from "../components/testing";

afterEach(() => { cleanup(); localStorage.clear(); });

/** A fake Studio server: a workspace with Finance/Invoices, one agent, the Excel toolkit; records what is created. */
function fakeServer() {
  const created: unknown[] = [];
  let lastSaved: any = null;
  const tree = {
    name: "Workspace", path: "", type: "folder", children: [
      { name: "Finance", path: "Finance", type: "folder", children: [
        { name: "Invoices", path: "Finance/Invoices", type: "folder", children: [
          { name: "Invoice intake.flow.json", path: "Finance/Invoices/Invoice intake.flow.json", type: "bot", kind: "TaskBot", modified: "2026-10-29T09:12:00Z" },
          { name: "Invoice check.form.json", path: "Finance/Invoices/Invoice check.form.json", type: "form", modified: "2026-10-28T09:12:00Z" },
          { name: "Approve.process.json", path: "Finance/Invoices/Approve.process.json", type: "process", modified: "2026-10-28T09:12:00Z" },
          { name: "clean.py", path: "Finance/Invoices/clean.py", type: "script", modified: "2026-10-28T09:12:00Z" },
          { name: "Broken.doc.json", path: "Finance/Invoices/Broken.doc.json", type: "document", modified: "2026-10-28T09:12:00Z" },
          { name: "Invoices.doc.json", path: "Finance/Invoices/Invoices.doc.json", type: "document", modified: "2026-10-28T09:12:00Z" }] }] }],
  };
  const flow = { kind: "TaskBot", id: "invoice_intake", name: "Invoice intake",
    variables: [{ name: "workbook", type: "File", direction: "input" }],
    steps: [{ id: "open", action: "ooa.excel/open", args: { path: "$workbook" } }, { id: "loop", action: "core/loop", children: [{ id: "log", action: "core/log", args: { message: "row" } }] }] };
  const routes: Record<string, (body: any) => unknown> = {
    "GET info": () => ({ product: "Studio", edition: "preview", workspace: "C:/ws", controlRoom: "/" }),
    "GET tree": () => ({ workspace: "C:/ws", tree }),
    "GET packages": () => ({ packages: [
      { id: "ooa.excel", name: "Excel", version: "1.0.0", actions: [{ id: "open", name: "Open workbook" }, { id: "close", name: "Close workbook" },
        { id: "count_rows", name: "Count rows", outputs: { count: { "x-ooa-type": "Number", "x-ooa-label": "Row count" } } }] },
      { id: "ooa.browser", name: "Browser", version: "1.0.0", actions: [{ id: "type_text", name: "Type text", inputs: { properties: { text: {} } } },
        { id: "element_action", name: "Element action", inputs: { properties: {
          window: { type: "object", "x-ooa-type": "Dictionary" }, object: { type: "object", "x-ooa-type": "Dictionary" }, selector: { type: "string", "x-ooa-type": "String" },
          action: { type: "string", enum: ["click", "set_text", "get_selected_index", "select_by_text"] }, value: { "x-ooa-type": "Any" },
          click_method: { type: "string", enum: ["mouse", "javascript"], default: "mouse" }, typing: { type: "string", enum: ["fill", "keystrokes"], default: "fill" },
          timeout_ms: { type: "number", "x-ooa-type": "Number", default: 30000 }, wait_for_page_ms: { type: "number", "x-ooa-type": "Number", default: 0 },
          if_not_found: { type: "string", enum: ["error", "continue"], default: "error" } } },
          "x-ooa-panel": { main: ["window", "object", "action", "value"], more: ["typing", "click_method", "timeout_ms", "wait_for_page_ms", "if_not_found"] } }] },
      { id: "ooa.script", name: "Scripts", version: "1.0.0", actions: [{ id: "run_python", name: "Run Python", inputs: { properties: { file: {}, fail_on_error: {} } } }] },
      { id: "ooa.desktop_ui", name: "Desktop objects", version: "1.0.0", actions: [{ id: "object_action", name: "Desktop object action", inputs: { properties: {
        object: { type: "object", "x-ooa-type": "Dictionary" }, action: { type: "string", enum: ["click", "set_text", "check", "uncheck", "toggle"], default: "click" },
        text: { "x-ooa-type": "Any" }, click_type: { type: "string", enum: ["left", "right"], default: "left" } } } }] },
      { id: "ooa.servicenow", name: "ServiceNow", version: "1.0.0", actions: ["create_record", "get_record", "update_record"].map((id) => ({ id, name: id.replace("_", " "),
        inputs: { properties: { instance: { "x-ooa-type": "String" }, user: { "x-ooa-type": "String" }, password: { "x-ooa-type": "Credential" },
          ...(id === "create_record" ? { table: { "x-ooa-type": "String" } } : {}) } } })) },
      { id: "core", name: "Core", version: "1.0.0", actions: [
        { id: "if", name: "If", inputs: { properties: { condition: { "x-ooa-label": "Condition" } } } },
        { id: "try", name: "Try", inputs: { properties: {} } },
        { id: "state_machine", name: "State machine", inputs: { properties: { initial: { "x-ooa-type": "String" }, max_transitions: { type: "number", "x-ooa-type": "Number", default: 1000 } } } },
        { id: "comment", name: "Comment", inputs: { properties: { text: {} } } },
        { id: "set", name: "Assign", inputs: { properties: { variable: {}, value: {} } } },
        { id: "run_bot", name: "Run agent", inputs: { properties: { automation: {}, inputs: {}, output_map: {} } } },
        { id: "loop", name: "Loop", inputs: { properties: { iterator: { "x-ooa-type": "String" }, condition: { "x-ooa-visible-when": { iterator: ["while"] } },
          over: { "x-ooa-visible-when": { iterator: ["list", "table_rows", "dictionary", "dictionary_keys", "dictionary_values"] } },
          count: { type: "number", "x-ooa-type": "Number", minimum: 0, "x-ooa-visible-when": { iterator: ["times"] } },
          start: { type: "number", "x-ooa-type": "Number", default: 0, "x-ooa-visible-when": { iterator: ["times"] } },
          from_index: { type: "number", "x-ooa-type": "Number", minimum: 0, "x-ooa-visible-when": { iterator: ["!", "times", "while"] } },
          as: { "x-ooa-type": "String" }, max_iterations: { type: "number", "x-ooa-type": "Number", default: 100000 } } } },
        { id: "log", name: "Write to log", inputs: { properties: { message: {} } } }] }] }),
    "GET bot": () => ({ path: "x", flow: lastSaved ?? flow }),
    "GET blueprints": () => ({ blueprints: [
      { id: "excel_rows", name: "Loop through Excel rows", description: "Open a workbook and handle each row.", variables: [{ name: "workbook", type: "File", direction: "input" }],
        steps: [{ id: "s1", action: "ooa.excel/open", args: { path: "$workbook" } }],
        subflows: [{ name: "Process", steps: [{ id: "p1", action: "core/log", args: { message: "row" } }] }],
        onError: { as: "err", then: "fail", steps: [{ id: "h1", action: "core/log", args: { message: "${err.code}" } }] } },
      { id: "needs_sap", name: "SAP order", description: "Needs a toolkit that is not installed.", variables: [], steps: [{ id: "s1", action: "ooa.sap/connect" }] },
      { id: "sap_in_subflow", name: "SAP in a subflow", description: "Its subflow needs a toolkit that is not installed.", variables: [], steps: [],
        subflows: [{ name: "Post", steps: [{ id: "p1", action: "ooa.sap/connect" }] }] }] }),
    "PUT bot": (b) => {
      created.push({ saved: b }); lastSaved = b;
      const close = (b.steps ?? []).find((x: any) => x.action === "ooa.excel/close");
      return { saved: "x", problems: close ? [{ stepId: close.id, path: "args/session", message: "Close needs the workbook session", suggestedFix: "Use excel" }] : [] };
    },
    "POST files/bot": (b) => { created.push(b); return { path: b.parent + "/" + b.name + ".flow.json" }; },
    "POST files/folder": (b) => { created.push(b); return { path: b.parent + "/" + b.name }; },
    "POST files/item": (b) => { created.push(b); return { path: "Finance/Invoices/Invoice check.form.json" }; },
    "POST files/delete": (b) => { created.push({ deleted: b.path }); return { path: ".trash/x" }; },
    "POST files/rename": (b) => { created.push({ renamed: b.path, name: b.name }); return { path: b.path.replace(/[^/]+$/, b.name + (b.path.endsWith(".flow.json") ? ".flow.json" : "")) }; },
    "POST files/move": (b) => {
      if (b.to === b.path || b.to.startsWith(b.path + "/")) throw Object.assign(new Error("into"), { api: { code: "WORKSPACE.INTO_ITSELF", message: "A folder cannot be moved into itself" } });
      created.push({ moved: b.path, to: b.to }); return { path: (b.to ? b.to + "/" : "") + b.path.split("/").pop() };
    },
    "POST files/copy": (b) => { created.push({ copied: b.path, to: b.to }); return { path: (b.to ? b.to + "/" : "") + b.path.split("/").pop() }; },
    "POST files/duplicate": (b) => { created.push({ duplicated: b.path }); return { path: b.path.replace(/(\.[a-z]+(\.json)?)$/, " - Copy$1") }; },
    "GET search": () => ({ results: [{ path: "Finance/Invoices/Invoice intake.flow.json", matches: ["description", "uses ooa.excel/open"] }] }),
  };
  // a run: the first poll is running (or stopped at a breakpoint when debugging), the next ones finished
  let polls = 0, debugging = false, triggers: any[] = [];
  const runs: any[] = [];
  const items: Record<string, { type: string; text: string }> = {
    "Finance/Invoices/Invoice check.form.json": { type: "form", text: JSON.stringify({ id: "check", name: "Invoice check", fields: [{ id: "number", type: "text", label: "Invoice number", required: true }], submitLabel: "Submit" }, null, 2) },
    "Finance/Invoices/Approve.process.json": { type: "process", text: JSON.stringify({ id: "approve", name: "Approve", stages: [] }, null, 2) },
    "Finance/Invoices/clean.py": { type: "script", text: "print('hello')\n" },
    "Finance/Invoices/Broken.doc.json": { type: "document", text: "{ not json" },
    "Finance/Invoices/Invoices.doc.json": { type: "document", text: JSON.stringify({ name: "Invoices", provider: "openai", model: "gpt-4o-mini", accept: ["pdf", "txt"],
      fields: [{ name: "number", description: "Invoice number", type: "String", required: true }, { name: "total", description: "Total amount", type: "Number" }] }) },
  };
  const savedItems: Record<string, string> = {};
  routes["GET item"] = () => { throw new Error("use itemFor"); };
  routes["POST runs"] = (b) => { runs.push(b); polls = 0; debugging = !!b.debug; return { run_id: "run_0123456789abcdef" }; };
  routes["GET runs/run_0123456789abcdef"] = () => {
    polls++;
    if (debugging && polls < 3) return { run_id: "x", state: "debugging", elapsed_ms: 10, events: [],
      debug: { stepId: "loop", action: "core/loop", reason: "breakpoint", variables: { workbook: "C:/in.xlsx", count: 2 } } };
    if (polls < 2) return { run_id: "x", state: "running", elapsed_ms: 5, events: [
      { seq: 1, type: "run.started", data: { totalSteps: 3 } }, { seq: 2, type: "step.started", stepId: "open" }] };
    const action = runs[runs.length - 1]?.flow?.steps?.[0]?.action;
    if (action === "ooa.script/run_python") return { run_id: "x", state: "success", elapsed_ms: 20, events: [],
      result: { status: "success", outputs: { output: "received 3 rows\n", exit_code: 0, error_output: "" } } };
    if (action === "ooa.ai_agent/run" || action === "ooa.genai/prompt") return { run_id: "x", state: "success", elapsed_ms: 20, events: [],
      result: { status: "success", outputs: action === "ooa.genai/prompt" ? { answer: "OK" }
        : { answer: "Queued for payment.", status: "completed", trace: [{ tool: "lookup_order", status: "ok" }] } } };
    return { run_id: "x", state: "success", elapsed_ms: 20, events: polls === 2 ? [
      { seq: 3, type: "step.finished", stepId: "open", data: { durationMs: 4 } },
      { seq: 4, type: "log", stepId: "log", data: { level: "info", message: "row" } },
      { seq: 5, type: "run.finished", data: { status: "success" } }] : [],
      result: { status: "success", outputs: { total: 1250 }, error: null } };
  };
  routes["POST runs/run_0123456789abcdef/debug"] = (b) => { runs.push({ command: b.command }); debugging = false; return { ok: true }; };
  routes["POST runs/run_0123456789abcdef/stop"] = () => ({ ok: true });
  routes["GET triggers"] = () => ({ triggers, log: [] });
  let connections: any = { default: "", connections: [] };
  routes["GET agents"] = () => ({ agents: [
    { path: "Finance/Invoices/Invoice intake.flow.json", id: "invoice_intake", name: "Invoice intake", variables: [] },
    { path: "Finance/lookup.flow.json", id: "lookup_order", name: "Look up order", runs: ["invoice_intake"], variables: [
      { name: "order_id", type: "Number", direction: "input", required: true, description: "The order to look up." },
      { name: "status", type: "String", direction: "output" }] }] });
  routes["POST capture"] = (b) => { created.push({ capture: b }); return { selector: "#save", element: { tag: "button", text: "Save" }, object: { technology: "web", search_by: "properties", index: 0,
    page: { url: b.url ?? "https://example.com/", title: "Example" }, screenshot: "iVBORw0KGgo=", window_shot: { image: "/9j/AA==", left: 0.1, top: 0.25, width: 0.3, height: 0.05 },
    properties: [{ name: "tag", value: "button", match: "equals", use: true }, { name: "id", value: "save-123", match: "equals", use: false }, { name: "text", value: "Save", match: "equals", use: true }] } }; };
  routes["POST capture-desktop"] = () => ({ object: { technology: "desktop", index: 0,
    window: { title: "Untitled - Notepad", title_match: "wildcard", process: "notepad", path: "C:\\Apps\\notepad.exe", size: { width: 1440, height: 740 } },
    properties: [{ name: "ControlType", value: "CheckBox", match: "equals", use: true }, { name: "Name", value: "Word wrap", match: "equals", use: true }] } });
  routes["POST record"] = (b) => { created.push({ record: b }); return { steps: [
    { id: "r1", action: "ooa.browser/type_text", args: { window: { source: "browser", title: "Web form", title_match: "equals", link: "https://x.test/form", browser: "edge" }, text: "tomsmith",
      object: { properties: [{ name: "label", value: "Username" }] } } }] }; };
  routes["GET record/progress"] = () => ({ recording: true, count: 1 });
  routes["GET deps"] = () => ({ bots: [{ path: "Finance/lookup.flow.json", step: "s3" }], scripts: [], skills: [], files: [{ name: "data/rates.csv", missing: true }],
    usedBy: [{ path: "Finance/lookup.flow.json" }] });
  routes["POST assistant/build"] = (b) => { created.push({ assistant: b.prompt, connection: b.connection, ...(b.mode ? { mode: b.mode } : {}) });
    return { notes: "Logs a greeting.", steps: [{ id: "x1", action: "core/log", args: { message: "Hello $who" } }], variables: [{ name: "who", type: "String" }] }; };
  // One CommandCenter agent repository: one agent, checked out by nobody; the fake account's password is "letmein"
  let cr: any = { connected: false, url: "http://cc.example:8720", user: null };
  let locked: string | null = null;
  const apiError = (message: string) => Object.assign(new Error(message), { api: { code: "STUDIO.CR", message } });
  routes["GET cr/status"] = () => cr;
  // Phase 4.13: thumbs on the assistant's suggestion, passed to One CommandCenter
  routes["POST ai/feedback"] = (b) => { created.push({ feedback: b.rating, question: b.question, ref: String(b.ref).startsWith("studio:") }); return { sent: true, id: "fb_1" }; };
  routes["POST cr/connect"] = (b) => { if (b.password !== "letmein") throw apiError("Wrong user name or password");
    created.push({ connect: b.url, user: b.username }); cr = { connected: true, url: b.url, user: { username: b.username } }; return cr; };
  routes["POST cr/disconnect"] = () => (cr = { connected: false, url: cr.url, user: null });
  routes["GET cr/repo"] = () => ({ bots: [{ path: "Finance/Invoice intake.flow.json", latest_version: 2, production_version: 1, locked_by: locked,
    labels: [{ label: "UAT", version: 2 }], analysis: { errors: 0, warnings: 1 }, platform: "Windows", size: 2048, updated_by: "asha" }],
    mapping: locked ? { "Finance/Invoice intake.flow.json": "Finance/Invoice intake.flow.json" } : {} });
  routes["GET cr/versions"] = () => ({ versions: [{ version: 2, author: "asha", created: "2026-10-29T10:00:00Z", comment: "Reads the totals" },
    { version: 1, author: "asha", created: "2026-10-28T10:00:00Z", comment: "First version" }] });
  routes["POST cr/checkout"] = (b) => { created.push({ checkout: b.path }); locked = cr.user.username; return { local: b.path, path: b.path, version: 2 }; };
  let edited = false;
  routes["GET cr/states"] = () => ({ connected: cr.connected, states: locked
    ? { "Finance/Invoices/Invoice intake.flow.json": { status: edited ? "checked_out_edited" : "checked_out", path: "Finance/Invoice intake.flow.json" } } : {} });
  routes["POST cr/revert"] = (b) => { created.push({ revert: b.local }); edited = false; return { local: b.local, path: "Finance/Invoice intake.flow.json", version: 2 }; };
  routes["POST cr/undo-checkout"] = (b) => { created.push({ undo: b.path }); locked = null; return { ok: true }; };
  routes["POST cr/checkin"] = (b) => { created.push({ checkin: b }); return { path: "Finance/Invoice intake.flow.json", version: 3, local: b.local, production: b.production }; };
  let windows: unknown[] = [{ title: "Orders - Acme", url: "https://acme.example/orders", browser: "edge", source: "browser" }];
  routes["GET windows"] = () => ({ windows });
  routes["GET connections"] = () => ({ connections: [{ name: "snow-prod", package: "ooa.servicenow" }, { name: "sf", package: "ooa.salesforce" }] });
  routes["GET builtins"] = () => ({ sys: { today: "2026-10-30" }, global: { company: "One Office" } });
  routes["GET model-connections"] = () => connections;
  routes["PUT model-connections"] = (b) => { connections = b; return b; };
  // saved connections, custom connectors, checking without saving, testing a condition, files
  routes["PUT connections/snow-test"] = (b) => { created.push({ connection: b }); return { ok: true }; };
  routes["DELETE connections/sf"] = () => { created.push({ deletedConnection: "sf" }); return { ok: true }; };
  const pets = { name: "petstore", title: "Pet store", server: "https://pets.test", operations: [
    { id: "listPets", name: "List pets", method: "GET", path: "/pets", parameters: [{ name: "limit", required: true, default: 10 }] },
    { id: "addPet", name: "Add a pet", method: "POST", path: "/pets", body: { example: { name: "Rex" } } }] };
  routes["GET connectors"] = () => ({ connectors: [{ name: "petstore", title: "Pet store", operations: 2, server: "https://pets.test" }] });
  routes["GET connectors/petstore"] = () => ({ connector: pets });
  routes["POST validate"] = () => ({ problems: [{ stepId: "open", message: "Choose the workbook to open" }] });
  routes["POST condition/test"] = (b) => { created.push({ conditionTest: b }); return { result: b.variables[0]?.value === "a.xlsx" }; };
  routes["POST files/reveal"] = (b) => { created.push({ revealed: b.path }); return { path: b.path }; };
  const f = (async (url: string, init: RequestInit) => {
    const route = url.replace(/^\/api\//, "").replace(/\?.*$/, "");
    if (route === "files/upload") { created.push({ uploaded: decodeURIComponent(url.replace(/^.*\?/, "")) }); return new Response(JSON.stringify({ path: "Finance/Invoices/notes.txt" }), { status: 200 }); }
    if (route === "item") {
      const path = decodeURIComponent(url.replace(/^.*[?&]path=/, ""));
      if (init.method === "GET") return new Response(JSON.stringify({ path, ...items[path] }), { status: 200 });
      savedItems[path] = JSON.parse(init.body as string).text;
      return new Response(JSON.stringify({ saved: path }), { status: 200 });
    }
    if (route.startsWith("triggers/") && init.method !== "POST") {   // one trigger is saved or deleted; the others stay
      const id = route.slice(9), rest = triggers.filter((t) => t.id !== id);
      triggers = init.method === "PUT" ? [...rest, { enabled: true, ...JSON.parse(init.body as string) }] : rest;
      return new Response(JSON.stringify({ triggers }), { status: 200 });
    }
    const handler = routes[`${init.method} ${route}`];
    if (!handler) return new Response(JSON.stringify({ error: { code: "NOT_FOUND", message: "No route " + route } }), { status: 404 });
    if (init.method === "PUT" && route === "bot") created.push({ putPath: decodeURIComponent(url.replace(/^.*[?&]path=/, "")) });
    try { return new Response(JSON.stringify(handler(init.body ? JSON.parse(init.body as string) : undefined)), { status: 200 }); }
    catch (e: any) { if (e?.api) return new Response(JSON.stringify({ error: e.api }), { status: 400 }); throw e; }
  }) as unknown as typeof fetch;
  return { api: new StudioApi("/api/", f), routes, created, runs, items, tree, triggers: () => triggers, savedItems, connections: () => connections, setWindows: (w: unknown[]) => { windows = w; }, setEdited: (e: boolean) => { edited = e; } };
}

describe("new Studio", () => {
  it("shows One CommandCenter menu in five sections by task, with links to One CommandCenter pages", async () => {
    render(<App api={fakeServer().api} />);
    const menu = await screen.findByRole("navigation", { name: "One CommandCenter" });
    // 27 Nov 2026 (fix list item 3a): the same menu as the console's (no Setup since 16 Dec 2026)
    for (const s of ["Build", "Run", "Manage", "Monitor"]) expect(within(menu).getByText(s)).toBeTruthy();
    expect(within(menu).queryByText("Setup")).toBeNull();
    expect(within(menu).getByRole("searchbox", { name: "Find a page" })).toBeTruthy();   // the console's menu: find a page, one section open
    expect(within(menu).getByRole("button", { name: "Agents" }).getAttribute("aria-current")).toBe("page");
    // the same entries as the console; one section open at a time (round 2, M1)
    fireEvent.click(within(menu).getByRole("button", { name: "Run" }));
    await waitFor(() => expect(within(menu).getByRole("link", { name: "Work queues" }).getAttribute("href")).toBe("/next/#/queues"));   // the console, not the classic one
    fireEvent.click(within(menu).getByRole("button", { name: "Build" }));
    for (const entry of ["Document Automation", "Ideas", "Apps", "AI building blocks"]) expect(within(menu).getByText(entry)).toBeTruthy();
    for (const gone of ["Forms", "Templates", "Agent Templates", "Agent APIs"]) expect(within(menu).queryByText(gone)).toBeNull();   // tabs on Agents' page
  });

  it("opens the Help panel beside the page from the i after a title, and closes it with its close button", async () => {
    render(<App api={fakeServer().api} />);
    fireEvent.click(await screen.findByRole("button", { name: "Help: Agents (Private)" }));
    const help = screen.getByRole("complementary", { name: "Help: Agents (Private)" });
    expect(within(help).getByText("Create")).toBeTruthy();
    fireEvent.click(within(help).getByRole("button", { name: "Close the help" }));
    expect(screen.queryByRole("complementary", { name: /^Help/ })).toBeNull();
  });

  it("has a menu on every folder in the tree, with Rename and Delete for that folder", async () => {
    render(<App api={fakeServer().api} />);
    const tree = await screen.findByRole("tree", { name: "Folders" });
    fireEvent.keyDown(within(tree).getByRole("button", { name: "Actions for folder Finance" }), { key: "Enter" });
    const menu = await screen.findByRole("menu", { name: "Actions for folder Finance" });
    expect(within(menu).getByRole("menuitem", { name: /Rename…/ })).toBeTruthy();
    expect(within(menu).getByRole("menuitem", { name: "Delete" })).toBeTruthy();
    fireEvent.click(within(menu).getByRole("menuitem", { name: /Rename…/ }));
    expect(await screen.findByRole("dialog", { name: /Rename Finance/ })).toBeTruthy();   // that folder, not the one chosen in the tree
  });

  it("chooses the lists' columns: Platform, Label, Code analysis, Size, Modified by", async () => {
    const { api } = fakeServer();
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); });
    render(<App api={api} />);
    // Private: some columns start hidden so a row fits on one line; Columns shows them
    const headers = () => screen.getAllByRole("columnheader").map((h) => h.textContent);
    await within(await screen.findByRole("tree", { name: "Folders" })).findByText("Finance");
    expect(headers()).not.toContain("Size");
    fireEvent.click(screen.getByRole("button", { name: "Columns" }));
    const pick = await screen.findByRole("dialog", { name: "Columns" });
    fireEvent.click(within(pick).getByRole("checkbox", { name: "Size" }));
    fireEvent.click(within(pick).getByRole("button", { name: "Done" }));
    expect(headers()).toContain("Size");
    // Public: the repository's label and code analysis
    fireEvent.click(screen.getByRole("tab", { name: "Public" }));
    fireEvent.click(await within(await screen.findByRole("tree", { name: "Folders" })).findByText("Finance"));   // 13 Nov 2026: folders are chosen in the tree
    await screen.findByText("Invoice intake");
    fireEvent.click(screen.getByRole("button", { name: "Columns" }));
    const pick2 = await screen.findByRole("dialog", { name: "Columns" });
    for (const c of ["Label", "Code analysis", "Platform"]) fireEvent.click(within(pick2).getByRole("checkbox", { name: c }));
    fireEvent.click(within(pick2).getByRole("button", { name: "Done" }));
    const row = screen.getByText("Invoice intake").closest("tr")!;
    for (const t of ["UAT v2", "1 warning", "Windows"]) expect(row.textContent).toContain(t);
    // the same columns as One CommandCenter's Public tab, Type first
    expect(screen.getAllByRole("columnheader").map((h) => h.textContent).slice(0, 3)).toEqual(["Name", "Type", "Platform"]);
    expect(row.textContent).toContain("Agent");
  });

  it("creates in this order: folder, then Create, then the type, then the name", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const tree = await screen.findByRole("tree", { name: "Folders" });
    fireEvent.click(await within(tree).findByText("Finance"));
    expect(screen.getByRole("heading", { name: "Agents" })).toBeTruthy();

    // the Create menu (opened from the keyboard here) offers the types, then the dialog asks only the name
    const create = screen.getByRole("button", { name: "Create" });
    await act(async () => { create.focus(); fireEvent.keyDown(create, { key: "ArrowDown" }); });
    fireEvent.click(await screen.findByRole("menuitem", { name: /^Agent, Steps in apps/ }));
    const dialog = await screen.findByRole("dialog", { name: "New agent" });
    expect(within(dialog).getByText("Finance")).toBeTruthy();
    expect(document.activeElement).toBe(within(dialog).getByLabelText("Name"));
    // Create A (13 Nov 2026): the folder tree picks another folder in the dialog, then back to Finance
    const tree2 = within(dialog).getByRole("tree", { name: "Save in" });
    const chosen = () => within(tree2).getAllByRole("treeitem").filter((t) => t.getAttribute("aria-selected") === "true").map((t) => t.querySelector(".st-tree-name")!.textContent);
    expect(chosen()).toEqual(["Finance"]);
    fireEvent.click(within(tree2).getByRole("button", { name: "Agents" }));
    expect(chosen()).toEqual(["Agents"]);
    fireEvent.click(within(tree2).getByRole("button", { name: "Finance" }));
    expect(chosen()).toEqual(["Finance"]);
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Invoice intake Germany" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Create and edit" })); });

    expect(created).toEqual([{ parent: "Finance", name: "Invoice intake Germany", kind: "TaskBot" }]);
    // the new agent opens in a tab, with the actions library beside it
    expect(await screen.findByRole("tab", { name: "Invoice intake" })).toBeTruthy();
    expect(screen.getByRole("complementary", { name: "Actions" })).toBeTruthy();
  });

  it("asks for a name before creating, and Cancel closes the dialog", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const create = await screen.findByRole("button", { name: "Create" });
    await act(async () => { create.focus(); fireEvent.keyDown(create, { key: "ArrowDown" }); });
    fireEvent.click(await screen.findByRole("menuitem", { name: /^Agent, Steps in apps/ }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.click(within(dialog).getByRole("button", { name: "Create and edit" }));
    expect((await within(dialog).findByRole("alert")).textContent).toBe("Give it a name.");
    fireEvent.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(created).toEqual([]);
  });

  it("shows only the canvas in full screen, and Esc or the button brings everything back", async () => {
    render(<App api={fakeServer().api} />);
    fireEvent.change(await screen.findByLabelText("Search items"), { target: { value: "intake" } });
    fireEvent.click(await screen.findByRole("button", { name: "Invoice intake" }));
    const steps = await screen.findByRole("region", { name: "Agent steps" });
    const wrap = steps.closest(".st-agent-wrap")!;
    fireEvent.click(within(steps).getByRole("button", { name: "Full screen" }));
    expect(wrap.classList.contains("is-full")).toBe(true);
    fireEvent.keyDown(steps, { key: "Escape" });
    expect(wrap.classList.contains("is-full")).toBe(false);
    fireEvent.click(within(steps).getByRole("button", { name: "Full screen" }));
    fireEvent.click(within(steps).getByRole("button", { name: "Exit full screen" }));
    expect(wrap.classList.contains("is-full")).toBe(false);
  });

  it("opens an agent once however often it is clicked while it loads (round 2 item 5: a double-click made three tabs)", async () => {
    render(<App api={fakeServer().api} />);
    fireEvent.change(await screen.findByLabelText("Search items"), { target: { value: "intake" } });
    const name = await screen.findByRole("button", { name: "Invoice intake" });
    fireEvent.click(name); fireEvent.click(name); fireEvent.doubleClick(name);
    await screen.findByRole("region", { name: "Agent steps" });
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.getAllByRole("button", { name: "Close Invoice intake" })).toHaveLength(1);
  });

  it("opens an agent in a tab with numbered steps, properties and variables, and Close returns to Agents", async () => {
    render(<App api={fakeServer().api} />);
    const search = await screen.findByLabelText("Search items");
    const brand = () => document.querySelector(".st-brand")?.textContent;
    expect([brand(), document.title]).toEqual(["One CommandCenter", "One CommandCenter"]);   // item 1 (27 Nov round 2, A2): the logo and the product's name; the editor names itself OneAgentStudio
    fireEvent.change(search, { target: { value: "intake" } });
    fireEvent.click(await screen.findByRole("button", { name: "Invoice intake" }));

    const steps = await screen.findByRole("region", { name: "Agent steps" });
    expect(within(steps).getAllByRole("button").filter((b) => b.classList.contains("st-step")).map((b) => b.querySelector(".st-step-n")?.textContent + " " + b.querySelector("strong")?.textContent))
      .toEqual(["1 Open workbook", "2 Loop", "3 Write to log"]);
    expect((screen.getByLabelText("path") as HTMLInputElement).value).toBe("$workbook");
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Variables" }));
    expect(await screen.findByText("$workbook$")).toBeTruthy();
    // with no step selected, Properties has the agent's own id and description
    fireEvent.keyDown(steps, { key: "Escape" });
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Properties" }));
    fireEvent.click(await screen.findByRole("button", { name: "Change the id…" }));   // under Advanced, changed only on purpose
    const id = await screen.findByLabelText("Agent id") as HTMLInputElement;
    fireEvent.change(id, { target: { value: "bad id!" } });
    expect(screen.getByRole("alert").textContent).toContain("letters, digits");
    fireEvent.change(id, { target: { value: "invoice_intake_de" } });
    fireEvent.blur(id);
    fireEvent.change(screen.getByLabelText("Description"), { target: { value: "Reads supplier invoices" } });
    fireEvent.blur(screen.getByLabelText("Description"));
    expect(await screen.findByText("Unsaved")).toBeTruthy();

    expect([brand(), document.title]).toEqual(["OneAgentStudio", "Invoice intake · OneAgentStudio"]);

    fireEvent.click(screen.getByRole("button", { name: "Close" }));
    fireEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Don't save" }));   // the id and description changed
    expect(await screen.findByRole("heading", { name: "Agents" })).toBeTruthy();
    expect(brand()).toBe("One CommandCenter");   // back on Agents: One CommandCenter again (item 1, A2)
  });

  it("opens Create > Agent on the Private tab when One CommandCenter's Agents asks for a new agent (#private/new)", async () => {
    location.hash = "#private/new";
    render(<App api={fakeServer().api} />);
    const dialog = await screen.findByRole("dialog", { name: "New agent" });
    expect(within(dialog).getByRole("treeitem", { selected: true }).textContent).toContain("Agents");   // the top folder is chosen (13 Nov 2026: called Automation on both tabs)
    expect(location.hash).toBe("");
  });

  it("loads its data once when it makes its own API client (no reload loop)", async () => {
    const seen: string[] = [];
    const real = globalThis.fetch;
    globalThis.fetch = (async (url: string) => {
      seen.push(String(url));
      const body = String(url).endsWith("tree") ? { tree: { name: "Workspace", path: "", type: "folder", children: [] } } : String(url).endsWith("packages") ? { packages: [] } : { controlRoom: null };
      return new Response(JSON.stringify(body), { status: 200 });
    }) as unknown as typeof fetch;
    try {
      render(<App />);
      await screen.findByRole("heading", { name: "Agents" });
      await new Promise((r) => setTimeout(r, 200));
      expect(seen.filter((u) => u.endsWith("/info")).length).toBe(1);
      expect(seen.filter((u) => u.endsWith("/packages")).length).toBe(1);
    } finally { globalThis.fetch = real; }
  });

  it("folds the menu to icons and back, opens and closes sections, and remembers it", async () => {
    const { api } = fakeServer();
    const { unmount } = render(<App api={api} />);
    const menu = await screen.findByRole("navigation", { name: "One CommandCenter" });
    expect(within(menu).getByRole("button", { name: "Agents" })).toBeTruthy();   // the page on screen opens its section (Build)
    expect(within(menu).queryByRole("link", { name: "Work queues" })).toBeNull();
    fireEvent.click(within(menu).getByRole("button", { name: "Run" }));   // opening another closes it (round 2, M1)
    expect(within(menu).getByRole("link", { name: "Work queues" })).toBeTruthy();
    expect(within(menu).queryByRole("button", { name: "Agents" })).toBeNull();
    fireEvent.click(within(menu).getByRole("button", { name: "Run" }));   // and a heading folds its own
    expect(within(menu).queryByRole("link", { name: "Work queues" })).toBeNull();
    fireEvent.click(screen.getAllByRole("button", { name: "Collapse menu" })[0]);   // ☰ on the top bar (round 3, T1)
    expect(within(menu).getByRole("button", { name: "Build" })).toBeTruthy();

    unmount();
    render(<App api={api} />);
    const again = await screen.findByRole("navigation", { name: "One CommandCenter" });
    expect(screen.getAllByRole("button", { name: "Expand menu" })[0].getAttribute("aria-expanded")).toBe("false");
    fireEvent.click(within(again).getByRole("button", { name: "Run" }));   // folded: an icon shows its section's pages in a fly-out
    expect(within(again).getByRole("button", { name: "Run" }).getAttribute("aria-expanded")).toBe("true");
    expect(await within(again).findByRole("link", { name: "Work queues" })).toBeTruthy();
    expect(again.className).toContain("is-mini");   // without unfolding the menu
  });

  it("hides and shows the folders, actions and details panels", async () => {
    render(<App api={fakeServer().api} />);
    fireEvent.click(await screen.findByRole("button", { name: "Hide folders" }));
    expect(screen.queryByRole("tree", { name: "Folders" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Show folders" }));
    expect(screen.getByRole("tree", { name: "Folders" })).toBeTruthy();

    fireEvent.change(screen.getByLabelText("Search items"), { target: { value: "intake" } });
    fireEvent.click(await screen.findByRole("button", { name: "Invoice intake" }));
    fireEvent.click(await screen.findByRole("button", { name: "Hide actions" }));
    expect(screen.queryByLabelText("Search actions")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Hide details" }));
    expect(screen.queryByRole("tab", { name: "Variables" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Show details" }));
    expect(screen.getByRole("tab", { name: "Variables" })).toBeTruthy();
  });

  it("shows and hides the panels with keys from anywhere in the editor: Ctrl+B, Ctrl+Alt+B and Ctrl+` (Phase 1.2)", async () => {
    render(<App api={fakeServer().api} />);
    await openIntake();
    const press = (key: string, more: Record<string, boolean> = {}) => fireEvent.keyDown(document.body, { key, ctrlKey: true, ...more });
    press("b");
    expect(screen.queryByLabelText("Search actions")).toBeNull();
    press("b");
    await waitFor(() => expect(document.activeElement).toBe(screen.getByLabelText("Search actions")));
    // Ctrl+B in the actions search too (a text field): the panel folds
    fireEvent.keyDown(screen.getByLabelText("Search actions"), { key: "b", ctrlKey: true });
    expect(screen.queryByLabelText("Search actions")).toBeNull();
    press("b", { altKey: true });
    expect(screen.queryByRole("tab", { name: "Variables" })).toBeNull();
    press("b", { altKey: true });
    expect(screen.getByRole("tab", { name: "Variables" })).toBeTruthy();
    press("`");
    expect(screen.getByRole("button", { name: "Show output" })).toBeTruthy();
    press("`");
    expect(screen.queryByRole("button", { name: "Show output" })).toBeNull();
    expect(screen.getByRole("tab", { name: /Problems/ })).toBeTruthy();
  });

  it("makes a folder from the + next to Folders, inside the chosen folder", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const tree = await screen.findByRole("tree", { name: "Folders" });
    fireEvent.click(await within(tree).findByText("Finance"));
    fireEvent.click(screen.getByRole("button", { name: "New folder in Finance" }));
    const dialog = await screen.findByRole("dialog", { name: "New folder" });
    expect(document.activeElement).toBe(within(dialog).getByLabelText("Name"));
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Germany" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Create folder" })); });
    expect(created).toEqual([{ parent: "Finance", name: "Germany" }]);
  });

  it("starts a new agent from a blueprint chosen in Create, offering only blueprints whose toolkits are installed", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const create = await screen.findByRole("button", { name: "Create" });
    await act(async () => { create.focus(); fireEvent.keyDown(create, { key: "ArrowDown" }); });
    fireEvent.click(await screen.findByRole("menuitem", { name: /^Agent, Steps in apps/ }));
    const dialog = await screen.findByRole("dialog", { name: "New agent" });
    // Create A (13 Nov 2026): Start from Blank or Template; templates are one line each, with a search
    const start = within(dialog).getByRole("radiogroup", { name: "Start from" });
    expect(within(start).getByRole("radio", { name: "Blank" }).getAttribute("aria-checked")).toBe("true");
    fireEvent.click(within(start).getByRole("radio", { name: "Template" }));
    const names = () => within(dialog).getAllByRole("option").map((o) => o.querySelector("b")!.textContent);
    expect(names()).toEqual(["Loop through Excel rows"]);
    const search = within(dialog).getByRole("searchbox", { name: "Search templates" });
    fireEvent.change(search, { target: { value: "zzz" } });
    expect(within(dialog).getByText("Nothing matches “zzz”.")).toBeTruthy();
    fireEvent.change(search, { target: { value: "workbook" } });   // name or description
    expect(names()).toEqual(["Loop through Excel rows"]);
    fireEvent.keyDown(within(dialog).getByRole("option"), { key: "Enter" });
    expect(within(dialog).getByRole("option").getAttribute("aria-selected")).toBe("true");
    expect((within(dialog).getByLabelText("Name") as HTMLInputElement).value).toBe("Loop through Excel rows");
    expect(within(dialog).getByText(/^Open a workbook and handle each row./)).toBeTruthy();
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Create and edit" })); });

    const saved = (created.find((c: any) => c.saved) as any).saved;
    expect(saved.name).toBe("Invoice intake");   // the new agent keeps its own id and name
    expect(saved.description).toBe("Open a workbook and handle each row.");
    expect(saved.steps).toEqual([{ id: "s1", action: "ooa.excel/open", args: { path: "$workbook" } }]);
    // a blueprint's subflows and error handler come with it (the transactional framework uses both)
    expect(saved.subflows).toEqual([{ name: "Process", steps: [{ id: "p1", action: "core/log", args: { message: "row" } }] }]);
    expect(saved.onError).toEqual({ as: "err", then: "fail", steps: [{ id: "h1", action: "core/log", args: { message: "${err.code}" } }] });
  });

  it("edits an agent: add from Actions, undo and redo, delete, change a setting, save with problems, ask before closing unsaved", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    fireEvent.change(await screen.findByLabelText("Search items"), { target: { value: "intake" } });
    fireEvent.click(await screen.findByRole("button", { name: "Invoice intake" }));
    const steps = await screen.findByRole("region", { name: "Agent steps" });
    const names = () => within(steps).getAllByRole("button", { pressed: undefined }).filter((b) => b.classList.contains("st-step"))
      .map((b) => b.querySelector("strong")!.textContent);
    expect(names()).toEqual(["Open workbook", "Loop", "Write to log"]);

    // add: after the selected step (the first one is selected when an agent opens)
    fireEvent.click(screen.getByRole("button", { name: /^Excel/ }));
    fireEvent.click(screen.getByRole("button", { name: "Close workbook" }));
    expect(names()).toEqual(["Open workbook", "Close workbook", "Loop", "Write to log"]);
    expect(screen.getByText("Unsaved")).toBeTruthy();
    fireEvent.click(within(steps).getByRole("button", { name: "Undo" }));
    expect(names()).toEqual(["Open workbook", "Loop", "Write to log"]);
    fireEvent.click(within(steps).getByRole("button", { name: "Redo" }));
    expect(names()).toEqual(["Open workbook", "Close workbook", "Loop", "Write to log"]);

    // change a setting of the selected step (Close workbook): it commits when the field loses focus
    fireEvent.click(within(steps).getAllByRole("button").find((b) => b.textContent?.includes("Open workbook"))!);
    const path = screen.getByLabelText("path") as HTMLInputElement;
    fireEvent.change(path, { target: { value: "C:/data/in.xlsx" } });
    fireEvent.blur(path);

    // save: the server's check finds a problem on the new step, shown on the step and in Problems
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); });
    const saved = (created.filter((c: any) => c.saved).pop() as any).saved;
    expect(saved.steps.map((x: any) => x.action)).toEqual(["ooa.excel/open", "ooa.excel/close", "core/loop"]);
    expect(saved.steps[0].args.path).toBe("C:/data/in.xlsx");
    const problems = screen.getByRole("region", { name: "Problems" });
    expect(within(problems).getByText(/Line 2: Close needs the workbook session/)).toBeTruthy();
    expect(screen.queryByText("Unsaved")).toBeNull();

    // delete with the Delete key, then closing asks because of unsaved changes
    fireEvent.click(within(steps).getAllByRole("button").find((b) => b.textContent?.includes("Close workbook"))!);
    fireEvent.keyDown(steps, { key: "Delete" });
    expect(names()).toEqual(["Open workbook", "Loop", "Write to log"]);
    fireEvent.click(screen.getByRole("button", { name: "Close" }));
    const ask = await screen.findByRole("dialog", { name: "Save changes to Invoice intake?" });
    fireEvent.click(within(ask).getByRole("button", { name: "Don't save" }));
    expect(await screen.findByRole("heading", { name: "Agents" })).toBeTruthy();
  });

  /** Saves and returns the agent as the server received it. */
  const saveAndGet = async (created: unknown[]) => {
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    await waitFor(() => expect(created.some((c: any) => c.saved)).toBe(true));
    return (created.filter((c: any) => c.saved).pop() as any).saved;
  };
  const openVariables = async () => { fireEvent.mouseDown(await screen.findByRole("tab", { name: "Variables" })); return screen.findByRole("region", { name: "Inputs" }); };
  const addFromLibrary = (toolkit: RegExp, action: string) => {
    fireEvent.click(screen.getByRole("button", { name: toolkit }));
    fireEvent.click(screen.getByRole("button", { name: action }));
  };

  it("makes a variable in the editor: a bad name is refused, a List gets its items, two ticks make an input and output", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    await openIntake();
    await openVariables();
    fireEvent.click(screen.getByRole("button", { name: "New" }));
    let dialog = await screen.findByRole("dialog", { name: "New variable" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "2nd" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /^Create (variable|and use)$/ }));
    expect(within(dialog).getByRole("alert").textContent).toMatch(/starts with a letter/);
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "$codes" } });
    choose(within(dialog).getByLabelText("Type"), "List");
    fireEvent.click(within(dialog).getByRole("button", { name: "Item" }));
    fireEvent.change(within(dialog).getByLabelText("Item 1"), { target: { value: "A1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Item" }));
    fireEvent.change(within(dialog).getByLabelText("Item 2"), { target: { value: "42" } });
    fireEvent.click(within(dialog).getByLabelText(/Use as input/));
    fireEvent.click(within(dialog).getByLabelText(/Use as output/));
    fireEvent.click(within(dialog).getByRole("button", { name: /^Create (variable|and use)$/ }));
    const group = await screen.findByRole("region", { name: "Inputs and outputs" });
    expect(within(group).getByText("$codes$")).toBeTruthy();
    expect(within(group).getByText(/= A1, 42/)).toBeTruthy();
    // the System and Shared Global values from the platform are listed too
    expect(screen.getByText("$sys.today$")).toBeTruthy();
    expect(screen.getByText("$global.company$")).toBeTruthy();
    const saved = await saveAndGet(created);
    expect(saved.variables.find((v: any) => v.name === "codes")).toEqual({ name: "codes", type: "List", direction: "in_out", default: ["A1", 42] });
    // a variable in use asks before it is deleted; renaming it changes every use
    fireEvent.click(screen.getByRole("button", { name: /^\$workbook/ }));
    dialog = await screen.findByRole("dialog", { name: "Variable $workbook" });
    expect(within(dialog).getByText(/updates its 1 use/)).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "book" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Save changes" }));
    const renamed = await saveAndGet(created);
    expect(renamed.steps[0].args.path).toBe("$book$");
  });

  it("puts a variable into a field with {x}, offering the field's type first, and makes a new one from there", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Write to log"));
    fireEvent.click(await screen.findByRole("button", { name: "Insert a value" }));
    const picker = screen.getByRole("dialog", { name: "Insert a value" });
    expect(within(picker).getByText("$workbook$")).toBeTruthy();
    expect(within(picker).getByText("$sys.today$")).toBeTruthy();
    fireEvent.click(within(picker).getByText("$workbook$"));
    let saved = await saveAndGet(created);
    expect(saved.steps[1].children[0].args.message).toMatch(/\$workbook/);
    // + New variable from the picker makes it and puts it in the field, as one change
    fireEvent.click(screen.getByRole("button", { name: "Insert a value" }));
    fireEvent.click(within(screen.getByRole("dialog", { name: "Insert a value" })).getByRole("button", { name: /New variable/ }));
    const dialog = await screen.findByRole("dialog", { name: "New variable" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "note" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /^Create (variable|and use)$/ }));
    saved = await saveAndGet(created);
    expect(saved.variables.map((v: any) => v.name)).toContain("note");
    expect(saved.steps[1].children[0].args.message).toMatch(/\$note/);
  });

  it("opens a step's Properties on a click and folds Details on a second click of the same step", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    const toggle = () => screen.getByRole("button", { name: /^(Show|Hide) details$/ });
    fireEvent.click(toggle());                                   // start with Details folded away
    expect(toggle().getAttribute("aria-expanded")).toBe("false");
    fireEvent.click(stepButton(steps, "Open workbook"));         // a new step: chosen, and its Properties open
    expect(toggle().getAttribute("aria-expanded")).toBe("true");
    expect(screen.getByRole("tab", { name: "Properties" }).getAttribute("aria-selected")).toBe("true");
    fireEvent.click(stepButton(steps, "Open workbook"));         // the same step again: Details folds
    expect(toggle().getAttribute("aria-expanded")).toBe("false");
    fireEvent.click(stepButton(steps, "Open workbook"));         // and opens again
    expect(toggle().getAttribute("aria-expanded")).toBe("true");
    fireEvent.click(stepButton(steps, "Write to log"));          // another step: Details stays open on its Properties
    expect(toggle().getAttribute("aria-expanded")).toBe("true");
  });

  it("keeps a command's Docs and Video in Details only, not on the step or in its menu (14 Nov defects r3)", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    const row = stepButton(steps, "Open workbook").closest("li")!;
    expect(within(row).queryByRole("link", { name: /^Docs for / })).toBeNull();
    expect(screen.getByRole("link", { name: /^Docs for Open workbook/ }).getAttribute("href")).toMatch(/\/go\?k=command%3Aooa\.excel\.open&/);   // in Details, through the link service (G1)
    fireEvent.contextMenu(stepButton(steps, "Open workbook"));
    const menu = await screen.findByRole("menu");
    expect(within(menu).queryByRole("menuitem", { name: /^Docs for this command/ })).toBeNull();
    expect(within(menu).getByRole("menuitem", { name: /^Shared clipboard/ })).toBeTruthy();
  });

  it("sets a breakpoint from the line number, offers Run from here on the chosen step, and adds a step after one", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    const row = () => stepButton(steps, "Open workbook").closest("li")!;
    fireEvent.click(row().querySelector(".st-step-n")!);                       // the number: a breakpoint, nothing else
    expect(row().querySelector(".st-bp")).toBeTruthy();
    fireEvent.click(row().querySelector(".st-step-n")!);
    expect(row().querySelector(".st-bp")).toBeNull();
    fireEvent.click(stepButton(steps, "Open workbook"));
    expect(within(row()).getByRole("button", { name: /Run from here/ })).toBeTruthy();
    const search = screen.getByLabelText("Search actions");
    fireEvent.click(within(row()).getByRole("button", { name: /^Add a step after line/ }));
    await waitFor(() => expect(document.activeElement).toBe(search));
  });

  it("keeps a Number result only in Number variables, or in a new one named after the result", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    addFromLibrary(/^Excel/, "Count rows");
    const keep = await screen.findByLabelText("Keep Row count in");
    expect([...keep.querySelectorAll("option")].map((o) => o.textContent)).toEqual(["(do not keep)", "+ New Number variable"]);   // $workbook is a File
    fireEvent.change(keep, { target: { value: "\u0000new" } });
    const dialog = await screen.findByRole("dialog", { name: "New variable" });
    expect((within(dialog).getByLabelText("Name") as HTMLInputElement).value).toBe("count");
    expect(valueOf(within(dialog).getByLabelText("Type"))).toBe("Number");
    fireEvent.click(within(dialog).getByRole("button", { name: /^Create (variable|and use)$/ }));
    const saved = await saveAndGet(created);
    expect(saved.steps[1]).toMatchObject({ action: "ooa.excel/count_rows", out: { count: "count" } });
    expect(saved.variables).toContainEqual({ name: "count", type: "Number" });
  });

  it("types text from a Credential variable, a variable, plain text or a calculation", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    addFromLibrary(/^Browser/, "Type text");
    const from = await screen.findByRole("radiogroup", { name: "Text comes from" });
    expect(within(from).getAllByRole("radio").map((r) => r.textContent)).toEqual(["Credential", "Variable", "Text", "Calculation"]);
    expect(within(from).getByRole("radio", { name: "Text" }).getAttribute("aria-checked")).toBe("true");
    fireEvent.click(within(from).getByRole("radio", { name: "Credential" }));
    expect([...screen.getByLabelText("Credential variable").querySelectorAll("option")].map((o) => o.textContent)).toEqual(["Choose a credential variable…"]);
    fireEvent.click(screen.getByRole("button", { name: "New" }));
    const dialog = await screen.findByRole("dialog", { name: "New variable" });
    expect(valueOf(within(dialog).getByLabelText("Type"))).toBe("Credential");
    fireEvent.click(within(dialog).getByRole("button", { name: /^Create (variable|and use)$/ }));
    const saved = await saveAndGet(created);
    expect(saved.steps[1]).toMatchObject({ action: "ooa.browser/type_text", args: { text: "$password$" } });
    expect(saved.variables).toContainEqual({ name: "password", type: "Credential", direction: "input", description: "From the vault: map it to a credential when running." });
  });

  it("runs another agent: lists its inputs, keeps numbers as numbers, and saves an output in a new variable", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    addFromLibrary(/^Core/, "Run agent");
    await chooseAgent("Look up order");
    fireEvent.click(await screen.findByLabelText("Give a value for order_id"));   // ticked first
    const input = await screen.findByLabelText("Input order_id");
    fireEvent.change(input, { target: { value: "1001" } });
    fireEvent.blur(input);
    fireEvent.change(screen.getByLabelText("Variable for status"), { target: { value: "\u0000new" } });
    fireEvent.click(within(await screen.findByRole("dialog", { name: "New variable" })).getByRole("button", { name: /^Create (variable|and use)$/ }));
    const saved = await saveAndGet(created);
    expect(saved.steps[1]).toMatchObject({ action: "core/run_bot", args: { automation: "lookup_order", inputs: { order_id: 1001 }, output_map: { status: "status" } } });
  });

  const openIntake = async () => {
    fireEvent.change(await screen.findByLabelText("Search items"), { target: { value: "intake" } });
    fireEvent.click(await screen.findByRole("button", { name: "Invoice intake" }));
    return screen.findByRole("region", { name: "Agent steps" });
  };
  /** Run agent's Choose…: Find an agent, Search, the row, Choose. */
  const chooseAgent = async (name: string) => {
    fireEvent.click(await screen.findByRole("button", { name: "Choose…" }));
    const finder = await screen.findByRole("dialog", { name: "Find an agent" });
    fireEvent.click(within(finder).getByRole("radio", { name: "Search all folders" }));
    fireEvent.change(within(finder).getByLabelText("Search all folders"), { target: { value: name } });
    fireEvent.click(within(finder).getByRole("button", { name }));
    fireEvent.click(within(finder).getByRole("button", { name: "Choose" }));
  };
  const stepButton = (steps: HTMLElement, name: string) => within(steps).getAllByRole("button").find((b) => b.classList.contains("st-step") && b.textContent?.includes(name))!;
  const stepNames = (steps: HTMLElement) => within(steps).getAllByRole("button").filter((b) => b.classList.contains("st-step")).map((b) => b.querySelector("strong")!.textContent);
  /** A drag between elements, with the data the drag carries. */
  const drag = (from: HTMLElement, to: HTMLElement) => {
    const store: Record<string, string> = {};
    const dataTransfer = { setData: (k: string, v: string) => { store[k] = v; }, getData: (k: string) => store[k] ?? "", effectAllowed: "" };
    fireEvent.dragStart(from, { dataTransfer });
    fireEvent.dragOver(to, { dataTransfer });
    fireEvent.drop(to, { dataTransfer });
  };

  it("drags a step to a new place and an action from the library into a loop", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    drag(stepButton(steps, "Open workbook"), stepButton(steps, "Write to log"));   // after it (the drop lands in its lower part)
    expect(stepNames(steps)).toEqual(["Loop", "Write to log", "Open workbook"]);
    fireEvent.click(screen.getByRole("button", { name: /^Excel/ }));
    drag(screen.getByRole("button", { name: "Close workbook" }), within(steps).getByText("END"));
    expect(stepNames(steps)).toEqual(["Loop", "Write to log", "Open workbook", "Close workbook"]);
  });

  it("adds On error after END: its steps are numbered on, it has its own settings, and it is saved as the agent's onError", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.keyDown(steps, { key: "Escape" });
    fireEvent.click(await screen.findByRole("button", { name: "Add error steps (On error)" }));
    expect(within(steps).getByText("ON ERROR")).toBeTruthy();
    expect(screen.getByText(/Runs once when an error no Try block catches/)).toBeTruthy();
    // ON ERROR is selected, so an action clicked in the library goes into it, numbered on from the agent's last line
    addFromLibrary(/^Core/, "Write to log");
    const lines = () => within(steps).getAllByRole("button").filter((b) => b.classList.contains("st-step")).map((b) => b.querySelector(".st-step-n")?.textContent + " " + b.querySelector("strong")?.textContent);
    expect(lines()).toEqual(["1 Open workbook", "2 Loop", "3 Write to log", "4 Write to log"]);
    fireEvent.click(within(steps).getByText("ON ERROR"));
    fireEvent.click(screen.getByRole("radio", { name: "Succeed with a warning" }));
    expect(within(steps).getByText("1 step, then the run succeeds")).toBeTruthy();
    const saved = await saveAndGet(created);
    expect(saved.steps).toHaveLength(2);
    expect(saved.onError).toMatchObject({ then: "succeed", steps: [{ action: "core/log" }] });
    // removing it takes its steps with it
    fireEvent.click(screen.getByRole("button", { name: "Remove On error and its 1 step" }));
    expect(within(steps).queryByText("ON ERROR")).toBeNull();
    expect(lines()).toEqual(["1 Open workbook", "2 Loop", "3 Write to log"]);
  });

  it("adds a subflow, edits its steps apart from the main steps and saves both (G27)", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    expect(within(steps).queryByRole("radiogroup", { name: "Steps shown" })).toBeNull();   // no subflows: no list switcher
    fireEvent.keyDown(within(steps).getByRole("button", { name: "More" }), { key: "Enter" });
    fireEvent.click(await screen.findByRole("menuitem", { name: /Add a subflow/ }));
    const dialog = await screen.findByRole("dialog", { name: "Add a subflow" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Close up" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Add" }));
    const lists = await within(steps).findByRole("radiogroup", { name: "Steps shown" });
    await waitFor(() => expect(within(lists).getByRole("radio", { name: "Close up" }).getAttribute("aria-checked")).toBe("true"));
    expect(stepNames(steps)).toEqual([]);
    fireEvent.click(screen.getByRole("button", { name: /^Excel/ }));
    fireEvent.click(screen.getByRole("button", { name: "Close workbook" }));
    expect(stepNames(steps)).toEqual(["Close workbook"]);
    fireEvent.click(within(lists).getByRole("radio", { name: "Main" }));
    expect(stepNames(steps)).toEqual(["Open workbook", "Loop", "Write to log"]);
    const saved = await saveAndGet(created);
    expect(saved.steps.map((s: any) => s.id)).toEqual(["open", "loop"]);
    expect(saved.subflows).toMatchObject([{ name: "Close up", steps: [{ action: "ooa.excel/close" }] }]);
  });

  it("keeps On error with the main steps: hidden while a subflow is shown, back and saved with Main", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.keyDown(steps, { key: "Escape" });
    fireEvent.click(await screen.findByRole("button", { name: "Add error steps (On error)" }));
    addFromLibrary(/^Core/, "Write to log");
    expect(within(steps).getByText("ON ERROR")).toBeTruthy();
    fireEvent.keyDown(within(steps).getByRole("button", { name: "More" }), { key: "Enter" });
    fireEvent.click(await screen.findByRole("menuitem", { name: /Add a subflow/ }));
    const dialog = await screen.findByRole("dialog", { name: "Add a subflow" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Tidy" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Add" }));
    const lists = await within(steps).findByRole("radiogroup", { name: "Steps shown" });
    await waitFor(() => expect(within(lists).getByRole("radio", { name: "Tidy" }).getAttribute("aria-checked")).toBe("true"));
    expect(within(steps).queryByText("ON ERROR")).toBeNull();
    fireEvent.click(within(lists).getByRole("radio", { name: "Main" }));
    expect(within(steps).getByText("ON ERROR")).toBeTruthy();
    const saved = await saveAndGet(created);
    expect(saved.onError).toMatchObject({ steps: [{ action: "core/log" }] });
    expect(saved.subflows).toMatchObject([{ name: "Tidy", steps: [] }]);
    expect(saved).not.toHaveProperty("mainOnError");
    expect(saved).not.toHaveProperty("subflowView");
  });

  it("selects several steps with Ctrl and Shift, then switches them off and deletes them together", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    // the toolbar shows the step actions only while steps are selected (no greyed-out buttons), Undo and Redo always
    const bar = within(steps).getByRole("toolbar", { name: "Edit steps" });
    fireEvent.click(within(steps).getByText("START"));   // no step selected
    expect(within(bar).queryByRole("button", { name: "Cut" })).toBeNull();
    expect(within(bar).queryByRole("button", { name: "Paste" })).toBeNull();
    expect(within(bar).getByRole("button", { name: "Undo" })).toBeTruthy();
    fireEvent.click(stepButton(steps, "Open workbook"));
    expect(within(bar).getByRole("button", { name: "Cut" }).getAttribute("title")).toBe("Cut (Ctrl+X)");
    fireEvent.click(stepButton(steps, "Write to log"), { shiftKey: true });
    expect(within(steps).getByText(/^3 selected of 3 steps/)).toBeTruthy();
    expect(screen.getByText(/3 steps selected/)).toBeTruthy();
    fireEvent.click(stepButton(steps, "Loop"), { ctrlKey: true });   // Ctrl+click takes one out again
    expect(within(steps).getByText(/^2 selected of 3 steps/)).toBeTruthy();
    fireEvent.click(within(steps).getByRole("button", { name: "Disable" }));
    expect(within(steps).getAllByText("Disabled")).toHaveLength(2);
    // a disabled step: Run from here starts at the next enabled step, and Run this step only is greyed out (item 25)
    fireEvent.click(stepButton(steps, "Write to log"));
    fireEvent.contextMenu(stepButton(steps, "Write to log"));
    const runMenu = await screen.findByRole("menu");
    expect(within(runMenu).getByRole("menuitem", { name: /^Run from here, This step is disabled, so the run starts at the next enabled step/ })).toBeTruthy();
    expect(within(runMenu).getByRole("menuitem", { name: /^Run this step only/ }).getAttribute("aria-disabled")).toBe("true");
    fireEvent.keyDown(runMenu, { key: "Escape" });
    fireEvent.click(stepButton(steps, "Open workbook"));
    fireEvent.click(stepButton(steps, "Write to log"), { ctrlKey: true });
    fireEvent.click(within(steps).getByRole("button", { name: "Delete" }));
    expect(stepNames(steps)).toEqual(["Loop"]);
  });

  it("builds an If condition from checks in plain words, and hides inputs that do not apply", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    // the loop's condition applies only to "while" loops, so it is hidden for this list loop
    fireEvent.click(stepButton(steps, "Loop"));
    expect(screen.queryByRole("group", { name: "Check 1" })).toBeNull();

    fireEvent.click(stepButton(steps, "Write to log"));
    fireEvent.click(screen.getByRole("button", { name: /^Core/ }));
    fireEvent.click(screen.getByRole("button", { name: "If" }));
    const check1 = await screen.findByRole("group", { name: "Check 1" });
    fireEvent.change(within(check1).getByLabelText("Value"), { target: { value: "$total" } });
    fireEvent.blur(within(check1).getByLabelText("Value"));
    choose(within(check1).getByLabelText("Comparison"), "gt");
    fireEvent.change(within(screen.getByRole("group", { name: "Check 1" })).getByLabelText("Compared with"), { target: { value: "1000" } });
    fireEvent.blur(within(screen.getByRole("group", { name: "Check 1" })).getByLabelText("Compared with"));
    expect(screen.getByText("Reads: $total is greater than 1000")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "Add a check" }));
    const check2 = screen.getByRole("group", { name: "Check 2" });
    fireEvent.change(within(check2).getByLabelText("Value"), { target: { value: "$vendor" } });
    fireEvent.blur(within(check2).getByLabelText("Value"));
    choose(within(check2).getByLabelText("Comparison"), "empty");
    expect(within(screen.getByRole("group", { name: "Check 2" })).queryByLabelText("Compared with")).toBeNull();
    fireEvent.change(screen.getByLabelText("Combine checks"), { target: { value: "any" } });
    expect(screen.getByText("Reads: $total is greater than 1000 or $vendor is empty")).toBeTruthy();

    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); });
    const saved = (created.filter((c: any) => c.saved).pop() as any).saved;
    const all = (list: any[]): any[] => list.flatMap((x) => [x, ...all(x.children ?? [])]);
    const iff = all(saved.steps).find((x: any) => x.action === "core/if");
    expect(saved.steps[1].children.map((x: any) => x.action)).toEqual(["core/log", "core/if"]);   // inside the loop, after the log
    expect(iff.args.condition).toEqual({ any: [{ op: "gt", left: "$total$", right: 1000 }, { op: "empty", left: "$vendor$" }] });
    expect(iff.children).toEqual([]);
    expect(iff.else).toEqual([]);
  });;

  it("saves what is typed in a field even when Ctrl+S is pressed without leaving it", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    const path = screen.getByLabelText("path") as HTMLInputElement;
    act(() => path.focus());
    fireEvent.change(path, { target: { value: "D:/typed.xlsx" } });
    await act(async () => { fireEvent.keyDown(path, { key: "s", ctrlKey: true }); await new Promise((r) => setTimeout(r, 20)); });
    const saved = (created.filter((c: any) => c.saved).pop() as any).saved;
    expect(saved.steps[0].args.path).toBe("D:/typed.xlsx");
  });

  it("runs the agent with its inputs and shows the output and outputs", async () => {
    const { api, runs } = fakeServer();
    render(<App api={api} />);
    await openIntake();
    fireEvent.click(screen.getAllByRole("button", { name: "Run" }).find((b) => !b.closest("nav"))!);   // the editor's Run, not the menu's Run section
    const dialog = await screen.findByRole("dialog", { name: "Run Invoice intake" });
    fireEvent.change(within(dialog).getByLabelText(/^workbook/), { target: { value: "C:/in.xlsx" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Run" })); });
    expect(runs[0].inputs).toEqual({ workbook: "C:/in.xlsx" });
    expect(runs[0].flow.steps.map((x: any) => x.id)).toEqual(["open", "loop"]);   // the flow as it is in the editor
    expect(await screen.findByText("Run finished", {}, { timeout: 3000 })).toBeTruthy();
    expect(screen.getByText(/Line 1 Open workbook · done in 4 ms/)).toBeTruthy();
    expect(screen.getByText("Finished")).toBeTruthy();
    expect(screen.getByText("$total$").closest("tr")!.textContent).toContain("1250");
  });

  it("debugs: stops at a breakpoint, shows the values there, and continues", async () => {
    const { api, runs } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Loop"));
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "F9" });
    expect(stepButton(steps, "Loop").querySelector(".st-bp")).toBeTruthy();
    fireEvent.keyDown(window, { key: "F5" });   // F5 debugs, as the Debug button
    const dialog = await screen.findByRole("dialog", { name: "Debug Invoice intake" });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Debug" })); });
    expect(runs[0]).toMatchObject({ debug: true, breakpoints: ["loop"], stopAtStart: false });
    expect(await screen.findByText("Stopped at a step", {}, { timeout: 3000 })).toBeTruthy();
    expect(stepButton(steps, "Loop").classList.contains("is-running")).toBe(true);
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Debug values" }));
    expect((await screen.findByText("$workbook$")).closest("tr")!.textContent).toContain("C:/in.xlsx");
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Run output" }));
    expect(screen.getByRole("button", { name: "Continue" }).title).toContain("F5");
    await act(async () => { fireEvent.keyDown(window, { key: "F5" }); });   // F5 continues while the run waits at a step
    expect(runs[1]).toEqual({ command: "continue" });
    expect(await screen.findByText("Run finished", {}, { timeout: 3000 })).toBeTruthy();
  });

  it("keeps breakpoints and their options in the agent's ui block, and sends them to a debug run (Phase 2.5)", async () => {
    const { api, runs, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Loop"));
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "F9" });
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Breakpoints" }));
    const cond = await screen.findByLabelText(/^Condition of Line \d+/);
    fireEvent.change(cond, { target: { value: "$count > 1" } });
    fireEvent.blur(cond);
    expect(stepButton(steps, "Loop").querySelector(".st-bp.is-condition")).toBeTruthy();
    await act(async () => { fireEvent.keyDown(window, { key: "s", ctrlKey: true }); await new Promise((r) => setTimeout(r, 20)); });
    const saved = (created.filter((c: any) => c.saved).pop() as any).saved;
    expect(saved.ui.breakpoints).toEqual([{ step: "loop", condition: "$count > 1" }]);
    fireEvent.keyDown(window, { key: "F5" });
    const dialog = await screen.findByRole("dialog", { name: "Debug Invoice intake" });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Debug" })); });
    expect(runs[0]).toMatchObject({ debug: true, breakpoints: [{ step: "loop", condition: "$count > 1" }], stopAtStart: false });
  });

  it("sends the remembered debug settings with a debug run only (Phase 2.7)", async () => {
    localStorage.setItem("ooa.studio.debug.settings", JSON.stringify({ slowStepMs: 500, highlight: true, breakOnFailure: true }));
    const { api, runs } = fakeServer();
    render(<App api={api} />);
    await openIntake();
    expect(screen.getByRole("button", { name: "Debug settings: slow step 0.5 s, highlight UI targets, break when a step fails" })).toBeTruthy();
    fireEvent.keyDown(window, { key: "F5" });
    const dialog = await screen.findByRole("dialog", { name: "Debug Invoice intake" });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Debug" })); });
    expect(runs[0]).toMatchObject({ debug: true, step_delay_ms: 500, highlight_targets: true, break_on_failure: true });
  });

  it("debugging into an agent it runs opens that agent in its own tab, at its line (item 12)", async () => {
    const { api, routes } = fakeServer();
    let polls = 0;
    routes["GET runs/run_0123456789abcdef"] = () => {
      polls++;
      if (polls < 4) return { run_id: "x", state: "debugging", elapsed_ms: 10, events: [],
        debug: { stepId: "loop", action: "core/loop", reason: "step", automation: "lookup_order", depth: 1, variables: {} } };
      return { run_id: "x", state: "success", elapsed_ms: 20, events: [], result: { status: "success", outputs: {}, error: null } };
    };
    render(<App api={api} />);
    await openIntake();
    fireEvent.keyDown(window, { key: "F5" });
    const dialog = await screen.findByRole("dialog", { name: "Debug Invoice intake" });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Debug" })); });
    // the agent it runs opened in a new tab and came forward
    await waitFor(() => expect(within(screen.getByRole("tablist", { name: "Open items" })).getAllByRole("tab")).toHaveLength(2), { timeout: 4000 });
    const tabs = within(screen.getByRole("tablist", { name: "Open items" })).getAllByRole("tab");
    expect(tabs[1].getAttribute("aria-selected")).toBe("true");
    expect(await screen.findByText("Stopped at a step", {}, { timeout: 3000 })).toBeTruthy();
  });

  it("has the editor keys: fold with [ and ], every breakpoint off with Shift+F9, find with Ctrl+Shift+F, Enter to the settings", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Loop"));
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "[" });
    expect(await screen.findByRole("button", { name: /^Unfold line/ })).toBeTruthy();
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "]" });
    expect(await screen.findByRole("button", { name: /^Fold line/ })).toBeTruthy();
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "F9" });
    expect(stepButton(steps, "Loop").querySelector(".st-bp")).toBeTruthy();
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "F9", shiftKey: true });
    expect(stepButton(steps, "Loop").querySelector(".st-bp")).toBeNull();
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "F", ctrlKey: true, shiftKey: true });
    const box = await screen.findByLabelText("Find in this agent");
    fireEvent.change(box, { target: { value: "open workbook" } });
    expect(stepButton(steps, "Open workbook").getAttribute("aria-pressed") === "true" || stepButton(steps, "Open workbook").className.includes("is-selected")).toBe(true);
    expect(screen.getByText("1 step")).toBeTruthy();
    fireEvent.keyDown(box, { key: "Escape" });
    expect(screen.queryByLabelText("Find in this agent")).toBeNull();
    fireEvent.keyDown(stepButton(steps, "Open workbook"), { key: "Enter" });
    await waitFor(() => expect(screen.getByRole("complementary", { name: /Properties, variables and triggers/ }).contains(document.activeElement)).toBe(true));
  });

  it("finds and runs any command from the command palette (Ctrl+Shift+P, Phase 1.1)", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Loop"));
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "P", ctrlKey: true, shiftKey: true });
    const dialog = await screen.findByRole("dialog", { name: "Commands" });
    const box = within(dialog).getByRole("combobox", { name: "Find a command" });
    const labels = () => within(dialog).getAllByRole("option").map((o) => o.querySelector(".ui-palette-label")!.textContent);
    // the step menu, the More menu, the shortcuts and the menu's pages, each once
    expect(labels()).toEqual(expect.arrayContaining(["Cut", "Find in this agent", "Save the open item", "Agent activity", "Show these keyboard shortcuts"]));
    expect(labels().filter((l) => l === "Move up")).toHaveLength(1);
    expect(labels().filter((l) => l === "Cut")).toHaveLength(1);
    fireEvent.change(box, { target: { value: "find in" } });
    fireEvent.keyDown(box, { key: "Enter" });
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Commands" })).toBeNull());
    expect(await screen.findByLabelText("Find in this agent")).toBeTruthy();
    // a shortcut runs by its key, on the selected step: Fold every block
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "P", ctrlKey: true, shiftKey: true });
    fireEvent.change(await screen.findByRole("combobox", { name: "Find a command" }), { target: { value: "fold all" } });
    fireEvent.keyDown(screen.getByRole("combobox", { name: "Find a command" }), { key: "Enter" });
    expect(await screen.findByRole("button", { name: /^Unfold line/ })).toBeTruthy();
    // Phase 2.13: the Details panel's tabs are commands too
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "P", ctrlKey: true, shiftKey: true });
    fireEvent.change(await screen.findByRole("combobox", { name: "Find a command" }), { target: { value: "variab" } });
    expect(within(screen.getByRole("dialog", { name: "Commands" })).getAllByRole("option")[0].textContent).toContain("Open the Variables tab");
    fireEvent.keyDown(screen.getByRole("combobox", { name: "Find a command" }), { key: "Enter" });
    await waitFor(() => expect(screen.getByRole("tab", { name: "Variables" }).getAttribute("aria-selected")).toBe("true"));
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "P", ctrlKey: true, shiftKey: true });
    const labels2 = within(await screen.findByRole("dialog", { name: "Commands" })).getAllByRole("option").map((o) => o.querySelector(".ui-palette-label")!.textContent);
    expect(labels2).toEqual(expect.arrayContaining(["Open Properties", "Open Triggers", "Open Dependencies"]));
  });

  it("lists the triggers beside the actions: a workspace trigger opens Details, One CommandCenter's its Create trigger", async () => {
    render(<App api={fakeServer().api} />);
    await openIntake();
    fireEvent.click(screen.getByRole("button", { name: /^Triggers/ }));
    fireEvent.click(screen.getByRole("button", { name: "When a file arrives in a folder" }));
    await waitFor(() => expect(screen.getByRole("tab", { name: "Triggers" }).getAttribute("aria-selected")).toBe("true"));
    const opened: string[] = [];
    window.open = ((u: string) => { opened.push(u); return null; }) as typeof window.open;
    fireEvent.click(screen.getByRole("button", { name: "New email (IMAP mailbox)" }));
    expect(opened[0]).toMatch(/^\/next\/#\/triggers\?new=email&bot=/);
  });

  it("adds a schedule trigger for this agent only", async () => {
    const { api, triggers } = fakeServer();
    render(<App api={api} />);
    await openIntake();
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Triggers" }));
    expect(await screen.findByText("No triggers yet.")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Every (minutes)"), { target: { value: "15" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Add trigger" })); });
    expect(triggers()).toHaveLength(1);
    expect(triggers()[0]).toMatchObject({ bot: "Finance/Invoices/Invoice intake.flow.json", type: "schedule", every_minutes: 15 });
    expect(screen.getByText("Every 15 minutes")).toBeTruthy();
    // a trigger's actions are in its menu; Delete asks first (it is saved at once, with no undo)
    fireEvent.keyDown(screen.getByRole("button", { name: "Actions for trigger: Every 15 minutes" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    expect(screen.getByRole("alert").textContent).toContain("Delete the trigger “Every 15 minutes”?");
    expect(triggers()).toHaveLength(1);
    await act(async () => { fireEvent.click(within(screen.getByRole("alert")).getByRole("button", { name: "Delete" })); });
    expect(triggers()).toHaveLength(0);
  });

  it("asks in the panel before deleting a variable that steps use, and deletes an unused one at once", async () => {
    render(<App api={fakeServer().api} />);
    await openIntake();
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Variables" }));
    fireEvent.keyDown(await screen.findByRole("button", { name: "Actions for $workbook" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    const ask = screen.getByRole("alert");
    expect(ask.textContent).toContain("$workbook is used 1 time in this agent. Delete it anyway?");
    fireEvent.click(within(ask).getByRole("button", { name: "Cancel" }));
    expect(screen.getByRole("button", { name: "Actions for $workbook" })).toBeTruthy();
    fireEvent.keyDown(screen.getByRole("button", { name: "Actions for $workbook" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    fireEvent.click(within(screen.getByRole("alert")).getByRole("button", { name: "Delete" }));
    expect(screen.queryByRole("button", { name: "Actions for $workbook" })).toBeNull();
  });

  const openItem = async (name: string) => {
    fireEvent.change(await screen.findByLabelText("Search items"), { target: { value: name } });
    fireEvent.click(await screen.findByRole("button", { name }));
  };

  it("edits a form: add a drop-down, rename it, give it options, save the form file", async () => {
    const { api, savedItems } = fakeServer();
    render(<App api={api} />);
    await openItem("Invoice check");
    const fields = await screen.findByRole("region", { name: "Form fields" });
    expect(within(fields).getByText("Invoice number")).toBeTruthy();
    expect(screen.queryByRole("complementary", { name: "Actions" })).toBeNull();   // the action library is for agents only
    expect(within(fields).queryByRole("button", { name: "Move up" })).toBeNull();   // move and delete show once a field is selected
    choose(screen.getByLabelText("Add a field"), "dropdown");
    fireEvent.click(within(fields).getByRole("button", { name: "Add" }));
    expect(within(fields).getByRole("button", { name: "Move up" })).toBeTruthy();
    expect((within(fields).getByRole("button", { name: "Move down" }) as HTMLButtonElement).disabled).toBe(true);   // the new one is last
    const label = screen.getByLabelText("Label") as HTMLInputElement;
    fireEvent.change(label, { target: { value: "Currency" } });
    fireEvent.blur(label);
    const options = screen.getByLabelText("Options, one per line");
    fireEvent.change(options, { target: { value: "EUR\nUSD\n" } });
    fireEvent.blur(options);
    expect(screen.getByText("Unsaved")).toBeTruthy();
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); });
    const form = JSON.parse(savedItems["Finance/Invoices/Invoice check.form.json"]);
    expect(form.fields[1]).toEqual({ id: "dropdown_field", type: "dropdown", label: "Currency", options: ["EUR", "USD"] });
    expect(form.submitLabel).toBe("Submit");
  });

  it("edits a workflow: an agent task chosen from the workspace's agents", async () => {
    const { api, savedItems } = fakeServer();
    render(<App api={api} />);
    await openItem("Approve");
    // the orchestration module's editor (design A, 26 Nov 2026): add from the step list, choose the agent in the settings
    fireEvent.doubleClick(within(await screen.findByRole("complementary", { name: "Steps to add" })).getByRole("button", { name: "Agent task" }));
    fireEvent.change(within(screen.getByRole("complementary", { name: "Settings" })).getByLabelText("Agent"), { target: { value: "Finance/Invoices/Invoice intake.flow.json" } });
    expect(within(screen.getByRole("group", { name: "Workflow diagram" })).getByText(/Agent task · Invoice intake/)).toBeTruthy();
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); });
    expect(JSON.parse(savedItems["Finance/Invoices/Approve.process.json"]).stages).toEqual([
      { id: "bot", type: "bot", name: "Agent task 1", bot: "Finance/Invoices/Invoice intake.flow.json" }]);
  });

  it("edits a script as text with undo, and opens a broken JSON file as text with a warning", async () => {
    const { api, savedItems } = fakeServer();
    render(<App api={api} />);
    await openItem("clean.py");
    const code = await screen.findByLabelText("Python script") as HTMLTextAreaElement;
    fireEvent.change(code, { target: { value: "print('changed')\n" } });
    fireEvent.blur(code);
    fireEvent.click(screen.getByRole("button", { name: "Undo" }));
    expect((screen.getByLabelText("Python script") as HTMLTextAreaElement).value).toBe("print('hello')\n");
    fireEvent.click(screen.getByRole("button", { name: "Redo" }));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); });
    expect(savedItems["Finance/Invoices/clean.py"]).toBe("print('changed')\n");

    await openItem("Broken");
    expect((await screen.findByRole("alert")).textContent).toMatch(/not valid JSON/);
    expect((screen.getByLabelText("Text") as HTMLTextAreaElement).value).toBe("{ not json");
  });

  it("opens a newly created form in its editor", async () => {
    const { api } = fakeServer();
    render(<App api={api} />);
    const create = await screen.findByRole("button", { name: "Create" });
    await act(async () => { create.focus(); fireEvent.keyDown(create, { key: "ArrowDown" }); });
    fireEvent.click(await screen.findByRole("menuitem", { name: /^Form,/ }));
    const dialog = await screen.findByRole("dialog", { name: "New form" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Invoice check" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Create and edit" })); });
    expect(await screen.findByRole("region", { name: "Form fields" })).toBeTruthy();
  });

  const openMenu = async (name: string) => { fireEvent.keyDown(await screen.findByRole("button", { name }), { key: "Enter" }); return screen.findByRole("menu"); };
  const goToFolder = async (...names: string[]) => {
    const tree = await screen.findByRole("tree", { name: "Folders" });
    for (const n of names) { fireEvent.click(await within(tree).findByText(n)); fireEvent.keyDown(within(tree).getByText(n), { key: "ArrowRight" }); }
    return tree;
  };
  // the name cell: the first one, or the second after a tick box
  const row = (name: string) => screen.getAllByRole("row").find((r) => r.querySelector("td:not(.st-tick)")?.textContent?.startsWith(name))!;

  it("deletes an item and a folder to the trash after asking", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    fireEvent.change(await screen.findByLabelText("Search items"), { target: { value: "clean" } });
    fireEvent.click(within(await openMenu("Actions for clean.py")).getByRole("menuitem", { name: "Delete" }));
    const ask = await screen.findByRole("dialog", { name: "Delete clean.py?" });
    expect(ask.textContent).toMatch(/workspace's .trash folder/);
    fireEvent.click(within(ask).getByRole("button", { name: "Cancel" }));
    expect(created.some((c: any) => c.deleted)).toBe(false);
    fireEvent.contextMenu(row("clean.py"));
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete" }));
    await act(async () => { fireEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Move to trash" })); });
    expect(created).toContainEqual({ deleted: "Finance/Invoices/clean.py" });
    expect(screen.getByText("Moved clean.py to the workspace trash.")).toBeTruthy();

    // a folder: from the folder menu (⋮ next to Folders, or a right-click on the folder)
    fireEvent.change(screen.getByLabelText("Search items"), { target: { value: "" } });
    fireEvent.click(await within(await screen.findByRole("tree", { name: "Folders" })).findByText("Finance"));
    fireEvent.click(within(await openMenu("Folder actions for Finance")).getByRole("menuitem", { name: "Delete" }));
    const ask2 = await screen.findByRole("dialog", { name: "Delete folder Finance?" });
    await act(async () => { fireEvent.click(within(ask2).getByRole("button", { name: "Move to trash" })); });
    expect(created).toContainEqual({ deleted: "Finance" });
  });

  it("uploads files into a folder, and shows an item in File Explorer", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    await goToFolder("Finance", "Invoices");
    fireEvent.contextMenu(await waitFor(() => row("clean.py")));
    const menu = await screen.findByRole("menu");
    expect(within(menu).getByRole("menuitem", { name: "Download" })).toBeTruthy();
    await act(async () => { fireEvent.click(within(menu).getByRole("menuitem", { name: "Show in File Explorer" })); });
    expect(created).toContainEqual({ revealed: "Finance/Invoices/clean.py" });
    fireEvent.click(within(await openMenu("Folder actions for Invoices")).getByRole("menuitem", { name: /^Upload files/ }));
    const input = screen.getByLabelText("Files to upload") as HTMLInputElement;
    await act(async () => { fireEvent.change(input, { target: { files: [new File(["hello"], "notes.txt", { type: "text/plain" })] } }); });
    expect(created).toContainEqual({ uploaded: "parent=Finance/Invoices&name=notes.txt" });
    expect(await screen.findByText("Uploaded 1 item to Finance/Invoices.")).toBeTruthy();
  });

  it("renames an open agent from its menu, keeping its type, and the open tab follows it", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    await goToFolder("Finance", "Invoices");
    fireEvent.click(await screen.findByRole("button", { name: "Invoice intake" }));   // opens it in a tab
    await screen.findByRole("region", { name: "Agent steps" });
    fireEvent.click(screen.getAllByRole("button", { name: "Expand menu" })[0]);   // the menu folds while an agent is open
    fireEvent.click(screen.getByRole("button", { name: "Agents" }));
    await goToFolder("Finance", "Invoices");
    fireEvent.contextMenu(await waitFor(() => row("Invoice intake")));
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^Rename/ }));
    const dialog = await screen.findByRole("dialog", { name: "Rename Invoice intake" });
    expect(within(dialog).getByText(/It stays an agent/)).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("New name"), { target: { value: "Intake 2026" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Rename" })); });
    expect(created).toContainEqual({ renamed: "Finance/Invoices/Invoice intake.flow.json", name: "Intake 2026" });
    expect(screen.getByText("Renamed to Intake 2026.flow.json.")).toBeTruthy();
    // the open tab now saves to the new file
    fireEvent.click(screen.getByRole("tab", { name: /Invoice intake/ }));
    fireEvent.click(await screen.findByRole("button", { name: "Save" }));
    await waitFor(() => expect(created.some((c: any) => c.putPath === "Finance/Invoices/Intake 2026.flow.json")).toBe(true));
  });

  it("selects several items, copies and pastes them into another folder, and duplicates one", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    await goToFolder("Finance", "Invoices");
    await waitFor(() => row("Invoice check"));
    expect(screen.queryByRole("toolbar", { name: "Selected items" })).toBeNull();   // no greyed-out buttons: the bar shows once something is ticked
    chooseIn("Type", "Forms");   // the Type filter
    expect(row("Approve")).toBeUndefined();
    fireEvent.click(screen.getByRole("button", { name: "Clear Type" }));
    fireEvent.click(row("Invoice check").querySelectorAll("td")[1]);
    fireEvent.click(row("Approve").querySelectorAll("td")[1], { ctrlKey: true });
    const bar = screen.getByRole("toolbar", { name: "Selected items" });
    expect(within(bar).getByText("2 selected")).toBeTruthy();
    fireEvent.click(within(bar).getByRole("button", { name: "Copy" }));
    fireEvent.click(within(screen.getByRole("tree", { name: "Folders" })).getByText("Finance"));
    await act(async () => { fireEvent.click(within(screen.getByRole("toolbar", { name: "Selected items" })).getByRole("button", { name: "Paste 2 items here" })); });
    expect(created).toContainEqual({ copied: "Finance/Invoices/Invoice check.form.json", to: "Finance" });
    expect(created).toContainEqual({ copied: "Finance/Invoices/Approve.process.json", to: "Finance" });
    expect(screen.getByText("Pasted 2 items into Finance.")).toBeTruthy();
    // Shift+click selects a range; Duplicate makes a copy next to each
    await goToFolder("Invoices");
    fireEvent.click((await waitFor(() => row("Invoice intake"))).querySelectorAll("td")[1]);
    fireEvent.click(row("Approve").querySelectorAll("td")[1], { shiftKey: true });
    expect(within(bar).getByText("3 selected")).toBeTruthy();
    fireEvent.click(row("Invoice intake").querySelectorAll("td")[1]);
    await act(async () => { fireEvent.click(within(bar).getByRole("button", { name: "Duplicate" })); });
    expect(created).toContainEqual({ duplicated: "Finance/Invoices/Invoice intake.flow.json" });
  });

  it("moves an item by dragging it onto a folder, and refuses a folder into its own sub-folder", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const tree = await goToFolder("Finance", "Invoices");
    await act(async () => { drag(await waitFor(() => row("clean.py")), within(tree).getByText("Finance")); });
    expect(created).toContainEqual({ moved: "Finance/Invoices/clean.py", to: "Finance" });
    await act(async () => { drag(within(tree).getByText("Finance"), within(tree).getByText("Invoices")); });
    expect(await screen.findByText(/A folder cannot be moved into itself/)).toBeTruthy();
    expect(created.some((c: any) => c.moved === "Finance")).toBe(false);
  });

  it("finds agents by their description and the actions they use, and shows the folders again when the search is cleared", async () => {
    render(<App api={fakeServer().api} />);
    fireEvent.change(await screen.findByLabelText("Search items"), { target: { value: "payment" } });
    expect(await screen.findByText("description, uses open")).toBeTruthy();
    expect(row("Invoice intake").textContent).toContain("Finance/Invoices");
    fireEvent.change(screen.getByLabelText("Search items"), { target: { value: "" } });
    await waitFor(() => expect(screen.queryByText("description, uses open")).toBeNull());   // the chosen folder's items again (its folders are in the tree)
  });

  it("creates an AI agent and edits it in the AI agent editor: tools, approval, role, then tries it", async () => {
    const { api, created, runs } = fakeServer();
    render(<App api={api} />);
    const create = await screen.findByRole("button", { name: "Create" });
    await act(async () => { create.focus(); fireEvent.keyDown(create, { key: "ArrowDown" }); });
    fireEvent.click(await screen.findByRole("menuitem", { name: /^AI agent,/ }));
    const dialog = await screen.findByRole("dialog", { name: "New ai agent" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Invoice analyst" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Create and edit" })); });
    expect(await screen.findByRole("region", { name: "Describe the agent" })).toBeTruthy();
    expect(screen.queryByRole("complementary", { name: "Actions" })).toBeNull();

    const role = screen.getByLabelText("Role");
    fireEvent.change(role, { target: { value: "Accounts payable assistant" } });
    fireEvent.blur(role);
    fireEvent.mouseDown(screen.getByRole("tab", { name: /^Tools/ }));
    const pick = await screen.findByRole("combobox", { name: "Add an agent as a tool" });
    act(() => pick.focus());
    fireEvent.change(pick, { target: { value: "look" } });
    fireEvent.keyDown(pick, { key: "Enter" });
    fireEvent.click(screen.getByLabelText("Ask a person before each use of Look up order"));
    // Save first finishes the field that has focus, then saves: give it a moment
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); await new Promise((r) => setTimeout(r, 30)); });
    const saved = (created.filter((c: any) => c.saved).pop() as any).saved;
    expect(saved.tags).toContain("ai-agent");
    expect(saved.steps[0]).toMatchObject({ action: "ooa.ai_agent/run", args: { goal: "$request$", tools: ["lookup_order"], sensitive_tools: ["lookup_order"], role: "Accounts payable assistant" } });

    const tryIt = screen.getByRole("complementary", { name: "Try it" });
    fireEvent.change(within(tryIt).getByLabelText("Request"), { target: { value: "Invoice 42 from Acme" } });
    await act(async () => { fireEvent.click(within(tryIt).getByRole("button", { name: "Run a test" })); });
    expect(runs[runs.length - 1].inputs).toEqual({ request: "Invoice 42 from Acme" });
    expect(await within(tryIt).findByText("Queued for payment.", {}, { timeout: 3000 })).toBeTruthy();
    expect(within(tryIt).getByText("Used lookup_order · ok")).toBeTruthy();
  });

  it("adds a model connection in four steps, with the key only as a vault reference, and tests it", async () => {
    const { api, connections } = fakeServer();
    render(<App api={api} />);
    const create = await screen.findByRole("button", { name: "Create" });
    await act(async () => { create.focus(); fireEvent.keyDown(create, { key: "ArrowDown" }); });
    fireEvent.click(await screen.findByRole("menuitem", { name: /^AI agent,/ }));
    const d = await screen.findByRole("dialog", { name: "New ai agent" });
    fireEvent.change(within(d).getByLabelText("Name"), { target: { value: "Helper" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Create and edit" })); });
    fireEvent.mouseDown(await screen.findByRole("tab", { name: "Model" }));
    fireEvent.click(await screen.findByRole("button", { name: "New connection" }));
    const w = await screen.findByRole("dialog", { name: "New model connection" });
    fireEvent.click(within(w).getByRole("button", { name: "Next" }));
    expect(within(w).getByRole("alert").textContent).toMatch(/Give it a name/);
    fireEvent.change(within(w).getByLabelText("AI service"), { target: { value: "anthropic" } });
    fireEvent.change(within(w).getByLabelText("Name"), { target: { value: "company-claude" } });
    fireEvent.click(within(w).getByRole("button", { name: "Next" }));
    expect((within(w).getByLabelText("Model") as HTMLInputElement).value).toBe("claude-sonnet-5-5");
    fireEvent.click(within(w).getByRole("button", { name: "Next" }));
    fireEvent.change(within(w).getByLabelText("Vault reference"), { target: { value: "ai/anthropic/api_key" } });
    fireEvent.click(within(w).getByRole("button", { name: "Next" }));
    await act(async () => { fireEvent.click(within(w).getByRole("button", { name: "Save connection" })); });
    expect(connections()).toEqual({ default: "company-claude", connections: [
      { name: "company-claude", provider: "anthropic", model: "claude-sonnet-5-5", api_key: { $credential: "ai/anthropic/api_key" } }] });
    await act(async () => { fireEvent.click(within(w).getByRole("button", { name: "Test it" })); await new Promise((r) => setTimeout(r, 500)); });
    expect(await within(w).findByText("Connected. The model answered: OK", {}, { timeout: 3000 })).toBeTruthy();
  });

  const key = (el: HTMLElement, k: string, extra: object = {}) => fireEvent.keyDown(el, { key: k, ...extra });
  const noClip = { clipboardData: { getData: () => "" } };

  it("copies, cuts and pastes steps from the keyboard and the step menu, and takes steps copied in Classic with their variables", async () => {
    const written: string[] = [];
    Object.defineProperty(navigator, "clipboard", { configurable: true, value: { writeText: async (t: string) => { written.push(t); } } });
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    key(stepButton(steps, "Open workbook"), "c", { ctrlKey: true });
    fireEvent.click(stepButton(steps, "Write to log"));
    fireEvent.paste(stepButton(steps, "Write to log"), noClip);   // Ctrl+V arrives as a paste event: after the log, in the loop
    expect(stepNames(steps)).toEqual(["Open workbook", "Loop", "Write to log", "Open workbook"]);
    expect(within(steps).getByText("4 steps")).toBeTruthy();
    // the right-click menu acts on the step clicked
    fireEvent.contextMenu(stepButton(steps, "Loop"));
    const menu = await screen.findByRole("menu");
    const names = within(menu).getAllByRole("menuitem").map((i) => i.getAttribute("aria-label"));
    expect(names).toEqual(expect.arrayContaining(["Cut", "Copy", "Paste after, 1 step copied", "Duplicate", "Disable step, Kept in the agent, but skipped when it runs", "Delete", "Rename, Shown on the step", "Shared clipboard, Copy and paste between agents and OneAgentStudio windows", "Fold"]));
    expect(names).not.toContain("Add note");   // Rename does the same
    fireEvent.click(within(menu).getByRole("menuitem", { name: "Cut" }));   // the loop goes with both steps in it
    expect(stepNames(steps)).toEqual(["Open workbook"]);
    // the loop (with its step) is now on the clipboard; paste it at the start
    fireEvent.click(within(steps).getByRole("button", { name: "START" }));
    expect(screen.getByText(/actions you click in the library go first/)).toBeTruthy();
    fireEvent.paste(within(steps).getByRole("button", { name: "START" }), noClip);
    expect(stepNames(steps)).toEqual(["Loop", "Write to log", "Open workbook", "Open workbook"]);
    // steps copied in Classic Studio come through the computer's clipboard, with the variables they use
    await act(async () => {});   // the computer's clipboard took the copy, in Classic's shape
    expect(JSON.parse(written[written.length - 1]).ooaSteps.steps[0].action).toBe("core/loop");
    const classic = JSON.stringify({ ooaSteps: { steps: [{ id: "s9", action: "core/log", args: { message: "${total}" } }], variables: [{ name: "total", type: "Number" }] } });
    fireEvent.click(stepButton(steps, "Loop"));   // a block: pasted steps go after it, not into it
    fireEvent.paste(stepButton(steps, "Loop"), { clipboardData: { getData: () => classic } });
    expect(stepNames(steps)).toEqual(["Loop", "Write to log", "Open workbook", "Write to log", "Open workbook"]);
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Variables" }));
    expect(await screen.findByText("$total$")).toBeTruthy();
    Reflect.deleteProperty(navigator, "clipboard");
  });

  it("extends the selection with Shift and the arrow keys, switches it off together, and clears it with Esc", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    key(stepButton(steps, "Open workbook"), "ArrowDown", { shiftKey: true });
    key(stepButton(steps, "Open workbook"), "ArrowDown", { shiftKey: true });
    expect(within(steps).getByText(/^3 selected of 3 steps/)).toBeTruthy();
    key(stepButton(steps, "Open workbook"), "ArrowUp", { shiftKey: true });   // gives one back
    expect(within(steps).getByText(/^2 selected of 3 steps/)).toBeTruthy();
    key(stepButton(steps, "Open workbook"), "/", { ctrlKey: true });
    expect(within(steps).getAllByText("Disabled")).toHaveLength(2);
    key(stepButton(steps, "Open workbook"), "Escape");
    expect(within(steps).getByText(/^3 steps/)).toBeTruthy();
  });

  it("adds Catch and Finally parts, puts clicked actions in the selected part, and folds blocks", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(within(steps).getByRole("button", { name: "START" }));
    fireEvent.click(screen.getByRole("button", { name: /^Core/ }));
    fireEvent.click(screen.getByRole("button", { name: "Try" }));
    expect(stepNames(steps)[0]).toBe("Try");   // Start selected: the action went first
    expect(within(steps).getByRole("button", { name: "Catch (any error)" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Finally" }));   // in the Try's Parts
    expect(within(steps).getByRole("button", { name: "Finally (always)", pressed: true })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Write to log" }));   // goes into Finally
    fireEvent.click(within(steps).getByRole("button", { name: "Catch (any error)" }));
    fireEvent.click(screen.getByLabelText("A file or folder not found"));       // a common error, ticked
    fireEvent.change(screen.getByLabelText("Other error codes"), { target: { value: "BUSINESS.ERROR" } });
    fireEvent.blur(screen.getByLabelText("Other error codes"));
    expect(within(steps).getByRole("button", { name: "Catch FILE_NOT_FOUND, BUSINESS.ERROR" })).toBeTruthy();
    // item 19: the Catch fields in order, each variable field a choice of variables with + New variable
    const labels = ["Anything not found", "On error, continue with the next step", "Keep the error message in", "Keep the line number in", "Keep the whole error in",
      "Take a screenshot when it catches an error", "Raise the error again after these steps"];
    const at = labels.map((l) => screen.getByLabelText(new RegExp("^" + l)));
    for (let i = 1; i < at.length; i++) expect(at[i - 1].compareDocumentPosition(at[i]) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(within(screen.getByLabelText("Keep the error message in") as HTMLElement).getByRole("option", { name: "+ New Text variable" })).toBeTruthy();
    fireEvent.click(screen.getByLabelText(/^On error, continue with the next step/));
    fireEvent.click(screen.getByLabelText(/^Raise the error again/));
    // fold the Try: its line shows how many steps it hides
    const count = () => steps.querySelector(".st-steps-foot")!.textContent!.match(/\d+ steps?/)![0], before = count();
    fireEvent.click(within(steps).getByRole("button", { name: "Fold line 1" }));
    expect(within(steps).getByText("1 step folded")).toBeTruthy();
    expect(within(steps).queryByRole("button", { name: "Finally (always)" })).toBeNull();
    expect(count()).toBe(before);   // folded steps still count (L4-05)
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    await waitFor(() => expect(created.some((c: any) => c.saved?.ui?.collapsed?.length === 1)).toBe(true));
    const saved = (created.filter((c: any) => c.saved).pop() as any).saved;
    expect(saved.steps[0]).toMatchObject({ action: "core/try", catch: [{ codes: ["FILE_NOT_FOUND", "BUSINESS.ERROR"], continueOnError: true, rethrow: true, children: [] }], finally: [{ action: "core/log" }] });
    fireEvent.keyDown(within(steps).getByRole("button", { name: "More" }), { key: "Enter" });
    fireEvent.click(await screen.findByRole("menuitem", { name: "Unfold all" }));
    expect(within(steps).getByRole("button", { name: "Finally (always)" })).toBeTruthy();
  });

  it("F20: folds and unfolds a block from the left of its row as well as from the right", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    expect(within(steps).getByRole("button", { name: "Fold line 2" })).toBeTruthy();   // the right one, with its label, stays
    const left = () => steps.querySelector<HTMLButtonElement>(".st-step-row .st-fold-left")!;
    expect(left().getAttribute("title")).toBe("Fold line 2");
    fireEvent.click(left());
    expect(within(steps).getByText("1 step folded")).toBeTruthy();
    expect(left().getAttribute("title")).toBe("Unfold line 2");
    fireEvent.click(left());
    expect(within(steps).queryByText("1 step folded")).toBeNull();
    expect(steps.querySelectorAll(".st-fold-left")).toHaveLength(1);   // only blocks have one
  });

  it("builds a State machine: adds and renames a state, adds a transition, picks where it goes and fills it (G29)", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(within(steps).getByRole("button", { name: "START" }));
    fireEvent.click(screen.getByRole("button", { name: /^Core/ }));
    fireEvent.click(screen.getByRole("button", { name: "State machine" }));
    expect(stepNames(steps)[0]).toBe("State machine");
    for (const h of ["State Start (start)", "→ Done (always)", "State Done (final)"]) expect(within(steps).getByRole("button", { name: h })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "State" }));   // in the State machine's Parts
    expect(within(steps).getByRole("button", { name: "State State 3", pressed: true })).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Name"), { target: { value: "Review" } });
    fireEvent.blur(screen.getByLabelText("Name"));
    expect(await within(steps).findByRole("button", { name: "State Review", pressed: true })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Transition" }));
    expect(within(steps).getByRole("button", { name: "→ Start (always)", pressed: true })).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Goes to"), { target: { value: "Done" } });
    expect(within(steps).getAllByRole("button", { name: "→ Done (always)" })).toHaveLength(2);
    fireEvent.click(screen.getByRole("button", { name: "Write to log" }));   // goes into the selected transition
    const saved = await saveAndGet(created);
    expect(saved.steps[0]).toMatchObject({ action: "core/state_machine", states: [
      { name: "Start", transitions: [{ to: "Done" }] }, { name: "Done", final: true },
      { name: "Review", transitions: [{ to: "Done", steps: [{ action: "core/log" }] }] }] });
  });

  it("adds the best matching action when Enter is pressed in the action search", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    const search = screen.getByLabelText("Search actions");
    fireEvent.change(search, { target: { value: "close" } });
    key(search, "Enter");
    expect(stepNames(steps)).toEqual(["Open workbook", "Close workbook", "Loop", "Write to log"]);
  });

  it("adds a step between two steps with the + between them, and after the selected block with Ctrl+Alt+A (Phase 1.3)", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    const search = screen.getByLabelText("Search actions");
    // the + above line 3 (inside the loop): the step goes there, at that depth, though line 1 is selected
    fireEvent.click(within(steps).getByRole("button", { name: "Add a step before line 3" }));
    await waitFor(() => expect(document.activeElement).toBe(search));
    expect(screen.getByText("The next action goes before line 3.")).toBeTruthy();
    fireEvent.change(search, { target: { value: "close" } });
    key(search, "Enter");
    expect(stepNames(steps)).toEqual(["Open workbook", "Loop", "Close workbook", "Write to log"]);
    expect(screen.queryByText(/The next action goes/)).toBeNull();
    // Ctrl+Alt+A on the Loop: after the block, not inside it
    fireEvent.click(stepButton(steps, "Loop"));
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "a", ctrlKey: true, altKey: true });
    expect(await screen.findByText("The next action goes after line 2.")).toBeTruthy();
    fireEvent.change(search, { target: { value: "count" } });
    key(search, "Enter");
    expect(stepNames(steps)).toEqual(["Open workbook", "Loop", "Close workbook", "Write to log", "Count rows"]);
    // the + at the end, then Cancel: the action goes after the selection again
    fireEvent.click(within(steps).getByRole("button", { name: "Add a step at the end" }));
    fireEvent.click(await screen.findByRole("button", { name: "Cancel: add after the selected step instead" }));
    expect(screen.queryByText(/The next action goes/)).toBeNull();
  });

  it("pastes with Ctrl+V when the browser sends no paste event (Chrome on a step)", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    key(stepButton(steps, "Open workbook"), "c", { ctrlKey: true });
    key(stepButton(steps, "Open workbook"), "v", { ctrlKey: true });
    await act(async () => { await new Promise((r) => setTimeout(r, 10)); });
    expect(stepNames(steps)).toEqual(["Open workbook", "Open workbook", "Loop", "Write to log"]);
  });

  it("sets a Loop by its kind: N times shows the count with its limit written under it, For each what it goes through", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Loop"));
    const kind = await screen.findByRole("radiogroup", { name: "Kind of loop" });
    expect(within(kind).getAllByRole("radio").map((r) => r.textContent)).toEqual(["N times", "For each", "While"]);
    expect(within(kind).getByRole("radio", { name: "For each" }).getAttribute("aria-checked")).toBe("true");
    expect([...screen.getByLabelText("Loop type").querySelectorAll("option")].map((o) => o.getAttribute("value")))
      .toEqual(["table_rows", "list", "dictionary", "dictionary_keys", "dictionary_values", "triggers"]);
    expect(screen.getByLabelText("Start at position")).toBeTruthy();   // shown unless N times or While
    fireEvent.click(within(kind).getByRole("radio", { name: "N times" }));
    expect(await screen.findByLabelText("Number of times *")).toBeTruthy();
    expect(screen.queryByLabelText("Start at position")).toBeNull();
    expect(screen.queryByLabelText("Loop type")).toBeNull();
    // the compact Details (16 Nov 2026): every help text is behind the (i) beside the label, opened with a click
    const about = screen.getByRole("button", { name: "About Number of times" });
    expect(about.getAttribute("title")).toMatch(/Smallest value: 0/);
    fireEvent.click(about);
    expect(screen.getByText(/Smallest value: 0/)).toBeTruthy();
    const count = screen.getByLabelText("Number of times *");
    fireEvent.change(count, { target: { value: "$rows - 1" } });   // not a number: kept as a calculation
    fireEvent.blur(count);
    const saved = await saveAndGet(created);
    expect(saved.steps[1].args).toMatchObject({ iterator: "times", count: { expr: "$rows$ - 1" } });
  });

  it("shows an element action's own fields, its time-out box, and keeps a result in a new variable", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    addFromLibrary(/^Browser/, "Element action");
    const action = await screen.findByLabelText("Action to take on the element");
    // a click: its click options, no value field
    expect(screen.queryByText("Text to enter")).toBeNull();
    fireEvent.click(screen.getByText(/^More options/));
    expect(screen.getByLabelText("click method")).toBeTruthy();
    // the time-out has its own box: Basic shows the wait, Advanced adds the page wait and what happens when time runs out
    const box = screen.getByRole("region", { name: "System time-out" });
    expect(within(box).getByLabelText("Wait for the element (milliseconds)")).toBeTruthy();
    expect(within(box).queryByLabelText("When the wait runs out")).toBeNull();
    fireEvent.click(within(box).getByRole("radio", { name: "Advanced" }));
    expect(within(box).getByLabelText("When the wait runs out")).toBeTruthy();
    expect(within(box).getByLabelText("Wait for the page first (milliseconds)")).toBeTruthy();
    // an action that returns something keeps its result in a new variable at once
    fireEvent.change(action, { target: { value: "get_selected_index" } });
    expect((await screen.findByLabelText("Keep Result in") as HTMLSelectElement).value).toBe("selected_index");
    // Set text: the text to enter (from a credential, a variable, text or a calculation) and the typing options
    fireEvent.change(screen.getByLabelText("Action to take on the element"), { target: { value: "set_text" } });
    expect(await screen.findByText("Text to enter")).toBeTruthy();
    expect(screen.getByRole("radiogroup", { name: "Text comes from" })).toBeTruthy();
    expect(screen.getByLabelText("typing")).toBeTruthy();
    const saved = await saveAndGet(created);
    expect(saved.steps[1]).toMatchObject({ action: "ooa.browser/element_action", args: { action: "set_text" }, out: { result: "selected_index" } });
    expect(saved.variables).toContainEqual({ name: "selected_index", type: "Number" });
  });

  it("picks the window of a web action from the open windows, with a case-sensitive title", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    addFromLibrary(/^Browser/, "Element action");
    expect(await screen.findByText(/the browser's current tab/)).toBeTruthy();
    const pick = await screen.findByLabelText("Open window");
    await waitFor(() => expect(pick.querySelectorAll("option").length).toBeGreaterThan(1));
    fireEvent.change(pick, { target: { value: "0" } });
    fireEvent.click(await screen.findByLabelText("Case sensitive"));
    const saved = await saveAndGet(created);
    expect(saved.steps[1].args.window).toEqual({ source: "browser", title: "Orders - Acme", title_match: "equals", case_sensitive: true,
      link: "https://acme.example/orders", browser: "edge" });
  });

  it("lets a connector step use a saved connection instead of its address and sign-in", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    addFromLibrary(/^ServiceNow/, "create record");
    const conn = await screen.findByLabelText("Saved connection");
    await waitFor(() => expect([...conn.querySelectorAll("option")].map((o) => o.textContent)).toContain("snow-prod"));
    expect([...conn.querySelectorAll("option")].map((o) => o.textContent)).not.toContain("sf");   // another toolkit's
    expect(screen.getByLabelText("instance")).toBeTruthy();
    fireEvent.change(conn, { target: { value: "snow-prod" } });
    await waitFor(() => expect(screen.queryByLabelText("instance")).toBeNull());
    expect(screen.getByLabelText("table")).toBeTruthy();   // not supplied by the connection
    fireEvent.click(screen.getByRole("button", { name: "Set one of them on this step instead" }));
    expect(screen.getByLabelText("instance")).toBeTruthy();
    const saved = await saveAndGet(created);
    expect(saved.steps[1]).toMatchObject({ action: "ooa.servicenow/create_record", connection: "snow-prod" });
  });

  it("checks the agent without saving, adds a step for a custom connector's operation, and manages saved connections", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    const more = async (item: string) => {
      fireEvent.keyDown(within(steps).getByRole("button", { name: /More/ }), { key: "Enter" });
      await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: new RegExp("^" + item) })); });
    };
    await more("Check the agent");
    expect(await screen.findByText(/Choose the workbook to open/)).toBeTruthy();
    expect(created.some((c: any) => c.saved)).toBe(false);   // not saved

    fireEvent.click(stepButton(steps, "Open workbook"));
    await more("Custom connectors");
    const dlg = await screen.findByRole("dialog", { name: "Custom connectors" });
    expect(within(dlg).getByText("petstore").closest("td")!.getAttribute("title")).toBe("Pet store");   // the title on hover
    fireEvent.keyDown(within(dlg).getByRole("button", { name: "Actions for petstore" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Operations" })); });
    fireEvent.change(within(dlg).getByLabelText("Filter operations"), { target: { value: "list" } });
    expect(within(dlg).queryByText("Add a pet")).toBeNull();
    fireEvent.click(within(dlg).getByRole("button", { name: "Add step" }));
    expect(screen.queryByRole("dialog", { name: "Custom connectors" })).toBeNull();
    const saved = await saveAndGet(created);
    expect(saved.steps[1]).toMatchObject({ action: "ooa.connector/call_operation", args: { connector: "petstore", operation: "listPets", parameters: { limit: 10 } } });

    // saved connections: from a connector step, or the More menu
    addFromLibrary(/^ServiceNow/, "create record");
    fireEvent.click(await screen.findByRole("button", { name: "Manage connections…" }));
    const sc = await screen.findByRole("dialog", { name: "Saved connections" });
    expect(await within(sc).findByText("snow-prod")).toBeTruthy();
    fireEvent.keyDown(within(sc).getByRole("button", { name: "Actions for sf" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Delete…" }));
    expect(within(sc).getByRole("alert").textContent).toContain("Delete the connection sf?");
    await act(async () => { fireEvent.click(within(within(sc).getByRole("alert")).getByRole("button", { name: "Delete" })); });
    expect(created).toContainEqual({ deletedConnection: "sf" });
    fireEvent.click(within(sc).getByRole("button", { name: "New connection" }));
    fireEvent.change(within(sc).getByLabelText("Name"), { target: { value: "snow-test" } });
    expect((within(sc).getByLabelText("Toolkit") as HTMLSelectElement).value).toBe("ooa.servicenow");
    fireEvent.change(within(sc).getByLabelText("instance"), { target: { value: "https://dev.service-now.test" } });
    fireEvent.change(within(sc).getByLabelText("password"), { target: { value: "IT/snow/password" } });
    await act(async () => { fireEvent.click(within(sc).getByRole("button", { name: "Save" })); });
    expect(created).toContainEqual({ connection: { package: "ooa.servicenow", values: { instance: "https://dev.service-now.test" }, credentials: { password: "IT/snow/password" } } });
  });

  it("tests a condition with values for the variables it uses", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Write to log"));
    fireEvent.click(screen.getByRole("button", { name: /^Core/ }));
    fireEvent.click(screen.getByRole("button", { name: "If" }));
    const check1 = await screen.findByRole("group", { name: "Check 1" });
    fireEvent.change(within(check1).getByLabelText("Value"), { target: { value: "$workbook" } });
    fireEvent.blur(within(check1).getByLabelText("Value"));
    fireEvent.change(within(screen.getByRole("group", { name: "Check 1" })).getByLabelText("Compared with"), { target: { value: "a.xlsx" } });
    fireEvent.blur(within(screen.getByRole("group", { name: "Check 1" })).getByLabelText("Compared with"));
    fireEvent.click(screen.getByText("Test the condition"));
    fireEvent.change(screen.getByLabelText("Value of workbook"), { target: { value: "a.xlsx" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Test" })); });
    expect(await screen.findByText("True: the step runs its first part.")).toBeTruthy();
    expect(created).toContainEqual({ conditionTest: { condition: { op: "eq", left: "$workbook", right: "a.xlsx" }, variables: [{ name: "workbook", type: "File", value: "a.xlsx" }] } });
  });

  it("runs from a step, from a step with default values, or only one step, from the step menu", async () => {
    const { api, runs } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    const runVia = async (step: string, item: string) => {
      fireEvent.contextMenu(stepButton(steps, step));
      fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: new RegExp("^" + item + "($|,)") }));
      const dialog = await screen.findByRole("dialog", { name: "Run Invoice intake" });   // the agent has an input
      await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Run" })); });
      await act(async () => { await new Promise((r) => setTimeout(r, 900)); });   // until this run has finished
      return runs[runs.length - 1];
    };
    expect(await runVia("Loop", "Run from here")).toMatchObject({ start_at: "loop" });
    expect(runs[runs.length - 1].only_step).toBeUndefined();
    expect(runs[runs.length - 1].carry_over).toBeUndefined();
    expect(await runVia("Loop", "Run from here with default values")).toMatchObject({ start_at: "loop", carry_over: false });
    expect(await runVia("Write to log", "Run this step only")).toMatchObject({ only_step: "log" });
  }, 15000);

  const captureWeb = async (steps: HTMLElement) => {
    fireEvent.keyDown(within(steps).getByRole("button", { name: "Capture" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^Capture a web element/ }));
    const where = await screen.findByRole("dialog", { name: "Capture in which window?" });
    fireEvent.change(within(where).getByLabelText("Web address"), { target: { value: "https://example.com/" } });
    await act(async () => { fireEvent.click(within(where).getByRole("button", { name: "Open and capture" })); });
  };
  const capRows = () => screen.getByRole("table", { name: "Captured properties" }).querySelectorAll("tbody tr");

  it("captures a web element into a new step with a window variable, and edits its captured properties", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    await captureWeb(steps);
    expect(created).toContainEqual({ capture: { url: "https://example.com/", browser: "edge" } });
    expect(await screen.findByText("Example")).toBeTruthy();   // the page it was captured on
    // the window as it was, with the element outlined; it opens larger
    expect(screen.getByRole("img", { name: /^The window when it was captured/ })).toBeTruthy();
    expect((document.querySelector(".st-cap-win-box") as HTMLElement).style.left).toBe("10%");
    expect(screen.getByRole("img", { name: "Captured element" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "View larger" }));
    const big = await screen.findByRole("dialog", { name: "Captured element in its window" });
    fireEvent.click(within(big).getByRole("button", { name: "Close" }));
    // only the ticked properties at first, with readable names (the stored name on hover)
    expect(capRows()).toHaveLength(2);
    fireEvent.click(screen.getByRole("button", { name: "Show all properties (1 more)" }));
    expect(capRows()).toHaveLength(3);
    expect([...document.querySelectorAll(".st-cap-name")].map((x) => x.textContent)).toEqual(["HTML tag", "HTML ID", "Inner text"]);
    expect(screen.getByText("2 selected of 3")).toBeTruthy();
    fireEvent.click(screen.getByLabelText("Search by HTML ID"));
    fireEvent.change(screen.getByLabelText("Match for HTML ID"), { target: { value: "regex" } });
    expect([...(screen.getByLabelText("Search by") as HTMLSelectElement).options].map((o) => o.value)).toEqual(["properties", "css", "xpath"]);
    expect(screen.getByRole("button", { name: "Recapture" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Test" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Add property" }));
    expect(screen.getByLabelText("Property name")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: "Anchor" }));
    expect(screen.getByRole("button", { name: "Capture anchor" })).toBeTruthy();
    const saved = await saveAndGet(created);
    const step = saved.steps[1];
    expect(step).toMatchObject({ action: "ooa.browser/element_action", args: { action: "click", window: "$Window_1$" } });
    expect(step.args.object.properties[1]).toMatchObject({ name: "id", use: true, match: "regex" });
    expect(saved.variables).toContainEqual(expect.objectContaining({ name: "Window_1", type: "Dictionary",
      default: { source: "browser", title: "Example", title_match: "equals", link: "https://example.com/", browser: "edge" } }));
  });

  it("offers Capture on an element action, and a selector with its own Capture on request", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    addFromLibrary(/^Browser/, "Element action");
    expect(await screen.findByText("Nothing captured yet.")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Capture element" })).toBeTruthy();
    expect(screen.queryByLabelText("Selector")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Use a selector instead" }));
    expect(await screen.findByLabelText("Selector")).toBeTruthy();
    expect(screen.queryByText("Nothing captured yet.")).toBeNull();
    expect(screen.getAllByRole("button", { name: "Capture" }).length).toBeGreaterThan(1);   // beside the selector, and on the toolbar
    fireEvent.click(screen.getByRole("button", { name: "Capture the element instead" }));
    expect(await screen.findByText("Nothing captured yet.")).toBeTruthy();
  });

  it("captures a desktop control: the action suits it, its window goes into a window variable, and a window of its own has presets and a size", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    fireEvent.keyDown(within(steps).getByRole("button", { name: "Capture" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^Capture a desktop control/ })); });
    expect(await screen.findByText(/the window is in \$Window_1/)).toBeTruthy();
    expect(screen.getByText(/The window in \$Window_1\$, shared with other steps/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Use a window of this step only" }));
    expect(await screen.findByText(/C:\\Apps\\notepad.exe/)).toBeTruthy();
    expect([...(screen.getByLabelText("Window preset") as HTMLSelectElement).options].map((o) => o.value)).toEqual(["", "active", "desktop", "taskbar"]);
    fireEvent.click(screen.getByLabelText("Resize window"));
    expect(screen.getByLabelText("Window width")).toBeTruthy();
    const saved = await saveAndGet(created);
    expect(saved.steps[1]).toMatchObject({ action: "ooa.desktop_ui/object_action", args: { action: "check", object: { window: { resize: { width: 1440, height: 740 } } } } });
    expect(saved.variables).toContainEqual(expect.objectContaining({ name: "Window_1", type: "Dictionary", default: expect.objectContaining({ title: "Untitled - Notepad", process: "notepad" }) }));
  });

  it("records in a new page and adds the steps with a window variable and a Text_1 input", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    fireEvent.click(within(steps).getByRole("button", { name: /Record/ }));
    const where = await screen.findByRole("dialog", { name: "Record in which window?" });
    fireEvent.click(within(where).getByRole("button", { name: "Open a new page…" }));
    fireEvent.change(within(where).getByLabelText("Web address"), { target: { value: "https://x.test/form" } });
    await act(async () => { fireEvent.click(within(where).getByRole("button", { name: "Open and record" })); });
    expect(created).toContainEqual({ record: { url: "https://x.test/form", browser: "edge" } });   // the browser chosen beside the address (Edge first)
    expect(await screen.findByText(/Added 1 recorded steps and 2 variables: \$Window_1\$, \$Text_1\$/)).toBeTruthy();
    const saved = await saveAndGet(created);
    expect(saved.steps[1]).toMatchObject({ action: "ooa.browser/type_text", args: { window: "$Window_1$", text: "$Text_1$" } });
    expect(saved.variables).toContainEqual(expect.objectContaining({ name: "Text_1", default: "tomsmith", direction: "input" }));
  });

  it("opens the agent a Run agent step runs, with a breadcrumb back to the step, and says which agents run an agent", async () => {
    const { api } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    expect(await screen.findByText(/Run by/)).toBeTruthy();   // Look up order has a Run agent step for this agent
    fireEvent.click(stepButton(steps, "Open workbook"));
    addFromLibrary(/^Core/, "Run agent");
    await chooseAgent("Look up order");
    expect(stepButton(steps, "Run agent").textContent).toContain("runs Look up order");
    fireEvent.contextMenu(stepButton(steps, "Run agent"));
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^Open the agent it runs/ }));
    const crumb = await screen.findByRole("button", { name: "Invoice intake › line 2" });
    expect(screen.getAllByRole("tab", { name: /Invoice intake/ }).length).toBe(2);   // the child opened in its own tab (this fake server gives every agent the same steps)
    fireEvent.click(crumb);
    await waitFor(() => expect(screen.getByRole("tab", { name: /Invoice intake/, selected: true })).toBeTruthy());
    await waitFor(() => expect(stepButton(screen.getByRole("region", { name: "Agent steps" }), "Run agent").getAttribute("aria-pressed")).toBe("true"));
  });

  it("lists what the agent needs and who uses it, in Dependencies", async () => {
    render(<App api={fakeServer().api} />);
    await openIntake();
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Dependencies" }));
    for (const g of ["Child agents and agent tools", "Scripts", "Prompt skills", "Files", "Used by"]) expect(await screen.findByRole("region", { name: g })).toBeTruthy();
    expect(within(screen.getByRole("region", { name: "Files" })).getByText("Not in the workspace")).toBeTruthy();
    expect(within(screen.getByRole("region", { name: "Child agents and agent tools" })).getByRole("button", { name: "step s3" })).toBeTruthy();
  });

  it("draws the agent as a diagram, where a click selects the step", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    fireEvent.click(within(steps).getByRole("radio", { name: "Flow" }));
    const diagram = await screen.findByLabelText("Agent as a diagram");
    expect(within(diagram).getByText("Start")).toBeTruthy();
    expect(diagram.querySelectorAll(".st-fnode")).toHaveLength(3);
    fireEvent.click(diagram.querySelector('[data-step-id="log"]')!);
    expect(await screen.findByText("Flow · line 3")).toBeTruthy();
    fireEvent.click(within(steps).getByRole("radio", { name: "List" }));
  });

  it("explains the agent in plain words, and builds steps from a description once a model connection exists", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(within(steps).getByRole("button", { name: "Assistant" }));
    let dialog = await screen.findByRole("dialog", { name: "Agent assistant" });
    expect(await within(dialog).findByRole("button", { name: "Set up a Model Connection" })).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("tab", { name: "Explain this agent" }));
    const text = within(dialog).getByText(/Steps:/).textContent!;
    expect(text).toContain("It needs: $workbook$ (File).");
    expect(text).toContain("1. Open workbook with path $workbook");
    expect(text).toContain("2. Repeat for each item of");
    expect(text).toContain("  - Write to log with message row");
    fireEvent.click(within(dialog).getAllByRole("button", { name: "Close" }).pop()!);
    // with a connection: Generate, then Insert
    await act(async () => { await api.saveModelConnections({ default: "gpt", connections: [{ name: "gpt", provider: "openai", model: "gpt-4o-mini", api_key_env: "OPENAI_API_KEY" }] }); });
    fireEvent.click(within(steps).getByRole("button", { name: "Assistant" }));
    dialog = await screen.findByRole("dialog", { name: "Agent assistant" });
    fireEvent.change(await within(dialog).findByLabelText("What should the agent do?"), { target: { value: "Greet someone" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Generate steps" })); });
    expect(created).toContainEqual({ assistant: "Greet someone", connection: "gpt" });
    expect(within(dialog).getByText("Logs a greeting.")).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: "Insert into the agent" }));
    expect(stepNames(steps)).toContain("Write to log");
    expect(await screen.findByText(/Inserted 1 step/)).toBeTruthy();
    const saved = await saveAndGet(created);
    expect(saved.variables).toContainEqual({ name: "who", type: "String" });
  });

  it("builds with One CommandCenter's Studio assistant settings while signed in, with no connection of Studio's own (S2)", async () => {
    const { api, created } = fakeServer();
    await act(async () => { await api.crConnect("http://cc.example:8720", "jo", "letmein", ""); });
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(within(steps).getByRole("button", { name: "Assistant" }));
    const dialog = await screen.findByRole("dialog", { name: "Agent assistant" });
    expect(await within(dialog).findByText(/Uses One CommandCenter's settings for the Studio assistant/)).toBeTruthy();
    expect(within(dialog).queryByRole("button", { name: "Set up a Model Connection" })).toBeNull();
    fireEvent.change(within(dialog).getByLabelText("What should the agent do?"), { target: { value: "Greet someone" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Generate steps" })); });
    expect(created).toContainEqual(expect.objectContaining({ assistant: "Greet someone" }));
    expect(within(dialog).getByText("Logs a greeting.")).toBeTruthy();
    // Phase 4.13: the suggestion takes thumbs, kept by One CommandCenter
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Not helpful" })); });
    expect(created).toContainEqual({ feedback: -1, question: "Greet someone", ref: true });
  });

  it("offers Auto, Fast, Smart and Ultra for a OneChat model and sends the mode chosen (S6, design A)", async () => {
    const { api, created } = fakeServer();
    await act(async () => { await api.saveModelConnections({ default: "gpt", connections: [{ name: "gpt", provider: "openai", model: "gpt-4o-mini", api_key_env: "OPENAI_API_KEY" },
      { name: "flow", provider: "openai_compatible", model: "ooa-flow-assistant", base_url: "http://127.0.0.1:8765/v1" }] }); });
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(within(steps).getByRole("button", { name: "Assistant" }));
    const dialog = await screen.findByRole("dialog", { name: "Agent assistant" });
    await within(dialog).findByLabelText("Model Connection");
    expect(within(dialog).queryByRole("radiogroup", { name: "How hard it works" })).toBeNull();
    fireEvent.change(within(dialog).getByLabelText("Model Connection"), { target: { value: "flow" } });
    const modes = within(dialog).getByRole("radiogroup", { name: "How hard it works" });
    expect(within(modes).getByRole("radio", { name: "Auto" }).getAttribute("aria-checked")).toBe("true");
    fireEvent.click(within(modes).getByRole("radio", { name: "Smart" }));
    fireEvent.change(within(dialog).getByLabelText("What should the agent do?"), { target: { value: "Greet someone" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Generate steps" })); });
    expect(created).toContainEqual({ assistant: "Greet someone", connection: "flow", mode: "smart" });
  });

  it("runs a script on its own and shows what it printed, and copies it as an agent step", async () => {
    render(<App api={fakeServer().api} />);
    fireEvent.change(await screen.findByLabelText("Search items"), { target: { value: "clean" } });
    await act(async () => { await new Promise((r) => setTimeout(r, 300)); });   // the search has finished
    fireEvent.click(await screen.findByRole("button", { name: "clean.py" }));
    await act(async () => { await new Promise((r) => setTimeout(r, 300)); });   // the script opens
    await act(async () => { fireEvent.click(await screen.findByRole("button", { name: "Run script" }, { timeout: 3000 })); });
    const out = await screen.findByRole("region", { name: "Script output" });
    await waitFor(() => expect(out.textContent).toContain("received 3 rows"));
    fireEvent.click(screen.getByRole("button", { name: "Copy as an agent step" }));
    expect(screen.getByText(/Copied a “Run Python” step/)).toBeTruthy();
  });

  it("makes an extraction agent from a document type", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    fireEvent.change(await screen.findByLabelText("Search items"), { target: { value: "Invoices.doc" } });
    await act(async () => { await new Promise((r) => setTimeout(r, 300)); });   // the search has finished
    fireEvent.click(await screen.findByRole("button", { name: "Invoices" }));
    await act(async () => { await new Promise((r) => setTimeout(r, 300)); });   // the document type opens
    await act(async () => { fireEvent.click(await screen.findByRole("button", { name: "Create extraction agent" }, { timeout: 3000 })); });
    expect(created).toContainEqual({ parent: "Finance/Invoices", name: "Invoices extraction", kind: "TaskBot" });
    const saved = (created.filter((c: any) => c.saved).pop() as any).saved;
    expect(saved.steps.map((x: any) => x.action)).toEqual(["ooa.file/read_text", "ooa.genai/extract"]);   // no PDF toolkit here: text only
    expect(saved.steps[1].args.fields).toEqual({ number: "Invoice number", total: "Total amount (Number) (may be missing)" });
    expect(saved.variables.map((v: any) => v.name)).toEqual(["document", "api_key", "text", "fields"]);
  });

  it("signs in to One CommandCenter on the Public tab, lists the agent repository, and checks an agent out", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    fireEvent.click(await screen.findByRole("tab", { name: "Public" }));
    const form = await screen.findByRole("form", { name: "Sign in to One CommandCenter" });
    expect((within(form).getByLabelText("One CommandCenter address") as HTMLInputElement).value).toBe("http://cc.example:8720");
    fireEvent.change(within(form).getByLabelText("User name"), { target: { value: "ravi" } });
    fireEvent.change(within(form).getByLabelText("Password"), { target: { value: "wrong" } });
    await act(async () => { fireEvent.click(within(form).getByRole("button", { name: "Sign in" })); });
    expect(within(form).getByRole("alert").textContent).toBe("Wrong user name or password");
    fireEvent.change(within(form).getByLabelText("Password"), { target: { value: "letmein" } });
    await act(async () => { fireEvent.submit(form); });
    expect(created).toContainEqual({ connect: "http://cc.example:8720", user: "ravi" });
    // laid out as Private: the folders on the left, a folder's sub-folders and agents on the right
    expect(within(await screen.findByRole("tree", { name: "Folders" })).getByText("Agents")).toBeTruthy();   // one top folder name on both tabs
    expect(screen.getByText("Signed in as ravi").getAttribute("title")).toBe("http://cc.example:8720");   // the address only on hover
    fireEvent.click(await within(await screen.findByRole("tree", { name: "Folders" })).findByText("Finance"));   // 13 Nov 2026: folders are chosen in the tree
    const row = (await screen.findByText("Invoice intake")).closest("tr")!;
    expect(row.textContent).toContain("v2");
    expect(screen.queryByRole("button", { name: "Create" })).toBeNull();   // Create belongs to the workspace
    fireEvent.keyDown(within(row).getByRole("button", { name: "Actions for Invoice intake" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Versions" })); });
    const versions = await screen.findByRole("dialog", { name: "Versions of Finance/Invoice intake" });
    expect(within(versions).getByText("Reads the totals")).toBeTruthy();
    expect(within(versions).getByText(/live/).closest("tr")!.textContent).toContain("v1");
    fireEvent.click(within(versions).getAllByRole("button", { name: "Close" }).pop()!);
    // fix list 27 Nov, leftover 2: Check out is in the row's ⋮, as the console's Public list
    fireEvent.keyDown(within(row).getByRole("button", { name: "Actions for Invoice intake" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^Check out(?! a version)/ })); });
    expect(created).toContainEqual({ checkout: "Finance/Invoice intake.flow.json" });
    expect(await screen.findByText(/Checked out v2 into your workspace: Finance\/Invoice intake.flow.json/)).toBeTruthy();   // the same folder path
    expect(screen.getByRole("tab", { name: /Invoice intake/, selected: true })).toBeTruthy();
  });

  it("undoes a check-out after asking, and signs out", async () => {
    const { api, created } = fakeServer();
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); await api.crCheckout("Finance/Invoice intake.flow.json"); });
    render(<App api={api} />);
    fireEvent.click(await screen.findByRole("tab", { name: "Public" }));
    fireEvent.click(await within(await screen.findByRole("tree", { name: "Folders" })).findByText("Finance"));   // 13 Nov 2026: folders are chosen in the tree
    const row = (await screen.findByText("Invoice intake")).closest("tr")!;
    expect(row.textContent).toContain("By you");
    expect(within(row).getByText("private copy").getAttribute("title")).toBe("Private copy: Finance/Invoice intake.flow.json");
    fireEvent.keyDown(within(row).getByRole("button", { name: "Actions for Invoice intake" }), { key: "Enter" });
    expect(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^Open my copy/ })).toBeTruthy();   // in the row's ⋮ since 27 Nov
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Undo check-out…" }));
    const ask = await screen.findByRole("dialog", { name: "Undo check-out of Finance/Invoice intake?" });
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Undo check-out" })); });
    expect(created).toContainEqual({ undo: "Finance/Invoice intake.flow.json" });
    await waitFor(() => expect(screen.getByText("Invoice intake").closest("tr")!.textContent).not.toContain("By you"));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Sign out" })); });
    expect(await screen.findByRole("form", { name: "Sign in to One CommandCenter" })).toBeTruthy();
  });

  it("shows each private item's status, and checks in, undoes a check-out and reverts edits from the list", async () => {
    const { api, created } = fakeServer();
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); await api.crCheckout("Finance/Invoice intake.flow.json"); });
    render(<App api={api} />);
    fireEvent.click(await within(await screen.findByRole("tree", { name: "Folders" })).findByText("Finance"));   // 13 Nov 2026: folders are chosen in the tree
    fireEvent.click(await within(screen.getByRole("tree", { name: "Folders" })).findByText("Invoices"));
    const intake = (await screen.findByRole("button", { name: "Invoice intake" })).closest("tr")!;
    await waitFor(() => expect(within(intake).getByText("Checked out")).toBeTruthy());
    const approve = screen.getByRole("button", { name: "Approve" }).closest("tr")!;
    expect(within(approve).getByText("New")).toBeTruthy();   // never checked in
    // two ticked items check in together, with one comment
    fireEvent.click(within(intake).getByRole("checkbox"));
    fireEvent.click(within(approve).getByRole("checkbox"));
    fireEvent.click(within(screen.getByRole("toolbar", { name: "Selected items" })).getByRole("button", { name: "Check in…" }));
    const dialog = await screen.findByRole("dialog", { name: "Check in 2 items" });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Check in" })); });
    expect((created as Record<string, unknown>[]).filter((c) => "checkin" in c).map((c) => (c as { checkin: { local: string } }).checkin.local))
      .toEqual(["Finance/Invoices/Invoice intake.flow.json", "Finance/Invoices/Approve.process.json"]);
    fireEvent.click(screen.getByRole("button", { name: "Clear selection" }));
    // a row's menu: Undo check-out asks first
    fireEvent.keyDown(within(intake).getByRole("button", { name: "Actions for Invoice intake" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Undo check-out…" }));
    const ask = await screen.findByRole("dialog", { name: "Undo check-out of Finance/Invoices/Invoice intake.flow.json?" });
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Undo check-out" })); });
    expect(created).toContainEqual({ undo: "Finance/Invoice intake.flow.json" });
  });

  it("reverts edits to a checked-out agent after asking", async () => {
    const { api, created, setEdited } = fakeServer();
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); await api.crCheckout("Finance/Invoice intake.flow.json"); });
    setEdited(true);
    render(<App api={api} />);
    fireEvent.click(await within(await screen.findByRole("tree", { name: "Folders" })).findByText("Finance"));   // 13 Nov 2026: folders are chosen in the tree
    fireEvent.click(await within(screen.getByRole("tree", { name: "Folders" })).findByText("Invoices"));
    const intake = (await screen.findByRole("button", { name: "Invoice intake" })).closest("tr")!;
    await waitFor(() => expect(within(intake).getByText("Checked out · edited")).toBeTruthy());
    fireEvent.keyDown(within(intake).getByRole("button", { name: "Actions for Invoice intake" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Revert edits…" }));
    const ask = await screen.findByRole("dialog", { name: "Revert edits to Finance/Invoices/Invoice intake.flow.json?" });
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Revert edits" })); });
    expect(created).toContainEqual({ revert: "Finance/Invoices/Invoice intake.flow.json" });
    await waitFor(() => expect(within(screen.getByRole("button", { name: "Invoice intake" }).closest("tr")!).getByText("Checked out")).toBeTruthy());
  });

  it("checks the open agent in, signing in first and saving unsaved changes", async () => {
    const { api, created } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    addFromLibrary(/^Core/, "Comment");
    fireEvent.click(screen.getByRole("button", { name: "Check in" }));
    let dialog = await screen.findByRole("dialog", { name: "Check in Invoice intake" });
    fireEvent.change(within(dialog).getByLabelText("User name"), { target: { value: "ravi" } });
    fireEvent.change(within(dialog).getByLabelText("Password"), { target: { value: "letmein" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Sign in" })); });
    dialog = screen.getByRole("dialog", { name: "Check in Invoice intake" });
    expect(within(dialog).getByText(/as ravi/)).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("What changed"), { target: { value: "Adds a note" } });
    fireEvent.click(within(dialog).getByRole("checkbox", { name: /Make this the live version/ }));
    // the review of the agents it runs (Review dependencies): a new one goes in with it, first
    const review = within(dialog).getByRole("group", { name: "Agents it runs" });
    const lookup = within(review).getByRole("checkbox") as HTMLInputElement;
    expect(lookup.checked && lookup.disabled).toBe(true);
    expect(review.textContent).toContain("New: checked in with it");
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Check in" })); });
    const order = created.map((c: any) => c.saved ? "saved" : c.checkin ? "checkin:" + c.checkin.local : "").filter(Boolean);
    expect(order).toEqual(["checkin:Finance/lookup.flow.json", "saved", "checkin:Finance/Invoices/Invoice intake.flow.json"]);   // the agent it runs first; saved before its own check-in
    expect(created).toContainEqual({ checkin: { local: "Finance/Invoices/Invoice intake.flow.json", comment: "Adds a note", production: true } });
    expect(await screen.findByText(/Checked in .*Invoice intake v3/)).toBeTruthy();
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("greys out going live, with the reason, for someone who may not replace a live version", async () => {
    const { api, routes, created } = fakeServer();
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); });
    routes["GET cr/status"] = () => ({ connected: true, url: "http://cc.example:8720", user: { username: "ravi", may_replace_live: false } });
    render(<App api={api} />);
    await openIntake();
    fireEvent.click(screen.getByRole("button", { name: "Check in" }));
    const dialog = await screen.findByRole("dialog", { name: "Check in Invoice intake" });
    const box = within(dialog).getByRole("checkbox", { name: /Make this the live version/ }) as HTMLInputElement;
    expect(box.disabled).toBe(true);
    expect(within(dialog).getByText(/Your role may not replace a live version/)).toBeTruthy();
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Check in" })); });
    expect(created.filter((c: any) => c.checkin).every((c: any) => c.checkin.production === false)).toBe(true);
  });

  it("suggests What changed from the step diff, sending names only, and leaves it editable (Phase 4.4)", async () => {
    const { api, routes, created } = fakeServer();
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); await api.crCheckout("Finance/Invoice intake.flow.json"); });
    routes["GET assistant/describe-change"] = () => ({ available: true, via: "cc" });
    // the latest checked-in version opened a fixed file; the copy opens the workbook given as input
    routes["GET cr/version"] = () => ({ path: "Finance/Invoice intake.flow.json", version: 2, flow: { kind: "TaskBot", id: "invoice_intake", name: "Invoice intake",
      variables: [{ name: "workbook", type: "File", direction: "input" }],
      steps: [{ id: "open", action: "ooa.excel/open", args: { path: "C:/old/secret-book.xlsx" } }, { id: "loop", action: "core/loop", children: [{ id: "log", action: "core/log", args: { message: "row" } }] }] } });
    let asked: any = null;
    routes["POST assistant/describe-change"] = (b) => { asked = b; return { note: "Opens the workbook given as input instead of a fixed file.", via: "cc" }; };
    render(<App api={api} />);
    await openIntake();
    fireEvent.click(screen.getByRole("button", { name: "Check in" }));
    const dialog = await screen.findByRole("dialog", { name: "Check in Invoice intake" });
    const suggest = await within(dialog).findByRole("button", { name: "Suggest" });
    expect(asked).toBeNull();   // nothing is sent until the click
    await act(async () => { fireEvent.click(suggest); });
    const box = within(dialog).getByLabelText("What changed") as HTMLInputElement;
    await waitFor(() => expect(box.value).toBe("Opens the workbook given as input instead of a fixed file."));
    expect(asked).toMatchObject({ agent: "Invoice intake", first: false, variables: [], settings: [] });
    expect(asked.steps).toContainEqual({ change: "changed", name: "Open workbook", action: "ooa.excel/open", fields: ["path"] });
    const sent = JSON.stringify(asked);
    for (const value of ["C:/old/secret-book.xlsx", "$workbook", "\"row\""]) expect(sent).not.toContain(value);   // names only, never values
    fireEvent.change(box, { target: { value: "Opens the workbook from the input" } });   // still the person's to edit
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Check in" })); });
    expect(created).toContainEqual({ checkin: expect.objectContaining({ local: "Finance/Invoices/Invoice intake.flow.json", comment: "Opens the workbook from the input" }) });
  });

  it("offers no Suggest when no model may be used, with the reason on hover (Phase 4.4)", async () => {
    const { api, routes } = fakeServer();
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); });
    let asked = false;
    routes["GET assistant/describe-change"] = () => ({ available: false, reason: "AI is switched off in One CommandCenter (Manage > Settings > AI).", via: "cc" });
    routes["POST assistant/describe-change"] = () => { asked = true; return { note: "x" }; };
    render(<App api={api} />);
    await openIntake();
    fireEvent.click(screen.getByRole("button", { name: "Check in" }));
    const dialog = await screen.findByRole("dialog", { name: "Check in Invoice intake" });
    const why = await within(dialog).findByRole("note", { name: /^Suggest is not offered/ });
    expect(why.getAttribute("title")).toBe("AI is switched off in One CommandCenter (Manage > Settings > AI).");
    expect(within(dialog).queryByRole("button", { name: "Suggest" })).toBeNull();
    expect(asked).toBe(false);
  });

  it("resizes the side panels with the arrow keys and remembers the size; a double-click puts it back", async () => {
    render(<App api={fakeServer().api} />);
    const folders = await screen.findByRole("separator", { name: "Resize the folders panel" });
    fireEvent.keyDown(folders, { key: "End" });
    expect((screen.getByRole("complementary", { name: "Folders" }) as HTMLElement).style.flex).toBe("0 0 520px");
    await openIntake();
    const actions = screen.getByRole("separator", { name: "Resize the actions panel" });
    fireEvent.keyDown(actions, { key: "Home" });
    fireEvent.keyDown(actions, { key: "ArrowRight" });
    expect(screen.getByRole("complementary", { name: "Actions" }).style.width).toBe("216px");
    expect(localStorage.getItem("ooa.studio.size.actions")).toBe("216");
    const details = screen.getByRole("separator", { name: "Resize the details panel" });
    fireEvent.keyDown(details, { key: "Home" });
    fireEvent.keyDown(details, { key: "ArrowLeft" });   // the details panel is on the right: left makes it wider
    expect(screen.getByRole("complementary", { name: "Properties, variables and triggers" }).style.width).toBe("276px");
    fireEvent.doubleClick(details);
    expect(screen.getByRole("complementary", { name: "Properties, variables and triggers" }).style.width).toBe("");
  });

  it("puts the output panel at the bottom, on the right or floating, and minimises it to a bar", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    const wrap = () => steps.closest(".st-agent-wrap")!;
    expect(wrap().className).toContain("is-out-bottom");
    fireEvent.keyDown(screen.getByRole("separator", { name: "Resize the output panel" }), { key: "Home" });
    expect(screen.getByRole("region", { name: "Output" }).style.height).toBe("120px");
    fireEvent.change(screen.getByLabelText("Place the output panel"), { target: { value: "right" } });
    expect(wrap().className).toContain("is-out-right");
    expect(screen.getByRole("separator", { name: "Resize the output panel" }).getAttribute("aria-orientation")).toBe("vertical");
    fireEvent.change(screen.getByLabelText("Place the output panel"), { target: { value: "float" } });
    expect(wrap().className).toContain("is-out-float");
    expect(screen.queryByRole("separator", { name: "Resize the output panel" })).toBeNull();   // a floating panel is resized at its corner
    expect(screen.getByTitle("Drag to move the output panel")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Minimise" }));
    const bar = screen.getByRole("region", { name: "Output" });
    expect(within(bar).queryByRole("tab")).toBeNull();
    fireEvent.click(within(bar).getByRole("button", { name: "Show output" }));
    expect(screen.getByRole("tab", { name: /Run output/ })).toBeTruthy();
    expect(wrap().className).toContain("is-out-float");   // back where it was
  });

  it("has one light theme, and the Keyboard shortcuts on the top bar", async () => {
    render(<App api={fakeServer().api} />);
    expect(document.documentElement.dataset.theme).toBeUndefined();   // no theme switch since 27 Nov 2026
    expect(screen.queryByRole("button", { name: "Theme" })).toBeNull();
    fireEvent.click(await screen.findByRole("button", { name: "Keyboard shortcuts" }));
    // the Keyboard shortcuts dialog, with the switch for single-key shortcuts
    const d = await screen.findByRole("dialog", { name: "Keyboard shortcuts" });
    expect(within(within(d).getByRole("region", { name: "Run and debug" })).getByText("F10")).toBeTruthy();
    fireEvent.click(within(d).getByRole("checkbox", { name: /Single-key shortcuts/ }));
    expect(localStorage.getItem("ooa.studio.display.singleKeys")).toBe("false");
  });

  it("asks which window to record in: browser tabs, application windows, and browsers that are not connected", async () => {
    const { api, created, setWindows } = fakeServer();
    setWindows([
      { source: "browser", title: "Search - Firefox tab", url: "https://www.example.com/search", browser: "firefox", tab_id: 1, connector: true },
      { source: "browser", title: "Google", url: "https://www.google.com/", browser: "edge", endpoint: "http://127.0.0.1:9222" },
      { source: "application", title: "Untitled - Notepad", process: "notepad", browser: "" },
      { source: "application", title: "OneAgentStudio - Google Chrome", process: "chrome", browser: "chrome" },
      { source: "application", title: "Guide.pdf - Personal - Microsoft Edge", process: "msedge", browser: "edge" },
      { source: "application", title: "Google - Microsoft​ Edge", process: "msedge", browser: "edge" },   // the agents' window: its tab is listed
      { source: "application", title: "Sticky Notes", process: "ApplicationFrameHost", browser: "" },   // a Store app's frame and its program
      { source: "application", title: "Sticky Notes", process: "Microsoft.Notes", browser: "" },
    ]);
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Open workbook"));
    fireEvent.click(within(steps).getByRole("button", { name: /Record/ }));
    let where = await screen.findByRole("dialog", { name: "Record in which window?" });
    expect(within(within(where).getByRole("group", { name: "Mozilla Firefox" })).getByRole("button", { name: /Search - Firefox tab/ })).toBeTruthy();
    expect(within(within(where).getByRole("group", { name: "Microsoft Edge (opened by agents)" })).getByRole("button", { name: /Google/ })).toBeTruthy();
    const apps = within(where).getByRole("group", { name: "Applications" });
    expect(within(apps).getAllByRole("button").map((b) => b.querySelector("strong")!.textContent)).toEqual(["Untitled - Notepad", "Sticky Notes"]);   // not Studio, not browsers; a Store app once
    expect(within(apps).getByRole("button", { name: /Sticky Notes/ }).textContent).toContain("Microsoft.Notes");
    expect(within(within(where).getByRole("group", { name: "Browser windows" })).getAllByRole("button")).toHaveLength(1);   // the agents' window is not offered twice
    // a browser Studio cannot reach: how to connect it, or a new recording window, or record it as an application
    fireEvent.click(within(within(where).getByRole("group", { name: "Browser windows" })).getByRole("button", { name: /Guide.pdf/ }));
    expect(within(where).getByRole("status").textContent).toContain("Microsoft Edge is not connected to OneAgentStudio");
    fireEvent.click(within(where).getByRole("button", { name: "Record a page in a new Microsoft Edge window…" }));
    expect((within(where).getByLabelText("Browser") as HTMLSelectElement).value).toBe("edge");
    // Refresh reads the windows again
    setWindows([{ source: "application", title: "Calculator", process: "CalculatorApp", browser: "" }]);
    await act(async () => { fireEvent.click(within(where).getByRole("button", { name: "Refresh" })); });
    expect(within(within(where).getByRole("group", { name: "Applications" })).getByRole("button", { name: /Calculator/ })).toBeTruthy();
    // an application window: only that window is recorded
    await act(async () => { fireEvent.click(within(where).getByRole("button", { name: /Calculator/ })); });
    expect(created).toContainEqual({ record: { target: "desktop", window_title: "Calculator", process: "CalculatorApp" } });
    expect(await screen.findByText(/Added 1 recorded steps/)).toBeTruthy();
    // a tab of the browser agents keep open: recorded in place, by its title and address
    setWindows([{ source: "browser", title: "Google", url: "https://www.google.com/", browser: "edge", endpoint: "http://127.0.0.1:9222" }]);
    fireEvent.click(within(steps).getByRole("button", { name: /Record/ }));
    where = await screen.findByRole("dialog", { name: "Record in which window?" });
    await act(async () => { fireEvent.click(within(where).getByRole("button", { name: /Google/ })); });
    expect(created).toContainEqual({ record: { endpoint: "http://127.0.0.1:9222", tab_title: "Google", tab_url: "https://www.google.com/", browser: "edge" } });
  });

  it("has a status bar: One CommandCenter, the workspace, unsaved items, the agent's problems (to the Problems tab) and where runs go (Phase 1.5)", async () => {
    const { api } = fakeServer();
    render(<App api={api} />);
    const bar = await screen.findByRole("contentinfo", { name: "Status bar" });
    expect(bar.textContent).toContain("One CommandCenter: not connected");
    await waitFor(() => expect(bar.textContent).toContain("C:/ws"));   // the workspace folder the server reports
    expect(bar.textContent).toContain("All saved");
    expect(bar.textContent).toContain("Runs on: this computer");
    expect(within(bar).queryByRole("button")).toBeNull();   // no agent open: no problem count
    const steps = await openIntake();
    expect(within(bar).getByRole("button", { name: "Not checked. Open the Problems tab" })).toBeTruthy();
    // an unsaved change counts, and names the item on hover
    fireEvent.click(stepButton(steps, "Open workbook"));
    fireEvent.keyDown(stepButton(steps, "Open workbook"), { key: "Delete" });
    expect(within(bar).getByText("1 unsaved").getAttribute("title")).toBe("Unsaved: Invoice intake");
    // a check finds a problem; with the Output panel folded, the count opens it at the Problems tab
    fireEvent.click(screen.getByRole("button", { name: "Check now" }));
    const count = await within(bar).findByRole("button", { name: "1 error. Open the Problems tab" });
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Run output" }));
    fireEvent.click(screen.getByRole("button", { name: "Minimise" }));
    expect(screen.queryByRole("tab", { name: /^Problems/ })).toBeNull();
    fireEvent.click(count);
    expect(screen.getByRole("tab", { name: /^Problems/ }).getAttribute("aria-selected")).toBe("true");
    // signed in: the user is named
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); });
    cleanup();
    render(<App api={api} />);
    await waitFor(() => expect(screen.getByRole("contentinfo", { name: "Status bar" }).textContent).toContain("One CommandCenter: connected as ravi"));
  });

  it("Check now adds code analysis: rule chips, a filter, counts per severity, and errors and warnings apart in the status bar (Phase 2.8)", async () => {
    const { api, routes, created } = fakeServer();
    routes["POST cr/analyze"] = (b) => { created.push({ analyzed: b.path }); return { signed_in: false, policy: "Default code analysis", violations: [
      { rule: "require_description", severity: "warning", step: null, message: "The agent has no description" },
      { rule: "empty_catch", severity: "warning", step: "loop", message: "A Catch block does nothing" }] }; };
    render(<App api={api} />);
    await openIntake();
    fireEvent.click(screen.getByRole("button", { name: "Check now" }));
    const bar = screen.getByRole("contentinfo", { name: "Status bar" });
    expect(await within(bar).findByRole("button", { name: "1 error, 2 warnings. Open the Problems tab" })).toBeTruthy();
    expect(created).toContainEqual({ analyzed: "Finance/Invoices/Invoice intake.flow.json" });
    const panel = screen.getByRole("region", { name: "Problems" });
    expect(within(panel).getByText("Default rules: not signed in")).toBeTruthy();
    const chip = within(panel).getByRole("link", { name: "Empty catch" });
    expect(chip.getAttribute("href")).toMatch(/\/go\?k=rule%3Aempty_catch&/);
    expect(within(panel).getByLabelText("Problems by severity").textContent).toContain("2 warnings");
    fireEvent.change(within(panel).getByLabelText("Show severity"), { target: { value: "error" } });
    expect(within(panel).getAllByRole("listitem")).toHaveLength(1);
    expect(within(panel).getByText(/Choose the workbook to open/)).toBeTruthy();
    fireEvent.change(within(panel).getByLabelText("Show severity"), { target: { value: "all" } });
    fireEvent.change(within(panel).getByLabelText("Show rule"), { target: { value: "empty_catch" } });
    expect(within(panel).getAllByRole("listitem")).toHaveLength(1);
    expect(within(panel).getByRole("button", { name: /^Go to line/ })).toBeTruthy();
    fireEvent.change(within(panel).getByLabelText("Show rule"), { target: { value: "all" } });
    fireEvent.change(within(panel).getByLabelText("Search problems"), { target: { value: "description" } });
    expect(within(panel).getAllByRole("listitem")).toHaveLength(1);
    expect(within(panel).getByText("1 of 3 shown")).toBeTruthy();
  });

  it("shows no status bar inside the console, which has its own top bar (Phase 1.5)", async () => {
    render(<App api={fakeServer().api} embedded={{ onPublic: () => {}, onEditing: () => {} }} />);
    await screen.findByRole("tree", { name: "Folders" });
    expect(screen.queryByRole("contentinfo", { name: "Status bar" })).toBeNull();
  });

  it("Run to here debugs with a one-time breakpoint on the step, not kept in the agent's breakpoints (Phase 1.6)", async () => {
    const { api, runs } = fakeServer();
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.contextMenu(stepButton(steps, "Loop"));
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^Run to here/ }));
    const dialog = await screen.findByRole("dialog", { name: "Debug Invoice intake" });   // the agent has an input
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Debug" })); });
    expect(runs[0]).toMatchObject({ debug: true, run_to: "loop", breakpoints: [], stopAtStart: false });
    expect(await screen.findByText("Stopped at a step", {}, { timeout: 3000 })).toBeTruthy();
    expect(stepButton(steps, "Loop").querySelector(".st-bp")).toBeNull();   // not one of the agent's breakpoints
    // a plain Debug afterwards has no Run to here
    await act(async () => { fireEvent.keyDown(window, { key: "F5" }); });
    expect(await screen.findByText("Run finished", {}, { timeout: 3000 })).toBeTruthy();
    fireEvent.keyDown(window, { key: "F5" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("dialog", { name: "Debug Invoice intake" })).getByRole("button", { name: "Debug" })); });
    expect(runs[runs.length - 1].run_to).toBeUndefined();
  });

  it("has a Timing tab: each step's runs, total and average, the slowest first; a click goes to the step (Phase 1.6)", async () => {
    const { api, routes } = fakeServer();
    let polls = 0;
    routes["GET runs/run_0123456789abcdef"] = () => ++polls < 2 ? { run_id: "x", state: "running", elapsed_ms: 5, events: [] }
      : { run_id: "x", state: "success", elapsed_ms: 60, result: { status: "success", outputs: {}, error: null }, events: polls > 2 ? [] : [
        { seq: 1, type: "step.finished", stepId: "open", data: { durationMs: 4 } },
        { seq: 2, type: "step.finished", stepId: "log", data: { durationMs: 10 } },
        { seq: 3, type: "step.finished", stepId: "log", data: { durationMs: 1500 } },
        { seq: 4, type: "step.finished", stepId: "loop", data: { durationMs: 1520 } },
        { seq: 5, type: "step.failed", stepId: "open", data: { code: "X" } }] };
    render(<App api={api} />);
    const steps = await openIntake();
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Timing" }));
    expect(screen.getByText(/Run or debug the agent/)).toBeTruthy();
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Run output" }));
    fireEvent.click(screen.getAllByRole("button", { name: "Run" }).find((b) => !b.closest("nav"))!);
    await act(async () => { fireEvent.click(within(await screen.findByRole("dialog", { name: "Run Invoice intake" })).getByRole("button", { name: "Run" })); });
    expect(await screen.findByText("Finished", {}, { timeout: 3000 })).toBeTruthy();
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Timing" }));
    const table = screen.getByRole("table", { name: "Step timings" });
    const rows = within(table).getAllByRole("row").slice(1).map((r) => [...r.querySelectorAll("td")].map((td) => td.textContent));
    expect(rows).toEqual([
      ["Line 2 Loop", "1", "1.52 s", "1.52 s"],
      ["Line 3 Write to log", "2", "1.51 s", "755 ms"],
      ["Line 1 Open workbook", "1", "4 ms", "4 ms"]]);   // a failed step has no time
    fireEvent.click(within(table).getByRole("button", { name: "Line 3 Write to log" }));
    expect(stepButton(steps, "Write to log").classList.contains("is-selected")).toBe(true);
  });

  it("shows a folder's README.md above its list, folded or switched off as last left (Phase 1.9)", async () => {
    const { api, items, tree } = fakeServer();
    const invoices = (tree.children[0] as any).children[0];
    invoices.children.push({ name: "README.md", path: "Finance/Invoices/README.md", type: "file", modified: "2026-10-28T09:12:00Z" });
    items["Finance/Invoices/README.md"] = { type: "file", text: "# Invoices\n\nAgents that **read** invoices.\n\n- Intake\n- Check\n\n[Guide](https://example.com/guide) and [bad](javascript:alert(1))" };
    render(<App api={api} />);
    await goToFolder("Finance");
    expect(screen.queryByRole("region", { name: "README of this folder" })).toBeNull();   // Finance has none
    expect(screen.queryByRole("switch", { name: "Show the folder README" })).toBeNull();
    await goToFolder("Invoices");
    const readme = await screen.findByRole("region", { name: "README of this folder" });
    expect(await within(readme).findByRole("heading", { name: "Invoices" })).toBeTruthy();
    expect(within(readme).getByText("read").tagName).toBe("STRONG");
    expect(within(readme).getAllByRole("listitem").map((li) => li.textContent)).toEqual(["Intake", "Check"]);
    expect(within(readme).getByRole("link", { name: "Guide" }).getAttribute("href")).toBe("https://example.com/guide");
    expect(within(readme).queryByRole("link", { name: "bad" })).toBeNull();   // only http, https and mailto become links
    // folded from its header, and remembered
    fireEvent.click(within(readme).getByRole("button", { name: "README.md" }));
    expect(within(readme).getByRole("button", { name: "README.md" }).getAttribute("aria-expanded")).toBe("false");
    expect(within(readme).queryByRole("heading", { name: "Invoices" })).toBeNull();
    expect(localStorage.getItem("ooa.studio.folder.readme.folded")).toBe("true");
    // switched off, and back on, from the list tools
    const on = screen.getByRole("switch", { name: "Show the folder README" }) as HTMLInputElement;
    expect(on.checked).toBe(true);
    fireEvent.click(on);
    expect(screen.queryByRole("region", { name: "README of this folder" })).toBeNull();
    expect(localStorage.getItem("ooa.studio.folder.readme")).toBe("false");
    fireEvent.click(on);
    expect(await screen.findByRole("region", { name: "README of this folder" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Turn off folder READMEs" }));
    expect(on.checked).toBe(false);
  });

  it("has Help > What's new, newest first, with a dot on Help until it is seen (Phase 1.9)", async () => {
    const { api, routes } = fakeServer();
    routes["GET whats-new"] = () => ({ entries: [
      { date: "2026-11-20", title: "Older thing", text: "Was added before.", doc: "user-guide/02-studio-basics" },
      { date: "2026-12-03", title: "Command palette", text: "Press Ctrl+Shift+P.", doc: "user-guide/02-studio-basics" }] });
    localStorage.setItem("ooa.studio.whatsnew.seen", JSON.stringify("2026-11-25"));
    render(<App api={api} />);
    const help = await screen.findByRole("button", { name: "Help, What's new has new entries" });
    expect(help.querySelector(".st-news-dot")).toBeTruthy();
    fireEvent.keyDown(help, { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /What's new/ }));
    const d = await screen.findByRole("dialog", { name: "What's new" });
    const entries = within(d).getAllByRole("listitem");
    expect(entries.map((e) => e.querySelector("strong")?.textContent)).toEqual(["Command palette", "Older thing"]);
    expect(within(entries[0]).getByText("New")).toBeTruthy();   // newer than the last date seen
    expect(within(entries[1]).queryByText("New")).toBeNull();
    expect(within(entries[0]).getByRole("link", { name: "Read more about Command palette" }).getAttribute("href")).toMatch(/\/user-guide\/studio-basics$/);
    expect(localStorage.getItem("ooa.studio.whatsnew.seen")).toBe(JSON.stringify("2026-12-03"));
    fireEvent.click(within(d).getAllByRole("button", { name: "Close" }).at(-1)!);
    expect(screen.getByRole("button", { name: "Help" }).querySelector(".st-news-dot")).toBeNull();
  });

  it("shows skeleton rows while the workspace loads, and the error with Retry when it fails (Phase 1.10)", async () => {
    const { api, routes } = fakeServer();
    const tree = routes["GET tree"];
    let fails = true;
    routes["GET tree"] = (b) => { if (fails) throw Object.assign(new Error("x"), { api: { code: "WORKSPACE.UNREADABLE", message: "The folder cannot be read" } }); return tree(b); };
    render(<App api={api} />);
    const skeleton = screen.getByRole("region", { name: "Loading the workspace" });
    expect(skeleton.getAttribute("aria-busy")).toBe("true");
    expect(screen.queryByText("Loading the workspace…")).toBeNull();
    expect((await screen.findByRole("alert")).textContent).toMatch(/The workspace could not be loaded\. The folder cannot be read/);
    expect(screen.queryByRole("region", { name: "Loading the workspace" })).toBeNull();
    fails = false;
    fireEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByRole("tree", { name: "Folders" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Retry" })).toBeNull();
  });

  it("reopens the items left open, read-only with a Loading bar until toolkits and checks are ready (Phase 1.10)", async () => {
    const first = render(<App api={fakeServer().api} />);
    await openIntake();
    await waitFor(() => expect(JSON.parse(localStorage.getItem("ooa.studio.tabs.open")!)).toEqual(["Finance/Invoices/Invoice intake.flow.json"]));
    first.unmount();

    const { api } = fakeServer();
    let release!: () => void;
    const gate = new Promise<void>((r) => { release = r; });
    const packages = api.packages.bind(api);
    api.packages = async () => { await gate; return packages(); };
    render(<App api={api} />);
    expect((await screen.findByRole("tab", { name: "Invoice intake" })).getAttribute("aria-selected")).toBe("true");
    const steps = await screen.findByRole("region", { name: "Agent steps" });
    expect((await screen.findByText(/Invoice intake is read-only until its toolkits and checks are ready/)).getAttribute("role")).toBe("status");
    expect((screen.getByRole("button", { name: "Save" }) as HTMLButtonElement).disabled).toBe(true);
    // before the toolkits load, the steps show without their names; a change is refused, as on a clone
    const cards = () => within(steps).getAllByRole("button").filter((x) => x.classList.contains("st-step"));
    const before = stepNames(steps);
    drag(cards()[0], cards()[2]);
    expect(stepNames(steps)).toEqual(before);
    expect(screen.getByText(/Invoice intake is still loading/)).toBeTruthy();
    await act(async () => { release(); });
    await waitFor(() => expect(screen.queryByText(/read-only until its toolkits/)).toBeNull());
    expect((screen.getByRole("button", { name: "Save" }) as HTMLButtonElement).disabled).toBe(false);
    expect(screen.getByRole("button", { name: /1 error\. Open the Problems tab/ })).toBeTruthy();   // its check at start
    drag(stepButton(steps, "Open workbook"), stepButton(steps, "Write to log"));
    expect(stepNames(steps)).toEqual(["Loop", "Write to log", "Open workbook"]);
  });

  it("does not reopen items inside the console, nor items no longer in the workspace (Phase 1.10)", async () => {
    localStorage.setItem("ooa.studio.tabs.open", JSON.stringify(["Finance/Invoices/Invoice intake.flow.json"]));
    const embedded = render(<App api={fakeServer().api} embedded={{ onPublic: () => {}, onEditing: () => {} }} />);
    expect(await screen.findByRole("tree", { name: "Folders" })).toBeTruthy();
    expect(screen.queryByRole("tab", { name: "Invoice intake" })).toBeNull();
    embedded.unmount();
    localStorage.setItem("ooa.studio.tabs.open", JSON.stringify(["Finance/Gone.flow.json"]));
    render(<App api={fakeServer().api} />);
    expect(await screen.findByRole("tree", { name: "Folders" })).toBeTruthy();
    await waitFor(() => expect(localStorage.getItem("ooa.studio.tabs.open")).toBe("[]"));
    expect(screen.queryByRole("tablist", { name: "Open items" })).toBeNull();
  });

  it("switches the step list between Comfortable and Compact from More and Ctrl+Alt+D, remembered per person (Phase 2.1)", async () => {
    const first = render(<App api={fakeServer().api} />);
    let steps = await openIntake();
    const wrap = () => steps.closest(".st-agent-wrap")!;
    expect(wrap().classList.contains("is-compact")).toBe(false);
    // the More menu's Step list is in the command palette too
    fireEvent.click(stepButton(steps, "Loop"));
    fireEvent.keyDown(stepButton(steps, "Loop"), { key: "P", ctrlKey: true, shiftKey: true });
    const box = within(await screen.findByRole("dialog", { name: "Commands" })).getByRole("combobox", { name: "Find a command" });
    fireEvent.change(box, { target: { value: "step list: compact" } });
    fireEvent.keyDown(box, { key: "Enter" });
    await waitFor(() => expect(wrap().classList.contains("is-compact")).toBe(true));
    expect(localStorage.getItem("ooa.studio.editor.density")).toBe('"compact"');
    // the key switches back and forth, but not while typing in a text field
    fireEvent.keyDown(document.body, { key: "d", ctrlKey: true, altKey: true });
    expect(wrap().classList.contains("is-compact")).toBe(false);
    fireEvent.keyDown(screen.getByLabelText("Search actions"), { key: "d", ctrlKey: true, altKey: true });
    expect(wrap().classList.contains("is-compact")).toBe(false);
    fireEvent.keyDown(document.body, { key: "d", ctrlKey: true, altKey: true });
    expect(wrap().classList.contains("is-compact")).toBe(true);
    // the indent follows the density through a CSS variable, not a number in the row
    expect((steps.querySelector(".st-guides") as HTMLElement).style.width).toBe("calc(0 * var(--st-indent))");
    first.unmount();
    render(<App api={fakeServer().api} />);
    steps = await openIntake();
    expect(wrap().classList.contains("is-compact")).toBe(true);
  });

  it("shows a step's inputs as pills, closes blocks with an End row, and hides an empty Else until Add Else (Phase 2.2)", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    // pills: the input's name, then its value; the text form for screen readers and the tooltip
    const open = stepButton(steps, "Open workbook");
    const pill = open.querySelector(".st-sum-pill")!;
    expect(pill.querySelector(".st-sum-k")!.textContent).toBe("path");
    expect(pill.querySelector(".st-sum-v")!.textContent).toBe("$workbook");
    expect(pill.getAttribute("aria-hidden")).toBe("true");
    expect(open.querySelector(".st-sum-pills")!.getAttribute("title")).toBe("path: $workbook");
    expect(open.querySelector(".ui-sr")!.textContent).toBe("path: $workbook");
    // the End row: not a step (no line, not in the step list's order), out of the Tab order; a click selects the block
    const end = within(steps).getByRole("button", { name: "End Loop: the end of the block on line 2. Selects the block." });
    expect(end.getAttribute("tabindex")).toBe("-1");
    expect(stepNames(steps)).toEqual(["Open workbook", "Loop", "Write to log"]);
    fireEvent.click(end);
    expect(stepButton(steps, "Loop").getAttribute("aria-pressed")).toBe("true");
    // a new If keeps an empty Else in the file, but it is not drawn; the If's menu shows it, selected
    fireEvent.click(stepButton(steps, "Open workbook"));
    const search = screen.getByLabelText("Search actions");
    fireEvent.change(search, { target: { value: "if" } });
    fireEvent.keyDown(search, { key: "Enter" });
    expect(stepNames(steps)).toEqual(["Open workbook", "If", "Loop", "Write to log"]);
    expect(within(steps).queryByRole("button", { name: "Else" })).toBeNull();
    expect(within(steps).getByRole("button", { name: /^End If: the end of the block on line 2/ })).toBeTruthy();
    fireEvent.contextMenu(stepButton(steps, "If"));
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: /^Add Else/ }));
    const elseRow = await within(steps).findByRole("button", { name: "Else" });
    expect(elseRow.getAttribute("aria-pressed")).toBe("true");
    // an action picked now goes into the Else, which then stays
    fireEvent.change(search, { target: { value: "write to log" } });
    fireEvent.keyDown(search, { key: "Enter" });
    expect(stepNames(steps)).toEqual(["Open workbook", "If", "Write to log", "Loop", "Write to log"]);
    fireEvent.click(stepButton(steps, "Open workbook"));
    expect(within(steps).getByRole("button", { name: "Else" })).toBeTruthy();
  });

  it("edits the selected step's empty required inputs on its card, saved with undo, and sends the rest to Details (Phase 2.3)", async () => {
    const srv = fakeServer();
    const packages = srv.routes["GET packages"];
    srv.routes["GET packages"] = (b) => {
      const r = packages(b) as any;
      r.packages.find((p: any) => p.id === "ooa.excel").actions[0].inputs = { required: ["path", "sheet", "password"],
        properties: { path: { "x-ooa-type": "File" }, sheet: { "x-ooa-type": "String", "x-ooa-label": "Sheet" }, password: { "x-ooa-type": "Credential", "x-ooa-label": "Password" } } };
      return r;
    };
    render(<App api={srv.api} />);
    const steps = await openIntake();
    fireEvent.click(stepButton(steps, "Loop"));
    expect(within(steps).queryByRole("group", { name: /^Required settings/ })).toBeNull();   // only on the selected step
    fireEvent.click(stepButton(steps, "Open workbook"));
    const card = within(steps).getByRole("group", { name: "Required settings of line 1" });
    // path is filled already; Sheet is typed here, Password (a credential) is set in Details
    const sheet = within(card).getByLabelText("Sheet *");
    fireEvent.change(sheet, { target: { value: "Data" } });
    fireEvent.keyDown(sheet, { key: "Enter" });
    await waitFor(() => expect(within(card).queryByLabelText("Sheet *")).toBeNull());
    expect(stepButton(steps, "Open workbook").querySelector(".st-sum-pills")!.getAttribute("title")).toBe("path: $workbook · sheet: Data");
    fireEvent.click(screen.getByRole("button", { name: "Undo" }));
    expect(within(steps).getByRole("group", { name: "Required settings of line 1" })).toBeTruthy();
    expect(within(steps).getByLabelText("Sheet *")).toBeTruthy();
    fireEvent.click(within(steps).getByRole("button", { name: "Set Password in Details" }));
    const details = screen.getByRole("complementary", { name: /Properties, variables and triggers/ });
    await waitFor(() => expect(details.contains(document.activeElement)).toBe(true));
  });

  it("zooms the steps 80-150 % with the zoom box and Ctrl+= / Ctrl+- / Ctrl+0 in the editor, remembered (Phase 2.4)", async () => {
    render(<App api={fakeServer().api} />);
    const steps = await openIntake();
    const wrap = steps.closest(".st-agent-wrap") as HTMLElement;
    const box = within(steps).getByRole("combobox", { name: "Zoom the steps" }) as HTMLSelectElement;
    const zoom = () => wrap.style.getPropertyValue("--st-zoom");
    expect(zoom()).toBe("1");
    const press = (el: Element, k: string) => fireEvent.keyDown(el, { key: k, ctrlKey: true });
    press(stepButton(steps, "Loop"), "=");
    expect(zoom()).toBe("1.1");
    expect(box.value).toBe("1.1");
    expect(localStorage.getItem("ooa.studio.editor.zoom")).toBe("1.1");
    press(stepButton(steps, "Loop"), "-"); press(stepButton(steps, "Loop"), "-");
    expect(zoom()).toBe("0.9");
    for (let i = 0; i < 4; i++) press(document.body, "-");   // with nothing focused too; never below 80 %
    expect(zoom()).toBe("0.8");
    press(document.body, "0");
    expect(zoom()).toBe("1");
    for (let i = 0; i < 9; i++) press(document.body, "=");
    expect(zoom()).toBe("1.5");
    // outside the editor (the Actions panel) the key is left to the browser
    const outside = new KeyboardEvent("keydown", { key: "0", ctrlKey: true, bubbles: true, cancelable: true });
    screen.getByLabelText("Search actions").dispatchEvent(outside);
    expect(outside.defaultPrevented).toBe(false);
    expect(zoom()).toBe("1.5");
    fireEvent.change(box, { target: { value: "0.8" } });
    expect(zoom()).toBe("0.8");
    // Fit is only in the Flow view
    expect(within(steps).queryByRole("button", { name: "Fit" })).toBeNull();
    fireEvent.click(within(steps).getByRole("radio", { name: "Flow" }));
    expect(within(steps).getByRole("button", { name: "Fit" })).toBeTruthy();
    expect([fitZoom(800, 1000), fitZoom(1000, 800), fitZoom(100, 1000), fitZoom(2000, 500)]).toEqual([0.8, 1.2, 0.8, 1.5]);
  });

  it("has an overview strip with marks for blocks, problems, breakpoints and the run's step, and keeps that step in view (Phase 2.4)", async () => {
    const scrolled: Element[] = [];
    const before = Element.prototype.scrollIntoView;
    Element.prototype.scrollIntoView = function (this: Element) { scrolled.push(this); };
    try {
      render(<App api={fakeServer().api} />);
      const steps = await openIntake();
      const strip = screen.getByRole("navigation", { name: "Overview of the steps" });
      const marks = () => within(strip).getAllByRole("button").map((b) => b.getAttribute("aria-label"));
      expect(marks()).toEqual(["Block on line 2"]);
      expect(strip.textContent).toContain("No problems or breakpoints");
      // a breakpoint, then the problems of a check
      fireEvent.click(stepButton(steps, "Loop"));
      fireEvent.keyDown(stepButton(steps, "Loop"), { key: "F9" });
      await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Check now" })); });
      await waitFor(() => expect(marks()).toEqual(["Problem on line 1", "Block on line 2", "Breakpoint on line 2"]));
      expect(strip.textContent).toContain("1 problem, 1 breakpoint");
      // a mark scrolls to its line
      scrolled.length = 0;
      fireEvent.click(within(strip).getByRole("button", { name: "Problem on line 1" }));
      expect(scrolled).toEqual([stepButton(steps, "Open workbook")]);
      // debugging: the step the run stops at is marked and scrolled into view
      scrolled.length = 0;
      fireEvent.keyDown(window, { key: "F5" });
      await act(async () => { fireEvent.click(within(await screen.findByRole("dialog", { name: "Debug Invoice intake" })).getByRole("button", { name: "Debug" })); });
      expect(await screen.findByText("Stopped at a step", {}, { timeout: 3000 })).toBeTruthy();
      await waitFor(() => expect(marks()).toContain("The run is at line 2"));
      expect(scrolled).toContain(stepButton(steps, "Loop"));
    } finally { Element.prototype.scrollIntoView = before; }
  });
});

describe("F10: check-in of a library, names and the menu (real-user test, 17 Dec 2026)", () => {
  const library = (tree: any, names: string[]) => {
    tree.children.push({ name: "Library", path: "Library", type: "folder", children: names.map((n) => ({ name: n + ".flow.json", path: "Library/" + n + ".flow.json", type: "bot", kind: "TaskBot" })) });
  };

  it("RU-036: checks in a whole folder of more than 10 items from the folder's menu", async () => {
    const { api, created, tree } = fakeServer();
    library(tree, Array.from({ length: 12 }, (_, i) => "Agent " + (i + 1)));
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); });
    render(<App api={api} />);
    const folders = await screen.findByRole("tree", { name: "Folders" });
    await within(folders).findByText("Library");
    fireEvent.keyDown(within(folders).getByRole("button", { name: "Actions for folder Library" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu", { name: "Actions for folder Library" })).getByRole("menuitem", { name: "Check in folder (12 items)…" }));
    const dialog = await screen.findByRole("dialog", { name: "Check in 12 items" });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Check in" })); });
    await waitFor(() => expect(created.filter((c: any) => c.checkin).length).toBe(12));
    expect(await screen.findByText("Checked in 12 items.")).toBeTruthy();
  });

  it("RU-061: offers Check in for an edited copy nobody has checked out", async () => {
    const { api, routes } = fakeServer();
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); });
    routes["GET cr/states"] = () => ({ connected: true, states: { "Finance/Invoices/Invoice intake.flow.json": { status: "edited", path: "Finance/Invoice intake.flow.json" } } });
    render(<App api={api} />);
    fireEvent.click(await within(await screen.findByRole("tree", { name: "Folders" })).findByText("Finance"));
    fireEvent.click(await within(screen.getByRole("tree", { name: "Folders" })).findByText("Invoices"));
    const intake = (await screen.findByRole("button", { name: "Invoice intake" })).closest("tr")!;
    await waitFor(() => expect(within(intake).getByText(/Edited/)).toBeTruthy());
    fireEvent.keyDown(within(intake).getByRole("button", { name: "Actions for Invoice intake" }), { key: "Enter" });
    expect(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Check in…" })).toBeTruthy();
  });

  it("RU-080: names the character the repository refuses before check-in", async () => {
    const { api, tree } = fakeServer();
    library(tree, ["Order desk's knowledge base"]);
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); });
    render(<App api={api} />);
    const folders = await screen.findByRole("tree", { name: "Folders" });
    fireEvent.keyDown(within(folders).getByRole("button", { name: "Actions for folder Library" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu", { name: "Actions for folder Library" })).getByRole("menuitem", { name: "Check in folder (1 item)…" }));
    const dialog = await screen.findByRole("dialog", { name: /Check in Order desk/ });
    expect(within(dialog).getByRole("alert", { name: "Names the repository refuses" }).textContent).toContain("' (apostrophe)");
  });

  it("RU-008: signed in on Agents > Public, the console's pages open from the menu when Studio runs on its own", async () => {
    const { api, routes } = fakeServer();
    routes["GET info"] = () => ({ product: "Studio", edition: "preview", workspace: "C:/ws", controlRoom: null });
    await act(async () => { await api.crConnect("http://cc.example:8720", "ravi", "letmein", ""); });
    render(<App api={api} />);
    const menu = await screen.findByRole("navigation", { name: "One CommandCenter" });
    fireEvent.click(within(menu).getByRole("button", { name: "Run" }));   // one section open at a time: Build opens again
    fireEvent.click(within(menu).getByRole("button", { name: "Build" }));
    await waitFor(() => expect(within(menu).getByText("Apps").closest("a")?.getAttribute("href")).toMatch(/^http:\/\/cc\.example:8720\/next\/#\//));
  });

  it("RU-005: the sign-in form says it wants the workspace user name, not the e-mail address", async () => {
    render(<App api={fakeServer().api} />);
    fireEvent.click(await screen.findByRole("tab", { name: "Public" }));
    const form = await screen.findByRole("form", { name: "Sign in to One CommandCenter" });
    expect(form.textContent).toContain("not your e-mail address");
  });
});
