import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, TriggerPendingEvent } from "../api/cr";
import { csvCell, toCsv } from "../components/csv";
import { bulkProblems } from "./ListParts";
import { RunAsGrants } from "./RunAsGrants";
import { Waiting } from "./Triggers";

/** Run review, batch 1 (21 Dec 2026): the screens of the security and lost-work fixes. */
describe("run review batch 1", () => {
  afterEach(() => { cleanup(); vi.restoreAllMocks(); });

  it("keeps a cell that a spreadsheet would read as a formula as text (X3)", () => {
    expect(csvCell("=HYPERLINK(\"http://x\")")).toBe("\"'=HYPERLINK(\"\"http://x\"\")\"");
    expect(csvCell("+1")).toBe("'+1");
    expect(csvCell("@SUM(A1)")).toBe("'@SUM(A1)");
    expect(csvCell("\tx")).toBe("'\tx");
    expect(csvCell("-12.5")).toBe("-12.5");
    expect(csvCell(null)).toBe("");
    expect(toCsv([["a", "b,c"], [1, "line\nbreak"]])).toBe("a,\"b,c\"\n1,\"line\nbreak\"");
  });

  it("names the items a bulk action could not change (X4)", () => {
    expect(bulkProblems([{ id: "1", ok: true }])).toBe("");
    expect(bulkProblems([{ id: "1", name: "Pay", ok: false, error: "Schedule not found" }, { id: "2", ok: true }])).toBe(" 1 could not change: Pay (Schedule not found).");
    const many = Array.from({ length: 5 }, (_, i) => ({ id: "s" + i, ok: false }));
    expect(bulkProblems(many)).toBe(" 5 could not change: s0; s1; s2; and 2 more.");
  });

  it("lists who may run as a person, adds and removes them, and shows the schedules that rely on it (X2)", async () => {
    const grantRunAs = vi.fn(async () => ({ ok: true }));
    const revokeRunAs = vi.fn(async () => ({ ok: true }));
    const runAs = vi.fn(async () => ({ grants: [{ principal: "user:jane", granted_by: "bob", granted: "2026-12-21T10:00:00Z" }],
      used_by: [{ id: "s1", name: "Nightly pay", bot_path: "Fin/Pay.flow.json", created_by: "jane", type: "schedule" as const, allowed: true },
        { id: "t1", name: "Mail hook", bot_path: "Ops/Mail.flow.json", created_by: "carl", type: "trigger" as const, allowed: false }] }));
    const api = { runAs, grantRunAs, revokeRunAs, users: async () => [], teams: async () => [{ name: "finance" }], roles: async () => [] } as unknown as CrApi;
    vi.spyOn(window, "confirm").mockReturnValue(true);
    await act(async () => { render(<RunAsGrants api={api} username="bob" />); });
    const grants = screen.getByRole("table", { name: "Who may run as this person" });
    expect(within(grants).getByText(/jane/)).toBeTruthy();
    const uses = screen.getByRole("table", { name: "Runs as this person" });
    expect(within(uses).getByText("Nightly pay")).toBeTruthy();
    expect(within(uses).getByText("No: the owner may not")).toBeTruthy();
    await act(async () => { fireEvent.click(within(grants).getByRole("button", { name: "Remove" })); });
    expect(revokeRunAs).toHaveBeenCalledWith("bob", "user:jane");
    const box = screen.getByRole("combobox", { name: "Who" });
    fireEvent.focus(box);
    fireEvent.change(box, { target: { value: "fin" } });
    fireEvent.keyDown(box, { key: "Enter" });
    const add = screen.getByRole("button", { name: "Add" });
    await act(async () => { fireEvent.click(add); });
    expect(grantRunAs).toHaveBeenCalledWith("bob", "team:finance");
    expect(runAs).toHaveBeenCalledTimes(3);
  });

  it("shows a trigger's events that could not start, and tries one again or discards it (S15)", async () => {
    const events: TriggerPendingEvent[] = [
      { id: "e1", created: "2026-12-21T09:00:00Z", attempts: 2, next_try: "2026-12-21T09:20:00Z", last_error: "The runner is offline", status: "retry" },
      { id: "e2", created: "2026-12-21T08:00:00Z", attempts: 5, next_try: null, last_error: "carl may not start runs", status: "dead" }];
    const actOnTriggerPending = vi.fn(async () => ({ ok: true, started: true }));
    const api = { triggerPending: vi.fn(async () => events), actOnTriggerPending } as unknown as CrApi;
    vi.spyOn(window, "confirm").mockReturnValue(true);
    await act(async () => { render(<Waiting api={api} id="trg1" manage />); });
    const table = screen.getByRole("table", { name: "Events waiting to start" });
    expect(within(table).getByText("Tries again")).toBeTruthy();
    expect(within(table).getByText("Set aside")).toBeTruthy();
    expect(within(table).getByText("carl may not start runs")).toBeTruthy();
    await act(async () => { fireEvent.click(within(table).getAllByRole("button", { name: "Try now" })[1]); });
    expect(actOnTriggerPending).toHaveBeenCalledWith("trg1", "e2", "retry");
    expect(screen.getByRole("status").textContent).toBe("The agent started.");
    await act(async () => { fireEvent.click(within(table).getAllByRole("button", { name: "Discard" })[0]); });
    expect(actOnTriggerPending).toHaveBeenCalledWith("trg1", "e1", "discard");
  });

  it("shows no actions to someone who may only look", async () => {
    const api = { triggerPending: async () => [], actOnTriggerPending: vi.fn() } as unknown as CrApi;
    await act(async () => { render(<Waiting api={api} id="trg1" manage={false} />); });
    expect(screen.getByText("Nothing is waiting: every event started its agent.")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Try now" })).toBeNull();
  });
});
