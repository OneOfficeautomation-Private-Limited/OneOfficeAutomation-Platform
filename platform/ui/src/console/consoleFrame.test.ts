import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

/**
 * .cc-app is the class of the whole console (ConsoleApp's outer frame). A rule for .cc-app on its own styles every page,
 * so it may not limit the width: once the Apps page (G67) used the same name for one app's form, with max-width 760px,
 * and squeezed the whole console into 760 pixels on every screen.
 */
describe("the console frame", () => {
  const css = readFileSync(join(__dirname, "console.css"), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");

  it("has no rule for .cc-app on its own that limits its width", () => {
    const rules = [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)];
    const bad = rules.filter(([, sel, body]) =>
      sel.split(",").some((s) => s.trim() === ".cc-app") && /(^|;)\s*(max-width|width)\s*:/.test(body));
    expect(bad.map(([r]) => r.trim())).toEqual([]);
  });

  it("is still the class of the console's outer frame, as the other rules expect", () => {
    expect(readFileSync(join(__dirname, "ConsoleApp.tsx"), "utf8")).toContain('className="st-app cc-app"');
  });
});

/**
 * Layout fixes 27 Nov 2026, items 1 and 2. The console's main area is the one thing that scrolls: once a rule meant for
 * Studio on its own (".st-app > .st-body > .st-main.cc-main { overflow: visible }") matched the console too, the whole
 * window scrolled and the top bar and menu scrolled away. And a tab may grow to fit its text: a fixed height cut the
 * three-line process steps of Document Automation.
 */
describe("the console's scrolling and tabs", () => {
  const strip = (f: string) => readFileSync(join(__dirname, f), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");
  const rules = (css: string) => [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map(([, sel, body]) => ({ sel: sel.trim(), body }));
  const all = [...rules(strip("console.css")), ...rules(strip("../studio/studio.css"))];

  it("never lets the main area stop scrolling, except in Studio on its own", () => {
    const bad = all.filter(({ sel, body }) => /\.st-main\.cc-main|\.cc-main\s*$/.test(sel.split(",").pop() ?? "")
      && /overflow(-y)?\s*:\s*visible/.test(body) && !sel.split(",").every((s) => s.includes(".st-studio")));
    expect(bad.map((r) => r.sel)).toEqual([]);
  });

  it("lets the Details panel's tab bar grow to two rows instead of shrinking over the fields", () => {
    const bar = all.filter(({ sel }) => sel === ".st-right .ui-tabs > .ui-tab-list");
    expect(bar.some((r) => /flex-wrap\s*:\s*wrap/.test(r.body))).toBe(true);
    expect(bar.some((r) => /flex-shrink\s*:\s*0/.test(r.body))).toBe(true);
  });

  it("gives tabs in the main area a least height, not a fixed one", () => {
    const tabRules = all.filter(({ sel }) => sel.includes(".cc-main [role=\"tab\"]"));
    expect(tabRules.length).toBeGreaterThan(0);
    for (const r of tabRules) expect(r.body).not.toMatch(/(^|;|\s)height\s*:/);
  });

  it("keeps the tab row of a detail page from shrinking to nothing (follow-up B3)", () => {
    const row = all.find(({ sel }) => sel === ".cc-agent-tabs");
    expect(row?.body).toMatch(/flex\s*:\s*none/);
  });

  it("Studio on its own carries the class that rule is scoped to", () => {
    expect(readFileSync(join(__dirname, "../studio/App.tsx"), "utf8")).toContain('"st-app cc-app st-studio"');
  });
});

describe("the top bar and page heading (fix list 27 Nov 2026, round 2, item 1)", () => {
  it("makes initials for the account badge from one or two words, in any script", async () => {
    const { initials } = await import("./TopBar");
    expect(initials("Administrator")).toBe("AD");
    expect(initials("Priya Nair")).toBe("PN");
    expect(initials("  asha   admin  kumar ")).toBe("AA");
    expect(initials("Ünal Öz")).toBe("ÜÖ");
    expect(initials("")).toBe("?");
  });
  it("lays out every standard page heading in three lines with one set of rules", () => {
    const css = readFileSync(join(__dirname, "console.css"), "utf8");
    const at = ":is(header, .st-head-row):has(> .st-page-intro)";
    for (const part of ["> h1 { order: 0", "> .cc-list-count { order: 1", "::after { content: \"\"; order: 9; flex-basis: 100%", "> .st-page-intro { display: contents",
      ".st-page-desc { order: 10", "> .ui-help { order: 11", ".st-help-links { order: 12"])
      expect(css).toContain(at + (part.startsWith("::") ? "" : " ") + part);
  });
});

describe("lists and pages fit the window (full product test 23 Dec 2026)", () => {
  const read = (p: string) => readFileSync(join(__dirname, p), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");
  const css = read("console.css"), mail = read("mailAccounts.css");

  it("keeps no empty column for a folder panel or a details panel that is not there (L1-01, L1-02)", () => {
    expect(css).toMatch(/\.cc-explorer-body:has\(> \.cc-files-pane:first-child\)[^{]*\{[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\)/);
    expect(mail).toMatch(/\.mail-split:not\(:has\(> \.mail-detail\)\)[^{]*\{[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\)/);
  });
  it("shows every tab when the tab strip breaks into rows (L1-03)", () => {
    expect(css).toMatch(/\.cc-app \.cc-group-tabs\.ov-tabs\s*\{[^}]*height:\s*auto/);
  });
  it("shortens a long folder name, never its count (L1-05)", () => {
    expect(css).toMatch(/\.cc-tree-text[^{]*\{[^}]*text-overflow:\s*ellipsis/);
    expect(css).toMatch(/\.cc-tree-n[^{]*\{[^}]*flex:\s*none/);
  });
  it("scrolls a wide table in its own box, not with the page (L1-06, L1-07)", () => {
    expect(css).toMatch(/\.ov-panel:has\(> \.ov-t\)\s*\{[^}]*overflow-x:\s*auto/);
    expect(css).toMatch(/\.cc-app \.cc-list-panel\s*\{[^}]*max-width:\s*100%/);
  });
  it("hides minor columns only on small screens, where they are", () => {
    expect(css).toMatch(/@media \(max-width: 1440px\)\s*\{\s*\.cc-list-table \.cc-wide-only\s*\{\s*display:\s*none/);
  });
  it("never folds a tab strip to nothing in a window whose content scrolls (L2-01)", () => {
    expect(css).toMatch(/(^|\})\s*\.ov-tabs\s*\{[^}]*min-height:\s*32px/);
  });
  it("breaks a permission's name beside its tick box (L3-04)", () => {
    expect(css).toMatch(/\.cc-mx-ln\s*\{[^}]*white-space:\s*normal/);
  });
  it("keeps the editor's status bar from styling the status pills of a list (L2-05)", () => {
    expect(read("../studio/studio.css")).not.toMatch(/(^|\})\s*\.st-status\s*\{/);
  });
});
