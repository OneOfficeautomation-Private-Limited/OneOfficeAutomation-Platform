import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { Breakpoint } from "../api/client";
import { BreakpointDialog, BreakpointMark, BreakpointsTab } from "./BreakpointsTab";

afterEach(cleanup);

describe("Breakpoints tab and dialog (Phase 2.5)", () => {
  const list: Breakpoint[] = [{ step: "s1" }, { step: "s2", condition: "$n > 2", hitCount: 2 }, { step: "gone", enabled: false }];
  const renderTab = (onChange: (n: Breakpoint[]) => void, onStep: (id: string) => void = () => {}) => render(
    <BreakpointsTab list={list} lineOf={(id) => id === "s1" ? "Line 1 Log" : id === "s2" ? "Line 2 Assign" : id} exists={(id) => id !== "gone"} onChange={onChange} onStep={onStep} />);

  it("lists every breakpoint with its options, edits them, and goes to the step", () => {
    let next: Breakpoint[] = [];
    let went = "";
    renderTab((n) => { next = n; }, (id) => { went = id; });
    expect(screen.getByText("gone (step removed)")).toBeTruthy();
    expect((screen.getByLabelText("Condition of Line 2 Assign") as HTMLInputElement).value).toBe("$n > 2");
    fireEvent.click(screen.getByLabelText("Breakpoint on Line 1 Log is on"));
    expect(next[0]).toEqual({ step: "s1", enabled: false });
    const cond = screen.getByLabelText("Condition of Line 1 Log");
    fireEvent.change(cond, { target: { value: "$x == 1" } });
    fireEvent.blur(cond);
    expect(next[0]).toEqual({ step: "s1", condition: "$x == 1" });
    const log = screen.getByLabelText("Log message of Line 2 Assign");
    fireEvent.change(log, { target: { value: "n is $n$" } });
    fireEvent.keyDown(log, { key: "Enter" });
    expect(next[1]).toEqual({ step: "s2", condition: "$n > 2", hitCount: 2, log: "n is $n$" });
    fireEvent.click(screen.getByRole("button", { name: "Remove the breakpoint on Line 2 Assign" }));
    expect(next.map((b) => b.step)).toEqual(["s1", "gone"]);
    fireEvent.click(screen.getByRole("button", { name: "Line 1 Log" }));
    expect(went).toBe("s1");
  });

  it("switches all off and removes all", () => {
    let next: Breakpoint[] = list;
    renderTab((n) => { next = n; });
    fireEvent.click(screen.getByRole("button", { name: "Switch all off" }));
    expect(next.every((b) => b.enabled === false)).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "Remove all" }));
    expect(next).toEqual([]);
  });

  it("edits one step's breakpoint in a dialog, adding it when there is none", () => {
    let next: Breakpoint[] = [];
    render(<BreakpointDialog step="s9" name="Line 9 Log" list={list} onSave={(n) => { next = n; }} onClose={() => {}} />);
    fireEvent.change(screen.getByLabelText("Condition"), { target: { value: " $total > 1000 " } });
    fireEvent.change(screen.getByLabelText("Stop on hit"), { target: { value: "3" } });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(next.at(-1)).toEqual({ step: "s9", condition: "$total > 1000", hitCount: 3 });
  });

  it("marks a line: hollow when off, ? for a condition, a diamond for a logpoint, each with words", () => {
    render(<><BreakpointMark bp={{ step: "a", enabled: false }} /><BreakpointMark bp={{ step: "b", condition: "$x" }} /><BreakpointMark bp={{ step: "c", log: "hi" }} /></>);
    expect(screen.getByRole("img", { name: "breakpoint, switched off" }).className).toContain("is-off");
    expect(screen.getByRole("img", { name: "breakpoint, when $x" }).textContent).toBe("?");
    expect(screen.getByRole("img", { name: "logpoint, writes: hi" }).className).toContain("is-log");
  });
});
