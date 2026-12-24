import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { CrApi, CrUser } from "../../api/cr";
import { HelpProvider } from "../../components";
import type { Policy, PolicyVersion } from "./consoleApi";
import { Policies } from "./Policies";

afterEach(() => { cleanup(); localStorage.clear(); location.hash = ""; });

const CODE_RULES = { enforce_at_checkin: false, rules: {} } as unknown as Policy["rules"];
const DEFAULT: Policy = { id: "default", name: "Default code analysis", kind: "code", rules: CODE_RULES, folders: [], built_in: true };
const FIN: Policy = { id: "pol_1", name: "Finance AI", kind: "ai", rules: { mask: true, models: [], content: "off" } as unknown as Policy["rules"], folders: ["Finance", "Old"],
  built_in: false, version: 3, missing_folders: ["Old"], folder_clashes: [] };
const HR: Policy = { id: "pol_2", name: "HR strict", kind: "code", rules: CODE_RULES, folders: ["HR"], built_in: false, version: 1, missing_folders: [] };
const VERSIONS: PolicyVersion[] = [
  { version: 3, name: "Finance AI", kind: "ai", rules: {}, folders: ["Finance", "Old"], saved: "2026-12-22T10:00:00Z", saved_by: "system", note: "folder Fin moved to Finance" },
  { version: 2, name: "Finance AI", kind: "ai", rules: {}, folders: ["Fin", "Old"], saved: "2026-12-21T10:00:00Z", saved_by: "admin" }];
const USER = { username: "admin", role: "admin", permissions: ["settings.manage", "repo.view"] } as unknown as CrUser;

function fakeApi() {
  const calls: string[] = [];
  const api = {
    policies: async () => [DEFAULT, FIN, HR],
    policyVersions: async (id: string) => { calls.push("versions " + id); return VERSIONS; },
    restorePolicyVersion: async (id: string, v: number) => { calls.push("restore " + id + " " + v); return { ...FIN, left_out: ["Old"] }; },
    savePolicy: async (id: string | null, b: { version?: number }) => { calls.push("save " + id + " v" + b.version); return FIN; },
    policyStopped: async () => ({ stopped: [], stopped_total: 0, masked: {}, calls_masked: 0 }),
    modelConnections: async () => [],
    repoFolders: async () => [{ path: "Finance" }, { path: "HR" }],
    codePolicy: async () => CODE_RULES,
  } as unknown as CrApi;
  return { api, calls };
}

describe("Manage > Policies (Manage review PO1-PO3)", () => {
  it("keeps the search and Kind filter in the address, and flags folders that no longer exist", async () => {
    location.hash = "#/policies?kind=code";
    const { api } = fakeApi();
    render(<HelpProvider><Policies api={api} user={USER} onNotice={() => {}} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "Policies list" });
    // the Kind filter came from the address: only code analysis policies (the rows come a moment after the table)
    expect(await within(table).findByText("HR strict")).toBeTruthy();
    expect(within(table).queryByText("Finance AI")).toBeNull();
    fireEvent.change(screen.getByRole("searchbox", { name: "Search policies" }), { target: { value: "hr" } });
    await waitFor(() => expect(location.hash).toContain("q=hr"));
    expect(location.hash).toContain("kind=code");
  });

  it("shows a missing folder, sends the version it opened on save, and restores an earlier version", async () => {
    location.hash = "#/policies";
    const { api, calls } = fakeApi();
    const notices: string[] = [];
    render(<HelpProvider><Policies api={api} user={USER} onNotice={(t) => notices.push(t)} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "Policies list" });
    expect(await within(table).findByText("1 missing")).toBeTruthy();
    fireEvent.click(within(table).getByText("Finance AI"));
    fireEvent.click(await screen.findByRole("tab", { name: /Folders/ }));
    expect(screen.getByText(/No longer in the repository: Old/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
    await waitFor(() => expect(calls).toContain("save pol_1 v3"));
    // open again: the Versions tab lists the saved states, newest first, and restores one
    fireEvent.click(await screen.findByText("Finance AI"));
    fireEvent.click(await screen.findByRole("tab", { name: "Versions" }));
    const versions = await screen.findByRole("table", { name: "Policy versions" });
    expect(within(versions).getByText("folder Fin moved to Finance")).toBeTruthy();
    expect(within(versions).queryByRole("button", { name: "Restore version 3" })).toBeNull();
    fireEvent.click(within(versions).getByRole("button", { name: "Restore version 2" }));
    await waitFor(() => expect(calls).toContain("restore pol_1 2"));
    await waitFor(() => expect(notices.some((n) => n.includes("Restored version 2") && n.includes("Old"))).toBe(true));
  });
});
