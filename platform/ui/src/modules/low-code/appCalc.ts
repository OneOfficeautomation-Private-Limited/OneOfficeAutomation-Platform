/**
 * A calculated field's formula in the browser (A8), with the same rules as the server's Calc.java: numbers, {field}
 * references, + - * / and brackets. Nothing else is understood, so a formula never runs code. The value is shown
 * while the person types; the server works it out again when a button is pressed.
 */
class Empty extends Error {}

/** The formula's value, or null when a field it uses is empty or not a number, it divides by zero, or it cannot be read. */
export function calc(formula: string, fields: Record<string, unknown>): number | null {
  const s = formula ?? "";
  let i = 0;
  const space = () => { while (i < s.length && /\s/.test(s[i])) i++; };
  const atom = (): number => {
    space();
    if (i >= s.length) throw new Error("ends too soon");
    if (s[i] === "(") { i++; const v = sum(); space(); if (s[i] !== ")") throw new Error("misses )"); i++; return v; }
    if (s[i] === "{") {
      const end = s.indexOf("}", i);
      if (end < 0) throw new Error("misses }");
      const raw = fields[s.slice(i + 1, end)];
      i = end + 1;
      const t = raw == null ? "" : String(raw).trim();
      if (!t || !/^-?\d+(\.\d+)?$|^-?\.\d+$/.test(t)) throw new Empty();
      return Number(t);
    }
    const start = i;
    while (i < s.length && /[0-9.]/.test(s[i])) i++;
    if (start === i) throw new Error("not understood");
    const n = Number(s.slice(start, i));
    if (Number.isNaN(n)) throw new Error("bad number");
    return n;
  };
  const unary = (): number => { space(); if (s[i] === "-") { i++; return -unary(); } return atom(); };
  const product = (): number => {
    let v = unary();
    for (;;) {
      space();
      if (s[i] === "*" || s[i] === "/") { const op = s[i++]; const r = unary(); if (op === "*") v *= r; else { if (r === 0) throw new Empty(); v /= r; } }
      else return v;
    }
  };
  const sum = (): number => {
    let v = product();
    for (;;) { space(); if (s[i] === "+" || s[i] === "-") { const op = s[i++]; const r = product(); v = op === "+" ? v + r : v - r; } else return v; }
  };
  try { const v = sum(); space(); return i === s.length ? v : null; } catch { return null; }
}

/** The value as the server will keep it: rounded to the field's decimals, else without trailing zeros. */
export function calcText(formula: string, fields: Record<string, unknown>, decimals?: number) {
  const v = calc(formula, fields);
  if (v === null) return "";
  return typeof decimals === "number" ? v.toFixed(decimals) : String(Number(v.toPrecision(15)));
}
