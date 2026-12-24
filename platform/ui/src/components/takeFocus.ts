/**
 * Puts the keyboard into a details panel that opened in place of, or beside, its list (full test 23 Dec 2026, L2-03): the
 * button or row pressed is often gone by then, and the keyboard started again at the top of the page. A field that asked
 * for the focus keeps it. Use as the panel's ref, with tabIndex -1.
 */
export const takeFocus = (panel: HTMLElement | null): void => {
  if (panel && !panel.contains(document.activeElement)) panel.focus({ preventScroll: true });
};
