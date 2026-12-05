import { describe, expect, it } from "vitest";
import type { Flow } from "../api/client";
import { breakpointsOf, compact, describeBreakpoint, lookOf, toggleBreakpoint, updateBreakpoint, withBreakpoints } from "./breakpoints";

const flow = (ui?: Flow["ui"]): Flow => ({ kind: "TaskBot", id: "a", name: "A", steps: [], ...(ui ? { ui } : {}) });

describe("breakpoints in the ui block (Phase 2.5)", () => {
  it("reads plain ids and objects, one per step", () => {
    expect(breakpointsOf(flow({ breakpoints: ["s1", { step: "s2", condition: "$n > 2" }, "s1"] })))
      .toEqual([{ step: "s1" }, { step: "s2", condition: "$n > 2" }]);
    expect(breakpointsOf(flow())).toEqual([]);
  });

  it("stores a breakpoint without options as its plain id, and drops empty options and an empty block", () => {
    expect(compact({ step: "s1", enabled: true, condition: " ", log: "" })).toBe("s1");
    expect(compact({ step: "s1", enabled: false, hitCount: 2.7, log: " hi " })).toEqual({ step: "s1", enabled: false, hitCount: 2, log: "hi" });
    const f = withBreakpoints(flow({ collapsed: ["x"] }), [{ step: "s1" }, { step: "s2", condition: "$a" }]);
    expect(f.ui).toEqual({ collapsed: ["x"], breakpoints: ["s1", { step: "s2", condition: "$a" }] });
    expect(withBreakpoints(flow({ breakpoints: ["s1"] }), []).ui).toBeUndefined();
    expect(withBreakpoints(flow({ breakpoints: ["s1"], collapsed: ["x"] }), []).ui).toEqual({ collapsed: ["x"] });
  });

  it("toggles, and changes options (adding the breakpoint when there is none)", () => {
    expect(toggleBreakpoint([{ step: "s1" }], "s2")).toEqual([{ step: "s1" }, { step: "s2" }]);
    expect(toggleBreakpoint([{ step: "s1", log: "x" }], "s1")).toEqual([]);
    expect(updateBreakpoint([{ step: "s1" }], "s1", { enabled: false })).toEqual([{ step: "s1", enabled: false }]);
    expect(updateBreakpoint([], "s3", { hitCount: 2 })).toEqual([{ step: "s3", hitCount: 2 }]);
  });

  it("gives each its mark and words", () => {
    expect(lookOf({ step: "s", enabled: false, log: "x" })).toBe("off");
    expect(lookOf({ step: "s", log: "x", condition: "$a" })).toBe("log");
    expect(lookOf({ step: "s", hitCount: 3 })).toBe("condition");
    expect(lookOf({ step: "s" })).toBe("plain");
    expect(describeBreakpoint({ step: "s", condition: "$n > 2", hitCount: 2 })).toBe("breakpoint, when $n > 2, on hit 2");
    expect(describeBreakpoint({ step: "s", log: "n is $n$" })).toBe("logpoint, writes: n is $n$");
  });
});
