import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, Schedule } from "../api/cr";
import { EditSchedule } from "./Schedules";

/** Schedules (29 Nov 2026, step 4): one run skipped or moved from the schedule's upcoming runs, and undone. */
describe("changing one run of a schedule", () => {
  afterEach(cleanup);
  const s = { id: "s1", name: "Pay at nine", bot_path: "Finance/Pay.flow.json", device_id: "d1", kind: "daily", at_time: "09:00", time_zone: "UTC",
    enabled: true, next_run: "2026-11-30T09:00:00Z" } as unknown as Schedule;
  const base = {
    calendars: async () => [],
    scheduleHistory: async () => [{ at: "2026-11-29T09:00:00Z", what: "one run moved", by: "ravi",
      details: JSON.stringify({ at: "2026-12-01T09:00:00Z", to: "2026-12-01T07:30:00Z", reason: "Audit" }) }],
    updateSchedule: async () => undefined,
  };

  it("skips one run with a reason, warns before a move overlaps, and undoes a change", async () => {
    const changeScheduleRun = vi.fn(async (_id: string, b: { check?: boolean }) =>
      b.check ? { minutes: 10, conflicts: [{ schedule_id: "s2", schedule: "Backup at three", at: "2026-12-01T15:00:00Z", theirs_at: "2026-12-01T15:05:00Z" }] }
        : { id: "c9", next_run: "2026-12-01T09:00:00Z", conflicts: [] });
    const undoScheduleRunChange = vi.fn(async () => ({ next_run: "2026-11-30T09:00:00Z" }));
    const api = { ...base, changeScheduleRun, undoScheduleRunChange,
      scheduleUpcoming: async () => ({ can_change: true, time_zone: "UTC", runs: [
        { time: "2026-11-30T09:00:00Z", local: "2026-11-30T09:00Z", holiday: false },
        { time: "2026-12-01T07:30:00Z", local: "2026-12-01T07:30Z", holiday: false, change: "moved", moved_from: "2026-12-01T09:00:00Z", change_id: "c1", reason: "Audit", by: "ravi" },
      ] }) } as unknown as CrApi;
    render(<EditSchedule api={api} s={s} manage runsOn="PC-1" onClose={() => {}} onCopy={() => {}} onSaved={() => {}} />);
    const table = await screen.findByRole("table", { name: "Upcoming runs" });
    expect(table.textContent).toContain("Moved from");
    expect(table.textContent).toContain("Audit (ravi)");
    // the history shows a moved run as its times and reason, with who moved it (not the stored details)
    const history = await screen.findByRole("table", { name: "Schedule history" });
    expect(history.textContent).toContain("→");
    expect(history.textContent).toContain("Audit · ravi");
    expect(history.textContent).not.toContain("{");
    const rows = within(table).getAllByRole("row");
    // skip the first run, with a reason
    fireEvent.click(within(rows[1]).getByRole("button", { name: "Skip" }));
    fireEvent.change(screen.getByLabelText("Why (kept in the history)"), { target: { value: "Bank holiday" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Skip this run" })); });
    expect(changeScheduleRun).toHaveBeenCalledWith("s1", expect.objectContaining({ change: "skip", at: "2026-11-30T09:00:00Z", reason: "Bank holiday" }));
    // a move shows the overlap it would make before it is saved
    fireEvent.click(within(within(screen.getByRole("table", { name: "Upcoming runs" })).getAllByRole("row")[1]).getByRole("button", { name: "Move…" }));
    fireEvent.change(screen.getByLabelText("To (your time)"), { target: { value: "2026-12-01T15:00" } });
    const warn = await screen.findByRole("note", {}, { timeout: 3000 });
    expect(warn.textContent).toContain("Backup at three");
    expect(changeScheduleRun).toHaveBeenCalledWith("s1", expect.objectContaining({ change: "move", check: true }));
    // undo the moved run
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Undo" })); });
    expect(undoScheduleRunChange).toHaveBeenCalledWith("s1", "c1");
  });

  it("offers no single-run changes for a schedule that repeats every few minutes", async () => {
    const api = { ...base, scheduleUpcoming: async () => ({ can_change: false, time_zone: "UTC", runs: [{ time: "2026-11-30T09:00:00Z", local: "2026-11-30T09:00Z", holiday: false }] }) } as unknown as CrApi;
    render(<EditSchedule api={api} s={{ ...s, kind: "every", every_minutes: 30 } as unknown as Schedule} manage runsOn="PC-1" onClose={() => {}} onCopy={() => {}} onSaved={() => {}} />);
    await screen.findByRole("table", { name: "Upcoming runs" });
    expect(screen.queryByRole("button", { name: "Skip" })).toBeNull();
    expect(screen.getByText(/single runs cannot be skipped or moved/)).toBeTruthy();
  });
});
