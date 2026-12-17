import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { EvalResult, Flow, StudioApi } from "../api/client";
import { DebugValuesPanel, resetWatchCache, WatchPanel } from "./DebugTools";
import type { LiveRun } from "./RunPanel";

afterEach(() => { cleanup(); localStorage.clear(); resetWatchCache(); });

const flow: Flow = { kind: "TaskBot", id: "a", name: "A", steps: [],
  variables: [{ name: "total", type: "Number" }, { name: "who", type: "String" }, { name: "pw", type: "Credential" }, { name: "pin", type: "String", private: true }] };
const stopped = (step = "s2", events = 3): LiveRun => ({ id: "run_1", debug: true, state: "debugging", elapsed: 10, events: Array.from({ length: events }, (_, i) => ({ seq: i + 1, type: "log" })),
  stopped: { stepId: step, action: "core/log", variables: { total: 21, who: "Ann", pw: "****", pin: "****" } } });

/** A Studio server that works out $total * 2 and nothing else, and notes what it was asked. */
function fakeApi() {
  const calls: { evaluate: string[][]; set: { name: string; value: unknown }[] } = { evaluate: [], set: [] };
  const api = {
    evaluate: async (_id: string, exprs: string[]): Promise<EvalResult[]> => {
      calls.evaluate.push(exprs);
      return exprs.map((e) => e === "$total * 2" ? { expression: e, value: 42 } : e === "$pin" ? { expression: e, value: "****" }
        : { expression: e, error: { code: "EXPR.INVALID", message: "Cannot read " + e } });
    },
    setDebugVariable: async (_id: string, name: string, value: unknown) => { calls.set.push({ name, value }); return { ok: true }; },
  } as unknown as StudioApi;
  return { api, calls };
}

describe("Evaluate and changing values (Phase 2.6)", () => {
  it("evaluates on Enter, shows the result or why not, and adds it to the Watch list", async () => {
    const { api, calls } = fakeApi();
    render(<><DebugValuesPanel api={api} run={stopped()} agent="A.flow.json" flow={flow} /><WatchPanel api={api} run={null} agent="A.flow.json" /></>);
    const box = screen.getByLabelText("Expression to evaluate");
    fireEvent.change(box, { target: { value: "$total * 2" } });
    await act(async () => { fireEvent.submit(box.closest("form")!); });
    expect(calls.evaluate).toEqual([["$total * 2"]]);
    expect(screen.getByRole("status", { name: "Result" }).textContent).toBe("42");
    fireEvent.click(screen.getByRole("button", { name: "Add to Watch" }));
    expect(within(screen.getByRole("table", { name: "Watched expressions" })).getByText("$total * 2")).toBeTruthy();
    expect(JSON.parse(localStorage.getItem("ooa.studio.debug.watch.A.flow.json")!)).toEqual(["$total * 2"]);
    fireEvent.change(box, { target: { value: "$nope" } });
    await act(async () => { fireEvent.submit(box.closest("form")!); });
    expect(screen.getByRole("status", { name: "Result" }).textContent).toBe("Cannot read $nope");
  });

  it("changes a value at the pause (text as typed, other types as JSON) but never a credential or a masked value", async () => {
    const { api, calls } = fakeApi();
    render(<DebugValuesPanel api={api} run={stopped()} agent="A.flow.json" flow={flow} />);
    expect(screen.queryByRole("button", { name: "Change $pw$" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Change $pin$" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Change $total$" }));
    fireEvent.change(screen.getByLabelText("New value of $total$"), { target: { value: "5" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Set" })); });
    fireEvent.click(screen.getByRole("button", { name: "Change $who$" }));
    fireEvent.change(screen.getByLabelText("New value of $who$"), { target: { value: "42" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Set" })); });
    expect(calls.set).toEqual([{ name: "total", value: 5 }, { name: "who", value: "42" }]);
  });
});

describe("Watch tab (Phase 2.6)", () => {
  it("works the list out again at every pause, and adds, reorders and removes rows, remembered per agent", async () => {
    const { api, calls } = fakeApi();
    localStorage.setItem("ooa.studio.debug.watch.A.flow.json", JSON.stringify(["$pin"]));
    const { rerender } = render(<WatchPanel api={api} run={stopped()} agent="A.flow.json" />);
    await act(async () => {});
    fireEvent.change(screen.getByLabelText("Expression to watch"), { target: { value: "$total * 2" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Add" })); });
    const rows = () => within(screen.getByRole("table", { name: "Watched expressions" })).getAllByRole("row").map((r) => r.textContent);
    expect(rows()).toEqual(["$pin****", "$total * 242"]);
    const before = calls.evaluate.length;
    await act(async () => { rerender(<WatchPanel api={api} run={stopped("s3", 5)} agent="A.flow.json" />); });
    expect(calls.evaluate.length).toBe(before + 1);
    expect(calls.evaluate.at(-1)).toEqual(["$pin", "$total * 2"]);
    fireEvent.click(screen.getByRole("button", { name: "Move $total * 2 up" }));
    expect(JSON.parse(localStorage.getItem("ooa.studio.debug.watch.A.flow.json")!)).toEqual(["$total * 2", "$pin"]);
    fireEvent.click(screen.getByRole("button", { name: "Remove $pin" }));
    expect(JSON.parse(localStorage.getItem("ooa.studio.debug.watch.A.flow.json")!)).toEqual(["$total * 2"]);
    cleanup();
    render(<WatchPanel api={api} run={null} agent="B.flow.json" />);
    expect(screen.getByText(/No expressions yet/)).toBeTruthy();
  });
});
