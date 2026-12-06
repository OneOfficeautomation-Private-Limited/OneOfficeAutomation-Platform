import { describe, expect, it } from "vitest";
import { guardrailLine } from "./Activity";

/** Phase 4.7d: a run's guardrail events read as plain log lines. */
describe("guardrail events in the run log", () => {
  it("says what was found or which rule acted, and what happened", () => {
    expect(guardrailLine({ kind: "prompt_injection", action: "log", where: "tool_result", tool: "mcp:crm", found: ["instruction_override", "hidden_instructions"] }))
      .toBe("AI guardrail: prompt injection in the tool result of mcp:crm (instruction override, hidden instructions): logged");
    expect(guardrailLine({ kind: "tool_rule", action: "block", tool: "mcp:delete_customer", rule: "1: mcp:delete_customer" }))
      .toBe("AI guardrail: tool rule 1: mcp:delete_customer for mcp:delete_customer: the step stops");
    expect(guardrailLine({ kind: "tool_rule", action: "ask", tool: "pay_invoice", rule: "2: Finance/Payments/" })).toContain("a person is asked first");
  });
});
