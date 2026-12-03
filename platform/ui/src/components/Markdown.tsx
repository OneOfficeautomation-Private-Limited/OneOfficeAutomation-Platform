import type { ReactNode } from "react";

/**
 * Simple Markdown as React elements (Phase 1.9, a folder's README.md): headings, paragraphs, bullet and numbered lists,
 * quotes, code blocks, rules, and inside a line **bold**, *italic*, `code` and [links](https://…). No HTML is passed
 * through and nothing is set as HTML, so a README cannot run script. Links open in a new tab, and only http, https and
 * mailto addresses become links; anything else stays text. Tables and images show as their text.
 */
export function Markdown({ text, className }: { text: string; className?: string }) {
  return <div className={"ui-md" + (className ? " " + className : "")}>{blocks(text)}</div>;
}

const SAFE_LINK = /^(https?:\/\/|mailto:)/i;

/** One line's inline marks, in order of appearance. */
export function inline(line: string, key = "i"): ReactNode[] {
  const out: ReactNode[] = [];
  const re = /`([^`]+)`|\*\*([^*]+)\*\*|__([^_]+)__|\*([^*\s][^*]*)\*|_([^_\s][^_]*)_|\[([^\]]+)\]\(([^)\s]+)\)/g;
  let at = 0, m: RegExpExecArray | null, n = 0;
  while ((m = re.exec(line))) {
    if (m.index > at) out.push(line.slice(at, m.index));
    const k = key + "-" + n++;
    if (m[1] !== undefined) out.push(<code key={k}>{m[1]}</code>);
    else if (m[2] !== undefined || m[3] !== undefined) out.push(<strong key={k}>{inline(m[2] ?? m[3], k)}</strong>);
    else if (m[4] !== undefined || m[5] !== undefined) out.push(<em key={k}>{inline(m[4] ?? m[5], k)}</em>);
    else if (SAFE_LINK.test(m[7])) out.push(<a key={k} href={m[7]} target="_blank" rel="noopener noreferrer">{inline(m[6], k)}</a>);
    else out.push(m[6]);
    at = re.lastIndex;
  }
  if (at < line.length) out.push(line.slice(at));
  return out;
}

function blocks(text: string): ReactNode[] {
  const lines = text.replace(/\r\n?/g, "\n").split("\n");
  const out: ReactNode[] = [];
  let i = 0;
  const key = () => "b" + out.length;
  while (i < lines.length) {
    const line = lines[i];
    if (!line.trim()) { i++; continue; }
    const fence = /^\s*(```|~~~)/.exec(line);
    if (fence) {
      const body: string[] = [];
      i++;
      while (i < lines.length && !lines[i].trim().startsWith(fence[1])) body.push(lines[i++]);
      i++;
      out.push(<pre key={key()}><code>{body.join("\n")}</code></pre>);
      continue;
    }
    const h = /^(#{1,6})\s+(.*?)\s*#*\s*$/.exec(line);
    if (h) {
      // a README's own headings sit under the panel's title, so # is shown as a level-3 heading and so on
      const level = Math.min(6, h[1].length + 2);
      const Tag = ("h" + level) as "h3";
      out.push(<Tag key={key()}>{inline(h[2], key())}</Tag>);
      i++; continue;
    }
    if (/^\s*([-*_])(\s*\1){2,}\s*$/.test(line)) { out.push(<hr key={key()} />); i++; continue; }
    if (/^\s*>/.test(line)) {
      const body: string[] = [];
      while (i < lines.length && /^\s*>/.test(lines[i])) body.push(lines[i++].replace(/^\s*>\s?/, ""));
      out.push(<blockquote key={key()}>{blocks(body.join("\n"))}</blockquote>);
      continue;
    }
    const bullet = /^\s*[-*+]\s+/, numbered = /^\s*\d+[.)]\s+/;
    if (bullet.test(line) || numbered.test(line)) {
      const ordered = numbered.test(line), mark = ordered ? numbered : bullet;
      const items: string[] = [];
      while (i < lines.length && mark.test(lines[i])) {
        let item = lines[i++].replace(mark, "");
        // a following indented line carries on the same item
        while (i < lines.length && /^\s{2,}\S/.test(lines[i]) && !bullet.test(lines[i]) && !numbered.test(lines[i])) item += " " + lines[i++].trim();
        items.push(item);
      }
      const k = key();
      const lis = items.map((t, j) => <li key={j}>{inline(t, k + "-" + j)}</li>);
      out.push(ordered ? <ol key={k}>{lis}</ol> : <ul key={k}>{lis}</ul>);
      continue;
    }
    const para: string[] = [];
    while (i < lines.length && lines[i].trim() && !/^(#{1,6})\s|^\s*(```|~~~|>)|^\s*[-*+]\s+|^\s*\d+[.)]\s+/.test(lines[i])) para.push(lines[i++].trim());
    if (!para.length) { para.push(lines[i++].trim()); }
    const k = key();
    out.push(<p key={k}>{inline(para.join(" "), k)}</p>);
  }
  return out;
}
