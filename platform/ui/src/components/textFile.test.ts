import { describe, expect, it } from "vitest";
import { codePageFor, decodeText } from "./textFile";

describe("text files a person chose", () => {
  it("reads UTF-8, with and without its mark, and UTF-16", () => {
    expect(decodeText(new TextEncoder().encode("Müller;請求書"), "de-DE")).toBe("Müller;請求書");
    expect(decodeText(new Uint8Array([0xef, 0xbb, 0xbf, 0x61]), "en")).toBe("a");
    expect(decodeText(new Uint8Array([0xff, 0xfe, 0xfc, 0x00]), "en")).toBe("ü");
  });
  it("reads a file in the code page of the person's language instead of losing its letters", () => {
    expect(decodeText(new Uint8Array([0x4d, 0xfc, 0x6c]), "de-DE")).toBe("Mül");
    expect(decodeText(new Uint8Array([0xcf, 0xf0]), "ru-RU")).toBe("Пр");
    expect(decodeText(new Uint8Array([0x90, 0xbf]), "ja")).toBe("請");
  });
  it("knows a code page for each language group", () => {
    expect(codePageFor("zh-TW")).toBe("big5");
    expect(codePageFor("zh-CN")).toBe("gb18030");
    expect(codePageFor("pt-BR")).toBe("windows-1252");
  });
});
