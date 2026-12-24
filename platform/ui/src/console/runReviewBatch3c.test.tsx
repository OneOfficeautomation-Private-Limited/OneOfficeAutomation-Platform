import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser, EnvironmentLock, HumanTask, LockEntry, WorkItem } from "../api/cr";
import { EnvironmentLocks } from "./EnvironmentLocks";
import { Inbox } from "./Inbox";
import { Queues, QueueForm } from "./Queues";

/** Run review, batch 3c/3d (21 Dec 2026): queues (Q7-Q10), task inbox (Q18-Q21) and environment locks (R26-R29). */
describe("run review batch 3c", () => {
  afterEach(() => { cleanup(); vi.restoreAllMocks(); history.replaceState(null, "", "#/"); });

  const admin = (perms: string[]) => ({ id: "u1", username: "ann", display_name: "Ann", role: "admin", permissions: perms }) as CrUser;

  it("sorts and filters items on the server, acts on every matching item, and shows an item's history (Q7, Q8, Q9)", async () => {
    const item = (id: string): WorkItem => ({ id, reference: id.toUpperCase(), status: "failed", attempts: 1, priority: 0, data: "{}", updated: "2026-12-21T09:00:00Z", updated_by: "ben" });
    const queueItems = vi.fn(async () => ({ items: [item("i1"), item("i2")], total: 250 }));
    const itemsActionMatching = vi.fn(async () => ({ changed: 240, skipped: 10, matched: 250 }));
    const itemHistory = vi.fn(async () => [
      { at: "2026-12-21T09:00:00Z", kind: "change" as const, actor: "ben", action: "retried" },
      { at: "2026-12-21T08:00:00Z", kind: "attempt" as const, run_id: "r9", status: "failed", runner: "PC-1", error: "EXCEL.NOT_FOUND" }]);
    const queue = { id: "q1", name: "Invoices", max_attempts: 2, processing: false, sla_minutes: 60, counts: { failed: 250 }, members: [], model: null };
    const api = { queues: async () => [queue], pools: async () => [], queue: async () => queue, queueItems, itemsActionMatching, itemHistory } as unknown as CrApi;
    const onNotice = vi.fn();
    history.replaceState(null, "", "#/queues?queue=q1");
    render(<Queues api={api} user={admin(["queues.view", "queues.work"])} onNotice={onNotice} />);
    const view = await screen.findByRole("dialog", { name: "Work queue Invoices" });
    const table = await within(view).findByRole("table", { name: "Work items" });
    await within(table).findByText("I1");
    expect(within(table).getAllByText(/· ben/).length).toBe(2);

    // Q8: a header sorts on the server; a filter goes with the request
    fireEvent.click(within(table).getByRole("button", { name: "Priority" }));
    fireEvent.change(within(view).getByLabelText("Exception"), { target: { value: "system" } });
    fireEvent.change(within(view).getByLabelText("Service level"), { target: { value: "overdue" } });
    await waitFor(() => expect(queueItems).toHaveBeenLastCalledWith("q1", "", "", 50, "", 0, expect.objectContaining({ sort: "priority", error_kind: "system", sla: "overdue" })));

    // Q7: all items on the page ticked → every matching item, then Retry asks the server with the filter
    await within(table).findByText("I1");
    fireEvent.click(within(table).getByLabelText("Select all items"));
    fireEvent.click(within(view).getByRole("button", { name: "Select all 250 that match" }));
    expect(within(view).getByText("All 250 matching items selected")).toBeTruthy();
    await act(async () => { fireEvent.click(within(view).getByRole("button", { name: "Retry" })); });
    expect(itemsActionMatching).toHaveBeenCalledWith("q1", "retry", expect.objectContaining({ error_kind: "system", sla: "overdue" }), undefined, undefined);
    expect(onNotice).toHaveBeenCalledWith(expect.stringMatching(/^Retrying 240 of 250 items; 10 were/));

    // Q9: an item's history
    await within(table).findByText("I1");
    fireEvent.keyDown(within(table).getByRole("button", { name: "Actions for I1" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "History" }));
    const h = await screen.findByRole("table", { name: "History of the item" });
    expect(within(h).getByText("Retried")).toBeTruthy();
    expect(within(h).getByRole("link", { name: "run r9" })).toBeTruthy();
    expect(within(h).getByText("failed · EXCEL.NOT_FOUND")).toBeTruthy();
  });

  it("saves a queue's runner limit, share, hours and deadline window (Q10)", async () => {
    const saveQueue = vi.fn(async () => {});
    const api = { liveAgents: async () => [], itemModels: async () => [], saveQueue } as unknown as CrApi;
    render(<QueueForm api={api} queue={{ id: "q1", name: "Invoices", max_attempts: 2, processing: false, counts: {} }} pools={[]} onClose={() => {}} onSaved={() => {}} />);
    fireEvent.change(screen.getByLabelText("Runners at most"), { target: { value: "3" } });
    fireEvent.change(screen.getByLabelText("Share of the pool"), { target: { value: "2" } });
    fireEvent.change(screen.getByLabelText("Start items from"), { target: { value: "08:00" } });
    fireEvent.change(screen.getByLabelText("Until"), { target: { value: "18:00" } });
    fireEvent.change(screen.getByLabelText("Items due within (minutes) go first"), { target: { value: "30" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save changes" })); });
    expect(saveQueue).toHaveBeenCalledWith("q1", expect.objectContaining({ max_runners: 3, share_weight: 2, window_from: "08:00", window_to: "18:00", deadline_minutes: 30, time_zone: null }));
  });

  it("approves several tasks together, forwards one with a reason, shows its history, and delegates while away (Q18-Q21)", async () => {
    vi.spyOn(window, "confirm").mockReturnValue(true);
    const task = (id: string, extra: Partial<HumanTask> = {}): HumanTask => ({ id, title: "Approve " + id, kind: "approval", status: "open", assignee: "role:finance", can_act: true, created: "2026-12-21T08:00:00Z", ...extra });
    const tasks = vi.fn(async () => [task("t1", { priority: 7, at_risk: true, due: "2026-12-21T12:00:00Z" }), task("t2", { delegated_from: "carl" })]);
    const tasksBulk = vi.fn(async () => [{ id: "t1", ok: true }, { id: "t2", ok: false, error: "Already done" }]);
    const forwardTask = vi.fn(async () => {});
    const taskTimeline = vi.fn(async () => [{ at: "2026-12-21T08:00:00Z", action: "task.create", detail: { assignee: "role:finance" } },
      { at: "2026-12-21T09:00:00Z", action: "task.forward", actor: "ann", detail: { to: "dan", reason: "On leave" } }]);
    const delegations = vi.fn(async () => []);
    const delegate = vi.fn(async () => ({ id: "dl1" }));
    const api = { tasks, tasksBulk, forwardTask, taskTimeline, delegations, delegate } as unknown as CrApi;
    const onNotice = vi.fn();
    render(<Inbox api={api} user={admin(["tasks.view"])} onNotice={onNotice} />);
    const table = await screen.findByRole("table", { name: "Tasks to do" });
    await within(table).findByText("Approve t1");
    expect(within(table).getByText("P7")).toBeTruthy();
    expect(within(table).getByText("Due soon")).toBeTruthy();
    expect(within(table).getByText(/for carl \(delegated\)/)).toBeTruthy();

    // Q19: tick both, approve together
    fireEvent.click(within(table).getByLabelText("Select all shown tasks"));
    const bar = screen.getByRole("toolbar", { name: "Selected tasks" });
    fireEvent.change(within(bar).getByLabelText("Comment for the selected approvals"), { target: { value: "Fine" } });
    await act(async () => { fireEvent.click(within(bar).getByRole("button", { name: "Approve" })); });
    expect(tasksBulk).toHaveBeenCalledWith(["t1", "t2"], "approve", "Fine");
    expect(onNotice).toHaveBeenCalledWith(expect.stringMatching(/^Approved: 1 of 2\..*Already done/));

    // Q20: the search goes to the server
    fireEvent.change(screen.getByLabelText("Search tasks"), { target: { value: "INV-7" } });
    await waitFor(() => expect(tasks).toHaveBeenLastCalledWith("open", false, "INV-7", ""));
    fireEvent.change(screen.getByLabelText("Search tasks"), { target: { value: "" } });

    // Q18 and Q21: forward with a reason; the timeline
    fireEvent.click(await within(table).findByText("Approve t1"));
    const panel = await screen.findByRole("dialog", { name: "Approve t1" });
    await act(async () => { fireEvent.click(within(panel).getByRole("button", { name: "Show" })); });
    expect(within(panel).getByText(/Forwarded by ann to dan: On leave/)).toBeTruthy();
    fireEvent.click(within(panel).getByRole("button", { name: "Forward…" }));
    fireEvent.change(within(panel).getByLabelText("To (user name, or role:name)"), { target: { value: "dan" } });
    expect((within(panel).getByRole("button", { name: "Forward" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(panel).getByLabelText("Why (kept in the audit trail)"), { target: { value: "Dan owns this supplier" } });
    await act(async () => { fireEvent.click(within(panel).getByRole("button", { name: "Forward" })); });
    expect(forwardTask).toHaveBeenCalledWith("t1", "dan", "Dan owns this supplier");

    // Q18: while I am away
    fireEvent.click(screen.getByRole("button", { name: "While I am away" }));
    const away = await screen.findByRole("dialog", { name: "While I am away" });
    fireEvent.change(within(away).getByLabelText("To (user name, or role:name)"), { target: { value: "role:finance" } });
    fireEvent.change(within(away).getByLabelText("First day"), { target: { value: "2027-01-04" } });
    fireEvent.change(within(away).getByLabelText("Last day"), { target: { value: "2027-01-08" } });
    await act(async () => { fireEvent.click(within(away).getByRole("button", { name: "Add" })); });
    expect(delegate).toHaveBeenCalledWith({ to: "role:finance", starts: "2027-01-04", ends: "2027-01-08" });
  });

  it("shows waiting runs and left-behind locks, gives back several with a reason, and defines a counted lock (R26-R29)", async () => {
    const lock = (name: string, extra: Partial<EnvironmentLock> = {}): EnvironmentLock => ({ name, run_id: "r-" + name, acquired: "2026-12-21T08:00:00Z", expires: "2026-12-21T09:00:00Z",
      bot_path: "Finance/Close.flow.json", run_status: "running", ...extra });
    const environmentLocks = vi.fn(async () => [lock("ERP login", { waiting: 2, waiters: [{ run_id: "r7", since: "2026-12-21T08:10:00Z" }] }), lock("Mailbox", { orphaned: true, run_status: "failed" })]);
    const releaseLocks = vi.fn(async () => ({ released: 2 }));
    const entry: LockEntry = { name: "ERP login", defined: false, capacity: 1, held: 1, waiting: 2, last_run: "r1" };
    const lockCatalogue = vi.fn(async () => [entry]);
    const defineLock = vi.fn(async () => {});
    const api = { environmentLocks, releaseLocks, lockCatalogue, defineLock } as unknown as CrApi;
    const onNotice = vi.fn();
    render(<EnvironmentLocks api={api} user={admin(["devices.view", "locks.manage"])} onNotice={onNotice} />);
    const table = await screen.findByRole("table", { name: "Environment locks list" });
    await within(table).findByText("ERP login");
    expect(within(table).getByText("2").getAttribute("title")).toContain("Run r7");
    expect(within(table).getByText("Likely left behind")).toBeTruthy();
    expect(within(table).getByRole("link", { name: "Run r-Mailbox" }).getAttribute("href")).toBe("#/activity?run=r-Mailbox");
    expect(within(table).getAllByText("Close").length).toBe(2);

    // R28: give back two with a reason
    fireEvent.click(within(table).getByLabelText("Select ERP login"));
    fireEvent.click(within(table).getByLabelText("Select Mailbox"));
    fireEvent.click(screen.getByRole("button", { name: "Give back 2" }));
    const ask = screen.getByRole("alert");
    expect((within(ask).getByRole("button", { name: "Give back" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(ask).getByLabelText("Why the locks are given back"), { target: { value: "Runs stuck after the outage" } });
    await act(async () => { fireEvent.click(within(ask).getByRole("button", { name: "Give back" })); });
    expect(releaseLocks).toHaveBeenCalledWith(["ERP login", "Mailbox"], "Runs stuck after the outage");
    expect(onNotice).toHaveBeenCalledWith("Gave back 2 locks.");

    // R29: the catalogue; define the lock for two runs at once
    fireEvent.click(screen.getByRole("tab", { name: "All locks" }));
    const all = await screen.findByRole("table", { name: "All locks" });
    await within(all).findByText(/not defined/);
    fireEvent.click(within(all).getByRole("button", { name: "Define" }));
    const d = await screen.findByRole("dialog", { name: "Lock ERP login" });
    fireEvent.change(within(d).getByLabelText("Runs that hold it at once"), { target: { value: "2" } });
    fireEvent.change(within(d).getByLabelText("A run waits at most (minutes)"), { target: { value: "15" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    expect(defineLock).toHaveBeenCalledWith(expect.objectContaining({ name: "ERP login", capacity: 2, wait_limit: 900, default_lease: null }));
  });
});
