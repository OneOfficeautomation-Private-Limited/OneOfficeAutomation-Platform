import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import { AgentApis } from "./AgentApis";

afterEach(() => { cleanup(); location.hash = ""; });

const APIS = [
  { id: "a1", name: "Invoice lookup", bot_path: "Finance/Lookup.flow.json", device_id: "d1", timeout_seconds: 60, enabled: true, calls: 7, refused: 2, url: "/api/apitasks/a1/run",
    owner: "admin", owner_enabled: true, created_by: "admin", created: "2026-12-01T08:00:00Z", allow_from: ["10.1.0.0/16"], per_minute: 30, token_expires: null, token_expired: false },
  { id: "a2", name: "Quote", bot_path: "Sales/Quote.flow.json", serverless: true, timeout_seconds: 30, enabled: true, calls: 1, refused: 0, url: "/api/apitasks/a2/run",
    owner: "sam", owner_enabled: false, created_by: "sam", created: "2026-12-01T08:00:00Z", allow_from: [], token_expires: null, token_expired: false },
  { id: "a3", name: "Old", bot_path: "Sales/Old.flow.json", device_id: "d1", timeout_seconds: 30, enabled: false, calls: 0, refused: 0, url: "/api/apitasks/a3/run",
    owner: "admin", owner_enabled: true, created: "2026-12-01T08:00:00Z", allow_from: [] },
];

function server() {
  const calls: { method: string; url: string; body?: unknown }[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    const ok = (o: unknown) => new Response(JSON.stringify(o), { status: 200 });
    if (url === "/api/apitasks" && method === "GET") return ok({ tasks: APIS });
    if (url === "/api/devices") return ok({ devices: [{ id: "d1", name: "PC-1", status: "online" }] });
    if (url === "/api/apitasks/bulk") return ok({ changed: 1, results: [{ id: "a2", name: "Quote", ok: true }, { id: "a3", name: "Old", ok: false, error: "You may not change Agent APIs of agents in Sales" }] });
    if (url === "/api/apitasks/a1/token") return ok({ token: "tok-2", old_token_until: "2026-12-22T10:00:00Z" });
    if (url.startsWith("/api/apitasks/a1/calls")) return ok({ items: [
      { id: "c1", called: "2026-12-22T08:00:00Z", ip: "10.1.2.3", outcome: "ok", run_id: "r-1", status: "success", duration_ms: 1500 },
      { id: "c2", called: "2026-12-22T08:01:00Z", ip: "192.0.2.9", outcome: "refused", reason: "address not allowed" }],
      total: 2, counts: { ok: 1, refused: 1 }, refused_by_reason: [{ reason: "address not allowed", n: 1 }], source: "api_task:a1" });
    if (url === "/api/apitasks/a1" && method === "PUT") return ok({ ...APIS[0], ...body });
    if (url.startsWith("/api/apitasks/")) return ok({ ok: true });
    return ok({});
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}
const admin = { id: "1", username: "admin", display_name: "Admin", role: "admin", permissions: ["apitasks.manage", "repo.view"] } as unknown as CrUser;
const page = (api: CrApi, notices: string[] = []) => render(<HelpProvider><AgentApis api={api} user={admin} onNotice={(t) => notices.push(t)} /></HelpProvider>);

describe("Run > Agent APIs (run review part 2)", () => {
  it("shows the owner and what needs attention, keeps filters in the address and acts on many with each result", async () => {
    location.hash = "#/apitasks?state=attention";
    const { api, calls } = server();
    const notices: string[] = [];
    page(api, notices);
    const table = await screen.findByRole("table", { name: "Agent APIs list" });
    // only the one whose owner is disabled needs attention
    expect(await within(table).findByText("Owner disabled")).toBeTruthy();
    expect(within(table).queryByText("Invoice lookup")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Clear filters" }));
    expect(await within(table).findByText("Invoice lookup")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Search Agent APIs"), { target: { value: "quote" } });
    await waitFor(() => expect(location.hash).toContain("q=quote"));
    fireEvent.change(screen.getByLabelText("Search Agent APIs"), { target: { value: "" } });
    // bulk delete is asked first, with a reason, and reports each one that could not change
    fireEvent.click(within(table).getByLabelText("Select Quote"));
    fireEvent.click(within(table).getByLabelText("Select Old"));
    fireEvent.click(within(screen.getByRole("toolbar", { name: "Agent API actions" })).getByRole("button", { name: "Delete…" }));
    const ask = await screen.findByRole("dialog", { name: "Delete 2 Agent APIs?" });
    fireEvent.change(within(ask).getByLabelText("Reason (kept in the audit log)"), { target: { value: "retired" } });
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Delete" })); });
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ method: "POST", url: "/api/apitasks/bulk", body: { ids: ["a2", "a3"], action: "delete", reason: "retired" } })));
    await waitFor(() => expect(notices.join(" ")).toContain("1 could not change: Old"));
  });

  it("asks before a new token, with an overlap, and shows the token with when the old one stops", async () => {
    const { api, calls } = server();
    page(api);
    const table = await screen.findByRole("table", { name: "Agent APIs list" });
    fireEvent.click(await within(table).findByText("Invoice lookup"));
    const d = await screen.findByRole("dialog", { name: "Agent API Invoice lookup" });
    expect(d.textContent).toContain("Only from 10.1.0.0/16; at most 30 calls a minute");
    fireEvent.click(within(d).getByRole("button", { name: "New token…" }));
    const ask = await screen.findByRole("dialog", { name: "New token for Invoice lookup?" });
    fireEvent.change(within(ask).getByLabelText("Current token"), { target: { value: "60" } });
    fireEvent.change(within(ask).getByLabelText("Reason (kept in the audit log)"), { target: { value: "rotation" } });
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Make new token" })); });
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ method: "POST", url: "/api/apitasks/a1/token", body: { overlap_minutes: 60, expires: null, reason: "rotation" } })));
    const t = await screen.findByRole("dialog", { name: "Agent API Invoice lookup: its token" });
    expect(within(t).getByLabelText("Token").textContent).toBe("tok-2");
    expect(t.textContent).toContain("previous token keeps working until");
    expect(t.textContent).toContain("Idempotency-Key");
  });

  it("changes an Agent API in place and shows its call history with refusals", async () => {
    location.hash = "#/apitasks?open=a1";
    const { api, calls } = server();
    page(api);
    const d = await screen.findByRole("dialog", { name: "Agent API Invoice lookup" });
    fireEvent.mouseDown(within(d).getByRole("tab", { name: "Change" }));
    fireEvent.click(within(d).getByRole("tab", { name: "Change" }));
    const name = await within(d).findByLabelText("Name");
    fireEvent.change(name, { target: { value: "Invoice search" } });
    fireEvent.change(within(d).getByLabelText("Calls a minute (empty: no limit)"), { target: { value: "10" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save changes" })); });
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ method: "PUT", url: "/api/apitasks/a1",
      body: expect.objectContaining({ name: "Invoice search", per_minute: 10, owner: "admin", device_id: "d1", allow_from: "10.1.0.0/16", timeout_seconds: 60 }) })));
    fireEvent.mouseDown(within(d).getByRole("tab", { name: "History" }));
    fireEvent.click(within(d).getByRole("tab", { name: "History" }));
    const h = await within(d).findByRole("table", { name: /^Calls of / });
    expect(within(h).getByText("Refused: address not allowed")).toBeTruthy();
    expect(within(h).getByText("192.0.2.9")).toBeTruthy();
    expect(within(h).getByRole("link", { name: "r-1" })).toBeTruthy();
    expect(within(d).getByRole("link", { name: "Runs in Agent activity" }).getAttribute("href")).toContain("source=api");
  });
});
