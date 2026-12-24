import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import type { AppNotification, CrApi, CrUser } from "../api/cr";
import { NotificationBell, ago } from "./NotificationBell";

const user = (permissions: string[]) => ({ id: "u1", username: "carl", display_name: "Carl", role: "bot_creator", permissions }) as unknown as CrUser;
const item = (x: Partial<AppNotification>): AppNotification => ({ id: "n1", event: "run.failed", severity: "error", title: "Run failed: Pay", created: new Date().toISOString(), read: false, ...x });

function fakeApi(over: Partial<Record<string, unknown>> = {}) {
  const list = [item({ id: "n1", message: "WEB.TIMEOUT: no answer", link: "#/activity?run=run_1" }),
    item({ id: "n2", event: "alert.raised", severity: "critical", title: "Alert: Payroll failing", alert_id: "al1", link: "#/alerts" })];
  return {
    notificationCount: vi.fn().mockResolvedValue({ enabled: true, unread: 2 }),
    notifications: vi.fn((q: Record<string, string>) => Promise.resolve({ enabled: true, unread: 2, more: false,
      notifications: q.filter === "attention" ? list.filter((n) => n.severity === "critical") : list })),
    readNotifications: vi.fn((b: { ids?: string[] }) => Promise.resolve({ read: b.ids?.length ?? 2 })),
    acknowledgeAlerts: vi.fn().mockResolvedValue({ acknowledged: 1 }),
    alerts: vi.fn().mockResolvedValue({ open: 3, alerts: [] }),
    ...over,
  } as unknown as CrApi & Record<string, ReturnType<typeof vi.fn>>;
}

describe("NotificationBell (G2 N1)", () => {
  afterEach(cleanup);
  it("shows the unread count and opens a panel with the person's notifications", async () => {
    const api = fakeApi();
    render(<NotificationBell api={api} user={user(["runs.view"])} />);
    const bell = await screen.findByRole("button", { name: "Notifications: 2 unread" });
    fireEvent.click(bell);
    expect(await screen.findByText("Run failed: Pay")).toBeTruthy();
    expect(screen.getByText("WEB.TIMEOUT: no answer")).toBeTruthy();
    // no Monitor permission: no Acknowledge and no See all alerts
    expect(screen.queryByRole("button", { name: "Acknowledge" })).toBeNull();
    expect(screen.queryByRole("link", { name: "See all alerts" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: /Needs attention/ }));
    await waitFor(() => expect(api.notifications).toHaveBeenLastCalledWith({ filter: "attention" }));
    await waitFor(() => expect(screen.queryByText("Run failed: Pay")).toBeNull());
  });

  it("opening one marks it read and goes to its page; Mark all as read clears the count", async () => {
    const api = fakeApi();
    render(<NotificationBell api={api} user={user(["runs.view"])} />);
    fireEvent.click(await screen.findByRole("button", { name: "Notifications: 2 unread" }));
    fireEvent.click(await screen.findByText("Run failed: Pay"));
    expect(api.readNotifications).toHaveBeenCalledWith({ ids: ["n1"] });
    expect(location.hash).toBe("#/activity?run=run_1");
    await screen.findByRole("button", { name: "Notifications: 1 unread" });
    fireEvent.click(screen.getByRole("button", { name: "Notifications: 1 unread" }));
    fireEvent.click(await screen.findByRole("button", { name: "Mark all as read" }));
    expect(api.readNotifications).toHaveBeenLastCalledWith({ all: true });
    await screen.findByRole("button", { name: "Notifications" });
  });

  it("people who see Monitor acknowledge alerts in place and have See all alerts", async () => {
    const api = fakeApi();
    render(<NotificationBell api={api} user={user(["runs.view", "analytics.view"])} />);
    fireEvent.click(await screen.findByRole("button", { name: "Notifications: 2 unread" }));
    fireEvent.click(await screen.findByRole("button", { name: "Acknowledge" }));
    expect(api.acknowledgeAlerts).toHaveBeenCalledWith(["al1"]);
    await waitFor(() => expect(api.readNotifications).toHaveBeenCalledWith({ ids: ["n2"] }));
    expect(screen.getByRole("link", { name: "See all alerts" }).getAttribute("href")).toBe("#/alerts");
  });

  it("switched off (or an older server): the bell is the open alerts again, for people who see Monitor", async () => {
    const off = fakeApi({ notificationCount: vi.fn().mockResolvedValue({ enabled: false }) });
    const { unmount } = render(<NotificationBell api={off} user={user(["analytics.view"])} />);
    expect((await screen.findByRole("link", { name: "Open alerts: 3" })).getAttribute("href")).toBe("#/alerts");
    unmount();
    const old = fakeApi({ notificationCount: vi.fn().mockRejectedValue(new Error("404")) });
    const { container } = render(<NotificationBell api={old} user={user(["runs.view"])} />);
    await waitFor(() => expect(old.notificationCount).toHaveBeenCalled());
    expect(container.querySelector(".cc-bell")).toBeNull();   // no Monitor permission: no bell, as before
  });

  it("says how long ago", () => {
    const now = Date.parse("2026-12-16T12:00:00Z");
    expect(ago("2026-12-16T11:59:30Z", now)).toBe("just now");
    expect(ago("2026-12-16T11:55:00Z", now)).toBe("5 min ago");
    expect(ago("2026-12-16T09:00:00Z", now)).toBe("3 h ago");
    expect(ago("2026-12-14T12:00:00Z", now)).toBe("2 d ago");
  });
});

describe("Notification settings (G2 N2)", () => {
  afterEach(cleanup);
  const prefs = (over: Record<string, unknown> = {}) => ({
    channels: ["in_app", "email_now", "summary"], may_set_defaults: false,
    events: [
      { event: "run.failed", label: "A run failed", severity: "error", in_app: true, email_now: false, summary: true, locked: false, from: "default", ...over },
      { event: "runner.offline", label: "A runner stopped reporting", severity: "critical", in_app: true, email_now: true, summary: false, locked: true, from: "workspace" }],
  });

  it("the cog shows each event's ways of being told; a change is saved at once and a locked one cannot be changed", async () => {
    const api = fakeApi({
      notificationPrefs: vi.fn().mockResolvedValue(prefs()),
      setNotificationPref: vi.fn().mockResolvedValue(prefs({ in_app: false, from: "person" })),
    });
    render(<NotificationBell api={api} user={user(["runs.view"])} />);
    fireEvent.click(await screen.findByRole("button", { name: "Notifications: 2 unread" }));
    fireEvent.click(await screen.findByRole("button", { name: "Notification settings" }));
    const table = await screen.findByRole("table", { name: "How you are told" });
    expect(table).toBeTruthy();
    expect(screen.queryByRole("tab", { name: "For everyone" })).toBeNull();
    const locked = screen.getByRole("checkbox", { name: "A runner stopped reporting: E-mail at once" }) as HTMLInputElement;
    expect(locked.checked).toBe(true);
    expect(locked.disabled).toBe(true);
    expect(screen.getByText("Your administrator (locked)")).toBeTruthy();
    fireEvent.click(screen.getByRole("checkbox", { name: "A run failed: In the app" }));
    expect(api.setNotificationPref).toHaveBeenCalledWith({ event: "run.failed", in_app: false });
    fireEvent.click(await screen.findByRole("button", { name: "Back to the default for A run failed" }));
    expect(api.setNotificationPref).toHaveBeenLastCalledWith({ event: "run.failed", reset: true });
  });

  it("says why no e-mail comes, and saves the summary choice (N3)", async () => {
    const api = fakeApi({
      notificationPrefs: vi.fn().mockResolvedValue({ ...prefs(), mail: { ready: false, has_address: true, summary_every: "daily", summary_hour: 8 } }),
      setNotificationPref: vi.fn().mockResolvedValue({ ...prefs(), mail: { ready: false, has_address: true, summary_every: "hourly", summary_hour: 8 } }),
    });
    render(<NotificationBell api={api} user={user(["runs.view"])} />);
    fireEvent.click(await screen.findByRole("button", { name: "Notifications: 2 unread" }));
    fireEvent.click(await screen.findByRole("button", { name: "Notification settings" }));
    expect(await screen.findByText(/No e-mail is sent yet/)).toBeTruthy();
    const every = screen.getByLabelText("Summary e-mail") as HTMLSelectElement;
    expect(every.value).toBe("daily");
    expect(screen.getByRole("option", { name: "Every day at 08:00" })).toBeTruthy();
    fireEvent.change(every, { target: { value: "hourly" } });
    expect(api.setNotificationPref).toHaveBeenCalledWith({ summary_every: "hourly" });
    await waitFor(() => expect((screen.getByLabelText("Summary e-mail") as HTMLSelectElement).value).toBe("hourly"));
  });

  it("administrators set defaults for everyone or a role, and lock them", async () => {
    const defaults = { channels: ["in_app", "email_now", "summary"],
      events: [{ event: "run.failed", label: "A run failed", severity: "error", catalogue: { in_app: true, email_now: false, summary: true, locked: false, from: "default" } }],
      rows: [] };
    const api = fakeApi({
      notificationPrefs: vi.fn().mockResolvedValue({ ...prefs(), may_set_defaults: true }),
      notificationDefaults: vi.fn().mockResolvedValue(defaults),
      setNotificationDefault: vi.fn().mockResolvedValue({ ...defaults, rows: [{ scope: "role", role: "viewer", event: "run.failed", in_app: true, email_now: false, summary: true, locked: true, from: "role" }] }),
      roles: vi.fn().mockResolvedValue([{ name: "viewer", builtin: true }]),
    });
    render(<NotificationBell api={api} user={user(["runs.view", "settings.manage"])} />);
    fireEvent.click(await screen.findByRole("button", { name: "Notifications: 2 unread" }));
    fireEvent.click(await screen.findByRole("button", { name: "Notification settings" }));
    fireEvent.mouseDown(await screen.findByRole("tab", { name: "For everyone" }));
    expect(await screen.findByRole("table", { name: "Defaults for everyone" })).toBeTruthy();
    expect(screen.getByText("Product default")).toBeTruthy();
    await waitFor(() => expect(screen.getByRole("option", { name: "Role: viewer" })).toBeTruthy());
    fireEvent.change(screen.getByLabelText("Settings for"), { target: { value: "viewer" } });
    fireEvent.click(await screen.findByRole("checkbox", { name: "A run failed: locked" }));
    expect(api.setNotificationDefault).toHaveBeenCalledWith({ scope: "role", role: "viewer", event: "run.failed", in_app: true, email_now: false, summary: true, locked: true });
    expect(await screen.findByText(/Set here/)).toBeTruthy();
  });
});
