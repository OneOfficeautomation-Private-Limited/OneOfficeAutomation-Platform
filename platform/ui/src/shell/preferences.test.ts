import { afterEach, describe, expect, it } from "vitest";
import { applyAppearance, applyRegion, loadPreferences, resetRegion, savePreferences, validLocale, validTimeZone, NO_PREFERENCES } from "./preferences";

describe("personal preferences (G4)", () => {
  afterEach(() => { resetRegion(); applyAppearance(NO_PREFERENCES); localStorage.clear(); });

  it("puts text size and density on the page, and takes them off for Standard", () => {
    applyAppearance({ text_size: "large", density: "compact" });
    expect(document.documentElement.getAttribute("data-text-size")).toBe("large");
    expect(document.documentElement.getAttribute("data-density")).toBe("compact");
    applyAppearance({ text_size: "", density: "" });
    expect(document.documentElement.hasAttribute("data-text-size")).toBe(false);
    expect(document.documentElement.hasAttribute("data-density")).toBe(false);
  });

  it("shows every date in the person's time zone and clock, unless the caller chose its own", () => {
    const d = new Date("2026-12-16T12:30:00Z");
    applyRegion({ locale: "en-GB", time_zone: "Asia/Kolkata", hour_cycle: "h23" });
    expect(d.toLocaleTimeString()).toContain("18:00");
    expect(d.toLocaleString()).toContain("16/12/2026");
    expect(d.toLocaleTimeString(undefined, { timeZone: "UTC", hour: "2-digit", minute: "2-digit" })).toContain("12:30");
    expect(d.toLocaleDateString("en-US", { timeZone: "UTC" })).toBe("12/16/2026");
    resetRegion();
    expect(d.toLocaleString("en-GB", { timeZone: "UTC" })).toContain("12:30");
  });

  it("ignores a language or time zone the browser does not know", () => {
    expect(validLocale("pt-BR")).toBe(true);
    expect(validLocale("<b>")).toBe(false);
    expect(validTimeZone("Europe/Berlin")).toBe(true);
    expect(validTimeZone("Mars/Base")).toBe(false);
    applyRegion({ locale: "<b>", time_zone: "Mars/Base", hour_cycle: "h99" });
    expect(() => new Date().toLocaleString()).not.toThrow();
  });

  it("keeps them on the server, or in this browser without the preferences module", async () => {
    let stored: Record<string, string> = {};
    const server = { request: async <T,>(m: string, _p: string, body?: unknown) => { if (m === "PUT") stored = { ...stored, ...(body as Record<string, string>) }; return { preferences: stored } as T; } };
    expect((await loadPreferences(server, "u1")).onServer).toBe(true);
    await savePreferences(server, "u1", { ...NO_PREFERENCES, density: "roomy" }, true);
    expect(stored.density).toBe("roomy");
    const none = { request: async <T,>(): Promise<T> => { throw new Error("404"); } };
    const r = await loadPreferences(none, "u1");
    expect(r.onServer).toBe(false);
    await savePreferences(none, "u1", { ...NO_PREFERENCES, text_size: "larger" }, false);
    expect((await loadPreferences(none, "u1")).prefs.text_size).toBe("larger");
    expect((await loadPreferences(none, "someone-else")).prefs.text_size).toBe("");
  });
});
