import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser } from "../../api/cr";
import { FALLBACK, findActions, findErrorCode, findPages, findSettings, placeholderOf, type SearchConfig } from "./sources";
import { GlobalSearch } from "./GlobalSearch";

const admin = { id: "u1", username: "ann", display_name: "Ann", role: "admin", permissions: ["repo.view", "repo.checkin", "settings.manage", "devices.view", "runs.view", "users.manage"] } as CrUser;
const viewer = { id: "u2", username: "vic", display_name: "Vic", role: "viewer", permissions: ["runs.view"] } as CrUser;
const on = (label: string, server = false) => ({ label, on: true, server });
const CONFIG: SearchConfig = { recent: true, words: { devices: "bots, machines" },
  sources: { pages: on("Pages"), actions: on("Actions"), agents: on("Agents", true), runs: on("Runs", true), settings: on("Settings"), error_codes: on("Error codes"), docs: on("Docs") } };

describe("search sources (G5)", () => {
  it("finds pages by name or by their other words, only the ones the person may open", () => {
    expect(findPages("bots", admin, CONFIG.words).map((p) => p.ref)).toContain("devices");
    expect(findPages("bots", viewer, CONFIG.words)).toEqual([]);
    expect(findPages("activity", viewer, {}).map((p) => p.open)).toEqual(["#/activity"]);
  });
  it("offers actions by what the person may do", () => {
    expect(findActions("create", admin).map((a) => a.ref)).toEqual(["create-agent"]);
    expect(findActions("create", viewer)).toEqual([]);
    expect(findActions("2fa", viewer)[0].open).toBe("action:two-step");
  });
  it("finds settings for people who may change them, and opens their section", () => {
    const index = [{ key: "idle_minutes", label: "Sign out after", section: "security", sectionTitle: "Sign-in and security" }];
    expect(findSettings("sign out", admin, index)[0].open).toBe("#/settings?section=security");
    expect(findSettings("sign out", viewer, index)).toEqual([]);
  });
  it("opens an error code's page in the docs", () => {
    expect(findErrorCode("cr.forbidden")[0].open).toBe("doc:error:CR.FORBIDDEN");
    expect(findErrorCode("hello world")).toEqual([]);
  });
  it("says in the placeholder what it searches", () => {
    expect(placeholderOf(FALLBACK)).toBe("Search pages and agents");
    expect(placeholderOf(CONFIG)).toBe("Search pages, actions, agents and more");
  });
});

function api(handlers: Record<string, (body?: unknown) => unknown>) {
  const request = vi.fn(async (method: string, route: string, body?: unknown) => {
    const key = method + " " + route.split("?")[0];
    if (!(key in handlers)) throw new Error("404 " + key);
    return handlers[key](body);
  });
  return { request, agents: vi.fn(async () => [{ path: "Finance/Pay vendor.flow.json" }]) } as unknown as CrApi & { request: typeof request };
}

describe("the search box (G5)", () => {
  afterEach(cleanup);

  it("shows recent items when empty, moves with the arrow keys and opens with Enter", async () => {
    const a = api({
      "GET search/config": () => CONFIG,
      "GET search/recent": () => ({ on: true, items: [{ source: "runs", ref: "run_1", label: "Pay vendor", detail: "failed", open: "#/activity?run=run_1" },
        { source: "agents", ref: "x", label: "Report", detail: "", open: "#/automation?q=Report" }] }),
      "POST search/recent": () => ({ ok: true }),
    });
    render(<GlobalSearch api={a} user={admin} onPage={() => {}} />);
    const box = await screen.findByRole("combobox", { name: "Search pages, actions, agents and more" });
    act(() => { box.focus(); });
    await screen.findByText("Pay vendor");
    // (slower machines: wait for each state rather than read it at once)
    await waitFor(() => expect(screen.getByRole("option", { name: /Pay vendor/ }).getAttribute("aria-selected")).toBe("true"));
    fireEvent.keyDown(box, { key: "ArrowDown" });
    await waitFor(() => expect(screen.getByRole("option", { name: /Report/ }).getAttribute("aria-selected")).toBe("true"));
    fireEvent.keyDown(box, { key: "Enter" });
    await waitFor(() => expect(location.hash).toBe("#/automation?q=Report"));
  });

  it("asks the server for its sources and shows them in their place", async () => {
    const a = api({
      "GET search/config": () => CONFIG,
      "GET search/recent": () => ({ on: true, items: [] }),
      "GET search": () => ({ groups: [{ source: "runs", label: "Runs", items: [{ ref: "run_9", label: "Nightly", detail: "success", open: "#/activity?run=run_9" }] }] }),
    });
    render(<GlobalSearch api={a} user={admin} onPage={() => {}} />);
    const box = await screen.findByRole("combobox");
    await waitFor(() => expect(a.request).toHaveBeenCalledWith("GET", "search/config"));
    fireEvent.change(box, { target: { value: "nightly" } });
    expect(await screen.findByRole("option", { name: /Nightly/ })).toBeTruthy();
  });

  it("without the search module, searches pages and agents as before", async () => {
    const a = api({});
    render(<GlobalSearch api={a} user={admin} onPage={() => {}} />);
    const box = await screen.findByRole("combobox", { name: "Search pages and agents" });
    act(() => { box.focus(); });
    fireEvent.change(box, { target: { value: "pay" } });
    expect(await screen.findByRole("option", { name: /Pay vendor/ })).toBeTruthy();
  });

  it("reads what it finds again when opened, and keeps help pages when Pages is off", async () => {
    let pagesOn = true;
    const a = api({
      "GET search/config": () => ({ ...CONFIG, sources: { ...CONFIG.sources, pages: { ...CONFIG.sources.pages, on: pagesOn } } }),
      "GET search/recent": () => ({ items: [] }),
    });
    render(<GlobalSearch api={a} user={admin} onPage={() => {}} />);
    const box = await screen.findByRole("combobox", { name: /Search pages/ });
    act(() => { box.focus(); });
    fireEvent.change(box, { target: { value: "bots" } });
    expect(await screen.findByRole("group", { name: "Pages" })).toBeTruthy();
    fireEvent.keyDown(box, { key: "Escape" });
    pagesOn = false;   // an administrator turns Pages off in Settings
    act(() => { box.focus(); });
    fireEvent.change(box, { target: { value: "bots" } });
    await waitFor(() => expect(screen.queryByRole("group", { name: "Pages" })).toBeNull());
    expect(screen.getByRole("group", { name: "Docs" })).toBeTruthy();   // the help pages are still found
  });

  it("carries out an action through the top bar", async () => {
    const onAction = vi.fn();
    render(<GlobalSearch api={api({ "GET search/config": () => CONFIG, "GET search/recent": () => ({ items: [] }) })} user={admin} onPage={() => {}} onAction={onAction} />);
    const box = await screen.findByRole("combobox", { name: /pages, actions/ });
    fireEvent.change(box, { target: { value: "api key" } });
    fireEvent.click(await screen.findByRole("option", { name: /Your API keys/ }));
    expect(onAction).toHaveBeenCalledWith("api-keys");
  });
});
