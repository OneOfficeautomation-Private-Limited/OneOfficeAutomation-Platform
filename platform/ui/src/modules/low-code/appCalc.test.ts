import { describe, expect, it } from "vitest";
import { calc, calcText } from "./appCalc";

describe("calculated fields in the browser (A8, same rules as Calc.java)", () => {
  it("works out + - * / with brackets and field references", () => {
    expect(calc("{qty} * {price}", { qty: "3", price: "2.5" })).toBe(7.5);
    expect(calc("({a} + 2) * -{b} / 4", { a: "2", b: "3" })).toBe(-3);
    expect(calcText("{a} / 3", { a: "1" }, 2)).toBe("0.33");
    expect(calcText("{a} * 2", { a: "1.50" })).toBe("3");
  });
  it("is empty when a field is empty or not a number, on divide by zero, or when the formula cannot be read", () => {
    expect(calc("{a} + 1", { a: "" })).toBeNull();
    expect(calc("{a} + 1", { a: "abc" })).toBeNull();
    expect(calc("1 / {z}", { z: "0" })).toBeNull();
    expect(calc("alert(1)", {})).toBeNull();
    expect(calc("2 +", {})).toBeNull();
    expect(calcText("{a}", {})).toBe("");
  });
});
