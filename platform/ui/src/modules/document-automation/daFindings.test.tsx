import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { SampleApi, type Check, type Delivery, type RefTable } from "./api";
import { HttpDocFlowApi } from "./http";
import { CheckDialog, DeliveryDialog } from "./stages";

/** What the Document Automation test of 28 Nov 2026 found, on the screens. */
describe("Document Automation test findings", () => {
  afterEach(cleanup);

  class NoRunner extends SampleApi { async hasDefaultRunner() { return false; } }
  const agent: Delivery = { id: "d1", type: "start_bot", name: "Start agent", enabled: true, target: "Finance/Post invoice.flow.json", on: ["success"] };

  it("warns that a Start-an-agent delivery would not start when the person has no default runner", async () => {
    render(<DeliveryDialog open value={agent} onClose={() => {}} onSave={() => {}} api={new NoRunner()} />);
    expect((await screen.findByRole("alert")).textContent).toContain("You have no default runner");
    cleanup();
    render(<DeliveryDialog open value={{ ...agent, pool: "finance" }} onClose={() => {}} onSave={() => {}} api={new NoRunner()} />);
    await screen.findByRole("dialog");
    await waitFor(() => expect(screen.queryByText(/You have no default runner/)).toBeNull());
    cleanup();
    render(<DeliveryDialog open value={agent} onClose={() => {}} onSave={() => {}} api={new SampleApi()} />);
    await screen.findByRole("dialog");
    expect(screen.queryByText(/You have no default runner/)).toBeNull();
  });

  it("a lookup check can require a value in another column, and needs that value to save", async () => {
    const api = new SampleApi();
    const design = await api.processDesign("supplier-invoices-ksa");
    const tables: RefTable[] = [{ id: "sup", name: "Suppliers", rows: 2, meta: "", columns: ["VAT number", "Status"] }];
    const field = design.fields[0].name;
    const check: Check = { id: "c1", on: true, name: "Approved", kind: "", test: "", ifFails: "review", type: "lookup",
      params: { field, table: "sup", column: "VAT number", whereColumn: "Status" } };
    let saved: Check | null = null;
    render(<CheckDialog open value={check} design={design} tables={tables} onClose={() => {}} onSave={(c) => { saved = c; }} />);
    const save = screen.getByRole("button", { name: "Save" }) as HTMLButtonElement;
    expect(save.disabled).toBe(true);                     // Status chosen, no value yet
    fireEvent.change(screen.getByLabelText("is"), { target: { value: "active" } });
    expect(save.disabled).toBe(false);
    fireEvent.click(save);
    expect(saved!.params).toMatchObject({ whereColumn: "Status", whereValue: "active" });
  });

  it("asks One CommandCenter whether the person has a default runner", async () => {
    const answer = (body: unknown, ok = true) => (async () => ({ ok, json: async () => body })) as unknown as typeof fetch;
    expect(await new HttpDocFlowApi("/api/docflow", answer({ default_runner: "dev_1" })).hasDefaultRunner()).toBe(true);
    expect(await new HttpDocFlowApi("/api/docflow", answer({ default_runner: null })).hasDefaultRunner()).toBe(false);
    expect(await new HttpDocFlowApi("/api/docflow", answer({}, false)).hasDefaultRunner()).toBeNull();
  });
});
