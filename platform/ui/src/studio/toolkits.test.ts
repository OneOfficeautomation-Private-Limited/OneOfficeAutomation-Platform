import { describe, expect, it } from "vitest";
import { displayName } from "./itemTypes";
import { conditionText, describeAction, plainValue, stepRows, summarize, summaryParts, toolkitMark } from "./toolkits";

const packages = [{ id: "ooa.excel", name: "Excel", version: "1.0.0", actions: [{ id: "open", name: "Open workbook" }] }];

describe("steps view", () => {
  it("numbers steps in the order they run and heads each block part", () => {
    const rows = stepRows([
      { id: "a", action: "ooa.excel/open" },
      { id: "t", action: "core/try", children: [{ id: "b", action: "core/log" }], catch: [{ children: [{ id: "c", action: "core/log" }] }], finally: [{ id: "d", action: "core/log" }] },
      { id: "i", action: "core/if", children: [{ id: "e", action: "core/log" }], else: [{ id: "f", action: "core/log" }] },
    ]);
    expect(rows.map((r) => r.kind === "step" ? `${r.n}:${r.step.id}@${r.depth}` : `[${r.label}]@${r.depth}`)).toEqual([
      "1:a@0", "2:t@0", "3:b@1", "[Catch (any error)]@1", "4:c@1", "[Finally (always)]@1", "5:d@1", "6:i@0", "7:e@1", "[Else]@1", "8:f@1",
    ]);
  });

  it("closes If, Loop, While, Try and Switch with an End row when asked, and hides an empty Else (Phase 2.2)", () => {
    const steps = [
      { id: "i", action: "core/if", children: [{ id: "a", action: "core/log" }], else: [] },
      { id: "w", action: "core/loop", args: { iterator: "while" }, children: [{ id: "t", action: "core/try", children: [{ id: "b", action: "core/log" }], catch: [{ children: [] }] }] },
      { id: "l", action: "core/loop", children: [] },
      { id: "s", action: "core/switch", cases: [{ values: ["x"], children: [] }] },
      { id: "g", action: "core/step", children: [{ id: "c", action: "core/log" }] },
    ];
    const show = (rows: ReturnType<typeof stepRows>) => rows.map((r) => r.kind === "step" ? `${r.n}:${r.step.id}@${r.depth}` : r.kind === "end" ? `<${r.label} of ${r.n}>@${r.depth}` : `[${r.label}]@${r.depth}`);
    expect(show(stepRows(steps, new Set(), 0, [], { ends: true }))).toEqual([
      "1:i@0", "2:a@1", "<End If of 1>@0",   // the empty Else is not drawn
      "3:w@0", "4:t@1", "5:b@2", "[Catch (any error)]@2", "<End Try of 4>@1", "<End While of 3>@0",
      "6:l@0", "<End Loop of 6>@0",
      "7:s@0", "[Case “x”]@1", "<End Switch of 7>@0",
      "8:g@0", "9:c@1",   // a step group has no End row
    ]);
    // without ends (the console's read-only view) there are none; an Else asked for is drawn while empty; a folded block has no End
    expect(show(stepRows(steps.slice(0, 1)))).toEqual(["1:i@0", "2:a@1"]);
    expect(show(stepRows(steps.slice(0, 1), new Set(), 0, [], { ends: true, showElse: new Set(["i"]) }))).toEqual(["1:i@0", "2:a@1", "[Else]@1", "<End If of 1>@0"]);
    expect(show(stepRows(steps.slice(0, 1), new Set(["i"]), 0, [], { ends: true }))).toEqual(["1:i@0"]);
  });

  it("gives a step's summary in parts for the pills, the same words as the text (Phase 2.2)", () => {
    const open = { id: "x", action: "ooa.excel/open", args: { path: "$workbook", sheet: "", password: { source: "credential", name: "xl" } }, out: { table: "invoices" } };
    expect(summaryParts(open)).toEqual([{ name: "path", value: "$workbook" }, { name: "password", value: "credential xl" }, { value: "→ $invoices", out: true }]);
    expect(summarize(open)).toBe("path: $workbook · password: credential xl · → $invoices");
    expect(summaryParts({ id: "i", action: "core/if", args: { condition: { op: "empty", left: "$order" } } })).toEqual([{ value: "$order is empty" }]);
    expect(summaryParts({ id: "x", action: "core/log", note: "Say hello", args: { message: "hi" } })).toEqual([{ value: "Say hello" }]);
    expect(summaryParts({ id: "x", action: "core/log" })).toEqual([]);
  });

  it("names actions in plain words and marks them by toolkit", () => {
    expect(describeAction("ooa.excel/open", packages)).toMatchObject({ name: "Open workbook", toolkit: "Excel", mark: { icon: "sheet" } });
    expect(describeAction("core/if", packages)).toMatchObject({ name: "If", toolkit: "Flow" });
    expect(describeAction("ooa.unknown/do_thing", packages).name).toBe("do thing");
    expect(toolkitMark("ooa.outlook").icon).toBe("mail");
    expect(toolkitMark("ooa.exchange").icon).toBe("mail");
    expect(toolkitMark("ooa.genai").icon).toBe("stars");
    // one colour and symbol per toolkit (16 Nov 2026): Aa for text, 123 for numbers, a table for data tables ...
    expect(toolkitMark("ooa.datatable")).toEqual({ color: "#15803d", icon: "table" });
    expect(toolkitMark("ooa.string")).toEqual({ color: "#1d4ed8", icon: "textAa" });
    expect(toolkitMark("ooa.number").icon).toBe("text123");
    expect(toolkitMark("ooa.servicenow")).toEqual({ color: "#0e7490", icon: "cloud" });
    expect(toolkitMark("ooa.something_new").color).toBe("#334155");
  });

  it("summarises a step's settings and outputs", () => {
    expect(summarize({ id: "x", action: "ooa.excel/open", args: { path: "$workbook", sheet: "" }, out: { table: "invoices" } })).toBe("path: $workbook · → $invoices");
    expect(summarize({ id: "x", action: "core/log", note: "Say hello" })).toBe("Say hello");
    expect(summarize({ id: "x", action: "core/set_many", args: { assignments: [{ variable: "n", value: 0 }, { variable: "t", value: { expr: "$n + 1" } }] } }))
      .toBe("$n$ = 0 · $t$ = $n + 1");
  });

  it("writes conditions and values in plain words, as Classic Studio does", () => {
    expect(conditionText({ op: "empty", left: "$order" })).toBe("$order is empty");
    expect(conditionText({ all: [{ op: "le", left: "$days", right: 30 }, { op: "eq", left: "$status", right: "open" }] }))
      .toBe("$days is less than or equal to 30 and $status equals “open”");
    expect(conditionText({ op: "eq", left: "$ok", right: true })).toBe("$ok is true");
    expect(plainValue({ expr: "toString(round($total, 2))" })).toBe("round($total, 2)");
    expect(plainValue({ source: "credential", name: "sap/password" })).toBe("credential sap/password");
    expect(plainValue({ $binary: "iVBO".repeat(500), mime: "image/png", width: 3, height: 2 })).toBe("Image 3x2");
    expect(plainValue({ $binary: "aGk=", mime: "application/octet-stream" })).toBe("Binary 2 bytes");
    expect(summarize({ id: "i", action: "core/if", args: { condition: { op: "gt", left: "$days", right: "$policy.window_days" } } }))
      .toBe("$days is greater than $policy.window_days");
  });

  it("shows item names without the file ending that marks their type", () => {
    expect(displayName({ name: "Invoice intake.flow.json", path: "", type: "bot" })).toBe("Invoice intake");
    expect(displayName({ name: "Approve.process.json", path: "", type: "process" })).toBe("Approve");
    expect(displayName({ name: "Check.form.json", path: "", type: "form" })).toBe("Check");
    expect(displayName({ name: "Invoice.doc.json", path: "", type: "document" })).toBe("Invoice");
    expect(displayName({ name: "clean.py", path: "", type: "script" })).toBe("clean.py");
  });
});
