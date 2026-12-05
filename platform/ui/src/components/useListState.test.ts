import { act, cleanup, renderHook } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { pageOfHash, setAddressKeys, TEXT_WAIT_MS, useListState, type ListOptions } from "./useListState";

const KEYS = ["q", "status", "period", "tab", "group", "page"] as const;
const list = (more: Partial<ListOptions> = {}) =>
  renderHook((o: Partial<ListOptions>) => useListState({ page: "activity", keys: KEYS, defaults: { tab: "progress" }, text: ["q"], ...more, ...o }), { initialProps: {} });

describe("list state in the address", () => {
  beforeEach(() => { history.replaceState(null, "", "#/activity"); });
  afterEach(() => { cleanup(); vi.useRealTimers(); history.replaceState(null, "", "#/"); });

  it("reads the list's keys from the address, several values of one key as one value per line", () => {
    history.replaceState(null, "", "#/activity?tab=completed&status=failed&status=stopped&period=24h");
    const { result } = list();
    expect(result.current.values).toEqual({ q: "", status: "failed\nstopped", period: "24h", tab: "completed", group: "", page: "" });
    expect(result.current.isDefault("tab")).toBe(false);
    expect(result.current.page).toBe(1);
  });

  it("uses defaults and remembered values when the address names none", () => {
    const { result } = list({ initial: { period: "7d" } });
    expect(result.current.values.tab).toBe("progress");
    expect(result.current.values.period).toBe("7d");
    expect(result.current.isDefault("tab")).toBe(true);
    expect(location.hash).toBe("#/activity?period=7d");   // a remembered value shows in the address as the list opens
  });

  it("writes a change in place: no new history entry, defaults left out, the page back to the first", () => {
    history.replaceState(null, "", "#/activity?page=3");
    const before = history.length;
    const { result } = list();
    expect(result.current.page).toBe(3);
    act(() => result.current.set({ status: "failed\nstopped", tab: "completed" }));
    expect(location.hash).toBe("#/activity?status=failed&status=stopped&tab=completed");
    expect(result.current.page).toBe(1);
    act(() => result.current.setPage(2));
    expect(location.hash).toBe("#/activity?status=failed&status=stopped&tab=completed&page=2");
    act(() => result.current.set({ tab: "progress" }));
    expect(location.hash).toBe("#/activity?status=failed&status=stopped");
    expect(history.length).toBe(before);
  });

  it("waits 300 ms after typing stops before writing a text box", () => {
    vi.useFakeTimers();
    const { result } = list();
    act(() => result.current.set({ q: "inv" }));
    expect(result.current.values.q).toBe("inv");   // the list filters at once
    expect(location.hash).toBe("#/activity");
    act(() => { vi.advanceTimersByTime(TEXT_WAIT_MS - 50); });
    act(() => result.current.set({ q: "invoice" }));
    act(() => { vi.advanceTimersByTime(TEXT_WAIT_MS - 50); });
    expect(location.hash).toBe("#/activity");
    act(() => { vi.advanceTimersByTime(50); });
    expect(location.hash).toBe("#/activity?q=invoice");
    act(() => result.current.set({ status: "failed" }));   // a choice is written at once
    expect(location.hash).toBe("#/activity?q=invoice&status=failed");
  });

  it("keeps keys it does not own (an open run, queue or runner)", () => {
    history.replaceState(null, "", "#/activity?run=r9&status=failed");
    const { result } = list();
    act(() => result.current.set({ period: "24h" }));
    expect(location.hash).toBe("#/activity?status=failed&period=24h&run=r9");
    setAddressKeys("activity", { run: null });
    expect(location.hash).toBe("#/activity?status=failed&period=24h");
    setAddressKeys("activity", { runner: "w1" });
    act(() => result.current.reset(["tab"]));
    expect(location.hash).toBe("#/activity?runner=w1");
    expect(result.current.values.status).toBe("");
  });

  it("does not write while another page is in the address, or while the list is not active", () => {
    const { result, rerender } = list();
    history.replaceState(null, "", "#/devices?status=online");
    act(() => result.current.set({ status: "failed" }));
    expect(location.hash).toBe("#/devices?status=online");
    setAddressKeys("activity", { run: "r1" });
    expect(location.hash).toBe("#/devices?status=online");
    history.replaceState(null, "", "#/activity");
    rerender({ active: false });
    act(() => result.current.set({ period: "30d" }));
    expect(location.hash).toBe("#/activity");
    expect(result.current.values.period).toBe("30d");
    rerender({ active: true });   // the list takes the address back
    expect(location.hash).toBe("#/activity?status=failed&period=30d");
  });

  it("follows an address typed for the page while it is open", () => {
    const { result } = list();
    act(() => {
      history.replaceState(null, "", "#/activity?tab=completed&status=failed");
      dispatchEvent(new HashChangeEvent("hashchange"));
    });
    expect(result.current.values.status).toBe("failed");
    expect(result.current.values.tab).toBe("completed");
  });

  it("names the page of an address", () => {
    expect(pageOfHash("#/activity?run=r1")).toBe("activity");
    expect(pageOfHash("#/automation/x")).toBe("automation");
    expect(pageOfHash("")).toBe("");
  });
});
