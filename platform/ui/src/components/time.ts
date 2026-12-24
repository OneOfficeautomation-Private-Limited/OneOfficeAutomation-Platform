/**
 * One way to write a time in a list (full product test 23 Dec 2026, L1-12): "Dec 22, 9:07 AM", with the year only when it
 * is not this one, in the person's language and clock (My account > Language and region). A time that is not one gives "".
 */
export function listTime(t?: string | number | Date | null): string {
  if (t == null || t === "") return "";
  const d = new Date(t);
  if (isNaN(d.getTime())) return "";
  return d.toLocaleString(undefined, { ...(d.getFullYear() !== new Date().getFullYear() ? { year: "numeric" as const } : {}), month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
}

/** A list that watches today: only the hour today, else as listTime. */
export function recentTime(t?: string | number | Date | null): string {
  if (t == null || t === "") return "";
  const d = new Date(t);
  if (isNaN(d.getTime())) return "";
  return d.toDateString() === new Date().toDateString() ? d.toLocaleTimeString(undefined, { hour: "numeric", minute: "2-digit" }) : listTime(d);
}

/** A day in a list: "Dec 22", with the year only when it is not this one. */
export function listDay(t?: string | number | Date | null): string {
  if (t == null || t === "") return "";
  const d = new Date(t);
  if (isNaN(d.getTime())) return "";
  return d.toLocaleDateString(undefined, { month: "short", day: "numeric", ...(d.getFullYear() !== new Date().getFullYear() ? { year: "numeric" as const } : {}) });
}
