import { describe, expect, it } from "vitest";
import type { Flow, PackageManifest } from "../api/client";
import {
  addStep, duplicateStep, fieldOrder, locate, moveStep, newStep, nextId, parseLoose, putVariable, removeStep, removeVariable,
  setArg, setOut, toggleDisabled, insertAt, moveTo, removeSteps, toggleDisabledMany, duplicateSteps,
  addBranch, copySteps, moveManyTo, moveSelection, pasteSteps, readClip, removeBranch, sectionKey, setFolded, spotFor, START, topSteps,
  moveCase, setCaseValues,
  addTransition, labelsInScope, moveState, moveTransition, renameState, setStateFinal, setTransition,
  addOnError, findStep, inHandler, ON_ERROR, removeOnError, setOnError, insertOrAdd,
} from "./flowEdit";
import { agentRows, stepRows } from "./toolkits";
import { replaceInSteps } from "./flowEdit";

const packages: PackageManifest[] = [
  { id: "core", name: "Core", version: "1", actions: [
    { id: "loop", name: "Loop", inputs: { properties: { iterator: {}, over: {}, as: {} } } },
    { id: "if", name: "If", inputs: { properties: { condition: {} } } },
    { id: "try", name: "Try", inputs: { properties: {} } },
    { id: "throw", name: "Raise an error", inputs: { properties: { code: {}, message: {} } } },
    { id: "log", name: "Write to log", inputs: { properties: { message: { examples: ["Hello"] } }, required: ["message"] } }] },
  { id: "ooa.excel", name: "Excel", version: "1", actions: [
    { id: "open", name: "Open workbook", inputs: { properties: { path: {}, session: {}, password: {} }, required: ["path"] },
      "x-ooa-panel": { main: ["path", "(Sign in: password)"], more: ["session"] } }] },
];

const flow = (): Flow => ({ kind: "TaskBot", id: "a", name: "A", steps: [
  { id: "s1", action: "ooa.excel/open", args: { path: "$wb" } },
  { id: "s2", action: "core/loop", args: { iterator: "list" }, children: [{ id: "s3", action: "core/log" }] },
  { id: "s4", action: "core/log" },
] });

describe("editing an agent", () => {
  it("builds new steps as Classic Studio does", () => {
    expect(newStep("core/log", flow(), packages)).toEqual({ id: "s5", action: "core/log", args: { message: "Hello" } });
    expect(newStep("core/loop", flow(), packages)).toEqual({ id: "s5", action: "core/loop", args: { iterator: "list" }, children: [] });
    expect(newStep("core/if", flow(), packages)).toMatchObject({ children: [], else: [] });
    expect(newStep("core/try", flow(), packages)).toMatchObject({ children: [], catch: [{ codes: [], children: [] }] });
    expect(newStep("core/throw", flow(), packages).args).toEqual({ code: "BUSINESS.ERROR" });
    expect(nextId({ ...flow(), steps: [] })).toBe("s1");
  });

  it("adds after the selected step, inside a selected block, or at the end; never changes the original", () => {
    const f = flow();
    const step = { id: "s9", action: "core/log" };
    expect(addStep(f, "s1", step).steps.map((s) => s.id)).toEqual(["s1", "s9", "s2", "s4"]);
    expect(addStep(f, "s2", step).steps[1].children!.map((s) => s.id)).toEqual(["s3", "s9"]);
    expect(addStep(f, "s3", step).steps[1].children!.map((s) => s.id)).toEqual(["s3", "s9"]);
    expect(addStep(f, null, step).steps.map((s) => s.id)).toEqual(["s1", "s2", "s4", "s9"]);
    expect(f.steps.map((s) => s.id)).toEqual(["s1", "s2", "s4"]);
  });

  it("removes, moves within its list, duplicates with new ids, and switches steps off", () => {
    const f = flow();
    expect(removeStep(f, "s3").steps[1].children).toEqual([]);
    expect(moveStep(f, "s4", -1).steps.map((s) => s.id)).toEqual(["s1", "s4", "s2"]);
    expect(moveStep(f, "s1", -1)).toBe(f);   // already first
    const d = duplicateStep(f, "s2");
    expect(d.id).toBe("s5");
    expect(d.flow.steps.map((s) => s.id)).toEqual(["s1", "s2", "s5", "s4"]);
    expect(d.flow.steps[2].children![0].id).toBe("s6");
    expect(locate(toggleDisabled(f, "s4").steps, "s4")!.step.disabled).toBe(true);
    expect(locate(toggleDisabled(toggleDisabled(f, "s4"), "s4").steps, "s4")!.step.disabled).toBeUndefined();
  });

  it("sets and clears inputs and outputs", () => {
    let f = setArg(flow(), "s1", "session", "xl");
    expect(f.steps[0].args).toEqual({ path: "$wb", session: "xl" });
    f = setArg(setArg(f, "s1", "path", undefined), "s1", "session", undefined);
    expect(f.steps[0].args).toBeUndefined();
    f = setOut(flow(), "s1", "table", "$rows");
    expect(f.steps[0].out).toEqual({ table: "rows" });
    expect(setOut(f, "s1", "table", " ").steps[0].out).toBeUndefined();
  });

  it("adds, renames and removes variables, refusing bad or taken names", () => {
    let f = putVariable(flow(), { name: "total", type: "Number", direction: "output" });
    expect(f.variables).toEqual([{ name: "total", type: "Number", direction: "output" }]);
    f = putVariable(f, { name: "sum", type: "Number" }, "total");
    expect(f.variables!.map((v) => v.name)).toEqual(["sum"]);
    expect(() => putVariable(f, { name: "2nd", type: "String" })).toThrow(/starts with a letter/);
    expect(() => putVariable(f, { name: "sum", type: "String" })).toThrow(/already/);
    expect(removeVariable(f, "sum").variables).toEqual([]);
  });

  it("reads field text as Classic Studio does, and orders fields by the panel layout", () => {
    expect(parseLoose("")).toBeUndefined();
    expect(parseLoose("42")).toBe(42);
    expect(parseLoose("true")).toBe(true);
    expect(parseLoose('{"a":1}')).toEqual({ a: 1 });
    expect(parseLoose("$total")).toBe("$total");
    expect(parseLoose("12 apples")).toBe("12 apples");
    expect(fieldOrder(packages[1].actions[0])).toEqual({ main: ["path", "password"], more: ["session"], groups: [] });
    // X2: a choice and a tick box count where they stand (they read as "[object Object]" before, so their fields went to More)
    const grouped = fieldOrder({ id: "x", name: "x", inputs: { properties: { value: {}, standard: {}, pattern: {}, zone: {}, locale: {} } },
      "x-ooa-panel": { main: ["value", { choice: "Format", options: [{ label: "Standard", fields: ["standard"] }, { label: "Own", fields: ["pattern"] }] }, { tick: "In a zone", fields: ["zone"] }], more: ["locale"] } });
    expect(grouped.main).toEqual(["value", "standard", "pattern", "zone"]);
    expect(grouped.more).toEqual(["locale"]);
    expect(grouped.groups.length).toBe(2);
  });

  it("moves by drag and drop: before, after, inside a block; never into itself", () => {
    const f = flow();
    expect(moveTo(f, "s4", "s1", "before").steps.map((s) => s.id)).toEqual(["s4", "s1", "s2"]);
    expect(moveTo(f, "s1", "s3", "after").steps[0].children!.map((s) => s.id)).toEqual(["s3", "s1"]);
    expect(moveTo(f, "s4", "s2", "inside").steps[1].children!.map((s) => s.id)).toEqual(["s3", "s4"]);
    expect(moveTo(f, "s3", "s4", "after").steps.map((s) => s.id)).toEqual(["s1", "s2", "s4", "s3"]);   // out of the loop
    expect(moveTo(f, "s2", "s3", "after")).toBe(f);   // a loop cannot go inside itself
    expect(moveTo(f, "s1", "s4", "inside")).toBe(f);  // a log is not a block
    expect(insertAt(f, { id: "s9", action: "core/log" }, "s2", "inside").steps[1].children!.map((s) => s.id)).toEqual(["s3", "s9"]);
    expect(insertAt(f, { id: "s9", action: "core/log" }, null, "after").steps.map((s) => s.id)).toEqual(["s1", "s2", "s4", "s9"]);
    // the "+" between two steps (Phase 1.3): before the lower step, at its depth; a block above it does not take the step
    expect(insertOrAdd(f, { id: "s9", action: "core/log" }, "s4", "before", ["s2"]).steps.map((s) => s.id)).toEqual(["s1", "s2", "s9", "s4"]);
    expect(insertOrAdd(f, { id: "s9", action: "core/log" }, "s3", "before", []).steps[1].children!.map((s) => s.id)).toEqual(["s9", "s3"]);
    // Ctrl+Alt+A on a block: after it, not inside it
    expect(insertOrAdd(f, { id: "s9", action: "core/log" }, "s2", "after", ["s2"]).steps.map((s) => s.id)).toEqual(["s1", "s2", "s9", "s4"]);
    // the place is gone: after the selection, as a click in Actions
    expect(insertOrAdd(f, { id: "s9", action: "core/log" }, "gone", "before", ["s1"]).steps.map((s) => s.id)).toEqual(["s1", "s9", "s2", "s4"]);
  });

  it("deletes, switches off and duplicates several steps at once", () => {
    const f = flow();
    expect(removeSteps(f, ["s1", "s3"]).steps.map((s) => s.id)).toEqual(["s2", "s4"]);
    expect(removeSteps(f, ["s2", "s3"]).steps.map((s) => s.id)).toEqual(["s1", "s4"]);   // s3 went with its loop
    const off = toggleDisabledMany(f, ["s1", "s4"]);
    expect([off.steps[0].disabled, off.steps[2].disabled]).toEqual([true, true]);
    expect(toggleDisabledMany(off, ["s1", "s4"]).steps[0].disabled).toBeUndefined();
    const mixed = toggleDisabledMany(toggleDisabled(f, "s1"), ["s1", "s4"]);   // not all off: all go off
    expect([mixed.steps[0].disabled, mixed.steps[2].disabled]).toEqual([true, true]);
    const d = duplicateSteps(f, ["s1", "s4"]);
    expect(d.flow.steps.map((s) => s.id)).toEqual(["s1", "s5", "s2", "s4", "s6"]);
    expect(d.ids).toEqual(["s5", "s6"]);
  });
});

describe("E1 step editing", () => {
  it("copies steps with the variables they use and pastes them with new ids", () => {
    const f = { ...flow(), variables: [{ name: "wb", type: "File" }, { name: "other", type: "String" }] };
    const clip = copySteps(f, ["s3", "s2", "s1"])!;   // s3 is inside s2: it goes with it
    expect(clip.steps.map((s) => s.id)).toEqual(["s1", "s2"]);
    expect(clip.variables.map((v) => v.name)).toEqual(["wb"]);
    const p = pasteSteps(flow(), clip, spotFor(flow(), ["s4"], false));
    expect(p.flow.steps.map((s) => s.id)).toEqual(["s1", "s2", "s4", "s5", "s6"]);
    expect(p.flow.steps[4].children![0].id).toBe("s7");
    expect(p.flow.variables).toEqual([{ name: "wb", type: "File" }]);
    expect(readClip(JSON.stringify({ ooaSteps: clip }))).toEqual(clip);
    expect(readClip("plain text")).toBeNull();
  });

  it("finds where new steps go: Start, a block part, after a block or inside it", () => {
    const f = flow();
    expect(spotFor(f, [START])).toEqual({ id: null, where: "before" });
    expect(spotFor(f, [sectionKey("s2", "children")])).toEqual({ id: "s2", where: "inside", part: "children" });
    expect(spotFor(f, ["s2"])).toEqual({ id: "s2", where: "inside", part: "children" });
    expect(spotFor(f, ["s2"], false)).toEqual({ id: "s2", where: "after" });
    expect(spotFor(f, [])).toEqual({ id: null, where: "after" });
    expect(addStep(f, [START], { id: "s9", action: "core/log" }).steps[0].id).toBe("s9");
  });

  it("moves a selection together, up and down and by drag", () => {
    const f = flow();
    expect(moveSelection(f, ["s2", "s4"], -1).steps.map((s) => s.id)).toEqual(["s2", "s4", "s1"]);
    expect(moveSelection(f, ["s1", "s2"], -1)).toBe(f);   // already at the top
    expect(moveManyTo(f, ["s4", "s1"], "s2", "inside").steps[0].children!.map((s) => s.id)).toEqual(["s3", "s1", "s4"]);
    expect(moveManyTo(f, ["s2"], "s3", "after")).toBe(f);   // not into itself
    expect(topSteps(f, ["s3", "s2"]).map((s) => s.id)).toEqual(["s2"]);
  });

  it("adds and removes block parts; a Try keeps a Catch or a Finally", () => {
    const f: Flow = { kind: "TaskBot", id: "a", name: "A", steps: [{ id: "t", action: "core/try", children: [], catch: [{ codes: [], children: [] }] }] };
    const fin = addBranch(f, "t", "finally");
    expect(fin.part).toBe("finally");
    const noCatch = removeBranch(fin.flow, "t", "catch:0");
    expect(noCatch.steps[0].catch).toBeUndefined();
    expect(removeBranch(noCatch, "t", "finally")).toBe(noCatch);   // the last part stays
    const iff: Flow = { kind: "TaskBot", id: "a", name: "A", steps: [{ id: "i", action: "core/if", children: [], else: [] }] };
    const ei = addBranch(iff, "i", "elseIf");
    expect(ei.part).toBe("elseIf:0");
    // the empty Else is not drawn (Phase 2.2) unless asked for
    expect(stepRows(ei.flow.steps).flatMap((r) => r.kind === "section" ? [r.label] : [])).toEqual(["Else if (no condition)"]);
    expect(stepRows(ei.flow.steps, new Set(), 0, [], { showElse: new Set(["i"]) }).flatMap((r) => r.kind === "section" ? [r.label] : [])).toEqual(["Else if (no condition)", "Else"]);
  });

  it("keeps folded blocks in the ui section and still counts their lines", () => {
    const f = setFolded(flow(), ["s2"], true);
    expect(f.ui).toEqual({ collapsed: ["s2"] });
    const rows = stepRows(f.steps, new Set(["s2"]));
    expect(rows.map((r) => r.kind === "step" ? r.n + (r.folded ? "+" + r.hidden : "") : "-")).toEqual(["1", "2+1", "4"]);
    expect(setFolded(f, ["s2"], false).ui).toBeUndefined();
  });
});

describe("find and replace (Ctrl+H)", () => {
  const f: Flow = { kind: "TaskBot", id: "b", name: "B", steps: [
    { id: "s1", action: "core/log", args: { message: "Invoice from Acme" }, note: "Acme log" },
    { id: "s2", action: "core/if", args: { condition: "$vendor == 'acme'" }, children: [{ id: "s3", action: "core/log", args: { message: "ACME again", list: ["acme", 2] } }],
      else: [{ id: "s4", action: "core/log", args: { message: "not acme" } }] }] };

  it("replaces in settings, names and the steps inside blocks, never ids or actions", () => {
    const r = replaceInSteps(f, "acme", "Globex", false);
    expect(r.count).toBe(6);
    expect(r.flow.steps[0]).toEqual({ id: "s1", action: "core/log", args: { message: "Invoice from Globex" }, note: "Globex log" });
    expect(r.flow.steps[1].children![0].args).toEqual({ message: "Globex again", list: ["Globex", 2] });
    expect(r.flow.steps[1].else![0].args!.message).toBe("not Globex");
    expect(replaceInSteps(f, "core", "x", false).flow.steps[0].action).toBe("core/log");
  });

  it("matches case when asked, and only in the selected steps and the steps inside them", () => {
    expect(replaceInSteps(f, "acme", "x", true).count).toBe(3);
    const only = replaceInSteps(f, "acme", "x", false, ["s2"]);
    expect(only.count).toBe(4);
    expect(only.flow.steps[0].args!.message).toBe("Invoice from Acme");
    expect(replaceInSteps(f, "a.c", "x", false).count).toBe(0);   // the words, not a pattern
    expect(replaceInSteps(f, "nothing", "x", false).flow).toBe(f);
  });
});

describe("Switch", () => {
  const sw = (): Flow => ({ kind: "TaskBot", id: "w", name: "W", steps: [
    { id: "s1", action: "core/switch", args: { value: "$status" }, cases: [
      { values: ["new", 1], children: [{ id: "s2", action: "core/log", args: { message: "new" } }] },
      { values: ["done"], children: [] }],
      default: [{ id: "s3", action: "core/log", args: { message: "other" } }] },
    { id: "s4", action: "core/log", args: { message: "end" } }] });

  it("starts with one case and a default, and holds no children", () => {
    const s = newStep("core/switch", sw(), packages);
    expect(s.cases).toEqual([{ values: [], children: [] }]);
    expect(s.default).toEqual([]);
    expect(s.children).toBeUndefined();
  });

  it("finds, numbers and shows the steps in cases and default", () => {
    const f = sw();
    expect(locate(f.steps, "s3")?.step.args).toEqual({ message: "other" });
    expect(stepRows(f.steps).map((r) => r.kind === "step" ? String(r.n) : r.label))
      .toEqual(["1", "Case “new”, 1", "2", "Case “done”", "Default (no case matched)", "3", "4"]);
    expect(nextId(f)).toBe("s5");
  });

  it("puts a step clicked on a selected Switch in its first case, and a drop inside it there too", () => {
    const f = sw();
    expect(spotFor(f, ["s1"])).toEqual({ id: "s1", where: "inside", part: "cases:0" });
    expect(addStep(f, ["s1"], { id: "s9", action: "core/log" }).steps[0].cases![0].children!.map((s) => s.id)).toEqual(["s2", "s9"]);
    expect(moveTo(f, "s4", "s1", "inside").steps[0].cases![0].children!.map((s) => s.id)).toEqual(["s2", "s4"]);
    expect(addStep(f, [sectionKey("s1", "default")], { id: "s9", action: "core/log" }).steps[0].default!.map((s) => s.id)).toEqual(["s3", "s9"]);
  });

  it("adds, removes and reorders cases; keeps at least one; sets values", () => {
    const f = sw();
    const added = addBranch(f, "s1", "cases");
    expect(added.part).toBe("cases:2");
    expect(added.flow.steps[0].cases![2]).toEqual({ values: [], children: [] });
    const one = removeBranch(removeBranch(f, "s1", "cases:0"), "s1", "default");
    expect(one.steps[0].cases!.map((c) => c.values)).toEqual([["done"]]);
    expect(one.steps[0].default).toBeUndefined();
    expect(removeBranch(one, "s1", "cases:0")).toBe(one);   // the last case stays
    expect(addBranch(one, "s1", "default").part).toBe("default");
    const moved = moveCase(f, "s1", 0, 1);
    expect(moved.part).toBe("cases:1");
    expect(moved.flow.steps[0].cases!.map((c) => c.values)).toEqual([["done"], ["new", 1]]);
    expect(moveCase(f, "s1", 0, -1).flow).toBe(f);
    expect(setCaseValues(f, "s1", 1, ["done", "", "closed"]).steps[0].cases![1].values).toEqual(["done", "closed"]);
  });

  it("copies with new ids and replaces text in case values and their steps, not in the structure", () => {
    const f = sw();
    expect(duplicateStep(f, "s1").flow.steps[1].cases![0].children![0].id).toBe("s6");
    const r = replaceInSteps(f, "new", "fresh", true);
    expect(r.count).toBe(2);
    expect(r.flow.steps[0].cases![0]).toMatchObject({ values: ["fresh", 1], children: [{ args: { message: "fresh" } }] });
  });
});

describe("State machine", () => {
  const sm = (): Flow => ({ kind: "TaskBot", id: "w", name: "W", variables: [{ name: "amount", type: "Number" }], steps: [
    { id: "s1", action: "core/state_machine", states: [
      { name: "Waiting", entry: [{ id: "s2", action: "core/log", args: { message: "waiting" } }], transitions: [
        { to: "Approved", when: "$amount <= 1000", steps: [{ id: "s3", action: "core/log", args: { message: "approve" } }] },
        { to: "Rejected", steps: [] }] },
      { name: "Approved", entry: [], transitions: [{ to: "Paid" }] },
      { name: "Rejected", final: true, entry: [{ id: "s4", action: "core/log", args: { message: "no" } }] },
      { name: "Paid", final: true, entry: [] }] },
    { id: "s5", action: "core/log", args: { message: "end" } }] });

  it("starts with a start state that moves to a final one, and holds no children", () => {
    const s = newStep("core/state_machine", sm(), packages);
    expect(s.states).toEqual([{ name: "Start", entry: [], transitions: [{ to: "Done", steps: [] }] }, { name: "Done", final: true, entry: [] }]);
    expect(s.children).toBeUndefined();
  });

  it("numbers the steps in states and transitions as the runner does, with a heading for each", () => {
    const f = sm();
    expect(stepRows(f.steps).map((r) => r.kind === "step" ? String(r.n) : r.label)).toEqual([
      "1", "State Waiting (start)", "2", "→ Approved when $amount <= 1000", "3", "→ Rejected otherwise",
      "State Approved", "→ Paid (always)", "State Rejected (final)", "4", "State Paid (final)", "5"]);
    expect(locate(f.steps, "s4")?.step.args).toEqual({ message: "no" });
    expect(nextId(f)).toBe("s6");
    expect(stepRows(setArg(f, "s1", "initial", "Approved").steps).filter((r) => r.kind === "section").map((r) => r.kind === "section" && r.label)[0]).toBe("State Waiting");
  });

  it("puts a step clicked on a selected State machine in its first state, and in a selected transition", () => {
    const f = sm();
    expect(spotFor(f, ["s1"])).toEqual({ id: "s1", where: "inside", part: "entry:0" });
    expect(addStep(f, ["s1"], { id: "s9", action: "core/log" }).steps[0].states![0].entry!.map((s) => s.id)).toEqual(["s2", "s9"]);
    expect(addStep(f, [sectionKey("s1", "trans:1:0")], { id: "s9", action: "core/log" }).steps[0].states![1].transitions![0].steps!.map((s) => s.id)).toEqual(["s9"]);
    expect(moveTo(f, "s5", "s1", "inside", "trans:0:1").steps[0].states![0].transitions![1].steps!.map((s) => s.id)).toEqual(["s5"]);
  });

  it("adds, renames, moves and removes states; a rename follows into transitions and the start setting", () => {
    const f = sm();
    const added = addBranch(f, "s1", "states");
    expect(added.part).toBe("entry:4");
    expect(added.flow.steps[0].states![4]).toEqual({ name: "State 5", entry: [], transitions: [] });
    const renamed = renameState(setArg(f, "s1", "initial", "Approved"), "s1", 1, "OK");
    expect(renamed.steps[0].states![0].transitions![0].to).toBe("OK");
    expect(renamed.steps[0].args).toEqual({ initial: "OK" });
    expect(() => renameState(f, "s1", 1, "Paid")).toThrow(/already a state/);
    expect(() => renameState(f, "s1", 1, "a/b")).toThrow(/letters, digits/);
    expect(moveState(f, "s1", 0, 1).flow.steps[0].states!.map((s) => s.name)).toEqual(["Approved", "Waiting", "Rejected", "Paid"]);
    expect(moveState(f, "s1", 0, -1).part).toBeNull();
    const gone = removeBranch(setArg(f, "s1", "initial", "Paid"), "s1", "entry:3");
    expect(gone.steps[0].states!.map((s) => s.name)).toEqual(["Waiting", "Approved", "Rejected"]);
    expect(gone.steps[0].args).toBeUndefined();
    const single: Flow = { ...f, steps: [{ id: "s1", action: "core/state_machine", states: [{ name: "Only", final: true }] }] };
    expect(removeBranch(single, "s1", "entry:0")).toBe(single);   // the last state stays
    expect(setStateFinal(f, "s1", 1, true).steps[0].states![1].final).toBe(true);
    expect(setStateFinal(f, "s1", 2, false).steps[0].states![2].final).toBeUndefined();
  });

  it("adds, sets, moves and removes transitions", () => {
    const f = sm();
    const t = addTransition(f, "s1", 1);
    expect(t.part).toBe("trans:1:1");
    expect(t.flow.steps[0].states![1].transitions![1]).toEqual({ to: "Rejected", steps: [] });
    expect(addTransition(f, "s1", 3).flow.steps[0].states![3].transitions).toEqual([{ to: "Waiting", steps: [] }]);   // the last state: back to the first
    const set = setTransition(f, "s1", 0, 1, { to: "Paid", when: { op: "gt", left: "$amount", right: 5000 } });
    expect(set.steps[0].states![0].transitions![1]).toMatchObject({ to: "Paid", when: { op: "gt", left: "$amount", right: 5000 } });
    expect(setTransition(set, "s1", 0, 1, { when: undefined }).steps[0].states![0].transitions![1].when).toBeUndefined();
    const moved = moveTransition(f, "s1", 0, 0, 1);
    expect(moved.part).toBe("trans:0:1");
    expect(moved.flow.steps[0].states![0].transitions!.map((x) => x.to)).toEqual(["Rejected", "Approved"]);
    expect(removeBranch(f, "s1", "trans:0:0").steps[0].states![0].transitions!.map((x) => x.to)).toEqual(["Rejected"]);
  });

  it("copies with new ids, replaces text in conditions and steps but not in names, and keeps Go to inside a state", () => {
    const f = sm();
    expect(duplicateStep(f, "s1").flow.steps[1].states![0].transitions![0].steps![0].id).toBe("s8");
    const r = replaceInSteps(f, "Approved", "Accepted", true);
    expect(r.count).toBe(0);   // state names and targets are structure
    const amount = replaceInSteps(f, "1000", "2000", true);
    expect(amount.flow.steps[0].states![0].transitions![0].when).toBe("$amount <= 2000");
    const labels: Flow = { ...f, steps: [{ id: "l0", action: "core/label", args: { name: "top" } }, { id: "s1", action: "core/state_machine", states: [
      { name: "A", final: true, entry: [{ id: "l1", action: "core/label", args: { name: "inside" } }, { id: "g", action: "core/goto", args: { label: "inside" } }] }] }] };
    expect(labelsInScope(labels.steps, "g")).toEqual(["inside"]);
  });
});

describe("the agent's error handler (On error)", () => {
  const withHandler = (): Flow => ({ ...flow(), variables: [{ name: "err", type: "Dictionary" }],
    onError: { as: "err", steps: [{ id: "s5", action: "core/log", args: { message: "${err.message}" } }] } });

  it("is found, numbered after the steps and given fresh ids", () => {
    const f = withHandler();
    expect(findStep(f, "s5")?.step.action).toBe("core/log");
    expect(inHandler(f, "s5")).toBe(true);
    expect(inHandler(f, "s4")).toBe(false);
    expect(nextId(f)).toBe("s6");   // ids are unique across the steps and the handler
    const { rows, handlerFrom } = agentRows(f);
    expect(rows.slice(handlerFrom).map((r) => r.kind === "step" ? r.n + " " + r.step.id : "")).toEqual(["5 s5"]);
    expect(agentRows(flow()).handlerFrom).toBe(agentRows(flow()).rows.length);
  });

  it("takes clicked, dropped, moved and pasted steps at its heading, and edits them like any step", () => {
    const f = addOnError(flow());
    expect(f.onError).toEqual({ steps: [] });
    expect(addOnError(f)).toBe(f);
    const added = addStep(f, [ON_ERROR], { id: "s9", action: "core/log" });
    expect(added.onError!.steps.map((s) => s.id)).toEqual(["s9"]);
    expect(added.steps).toHaveLength(3);
    const dropped = insertAt(added, { id: "s10", action: "core/log" }, ON_ERROR, "inside");
    expect(dropped.onError!.steps.map((s) => s.id)).toEqual(["s9", "s10"]);
    const moved = moveManyTo(dropped, ["s4"], "s9", "before");
    expect(moved.steps.map((s) => s.id)).toEqual(["s1", "s2"]);
    expect(moved.onError!.steps.map((s) => s.id)).toEqual(["s4", "s9", "s10"]);
    expect(setArg(moved, "s10", "message", "failed").onError!.steps[2].args).toEqual({ message: "failed" });
    expect(removeSteps(moved, ["s9"]).onError!.steps.map((s) => s.id)).toEqual(["s4", "s10"]);
    const pasted = pasteSteps(moved, { steps: [{ id: "x", action: "core/log" }], variables: [] }, spotFor(moved, [ON_ERROR]));
    expect(pasted.flow.onError!.steps).toHaveLength(4);
    expect(topSteps(moved, ["s1", "s4"]).map((s) => s.id)).toEqual(["s1", "s4"]);
    expect(replaceInSteps(withHandler(), "err.message", "err.code", false).flow.onError!.steps[0].args).toEqual({ message: "${err.code}" });
  });

  it("keeps fail as the default and drops empty settings", () => {
    const f = withHandler();
    expect(setOnError(f, { then: "succeed" }).onError!.then).toBe("succeed");
    expect("then" in setOnError(setOnError(f, { then: "succeed" }), { then: "fail" }).onError!).toBe(false);
    expect("as" in setOnError(f, { as: "" }).onError!).toBe(false);
    expect(setOnError(f, { as: "$problem" }).onError!.as).toBe("problem");
    expect(setOnError(f, { screenshot: true }).onError!.screenshot).toBe(true);
    expect(removeOnError(f).onError).toBeUndefined();
    expect(setOnError(flow(), { then: "succeed" }).onError).toBeUndefined();
  });
});
