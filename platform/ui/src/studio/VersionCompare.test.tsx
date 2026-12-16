import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { Flow, RepoAgent, StudioApi } from "../api/client";
import { VersionsDialog } from "./VersionCompare";

afterEach(cleanup);

const flowOf = (steps: Flow["steps"]): Flow => ({ kind: "TaskBot", id: "inv", name: "Invoice intake", steps });
const v1 = flowOf([{ id: "s1", action: "core/log", args: { message: "one" } }]);
const v2 = flowOf([{ id: "s1", action: "core/log", args: { message: "two" } }, { id: "s2", action: "ooa.excel/open", args: { path: "a.xlsx" } }]);
const agent = { path: "Finance/Invoice intake.flow.json", latest_version: 2, production_version: 1 } as RepoAgent;
const list = [{ version: 2, author: "asha", comment: "Reads the totals" }, { version: 1, author: "asha", comment: "First" }] as never[];

function fakeApi() {
  const asked: unknown[] = [];
  const api = {
    crVersion: vi.fn(async (path: string, version: number) => { asked.push({ path, version }); return { path, version, flow: version === 1 ? v1 : v2 }; }),
    bot: vi.fn(async () => flowOf([{ id: "s1", action: "core/log", args: { message: "saved copy" } }])),
  } as unknown as StudioApi;
  return { api, asked };
}

describe("Versions dialog (Phase 2.9)", () => {
  it("ticks two versions and compares them step by step", async () => {
    const { api, asked } = fakeApi();
    render(<VersionsDialog api={api} agent={agent} list={list} onClose={() => {}} />);
    const d = screen.getByRole("dialog", { name: "Versions of Finance/Invoice intake" });
    expect(within(d).queryByRole("button", { name: "Compare with my copy" })).toBeNull();   // no private copy
    const compare = within(d).getByRole("button", { name: "Compare" });
    expect((compare as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(within(d).getByLabelText("Tick v1"));
    fireEvent.click(within(d).getByLabelText("Tick v2"));
    await act(async () => { fireEvent.click(compare); });
    expect(asked).toEqual([{ path: agent.path, version: 1 }, { path: agent.path, version: 2 }]);
    const diff = await screen.findByRole("dialog", { name: "v1 to v2 of Finance/Invoice intake" });
    expect(within(diff).getByRole("status").textContent).toBe("Steps: 1 added, 1 changed");
    const changes = within(diff).getByRole("list", { name: "Changes in line 1" });
    expect(changes.textContent).toContain("one");
    expect(changes.textContent).toContain("two");
    expect(within(diff).queryByRole("button", { name: /^Line 1/ })).toBeNull();   // no copy to open a step in
  });

  it("compares a version with the copy open in the editor, unsaved changes included, and opens a step there", async () => {
    const { api } = fakeApi();
    const openStep = vi.fn(), onClose = vi.fn();
    const unsaved = flowOf([{ id: "s1", action: "core/log", args: { message: "typed, not saved" } }, { id: "s9", action: "core/log", args: {} }]);
    render(<VersionsDialog api={api} agent={agent} list={list} local="Finance/Invoice intake.flow.json" onClose={onClose}
      host={{ packages: [], openFlow: (p) => p === "Finance/Invoice intake.flow.json" ? unsaved : undefined, openStep }} />);
    const d = screen.getByRole("dialog", { name: "Versions of Finance/Invoice intake" });
    fireEvent.click(within(d).getByLabelText("Tick v1"));
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Compare with my copy" })); });
    expect(api.bot).not.toHaveBeenCalled();   // the open tab's flow, not the saved file
    const diff = await screen.findByRole("dialog", { name: "v1 to Your copy (as open) of Finance/Invoice intake" });
    expect(within(diff).getByRole("list", { name: "Changes in line 1" }).textContent).toContain("typed, not saved");
    fireEvent.click(within(diff).getByRole("button", { name: /^Line 2, .*, added$/ }));
    expect(openStep).toHaveBeenCalledWith("Finance/Invoice intake.flow.json", "s9");
    expect(onClose).toHaveBeenCalled();
  });

  it("reads the saved copy when it is not open", async () => {
    const { api } = fakeApi();
    render(<VersionsDialog api={api} agent={agent} list={list} local="Finance/Invoice intake.flow.json" onClose={() => {}}
      host={{ packages: [], openFlow: () => undefined, openStep: () => {} }} />);
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Compare with my copy" })); });
    expect(api.bot).toHaveBeenCalledWith("Finance/Invoice intake.flow.json");
    expect(await screen.findByRole("dialog", { name: "v2 to Your copy (saved) of Finance/Invoice intake" })).toBeTruthy();   // the latest when none is ticked
  });
});
