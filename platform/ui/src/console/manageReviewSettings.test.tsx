import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrFailure, type CrApi } from "../api/cr";
import { Settings } from "./Settings";

/** Manage review PL2, PL3 (22 Dec 2026): guarded settings, a setting's history, export and import. */
afterEach(() => { cleanup(); location.hash = ""; });

function fake() {
  const calls: { what: string; body?: unknown }[] = [];
  let lockout = 5;
  const guarded = () => new CrFailure(409, { code: "CR.CONFIRM", message: "This change weakens protection",
    details: { guarded: true, exposures: ["Accounts are never locked after wrong passwords: passwords can be guessed without limit."] } } as never);
  const api = {
    settings: async () => ({ lockout_attempts: lockout, announcement: "", session_hours: 8 }),
    saveSettings: async (changes: Record<string, unknown>, confirm?: { password: string }) => {
      calls.push({ what: "save", body: { ...changes, ...(confirm ? { _confirm: confirm } : {}) } });
      if (changes.lockout_attempts === 0 && !confirm) throw guarded();
      if (confirm && confirm.password !== "right") throw new CrFailure(403, { code: "CR.REAUTH_FAILED", message: "Wrong password" });
      if (typeof changes.lockout_attempts === "number") lockout = changes.lockout_attempts;
    },
    settingHistory: async (name: string) => ({ name, value: lockout, default: 5, history: [{ at: "2026-12-20T10:00:00Z", by: "ada", was: 5, now: 3 }] }),
    resetSetting: async (name: string, to: unknown) => { calls.push({ what: "reset " + name, body: to }); },
    exportSettings: async () => ({ format: "ooa-settings-1", exported: "2026-12-22T10:00:00Z", settings: { session_hours: 8 } }),
    importSettings: async (file: unknown, dryRun: boolean) => { calls.push({ what: "import" + (dryRun ? " dry" : ""), body: file });
      return { changes: [{ name: "session_hours", was: "8", now: "10" }], skipped: ["public_url"], exposures: [], saved: !dryRun }; },
    request: async () => ({}),
  } as unknown as CrApi;
  return { api, calls };
}

describe("Settings (Manage review PL2, PL3)", () => {
  it("asks to confirm a change that weakens protection, with what it exposes and the password", async () => {
    const { api, calls } = fake();
    const notices: string[] = [];
    render(<Settings api={api} onNotice={(t) => notices.push(t)} />);
    fireEvent.change(await screen.findByRole("searchbox", { name: "Search settings" }), { target: { value: "lock an account" } });
    fireEvent.change(await screen.findByLabelText("Lock an account after"), { target: { value: "0" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: /^Save / })); });
    const d = await screen.findByRole("dialog", { name: "Confirm a change that weakens protection" });
    expect(within(d).getByText(/passwords can be guessed without limit/)).toBeTruthy();
    expect(within(d).getByText(/other administrators are told/)).toBeTruthy();
    fireEvent.change(within(d).getByLabelText("Your password"), { target: { value: "wrong" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Confirm and save" })); });
    expect(within(d).getByRole("alert").textContent).toContain("Wrong password");
    fireEvent.change(within(d).getByLabelText("Your password"), { target: { value: "right" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Confirm and save" })); });
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Confirm a change that weakens protection" })).toBeNull());
    expect(calls.at(-1)).toEqual({ what: "save", body: { lockout_attempts: 0, _confirm: { password: "right" } } });
    expect(notices.at(-1)).toMatch(/^Saved 1 setting/);
  });

  it("shows a setting's history with Put back and Reset to default", async () => {
    const { api } = fake();
    render(<Settings api={api} onNotice={() => undefined} />);
    fireEvent.change(await screen.findByRole("searchbox", { name: "Search settings" }), { target: { value: "lock an account" } });
    fireEvent.click(await screen.findByRole("button", { name: /^History\s*of Lock an account after$/ }));
    const d = await screen.findByRole("dialog", { name: "History of Lock an account after" });
    const t = await within(d).findByRole("table", { name: "Changes to Lock an account after" });
    expect(within(t).getByText("ada")).toBeTruthy();
    expect(within(t).queryByRole("button", { name: "Put back" })).toBeNull();   // it was 5, which it is now
    expect(within(d).queryByRole("button", { name: /Reset to default/ })).toBeNull();   // it has its default now
  });

  it("imports a settings file after listing the changes", async () => {
    const { api, calls } = fake();
    const notices: string[] = [];
    render(<Settings api={api} onNotice={(t) => notices.push(t)} />);
    fireEvent.click(await screen.findByRole("button", { name: "Import settings…" }));
    const d = await screen.findByRole("dialog", { name: "Import settings" });
    const file = new File([JSON.stringify({ format: "ooa-settings-1", settings: { session_hours: 10 } })], "s.json", { type: "application/json" });
    await act(async () => { fireEvent.change(within(d).getByLabelText("Settings file"), { target: { files: [file] } }); });
    const t = await within(d).findByRole("table", { name: "Settings to import" });
    expect(within(t).getByText("session_hours")).toBeTruthy();
    expect(within(d).getByText(/Left out: public_url/)).toBeTruthy();
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Import 1 change" })); });
    expect(calls.map((c) => c.what)).toEqual(["import dry", "import"]);
    expect(notices.at(-1)).toBe("Imported 1 setting.");
  });
});
