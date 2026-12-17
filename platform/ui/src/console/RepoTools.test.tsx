import { describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import type { CodePolicy } from "../api/cr";
import { CodeRules, ruleText, rulesToSave } from "./RepoTools";

/** Phase 4.6d: the rules editor keeps each setting's kind: numbers, lists, text, and yes/no settings as true or false. */
const pol: CodePolicy = { enforce_at_checkin: false, rules: {
  ai_agent_sensitive_tools: { enabled: true, severity: "warning", description: "Sensitive tools", params: { tools: ["mcp:*"], open_mcp_servers: true, need_approvers: true } },
  ai_agent_limits: { enabled: true, severity: "warning", description: "Limits", params: { max_steps: 25, max_tokens: 200000 } },
  variable_naming: { enabled: false, severity: "warning", description: "Names", params: { pattern: "^[a-z]+$" } },
} };

describe("code analysis rules editor", () => {
  it("saves yes/no settings as booleans, numbers as numbers and lists as lists", () => {
    const text = { ...ruleText(pol), "ai_agent_sensitive_tools.need_approvers": "false", "ai_agent_sensitive_tools.tools": "mcp:*, Finance/Payments" };
    const saved = rulesToSave(pol, text).rules;
    expect(saved.ai_agent_sensitive_tools.params).toEqual({ tools: ["mcp:*", "Finance/Payments"], open_mcp_servers: true, need_approvers: false });
    expect(saved.ai_agent_limits.params).toEqual({ max_steps: 25, max_tokens: 200000 });
    expect(saved.variable_naming.params).toEqual({ pattern: "^[a-z]+$" });
  });

  it("shows a yes/no setting as a tick box and names AI rules with AI", () => {
    const onText = vi.fn();
    render(<CodeRules pol={pol} text={ruleText(pol)} edit onPol={() => {}} onText={onText} />);
    expect(screen.getByText("AI agent sensitive tools")).toBeTruthy();
    const box = screen.getByRole("checkbox", { name: "AI agent sensitive tools: need approvers" }) as HTMLInputElement;
    expect(box.checked).toBe(true);
    fireEvent.click(box);
    expect(onText).toHaveBeenCalledWith(expect.objectContaining({ "ai_agent_sensitive_tools.need_approvers": "false" }));
    expect(screen.getByRole("textbox", { name: "AI agent limits: max steps" })).toBeTruthy();
  });
});
