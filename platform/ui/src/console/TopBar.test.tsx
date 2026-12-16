import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ConsoleNewsEntry, CrApi, CrUser, HelpLinksInfo } from "../api/cr";
import { setHelpConfig } from "../shell/helpCatalogue";
import { supportDetails, TopBar } from "./TopBar";

/** Phase 3.10: the Help menu: its items in order, addresses from the server (off hides one), What's new and support details. */
const user = { id: "u7", username: "ann", display_name: "Ann Lee", role: "bot_runner", permissions: ["runs.view"] } as CrUser;
const NEWS: ConsoleNewsEntry[] = [{ date: "2026-12-05", title: "Help menu", text: "Help has more in it.", doc: "user-guide/01-getting-started" }];
const LINKS: HelpLinksInfo = { version: "0.3.0", schema: 55, release_notes_url: "https://downloads.example.com/releases/index.html#v0.3.0",
  support_url: "https://support.example.com/", feedback_url: "https://support.example.com/tickets/new" };

function bar(links: HelpLinksInfo = LINKS, news: ConsoleNewsEntry[] = NEWS, extra: Record<string, unknown> = {}) {
  const api = { helpLinks: vi.fn(async () => links), whatsNew: vi.fn(async () => news), agents: async () => [], notificationCount: async () => ({ enabled: false }), ...extra } as unknown as CrApi;
  const onShortcuts = vi.fn();
  render(<TopBar api={api} user={user} page="activity" onPage={() => {}} onSignOut={() => {}} onShortcuts={onShortcuts} onChangePassword={() => {}} onTwoStep={() => {}} />);
  return { api, onShortcuts };
}
const openHelp = async (name: RegExp | string = /^Help/) => {
  fireEvent.keyDown(await screen.findByRole("button", { name }), { key: "Enter" });
  return screen.findByRole("menu");
};
const itemNames = (menu: HTMLElement) => within(menu).getAllByRole("menuitem").map((i) => i.querySelector(".ui-menu-text")?.textContent);

describe("the console's Help menu", () => {
  beforeEach(() => { localStorage.clear(); });
  afterEach(() => { cleanup(); setHelpConfig({}); vi.restoreAllMocks(); });

  it("lists the items in order and opens the server's addresses in a new tab", async () => {
    const open = vi.spyOn(window, "open").mockImplementation(() => null);
    bar();
    await screen.findByRole("button", { name: "Help, What's new has new entries" });
    const menu = await openHelp();
    expect(itemNames(menu)).toEqual(["User guide", "What's new", "Release notes", "Keyboard shortcuts", "Get support", "Send feedback", "Copy support details"]);
    fireEvent.click(within(menu).getByRole("menuitem", { name: /^Release notes/ }));
    expect(open).toHaveBeenCalledWith("https://downloads.example.com/releases/index.html#v0.3.0", "_blank", "noopener,noreferrer");
    fireEvent.click(within(await openHelp()).getByRole("menuitem", { name: /^Send feedback/ }));
    expect(open).toHaveBeenLastCalledWith("https://support.example.com/tickets/new", "_blank", "noopener,noreferrer");
  });

  it("Send feedback opens the form when the server has the support portal's key, and files it (G3)", async () => {
    const open = vi.spyOn(window, "open").mockImplementation(() => null);
    const sendFeedback = vi.fn(async () => ({ sent: true, ticket: "SUP-12", url: "https://support.example.com/tickets/12" }));
    bar(LINKS, NEWS, { feedbackForm: async () => ({ form: true, kinds: { problem: "Something to fix", idea: "An idea" } }), sendFeedback });
    await screen.findByRole("button", { name: "Help, What's new has new entries" });
    await act(async () => {});
    fireEvent.click(within(await openHelp()).getByRole("menuitem", { name: /^Send feedback/ }));
    const dialog = await screen.findByRole("dialog", { name: "Send feedback" });
    const send = within(dialog).getByRole("button", { name: "Send" });
    expect(send).toHaveProperty("disabled", true);   // a few words first
    fireEvent.change(within(dialog).getByLabelText("Your feedback"), { target: { value: "The list is empty after a restart" } });
    fireEvent.click(send);
    expect(await screen.findByText("SUP-12")).toBeTruthy();
    expect(sendFeedback).toHaveBeenCalledWith({ kind: "problem", text: "The list is empty after a restart", page: location.hash });
    expect(open).not.toHaveBeenCalled();
  });

  it("Send feedback opens the feedback address when the form is not set up (G3)", async () => {
    const open = vi.spyOn(window, "open").mockImplementation(() => null);
    bar(LINKS, NEWS, { feedbackForm: async () => ({ form: false, why: "not_set_up" }) });
    await screen.findByRole("button", { name: "Help, What's new has new entries" });
    await act(async () => {});
    fireEvent.click(within(await openHelp()).getByRole("menuitem", { name: /^Send feedback/ }));
    expect(open).toHaveBeenLastCalledWith("https://support.example.com/tickets/new", "_blank", "noopener,noreferrer");
    expect(screen.queryByRole("dialog", { name: "Send feedback" })).toBeNull();
  });

  it("hides an item an administrator set to off", async () => {
    bar({ ...LINKS, support_url: "off", feedback_url: "OFF" });
    await screen.findByRole("button", { name: "Help, What's new has new entries" });
    await act(async () => {});
    const menu = await openHelp();
    await waitFor(() => expect(itemNames(menu)).toEqual(["User guide", "What's new", "Release notes", "Keyboard shortcuts", "Copy support details"]));
  });

  it("shows a dot on Help until What's new is opened, then remembers it for this person", async () => {
    bar();
    const help = await screen.findByRole("button", { name: "Help, What's new has new entries" });
    expect(help.querySelector(".st-news-dot")).toBeTruthy();
    const menu = await openHelp();
    expect(within(menu).getByRole("menuitem", { name: /^What's new, New/ })).toBeTruthy();   // the New pill, read out
    fireEvent.click(within(menu).getByRole("menuitem", { name: /^What's new/ }));
    const dialog = await screen.findByRole("dialog", { name: "What's new" });
    expect(within(dialog).getByText("Help menu")).toBeTruthy();
    fireEvent.click(within(dialog).getAllByRole("button", { name: "Close" }).at(-1)!);
    expect(await screen.findByRole("button", { name: "Help" })).toBeTruthy();
    expect(localStorage.getItem("ooa.console.u7.whatsnew.seen")).toBe('"2026-12-05"');
    cleanup();
    bar();   // signed in again: still seen
    await waitFor(() => expect(screen.getByRole("button", { name: "Help" }).querySelector(".st-news-dot")).toBeNull());
  });

  it("copies the support details, says so, and shows them on request", async () => {
    const writeText = vi.fn(async () => {});
    Object.defineProperty(navigator, "clipboard", { value: { writeText }, configurable: true });
    bar();
    await screen.findByRole("button", { name: "Help, What's new has new entries" });
    await act(async () => {});
    const menu = await openHelp();
    await act(async () => { fireEvent.click(within(menu).getByRole("menuitem", { name: /^Copy support details/ })); });
    const text = (writeText.mock.calls[0] as unknown as string[])[0];
    expect(text).toContain("Product: One CommandCenter 0.3.0");
    expect(text).toContain("Database schema: 55");
    expect(text).toContain("Role: bot_runner");
    expect(text).not.toContain("Installation id");   // the server sends it to administrators only
    const status = screen.getByRole("status");
    expect(status.textContent).toContain("Support details copied");
    fireEvent.click(within(status).getByRole("button", { name: "Show" }));
    const dialog = await screen.findByRole("dialog", { name: "Support details" });
    expect(within(dialog).getByLabelText("Support details text").textContent).toBe(text);
  });
});

describe("support details (P9)", () => {
  it("has the version, schema, page, time in UTC, browser and role; the installation id only when the server sent it", () => {
    const at = new Date("2026-12-05T10:20:30.456Z");
    const lines = supportDetails({ ...LINKS }, { ...user, roles: ["bot_runner", "auditor"] }, at, "#/activity?tab=completed", "TestBrowser/1.0").split("\n");
    expect(lines).toEqual(["Product: One CommandCenter 0.3.0", "Database schema: 55", "Page: #/activity?tab=completed", "Time (UTC): 2026-12-05 10:20:30 UTC",
      "Browser: TestBrowser/1.0", "Role: bot_runner, auditor"]);
    expect(supportDetails({ ...LINKS, install_id: "OOA-AAAA-BBBB-CCCC-DDDD" }, user, at, "", "B")).toContain("Installation id: OOA-AAAA-BBBB-CCCC-DDDD");
    expect(supportDetails(null, user, at, "", "B")).toContain("Product: One CommandCenter unknown");
  });
});
