import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { CrApi, CrPerson, CrUser } from "../api/cr";
import { Users } from "./Users";

/**
 * Manage review, People (22 Dec 2026): the Users list asks the server for each page, filter and sort (P9) and shows
 * where accounts come from (P6); Import CSV previews each line before creating anyone (P10); the bulk bar's role change
 * asks for a reason (P10); and your own roles cannot be changed on your own page unless you are an administrator (P1).
 */
const ALL = ["users.create", "users.edit", "users.delete", "users.reset", "roles.manage", "teams.manage"];
const me = (role: string, permissions: string[]) => ({ id: "u0", username: "pat", display_name: "Pat", role, permissions } as CrUser);
afterEach(() => { cleanup(); location.hash = ""; });

const person = (i: number) => ({ id: "u" + i, username: "person" + String(i).padStart(3, "0"), display_name: "Person " + i, role: i % 3 ? "viewer" : "bot_runner",
  roles: [i % 3 ? "viewer" : "bot_runner"], enabled: true, source: i % 4 ? "local" : "directory", status: "active" } as CrPerson);

function fakeApi(extra: Partial<Record<string, unknown>> = {}) {
  const calls: { what: string; args: unknown[] }[] = [];
  const api = {
    usersPage: async (p: Record<string, string>) => {
      calls.push({ what: "page", args: [p] });
      const all = Array.from({ length: 130 }, (_, i) => person(i + 1)).filter((u) => !p.source || p.source === u.source);
      const off = +(p.offset ?? 0), lim = +(p.limit ?? 25);
      return { users: all.slice(off, off + lim), total: all.length, all: 130, active: 128, locked: 2 };
    },
    roles: async () => [{ name: "admin", builtin: true }, { name: "viewer", builtin: true }, { name: "bot_runner", builtin: true }],
    teams: async () => [{ id: "t1", name: "finance", members: [] }],
    devices: async () => [], defaultRunners: async () => [],
    importUsers: async (csv: string, apply: boolean, mail: boolean) => {
      calls.push({ what: "import", args: [csv, apply, mail] });
      return apply
        ? { rows: [{ line: 2, username: "ana", role: "viewer", further_roles: [], teams: [], errors: [], status: "created", temporary_password: "Tmp-ana-1", mailed: false },
          { line: 3, username: "x", role: "viewer", further_roles: [], teams: [], errors: ["user name: use 3-80 letters, digits, . _ @ -"], status: "error" }],
          ready: 1, errors: 1, created: 1, ignored_columns: [], mail_set_up: false }
        : { rows: [{ line: 2, username: "ana", role: "viewer", further_roles: [], teams: [], errors: [], status: "ready" },
          { line: 3, username: "x", role: "viewer", further_roles: [], teams: [], errors: ["user name: use 3-80 letters, digits, . _ @ -"], status: "error" }],
          ready: 1, errors: 1, created: 0, ignored_columns: ["Office"], mail_set_up: false };
    },
    bulkUsers: async (...args: unknown[]) => { calls.push({ what: "bulk", args }); return { results: [{ id: "u1", username: "person001", ok: true }], done: 1, failed: 0 }; },
    userDetail: async (id: string) => ({ id, username: id === "u0" || id === "pat" ? "pat" : "person001", role: "viewer", roles: ["viewer"], further_roles: [], enabled: true, may_act: true, source: "local" }),
    ...extra,
  } as unknown as CrApi;
  return { api, calls };
}

describe("Users (manage review, People)", () => {
  it("pages, filters and sorts on the server, with the counts of everyone and a Source column", async () => {
    const { api, calls } = fakeApi();
    render(<Users api={api} user={me("admin", ALL)} onNotice={() => {}} />);
    const table = await screen.findByRole("table", { name: "Users list" });
    await waitFor(() => expect(within(table).getByText("person001")).toBeTruthy());
    expect(screen.getByText("130 people · 128 active · 2 locked")).toBeTruthy();
    expect(calls[0].args[0]).toMatchObject({ offset: "0", limit: "25" });
    expect(within(table).getAllByText("Directory").length).toBeGreaterThan(0);
    fireEvent.click(within(table).getByRole("button", { name: "User name" }));
    await waitFor(() => expect((calls.at(-1)!.args[0] as Record<string, string>).sort).toBe("username"));
    fireEvent.click(within(table).getByRole("button", { name: "User name" }));
    await waitFor(() => expect((calls.at(-1)!.args[0] as Record<string, string>).sort).toBe("-username"));
    fireEvent.click(screen.getByRole("button", { name: /Next page|Next/ }));
    await waitFor(() => expect((calls.at(-1)!.args[0] as Record<string, string>).offset).toBe("25"));
    location.hash = "#/users?source=directory";
    window.dispatchEvent(new HashChangeEvent("hashchange"));
    await waitFor(() => expect(calls.some((c) => (c.args[0] as Record<string, string>)?.source === "directory")).toBe(true));
  });

  it("previews an import with each line's errors, then shows the temporary passwords once", async () => {
    const { api, calls } = fakeApi();
    render(<Users api={api} user={me("admin", ALL)} onNotice={() => {}} />);
    fireEvent.click(await screen.findByRole("button", { name: "Import CSV…" }));
    const d = await screen.findByRole("dialog", { name: "Import users from CSV" });
    expect((within(d).getByRole("button", { name: /^Import/ }) as HTMLButtonElement).disabled).toBe(true);   // checked first
    fireEvent.change(within(d).getByLabelText("Or paste the lines"), { target: { value: "User name,Role,Office\nana,viewer,North\nx,viewer,South\n" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Check the file" })); });
    expect(calls.at(-1)).toMatchObject({ what: "import", args: [expect.stringContaining("ana"), false, true] });
    expect(within(d).getByText(/1 of 2 lines can be imported; 1 have errors/)).toBeTruthy();
    expect(within(d).getByText(/Columns not used: Office/)).toBeTruthy();
    expect(within(d).getByText(/use 3-80 letters/)).toBeTruthy();
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Import 1 user" })); });
    expect(calls.at(-1)).toMatchObject({ what: "import", args: [expect.any(String), true, true] });
    expect(within(d).getByLabelText("Temporary password of ana").textContent).toBe("Tmp-ana-1");
  });

  it("sets a role for the ticked people only with a reason", async () => {
    const { api, calls } = fakeApi();
    render(<Users api={api} user={me("admin", ALL)} onNotice={() => {}} />);
    const table = await screen.findByRole("table", { name: "Users list" });
    fireEvent.click(await within(table).findByLabelText("Select person001"));
    fireEvent.click(within(screen.getByRole("toolbar", { name: "User actions" })).getByRole("button", { name: "Set role…" }));
    const d = await screen.findByRole("dialog", { name: /Set the main role for 1 person/ });
    fireEvent.change(within(d).getByLabelText("Role"), { target: { value: "bot_runner" } });
    expect((within(d).getByRole("button", { name: "Apply" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(d).getByLabelText(/Reason/), { target: { value: "Moved to operations" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Apply" })); });
    expect(calls.find((c) => c.what === "bulk")).toMatchObject({ args: ["set_role", ["u1"], "bot_runner", "Moved to operations"] });
  });

  it("keeps your own roles locked unless you are an administrator, and hides what your permissions do not allow", async () => {
    const { api } = fakeApi();
    location.hash = "#/users?user=pat";
    render(<Users api={api} user={me("people_mgr", ["users.edit"])} onNotice={() => {}} />);
    const d = await screen.findByRole("dialog", { name: "User pat" });
    expect((within(d).getByLabelText("Main role") as HTMLSelectElement).disabled).toBe(true);
    expect((within(within(d).getByRole("group", { name: "Further roles" })).getByLabelText("Agent operator") as HTMLInputElement).disabled).toBe(true);
    expect(within(d).getByText(/Your own roles are changed by an administrator/)).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Import CSV…" })).toBeNull();
    fireEvent.click(within(d).getByRole("tab", { name: "Sign-in and security" }));
    expect(within(d).queryByRole("button", { name: "Reset password…" })).toBeNull();   // no users.reset
  });

  it("offers Unlock, but no reset, for someone you may only unlock", async () => {
    const { api } = fakeApi({ userDetail: async () => ({ id: "u8", username: "vic", role: "viewer", roles: ["viewer"], further_roles: [], enabled: true, may_act: false, may_unlock: true,
      locked_until: new Date(Date.now() + 600000).toISOString(), source: "local" }) });
    location.hash = "#/users?user=vic";
    render(<Users api={api} user={me("helpdesk", ["users.reset"])} onNotice={() => {}} />);
    const d = await screen.findByRole("dialog", { name: "User vic" });
    fireEvent.click(within(d).getByRole("tab", { name: "Sign-in and security" }));
    expect(within(d).getByRole("button", { name: "Unlock" })).toBeTruthy();
    expect(within(d).queryByRole("button", { name: "Reset password…" })).toBeNull();
  });

  it("says when someone has more permissions than you", async () => {
    const { api } = fakeApi({ userDetail: async () => ({ id: "u9", username: "boss", role: "admin", roles: ["admin"], further_roles: [], enabled: true, may_act: false, source: "local" }) });
    location.hash = "#/users?user=boss";
    render(<Users api={api} user={me("people_mgr", ALL)} onNotice={() => {}} />);
    const d = await screen.findByRole("dialog", { name: "User boss" });
    expect(within(d).getByRole("note").textContent).toContain("only an administrator may change them");
    expect(within(d).queryByRole("button", { name: "Save changes" })).toBeNull();
    expect(within(d).queryByRole("button", { name: "Disable" })).toBeNull();
  });
});
