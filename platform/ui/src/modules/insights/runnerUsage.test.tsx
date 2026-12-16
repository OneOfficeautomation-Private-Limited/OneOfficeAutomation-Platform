import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser } from "../../api/cr";
import { Capacity } from "./Capacity";

/** Operations > Runners (29 Nov 2026, step 8): CPU and memory over the period, a busy trend, a pool filter and the CSV export. */
describe("runner usage on the Runners tab", () => {
  afterEach(() => { cleanup(); localStorage.clear(); });

  it("shows each runner's CPU and memory and trend, filters by pool and exports the table", async () => {
    const data = { from: "2026-11-22T00:00:00Z", to: "2026-11-29T00:00:00Z", enabled_runners: 1, busy_ms: 3_600_000, use: 12, full_time_people: 0.1, avg_wait_ms: null, p95_wait_ms: null,
      waiting_now: 0, heat: { time_zone: "UTC", use: Array.from({ length: 7 }, () => Array(24).fill(null)) }, by_day: [], top_errors: [],
      runners: [{ device_id: "d1", name: "PC-1", busy_ms: 3_600_000, runs: 4, use: 12, avg_wait_ms: null, success: 4, failed: 0, stopped: 0, last_run: null, top_error: null,
        cpu_avg: 44, cpu_peak: 93, mem_avg: 57, mem_peak: 72, trend: Array.from({ length: 20 }, (_, i) => (i % 5) * 20) }] };
    const capacity = vi.fn(async () => data);
    const operationsCsv = vi.fn(async () => "runner,status\nPC-1,online\n");
    const api = { capacity, operationsCsv,
      devices: async () => [{ id: "d1", name: "PC-1", nickname: "", status: "online" }],
      pools: async () => [{ id: "pool1", name: "Finance", devices: ["d1"] }] } as unknown as CrApi;
    const user = { username: "admin", role: "admin", permissions: ["analytics.view", "devices.view"] } as unknown as CrUser;
    URL.createObjectURL = vi.fn(() => "blob:x");
    render(<Capacity api={api} user={user} />);
    const table = await screen.findByRole("table", { name: "Each runner" });
    await waitFor(() => expect(table.textContent).toContain("44% / 93%"));
    expect(table.textContent).toContain("57% / 72%");
    expect(screen.getByRole("img", { name: /How busy PC-1 was across the period, highest 80%/ })).toBeTruthy();
    // the pool filter asks for that pool's runners only
    const pool = await screen.findByLabelText("Pool");
    fireEvent.change(pool, { target: { value: "pool1" } });
    await waitFor(() => expect(capacity).toHaveBeenLastCalledWith(expect.objectContaining({ pool: "pool1" })));
    // the export saves the table for the same period and pool
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Export CSV" })); });
    expect(operationsCsv).toHaveBeenCalledWith("runners", expect.objectContaining({ pool: "pool1" }));
  });
});
