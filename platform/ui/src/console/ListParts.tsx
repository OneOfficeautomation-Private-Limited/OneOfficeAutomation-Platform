import { Icon, Menu, type MenuItem } from "../components";

/**
 * Small parts of the design plan's list pattern (step 3), shared by the list pages: the refresh icon button at the end
 * of the toolbar, and the ⋯ menu at the end of each row.
 */
export function RefreshButton({ onClick }: { onClick: () => void }) {
  return (
    <button type="button" className="cc-list-icon" aria-label="Refresh" title="Refresh" onClick={onClick}>
      <svg aria-hidden="true" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2"><path d="M21 12a9 9 0 1 1-3-6.7L21 8" /><path d="M21 3v5h-5" /></svg></button>
  );
}

/**
 * Closes a full-page view (an agent, a run, a user...): a labelled button, so it is found at once (item 22, 9 Nov 2026;
 * a bare × beside the ⋯ menu was easy to miss). Escape still closes the views that listen for it.
 */
export function CloseView({ onClick, to }: { onClick: () => void; to?: string }) {
  return (
    <button type="button" className="ui-btn ui-btn-secondary cc-close-view" title={to ? "Back to " + to : "Close"} onClick={onClick}>
      <Icon name="close" size={16} /><span>Close</span></button>
  );
}

export function RowMenu({ label, items }: { label: string; items: MenuItem[] }) {
  return (
    <Menu label={label} align="end" items={items}
      trigger={<button type="button" className="cc-list-icon is-row" aria-label={label} title="Actions">
        <svg aria-hidden="true" width="15" height="15" viewBox="0 0 24 24" fill="currentColor"><circle cx="5" cy="12" r="1.8" /><circle cx="12" cy="12" r="1.8" /><circle cx="19" cy="12" r="1.8" /></svg></button>} />
  );
}

/**
 * A row click opens the row, unless it landed on a tick box, a button or a link inside it, or outside the row: a row
 * menu's items sit in a portal, and React passes their clicks up to the row too.
 */
/** A time in a list, short so rows stay on one line at 1366 px (the same in the Private workspace's lists). */
export { listTime as when } from "../studio/columns";
/** An amount of money: at least 2 decimals, up to 6 for the small amounts single AI calls cost. */
export const money = (n: number) => n.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: n !== 0 && Math.abs(n) < 0.01 ? 6 : 4 });
/** Amounts per currency, as "EUR 0.58 + INR 12.00"; amounts in different currencies are never added together. */
export const costText = (cost: Record<string, number> | null | undefined, none = "—") =>
  Object.entries(cost ?? {}).map(([cur, n]) => (cur ? cur + " " : "") + money(n)).join(" + ") || none;
export const rowClick = (open: () => void) => (e: { target: EventTarget; currentTarget: EventTarget }) => {
  const t = e.target as HTMLElement;
  if ((e.currentTarget as Node).contains(t) && !t.closest("input, button, a, select")) open();
};

/** Run review X4: the items a bulk action could not change, as one sentence ("" when all changed). */
export function bulkProblems(results?: { name?: string; id: string; ok: boolean; error?: string }[]): string {
  const bad = (results ?? []).filter((r) => !r.ok);
  if (!bad.length) return "";
  const shown = bad.slice(0, 3).map((r) => (r.name ?? r.id) + (r.error ? " (" + r.error + ")" : "")).join("; ");
  return " " + bad.length + " could not change: " + shown + (bad.length > 3 ? "; and " + (bad.length - 3) + " more." : ".");
}
