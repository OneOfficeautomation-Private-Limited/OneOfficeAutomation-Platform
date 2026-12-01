import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { SampleApi } from "../api";
import { ENGINE_SECTIONS, Engines } from "../Engines";
import { does, runs, status } from "./PluginsSection";

afterEach(cleanup);

describe("Engines > Plug-ins (1 Dec 2026)", () => {
  it("is a section of the Engines page, after Engines", () => {
    expect(ENGINE_SECTIONS.map((s) => s.id)).toEqual(["overview", "routing", "catalog", "plugins", "languages", "cost"]);
  });

  it("says what each plug-in does and how it runs, in words", () => {
    expect(does({ id: "t", name: "T", kind: "reader", runtime: "inprocess", offline: true, available: true, inputs: ["image/*"] })).toBe("Reads pages");
    expect(does({ id: "d", name: "D", kind: "reader", runtime: "http", offline: true, available: true, inputs: ["text/html"] })).toBe("Reads files");
    expect(does({ id: "l", name: "L", kind: "extractor", runtime: "inprocess", offline: true, available: true, capabilities: ["classify"] })).toBe("Reads fields, type");
    expect(runs({ id: "d", name: "D", kind: "reader", runtime: "http", offline: true, available: true, endpoint: "http://127.0.0.1:8087" })).toBe("Service, this server");
    expect(runs({ id: "c", name: "C", kind: "extractor", runtime: "inprocess", offline: false, available: true, runsLocally: false })).toBe("Cloud");
    expect(runs({ id: "o", name: "O", kind: "extractor", runtime: "inprocess", offline: false, available: true, masksPersonalData: true })).toBe("Through One CommandCenter");
    const off = (reason: string) => status({ id: "x", name: "X", kind: "reader", runtime: "http", offline: true, available: false, reason }).label;
    expect(off("option pack 'tier3_ai' not enabled")).toBe("Not switched on");
    expect(off("the service at http://127.0.0.1:8087 does not answer (ConnectError)")).toBe("Not running");
    expect(off("no API key")).toBe("Needs a key");
  });

  it("lists every plug-in with its facts, filters them, and opens one's details beside the list", async () => {
    render(<Engines api={new SampleApi()} section="plugins" />);
    const table = await screen.findByRole("table", { name: "Plug-ins list" });
    const docling = within(table).getByRole("button", { name: "Docling reader" }).closest("tr")!;
    expect(docling.textContent).toContain("Reads files");
    expect(docling.textContent).toContain("Service, this server");
    expect(docling.textContent).toContain("MIT");
    fireEvent.click(within(docling).getByRole("button", { name: "Docling reader" }));
    const side = screen.getByRole("complementary", { name: "Docling reader" });
    expect(side.textContent).toContain("Word, Excel, PowerPoint, HTML, Outlook e-mail");
    expect(side.textContent).toContain("http://127.0.0.1:8087");
    expect(side.textContent).toContain("windows/docling-host.bat");
    expect(side.textContent).toContain("checked again when this list opens, at most every 30 seconds");
    fireEvent.click(within(side).getByRole("button", { name: "Test" }));
    expect(await within(side).findByRole("status")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Runs"), { target: { value: "cloud" } });
    expect(within(table).queryByRole("button", { name: "Docling reader" })).toBeNull();
    expect(within(table).getByRole("button", { name: "Azure Document Intelligence" })).toBeTruthy();
  });
});
