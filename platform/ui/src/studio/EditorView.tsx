import { useEffect, useRef, type RefObject } from "react";
import { inTextField, is, keyOf, usePersistent, type MenuItem } from "../components";
import type { Breakpoint } from "../api/client";
import { describeBreakpoint, lookOf, type BreakpointLook } from "./breakpoints";
import { isBlock } from "./flowEdit";
import type { StepRow } from "./toolkits";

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

/** Phase 2.4: the zoom of the List and Flow views, 80 to 150 % in 10 % steps. */
export const ZOOMS = [0.8, 0.9, 1, 1.1, 1.2, 1.3, 1.4, 1.5];
const nearest = (z: number) => ZOOMS.reduce((a, b) => Math.abs(b - z) < Math.abs(a - z) ? b : a, 1);

/**
 * The zoom, remembered per person, with its keys (Ctrl+=, Ctrl+- and Ctrl+0) while the focus is in the editor (or on
 * nothing): there they zoom the steps, not the browser's page.
 */
export function useZoom(wrap: RefObject<HTMLElement | null>): [number, (z: number) => void] {
  const [stored, setStored] = usePersistent<number>("editor.zoom", 1);
  const zoom = typeof stored === "number" && Number.isFinite(stored) ? nearest(stored) : 1;
  const now = useRef(zoom);
  now.current = zoom;
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const by = is(e, "view.zoomIn") ? 1 : is(e, "view.zoomOut") ? -1 : is(e, "view.zoomReset") ? 0 : null;
      if (by === null) return;
      const t = e.target as Node | null;
      if (!(t === document.body || t === document.documentElement || t === window as unknown || (t && wrap.current?.contains(t)))) return;
      e.preventDefault();
      const i = ZOOMS.indexOf(now.current);
      setStored(by === 0 ? 1 : ZOOMS[Math.max(0, Math.min(ZOOMS.length - 1, i + by))]);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);   // eslint-disable-line react-hooks/exhaustive-deps
  return [zoom, (z: number) => setStored(nearest(z))];
}

/** The largest zoom step at which something naturally `natural` px wide fits in `available` px (80 % at the least). */
export function fitZoom(available: number, natural: number): number {
  if (!(available > 0) || !(natural > 0)) return 1;
  const fit = available / natural;
  return [...ZOOMS].reverse().find((z) => z <= fit) ?? ZOOMS[0];
}

/** Fit for the Flow view: the zoom at which the diagram's widest part fits the steps area's width. */
export function fitFlow(area: HTMLElement | null, zoom: number): number {
  const flow = area?.querySelector<HTMLElement>(".st-flow");
  if (!area || !flow) return zoom;
  const widest = Math.max(0, ...[...flow.children].map((c) => c.getBoundingClientRect().width)) / zoom + 24;
  return fitZoom(area.clientWidth - 12, widest);
}

/** The zoom box in the steps toolbar: a choice of 80 to 150 %, and Fit in the Flow view. */
export function ZoomBox({ zoom, onZoom, onFit }: { zoom: number; onZoom: (z: number) => void; onFit?: () => void }) {
  return (
    <span className="st-zoom" role="group" aria-label="Zoom">
      <select className="ui-input st-zoom-box" aria-label="Zoom the steps" title={"Zoom the steps (" + keyOf("view.zoomIn") + ", " + keyOf("view.zoomOut") + ", " + keyOf("view.zoomReset") + ")"}
        value={String(zoom)} onChange={(e) => onZoom(Number(e.target.value))}>
        {ZOOMS.map((z) => <option key={z} value={String(z)}>{Math.round(z * 100)}%</option>)}
      </select>
      {onFit && <button type="button" className="st-tool st-tool-word" title="Zoom so the diagram fits the width" onClick={onFit}>Fit</button>}
    </span>
  );
}

type Mark = { id: string; kind: "block" | "problem" | "breakpoint" | "current"; look?: BreakpointLook; from: number; to: number; label: string };

/**
 * The overview strip along the right edge of the List view: grey for blocks, red for problems, dark red for breakpoints
 * and blue for the step a run is at, placed by line. A breakpoint looks like its mark on the line: hollow when switched
 * off, with a white dot for a condition or hit count, a diamond for a logpoint. Each mark is a button that scrolls to its
 * line; the strip's summary and the marks' names are the text alternative.
 */
export function OverviewStrip({ rows, problems, breakpoints, current, onGo }:
  { rows: StepRow[]; problems: ReadonlySet<string | undefined>; breakpoints: Breakpoint[]; current: string | null; onGo: (id: string) => void }) {
  if (!rows.length) return null;
  const marks: Mark[] = [];
  const total = rows.length;
  const name = (r: Extract<StepRow, { kind: "step" }>) => "line " + r.n;
  rows.forEach((r, i) => {
    if (r.kind !== "step") return;
    if (isBlock(r.step.action)) {
      const end = rows.findIndex((x, k) => k > i && x.kind === "end" && x.stepId === r.step.id);
      marks.push({ id: r.step.id, kind: "block", from: i, to: end > i ? end : i, label: "Block on " + name(r) });
    }
    if (problems.has(r.step.id)) marks.push({ id: r.step.id, kind: "problem", from: i, to: i, label: "Problem on " + name(r) });
    const bp = breakpoints.find((b) => b.step === r.step.id);
    if (bp) {
      const look = lookOf(bp), more = describeBreakpoint(bp).split(", ").slice(1).join(", ");
      marks.push({ id: r.step.id, kind: "breakpoint", look, from: i, to: i, label: (look === "log" ? "Logpoint" : "Breakpoint") + " on " + name(r) + (more ? ", " + more : "") });
    }
    if (current === r.step.id) marks.push({ id: r.step.id, kind: "current", from: i, to: i, label: "The run is at " + name(r) });
  });
  const count = (k: Mark["kind"]) => marks.filter((m) => m.kind === k).length;
  const plural = (n: number, w: string) => n ? n + " " + w + (n === 1 ? "" : "s") : "";
  const off = marks.filter((m) => m.look === "off").length;
  const words = [plural(count("problem"), "problem"), plural(count("breakpoint"), "breakpoint") + (off ? " (" + off + " switched off)" : "")].filter((w) => w.trim());
  return (
    <nav className="st-overview" aria-label="Overview of the steps">
      <p className="ui-sr">{(words.length ? words.join(", ") : "No problems or breakpoints") + (current ? "; the run is at a step" : "") + ". Each mark goes to its line."}</p>
      {marks.map((m) => <button key={m.kind + m.id} type="button" className={"st-overview-mark is-" + m.kind + (m.look ? " is-bp-" + m.look : "")} aria-label={m.label} title={m.label}
        style={{ top: (m.from / total * 100) + "%", height: "max(" + (m.look ? 6 : 4) + "px, " + ((m.to - m.from + 1) / total * 100) + "%)" }} onClick={() => onGo(m.id)} />)}
    </nav>
  );
}

/** Phase 2.4c: the step a run is at is scrolled into view (the List's row or the Flow view's box) while debugging. */
export function useScrollToStep(area: RefObject<HTMLElement | null>, id: string | null, again: unknown) {
  useEffect(() => {
    if (!id) return;
    const el = area.current?.querySelector<HTMLElement>(`[data-key="${CSS.escape(id)}"], [data-step-id="${CSS.escape(id)}"]`);
    el?.scrollIntoView?.({ block: "nearest" });
  }, [id, again]);   // eslint-disable-line react-hooks/exhaustive-deps
}
