import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { Flow } from "../api/client";
import { VariableDialog, VariablesPanel, VarsContext } from "./VariablesPanel";
import { choicesOf, choose } from "../components/testing";

afterEach(() => { cleanup(); localStorage.clear(); });

const empty = (): Flow => ({ kind: "TaskBot", id: "a", name: "A", variables: [], steps: [] });

/** Opens the New variable dialog, picks a type and returns what Create variable saves. */
function create(type: string, fill: (input: HTMLElement) => void) {
  let saved: Flow | null = null;
  render(<VariableDialog flow={empty()} onClose={() => {}} onSave={(f) => { saved = f; }} />);
  choose(screen.getByLabelText("Type"), type);
  fill(screen.getByLabelText("Default value"));
  fireEvent.click(screen.getByRole("button", { name: "Create variable" }));
  return saved!.variables![0];
}

describe("variable types Time, TimeSpan, Image and Binary", () => {
  it("offers the four types in the type list", () => {
    render(<VariableDialog flow={empty()} onClose={() => {}} onSave={() => {}} />);
    const labels = choicesOf(screen.getByLabelText("Type")).map((o) => o.value);
    expect(labels).toEqual(expect.arrayContaining(["Time", "TimeSpan", "Image", "Binary"]));
  });

  it("saves a Time default as hours, minutes and seconds", () => {
    const v = create("Time", (input) => {
      expect(input).toHaveProperty("type", "time");
      fireEvent.change(input, { target: { value: "14:30" } });
    });
    expect(v).toMatchObject({ type: "Time", default: "14:30:00" });
  });

  it("saves a TimeSpan typed as 2h 15m in ISO form, and says when the text is not a length of time", () => {
    const v = create("TimeSpan", (input) => {
      fireEvent.change(input, { target: { value: "soon" } });
      expect(screen.getByRole("alert").textContent).toMatch(/Not a length of time/);
      fireEvent.change(input, { target: { value: "2h 15m" } });
      expect(screen.getByText("Saved as PT2H15M")).toBeTruthy();
    });
    expect(v).toMatchObject({ type: "TimeSpan", default: "PT2H15M" });
  });

  it("takes a file path as the default of an Image", () => {
    const v = create("Image", (input) => fireEvent.change(input, { target: { value: "pictures/logo.png" } }));
    expect(v).toMatchObject({ type: "Image", default: "pictures/logo.png" });
  });
});

describe("variables as a table (Phase 1.7)", () => {
  const flow = (): Flow => ({ kind: "TaskBot", id: "a", name: "A", steps: [{ id: "s1", action: "core/log", args: { message: "$total$ $total$ $name$" } }],
    variables: [
      { name: "name", type: "String", direction: "input", required: true, default: "Ada" },
      { name: "total", type: "Number", direction: "output" },
      { name: "rows", type: "List" }] });
  const renderPanel = () => render(<VarsContext.Provider value={null}>
    <VariablesPanel flow={flow()} builtins={{ sys: {}, global: {} }} last={new Map<string, unknown>([["total", 42]])} onEdit={() => {}} onRefresh={() => {}} />
  </VarsContext.Provider>);
  const rows = () => within(screen.getByRole("table", { name: "Variables" })).getAllByRole("row").slice(1)
    .map((r) => [...r.querySelectorAll("td")].map((td) => td.textContent));

  it("switches List / Table, remembers it, and shows one row per variable with every column", () => {
    renderPanel();
    expect(screen.queryByRole("table")).toBeNull();   // List first
    fireEvent.click(screen.getByRole("radio", { name: "Table" }));
    expect(rows()).toEqual([
      ["$name$", "String", "Input", "Yes", "Ada", "", "1"],
      ["$rows$", "List", "Inside", "", "", "", "unused"],
      ["$total$", "Number", "Output", "", "", "42", "2"]]);
    // A5: in a narrow panel the name may be shortened, so its full text is on hover; values keep to their box
    const name = screen.getByRole("button", { name: "Change $name$" });
    expect(name.classList.contains("st-var-name")).toBe(true);
    expect(name.getAttribute("title")).toBe("$name$");
    expect(screen.getByText("Ada").classList.contains("st-var-val")).toBe(true);
    cleanup();
    renderPanel();
    expect(screen.getByRole("radio", { name: "Table" }).getAttribute("aria-checked")).toBe("true");   // kept in the browser
  });

  it("sorts by every column, again the other way, and opens a variable from its row", () => {
    renderPanel();
    fireEvent.click(screen.getByRole("radio", { name: "Table" }));
    const sortBy = (name: string) => fireEvent.click(within(screen.getByRole("table")).getByRole("button", { name: new RegExp("^" + name) }));
    sortBy("Uses");
    expect(rows().map((r) => r[0])).toEqual(["$rows$", "$name$", "$total$"]);
    expect(screen.getByRole("columnheader", { name: /^Uses/ }).getAttribute("aria-sort")).toBe("ascending");
    sortBy("Uses");
    expect(rows().map((r) => r[0])).toEqual(["$total$", "$name$", "$rows$"]);
    for (const [col, first] of [["Type", "$rows$"], ["In/out", "$name$"], ["Required", "$name$"], ["Default", "$rows$"], ["Last run", "$name$"], ["Name", "$name$"]]) {
      sortBy(col);
      expect(rows()[0][0]).toBe(first);
    }
    fireEvent.click(screen.getByText("Output").closest("tr")!);
    expect(screen.getByRole("dialog", { name: "Variable $total" })).toBeTruthy();
  });
});

describe("private variables (Phase 2.12)", () => {
  it("offers Private next to the business figure, clears the figure when ticked, and shows a lock in the list and the table", () => {
    let saved: Flow | null = null;
    render(<VariableDialog flow={empty()} onClose={() => {}} onSave={(f) => { saved = f; }} />);
    fireEvent.change(screen.getByLabelText("Name"), { target: { value: "pin" } });
    fireEvent.click(screen.getByLabelText(/Use as output/));
    fireEvent.click(screen.getByLabelText(/Business figure/));
    fireEvent.click(screen.getByLabelText(/Private: never shown in logs or run history/));
    expect(screen.queryByLabelText(/Business figure/)).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Create variable" }));
    expect(saved!.variables![0]).toEqual({ name: "pin", type: "String", direction: "output", private: true });
    cleanup();
    const flow: Flow = { ...empty(), variables: [{ name: "pin", type: "String", private: true }, { name: "who", type: "String" }] };
    render(<VarsContext.Provider value={null}><VariablesPanel flow={flow} builtins={{ sys: {}, global: {} }} last={new Map()} onEdit={() => {}} onRefresh={() => {}} /></VarsContext.Provider>);
    expect(screen.getAllByRole("img", { name: "Private" })).toHaveLength(1);
    fireEvent.click(screen.getByRole("radio", { name: "Table" }));
    expect(within(screen.getByRole("table", { name: "Variables" })).getAllByRole("img", { name: "Private" })).toHaveLength(1);
  });

  it("has no Private choice for a Credential (it is always masked)", () => {
    render(<VariableDialog flow={empty()} onClose={() => {}} onSave={() => {}} />);
    choose(screen.getByLabelText("Type"), "Credential");
    expect(screen.queryByLabelText(/Private:/)).toBeNull();
  });
});
