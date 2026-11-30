import { describe, expect, it } from "vitest";
import { evidenceOf, fileKind, markOf, textViewOf, whereText, type V2Document } from "./evidence";

/** A scanned invoice page (model v2): two lines, the total's words on line 24 of page 1. */
const SCAN: V2Document = {
  pages: [{ number: 1 }],
  elements: [
    { id: "p1.l3", kind: "line", page: 1, box: [0.1, 0.1, 0.5, 0.12], text: "VAT ID: GB 812 3456 70" },
    { id: "p1.w10", kind: "word", page: 1, box: [0.2, 0.1, 0.25, 0.12], text: "GB", parent: "p1.l3" },
    { id: "p1.w11", kind: "word", page: 1, box: [0.26, 0.1, 0.3, 0.12], text: "812", parent: "p1.l3" },
    { id: "p1.w12", kind: "word", page: 1, box: [0.31, 0.1, 0.36, 0.12], text: "3456", parent: "p1.l3" },
    { id: "p1.w13", kind: "word", page: 1, box: [0.37, 0.1, 0.4, 0.12], text: "70", parent: "p1.l3" },
    { id: "p1.l23", kind: "line", page: 1, box: [0.6, 0.8, 0.9, 0.82], text: "Total due GBP 1,240.00" },
    { id: "p1.w90", kind: "word", page: 1, box: [0.8, 0.8, 0.9, 0.82], text: "1,240.00", parent: "p1.l23" },
  ],
  fields: [
    { path: "total", name: "total", evidence: ["p1.w90"], grounded: true, provenance: { plugin: "llm-local", model: "qwen3:8b" } },
    { path: "supplier_vat", name: "supplier_vat", evidence: ["p1.w10", "p1.w11", "p1.w12", "p1.w13"], provenance: { plugin: "builtin-rules" } },
    { path: "due_date", name: "due_date", evidence: [], inferred: true },
    { path: "lines[0].amount", name: "lines", evidence: ["p1.w90"] },
  ],
};

/** A Word invoice read as a file: a title, a table whose rows are lines 3 to 5, and a closing line. */
const WORD: V2Document = {
  pages: [{ number: 1, textOnly: true }],
  elements: [
    { id: "p1.b0", kind: "block", page: 1, text: "Contoso Supplies Ltd", blockType: "title" },
    { id: "p1.l0", kind: "line", page: 1, text: "Contoso Supplies Ltd", parent: "p1.b0" },
    { id: "p1.l1", kind: "line", page: 1, text: "Invoice no.: INV-2026-0418" },
    { id: "p1.l2", kind: "line", page: 1, text: "Description Amount", parent: "p1.t0" },
    { id: "p1.l3", kind: "line", page: 1, text: "Monitor arms 570.00", parent: "p1.t0" },
    { id: "p1.l4", kind: "line", page: 1, text: "Total due (GBP) 1,476.00", parent: "p1.t0" },
    { id: "p1.l5", kind: "line", page: 1, text: "Thank you for your business." },
    { id: "p1.t0", kind: "table", page: 1, rows: 3, cols: 2 },
    { id: "p1.t0.r0c0", kind: "cell", parent: "p1.t0", row: 0, col: 0, text: "Description", header: true },
    { id: "p1.t0.r0c1", kind: "cell", parent: "p1.t0", row: 0, col: 1, text: "Amount", header: true },
    { id: "p1.t0.r1c0", kind: "cell", parent: "p1.t0", row: 1, col: 0, text: "Monitor arms" },
    { id: "p1.t0.r1c1", kind: "cell", parent: "p1.t0", row: 1, col: 1, text: "570.00" },
    { id: "p1.t0.r2c0", kind: "cell", parent: "p1.t0", row: 2, col: 0, text: "Total due (GBP)" },
    { id: "p1.t0.r2c1", kind: "cell", parent: "p1.t0", row: 2, col: 1, text: "1,476.00" },
    { id: "p1.w9", kind: "word", page: 1, text: "1,476.00", parent: "p1.l4" },
  ],
  fields: [{ path: "total", name: "total", evidence: ["p1.w9"], grounded: true, provenance: { plugin: "docling" } }],
};

describe("evidence from DocFlow's model v2", () => {
  it("quotes the line a value was read from, marks its words and keeps their boxes on the page", () => {
    const ev = evidenceOf(SCAN, (p) => (p === "builtin-rules" ? "Rules" : p));
    expect(ev.total).toMatchObject({ lineId: "p1.l23", line: 24, page: 1, text: "Total due GBP 1,240.00", mark: [14, 22], engine: "qwen3:8b" });
    expect(ev.total!.boxes).toEqual([{ x: 0.8, y: 0.8, w: expect.closeTo(0.1, 6), h: expect.closeTo(0.02, 6) }]);
    expect(ev.supplier_vat).toMatchObject({ line: 4, mark: [8, 22], engine: "Rules" });
    expect(whereText(ev.total!)).toBe("page 1, line 24");
    expect(ev.due_date).toBeNull();                       // worked out: no line cited
    expect(Object.keys(ev)).not.toContain("lines[0].amount");
    expect(evidenceOf(null)).toEqual({});
  });

  it("finds the table, row and cell of a value in a file read as text, numbered through the file", () => {
    const ev = evidenceOf(WORD).total!;
    expect(ev).toMatchObject({ line: 5, page: null, table: 1, row: 3, cellId: "p1.t0.r2c1", cellMark: [0, 8], boxes: [] });
    expect(whereText(ev)).toBe("table 1, row 3 (line 5)");
  });

  it("lays a file without page images out as numbered lines, headings and tables", () => {
    const view = textViewOf(WORD, "Contoso-invoice-0418.docx")!;
    expect(view.fileKind).toBe("Word document");
    expect(view.blocks.map((b) => b.kind === "line" ? `${b.no}${b.heading ? "#" : ""}` : `t${b.from}-${b.to}`)).toEqual(["1#", "2", "t3-5", "6"]);
    const table = view.blocks[2];
    expect(table.kind === "table" && table.rows.map((r) => r.cells.map((c) => c.text).join("|"))).toEqual(["Description|Amount", "Monitor arms|570.00", "Total due (GBP)|1,476.00"]);
    expect(textViewOf(SCAN, "scan.pdf")).toBeUndefined();   // page images: shown as pages
  });

  it("marks words in order and names file kinds", () => {
    expect(markOf("VAT ID: GB 812 3456 70", ["GB", "812"])).toEqual([8, 14]);
    expect(markOf("Total", ["nothing"])).toBeNull();
    expect(fileKind("mail.eml")).toBe("E-mail");
    expect(fileKind("odd.xyz")).toBe("File read as text");
  });
});
