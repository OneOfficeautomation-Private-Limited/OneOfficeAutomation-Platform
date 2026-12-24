import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { Workflows } from "./Workflows";

/**
 * Run review part 2, Workflow runs (W1-W11): the list paged, filtered and counted by the server and kept in the
 * address; Cancel only for the starter or operators, with a reason; bulk actions with a result per run; a run's data
 * with its form labels; Retry failed step and Restart; a stuck run.
 */
afterEach(cleanup);
beforeEach(() => { history.replaceState(null, "", "#/workflows"); });

const RUNS = [
  { id: "w1", path: "Finance/Buy.process.json", version: 2, status: "waiting", stage: "ok", stage_name: "Approve", reference: "PO-1", started_by: "ann", created: "2026-12-20T08:00:00Z",
    waiting_on: "user:bob", waiting_kind: "person" },
  { id: "w2", path: "Finance/Buy.process.json", version: 2, status: "running", stage: "pay", stage_name: "Pay", reference: "PO-2", started_by: "me", created: "2026-12-20T09:00:00Z",
    clock_error: "WF.BAD_STAGE: no such step" },
  { id: "w3", path: "Finance/Buy.process.json", version: 2, status: "failed", stage: null, reference: "PO-3", started_by: "ann", created: "2026-12-19T08:00:00Z", finished: "2026-12-19T09:00:00Z",
    error: { code: "WF.AGENT_FAILED", message: "The agent task ended failed", stage: "pay" } },
];

function server() {
  const calls: { method: string; url: string; body?: Record<string, unknown> }[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method: init.method ?? "GET", url, body });
    const ok = (x: unknown) => new Response(JSON.stringify(x), { status: 200 });
    if (url.startsWith("/api/workflows/runs?") || url === "/api/workflows/runs") {
      const p = new URLSearchParams(url.split("?")[1] ?? "");
      const view = p.get("view") ?? "progress", going = (r: { status: string }) => r.status === "running" || r.status === "waiting";
      const rows = RUNS.filter((r) => view === "progress" ? going(r) : view === "failed" ? r.status === "failed" : view === "stuck" ? !!r.clock_error : !going(r));
      return ok({ runs: rows, total: 42, counts: { progress: 2, finished: 1, person: 1, late: 0, today: 0, failed: 1, stuck: 1 }, workflows: ["Finance/Buy.process.json", "Ops/Other.process.json"] });
    }
    if (url === "/api/workflows/runs/bulk") return ok({ done: 1, results: [{ id: "w1", reference: "PO-1", ok: true }, { id: "w2", reference: "PO-2", ok: false, error: "You may not cancel runs of this workflow" }] });
    if (url === "/api/workflows/runs/w3") return ok({ ...RUNS[2], may_stop: true, may_cancel: false, history: [], tasks: [], steps: [{ id: "pay", name: "Pay", type: "bot" }], children: [],
      data: { amount: 120, card: "••••••" }, fields: [{ id: "amount", label: "Amount", type: "number" }, { id: "card", label: "Card number", type: "text", sensitive: true }] });
    if (url === "/api/workflows/runs/w3/retry") return ok({ ok: true, stage: "pay" });
    if (url === "/api/workflows/runs/w3/restart") return ok({ id: "w9" });
    if (/^\/api\/workflows\/runs\/w\d\/cancel$/.test(url)) return ok({ ok: true });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}
const person = (permissions: string[]) => ({ id: "1", username: "me", display_name: "Me", role: "x", permissions }) as unknown as CrUser;
const lastList = (calls: { url: string }[]) => new URLSearchParams(calls.filter((c) => c.url.startsWith("/api/workflows/runs?")).at(-1)!.url.split("?")[1]);

describe("Workflow runs", () => {
  it("asks the server for a page with the filters, keeps them in the address, and shows its counts and total", async () => {
    const { api, calls } = server();
    render(<Workflows api={api} user={person(["runs.view"])} onNotice={() => {}} />);
    const list = await screen.findByRole("table", { name: "Workflow runs in progress" });
    expect(await within(list).findByText("PO-1")).toBeTruthy();
    expect(lastList(calls).get("view")).toBe("progress");
    expect(lastList(calls).get("limit")).toBe("50");
    const counts = screen.getByRole("group", { name: "Counts" });
    expect(within(counts).getByRole("button", { name: /Stuck/ }).textContent).toContain("1");
    expect(within(list).getByText("Stuck")).toBeTruthy();   // the run the server cannot move on
    fireEvent.click(within(counts).getByRole("button", { name: /Failed/ }));
    await waitFor(() => expect(lastList(calls).get("view")).toBe("failed"));
    expect(location.hash).toContain("view=failed");
    expect(await within(screen.getByRole("table", { name: "Finished workflow runs" })).findByText("WF.AGENT_FAILED: The agent task ended failed")).toBeTruthy();
    fireEvent.change(screen.getByRole("searchbox", { name: "Search workflow runs" }), { target: { value: "PO-3" } });
    await waitFor(() => expect(lastList(calls).get("q")).toBe("PO-3"), { timeout: 2000 });
    // a person without runs.stop sees no selection boxes, and no Cancel on runs others started
    expect(screen.queryByRole("checkbox", { name: "Select all" })).toBeNull();
  });

  it("shows Cancel only to the person who started the run or to operators, and asks for a reason", async () => {
    const { api, calls } = server();
    render(<Workflows api={api} user={person(["runs.view"])} onNotice={() => {}} />);
    const list = await screen.findByRole("table", { name: "Workflow runs in progress" });
    await within(list).findByText("PO-1");
    fireEvent.keyDown(within(list).getByRole("button", { name: "Actions for PO-1" }), { key: "Enter" });
    expect(within(await screen.findByRole("menu")).queryByRole("menuitem", { name: "Cancel run…" })).toBeNull();
    fireEvent.keyDown(screen.getByRole("menu"), { key: "Escape" });
    fireEvent.keyDown(within(list).getByRole("button", { name: "Actions for PO-2" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Cancel run…" }));
    const ask = screen.getByRole("alert");
    const go = within(ask).getByRole("button", { name: "Cancel run" }) as HTMLButtonElement;
    expect(go.disabled).toBe(true);
    fireEvent.change(within(ask).getByRole("textbox", { name: "Reason" }), { target: { value: "Ordered twice" } });
    await act(async () => { fireEvent.click(go); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", url: "/api/workflows/runs/w2/cancel", body: { reason: "Ordered twice" } }));
  });

  it("acts on selected runs at once and says which were not done", async () => {
    const { api, calls } = server();
    const notices: string[] = [];
    render(<Workflows api={api} user={person(["runs.view", "runs.stop"])} onNotice={(t) => notices.push(t)} />);
    const list = await screen.findByRole("table", { name: "Workflow runs in progress" });
    await within(list).findByText("PO-1");
    fireEvent.click(within(list).getByRole("checkbox", { name: "Select all" }));
    const bar = screen.getByRole("toolbar", { name: "Workflow run actions" });
    expect(within(bar).getByText("2 selected")).toBeTruthy();
    fireEvent.click(within(bar).getByRole("button", { name: "Cancel…" }));
    fireEvent.change(within(screen.getByRole("alert")).getByRole("textbox", { name: "Reason" }), { target: { value: "Supplier closed" } });
    await act(async () => { fireEvent.click(within(screen.getByRole("alert")).getByRole("button", { name: "Cancel runs" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", url: "/api/workflows/runs/bulk", body: { ids: ["w1", "w2"], action: "cancel", reason: "Supplier closed" } }));
    expect(notices.at(-1)).toContain("done on 1 of 2 runs");
    expect(notices.at(-1)).toContain("PO-2 (You may not cancel runs of this workflow)");
  });

  it("opens a failed run with labelled, masked data; retries its step and restarts it with a reason", async () => {
    history.replaceState(null, "", "#/workflows?run=w3");
    const { api, calls } = server();
    render(<Workflows api={api} user={person(["runs.view", "runs.stop"])} onNotice={() => {}} />);
    const run = await screen.findByRole("dialog", { name: "Workflow run PO-3" });
    fireEvent.click(within(run).getByRole("tab", { name: "Data" }));
    const data = within(run).getByRole("table", { name: "Data" });
    expect(within(data).getByText("Card number")).toBeTruthy();
    expect(within(data).getByText("••••••")).toBeTruthy();
    expect(within(run).queryByRole("button", { name: "Cancel run…" })).toBeNull();   // it has ended
    fireEvent.click(within(run).getByRole("button", { name: "Retry failed step…" }));
    const retry = within(run).getByRole("group", { name: "Retry failed step" });
    expect((within(retry).getByRole("button", { name: "Retry failed step" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(retry).getByLabelText("Why try the failed step again?"), { target: { value: "The ERP is back" } });
    await act(async () => { fireEvent.click(within(retry).getByRole("button", { name: "Retry failed step" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", url: "/api/workflows/runs/w3/retry", body: { reason: "The ERP is back" } }));
    fireEvent.click(within(run).getByRole("button", { name: "Restart with same data…" }));
    fireEvent.change(within(run).getByLabelText("Why start the run again?"), { target: { value: "Customer asked again" } });
    await act(async () => { fireEvent.click(within(within(run).getByRole("group", { name: "Restart" })).getByRole("button", { name: "Restart" })); });
    expect(calls).toContainEqual(expect.objectContaining({ method: "POST", url: "/api/workflows/runs/w3/restart", body: { reason: "Customer asked again" } }));
  });
});
