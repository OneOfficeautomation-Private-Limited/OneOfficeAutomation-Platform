import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { SampleApi, type ReviewTask } from "./api";
import { App } from "./App";
import { plainCheck } from "./Review";

/** A document like the one waiting on a real server (28 Nov 2026): most required fields not found, a check that could
 * not run, values not found on the page, empty optional fields and empty table rows, eight days late. */
class LateApi extends SampleApi {
  async reviewTask(documentId: string): Promise<ReviewTask> {
    const t = await super.reviewTask(documentId);
    const req = (id: string, label: string) => ({ id, label, value: "", confidence: 0, flagged: { reason: "Required, but not found on the document" } });
    return {
      ...t, overdueHours: 170, targetHours: 24, docType: "Invoice",
      documentReasons: ["Check failed: abs(subtotal + vat_amount - total) < 0.05 (TypeError)", "Document confidence 52% is under the 80% needed"],
      checks: [{ text: "abs(subtotal + vat_amount - total) < 0.05 (TypeError)", passed: false, detail: "check of the document type" }],
      fields: [req("invoice_number", "Invoice number"), req("invoice_date", "Invoice date"), req("subtotal", "Subtotal"), req("total", "Total"),
        { id: "vat_amount", label: "VAT amount", value: "150", confidence: 90, place: { page: 1, grounded: false } },
        { id: "supplier_name", label: "Supplier", value: "ACME", confidence: 90, place: { page: 1, grounded: true } },
        { id: "due_date", label: "Due date", value: "", confidence: 0 }],
      tables: [{ id: "line_items", label: "Line items", columns: [{ name: "description", label: "Description" }, { name: "amount", label: "Amount" }],
        rows: [{ description: "", amount: "" }, { description: "", amount: "" }], confidence: null }],
    } as ReviewTask;
  }
}

/** The same invoice with DocFlow 4.0's evidence: the VAT amount quoted from its line, the total from a line link. */
class EvidenceApi extends SampleApi {
  async reviewTask(documentId: string): Promise<ReviewTask> {
    const t = await super.reviewTask(documentId);
    return { ...t, fields: t.fields.map((f) => f.id === "vat_amount"
      ? { ...f, place: { page: 2, bbox: null, grounded: true }, evidence: { lineId: "p2.l21", line: 22, page: 2, text: "VAT 15% 6,287.13", mark: [8, 16] as [number, number],
          boxes: [{ x: 0.7, y: 0.6, w: 0.1, h: 0.02 }], engine: "qwen3:8b" } }
      : f.id === "total" ? { ...f, evidence: { lineId: "p2.l23", line: 24, page: 2, text: "Total 47,971.34", mark: [6, 15] as [number, number], boxes: [] } }
      : f) };
  }
}

/** A Word invoice read as a file: no page images, its text as lines and a table. */
class WordApi extends SampleApi {
  async reviewTask(documentId: string): Promise<ReviewTask> {
    const t = await super.reviewTask(documentId);
    return { ...t, name: "Contoso-invoice-0418.docx", pages: [],
      textView: { fileKind: "Word document", blocks: [
        { kind: "line", id: "p1.l0", no: 1, text: "Contoso Supplies Ltd", heading: true },
        { kind: "table", id: "p1.t0", from: 2, to: 3, rows: [{ id: "r0", cells: [{ id: "p1.t0.r0c0", text: "Total due", header: true }, { id: "p1.t0.r0c1", text: "Amount", header: true }] },
          { id: "r1", cells: [{ id: "p1.t0.r1c0", text: "Total due (GBP)" }, { id: "p1.t0.r1c1", text: "1,476.00" }] }] }] },
      fields: t.fields.map((f) => f.id === "vat_amount" ? { ...f, evidence: { lineId: "p1.l2", line: 3, page: null, text: "Total due (GBP) 1,476.00", mark: [16, 24] as [number, number],
        boxes: [], table: 1, row: 2, cellId: "p1.t0.r1c1", cellMark: [0, 8] as [number, number] } } : f) };
  }
}

describe("Review: evidence and files without pages (1 Dec 2026)", () => {
  afterEach(cleanup);

  it("quotes the line a flagged value was read from, marks its words on the page, and links checked values to their line", async () => {
    render(<App api={new EvidenceApi()} />);
    window.location.hash = "#/review/scan_0457";
    window.dispatchEvent(new HashChangeEvent("hashchange"));
    const fields = await screen.findByRole("region", { name: "Fields" });
    const quote = within(fields).getByLabelText("Where VAT amount was read");
    expect(quote.textContent).toContain("From page 2, line 22");
    expect(quote.querySelector("mark")?.textContent).toBe("6,287.13");
    expect(quote.textContent).toContain("Read by qwen3:8b · the words are on the page");
    fireEvent.click(within(quote).getByRole("button", { name: "Show on page" }));
    expect(await screen.findByText("Page 2 of 2")).toBeTruthy();
    expect(document.querySelectorAll(".df-evmark").length).toBe(1);
    expect(within(fields).getByRole("button", { name: "Show Total, page 2, line 24" }).textContent).toBe("line 24");
  });

  it("shows a file without page images as a document with its tables, the chosen value marked in its cell", async () => {
    render(<App api={new WordApi()} />);
    window.location.hash = "#/review/scan_0457";
    window.dispatchEvent(new HashChangeEvent("hashchange"));
    const doc = await screen.findByRole("document", { name: "Text of Contoso-invoice-0418.docx" });
    expect(screen.getByText("Word document")).toBeTruthy();
    expect(within(doc).getByRole("table").textContent).toContain("1,476.00");
    const fields = screen.getByRole("region", { name: "Fields" });
    expect(within(fields).getByText(/Check the marked words/)).toBeTruthy();
    const quote = within(fields).getByLabelText("Where VAT amount was read");
    expect(quote.textContent).toContain("From table 1, row 2 (line 3)");
    fireEvent.click(within(quote).getByRole("button", { name: "Show in the file" }));
    expect(doc.querySelector("td mark")?.textContent).toBe("1,476.00");
  });
});

describe("Review (walkthrough 28 Nov 2026)", () => {
  afterEach(cleanup);

  it("says a check that could not run in plain words", () => {
    const fields = [{ id: "subtotal", label: "Subtotal" }, { id: "vat_amount", label: "VAT amount" }, { id: "total", label: "Total" }];
    expect(plainCheck("Check failed: abs(subtotal + vat_amount - total) < 0.05 (TypeError)", fields, { subtotal: "", vat_amount: "150", total: "" }))
      .toEqual({ text: "Could not check Subtotal, VAT amount and Total: Subtotal and Total are empty", formula: "abs(subtotal + vat_amount - total) < 0.05" });
    expect(plainCheck("Total more than 50,000", fields, {})).toEqual({ text: "Total more than 50,000" });
  });

  it("groups what needs a look, what was read and what is not there; says it is late and may be another type", async () => {
    render(<App api={new LateApi()} />);
    window.location.hash = "#/review/scan_0457";
    window.dispatchEvent(new HashChangeEvent("hashchange"));
    const fields = await screen.findByRole("region", { name: "Fields" });
    expect(screen.getByText(/^Overdue by 7\.1 days$/)).toBeTruthy();
    expect(within(fields).getByText("5 fields need you")).toBeTruthy();                      // 4 required + 1 not found on the page
    expect(within(fields).getByText("Not found on the page: check it against the document")).toBeTruthy();
    const note = within(fields).getByRole("note", { name: "It may be another kind of document" });
    expect(note.textContent).toContain("This may not be an Invoice: 4 required fields were not found on it.");
    expect(within(note).getByRole("button", { name: "Change document type" })).toBeTruthy();
    const why = within(fields).getByRole("note", { name: "Why this document needs review" });
    expect(why.textContent).toContain("Could not check Subtotal, VAT amount and Total: Subtotal and Total are empty");
    expect(within(fields).getByText("NOT ON THE DOCUMENT")).toBeTruthy();
    expect(within(fields).getByLabelText("Due date")).toBeTruthy();
    expect(within(fields).getByText("No line items were read.")).toBeTruthy();
    fireEvent.click(within(fields).getByRole("button", { name: "Add a row" }));
    expect(within(fields).queryByText("No line items were read.")).toBeNull();
  });
});

/** An approved document whose total a reviewer corrected to a value that is not printed on the page. */
class ApprovedFixApi extends SampleApi {
  async reviewTask(documentId: string): Promise<ReviewTask> {
    const t = await super.reviewTask(documentId);
    return { ...t, status: "done", reviewedBy: "Omar Ali", documentReasons: [],
      fields: t.fields.map((f) => ({ ...f, flagged: undefined, ...(f.id === "total" ? { value: "47,971.35", place: { page: 2, grounded: false } } : {}) })) } as ReviewTask;
  }
}

describe("a finished document", () => {
  afterEach(() => { cleanup(); });
  it("shows the values as approved and asks nothing (a typed value may not be printed on the page)", async () => {
    render(<App api={new ApprovedFixApi()} />);
    window.location.hash = "#/review/scan_0457";
    const fields = await screen.findByRole("region", { name: "Fields" });
    await within(fields).findByText("The values as approved");
    expect(within(fields).queryByText(/needs? you/)).toBeNull();
    expect(within(fields).queryByText("NEEDS YOUR CHECK")).toBeNull();
    expect(within(fields).getAllByText("Not printed on the page as it stands").length).toBeGreaterThan(0);
    expect(within(fields).queryByText(/check it against the document/)).toBeNull();
  });
});

/** DocFlow 4.2: Claude read the VAT amount from the page image; it is in no line of the text. */
class ImageReadApi extends SampleApi {
  async reviewTask(documentId: string): Promise<ReviewTask> {
    const t = await super.reviewTask(documentId);
    return { ...t, fields: t.fields.map((f) => f.id === "vat_amount"
      ? { ...f, evidence: null, readBy: "claude-haiku-5-5", place: { page: 2, bbox: null, grounded: false, groundedBy: "image" as const },
          flagged: { reason: "Read from the page image: not in the text read from the page", kind: "validation" } }
      : f) } as ReviewTask;
  }
}

describe("a value read from the page image", () => {
  afterEach(() => { cleanup(); });
  it("says who read it from the page image and on which page, and shows that page", async () => {
    render(<App api={new ImageReadApi()} />);
    window.location.hash = "#/review/scan_0457";
    const fields = await screen.findByRole("region", { name: "Fields" });
    const where = await within(fields).findByLabelText("Where VAT amount was read");
    expect(where.textContent).toContain("Read from the page image by claude-haiku-5-5, page 2");
    expect(where.textContent).not.toContain("No line of the document was cited");
    fireEvent.click(within(where).getByRole("button", { name: "Show the page" }));
    expect(screen.getByText("Page 2 of 2")).toBeTruthy();
  });
});
