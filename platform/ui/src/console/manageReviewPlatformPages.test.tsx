import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrFailure, type AgentTemplate, type CrApi, type CrUser, type SeatPerson } from "../api/cr";
import { Licenses } from "./Licenses";
import { Templates, catalogueText } from "./Templates";

/** Manage review PL6, PL9, PL10 (22 Dec 2026): the Licenses Allocation list and the Templates page. */
const admin = (permissions: string[]) => ({ id: "u1", username: "admin", display_name: "Admin", role: "admin", permissions } as CrUser);
afterEach(() => { cleanup(); location.hash = ""; });

const person = (i: number): SeatPerson => ({ username: "user" + String(i).padStart(3, "0"), name: "User " + String(i).padStart(3, "0"),
  state: i === 2 ? "disabled" : i === 3 ? "missing" : "enabled", seats: i <= 3 ? ["developer"] : [] });

describe("Licenses allocation (PL6)", () => {
  const lic = { state: "active", expires: "2027-12-31", days_left: 300, seats: { developer: { total: 5, used: 3 }, attended_runner: { total: 5, used: 0 }, unattended_runner: { total: 1, used: 0 } } };
  it("pages people on the server, shows disabled and missing holders, and gives seats to the people ticked", async () => {
    const calls: Record<string, string>[] = [];
    const bulk: { type: string; names: string[]; on: boolean }[] = [];
    const api = {
      license: async () => lic, licenseAssignments: async () => [], licenseUsage: async () => null, devices: async () => [],
      seatPeoplePage: async (p: Record<string, string>) => {
        calls.push(p);
        const all = Array.from({ length: 130 }, (_, i) => person(i + 1)).filter((x) => !p.seat || (p.seat === "none" ? !x.seats.length : x.seats.includes(p.seat)));
        const off = +(p.offset ?? 0), lim = +(p.limit ?? 50);
        return { people: all.slice(off, off + lim), total: all.length, all: 130, disabled_holders: 1, missing_holders: 1 };
      },
      seatsBulk: async (type: string, names: string[], on: boolean) => { bulk.push({ type, names, on });
        return { results: names.map((n, i) => ({ principal: n, status: i === 0 ? "given" : "failed", error: i === 0 ? undefined : "All 5 Developer seats are in use" })), changed: 1, failed: names.length - 1 }; },
    } as unknown as CrApi;
    const notices: string[] = [];
    render(<Licenses api={api} user={admin(["users.manage", "settings.manage"])} onNotice={(t) => notices.push(t)} />);
    fireEvent.click(await screen.findByRole("tab", { name: "Allocation" }));
    const table = await screen.findByRole("table", { name: "People seats" });
    await waitFor(() => expect(within(table).getByText("User 001")).toBeTruthy());
    expect(within(table).getByText("disabled")).toBeTruthy();
    expect(within(table).getByText("no longer here")).toBeTruthy();
    expect(screen.getByText(/1 disabled person holds seats · 1 seat holder is no longer here/)).toBeTruthy();
    expect(calls[0]).toMatchObject({ offset: "0", limit: "50" });
    fireEvent.click(screen.getByRole("button", { name: /Next page|Next/ }));
    await waitFor(() => expect(calls.at(-1)?.offset).toBe("50"));
    fireEvent.change(screen.getByRole("combobox", { name: "Seat" }), { target: { value: "none" } });
    await waitFor(() => expect(calls.at(-1)).toMatchObject({ seat: "none", offset: "0" }));
    fireEvent.click(within(table).getByRole("button", { name: "Seats held" }));
    await waitFor(() => expect(calls.at(-1)?.sort).toBe("seats"));
    const t2 = screen.getByRole("table", { name: "People seats" });
    await waitFor(() => expect(within(t2).getByText("User 004")).toBeTruthy());
    fireEvent.click(within(t2).getByRole("checkbox", { name: "Select User 004" }));
    fireEvent.click(within(t2).getByRole("checkbox", { name: "Select User 005" }));
    fireEvent.click(screen.getByRole("button", { name: "Give seat" }));
    await waitFor(() => expect(bulk).toEqual([{ type: "developer", names: ["user004", "user005"], on: true }]));
    await waitFor(() => expect(notices.at(-1)).toBe("Gave 1 Developer seat; 1 could not be changed."));
    expect(screen.getByText(/Not changed: user005 \(All 5 Developer seats are in use\)/)).toBeTruthy();
  });

  it("asks before taking seats back from the people ticked", async () => {
    const bulk: boolean[] = [];
    const api = { license: async () => lic, licenseAssignments: async () => [], licenseUsage: async () => null, devices: async () => [],
      seatPeoplePage: async () => ({ people: [person(1)], total: 1, all: 1 }),
      seatsBulk: async (_t: string, names: string[], on: boolean) => { bulk.push(on); return { results: names.map((n) => ({ principal: n, status: "taken back" })), changed: names.length, failed: 0 }; },
    } as unknown as CrApi;
    render(<Licenses api={api} user={admin(["users.manage"])} onNotice={() => {}} />);
    fireEvent.click(await screen.findByRole("tab", { name: "Allocation" }));
    fireEvent.click(await screen.findByRole("checkbox", { name: "Select User 001" }));
    fireEvent.click(screen.getByRole("button", { name: "Take back…" }));
    expect(bulk).toEqual([]);
    expect(screen.getByText(/Take back the Developer seat from 1 person\?/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Take back" }));
    await waitFor(() => expect(bulk).toEqual([false]));
  });
});

const tpl = (over: Partial<AgentTemplate>): AgentTemplate => ({ id: "inv", source: "vendor", name: "Invoices", category: "Finance", publisher: "ONEOFFICEAUTOMATION",
  agents: ["Finance/Inv.flow.json"], folder: "Finance", version: "1.0", ...over });

describe("Templates (PL9, PL10)", () => {
  it("shows installed and where from the server's install record, not from agent names in the repository", async () => {
    let repoAsked = false;
    const api = {
      templates: async () => ({ categories: ["Finance"], can_arrange: false, catalogue: { source: "online", created: "2026-12-01T00:00:00Z" },
        templates: [tpl({ installed: true, installed_in: [{ folder: "Ready", version: "1.0", paths: ["Ready/Finance/Inv.flow.json"] }], installed_version: "1.0", installed_folder: "Ready" }),
          tpl({ id: "other", name: "Other", agents: ["X/Inv.flow.json"], installed: false, installed_in: [] })] }),
      repo: async () => { repoAsked = true; return [{ path: "Elsewhere/Inv.flow.json" }]; },
    } as unknown as CrApi;
    render(<Templates api={api} user={admin(["repo.view", "lifecycle.import"])} onNotice={() => {}} />);
    const table = await screen.findByRole("table", { name: "Templates" });
    const rowOf = (name: string) => within(table).getByText(name).closest("tr")!;
    await waitFor(() => expect(within(rowOf("Invoices")).getByText("Installed")).toBeTruthy());
    expect(within(rowOf("Invoices")).getByText("Ready")).toBeTruthy();
    expect(within(rowOf("Other")).getByText("Not installed")).toBeTruthy();
    expect(repoAsked).toBe(false);
    expect(screen.getByText(/1 installed/)).toBeTruthy();
    expect(screen.getByLabelText("Catalogue source").textContent).toBe("Catalogue: online, made 2026-12-01.");
  });

  it("removes the uploaded catalogue file after asking, and uploads an older catalogue only when confirmed", async () => {
    let removed = 0;
    const uploads: boolean[] = [];
    const api = {
      templates: async () => ({ categories: [], templates: [], catalogue: { source: "uploaded", created: "2026-11-01T00:00:00Z", uploaded: "2026-12-05T10:00:00Z", uploaded_by: "admin" } }),
      removeCatalogueFile: async () => { removed++; return { source: "online" }; },
      uploadCatalogue: async (_t: string, older = false) => { uploads.push(older);
        if (!older) throw new CrFailure(409, { code: "TEMPLATES.OLDER", message: "This catalogue was made on 2026-10-01, before the one already used here (2026-11-01)", suggestedFix: "Confirm to go back." });
        return { templates: 3 }; },
    } as unknown as CrApi;
    const notices: string[] = [];
    render(<Templates api={api} user={admin(["settings.manage"])} onNotice={(t) => notices.push(t)} />);
    await waitFor(() => expect(screen.getByLabelText("Catalogue source").textContent).toContain("uploaded file made 2026-11-01, uploaded 2026-12-05 by admin"));
    fireEvent.keyDown(screen.getByRole("button", { name: "Manage" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Remove the uploaded catalogue file…" }));
    expect(removed).toBe(0);
    fireEvent.click(screen.getByRole("button", { name: "Remove" }));
    await waitFor(() => expect(removed).toBe(1));

    fireEvent.keyDown(screen.getByRole("button", { name: "Manage" }), { key: "Enter" });
    fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Upload a catalogue file" }));
    const file = new File(["{}"], "templates.json", { type: "application/json" });
    Object.defineProperty(file, "text", { value: () => Promise.resolve("{}") });
    fireEvent.change(screen.getByLabelText("Catalogue file"), { target: { files: [file] } });
    await waitFor(() => expect((screen.getByRole("button", { name: "Upload" }) as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(screen.getByRole("button", { name: "Upload" }));
    await waitFor(() => expect(screen.getByRole("button", { name: "Upload the older catalogue" })).toBeTruthy());
    expect(screen.getByRole("alert").textContent).toContain("before the one already used here");
    fireEvent.click(screen.getByRole("button", { name: "Upload the older catalogue" }));
    await waitFor(() => expect(uploads).toEqual([false, true]));
    await waitFor(() => expect(notices.at(-1)).toBe("3 templates available."));
  });

  it("words the catalogue source", () => {
    expect(catalogueText({ source: "off" })).toBe("Catalogue: off in Settings.");
    expect(catalogueText({ source: "online" })).toBe("Catalogue: online.");
  });
});
