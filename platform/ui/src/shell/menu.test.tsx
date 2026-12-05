import { act, cleanup, fireEvent, render, renderHook, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { Menu } from "../components";
import { CommandMenu } from "./CommandMenu";
import { setHelpConfig } from "./helpCatalogue";
import { MENU_SECTIONS, pageBadge, releaseOf, strongestBadge, type MenuPage, type MenuSection } from "./menu";
import { usePageBadges } from "./pageBadges";

/** Phase 3.10 (P10): New and Preview badges on menu pages. */
describe("page badges", () => {
  beforeEach(() => { localStorage.clear(); });
  afterEach(() => { cleanup(); setHelpConfig({}); });

  const fresh: MenuPage = { id: "trends", label: "Trends", badge: "new", since: "0.3.0" };
  const trial: MenuPage = { id: "lab", label: "Lab", badge: "preview" };

  it("no page has a badge in this phase", () => {
    expect(MENU_SECTIONS.flatMap((s) => s.pages).filter((p) => p.badge)).toEqual([]);
  });

  it("shows New only during the release that added the page and until the person opens it; Preview until it is removed", () => {
    expect(releaseOf("0.3.2")).toBe("0.3");
    expect(releaseOf("v0.3.0-preview")).toBe("0.3");
    expect(pageBadge(fresh, { version: "0.3.1", opened: [] })).toBe("new");
    expect(pageBadge(fresh, { version: "0.3.1", opened: ["trends"] })).toBeNull();   // opened
    expect(pageBadge(fresh, { version: "0.4.0", opened: [] })).toBeNull();          // the next release
    expect(pageBadge(fresh, { version: undefined, opened: [] })).toBeNull();        // version not known yet
    expect(pageBadge({ ...fresh, since: undefined }, { version: "0.3.0", opened: [] })).toBeNull();
    expect(pageBadge(trial, { version: "9.9.9", opened: ["lab"] })).toBe("preview");
    expect(pageBadge({ id: "x", label: "X" }, { version: "0.3.0", opened: [] })).toBeNull();
    expect(strongestBadge([null, "preview", "new"])).toBe("new");
    expect(strongestBadge(["preview", undefined])).toBe("preview");
    expect(strongestBadge([null])).toBeNull();
  });

  it("remembers the pages each person opened, in this browser", () => {
    setHelpConfig({ version: "0.3.0" });
    const pages = [fresh, trial];
    const { result, rerender } = renderHook(({ person, page }) => usePageBadges(person, page, pages), { initialProps: { person: "u1", page: "home" } });
    expect(result.current(fresh)).toBe("new");
    rerender({ person: "u1", page: "trends" });
    expect(result.current(fresh)).toBeNull();
    expect(JSON.parse(localStorage.getItem("ooa.console.u1.pages.opened")!)).toEqual(["trends"]);
    rerender({ person: "u2", page: "home" });   // someone else on the same browser
    expect(result.current(fresh)).toBe("new");
    expect(result.current(trial)).toBe("preview");
  });

  it("draws a labelled pill in the left menu and in menus", async () => {
    const sections: MenuSection[] = [{ id: "run", label: "Run", color: "#0f766e", icon: "play", pages: [fresh, trial, { id: "plain", label: "Plain" }] }];
    render(<CommandMenu sections={sections} current={null} local={new Set(["trends", "lab", "plain"])} onLocal={() => {}} hrefFor={() => undefined}
      badgeOf={(p) => pageBadge(p, { version: "0.3.0", opened: [] })} />);
    const nav = screen.getByRole("navigation", { name: "One CommandCenter" });
    expect(within(nav).getByRole("button", { name: /^Trends\s*New$/ })).toBeTruthy();
    expect(within(nav).getByRole("button", { name: /^Lab\s*Preview$/ })).toBeTruthy();
    expect(within(nav).getByRole("button", { name: "Plain" })).toBeTruthy();
    cleanup();
    // without badgeOf (Studio): Preview only
    render(<CommandMenu sections={sections} current={null} local={new Set(["trends", "lab", "plain"])} onLocal={() => {}} hrefFor={() => undefined} />);
    expect(screen.getByRole("button", { name: "Trends" })).toBeTruthy();
    expect(screen.getByRole("button", { name: /^Lab\s*Preview$/ })).toBeTruthy();
    cleanup();
    render(<Menu label="More" items={[{ key: "a", label: "Trends", badge: "new" }, { key: "b", label: "Lab", badge: "preview", description: "Still being finished" }]}
      trigger={<button type="button">More</button>} />);
    await act(async () => { fireEvent.keyDown(screen.getByRole("button", { name: "More" }), { key: "Enter" }); });
    const menu = await screen.findByRole("menu");
    expect(within(menu).getByRole("menuitem", { name: "Trends, New" }).querySelector(".ui-badge.is-new")?.textContent).toBe("New");
    expect(within(menu).getByRole("menuitem", { name: "Lab, Preview, Still being finished" })).toBeTruthy();
  });
});
