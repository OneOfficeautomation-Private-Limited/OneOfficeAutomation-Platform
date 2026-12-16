import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser, type Dashboard } from "../api/cr";
import { HelpProvider } from "../components";
import { Home } from "./Home";

afterEach(() => { cleanup(); });

const figures: Dashboard = {
  running: 2, queued: 1, waiting_person: 3, success_24h: 9, failed_24h: 4, success_rate_24h: 69, avg_duration_ms_24h: 1200,
  devices_online: 1, devices_total: 2, bots: 5, schedules: 6, queue_items_waiting: 7, hours_saved_30d: 1, open_tasks: 2,
} as Dashboard;

function api(d: Dashboard) {
  const f = (async (url: string) => url.startsWith("/api/dashboard")
    ? new Response(JSON.stringify(d), { status: 200 })
    : new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 })) as typeof fetch;
  return new CrApi("/api/", f);
}
const user = (permissions: string[]) => ({ username: "op", role: "operator", permissions } as unknown as CrUser);
const ALL = ["runs.view", "devices.view", "repo.view", "schedules.view"];
const href = async (label: string) => (await screen.findByText(label)).closest("a")?.getAttribute("href") ?? null;

describe("Status figures (Phase 3.6)", () => {
  it("open their lists already filtered, so each list shows what its figure counts", async () => {
    render(<HelpProvider><Home api={api(figures)} user={user(ALL)} pageHref={(p) => "#/" + p} /></HelpProvider>);
    expect(await href("Running now")).toBe("#/activity?tab=progress&status=running");
    expect(await href("Waiting for a person")).toBe("#/activity?tab=progress&status=waiting_person");
    expect(await href("Waiting to start")).toBe("#/activity?tab=progress&status=queued");
    expect(await href("Succeeded")).toBe("#/activity?tab=completed&status=success&period=24h");
    expect(await href("Failed")).toBe("#/activity?tab=completed&status=failed&period=24h");
    expect(await href("Success rate")).toBe("#/activity?tab=completed&period=24h&group=status");
    expect(await href("Runners online")).toBe("#/devices?status=online%2Cbusy%2Cmaintenance");
    expect(await href("Agents (Public)")).toBe("#/automation");
    expect(await href("Active schedules")).toBe("#/schedules?state=on");
    expect(await href("Work items waiting")).toBe("#/queues?waiting=1");
    expect(await href("Tasks waiting for you")).toBe("#/inbox");
  });

  it("show Waiting for a person only when some run waits, and no link where the role may not open the list", async () => {
    render(<HelpProvider><Home api={api({ ...figures, waiting_person: 0 })} user={user(["repo.view"])} pageHref={(p) => "#/" + p} /></HelpProvider>);
    expect(await screen.findByText("Running now")).toBeTruthy();
    expect(screen.queryByText("Waiting for a person")).toBeNull();
    expect(await href("Running now")).toBeNull();
    expect(await href("Runners online")).toBeNull();
    expect(await href("Agents (Public)")).toBe("#/automation");
  });
});
