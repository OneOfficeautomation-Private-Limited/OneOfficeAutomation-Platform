import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { CrApi, CrUser, RunEvent } from "../api/cr";
import { RunView } from "./Activity";

afterEach(() => { cleanup(); localStorage.clear(); });

const user = { id: "1", username: "admin", display_name: "Asha", role: "admin", permissions: ["runs.view", "runs.start"] } as unknown as CrUser;
const ev = (seq: number, type: string, runId: string, stepId?: string, data: Record<string, unknown> = {}): RunEvent => ({ seq, type, runId, stepId, ts: 1000 + seq, data });

/** A run whose child agent uses the same step ids as the run (s1, s2): Phase 4 G-b keeps both apart. */
const EVENTS: RunEvent[] = [
  ev(1, "run.started", "r1", undefined, { automation: "parent", totalSteps: 2, depth: 0 }),
  ev(2, "step.started", "r1", "s1", { action: "core/log" }), ev(3, "step.finished", "r1", "s1", { action: "core/log", durationMs: 5 }),
  ev(4, "step.started", "r1", "s2", { action: "core/run_bot" }),
  ev(5, "run.started", "r1.s2", undefined, { automation: "child", totalSteps: 2, depth: 1, parentRunId: "r1", parentStep: "s2" }),
  ev(6, "step.started", "r1.s2", "s1", { action: "core/set" }), ev(7, "step.finished", "r1.s2", "s1", { action: "core/set", durationMs: 2 }),
  ev(8, "step.started", "r1.s2", "s2", { action: "core/log" }), ev(9, "step.failed", "r1.s2", "s2", { action: "core/log", code: "LOG.BAD", message: "bad" }),
  ev(10, "run.finished", "r1.s2", undefined, { status: "failed" }),
  ev(11, "step.finished", "r1", "s2", { action: "core/run_bot", durationMs: 20 }),
  ev(12, "run.finished", "r1", undefined, { status: "success" }),
];

function fakeApi(events: RunEvent[]) {
  const api = {
    run: async () => ({ id: "r1", bot_path: "Finance/Parent.flow.json", status: "success", started: "2026-12-06T08:00:00Z", finished: "2026-12-06T08:00:10Z", duration_ms: 10000, events }),
    runAiCalls: async () => [],
  };
  return api as unknown as CrApi;
}

describe("the run view", () => {
  it("tells the same step id in the run and in a child agent apart, and counts only the run's own steps", async () => {
    render(<RunView api={fakeApi(EVENTS)} user={user} id="r1" names={{ "core/log": "Log", "core/set": "Set", "core/run_bot": "Run agent" }} onClose={() => {}} onOpen={() => {}}
      onNotice={() => {}} onChanged={() => {}} newer={null} older={null} onSearch={() => {}} />);
    const steps = await screen.findByRole("list", { name: "Steps" });
    const items = within(steps).getAllByRole("listitem");
    expect(items).toHaveLength(4);   // s1, s2 of the run and s1, s2 of the child
    expect(within(steps).getAllByText("Child agent")).toHaveLength(2);
    expect(within(steps).getByText("LOG.BAD: bad")).toBeTruthy();
    expect(screen.getByRole("tab", { name: "Steps (4)" })).toBeTruthy();
    expect(screen.getByText(/^2 of 2 steps/)).toBeTruthy();   // the child's steps are its step's work
  });
});
