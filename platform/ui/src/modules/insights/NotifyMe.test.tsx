import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi } from "../../api/cr";
import { NotifyMeDialog } from "./NotifyMe";

/** Notify me (29 Nov 2026): a person's own notices about an agent's runs. */
describe("Notify me", () => {
  afterEach(cleanup);

  it("asks to be told when the agent's runs end either way, and removes a notice asked before", async () => {
    const notices = [{ id: "n1", name: "Pay fails", kind: "run_failed" as const, scope: "Finance/Pay.flow.json" },
      { id: "n2", name: "Backup fails", kind: "run_failed" as const, scope: "Ops/Backup.flow.json" }];
    const api = {
      myNotices: vi.fn(async () => notices),
      notifyMe: vi.fn(async () => ({ ids: ["n3"], notices })),
      removeNotice: vi.fn(async () => undefined),
    } as unknown as CrApi;
    const onNotice = vi.fn(), onClose = vi.fn();
    render(<NotifyMeDialog api={api} path="Finance/Pay.flow.json" onClose={onClose} onNotice={onNotice} />);
    expect(screen.getByRole("dialog", { name: "Notify me: Pay" })).toBeTruthy();
    const list = await screen.findByLabelText("Your notices for this agent");   // only this agent's notices
    expect(list.textContent).toContain("When a run fails");
    expect(list.querySelectorAll("li")).toHaveLength(1);
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Remove" })); });
    expect(api.removeNotice).toHaveBeenCalledWith("n1");
    fireEvent.change(screen.getByLabelText("Tell me when"), { target: { value: "either" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Notify me" })); });
    expect(api.notifyMe).toHaveBeenCalledWith({ agent: "Finance/Pay.flow.json", on: "either" });
    await waitFor(() => expect(onNotice).toHaveBeenCalledWith("You will be told in your task inbox when Pay ends."));
    expect(onClose).toHaveBeenCalled();
  });

  it("asks to be told when a run takes or waits too long, with minutes (monitor review AL11)", async () => {
    const api = {
      myNotices: vi.fn(async () => [{ id: "n9", name: "Pay runs longer than 2 hours", kind: "run_long" as const, scope: "Finance/Pay.flow.json", window_minutes: 120 }]),
      notifyMe: vi.fn(async () => ({ ids: ["n3"], notices: [] })),
    } as unknown as CrApi;
    const onNotice = vi.fn();
    render(<NotifyMeDialog api={api} path="Finance/Pay.flow.json" onClose={vi.fn()} onNotice={onNotice} />);
    expect((await screen.findByLabelText("Your notices for this agent")).textContent).toContain("When a run takes longer than 2 hours");
    expect(screen.queryByLabelText("Minutes")).toBeNull();
    fireEvent.change(screen.getByLabelText("Tell me when"), { target: { value: "waiting" } });
    fireEvent.change(screen.getByLabelText("Minutes"), { target: { value: "0" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Notify me" })); });
    expect(screen.getByRole("alert").textContent).toContain("whole number from 1 to 10080");
    expect(api.notifyMe).not.toHaveBeenCalled();
    fireEvent.change(screen.getByLabelText("Minutes"), { target: { value: "30" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Notify me" })); });
    expect(api.notifyMe).toHaveBeenCalledWith({ agent: "Finance/Pay.flow.json", on: "waiting", window_minutes: 30 });
    await waitFor(() => expect(onNotice).toHaveBeenCalledWith("You will be told in your task inbox when Pay waits to start longer than 30 minutes."));
  });

  it("says the notice comes in the bell when the bell's list is on (N4)", async () => {
    const api = {
      myNotices: vi.fn(async () => []),
      notifyMe: vi.fn(async () => ({ ids: ["n3"], notices: [] })),
      notificationCount: vi.fn(async () => ({ enabled: true, unread: 0 })),
    } as unknown as CrApi;
    const onNotice = vi.fn();
    render(<NotifyMeDialog api={api} path="Finance/Pay.flow.json" onClose={vi.fn()} onNotice={onNotice} />);
    expect(await screen.findByText(/A notice comes in the bell \(and by e-mail/)).toBeTruthy();
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Notify me" })); });
    await waitFor(() => expect(onNotice).toHaveBeenCalledWith("You will be told in the bell when Pay fails."));
  });
});
