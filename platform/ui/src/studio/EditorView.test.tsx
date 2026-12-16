import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { OverviewStrip } from "./EditorView";
import type { StepRow } from "./toolkits";

afterEach(cleanup);

describe("Overview strip (Phase 2.4)", () => {
  it("draws each kind of breakpoint the way its mark on the line does, and names it", () => {
    const rows: StepRow[] = ["a", "b", "c", "d"].map((id, i) => ({ kind: "step", n: i + 1, depth: 0, step: { id, action: "core/comment" }, folded: false, hidden: 0 }));
    let went = "";
    render(<OverviewStrip rows={rows} problems={new Set()} current={null} onGo={(id) => { went = id; }}
      breakpoints={[{ step: "a" }, { step: "b", enabled: false }, { step: "c", condition: "$n > 2" }, { step: "d", log: "n is $n$" }]} />);
    const strip = screen.getByRole("navigation", { name: "Overview of the steps" });
    const marks = within(strip).getAllByRole("button");
    expect(marks.map((b) => b.getAttribute("aria-label"))).toEqual(
      ["Breakpoint on line 1", "Breakpoint on line 2, switched off", "Breakpoint on line 3, when $n > 2", "Logpoint on line 4, writes: n is $n$"]);
    expect(marks.map((b) => b.className.replace("st-overview-mark is-breakpoint ", ""))).toEqual(["is-bp-plain", "is-bp-off", "is-bp-condition", "is-bp-log"]);
    expect(strip.textContent).toContain("4 breakpoints (1 switched off)");
    fireEvent.click(marks[3]);
    expect(went).toBe("d");
  });
});
