package com.oneofficeautomation.packages.office;

import org.apache.poi.ooxml.POIXMLDocumentPart;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.model.ExternalLinksTable;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTDefinedName;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTExternalReference;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTExternalReferences;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Links from a workbook to other workbooks (RU-047, RU-048, RU-049). The file keeps each linked workbook's name as a
 * relationship target, which is URL-encoded ("Prices%202025.xlsx"); people see and type the real name. Formulas refer to
 * a link by its number in the file ([1]) or, when written here, by the name in square brackets.
 */
final class WorkbookLinks {
    private WorkbookLinks() {}

    private static final Pattern MARKER = Pattern.compile("\\[(\\d+)\\]");
    /**
     * Review of RU-049: [n] as an external reference, [1]Sheet!A1, '[1]My sheet'!A1 or [1]!Name: not after a name or a
     * bracket (Sales[2024], Sales[[#Headers],[2024]] are table references) and followed by a sheet name or !.
     */
    static final Pattern EXTERNAL = Pattern.compile("(?<![\\p{L}\\p{N}_.\\]\\[@#])\\[(\\d+)\\](?=[!\\p{L}\\p{N}_.'])");
    private static final Pattern BOOK = Pattern.compile("\\[([^\\]]+)\\]");

    /** RU-048: the name as people write it: %20 and the like decoded; a + stays a +. */
    static String display(String stored) {
        if (stored != null && stored.regionMatches(true, 0, "file:///", 0, 8)) stored = stored.substring(stored.length() > 9 && stored.charAt(9) == ':' ? 8 : 7);
        else if (stored != null && stored.regionMatches(true, 0, "file://", 0, 7)) stored = stored.substring(7);
        if (stored == null || stored.indexOf('%') < 0) return stored;
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i = 0; i < stored.length(); ) {
            char c = stored.charAt(i);
            if (c == '%' && i + 2 < stored.length() && hex(stored.charAt(i + 1)) >= 0 && hex(stored.charAt(i + 2)) >= 0) {
                b.write(hex(stored.charAt(i + 1)) * 16 + hex(stored.charAt(i + 2)));
                i += 3;
            } else {
                byte[] u = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                b.write(u, 0, u.length);
                i++;
            }
        }
        return b.toString(StandardCharsets.UTF_8);
    }

    private static int hex(char c) { return Character.digit(c, 16); }

    /** The name as the file keeps it: a valid relationship target (spaces and other characters %-encoded, \ as /). */
    static String stored(String name) {
        String n = name.strip().replace('\\', '/');
        // review: an absolute path is kept as a file:/// address, the form the spreadsheet program writes
        String prefix = n.matches("^[A-Za-z]:/.*") ? "file:///" : n.startsWith("/") ? "file://" : "";
        StringBuilder sb = new StringBuilder(prefix);
        for (byte x : n.getBytes(StandardCharsets.UTF_8)) {
            int c = x & 0xff;
            if (c < 0x80 && (Character.isLetterOrDigit(c) || "-._~/:@!$&'()*+,;=".indexOf(c) >= 0)) sb.append((char) c);
            else sb.append('%').append(String.format("%02X", c));
        }
        return sb.toString();
    }

    /**
     * Review of RU-047: a link target the spreadsheet program can follow: a file name (next to this workbook) or an
     * absolute path; a network share (\\\\server or //server) or a path that climbs out with .. is refused.
     */
    static void checkTarget(String name) {
        String n = name.strip().replace('\\', '/');
        if (n.startsWith("//"))
            throw new com.oneofficeautomation.sdk.ActionException("EXCEL.BAD_LINK", "A link to a network share (" + name.strip() + ") is not made",
                    "Copy the workbook to a drive of this computer, or map the share to a drive letter, and link that path.");
        for (String part : n.split("/")) if (part.equals(".."))
            throw new com.oneofficeautomation.sdk.ActionException("EXCEL.BAD_LINK", "The link '" + name.strip() + "' climbs out of the folder with ..",
                    "Give the workbook's file name when it is in the same folder, or its full path such as C:/data/Prices.xlsx.");
    }

    /** True when a linked name (stored or shown) refers to the wanted path or file name; file names compare without case. */
    static boolean same(String linked, String wanted) {
        String a = display(linked).replace('\\', '/'), b = display(wanted).replace('\\', '/').strip();
        if (a.equalsIgnoreCase(b)) return true;
        return a.substring(a.lastIndexOf('/') + 1).equalsIgnoreCase(b.substring(b.lastIndexOf('/') + 1));
    }

    /** The 0-based position of the link to this workbook, or -1. */
    static int find(XSSFWorkbook wb, String name) {
        List<ExternalLinksTable> ts = wb.getExternalLinksTable();
        for (int i = 0; i < ts.size(); i++) if (same(ts.get(i).getLinkedFileName(), name)) return i;
        return -1;
    }

    /**
     * RU-047: links the workbook (if it is not linked yet) and returns its 1-based number. The library's own call adds a
     * second externalReferences element for a second link, which Excel and the library then read as one link only, so
     * the earlier references are moved into the new element.
     */
    static int add(XSSFWorkbook wb, String name, org.apache.poi.ss.usermodel.Workbook values) {
        int at = find(wb, name);
        if (at >= 0) return at + 1;
        List<String> ids = new ArrayList<>();
        if (wb.getCTWorkbook().isSetExternalReferences()) {
            for (CTExternalReference r : wb.getCTWorkbook().getExternalReferences().getExternalReferenceArray()) ids.add(r.getId());
            wb.getCTWorkbook().unsetExternalReferences();
        }
        // values: the linked workbook, read now, for working out formulas before saving; the library needs one
        wb.linkExternalWorkbook(stored(name), values != null ? values : new XSSFWorkbook());
        CTExternalReferences refs = wb.getCTWorkbook().getExternalReferences();
        for (int i = 0; i < ids.size(); i++) refs.insertNewExternalReference(i).setId(ids.get(i));
        return wb.getExternalLinksTable().size();
    }

    /** True when a formula or a defined name still refers to the link at this 0-based position. */
    static boolean inUse(XSSFWorkbook wb, int index) {
        String number = String.valueOf(index + 1), name = wb.getExternalLinksTable().get(index).getLinkedFileName();
        for (String f : formulas(wb)) {
            Matcher e = EXTERNAL.matcher(f);
            while (e.find()) if (e.group(1).equals(number)) return true;
            Matcher m = BOOK.matcher(f);
            while (m.find()) if (same(m.group(1), name)) return true;
        }
        return false;
    }

    private static List<String> formulas(XSSFWorkbook wb) {
        List<String> out = new ArrayList<>();
        for (int s = 0; s < wb.getNumberOfSheets(); s++) for (Row r : wb.getSheetAt(s)) for (Cell c : r)
            if (c instanceof XSSFCell x && x.getCTCell().isSetF()) out.add(x.getCTCell().getF().getStringValue());
        if (wb.getCTWorkbook().isSetDefinedNames()) for (CTDefinedName n : wb.getCTWorkbook().getDefinedNames().getDefinedNameArray()) out.add(n.getStringValue());
        return out;
    }

    /**
     * RU-049: takes the link at this 0-based position out of the file (its part, its relationship and its reference),
     * and moves the numbers of the links after it down by one in formulas and defined names.
     */
    static void remove(XSSFWorkbook wb, int index) {
        ExternalLinksTable t = wb.getExternalLinksTable().get(index);
        String relId = wb.getRelationId(t);
        try {
            java.lang.reflect.Method m = POIXMLDocumentPart.class.getDeclaredMethod("removeRelation", POIXMLDocumentPart.class, boolean.class);
            m.setAccessible(true);
            m.invoke(wb, t, true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("cannot take the link out of the file: " + e.getMessage(), e);
        }
        wb.getExternalLinksTable().remove(index);
        if (wb.getCTWorkbook().isSetExternalReferences()) {
            CTExternalReferences refs = wb.getCTWorkbook().getExternalReferences();
            for (int i = refs.sizeOfExternalReferenceArray() - 1; i >= 0; i--) if (refs.getExternalReferenceArray(i).getId().equals(relId)) refs.removeExternalReference(i);
            if (refs.sizeOfExternalReferenceArray() == 0) wb.getCTWorkbook().unsetExternalReferences();
        }
        int removed = index + 1;
        for (int s = 0; s < wb.getNumberOfSheets(); s++) for (Row r : wb.getSheetAt(s)) for (Cell c : r)
            if (c instanceof XSSFCell x && x.getCTCell().isSetF()) {
                String f = x.getCTCell().getF().getStringValue(), g = renumber(f, removed);
                if (!g.equals(f)) x.getCTCell().getF().setStringValue(g);
            }
        if (wb.getCTWorkbook().isSetDefinedNames()) for (CTDefinedName n : wb.getCTWorkbook().getDefinedNames().getDefinedNameArray()) {
            String f = n.getStringValue(), g = renumber(f, removed);
            if (!g.equals(f)) n.setStringValue(g);
        }
    }

    static String renumber(String formula, int removed) {
        if (formula == null) return null;
        Matcher m = EXTERNAL.matcher(formula);   // only external references, never a table's [2024] column
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            int k = Integer.parseInt(m.group(1));
            m.appendReplacement(sb, k > removed ? "[" + (k - 1) + "]" : m.group());
        }
        return m.appendTail(sb).toString();
    }

    /** RU-048: [Prices 2025.xlsx] in a formula, as people type it, becomes the name the file keeps, so the formula reads. */
    static String withStoredNames(XSSFWorkbook wb, String formula) {
        Matcher m = BOOK.matcher(formula);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            int at = MARKER.matcher(m.group()).matches() ? -1 : find(wb, m.group(1));
            String linked = at < 0 ? null : wb.getExternalLinksTable().get(at).getLinkedFileName();
            // a path (file:///C:/...) cannot stand in square brackets in a formula: the link's number stands for it
            String rep = at < 0 ? m.group() : "[" + (linked.contains(":") || linked.contains("/") ? String.valueOf(at + 1) : linked) + "]";
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        return m.appendTail(sb).toString();
    }
}
