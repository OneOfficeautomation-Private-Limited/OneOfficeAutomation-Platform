package com.oneofficeautomation.packages.office;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;
import com.oneofficeautomation.sdk.SecureString;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.AreaReference;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.xssf.usermodel.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Options added to the Excel actions. */
class ExcelPropertiesTest {
    private final ExcelPackage xl = new ExcelPackage();
    private Path dir;
    private ActionContext ctx;
    private static final SecureString PW = new SecureString("Open-Sesame-7", "vault:test");

    @BeforeEach void setUp() throws Exception {
        dir = Files.createTempDirectory("ooa-xl-props");
        ctx = OfficeTestSupport.ctx(dir);
        Object[][] data = {{"Name", "Amount", "Status"}, {"Acme", 300, "Open"}, {"Globex", 1200, "Closed"}, {"Initech", 50, "open"}, {"Umbrella", 800, "Open"}};
        try (XSSFWorkbook wb = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(dir.resolve("book.xlsx"))) {
            Sheet s = wb.createSheet("Data");
            for (int r = 0; r < data.length; r++) {
                Row row = s.createRow(r);
                for (int c = 0; c < data[r].length; c++) {
                    Object v = data[r][c];
                    if (v instanceof Number n) row.createCell(c).setCellValue(n.doubleValue()); else row.createCell(c).setCellValue((String) v);
                }
            }
            wb.createSheet("Notes").createRow(0).createCell(0).setCellValue("note");
            wb.write(out);
        }
        xl.open(ctx, "book.xlsx", "excel", false);
    }

    private ExcelPackage.WorkbookSession session() { return ctx.session("excel", ExcelPackage.WorkbookSession.class); }
    private Sheet data() { return session().wb.getSheet("Data"); }
    private Object val(String address) { return xl.getCell(ctx, address, "Data", "excel").get("value"); }
    private static int n(Object o) { return ((BigDecimal) o).intValue(); }
    private static String code(Runnable r) { return assertThrows(ActionException.class, r::run).code(); }
    @SuppressWarnings("unchecked") private static List<Object> rows(Map<String, Object> res) { return (List<Object>) ((Map<String, Object>) res.get("table")).get("rows"); }
    @SuppressWarnings("unchecked") private static List<Object> cols(Map<String, Object> res) { return (List<Object>) ((Map<String, Object>) res.get("table")).get("columns"); }

    @Test void openWithPasswordReadOnlySheetAndHeader() {
        xl.saveAs(ctx, "secret.xlsx", null, null, "excel", true, PW);
        xl.close(ctx, "excel");
        assertEquals("EXCEL.PASSWORD_REQUIRED", code(() -> xl.open(ctx, "secret.xlsx", "s", false)));
        assertEquals("EXCEL.WRONG_PASSWORD", code(() -> xl.open(ctx, "secret.xlsx", "s", false, null, false, new SecureString("nope", "x"), true)));
        xl.open(ctx, "secret.xlsx", "s", false, "Notes", true, PW, false);
        assertEquals("Notes", xl.currentSheet(ctx, "s").get("name"));
        // header=false at open: get_all_cells without its own header input treats row 1 as data
        assertEquals(List.of("Column1"), cols(xl.getAllCells(ctx, "Notes", (Boolean) null, "s", "value", true, false)));
        assertEquals(List.of("Name", "Amount", "Status"), cols(xl.getAllCells(ctx, "Data", Boolean.TRUE, "s", "value", true, false)));
        assertEquals("EXCEL.READ_ONLY", code(() -> xl.save(ctx, null, "s")));
        assertEquals("EXCEL.READ_ONLY", code(() -> xl.close(ctx, "s", true)));
        xl.saveAs(ctx, "copy.xlsx", null, null, "s", true, null);  // a read-only session may save elsewhere and keeps the password
        xl.close(ctx, "s");
        assertEquals("EXCEL.PASSWORD_REQUIRED", code(() -> xl.open(ctx, "copy.xlsx", "c", false)));
        xl.open(ctx, "copy.xlsx", "c", false, null, false, PW, true);
        assertEquals("Acme", xl.getCell(ctx, "A2", "Data", "c").get("value"));
        xl.save(ctx, null, "c");  // re-encrypted with the open password
        xl.close(ctx, "c");
        assertEquals("EXCEL.PASSWORD_REQUIRED", code(() -> xl.open(ctx, "copy.xlsx", "c", false)));
    }

    @Test void createWorkbookSaveAsOverwriteAndCloseWithSave() {
        xl.createWorkbook(ctx, "new.xlsx", "Report", false, "n");
        assertTrue(Files.exists(dir.resolve("new.xlsx")));
        assertEquals(List.of("Report"), xl.getSheetNames(ctx, "n").get("names"));
        assertEquals("EXCEL.EXISTS", code(() -> xl.createWorkbook(ctx, "new.xlsx", "X", false, "m")));
        xl.setCell(ctx, "A1", "hello", null, "n");
        xl.close(ctx, "n", true);
        xl.open(ctx, "new.xlsx", "n", false);
        assertEquals("hello", xl.getCell(ctx, "A1", null, "n").get("value"));
        assertEquals("EXCEL.EXISTS", code(() -> xl.saveAs(ctx, "new.xlsx", null, null, "excel", false, null)));
    }

    @Test void activeCellReadAsTextAndNavigation() {
        CellStyle money = session().wb.createCellStyle();
        money.setDataFormat(session().wb.createDataFormat().getFormat("#,##0.00"));
        data().getRow(2).getCell(1).setCellStyle(money);
        assertEquals("1,200.00", xl.getCell(ctx, "B3", "Data", "excel", "text").get("value"));
        assertEquals(0, ((BigDecimal) xl.getCell(ctx, "B3", "Data", "excel", "value").get("value")).compareTo(BigDecimal.valueOf(1200)));
        xl.goToCell(ctx, "B2", "Data", "excel");
        assertEquals(300, n(xl.getCell(ctx, null, "Data", "excel", "value").get("value")));
        xl.setCell(ctx, null, 301, "Data", "excel");
        assertEquals(301, n(val("B2")));
        assertEquals("C2", xl.goToCell(ctx, null, "Data", "excel", "right").get("cell"));
        assertEquals("C5", xl.goToCell(ctx, null, "Data", "excel", "column_end").get("cell"));
        assertEquals("A5", xl.goToCell(ctx, null, "Data", "excel", "row_start").get("cell"));
        assertEquals("C5", xl.goToCell(ctx, null, "Data", "excel", "row_end").get("cell"));
        assertEquals("C1", xl.goToCell(ctx, null, "Data", "excel", "column_start").get("cell"));
        assertEquals("EXCEL.BAD_MOVE", code(() -> xl.goToCell(ctx, null, "Data", "excel", "up")));
        assertEquals("A6", xl.goToNextEmptyCell(ctx, "A1", "down", "Data", "excel").get("cell"));
        assertEquals("A6", xl.goToCell(ctx, null, "Data", "excel", "none").get("cell"));  // go_to_next_empty_cell made it active
        assertEquals("D3", xl.findNextEmptyCell(ctx, "A3", "right", "Data", "excel").get("cell"));
        assertEquals("EXCEL.NO_EMPTY_CELL", code(() -> xl.findNextEmptyCell(ctx, "A3", "up", "Data", "excel")));
        assertEquals("EXCEL.NO_EMPTY_CELL", code(() -> xl.findNextEmptyCell(ctx, "C3", "left", "Data", "excel")));
    }

    @Test void readOptionsForTablesRowsAndColumns() {
        data().getRow(2).setZeroHeight(true);   // hide Globex
        data().setColumnHidden(2, true);         // hide Status
        List<Object> visible = rows(xl.getAllCells(ctx, "Data", Boolean.TRUE, "excel", "value", false, false));
        assertEquals(3, visible.size());
        assertEquals(2, ((List<?>) visible.get(0)).size());
        data().setColumnHidden(2, false);
        data().getRow(2).setZeroHeight(false);
        data().removeRow(data().getRow(3));      // a blank row inside the data
        assertEquals(3, rows(xl.getAllCells(ctx, "Data", Boolean.TRUE, "excel", "value", true, false)).size());
        assertEquals(4, rows(xl.getAllCells(ctx, "Data", Boolean.TRUE, "excel", "value", true, true)).size());
        assertEquals(List.of("Name", "Amount"), ((List<?>) rows(xl.getRange(ctx, "A1:B2", Boolean.FALSE, "Data", "excel", "text")).get(0)));
        assertEquals(Arrays.asList("Acme", "Globex"), xl.readColumn(ctx, "A", 2, "Data", "excel", 3, "value", null).get("values"));
        assertEquals(Arrays.asList("Acme", "Globex", null), xl.readColumn(ctx, "A", 2, "Data", "excel", 4, "value", null).get("values"));
        assertEquals(Arrays.asList("Acme", "300", "Open", null), xl.readRow(ctx, 2, "A", "Data", "excel", "D", "text").get("values"));
        assertEquals(4, n(xl.rowCount(ctx, "Data", "excel", "non_empty").get("count")));
        assertEquals(5, n(xl.rowCount(ctx, "Data", "excel", "all").get("count")));
    }

    @Test void findAndReplaceOptions() {
        data().getRow(1).createCell(3).setCellFormula("B2*2");
        data().getRow(2).createCell(3).setCellFormula("B3*2");
        Map<String, Object> r = xl.find(ctx, "open", false, "Data", "excel", null, true, "values", "rows");
        assertEquals(List.of("C2", "C4", "C5"), r.get("cells"));
        assertEquals("C2", r.get("first_cell"));
        assertEquals(List.of("C2", "C5"), xl.find(ctx, "Open", true, "Data", "excel", null, true, "values", "rows").get("cells"));
        assertEquals(List.of("C4", "C5"), xl.find(ctx, "open", false, "Data", "excel", "A4:D5", false, "values", "rows").get("cells"));
        assertEquals(List.of("D2", "D3"), xl.find(ctx, "*2", false, "Data", "excel", null, false, "formulas", "rows").get("cells"));
        assertEquals(List.of("A1", "A2", "B1"), xl.find(ctx, "a", false, "Data", "excel", "A1:B2", false, "values", "columns").get("cells"));
        assertEquals(0, n(xl.find(ctx, "nothing", false, "Data", "excel", null, false, "values", "rows").get("count")));

        Map<String, Object> rep = xl.replace(ctx, "Open", "Active", null, true, false, "Data", "excel", "values", "columns", true);
        assertEquals(List.of("C2"), rep.get("cells"));
        assertEquals("Open", val("C5"));
        rep = xl.replace(ctx, "B", "A", "D2:D3", true, false, "Data", "excel", "formulas", "rows", false);
        assertEquals(2, n(rep.get("count")));
        assertEquals("A2*2", data().getRow(1).getCell(3).getCellFormula());
    }

    @Test void sheetsByIndexPositionAndHiddenCounts() {
        xl.addSheet(ctx, "First", true, "excel", 1, true);
        assertEquals(List.of("First", "Data", "Notes"), xl.getSheetNames(ctx, "excel").get("names"));
        assertEquals("First", xl.currentSheet(ctx, "excel").get("name"));
        xl.switchSheet(ctx, null, "excel", 2);
        assertEquals("Data", xl.currentSheet(ctx, "excel").get("name"));
        xl.renameSheet(ctx, null, "Memo", "excel", 3);
        xl.hideSheet(ctx, null, "excel", 3);
        assertEquals(List.of("First", "Data"), xl.getSheetNames(ctx, "excel", false).get("names"));
        assertEquals(2, n(xl.sheetCount(ctx, "excel", false).get("count")));
        assertEquals(3, n(xl.sheetCount(ctx, "excel", true).get("count")));
        xl.unhideSheet(ctx, null, "excel", 3);
        xl.deleteSheet(ctx, null, "excel", 1);
        assertEquals(List.of("Data", "Memo"), xl.getSheetNames(ctx, "excel").get("names"));
        assertEquals("EXCEL.NO_SHEET", code(() -> xl.switchSheet(ctx, null, "excel", 9)));
        assertEquals("EXCEL.NO_SHEET", code(() -> xl.deleteSheet(ctx, null, "excel", null)));
    }

    @Test void deleteEntireRowsAndColumnsAndTableRange() {
        xl.deleteCells(ctx, "B3", "entire_row", "Data", "excel");
        assertEquals("Initech", val("A3"));
        xl.deleteCells(ctx, "B1:B2", "entire_column", "Data", "excel");
        assertEquals("Status", val("B1"));
        XSSFTable t = ((XSSFSheet) data()).createTable(new AreaReference("A1:B4", SpreadsheetVersion.EXCEL2007));
        t.setName("Orders");
        t.setDisplayName("Orders");
        assertEquals("A1:B4", xl.getTableRange(ctx, null, "excel", "Orders", true).get("range"));
        assertEquals("A2:B4", xl.getTableRange(ctx, null, "excel", "Orders", false).get("range"));
    }

    /** Gap: Get table range includes pivot tables, and finds a pivot table by name. */
    @Test void tableRangeIncludesPivotTables() throws Exception {
        XSSFSheet sh = (XSSFSheet) data();
        XSSFPivotTable pt = sh.createPivotTable(new AreaReference("A1:C5", SpreadsheetVersion.EXCEL2007), new org.apache.poi.ss.util.CellReference("F8"));
        pt.addRowLabel(2);
        pt.addColumnLabel(org.apache.poi.ss.usermodel.DataConsolidateFunction.SUM, 1);
        pt.getCTPivotTableDefinition().setName("StatusTotals");
        pt.getCTPivotTableDefinition().getLocation().setRef("F8:G11");
        assertEquals("A1:G11", xl.getTableRange(ctx, "Data", "excel", null, true, true).get("range"));
        assertEquals("A1:C5", xl.getTableRange(ctx, "Data", "excel", null, true, false).get("range"), "without pivot tables");
        Map<String, Object> p = xl.getTableRange(ctx, null, "excel", "statustotals", true, true);
        assertEquals("F8:G11", p.get("range"));
        assertEquals(4, n(p.get("rows")));
        // a report filter adds its rows above the location
        pt.addReportFilter(0);
        assertEquals("F6:G11", xl.getTableRange(ctx, null, "excel", "StatusTotals", true, true).get("range"));
        // a pivot on its own sheet
        XSSFSheet other = (XSSFSheet) session().wb.createSheet("Pivot");
        XSSFPivotTable p2 = other.createPivotTable(new AreaReference("Data!A1:C5", SpreadsheetVersion.EXCEL2007), new org.apache.poi.ss.util.CellReference("B3"), sh);
        p2.addRowLabel(0);
        p2.getCTPivotTableDefinition().getLocation().setRef("B3:C9");
        assertEquals("B3:C9", xl.getTableRange(ctx, "Pivot", "excel").get("range"));
        assertEquals("EXCEL.NO_TABLE", code(() -> xl.getTableRange(ctx, null, "excel", "NoSuchPivot", true, true)));
    }

    @Test void colourProtectionSortFilter() {
        xl.setCellColor(ctx, "A1", "#FFC000", "fill", "Data", "excel");
        assertEquals("255,192,0", xl.getCellColor(ctx, "A1", "fill", "Data", "excel", "rgb").get("color"));
        xl.goToCell(ctx, "A1", "Data", "excel");
        assertEquals("#FFC000", xl.getCellColor(ctx, null, "fill", "Data", "excel", "hex").get("color"));

        xl.protectWorkbook(ctx, "pw", "excel", false, true);
        XSSFWorkbook wb = (XSSFWorkbook) session().wb;
        assertTrue(wb.isWindowsLocked());
        assertFalse(wb.isStructureLocked());
        assertEquals("EXCEL.NOTHING_TO_LOCK", code(() -> xl.protectWorkbook(ctx, "pw", "excel", false, false)));
        xl.unprotectWorkbook(ctx, "pw", "excel");
        assertFalse(wb.isWindowsLocked());

        xl.protectSheet(ctx, "pw", "Data", "excel", true, true, true, false, false, false, false, true, false, true, true);
        XSSFSheet s = (XSSFSheet) data();
        assertTrue(s.isSheetLocked());
        assertFalse(s.isFormatCellsLocked());
        assertTrue(s.isFormatColumnsLocked());
        assertFalse(s.isDeleteRowsLocked());
        assertFalse(s.isSortLocked());
        assertFalse(s.isAutoFilterLocked());
        assertTrue(s.isInsertRowsLocked());
        xl.unprotectSheet(ctx, "pw", "Data", "excel");

        data().getRow(4).getCell(2).setCellValue("Closed");  // Umbrella closed: two Closed rows to order by name
        xl.sortRange(ctx, "Status", false, null, null, "Data", "excel", "Name", true);
        assertEquals(List.of("Umbrella", "Globex", "Initech", "Acme"), xl.readColumn(ctx, "A", 2, "Data", "excel").get("values"));

        Map<String, Object> f = xl.filter(ctx, "Amount", "between", 100, false, null, "Data", "excel", 900, true);
        assertEquals(2, n(f.get("count")));
        assertTrue(data().getRow(2).getZeroHeight() || data().getRow(4).getZeroHeight());
        int hidden = 0;
        for (int r = 1; r <= 4; r++) if (data().getRow(r).getZeroHeight()) hidden++;
        assertEquals(2, hidden);
        assertEquals(3, n(xl.filter(ctx, "Name", "not_contains", "BREL", false, null, "Data", "excel", null, false).get("count")));
        assertEquals("EXCEL.BAD_FILTER", code(() -> xl.filter(ctx, "Amount", "between", 1, false, null, "Data", "excel", null, false)));
    }

    /** RU-047, RU-048, RU-049: make links, name them as written, change them by their real name, and break them for good. */
    @Test void addLinkRealNamesAndBreakClearsTheList() throws Exception {
        assertEquals(1, n(xl.addLink(ctx, "Prices 2025.xlsx", "excel").get("number")));
        assertEquals(2, n(xl.addLink(ctx, "Rates.xlsx", "excel").get("number")));
        assertEquals(1, n(xl.addLink(ctx, "prices 2025.xlsx", "excel").get("number")), "linked already");
        xl.setFormula(ctx, "F2", "='[Prices 2025.xlsx]Prices'!B2", "Data", "excel");
        xl.setFormula(ctx, "G2", "=[Rates.xlsx]R!A1*2", "Data", "excel");
        assertEquals("EXCEL.NOT_LINKED", code(() -> xl.setFormula(ctx, "H2", "=[Other.xlsx]S!A1", "Data", "excel")));
        assertEquals(List.of("Prices 2025.xlsx", "Rates.xlsx"), xl.getLinks(ctx, "excel").get("links"));

        // both links survive saving (the library alone keeps only one)
        xl.saveAs(ctx, "linked.xlsx", null, null, "excel", true, null);
        xl.close(ctx, "excel");
        xl.open(ctx, "linked.xlsx", "excel", false);
        assertEquals(List.of("Prices 2025.xlsx", "Rates.xlsx"), xl.getLinks(ctx, "excel").get("links"));
        assertEquals(1, n(xl.changeLink(ctx, "Prices 2025.xlsx", "Prices 2026.xlsx", "excel").get("count")));
        assertEquals(List.of("Prices 2026.xlsx", "Rates.xlsx"), xl.getLinks(ctx, "excel").get("links"));

        assertEquals(1, n(xl.breakLinks(ctx, "excel", "Prices 2026.xlsx").get("count")));
        assertEquals(List.of("Rates.xlsx"), xl.getLinks(ctx, "excel").get("links"), "a link nothing uses is gone");
        assertEquals(1, n(xl.breakLinks(ctx, "excel").get("count")));
        assertEquals(List.of(), xl.getLinks(ctx, "excel").get("links"));
        xl.saveAs(ctx, "unlinked.xlsx", null, null, "excel", true, null);
        xl.close(ctx, "excel");
        xl.open(ctx, "unlinked.xlsx", "excel", false);
        assertEquals(List.of(), xl.getLinks(ctx, "excel").get("links"), "and stays gone in the saved file");
    }

    @Test void linkNamesAndNumbers() {
        assertEquals("Prices 2025.xlsx", WorkbookLinks.display("Prices%202025.xlsx"));
        assertEquals("a+b.xlsx", WorkbookLinks.display("a+b.xlsx"));
        assertEquals("file:///C:/data/Prices%202025.xlsx", WorkbookLinks.stored("C:\\data\\Prices 2025.xlsx"));
        assertEquals("C:/data/Prices 2025.xlsx", WorkbookLinks.display("file:///C:/data/Prices%202025.xlsx"));
        assertEquals("Prices%202025.xlsx", WorkbookLinks.stored("Prices 2025.xlsx"), "a file name alone stays as it is");
        assertEquals("[1]S!A1+[2]T!B2", WorkbookLinks.renumber("[1]S!A1+[3]T!B2", 2));
        // review: table columns named with numbers are not link numbers
        assertEquals("SUM(Sales[2024])+'[1]My sheet'!A1+[1]!Rate+Sales[[#Headers],[2025]]+Sales[@[2026]]",
            WorkbookLinks.renumber("SUM(Sales[2024])+'[2]My sheet'!A1+[2]!Rate+Sales[[#Headers],[2025]]+Sales[@[2026]]", 1));
        assertEquals("Sales[[2]:[3]]", WorkbookLinks.renumber("Sales[[2]:[3]]", 1));
    }

    /** Review of RU-047: network shares and .. are refused; a full path is kept as file:/// and formulas still find it. */
    @Test void linkTargetsAreCheckedAndFullPathsKept() throws Exception {
        assertEquals("EXCEL.BAD_LINK", code(() -> xl.addLink(ctx, "\\\\server\\share\\Prices.xlsx", "excel")));
        assertEquals("EXCEL.BAD_LINK", code(() -> xl.addLink(ctx, "//server/share/Prices.xlsx", "excel")));
        assertEquals("EXCEL.BAD_LINK", code(() -> xl.addLink(ctx, "../other/Prices.xlsx", "excel")));
        assertEquals(List.of(), xl.getLinks(ctx, "excel").get("links"), "nothing was linked");
        Path full = dir.resolve("Prices 2025.xlsx").toAbsolutePath();
        try (XSSFWorkbook other = new XSSFWorkbook(); OutputStream o = Files.newOutputStream(full)) {
            other.createSheet("P").createRow(0).createCell(0).setCellValue(7);
            other.write(o);
        }
        assertEquals(1, n(xl.addLink(ctx, full.toString(), "excel").get("number")));
        XSSFWorkbook wb = (XSSFWorkbook) session().wb;
        assertTrue(wb.getExternalLinksTable().get(0).getLinkedFileName().startsWith("file:///"), wb.getExternalLinksTable().get(0).getLinkedFileName());
        assertEquals(List.of(full.toString().replace('\\', '/')), xl.getLinks(ctx, "excel").get("links"));
        xl.setFormula(ctx, "F2", "='[Prices 2025.xlsx]P'!A1*2", "Data", "excel");
        assertTrue(((org.apache.poi.xssf.usermodel.XSSFCell) data().getRow(1).getCell(5)).getCTCell().getF().getStringValue().contains("[1]"));
    }

    /** Review of RU-049: breaking a link leaves a table reference with a number for a column name as it was. */
    @Test void breakingALinkKeepsTableColumnNumbers() throws Exception {
        assertEquals(1, n(xl.addLink(ctx, "Old.xlsx", "excel").get("number")));
        assertEquals(2, n(xl.addLink(ctx, "Rates.xlsx", "excel").get("number")));
        xl.setFormula(ctx, "G2", "=[Rates.xlsx]R!A1*2", "Data", "excel");
        org.apache.poi.xssf.usermodel.XSSFCell c = (org.apache.poi.xssf.usermodel.XSSFCell) data().getRow(1).getCell(6);
        // as the spreadsheet program writes it: a table column named 2 next to link 2 by number
        c.getCTCell().getF().setStringValue("SUM(Sales[2])+[2]R!A1*2");
        assertEquals(0, n(xl.breakLinks(ctx, "excel", "Old.xlsx").get("count")), "no formula used Old.xlsx; the unused link goes");
        assertEquals("SUM(Sales[2])+[1]R!A1*2", c.getCTCell().getF().getStringValue());
        assertEquals(List.of("Rates.xlsx"), xl.getLinks(ctx, "excel").get("links"));
    }

    /** RU-050 and RU-052: fill counts both ways; a blank cell at a row's end is not a column. */
    @Test void fillCountAndNoEmptyExtraColumn() {
        Map<String, Object> f = xl.fillRange(ctx, "B2:B5", "down", "Data", "excel");
        assertEquals(3, n(f.get("count")));
        assertEquals(4, n(f.get("range_cells")));
        data().getRow(1).createCell(3, CellType.BLANK);   // a blank cell after the last column, as Excel leaves after a clear
        data().getRow(2).createCell(3).setCellValue("");
        List<Object> recs = new ArrayList<>();
        xl.rows(ctx, "Data", null, true, "excel", "value", true).forEach(recs::add);
        assertEquals(Set.of("Name", "Amount", "Status"), ((Map<?, ?>) recs.get(0)).keySet(), String.valueOf(recs.get(0)));
        // a value further right in one row keeps that column for every row
        data().getRow(3).createCell(4).setCellValue("note");
        Map<String, Object> all = xl.getAllCells(ctx, "Data", true, "excel");
        assertEquals(List.of("Name", "Amount", "Status", "Column4", "Column5"), ((Map<?, ?>) all.get("table")).get("columns"));
    }

    @Test void breakOneLinkAndChangeLink() throws Exception {
        try (XSSFWorkbook other = new XSSFWorkbook(); OutputStream o = Files.newOutputStream(dir.resolve("prices.xlsx"))) {
            other.createSheet("P").createRow(0).createCell(0).setCellValue(5);
            other.write(o);
        }
        XSSFWorkbook wb = (XSSFWorkbook) session().wb;
        try (XSSFWorkbook other = new XSSFWorkbook(Files.newInputStream(dir.resolve("prices.xlsx")))) {
            wb.linkExternalWorkbook("prices.xlsx", other);
            Cell c = data().getRow(1).createCell(5);
            c.setCellFormula("[prices.xlsx]P!A1");
            wb.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(c);
        }
        assertEquals(List.of("prices.xlsx"), xl.getLinks(ctx, "excel").get("links"));
        assertEquals(1, n(xl.changeLink(ctx, "prices.xlsx", "C:/data/prices-2026.xlsx", "excel").get("count")));
        assertEquals(List.of("C:/data/prices-2026.xlsx"), xl.getLinks(ctx, "excel").get("links"));
        assertEquals("EXCEL.NO_LINK", code(() -> xl.changeLink(ctx, "missing.xlsx", "x.xlsx", "excel")));
        assertEquals(0, n(xl.breakLinks(ctx, "excel", "other.xlsx").get("count")));
        assertEquals(1, n(xl.breakLinks(ctx, "excel", "prices-2026.xlsx").get("count")));
        assertEquals(CellType.NUMERIC, data().getRow(1).getCell(5).getCellType());
    }
}
