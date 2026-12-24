import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CrApi, type CrUser, type VaultCredentialRow, type VaultFolder } from "../api/cr";
import { Vault } from "./Vault";

afterEach(() => { cleanup(); location.hash = ""; });

const admin = { id: "1", username: "admin", display_name: "Admin", role: "admin", permissions: ["lockers.manage"] } as unknown as CrUser;
const folder: VaultFolder = { name: "fin", owners: "admin", consumers: "user:bob", managers: [], participants: [], my_role: "owner", can_manage: true,
  credentials: [{ name: "erp", attribute: "password" }, { name: "erp", attribute: "user" }], credential_info: [] };
const row = (name: string, extra: Partial<VaultCredentialRow> = {}): VaultCredentialRow => ({ locker: "fin", name, owner: "admin", attributes: ["password"], user_attributes: [],
  my_values: [], my_role: "owner", can_change: true, ...extra });

type Call = { method: string; url: string; body?: Record<string, unknown> };

/** A server that answers the vault calls and keeps every call. */
function server(opts: { used?: boolean } = {}) {
  const calls: Call[] = [];
  const json = (v: unknown, status = 200) => new Response(JSON.stringify(v), { status });
  const f = (async (url: string, init?: RequestInit) => {
    const method = init?.method ?? "GET", body = init?.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ method, url, body });
    if (url.startsWith("/api/lockers")) return json({ lockers: [folder] });
    if (url.startsWith("/api/vault/requests")) return json({ requests: [] });
    if (url.startsWith("/api/vault/credentials?")) {
      const q = new URLSearchParams(url.split("?")[1]);
      const rows = [row("erp", { user_attributes: ["pin"], needs_mine: true }), row("api", { expires: "2020-01-01", expired: true, disabled: true })];
      const shown = q.get("off") === "1" ? rows.filter((r) => r.disabled) : rows;
      return json({ credentials: shown, total: shown.length === 2 ? 120 : shown.length, all: 120, counts: { missing: 1, expired: 1, soon: 0, disabled: 1 }, facets: { folders: ["fin"] } });
    }
    if (url.startsWith("/api/vault/where-used")) return json({ used_in: opts.used ? [{ kind: "agent", id: "Ops/Pay.flow.json", name: "Ops/Pay.flow.json", field: "steps" }] : [] });
    if (url.startsWith("/api/vault/credentials/delete")) return json({ deleted: (body?.items as unknown[]) ?? [], failed: [] });
    if (url.startsWith("/api/vault/trash/restore")) return json({ ok: true });
    if (url.startsWith("/api/vault/trash")) return json({ deleted: [{ id: "ctr1", locker: "fin", name: "old", deleted: new Date().toISOString(), deleted_by: "admin", reason: "replaced",
      purge_after: new Date().toISOString(), values: 2, name_taken: false }], days: 30 });
    if (url.startsWith("/api/vault/credential?") && method === "GET") return json({ locker: "fin", name: "erp", owner: "admin", can_change: true, my_values: [],
      attributes: [{ attribute: "user", user_provided: false, masked: false, updated: "2026-12-01T00:00:00Z" }, { attribute: "password", user_provided: false, masked: true, updated: "2026-12-01T00:00:00Z" }] });
    if (url.startsWith("/api/vault/credential?") && method === "PUT") return json({ ok: true, values_cleared: [] });
    if (url.startsWith("/api/vault/value")) return body?.password === "right" ? json({ value: "svc-erp" }) : json({ error: { code: "CR.REAUTH_FAILED", message: "Wrong password" } }, 403);
    return json({ error: { code: "CR.NOT_FOUND", message: "no" } }, 404);
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}

describe("Credential vault: manage review V1, V6, V7, V8", () => {
  it("pages on the server and keeps the filters in the address", async () => {
    location.hash = "#/credentials?off=1";
    const { api, calls } = server();
    render(<Vault api={api} user={admin} onNotice={() => {}} />);
    expect(await screen.findByText("api")).toBeTruthy();
    const asked = calls.filter((c) => c.url.startsWith("/api/vault/credentials?")).map((c) => c.url);
    expect(asked[0]).toContain("off=1");
    expect(asked[0]).toContain("limit=50");
    expect(screen.queryByText("erp")).toBeNull();
    expect(screen.getAllByText("Turned off").length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole("button", { name: "Expires" }));
    await vi.waitFor(() => expect(calls.some((c) => c.url.includes("sort=expires"))).toBe(true));
    expect(location.hash).toContain("sort=expires");
  });

  it("asks why and shows where a credential is used before deleting, in one call", async () => {
    const { api, calls } = server({ used: true });
    const notice = vi.fn();
    render(<Vault api={api} user={admin} onNotice={notice} />);
    await screen.findByText("erp");
    fireEvent.click(screen.getByRole("checkbox", { name: "Select fin/erp" }));
    fireEvent.click(screen.getByRole("checkbox", { name: "Select fin/api" }));
    fireEvent.click(screen.getByRole("button", { name: "Delete…" }));
    const dialog = await screen.findByRole("dialog", { name: /Delete 2 credentials/ });
    expect(await within(dialog).findAllByText("Ops/Pay.flow.json")).toHaveLength(2);
    const go = within(dialog).getByRole("button", { name: "Delete anyway" });
    expect((go as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText(/Why/), { target: { value: "replaced" } });
    fireEvent.click(go);
    await vi.waitFor(() => expect(notice).toHaveBeenCalled());
    const del = calls.filter((c) => c.url.startsWith("/api/vault/credentials/delete"));
    expect(del).toHaveLength(1);
    expect(del[0].body).toMatchObject({ reason: "replaced", in_use_ok: true, items: [{ locker: "fin", name: "erp" }, { locker: "fin", name: "api" }] });
  });

  it("lists deleted credentials and restores one", async () => {
    location.hash = "#/credentials?tab=deleted";
    const { api, calls } = server();
    const notice = vi.fn();
    render(<Vault api={api} user={admin} onNotice={notice} />);
    expect(await screen.findByText("fin/old")).toBeTruthy();
    expect(screen.getByText("replaced")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Restore" }));
    await vi.waitFor(() => expect(notice).toHaveBeenCalledWith("Restored fin/old with its values."));
    expect(calls.find((c) => c.url.startsWith("/api/vault/trash/restore"))?.body).toEqual({ id: "ctr1" });
  });

  it("asks for the password before Show, sends it in the body, and warns before Masked removes a value", async () => {
    const { api, calls } = server();
    render(<Vault api={api} user={admin} onNotice={() => {}} />);
    fireEvent.click(await screen.findByText("erp"));
    fireEvent.click(await screen.findByRole("button", { name: "Show" }));
    fireEvent.change(screen.getByLabelText("Your password, to show the value"), { target: { value: "wrong" } });
    fireEvent.click(screen.getByRole("button", { name: "Show value" }));
    expect(await screen.findByText(/Wrong password/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Your password, to show the value"), { target: { value: "right" } });
    fireEvent.click(screen.getByRole("button", { name: "Show value" }));
    expect(await screen.findByText("svc-erp")).toBeTruthy();
    const shows = calls.filter((c) => c.url.startsWith("/api/vault/value"));
    expect(shows.every((c) => c.method === "POST" && !c.url.includes("password"))).toBe(true);
    // clearing Masked on the stored password: a warning and a box to type it again, sent as values_now
    fireEvent.click(screen.getByRole("checkbox", { name: "Masked: password" }));
    expect(screen.getByText(/removes the stored value of password/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Type password again"), { target: { value: "again" } });
    fireEvent.click(screen.getByRole("button", { name: "Save details" }));
    await vi.waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.url.startsWith("/api/vault/credential?"))).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ values_now: { password: "again" } });
  });
});
