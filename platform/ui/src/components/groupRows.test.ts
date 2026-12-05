import { describe, expect, it } from "vitest";
import { groupChoice, groupRows, NO_VALUE, type GroupChoice } from "./groupRows";

type Run = { id: string; status: string; agent?: string | null };
const RUNS: Run[] = [
  { id: "1", status: "failed", agent: "Invoices" },
  { id: "2", status: "done", agent: "" },
  { id: "3", status: "failed", agent: " Invoices " },
  { id: "4", status: "running", agent: null },
  { id: "5", status: "done", agent: "Payroll" },
];

describe("group rows", () => {
  it("keeps the order rows first show each value, and the rows' own order inside a group", () => {
    const groups = groupRows(RUNS, (r) => r.status);
    expect(groups.map((g) => [g.value, g.rows.map((r) => r.id)])).toEqual([["failed", ["1", "3"]], ["done", ["2", "5"]], ["running", ["4"]]]);
  });

  it("puts rows with no value in one group at the end, and trims values", () => {
    const groups = groupRows(RUNS, (r) => r.agent);
    expect(groups.map((g) => [g.value, g.rows.length])).toEqual([["Invoices", 2], ["Payroll", 1], [NO_VALUE, 2]]);
    expect(new Set(groups.map((g) => g.key)).size).toBe(3);
  });

  it("an empty list has no groups", () => {
    expect(groupRows([] as Run[], (r) => r.status)).toEqual([]);
  });

  it("finds a list's choice by its key", () => {
    const choices: GroupChoice<Run>[] = [{ key: "status", label: "Status", value: (r) => r.status }, { key: "agent", label: "Agent", value: (r) => r.agent }];
    expect(groupChoice(choices, "agent")?.label).toBe("Agent");
    expect(groupChoice(choices, "")).toBeNull();
    expect(groupChoice(choices, "nope")).toBeNull();
  });
});
