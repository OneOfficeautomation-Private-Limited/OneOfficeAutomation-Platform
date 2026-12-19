import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { repoPathProblem } from "./repoNames";

describe("RU-080: the repository's name rule, told before check-in", () => {
  it("names the characters it refuses", () => {
    expect(repoPathProblem("Finance/Invoice approval (v2).flow.json")).toBeNull();
    expect(repoPathProblem("Support/Order desk's knowledge base.flow.json")).toContain("' (apostrophe)");
    expect(repoPathProblem("A&B/Sales, north.form.json")).toContain("& (ampersand), , (comma)");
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
