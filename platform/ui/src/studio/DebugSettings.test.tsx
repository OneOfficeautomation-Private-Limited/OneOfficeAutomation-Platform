import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { DEFAULT_DEBUG_SETTINGS, DebugSettingsMenu, debugRunOptions, describeDebugSettings, type DebugSettings } from "./DebugSettings";

afterEach(() => { cleanup(); localStorage.clear(); });

describe("Debug settings (Phase 2.7)", () => {
  it("sends only the settings that are on", () => {
    expect(debugRunOptions(DEFAULT_DEBUG_SETTINGS)).toEqual({});
    expect(debugRunOptions({ slowStepMs: 1000, highlight: true, breakOnFailure: true })).toEqual({ step_delay_ms: 1000, highlight_targets: true, break_on_failure: true });
    expect(describeDebugSettings(DEFAULT_DEBUG_SETTINGS)).toBe("none on");
    expect(describeDebugSettings({ slowStepMs: 500, highlight: false, breakOnFailure: true })).toBe("slow step 0.5 s, break when a step fails");
  });

  it("switches highlight and break on failure from the menu, with a tick on the ones that are on", async () => {
    let next: DebugSettings = DEFAULT_DEBUG_SETTINGS;
    const { rerender } = render(<DebugSettingsMenu settings={DEFAULT_DEBUG_SETTINGS} onChange={(s) => { next = s; }} />);
    const open = () => fireEvent.keyDown(screen.getByRole("button", { name: /^Debug settings:/ }), { key: "Enter" });
    open();
    expect(await screen.findByRole("menuitem", { name: /^Slow step: Off/ })).toBeTruthy();
    fireEvent.click(screen.getByRole("menuitem", { name: /^Break when a step fails/ }));
    expect(next).toEqual({ ...DEFAULT_DEBUG_SETTINGS, breakOnFailure: true });
    rerender(<DebugSettingsMenu settings={next} onChange={(s) => { next = s; }} />);
    expect(screen.getByRole("button", { name: "Debug settings: break when a step fails" })).toBeTruthy();
    open();
    expect(await screen.findByRole("menuitem", { name: /^✓ Break when a step fails/ })).toBeTruthy();
    fireEvent.click(screen.getByRole("menuitem", { name: /^Highlight UI targets/ }));
    expect(next).toEqual({ ...DEFAULT_DEBUG_SETTINGS, breakOnFailure: true, highlight: true });
  });
});
