package com.oneofficeautomation.packages.office;

import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.*;
import org.apache.poi.xwpf.usermodel.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;

/** Read, create and edit Word .docx documents without Microsoft Word (Apache POI). */
@OoaPackage(id = "ooa.word", name = "Word", version = "1.0.0",
        description = "Open or create .docx documents, read text and tables, replace text, add paragraphs and tables, save.")
public final class WordPackage {

    public static final class DocSession implements AutoCloseable {
        Path path; final XWPFDocument doc;
        /** Opened with read_only: saving over the opened file is refused. */
        boolean readOnly;
        /** Password the file was opened or created with; saves keep the file encrypted. */
        String password;
        /** Where the last insert ended: the paragraph or table it added (a CTP or CTTbl), for position "cursor". */
        org.apache.xmlbeans.XmlObject cursor;   // set by Insert text; compared by identity
        DocSession(Path p, XWPFDocument d) { path = p; doc = d; }
        @Override public void close() throws IOException { doc.close(); }
    }

    private static void refuseReadOnly(DocSession d, Path target) {
        if (d.readOnly && target.toAbsolutePath().normalize().equals(d.path.toAbsolutePath().normalize()))
            throw new ActionException("WORD.READ_ONLY", "The document was opened read-only", "Use save_as with another path, or open it without read_only.");
    }

    private static DocSession s(ActionContext ctx, String name) { return ctx.sessionOrOnly(name, "word", DocSession.class); }

    /**
     * A new paragraph at the end. A new document holds one blank paragraph (a .docx needs one); the first text added
     * goes into it, so documents do not start with an empty line.
     */
    static XWPFParagraph appendParagraph(XWPFDocument d) {
        XWPFParagraph blank = blankOnly(d);
        return blank != null ? blank : d.createParagraph();
    }

    /** The document's only paragraph when it is blank (a new document), else null. */
    private static XWPFParagraph blankOnly(XWPFDocument d) {
        if (d.getBodyElements().size() != 1 || d.getParagraphs().size() != 1) return null;
        XWPFParagraph only = d.getParagraphs().get(0);
        return only.getRuns().isEmpty() && (only.getText() == null || only.getText().isEmpty()) ? only : null;
    }

    /** Every paragraph in the body and in table cells, in document order. */
    private static List<XWPFParagraph> allParagraphs(XWPFDocument d) {
        List<XWPFParagraph> out = new ArrayList<>(d.getParagraphs());
        for (XWPFTable t : d.getTables()) for (XWPFTableRow r : t.getRows()) for (XWPFTableCell c : r.getTableCells()) out.addAll(c.getParagraphs());
        for (XWPFHeader h : d.getHeaderList()) out.addAll(h.getParagraphs());
        for (XWPFFooter f : d.getFooterList()) out.addAll(f.getParagraphs());
        return out;
    }

    public Map<String, Object> open(ActionContext ctx, String path, boolean create, String session) { return open(ctx, path, create, session, false, null); }

    public Map<String, Object> open(ActionContext ctx, String path, boolean create, String session, boolean readOnly, Object password) {
        return open(ctx, path, create, session, readOnly, password, null, false);
    }

    @Action(id = "open", name = "Open document", category = "Document", capabilities = "filesystem",
            description = "Open a .docx, .doc, .rtf or .odt document, or create a new one, as a named session; can open password-protected .docx files, check the password to edit and open read-only. .doc, .rtf and .odt files are converted with Word or LibreOffice on the runner and saved back in their own format.",
            panel = "path, read_only, [The file has a password: password], [The file has a password to edit: edit_password] | create, session, share")
    public Map<String, Object> open(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Document path.") String path,
            @Input(name = "create", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Create the document when it does not exist.") boolean create,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "read_only", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Open for reading only: save over the opened file is refused, save_as to another file still works.") boolean readOnly,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false,
                    description = "Password of an encrypted document; saves keep the file encrypted with it.") Object password,
            @Input(name = "edit_password", type = OoaType.CREDENTIAL, required = false,
                    description = "Password to edit a document whose editing is restricted; a wrong one stops the step. Without it such a file still opens.") Object editPassword,
            @Input(name = "share", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Agents this one runs may use it.") boolean share) {
        Path p = ctx.resolvePath(path);
        String pw = OfficeCrypto.secret(password);
        XWPFDocument doc;
        String ext = com.oneofficeautomation.packages.OfficeConvert.extension(p);
        if (Files.exists(p) && com.oneofficeautomation.packages.OfficeConvert.needsConversion("word", ext)) {
            if (pw != null) throw new ActionException("WORD.PASSWORD_NOT_SUPPORTED", "Password-protected ." + ext + " files cannot be opened", "Remove the password in Word, or save the file as .docx.");
            doc = readConverted(ctx, p);
        } else if (Files.exists(p)) {
            try (InputStream in = OfficeCrypto.open(p, pw, "WORD")) { doc = new XWPFDocument(in); }
            catch (ActionException e) { throw e; }
            catch (IOException | RuntimeException e) { throw new ActionException("WORD.OPEN_FAILED", OfficeFile.cannotOpen("", p, e, OfficeFile.DOCUMENT), "Close it in Word and check it is a .docx file.", true); }
        } else if (create) doc = new XWPFDocument();
        else throw new ActionException("WORD.NOT_FOUND", "Document not found: " + p, "Set create to true or fix the path.");
        String edit = OfficeCrypto.secret(editPassword);
        if (edit != null && doc.isEnforcedReadonlyProtection() && !doc.validateProtectionPassword(edit)) {
            try { doc.close(); } catch (IOException ignored) { }
            throw new ActionException("WORD.WRONG_EDIT_PASSWORD", "The password to edit " + p.getFileName() + " is wrong", "Check the password stored in the credential vault, or open the file without it.");
        }
        DocSession d = new DocSession(p, doc);
        d.readOnly = readOnly;
        d.password = pw;
        Object old = ctx.sessions().put(session, d);
        if (old instanceof AutoCloseable c && old != d) try { c.close(); } catch (Exception ignored) { }
        if (share) ctx.shareSession(session);
        return Map.of();
    }

    public Map<String, Object> readText(ActionContext ctx, String session) { return readText(ctx, session, false, false, null, null); }

    public Map<String, Object> readText(ActionContext ctx, String session, boolean includeTables, boolean includeHf, Integer from, Integer to) {
        return readText(ctx, session, includeTables, includeHf, from, to, null, null);
    }

    public Map<String, Object> readText(ActionContext ctx, String session, boolean includeTables, boolean includeHf, Integer from, Integer to, String bookmark, Integer page) {
        return readText(ctx, session, includeTables, includeHf, from, to, bookmark, page, "auto");
    }

    static final String D_PAGE_BREAKS = "How pages are counted: auto uses the page layout Word saved in the file when there is one, else the page and section breaks stored in it; "
            + "layout uses only Word's saved layout; breaks uses only the stored breaks (pages Word fills up on its own are then not counted).";

    @Action(id = "extract_text", name = "Extract text from a file", category = "Text", idempotent = true, capabilities = "filesystem",
            description = "Return the whole text of a .doc, .docx or .rtf file without opening it as a session; old .doc and .rtf files included.",
            panel = "path")
    @Output(name = "text", type = OoaType.STRING, description = "The document's text.")
    public Map<String, Object> extractText(ActionContext ctx, @Input(name = "path", type = OoaType.FILE, description = "The .doc, .docx or .rtf file.") String path) {
        return Map.of("text", DocumentText.text(ctx.resolvePath(path), false));
    }

    @Action(id = "read_text", name = "Read text", category = "Text", idempotent = true,
            description = "Return the paragraph text, one paragraph per line, of the whole body, a range of paragraphs, the text inside a bookmark or one page, optionally with tables, headers and footers.",
            panel = "(Read: The whole document = / A paragraph range = from_paragraph, to_paragraph / A bookmark = bookmark / A page = page, page_breaks), include_tables, include_headers_footers | session")
    @Output(name = "text", type = OoaType.STRING, description = "Document text.")
    @Output(name = "paragraphs", type = OoaType.LIST, description = "Each body paragraph's text.")
    public Map<String, Object> readText(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "include_tables", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Also return the text of table cells, in document order, one cell per line.") boolean includeTables,
            @Input(name = "include_headers_footers", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Also return the text of page headers (before the body) and footers (after it).") boolean includeHf,
            @Input(name = "from_paragraph", type = OoaType.NUMBER, required = false, description = "1-based first body paragraph to read; the first when empty.") Integer from,
            @Input(name = "to_paragraph", type = OoaType.NUMBER, required = false, description = "1-based last body paragraph to read; the last when empty.") Integer to,
            @Input(name = "bookmark", type = OoaType.STRING, required = false,
                    description = "Read only the text between the start and end of this bookmark (tables inside it included); overrides the paragraph range and page.") String bookmark,
            @Input(name = "page", type = OoaType.NUMBER, required = false, min = 1,
                    description = "Read only this 1-based page (see page_breaks for how pages are counted); overrides the paragraph range.") Integer page,
            @Input(name = "page_breaks", type = OoaType.STRING, required = false, defaultValue = "\"auto\"", enumValues = {"auto", "layout", "breaks"}, visibleWhen = "page!=",
                    description = D_PAGE_BREAKS) String pageBreaks) {
        XWPFDocument doc = s(ctx, session).doc;
        if (bookmark != null && !bookmark.isBlank()) return textResult(bookmarkText(doc, bookmark));
        if (page != null) return textResult(pageText(doc, page, pageBreaks));
        List<Object> paras = new ArrayList<>();
        if (includeHf) for (XWPFHeader h : doc.getHeaderList()) for (XWPFParagraph p : h.getParagraphs()) paras.add(p.getText());
        int idx = 0;
        for (IBodyElement e : doc.getBodyElements()) {
            if (e instanceof XWPFParagraph p) {
                idx++;
                if ((from == null || idx >= from) && (to == null || idx <= to)) paras.add(p.getText());
            } else if (includeTables && e instanceof XWPFTable t && from == null && to == null)
                for (XWPFTableRow r : t.getRows()) for (XWPFTableCell c : r.getTableCells()) paras.add(c.getText());
        }
        if (includeHf) for (XWPFFooter f : doc.getFooterList()) for (XWPFParagraph p : f.getParagraphs()) paras.add(p.getText());
        StringJoiner j = new StringJoiner("\n");
        for (Object o : paras) j.add((String) o);
        return Map.of("text", j.toString(), "paragraphs", paras);
    }

    private static final String W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String MC_NS = "http://schemas.openxmlformats.org/markup-compatibility/2006";

    private static Map<String, Object> textResult(String text) {
        return Map.of("text", text, "paragraphs", new ArrayList<Object>(Arrays.asList(text.split("\n", -1))));
    }

    private static String wAttr(org.apache.xmlbeans.XmlCursor c, String name) { return c.getAttributeText(new javax.xml.namespace.QName(W_NS, name)); }

    /**
     * Walks the body XML in document order and hands every element start to the visitor, skipping the fallback copies
     * of drawings (mc:Fallback) so text boxes are not read twice. Returns false from the visitor to stop.
     */
    private static void walkBody(XWPFDocument d, java.util.function.BiPredicate<String, org.apache.xmlbeans.XmlCursor> visitor) {
        org.apache.xmlbeans.XmlCursor c = d.getDocument().getBody().newCursor();
        try {
            while (true) {
                org.apache.xmlbeans.XmlCursor.TokenType tt = c.toNextToken();
                if (tt.isEnddoc() || tt.isNone()) return;
                if (!tt.isStart()) continue;
                javax.xml.namespace.QName q = c.getName();
                if (MC_NS.equals(q.getNamespaceURI()) && "Fallback".equals(q.getLocalPart())) { c.toEndToken(); continue; }
                if (!W_NS.equals(q.getNamespaceURI())) continue;
                if (!visitor.test(q.getLocalPart(), c)) return;
            }
        } finally { c.close(); }
    }

    /** The text a w:t, w:tab, w:br or w:cr element stands for, or null for other elements. */
    private static String pieceText(String local, org.apache.xmlbeans.XmlCursor c) {
        return switch (local) {
            case "t" -> c.getTextValue();
            case "tab" -> "\t";
            case "br", "cr" -> "page".equals(wAttr(c, "type")) ? null : "\n";
            default -> null;
        };
    }

    /** Text between bookmarkStart (by name) and its bookmarkEnd (by id); paragraphs are separated by line breaks. */
    static String bookmarkText(XWPFDocument d, String name) {
        StringBuilder sb = new StringBuilder();
        String[] id = {null};
        boolean[] found = {false};
        walkBody(d, (local, c) -> {
            if (id[0] == null) {
                if ("bookmarkStart".equals(local) && name.equals(wAttr(c, "name"))) { id[0] = wAttr(c, "id"); found[0] = true; }
                return true;
            }
            if ("bookmarkEnd".equals(local) && id[0].equals(wAttr(c, "id"))) return false;
            if ("p".equals(local)) { if (sb.length() > 0) sb.append('\n'); return true; }
            String piece = pieceText(local, c);
            if (piece != null) sb.append(piece);
            return true;
        });
        if (!found[0]) throw new ActionException("WORD.NO_BOOKMARK", "Bookmark '" + name + "' not found", "Check the bookmark name in Word (Insert > Bookmark).");
        return sb.toString().strip();
    }

    /**
     * Text of one page, counting pages from breaks stored in the file: page breaks, paragraphs with 'page break before'
     * and section breaks that start a new page.
     */
    static String pageText(XWPFDocument d, int page) { return pageText(d, page, "breaks"); }

    /** Whether the file holds Word's last page layout (w:lastRenderedPageBreak markers), for page counting. */
    static boolean hasLayout(XWPFDocument d) {
        boolean[] found = {false};
        walkBody(d, (local, c) -> { if ("lastRenderedPageBreak".equals(local)) { found[0] = true; return false; } return true; });
        return found[0];
    }

    /** RU-051: the page count Word stored in the file's properties when it last saved it, or null when there is none. */
    static Integer savedPageCount(XWPFDocument d) {
        try {
            var p = d.getProperties().getExtendedProperties().getUnderlyingProperties();
            if (p == null || !p.isSetPages() || p.getPages() <= 0) return null;
            // review of RU-051: the count is only right when the word processor itself saved the file last: a file written by
            // a program (this product's own library included) keeps an old count, so it is not used then
            String app = p.isSetApplication() ? p.getApplication() : "";
            if (app == null || app.isBlank() || app.toLowerCase(Locale.ROOT).contains("poi")) return null;
            // and a file with more stored page breaks than the saved count was changed after that save
            if (pages(d, "breaks").count() > p.getPages()) return null;
            return p.getPages();
        } catch (RuntimeException e) { return null; }
    }

    /** layout or breaks for a page_breaks choice. */
    static boolean useLayout(XWPFDocument d, String mode) {
        String m = mode == null || mode.isBlank() ? "auto" : mode.trim().toLowerCase(Locale.ROOT);
        return switch (m) {
            case "auto" -> hasLayout(d);
            case "layout" -> {
                if (!hasLayout(d)) throw new ActionException("WORD.NO_LAYOUT", "The file holds no page layout from Word", "Open and save it in Word once, or use page_breaks auto or breaks.");
                yield true;
            }
            case "breaks" -> false;
            default -> throw new ActionException("WORD.BAD_OPTION", "page_breaks must be auto, layout or breaks, not '" + mode + "'", "Set page_breaks to auto, layout or breaks.");
        };
    }

    /** Page (1-based) of every run in the body, and the number of pages. */
    record PageMap(Map<Object, Integer> runs, int count) {
        Integer of(XWPFRun r) { return runs.get(r.getCTR()); }

        /** Page of the run holding the character at offset in the paragraph's run text. */
        Integer at(XWPFParagraph p, int offset) {
            int pos = 0;
            for (XWPFRun r : p.getRuns()) {
                int len = runText(r).length();
                if (offset < pos + len || len == 0 && offset == pos) { Integer pg = of(r); if (pg != null) return pg; }
                pos += len;
            }
            return p.getRuns().isEmpty() ? null : of(p.getRuns().get(p.getRuns().size() - 1));
        }
    }

    static PageMap pages(XWPFDocument d, String mode) {
        boolean layout = useLayout(d, mode);
        Map<Object, Integer> runs = new IdentityHashMap<>();
        int[] current = {1}, paragraphs = {0};
        boolean[] sectionBreak = {false};
        walkBody(d, (local, c) -> {
            if (layout) {
                if ("r".equals(local)) runs.put(c.getObject(), current[0]);
                else if ("lastRenderedPageBreak".equals(local)) {
                    current[0]++;
                    org.apache.xmlbeans.XmlCursor k = c.newCursor();
                    try { if (k.toParent()) runs.put(k.getObject(), current[0]); } finally { k.close(); }
                }
                return true;
            }
            switch (local) {
                case "p", "tbl" -> {
                    if (sectionBreak[0]) { current[0]++; sectionBreak[0] = false; }
                    if ("p".equals(local)) paragraphs[0]++;
                }
                case "pageBreakBefore" -> {
                    String v = wAttr(c, "val");
                    if (paragraphs[0] > 1 && (v == null || !(v.equals("0") || v.equalsIgnoreCase("false") || v.equalsIgnoreCase("off")))) current[0]++;
                }
                case "r" -> runs.put(c.getObject(), current[0]);
                case "br" -> { if ("page".equals(wAttr(c, "type"))) current[0]++; }
                case "sectPr" -> {
                    org.apache.xmlbeans.XmlCursor k = c.newCursor();
                    try {
                        String type = k.toChild(new javax.xml.namespace.QName(W_NS, "type")) ? wAttr(k, "val") : null;
                        if (!"continuous".equals(type) && !"nextColumn".equals(type)) sectionBreak[0] = true;
                    } finally { k.close(); }
                }
                default -> { }
            }
            return true;
        });
        return new PageMap(runs, current[0]);
    }

    /** The page number of the step's page input, checked against the document. */
    static int checkPage(PageMap m, int page) {
        if (page < 1) throw new ActionException("WORD.NO_PAGE", "Page must be 1 or more, not " + page, "Use a 1-based page number.");
        if (page > m.count()) throw new ActionException("WORD.NO_PAGE", "There is no page " + page + " (the document has " + m.count() + ")", "Use a page from 1 to " + m.count() + ".");
        return page;
    }

    static String pageText(XWPFDocument d, int page, String mode) {
        if (page < 1) throw new ActionException("WORD.NO_PAGE", "Page must be 1 or more, not " + page, "Use a 1-based page number.");
        boolean layout = useLayout(d, mode);
        StringBuilder sb = new StringBuilder();
        int[] current = {1}, paragraphs = {0};
        boolean[] sectionBreak = {false};
        walkBody(d, (local, c) -> {
            if (layout) {
                if ("p".equals(local)) { paragraphs[0]++; if (current[0] == page && sb.length() > 0) sb.append('\n'); }
                else if ("lastRenderedPageBreak".equals(local)) current[0]++;
                if (current[0] == page) { String piece = pieceText(local, c); if (piece != null) sb.append(piece); }
                return current[0] <= page;
            }
            switch (local) {
                case "p", "tbl" -> {
                    if (sectionBreak[0]) { current[0]++; sectionBreak[0] = false; }
                    if ("p".equals(local)) { paragraphs[0]++; if (current[0] == page && sb.length() > 0) sb.append('\n'); }
                }
                case "pageBreakBefore" -> {  // the very first paragraph is on page 1 whatever its setting
                    String v = wAttr(c, "val");
                    if (paragraphs[0] > 1 && (v == null || !(v.equals("0") || v.equalsIgnoreCase("false") || v.equalsIgnoreCase("off")))) current[0]++;
                }
                case "br" -> { if ("page".equals(wAttr(c, "type"))) current[0]++; }
                case "sectPr" -> {
                    org.apache.xmlbeans.XmlCursor k = c.newCursor();
                    try {
                        String type = k.toChild(new javax.xml.namespace.QName(W_NS, "type")) ? wAttr(k, "val") : null;
                        if (!"continuous".equals(type) && !"nextColumn".equals(type)) sectionBreak[0] = true;
                    } finally { k.close(); }
                }
                default -> { }
            }
            if (current[0] == page) { String piece = pieceText(local, c); if (piece != null) sb.append(piece); }
            return current[0] <= page;
        });
        if (current[0] < page)
            throw new ActionException("WORD.NO_PAGE", "There is no page " + page + " (the document has " + current[0] + (layout ? " in Word's saved layout)" : " counted from its page and section breaks)"),
                    "Use a page from 1 to " + current[0] + ".");
        return sb.toString().strip();
    }

    @Action(id = "get_page_count", name = "Get page count", category = "Document", idempotent = true,
            description = "Count the document's pages, from the page layout Word saved in the file or from its page and section breaks.",
            panel = "page_breaks | session")
    @Output(name = "pages", type = OoaType.NUMBER, description = "Number of pages.")
    @Output(name = "counted_from", type = OoaType.STRING, description = "layout (Word's saved layout) or breaks (stored page and section breaks).")
    public Map<String, Object> pageCount(ActionContext ctx,
            @Input(name = "page_breaks", type = OoaType.STRING, required = false, defaultValue = "\"auto\"", enumValues = {"auto", "layout", "breaks"}, description = D_PAGE_BREAKS) String pageBreaks,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session) {
        XWPFDocument doc = s(ctx, session).doc;
        // RU-051: a one-page document Word saved has no page-break markers, but Word wrote its page count in the file's properties
        if ("layout".equalsIgnoreCase(pageBreaks == null ? "" : pageBreaks.strip()) && !hasLayout(doc)) {
            Integer saved = savedPageCount(doc);
            if (saved != null) {
                ctx.info("No page layout is stored in the file; the page count is the one saved with the file when it was last saved by the word processor.");
                return Map.of("pages", BigDecimal.valueOf(saved), "counted_from", "layout");
            }
            throw new ActionException("WORD.NO_LAYOUT", "The file holds no page layout: Word has not saved it since it was made or last changed by a program, so where its pages end is not stored",
                    "Use page_breaks auto or breaks to count from the page and section breaks in the file, or open and save it in Word once.");
        }
        boolean layout = useLayout(doc, pageBreaks);
        return Map.of("pages", BigDecimal.valueOf(pages(doc, layout ? "layout" : "breaks").count()), "counted_from", layout ? "layout" : "breaks");
    }

    /** One occurrence of a search text: the paragraph and the character range inside its runs' text. */
    private record Hit(XWPFParagraph p, int start, int end) { }

    private static java.util.regex.Pattern searchPattern(String find, boolean matchCase, boolean wholeWord) {
        String q = java.util.regex.Pattern.quote(find);
        if (wholeWord) q = "(?<![\\p{L}\\p{N}_])" + q + "(?![\\p{L}\\p{N}_])";
        return java.util.regex.Pattern.compile(q, matchCase ? 0 : java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
    }

    /** Occurrences in document order, narrowed to all, the first or the last. */
    private static List<Hit> hits(XWPFDocument d, java.util.regex.Pattern pat, String occurrence) { return hits(d, pat, occurrence, null, null); }

    /** Paragraphs to search: the whole document, or body paragraphs from..to (1-based, inclusive) when a range is given. */
    private static List<XWPFParagraph> inRange(XWPFDocument d, Integer from, Integer to) {
        if (from == null && to == null) return allParagraphs(d);
        List<XWPFParagraph> body = d.getParagraphs();
        int a = from == null ? 1 : from, b = to == null ? body.size() : to;
        if (a < 1 || b < a) throw new ActionException("WORD.BAD_RANGE", "Paragraph range " + a + " to " + b + " is not valid", "Use 1-based numbers with from_paragraph not above to_paragraph.");
        return body.subList(Math.min(a - 1, body.size()), Math.min(b, body.size()));
    }

    private static List<Hit> hits(XWPFDocument d, java.util.regex.Pattern pat, String occurrence, Integer from, Integer to) {
        return hitsIn(inRange(d, from, to), pat, occurrence);
    }

    /**
     * The paragraphs from the one holding a bookmark's start to the one holding its end (whole paragraphs), in document
     * order; body, tables, headers and footers.
     */
    static List<XWPFParagraph> bookmarkParagraphs(XWPFDocument d, String name) {
        List<XWPFParagraph> out = new ArrayList<>();
        String id = null;
        for (XWPFParagraph p : allParagraphs(d)) {
            if (id == null) for (var bm : p.getCTP().getBookmarkStartList()) if (name.equals(bm.getName())) { id = String.valueOf(bm.getId()); break; }
            if (id == null) continue;
            out.add(p);
            for (var end : p.getCTP().getBookmarkEndList()) if (id.equals(String.valueOf(end.getId()))) return out;
        }
        if (id == null) throw new ActionException("WORD.NO_BOOKMARK", "Bookmark '" + name + "' not found", "Check the bookmark name in Word (Insert > Bookmark).");
        return out;
    }

    /** Occurrences in the given paragraphs, narrowed to all, the first or the last; page keeps those on that body page. */
    private static List<Hit> areaHits(XWPFDocument doc, java.util.regex.Pattern pat, String occurrence, Integer from, Integer to, Integer page, String bookmark) {
        List<XWPFParagraph> ps = bookmark != null && !bookmark.isBlank() ? bookmarkParagraphs(doc, bookmark.strip()) : inRange(doc, from, to);
        if (page == null) return hitsIn(ps, pat, occurrence);
        PageMap pm = pages(doc, "auto");
        checkPage(pm, page);
        List<Hit> all = new ArrayList<>();
        for (Hit h : hitsIn(ps, pat, "all")) if (Objects.equals(pm.at(h.p(), h.start()), page)) all.add(h);
        return pickOccurrence(all, occurrence, "WORD");
    }

    private static List<Hit> hitsIn(List<XWPFParagraph> paragraphs, java.util.regex.Pattern pat, String occurrence) {
        List<Hit> out = new ArrayList<>();
        for (XWPFParagraph p : paragraphs) {
            String all = p.getRuns().stream().map(WordPackage::runText).reduce("", String::concat);
            var m = pat.matcher(all);
            while (m.find()) if (m.end() > m.start()) out.add(new Hit(p, m.start(), m.end()));
        }
        return pickOccurrence(out, occurrence, "WORD");
    }

    static <T> List<T> pickOccurrence(List<T> all, String occurrence, String prefix) {
        String o = occurrence == null ? "all" : occurrence.toLowerCase(Locale.ROOT);
        return switch (o) {
            case "all" -> all;
            case "first" -> all.isEmpty() ? all : List.of(all.get(0));
            case "last" -> all.isEmpty() ? all : List.of(all.get(all.size() - 1));
            default -> throw new ActionException(prefix + ".BAD_OCCURRENCE", "Occurrence must be all, first or last, not '" + occurrence + "'", "Use all, first or last.");
        };
    }

    private static final String D_MATCH_CASE = "Match upper/lower case exactly.";
    private static final String D_WHOLE_WORD = "Only match the text as a whole word, not inside a longer word.";
    private static final String D_OCCURRENCE = "Which occurrences to change, in document order: all, the first or the last.";

    public Map<String, Object> replaceText(ActionContext ctx, String find, String with, String session) { return replaceText(ctx, find, with, session, true, false, "all"); }

    public Map<String, Object> replaceText(ActionContext ctx, String find, String with, String session, boolean matchCase, boolean wholeWord, String occurrence) {
        return replaceText(ctx, find, with, session, matchCase, wholeWord, occurrence, null, null);
    }

    public Map<String, Object> replaceText(ActionContext ctx, String find, String with, String session, boolean matchCase, boolean wholeWord, String occurrence, Integer from, Integer to) {
        return replaceText(ctx, find, with, session, matchCase, wholeWord, occurrence, from, to, null);
    }

    private static final String D_FROM = "1-based first body paragraph to search; the whole document (with tables, headers and footers) when both are empty.";
    private static final String D_TO = "1-based last body paragraph to search, included; to the end when empty.";

    public Map<String, Object> replaceText(ActionContext ctx, String find, String with, String session, boolean matchCase, boolean wholeWord, String occurrence, Integer from, Integer to, Integer page) {
        return replaceText(ctx, find, with, session, matchCase, wholeWord, occurrence, from, to, page, true, null);
    }

    static final String D_REPLACE = "Replace what is found with the replacement text (empty removes it); when off the step only counts the matches and changes nothing (the default for new steps).";

    @Action(id = "replace_text", name = "Find and replace text", category = "Text",
            description = "Find text everywhere (body, tables, headers, footers) or in a paragraph range, bookmark or page and count it, or replace it, e.g. fill {{customer}} placeholders; can ignore case, match whole words or take only the first or last occurrence.",
            panel = "find, match_case, whole_word, (Look in: The whole document = / A paragraph range = from_paragraph, to_paragraph / A bookmark = bookmark / A page = page), replace, replace_with, occurrence | session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of matches found, or of replacements made.")
    public Map<String, Object> replaceText(ActionContext ctx,
            @Input(name = "find", type = OoaType.STRING, example = "{{customer}}", description = "Text to find.") String find,
            @Input(name = "replace_with", type = OoaType.STRING, required = false, defaultValue = "\"\"", visibleWhen = "replace=true", description = "Replacement text; empty removes what is found.") String with,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "true", newStepDefault = "false", description = D_MATCH_CASE) boolean matchCase,
            @Input(name = "whole_word", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = D_WHOLE_WORD) boolean wholeWord,
            @Input(name = "occurrence", type = OoaType.STRING, required = false, defaultValue = "\"all\"", enumValues = {"all", "first", "last"}, description = D_OCCURRENCE) String occurrence,
            @Input(name = "from_paragraph", type = OoaType.NUMBER, required = false, min = 1, description = D_FROM) Integer from,
            @Input(name = "to_paragraph", type = OoaType.NUMBER, required = false, min = 1, description = D_TO) Integer to,
            @Input(name = "page", type = OoaType.NUMBER, required = false, min = 1,
                    description = "Only look on this 1-based page of the body (from Word's saved page layout, else the stored page breaks).") Integer page,
            @Input(name = "replace", type = OoaType.BOOLEAN, required = false, defaultValue = "true", newStepDefault = "false", tone = "danger", description = D_REPLACE) boolean replace,
            @Input(name = "bookmark", type = OoaType.STRING, required = false, description = "Only look in the paragraphs a bookmark covers.") String bookmark) {
        if (find == null || find.isEmpty()) throw new ActionException("WORD.EMPTY_FIND", "Text to find is empty", "Fill in the text to find.");
        String rep = with == null ? "" : with;
        boolean area = bookmark != null && !bookmark.isBlank();
        if (!replace) {
            XWPFDocument doc = s(ctx, session).doc;
            return Map.of("count", BigDecimal.valueOf(areaHits(doc, searchPattern(find, matchCase, wholeWord), occurrence, from, to, page, bookmark).size()));
        }
        if (!matchCase || wholeWord || !"all".equalsIgnoreCase(occurrence == null ? "all" : occurrence) || from != null || to != null || page != null || area) {
            XWPFDocument doc = s(ctx, session).doc;
            List<Hit> hs = areaHits(doc, searchPattern(find, matchCase, wholeWord), occurrence, from, to, page, bookmark);
            for (int i = hs.size() - 1; i >= 0; i--) {  // back to front keeps earlier offsets valid
                Hit h = hs.get(i);
                List<XWPFRun> runs = isolate(h.p(), h.start(), h.end());
                if (runs.isEmpty()) continue;
                setRunText(runs.get(0), rep);
                for (int k = 1; k < runs.size(); k++) setRunText(runs.get(k), "");
            }
            return Map.of("count", BigDecimal.valueOf(hs.size()));
        }
        int count = 0;
        for (XWPFParagraph p : allParagraphs(s(ctx, session).doc)) {
            String text = p.getText();
            if (text == null || !text.contains(find)) continue;
            int n = (text.length() - text.replace(find, "").length()) / find.length();
            boolean done = false;
            for (XWPFRun r : p.getRuns()) {  // keep formatting when the text sits inside a single run
                String t = r.getText(0);
                if (t != null && t.contains(find)) { r.setText(t.replace(find, rep), 0); done = true; }
            }
            if (!done || p.getText().contains(find)) {  // text split across runs: rewrite into the first run
                String full = p.getText().replace(find, rep);
                List<XWPFRun> runs = p.getRuns();
                for (int i = runs.size() - 1; i > 0; i--) p.removeRun(i);
                if (runs.isEmpty()) p.createRun().setText(full, 0); else p.getRuns().get(0).setText(full, 0);
            }
            count += n;
        }
        return Map.of("count", BigDecimal.valueOf(count));
    }

    @Action(id = "add_paragraph", name = "Add paragraph", category = "Text", description = "Append a paragraph, optionally bold or with a style such as Heading1.",
            panel = "text, bold, style | session")
    public Map<String, Object> addParagraph(ActionContext ctx,
            @Input(name = "text", type = OoaType.STRING, description = "Paragraph text.") String text,
            @Input(name = "bold", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Bold text.") boolean bold,
            @Input(name = "style", type = OoaType.STRING, required = false, description = "Style of the document by id or name, e.g. Heading1 or Heading 1; Heading1-6, Title, Subtitle and Quote are added to documents that lack them.") String style,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session) {
        XWPFDocument doc = s(ctx, session).doc;
        String styleId = style == null || style.isBlank() ? null : paragraphStyle(doc, style.strip());
        XWPFParagraph p = appendParagraph(doc);
        if (styleId != null) p.setStyle(styleId);
        String[] lines = text.split("\n", -1);
        XWPFRun r = p.createRun();
        r.setBold(bold);
        for (int i = 0; i < lines.length; i++) { if (i > 0) r.addBreak(); r.setText(lines[i], i); }
        return Map.of();
    }

    /** Built-in paragraph styles created on demand: id, name, size in points, outline level (-1 = none), italic. */
    private static final Object[][] BUILT_IN_STYLES = {
            {"Title", "Title", 28, -1, false}, {"Subtitle", "Subtitle", 15, -1, true}, {"Quote", "Quote", 11, -1, true},
            {"Heading1", "heading 1", 16, 0, false}, {"Heading2", "heading 2", 13, 1, false}, {"Heading3", "heading 3", 12, 2, false},
            {"Heading4", "heading 4", 11, 3, true}, {"Heading5", "heading 5", 11, 4, false}, {"Heading6", "heading 6", 11, 5, true}};

    /**
     * The id of a paragraph style given by id or name. An unknown style used to be accepted silently (the paragraph kept
     * the default look); now the common built-in styles are added when missing and anything else is refused with the list.
     */
    static String paragraphStyle(XWPFDocument doc, String style) {
        XWPFStyles styles = doc.getStyles();
        String compact = style.replace(" ", "");
        if (styles != null) {
            if (styles.styleExist(style)) return style;
            XWPFStyle byName = styles.getStyleWithName(style);
            if (byName == null) byName = styles.getStyleWithName(style.toLowerCase(Locale.ROOT));
            if (byName != null) return byName.getStyleId();
            if (styles.styleExist(compact)) return compact;
        }
        for (Object[] b : BUILT_IN_STYLES) {
            if (!((String) b[0]).equalsIgnoreCase(compact)) continue;
            if (styles == null) styles = doc.createStyles();
            String id = (String) b[0];
            if (styles.styleExist(id)) return id;
            var ct = org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyle.Factory.newInstance();
            ct.setStyleId(id);
            ct.setType(org.openxmlformats.schemas.wordprocessingml.x2006.main.STStyleType.PARAGRAPH);
            ct.addNewName().setVal((String) b[1]);
            ct.addNewQFormat();
            var rpr = ct.addNewRPr();
            rpr.addNewB();
            if ((Boolean) b[4]) rpr.addNewI();
            rpr.addNewSz().setVal(java.math.BigInteger.valueOf((Integer) b[2] * 2L));
            if ((Integer) b[3] >= 0) {
                var ppr = ct.addNewPPr();
                ppr.addNewKeepNext();
                ppr.addNewOutlineLvl().setVal(java.math.BigInteger.valueOf((Integer) b[3]));
            }
            styles.addStyle(new XWPFStyle(ct, styles));
            return id;
        }
        List<String> have = new ArrayList<>();
        if (styles != null) try {
            for (var st : doc.getStyle().getStyleList())
                if (st.getType() == org.openxmlformats.schemas.wordprocessingml.x2006.main.STStyleType.PARAGRAPH) have.add(st.getStyleId());
        } catch (IOException | org.apache.xmlbeans.XmlException | RuntimeException ignored) { /* list stays empty */ }
        throw new ActionException("WORD.BAD_STYLE", "The document has no paragraph style '" + style + "'",
                (have.isEmpty() ? "The document defines no paragraph styles; use " : "Styles in this document: " + String.join(", ", have) + "; or use ")
                        + "Heading1-6, Title, Subtitle or Quote, which are added when missing.");
    }

    public Map<String, Object> addTable(ActionContext ctx, Map<String, Object> table, String session) { return addTable(ctx, table, session, true, null, null, null); }

    public Map<String, Object> addTable(ActionContext ctx, Map<String, Object> table, String session, boolean includeHeader, String afterText, String bookmark, String style) {
        return addTable(ctx, table, session, includeHeader, afterText, bookmark, style, null, null);
    }

    @Action(id = "add_table", name = "Insert table", category = "Tables",
            description = "Insert a table built from a Data Table (header row first) at the end, after a marker text or at a bookmark, optionally with a table style.",
            panel = "(Insert: At the end = / After a text = after_text / After a bookmark = bookmark), table, include_header | style, [Give the table alternative text: title, alt_description], session")
    public Map<String, Object> addTable(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Data to insert.") Map<String, Object> table,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "include_header", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Put the column names in a bold first row.") boolean includeHeader,
            @Input(name = "after_text", type = OoaType.STRING, required = false, description = "Insert after the paragraph containing this text; at the end when empty.") String afterText,
            @Input(name = "bookmark", type = OoaType.STRING, required = false, description = "Insert after the paragraph holding this bookmark; used when after_text is empty.") String bookmark,
            @Input(name = "style", type = OoaType.STRING, required = false, example = "TableGrid", description = "Table style id defined in the document, e.g. TableGrid.") String style,
            @Input(name = "title", type = OoaType.STRING, required = false,
                    description = "Alternative-text title of the table, read by screen readers (Word: Table Properties > Alt Text > Title).") String title,
            @Input(name = "alt_description", type = OoaType.STRING, required = false,
                    description = "Alternative-text description of the table (Word: Table Properties > Alt Text > Description).") String altDescription) {
        List<?> cols = (List<?>) table.get("columns");
        List<?> rows = (List<?>) table.get("rows");
        if (cols.isEmpty()) throw new ActionException("WORD.EMPTY_TABLE", "The table has no columns", "Give the table at least one column.");
        XWPFDocument d = s(ctx, session).doc;
        int nRows = rows.size() + (includeHeader ? 1 : 0);
        if (nRows == 0) throw new ActionException("WORD.EMPTY_TABLE", "The table has no rows and include_header is false", "Pass rows or include the header.");
        XWPFTable t;
        XWPFParagraph anchor = afterText != null && !afterText.isEmpty() ? findParagraph(d, afterText)
                : bookmark != null && !bookmark.isEmpty() ? bookmarkParagraph(d, bookmark) : null;
        if (anchor == null) t = d.createTable(nRows, cols.size());
        else {
            XWPFParagraph after = paragraphAfter(anchor);
            org.apache.xmlbeans.XmlCursor c = after.getCTP().newCursor();
            try {
                t = after.getBody() instanceof XWPFTableCell cell ? cell.insertNewTbl(c) : d.insertNewTbl(c);
            } finally { c.close(); }
            if (t == null) throw new ActionException("WORD.INSERT_FAILED", "Cannot insert a table at that position", "Leave after_text and bookmark empty to add it at the end.");
            for (int r = 0; r < nRows; r++) { XWPFTableRow tr = r == 0 ? t.getRow(0) : t.createRow(); while (tr.getTableCells().size() < cols.size()) tr.addNewTableCell(); }
        }
        if (style != null && !style.isBlank()) t.setStyleID(style);
        var tblPr = t.getCTTbl().getTblPr() != null ? t.getCTTbl().getTblPr() : t.getCTTbl().addNewTblPr();
        if (title != null && !title.isBlank()) (tblPr.isSetTblCaption() ? tblPr.getTblCaption() : tblPr.addNewTblCaption()).setVal(title);
        if (altDescription != null && !altDescription.isBlank())
            (tblPr.isSetTblDescription() ? tblPr.getTblDescription() : tblPr.addNewTblDescription()).setVal(altDescription);
        int r0 = 0;
        if (includeHeader) {
            for (int c = 0; c < cols.size(); c++) {
                XWPFTableCell cell = t.getRow(0).getCell(c);
                while (!cell.getParagraphs().isEmpty()) cell.removeParagraph(0);
                XWPFRun run = cell.addParagraph().createRun();
                run.setBold(true);
                run.setText(Values.text(cols.get(c)));
            }
            r0 = 1;
        }
        for (int r = 0; r < rows.size(); r++) {
            List<?> row = (List<?>) rows.get(r);
            for (int c = 0; c < cols.size(); c++) t.getRow(r + r0).getCell(c).setText(c < row.size() && row.get(c) != null ? Values.text(Values.toJsonable(row.get(c))) : "");
        }
        return Map.of();
    }

    private static XWPFParagraph bookmarkParagraph(XWPFDocument d, String name) {
        for (XWPFParagraph p : allParagraphs(d)) for (var bm : p.getCTP().getBookmarkStartList()) if (name.equals(bm.getName())) return p;
        throw new ActionException("WORD.NO_BOOKMARK", "Bookmark '" + name + "' not found", "Check the bookmark name in Word (Insert > Bookmark).");
    }

    public Map<String, Object> readTables(ActionContext ctx, String session) { return readTables(ctx, session, null, true); }

    public Map<String, Object> readTables(ActionContext ctx, String session, Integer index, boolean header) {
        return readTables(ctx, session, index, header, null, null, null, null, null);
    }

    @Action(id = "read_tables", name = "Read tables", category = "Tables", idempotent = true,
            description = "Read every table in the document, one table by position or one table by its title, optionally only some of its rows and columns; the first row read can become the column names.",
            panel = "(Read: All tables = / One table = index / A table by title = title), header, [Only some rows or columns: from_row, to_row, from_column, to_column] | session")
    @Output(name = "tables", type = OoaType.LIST, description = "List of tables.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of tables in the document.")
    @Output(name = "table", type = OoaType.TABLE, description = "The table chosen by index or title; the first table when both are empty, or empty when there is none.")
    public Map<String, Object> readTables(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "index", type = OoaType.NUMBER, required = false, description = "1-based position of the one table to read; all tables when empty.") Integer index,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, defaultValue = "true",
                    description = "The first row read holds the column names; false names the columns Column1, Column2 and keeps the first row as data.") boolean header,
            @Input(name = "title", type = OoaType.STRING, required = false,
                    description = "Read the one table with this title: the table's alternative-text title, or a Caption-style paragraph just above or below it that contains this text (case is ignored). Used instead of index.") String title,
            @Input(name = "from_row", type = OoaType.NUMBER, required = false, min = 1, description = "1-based first row of the table to read, counting the header row; the first when empty.") Integer fromRow,
            @Input(name = "to_row", type = OoaType.NUMBER, required = false, min = 1, description = "1-based last row to read, included; the last when empty.") Integer toRow,
            @Input(name = "from_column", type = OoaType.NUMBER, required = false, min = 1, description = "1-based first column to read; the first when empty.") Integer fromColumn,
            @Input(name = "to_column", type = OoaType.NUMBER, required = false, min = 1, description = "1-based last column to read, included; the last when empty.") Integer toColumn) {
        checkSpan(fromRow, toRow, "row");
        checkSpan(fromColumn, toColumn, "column");
        XWPFDocument doc = s(ctx, session).doc;
        List<XWPFTable> all = doc.getTables();
        boolean byTitle = title != null && !title.isBlank();
        if (!byTitle && index != null && (index < 1 || index > all.size()))
            throw new ActionException("WORD.NO_TABLE", "There is no table number " + index + " (the document has " + all.size() + ")", all.isEmpty() ? "The document has no tables." : "Use a number from 1 to " + all.size() + ".");
        List<XWPFTable> chosen;
        if (byTitle) {
            XWPFTable t = tableByTitle(doc, title.strip());
            if (t == null) throw new ActionException("WORD.NO_TABLE", "No table has the title '" + title + "'",
                    "Check the table's alternative-text title in Word (Table Properties > Alt Text) or its caption.");
            chosen = List.of(t);
        } else chosen = index == null ? all : List.of(all.get(index - 1));
        List<Object> out = new ArrayList<>();
        for (XWPFTable t : chosen) {
            List<String> cols = new ArrayList<>();
            List<Object> rows = new ArrayList<>();
            List<XWPFTableRow> trs = t.getRows();
            int r0 = fromRow == null ? 0 : Math.min(fromRow - 1, trs.size());
            int r1 = toRow == null ? trs.size() : Math.min(toRow, trs.size());
            trs = trs.subList(r0, Math.max(r0, r1));
            int width = 0;
            for (int r = 0; r < trs.size(); r++) {
                List<Object> vals = new ArrayList<>();
                List<XWPFTableCell> cells = trs.get(r).getTableCells();
                int c0 = fromColumn == null ? 0 : Math.min(fromColumn - 1, cells.size());
                int c1 = toColumn == null ? cells.size() : Math.min(toColumn, cells.size());
                for (XWPFTableCell c : cells.subList(c0, Math.max(c0, c1))) vals.add(c.getText());
                width = Math.max(width, vals.size());
                if (r == 0 && header) for (Object v : vals) cols.add(String.valueOf(v)); else rows.add(vals);
            }
            if (!header) for (int c = 0; c < width; c++) cols.add("Column" + (c + 1));
            out.add(Values.table(cols, rows));
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("tables", out);
        res.put("count", BigDecimal.valueOf(all.size()));
        res.put("table", out.isEmpty() ? Values.table(List.of(), List.of()) : out.get(0));
        return res;
    }

    private static void checkSpan(Integer from, Integer to, String what) {
        if ((from != null && from < 1) || (to != null && to < 1) || (from != null && to != null && to < from))
            throw new ActionException("WORD.BAD_RANGE", "The " + what + " span " + (from == null ? "" : from) + " to " + (to == null ? "" : to) + " is not valid",
                    "Use 1-based numbers with from_" + what + " not above to_" + what + ".");
    }

    /** The table's alternative-text title (w:tblCaption), or null. */
    static String tableAltTitle(XWPFTable t) {
        if (t.getCTTbl().getTblPr() == null) return null;
        org.apache.xmlbeans.XmlCursor c = t.getCTTbl().getTblPr().newCursor();
        try { return c.toChild(new javax.xml.namespace.QName(W_NS, "tblCaption")) ? wAttr(c, "val") : null; }
        finally { c.close(); }
    }

    /** First body table whose alt-text title equals the text, or whose Caption-style neighbour paragraph contains it. */
    private static XWPFTable tableByTitle(XWPFDocument d, String title) {
        String want = title.toLowerCase(Locale.ROOT);
        for (XWPFTable t : d.getTables()) { String alt = tableAltTitle(t); if (alt != null && alt.strip().equalsIgnoreCase(title)) return t; }
        List<IBodyElement> body = d.getBodyElements();
        // a caption between two tables belongs to the one below it (Word puts table captions above), so every table's
        // caption above is tried before any caption below
        for (int side : new int[]{-1, 1})
            for (int i = 0; i < body.size(); i++) {
                if (!(body.get(i) instanceof XWPFTable t)) continue;
                int j = i + side;
                if (j < 0 || j >= body.size() || !(body.get(j) instanceof XWPFParagraph p)) continue;
                String style = p.getStyle() == null ? "" : p.getStyle();
                if (style.equalsIgnoreCase("Caption") && p.getText().toLowerCase(Locale.ROOT).contains(want)) return t;
            }
        return null;
    }

    public Map<String, Object> save(ActionContext ctx, String path, String session) { return save(ctx, path, session, null); }

    @Action(id = "save", name = "Save", category = "Document", capabilities = "filesystem",
            description = "Save the document, optionally to a new path; password-protected documents stay protected.",
            panel = "session | path, password")
    public Map<String, Object> save(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, required = false, description = "Save-as path; the opened file when empty.") String path,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false,
                    description = "Encrypt the saved file with this password; the password the document was opened with when empty.") Object password) {
        DocSession d = s(ctx, session);
        Path target = path == null || path.isBlank() ? d.path : ctx.resolvePath(path);
        refuseReadOnly(d, target);
        String pw = OfficeCrypto.secret(password);
        writeTo(ctx, d, target, pw != null ? pw : d.password);
        return Map.of();
    }

    public Map<String, Object> close(ActionContext ctx, String session) { return close(ctx, session, false); }

    @Action(id = "close", name = "Close", category = "Document", capabilities = "filesystem", description = "Close the document, saving the changes first when asked.",
            panel = "save | session")
    public Map<String, Object> close(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "save", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Save the changes to the opened file before closing.") boolean save) {
        session = ctx.sessionNameOrOnly(session, "word", DocSession.class);
        if (save && ctx.sessions().get(session) instanceof DocSession d) { refuseReadOnly(d, d.path); writeTo(ctx, d, d.path, d.password); }
        Object o = ctx.sessions().remove(session);
        if (o instanceof DocSession d) try { d.close(); } catch (IOException ignored) { }
        return Map.of();
    }

    // ------------------------------------------------------------------------------------------------
    // Extended actions
    // ------------------------------------------------------------------------------------------------

    public Map<String, Object> createDocument(ActionContext ctx, String path, boolean overwrite, String session) { return createDocument(ctx, path, overwrite, session, null, null); }

    public Map<String, Object> createDocument(ActionContext ctx, String path, boolean overwrite, String session, Object password, String template) {
        return createDocument(ctx, path, overwrite, session, password, template, null);
    }

    public Map<String, Object> createDocument(ActionContext ctx, String path, boolean overwrite, String session, Object password, String template, Object editPassword) {
        return createDocument(ctx, path, overwrite, session, password, template, editPassword, false);
    }

    @Action(id = "create_document", name = "Create document", category = "Document", capabilities = "filesystem",
            description = "Create a new .docx (or .doc, .rtf or .odt) file on disk, empty or as a copy of a template document, optionally password-protected, and open it as a named session.",
            panel = "path, [Require a password to open the file: password], [Require a password to edit the file: edit_password] | overwrite, template, session, share")
    public Map<String, Object> createDocument(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Path of the new document.") String path,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Replace a file that already exists at the path.") boolean overwrite,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "Encrypt the new file with this password; later saves keep it.") Object password,
            @Input(name = "template", type = OoaType.FILE, required = false, description = "Existing .docx whose content and styles the new document starts from; empty document when empty.") String template,
            @Input(name = "edit_password", type = OoaType.CREDENTIAL, required = false,
                    description = "Restrict editing with this password: Word opens the document read-only until the password is given (Review > Restrict Editing > Stop Protection).") Object editPassword,
            @Input(name = "share", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Agents this one runs may use it.") boolean share) {
        Path p = ctx.resolvePath(path);
        if (Files.exists(p) && !overwrite) throw new ActionException("WORD.EXISTS", "A file already exists at " + p, "Set overwrite to true or use open to edit it.");
        XWPFDocument doc;
        if (template != null && !template.isBlank()) {
            Path t = ctx.resolvePath(template);
            if (!Files.isRegularFile(t)) throw new ActionException("WORD.NOT_FOUND", "Template not found: " + t, "Fix the template path.");
            if (com.oneofficeautomation.packages.OfficeConvert.needsConversion("word", com.oneofficeautomation.packages.OfficeConvert.extension(t))) doc = readConverted(ctx, t);
            else try (InputStream in = Files.newInputStream(t)) { doc = new XWPFDocument(in); }
            catch (IOException | RuntimeException e) { throw new ActionException("WORD.OPEN_FAILED", OfficeFile.cannotOpen("template ", t, e, OfficeFile.DOCUMENT), "Use a .docx template.", true); }
        } else {
            doc = new XWPFDocument();
            doc.createParagraph();
        }
        String edit = OfficeCrypto.secret(editPassword);
        if (edit != null) doc.enforceReadonlyProtection(edit, org.apache.poi.poifs.crypt.HashAlgorithm.sha512);
        DocSession d = new DocSession(p, doc);
        d.password = OfficeCrypto.secret(password);
        Object old = ctx.sessions().put(session, d);
        if (old instanceof AutoCloseable c) try { c.close(); } catch (Exception ignored) { }
        writeTo(ctx, d, p, d.password);
        if (share) ctx.shareSession(session);
        return Map.of();
    }

    private static void writeTo(DocSession d, Path target) { writeTo(null, d, target, null); }

    private static void writeTo(DocSession d, Path target, String password) { writeTo(null, d, target, password); }

    /**
     * Writes the document atomically, encrypted when a password is given. A .doc, .rtf or .odt target is written as
     * .docx first and converted with Word or LibreOffice (passwords are kept in .docx files only).
     */
    private static void writeTo(ActionContext ctx, DocSession d, Path target, String password) {
        String ext = com.oneofficeautomation.packages.OfficeConvert.extension(target);
        if (com.oneofficeautomation.packages.OfficeConvert.needsConversion("word", ext)) {
            if (password != null) throw new ActionException("WORD.PASSWORD_NOT_SUPPORTED", "Passwords can be kept in .docx files only, not ." + ext, "Save as .docx, or clear the password.");
            if (ctx == null) throw new ActionException("WORD.SAVE_FAILED", "Cannot save ." + ext + " here", "Save as .docx.");
            Path tmp = null;
            try {
                tmp = Files.createTempFile("ooa-word-", ".docx");
                OfficeCrypto.write(tmp, OfficeCrypto.bytes(d.doc::write), null);
                com.oneofficeautomation.packages.OfficeConvert.convert(ctx, tmp, target, "word", "WORD", 600);
            } catch (IOException e) { throw new ActionException("WORD.SAVE_FAILED", "Cannot save " + target + ": " + e.getMessage(), "Close the file if it is open in Word.", true);
            } finally { if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { } }
            return;
        }
        try { OfficeCrypto.write(target, OfficeCrypto.bytes(d.doc::write), password); }
        catch (IOException e) { throw new ActionException("WORD.SAVE_FAILED", "Cannot save " + target + ": " + e.getMessage(), "Close the file if it is open in Word.", true); }
    }

    /** Opens a .doc, .rtf or .odt file by converting a copy to .docx with Word or LibreOffice. */
    static XWPFDocument readConverted(ActionContext ctx, Path p) {
        Path tmp = null;
        try {
            tmp = Files.createTempFile("ooa-word-", ".docx");
            com.oneofficeautomation.packages.OfficeConvert.convert(ctx, p, tmp, "word", "WORD", 600);
            try (InputStream in = Files.newInputStream(tmp)) { return new XWPFDocument(in); }
        } catch (IOException | RuntimeException e) {
            if (e instanceof ActionException a) throw a;
            throw new ActionException("WORD.OPEN_FAILED", OfficeFile.cannotOpen("", p, e, OfficeFile.DOCUMENT), "Check the file opens in Word.", true);
        } finally { if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { } }
    }

    /** Finds the first paragraph (body, tables, headers, footers) containing the text. */
    private static XWPFParagraph findParagraph(XWPFDocument d, String text) {
        for (XWPFParagraph p : allParagraphs(d)) if (p.getText() != null && p.getText().contains(text)) return p;
        throw new ActionException("WORD.TEXT_NOT_FOUND", "Text '" + text + "' was not found in the document", "Check the marker text; it must appear exactly.");
    }

    private static XWPFParagraph insertBefore(XWPFParagraph p, org.apache.xmlbeans.XmlCursor c) {
        IBody body = p.getBody();
        XWPFParagraph np;
        if (body instanceof XWPFTableCell cell) np = cell.insertNewParagraph(c);
        else if (body instanceof XWPFDocument d) np = d.insertNewParagraph(c);
        else if (body instanceof XWPFHeaderFooter hf) np = hf.insertNewParagraph(c);
        else np = null;
        if (np == null) throw new ActionException("WORD.INSERT_FAILED", "Cannot insert a paragraph at that position", "Use position end instead.");
        return np;
    }

    private static XWPFParagraph paragraphAfter(XWPFParagraph p) {
        org.apache.xmlbeans.XmlCursor c = p.getCTP().newCursor();
        try {
            c.toEndToken();
            c.toNextToken();  // just after the closing paragraph tag
            XWPFParagraph np = insertBefore(p, c);
            if (p.getCTP().isSetPPr()) np.getCTP().setPPr((org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr) p.getCTP().getPPr().copy());
            return np;
        } finally { c.close(); }
    }

    /** Splits runs so that [start,end) of the paragraph text is covered by whole runs; returns those runs. */
    private static List<XWPFRun> isolate(XWPFParagraph p, int start, int end) {
        splitAt(p, start);
        splitAt(p, end);
        List<XWPFRun> out = new ArrayList<>();
        int pos = 0;
        for (XWPFRun r : p.getRuns()) {
            int len = runText(r).length();
            if (pos >= start && pos + len <= end && len > 0) out.add(r);
            pos += len;
        }
        return out;
    }

    private static String runText(XWPFRun r) { String t = r.text(); return t == null ? "" : t; }

    private static void splitAt(XWPFParagraph p, int offset) {
        int pos = 0;
        List<XWPFRun> runs = p.getRuns();
        for (int i = 0; i < runs.size(); i++) {
            XWPFRun r = runs.get(i);
            String t = runText(r);
            if (offset > pos && offset < pos + t.length()) {
                int k = offset - pos;
                XWPFRun tail = p.insertNewRun(i + 1);
                if (r.getCTR().isSetRPr()) tail.getCTR().setRPr((org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr) r.getCTR().getRPr().copy());
                setRunText(r, t.substring(0, k));
                setRunText(tail, t.substring(k));
                return;
            }
            pos += t.length();
        }
    }

    private static void setRunText(XWPFRun r, String text) {
        var ctr = r.getCTR();
        for (int i = ctr.sizeOfTArray() - 1; i >= 0; i--) ctr.removeT(i);
        for (int i = ctr.sizeOfTabArray() - 1; i >= 0; i--) ctr.removeTab(i);
        for (int i = ctr.sizeOfBrArray() - 1; i >= 0; i--) ctr.removeBr(i);
        r.setText(text, 0);
    }

    private static void writeLines(XWPFRun r, String text) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) { if (i > 0) r.addBreak(); r.setText(lines[i], i); }
    }

    public Map<String, Object> insertText(ActionContext ctx, String text, String position, String anchor, boolean newParagraph, String session) {
        return insertText(ctx, text, position, anchor, newParagraph, session, null, null, null, null, null, null);
    }

    public Map<String, Object> insertText(ActionContext ctx, String text, String position, String anchor, boolean newParagraph, String session,
                                          Boolean bold, Boolean italic, Boolean underline, Double size, String colour, String font) {
        return insertText(ctx, text, position, anchor, newParagraph, session, bold, italic, underline, size, colour, font, false);
    }

    /** Where inserted HTML goes: blocks are added one after the other, starting at the position. */
    private static HtmlToDocx.Place htmlPlace(XWPFDocument d, String pos, String anchor) {
        IBody body;
        org.apache.xmlbeans.XmlObject before = null, after = null;
        switch (pos) {
            case "end" -> {
                XWPFParagraph blank = blankOnly(d);
                return new HtmlToDocx.Place() {
                    boolean usedBlank = blank == null;
                    public XWPFParagraph paragraph() { if (!usedBlank) { usedBlank = true; return blank; } return d.createParagraph(); }
                    public XWPFTable table(int rows, int cols) {
                        if (!usedBlank) { usedBlank = true; d.removeBodyElement(d.getPosOfParagraph(blank)); }
                        return HtmlToDocx.shape(d.createTable(), rows, cols);
                    }
                };
            }
            case "start" -> {
                body = d;
                if (d.getBodyElements().isEmpty()) return htmlPlace(d, "end", null);
                IBodyElement first = d.getBodyElements().get(0);
                before = first instanceof XWPFTable t ? t.getCTTbl() : ((XWPFParagraph) first).getCTP();
            }
            case "after_text", "before_text" -> {
                XWPFParagraph p = findParagraph(d, anchor);
                body = p.getBody();
                if (pos.equals("after_text")) after = p.getCTP(); else before = p.getCTP();
            }
            case "bookmark" -> {
                XWPFParagraph found = null;
                for (XWPFParagraph p : allParagraphs(d)) for (var bm : p.getCTP().getBookmarkStartList()) if (anchor.equals(bm.getName())) found = found == null ? p : found;
                if (found == null) throw new ActionException("WORD.NO_BOOKMARK", "Bookmark '" + anchor + "' not found", "Check the bookmark name in Word (Insert > Bookmark).");
                body = found.getBody();
                after = found.getCTP();
            }
            default -> throw new ActionException("WORD.BAD_POSITION", "Unknown position '" + pos + "'", "Use end, start, after_text, before_text or bookmark.");
        }
        final IBody b = body;
        final org.apache.xmlbeans.XmlObject firstBefore = before;
        final org.apache.xmlbeans.XmlObject[] last = {after};
        return new HtmlToDocx.Place() {
            org.apache.xmlbeans.XmlCursor at() {
                if (last[0] == null) return firstBefore.newCursor();  // before the anchor
                org.apache.xmlbeans.XmlCursor c = last[0].newCursor();
                c.toEndToken();
                c.toNextToken();
                return c;
            }
            public XWPFParagraph paragraph() {
                org.apache.xmlbeans.XmlCursor c = at();
                try {
                    XWPFParagraph np = b.insertNewParagraph(c);
                    if (np == null) throw new ActionException("WORD.INSERT_FAILED", "Cannot insert at that position", "Use position end instead.");
                    last[0] = np.getCTP();
                    return np;
                } finally { c.close(); }
            }
            public XWPFTable table(int rows, int cols) {
                org.apache.xmlbeans.XmlCursor c = at();
                try {
                    XWPFTable t = b.insertNewTbl(c);
                    if (t == null) throw new ActionException("WORD.INSERT_FAILED", "Cannot insert a table at that position", "Use position end instead.");
                    last[0] = t.getCTTbl();
                    return HtmlToDocx.shape(t, rows, cols);
                } finally { c.close(); }
            }
        };
    }

    /** Character formatting applied to runs; null fields are left unchanged. */
    record RunFormat(Boolean bold, Boolean italic, Boolean underline, Double size, String colour, String font, String highlight, Boolean strike) {
        void apply(XWPFRun r) {
            if (bold != null) r.setBold(bold);
            if (italic != null) r.setItalic(italic);
            if (underline != null) r.setUnderline(underline ? UnderlinePatterns.SINGLE : UnderlinePatterns.NONE);
            if (size != null) r.setFontSize(size);
            if (colour != null) r.setColor(colour);
            if (font != null && !font.isBlank()) r.setFontFamily(font);
            if (highlight != null && !highlight.isBlank()) r.setTextHighlightColor(highlight);
            if (strike != null) r.setStrikeThrough(strike);
        }
    }

    private static void writeStyled(RunFormat f, XWPFRun r, String text) { f.apply(r); writeLines(r, text); }

    /** Validated hex colour without '#', upper case; null when empty. */
    static String hexColour(String colour) {
        String hex = colour == null || colour.isBlank() ? null : colour.trim().replace("#", "").toUpperCase(Locale.ROOT);
        if (hex != null && !hex.matches("[0-9A-F]{6}")) throw new ActionException("WORD.BAD_COLOR", "'" + colour + "' is not a colour", "Use a hex colour such as #C00000.");
        return hex;
    }

    @Action(id = "insert_text", name = "Insert text", category = "Text",
            description = "Insert text, or HTML (headings, lists, tables, links, formatting and pictures), at the start or end of the document, or just before or after a marker text or a bookmark, optionally with its own font formatting.",
            panel = "position, anchor, text, as_html, new_paragraph, [Format the text: font, color, size, bold, italic, underline] | session")
    public Map<String, Object> insertText(ActionContext ctx,
            @Input(name = "text", type = OoaType.STRING, description = "Text to insert; line breaks are kept.") String text,
            @Input(name = "position", type = OoaType.STRING, required = false, defaultValue = "\"end\"",
                    enumValues = {"end", "start", "after_text", "before_text", "bookmark", "cursor"},
                    description = "Where to insert: end, start of the document, after_text, before_text, bookmark, or cursor: where the last Insert text of this session ended (the end at first).") String position,
            @Input(name = "anchor", type = OoaType.STRING, required = false, description = "Marker text or bookmark name the position refers to.") String anchor,
            @Input(name = "new_paragraph", type = OoaType.BOOLEAN, required = false, defaultValue = "true",
                    description = "Put the text in its own paragraph; false adds it inside the existing paragraph.") boolean newParagraph,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "bold", type = OoaType.BOOLEAN, required = false, description = "Bold on or off for the inserted text; unchanged when empty.") Boolean bold,
            @Input(name = "italic", type = OoaType.BOOLEAN, required = false, description = "Italic on or off for the inserted text.") Boolean italic,
            @Input(name = "underline", type = OoaType.BOOLEAN, required = false, description = "Single underline on or off for the inserted text.") Boolean underline,
            @Input(name = "size", type = OoaType.NUMBER, required = false, description = "Font size in points for the inserted text.") Double size,
            @Input(name = "color", type = OoaType.STRING, required = false, example = "#C00000", description = "Hex colour for the inserted text.") String colour,
            @Input(name = "font", type = OoaType.STRING, required = false, description = "Font name for the inserted text, e.g. Calibri.") String font,
            @Input(name = "as_html", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "The text is HTML: headings, paragraphs, bold/italic/underline, colours and sizes, links, bulleted and numbered lists, tables and pictures "
                            + "(data: URIs or local files) become Word formatting; it always starts in its own paragraph.") boolean asHtml) {
        DocSession ds = s(ctx, session);
        XWPFDocument d = ds.doc;
        RunFormat fmt = new RunFormat(bold, italic, underline, size, hexColour(colour), font, null, null);
        String pos = position == null ? "end" : position.toLowerCase(Locale.ROOT);
        if (pos.equals("cursor")) {   // where the last insert ended; the end of the document before any insert
            XWPFParagraph at = null;
            if (ds.cursor != null) for (XWPFParagraph p : allParagraphs(d)) if (p.getCTP() == ds.cursor) { at = p; break; }
            XWPFParagraph p = at == null ? appendParagraph(d) : newParagraph ? paragraphAfter(at) : at;
            writeStyled(fmt, p.createRun(), text);
            ds.cursor = p.getCTP();
            return Map.of();
        }
        if (!pos.equals("end") && !pos.equals("start") && (anchor == null || anchor.isEmpty()))
            throw new ActionException("WORD.NO_ANCHOR", "Position '" + pos + "' needs an anchor", "Set anchor to the marker text or bookmark name.");
        if (asHtml) {
            int[] made = HtmlToDocx.write(d, text == null ? "" : text, htmlPlace(d, pos, anchor), ctx::resolvePath);
            ctx.info("Inserted HTML as " + made[0] + " paragraph(s) and " + made[1] + " table(s)");
            return Map.of();
        }
        switch (pos) {
            case "end" -> {
                List<IBodyElement> els = d.getBodyElements();
                XWPFParagraph last = !els.isEmpty() && els.get(els.size() - 1) instanceof XWPFParagraph lp ? lp : null;
                XWPFParagraph p = !newParagraph && last != null ? last : appendParagraph(d);
                writeStyled(fmt, p.createRun(), text);
                ds.cursor = p.getCTP();
            }
            case "start" -> {
                List<XWPFParagraph> ps = d.getParagraphs();
                XWPFParagraph first = ps.isEmpty() ? null : ps.get(0);
                if (first == null) writeStyled(fmt, d.createParagraph().createRun(), text);
                else if (blankOnly(d) != null) writeStyled(fmt, first.createRun(), text);
                else if (!newParagraph) writeStyled(fmt, first.insertNewRun(0), text);
                else {
                    org.apache.xmlbeans.XmlCursor c = d.getBodyElements().get(0) instanceof XWPFTable tb ? tb.getCTTbl().newCursor() : first.getCTP().newCursor();
                    try { writeStyled(fmt, d.insertNewParagraph(c).createRun(), text); } finally { c.close(); }
                }
            }
            case "after_text", "before_text" -> {
                XWPFParagraph p = findParagraph(d, anchor);
                if (newParagraph) {
                    XWPFParagraph np;
                    if (pos.equals("after_text")) np = paragraphAfter(p);
                    else {
                        org.apache.xmlbeans.XmlCursor c = p.getCTP().newCursor();
                        try { np = insertBefore(p, c); } finally { c.close(); }
                    }
                    writeStyled(fmt, np.createRun(), text);
                    ds.cursor = np.getCTP();
                } else {
                    String all = p.getRuns().stream().map(WordPackage::runText).reduce("", String::concat);
                    int found = all.indexOf(anchor);
                    if (found < 0) throw new ActionException("WORD.TEXT_NOT_FOUND", "Text '" + anchor + "' is not inside a single paragraph's runs", "Use new_paragraph true.");
                    int at = found + (pos.equals("after_text") ? anchor.length() : 0);
                    splitAt(p, at);
                    List<XWPFRun> runs = p.getRuns();
                    int idx = 0, acc = 0;
                    while (idx < runs.size() && acc < at) acc += runText(runs.get(idx++)).length();
                    XWPFRun style = idx > 0 ? runs.get(idx - 1) : runs.isEmpty() ? null : runs.get(0);
                    XWPFRun r = p.insertNewRun(idx);
                    if (style != null && style.getCTR().isSetRPr()) r.getCTR().setRPr((org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr) style.getCTR().getRPr().copy());
                    writeStyled(fmt, r, text);
                }
            }
            case "bookmark" -> {
                for (XWPFParagraph p : allParagraphs(d)) {
                    for (var bm : p.getCTP().getBookmarkStartList()) {
                        if (!anchor.equals(bm.getName())) continue;
                        if (newParagraph) { XWPFParagraph np = paragraphAfter(p); writeStyled(fmt, np.createRun(), text); ds.cursor = np.getCTP(); return Map.of(); }
                        int runsBefore = 0;  // runs that come before the bookmark start inside the paragraph
                        org.apache.xmlbeans.XmlCursor c = p.getCTP().newCursor();
                        try {
                            if (c.toFirstChild()) do {
                                if (c.getObject() == bm) break;
                                if (c.getObject() instanceof org.openxmlformats.schemas.wordprocessingml.x2006.main.CTR) runsBefore++;
                            } while (c.toNextSibling());
                        } finally { c.close(); }
                        writeStyled(fmt, p.insertNewRun(runsBefore), text);
                        return Map.of();
                    }
                }
                throw new ActionException("WORD.NO_BOOKMARK", "Bookmark '" + anchor + "' not found", "Check the bookmark name in Word (Insert > Bookmark).");
            }
            default -> throw new ActionException("WORD.BAD_POSITION", "Unknown position '" + position + "'", "Use end, start, after_text, before_text or bookmark.");
        }
        return Map.of();
    }

    static int pictureType(Path image, String prefix) {
        String n = image.getFileName().toString().toLowerCase(Locale.ROOT);
        if (n.endsWith(".png")) return Document.PICTURE_TYPE_PNG;
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return Document.PICTURE_TYPE_JPEG;
        if (n.endsWith(".gif")) return Document.PICTURE_TYPE_GIF;
        if (n.endsWith(".bmp")) return Document.PICTURE_TYPE_BMP;
        if (n.endsWith(".tif") || n.endsWith(".tiff")) return Document.PICTURE_TYPE_TIFF;
        if (n.endsWith(".emf")) return Document.PICTURE_TYPE_EMF;
        if (n.endsWith(".wmf")) return Document.PICTURE_TYPE_WMF;
        throw new ActionException(prefix + ".BAD_IMAGE", "Unsupported image type: " + image.getFileName(), "Use a PNG, JPEG, GIF, BMP, TIFF, EMF or WMF file.");
    }

    static byte[] readImage(Path p, String prefix) {
        if (!Files.isRegularFile(p)) throw new ActionException(prefix + ".IMAGE_NOT_FOUND", "Image not found: " + p, "Fix the image path.");
        try { return Files.readAllBytes(p); }
        catch (IOException e) { throw new ActionException(prefix + ".IMAGE_NOT_FOUND", "Cannot read " + p + ": " + e.getMessage(), "Check the file permissions.", true); }
    }

    /** Image size in points (1/72 inch), scaled to the requested width when one is given. */
    static double[] sizePoints(byte[] bytes, Double widthPt) { return sizePoints(bytes, widthPt, null); }

    /** Image size in points; one of width or height keeps the aspect ratio, both are used as given. */
    static double[] sizePoints(byte[] bytes, Double widthPt, Double heightPt) {
        double w = 200, h = 150;
        try {
            java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            if (img != null) { w = img.getWidth() * 0.75; h = img.getHeight() * 0.75; }
        } catch (IOException ignored) { }
        boolean hasW = widthPt != null && widthPt > 0, hasH = heightPt != null && heightPt > 0;
        if (hasW && hasH) return new double[]{widthPt, heightPt};
        if (hasW) { h = h * widthPt / w; w = widthPt; }
        else if (hasH) { w = w * heightPt / h; h = heightPt; }
        return new double[]{w, h};
    }

    public Map<String, Object> insertPicture(ActionContext ctx, String image, Double width, String afterText, String altText, String session) {
        return insertPicture(ctx, image, width, afterText, altText, session, null, "end", null, null);
    }

    @Action(id = "insert_picture", name = "Insert picture", category = "Pictures", capabilities = "filesystem",
            description = "Insert an image file at the start or end of the document, after a marker text or at a bookmark, optionally sized and aligned.",
            panel = "image, alt_text, width, height, (Place it: At the start or end = position / After a text = after_text / After a bookmark = bookmark) | alignment, session")
    public Map<String, Object> insertPicture(ActionContext ctx,
            @Input(name = "image", type = OoaType.FILE, description = "Image file (PNG, JPEG, GIF, BMP, TIFF, EMF or WMF).") String image,
            @Input(name = "width", type = OoaType.NUMBER, required = false, description = "Width in points (72 per inch); the height keeps the aspect ratio. Original size when empty.") Double width,
            @Input(name = "after_text", type = OoaType.STRING, required = false, description = "Put the picture in a new paragraph after the paragraph with this text; at the end when empty.") String afterText,
            @Input(name = "alt_text", type = OoaType.STRING, required = false, description = "Alternative text, also used later by find_replace_picture.") String altText,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "height", type = OoaType.NUMBER, required = false,
                    description = "Height in points; with width both are used as given, alone the width keeps the aspect ratio.") Double height,
            @Input(name = "position", type = OoaType.STRING, required = false, defaultValue = "\"end\"", enumValues = {"end", "start"},
                    description = "Where the picture goes when after_text and bookmark are empty: end or start of the document.") String position,
            @Input(name = "bookmark", type = OoaType.STRING, required = false, description = "Put the picture in a new paragraph after the paragraph holding this bookmark.") String bookmark,
            @Input(name = "alignment", type = OoaType.STRING, required = false, enumValues = {"left", "center", "right"}, description = "Horizontal alignment of the picture's paragraph; unchanged when empty.") String alignment) {
        XWPFDocument d = s(ctx, session).doc;
        Path img = ctx.resolvePath(image);
        int type = pictureType(img, "WORD");
        byte[] bytes = readImage(img, "WORD");
        double[] size = sizePoints(bytes, width, height);
        XWPFParagraph p;
        if (afterText != null && !afterText.isEmpty()) p = paragraphAfter(findParagraph(d, afterText));
        else if (bookmark != null && !bookmark.isEmpty()) p = paragraphAfter(bookmarkParagraph(d, bookmark));
        else if ("start".equalsIgnoreCase(position) && !d.getBodyElements().isEmpty()) {
            IBodyElement first = d.getBodyElements().get(0);
            org.apache.xmlbeans.XmlCursor c = first instanceof XWPFTable tb ? tb.getCTTbl().newCursor() : ((XWPFParagraph) first).getCTP().newCursor();
            try { p = d.insertNewParagraph(c); } finally { c.close(); }
        } else p = d.createParagraph();
        if (alignment != null && !alignment.isBlank()) p.setAlignment(switch (alignment.toLowerCase(Locale.ROOT)) {
            case "center" -> ParagraphAlignment.CENTER;
            case "right" -> ParagraphAlignment.RIGHT;
            case "left" -> ParagraphAlignment.LEFT;
            default -> throw new ActionException("WORD.BAD_ALIGNMENT", "Alignment must be left, center or right", "Use left, center or right.");
        });
        XWPFRun r = p.createRun();
        try {
            r.addPicture(new java.io.ByteArrayInputStream(bytes), type, img.getFileName().toString(),
                    org.apache.poi.util.Units.toEMU(size[0]), org.apache.poi.util.Units.toEMU(size[1]));
        } catch (Exception e) { throw new ActionException("WORD.BAD_IMAGE", "Cannot insert " + img.getFileName() + ": " + e.getMessage(), "Check the image file is not damaged."); }
        if (altText != null && !altText.isEmpty()) {
            var drawing = r.getCTR().getDrawingArray(r.getCTR().sizeOfDrawingArray() - 1);
            if (drawing.sizeOfInlineArray() > 0) {
                var inline = drawing.getInlineArray(0);
                inline.getDocPr().setDescr(altText);
                for (org.apache.xmlbeans.XmlObject x : inline.getGraphic().getGraphicData().selectPath(PIC_PATH))
                    if (x instanceof org.openxmlformats.schemas.drawingml.x2006.picture.CTPicture live) live.getNvPicPr().getCNvPr().setDescr(altText);
            }
        }
        return Map.of();
    }

    private record PicRef(XWPFRun run, org.openxmlformats.schemas.drawingml.x2006.picture.CTPicture pic, String alt,
                          org.openxmlformats.schemas.drawingml.x2006.main.CTNonVisualDrawingProps docPr,
                          org.openxmlformats.schemas.drawingml.x2006.main.CTPositiveSize2D extent) { }

    private static final String PIC_PATH = "declare namespace pic='http://schemas.openxmlformats.org/drawingml/2006/picture' .//pic:pic";

    /** Pictures in document order, read from the live drawing XML (POI's cached picture objects can be detached copies). */
    private static List<PicRef> pictures(XWPFDocument d) {
        List<PicRef> out = new ArrayList<>();
        for (XWPFParagraph p : allParagraphs(d)) for (XWPFRun r : p.getRuns()) for (var dr : r.getCTR().getDrawingList()) {
            List<Object[]> frames = new ArrayList<>();
            for (var in : dr.getInlineList()) frames.add(new Object[]{in.getDocPr(), in.getGraphic(), in.getExtent()});
            for (var an : dr.getAnchorList()) frames.add(new Object[]{an.getDocPr(), an.getGraphic(), an.getExtent()});
            for (Object[] f : frames) {
                var docPr = (org.openxmlformats.schemas.drawingml.x2006.main.CTNonVisualDrawingProps) f[0];
                var graphic = (org.openxmlformats.schemas.drawingml.x2006.main.CTGraphicalObject) f[1];
                if (graphic == null || graphic.getGraphicData() == null) continue;
                for (org.apache.xmlbeans.XmlObject x : graphic.getGraphicData().selectPath(PIC_PATH)) {
                    if (!(x instanceof org.openxmlformats.schemas.drawingml.x2006.picture.CTPicture pic)) continue;
                    String alt = docPr == null ? null : docPr.getDescr();
                    if ((alt == null || alt.isEmpty()) && pic.getNvPicPr() != null) alt = pic.getNvPicPr().getCNvPr().getDescr();
                    out.add(new PicRef(r, pic, alt == null ? "" : alt, docPr, (org.openxmlformats.schemas.drawingml.x2006.main.CTPositiveSize2D) f[2]));
                }
            }
        }
        return out;
    }

    public Map<String, Object> findReplacePicture(ActionContext ctx, String image, String altText, Integer index, String session) {
        return findReplacePicture(ctx, image, altText, index, session, "all", null, null, null);
    }

    public Map<String, Object> findReplacePicture(ActionContext ctx, String image, String altText, Integer index, String session, String occurrence, String newAlt, Double width, Double height) {
        return findReplacePicture(ctx, image, altText, index, session, occurrence, newAlt, width, height, null);
    }

    @Action(id = "find_replace_picture", name = "Find and replace picture", category = "Pictures", capabilities = "filesystem",
            description = "Swap an existing picture, found by its alternative text or its position in the document, for a new image file, optionally resizing it and changing its alternative text.",
            panel = "(Find the picture by: Its alt text = alt_text, occurrence / Its position = index), page, image, new_alt_text, width, height | session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of pictures replaced.")
    public Map<String, Object> findReplacePicture(ActionContext ctx,
            @Input(name = "image", type = OoaType.FILE, description = "New image file.") String image,
            @Input(name = "alt_text", type = OoaType.STRING, required = false, description = "Replace every picture whose alternative text equals this.") String altText,
            @Input(name = "index", type = OoaType.NUMBER, required = false, description = "1-based position of the picture in the document; used when alt_text is empty.") Integer index,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "occurrence", type = OoaType.STRING, required = false, defaultValue = "\"all\"", enumValues = {"all", "first", "last"},
                    description = "With alt_text: replace all matching pictures, or only the first or last one in document order.") String occurrence,
            @Input(name = "new_alt_text", type = OoaType.STRING, required = false, description = "New alternative text for the replaced pictures; kept when empty.") String newAlt,
            @Input(name = "width", type = OoaType.NUMBER, required = false, description = "New width in points; kept when empty (with only height, the width follows the new image's ratio).") Double width,
            @Input(name = "height", type = OoaType.NUMBER, required = false, description = "New height in points; kept when empty (with only width, the height follows the new image's ratio).") Double height,
            @Input(name = "page", type = OoaType.NUMBER, required = false, min = 1,
                    description = "Only look at pictures on this 1-based page of the body; index then counts the pictures on that page.") Integer page) {
        XWPFDocument d = s(ctx, session).doc;
        Path img = ctx.resolvePath(image);
        int type = pictureType(img, "WORD");
        byte[] bytes = readImage(img, "WORD");
        List<PicRef> all = pictures(d);
        if (page != null) {
            PageMap pm = pages(d, "auto");
            checkPage(pm, page);
            all = new ArrayList<>(all.stream().filter(p -> Objects.equals(pm.of(p.run()), page)).toList());
        }
        List<PicRef> targets = new ArrayList<>();
        if (altText != null && !altText.isEmpty()) { for (PicRef p : all) if (p.alt().equals(altText)) targets.add(p); targets = new ArrayList<>(pickOccurrence(targets, occurrence, "WORD")); }
        else if (index != null) {
            if (index < 1 || index > all.size()) throw new ActionException("WORD.NO_PICTURE", "There is no picture number " + index + " (the document has " + all.size() + ")", "Use a number from 1 to " + all.size() + ".");
            targets.add(all.get(index - 1));
        } else throw new ActionException("WORD.NO_PICTURE", "Give alt_text or index to choose the picture", "Set alt_text or index.");
        for (PicRef t : targets) {
            org.apache.poi.ooxml.POIXMLDocumentPart part = t.run().getParent().getPart();
            String relId;
            try {
                if (part instanceof XWPFHeaderFooter hf) relId = hf.addPictureData(bytes, type);
                else relId = d.addPictureData(bytes, type);
            } catch (Exception e) { throw new ActionException("WORD.BAD_IMAGE", "Cannot add " + img.getFileName() + ": " + e.getMessage(), "Check the image file is not damaged."); }
            t.pic().getBlipFill().getBlip().setEmbed(relId);
            if (newAlt != null && !newAlt.isEmpty()) {
                if (t.docPr() != null) t.docPr().setDescr(newAlt);
                if (t.pic().getNvPicPr() != null) t.pic().getNvPicPr().getCNvPr().setDescr(newAlt);
            }
            if ((width != null && width > 0) || (height != null && height > 0)) {
                double[] size = sizePoints(bytes, width, height);
                long cx = org.apache.poi.util.Units.toEMU(size[0]), cy = org.apache.poi.util.Units.toEMU(size[1]);
                if (t.extent() != null) { t.extent().setCx(cx); t.extent().setCy(cy); }
                var sp = t.pic().getSpPr();
                if (sp != null && sp.getXfrm() != null && sp.getXfrm().getExt() != null) { sp.getXfrm().getExt().setCx(cx); sp.getXfrm().getExt().setCy(cy); }
            }
        }
        return Map.of("count", BigDecimal.valueOf(targets.size()));
    }

    public Map<String, Object> formatText(ActionContext ctx, String text, Boolean bold, Boolean italic, Boolean underline, Double size, String colour, String font, String session) {
        return formatText(ctx, text, bold, italic, underline, size, colour, font, session, true, false, "all", null, null);
    }

    public Map<String, Object> formatText(ActionContext ctx, String text, Boolean bold, Boolean italic, Boolean underline, Double size, String colour, String font,
                                          String session, boolean matchCase, boolean wholeWord, String occurrence, String highlight, Boolean strike) {
        return formatText(ctx, text, bold, italic, underline, size, colour, font, session, matchCase, wholeWord, occurrence, highlight, strike, null, null);
    }

    public Map<String, Object> formatText(ActionContext ctx, String text, Boolean bold, Boolean italic, Boolean underline, Double size, String colour, String font,
                                          String session, boolean matchCase, boolean wholeWord, String occurrence, String highlight, Boolean strike, Integer from, Integer to) {
        return formatText(ctx, text, bold, italic, underline, size, colour, font, session, matchCase, wholeWord, occurrence, highlight, strike, from, to, null, null);
    }

    @Action(id = "format_text", name = "Format text", category = "Text",
            description = "Apply bold, italic, underline, strikethrough, highlight, font, size or colour to occurrences of a text in the document, a paragraph range, a bookmark or a page; inputs left empty are not changed.",
            panel = "text, match_case, whole_word, (Look in: The whole document = / A paragraph range = from_paragraph, to_paragraph / A bookmark = bookmark / A page = page), occurrence, font, color, size, bold, italic, underline | highlight, strikethrough, session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of occurrences formatted.")
    public Map<String, Object> formatText(ActionContext ctx,
            @Input(name = "text", type = OoaType.STRING, description = "Text to format wherever it appears.") String text,
            @Input(name = "bold", type = OoaType.BOOLEAN, required = false, description = "Bold on or off.") Boolean bold,
            @Input(name = "italic", type = OoaType.BOOLEAN, required = false, description = "Italic on or off.") Boolean italic,
            @Input(name = "underline", type = OoaType.BOOLEAN, required = false, description = "Single underline on or off.") Boolean underline,
            @Input(name = "size", type = OoaType.NUMBER, required = false, min = 1, max = 1638, description = "Font size in points.") Double size,
            @Input(name = "color", type = OoaType.STRING, required = false, example = "#C00000", description = "Hex text colour.") String colour,
            @Input(name = "font", type = OoaType.STRING, required = false, description = "Font name, e.g. Calibri.") String font,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "true", newStepDefault = "false", description = D_MATCH_CASE) boolean matchCase,
            @Input(name = "whole_word", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = D_WHOLE_WORD) boolean wholeWord,
            @Input(name = "occurrence", type = OoaType.STRING, required = false, defaultValue = "\"all\"", enumValues = {"all", "first", "last"}, description = D_OCCURRENCE) String occurrence,
            @Input(name = "highlight", type = OoaType.STRING, required = false,
                    enumValues = {"yellow", "green", "cyan", "magenta", "blue", "red", "darkBlue", "darkCyan", "darkGreen", "darkMagenta", "darkRed", "darkYellow", "darkGray", "lightGray", "black", "white", "none"},
                    description = "Highlighter colour behind the text, or none to remove it.") String highlight,
            @Input(name = "strikethrough", type = OoaType.BOOLEAN, required = false, description = "Strikethrough on or off.") Boolean strike,
            @Input(name = "from_paragraph", type = OoaType.NUMBER, required = false, min = 1, description = D_FROM) Integer from,
            @Input(name = "to_paragraph", type = OoaType.NUMBER, required = false, min = 1, description = D_TO) Integer to,
            @Input(name = "page", type = OoaType.NUMBER, required = false, min = 1, description = "Only format text on this 1-based page of the body.") Integer page,
            @Input(name = "bookmark", type = OoaType.STRING, required = false, description = "Only format text in the paragraphs a bookmark covers.") String bookmark) {
        if (text == null || text.isEmpty()) throw new ActionException("WORD.EMPTY_FIND", "Text to format is empty", "Give the text to format.");
        RunFormat f = new RunFormat(bold, italic, underline, size, hexColour(colour), font, highlight, strike);
        List<Hit> hs = areaHits(s(ctx, session).doc, searchPattern(text, matchCase, wholeWord), occurrence, from, to, page, bookmark);
        for (int i = hs.size() - 1; i >= 0; i--) {
            Hit h = hs.get(i);
            for (XWPFRun r : isolate(h.p(), h.start(), h.end())) f.apply(r);
        }
        return Map.of("count", BigDecimal.valueOf(hs.size()));
    }

    public Map<String, Object> saveAs(ActionContext ctx, String path, String format, String session) { return saveAs(ctx, path, format, session, true, null); }

    @Action(id = "save_as", name = "Save as", category = "Document", capabilities = "filesystem",
            description = "Save the document to a new .docx, .doc, .rtf or .odt file (.docx optionally password-protected) and continue the session on it, or export it as PDF or its text as a .txt file.",
            panel = "path, overwrite, format | password, session")
    public Map<String, Object> saveAs(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Target file path.") String path,
            @Input(name = "format", type = OoaType.STRING, required = false, defaultValue = "\"docx\"", enumValues = {"docx", "doc", "rtf", "odt", "pdf", "txt"},
                    description = "docx keeps the document; doc (Word 97-2003), rtf and odt are written with Microsoft Word (or LibreOffice) on the runner; pdf exports it the same way; txt writes the plain text (body, tables and headers). After pdf and txt the session stays on the previous file.") String format,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"word\"", description = "Session name.") String session,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "true", newStepDefault = "false", description = "Replace a file that already exists at the target path; off stops with WORD.EXISTS (the default for new steps).") boolean overwrite,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "Encrypt the new .docx file with this password; later saves keep it.") Object password) {
        DocSession d = s(ctx, session);
        Path target = ctx.resolvePath(path);
        String fmt = format == null || format.isBlank() ? "docx" : format.toLowerCase(Locale.ROOT);
        String targetExt = com.oneofficeautomation.packages.OfficeConvert.extension(target);
        if (fmt.equals("docx") && List.of("pdf", "doc", "rtf", "odt").contains(targetExt)) fmt = targetExt;
        if (!List.of("docx", "doc", "rtf", "odt", "txt", "pdf").contains(fmt)) throw new ActionException("WORD.BAD_FORMAT", "Unsupported format '" + format + "'", "Use docx, doc, rtf, odt, pdf or txt.");
        if (List.of("doc", "rtf", "odt").contains(fmt) && !targetExt.equals(fmt)) target = target.resolveSibling(target.getFileName() + "." + fmt);
        if (!overwrite && Files.exists(target)) throw new ActionException("WORD.EXISTS", "A file already exists at " + target, "Set overwrite to true or choose another path.");
        if (fmt.equals("pdf")) {
            // the converter opens an unencrypted copy of the document as it is now; the session stays on the docx
            Path tmp = null;
            try {
                tmp = Files.createTempFile("ooa-word-", ".docx");
                writeTo(d, tmp, null);
                if (target.getParent() != null) Files.createDirectories(target.getParent());
                com.oneofficeautomation.packages.OfficePdf.Method m = com.oneofficeautomation.packages.OfficePdf.convert(ctx, tmp, target, "word", "WORD", 600);
                ctx.info("Saved " + target + " as PDF (" + m.name().toLowerCase(Locale.ROOT).replace('_', ' ') + ")");
            } catch (IOException e) { throw new ActionException("WORD.SAVE_FAILED", "Cannot save " + target + ": " + e.getMessage(), "Check the folder is writable.", true);
            } finally { if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { } }
            return Map.of();
        }
        refuseReadOnly(d, target);
        if (fmt.equals("txt")) {
            try {
                if (target.getParent() != null) Files.createDirectories(target.getParent());
                @SuppressWarnings("resource")  // closing the extractor would close the session's document
                var ex = new org.apache.poi.xwpf.extractor.XWPFWordExtractor(d.doc);
                Files.writeString(target, ex.getText(), java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException e) { throw new ActionException("WORD.SAVE_FAILED", "Cannot save " + target + ": " + e.getMessage(), "Check the folder is writable.", true); }
            return Map.of();
        }
        String pw = OfficeCrypto.secret(password);
        String keep = pw != null ? pw : d.password;
        if (List.of("doc", "rtf", "odt").contains(fmt)) {
            if (pw != null) throw new ActionException("WORD.PASSWORD_NOT_SUPPORTED", "Passwords can be kept in .docx files only, not ." + fmt, "Save as .docx, or clear the password.");
            keep = null;
        }
        writeTo(ctx, d, target, keep);
        d.path = target;
        d.password = keep;
        d.readOnly = false;
        return Map.of();
    }
}
