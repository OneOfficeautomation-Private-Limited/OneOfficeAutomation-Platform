import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser, Schedule, Trigger } from "../api/cr";
import { Schedules } from "./Schedules";
import { Triggers } from "./Triggers";

/** Run review X5b (22 Dec 2026): the Schedules and Triggers lists searched, filtered, sorted and paged by the server. */
const admin = (permissions: string[]) => ({ id: "u1", username: "admin", display_name: "Admin", role: "admin", permissions } as CrUser);
afterEach(() => { cleanup(); location.hash = ""; });

const sched = (i: number) => ({ id: "s" + i, name: "Schedule " + String(i).padStart(3, "0"), bot_path: "Ops/Work.flow.json", enabled: i % 2 === 0, kind: "daily", at_time: "08:30",
  days: "MON", time_zone: "UTC", device_id: "d1", run_as: "admin", created_by: "admin", next_run: "2026-12-23T08:30:00Z" } as unknown as Schedule);

describe("server lists", () => {
  it("asks the server for each page, filter and sort of schedules and shows its counts", async () => {
    const calls: Record<string, string>[] = [];
    const api = {
      schedulesPage: async (p: Record<string, string>) => {
        calls.push(p);
        const off = +(p.offset ?? 0), lim = +(p.limit ?? 50);
        const all = Array.from({ length: 120 }, (_, i) => sched(i + 1)).filter((s) => !p.state || (p.state === "on") === s.enabled);
        return { schedules: all.slice(off, off + lim), total: all.length, all: 120, enabled: 60, facets: { agents: ["Ops/Work.flow.json", "Ops/Pay.flow.json"], places: ["runner:d1"], owners: ["admin"] } };
      },
      schedules: async () => [sched(1)], devices: async () => [{ id: "d1", name: "Alpha", status: "online" }], pools: async () => [], calendars: async () => [],
    } as unknown as CrApi;
    render(<Schedules api={api} user={admin(["schedules.view", "schedules.manage", "devices.view"])} onNotice={() => {}} />);
    const table = await screen.findByRole("table", { name: "Schedules list" });
    await waitFor(() => expect(within(table).getByText("Schedule 001")).toBeTruthy());
    expect(screen.getByText(/120 schedules · 60 enabled/)).toBeTruthy();
    expect(calls[0]).toMatchObject({ offset: "0", limit: "50" });
    fireEvent.click(within(table).getByRole("button", { name: "Schedule" }));
    await waitFor(() => expect(calls.at(-1)?.sort).toBe("name"));
    fireEvent.click(within(table).getByRole("button", { name: "Schedule" }));
    await waitFor(() => expect(calls.at(-1)?.sort).toBe("-name"));
    location.hash = "#/schedules?state=on";
    window.dispatchEvent(new HashChangeEvent("hashchange"));
    await waitFor(() => expect(calls.some((c) => c.state === "on")).toBe(true));
  });

  it("asks the server for triggers by health and event and pages them", async () => {
    const trig = (i: number) => ({ id: "t" + i, name: "Hook " + i, kind: i % 2 ? "webhook" : "file", bot_path: "Ops/Work.flow.json", enabled: true, status: "active",
      evaluated_on: "server", config: {}, fire_count: i } as unknown as Trigger);
    const calls: Record<string, string>[] = [];
    const api = {
      triggersPage: async (p: Record<string, string>) => {
        calls.push(p);
        const all = Array.from({ length: 70 }, (_, i) => trig(i + 1)).filter((t) => !p.kind || p.kind === t.kind);
        const off = +(p.offset ?? 0), lim = +(p.limit ?? 50);
        return { triggers: all.slice(off, off + lim), total: all.length, all: 70, listening: 69, errors: 1, kinds: ["file", "webhook"] };
      },
      triggers: async () => [], devices: async () => [], pools: async () => [],
    } as unknown as CrApi;
    render(<Triggers api={api} user={admin(["triggers.view"])} onNotice={() => {}} />);
    const table = await screen.findByRole("table", { name: "Triggers list" });
    await waitFor(() => expect(within(table).getByText("Hook 1")).toBeTruthy());
    expect(screen.getByText(/70 triggers · 69 listening · 1 with an error/)).toBeTruthy();
    fireEvent.click(within(table).getByRole("button", { name: "Times fired" }));
    await waitFor(() => expect(calls.at(-1)?.sort).toBe("count"));
    fireEvent.click(screen.getByRole("button", { name: /Next page|Next/ }));
    await waitFor(() => expect(calls.at(-1)?.offset).toBe("50"));
  });
});

describe("disabling a person who owns things (A7, M7)", () => {
  it("lists what stops working and goes ahead only when confirmed", async () => {
    const { mayDisable } = await import("./Users");
    const api = { userOwns: async (id: string) => ({ owns: id === "u2" ? ["schedule Nightly", "app Expenses"] : [] }) } as unknown as CrApi;
    const ask = vi.spyOn(window, "confirm").mockReturnValueOnce(false).mockReturnValueOnce(true);
    const people = [{ id: "u2", username: "ravi" }, { id: "u3", username: "mei" }] as never;
    expect(await mayDisable(api, people)).toBe(false);
    expect(ask.mock.calls[0][0]).toContain("ravi: schedule Nightly, app Expenses");
    expect(ask.mock.calls[0][0]).not.toContain("mei");
    expect(await mayDisable(api, people)).toBe(true);
    expect(await mayDisable(api, [{ id: "u3", username: "mei" }] as never)).toBe(true);
    expect(ask).toHaveBeenCalledTimes(2);
    ask.mockRestore();
  });
});
