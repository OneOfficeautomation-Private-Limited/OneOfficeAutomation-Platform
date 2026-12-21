import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser, Run, Runner, RunnerPool } from "../api/cr";
import { Activity } from "./Activity";
import { Devices } from "./Devices";

/**
 * Run review X8 (R14, R24): page tests for Agent activity and Runner machines: what each permission shows, the counts
 * and pages the server gives, CSV of every matching row, and the pool dialog.
 */
const person = (permissions: string[]) => ({ id: "u1", username: "asha", display_name: "Asha", role: "x", permissions } as CrUser);
/** An api where any method not given answers an empty list. */
const fakeApi = (given: Record<string, unknown>) => new Proxy(given, { get: (t, k: string) => k in t ? t[k] : async () => [] }) as unknown as CrApi;

let saved: string[] = [];
beforeEach(() => {
  saved = [];
  (URL as unknown as { createObjectURL: (b: Blob) => string }).createObjectURL = (b: Blob) => { b.text().then((t) => saved.push(t)); return "blob:x"; };
  HTMLAnchorElement.prototype.click = () => {};
});
afterEach(() => { cleanup(); location.hash = ""; });

const run = (i: number, status = "success"): Run => ({ id: "run" + i, bot_path: "Finance/Pay " + (i % 3) + ".flow.json", status, requested_by: i % 2 ? "asha" : "ravi",
  created: "2026-12-20T08:00:00Z", started: "2026-12-20T08:00:05Z", finished: "2026-12-20T08:01:00Z", duration_ms: 55_000, device_name: "PC-1", source: "manual" } as unknown as Run);

describe("Agent activity (R14)", () => {
  const all = Array.from({ length: 120 }, (_, i) => run(i, i % 10 ? "success" : "failed"));
  const runs = vi.fn(async (p: Record<string, string>) => {
    const rows = p.filter === "history" || p.filter === "all" ? all : [];
    const off = Number(p.offset ?? 0), lim = Number(p.limit ?? 50);
    return { runs: rows.slice(off, off + lim), total: rows.length };
  });
  const summary = { running: 2, queued: 1, failed: 12, succeeded: 108, ended: 120, completed: 120, waiting_person: 0, suspended: 3, schedules_on: 4,
    next: { id: "s1", name: "Night", bot_path: "Ops/Night.flow.json", next_run: "2026-12-22T01:00:00Z" } };

  it("shows the figures from one summary call, pages completed runs by the server's total, and exports every matching run", async () => {
    location.hash = "#/activity?tab=completed";
    const runSummary = vi.fn(async () => summary);
    const notice = vi.fn();
    render(<Activity api={fakeApi({ runs, runSummary })} user={person(["runs.view", "runs.start", "schedules.view"])} onNotice={notice} />);
    const sums = await screen.findByRole("group", { name: "Summary" });
    expect(runSummary).toHaveBeenCalledTimes(1);
    expect(within(sums).getByText("Failed in the last 24 hours").previousSibling?.textContent).toBe("12");
    expect(within(sums).getByText(/Ended in the last 24 hours · 90% completed/)).toBeTruthy();
    expect(within(screen.getByRole("tab", { name: /Suspended/ })).getByText("3")).toBeTruthy();
    expect(within(screen.getByRole("tab", { name: /Scheduled/ })).getByText("4")).toBeTruthy();
    const pager = await screen.findByRole("group", { name: "Pages" });
    await waitFor(() => expect(pager.textContent).toContain("of 120"));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Export CSV" })); });
    await waitFor(() => expect(notice).toHaveBeenCalledWith("Exported 120 runs."));
    await waitFor(() => expect(saved[0]?.split("\n")).toHaveLength(121));
    expect(saved[0].split("\n")[0]).toMatch(/^Run id,Status,Agent/);
  });

  it("offers Run again only with permission to start runs, and Scheduled only with permission to see schedules", async () => {
    location.hash = "#/activity?tab=completed";
    render(<Activity api={fakeApi({ runs, runSummary: async () => summary })} user={person(["runs.view"])} onNotice={() => {}} />);
    const table = await screen.findByRole("table", { name: "Completed runs" });
    await waitFor(() => expect(within(table).getAllByRole("row").length).toBeGreaterThan(1));
    expect(screen.queryByRole("tab", { name: /Scheduled/ })).toBeNull();
    fireEvent.click(within(table).getByLabelText("Select all"));
    const bar = screen.getByRole("toolbar", { name: "Runs actions" });
    expect(within(bar).queryByRole("button", { name: "Run again" })).toBeNull();
    expect(within(bar).getByRole("button", { name: "Clear selection" })).toBeTruthy();
  });

  it("asks the old way when the server has no summary call", async () => {
    render(<Activity api={fakeApi({ runs, runSummary: async () => { throw new Error("404"); } })} user={person(["runs.view"])} onNotice={() => {}} />);
    await screen.findByRole("group", { name: "Summary" });
    expect(runs.mock.calls.some(([p]) => p.limit === "1" && p.status === "failed")).toBe(true);
  });
});

describe("Runner machines (R24)", () => {
  const runners = [
    { id: "d1", name: "Alpha", status: "online", enabled: true },
    { id: "d2", name: "Bravo", status: "offline", enabled: true },
    { id: "d3", name: "Charlie", status: "disabled", enabled: false },
  ] as Runner[];
  const pools = [{ id: "p1", name: "Finance pool", devices: ["d1", "d2"], owners: ["asha"], consumers: ["bot_runner"] }] as RunnerPool[];
  const api = (extra: Record<string, unknown> = {}) => fakeApi({ devicesPage: async () => ({ devices: runners, total: 3, counts: { online: 1, offline: 1, disabled: 1 }, all: 3 }),
    pools: async () => pools, devices: async () => runners, device: async () => runners[0], ...extra });

  it("shows only the view to people who may not manage runners or pools", async () => {
    render(<Devices api={api()} user={person(["devices.view"])} onNotice={() => {}} />);
    const table = await screen.findByRole("table", { name: "Runners list" });
    await within(table).findByText("Alpha");
    expect(screen.getByText(/3 runners · 1 of 3 available \(1 offline, 1 disabled\)/)).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Create runner" })).toBeNull();
    fireEvent.click(within(table).getByLabelText("Select Alpha"));
    const bar = screen.getByRole("toolbar", { name: "Runner actions" });
    for (const b of ["Update settings", "Disable", "Delete", "Make a pool"]) expect(within(bar).queryByRole("button", { name: b })).toBeNull();
    fireEvent.click(screen.getByRole("tab", { name: /Runner pools/ }));
    expect(screen.queryByRole("button", { name: "New runner pool" })).toBeNull();
  });

  it("lists pools with their runners counted and saves a pool with runners found by name", async () => {
    const savePool = vi.fn(async () => ({ id: "p2" }));
    const many = Array.from({ length: 12 }, (_, i) => ({ id: "m" + i, name: "Runner " + String(i).padStart(2, "0"), status: "online", enabled: true })) as Runner[];
    render(<Devices api={api({ savePool, devices: async () => many, users: async () => [{ username: "asha" }], roles: async () => [{ name: "bot_runner" }], teams: async () => [] })}
      user={person(["devices.view", "devices.manage", "pools.manage"])} onNotice={() => {}} />);
    fireEvent.click(await screen.findByRole("tab", { name: /Runner pools/ }));
    fireEvent.click(await screen.findByRole("button", { name: "New runner pool" }));
    const dialog = await screen.findByRole("dialog", { name: "New runner pool" });
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Night pool" } });
    const find = await within(dialog).findByLabelText("Find runners");
    fireEvent.change(find, { target: { value: "runner 1" } });
    const group = within(dialog).getByRole("group", { name: "Runners in the pool" });
    expect(within(group).getAllByRole("checkbox")).toHaveLength(2);   // Runner 10 and Runner 11
    fireEvent.click(within(group).getByLabelText(/Runner 10/));
    expect(within(dialog).getByText("1 of 12 runners in the pool")).toBeTruthy();
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Save" })); });
    expect(savePool).toHaveBeenCalledWith(null, expect.objectContaining({ name: "Night pool", devices: ["m10"], consumers: [] }));
  });
});
