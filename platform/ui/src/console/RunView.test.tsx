import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { AiCall, CrApi, CrUser, RunEvent, RunTraceData } from "../api/cr";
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

/** The trace One CommandCenter builds for EVENTS (Phase 4.11): the child agent under s2, an AI call on its failing step. */
const TRACE: RunTraceData = {
  run: { id: "r1", bot_path: "Finance/Parent.flow.json", status: "success", duration_ms: 10000 },
  spans: [
    { id: "0", parent: null, depth: 0, kind: "run", run: "r1", name: "Finance/Parent.flow.json", start: 1001000, end: 1012000, duration_ms: 11000, status: "success" },
    { id: "1", parent: "0", depth: 1, kind: "step", run: "r1", step: "s1", name: "core/log", start: 1002000, end: 1003000, duration_ms: 1000, status: "success" },
    { id: "2", parent: "0", depth: 1, kind: "step", run: "r1", step: "s2", name: "core/run_bot", start: 1004000, end: 1011000, duration_ms: 7000, status: "success" },
    { id: "3", parent: "2", depth: 2, kind: "run", run: "r1.s2", name: "child", start: 1005000, end: 1010000, duration_ms: 5000, status: "failed" },
    { id: "4", parent: "3", depth: 3, kind: "step", run: "r1.s2", step: "s2", name: "core/log", start: 1008000, end: 1009000, duration_ms: 1000, status: "failed", code: "LOG.BAD",
      ai: { calls: 1, input_tokens: 100, output_tokens: 20, cost: { EUR: 0.08 } } },
  ],
  totals: { spans: 5, steps: 3, failed_steps: 1, sub_runs: 1, ai_calls: 1, input_tokens: 100, output_tokens: 20, cost: { EUR: 0.08 }, duration_ms: 10000 },
  truncated: false,
};

function fakeApi(events: RunEvent[], calls: AiCall[] = []) {
  const api = {
    run: async () => ({ id: "r1", bot_path: "Finance/Parent.flow.json", status: "success", started: "2026-12-06T08:00:00Z", finished: "2026-12-06T08:00:10Z", duration_ms: 10000, events }),
    runAiCalls: async () => calls,
    runTrace: async () => TRACE,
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

  it("shows the trace as nested spans with AI tokens and cost, and a span's step opens in Steps", async () => {
    render(<RunView api={fakeApi(EVENTS)} user={user} id="r1" names={{ "core/log": "Log", "core/set": "Set", "core/run_bot": "Run agent" }} onClose={() => {}} onOpen={() => {}}
      onNotice={() => {}} onChanged={() => {}} newer={null} older={null} onSearch={() => {}} />);
    fireEvent.click(await screen.findByRole("tab", { name: "Trace" }));
    const table = await screen.findByRole("table", { name: "Trace" });
    const rows = within(table).getAllByRole("row");
    expect(rows).toHaveLength(6);   // the header and five spans
    expect(within(table).getByText("Child agent: child")).toBeTruthy();
    expect(within(rows[5]).getByText(/Failed LOG\.BAD/)).toBeTruthy();
    expect(within(rows[5]).getByText("120")).toBeTruthy();   // 100 + 20 tokens
    expect(within(rows[5]).getByText("EUR 0.08")).toBeTruthy();
    expect(screen.getByText(/1 AI call · 100 \+ 20 tokens \(120\) · cost EUR 0\.08/)).toBeTruthy();
    // the child agent's failing step opens in Steps, marked there (not the run's own s2)
    fireEvent.click(within(rows[5]).getByRole("button", { name: /s2/ }));
    expect(screen.getByRole("tab", { name: "Steps (4)" }).getAttribute("aria-selected")).toBe("true");
    const marked = within(screen.getByRole("list", { name: "Steps" })).getAllByRole("listitem").filter((li) => li.getAttribute("aria-current") === "step");
    expect(marked).toHaveLength(1);
    expect(within(marked[0]).getByText("Child agent")).toBeTruthy();
    expect(within(marked[0]).getByText("LOG.BAD: bad")).toBeTruthy();
  });

  it("gives each AI call its cost", async () => {
    const calls: AiCall[] = [{ ts: "2026-12-06T08:00:02Z", purpose: "ai_agent", model: "model-a", connection: "priced", input_tokens: 100, output_tokens: 20, cost: 0.08, currency: "EUR" },
      { ts: "2026-12-06T08:00:03Z", purpose: "ai_agent", model: "model-b", connection: "free", input_tokens: 5, output_tokens: 5 }];
    render(<RunView api={fakeApi(EVENTS, calls)} user={user} id="r1" names={{}} onClose={() => {}} onOpen={() => {}}
      onNotice={() => {}} onChanged={() => {}} newer={null} older={null} onSearch={() => {}} />);
    fireEvent.click(await screen.findByRole("tab", { name: "AI calls (2)" }));
    const table = screen.getByRole("table", { name: "AI calls" });
    expect(within(table).getByRole("columnheader", { name: "Cost" })).toBeTruthy();
    expect(within(table).getByText("EUR 0.08")).toBeTruthy();
    expect(within(table).getAllByText("—").length).toBeGreaterThan(0);   // no prices, no cost
  });

  it("answers Why did this fail? with the catalogue's part and the AI-written part (Phase 4.12)", async () => {
    const asked: string[] = [];
    const failed = {
      run: async () => ({ id: "r2", bot_path: "Finance/Pay.flow.json", status: "failed", started: "2026-12-06T08:00:00Z", finished: "2026-12-06T08:00:10Z", duration_ms: 10000,
        error: JSON.stringify({ code: "RUN.TIMEOUT", message: "Run exceeded its maximum duration", stepId: "s2" }), events: [] }),
      runAiCalls: async () => [],
      explainRun: async (id: string) => {
        asked.push(id);
        return { run_id: id, bot_path: "Finance/Pay.flow.json", status: "failed", log_lines_sent: 2,
          plain: { code: "RUN.TIMEOUT", message: "Run exceeded its maximum duration", meaning: "Run exceeded its maximum duration", fix: "Raise the run time limit.",
            catalogue_fix: "Split the agent.", in_catalogue: true, step: { id: "s2", action: "ooa.browser/wait_for" } },
          ai: { text: "The portal did not answer in time.", ai_written: true, language: "en" } };
      },
    } as unknown as CrApi;
    render(<RunView api={failed} user={user} id="r2" names={{ "ooa.browser/wait_for": "Wait for" }} onClose={() => {}} onOpen={() => {}}
      onNotice={() => {}} onChanged={() => {}} newer={null} older={null} onSearch={() => {}} />);
    const box = await screen.findByRole("note", { name: "Why it ended" });
    fireEvent.click(within(box).getByRole("button", { name: "Why did this fail?" }));
    const answer = await within(box).findByRole("region", { name: "Why it failed" });
    expect(asked).toEqual(["r2"]);
    expect(within(answer).getByText("Raise the run time limit.")).toBeTruthy();
    expect(within(answer).getByText("Split the agent.")).toBeTruthy();
    expect(within(answer).getByText(/Wait for/)).toBeTruthy();
    const ai = within(answer).getByRole("group", { name: "AI-written explanation" });
    expect(within(ai).getByText("The portal did not answer in time.")).toBeTruthy();
    expect(within(ai).getByText("AI-written")).toBeTruthy();
    expect(within(ai).getByText(/last 2 log lines \(personal data masked\)/)).toBeTruthy();
  });

  it("an AI agent step's answer and the AI-written explanation take thumbs (Phase 4.13)", async () => {
    const sent: Record<string, unknown>[] = [];
    const events: RunEvent[] = [
      ev(1, "run.started", "r4", undefined, { automation: "reply", totalSteps: 1, depth: 0 }),
      ev(2, "step.started", "r4", "s2", { action: "ooa.ai_agent/run" }),
      ev(3, "variable.set", "r4", "s2", { name: "answer", value: "Refund approved" }),
      ev(4, "step.failed", "r4", "s2", { action: "ooa.ai_agent/run", code: "AI.CALL_LIMIT", message: "too many" }),
      ev(5, "run.finished", "r4", undefined, { status: "failed" }),
    ];
    const api = {
      run: async () => ({ id: "r4", bot_path: "Fin/Reply.flow.json", status: "failed", duration_ms: 10, error: JSON.stringify({ code: "AI.CALL_LIMIT", message: "too many", stepId: "s2" }), events }),
      runAiCalls: async () => [],
      explainRun: async (id: string) => ({ run_id: id, bot_path: "Fin/Reply.flow.json", status: "failed", log_lines_sent: 0,
        plain: { code: "AI.CALL_LIMIT", message: "too many", meaning: "Too many AI calls", fix: "Raise the limit.", in_catalogue: true },
        ai: { text: "It looped on the order lookup.", ai_written: true, language: "en", connection: "priced" } }),
      aiFeedback: async (b: Record<string, unknown>) => { sent.push(b); return { id: "fb_1", kind: b.kind, rating: b.rating, changed: false }; },
    } as unknown as CrApi;
    render(<RunView api={api} user={user} id="r4" names={{ "ooa.ai_agent/run": "Run AI agent" }} onClose={() => {}} onOpen={() => {}}
      onNotice={() => {}} onChanged={() => {}} newer={null} older={null} onSearch={() => {}} />);
    const steps = await screen.findByRole("list", { name: "Steps" });
    fireEvent.click(within(steps).getByRole("button", { name: "Not helpful" }));
    await screen.findByText("Noted.");
    expect(sent[0]).toMatchObject({ kind: "agent_step", rating: -1, run_id: "r4", step_id: "s2", ref: "agent_step:r4:s2", answer: "answer = Refund approved" });
    fireEvent.click(screen.getByRole("button", { name: "Why did this fail?" }));
    const ai = await screen.findByRole("group", { name: "AI-written explanation" });
    fireEvent.click(within(ai).getByRole("button", { name: "Helpful" }));
    await within(ai).findByText("Noted.");
    expect(sent[1]).toMatchObject({ kind: "run_explain", rating: 1, run_id: "r4", ref: "run_explain:r4", connection: "priced", answer: "It looped on the order lookup." });
  });

  it("says why there is no AI-written part when AI is off", async () => {
    const failed = {
      run: async () => ({ id: "r3", bot_path: "Finance/Pay.flow.json", status: "failed", duration_ms: 10, error: JSON.stringify({ code: "X.UNKNOWN", message: "Odd" }), events: [] }),
      runAiCalls: async () => [],
      explainRun: async (id: string) => ({ run_id: id, bot_path: "Finance/Pay.flow.json", status: "failed", log_lines_sent: 0, ai: null,
        ai_note: "AI is switched off in One CommandCenter, so only the catalogue's answer is given.",
        plain: { code: "X.UNKNOWN", message: "Odd", meaning: "Odd", fix: "Check the step.", in_catalogue: false } }),
    } as unknown as CrApi;
    render(<RunView api={failed} user={user} id="r3" names={{}} onClose={() => {}} onOpen={() => {}}
      onNotice={() => {}} onChanged={() => {}} newer={null} older={null} onSearch={() => {}} />);
    fireEvent.click(await screen.findByRole("button", { name: "Why did this fail?" }));
    const answer = await screen.findByRole("region", { name: "Why it failed" });
    expect(within(answer).getByText(/not in the error catalogue/)).toBeTruthy();
    expect(within(answer).getByText(/AI is switched off/)).toBeTruthy();
    expect(within(answer).queryByRole("group", { name: "AI-written explanation" })).toBeNull();
  });

  it("shows the run's own message where the catalogue's line has a gap for a value", async () => {
    const failed = {
      run: async () => ({ id: "r5", bot_path: "Fin/Post.flow.json", status: "failed", duration_ms: 10, error: JSON.stringify({ code: "BROWSER.NOT_FOUND", message: "No element matches #post" }), events: [] }),
      runAiCalls: async () => [],
      explainRun: async (id: string) => ({ run_id: id, bot_path: "Fin/Post.flow.json", status: "failed", log_lines_sent: 0, ai: null,
        plain: { code: "BROWSER.NOT_FOUND", message: "No element matches #post", meaning: "No element matches …", fix: "Check the selector.", in_catalogue: true } }),
    } as unknown as CrApi;
    render(<RunView api={failed} user={user} id="r5" names={{}} onClose={() => {}} onOpen={() => {}}
      onNotice={() => {}} onChanged={() => {}} newer={null} older={null} onSearch={() => {}} />);
    fireEvent.click(await screen.findByRole("button", { name: "Why did this fail?" }));
    const answer = await screen.findByRole("region", { name: "Why it failed" });
    expect(within(answer).getByText("No element matches #post")).toBeTruthy();
    expect(within(answer).queryByText(/…/)).toBeNull();
    expect(within(answer).getByText("Check the selector.")).toBeTruthy();
  });
});
