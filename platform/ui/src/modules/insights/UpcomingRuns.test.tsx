import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser } from "../../api/cr";
import { UpcomingRuns } from "./UpcomingRuns";
import { info } from "./module";
import type { UpcomingPage, UpcomingRun } from "./consoleApi";

/** Run review part 2, U1-U8: Upcoming runs from the server, marks, missed apart, actions, address and CSV. */
describe("Upcoming runs", () => {
  beforeEach(() => { location.hash = "#/upcoming"; });
  afterEach(() => { cleanup(); localStorage.clear(); vi.useRealTimers(); });

  const run = (over: Partial<UpcomingRun>): UpcomingRun => ({ source: "schedule", at: "2030-01-02T09:00:00Z", bot_path: "Ops/Pay.flow.json", schedule_id: "s1", schedule: "Pay daily",
    where: "runner:d1", where_name: "PC-1", priority: 5, run_as: "ana", may_change: true, can_change_one: true, ...over });
  const page = (over: Partial<UpcomingPage> = {}): UpcomingPage => ({
    items: [run({}), run({ at: "2030-01-03T09:00:00Z", mark: "skipped", change_id: "c1", reason: "Stock count", by: "ana" }),
      run({ at: "2030-01-04T09:00:00Z", mark: "holiday", reason: "a day of the holiday calendar Days" }),
      run({ schedule_id: "s2", schedule: "Backup", at: "2030-01-02T09:00:30Z", can_change_one: false, kind: "every" })],
    total: 4, more: false, counts: {}, missed: [run({ schedule_id: "s9", schedule: "Late one", at: "2029-12-31T08:00:00Z", mark: "missed" })],
    places: [{ value: "runner:d1", label: "PC-1" }, { value: "pool:p1", label: "Pool Finance" }], can_manage: true, from: "", to: "", ...over });

  it("is gated on viewing schedules, not analytics", () => {
    expect(info.menu.find((m) => m.page.id === "upcoming")?.page.perm).toBe("schedules.view");
  });

  it("lists every run with its columns and marks, missed apart, filters in the address, and exports", async () => {
    const upcomingRuns = vi.fn(async (_p: Record<string, string>) => page());
    const api = { upcomingRuns } as unknown as CrApi;
    URL.createObjectURL = vi.fn(() => "blob:x");
    render(<UpcomingRuns api={api} user={{ username: "ana", permissions: ["schedules.view", "schedules.manage"] } as unknown as CrUser} onNotice={() => {}} />);
    const table = await screen.findByRole("table", { name: "Upcoming runs" });
    const rows = within(table).getAllByRole("row");
    expect(rows).toHaveLength(5);
    expect(rows[1].textContent).toContain("PC-1");
    expect(rows[1].textContent).toContain("ana");
    expect(rows[1].textContent).toContain("Same time");   // two runs on PC-1 in the same minute
    expect(rows[2].textContent).toContain("Skipped");
    expect(rows[2].textContent).toContain("Stock count");
    expect(rows[3].textContent).toContain("Holiday");
    expect(within(rows[1]).getByRole("link", { name: "Pay daily" }).getAttribute("href")).toBe("#/schedules?open=s1");
    // missed shown apart, not as upcoming
    expect(within(screen.getByRole("table", { name: "Missed runs" })).getByText("Late one")).toBeTruthy();
    expect(table.textContent).not.toContain("Late one");
    // the first call asks for the next 7 days, paged
    expect(upcomingRuns.mock.calls[0][0]).toMatchObject({ offset: "0", limit: "50" });
    expect(upcomingRuns.mock.calls[0][0]).toHaveProperty("from");
    // workflow waits on request: written to the address and sent to the server
    fireEvent.click(screen.getByRole("checkbox", { name: /Workflow waits/ }));
    await waitFor(() => expect(upcomingRuns).toHaveBeenLastCalledWith(expect.objectContaining({ waits: "1" })));
    await waitFor(() => expect(location.hash).toContain("waits=1"));
    // CSV of the whole list
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Export CSV" })); });
    expect(upcomingRuns).toHaveBeenLastCalledWith(expect.objectContaining({ offset: "0", limit: "500" }));
  });

  it("skips one run with a reason, and offers no single-run change for every-N-minutes schedules", async () => {
    const changeScheduleRun = vi.fn(async () => ({ conflicts: [] }));
    const setScheduleEnabled = vi.fn(async () => {});
    const api = { upcomingRuns: vi.fn(async () => page()), changeScheduleRun, setScheduleEnabled } as unknown as CrApi;
    const onNotice = vi.fn();
    render(<UpcomingRuns api={api} onNotice={onNotice} />);
    const table = await screen.findByRole("table", { name: "Upcoming runs" });
    const rows = within(table).getAllByRole("row");
    fireEvent.keyDown(within(rows[1]).getByRole("button", { name: /Actions for Pay daily/ }), { key: "Enter" });
    fireEvent.click(await screen.findByRole("menuitem", { name: "Skip this run…" }));
    const dialog = await screen.findByRole("dialog", { name: "Skip one run" });
    fireEvent.change(within(dialog).getByLabelText(/Reason/), { target: { value: "Quarter close" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Skip" })); });
    expect(changeScheduleRun).toHaveBeenCalledWith("s1", { change: "skip", at: "2030-01-02T09:00:00Z", reason: "Quarter close" });
    expect(onNotice).toHaveBeenCalled();
    // the every-N-minutes schedule: pause only
    fireEvent.keyDown(within(rows[4]).getByRole("button", { name: /Actions for Backup/ }), { key: "Enter" });
    expect(screen.queryByRole("menuitem", { name: "Skip this run…" })).toBeNull();
    fireEvent.click(await screen.findByRole("menuitem", { name: "Pause the schedule…" }));
    const pause = await screen.findByRole("dialog", { name: "Pause the schedule" });
    await act(async () => { fireEvent.click(within(pause).getByRole("button", { name: "Pause" })); });
    expect(setScheduleEnabled).toHaveBeenCalledWith("s2", false);
  });

  it("offers no changes to people who may only look", async () => {
    const api = { upcomingRuns: vi.fn(async () => page({ can_manage: false, items: [run({ may_change: false, can_change_one: false })] })) } as unknown as CrApi;
    render(<UpcomingRuns api={api} />);
    const table = await screen.findByRole("table", { name: "Upcoming runs" });
    fireEvent.keyDown(within(table).getByRole("button", { name: /Actions for Pay daily/ }), { key: "Enter" });
    expect(await screen.findByRole("menuitem", { name: "Open the schedule" })).toBeTruthy();
    expect(screen.queryByRole("menuitem", { name: "Pause the schedule…" })).toBeNull();
  });
});
