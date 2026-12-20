import { afterEach, describe, expect, it } from "vitest";
import { commandKey, DEFAULT_DOCS_BASE, DEFAULT_FEEDBACK, DEFAULT_RELEASE_NOTES, DEFAULT_SUPPORT, DEFAULT_VIDEO_BASE, docLink, helpLinks, helpMenuLinks, helpPath, setHelpConfig, userGuideLink, videoOpensIn } from "./helpCatalogue";
import { MENU_SECTIONS } from "./menu";
import { PAGE_INTROS } from "./PageIntro";
import { errorLink } from "../components/errorLink";

afterEach(() => setHelpConfig({}));

describe("help links (13 Nov 2026 round 3, item 6)", () => {
  it("sends every key through the docs site's link service by default (G1), with the version and what it is called", () => {
    setHelpConfig({ version: "1.0.0-dev" });
    expect(helpLinks("page:devices")).toEqual({
      doc: DEFAULT_DOCS_BASE + "go?k=page%3Adevices&v=1.0.0-dev&kind=doc",
      video: DEFAULT_DOCS_BASE + "go?k=page%3Adevices&v=1.0.0-dev&kind=video" });
    expect(helpLinks("page:devices", "Runner machines").video).toBe(DEFAULT_DOCS_BASE + "go?k=page%3Adevices&v=1.0.0-dev&kind=video&t=Runner+machines");
    expect(errorLink("RUN.INPUT_MISSING")).toBe(DEFAULT_DOCS_BASE + "go?k=error%3ARUN.INPUT_MISSING&v=1.0.0-dev&kind=doc");
    setHelpConfig({ version: "1.0.0", docs_base: "https://intranet.example.com/ooa-docs", links: { "page:schedules": { video: "https://youtu.be/abc" } } });
    expect(helpLinks("page:activity").doc).toBe("https://intranet.example.com/ooa-docs/go?k=page%3Aactivity&v=1.0.0&kind=doc");   // a company's own copy has /go/ too
    expect(helpLinks("page:schedules").video).toBe("https://youtu.be/abc");   // a link set on the server still wins
  });

  it("opens Video in a new tab, and in the side panel only when chosen with direct addresses", () => {
    setHelpConfig({ version: "1.0.0" });
    expect(videoOpensIn()).toBe("tab");
    setHelpConfig({ version: "1.0.0", video_open: "panel" });
    expect(videoOpensIn()).toBe("tab");   // the link service cannot be shown inside the product
    setHelpConfig({ version: "1.0.0", video_open: "panel", link_mode: "direct" });
    expect(videoOpensIn()).toBe("panel");
  });

  it("drops a guide file's number from a docs page address, as the docs site does", () => {
    setHelpConfig({ version: "1.0.0" });
    expect(docLink("user-guide/05-operators-guide")).toBe(DEFAULT_DOCS_BASE + "1.0.0/user-guide/operators-guide");
    expect(docLink("/user-guide/17-install-and-set-up-checklist#on-a-cloud-workspace")).toBe(DEFAULT_DOCS_BASE + "1.0.0/user-guide/install-and-set-up-checklist#on-a-cloud-workspace");
    expect(docLink("https://example.com/x")).toBe("https://example.com/x");
  });

  it("builds every key's Docs and Video address by one rule with direct addresses, with the version in the documentation's", () => {
    setHelpConfig({ version: "0.2.0", link_mode: "direct" });
    expect(helpPath("page:activity")).toBe("pages/activity");
    expect(helpPath("command:excel.open-workbook")).toBe("commands/excel/open-workbook");
    expect(helpPath("error:RUN.INPUT_MISSING")).toBe("errors/run-input-missing");
    expect(helpLinks("page:activity")).toEqual({ doc: DEFAULT_DOCS_BASE + "0.2.0/pages/activity", video: DEFAULT_VIDEO_BASE + "pages/activity" });
    expect(commandKey("excel/openWorkbook")).toBe("command:excel.open-workbook");
    expect(errorLink("RUN.INPUT_MISSING")).toBe(DEFAULT_DOCS_BASE + "0.2.0/errors/run-input-missing");
  });

  it("uses the server's addresses (a company's own copy) and links set in its help-links.json, without a rebuild", () => {
    setHelpConfig({ version: "0.2.0", link_mode: "direct", docs_base: "https://intranet.example.com/ooa-docs", video_base: "https://intranet.example.com/ooa-videos/",
      links: { "page:schedules": { video: "https://youtu.be/abc" } } });
    expect(helpLinks("page:activity").doc).toBe("https://intranet.example.com/ooa-docs/0.2.0/pages/activity");
    expect(helpLinks("page:schedules")).toEqual({ doc: "https://intranet.example.com/ooa-docs/0.2.0/pages/schedules", video: "https://youtu.be/abc" });
  });

  it("gives the Help menu's release notes, support and feedback addresses: the server's, ours when it sends none, none for off (Phase 3.10)", () => {
    // G3: with no address, the link service's menu keys (the docs site's /go table says where they go)
    setHelpConfig({ version: "0.3.0" });
    expect(helpMenuLinks()).toEqual({ releaseNotes: DEFAULT_DOCS_BASE + "go?k=menu%3Arelease-notes&v=0.3.0&kind=doc",
      support: DEFAULT_DOCS_BASE + "go?k=menu%3Asupport&v=0.3.0&kind=doc", feedback: DEFAULT_DOCS_BASE + "go?k=menu%3Afeedback&v=0.3.0&kind=doc" });
    expect(userGuideLink()).toBe(DEFAULT_DOCS_BASE + "go?k=menu%3Auser-guide&v=0.3.0&kind=doc");
    // direct links (a server with no internet points them at its own copy): our addresses, release notes at this version's entry
    setHelpConfig({ version: "0.3.0", link_mode: "direct" });
    expect(helpMenuLinks()).toEqual({ releaseNotes: DEFAULT_RELEASE_NOTES + "#v0.3.0", support: DEFAULT_SUPPORT, feedback: DEFAULT_FEEDBACK });
    expect(userGuideLink()).toBe(DEFAULT_DOCS_BASE + "0.3.0/pages/user-guide");
    setHelpConfig({ version: "0.3.0", release_notes_url: "https://intranet.example.com/ooa/releases", support_url: "off", feedback_url: " OFF " });
    expect(helpMenuLinks()).toEqual({ releaseNotes: "https://intranet.example.com/ooa/releases", support: undefined, feedback: undefined });
    expect([DEFAULT_RELEASE_NOTES, DEFAULT_SUPPORT, DEFAULT_FEEDBACK].every((u) => u.startsWith("https://"))).toBe(true);
  });

  it("gives every page in the menu its one-line description (item 5), so no page is left without one", () => {
    const pages = MENU_SECTIONS.flatMap((s) => s.pages.map((p) => p.id));
    const missing = pages.filter((id) => !PAGE_INTROS["page:" + id]);
    expect(missing).toEqual([]);
  });
});
