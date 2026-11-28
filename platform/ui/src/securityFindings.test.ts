import { describe, expect, it } from "vitest";
import { FORMATS, formatOf } from "./modules/document-automation/formats";
import { webAddress } from "./studio/ControlRoom";

/** What code scanning found on the screens (28 Nov 2026). */
describe("code scanning fixes", () => {
  const invoice = FORMATS.find((f) => f.id === "invoice-number")!;

  it("the invoice number format answers at once on a long run of digits, here and as saved before", () => {
    const rx = new RegExp(invoice.pattern);
    const started = Date.now();
    expect(rx.test("INV" + "1".repeat(60) + "x")).toBe(false);
    expect(Date.now() - started).toBeLessThan(500);
    for (const v of ["INV-2026-0187", "PO1234", "INV2026/0187", "AB-1/2-3"]) expect(rx.test(v)).toBe(true);
    for (const v of ["2026-0187", "INV--2026", "INV-2026-", "INVOICE1234"]) expect(rx.test(v)).toBe(false);
    // a field saved with the earlier pattern is still shown as this format
    expect(formatOf("^[A-Za-z]{1,6}(?:[-/]?\\d+)+$")?.id).toBe("invoice-number");
  });

  it("the sign-in notice link is only made for web addresses", () => {
    expect(webAddress("https://cc.example.com//")).toBe("https://cc.example.com/");
    expect(webAddress(" http://127.0.0.1:8720 ")).toBe("http://127.0.0.1:8720/");
    expect(webAddress("javascript:alert(1)")).toBeUndefined();
    expect(webAddress("cc.example.com")).toBeUndefined();
  });
});
