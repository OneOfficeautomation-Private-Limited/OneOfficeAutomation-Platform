import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi } from "../../api/cr";
import { HelpProvider } from "../../components";
import { Chat, resetChat } from "./Chat";
import { MAX_CHAT_MESSAGE } from "./consoleApi";

afterEach(() => { cleanup(); resetChat(); });

/** Run review C3, C7, C9, C10: the card's own binding, Delete this chat, Your chats paged and searched, one message limit. */
function server(replies: unknown[], pages: Record<string, unknown> = {}) {
  const calls: { method: string; url: string; body?: Record<string, unknown> }[] = [];
  const f = (async (url: string, init: RequestInit = {}) => {
    const method = init.method ?? "GET";
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    if (url === "/api/chat" && method === "POST") return new Response(JSON.stringify(replies.shift() ?? { session_id: "s1", reply: "?", kind: "not_understood" }), { status: 200 });
    if (url.startsWith("/api/chat?")) return new Response(JSON.stringify(pages[url] ?? { chats: [], total: 0, offset: 0, limit: 20 }), { status: 200 });
    if (url.startsWith("/api/chat/") && method === "DELETE") return new Response(JSON.stringify({ ok: true }), { status: 200 });
    if (url.startsWith("/api/chat/")) return new Response(JSON.stringify({ session_id: "s1", messages: [] }), { status: 200 });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

const show = (api: CrApi) => render(<HelpProvider><Chat api={api} onOpenRuns={() => {}} /></HelpProvider>);
const type = (t: string) => {
  fireEvent.change(screen.getByRole("textbox", { name: "Message" }), { target: { value: t } });
  fireEvent.click(screen.getByRole("button", { name: "Send" }));
};
const card = { id: "cnf_7", expires: "2026-12-21T10:40:00Z", risk: "R2", name: "Post invoices", kind: "agent", input_hash: "abc123" };

describe("One Chat review fixes", () => {
  it("sends the card's own id and input hash with its Yes, and says which card it showed with a typed answer (C3)", async () => {
    const s = server([
      { session_id: "s1", reply: "I'll run Post invoices.\nShall I go ahead?", kind: "confirm", confirmation: card },
      { session_id: "s1", reply: "Started Post invoices (run_1).", kind: "started", run_id: "run_1" },
      { session_id: "s1", reply: "I'll run Post invoices.\nShall I go ahead?", kind: "confirm", confirmation: { ...card, id: "cnf_8" } },
      { session_id: "s1", reply: "Something else happened since I asked.", kind: "refused" }]);
    show(s.api);
    type("post invoices");
    await screen.findByRole("group", { name: "Post invoices" });
    expect(s.calls.at(-1)?.body).toMatchObject({ message: "post invoices", shown: null });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Yes, run it" })); });
    expect(s.calls.at(-1)?.body).toMatchObject({ session_id: "s1", message: "yes", confirmation: "cnf_7", input_hash: "abc123" });
    await screen.findByText("Started Post invoices (run_1).");
    type("post invoices again");
    await waitFor(() => expect(screen.getAllByRole("group", { name: "Post invoices" }).length).toBe(2));
    type("yes");
    await waitFor(() => expect(s.calls.at(-1)?.body).toMatchObject({ message: "yes", shown: "cnf_8" }));
    expect(s.calls.at(-1)?.body?.confirmation).toBeUndefined();
  });

  it("deletes the open chat after a confirmation, and lets the person search and page their chats (C7, C9)", async () => {
    const first = { chats: Array.from({ length: 20 }, (_, i) => ({ id: "c" + i, title: "chat " + i, last_used: "2026-12-21T09:00:00Z", messages: 2 })), total: 25, offset: 0, limit: 20 };
    const second = { chats: [{ id: "c20", title: "chat 20", last_used: "2026-12-20T09:00:00Z", messages: 4 }], total: 25, offset: 20, limit: 20 };
    const found = { chats: [{ id: "c3", title: "invoices for march", last_used: "2026-12-21T09:00:00Z", messages: 6 }], total: 1, offset: 0, limit: 20 };
    const s = server([{ session_id: "s1", reply: "Here you are.", kind: "answer" }],
      { "/api/chat?offset=0&limit=20": first, "/api/chat?offset=20&limit=20": second, "/api/chat?q=invoices&offset=0&limit=20": found });
    show(s.api);
    expect(screen.queryByRole("button", { name: "Delete this chat" })).toBeNull();   // nothing to delete before the first message
    type("what are my runs");
    await screen.findByText("Here you are.");
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Your chats" })); });
    const list = await screen.findByRole("navigation", { name: "Your chats" });
    expect(within(list).getByText("1\u201320 of 25")).toBeTruthy();
    await act(async () => { fireEvent.click(within(list).getByRole("button", { name: "Older chats" })); });
    expect(await within(list).findByRole("button", { name: "chat 20" })).toBeTruthy();
    fireEvent.change(within(list).getByRole("textbox", { name: "Search your chats" }), { target: { value: "invoices" } });
    await act(async () => { fireEvent.click(within(list).getByRole("button", { name: "Search" })); });
    expect(await within(list).findByRole("button", { name: "invoices for march" })).toBeTruthy();

    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Delete this chat" })); });
    const ask = screen.getByRole("alertdialog", { name: "Delete this chat" });
    expect(s.calls.some((c) => c.method === "DELETE")).toBe(false);   // nothing goes before the person confirms
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Delete" })); });
    expect(s.calls.find((c) => c.method === "DELETE")?.url).toBe("/api/chat/s1");
    expect(screen.queryByText("Here you are.")).toBeNull();
    expect(screen.queryByRole("button", { name: "Delete this chat" })).toBeNull();
  });

  it("takes messages up to the one limit the server has (C10)", () => {
    show(server([]).api);
    expect(MAX_CHAT_MESSAGE).toBe(4000);
    expect(screen.getByRole("textbox", { name: "Message" }).getAttribute("maxLength")).toBe("4000");
  });
});
