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
