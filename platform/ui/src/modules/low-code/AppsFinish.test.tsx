import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi } from "../../api/cr";
import { HelpProvider } from "../../components";
import { AppView, textOn } from "./Apps";
import { MyApps } from "./MyApps";
import { StartChoice, TEMPLATES, fromAgent, fromEntity, fromProcess, type AppStart } from "./AppStart";

/** The Apps batch of 20 Dec 2026: A11 lists, A17 start choices, A18-A21 page polish, A25 settings, Run > My apps. */
afterEach(() => { cleanup(); history.replaceState(null, "", "#/apps"); });

type Call = { method: string; url: string; body?: unknown };
function fake(routes: (method: string, url: string, body: unknown) => unknown) {
  const calls: Call[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const method = init.method ?? "GET";
    const body = init.body && typeof init.body === "string" ? JSON.parse(init.body) : undefined;
    calls.push({ method, url, body });
    const out = routes(method, url, body);
    if (out instanceof Response) return out;
    if (out === undefined) return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
    return new Response(JSON.stringify(out), { status: 200 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

const orders = { id: "app_9", name: "Orders", status: "live", definition: {
  settings: { accent: "#ffd400", language: "de-DE", logo: "https://acme.example/logo.png", after_submit: "thanks" },
  pages: [
    { id: "main", title: "Order", columns: 2, width: "narrow", components: [
      { id: "h", kind: "heading", text: "New order" },
      { id: "c", kind: "input", name: "customer", label: "Customer", type: "text", required: true },
      { id: "q", kind: "input", name: "qty", label: "Quantity", type: "number" },
      { id: "n", kind: "input", name: "note", label: "Note", type: "text", span: true },
      { id: "save", kind: "button", label: "Save", requires: ["customer"], action: { kind: "create_record" } },
      { id: "r", kind: "result" }] },
    { id: "thanks", title: "Thank you", components: [{ id: "t", kind: "text", text: "Thank you." }, { id: "r2", kind: "result" }] }] } };

describe("the app page (A18-A21, A25)", () => {
  it("marks required fields, says why a button is off, and uses the app's colour, logo, language and columns", async () => {
    const { api } = fake((_m, url) => url === "/api/apps/app_9" ? orders : undefined);
    render(<AppView api={api} appId="app_9" />);
    await screen.findByLabelText("Customer *");
    expect(screen.getByRole("button", { name: "Save" })).toHaveProperty("disabled", true);
    expect(screen.getByText("Fill in Customer first")).toBeTruthy();
    const view = document.querySelector(".cc-app-view") as HTMLElement;
    expect(view.getAttribute("lang")).toBe("de-DE");
    expect(view.hasAttribute("data-accent")).toBe(true);
    expect(view.style.getPropertyValue("--cc-app-accent-text")).toBe("#000000");   // dark text on a yellow accent
    expect(view.className).toContain("cc-app-w-narrow");
    expect(document.querySelector(".cc-app-page")!.className).toContain("cc-app-cols2");
    expect(screen.getByLabelText("Note").closest(".cc-app-span")).toBeTruthy();
    expect(screen.getByLabelText("Quantity").closest(".cc-app-span")).toBeNull();
    expect(document.querySelector("img.cc-app-logo")!.getAttribute("src")).toBe("https://acme.example/logo.png");
  });

  it("shows outputs in the app's words and language, then opens the page chosen for after a button", async () => {
    const { api } = fake((_m, url) => url === "/api/apps/app_9" ? orders
      : url === "/api/apps/app_9/act" ? { message: "Saved.", outputs: { customer: "ACME", order_total: 1234.5 } } : undefined);
    render(<AppView api={api} appId="app_9" />);
    fireEvent.change(await screen.findByLabelText("Customer *"), { target: { value: "ACME" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); });
    await screen.findByText("Thank you.");
    const out = document.querySelector(".cc-app-out")!;
    expect(within(out as HTMLElement).getByText("Customer")).toBeTruthy();       // the field's label, not "customer"
    expect(within(out as HTMLElement).getByText("Order total")).toBeTruthy();    // a name made readable
    expect(within(out as HTMLElement).getByText((1234.5).toLocaleString("de-DE"))).toBeTruthy();
  });

  it("marks the field the server names in a refusal, until it is changed (A20)", async () => {
    const plain = { ...orders, definition: { pages: [orders.definition.pages[0]] } };
    const { api } = fake((_m, url) => url === "/api/apps/app_9" ? plain : url === "/api/apps/app_9/act"
      ? new Response(JSON.stringify({ error: { code: "DATA.DUPLICATE", message: "Customer: another record already has this value", details: { field: "customer" } } }), { status: 400 }) : undefined);
    render(<AppView api={api} appId="app_9" />);
    const box = await screen.findByLabelText("Customer *");
    fireEvent.change(box, { target: { value: "ACME" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Save" })); });
    await waitFor(() => expect(box.closest(".cc-app-bad")).toBeTruthy());
    expect(screen.getAllByText(/another record already has this value/).length).toBeGreaterThan(0);
    fireEvent.change(screen.getByLabelText("Customer *"), { target: { value: "ACME 2" } });
    expect(screen.getByLabelText("Customer *").closest(".cc-app-bad")).toBeNull();
  });

  it("works out readable text for any accent colour", () => {
    expect(textOn("#ffffff")).toBe("#000000");
    expect(textOn("#174ba6")).toBe("#ffffff");
    expect(textOn("#000000")).toBe("#ffffff");
  });
});

describe("records lists (A11)", () => {
  const listApp = { id: "app_l", name: "List", status: "live", definition: { pages: [{ id: "main", title: "Orders", components: [
    { id: "list", kind: "records", entity: "Orders", title: "Orders", columns: ["customer", "amount"], export: true,
      row_buttons: [{ id: "done", kind: "button", label: "Mark done", confirm: "Mark it done?", action: { kind: "update_record" } }] }] }] } };
  it("searches, sorts by a column, and runs a row button after its question", async () => {
    const { api, calls } = fake((_m, url) => url === "/api/apps/app_l" ? listApp
      : url.startsWith("/api/apps/app_l/records/list") ? { records: [{ id: "rec_1", data: { customer: "Globex", amount: 5 } }], total: 1, page_size: 25,
        fields: [{ name: "customer" }, { name: "amount" }] }
      : url === "/api/apps/app_l/act" ? { message: "Done.", refresh: ["Orders"] } : undefined);
    render(<AppView api={api} appId="app_l" />);
    await screen.findByText("Globex");
    fireEvent.change(screen.getByRole("searchbox"), { target: { value: "glo" } });
    await waitFor(() => expect(calls.some((c) => c.url.includes("/records/list") && c.url.includes("q=glo"))).toBe(true), { timeout: 2000 });
    fireEvent.click(screen.getByRole("button", { name: /Customer/ }));
    await waitFor(() => expect(calls.some((c) => c.url.includes("sort=customer"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "Mark done Globex" }));
    expect(calls.some((c) => c.method === "POST")).toBe(false);   // asked first
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: /^Yes/ })); });
    const post = calls.find((c) => c.method === "POST" && c.url === "/api/apps/app_l/act")!;
    expect(post.body).toMatchObject({ component: "list", row_button: "done", record: "rec_1" });
    expect(screen.getByRole("button", { name: /Export/ })).toBeTruthy();
  });
});

describe("Create app choices (A17)", () => {
  it("makes a start from an entity, an agent's inputs, a process and the templates", () => {
    const e = fromEntity({ id: "ent_1", name: "Orders", folder: "", records: 0, fields: [{ name: "customer", type: "text", required: true }, { name: "amount", type: "number" },
      { name: "due date", type: "date" }] });
    const comps = e.definition.pages[0].components;
    expect(comps.filter((c) => c.kind === "input").map((c) => [c.name, c.type, !!c.required])).toEqual([["customer", "text", true], ["amount", "number", false], ["due_date", "date", false]]);
    expect(comps.find((c) => c.kind === "button")!.action).toMatchObject({ kind: "create_record", entity: "Orders", values: { customer: "{customer}", "due date": "{due_date}" } });
    expect(comps.some((c) => c.kind === "records")).toBe(true);
    const a = fromAgent("Finance/Refund.flow.json", [{ name: "orderId", type: "number", direction: "input", required: true }], "pool_7");
    expect(a.name).toBe("Refund");
    expect(a.definition.pages[0].components.find((c) => c.kind === "input")).toMatchObject({ name: "orderId", label: "Order Id", type: "number", required: true });
    expect(a.definition.pages[0].components.find((c) => c.kind === "button")!.action).toMatchObject({ kind: "run_agent", pool: "pool_7", inputs: { orderId: "{orderId}" } });
    const d = fromProcess("Invoices", "Scans");
    expect(d.definition.pages[0].components.find((c) => c.kind === "button")!.action).toMatchObject({ kind: "send_document", process: "Invoices", bucket: "Scans", file: "{document}" });
    expect(TEMPLATES.map((t) => t.make().definition.pages[0].components.length).every((n) => n > 2)).toBe(true);
  });

  it("asks what to start from and hands the builder the choice", async () => {
    const { api } = fake((_m, url) => url.startsWith("/api/data/entities") ? { entities: [{ id: "ent_1", name: "Orders", folder: "", records: 0, fields: [{ name: "customer", type: "text" }] }] } : undefined);
    let chosen: AppStart | null | undefined;
    render(<HelpProvider><StartChoice api={api} onClose={() => {}} onChosen={(x) => { chosen = x; }} /></HelpProvider>);
    const dialog = screen.getByRole("dialog", { name: "Create app" });
    fireEvent.click(within(dialog).getByRole("radio", { name: /From a data store entity/ }));
    expect(within(dialog).getByRole("button", { name: "Continue" })).toHaveProperty("disabled", true);
    fireEvent.change(await within(dialog).findByRole("combobox", { name: "Entity" }), { target: { value: "Orders" } });
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Continue" })); });
    expect(chosen!.name).toBe("Orders");
    fireEvent.click(within(dialog).getByRole("radio", { name: /^Blank/ }));
    await act(async () => { fireEvent.click(within(dialog).getByRole("button", { name: "Continue" })); });
    expect(chosen).toBeNull();
  });
});

describe("Run > My apps", () => {
  it("lists the live apps shared with the person and opens one", async () => {
    // run review M9: the server query lists only live apps shared with the person
    const { api, calls } = fake((_m, url) => url === "/api/apps/mine?limit=50" ? { apps: [{ ...orders, definition: undefined }], total: 1, counts: { all: 1, favourites: 0, recent: 0 }, folders: [] }
      : url === "/api/apps/app_9" ? orders : undefined);
    render(<HelpProvider><MyApps api={api} /></HelpProvider>);
    fireEvent.click(await screen.findByText("Orders"));
    expect(screen.queryByText("Unfinished")).toBeNull();
    await screen.findByLabelText("Customer *");
    expect(screen.getByRole("button", { name: "← My apps" })).toBeTruthy();
    expect(calls[0].url).toBe("/api/apps/mine?limit=50");
  });
});
