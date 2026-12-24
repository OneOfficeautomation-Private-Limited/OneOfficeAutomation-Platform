import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { StudioApi } from "../api/client";
import { CrApi } from "../api/cr";
import { ConsoleApp } from "../console/ConsoleApp";
import { announceSessionEnd } from "../api/sessionEnd";
import { App } from "./App";
import { textChange } from "./DraftViews";

const PATH = "Finance/Invoice check.flow.json", SCRIPT = "Finance/clean.py";
const agentFlow = (message: string) => ({ kind: "TaskBot", id: "check", name: "Invoice check", variables: [], steps: [{ id: "a", action: "core/log", args: { message } }, { id: "b", action: "core/log", args: { message: "end" } }] });

/** Studio's local server, with its files, drafts and earlier saves in memory. */
function studioServer({ seconds = 5, drafts = {} as Record<string, { at: string; content: unknown; changed?: boolean }> } = {}) {
  const files: Record<string, any> = { [PATH]: agentFlow("saved"), [SCRIPT]: "print(1)\n" };
  const history: Record<string, { id: string; at: string; content: unknown; draft?: boolean }[]> = {};
  const calls: string[] = [];
  const state = { failDrafts: false };
  const f = (async (url: string, init: RequestInit = {}) => {
    const u = new URL(url, "http://x/"), route = u.pathname.replace(/^.*\/api\//, ""), path = u.searchParams.get("path") ?? "", method = init.method ?? "GET";
    const body = init.body ? JSON.parse(init.body as string) : undefined;
    const ok = (v: unknown) => new Response(JSON.stringify(v), { status: 200 });
    const no = (status: number, message: string) => new Response(JSON.stringify({ error: { code: "X", message } }), { status });
    if (method !== "GET") calls.push(method + " " + route + (path ? " " + path : ""));
    if (route === "info") return ok({ product: "Studio", edition: "", workspace: "C:/ws", controlRoom: "/" });
    if (route === "tree") return ok({ workspace: "C:/ws", tree: { name: "Workspace", path: "", type: "folder", children: [{ name: "Finance", path: "Finance", type: "folder", children: [
      { name: "Invoice check.flow.json", path: PATH, type: "bot", kind: "TaskBot" }, { name: "clean.py", path: SCRIPT, type: "script" }] }] } });
    if (route === "packages") return ok({ packages: [{ id: "core", name: "Core", version: "1", actions: [{ id: "log", name: "Write to log", inputs: { properties: { message: {} } } }] }] });
    if (route === "bot") { if (method === "PUT") { files[path] = body; return ok({ saved: path, problems: [] }); } return ok({ path, flow: files[path] }); }
    if (route === "item") { if (method === "PUT") { files[path] = body.text; return ok({ saved: path }); } return ok({ path, type: "script", text: files[path] }); }
    if (route === "drafts") return ok({ seconds, drafts: Object.entries(drafts).map(([p, d]) => ({ path: p, at: d.at, changed: !!d.changed })) });
    if (route === "drafts/item") {
      if (method === "PUT") { if (state.failDrafts) return no(400, "The disk is full"); drafts[path] = { at: new Date().toISOString(), content: body.content }; return ok({ path }); }
      if (method === "DELETE") { delete drafts[path]; return ok({}); }
      return drafts[path] ? ok({ path, ...drafts[path] }) : no(404, "none");
    }
    if (route === "drafts/set-aside") { (history[path] ??= []).unshift({ id: "1.draft", at: drafts[path].at, content: drafts[path].content, draft: true }); delete drafts[path]; return ok({ path }); }
    if (route === "history") { const id = u.searchParams.get("id"); const h = history[path] ?? [];
      return id ? ok({ content: h.find((x) => x.id === id)!.content }) : ok({ keep: 20, saves: h.map((x) => ({ id: x.id, at: x.at, size: 2048, draft: x.draft })) }); }
    if (route === "agents") return ok({ agents: [] });
    if (route === "blueprints") return ok({ blueprints: [] });
    if (route === "cr/status") return ok({ connected: false, url: null, user: null });
    if (route === "cr/states") return ok({ states: {} });
    if (route === "model-connections") return ok({ default: "", connections: [] });
    if (route === "validate") return ok({ problems: [] });
    return no(404, "No route " + route);
  }) as unknown as typeof fetch;
  return { f, api: new StudioApi("/api/", f), files, drafts, history, calls, state };
}
const user = { id: "u1", username: "asha", display_name: "Asha", role: "admin", permissions: ["repo.checkin", "repo.view", "runs.view", "queues.view"], leads_team: false };
function consoleServer() {
  let signedIn = true;
  const f = (async (url: string, init: RequestInit = {}) => {
    const route = url.replace(/^.*\/api\//, "").replace(/\?.*$/, "");
    const ok = (v: unknown) => new Response(JSON.stringify(v), { status: 200 });
    if (route === "health") return ok({ status: "ok", studio: "/studio/" });
    if (route === "auth/logout") { signedIn = false; return ok({}); }
    if (route === "auth/me" && signedIn) return ok(user);
    return new Response(JSON.stringify({ error: { code: init.method ?? "", message: "No route " + route } }), { status: signedIn ? 404 : 401 });
  }) as unknown as typeof fetch;
  return new CrApi("/api/", f);
}

const openAgent = async (name = "Invoice check") => {
  await screen.findByRole("heading", { name: "Agents" });
  await waitFor(() => expect(screen.queryAllByText("Finance").length).toBeGreaterThan(0));
  const box = screen.queryByLabelText("Search items");   // only with Studio on its own; in the console, open the folder
  if (box) fireEvent.change(box, { target: { value: name } }); else fireEvent.click(screen.getAllByText("Finance")[0]);
  fireEvent.click(await screen.findByRole("button", { name }));
};
const openedAgent = async () => { await openAgent(); return screen.findByRole("region", { name: "Agent steps" }); };
const stepCount = (steps: HTMLElement) => steps.querySelectorAll(".st-step").length;
/** Deletes the selected step: one change. */
const change = (steps: HTMLElement) => fireEvent.keyDown(steps, { key: "Delete" });
const later = (seconds: number) => act(async () => { await vi.advanceTimersByTimeAsync(seconds * 1000); });

beforeEach(() => { vi.useFakeTimers({ shouldAdvanceTime: true }); location.hash = ""; });
afterEach(() => { cleanup(); localStorage.clear(); vi.useRealTimers(); vi.unstubAllGlobals(); });

describe("drafts of unsaved changes", () => {
  it("keeps a draft a few seconds after a change, once for each change, and drops it when saved", async () => {
    const s = studioServer();
    render(<App api={s.api} />);
    const steps = await openedAgent();
    change(steps);
    expect(s.drafts[PATH]).toBeUndefined();
    await later(6);
    expect((s.drafts[PATH].content as any).steps).toHaveLength(1);
    expect(s.files[PATH].steps).toHaveLength(2);   // the saved agent is not touched
    await later(30);
    expect(s.calls.filter((c) => c.startsWith("PUT drafts"))).toHaveLength(1);
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    await waitFor(() => expect(s.drafts[PATH]).toBeUndefined());
    expect(s.files[PATH].steps).toHaveLength(1);
    await later(10);
    expect(s.drafts[PATH]).toBeUndefined();
  });

  it("drops the draft when the change is undone or the item is closed without saving", async () => {
    const s = studioServer();
    render(<App api={s.api} />);
    const steps = await openedAgent();
    change(steps);
    await later(6);
    fireEvent.click(within(steps).getByRole("button", { name: "Undo" }));
    await waitFor(() => expect(s.drafts[PATH]).toBeUndefined());
    fireEvent.click(within(steps).getByRole("button", { name: "Redo" }));
    await later(6);
    expect(s.drafts[PATH]).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Close" }));
    fireEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Don't save" }));
    await waitFor(() => expect(s.drafts[PATH]).toBeUndefined());
  });

  it("writes the draft at once when the browser tab is closed or hidden", async () => {
    const s = studioServer();
    render(<App api={s.api} />);
    change(await openedAgent());
    fireEvent(window, new Event("beforeunload", { cancelable: true }));
    await waitFor(() => expect((s.drafts[PATH]?.content as any)?.steps).toHaveLength(1));
  });

  it("writes none when the administrator switched them off, and says so once when they cannot be written", async () => {
    const off = studioServer({ seconds: 0 });
    render(<App api={off.api} />);
    change(await openedAgent());
    await later(30);
    expect(off.calls.some((c) => c.includes("drafts"))).toBe(false);
    cleanup(); localStorage.clear();
    const bad = studioServer();
    bad.state.failDrafts = true;
    render(<App api={bad.api} />);
    change(await openedAgent());
    await later(6);
    expect((await screen.findByRole("alert")).textContent).toContain("cannot be kept, so save your work often. The disk is full");
  });

  it("offers the changes from before on the list and in the item: compare, restore as one change, undo", async () => {
    const s = studioServer({ drafts: { [PATH]: { at: "2026-12-20T14:32:00Z", content: { ...agentFlow("typed before the crash"), steps: [] as unknown[] }, changed: true } } });
    render(<App api={s.api} />);
    fireEvent.click(await screen.findByRole("button", { name: "Open Invoice check" }));
    const steps = await screen.findByRole("region", { name: "Agent steps" });
    expect(screen.getByText(/The saved version changed after that/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Compare" }));
    const cmp = await screen.findByRole("dialog", { name: "Unsaved changes in Invoice check" });
    expect(within(cmp).getByRole("status").textContent).toMatch(/2 .*removed/);
    fireEvent.click(within(cmp).getAllByRole("button", { name: "Close" })[0]);
    fireEvent.click(await screen.findByRole("button", { name: "Restore" }));
    await waitFor(() => expect(stepCount(steps)).toBe(0));
    expect(screen.getByText("Unsaved")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Restore" })).toBeNull();
    expect(s.drafts[PATH]).toBeTruthy();   // still on the disk until it is saved
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    await waitFor(() => expect(s.drafts[PATH]).toBeUndefined());
    expect(s.files[PATH].steps).toHaveLength(0);
  });

  it("never writes over an offered draft: editing on moves it to Earlier saves, from where it can be restored", async () => {
    const s = studioServer({ drafts: { [PATH]: { at: "2026-12-20T14:32:00Z", content: { ...agentFlow("old"), steps: [] as unknown[] } } } });
    render(<App api={s.api} />);
    const steps = await openedAgent();
    change(steps);
    expect((await screen.findByText(/You went on editing/)).textContent).toContain("Earlier saves");
    await later(6);
    expect((s.history[PATH][0].content as any).steps).toHaveLength(0);
    expect((s.drafts[PATH].content as any).steps).toHaveLength(1);
    fireEvent.click(screen.getByRole("button", { name: "Earlier saves of Invoice check" }));
    const dialog = await screen.findByRole("dialog", { name: "Earlier saves of Invoice check" });
    expect(await within(dialog).findByText(/\(unsaved changes\)/)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: /^Restore the save from/ }));
    await waitFor(() => expect(stepCount(steps)).toBe(0));
  });

  it("Discard asks first, then the saved item stays", async () => {
    const s = studioServer({ drafts: { [SCRIPT]: { at: "2026-12-20T14:32:00Z", content: "print(2)\n" } } });
    render(<App api={s.api} />);
    await openAgent("clean.py");
    fireEvent.click(await screen.findByRole("button", { name: "Discard" }));
    const ask = await screen.findByRole("dialog");
    expect(s.drafts[SCRIPT]).toBeTruthy();
    fireEvent.click(within(ask).getByRole("button", { name: "Discard" }));
    await waitFor(() => expect(s.drafts[SCRIPT]).toBeUndefined());
    expect(s.files[SCRIPT]).toBe("print(1)\n");
  });

  it("shows where a text changed", () => {
    expect(textChange("a\nb\nc", "a\nb\nc")).toBeNull();
    expect(textChange("a\nb\nc\nd", "a\nx\ny\nc\nd")).toEqual({ line: 2, removed: ["b"], added: ["x", "y"], before: ["a"], after: ["c", "d"] });
    expect(textChange("a", "a\nb")).toEqual({ line: 2, removed: [], added: ["b"], before: ["a"], after: [] });
  });
});

describe("leaving the workspace in the console", () => {
  const start = async () => {
    const s = studioServer();
    vi.stubGlobal("fetch", s.f);
    location.hash = "#/automation/private";
    render(<ConsoleApp api={consoleServer()} />);
    const steps = await openedAgent();
    return { s, steps };
  };
  const question = () => screen.findByRole("dialog", { name: "Save changes to Invoice check?" });

  it("does not ask when nothing is unsaved", async () => {
    await start();
    act(() => { location.hash = "#/queues"; });
    await waitFor(() => expect(screen.queryByRole("region", { name: "Agent steps" })).toBeNull());
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(location.hash).toBe("#/queues");
  });

  it("a menu click, Back or a link asks: Stay keeps everything, Save and leave saves", async () => {
    const { s, steps } = await start();
    change(steps);
    // a link or Back changes the address: the page and the address stay until the person has chosen
    act(() => { location.hash = "#/queues"; });
    fireEvent.click(within(await question()).getByRole("button", { name: "Stay" }));
    expect(location.hash).toBe("#/automation/private");
    expect(stepCount(screen.getByRole("region", { name: "Agent steps" }))).toBe(1);
    // the menu's own entry for the page that is open
    const menu = screen.getByRole("navigation", { name: "One CommandCenter" });
    if (!within(menu).queryByRole("button", { name: "Agents" })) fireEvent.click(screen.getAllByRole("button", { name: "Expand menu" })[0]);   // folded while an item is open
    fireEvent.click(await within(menu).findByRole("button", { name: "Agents" }));
    fireEvent.click(within(await question()).getByRole("button", { name: "Save and leave" }));
    await waitFor(() => expect(screen.queryByRole("region", { name: "Agent steps" })).toBeNull());
    expect(s.files[PATH].steps).toHaveLength(1);
    await later(6);
    expect(s.drafts[PATH]).toBeUndefined();
  });

  it("Leave without saving keeps a draft and goes where the person wanted", async () => {
    const { s, steps } = await start();
    change(steps);
    act(() => { location.hash = "#/queues"; });
    fireEvent.click(within(await question()).getByRole("button", { name: "Leave without saving" }));
    await waitFor(() => expect(location.hash).toBe("#/queues"));
    await waitFor(() => expect((s.drafts[PATH]?.content as any)?.steps).toHaveLength(1));
    expect(s.files[PATH].steps).toHaveLength(2);
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("a session that ends keeps a draft at once, with nobody to ask", async () => {
    const { s, steps } = await start();
    change(steps);
    act(() => announceSessionEnd());
    await screen.findByLabelText(/User name/i);
    expect((s.drafts[PATH].content as any).steps).toHaveLength(1);
  });
});
