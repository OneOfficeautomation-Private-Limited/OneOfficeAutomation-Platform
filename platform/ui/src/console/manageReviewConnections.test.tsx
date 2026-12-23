import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser } from "../api/cr";
import { HelpProvider } from "../components";
import { Connections, headerRows, headersOut, settingsText } from "./Connections";
import { Globals } from "./Globals";
import { ModelConnections, usedText } from "./ModelConnections";
import { ModelNames } from "./ModelNames";

/** Manage review 22 Dec 2026: Connections (CN2, CN4-CN7, CN9, CN10) and Shared values (SD2-SD5, SD9) pages. */
afterEach(cleanup);
beforeEach(() => { history.replaceState(null, "", "#/"); });

type Call = { method: string; url: string; body?: Record<string, unknown> };
function server(routes: (c: Call) => unknown) {
  const calls: Call[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const c: Call = { method: init.method ?? "GET", url, body: init.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(c);
    const out = routes(c);
    if (out instanceof Response) return out;
    if (out === undefined) return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
    return new Response(JSON.stringify(out), { status: 200 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}
const fail = (code: string, message: string) => new Response(JSON.stringify({ error: { code, message } }), { status: 409 });
const user = (permissions: string[]) => ({ id: "1", username: "admin", display_name: "Admin", role: "admin", permissions }) as unknown as CrUser;
const KINDS = [{ package: "ooa.rest", name: "REST Web Service", inputs: [{ name: "base_url" }, { name: "headers" }, { name: "bearer_token", credential: true }] }];
const ORDERS = { name: "Orders API", package: "ooa.rest", values: { base_url: "https://api.acme.test", headers: { "X-Team": "ap" } }, credentials: { "headers.X-Api-Key": "keys/orders/key" },
  last_test: "2026-12-22T09:00:00Z", last_test_ok: true, last_used: null };

describe("App connections (CN4, CN5, CN9, CN10, SD4, SD5)", () => {
  it("shows headers as names and values, never [object Object], and keeps vault headers apart", () => {
    expect(settingsText({ base_url: "https://x", headers: { "X-Team": "ap" } })).toBe("base_url: https://x; headers: X-Team=ap");
    const rows = headerRows(ORDERS);
    expect(rows).toEqual([{ name: "X-Team", value: "ap", vault: false }, { name: "X-Api-Key", value: "keys/orders/key", vault: true }]);
    expect(headersOut(rows)).toEqual({ headers: { "X-Team": "ap" }, credentials: { "headers.X-Api-Key": "keys/orders/key" } });
  });

  it("pages on the server with the filters in the address, tests before saving and saves headers as rows", async () => {
    history.replaceState(null, "", "#/savedconn?tab=toolkit");
    const { api, calls } = server((c) => {
      if (c.url.startsWith("/api/saved-connections?")) return { connections: [ORDERS], total: 61, all: 61, facets: { packages: ["ooa.rest"] } };
      if (c.url === "/api/connection-kinds") return { kinds: KINDS };
      if (c.url === "/api/saved-connections/test") return { ok: false, message: "You do not use the vault folder keys (headers.X-Api-Key)", checks: [] };
      if (c.method === "PUT") return { ok: true };
      return undefined;
    });
    render(<HelpProvider><Connections api={api} user={user(["globals.view", "globals.manage"])} onNotice={() => {}} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "Connections list" });
    expect(await within(table).findByText("Orders API")).toBeTruthy();
    expect(within(table).getByText("Passed")).toBeTruthy();
    expect(within(table).getByText("Never")).toBeTruthy();
    const first = calls.find((c) => c.url.startsWith("/api/saved-connections?"))!;
    expect(first.url).toContain("offset=0");
    expect(first.url).toContain("limit=50");
    // sorting goes to the server and into the address
    fireEvent.click(within(table).getByRole("button", { name: "Last used" }));
    await waitFor(() => expect(calls.some((c) => c.url.includes("sort=used"))).toBe(true));
    expect(location.hash).toContain("sort=used");
    // the dialog: header rows, Test before saving, Save
    fireEvent.click(within(table).getByText("Orders API"));
    const dialog = await screen.findByRole("dialog");
    expect((within(dialog).getByLabelText("Header 1 name") as HTMLInputElement).value).toBe("X-Team");
    expect((within(dialog).getByLabelText("Header 2 value") as HTMLInputElement).value).toBe("keys/orders/key");
    fireEvent.click(within(dialog).getByRole("button", { name: "Test" }));
    expect(await within(dialog).findByText(/You do not use the vault folder keys/)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: "Save changes" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    const put = calls.find((c) => c.method === "PUT")!;
    expect(put.body!.values).toEqual({ base_url: "https://api.acme.test", headers: { "X-Team": "ap" } });
    expect(put.body!.credentials).toEqual({ "headers.X-Api-Key": "keys/orders/key" });
  });

  it("lists the agents that use a connection in the delete prompt", async () => {
    history.replaceState(null, "", "#/savedconn?tab=toolkit");
    const { api } = server((c) => {
      if (c.url.startsWith("/api/saved-connections?")) return { connections: [ORDERS], total: 1, all: 1 };
      if (c.url === "/api/connection-kinds") return { kinds: KINDS };
      if (c.url.endsWith("/used-by")) return { agents: ["Ops/Orders.flow.json"] };
      return undefined;
    });
    render(<HelpProvider><Connections api={api} user={user(["globals.view", "globals.manage"])} onNotice={() => {}} /></HelpProvider>);
    await screen.findByText("Orders API");
    fireEvent.keyDown(screen.getByRole("button", { name: "Actions for Orders API" }), { key: "Enter" });
    fireEvent.click(await screen.findByText("Delete…"));
    expect(await screen.findByText(/Ops\/Orders.flow.json/)).toBeTruthy();
  });
});

describe("Shared values (SD2, SD3, SD4, SD5, SD9)", () => {
  const G = [{ name: "region", value: "EU", type: "text", changeable: false, description: "Where data stays", team_count: 2, updated: "2026-12-22T09:00:00Z" }];

  it("pages on the server, creates with POST and confirms a type change that removes values", async () => {
    const { api, calls } = server((c) => {
      if (c.url.startsWith("/api/globals?")) return { globals: G, total: 1, all: 1, changeable: 0 };
      if (c.url === "/api/globals/region/teams") return { team_values: [{ team_id: "t1", team_name: "Sales", value: "US" }] };
      if (c.url === "/api/teams") return { teams: [] };
      if (c.url === "/api/globals" && c.method === "POST") return { ok: true };
      if (c.url === "/api/globals/region" && c.method === "PUT") return c.body!.confirm_drop ? { ok: true } : fail("CR.CONFIRM", "Changing region to number removes 1 team value that do not fit");
      return undefined;
    });
    render(<HelpProvider><Globals api={api} user={user(["globals.view", "globals.manage"])} onNotice={() => {}} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "Shared values list" });
    expect(await within(table).findByText("$global.region")).toBeTruthy();
    expect(within(table).getByText(/2 team values/)).toBeTruthy();
    expect(calls[0].url).toContain("offset=0");
    // a new value is created with POST, never a PUT that could overwrite
    fireEvent.click(screen.getByRole("button", { name: "Create value" }));
    let dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("Name (letters, digits and _)"), { target: { value: "limit" } });
    fireEvent.change(within(dialog).getByLabelText("Value"), { target: { value: "5" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Create value" }));
    await waitFor(() => expect(calls.some((c) => c.url === "/api/globals" && c.method === "POST")).toBe(true));
    // editing: team values come on demand; a type change is confirmed first
    fireEvent.click(await within(table).findByText("$global.region"));
    dialog = await screen.findByRole("dialog");
    expect(await within(dialog).findByText("Sales")).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("Type"), { target: { value: "number" } });
    fireEvent.change(within(dialog).getByLabelText("Value"), { target: { value: "7" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Save changes" }));
    const ask = await within(dialog).findByText(/removes 1 team value/);
    expect(ask).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: "Save and remove them" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.body!.confirm_drop === true && c.body!.mode === "existing")).toBe(true));
  });

  it("shows earlier versions and restores one", async () => {
    const { api, calls } = server((c) => {
      if (c.url.startsWith("/api/globals?")) return { globals: G, total: 1, all: 1, changeable: 0 };
      if (c.url === "/api/globals/region/history") return { versions: [
        { id: "v2", action: "update", value: { value: "EU" }, changed: "2026-12-22T09:00:00Z", changed_by: "admin" },
        { id: "v1", action: "create", value: { value: "US" }, changed: "2026-12-21T09:00:00Z", changed_by: "jane" }] };
      if (c.url === "/api/globals/region/restore") return { ok: true };
      return undefined;
    });
    render(<HelpProvider><Globals api={api} user={user(["globals.view", "globals.manage"])} onNotice={() => {}} /></HelpProvider>);
    await screen.findByText("$global.region");
    fireEvent.keyDown(screen.getByRole("button", { name: "Actions for $global.region" }), { key: "Enter" });
    fireEvent.click(await screen.findByText("Earlier versions"));
    const versions = await screen.findByRole("table", { name: "Versions list" });
    expect(within(versions).getByText("US")).toBeTruthy();
    expect(within(versions).getAllByRole("button", { name: "Restore" }).length).toBe(1);
    fireEvent.click(within(versions).getByRole("button", { name: "Restore" }));
    await waitFor(() => expect(calls.some((c) => c.url === "/api/globals/region/restore" && c.body!.version === "v1")).toBe(true));
  });

  it("previews a CSV import before saving", async () => {
    const { api, calls } = server((c) => {
      if (c.url.startsWith("/api/globals?")) return { globals: [], total: 0, all: 0, changeable: 0 };
      if (c.url === "/api/globals/import") return c.body!.apply ? { rows: [], saved: 1, errors: 0 }
        : { rows: [{ row: 2, name: "fresh", action: "create" }, { row: 3, name: "bad name", error: "Shared value names use letters" }], saved: 0, errors: 1 };
      return undefined;
    });
    render(<HelpProvider><Globals api={api} user={user(["globals.view", "globals.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByRole("button", { name: "Import CSV" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("Or paste the CSV"), { target: { value: "name,value\nfresh,1\nbad name,2" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Preview" }));
    expect(await within(dialog).findByText("Shared value names use letters")).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: "Import 1 row" }));
    await waitFor(() => expect(calls.some((c) => c.url === "/api/globals/import" && c.body!.apply === true)).toBe(true));
  });
});

describe("Model connections and names (CN1, CN2, CN6, CN7)", () => {
  const CONNS = [{ name: "gpt", provider: "openai", model: "gpt-4o-mini", hidden: true, key_ref: null, base_url: null, local: false }];

  it("says what uses a connection before a delete", () => {
    expect(usedText({ model_names: ["document-extract"], fallback_of: [], default: true, agents: ["Ops/A.flow.json"] }))
      .toContain("model name document-extract, the default connection, 1 agent (Ops/A.flow.json)");
    expect(usedText({ model_names: [], fallback_of: [], default: false, agents: [] })).toBe(" Nothing uses it.");
  });

  it("shows viewers that the key is hidden", async () => {
    const { api } = server((c) => {
      if (c.url === "/api/connections") return { connections: CONNS };
      if (c.url === "/api/ai/v1/aliases") return { aliases: [], default: { chosen: "", defaultConnection: "gpt" } };
      return undefined;
    });
    render(<HelpProvider><ModelConnections api={api} user={user(["connections.view"])} onNotice={() => {}} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "Model connections list" });
    await within(table).findByText("gpt");
    expect(screen.queryByRole("button", { name: "Create connection" })).toBeNull();
  });

  it("asks to confirm a host change when saving", async () => {
    const { api, calls } = server((c) => {
      if (c.url === "/api/connections") return { connections: [{ ...CONNS[0], hidden: false, key_ref: "keys/openai/key", base_url: "https://api.openai.com/v1" }] };
      if (c.url === "/api/ai/v1/aliases") return { aliases: [], default: { chosen: "", defaultConnection: "gpt" } };
      if (c.url === "/api/connections/gpt" && c.method === "PUT") return c.body!.confirm_host_change ? { ok: true } : fail("CR.CONFIRM", "The connection's key would now be sent to proxy.example.org instead of api.openai.com");
      return undefined;
    });
    render(<HelpProvider><ModelConnections api={api} user={user(["connections.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByText("gpt"));
    const dialog = await screen.findByRole("dialog");
    fireEvent.click(within(dialog).getByRole("button", { name: /^Save/ }));
    expect(await within(dialog).findByText("proxy.example.org", { exact: false })).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: "Send the key to the new host" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.body!.confirm_host_change === true)).toBe(true));
  });

  it("offers Make unavailable when a model name is deleted, with the default's place", async () => {
    const ALIAS = { alias: "document-extract", connection: "gpt", fallbacks: [], thisMonth: { calls: 0, tokens: 0, cost: {}, byConnection: {}, askedBy: [] } };
    const { api, calls } = server((c) => {
      if (c.url === "/api/connections") return { connections: CONNS };
      if (c.url === "/api/ai/v1/aliases") return { aliases: [ALIAS], default: { chosen: "", defaultConnection: "gpt" } };
      if (c.url.endsWith("/after-delete")) return { alias: "document-extract", defaultConnection: "gpt", local: false, data_region: "United States" };
      if (c.url.endsWith("/unavailable")) return { ok: true };
      return undefined;
    });
    render(<HelpProvider><ModelNames api={api} user={user(["connections.manage"])} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByText("document-extract"));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Delete" })); });
    expect(await screen.findByText(/United States/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Make unavailable" }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith("/unavailable") && c.body!.unavailable === true)).toBe(true));
  });
});
