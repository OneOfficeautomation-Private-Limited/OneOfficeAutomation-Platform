import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import { KnowledgeBases, usedByWords } from "./KnowledgeBases";

/** Knowledge bases after the upgrade review of 20 Dec 2026 (B2, B15, B16, B22, B24-B26), against a stand-in server. */
afterEach(cleanup);

const person = (permissions: string[]) => ({ id: "1", username: "jane", display_name: "Jane", role: "bot_creator", permissions }) as unknown as CrUser;
const settings = { passage_size: 1000, overlap: 150, embedding_connection: "", file_types: ["md", "pdf"], min_similarity: 0.3, refresh: "off", rerank: false };

function server() {
  const calls: { method: string; url: string; body?: Record<string, unknown> }[] = [];
  const src = { id: "kb_1", name: "Order policies", files: [{ name: "returns.md", bytes: 2048, added: "2026-12-20T08:00:00Z" }], web_pages: [], records: [] as unknown[],
    documents: [{ source: "returns.md", passages: 3, characters: 2400, folder: "" }], last_refresh: { at: "2026-12-20T08:00:00Z", by: "jane", ok: true, passages: 3, documents: 1, by_meaning: false },
    settings, web_pages_allowed: false, records_allowed: true, entities: ["Orders"] };
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    const ok = (d: unknown) => new Response(JSON.stringify(d), { status: 200 });
    if (url === "/api/knowledge-bases") return ok({ knowledge_bases: [
      { id: "kb_1", name: "Order policies", folder: "", description: "Returns and delivery", passages: 3, documents: 1, bytes: 2048, created: "", created_by: "jane", updated: "2026-12-20T08:00:00Z", settings },
      { id: "kb_2", name: "Payroll", folder: "HR", passages: 0, documents: 0, bytes: 0, created: "", created_by: "jane", settings }] });
    if (url === "/api/knowledge-bases/kb_1/sources") return ok(src);
    if (url === "/api/knowledge-bases/kb_1/sources/records") { src.records = [{ entity: body.entity, max: body.max }]; return ok(src); }
    if (url === "/api/knowledge-bases/kb_1/documents/folder") { src.documents[0].folder = body.folder; return ok(src); }
    if (url === "/api/knowledge-bases/kb_1/settings") return ok({ ok: true });
    if (url === "/api/knowledge-bases/kb_1/passages?source=returns.md") return ok({ passages: [{ seq: 1, text: "Goods may be returned within 30 days." }] });
    if (url === "/api/ai-try/connections") return ok({ connections: ["local", "embed"], default: "local" });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no " + url } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

describe("Knowledge bases (B2, B22)", () => {
  it("says which agents may use each base, searches and filters", async () => {
    const { api } = server();
    render(<HelpProvider><KnowledgeBases api={api} user={person(["repo.view", "knowledge.manage"])} onNotice={() => {}} /></HelpProvider>);
    expect((await screen.findByText("Order policies")).closest("tr")!.textContent).toContain("All folders");
    expect(screen.getByText("Agents in HR")).toBeTruthy();
    expect(usedByWords("")).toBe("All folders");
    fireEvent.change(screen.getByLabelText("Show"), { target: { value: "empty" } });
    expect(screen.queryByText("Order policies")).toBeNull();
    fireEvent.change(screen.getByLabelText("Show"), { target: { value: "" } });
    fireEvent.change(screen.getByLabelText("Search knowledge bases"), { target: { value: "returns" } });
    expect(screen.getByText("Order policies")).toBeTruthy();
    expect(screen.queryByText("Payroll")).toBeNull();
  });
});

describe("A knowledge base's page (B15, B16, B24, B25, B26)", () => {
  const open = async (api: CrApi) => {
    render(<HelpProvider><KnowledgeBases api={api} user={person(["repo.view", "knowledge.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByText("Order policies"));
    return screen.findByRole("dialog", { name: "Knowledge base Order policies" });
  };

  it("shows the last refresh, its files, and adds an entity's records", async () => {
    const { api, calls } = server();
    const page = await open(api);
    expect(await within(page).findByText(/Last refreshed/)).toBeTruthy();
    expect(within(page).getByRole("table", { name: "Files" }).textContent).toContain("returns.md");
    fireEvent.change(within(page).getByLabelText("Entity"), { target: { value: "Orders" } });
    await act(async () => { fireEvent.click(within(page).getByRole("button", { name: "Add records" })); });
    expect(calls.find((c) => c.url.endsWith("/sources/records"))!.body).toEqual({ entity: "Orders", max: 1000 });
    expect(within(page).getByRole("table", { name: "Records" }).textContent).toContain("Up to 1000 records");
  });

  it("opens a document's passages and limits it to a folder", async () => {
    const { api, calls } = server();
    const page = await open(api);
    fireEvent.click(within(page).getByRole("tab", { name: "Documents (1)" }));
    await act(async () => { fireEvent.click(within(page).getByRole("button", { name: "Passages" })); });
    expect(await screen.findByText("Goods may be returned within 30 days.")).toBeTruthy();
    fireEvent.click(within(screen.getByRole("dialog", { name: "returns.md" })).getAllByRole("button", { name: "Close" }).at(-1)!);
    fireEvent.click(within(page).getByRole("button", { name: "Limit…" }));
    const d = await screen.findByRole("dialog", { name: "Limit returns.md" });
    fireEvent.change(within(d).getByLabelText(/Only for the people and agents of folder/), { target: { value: "Finance" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    expect(calls.find((c) => c.url.endsWith("/documents/folder"))!.body).toEqual({ source: "returns.md", folder: "Finance" });
    expect(within(page).getByText("People and agents of Finance")).toBeTruthy();
  });

  it("saves its settings with re-ranking and the embedding connection", async () => {
    const { api, calls } = server();
    const page = await open(api);
    fireEvent.click(within(page).getByRole("tab", { name: "Settings" }));
    await screen.findAllByRole("option", { name: "embed" });
    fireEvent.change(within(page).getByLabelText(/Embedding connection/), { target: { value: "embed" } });
    fireEvent.click(within(page).getByRole("checkbox", { name: /Re-rank/ }));
    await act(async () => { fireEvent.click(within(page).getByRole("button", { name: "Save settings" })); });
    expect(calls.find((c) => c.url.endsWith("/settings"))!.body).toMatchObject({ embedding_connection: "embed", rerank: true, file_types: ["md", "pdf"], passage_size: 1000 });
  });
});
