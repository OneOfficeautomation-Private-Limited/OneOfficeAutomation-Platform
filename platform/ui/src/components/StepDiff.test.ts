import { describe, expect, it } from "vitest";
import { changedOnly, changeOutline, diffFlows, diffSummary, firstOutline, type DiffFlow, type DiffRow } from "./StepDiff";

const step = (id: string, action = "core/log", args: Record<string, unknown> = {}, more: Record<string, unknown> = {}) => ({ id, action, args, ...more });
const flow = (steps: DiffFlow["steps"], more: Partial<DiffFlow> = {}): DiffFlow => ({ kind: "agent", id: "a1", name: "Invoices", steps, ...more });
const stepRow = (rows: DiffRow[], key: string) => rows.find((r) => r.kind === "step" && r.key === key) as Extract<DiffRow, { kind: "step" }> | undefined;

describe("diffFlows (Phase 2.9)", () => {
  it("finds added, removed and changed steps by id, each changed input with old and new", () => {
    const a = flow([step("s1", "core/log", { message: "hi" }), step("s2"), step("s3")]);
    const b = flow([step("s1", "core/log", { message: "hello", level: "info" }), step("s3"), step("s4")]);
    const d = diffFlows(a, b);
    expect(d.counts).toEqual({ added: 1, removed: 1, moved: 0, changed: 1 });
    expect(stepRow(d.rows, "b:s1")!.changes).toEqual([
      { field: "args.message", label: "message", before: "hi", after: "hello" },
      { field: "args.level", label: "level", before: undefined, after: "info" }]);
    expect(stepRow(d.rows, "b:s4")!.status).toBe("added");
    // the removed step is put back where it was: after s1, before s3
    expect(d.rows.map((r) => r.key)).toEqual(["b:s1", "a:s2", "b:s3", "b:s4"]);
    expect(stepRow(d.rows, "a:s2")!.status).toBe("removed");
  });

  it("finds steps moved within their list and into another block, and keeps the rest in place", () => {
    const a = flow([step("s1"), step("s2"), step("s3"), step("if", "core/if", {}, { children: [step("s4")] })]);
    const b = flow([step("s3"), step("s1"), step("s2"), step("if", "core/if", {}, { children: [step("s4")], else: [step("s1x")] })]);
    const moved = diffFlows(a, b);
    expect(stepRow(moved.rows, "b:s3")!.moved).toMatch(/Moved within its list/);
    expect(stepRow(moved.rows, "b:s1")!.moved).toBeNull();

    const c = flow([step("s1"), step("if", "core/if", {}, { children: [step("s4")], else: [step("s2")] })]);
    const d = diffFlows(a, c);
    expect(stepRow(d.rows, "b:s2")!.moved).toBe("Moved from the top level");
    expect(stepRow(d.rows, "b:if")!.changes.map((x) => x.label)).toEqual(["Has Else"]);
    expect(d.rows.find((r) => r.kind === "section" && r.label === "Else")).toBeTruthy();
    expect(d.counts.removed).toBe(1);   // s3
  });

  it("compares nested steps, block parts and steps taken away with their part", () => {
    const a = flow([step("t", "core/try", {}, { children: [step("s1")], catch: [{ codes: ["*"], children: [step("s2", "core/log", { message: "x" })] }], finally: [step("s3")] })]);
    const b = flow([step("t", "core/try", {}, { children: [step("s1")], catch: [{ codes: ["FILE.*"], children: [step("s2", "core/log", { message: "y" })] }] })]);
    const d = diffFlows(a, b);
    expect(stepRow(d.rows, "b:t")!.changes.map((x) => x.label)).toEqual(["Catch settings", "Has Finally"]);
    expect(stepRow(d.rows, "b:s2")!.changes[0]).toMatchObject({ before: "x", after: "y" });
    expect(stepRow(d.rows, "b:s2")!.depth).toBe(2);   // under the Catch heading of t
    expect(d.rows.find((r) => r.kind === "section" && r.label === "Finally (taken away)")).toBeTruthy();
    expect(stepRow(d.rows, "a:s3")!.status).toBe("removed");
  });

  it("leaves out the ui block, and lists variables and settings that changed", () => {
    const a = flow([step("s1")], { ui: { breakpoints: ["s1"], collapsed: [] }, description: "Old",
      variables: [{ name: "total", type: "Number" }, { name: "gone", type: "String" }] });
    const b = flow([step("s1")], { ui: { breakpoints: [] }, description: "New",
      variables: [{ name: "total", type: "Number", direction: "output" }, { name: "vendor", type: "String", direction: "input" }] });
    const d = diffFlows(a, b);
    expect(d.counts).toEqual({ added: 0, removed: 0, moved: 0, changed: 0 });
    expect(d.settings).toEqual([{ field: "description", label: "Description", before: "Old", after: "New" }]);
    expect(d.variables).toEqual([
      { name: "total", status: "changed", changes: [{ field: "direction", label: "Direction", before: undefined, after: "output" }] },
      { name: "vendor", status: "added", changes: [] }, { name: "gone", status: "removed", changes: [] }]);
    expect(diffFlows(flow([step("s1")], { ui: { x: 1 } }), flow([step("s1")])).settings).toEqual([]);
    // the summary says what happened to each variable, not "changed" for all
    expect(diffSummary(d)).toBe("Steps: no change · Variables: 1 added, 1 removed, 1 changed · Settings: 1 changed");
    expect(diffSummary(diffFlows(a, a))).toBe("No differences in steps, variables or settings.");
  });

  it("compares the error handler and subflows as their own lists", () => {
    const a = flow([step("s1")], { subflows: [{ name: "Tidy", steps: [step("u1")] }] });
    const b = flow([step("s1")], { onError: { steps: [step("e1")] }, subflows: [{ name: "Tidy", steps: [step("u1", "core/log", { message: "x" })] }] });
    const d = diffFlows(a, b);
    expect(d.rows.map((r) => r.kind === "section" ? "§" + r.label : r.key)).toEqual(["b:s1", "§Error handler (new)", "b:e1", "§Subflow Tidy", "b:u1"]);
    expect(stepRow(d.rows, "b:e1")!.n).toBe(2);   // numbered on from the main steps, as the runner does
    expect(stepRow(d.rows, "b:u1")!.n).toBe(1);
  });

  it("Changes only keeps changed rows and the blocks they sit in", () => {
    const a = flow([step("s1"), step("if", "core/if", {}, { children: [step("s2"), step("s3", "core/log", { message: "a" })] })]);
    const b = flow([step("s1"), step("if", "core/if", {}, { children: [step("s2"), step("s3", "core/log", { message: "b" })] })]);
    expect(changedOnly(diffFlows(a, b).rows).map((r) => r.key)).toEqual(["b:if", "b:s3"]);
    expect(changedOnly(diffFlows(a, a).rows)).toEqual([]);
  });
});

describe("change outline for Suggest (Phase 4.4)", () => {
  const nameOf = (action: string) => ({ "core/log": "Log message", "core/if": "If", "ooa.email/send": "Send email" } as Record<string, string>)[action] ?? action;

  it("says what changed by names, commands and field names, never values", () => {
    const a = flow([step("s1", "ooa.email/send", { to: "old@example.com", subject: "Invoice 4711" }), step("s2", "core/log", { message: "secret-a" }),
      step("s3", "core/log", { message: "kept" })], { description: "Old text", variables: [{ name: "total", type: "Number", direction: "local", default: 12 }] });
    const b = flow([step("s3", "core/log", { message: "kept" }), step("s1", "ooa.email/send", { to: "new@example.com", subject: "Invoice 4711" }, { note: "private note" }),
      step("if", "core/if", { condition: { op: "eq", left: "$total", right: 99 } }, { children: [step("s4", "core/log", { message: "secret-b" })] })],
      { description: "New text", variables: [{ name: "total", type: "Number", direction: "local", default: 13 }, { name: "vendor", type: "String", direction: "input" }] });
    const o = changeOutline(diffFlows(a, b), nameOf);
    expect(o.steps).toEqual([
      { change: "changed", name: "Send email", action: "ooa.email/send", fields: ["to", "Note"] },
      { change: "removed", name: "Log message", action: "core/log" },   // where it was, as the diff shows it
      { change: "added", name: "If", action: "core/if" },
      { change: "added", name: "Log message", action: "core/log" }]);
    expect(o.variables).toEqual([{ change: "changed", name: "total", fields: ["Default"] }, { change: "added", name: "vendor" }]);
    expect(o.settings).toEqual(["Description"]);
    const text = JSON.stringify(o);
    for (const value of ["old@example.com", "new@example.com", "4711", "secret-a", "secret-b", "private note", "99", "12", "13", "Old text", "New text"])
      expect(text).not.toContain(value);
  });

  it("lists a new agent's steps in order, with what is inside blocks, and its variables by name", () => {
    const f = flow([step("s1", "ooa.email/send", { to: "x@example.com" }), step("if", "core/if", {}, { children: [step("s2", "core/log", { message: "hi" })] })],
      { variables: [{ name: "total", type: "Number", direction: "output", default: 5 }], subflows: [{ name: "Tidy", steps: [step("u1")] }] });
    const o = firstOutline(f, nameOf);
    expect(o.steps.map((s) => s.name)).toEqual(["Send email", "If", "Log message", "Log message"]);
    expect(o.steps.every((s) => s.change === "added")).toBe(true);
    expect(o.variables).toEqual([{ change: "added", name: "total" }]);
    expect(JSON.stringify(o)).not.toContain("x@example.com");
  });
});
