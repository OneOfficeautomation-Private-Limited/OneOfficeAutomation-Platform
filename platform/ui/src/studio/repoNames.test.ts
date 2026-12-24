import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { repoPathProblem } from "./repoNames";

describe("RU-080: the repository's name rule, told before check-in", () => {
  it("names the characters it refuses", () => {
    expect(repoPathProblem("Finance/Invoice approval (v2).flow.json")).toBeNull();
    expect(repoPathProblem("Support/Order desk's knowledge base.flow.json")).toContain("' (apostrophe)");
    expect(repoPathProblem("A&B/Sales, north.form.json")).toContain("& (ampersand), , (comma)");
    for (const p of ["Büro/Prüfung", "総務部/請求書", "المالية/فواتير", "वित्त/चालान"]) expect(repoPathProblem(p + ".flow.json")).toBeNull();   // any language (L4-01)
    expect(repoPathProblem("Finance/notes.txt")).toBeNull();   // not checked in at all
    expect(repoPathProblem("a/b/c/d/e/f/g/h/i/j.flow.json")).toContain("8 deep");
  });
});

describe("RU-002: the top bar keeps Help on its line on a narrow window", () => {
  it("lets the search shrink from nothing instead of starting at 560 px", () => {
    const css = readFileSync(join(process.cwd(), "src/studio/studio.css"), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");
    const rule = css.match(/\n\.st-search \{([^}]*)\}/)![1];
    expect(rule).toContain("flex: 1 1 0");
    expect(rule).toContain("max-width: 560px");
  });
});

describe("full product test L4-02 and L4-03: the step tool bar and line numbers", () => {
  const css = readFileSync(join(process.cwd(), "src/studio/studio.css"), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");
  it("wraps the tool bar when it does not fit, so no tool lies under Full screen", () => {
    expect(css).not.toMatch(/\.st-edit-bar \{[^}]*nowrap/);
  });
  it("gives line numbers room for as many digits as the agent has", () => {
    expect(css.match(/\n\.st-step-n \{([^}]*)\}/)![1]).toContain("var(--st-lines");
  });
});
