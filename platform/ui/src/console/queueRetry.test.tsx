import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser, ItemModel, WorkItem, WorkQueue } from "../api/cr";
import { ChangeItemsDialog, QueueForm, Queues } from "./Queues";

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

/** Phase 3.11: Change… in the selection toolbar sets the priority and data fields of the ticked items. */
describe("bulk change of work items", () => {
  afterEach(() => { cleanup(); history.replaceState(null, "", "#/"); });
  const model: ItemModel["fields"] = [{ name: "invoice_no", type: "text", required: true }, { name: "amount", type: "number" }, { name: "paid", type: "boolean" }, { name: "due", type: "date" }];
  const item = (id: string, status: string): WorkItem => ({ id, reference: id.toUpperCase(), status, attempts: 0, priority: 0, data: "{}" });

  function queuePage(permissions: string[], fields?: ItemModel["fields"]) {
    const changeItems = vi.fn(async () => ({ changed: 2, skipped: 1 }));
    const queue = { id: "q1", name: "Invoices", max_attempts: 2, processing: false, counts: { new: 2, in_progress: 1 }, members: [], model: fields ? { id: "m1", name: "Invoice", fields } : null };
    const api = { queues: async () => [queue], pools: async () => [], queue: async () => queue, changeItems,
      queueItems: async () => ({ items: [item("i1", "new"), item("i2", "failed"), item("i3", "in_progress")], total: 3 }) } as unknown as CrApi;
    const user = { id: "u1", username: "ann", display_name: "Ann", role: "operator", permissions } as CrUser;
    const onNotice = vi.fn();
    history.replaceState(null, "", "#/queues?queue=q1");
    render(<Queues api={api} user={user} onNotice={onNotice} />);
    return { changeItems, onNotice };
  }

  async function tickAll() {
    const view = await screen.findByRole("dialog", { name: "Work queue Invoices" });
    const items = await within(view).findByRole("table", { name: "Work items" });
    await within(items).findByText("I1");
    fireEvent.click(within(items).getByLabelText("Select all items"));
    return view;
  }

  it("says how many items change and how many in progress are skipped, then sends the priority and free fields", async () => {
    const { changeItems, onNotice } = queuePage(["queues.view", "queues.work"]);
    const view = await tickAll();
    fireEvent.click(within(within(view).getByRole("toolbar", { name: "Item actions" })).getByRole("button", { name: "Change…" }));
    const d = await screen.findByRole("dialog", { name: "Change items" });
    expect(within(d).getByText("Changes 2 items. 1 in progress is skipped.")).toBeTruthy();
    const save = within(d).getByRole("button", { name: "Change items" }) as HTMLButtonElement;
    expect(save.disabled).toBe(true);   // nothing to change yet
    fireEvent.change(within(d).getByLabelText("Priority"), { target: { value: "1.5" } });
    expect(within(d).getByRole("alert").textContent).toBe("The priority is a whole number.");
    expect(save.disabled).toBe(true);
    fireEvent.change(within(d).getByLabelText("Priority"), { target: { value: "7" } });
    fireEvent.change(within(d).getByLabelText("Field 1 name"), { target: { value: "vendor" } });
    fireEvent.change(within(d).getByLabelText("Field 1 value"), { target: { value: "Acme" } });
    fireEvent.click(within(d).getByRole("button", { name: "Add field" }));
    fireEvent.change(within(d).getByLabelText("Field 2 name"), { target: { value: "zip" } });
    fireEvent.change(within(d).getByLabelText("Field 2 value"), { target: { value: "01234" } });   // a leading zero stays text
    fireEvent.click(within(d).getByRole("button", { name: "Add field" }));
    fireEvent.change(within(d).getByLabelText("Field 3 name"), { target: { value: "total" } });
    fireEvent.change(within(d).getByLabelText("Field 3 value"), { target: { value: "120.5" } });
    await act(async () => { fireEvent.click(save); });
    expect(changeItems).toHaveBeenCalledWith("q1", ["i1", "i2", "i3"], { priority: 7, set: { vendor: "Acme", zip: "01234", total: 120.5 } });
    expect(onNotice).toHaveBeenCalledWith("Changed 2 item(s). 1 in progress skipped.");
    expect(screen.queryByRole("dialog", { name: "Change items" })).toBeNull();
  });

  it("keeps the open queue in the address until it is closed", async () => {
    queuePage(["queues.view"]);
    const view = await screen.findByRole("dialog", { name: "Work queue Invoices" });
    expect(location.hash).toContain("queue=q1");
    fireEvent.click(within(view).getAllByRole("button", { name: "Close" })[0]);
    expect(location.hash).not.toContain("queue=");
  });

  it("is not offered without permission to work queues", async () => {
    queuePage(["queues.view"]);
    const view = await tickAll();
    expect(within(within(view).getByRole("toolbar", { name: "Item actions" })).queryByRole("button", { name: "Change…" })).toBeNull();
  });

  it("with a model, picks the model's fields with inputs of their kind and keeps a required field filled", async () => {
    const onSave = vi.fn(async () => {});
    render(<ChangeItemsDialog count={3} inProgress={0} fields={model} onClose={() => {}} onSave={onSave} />);
    expect(screen.getByText("Changes 3 items.")).toBeTruthy();
    const pick = screen.getByLabelText("Field 1") as HTMLSelectElement;
    expect([...pick.options].map((o) => o.textContent)).toEqual(["Choose a field", "invoice_no * (text)", "amount (number)", "paid (boolean)", "due (date)"]);
    fireEvent.change(pick, { target: { value: "paid" } });
    expect((screen.getByLabelText("Field 1 value") as HTMLSelectElement).tagName).toBe("SELECT");   // true or false
    fireEvent.change(screen.getByLabelText("Field 1 value"), { target: { value: "true" } });
    fireEvent.click(screen.getByRole("button", { name: "Add field" }));
    expect([...(screen.getByLabelText("Field 2") as HTMLSelectElement).options].map((o) => o.value)).not.toContain("paid");   // each field once
    fireEvent.change(screen.getByLabelText("Field 2"), { target: { value: "amount" } });
    expect((screen.getByLabelText("Field 2 value") as HTMLInputElement).type).toBe("number");
    fireEvent.change(screen.getByLabelText("Field 2 value"), { target: { value: "99" } });
    fireEvent.click(screen.getByRole("button", { name: "Add field" }));
    fireEvent.change(screen.getByLabelText("Field 3"), { target: { value: "invoice_no" } });
    expect(screen.getByRole("alert").textContent).toBe("The field invoice_no is required: give it a value.");
    fireEvent.click(screen.getAllByRole("button", { name: "Remove" })[2]);
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Change items" })); });
    expect(onSave).toHaveBeenCalledWith({ set: { paid: true, amount: 99 } });
  });

  it("shows the server's refusal in the dialog, naming the item", async () => {
    const onSave = vi.fn(async () => { throw new Error("Item INV-2: the field 'invoice_no' is required"); });
    render(<ChangeItemsDialog count={2} inProgress={0} fields={null} onClose={() => {}} onSave={onSave} />);
    fireEvent.change(screen.getByLabelText("Priority"), { target: { value: "3" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Change items" })); });
    expect(screen.getByRole("alert").textContent).toContain("INV-2");
  });

  it("refuses more than 1000 items", () => {
    render(<ChangeItemsDialog count={1001} inProgress={0} fields={null} onClose={() => {}} onSave={async () => {}} />);
    expect(screen.getByRole("alert").textContent).toBe("Choose at most 1000 items at a time.");
  });
});
