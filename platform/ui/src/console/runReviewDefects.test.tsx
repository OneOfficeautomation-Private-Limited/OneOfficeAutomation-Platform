import { act, cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser, HumanTask } from "../api/cr";
import { Inbox } from "./Inbox";

/** Run review, batch 2 (21 Dec 2026): the screens of the other defects. */
describe("run review batch 2", () => {
  afterEach(() => { cleanup(); vi.restoreAllMocks(); location.hash = ""; });

  const user = { username: "jane", role: "bot_creator", permissions: ["tasks.view"] } as unknown as CrUser;

  it("shows cancelled tasks under Done with what cancelled them, and the comment given (Q16, Q17)", async () => {
    const done: HumanTask[] = [
      { id: "t1", title: "Approve invoice 7", kind: "approval", status: "completed", outcome: "approved", completed_by: "jane", completed: "2026-12-21T10:00:00Z", task_comment: "Checked with finance" },
      { id: "t2", title: "Fill in claim", kind: "form", status: "cancelled", outcome: "cancelled", completed_by: "workflow", completed: "2026-12-21T09:00:00Z", task_comment: "the workflow was cancelled: duplicate" }];
    const tasks = vi.fn(async (status: string) => status === "completed" ? done : []);
    location.hash = "#/inbox?tab=completed";
    await act(async () => { render(<Inbox api={{ tasks } as unknown as CrApi} user={user} onNotice={() => {}} />); });
    expect(tasks).toHaveBeenCalledWith("completed", false);
    const list = await screen.findByRole("table", { name: "Tasks done" });
    const cancelled = within(list).getByText("Fill in claim").closest("tr") as HTMLElement;
    expect(within(cancelled).getByText(/Cancelled/)).toBeTruthy();
    expect(within(cancelled).getByText("The workflow")).toBeTruthy();
    expect(within(cancelled).getByText(/duplicate/)).toBeTruthy();
    const approved = within(list).getByText("Approve invoice 7").closest("tr") as HTMLElement;
    expect(within(approved).getByText(/Checked with finance/)).toBeTruthy();
  });
});
