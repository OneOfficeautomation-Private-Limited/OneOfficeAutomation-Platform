import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser, FolderPermission, RepoAgent, RepoFolderTree } from "../api/cr";
import { Repository } from "./Repository";

// The buttons on Agents follow what the person may do in the folder, a folder under a closed one can be reached, and
// folder permissions are given to people, teams and roles without overwriting someone else's change.
const everything = ["repo.view", "repo.checkin", "repo.production", "repo.delete", "repo.permissions", "runs.start"];
const agent = (path: string, access: string): RepoAgent => ({ path, latest_version: 2, production_version: 1, access });

function page(tree: RepoFolderTree, agents: RepoAgent[], more: Record<string, unknown> = {}) {
  const calls: Record<string, unknown> = {
    repo: async (folder: string) => agents.filter((a) => !folder || a.path.startsWith(folder + "/")), repoFolderTree: async () => tree, repoFolders: async () => tree.folders,
    productionRequests: async () => ({ requests: [], approval_on: false }), repoFiles: async () => [],
    agentVersions: async () => [{ version: 2, labels: ["UAT"] }, { version: 1, labels: [] }],
    users: async () => [{ username: "ana", display_name: "Ana Lee" }], teams: async () => [{ name: "payables" }], roles: async () => [{ name: "auditor" }], ...more,
  };
  // whatever else the page asks for in passing gets no answer
  const api = new Proxy({}, { get: (_, k: string) => calls[k] ?? (() => new Promise(() => {})) }) as unknown as CrApi;
  render(<Repository api={api} user={{ username: "bobby", role: "bot_creator", permissions: everything } as unknown as CrUser} onNotice={() => {}} studio />);
}
const openMenu = async (name: string | RegExp) => {
  fireEvent.keyDown(screen.getByRole("button", { name }), { key: "Enter" });
  const items = within(await screen.findByRole("menu")).getAllByRole("menuitem").map((m) => m.textContent ?? "");
  fireEvent.keyDown(screen.getByRole("menu"), { key: "Escape" });
  await waitFor(() => expect(screen.queryByRole("menu")).toBeNull());
  return items;
};
const pickFolder = async (name: RegExp) => {
  const row = await within(await screen.findByRole("navigation", { name: "Folders" })).findByRole("button", { name });
  await act(async () => { fireEvent.click(row); });
};

beforeEach(() => { localStorage.clear(); location.hash = "#/automation"; });
afterEach(() => { cleanup(); vi.restoreAllMocks(); });

describe("Agents: what the person may do in a folder", () => {
  it("offers no button the server would refuse", async () => {
    page({ folders: [{ path: "Look", agents: 1, access: "view" }, { path: "Work", agents: 1, access: "edit" }, { path: "Mine", agents: 1, access: "manage" }], above: [], topAccess: "view" },
      [agent("Look/Pay.flow.json", "view"), agent("Work/Post.flow.json", "edit")]);
    await pickFolder(/^Look/);
    expect(screen.queryByRole("button", { name: "Actions for the folder Look" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Upload a file" })).toBeNull();
    expect(await openMenu("Actions for Pay")).not.toContain("Run…");
    await pickFolder(/^Work/);
    expect(await openMenu("Actions for the folder Work")).toEqual(["New subfolder"]);
    expect(screen.getByRole("button", { name: "Upload a file" })).toBeTruthy();
    expect(await openMenu("Actions for Post")).toContain("Run…");
    await pickFolder(/^Mine/);
    expect(await openMenu("Actions for the folder Mine")).toContain("Rename or move folder");
  });

  it("shows Label and Make live only with Manage, and Edit only with Edit", async () => {
    page({ folders: [{ path: "Look", agents: 1, access: "view" }, { path: "Mine", agents: 1, access: "manage" }], above: [] },
      [agent("Look/Pay.flow.json", "view"), agent("Mine/Post.flow.json", "manage")]);
    const list = await screen.findByRole("table", { name: "Agents list" });
    const open = async (name: string) => {
      fireEvent.click(await within(list).findByText(name));
      const d = await screen.findByRole("dialog", { name });
      fireEvent.click(within(d).getByRole("tab", { name: /^Versions/ }));
      await within(d).findByText("UAT");
      return d;
    };
    const look = await open("Pay");
    for (const name of ["Label", "Make live", "Remove label UAT", "Run"]) expect(within(look).queryByRole("button", { name })).toBeNull();
    expect(within(look).queryByRole("link", { name: "Edit" })).toBeNull();
    cleanup();
    page({ folders: [{ path: "Mine", agents: 1, access: "manage" }], above: [] }, [agent("Mine/Post.flow.json", "manage")]);
    fireEvent.click(await within(await screen.findByRole("table", { name: "Agents list" })).findByText("Post"));
    const mine = await screen.findByRole("dialog", { name: "Post" });
    fireEvent.click(within(mine).getByRole("tab", { name: /^Versions/ }));
    expect((await within(mine).findAllByRole("button", { name: "Label" })).length).toBe(2);
    expect(within(mine).getByRole("button", { name: "Make live" })).toBeTruthy();
    expect(within(mine).getByRole("button", { name: "Remove label UAT" })).toBeTruthy();
    expect(within(mine).getByRole("link", { name: "Edit" })).toBeTruthy();
  });

  it("shows the way to a folder under one that may not be opened", async () => {
    page({ folders: [{ path: "Closed/Deep/Open", agents: 1, access: "run" }], above: ["Closed", "Closed/Deep"] }, [agent("Closed/Deep/Open/Pay.flow.json", "run")]);
    await pickFolder(/^Closed/);
    expect(screen.getAllByText("You may open only some of the folders in this one.").length).toBe(1);
    expect(screen.queryByRole("button", { name: "Actions for the folder Closed" })).toBeNull();
    await pickFolder(/^Deep/);
    await pickFolder(/^Open ?\d/);
    expect(within(screen.getByRole("table", { name: "Agents list" })).getByText("Pay")).toBeTruthy();
    expect(screen.getByText(/1 folder/)).toBeTruthy();
  });

  it("gives a folder to a team, and says so when someone else changed the list meanwhile", async () => {
    let now: FolderPermission[] = [{ principal: "role:auditor", access: "view" }], version = "one";
    const saved: unknown[] = [];
    page({ folders: [{ path: "Mine", agents: 0, access: "manage" }], above: [] }, [], {
      folderPermissions: async () => ({ permissions: now, version }),
      saveFolderPermissions: async (folder: string, list: FolderPermission[], read?: string) => {
        if (read !== version) throw Object.assign(new Error("Someone else changed the permissions of Mine while you were changing them"), { code: "CR.CONFLICT" });
        saved.push([folder, list]);
      },
    });
    await pickFolder(/^Mine/);
    fireEvent.click(screen.getByRole("button", { name: "Folder permissions" }));
    const d = await screen.findByRole("dialog", { name: "Permissions of Mine" });
    await within(d).findByLabelText("Access of Role: auditor");
    expect(within(d).queryByRole("listbox")).toBeNull();   // the picker's list opens when it is used, not with the dialog
    const pick = async () => {
      const box = within(d).getByLabelText("Add people, teams or roles");
      fireEvent.focus(box);
      fireEvent.change(box, { target: { value: "pay" } });
      fireEvent.mouseDown(await within(d).findByRole("option", { name: "Team: payables" }));
    };
    await pick();
    now = [{ principal: "user:ana", access: "edit" }]; version = "two";   // someone else saves
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    expect(within(d).getByRole("alert").textContent).toContain("Someone else changed the permissions");
    expect((within(d).getByRole("button", { name: "Save" }) as HTMLButtonElement).disabled).toBe(true);
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Load the list again" })); });
    expect(await within(d).findByLabelText("Access of User: ana")).toBeTruthy();
    // the team picked before is still picked, and Save includes it without pressing Add first
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    expect(saved).toEqual([["Mine", [{ principal: "user:ana", access: "edit" }, { principal: "team:payables", access: "view" }]]]);
  });
});
