import { readFileSync } from "node:fs";
import { join } from "node:path";
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { NO_FOLDER_LIST, SampleApi, type Delivery, type FolderRoots, type ReviewTask } from "./api";
import { App } from "./App";
import { ProcessPage } from "./ProcessPage";
import { DeliveryDialog } from "./stages";

/** What the real-user test pass of 17 Dec 2026 found on the Document Automation screens (RU-069, RU-072 to RU-074). */
describe("Document Automation, real-user test 17 Dec 2026", () => {
  afterEach(cleanup);

  it("RU-069: the text read out only to screen readers is pinned to its holder, so it never makes the window scroll", () => {
    const css = readFileSync(join(__dirname, "docflow.css"), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");
    const rule = [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].find(([, sel]) => sel.trim() === ".sr-only");
    expect(rule?.[2]).toMatch(/position:\s*absolute/);
    expect(rule?.[2]).toMatch(/(^|;)\s*top:\s*0/);
    expect(rule?.[2]).toMatch(/(^|;)\s*left:\s*0/);
  });

  it("RU-072: Straight through counts the documents that needed no person, not every finished one", async () => {
    class TwoReviewed extends SampleApi {
      async processes() {
        const all = await super.processes();
        return all.map((p) => p.id === "ap-invoices" ? { ...p, done: 2, review: 0, straight: 0, processed: 2, straightThrough: 0 } : p);
      }
    }
    render(<ProcessPage api={new TwoReviewed()} processId="ap-invoices" />);
    const tile = (await screen.findByText("Straight through")).parentElement!;
    expect(tile.querySelector(".df-kpi-value")!.textContent).toBe("0");
    expect(tile.querySelector(".df-kpi-sub")!.textContent).toBe("0%");
    expect(within(tile).getByTitle("0 of 2 read so far needed no person")).toBeTruthy();
  });

  const excel: Delivery = { id: "d9", type: "excel", name: "AP invoice register", enabled: true, target: "", on: ["success"] };

  it("RU-073: the Excel register's example path is no Windows drive; a path DocFlow's server already uses is shown when known", async () => {
    class NoList extends SampleApi { async folderRoots(): Promise<FolderRoots> { return NO_FOLDER_LIST; } }
    render(<DeliveryDialog open value={excel} onClose={() => {}} onSave={() => {}} api={new NoList()} />);
    const box = await screen.findByLabelText("Excel file") as HTMLInputElement;
    expect(box.placeholder).not.toMatch(/^[A-Za-z]:\\|^\\\\/);
    expect(box.placeholder).toBe("Full path of the Excel file on DocFlow's server");
    cleanup();
    class LinuxServer extends SampleApi {
      async folderRoots(): Promise<FolderRoots> {
        return { limited: false, roots: [], outside: [{ id: "p1", name: "Invoices", use: "results", path: "/srv/docflow/results" }] };
      }
    }
    render(<DeliveryDialog open value={excel} onClose={() => {}} onSave={() => {}} api={new LinuxServer()} />);
    const box2 = await screen.findByLabelText("Excel file") as HTMLInputElement;
    await waitFor(() => expect(box2.placeholder).toBe("/srv/docflow/results/register.xlsx"));
  });

  it("RU-071: after Go live the page shows the version DocFlow now has, so it never seems to change later by itself", async () => {
    /** An older DocFlow: going live counted as a new version. */
    class OldDocFlow extends SampleApi {
      lives = 0;
      async setLive(id: string, live: boolean) { await super.setLive(id, live); this.lives++; }
      async processDesign(id: string) { const d = await super.processDesign(id); return { ...d, version: d.version + this.lives }; }
    }
    render(<App api={new OldDocFlow()} />);
    await act(async () => { location.hash = "#/processes/supplier-invoices-ksa/checks"; window.dispatchEvent(new HashChangeEvent("hashchange")); });
    expect(await screen.findByText("Draft · version 1")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Go live" }));
    expect(await screen.findByText("Live · version 2")).toBeTruthy();
  });

  /** A document whose invoice number and total were not found (the AP invoice of 17 Dec). */
  class MissingApi extends SampleApi {
    async reviewTask(documentId: string): Promise<ReviewTask> {
      const t = await super.reviewTask(documentId);
      const req = (id: string, label: string) => ({ id, label, value: "", confidence: 0, flagged: { reason: "Required, but not found on the document" } });
      return { ...t, documentReasons: [], fields: [req("invoice_number", "Invoice number"), req("total", "Total"),
        { id: "supplier_name", label: "Supplier", value: "ACME", confidence: 90, place: { page: 1, grounded: true } }] } as ReviewTask;
    }
  }

  it("RU-074: typing a value a field was missing clears its note and its Not read badge at once", async () => {
    render(<App api={new MissingApi()} />);
    window.location.hash = "#/review/scan_0457";
    window.dispatchEvent(new HashChangeEvent("hashchange"));
    const fields = await screen.findByRole("region", { name: "Fields" });
    expect(within(fields).getAllByText("Not read")).toHaveLength(2);
    expect(within(fields).getAllByText("Required, but not found on the document")).toHaveLength(2);
    fireEvent.change(within(fields).getByLabelText(/^Invoice number/), { target: { value: "INV-2001" } });
    expect(within(fields).getAllByText("Not read")).toHaveLength(1);
    expect(within(fields).getAllByText("Required, but not found on the document")).toHaveLength(1);
    expect(within(fields).getByText("Corrected")).toBeTruthy();
    expect(within(fields).getByText("1 field needs you")).toBeTruthy();
    fireEvent.change(within(fields).getByLabelText(/^Invoice number/), { target: { value: " " } });   // emptied again: it needs a look again
    expect(within(fields).getAllByText("Not read")).toHaveLength(2);
  });
});
