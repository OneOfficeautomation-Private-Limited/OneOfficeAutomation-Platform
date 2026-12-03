import { useEffect, useRef } from "react";
import { inTextField, is, keyOf, usePersistent, type MenuItem } from "../components";

/**
 * How the agent editor shows its steps (Phase 2, group A), kept apart from Editor.tsx so the editor only wires them in.
 * Each is a per-person preference remembered in this browser (decision P1).
 */

/** Phase 2.1: Comfortable (36 px rows) or Compact (28 px rows, smaller indent and step tools) step list and Flow view. */
export type Density = "comfortable" | "compact";

/** The step density, switched by its key (Ctrl+Alt+D) from anywhere in the editor except a text field. */
export function useDensity(): [Density, (d: Density) => void] {
  const [density, setDensity] = usePersistent<Density>("editor.density", "comfortable");
  const now = useRef(density);
  now.current = density;
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (!is(e, "view.density") || inTextField(e)) return;
      e.preventDefault();
      setDensity(now.current === "compact" ? "comfortable" : "compact");
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);   // eslint-disable-line react-hooks/exhaustive-deps
  return [density === "compact" ? "compact" : "comfortable", setDensity];
}

/** The density choice for the steps toolbar's More menu (and so for the command palette, which offers that menu). */
export function densityMenu(density: Density, set: (d: Density) => void): MenuItem {
  const item = (d: Density, label: string, about: string): MenuItem => ({ key: d, label, shortcut: keyOf("view.density"),
    description: (density === d ? "In use. " : "") + about, onSelect: () => set(d) });
  return { key: "density", label: "Step list", description: "Comfortable or compact rows", separatorBefore: true, items: [
    item("comfortable", "Comfortable", "Taller rows, easier to read"),
    item("compact", "Compact", "Smaller rows: more steps on the screen")] };
}
