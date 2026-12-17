import { describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MailAccountDialog } from "./MailAccounts";
import type { CrApi, MailAccount, MailProvider } from "../api/cr";

// N3: a Microsoft sign-in may be allowed to send e-mail (notification e-mails); Microsoft is then asked for Mail.Send
const outlook = { id: "outlook_com", name: "Outlook.com", kind: "graph", signIn: ["microsoft"], audience: "consumers" } as unknown as MailProvider;
const account = {
  id: "mail_1", name: "Notify box", provider: "outlook_com", provider_name: "Outlook.com", address: "notify.person@outlook.com", sign_in: "microsoft",
  settings: {}, ms_signin: "ms1", signed_in_as: "notify.person@outlook.com", owner: "admin", allowed: [], rule_mode: "first", interval_seconds: 60,
  status: "working", can_use: true, can_change: true, can_write: false, can_send: false, used_by: [],
} as unknown as MailAccount;

function fakeApi(start: ReturnType<typeof vi.fn>) {
  return new Proxy({}, {
    get: (_t, k) => k === "mailSignInStart" ? start : k === "mailSignInReady" ? () => Promise.resolve(true) : () => new Promise(() => {}),
  }) as unknown as CrApi;
}

describe("mail account: sending e-mail with a Microsoft sign-in", () => {
  it("asks Microsoft for permission to send only when Allow sending e-mail is ticked", async () => {
    const start = vi.fn(() => new Promise(() => {}));
    const { unmount } = render(<MailAccountDialog api={fakeApi(start)} account={account} providers={[outlook]} onClose={() => {}} onSaved={() => {}} />);
    const box = screen.getByRole("checkbox", { name: /Allow sending e-mail/ });
    expect((box as HTMLInputElement).checked).toBe(false);
    fireEvent.click(box);
    fireEvent.click(screen.getByRole("button", { name: "Sign in again" }));
    await waitFor(() => expect(start).toHaveBeenCalledWith("consumers", false, true));
    unmount();
  });

  it("shows the box ticked for an account that may already send", () => {
    render(<MailAccountDialog api={fakeApi(vi.fn())} account={{ ...account, can_send: true }} providers={[outlook]} onClose={() => {}} onSaved={() => {}} />);
    expect((screen.getByRole("checkbox", { name: /Allow sending e-mail/ }) as HTMLInputElement).checked).toBe(true);
  });
});
