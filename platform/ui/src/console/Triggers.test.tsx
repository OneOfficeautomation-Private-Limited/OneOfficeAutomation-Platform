import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser, Trigger, TriggerFiring } from "../api/cr";
import { Triggers } from "./Triggers";

/** Phase 3.9: a trigger's History tab, opened from the dialog or from the list's Times fired and Last problem. */
describe("trigger history", () => {
  afterEach(() => { cleanup(); location.hash = ""; });

  const user = { id: "u1", username: "vera", display_name: "Vera", role: "viewer", permissions: ["triggers.view", "runs.view"] } as CrUser;
  const triggers: Trigger[] = [
    { id: "t1", name: "New invoices", kind: "file", bot_path: "Finance/Invoice intake.flow.json", device_id: "d1", enabled: true, evaluated_on: "runner",
      fire_count: 61, last_fired: "2026-12-05T08:00:00Z", last_error: "The agent has no live version", folder: "C:\\in", pattern: "*.pdf" },
  ];
  /** 61 firings, newest first: every fifth one could not start. */
  const all: TriggerFiring[] = Array.from({ length: 61 }, (_, i) => i % 5 === 0
    ? { id: "f" + i, fired: new Date(Date.UTC(2026, 11, 5, 8, 0) - i * 60_000).toISOString(), outcome: "failed", source: "file:t1", detail: "The agent has no live version" }
    : { id: "f" + i, fired: new Date(Date.UTC(2026, 11, 5, 8, 0) - i * 60_000).toISOString(), outcome: "started", run_id: "run_" + i, source: "file:t1",
      run_status: i === 1 ? "success" : "running", run_finished: i === 1 ? "2026-12-05T07:59:30Z" : null, duration_ms: i === 1 ? 75_000 : null });
  const fake = () => {
    const triggerHistory = vi.fn(async (_id: string, p: Record<string, string>) => {
      const rows = p.outcome ? all.filter((f) => f.outcome === p.outcome) : all;
      const off = Number(p.offset ?? 0), lim = Number(p.limit ?? 50);
      return { firings: rows.slice(off, off + lim), total: rows.length, started: all.filter((f) => f.outcome === "started").length, failed: all.filter((f) => f.outcome === "failed").length, days: 90 };
    });
    return { api: { triggers: async () => triggers, triggersPage: async () => ({ triggers }), devices: async () => [{ id: "d1", name: "PC-1", status: "online" }], pools: async () => [], triggerHistory } as unknown as CrApi, triggerHistory };
  };

  it("opens History from Times fired: firings newest first with their runs, a summary, an outcome filter and pages of 50", async () => {
    const { api, triggerHistory } = fake();
    render(<Triggers api={api} user={user} onNotice={() => {}} />);
    fireEvent.click(await screen.findByRole("button", { name: "History of New invoices: fired 61 times" }));
    const dialog = await screen.findByRole("dialog", { name: /Trigger New invoices/ });
    expect(within(dialog).getByRole("tab", { name: "History" }).getAttribute("aria-selected")).toBe("true");
    const table = await within(dialog).findByRole("table", { name: "Trigger history" });
    expect(within(dialog).getByText("Started 48 · Failed 13 in the last 90 days")).toBeTruthy();
    expect(triggerHistory).toHaveBeenLastCalledWith("t1", { limit: "50", offset: "0" });
    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows).toHaveLength(50);
    expect(within(rows[0]).getByText("Failed")).toBeTruthy();
    expect(within(rows[0]).getByText("The agent has no live version")).toBeTruthy();
    expect(within(rows[1]).getByRole("link", { name: "run_1" }).getAttribute("href")).toBe("#/activity?run=run_1");   // the run, in Agent activity
    expect(within(rows[1]).getByText("Completed")).toBeTruthy();
    expect(within(rows[1]).getByText("1 min 15 s")).toBeTruthy();
    expect(within(rows[2]).getByText("Running")).toBeTruthy();

    // the pager: 1–50 of 61, then the last 11
    const pager = within(dialog).getByRole("group", { name: "Pages" });
    expect(pager.textContent).toContain("1–50 of 61");
    expect((within(pager).getByRole("button", { name: "Previous page" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(within(pager).getByRole("button", { name: "Next page" }));
    await waitFor(() => expect(within(dialog).getByRole("group", { name: "Pages" }).textContent).toContain("51–61 of 61"));
    expect(triggerHistory).toHaveBeenLastCalledWith("t1", { limit: "50", offset: "50" });
    expect(within(within(dialog).getByRole("table", { name: "Trigger history" })).getAllByRole("row")).toHaveLength(12);
    expect((within(dialog).getByRole("button", { name: "Next page" }) as HTMLButtonElement).disabled).toBe(true);

    // the outcome filter starts again at the first page
    fireEvent.change(within(dialog).getByLabelText("Outcome"), { target: { value: "failed" } });
    await waitFor(() => expect(triggerHistory).toHaveBeenLastCalledWith("t1", { limit: "50", offset: "0", outcome: "failed" }));
    await waitFor(() => expect(within(dialog).getByRole("group", { name: "Pages" }).textContent).toContain("1–13 of 13"));

    // Details has today's content; Save changes is only there (a viewer sees no buttons at all)
    fireEvent.click(within(dialog).getByRole("tab", { name: "Details" }));
    expect(within(dialog).getByText("Listens on")).toBeTruthy();
    expect(within(dialog).queryByRole("table", { name: "Trigger history" })).toBeNull();
  });

  it("opens History from Last problem; Open and a row click show Details first", async () => {
    const { api } = fake();
    render(<Triggers api={api} user={{ ...user, permissions: [...user.permissions, "triggers.manage"] }} onNotice={() => {}} />);
    const list = await screen.findByRole("table", { name: "Triggers list" });
    fireEvent.click(within(list).getByRole("button", { name: "The agent has no live version" }));
    let dialog = await screen.findByRole("dialog", { name: /Trigger New invoices/ });
    expect(await within(dialog).findByRole("table", { name: "Trigger history" })).toBeTruthy();
    expect(within(dialog).queryByRole("button", { name: "Save changes" })).toBeNull();   // nothing to save on History
    fireEvent.click(within(dialog).getByRole("tab", { name: "Details" }));
    expect(within(dialog).getByRole("button", { name: "Save changes" })).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: "Close" }));

    fireEvent.click(within(list).getByText("New invoices"));
    dialog = await screen.findByRole("dialog", { name: /Trigger New invoices/ });
    expect(within(dialog).getByRole("tab", { name: "Details" }).getAttribute("aria-selected")).toBe("true");
    expect(within(dialog).getByText("Listens on")).toBeTruthy();
  });
});
