import { useEffect, useLayoutEffect, useRef, type ReactNode, type RefObject } from "react";
import { createPortal } from "react-dom";
import "./filters.css";
import { rootZoom } from "./placePopup";

/**
 * The panel under a filter button (the date filter and the multi-choice filter, item 2): drawn over the page, kept
 * inside the window (at 375 px it takes the window's width), closed by Esc or a click outside, and the focus goes back
 * to the button when it closes.
 */
export function FilterPopover({ anchor, label, onClose, children, className }: { anchor: RefObject<HTMLElement | null>; label: string; onClose: () => void;
  children: ReactNode; className?: string }) {
  const box = useRef<HTMLDivElement>(null);
  const close = useRef(onClose);
  close.current = onClose;
  useLayoutEffect(() => {
    const place = () => {
      const a = anchor.current?.getBoundingClientRect(), b = box.current;
      if (!a || !b) return;
      const z = rootZoom();   // G4 text size: screen places are zoomed, CSS places are divided by it
      const w = Math.min(b.offsetWidth * z, window.innerWidth - 16);
      b.style.left = Math.max(8, Math.min(a.left, window.innerWidth - w - 8)) / z + "px";
      const below = a.bottom + 4, h = b.offsetHeight * z;
      // under its button, else above it, else as low as still fits the window (L3-03)
      const room = window.innerHeight - 8;
      b.style.top = (below + h <= room ? below : a.top - h - 4 > 8 ? a.top - h - 4 : Math.max(8, room - h)) / z + "px";
    };
    place();
    addEventListener("resize", place);
    addEventListener("scroll", place, true);
    return () => { removeEventListener("resize", place); removeEventListener("scroll", place, true); };
  }, [anchor]);
  useEffect(() => {
    const outside = (e: MouseEvent) => {
      const t = e.target as Node;
      if (box.current?.contains(t) || anchor.current?.contains(t)) return;
      close.current();
    };
    document.addEventListener("mousedown", outside);
    return () => document.removeEventListener("mousedown", outside);
  }, [anchor]);
  // the keyboard goes into the window that opened (full test 23 Dec 2026, L2-01), so Esc closes it and Tab goes through it
  useEffect(() => { const b = box.current; if (b && !b.contains(document.activeElement)) b.focus({ preventScroll: true }); }, []);
  useEffect(() => () => { anchor.current?.focus(); }, [anchor]);   // eslint-disable-line react-hooks/exhaustive-deps
  return createPortal(
    <div ref={box} className={"ui-fpop" + (className ? " " + className : "")} role="dialog" aria-label={label} tabIndex={-1}
      onKeyDown={(e) => { if (e.key === "Escape") { e.stopPropagation(); e.preventDefault(); close.current(); } }}>
      {children}
    </div>, document.body);
}
