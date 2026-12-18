import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

/**
 * The agent editor's layout (owner's requests F19-F22, 17 Dec 2026), read from the stylesheet as the browser applies it:
 * for each selector the last rule that sets a property wins (jsdom has no layout to measure).
 */
const css = readFileSync(join(process.cwd(), "src/studio/studio.css"), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");
const rules = [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map(([, sel, body]) => ({ sels: sel.split(",").map((s) => s.trim().replace(/\s+/g, " ")), body }));
/** The value the last rule for exactly this selector gives the property. */
const value = (selector: string, prop: string) => {
  let found: string | undefined;
  for (const r of rules) if (r.sels.includes(selector)) {
    const m = new RegExp("(?:^|;|\\s)" + prop.replace(/[.*+?^${}()|[\]\\-]/g, "\\$&") + "\\s*:\\s*([^;]+)").exec(r.body);
    if (m) found = m[1].trim();
  }
  return found;
};
const px = (v: string | undefined) => Number(/^(\d+(?:\.\d+)?)px/.exec(v ?? "")?.[1] ?? NaN);

describe("F19: the steps list takes less height", () => {
  it("has 30 px rows (24 px compact), 13 px text and smaller part headings and pills", () => {
    expect(value(".st-agent-wrap", "--ui-step")).toBe("30px");
    expect(value(".st-agent-wrap.is-compact", "--ui-step")).toBe("24px");
    expect(px(value(".st-agent-wrap .st-step", "font-size"))).toBeLessThanOrEqual(13);
    expect(px(value(".st-section", "height"))).toBeLessThanOrEqual(24);
    expect(px(value(".st-sum-pill", "height"))).toBeLessThanOrEqual(18);
    // the row's tools fit inside the row
    expect(px(value(".st-step-tools .ui-icon-btn", "height"))).toBeLessThanOrEqual(24);
    expect(px(value(".is-compact .st-step-tools .ui-icon-btn", "height"))).toBeLessThanOrEqual(20);
  });
});

describe("F20: fold and unfold from both sides of a block's row", () => {
  it("keeps a gutter beside the line number on every row, where the left fold control sits", () => {
    expect(px(value(".st-fold-slot", "width"))).toBe(14);
    expect(value(".st-fold-left", "position")).toBe("absolute");
    // over the gutter: the row's left padding (4 px), the line number (30 px) and the gap (8 px)
    expect(value(".st-fold-left", "left")).toBe("42px");
  });
});

describe("F21: compact Save, Run, Debug and Check in", () => {
  it("are 26 px high with 12 px text wherever the editor opens, Studio on its own and the console alike", () => {
    expect(value(".st-top-actions .ui-btn", "height")).toBe("26px");
    expect(value(".st-top-actions .ui-btn", "font-size")).toBe("12px");
    // no longer only outside the console (the console's agent pages had the full-size ones)
    expect(rules.some((r) => r.sels.some((s) => s.includes(":not(.cc-app) .st-top-actions .ui-btn")))).toBe(false);
  });
});

describe("F22: no wasted room under the agent's name", () => {
  it("keeps the editor's buttons on the top bar's one line and lowers the bars above the steps", () => {
    expect(value(".st-top .st-top-actions", "flex-wrap")).toBe("nowrap");
    expect(value(".st-search", "flex")).toBe("1 1 0");   // the search gives way instead of pushing the buttons down
    expect(px(value(".st-tabs", "min-height"))).toBeLessThanOrEqual(32);
    expect(px(value(".st-editbar", "min-height"))).toBeLessThanOrEqual(36);
  });
});
