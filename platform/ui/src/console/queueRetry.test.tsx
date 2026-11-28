import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, WorkQueue } from "../api/cr";
import { QueueForm } from "./Queues";

/** Work queues (29 Nov 2026): a retry policy and a dead-letter queue in the queue's settings. */
describe("queue retry policy", () => {
  afterEach(cleanup);

  it("saves the wait, its doubling, the longest wait and the dead-letter queue", async () => {
    const saveQueue = vi.fn(async () => ({ id: "q1" }));
    const api = { liveAgents: async () => [], itemModels: async () => [], saveQueue } as unknown as CrApi;
    const q1: WorkQueue = { id: "q1", name: "Invoices", max_attempts: 3, processing: false, counts: {} };
    const q2: WorkQueue = { id: "q2", name: "Invoices to fix", max_attempts: 1, processing: false, counts: {} };
    render(<QueueForm api={api} queue={q1} pools={[]} queues={[q1, q2]} onClose={() => {}} onSaved={() => {}} />);
    const dead = screen.getByLabelText("Move items that fail for good to") as HTMLSelectElement;
    expect([...dead.options].map((o) => o.textContent)).toEqual(["Keep them here", "Invoices to fix"]);   // not the queue itself
    fireEvent.change(screen.getByLabelText("Wait before trying again (seconds)"), { target: { value: "60" } });
    fireEvent.change(screen.getByLabelText("Longest wait (seconds)"), { target: { value: "600" } });
    fireEvent.click(screen.getByRole("switch", { name: "Double the wait each time" }));
    fireEvent.change(dead, { target: { value: "q2" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save changes" })); });
    expect(saveQueue).toHaveBeenCalledWith("q1", expect.objectContaining({ retry_delay_seconds: 60, retry_doubling: true, retry_max_delay_seconds: 600, dead_letter_queue: "q2" }));
  });
});
