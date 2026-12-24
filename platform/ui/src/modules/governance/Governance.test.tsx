import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { CrApi } from "../../api/cr";
import { HelpProvider } from "../../components";
import type { AiGovernance, GovCall } from "./consoleApi";
import { Governance, govCost, maskedText } from "./Governance";

afterEach(() => { cleanup(); localStorage.clear(); });
beforeEach(() => { history.replaceState(null, "", "#/governance"); });

const CALL: GovCall = { id: "ai_0000000000000001", ts: "2026-12-20T08:00:00Z", bot_path: "Fin/Pay.flow.json", requested_by: "asha", purpose: "prompt", provider: "openai", model: "m1",
  input_tokens: 80, output_tokens: 20, masked: { email: 2, name: 1 }, prompt_sha256: "abcdef1234567890", run_id: "r1", cost: 0.5, currency: "EUR", outcome: "failed",
  error_code: "AI.TIMEOUT", attempt: 1, has_content: true };
const GOV: AiGovernance = { totals: { calls: 260, input_tokens: 1000, output_tokens: 500, masked_calls: 3, tool_calls: 1, avg_latency_ms: 800, failed: 26, blocked: 2, error_rate: 0.1,
    cost: { EUR: 1.5, "": 0.25 } },
  by_model: [{ provider: "openai", model: "m1", calls: 260, failed: 26, blocked: 2, error_rate: 0.1, input_tokens: 1000, output_tokens: 500, cost: { EUR: 1.5 } }],
  by_agent: [{ bot_path: "Fin/Pay.flow.json", calls: 250, tokens: 1400, input_tokens: 900, output_tokens: 500 },
    { bot_path: null, other: true, label: "Other agents", count: 5, calls: 10, tokens: 100, input_tokens: 100, output_tokens: 0 }],
  by_user: [{ requested_by: "asha", calls: 260, tokens: 1500, input_tokens: 1000, output_tokens: 500 }],
  guardrails: { blocked_calls: 2, blocked_by_code: { "AI.BUDGET_REACHED": 2 }, masked_calls: 3, masked_by_kind: { email: 4, name: 1 }, steps_stopped: 1,
    approvals: { asked: 5, approved: 2, refused: 2, unanswered: 1, tasks_link: true } },
  facets: { models: ["m1"], connections: ["priced"], users: ["asha"], purposes: ["prompt"], agents: ["Fin/Pay.flow.json"] },
  budget: { zone: "UTC", month: "2026-12", month_start: "2026-12-01T00:00:00Z", month_end: "2027-01-01T00:00:00Z", connections: [{ connection: "priced", model: "m1", monthly_tokens: 10000,
    used_tokens: 9000, used_pct: 90, forecast_tokens: 13000, forecast_pct: 130, cost: { EUR: 9 }, retires_on: "2027-01-15", retiring: true }] },
  logging: { full: true, content_days: 30, calls_days: 0, may_see_content: true }, all_folders: true, recent: [CALL], calls_total: 260 };

function fakeApi() {
  const asked: string[] = [];
  const api = {
    governance: async (p: Record<string, string>) => { asked.push("figures " + new URLSearchParams(p).toString()); return GOV; },
    aiCalls: async (p: Record<string, string>) => { asked.push("calls " + new URLSearchParams(p).toString()); return { calls: [CALL], total: 260 }; },
    aiCallsCsv: async () => { asked.push("csv"); return "time,agent\r\nx,y\r\n"; },
    aiCallContent: async (id: string) => { asked.push("content " + id); return { id, content: { prompt: "Hi <PERSON_1>", answer: "Hello" } }; },
  } as unknown as CrApi;
  return { api, asked };
}

describe("Monitor > AI governance (monitor review)", () => {
  it("reads masking as words and keeps unknown currencies apart", () => {
    expect(maskedText({ email: 2, name: 1 })).toBe("Email 2, Name 1");
    expect(maskedText('["PERSON"]')).toBe("Person");
    expect(maskedText(null)).toBe("");
    expect(govCost({ EUR: 1.5, "": 0.25 })).toBe("EUR 1.50 + 0.25 (unknown currency)");
  });

  it("shows the logging state, outcomes, a paged calls list from the server and a logged prompt", async () => {
    const { api, asked } = fakeApi();
    render(<HelpProvider><Governance api={api} onNotice={() => {}} /></HelpProvider>);
    expect(await screen.findByText("Full logging: on, kept 30 days")).toBeTruthy();
    const table = await screen.findByRole("table", { name: "Recent AI calls" });
    const row = (await within(table).findAllByRole("row"))[1];
    expect(within(row).getByText("Email 2, Name 1")).toBeTruthy();
    expect(within(row).getByText("Failed")).toBeTruthy();
    expect(within(row).getByText("AI.TIMEOUT")).toBeTruthy();
    expect(within(row).getByText("EUR 0.50")).toBeTruthy();
    expect(screen.getByText("1–50 of 260")).toBeTruthy();
    expect(screen.getByText("10%")).toBeTruthy();   // the error rate figure
    await waitFor(() => expect(asked.some((a) => a.startsWith("calls ") && a.includes("limit=50") && a.includes("offset=0"))).toBe(true));
    // the next page asks the server
    fireEvent.click(screen.getByRole("button", { name: "Next page" }));
    await waitFor(() => expect(asked.some((a) => a.includes("offset=50"))).toBe(true));
    expect(location.hash).toContain("page=2");
    // sorting is the server's, kept in the address
    fireEvent.click(within(table).getByRole("button", { name: "Tokens" }));
    await waitFor(() => expect(asked.some((a) => a.includes("sort=tokens"))).toBe(true));
    expect(location.hash).toContain("sort=tokens");
    // a logged prompt
    fireEvent.click(within(row).getByRole("button", { name: "Prompt" }));
    expect(await screen.findByText("Hello")).toBeTruthy();
    expect(asked).toContain("content ai_0000000000000001");
  });

  it("opens an agent's calls from By agent, shows the others row, guardrails and the budget in UTC, and exports on the server", async () => {
    const { api, asked } = fakeApi();
    render(<HelpProvider><Governance api={api} onNotice={() => {}} /></HelpProvider>);
    fireEvent.click(await screen.findByRole("tab", { name: /^By agent/ }));
    const byAgent = screen.getByRole("table", { name: "By agent" });
    expect(within(byAgent).getByText("Other agents (5)")).toBeTruthy();
    fireEvent.click(within(byAgent).getByText("Pay"));
    expect(screen.getByRole("tab", { name: /^Calls/ }).getAttribute("aria-selected")).toBe("true");
    await waitFor(() => expect(asked.some((a) => a.startsWith("calls ") && a.includes("agent=Fin%2FPay.flow.json"))).toBe(true));
    expect(location.hash).toContain("agent=Fin%2FPay.flow.json");
    fireEvent.click(screen.getByRole("tab", { name: /^Guardrails/ }));
    expect(within(screen.getByRole("table", { name: "Masked by kind" })).getByText("Email")).toBeTruthy();
    const guard = screen.getByRole("group", { name: "Guardrails" });
    const askedSum = within(guard).getByText("Approvals AI steps asked for").closest("a")!;
    expect(askedSum.textContent).toContain("5");
    expect(askedSum.getAttribute("href")).toBe("#/inbox?tab=completed&all=1&q=AI%20agent%3A%20allow");
    expect(within(guard).getByText("Approvals refused").closest(".cc-sum")!.textContent).toContain("2");
    fireEvent.click(screen.getByRole("tab", { name: /^Budget/ }));
    expect(screen.getByText(/counted in UTC/)).toBeTruthy();
    expect(within(screen.getByRole("table", { name: "Budget" })).getByText("13,000 (130%)")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Export CSV" }));
    await waitFor(() => expect(asked).toContain("csv"));
  });

  it("hides Export CSV without audit.export", async () => {
    const { api } = fakeApi();
    render(<HelpProvider><Governance api={api} onNotice={() => {}} permissions={["audit.view"]} /></HelpProvider>);
    await screen.findByRole("table", { name: "Recent AI calls" });
    expect(screen.queryByRole("button", { name: "Export CSV" })).toBeNull();
  });
});
