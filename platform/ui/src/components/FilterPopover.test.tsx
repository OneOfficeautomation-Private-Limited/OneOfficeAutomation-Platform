import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { useRef, useState } from "react";
import { afterEach, expect, it } from "vitest";
import { Dialog } from "./Dialog";
import { FilterPopover } from "./FilterPopover";
import { takeFocus } from "./takeFocus";

afterEach(cleanup);

function Host({ field }: { field?: boolean }) {
  const [open, setOpen] = useState(false), button = useRef<HTMLButtonElement>(null);
  return <><button ref={button} onClick={() => setOpen(true)}>Due</button>
    {open && <FilterPopover anchor={button} label="Due window" onClose={() => setOpen(false)}>{field ? <input aria-label="Find" autoFocus /> : <p>Nothing to choose.</p>}</FilterPopover>}</>;
}

it("takes the keyboard when it opens, so Esc closes it, and gives the focus back to its button (L2-01)", () => {
  render(<Host />);
  fireEvent.click(screen.getByText("Due"));
  expect(document.activeElement).toBe(screen.getByRole("dialog", { name: "Due window" }));
  fireEvent.keyDown(document.activeElement!, { key: "Escape" });
  expect(screen.queryByRole("dialog")).toBeNull();
  expect(document.activeElement).toBe(screen.getByText("Due"));
});

it("leaves the focus in a field that asks for it", () => {
  render(<Host field />);
  fireEvent.click(screen.getByText("Due"));
  expect(document.activeElement).toBe(screen.getByLabelText("Find"));
});

it("a window to change something passes over a locked name and starts in the first field that can change (L3-02)", () => {
  render(<Dialog open title="Edit" onClose={() => {}} footer={null}><input aria-label="Name" disabled /><input aria-label="Description" /></Dialog>);
  expect(document.activeElement).toBe(screen.getByLabelText("Description"));
});

it("a details panel takes the keyboard when it opens, unless a field in it has it (L3-01)", () => {
  render(<div role="dialog" aria-label="Details" ref={takeFocus} tabIndex={-1}><button>Close</button></div>);
  expect(document.activeElement).toBe(screen.getByRole("dialog"));
  cleanup();
  render(<div role="dialog" aria-label="Details" ref={takeFocus} tabIndex={-1}><input aria-label="Name" autoFocus /></div>);
  expect(document.activeElement).toBe(screen.getByLabelText("Name"));
});
