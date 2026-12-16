import type { Box, Evidence, TextBlock, TextView } from "../api";

/**
 * Evidence and the text view for the review screen (1 Dec 2026, boards "DDI · Evidence A" and "Files without pages A"),
 * from DocFlow's document model v2 (GET /api/docs/v2/documents/{id}?include=elements): each value's evidence (the ids
 * of the words or lines it was read from) becomes the line quoted with the value's words marked, and a file read as a
 * file (no page images) becomes numbered lines, headings and tables. Pure functions: an older DocFlow without API v2
 * simply gives none, and the screen looks as before.
 */
export interface V2Element { id: string; kind: string; page?: number | null; box?: number[] | null; text?: string; parent?: string | null;
  row?: number | null; col?: number | null; header?: boolean | null; blockType?: string | null }
export interface V2Field { path: string; name: string; evidence?: string[]; inferred?: boolean; grounded?: boolean | null;
  provenance?: { plugin?: string; model?: string | null } | null }
export interface V2Document { pages?: { number: number; textOnly?: boolean }[]; elements?: V2Element[]; fields?: V2Field[] }

const LINE = /^p(\d+)\.l(\d+)$/;
const TABLE = /^p\d+\.t(\d+)$/;
const toBox = (b: number[] | null | undefined): Box | null => b && b.length === 4 ? { x: b[0], y: b[1], w: Math.max(0, b[2] - b[0]), h: Math.max(0, b[3] - b[1]) } : null;

/** Every page is a file's text with no image: the review screen shows a text view. */
export const textOnly = (doc: V2Document | null | undefined) => !!doc?.pages?.length && doc.pages.every((p) => p.textOnly);

/** Line id -> its number as the reviewer sees it: per page for page images, one count through the file for a text view. */
function numbering(doc: V2Document): Map<string, number> {
  const lines = (doc.elements ?? []).filter((e) => e.kind === "line" && LINE.test(e.id))
    .map((e) => { const m = LINE.exec(e.id)!; return { id: e.id, page: Number(m[1]), i: Number(m[2]) }; })
    .sort((a, b) => a.page - b.page || a.i - b.i);
  const out = new Map<string, number>();
  if (textOnly(doc)) lines.forEach((l, n) => out.set(l.id, n + 1));
  else lines.forEach((l) => out.set(l.id, l.i + 1));
  return out;
}

/** Where the words sit in a text: the span from the first to the last word found in order, or null. */
export function markOf(text: string, words: string[]): [number, number] | null {
  let at = 0, start = -1, end = -1;
  for (const w of words) {
    const t = w.trim();
    if (!t) continue;
    const i = text.indexOf(t, at);
    if (i < 0) continue;
    if (start < 0) start = i;
    end = i + t.length; at = end;
  }
  return start < 0 ? null : [start, end];
}

/** Each scalar field's evidence by field name; fields without evidence are left out (null: none cited). */
export function evidenceOf(doc: V2Document | null | undefined, engineName: (plugin: string) => string = (p) => p): Record<string, Evidence | null> {
  if (!doc?.fields?.length) return {};
  const els = new Map((doc.elements ?? []).map((e) => [e.id, e]));
  const nos = numbering(doc);
  const text = textOnly(doc);
  const out: Record<string, Evidence | null> = {};
  for (const f of doc.fields) {
    if (f.path !== f.name || f.name in out) continue;   // table cells (name[row].column) are not quoted here
    const ev = (f.evidence ?? []).map((id) => els.get(id)).filter((e): e is V2Element => !!e && (e.kind === "word" || e.kind === "line"));
    if (!ev.length) { out[f.name] = null; continue; }
    // the line most of the value's words are on (or the line cited itself)
    const lineIdOf = (e: V2Element) => e.kind === "line" ? e.id : e.parent ?? "";
    const counts = new Map<string, number>();
    for (const e of ev) counts.set(lineIdOf(e), (counts.get(lineIdOf(e)) ?? 0) + 1);
    const lineId = [...counts.entries()].filter(([id]) => LINE.test(id)).sort((a, b) => b[1] - a[1])[0]?.[0];
    const line = lineId ? els.get(lineId) : undefined;
    if (!line) { out[f.name] = null; continue; }
    const words = ev.filter((e) => e.kind === "word" && e.parent === lineId);
    const e: Evidence = { lineId: line.id, line: nos.get(line.id) ?? Number(LINE.exec(line.id)![2]) + 1, page: text ? null : line.page ?? null, text: line.text ?? "",
      mark: words.length ? markOf(line.text ?? "", words.map((w) => w.text ?? "")) : null,
      boxes: text ? [] : (words.length ? words : [line]).map((w) => toBox(w.box)).filter((b): b is Box => !!b) };
    // in a table: the table's number, and the row and cell the words are in
    const t = line.parent ? TABLE.exec(line.parent) : null;
    if (t) {
      e.table = Number(t[1]) + 1;
      const cells = (doc.elements ?? []).filter((c) => c.kind === "cell" && c.parent === line.parent);
      const said = words.map((w) => (w.text ?? "").trim()).filter(Boolean);
      const cell = cells.find((c) => said.length > 0 && said.every((w) => (c.text ?? "").includes(w)));
      if (cell) { e.row = (cell.row ?? 0) + 1; e.cellId = cell.id; e.cellMark = markOf(cell.text ?? "", said); }
    }
    const engine = f.provenance?.model || (f.provenance?.plugin ? engineName(f.provenance.plugin) : "");
    if (engine) e.engine = engine;
    out[f.name] = e;
  }
  return out;
}

/** "page 1, line 24", "line 15", "table 1, row 6 (line 15)": where the evidence is, in words. */
export function whereText(e: Evidence): string {
  const at = e.table ? `table ${e.table}${e.row ? `, row ${e.row}` : ""} (line ${e.line})` : `line ${e.line}`;
  return e.page != null ? `page ${e.page}, ${at}` : at;
}

/** The kind of file, in words, from its name: Word document, Excel workbook, E-mail... */
export function fileKind(name: string): string {
  const ext = (/\.([a-z0-9]+)$/i.exec(name)?.[1] ?? "").toLowerCase();
  return ({ docx: "Word document", doc: "Word document", xlsx: "Excel workbook", xls: "Excel workbook", pptx: "PowerPoint presentation",
    html: "Web page", htm: "Web page", eml: "E-mail", msg: "Outlook e-mail", txt: "Text file", csv: "CSV file", json: "JSON file", md: "Markdown file" } as Record<string, string>)[ext]
    ?? "File read as text";
}

/** A file without page images as numbered lines, headings (title blocks) and tables (their cells by row). */
export function textViewOf(doc: V2Document | null | undefined, name: string): TextView | undefined {
  if (!doc || !textOnly(doc)) return undefined;
  const els = doc.elements ?? [];
  const byId = new Map(els.map((e) => [e.id, e]));
  const nos = numbering(doc);
  const lines = els.filter((e) => e.kind === "line" && nos.has(e.id)).sort((a, b) => nos.get(a.id)! - nos.get(b.id)!);
  const blocks: TextBlock[] = [];
  for (const l of lines) {
    const no = nos.get(l.id)!;
    const parent = l.parent ? byId.get(l.parent) : undefined;
    if (parent?.kind === "table") {
      const last = blocks[blocks.length - 1];
      if (last?.kind === "table" && last.id === parent.id) { last.to = no; continue; }
      const cells = els.filter((c) => c.kind === "cell" && c.parent === parent.id);
      const rows = [...new Set(cells.map((c) => c.row ?? 0))].sort((a, b) => a - b).map((r) => ({
        id: `${parent.id}.r${r}`,
        cells: cells.filter((c) => (c.row ?? 0) === r).sort((a, b) => (a.col ?? 0) - (b.col ?? 0)).map((c) => ({ id: c.id, text: c.text ?? "", ...(c.header ? { header: true } : {}) })),
      }));
      blocks.push({ kind: "table", id: parent.id, from: no, to: no, rows });
      continue;
    }
    blocks.push({ kind: "line", id: l.id, no, text: l.text ?? "", ...(parent?.blockType === "title" ? { heading: true } : {}) });
  }
  return { fileKind: fileKind(name), blocks };
}
