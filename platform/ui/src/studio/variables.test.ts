import { describe, expect, it } from "vitest";
import type { Flow } from "../api/client";
import {
  binarySummary, compatible, directionOf, guessType, holdsType, isoSpan, lastValues, parseTime, parseTimeSpan, renameRefs, saveVariable, TYPE_STYLE, TYPES,
  uniqueName, usageCount, renamedIo, renameIoKeys,
} from "./variables";

const flow = (): Flow => ({ kind: "TaskBot", id: "a", name: "A",
  variables: [{ name: "total", type: "Number" }, { name: "totals", type: "List" }, { name: "row", type: "Record" }],
  steps: [
    { id: "s1", action: "core/set", args: { variable: "total", value: { expr: "$total + 1" } } },
    { id: "s2", action: "core/loop", args: { over: "$totals", as: "row" }, children: [
      { id: "s3", action: "core/log", args: { message: "Sum ${total} of ${ totals }" }, out: { result: "total" } }] },
    { id: "s4", action: "core/if", elseIf: [{ condition: { op: "gt", left: "$total", right: 5 }, children: [] }] },
    { id: "s5", action: "core/try", children: [], catch: [{ codes: [], as: "row", children: [] }] },
  ] });

describe("variables", () => {
  it("counts every use: settings, ${...}, Else if conditions, outputs and names", () => {
    expect(usageCount(flow(), "total")).toBe(5);   // variable name, $total in the calculation, ${total}, the output, the Else if
    expect(usageCount(flow(), "totals")).toBe(2);  // $totals, ${ totals }; not counted inside $total
    expect(usageCount(flow(), "row")).toBe(2);     // the loop's as, the catch's as
  });

  it("renames everywhere and leaves longer names alone", () => {
    const f = renameRefs(flow(), "total", "sum");
    expect(f.steps[0].args).toEqual({ variable: "sum", value: { expr: "$sum + 1" } });
    expect(f.steps[1].children![0]).toMatchObject({ args: { message: "Sum ${sum} of ${ totals }" }, out: { result: "sum" } });
    expect(f.steps[2].elseIf![0].condition).toMatchObject({ left: "$sum" });
    expect(renameRefs(flow(), "row", "line").steps[3].catch![0].as).toBe("line");
  });

  it("counts and renames the variables of Assign several variables", () => {
    const f: Flow = { ...flow(), steps: [{ id: "m", action: "core/set_many", args: { assignments: [
      { variable: "total", value: 1 }, { variable: "row", value: { expr: "$total * 2" } }, { variable: "totals", value: "$total" }] } }] };
    expect(usageCount(f, "total")).toBe(3);   // its row, and $total in two values
    const r = renameRefs(f, "total", "sum");
    expect(r.steps[0].args!.assignments).toEqual([{ variable: "sum", value: 1 }, { variable: "row", value: { expr: "$sum * 2" } }, { variable: "totals", value: "$sum" }]);
  });

  it("counts and renames uses in Switch case values", () => {
    const f: Flow = { kind: "TaskBot", id: "w", name: "W", variables: [{ name: "limit", type: "Number" }],
      steps: [{ id: "s1", action: "core/switch", args: { match: "expression" }, cases: [{ values: ["$x > $limit", "${limit} == 0"], children: [] }] }] };
    expect(usageCount(f, "limit")).toBe(2);
    expect(renameRefs(f, "limit", "cap").steps[0].cases![0].values).toEqual(["$x > $cap", "${cap} == 0"]);
  });

  it("counts and renames uses in State machine transition conditions and state steps", () => {
    const f: Flow = { kind: "TaskBot", id: "w", name: "W", variables: [{ name: "limit", type: "Number" }],
      steps: [{ id: "s1", action: "core/state_machine", states: [
        { name: "A", entry: [{ id: "s2", action: "core/log", args: { message: "${limit}" } }], transitions: [{ to: "B", when: { op: "gt", left: "$x", right: "$limit" } }, { to: "A" }] },
        { name: "B", final: true }] }] };
    expect(usageCount(f, "limit")).toBe(2);
    const r = renameRefs(f, "limit", "cap");
    expect(r.steps[0].states![0].transitions![0].when).toEqual({ op: "gt", left: "$x", right: "$cap" });
    expect(r.steps[0].states![0].entry![0].args).toEqual({ message: "${cap}" });
  });

  it("saves a variable: refuses bad and taken names, renames its uses, drops what does not apply", () => {
    expect(() => saveVariable(flow(), { name: "2x", type: "String" })).toThrow(/starts with a letter/);
    expect(() => saveVariable(flow(), { name: "row", type: "String" })).toThrow(/already a variable/);
    const f = saveVariable(flow(), { name: "sum", type: "Number", direction: "local", required: true, kpi: true }, "total");
    expect(f.variables![0]).toEqual({ name: "sum", type: "Number" });
    expect(f.steps[0].args!.variable).toBe("sum");
    const cred = saveVariable(flow(), { name: "pw", type: "Credential", default: "x", direction: "input", required: true });
    expect(cred.variables!.at(-1)).toEqual({ name: "pw", type: "Credential", direction: "input", required: true });
  });

  it("keeps private only where it applies: never with a business figure, never on a Credential (Phase 2.12)", () => {
    const f = saveVariable(flow(), { name: "pin", type: "String", direction: "output", kpi: true, private: true });
    expect(f.variables!.at(-1)).toEqual({ name: "pin", type: "String", direction: "output", private: true });
    const c = saveVariable(flow(), { name: "pw", type: "Credential", private: true });
    expect(c.variables!.at(-1)).toEqual({ name: "pw", type: "Credential" });
    const n = saveVariable(flow(), { name: "plain", type: "String", private: false });
    expect(n.variables!.at(-1)).toEqual({ name: "plain", type: "String" });
  });

  it("matches types as Classic does", () => {
    expect(compatible("String", "Number")).toBe(true);
    expect(compatible("Number", "String")).toBe(false);
    expect(holdsType("Number", "Number")).toBe(true);
    expect(holdsType("String", "Number")).toBe(false);
    expect(holdsType("Dictionary", "Record")).toBe(true);
    expect(directionOf(true, true)).toBe("in_out");
    expect(directionOf(false, false)).toBeUndefined();
    expect(uniqueName(flow(), "total")).toBe("total_2");
    expect(uniqueName(flow(), "Window title")).toBe("Window_title");
  });

  it("has the Time, TimeSpan, Image and Binary types with readable colours", () => {
    for (const t of ["Time", "TimeSpan", "Image", "Binary"]) {
      expect(TYPES).toContain(t);
      expect(TYPE_STYLE[t].hint).toBeTruthy();
      // white letters on the badge at 4.5:1 or more
      const [r, g, b] = [1, 3, 5].map((i) => parseInt(TYPE_STYLE[t].color.slice(i, i + 2), 16) / 255).map((c) => c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4);
      expect(1.05 / (0.2126 * r + 0.7152 * g + 0.0722 * b + 0.05)).toBeGreaterThanOrEqual(4.5);
    }
    expect(compatible("String", "Time")).toBe(true);
    expect(compatible("String", "TimeSpan")).toBe(true);
    expect(compatible("File", "Image")).toBe(false);
    expect(compatible("Number", "TimeSpan")).toBe(false);
  });

  it("reads times of day and lengths of time as the runner does", () => {
    expect(parseTime("14:30")).toBe("14:30:00");
    expect(parseTime("9:05:07")).toBe("09:05:07");
    expect(parseTime("2:30 PM")).toBe("14:30:00");
    expect(parseTime("12:00 am")).toBe("00:00:00");
    expect(parseTime("25:00")).toBeUndefined();
    expect(parseTime("13:00 PM")).toBeUndefined();
    expect(parseTimeSpan("2h 15m")).toBe("PT2H15M");
    expect(parseTimeSpan("1d 3h")).toBe("PT27H");
    expect(parseTimeSpan("PT2H15M")).toBe("PT2H15M");
    expect(parseTimeSpan("01:30:00")).toBe("PT1H30M");
    expect(parseTimeSpan("90")).toBe("PT1M30S");
    expect(parseTimeSpan("-30m")).toBe("-PT30M");
    expect(parseTimeSpan("1h, 30 minutes and 5s")).toBe("PT1H30M5S");
    expect(parseTimeSpan("0s")).toBe("PT0S");
    expect(parseTimeSpan("2 parsecs")).toBeUndefined();
    expect(parseTimeSpan("10:75")).toBeUndefined();
    expect(isoSpan(1.5)).toBe("PT1.5S");
  });

  it("shows Image and Binary values by size, never their bytes", () => {
    expect(binarySummary({ $binary: "aGk=", mime: "text/plain" })).toBe("Binary 2 bytes");
    expect(binarySummary({ $binary: "A".repeat(4096) })).toBe("Binary 3.0 KB");
    expect(binarySummary({ $binary: "iVBO", mime: "image/png", width: 640, height: 480 })).toBe("Image 640x480");
    expect(binarySummary({ value: 1 })).toBeUndefined();
    expect(guessType({ $binary: "aGk=" })).toBe("Binary");
    expect(guessType({ $binary: "aGk=", width: 1, height: 1 })).toBe("Image");
  });

  it("keeps the last value of each variable from a run", () => {
    const last = lastValues([{ seq: 1, type: "variable.set", data: { name: "total", value: 1 } }, { seq: 2, type: "log" },
      { seq: 3, type: "variable.set", data: { name: "total", value: 2 } }]);
    expect([...last]).toEqual([["total", 2]]);
  });

  it("counts and renames the error handler's variable and the variables its steps use", () => {
    const f: Flow = { kind: "TaskBot", id: "a", name: "A", variables: [{ name: "err", type: "Dictionary" }], steps: [],
      onError: { as: "err", steps: [{ id: "h", action: "core/log", args: { message: "${err.message}" } }] } };
    expect(usageCount(f, "err")).toBe(2);
    const r = renameRefs(f, "err", "problem");
    expect(r.onError!.as).toBe("problem");
    expect(r.onError!.steps[0].args).toEqual({ message: "${problem.message}" });
  });
});

describe("renaming an input or output updates callers (Phase 2.11)", () => {
  it("knows a rename of an input or output, and nothing else", () => {
    expect(renamedIo({ name: "amount", type: "Number", direction: "input" }, { name: "value", type: "Number", direction: "input" })).toEqual({ from: "amount", to: "value" });
    expect(renamedIo({ name: "total", type: "Number", direction: "output" }, { name: "sum", type: "Number" })).toEqual({ from: "total", to: "sum" });
    expect(renamedIo({ name: "x", type: "Number" }, { name: "y", type: "Number" })).toBeNull();   // inside the agent only
    expect(renamedIo({ name: "x", type: "Number", direction: "input" }, { name: "x", type: "String", direction: "input" })).toBeNull();
    expect(renamedIo(undefined, { name: "x", type: "Number", direction: "input" })).toBeNull();
  });

  it("renames the keys of Run agent steps that run that agent, in place, nested and in subflows, leaving clashes", () => {
    const caller: Flow = { kind: "TaskBot", id: "p", name: "P", steps: [
      { id: "r1", action: "core/run_bot", args: { automation: "child", inputs: { amount: 5, note: "n" }, output_map: { total: "sum" } } },
      { id: "i1", action: "core/if", args: {}, children: [{ id: "r2", action: "core/run_bot", args: { automation: "child", inputs: { amount: 1, value: 2 } } }] },
      { id: "r3", action: "core/run_bot", args: { automation: "other", inputs: { amount: 9 } } }],
      subflows: [{ name: "S", steps: [{ id: "r4", action: "core/run_bot", args: { automation: "child", inputs: { amount: 7 } } }] }] };
    const r = renameIoKeys(caller, "child", "amount", "value");
    expect(r.keys).toBe(2);
    expect(Object.keys(r.flow.steps[0].args!.inputs as object)).toEqual(["value", "note"]);
    expect(r.flow.steps[1].children![0].args!.inputs).toEqual({ amount: 1, value: 2 });   // already gives value: left as it is
    expect(r.flow.steps[2].args!.inputs).toEqual({ amount: 9 });   // runs another agent
    expect(r.flow.subflows![0].steps[0].args!.inputs).toEqual({ value: 7 });
    expect(renameIoKeys(caller, "child", "total", "grand").flow.steps[0].args!.output_map).toEqual({ grand: "sum" });
    expect(renameIoKeys(caller, "nobody", "amount", "value").flow).toBe(caller);   // nothing changed: the same agent
  });
});