import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { SampleApi, type HeldFile, type ValueHistory } from "./api";
import { App } from "./App";
import { HttpDocFlowApi, historyOf, heldOf } from "./http";
import { enginesLine } from "./review/History";
import { UploadFiles } from "./upload";

/** DocFlow 4.1 on the screens: value history on the review screen (board "DDI · Value history A") and files held at
 * intake in the Inbox (board "DDI · Held files A"). */

const go = async (hash: string) => { await act(async () => { location.hash = hash; window.dispatchEvent(new HashChangeEvent("hashchange")); }); };
afterEach(() => { cleanup(); location.hash = ""; });

function fake(routes: Record<string, unknown>) {
  const calls: { method: string; url: string; body: unknown }[] = [];
  const fetcher = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    calls.push({ method: init?.method ?? "GET", url, body: init?.body });
    const path = url.replace("/api/docflow", "").split("?")[0];
    const key = Object.keys(routes).find((k) => path === k.split(" ").pop() && (k.includes(" ") ? k.startsWith(init?.method ?? "GET") : true));
    if (!key) return new Response(JSON.stringify({ detail: "Not Found" }), { status: 404 });
    return new Response(JSON.stringify(routes[key]), { status: 200 });
  }) as typeof fetch;
  return { api: new HttpDocFlowApi("/api/docflow", fetcher), calls };
}

const DF_HISTORY = {
  documentId: "d1", fileName: "INV-1.pdf", status: "validated", derived: false,
  values: [
    { field: "total", event: "read", value: 1204.0, confidence: 0.71, engine: "llm-local", model: "qwen3:8b", page: 1, grounded: true, at: "2026-11-14T09:42:00Z" },
    { field: "lines", event: "read", value: [{ a: 1 }, { a: 2 }], confidence: 0.8, engine: "builtin-rules", page: 1, at: "2026-11-14T09:42:00Z" },
    { field: "supplier_code", event: "filled", value: "SUP-0098", previous: null, confidence: 1, by: "process checks", note: "from a lookup table", at: "2026-11-14T09:42:01Z" },
    { field: "total", event: "corrected", value: 1240.0, previous: 1204.0, confidence: 1, by: "Omar Ali", at: "2026-11-14T10:04:00Z" },
    { field: null, event: "note", note: "Checked against the PO", by: "Omar Ali", value: null, at: "2026-11-14T10:05:00Z" },
  ],
  calls: [
    { step: "ocr_printed", engine: "tesseract", model: null, pages: 1, credits: 0, runsLocally: true, ai: false, at: "2026-11-14T09:41:58Z" },
    { step: "extract_schema", engine: "llm-local", model: "qwen3:8b", pages: 1, credits: 0, runsLocally: true, ai: true, at: "2026-11-14T09:42:00Z" },
  ],
};

describe("value history and held files from DocFlow", () => {
  it("says who read each value in words, the model on this server, tables as rows, and names the steps", () => {
    const h = historyOf(DF_HISTORY);
    expect(h.values[0]).toMatchObject({ field: "total", event: "read", value: "1204", by: "qwen3:8b on this server", page: 1, grounded: true, confidence: 0.71 });
    expect(h.values[1]).toMatchObject({ value: "2 rows", by: "Rules extractor" });
    expect(h.values[2]).toMatchObject({ event: "filled", by: "Process check", note: "from a lookup table" });
    expect(h.values[2].previous).toBeUndefined();
    expect(h.values[3]).toMatchObject({ event: "corrected", value: "1240", previous: "1204", by: "Omar Ali" });
    expect(h.calls.map((c) => [c.step, c.engine, c.model ?? null, c.local])).toEqual([["Read the page", "Tesseract", null, true],
      ["Read the fields", "Self-hosted model", "qwen3:8b", true]]);
    expect(enginesLine(h.calls)).toBe("Read by Tesseract on this server (1 page, no cost) and qwen3:8b on this server (1 page, no cost)");
  });

  it("asks DocFlow 4.1 for the history and the held files; an older DocFlow has neither", async () => {
    const { api, calls } = fake({ "/v2/documents/d1/history": DF_HISTORY, "/df/quarantine": [] });
    expect((await api.valueHistory("d1"))?.values).toHaveLength(5);
    expect(calls[0].url).toBe("/api/docflow/v2/documents/d1/history");
    expect(await api.heldFiles()).toEqual([]);
    expect(calls[1].url).toBe("/api/docflow/df/quarantine?status=all");
    const old = fake({});
    expect(await old.api.valueHistory("d1")).toBeNull();
    expect(await old.api.heldFiles()).toEqual([]);
  });

  it("maps a held file, says how it came in, and does not offer to release a program or a PDF with a password", async () => {
    const row = { id: "q1", flowId: "ap", flowName: "AP invoices", fileName: "INV-88412.pdf", size: 421888, reason: "executable",
      reasonText: "It is a program, not a document", message: "It is a program, not a document: a Windows program", source: "email",
      status: "held" as const, createdAt: "2026-12-01T08:15:00Z" };
    expect(heldOf(row)).toMatchObject({ id: "q1", processId: "ap", processName: "AP invoices", cameIn: "by e-mail", canRelease: false });
    expect(heldOf({ ...row, reason: "macros", source: "folder" })).toMatchObject({ cameIn: "from a folder", canRelease: true });
    expect(heldOf({ ...row, reason: "password", flowId: null, flowName: null, source: "api" })).toMatchObject({ processId: null, cameIn: "through the API", canRelease: false });
    const { api, calls } = fake({ "POST /df/quarantine/q2/release": { documentId: "d9" }, "DELETE /df/quarantine/q1": {} });
    expect(await api.releaseHeld("q2")).toEqual({ documentId: "d9" });
    await api.deleteHeld("q1");
    expect(calls.map((c) => c.method + " " + c.url)).toEqual(["POST /api/docflow/df/quarantine/q2/release", "DELETE /api/docflow/df/quarantine/q1"]);
  });

  it("names the files an upload had held, while the others went on", async () => {
    const { api } = fake({ "POST /df/flows/ap/documents": { documents: [
      { fileName: "invoice.pdf", quarantined: { code: "QUARANTINED", message: "'invoice.pdf' is held in quarantine: It is a program, not a document." } },
      { fileName: "good.pdf", documentId: "d2" }] } });
    const r = await api.addDocuments([new File(["x"], "invoice.pdf"), new File(["y"], "good.pdf")], "ap");
    expect(r.held).toEqual([{ fileName: "invoice.pdf", message: "'invoice.pdf' is held in quarantine: It is a program, not a document." }]);
    const plain = fake({ "POST /df/flows/ap/documents": { documents: [{ fileName: "good.pdf", documentId: "d2" }] } });
    expect((await plain.api.addDocuments([new File(["y"], "good.pdf")], "ap")).held).toBeUndefined();
  });
});

/** The sample invoice approved, with a correction in its history. */
class ApprovedApi extends SampleApi {
  async valueHistory(): Promise<ValueHistory | null> {
    return { derived: false, calls: [{ step: "Read the fields", engine: "Self-hosted model", model: "qwen3:8b", pages: 2, credits: 0, local: true, ai: true, at: "2026-11-14T09:42:00Z" }],
      values: [
        { field: "total", event: "read", value: "47,917.34", confidence: 0.71, by: "qwen3:8b on this server", page: 2, grounded: true, at: "2026-11-14T09:42:00Z" },
        { field: "total", event: "corrected", value: "47,971.34", previous: "47,917.34", confidence: 1, by: "Omar Ali", at: "2026-11-14T10:04:00Z" },
        { field: "total", event: "approved", value: "47,971.34", confidence: 1, by: "Omar Ali", at: "2026-11-14T10:05:00Z" },
        { field: null, event: "note", value: "", note: "Checked against the PO", by: "Omar Ali", at: "2026-11-14T10:05:00Z" },
      ] };
  }
}
class OldDocFlowApi extends SampleApi { async valueHistory() { return null; } async heldFiles() { return [] as HeldFile[]; } }

describe("value history on the review screen", () => {
  it("opens a field's steps under it, and every value with the engines that read it in its own view", async () => {
    render(<App api={new ApprovedApi()} />);
    await go("#/review/scan_0457");
    const fields = await screen.findByRole("region", { name: "Fields" });
    const link = await within(fields).findByRole("button", { name: "Show the history of Total" });
    expect(link.getAttribute("aria-expanded")).toBe("false");
    fireEvent.click(link);
    const steps = within(fields).getByRole("list", { name: "History of Total" });
    const items = within(steps).getAllByRole("listitem").map((li) => li.textContent);
    expect(items[0]).toContain("Read 47,917.34");
    expect(items[0]).toContain("qwen3:8b on this server · 71% · page 2 · the words are on the page");
    expect(items[1]).toContain("Corrected to 47,971.34 by Omar Ali");
    expect(items[1]).toContain("was 47,917.34");
    expect(items[2]).toContain("Approved by Omar Ali");
    fireEvent.click(within(fields).getByRole("button", { name: "Hide the history of Total" }));
    expect(within(fields).queryByRole("list", { name: "History of Total" })).toBeNull();

    fireEvent.click(within(fields).getByRole("button", { name: "History of every value" }));
    const every = within(fields).getByRole("table", { name: "Every value" });
    expect(within(every).getAllByRole("row")).toHaveLength(5);
    expect(every.textContent).toContain("Whole document");
    expect(every.textContent).toContain("Checked against the PO");
    expect(within(fields).getByRole("table", { name: "Engines that read it" }).textContent).toContain("qwen3:8b");
  });

  it("shows no history link or view with a DocFlow older than 4.1", async () => {
    render(<App api={new OldDocFlowApi()} />);
    await go("#/review/scan_0457");
    const fields = await screen.findByRole("region", { name: "Fields" });
    await within(fields).findByText("NEEDS YOUR CHECK");
    expect(within(fields).queryByRole("button", { name: /history/i })).toBeNull();
  });
});

describe("files held at intake in the Inbox", () => {
  it("lists held files with why; Release waits for the person to say they know the sender; Delete keeps a record", async () => {
    const api = new SampleApi();
    render(<App api={api} />);
    await go("#/inbox");
    const needs = await screen.findByRole("region", { name: "Needs you" });
    fireEvent.click(await within(needs).findByRole("button", { name: "Held at intake (2)" }));
    const table = await within(needs).findByRole("table", { name: "Files held at intake" });
    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows.map((r) => r.querySelector("td b")?.textContent)).toEqual(["INV-88412.pdf", "Order form 2026.docx"]);
    expect(rows[0].textContent).toContain("A program");
    expect(within(rows[0]).queryByRole("button", { name: "Release…" })).toBeNull();      // a program cannot be read anyway
    fireEvent.click(within(rows[1]).getByRole("button", { name: "Release…" }));
    const dialog = await screen.findByRole("dialog", { name: "Release Order form 2026.docx?" });
    expect(dialog.textContent).toContain("Its macros are not run");
    const release = within(dialog).getByRole("button", { name: "Release" });
    expect((release as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(within(dialog).getByRole("checkbox", { name: "I know who sent this file and expected it" }));
    expect((release as HTMLButtonElement).disabled).toBe(false);
    await act(async () => { fireEvent.click(release); });
    expect((await api.heldFiles()).find((h) => h.id === "q2")?.status).toBe("released");

    fireEvent.click(await within(needs).findByRole("button", { name: "Held at intake (1)" }));
    const left = await within(needs).findByRole("table", { name: "Files held at intake" });
    fireEvent.click(within(left).getByRole("button", { name: "Delete" }));
    const confirm = await screen.findByRole("dialog", { name: "Delete INV-88412.pdf?" });
    await act(async () => { fireEvent.click(within(confirm).getByRole("button", { name: "Delete" })); });
    expect((await api.heldFiles()).find((h) => h.id === "q1")?.status).toBe("deleted");
    fireEvent.click(await within(needs).findByRole("button", { name: "Held at intake (0)" }));
    fireEvent.change(within(needs).getByLabelText("Show files"), { target: { value: "decided" } });
    const done = within(needs).getByRole("table", { name: "Files released or deleted" });
    expect(done.textContent).toContain("Released");
    expect(done.textContent).toContain("Deleted");
    expect(within(done).getAllByRole("link", { name: "open the document" }).length).toBeGreaterThan(0);
  });

  it("has no Held at intake view when nothing was held (or DocFlow is older than 4.1)", async () => {
    render(<App api={new OldDocFlowApi()} />);
    await go("#/inbox");
    const needs = await screen.findByRole("region", { name: "Needs you" });
    expect(within(needs).queryByRole("button", { name: /Held at intake/ })).toBeNull();
  });

  it("says after an upload which files were held and that the others were added", async () => {
    class HoldingApi extends SampleApi {
      async addDocuments(files: File[], processId: string) {
        await super.addDocuments(files.slice(1), processId);
        return { processId, held: [{ fileName: files[0].name, message: "It is a program, not a document" }] };
      }
    }
    render(<UploadFiles api={new HoldingApi()} process={{ id: "ap-invoices", name: "AP invoices", folder: "" }} inputId="up" onAdded={() => {}} />);
    const input = document.getElementById("up") as HTMLInputElement;
    fireEvent.change(input, { target: { files: [new File(["x"], "setup.pdf"), new File(["y"], "inv.pdf")] } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Start processing" })); });
    const note = screen.getByRole("status", { name: "Files held at intake" });
    expect(note.textContent).toContain("1 of 2 added.");
    expect(note.textContent).toContain("setup.pdf (It is a program, not a document)");
  });
});

describe("reading again what the rules left (DocFlow 4.2, board DDI · Read again A)", () => {
  it("is a step of the route and a choice beside the other routing choices", async () => {
    const api = new SampleApi();
    render(<App api={api} />);
    await go("#/engines/routing");
    const route = await screen.findByRole("region", { name: "How a page is routed" });
    expect(within(route).getByText("Read again what is left")).toBeTruthy();
    expect(within(route).getByText("6 · SKIPPED")).toBeTruthy();
    expect(within(route).getByText("7 · ALWAYS")).toBeTruthy();
    expect(within(route).getByText(/when pages and fields are read again/)).toBeTruthy();
    fireEvent.click(within(route).getByRole("button", { name: "Show advanced settings" }));
    const choice = within(route).getByLabelText("When the rules leave fields to a person, read again with") as HTMLSelectElement;
    expect([...choice.options].map((o) => o.value)).toContain("llm-local");
    expect([...choice.options].map((o) => o.value)).not.toContain("builtin-rules");
    fireEvent.change(choice, { target: { value: "llm-local" } });
    expect(within(route).getByText("6 · LOCAL AI")).toBeTruthy();
    fireEvent.click(within(route).getByRole("button", { name: "Save routing" }));
    await act(async () => {});
    expect((await api.engines()).routing.secondRead).toBe("llm-local");
  });

  it("is not there with a DocFlow older than 4.2", async () => {
    class OldRouting extends SampleApi {
      async engines() { const e = await super.engines(); const { secondRead: _, ...routing } = e.routing; return { ...e, routing }; }
    }
    render(<App api={new OldRouting()} />);
    await go("#/engines/routing");
    const route = await screen.findByRole("region", { name: "How a page is routed" });
    expect(within(route).queryByText("Read again what is left")).toBeNull();
    expect(within(route).getByText("6 · ALWAYS")).toBeTruthy();
  });

  it("shows on the Engines overview which engine reads again what the rules left, with its model", async () => {
    class WithQwen extends SampleApi {
      async engines() {
        const e = await super.engines();
        return { ...e, routing: { ...e.routing, secondRead: "llm-local" },
          options: e.options.map((o) => ({ ...o, engines: o.engines.map((x) => x.id === "llm-local" ? { ...x, model: "qwen3:8b", does: "qwen3:8b reads the fields" } : x) })) };
      }
    }
    render(<App api={new WithQwen()} />);
    await go("#/engines/overview");
    expect(await screen.findByText(/Fields the rules left: Self-hosted model \(qwen3:8b\)/)).toBeTruthy();
    expect(screen.getAllByText("qwen3:8b reads the fields").length).toBeGreaterThan(0);
  });

  it("says on the Engines overview when nothing reads them again, and nothing with a DocFlow older than 4.2", async () => {
    render(<App api={new SampleApi()} />);
    await go("#/engines/overview");
    expect(await screen.findByText(/Fields the rules left: off, sent to a person/)).toBeTruthy();
    cleanup();
    class OldRouting extends SampleApi {
      async engines() { const e = await super.engines(); const { secondRead: _, ...routing } = e.routing; return { ...e, routing }; }
    }
    render(<App api={new OldRouting()} />);
    await go("#/engines/overview");
    expect(await screen.findByText(/Pages under 85%/)).toBeTruthy();
    expect(screen.queryByText(/Fields the rules left/)).toBeNull();
  });
});
