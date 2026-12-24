/**
 * Reads a text file a person chose. Browsers read every file as UTF-8, but spreadsheet programs still save CSV in the
 * computer's own code page, where "ü" or "請" would silently become "�". UTF-8 and UTF-16 are recognised; anything
 * else is read in the code page usual for the person's language.
 */
const CODE_PAGES: [RegExp, string][] = [
  [/^(ru|uk|be|bg|mk|sr|kk|ky|mn)\b/, "windows-1251"], [/^(pl|cs|sk|hu|ro|sl|hr|bs|sq)\b/, "windows-1250"], [/^el\b/, "windows-1253"], [/^(tr|az)\b/, "windows-1254"],
  [/^(he|iw|yi)\b/, "windows-1255"], [/^(ar|fa|ur)\b/, "windows-1256"], [/^(et|lv|lt)\b/, "windows-1257"], [/^vi\b/, "windows-1258"], [/^th\b/, "windows-874"],
  [/^ja\b/, "shift_jis"], [/^ko\b/, "euc-kr"], [/^zh-(tw|hk|mo|hant)\b/, "big5"], [/^zh\b/, "gb18030"],
];

export function codePageFor(language: string): string {
  return CODE_PAGES.find(([re]) => re.test(language.toLowerCase()))?.[1] ?? "windows-1252";
}

export function decodeText(bytes: Uint8Array, language = navigator.language || "en"): string {
  if (bytes[0] === 0xff && bytes[1] === 0xfe) return new TextDecoder("utf-16le").decode(bytes);
  if (bytes[0] === 0xfe && bytes[1] === 0xff) return new TextDecoder("utf-16be").decode(bytes);
  try { return new TextDecoder("utf-8", { fatal: true }).decode(bytes); }
  catch { return new TextDecoder(codePageFor(language)).decode(bytes); }
}

export async function readTextFile(file: Blob): Promise<string> { return decodeText(new Uint8Array(await file.arrayBuffer())); }
