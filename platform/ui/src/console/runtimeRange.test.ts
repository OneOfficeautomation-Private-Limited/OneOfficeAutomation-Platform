import { describe, expect, it } from "vitest";
import { runtimeMet, runtimeWarning } from "./runtimeRange";

describe("the runner version an agent needs (Phase 0.2)", () => {
  it("reads the ranges One CommandCenter reads", () => {
    expect(runtimeMet("0.5.1", ">=0.5.0")).toBe(true);
    expect(runtimeMet("0.4.9", ">=0.5.0")).toBe(false);
    expect(runtimeMet("1.4.0", "^1.2.0")).toBe(true);
    expect(runtimeMet("2.0.0", "^1.2.0")).toBe(false);
    expect(runtimeMet("0.2.9", "^0.2.0")).toBe(true);
    expect(runtimeMet("0.3.0", "^0.2.0")).toBe(false);
    expect(runtimeMet("1.2.9", "~1.2.0")).toBe(true);
    expect(runtimeMet("1.3.0", "~1.2.0")).toBe(false);
    expect(runtimeMet("1.2.0-SNAPSHOT", "1.2.0")).toBe(true);
    expect(runtimeMet("anything", "")).toBe(true);
    expect(runtimeMet(null, ">=0.1.0")).toBe(false);
    expect(runtimeMet("1.0.0", ">=1.0")).toBe(false);
  });

  it("warns before a run on a runner that is too old", () => {
    expect(runtimeWarning(">=0.6.0", { name: "PC-1", agent_version: "0.5.0" })).toContain("needs runner version >=0.6.0, and PC-1 has 0.5.0");
    expect(runtimeWarning(">=0.6.0", { name: "PC-1", agent_version: "0.6.1" })).toBeNull();
    expect(runtimeWarning(undefined, { name: "PC-1" })).toBeNull();
    expect(runtimeWarning(">=0.6.0", undefined)).toBeNull();
  });
});
