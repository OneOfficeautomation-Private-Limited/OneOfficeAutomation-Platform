package com.oneofficeautomation.packages.office;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.*;

import static org.junit.jupiter.api.Assertions.*;

/** A file that does not open is described by what it is, not by the library's inner words. */
class OfficeFileTest {
    @Test void theReasonIsInPlainWords() throws Exception {
        Path dir = Files.createTempDirectory("ooa-office-file");
        Path book = dir.resolve("a.pptx"), doc = dir.resolve("b.xlsx"), deck = dir.resolve("c.docx"), text = Files.writeString(dir.resolve("d.docx"), "hello"), empty = Files.createFile(dir.resolve("e.xlsx"));
        try (var w = new XSSFWorkbook(); var o = Files.newOutputStream(book)) { w.createSheet("S"); w.write(o); }
        try (var w = new XWPFDocument(); var o = Files.newOutputStream(doc)) { w.write(o); }
        try (var w = new XMLSlideShow(); var o = Files.newOutputStream(deck)) { w.write(o); }
        Exception raw = new RuntimeException("org.apache.xmlbeans.XmlException: Element workbook@http://schemas");
        assertEquals("Cannot open " + book + ": it is an Excel workbook, not a PowerPoint presentation", OfficeFile.cannotOpen("", book, raw, OfficeFile.SLIDES));
        assertEquals("Cannot open template " + doc + ": it is a Word document, not an Excel workbook", OfficeFile.cannotOpen("template ", doc, raw, OfficeFile.WORKBOOK));
        assertTrue(OfficeFile.cannotOpen("", deck, raw, OfficeFile.DOCUMENT).endsWith("it is a PowerPoint presentation, not a Word document"));
        assertTrue(OfficeFile.cannotOpen("", text, raw, OfficeFile.DOCUMENT).endsWith("it is not a Word document, or it is damaged"));
        assertTrue(OfficeFile.cannotOpen("", empty, raw, OfficeFile.WORKBOOK).endsWith("it is empty"));
        assertTrue(OfficeFile.cannotOpen("", book, raw, OfficeFile.WORKBOOK).endsWith("it is damaged"));
        assertTrue(OfficeFile.cannotOpen("", book, new FileSystemException(book.toString(), null, "The process cannot access the file"), OfficeFile.WORKBOOK).endsWith("another program has it open"));
        assertTrue(OfficeFile.cannotOpen("", dir, new IOException("x"), OfficeFile.WORKBOOK).endsWith("it is a folder"));
    }

    @Test void theCommandsUseIt() throws Exception {
        Path dir = Files.createTempDirectory("ooa-office-file");
        var ctx = OfficeTestSupport.ctx(dir);
        try (var w = new XSSFWorkbook(); var o = Files.newOutputStream(dir.resolve("a.pptx"))) { w.createSheet("S"); w.write(o); }
        var e = assertThrows(com.oneofficeautomation.sdk.ActionException.class, () -> new PowerPointPackage().open(ctx, "a.pptx", false, "p"));
        assertEquals("PPT.OPEN_FAILED", e.code());
        assertTrue(e.getMessage().endsWith("it is an Excel workbook, not a PowerPoint presentation"), e.getMessage());
    }
}
