import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser, Trigger } from "../api/cr";
import { howStarted } from "./Activity";
import { RunFailures } from "./RunFailures";
import { Triggers } from "./Triggers";
import { datesFromFile } from "./Schedules";

/** Run review, batch 3 (21 Dec 2026): failures by error (R10), calendar files (S10), trigger limits and secret (S19-S22). */
it("says how a run started in words, without ids", () => {
  expect(["workflow:wf_1", "app:app_1", "schedule:s1", ""].map(howStarted)).toEqual(["Workflow", "App", "Schedule", ""]);
});

describe("run review batch 3", () => {
  afterEach(() => { cleanup(); vi.restoreAllMocks(); location.hash = ""; });

  it("groups failed runs by error and runs a group again after asking (R10)", async () => {
    vi.spyOn(window, "confirm").mockReturnValue(true);
    const rerun = vi.fn(async (id: string) => { if (id === "r3") throw new Error("The agent has no live version"); return { run_id: id + "b" }; });
    const runFailures = vi.fn(async () => ({ read: 3, more: false, groups: [
      { key: "EXCEL.NOT_FOUND", code: "EXCEL.NOT_FOUND", message: "No such file", runs: 3, agents: ["Finance/Invoice intake.flow.json"], last: "2026-12-21T10:00:00Z", run_ids: ["r1", "r2", "r3"] }] }));
    const onShow = vi.fn(), onNotice = vi.fn();
    await act(async () => { render(<RunFailures api={{ runFailures, rerun } as unknown as CrApi} params={{ filter: "completed", status: "failed" }} canStart onShow={onShow} onClose={() => {}} onNotice={onNotice} />); });
    const table = await screen.findByRole("table", { name: "Failures by error" });
    expect(within(table).getByText("EXCEL.NOT_FOUND")).toBeTruthy();
    expect(within(table).getByText("Invoice intake")).toBeTruthy();
    fireEvent.click(within(table).getByRole("button", { name: "Show" }));
    expect(onShow).toHaveBeenCalledWith("EXCEL.NOT_FOUND");
    await act(async () => { fireEvent.click(within(table).getByRole("button", { name: "Run again" })); });
    expect(window.confirm).toHaveBeenCalledWith(expect.stringContaining("Run again the 3 failed runs with EXCEL.NOT_FOUND"));
    expect(rerun).toHaveBeenCalledTimes(3);
    expect(onNotice).toHaveBeenCalledWith(expect.stringMatching(/^Started again 2 runs\..*The agent has no live version/));
  });

  it("reads dates from calendar and CSV files (S10)", () => {
    expect(datesFromFile("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART;VALUE=DATE:20270101\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nDTSTART:20270315T000000Z\r\nEND:VEVENT\r\nEND:VCALENDAR"))
      .toEqual(["2027-01-01", "2027-03-15"]);
    expect(datesFromFile("date,name\n2027-05-01,Closed\n2027-01-02,Closed\n2027-05-01,again")).toEqual(["2027-01-02", "2027-05-01"]);
    expect(datesFromFile("no dates here")).toEqual([]);
  });

  it("changes a trigger's limits and target, and replaces a webhook secret keeping the old one for a while (S19, S21, S22)", async () => {
    vi.spyOn(window, "confirm").mockReturnValue(true);
    const hook: Trigger = { id: "t2", name: "Orders hook", kind: "webhook", bot_path: "Sales/Orders.flow.json", device_id: "d1", enabled: true, evaluated_on: "server",
      max_running: 2, dedupe_minutes: null, held: 1 };
    const updateTrigger = vi.fn(async () => {});
    const replaceTriggerSecret = vi.fn(async () => ({ secret: "whsec-new", url: "/api/hooks/t2", old_until: "2026-12-22T10:00:00Z" }));
    const api = { triggers: async () => [hook], triggersPage: async () => ({ triggers: [hook] }), devices: async () => [{ id: "d1", name: "PC-1", status: "online" }], pools: async () => [{ id: "p1", name: "Sales pool" }],
      updateTrigger, replaceTriggerSecret } as unknown as CrApi;
    const user = { username: "asha", role: "admin", permissions: ["triggers.view", "triggers.manage"] } as unknown as CrUser;
    location.hash = "#/triggers?open=t2";
    await act(async () => { render(<Triggers api={api} user={user} onNotice={() => {}} />); });
    const d = await screen.findByRole("dialog", { name: /Trigger Orders hook/ });
    expect((within(d).getByLabelText("Runs at once (empty: no limit)") as HTMLInputElement).value).toBe("2");
    await waitFor(() => expect(within(within(d).getByLabelText("Pool when the runner is off or disabled")).getByRole("option", { name: "Sales pool" })).toBeTruthy());
    fireEvent.change(within(d).getByLabelText("Pool when the runner is off or disabled"), { target: { value: "p1" } });
    fireEvent.change(within(d).getByLabelText("Ignore the same event for (minutes)"), { target: { value: "30" } });
    fireEvent.change(within(d).getByLabelText("Same event means the same"), { target: { value: "payload.order" } });
    fireEvent.change(within(d).getByLabelText("Starts runs from"), { target: { value: "08:00" } });
    fireEvent.change(within(d).getByLabelText("Until"), { target: { value: "18:00" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Replace secret" })); });
    expect(replaceTriggerSecret).toHaveBeenCalledWith("t2", 24);
    expect(within(d).getByText("whsec-new")).toBeTruthy();
    expect(within(d).getByText(/the old secret works until/)).toBeTruthy();
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save changes" })); });
    expect(updateTrigger).toHaveBeenCalledWith("t2", expect.objectContaining({ max_running: 2, dedupe_minutes: 30, dedupe_field: "payload.order", active_from: "08:00", active_to: "18:00",
      device_id: "d1", pool_id: "p1" }));
  });
});
