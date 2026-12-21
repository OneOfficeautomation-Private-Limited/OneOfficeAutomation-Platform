import { describe, expect, it } from "vitest";
import { holds, problem, startValues, usedBy } from "./appRules";
import type { AppComponent } from "./consoleApi";

const f = (x: Partial<AppComponent>) => ({ id: "x", kind: "input", name: "x", label: "X", ...x }) as AppComponent;

describe("field checks and conditions in the browser (A9, same rules as FieldRules.java)", () => {
  it("tests conditions: is, is not (any case), empty, filled", () => {
    expect(holds({ field: "r", value: "east" }, { r: "East" })).toBe(true);
    expect(holds({ field: "r", op: "!=", value: "East" }, { r: "West" })).toBe(true);
    expect(holds({ field: "r", op: "empty" }, { r: "" })).toBe(true);
    expect(holds({ field: "t", op: "not_empty" }, { t: [] })).toBe(false);
    expect(holds({ field: "b", op: "not_empty" }, { b: false })).toBe(false);
    expect(holds(undefined, {})).toBe(true);
  });
  it("says what is wrong: required (only when a button needs it), numbers, dates, length, pattern with its message", () => {
    expect(problem(f({ required: true }), {}, true)).toBe("is required");
    expect(problem(f({ required: true }), {}, false)).toBeNull();
    expect(problem(f({ required_when: { field: "r", value: "East" } }), { r: "East" })).toBe("is required");
    expect(problem(f({ type: "number", min: "1", max: "10" }), { x: "0" })).toBe("is at least 1");
    expect(problem(f({ type: "currency", max: "10" }), { x: "10.5" })).toBe("is at most 10");
    expect(problem(f({ type: "number" }), { x: "abc" })).toBe("is a number");
    expect(problem(f({ type: "date", min: "2026-01-01" }), { x: "2025-12-31" })).toBe("is on or after 2026-01-01");
    expect(problem(f({ min_length: 3 }), { x: "ab" })).toBe("has at least 3 characters");
    expect(problem(f({ pattern: "[A-Z]{2}[0-9]{3}", pattern_message: "is two letters and three digits" }), { x: "AB12" })).toBe("is two letters and three digits");
    expect(problem(f({ pattern: "[A-Z]{2}[0-9]{3}" }), { x: "AB123" })).toBeNull();
    expect(problem(f({ required: true, show_when: { field: "r", value: "East" } }), { r: "West" }, true)).toBeNull();   // hidden: not checked
  });
  it("knows the fields a button uses, and the values a page opens with", () => {
    expect([...usedBy({ id: "b", kind: "button", requires: ["a"], action: { kind: "create_record", values: { n: "{qty} x {price}" } } })]).toEqual(["a", "qty", "price"]);
    expect(startValues([f({ name: "q", default: "1" }), f({ name: "ok", type: "boolean", default: "true" }), f({ name: "h", type: "hidden", default: "x" })], { q: "5" }))
      .toEqual({ q: "5", ok: true });
  });
});
