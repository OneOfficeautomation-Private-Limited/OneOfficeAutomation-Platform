import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi } from "../../api/cr";
import { HelpProvider } from "../../components";
import { AppView, draftKey } from "./Apps";
import { MyApps } from "./MyApps";

/** Run review part 2, My apps (M3-M6, M9, 21 Dec 2026): the server query, favourites, submissions, drafts, request ids. */
afterEach(() => { cleanup(); sessionStorage.clear(); history.replaceState(null, "", "#/my-apps"); });

type Call = { method: string; url: string; body?: Record<string, unknown> };
function fake(routes: (method: string, url: string, body: Record<string, unknown> | undefined, n: number) => unknown) {
  const calls: Call[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body && typeof init.body === "string" ? JSON.parse(init.body) : undefined;
    calls.push({ method, url, body });
    const out = routes(method, url, body, calls.length);
    if (out instanceof Error) throw out;
    if (out instanceof Response) return out;
    if (out === undefined) return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
    return new Response(JSON.stringify(out), { status: 200 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

const claims = { id: "app_c", name: "Claims", status: "live", published_by: "cara", audience: [], definition: { pages: [
  { id: "main", title: "Claim", components: [
    { id: "c", kind: "input", name: "customer", label: "Customer", type: "text" },
    { id: "send", kind: "button", label: "Send", action: { kind: "run_agent" } },
    { id: "r", kind: "result" }] }] } };
const page = (apps: unknown[]) => ({ apps, total: apps.length, counts: { all: 2, favourites: 1, recent: 0 }, folders: ["Finance"] });

describe("Run > My apps (M9)", () => {
  it("asks the server for each view and filter, keeps them in the address, and marks favourites", async () => {
    const { api, calls } = fake((m, url) => {
      if (url.startsWith("/api/apps/mine")) return page(url.includes("view=favourites") ? [{ ...claims, definition: undefined, favourite: true }]
        : [{ ...claims, definition: undefined }, { id: "app_o", name: "Orders", status: "live", folder: "Finance", acts_as_active: false }]);
      if (m === "PUT" && url === "/api/apps/app_c/favourite") return { id: "app_c", favourite: true };
      return undefined;
    });
    render(<HelpProvider><MyApps api={api} /></HelpProvider>);
    await screen.findByText("Orders");
    expect(calls[0].url).toBe("/api/apps/mine?limit=50");
    expect(screen.getByText(/owner is switched off/)).toBeTruthy();
    expect(screen.getByRole("tab", { name: "Favourites (1)" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Add Claims to favourites" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.url === "/api/apps/app_c/favourite" && c.body?.on === true)).toBe(true));
    fireEvent.click(screen.getByRole("tab", { name: "Favourites (1)" }));
    await waitFor(() => expect(calls.some((c) => c.url === "/api/apps/mine?view=favourites&limit=50")).toBe(true));
    expect(location.hash).toContain("view=favourites");
    fireEvent.change(screen.getByLabelText("Folder"), { target: { value: "Finance" } });
    await waitFor(() => expect(calls.some((c) => c.url.includes("folder=Finance"))).toBe(true));
  });

  it("lists the person's submissions across apps (M3)", async () => {
    const { api, calls } = fake((_m, url) => url.startsWith("/api/apps/mine") ? page([])
      : url.startsWith("/api/apps/submissions") ? { items: [
        { run_id: "run_1", app_id: "app_c", app_name: "Claims", button: "Send", created: "2026-12-21T10:00:00Z", status: "failed", error: "No such customer", can_open: true },
        { run_id: "run_2", app_id: "app_c", app_name: "Claims", button: "Send", created: "2026-12-21T09:00:00Z", status: "success", outputs: { ref: "C-9" }, can_open: false }], total: 2 } : undefined);
    render(<HelpProvider><MyApps api={api} /></HelpProvider>);
    fireEvent.click(await screen.findByRole("tab", { name: "My submissions" }));
    const table = await screen.findByRole("table", { name: "My submissions" });
    await within(table).findByText("No such customer");
    expect(within(table).getByText("ref: C-9")).toBeTruthy();
    expect(within(table).getByRole("link", { name: "Open run" }).getAttribute("href")).toBe("#/activity?run=run_1");
    expect(calls.some((c) => c.url === "/api/apps/submissions?limit=25")).toBe(true);
  });
});

describe("the app page", () => {
  it("keeps a half-filled form in this tab and brings it back (M5)", async () => {
    const { api } = fake((_m, url) => url === "/api/apps/app_c" ? claims : undefined);
    const first = render(<AppView api={api} appId="app_c" keepDraft />);
    fireEvent.change(await screen.findByLabelText("Customer"), { target: { value: "ACME" } });
    await waitFor(() => expect(JSON.parse(sessionStorage.getItem(draftKey("app_c")) ?? "{}").customer).toBe("ACME"));
    first.unmount();
    render(<AppView api={api} appId="app_c" keepDraft />);
    await screen.findByText(/Your entries from before are back/);
    expect((screen.getByLabelText("Customer") as HTMLInputElement).value).toBe("ACME");
    fireEvent.click(screen.getByRole("button", { name: "Clear the form" }));
    await waitFor(() => expect((screen.getByLabelText("Customer") as HTMLInputElement).value).toBe(""));
    expect(sessionStorage.getItem(draftKey("app_c"))).toBeNull();
  });

  it("sends a request id, keeps it for a retry after a network failure, and says where a long run's result goes (M4, M6)", async () => {
    let acts = 0;
    const { api, calls } = fake((m, url) => {
      if (url === "/api/apps/app_c") return claims;
      if (m === "POST" && url === "/api/apps/app_c/act") { acts++; return acts === 1 ? new TypeError("Failed to fetch") : { run_id: "run_9", message: "Sent." }; }
      if (url === "/api/apps/app_c/runs/run_9") return { status: "running" };
      return undefined;
    });
    let opened = 0;
    render(<AppView api={api} appId="app_c" followChecks={1} onSubmissions={() => { opened++; }} />);
    fireEvent.change(await screen.findByLabelText("Customer"), { target: { value: "ACME" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Send" })); });
    await waitFor(() => expect(acts).toBe(1));
    await waitFor(() => expect((screen.getByRole("button", { name: "Send" }) as HTMLButtonElement).disabled).toBe(false));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Send" })); });
    await waitFor(() => expect(acts).toBe(2));
    const ids = calls.filter((c) => c.url === "/api/apps/app_c/act").map((c) => c.body?.request_id);
    expect(typeof ids[0]).toBe("string");
    expect(ids[1]).toBe(ids[0]);
    await screen.findByText(/Still running\. Its result will be in My submissions/, undefined, { timeout: 5000 });
    fireEvent.click(screen.getByRole("button", { name: "See My submissions" }));
    expect(opened).toBe(1);
  }, 10000);
});
