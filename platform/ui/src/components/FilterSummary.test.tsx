import { act, cleanup, fireEvent, render, renderHook, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useState } from "react";
import { chipsOf, FilterSummary } from "./FilterSummary";
import { GroupBy, groupedRows, useFolded } from "./GroupBy";
import { useListState } from "./useListState";
import type { GroupChoice } from "./groupRows";

const STATUS = [{ value: "failed", label: "Failed" }, { value: "stopped", label: "Stopped" }];
const line = () => screen.getByRole("group", { name: "Filters in use" });

describe("the filter summary line", () => {
  beforeEach(() => { history.replaceState(null, "", "#/activity"); });
  afterEach(() => { cleanup(); history.replaceState(null, "", "#/"); });

  it("shows the count and one chip per filter; × takes one off and Clear all the rest", () => {
    const onClear = vi.fn(), off = vi.fn();
    render(<FilterSummary table="Runs" shown={25} total={340} noun={["run", "runs"]} onClear={onClear}
      chips={[{ key: "status", label: "Status: Failed", onRemove: off }, { key: "period", label: "Period: Last 24 hours", onRemove: () => {} }]} />);
    expect(line().dataset.for).toBe("Runs");
    expect(within(line()).getByText("Showing 25 of 340 runs")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Remove Status: Failed" }));
    expect(off).toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Clear all" }));
    expect(onClear).toHaveBeenCalled();
  });

  it("is empty while nothing narrows the list, but keeps the place for column filters", () => {
    render(<FilterSummary table="Runs" shown={340} total={340} chips={[]} onClear={() => {}} />);
    expect(line().classList.contains("is-empty")).toBe(true);
    expect(line().querySelector(".cc-fsum-cols")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Clear all" })).toBeNull();
    expect(line().textContent).toBe("");
  });

  it("names filters in words from the list's state, and a chip's × resets its key and the keys that go with it", () => {
    history.replaceState(null, "", "#/activity?status=failed&status=stopped&period=custom&from=2026-12-01&q=inv");
    const { result } = renderHook(() => useListState({ page: "activity", keys: ["q", "status", "period", "from", "tab"], defaults: { tab: "progress" } }));
    const chips = chipsOf(result.current, [
      { key: "q", label: "Search", text: (v) => "“" + v + "”" },
      { key: "status", label: "Status", options: STATUS },
      { key: "period", label: "Period", text: () => "Custom", also: ["from"] },
      { key: "tab", label: "Tab" },
    ]);
    expect(chips.map((c) => c.label)).toEqual(["Search: “inv”", "Status: Failed, Stopped", "Period: Custom"]);
    act(() => chips[2].onRemove());
    expect(result.current.values.period).toBe("");
    expect(result.current.values.from).toBe("");
    expect(location.hash).toBe("#/activity?q=inv&status=failed&status=stopped");
  });
});

type Row = { id: string; status: string };
const ROWS: Row[] = [{ id: "a", status: "failed" }, { id: "b", status: "done" }, { id: "c", status: "failed" }];
const CHOICES: GroupChoice<Row>[] = [{ key: "status", label: "Status", value: (r) => r.status }];

function Grouped({ onPage }: { onPage?: boolean }) {
  const [by, setBy] = useState("");
  const [folded, fold] = useFolded(by);
  const choice = CHOICES.find((c) => c.key === by) ?? null;
  return <>
    <GroupBy choices={CHOICES} value={by} onChange={setBy} />
    <table aria-label="Rows"><tbody>{groupedRows({ rows: ROWS, choice, folded, onFold: fold, span: 2, onPage, row: (r) => <tr key={r.id}><td>{r.id}</td><td>{r.status}</td></tr> })}</tbody></table>
  </>;
}
const shown = () => [...document.querySelectorAll("tbody tr:not(.cc-group-row) td:first-child")].map((td) => td.textContent);

describe("group by", () => {
  afterEach(cleanup);

  it("puts a header row with the value and count over each group, and folds a group", () => {
    render(<Grouped />);
    const pick = screen.getByRole("combobox", { name: "Group by" }) as HTMLSelectElement;
    expect([...pick.options].map((o) => o.textContent)).toEqual(["Group by: None", "Group by: Status"]);
    expect(shown()).toEqual(["a", "b", "c"]);
    fireEvent.change(pick, { target: { value: "status" } });
    expect([...document.querySelectorAll(".cc-group-row")].map((r) => r.textContent)).toEqual(["▾Status: failed2", "▾Status: done1"]);
    expect(shown()).toEqual(["a", "c", "b"]);
    fireEvent.click(screen.getByRole("button", { name: "Status: failed, 2. Fold" }));
    expect(shown()).toEqual(["b"]);
    expect(screen.getByRole("button", { name: "Status: failed, 2. Unfold" }).getAttribute("aria-expanded")).toBe("false");
    fireEvent.change(pick, { target: { value: "" } });
    expect(document.querySelectorAll(".cc-group-row")).toHaveLength(0);
    expect(shown()).toEqual(["a", "b", "c"]);
  });

  it("on a list the server pages, says the groups count this page only", () => {
    render(<Grouped onPage />);
    fireEvent.change(screen.getByRole("combobox", { name: "Group by" }), { target: { value: "status" } });
    expect(screen.getByRole("button", { name: "Status: failed, 2 on this page. Fold" })).toBeTruthy();
    expect(document.querySelector(".cc-group-n")!.textContent).toBe("2 on this page");
  });
});
