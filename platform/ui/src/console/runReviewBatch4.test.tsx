import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser, Runner, Schedule, ScheduleHistoryRow, Trigger } from "../api/cr";
import { EditSchedule, Schedules, timeZones } from "./Schedules";
import { Triggers } from "./Triggers";
import { Devices } from "./Devices";

/**
 * Run review, batch 4 (21 Dec 2026), the pages: schedules (S12 overlap rules and grace, S13 changes in place, bulk
 * changes, filters and paged history, S14 the timeline), triggers (S23 settings in place, S24 bulk actions and the
 * Event filter) and runners (R22 the list from the server with sorting, R23 one call to disable several).
 */
const admin = (permissions: string[]) => ({ id: "u1", username: "admin", display_name: "Admin", role: "admin", permissions } as CrUser);

describe("schedules, batch 4", () => {
  afterEach(() => { cleanup(); location.hash = ""; });

  const s = { id: "s1", name: "Pay at nine", bot_path: "Finance/Pay.flow.json", device_id: "d1", kind: "daily", at_time: "09:00", time_zone: "UTC",
    enabled: true, next_run: "2026-12-22T09:00:00Z", overlap: "allow", created_by: "admin" } as unknown as Schedule;

  it("changes the agent, where it runs, the overlap rule and the grace in place, and pages the history", async () => {
    const updateSchedule = vi.fn(async () => undefined);
    const page = (n: number, from: number): ScheduleHistoryRow[] => Array.from({ length: n }, (_, i) => ({ at: new Date(Date.UTC(2026, 11, 20) - (from + i) * 3_600_000).toISOString(), what: "run", run_id: "r" + (from + i), status: "success" }));
    const scheduleHistory = vi.fn(async (_id: string, _limit?: number, offset?: number) => offset ? page(2, 30) : page(30, 0));
    const api = {
      calendars: async () => [], previewSchedule: async () => ({ kind: "daily", time_zone: "UTC", next_runs: [] }), scheduleConflicts: async () => ({ minutes: 0, conflicts: [] }),
      scheduleUpcoming: async () => ({ can_change: true, time_zone: "UTC", runs: [] }), scheduleHistory, updateSchedule,
      liveAgents: async () => [{ path: "Finance/Pay.flow.json", production_version: 2 }, { path: "Finance/Refund.flow.json", production_version: 1 }],
      agentFlow: async () => ({ flow: { id: "x", steps: [], variables: [] } }), vaultFolders: async () => [],
    } as unknown as CrApi;
    render(<EditSchedule api={api} s={s} manage runsOn="PC-1" runners={[{ id: "d1", name: "PC-1", status: "online" } as Runner]}
      pools={[{ id: "p1", name: "Finance pool", devices: ["d1"] }] as never} onClose={() => {}} onCopy={() => {}} onSaved={() => {}} />);
    // S12: the four overlap rules and the grace
    const overlap = screen.getByLabelText("When the previous run is still going") as HTMLSelectElement;
    expect([...overlap.options].map((o) => o.value)).toEqual(["allow", "skip", "wait_one", "stop_previous"]);
    fireEvent.change(overlap, { target: { value: "wait_one" } });
    fireEvent.change(screen.getByLabelText(/A time counts as missed after/), { target: { value: "45" } });
    // S13: what it runs and where, in place
    fireEvent.click(screen.getByRole("switch", { name: "Change what it runs and where" }));
    const agent = await screen.findByLabelText("Agent (its live version)") as HTMLSelectElement;
    await waitFor(() => expect(agent.options.length).toBe(2));
    fireEvent.change(agent, { target: { value: "Finance/Refund.flow.json" } });
    fireEvent.change(screen.getByLabelText("Where it runs"), { target: { value: "pool" } });
    fireEvent.change(screen.getByLabelText("Runner pool"), { target: { value: "p1" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save changes" })); });
    expect(updateSchedule).toHaveBeenCalledWith("s1", expect.objectContaining({ overlap: "wait_one", missed_grace_minutes: 45,
      bot_path: "Finance/Refund.flow.json", device_id: null, pool_id: "p1", inputs: {} }));
    // S13: the history a page at a time
    const history = await screen.findByRole("table", { name: "Schedule history" });
    expect(within(history).getAllByRole("row")).toHaveLength(31);
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Show older" })); });
    expect(scheduleHistory).toHaveBeenLastCalledWith("s1", 30, 30);
    expect(within(screen.getByRole("table", { name: "Schedule history" })).getAllByRole("row")).toHaveLength(33);
    expect(screen.queryByRole("button", { name: "Show older" })).toBeNull();
  });

  it("lists time zones with their offset, keeping one it does not know", () => {
    const z = timeZones("Somewhere/Else");
    expect(z[0]).toEqual({ value: "Somewhere/Else", label: "Somewhere/Else" });
    expect(z.find((x) => x.value === "UTC")?.label).toMatch(/^\(UTC(\+00:00)?\) UTC$/);
  });

  const list = [
    { ...s, id: "s1", name: "Pay at nine", last_run_id: "r1", last_status: "failed", last_run: "2026-12-20T09:00:00Z" },
    { ...s, id: "s2", name: "Backup", bot_path: "Ops/Backup.flow.json", pool_id: "p1", device_id: null, last_run_id: "r2", last_status: "success", last_run: "2026-12-20T03:00:00Z", created_by: "ravi" },
    { ...s, id: "s3", name: "New one", last_run_id: null, last_run: null },
  ] as Schedule[];
  const pageApi = (extra: Record<string, unknown> = {}) => ({
    schedules: async () => list, schedulesPage: async () => ({ schedules: list }), devices: async () => [{ id: "d1", name: "Alpha", status: "online" }], pools: async () => [{ id: "p1", name: "Night pool", devices: ["d1"] }],
    calendars: async () => [{ name: "Year end", dates: [] }], ...extra,
  } as unknown as CrApi);

  it("filters by how the last run ended, and changes the holiday calendar of the selected schedules in one call", async () => {
    location.hash = "#/schedules?last=failed";
    const bulkScheduleChange = vi.fn(async () => ({ changed: 1, results: [] }));
    const notice = vi.fn();
    render(<Schedules api={pageApi({ bulkScheduleChange })} user={admin(["schedules.view", "schedules.manage", "devices.view"])} onNotice={notice} />);
    const table = await screen.findByRole("table", { name: "Schedules list" });
    await waitFor(() => expect(within(table).getByText("Pay at nine")).toBeTruthy());
    expect(within(table).queryByText("Backup")).toBeNull();
    expect(within(table).queryByText("New one")).toBeNull();
    fireEvent.click(within(table).getByLabelText("Select Pay at nine"));
    fireEvent.click(screen.getByRole("button", { name: "Holiday calendar" }));
    const dialog = await screen.findByRole("dialog", { name: "Holiday calendar" });
    const cal = within(dialog).getByLabelText(/Skip the dates of/) as HTMLSelectElement;
    await waitFor(() => expect(cal.options.length).toBe(2));
    fireEvent.change(cal, { target: { value: "Year end" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Change 1 schedule" })); });
    expect(bulkScheduleChange).toHaveBeenCalledWith(["s1"], "calendar", { holiday_calendar: "Year end" });
    expect(notice).toHaveBeenCalledWith("Changed 1 of 1 schedule(s).");
  });

  it("shows the timeline by runner, marking runs that overlap on one runner", async () => {
    const at = (h: number, m = 0) => new Date(new Date().setHours(h, m, 0, 0)).toISOString();
    const scheduleTimeline = vi.fn(async () => ({ runs: [
      { schedule_id: "s1", schedule: "Pay at nine", bot_path: "Finance/Pay.flow.json", device_id: "d1", at: at(9), minutes: 30 },
      { schedule_id: "s3", schedule: "New one", bot_path: "Finance/Pay.flow.json", device_id: "d1", at: at(9, 15), minutes: 10 },
      { schedule_id: "s2", schedule: "Backup", bot_path: "Ops/Backup.flow.json", pool_id: "p1", at: at(3), minutes: 60 },
    ] }));
    const opened: string[] = [];
    render(<Schedules api={pageApi({ scheduleTimeline, scheduleHistory: async () => [], scheduleUpcoming: async () => ({ can_change: true, time_zone: "UTC", runs: [] }),
      previewSchedule: async () => ({ kind: "daily", time_zone: "UTC", next_runs: [] }) })} user={admin(["schedules.view", "devices.view"])} onNotice={(t) => opened.push(t)} />);
    await screen.findByText("Pay at nine");
    fireEvent.click(screen.getByRole("button", { name: "Timeline" }));
    const grid = await screen.findByRole("table", { name: "Schedules timeline" });
    const midnight = new Date(); midnight.setHours(0, 0, 0, 0);
    expect(scheduleTimeline).toHaveBeenCalledWith(midnight.toISOString(), 1);   // a full time: the server's answer to a plain date was an error
    const rows = within(grid).getAllByRole("row").slice(1);
    expect(rows.map((r) => within(r).getByRole("rowheader").textContent)).toEqual(["Alpha", "Pool Night pool"]);
    expect(screen.getByRole("status").textContent).toContain("3 runs · 2 overlapping on the same runner");
    const clash = within(rows[0]).getAllByRole("button");
    expect(clash.every((b) => b.className.includes("is-clash"))).toBe(true);
    expect(within(rows[1]).getByRole("button").className).not.toContain("is-clash");
    fireEvent.change(screen.getByLabelText("Show"), { target: { value: "7" } });
    await waitFor(() => expect(scheduleTimeline).toHaveBeenLastCalledWith(expect.any(String), 7));
    const again = within(await screen.findByRole("table", { name: "Schedules timeline" })).getAllByRole("row")[1];
    fireEvent.click(within(again).getAllByRole("button")[0]);
    expect(await screen.findByRole("dialog", { name: "Schedule Pay at nine" })).toBeTruthy();
  });
});

describe("triggers, batch 4", () => {
  afterEach(() => { cleanup(); location.hash = ""; });
  const triggers: Trigger[] = [
    { id: "t1", name: "Orders poll", kind: "http_poll", bot_path: "Ops/Orders.flow.json", enabled: true, evaluated_on: "server", created_by: "admin",
      config: { url: "https://api.example.com/orders", interval_seconds: 60, items_path: "$.items[*]", auth_ref: "api/orders/token", fire_existing: false } },
    { id: "t2", name: "New invoices", kind: "file", bot_path: "Finance/Invoice.flow.json", device_id: "d1", enabled: true, evaluated_on: "runner", folder: "C:\\in", pattern: "*.pdf" },
  ] as Trigger[];
  const fake = (extra: Record<string, unknown> = {}) => ({ triggers: async () => triggers, triggersPage: async () => ({ triggers }), devices: async () => [{ id: "d1", name: "PC-1", status: "online" }], pools: async () => [], ...extra } as unknown as CrApi);

  it("shows settings by their form names and changes only the ones edited", async () => {
    const updateTrigger = vi.fn(async () => undefined);
    render(<Triggers api={fake({ updateTrigger })} user={admin(["triggers.view", "triggers.manage"])} onNotice={() => {}} />);
    fireEvent.click(await screen.findByText("Orders poll"));
    const dialog = await screen.findByRole("dialog", { name: /Trigger Orders poll/ });
    expect(within(dialog).getByText("Check every (seconds, 15 or more)")).toBeTruthy();
    expect(within(dialog).queryByText("interval_seconds")).toBeNull();
    fireEvent.click(within(dialog).getByRole("switch", { name: "Change the event's settings" }));
    const group = within(dialog).getByRole("group", { name: "The event's settings" });
    fireEvent.change(within(group).getByLabelText("Check every (seconds, 15 or more)"), { target: { value: "300" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Save changes" })); });
    expect(updateTrigger).toHaveBeenCalledWith("t1", expect.objectContaining({ config: { interval_seconds: 300 } }));
  });

  it("pauses the selected triggers in one call and filters by event", async () => {
    location.hash = "#/triggers?kind=file";
    const bulkTriggers = vi.fn(async () => ({ changed: 1, results: [{ id: "t2", ok: true }] }));
    const notice = vi.fn();
    render(<Triggers api={fake({ bulkTriggers })} user={admin(["triggers.view", "triggers.manage"])} onNotice={notice} />);
    const table = await screen.findByRole("table", { name: "Triggers list" });
    await waitFor(() => expect(within(table).getByText("New invoices")).toBeTruthy());
    expect(within(table).queryByText("Orders poll")).toBeNull();
    fireEvent.click(within(table).getByLabelText("Select New invoices"));
    await act(async () => { fireEvent.click(within(screen.getByRole("toolbar", { name: "Trigger actions" })).getByRole("button", { name: "Pause" })); });
    expect(bulkTriggers).toHaveBeenCalledWith(["t2"], "disable", undefined);
    expect(notice).toHaveBeenCalledWith("Paused 1 of 1 trigger.");
  });
});

describe("runners, batch 4", () => {
  afterEach(() => { cleanup(); location.hash = ""; vi.restoreAllMocks(); });
  const runners = [
    { id: "d1", name: "Alpha", status: "online", enabled: true, queued: 2 },
    { id: "d2", name: "Bravo", status: "offline", enabled: true, queued: 0 },
  ] as Runner[];

  it("asks the server for the page, sorts by a heading, and disables several in one call after saying what waits", async () => {
    const devicesPage = vi.fn(async () => ({ devices: runners, total: 2, counts: { online: 1, offline: 1 }, all: 2 }));
    const setDevicesEnabled = vi.fn(async () => ({ changed: 2, results: [{ id: "d1", ok: true, queued: 2 }, { id: "d2", ok: true, queued: 0 }] }));
    const ask = vi.spyOn(window, "confirm").mockReturnValue(true);
    const notice = vi.fn();
    const api = { devicesPage, setDevicesEnabled, pools: async () => [], devices: async () => runners, device: async () => runners[0] } as unknown as CrApi;
    render(<Devices api={api} user={admin(["devices.view", "devices.manage"])} onNotice={notice} />);
    const table = await screen.findByRole("table", { name: "Runners list" });
    await waitFor(() => expect(within(table).getByText("Alpha")).toBeTruthy());
    expect(devicesPage).toHaveBeenCalledWith(expect.objectContaining({ offset: "0", limit: "50", searchIn: "name" }));
    expect(screen.getByText(/2 runners · 1 of 2 available/)).toBeTruthy();
    fireEvent.click(within(table).getByRole("button", { name: "Runner" }));
    await waitFor(() => expect(devicesPage).toHaveBeenLastCalledWith(expect.objectContaining({ sort: "name" })));
    fireEvent.click(within(table).getByRole("button", { name: "Runner" }));
    await waitFor(() => expect(devicesPage).toHaveBeenLastCalledWith(expect.objectContaining({ sort: "-name" })));
    fireEvent.click(within(table).getByLabelText("Select all"));
    await act(async () => { fireEvent.click(within(screen.getByRole("toolbar", { name: "Runner actions" })).getByRole("button", { name: "Disable" })); });
    expect(ask).toHaveBeenCalledWith(expect.stringContaining("2 runs wait on them"));
    expect(setDevicesEnabled).toHaveBeenCalledWith(["d1", "d2"], false);
    expect(notice).toHaveBeenCalledWith("Disabled 2 of 2 runners.");
  });
});
