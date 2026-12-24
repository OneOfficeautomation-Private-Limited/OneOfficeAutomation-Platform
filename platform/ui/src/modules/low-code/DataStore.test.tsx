import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import { MENU_SECTIONS } from "../../shell/menu";
import { DataStore } from "./DataStore";

// the list keeps its tab, open entity and search in the address (manage review SD8): each test starts from a clean one
afterEach(() => { cleanup(); history.replaceState(null, "", location.pathname); });

const entity = { id: "ent_1", name: "Suppliers", folder: "Finance", fields: [{ name: "name", type: "text", required: true, unique: true },
  { name: "country", type: "choice", choices: ["IN", "US"] }, { name: "active", type: "boolean" }], records: 1, updated: "2026-11-06T08:00:00Z" };
const record = { id: "rec_1", data: { name: "ACME", country: "IN", active: true }, updated: "2026-11-06T08:00:00Z", updated_by: "agent:Finance/Post.flow.json for ann" };

function server() {
  const calls: { method: string; url: string; body?: unknown }[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body && typeof init.body === "string" ? JSON.parse(init.body) : undefined;
    calls.push({ method, url, body });
    const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
    if (url === "/api/data/entities" && method === "GET") return ok({ entities: [entity] });
    if (url.startsWith("/api/data/entities/ent_1/records") && !url.endsWith("/history") && method === "GET") return ok({ records: [record], total: 1 });
    if (url === "/api/data/entities/ent_1/records" && method === "POST") return ok({ id: "rec_2", data: body.data });
    if (url === "/api/data/entities/ent_1/used-by") return ok({ agents: ["Finance/Post.flow.json"], records: 1 });
    if (url === "/api/data/entities/ent_1/records/rec_1/history") return ok({ versions: [
      { id: "ver_2", action: "update", value: { name: "ACME" }, changed: "2026-11-06T08:00:00Z", changed_by: "ann" },
      { id: "ver_1", action: "create", value: { name: "Acme" }, changed: "2026-11-05T08:00:00Z", changed_by: "ann" }] });
    if (url === "/api/data/entities/ent_1/records/rec_1/restore") return ok(record);
    if (url === "/api/data/entities/ent_1/records/import") return ok({ created: body.dry_run ? 0 : 1, results: [{ row: 1, ok: true }, { row: 2, ok: false, error: "Another record already has name ACME" }] });
    if (url === "/api/data/buckets" && method === "GET") return ok({ buckets: [{ id: "bkt_1", name: "Invoices", folder: "", max_mb: 25, files: 1, bytes: 2048 }] });
    if (url === "/api/data/buckets/bkt_1/files") return ok({ files: [{ path: "2026/acme.pdf", bytes: 2048, modified: "2026-11-06T08:00:00Z" }] });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

const person = (permissions: string[]) => ({ id: "1", username: "a", display_name: "A", role: "x", permissions }) as unknown as CrUser;

describe("Data store page", () => {
  it("is in the Manage menu for people who may see it", () => {
    const manage = MENU_SECTIONS.find((s) => s.id === "manage")!;
    expect(manage.pages).toContainEqual({ id: "data", label: "Data store", perm: "data.view" });
  });

  it("lists entities, opens one's records, and adds a record with its fields checked by type", async () => {
    const { api, calls } = server();
    render(<HelpProvider><DataStore api={api} user={person(["data.view", "data.edit"])} onNotice={() => {}} /></HelpProvider>);
    const row = (await screen.findByText("Suppliers")).closest("tr")!;
    expect(within(row).getByText("Finance")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "New entity" })).toBeNull();
    fireEvent.click(within(row).getByText("Suppliers"));
    const rec = (await screen.findByText("ACME")).closest("tr")!;
    expect(within(rec).getByText("Yes")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Add record" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("name (required)"), { target: { value: "Globex" } });
    fireEvent.change(within(dialog).getByLabelText("country"), { target: { value: "US" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Add" })); });
    const post = calls.find((c) => c.method === "POST")!;
    expect(post.body).toEqual({ data: { name: "Globex", country: "US", active: false } });
  });

  it("shows buckets and their files with a download link; no upload without the right to change", async () => {
    const { api } = server();
    render(<HelpProvider><DataStore api={api} user={person(["data.view"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Storage buckets" }));
    fireEvent.click(screen.getByRole("tab", { name: "Storage buckets" }));
    const b = (await screen.findByText("Invoices")).closest("tr")!;
    expect(within(b).getByText("2.0 KB")).toBeTruthy();
    fireEvent.click(within(b).getByText("Invoices"));
    const f = (await screen.findByText("2026/acme.pdf")).closest("tr")!;
    expect(within(f).getByText("Download").getAttribute("href")).toBe("/api/data/buckets/bkt_1/file?path=2026%2Facme.pdf");
    expect(screen.queryByRole("button", { name: "Upload" })).toBeNull();
  });

  it("counts one entity and one bucket in the singular (RU-068)", async () => {
    const { api } = server();
    render(<HelpProvider><DataStore api={api} user={person(["data.view"])} onNotice={() => {}} /></HelpProvider>);
    expect(await screen.findByText("1 entity")).toBeTruthy();
    fireEvent.mouseDown(screen.getByRole("tab", { name: "Storage buckets" }));
    fireEvent.click(screen.getByRole("tab", { name: "Storage buckets" }));
    expect(await screen.findByText("1 bucket")).toBeTruthy();
  });

  it("starts a new entity with field 1 empty and 'name' only as a hint (RU-067)", async () => {
    const { api } = server();
    render(<HelpProvider><DataStore api={api} user={person(["data.view", "data.edit", "data.manage"])} onNotice={() => {}} /></HelpProvider>);
    await screen.findByText("Suppliers");
    fireEvent.click(screen.getByRole("button", { name: "New entity" }));
    const dialog = await screen.findByRole("dialog");
    const field1 = within(dialog).getByLabelText("Field 1 name") as HTMLInputElement;
    expect(field1.value).toBe("");
    expect(field1.placeholder).toBe("name");
    fireEvent.change(field1, { target: { value: "customer" } });
    expect(field1.value).toBe("customer");
  });

  it("pages, sorts and searches records on the server, waiting until typing stops (manage review SD8)", async () => {
    const { api, calls } = server();
    history.replaceState(null, "", location.pathname + "#/data?entity=ent_1");
    render(<HelpProvider><DataStore api={api} user={person(["data.view", "data.edit"])} onNotice={() => {}} /></HelpProvider>);
    await screen.findByText("ACME");
    const first = calls.filter((c) => c.url.includes("/records")).pop()!;
    expect(first.url).toBe("/api/data/entities/ent_1/records?limit=50&offset=0");
    fireEvent.click(screen.getByRole("button", { name: "country" }));
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    expect(calls.filter((c) => c.url.includes("/records")).pop()!.url).toContain("sort=country");
    expect(location.hash).toContain("sort=country");
    vi.useFakeTimers();
    try {
      const before = calls.length;
      fireEvent.change(screen.getByLabelText("Search records"), { target: { value: "ac" } });
      fireEvent.change(screen.getByLabelText("Search records"), { target: { value: "acm" } });
      expect(calls.length).toBe(before);
      await act(async () => { vi.advanceTimersByTime(350); });
    } finally { vi.useRealTimers(); }
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    const searched = calls.filter((c) => c.url.includes("q=")).map((c) => c.url);
    expect(searched).toEqual([expect.stringContaining("q=acm")]);
    expect(screen.getByText("Export CSV").getAttribute("href")).toContain("/records.csv?q=acm");
  });

  it("shows a record's history and restores a version (manage review SD5)", async () => {
    const { api, calls } = server();
    history.replaceState(null, "", location.pathname + "#/data?entity=ent_1");
    render(<HelpProvider><DataStore api={api} user={person(["data.view", "data.edit"])} onNotice={() => {}} /></HelpProvider>);
    const rec = (await screen.findByText("ACME")).closest("tr")!;
    fireEvent.pointerDown(within(rec).getByRole("button", { name: "Actions for record rec_1" }), { button: 0, pointerType: "mouse" });
    fireEvent.click(await screen.findByRole("menuitem", { name: "History" }));
    const dialog = await screen.findByRole("dialog");
    expect(await within(dialog).findByText("Changed")).toBeTruthy();
    expect(within(dialog).getByText("Added")).toBeTruthy();
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: /Restore the version/ })); });
    expect(calls.find((c) => c.url.endsWith("/records/rec_1/restore"))!.body).toEqual({ version: "ver_1" });
  });

  it("checks a CSV file first and shows the errors per row before adding (manage review SD8)", async () => {
    const { api, calls } = server();
    history.replaceState(null, "", location.pathname + "#/data?entity=ent_1");
    render(<HelpProvider><DataStore api={api} user={person(["data.view", "data.edit"])} onNotice={() => {}} /></HelpProvider>);
    await screen.findByText("ACME");
    const file = new File(["name,country\nGlobex,US\nACME,IN\n"], "suppliers.csv", { type: "text/csv" });
    await act(async () => { fireEvent.change(screen.getByLabelText("CSV file to import"), { target: { files: [file] } }); });
    const dialog = await screen.findByRole("dialog");
    expect(await within(dialog).findByText("Another record already has name ACME")).toBeTruthy();
    expect(calls.find((c) => c.url.endsWith("/records/import"))!.body).toEqual({ rows: [{ name: "Globex", country: "US" }, { name: "ACME", country: "IN" }], dry_run: true });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Add 1 record" })); });
    expect(calls.filter((c) => c.url.endsWith("/records/import")).pop()!.body).toMatchObject({ dry_run: false });
  });

  it("names the agents that use an entity in the delete prompt (manage review SD4)", async () => {
    const { api } = server();
    render(<HelpProvider><DataStore api={api} user={person(["data.view", "data.manage"])} onNotice={() => {}} /></HelpProvider>);
    const row = (await screen.findByText("Suppliers")).closest("tr")!;
    fireEvent.pointerDown(within(row).getByRole("button", { name: "Actions for Suppliers" }), { button: 0, pointerType: "mouse" });
    fireEvent.click(await screen.findByRole("menuitem", { name: "Delete…" }));
    expect(await screen.findByText("Finance/Post.flow.json")).toBeTruthy();
  });
});
