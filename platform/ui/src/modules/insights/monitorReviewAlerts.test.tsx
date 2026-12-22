import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { Alert, CrApi, CrUser } from "../../api/cr";
import { Alerts } from "./Alerts";
import { Dashboards } from "./Dashboards";
import type { AlertRule, CustomDashboard } from "./consoleApi";

/** Monitor review (22 Dec 2026): Alerts AL1-AL11 and the Dashboards editor (BU1, BU7, BU8). */
const user = (permissions: string[]): CrUser => ({ id: "u1", username: "ana", display_name: "Ana", role: "custom", permissions });
const alert: Alert = { id: "al1", rule_id: "ar1", rule_name: "Any failure", kind: "run_failed", subject: "r1", message: "Pay failed: WEB.TIMEOUT slow", severity: "critical",
  status: "open", raised: "2026-12-22T08:00:00Z", link: "#/activity?run=r1", taken_by: "bo",
  delivery: { bell: ["user:ana"], left_out: ["user:vic"], without_details: true, webhook: "sent (HTTP 200)" } };
const acked: Alert = { ...alert, id: "al2", status: "acknowledged", acknowledged_by: "ana", ack_comment: "Proxy restarted", taken_by: null };
const rule: AlertRule = { id: "ar1", name: "Any failure", kind: "run_failed", notify_to: ["role:admin"], severity: "warning", enabled: true, open: 1, has_webhook: true,
  escalate_minutes: 30, escalate_to: ["role:admin"], quiet_from: "22:00", quiet_to: "06:00", quiet_zone: "UTC", quiet_days: ["SAT"], held: "snoozed until 2026-12-22 10:00 UTC",
  snooze_until: "2999-01-01T00:00:00Z" };

function alertsApi() {
  return {
    alerts: vi.fn(async () => ({ alerts: [alert, acked], open: 1, more: false })),
    alertRules: vi.fn(async () => [rule]),
    schedules: vi.fn(async () => []),
    acknowledgeAlerts: vi.fn(async (ids: string[]) => ({ acknowledged: ids.length })),
    undoAlert: vi.fn(async () => ({})),
    takeAlert: vi.fn(async () => ({ taken_by: "ana" })),
    commentAlert: vi.fn(async () => ({})),
    alertHistory: vi.fn(async () => ({ alert, history: [{ at: "2026-12-22T08:00:00Z", actor: "system", action: "raised" }, { at: "2026-12-22T08:05:00Z", actor: "bo", action: "taken" }] })),
    alertsCsv: vi.fn(async () => "Raised,Severity\n"),
    previewAlertRule: vi.fn(async () => ({ matches: [{ kind: "run_failed", subject: "r1", message: "Pay failed: WEB.TIMEOUT slow" }], count: 1, hidden: 2, looked_at: "the last 24 hours" })),
    snoozeAlertRule: vi.fn(async () => ({ snooze_until: "" })),
    saveAlertRule: vi.fn(async () => ({ id: "ar1", webhook_secret: "s3cr3t" })),
  };
}

describe("Monitor review: Alerts", () => {
  beforeEach(() => { location.hash = "#/alerts"; });
  afterEach(cleanup);

  it("lets someone with Acknowledge alerts acknowledge with a comment, take, undo and read the history; delivery says who was left out", async () => {
    const api = alertsApi();
    render(<Alerts api={api as unknown as CrApi} user={user(["analytics.view", "alerts.acknowledge"])} onNotice={vi.fn()} />);
    const list = await screen.findByRole("table", { name: "Alerts list" });
    expect((await within(list).findAllByText(/Left out \(may not see it\): vic/)).length).toBe(2);
    expect(within(list).getAllByText(/Webhook: sent \(HTTP 200\)/)).toHaveLength(2);
    expect(within(list).getByText("bo")).toBeTruthy();   // who is on it
    expect(screen.queryByRole("button", { name: "Create alert rule" })).toBeNull();
    const menu = async (label: string, item: string) => {
      fireEvent.keyDown(within(list).getAllByRole("button", { name: label })[0], { key: "Enter" });
      await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: item })); });
    };
    await menu("Actions for the alert " + alert.message, "I'm on it");
    expect(api.takeAlert).toHaveBeenCalledWith("al1", false);
    await menu("Actions for the alert " + alert.message, "Acknowledge with a comment…");
    const d = await screen.findByRole("dialog", { name: "Acknowledge the alert" });
    fireEvent.change(within(d).getByLabelText("Comment"), { target: { value: "Proxy restarted" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Acknowledge" })); });
    expect(api.acknowledgeAlerts).toHaveBeenCalledWith(["al1"], "Proxy restarted");
    const rows = within(list).getAllByRole("button", { name: "Actions for the alert " + alert.message });
    fireEvent.keyDown(rows[1], { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Undo acknowledge" })); });
    expect(api.undoAlert).toHaveBeenCalledWith("al2");
    await menu("Actions for the alert " + alert.message, "History");
    const h = await screen.findByRole("table", { name: "Alert history" });
    expect(await within(h).findByText("Taken")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Add a comment"), { target: { value: "Looking" } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Add comment" })); });
    expect(api.commentAlert).toHaveBeenCalledWith("al1", "Looking");
  });

  it("does not offer acknowledging to a viewer, and exports the list as CSV with its filters", async () => {
    const api = alertsApi();
    const saved = vi.fn();
    URL.createObjectURL = vi.fn(() => "blob:x"); URL.revokeObjectURL = vi.fn();
    HTMLAnchorElement.prototype.click = saved;
    render(<Alerts api={api as unknown as CrApi} user={user(["analytics.view"])} onNotice={vi.fn()} />);
    const list = await screen.findByRole("table", { name: "Alerts list" });
    await within(list).findAllByText(/Left out/);
    expect(within(list).queryByLabelText(/^Select the alert/)).toBeNull();
    fireEvent.keyDown(within(list).getAllByRole("button", { name: "Actions for the alert " + alert.message })[0], { key: "Enter" });
    const m = await screen.findByRole("menu");
    expect(within(m).queryByRole("menuitem", { name: "Acknowledge" })).toBeNull();
    expect(within(m).getByRole("menuitem", { name: "History" })).toBeTruthy();
    fireEvent.keyDown(m, { key: "Escape" });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Export CSV" })); });
    expect(api.alertsCsv).toHaveBeenCalledWith({ status: "open" });
    await waitFor(() => expect(saved).toHaveBeenCalled());
  });

  it("keeps the webhook secret, previews, snoozes, and sends quiet hours and escalation; the new signing secret is shown once", async () => {
    location.hash = "#/alert-rules";
    const api = alertsApi();
    const onNotice = vi.fn();
    render(<Alerts api={api as unknown as CrApi} user={user(["analytics.view", "alerts.manage"])} onNotice={onNotice} view="rules" />);
    const rules = await screen.findByRole("table", { name: "Alert rules" });
    expect(await within(rules).findByText("role admin, webhook")).toBeTruthy();
    expect(within(rules).getByText("Snoozed")).toBeTruthy();
    fireEvent.keyDown(within(rules).getByRole("button", { name: "Actions for Any failure" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Wake (end the snooze)" })); });
    expect(api.snoozeAlertRule).toHaveBeenCalledWith("ar1", 0);
    fireEvent.keyDown(within(rules).getByRole("button", { name: "Actions for Any failure" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Edit" })); });
    const d = await screen.findByRole("dialog", { name: "Alert rule Any failure" });
    expect((within(d).getByLabelText("Webhook address") as HTMLInputElement).value).toBe("");
    expect(within(d).getByText(/A webhook is set; its address is kept secret/)).toBeTruthy();
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Preview" })); });
    expect(api.previewAlertRule).toHaveBeenCalledWith({ kind: "run_failed", scope: null, threshold: null, window_minutes: null });
    expect(within(await within(d).findByLabelText("Preview")).getByText(/Matches the last 24 hours: 1 \(and 2 you may not see\)/)).toBeTruthy();
    fireEvent.click(within(d).getByLabelText("Make a new signing secret"));
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    expect(api.saveAlertRule).toHaveBeenCalledWith("ar1", { name: "Any failure", kind: "run_failed", scope: null, severity: "warning", enabled: true, threshold: null, window_minutes: null,
      notify_to: ["role:admin"], webhook_url: null, escalate_minutes: 30, escalate_to: ["role:admin"], quiet_from: "22:00", quiet_to: "06:00", quiet_zone: "UTC", quiet_days: ["SAT"], new_secret: true });
    const s = await screen.findByRole("dialog", { name: "Webhook signing secret: Any failure" });
    expect((within(s).getByLabelText("Signing secret") as HTMLInputElement).value).toBe("s3cr3t");
    expect(onNotice).not.toHaveBeenCalledWith(expect.stringMatching(/^Saved/));
    fireEvent.click(within(s).getByRole("button", { name: "Done" }));
    expect(onNotice).toHaveBeenCalledWith("Saved Any failure: checked once a minute.");
  });
});

describe("End-to-end test: Alert rules", () => {
  beforeEach(() => { location.hash = "#/alert-rules"; });
  afterEach(cleanup);
  it("lists people's own notices and kinds it does not know, and sends the version it opened", async () => {
    const api = { ...alertsApi(), alertRules: vi.fn(async () => [{ ...rule, snooze_until: null, held: undefined, updated: "2026-12-22T08:00:00Z" },
      { ...rule, id: "ar2", name: "My notice: Pay succeeds", kind: "run_succeeded", scope: "Finance/Pay.flow.json", notify_to: ["user:ana"], has_webhook: false },
      { ...rule, id: "ar3", name: "My notice: Pay (this run) ends", kind: "run_ended", scope: "run_1" }, { ...rule, id: "ar4", name: "Newer", kind: "something_new" }]) };
    render(<Alerts api={api as unknown as CrApi} user={user(["analytics.view", "alerts.manage"])} onNotice={vi.fn()} view="rules" />);
    const rules = await screen.findByRole("table", { name: "Alert rules" });
    expect(await within(rules).findByText("A run succeeds · Pay")).toBeTruthy();
    expect(within(rules).getByText("One run ends · one run")).toBeTruthy();
    expect(within(rules).getByText(/something new/)).toBeTruthy();
    expect(within(rules).getByText("ana")).toBeTruthy();
    fireEvent.keyDown(within(rules).getByRole("button", { name: "Actions for Any failure" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Edit" })); });
    const d = await screen.findByRole("dialog", { name: "Alert rule Any failure" });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    expect(api.saveAlertRule).toHaveBeenCalledWith("ar1", expect.objectContaining({ updated: "2026-12-22T08:00:00Z" }));
  });
});

describe("Monitor review: Dashboards editor", () => {
  afterEach(cleanup);
  const dash: CustomDashboard = { id: "d1", name: "Ops", owner: "ana", shared_with: [], can_edit: true, updated: "2026-12-22T08:00:00Z",
    widgets: [{ title: "Runs", type: "number", source: "runs", metric: "runs" }, { title: "Hidden widget", type: "number", hidden: true, ref: 1 }] };
  function api(extra: Record<string, unknown> = {}) {
    return {
      dashboards: vi.fn(async () => [dash]), dashboardKpis: vi.fn(async () => []), agents: vi.fn(async () => []),
      dashboardData: vi.fn(async () => ({ id: "d1", name: "Ops", widgets: [{ title: "Runs", type: "number", value: 5 }, { title: "Hidden widget", hidden: true, error: "This widget is about an agent you may not see" }] })),
      saveDashboard: vi.fn(async () => ({ id: "d1", updated: "2026-12-22T09:00:00Z" })),
      deletedDashboards: vi.fn(async () => [{ id: "d0", name: "Old", owner: "ana", deleted: "2026-12-20T08:00:00Z", deleted_by: "ana", schedules: 2 }]),
      restoreDashboard: vi.fn(async () => ({ id: "d0", schedules: 2 })),
      ...extra,
    };
  }
  const editOps = async () => {
    fireEvent.keyDown(await screen.findByRole("button", { name: "More for Ops" }), { key: "Enter" });
    await act(async () => { fireEvent.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Edit" })); });
    return screen.findByRole("dialog", { name: "Edit Ops" });
  };

  it("asks before closing with changes, keeps hidden widgets, and sends the version it changes (BU1, BU8)", async () => {
    const a = api();
    const onNotice = vi.fn();
    render(<Dashboards api={a as unknown as CrApi} user={user(["analytics.view", "insights.design"])} onNotice={onNotice} />);
    expect(await screen.findByText("This widget is about an agent you may not see")).toBeTruthy();
    let d = await editOps();
    fireEvent.click(within(d).getByRole("button", { name: "Cancel" }));   // nothing changed: closes
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Edit Ops" })).toBeNull());
    d = await editOps();
    expect(within(d).getByText("About an agent you may not see; kept as it is")).toBeTruthy();
    fireEvent.change(within(d).getByLabelText("Name"), { target: { value: "Ops room" } });
    fireEvent.click(within(d).getByRole("button", { name: "Cancel" }));
    const ask = within(d).getByRole("alert");
    expect(ask.textContent).toContain("Close without saving your changes?");
    fireEvent.click(within(ask).getByRole("button", { name: "Keep editing" }));
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    expect(a.saveDashboard).toHaveBeenCalledWith("d1", { name: "Ops room", description: "", shared_with: [], widgets: dash.widgets, updated: "2026-12-22T08:00:00Z" });
  });

  it("shows why a save was refused when someone changed the dashboard first", async () => {
    const a = api({ saveDashboard: vi.fn(async () => { throw new Error("Someone changed this dashboard after you opened it"); }) });
    render(<Dashboards api={a as unknown as CrApi} user={user(["analytics.view", "insights.design"])} onNotice={vi.fn()} />);
    const d = await editOps();
    fireEvent.change(within(d).getByLabelText("Name"), { target: { value: "Ops 2" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Save" })); });
    expect(await within(d).findByText(/Someone changed this dashboard after you opened it/)).toBeTruthy();
  });

  it("restores a deleted dashboard with its e-mail schedules (BU7)", async () => {
    const a = api();
    const onNotice = vi.fn();
    render(<Dashboards api={a as unknown as CrApi} user={user(["analytics.view", "insights.design"])} onNotice={onNotice} />);
    fireEvent.click(await screen.findByRole("button", { name: "Deleted dashboards" }));
    const t = await screen.findByRole("table", { name: "Deleted dashboards" });
    await within(t).findByText("Old");
    await act(async () => { fireEvent.click(within(t).getByRole("button", { name: "Restore" })); });
    expect(a.restoreDashboard).toHaveBeenCalledWith("d0");
    expect(onNotice).toHaveBeenCalledWith("Restored the dashboard Old and 2 e-mail schedules.");
  });
});
