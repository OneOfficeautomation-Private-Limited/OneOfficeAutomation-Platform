import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { ComboResult, SetRun, SetRunRow } from "../api";
import { RunResults, progressOf } from "./RunResults";

const name = (id: string) => ({ tesseract: "Tesseract", "builtin-rules": "Rules", "llm-local": "qwen3:8b", "ooa-ai": "AI through One CommandCenter" } as Record<string, string>)[id] ?? id;
const row = (label: string, seconds: number): SetRunRow => ({ ocr: "tesseract", extraction: label === "b" ? "llm-local" : "builtin-rules", itemId: "i", fileName: "f.pdf", label, tags: [],
  seconds, pages: 1, fields: {}, straightThrough: true, wronglyAutoApproved: false });
const done: ComboResult = { ocr: "tesseract", extraction: "builtin-rules", label: "a", skipped: null, documents: 40, fieldAccuracy: 0.812, straightThrough: 0.35, secondsPerPage: 0.8 };
const reading: ComboResult = { ocr: "tesseract", extraction: "llm-local", label: "b", skipped: null, documents: 14, documentsPlanned: 40, inProgress: true, fieldAccuracy: 0.976, straightThrough: 0.86 };
/** Combination 1 done, combination 2 at its 15th document (a minute each), combination 3 waiting: 54 of 120 readings. */
const RUN: SetRun = { id: "r1", setId: "s", status: "running", createdAt: "2026-12-01T10:12:00Z", finishedAt: null, error: null, startedBy: "Sara Khan",
  combos: [{ ocr: "tesseract", extraction: "builtin-rules" }, { ocr: "tesseract", extraction: "llm-local" }, { ocr: "tesseract", extraction: "ooa-ai" }],
  results: [done, reading], rows: [...Array.from({ length: 40 }, () => row("a", 0.8)), ...Array.from({ length: 14 }, () => row("b", 60))] };

describe("Test lab: a run's progress and Stop (1 Dec 2026)", () => {
  afterEach(cleanup);

  it("works out readings done, the document and combination under way, and the time left", () => {
    const p = progressOf(RUN, 40);
    expect(p).toMatchObject({ per: 40, total: 120, done: 54, combo: 2, current: 15 });
    expect(p.left).toBe(66 * 60);                                     // 66 readings at the combination's minute each
    expect(progressOf({ ...RUN, results: [], rows: [] }, 40)).toMatchObject({ done: 0, combo: 1, current: 1, left: null });
    // stopped at the 15th document: the combination not started is skipped and reads nothing
    const notStarted: ComboResult = { ocr: "tesseract", extraction: "ooa-ai", label: "c", skipped: "the run was stopped before this combination" };
    expect(progressOf({ ...RUN, status: "stopped", results: [done, { ...reading, inProgress: false, stopped: true }, notStarted] }, 40)).toMatchObject({ done: 54, total: 120 });
    // an engine that is not ready is skipped and left out of the total
    expect(progressOf({ ...RUN, rows: undefined, results: [{ ...done }, { ...reading, inProgress: false, skipped: "engine not ready", documents: 0 }] }, 40))
      .toMatchObject({ done: 40, total: 80 });
  });

  it("shows the strip with Stop while it runs, figures so far, and the combinations still waiting", () => {
    const onStop = vi.fn();
    render(<RunResults run={RUN} name={name} fieldLabel={(k) => k} items={40} onStop={onStop} />);
    const strip = screen.getByRole("status", { name: "Run in progress" });
    expect(strip.textContent).toContain("Reading document 15 of 40 with combination 2 of 3: Tesseract + qwen3:8b");
    expect(strip.textContent).toContain("by Sara Khan");
    expect(strip.textContent).toContain("54 of 120 readings · about 1 h 6 min left");
    expect(within(strip).getByRole("progressbar", { name: "Readings done" }).getAttribute("aria-valuenow")).toBe("54");
    fireEvent.click(within(strip).getByRole("button", { name: "Stop" }));
    expect(onStop).toHaveBeenCalledOnce();
    const table = screen.getByRole("region", { name: "Results by combination" });
    expect(table.textContent).toContain("Reading · 14 of 40");
    expect(table.textContent).toContain("97.6% of 14");
    expect(table.textContent).toContain("Waiting");
    expect(within(table).queryByText("Best")).toBeNull();               // not while it runs
  });

  it("says Stopping once asked, and Stopped with the results kept when it ends", () => {
    render(<RunResults run={{ ...RUN, status: "stopping" }} name={name} fieldLabel={(k) => k} items={40} onStop={() => {}} />);
    const strip = screen.getByRole("status", { name: "Run in progress" });
    expect(strip.textContent).toContain("Finishing document 15 of 40, then stopping");
    expect((within(strip).getByRole("button", { name: "Stopping…" }) as HTMLButtonElement).disabled).toBe(true);
    cleanup();
    render(<RunResults run={{ ...RUN, status: "stopped", finishedAt: "2026-12-01T10:30:00Z", results: [done, { ...reading, inProgress: false, stopped: true }] }}
      name={name} fieldLabel={(k) => k} items={40} />);
    expect(screen.getByText(/Stopped at 54 of 120 readings/)).toBeTruthy();
    expect(screen.getByRole("region", { name: "Results by combination" }).textContent).toContain("Stopped · 14 of 40");
  });
});
