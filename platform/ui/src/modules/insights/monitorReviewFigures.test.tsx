import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CrApi, CrUser } from "../../api/cr";
import { BusinessAgents } from "./BusinessAgents";
import { RunnerStatus } from "./RunnerStatus";
import { Value } from "./Value";

/**
 * Monitor review (22 Dec 2026): Business > Agents is paged, sorted and searched on the server with its state in the
 * address (BU10); Value keeps its period in the address, exports CSV and says when a rate changed (BU5, BU10); Runner
 * status keeps its list in the address, exports CSV and shows a runner's online history (OP7).
 */
const user = { username: "admin", role: "admin", permissions: ["analytics.view", "devices.view", "repo.view", "insights.admin"] } as unknown as CrUser;

describe("monitor review figures pages", () => {
  afterEach(() => { cleanup(); localStorage.clear(); location.hash = ""; });

  it("asks the server for one page of Business > Agents, sorted, searched, with the state in the address", async () => {
    location.hash = "#/business?tab=agents";
    const businessAgentsPage = vi.fn(async () => ({ total: 120, agents: [{ bot_path: "Ops/Backup.flow.json", values: ["files"], kpis: [], runs: 4, runs_with_values: 2, last_run: null }] }));
    const operationsCsv = vi.fn(async () => "agent\n");
    URL.createObjectURL = vi.fn(() => "blob:x");
    render(<BusinessAgents api={{ businessAgentsPage, operationsCsv } as unknown as CrApi} user={user} onNotice={() => {}} title="Business" tabs={null} />);
    await screen.findByText("Backup");
    expect(businessAgentsPage).toHaveBeenLastCalledWith(expect.objectContaining({ page: "1", sort: "values", dir: "desc" }));
    fireEvent.click(screen.getByRole("button", { name: "Runs" }));
    await waitFor(() => expect(businessAgentsPage).toHaveBeenLastCalledWith(expect.objectContaining({ sort: "runs", dir: "desc" })));
    expect(location.hash).toContain("sort=-runs");
    fireEvent.change(screen.getByLabelText("Search agents"), { target: { value: "files" } });
    await waitFor(() => expect(businessAgentsPage).toHaveBeenLastCalledWith(expect.objectContaining({ q: "files" })), { timeout: 3000 });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Export CSV" })); });
    expect(operationsCsv).toHaveBeenCalledWith("business_agents", expect.objectContaining({ q: "files" }));
  });

  it("compares with any agent the viewer may see, found on the server", async () => {
    location.hash = "#/business?tab=agents&open=" + encodeURIComponent("Ops/Backup.flow.json");
    const totals = { runs: 1, success: 1, failed: 0, stopped: 0, active: 0, success_rate: 100, total_ms: 1, avg_ms: 1, p95_ms: 1, max_ms: 1 };
    const agentStatsFor = vi.fn(async (p: Record<string, string>) => ({ bot_path: p.path, totals, by_day: [], errors: [], by_runner: [] }));
    const agentVariablesFor = vi.fn(async () => ({ runs: 1, variables: [], recent: [] }));
    const businessAgentsPage = vi.fn(async (p: Record<string, string>) => ({ total: 1, agents: p.q === "far"
      ? [{ bot_path: "Far/Away.flow.json", values: [], kpis: [], runs: 1, runs_with_values: 0 }] : [{ bot_path: "Ops/Backup.flow.json", values: [], kpis: [], runs: 1, runs_with_values: 0 }] }));
    render(<BusinessAgents api={{ agentStatsFor, agentVariablesFor, businessAgentsPage } as unknown as CrApi} user={user} onNotice={() => {}} title="Business" tabs={null} />);
    fireEvent.click(await screen.findByRole("tab", { name: "Compare" }));
    fireEvent.change(await screen.findByLabelText("Find an agent to compare"), { target: { value: "far" } });
    await waitFor(() => expect(businessAgentsPage).toHaveBeenLastCalledWith(expect.objectContaining({ q: "far" })), { timeout: 3000 });
    const pick = await screen.findByLabelText("Other agent");
    await waitFor(() => expect(pick.textContent).toContain("Away"));
    fireEvent.change(pick, { target: { value: "Far/Away.flow.json" } });
    await waitFor(() => expect(agentStatsFor).toHaveBeenLastCalledWith(expect.objectContaining({ path: "Far/Away.flow.json" })));
  });

  it("shows Value's period in the address, says a rate changed and exports CSV", async () => {
    location.hash = "#/business?tab=value&range=7d";
    const value = vi.fn(async () => ({ currency: "", hourly_cost: 0, default_minutes_saved: 5, successful_runs: 2, hours: 0.7, money: 0, full_time_people: 0,
      previous_hours: 0, previous_money: 0, queues: [], folders: [], by_day: [], goal: null,
      agents: [{ bot_path: "Ops/Backup.flow.json", minutes_each: 30, own_value: true, rate_changed: "2026-12-21T10:00:00Z", runs: 2, minutes: 40, hours: 0.7, money: 0, run_hours: 0 }] }));
    const operationsCsv = vi.fn(async () => "agent\n");
    URL.createObjectURL = vi.fn(() => "blob:x");
    render(<Value api={{ value, operationsCsv } as unknown as CrApi} user={user} onNotice={() => {}} title="Business" tabs={null} />);
    await screen.findByText("Backup");
    const asked = (value.mock.calls[0] as unknown as [Record<string, string>])[0];
    expect(Date.parse(asked.to) - Date.parse(asked.from)).toBeGreaterThan(6 * 86_400_000);   // the 7 days from the address
    expect(Date.parse(asked.to) - Date.parse(asked.from)).toBeLessThan(8 * 86_400_000);
    expect(screen.getByText(/· changed/)).toBeTruthy();
    expect(screen.getByRole("link", { name: /Successful runs counted/ }).getAttribute("href")).toContain("period=7d");
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Export CSV" })); });
    expect(operationsCsv).toHaveBeenCalledWith("value_agents", expect.anything());
  });

  it("keeps Runner status in the address, exports it and shows a runner's online history", async () => {
    location.hash = "#/runner-status?attention=1";
    const devices = vi.fn(async () => [{ id: "d1", name: "PC-1", nickname: "", status: "online" }, { id: "d2", name: "PC-2", nickname: "", status: "offline" }]);
    const runnerHistory = vi.fn(async () => ({ device_id: "d2", from: "2026-12-15T00:00:00Z", to: "2026-12-22T00:00:00Z", kept: true, online_share: 75,
      spans: [{ from: "2026-12-15T00:00:00Z", to: "2026-12-20T00:00:00Z", state: "online" }, { from: "2026-12-20T00:00:00Z", to: "2026-12-22T00:00:00Z", state: "offline" }] }));
    const operationsCsv = vi.fn(async () => "runner\n");
    URL.createObjectURL = vi.fn(() => "blob:x");
    render(<RunnerStatus api={{ devices, runnerHistory, operationsCsv } as unknown as CrApi} />);
    const table = await screen.findByRole("table", { name: "Runners" });
    await waitFor(() => expect(table.textContent).toContain("PC-2"));
    expect(table.textContent).not.toContain("PC-1");   // only those needing attention, from the address
    expect(screen.getByRole("link", { name: "PC-2" }).getAttribute("href")).toBe("#/devices?q=PC-2");
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Export CSV" })); });
    expect(operationsCsv).toHaveBeenCalledWith("runner_status", {});
    fireEvent.keyDown(screen.getByRole("button", { name: "Actions for PC-2" }), { key: "Enter" });
    fireEvent.click(await screen.findByRole("menuitem", { name: /^Online history/ }));
    expect(await screen.findByText("Online 75% of the last 7 days.")).toBeTruthy();
    expect(runnerHistory).toHaveBeenCalledWith("d2", { days: "7" });
  });
});
