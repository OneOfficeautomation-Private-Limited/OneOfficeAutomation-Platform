import { expect, test } from "vitest";
import { purposeText } from "./Governance";

test("what an AI call was for reads as words, and a skill keeps its own name (full test 23 Dec 2026, L1-11)", () => {
  expect(purposeText("studio_assistant")).toBe("Studio assistant");
  expect(purposeText("skill:route@3")).toBe("Skill: route@3");
  expect(purposeText(null)).toBe("");
});
