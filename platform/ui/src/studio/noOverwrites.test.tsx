import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { StudioApi } from "../api/client";
import { App } from "./App";

const PATH = "Finance/Invoice check.flow.json", SCRIPT = "Finance/clean.py";
const step = (id: string) => ({ id, action: "core/log", args: { message: id } });
const agentFlow = (...ids: string[]) => ({ kind: "TaskBot", id: "check", name: "Invoice check", variables: [], steps: ids.map(step) });

/** Studio's local server with files another program can change, and a repository with versions. */
function studioServer({ repo = [] as { version: number; author: string; comment: string; flow: unknown }[], madeFrom = 1 } = {}) {
  const files: Record<string, any> = { [PATH]: agentFlow("a", "b"), [SCRIPT]: "print(1)\n" };
  const rev: Record<string, number> = { [PATH]: 1, [SCRIPT]: 1 };
  const aside: unknown[] = [], checkins: any[] = [];
  const drafts: Record<string, unknown> = {};
  const write = (p: string, v: unknown) => { files[p] = v; rev[p]++; };
  const f = (async (url: string, init: RequestInit = {}) => {
    const u = new URL(url, "http://x/"), route = u.pathname.replace(/^.*\/api\//, ""), path = u.searchParams.get("path") ?? "", method = init.method ?? "GET", base = u.searchParams.get("base");
    const body = init.body ? JSON.parse(init.body as string) : undefined;
    const ok = (v: unknown) => new Response(JSON.stringify(v), { status: 200 });
    const no = (status: number, code: string, message: string) => new Response(JSON.stringify({ error: { code, message } }), { status });
    const hash = () => path + "#" + rev[path];
    if (route === "info") return ok({ product: "Studio", edition: "", workspace: "C:/ws", controlRoom: "/" });
    if (route === "tree") return ok({ workspace: "C:/ws", tree: { name: "Workspace", path: "", type: "folder", children: [{ name: "Finance", path: "Finance", type: "folder", children: [
      { name: "Invoice check.flow.json", path: PATH, type: "bot", kind: "TaskBot" }, { name: "clean.py", path: SCRIPT, type: "script" }] }] } });
    if (route === "packages") return ok({ packages: [{ id: "core", name: "Core", version: "1", actions: [{ id: "log", name: "Write to log", inputs: { properties: { message: {} } } }] }] });
    if (route === "bot" || route === "item") {
      if (method === "PUT") {
        if (base && base !== hash()) return no(400, "STUDIO.CHANGED_ELSEWHERE", "changed");
        write(path, route === "bot" ? body : body.text);
        return ok({ saved: path, problems: [], hash: hash() });
      }
      return ok(route === "bot" ? { path, flow: files[path], hash: hash() } : { path, type: "script", text: files[path], hash: hash() });
    }
    if (route === "files/hashes") return ok({ hashes: Object.fromEntries(body.paths.map((p: string) => [p, p + "#" + rev[p]])) });
    if (route === "drafts") return ok({ seconds: 5, drafts: [] });
    if (route === "drafts/item") { if (method === "PUT") drafts[path] = body.content; else delete drafts[path]; return ok({}); }
    if (route === "drafts/set-aside") { aside.push(drafts[path]); return ok({}); }
    if (route === "agents") return ok({ agents: [] });
    if (route === "cr/status") return ok(repo.length ? { connected: true, url: "http://cr", user: { username: "asha" } } : { connected: false, url: null, user: null });
    if (route === "cr/states") return ok({ states: repo.length ? { [PATH]: { status: "checked_out_edited", path: PATH } } : {} });
    if (route === "cr/versions") return ok({ versions: repo.map(({ flow: _f, ...v }) => ({ ...v, created: "2026-12-20T14:20:00Z" })) });
    if (route === "cr/version") return ok({ path, version: Number(u.searchParams.get("version")), flow: repo.find((v) => String(v.version) === u.searchParams.get("version"))!.flow });
    if (route === "cr/checkin") {
      checkins.push(body);
      const latest = Math.max(...repo.map((v) => v.version));
      if (body.replaces ? body.replaces !== latest : madeFrom < latest) return no(400, body.replaces ? "CR.CONFLICT" : "STUDIO.CR_NEWER_VERSION", "newer");
      repo.push({ version: latest + 1, author: "asha", comment: body.comment, flow: files[PATH] });
      return ok({ path: PATH, version: latest + 1, local: PATH, production: body.production });
    }
    if (route === "deps") return ok({ bots: [], items: [] });
    if (route === "validate") return ok({ problems: [] });
    return no(404, "X", "No route " + route);
  }) as unknown as typeof fetch;
  return { api: new StudioApi("/api/", f), files, write, aside, checkins, repo };
}
const open = async (name: string) => {
  await screen.findByRole("heading", { name: "Agents" });
  await waitFor(() => expect(screen.queryAllByText("Finance").length).toBeGreaterThan(0));
  fireEvent.change(screen.getByLabelText("Search items"), { target: { value: name } });
  fireEvent.click(await screen.findByRole("button", { name }));
};
const openAgent = async () => { await open("Invoice check"); return screen.findByRole("region", { name: "Agent steps" }); };
const count = (steps: HTMLElement) => steps.querySelectorAll(".st-step").length;
const save = () => fireEvent.click(screen.getByRole("button", { name: "Save" }));
const comeBack = () => act(async () => { fireEvent.focus(window); });
const conflict = () => screen.findByRole("dialog", { name: "Invoice check was changed somewhere else" });

afterEach(() => { cleanup(); localStorage.clear(); });

describe("saving a file that changed since it was opened", () => {
  it("asks; Keep mine saves mine, and the next saves ask nothing", async () => {
    const s = studioServer();
    render(<App api={s.api} />);
    const steps = await openAgent();
    fireEvent.keyDown(steps, { key: "Delete" });
    s.write(PATH, agentFlow("a", "b", "theirs"));
    save();
    const d = await conflict();
    expect(s.files[PATH].steps).toHaveLength(3);
    fireEvent.click(within(d).getByRole("button", { name: "Compare" }));
    expect(within(await screen.findByRole("dialog", { name: "The two versions of Invoice check" })).getByRole("status").textContent).toMatch(/removed/);
    fireEvent.keyDown(document.activeElement!, { key: "Escape" });
    fireEvent.click(await screen.findByRole("button", { name: "Keep mine" }));
    await waitFor(() => expect(s.files[PATH].steps).toHaveLength(1));
    await waitFor(() => expect(screen.queryByText("Unsaved")).toBeNull());
    fireEvent.click(within(steps).getByRole("button", { name: "Undo" }));
    save();
    await waitFor(() => expect(s.files[PATH].steps).toHaveLength(2));
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("Take theirs loads the other version; mine goes to Earlier saves, and Undo brings it back", async () => {
    const s = studioServer();
    render(<App api={s.api} />);
    const steps = await openAgent();
    fireEvent.keyDown(steps, { key: "Delete" });
    s.write(PATH, agentFlow("a", "b", "theirs"));
    save();
    fireEvent.click(within(await conflict()).getByRole("button", { name: "Take theirs" }));
    await waitFor(() => expect(count(steps)).toBe(3));
    expect(screen.queryByText("Unsaved")).toBeNull();
    expect((s.aside[0] as any).steps).toHaveLength(1);
    fireEvent.click(within(steps).getByRole("button", { name: "Undo" }));
    expect(count(steps)).toBe(1);
  });

  it("Save and close: only the question about the two versions is left, and the item stays open", async () => {
    const s = studioServer();
    render(<App api={s.api} />);
    const steps = await openAgent();
    fireEvent.keyDown(steps, { key: "Delete" });
    s.write(PATH, agentFlow("a", "b", "theirs"));
    fireEvent.click(screen.getByRole("button", { name: "Close" }));
    fireEvent.click(await screen.findByRole("button", { name: "Save and close" }));
    await conflict();
    await waitFor(() => expect(screen.getAllByRole("dialog")).toHaveLength(1));
    expect(count(steps)).toBe(1);
    expect(s.files[PATH].steps).toHaveLength(3);
  });

  it("does not ask when the file only has another form, nor for two quick saves", async () => {
    const s = studioServer();
    render(<App api={s.api} />);
    const steps = await openAgent();
    fireEvent.keyDown(steps, { key: "Delete" });
    s.write(PATH, agentFlow("a", "b"));   // written again with the same content
    save(); save();
    await waitFor(() => expect(s.files[PATH].steps).toHaveLength(1));
    await waitFor(() => expect(screen.queryByText("Unsaved")).toBeNull());
    expect(screen.queryByRole("dialog")).toBeNull();
  });
});

describe("coming back to the window", () => {
  it("loads an item without changes again, and only tells about one with unsaved changes", async () => {
    const s = studioServer();
    render(<App api={s.api} />);
    const steps = await openAgent();
    s.write(PATH, agentFlow("a", "b", "c"));
    await comeBack();
    await waitFor(() => expect(count(steps)).toBe(3));
    expect(screen.getByText("Invoice check was changed somewhere else, so it was loaded again.")).toBeTruthy();
    expect(screen.queryByText("Unsaved")).toBeNull();
    fireEvent.keyDown(steps, { key: "Delete" });
    s.write(PATH, agentFlow("x"));
    await comeBack();
    expect(await screen.findByText(/changed somewhere else while you have unsaved changes/)).toBeTruthy();
    expect(count(steps)).toBe(2);
  });
});

describe("checking in over a newer version", () => {
  const checkIn = async () => {
    fireEvent.click(screen.getByRole("button", { name: "Check in" }));
    const d = await screen.findByRole("dialog", { name: "Check in Invoice check" });
    fireEvent.change(within(d).getByLabelText(/What changed/), { target: { value: "my note" } });
    fireEvent.click(within(d).getByRole("button", { name: "Check in" }));
  };
  const v = (version: number, author: string, ...ids: string[]) => ({ version, author, comment: "v" + version + " note", flow: agentFlow(...ids) });

  it("shows whose version it is; nothing is checked in until the person replaces it", async () => {
    const s = studioServer({ repo: [v(1, "asha", "a"), v(2, "maria", "a", "m")] });
    render(<App api={s.api} />);
    await openAgent();
    await checkIn();
    const d = await screen.findByRole("dialog", { name: "Invoice check has a newer version" });
    expect(d.textContent).toContain("Version 2 was checked in by maria");
    expect(d.textContent).toContain("v2 note");
    expect(s.repo).toHaveLength(2);
    // someone was faster once more: the question comes again, about their version
    s.repo.push(v(3, "omar", "a", "o"));
    fireEvent.click(within(d).getByRole("button", { name: "Replace version 2 with mine" }));
    fireEvent.click(await screen.findByRole("button", { name: "Replace version 3 with mine" }));
    expect(await screen.findByText(/as version 4, in place of version 3/)).toBeTruthy();
    expect(s.checkins.at(-1)).toMatchObject({ comment: "my note", replaces: 3 });
  });

  it("Cancel checks nothing in", async () => {
    const s = studioServer({ repo: [v(1, "asha", "a"), v(2, "maria", "a", "m")] });
    render(<App api={s.api} />);
    await openAgent();
    await checkIn();
    fireEvent.click(within(await screen.findByRole("dialog", { name: "Invoice check has a newer version" })).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(s.repo).toHaveLength(2);
    expect(s.checkins).toHaveLength(1);
  });
});
