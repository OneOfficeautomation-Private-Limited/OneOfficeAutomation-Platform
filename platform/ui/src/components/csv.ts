/**
 * Run review X3 (21 Dec 2026): the one CSV writer for every export in the console. A cell is quoted when it holds a
 * comma, quote or line break, and a cell a spreadsheet would read as a formula (starting with = + - @, a tab or a
 * carriage return, other than a plain number) is kept as text with a leading apostrophe, so an exported agent name or
 * error cannot run a formula when the file is opened.
 */
export function csvCell(v: unknown): string {
  let s = v == null ? "" : String(v);
  if (s !== "" && "=+-@\t\r".includes(s[0]) && !/^-?\d+(\.\d+)?$/.test(s)) s = "'" + s;
  return /[",\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
}

/** Rows of cells as CSV text, one line each. */
export function toCsv(rows: readonly (readonly unknown[])[]): string {
  return rows.map((r) => r.map(csvCell).join(",")).join("\n");
}
