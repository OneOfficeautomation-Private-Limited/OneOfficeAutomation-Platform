import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { Flow, RenameIoResult, StudioApi } from "../api/client";
import { RenameCallers } from "./RenameCallers";

afterEach(cleanup);

const callerFlow = (id: string): Flow => ({ kind: "TaskBot", id, name: id, steps: [{ id: "s1", action: "core/log", args: {} },
  { id: "r1", action: "core/run_bot", args: { automation: "child", inputs: { amount: 5 } } }] });

function fakeApi(result: RenameIoResult) {
  const calls: unknown[] = [];
  const api = { renameIo: vi.fn(async (b: Record<string, unknown>) => { calls.push(b);
    return b.apply ? { ...result, changed: (b.only as string[]).map((p) => ({ path: p, keys: 1 })), skipped: [] } : result; }) } as unknown as StudioApi;
  return { api, calls };
}

describe("RenameCallers (Phase 2.11)", () => {
  it("previews each Run agent step that uses the old name, changes the ticked files and the open tab, and lists repository-only callers", async () => {
    const { api, calls } = fakeApi({ callers: [
      { path: "A/One.flow.json", name: "A/One", steps: [{ step: "r1", line: 2, keys: [{ where: "inputs", from: "amount", to: "value", clash: false }] }] },
      { path: "A/Two.flow.json", name: "A/Two", steps: [{ step: "r1", line: 2, keys: [{ where: "inputs", from: "amount", to: "value", clash: false }] }] },
      { path: "A/Open.flow.json", name: "A/Open", steps: [{ step: "r1", line: 2, keys: [{ where: "inputs", from: "amount", to: "value", clash: false }] }] }],
      repositoryOnly: [{ path: "Finance/Old caller.flow.json", folder: "Finance" }] });
    const update = vi.fn(() => true), onDone = vi.fn();
    const open = callerFlow("open");
    render(<RenameCallers api={api} path="A/Child.flow.json" agentId="child" from="amount" to="value" onClose={() => {}} onDone={onDone}
      tabs={{ agents: () => [{ path: "A/Child.flow.json", flow: callerFlow("child") }, { path: "A/Open.flow.json", flow: open }], update }} />);
    const d = await screen.findByRole("dialog", { name: "Update the agents that use $amount?" });
    const table = within(d).getByRole("table", { name: "Agents that use the old name" });
    expect(within(table).getAllByRole("row")).toHaveLength(4);
    expect(within(table).getByText("A/Open").closest("tr")!.textContent).toContain("open");
    expect(within(table).getByText("A/One").closest("tr")!.textContent).toMatch(/Line 2: input amount\s*→\s*value/);
    expect(within(within(d).getByRole("list", { name: "In One CommandCenter only" })).getByText("Old caller")).toBeTruthy();
    fireEvent.click(within(table).getByLabelText("Change A/Two"));   // untick one
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Change 2 agents" })); });
    expect(calls[1]).toEqual({ path: "A/Child.flow.json", from: "amount", to: "value", apply: true, only: ["A/One.flow.json"] });   // the open one is not written
    expect(update).toHaveBeenCalledWith("A/Open.flow.json", expect.objectContaining({ steps: [open.steps[0], expect.objectContaining({ args: { automation: "child", inputs: { value: 5 } } })] }));
    expect(onDone).toHaveBeenCalledWith("Updated $amount to $value in A/One, A/Open (open, not saved yet).");
  });

  it("says how many callers are in folders the person cannot see", async () => {
    const { api } = fakeApi({ callers: [], repositoryOnly: [], hiddenCallers: 2 });
    render(<RenameCallers api={api} path="A/Child.flow.json" agentId="child" from="amount" to="value" onClose={() => {}} onDone={() => {}} />);
    expect((await screen.findByRole("dialog")).textContent).toContain("2 agents in folders you cannot see also run this one.");
  });

  it("asks nothing when no other agent uses the name", async () => {
    const { api } = fakeApi({ callers: [], repositoryOnly: [] });
    const onClose = vi.fn();
    await act(async () => { render(<RenameCallers api={api} path="A/Child.flow.json" agentId="child" from="amount" to="value" onClose={onClose} onDone={() => {}} />); });
    expect(onClose).toHaveBeenCalled();
    expect(screen.queryByRole("dialog")).toBeNull();
  });
});
