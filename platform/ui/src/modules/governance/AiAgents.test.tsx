import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { CrApi } from "../../api/cr";
import { HelpProvider } from "../../components";
import { MENU_SECTIONS } from "../../shell/menu";
import type { AiAgentDetail, AiAgentRow } from "./consoleApi";
import { AiAgentsPage } from "./AiAgents";

afterEach(() => { cleanup(); localStorage.clear(); });

const ROW: AiAgentRow = { path: "Fin/Reply.flow.json", name: "Reply to customers", folder: "Fin", version: 3, steps: ["s2", "s3"], connections: ["priced", ""],
  runs: 4, succeeded: 3, failed: 1, success_rate: 0.75, ai_calls: 4, input_tokens: 165, output_tokens: 35, cost: { EUR: 0.9 },
  feedback: { up: 2, down: 1 }, last_run: { id: "r4", status: "failed", created: "2026-12-04T10:00:00Z" }, findings: { errors: 0, warnings: 2 } };
const DETAIL: AiAgentDetail = { ...ROW, findings: { errors: 1, warnings: 1 }, days: 30, step_details: [
  { step_id: "s2", connection: "priced", provider: "openai_compatible", model: "m1", tools: 2, sensitive_tools: 1, max_steps: 12, max_tokens_total: 40000, max_duration_seconds: null,
    runs: 3, failed: 1, success_rate: 0.667, ai_calls: 3, input_tokens: 160, output_tokens: 30, cost: { EUR: 0.85 }, feedback: { up: 2, down: 1 } }],
  comments: [{ ts: "2026-12-04T10:01:00Z", username: "asha", kind: "agent_step", rating: -1, comment: "Promised a refund it may not give", step_id: "s2", run_id: "r4" }] };

function fakeApi() {
  const asked: string[] = [];
  const api = {
    aiAgents: async (days: number, p: Record<string, string> = {}) => {
      const extra = new URLSearchParams(Object.entries(p).filter(([k]) => k !== "limit" && k !== "offset")).toString();
      asked.push("list " + days + (extra ? " " + extra : "")); return { days, agents: [ROW], total: 1 };
    },
    aiAgentsCsv: async () => { asked.push("csv"); return "agent\r\n"; },
    aiAgent: async (path: string, days: number) => { asked.push("agent " + path + " " + days); return DETAIL; },
  } as unknown as CrApi;
  return { api, asked };
}

describe("Monitor > AI agents (Phase 4.13)", () => {
  it("is in the Monitor menu after AI governance, for people who may read the audit trail", () => {
    const monitor = MENU_SECTIONS.find((s) => s.id === "monitor")!;
    const ids = monitor.pages.map((p) => p.id);
    expect(ids.indexOf("ai-agents")).toBe(ids.indexOf("governance") + 1);
    expect(monitor.pages.find((p) => p.id === "ai-agents")!.perm).toBe("audit.view");
  });

  it("lists each live AI agent with its figures, and a click opens its steps and the latest comments", async () => {
    const { api, asked } = fakeApi();
    render(<HelpProvider><AiAgentsPage api={api} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "AI agents" });
    const row = within(table).getAllByRole("row")[1];
    expect(within(row).getByText("Reply to customers")).toBeTruthy();
    expect(within(row).getByText("priced, Default model")).toBeTruthy();
    expect(within(row).getByText("75%")).toBeTruthy();
    expect(within(row).getByText("200")).toBeTruthy();   // 165 + 35 tokens
    expect(within(row).getByText("EUR 0.90")).toBeTruthy();
    expect(within(row).getByLabelText("2 up, 1 down")).toBeTruthy();
    expect(within(row).getByText("0 errors, 2 warnings")).toBeTruthy();
    expect(asked).toEqual(["list 30"]);
    fireEvent.click(within(row).getByRole("button", { name: "Reply to customers" }));
    const panel = await screen.findByRole("dialog", { name: "AI agent Reply to customers" });
    const steps = await within(panel).findByRole("table", { name: "AI agent steps" });
    const s2 = within(steps).getAllByRole("row")[1];
    expect(within(s2).getByText("2 (1 needs approval)")).toBeTruthy();
    expect(within(panel).getByText("1 error, 1 warning")).toBeTruthy();
    expect(within(s2).getByText("12 model turns, 40,000 tokens")).toBeTruthy();
    expect(within(s2).getByText("67%")).toBeTruthy();
    expect(within(panel).getByText("Promised a refund it may not give")).toBeTruthy();
    expect(asked).toContain("agent Fin/Reply.flow.json 30");
    fireEvent.click(within(panel).getByRole("button", { name: "Close" }));
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("searches, sorts and exports on the server, with the search and sort in the address (monitor review AG8)", async () => {
    history.replaceState(null, "", "#/ai-agents");
    const { api, asked } = fakeApi();
    render(<HelpProvider><AiAgentsPage api={api} /></HelpProvider>);
    const table = await screen.findByRole("table", { name: "AI agents" });
    fireEvent.change(screen.getByRole("searchbox", { name: "Search AI agents" }), { target: { value: "reply" } });
    await waitFor(() => expect(asked).toContain("list 30 q=reply"));
    fireEvent.click(within(table).getByRole("button", { name: "AI calls" }));
    await waitFor(() => expect(asked).toContain("list 30 q=reply&sort=ai_calls"));
    await waitFor(() => expect(location.hash).toContain("sort=ai_calls"));
    fireEvent.click(screen.getByRole("button", { name: "Export CSV" }));
    await waitFor(() => expect(asked).toContain("csv"));
  });
});
