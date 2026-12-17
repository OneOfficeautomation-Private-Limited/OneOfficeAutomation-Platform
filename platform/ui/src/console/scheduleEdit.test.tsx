import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, Schedule } from "../api/cr";
import { EditSchedule } from "./Schedules";

/** Schedules (29 Nov 2026): the timing changed in place, overlaps with other schedules, and the history. */
describe("changing a schedule", () => {
  afterEach(cleanup);

  it("changes when it runs, warns of an overlap and lists what it did", async () => {
    const s = { id: "s1", name: "Pay at nine", bot_path: "Finance/Pay.flow.json", device_id: "d1", kind: "daily", at_time: "09:00", time_zone: "UTC",
      enabled: true, next_run: "2026-11-30T09:00:00Z" } as unknown as Schedule;
    const updateSchedule = vi.fn(async () => undefined);
    const api = {
      calendars: async () => [],
      previewSchedule: async () => ({ kind: "daily", time_zone: "UTC", next_runs: [{ time: "2026-11-30T15:00:00Z", local: "2026-11-30T15:00Z", holiday: false }] }),
      scheduleConflicts: vi.fn(async () => ({ minutes: 10, conflicts: [{ schedule_id: "s2", schedule: "Backup at three", at: "2026-11-30T15:00:00Z", theirs_at: "2026-11-30T15:05:00Z" }] })),
      scheduleHistory: async () => [{ at: "2026-11-29T09:00:00Z", what: "run", run_id: "r1", status: "success" }, { at: "2026-11-28T09:00:00Z", what: "skipped: holiday" }],
      updateSchedule,
      scheduleUpcoming: async () => ({ can_change: true, time_zone: "UTC", runs: [] }),
    } as unknown as CrApi;
    render(<EditSchedule api={api} s={s} manage runsOn="PC-1" onClose={() => {}} onCopy={() => {}} onSaved={() => {}} />);
    const history = await screen.findByRole("table", { name: "Schedule history" });
    expect(history.textContent).toContain("skipped: holiday");
    expect(history.textContent).toContain("success");
    fireEvent.click(screen.getByRole("switch", { name: "Change when it runs" }));
    fireEvent.change(screen.getByLabelText("Time (HH:MM)"), { target: { value: "15:00" } });
    const warn = await screen.findByLabelText("Overlapping schedules", {}, { timeout: 3000 });
    expect(warn.textContent).toContain("Backup at three");
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save changes" })); });
    expect(updateSchedule).toHaveBeenCalledWith("s1", expect.objectContaining({ kind: "daily", at_time: "15:00", time_zone: "UTC" }));
  });
});
