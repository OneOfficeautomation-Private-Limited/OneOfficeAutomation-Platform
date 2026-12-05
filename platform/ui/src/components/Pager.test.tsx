import { cleanup, fireEvent, render, renderHook, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { clampPage, lastPage, Pager, pageRows, useRowsPerPage } from "./Pager";

describe("the pager", () => {
  afterEach(() => { cleanup(); localStorage.clear(); });

  it("shows the range and moves between pages", () => {
    const onPage = vi.fn();
    const { rerender } = render(<Pager total={340} page={1} size={50} onPage={onPage} />);
    expect(screen.getByText("1–50 of 340")).toBeTruthy();
    expect((screen.getByRole("button", { name: "Previous page" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "Next page" }));
    expect(onPage).toHaveBeenCalledWith(2);
    rerender(<Pager total={340} page={7} size={50} onPage={onPage} />);
    expect(screen.getByText("301–340 of 340")).toBeTruthy();
    expect((screen.getByRole("button", { name: "Next page" }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.queryByRole("combobox", { name: "Rows per page" })).toBeNull();
    rerender(<Pager total={0} page={1} size={50} onPage={onPage} />);
    expect(screen.getByText("0 of 0")).toBeTruthy();
  });

  it("a page past the end shows the last page", () => {
    render(<Pager total={30} page={9} size={25} onPage={() => {}} />);
    expect(screen.getByText("26–30 of 30")).toBeTruthy();
  });

  it("without a total, Next follows whether there is more", () => {
    const onPage = vi.fn();
    const { rerender } = render(<Pager total={null} page={2} size={25} shown={25} more onPage={onPage} />);
    expect(screen.getByText("26–50")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Next page" }));
    expect(onPage).toHaveBeenCalledWith(3);
    rerender(<Pager total={null} page={3} size={25} shown={4} onPage={onPage} />);
    expect(screen.getByText("51–54")).toBeTruthy();
    expect((screen.getByRole("button", { name: "Next page" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("Rows per page changes the size and goes back to the first page", () => {
    const onPage = vi.fn(), onSize = vi.fn();
    render(<Pager total={340} page={3} size={50} onPage={onPage} onSize={onSize} note="on this page" />);
    expect(screen.getByText("on this page")).toBeTruthy();
    const pick = screen.getByRole("combobox", { name: "Rows per page" }) as HTMLSelectElement;
    expect([...pick.options].map((o) => o.value)).toEqual(["25", "50", "100"]);
    fireEvent.change(pick, { target: { value: "100" } });
    expect(onSize).toHaveBeenCalledWith(100);
    expect(onPage).toHaveBeenCalledWith(1);
  });

  it("remembers rows per page for each list in this browser", () => {
    const a = renderHook(() => useRowsPerPage("devices"));
    expect(a.result.current[0]).toBe(50);
    a.result.current[1](25);
    a.rerender();
    expect(a.result.current[0]).toBe(25);
    expect(renderHook(() => useRowsPerPage("devices")).result.current[0]).toBe(25);
    expect(renderHook(() => useRowsPerPage("users", 25)).result.current[0]).toBe(25);
    localStorage.setItem("ooa.studio.rows.queues", "7");
    expect(renderHook(() => useRowsPerPage("queues")).result.current[0]).toBe(50);   // only 25, 50 or 100
  });

  it("works out pages of a list loaded whole", () => {
    expect(lastPage(0, 25)).toBe(1);
    expect(lastPage(51, 25)).toBe(3);
    expect(clampPage(5, 51, 25)).toBe(3);
    expect(pageRows([1, 2, 3, 4, 5], 2, 2)).toEqual([3, 4]);
    expect(pageRows([1, 2, 3, 4, 5], 9, 2)).toEqual([5]);
  });
});
