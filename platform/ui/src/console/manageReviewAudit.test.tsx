import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CrApi, type AuditRecord } from "../api/cr";
import { Audit } from "./Audit";

afterEach(cleanup);

const records: AuditRecord[] = [
  { seq: 3, ts: new Date().toISOString(), actor: "admin", action: "user.create", object_type: "user", object_id: "dana", result: "ok" },
];

/** A server that answers the audit calls and keeps the addresses asked for. */
function server(opts: { cut?: boolean } = {}) {
  const asked: string[] = [];
  const f = (async (url: string) => {
    asked.push(url);
    if (url.startsWith("/api/audit/actors")) return new Response(JSON.stringify({ actors: ["admin", "zoe.far.back", "system"] }), { status: 200 });
    if (url.startsWith("/api/audit/verify")) return new Response(JSON.stringify(url.includes("full=1") ? { valid: true, records: 3 } : { valid: false, records: 1, broken_at: 2, reason: "the database does not match the checkpoint of today" }), { status: 200 });
    if (url.startsWith("/api/audit/export")) {
      const headers: Record<string, string> = { "X-Ooa-Matching": opts.cut ? "60000" : "1", "X-Ooa-Records": opts.cut ? "50000" : "1" };
      if (opts.cut) headers["X-Ooa-Cut"] = "50000";
      return new Response("seq,time\r\n3,x\r\n", { status: 200, headers });
    }
    if (url.startsWith("/api/audit?")) return new Response(JSON.stringify({ records: url.includes("action=audit.checkpoint") ? [] : records, total: 1 }), { status: 200 });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), asked };
}

describe("Audit trail: manage review AU3/AU4", () => {
  it("lists everyone in the trail in the Who filter, not only the people loaded", async () => {
    const { api, asked } = server();
    render(<Audit api={api} onNotice={() => {}} />);
    await screen.findByText("Created a user");
    expect(asked.some((u) => u.startsWith("/api/audit/actors"))).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "More filters" }));
    fireEvent.click(await screen.findByRole("button", { name: /Who/ }));
    expect(await screen.findByText("zoe.far.back")).toBeTruthy();
  });

  it("hides Export CSV and Check all history without the export permission", async () => {
    const { api } = server();
    render(<Audit api={api} onNotice={() => {}} permissions={["audit.view"]} />);
    await screen.findByText("Created a user");
    expect(screen.queryByRole("button", { name: "Export CSV" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Check all history" })).toBeNull();
    expect(screen.getByRole("button", { name: "Check history" })).toBeTruthy();
  });

  it("says when an export was cut", async () => {
    const { api } = server({ cut: true });
    const notice = vi.fn();
    URL.createObjectURL = vi.fn(() => "blob:x");
    render(<Audit api={api} onNotice={notice} permissions={["audit.view", "audit.export"]} />);
    await screen.findByText("Created a user");
    fireEvent.click(screen.getByRole("button", { name: "Export CSV" }));
    await vi.waitFor(() => expect(notice).toHaveBeenCalled());
    expect(notice.mock.calls[0][0]).toMatch(/newest 50,000 of 60,000 matching records/);
  });

  it("checks from the last checkpoint, or the whole history, and gives the reason a check failed", async () => {
    const { api, asked } = server();
    render(<Audit api={api} onNotice={() => {}} permissions={["audit.view", "audit.export"]} />);
    await screen.findByText("Created a user");
    fireEvent.click(screen.getByRole("button", { name: "Check history" }));
    expect(await screen.findByText(/breaks at record 2 \(the database does not match the checkpoint of today\)/)).toBeTruthy();
    expect(asked).toContain("/api/audit/verify");
    fireEvent.click(screen.getByRole("button", { name: "Check all history" }));
    expect(await screen.findByText(/History intact · 3 records checked at/)).toBeTruthy();
    expect(asked).toContain("/api/audit/verify?full=1");
  });
});
