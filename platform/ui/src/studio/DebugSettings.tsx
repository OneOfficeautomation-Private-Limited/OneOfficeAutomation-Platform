import { Menu, usePersistent, type MenuItem } from "../components";
import type { RunOptions } from "../api/client";

/*
 * Phase 2.7: Debug settings, on the ▾ joined to the Debug button. Kept per person (in this browser) and sent with each
 * debug run only; ordinary runs and runners never get them.
 */
export type DebugSettings = {
  /** Wait before each step, in milliseconds (0: off). */
  slowStepMs: number;
  /** Outline each screen element before a step acts on it (web pages and desktop applications). */
  highlight: boolean;
  /** Stop when a step fails, before Catch or "continue on error" deals with it. */
  breakOnFailure: boolean;
};

export const DEFAULT_DEBUG_SETTINGS: DebugSettings = { slowStepMs: 0, highlight: false, breakOnFailure: false };
export const SLOW_STEPS: [number, string][] = [[0, "Off"], [500, "0.5 s"], [1000, "1 s"], [2000, "2 s"]];

/** The settings as remembered, with anything missing or unknown taken from the defaults. */
export function useDebugSettings(): [DebugSettings, (s: DebugSettings) => void] {
  const [saved, setSaved] = usePersistent<Partial<DebugSettings>>("debug.settings", DEFAULT_DEBUG_SETTINGS);
  const s = { ...DEFAULT_DEBUG_SETTINGS, ...(saved && typeof saved === "object" ? saved : {}) };
  if (!SLOW_STEPS.some(([ms]) => ms === s.slowStepMs)) s.slowStepMs = 0;
  return [s, setSaved];
}

/** What a debug run is sent for these settings (nothing for the ones that are off). */
export function debugRunOptions(s: DebugSettings): Pick<RunOptions, "step_delay_ms" | "highlight_targets" | "break_on_failure"> {
  return { ...(s.slowStepMs > 0 ? { step_delay_ms: s.slowStepMs } : {}), ...(s.highlight ? { highlight_targets: true } : {}),
    ...(s.breakOnFailure ? { break_on_failure: true } : {}) };
}

/** A short summary for the ▾ button's name and tooltip. */
export function describeDebugSettings(s: DebugSettings): string {
  const on = [s.slowStepMs ? "slow step " + SLOW_STEPS.find(([ms]) => ms === s.slowStepMs)?.[1] : "", s.highlight ? "highlight UI targets" : "",
    s.breakOnFailure ? "break when a step fails" : ""].filter(Boolean);
  return on.length ? on.join(", ") : "none on";
}

const tick = (on: boolean, label: string) => (on ? "✓ " : "") + label;

/** The ▾ joined to the Debug button, with the three settings. */
export function DebugSettingsMenu({ settings, onChange }: { settings: DebugSettings; onChange: (s: DebugSettings) => void }) {
  const items: MenuItem[] = [
    { key: "slow", label: "Slow step: " + SLOW_STEPS.find(([ms]) => ms === settings.slowStepMs)?.[1],
      description: "Wait before each step, so you can follow the run",
      items: SLOW_STEPS.map(([ms, label]) => ({ key: "slow-" + ms, label: tick(settings.slowStepMs === ms, label), onSelect: () => onChange({ ...settings, slowStepMs: ms }) })) },
    { key: "highlight", label: tick(settings.highlight, "Highlight UI targets"), description: "Outline each element on screen before a step acts on it",
      onSelect: () => onChange({ ...settings, highlight: !settings.highlight }) },
    { key: "break", label: tick(settings.breakOnFailure, "Break when a step fails"), description: "Stop at a failed step, before Catch or continue on error deals with it",
      onSelect: () => onChange({ ...settings, breakOnFailure: !settings.breakOnFailure }) },
  ];
  const summary = describeDebugSettings(settings);
  return <Menu label="Debug settings" title="Debug settings" align="end" items={items}
    trigger={<button type="button" className="st-run-more st-debug-more" aria-label={"Debug settings: " + summary}
      title={"Debug settings (" + summary + "): slow step, highlight UI targets, break when a step fails"}>▾</button>} />;
}
