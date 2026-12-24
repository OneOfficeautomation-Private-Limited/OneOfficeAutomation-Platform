package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionException;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** RU-045 and RU-046: the converter scripts close what they opened, and only that. */
class OfficeAutomationTest {

    @Test void everyWordScriptQuitsWordEvenWhenClosingTheDocumentFails() {
        for (String script : List.of(OfficeConvert.WORD_SCRIPT, OfficePdf.WORD_SCRIPT)) {
            String end = script.substring(script.lastIndexOf("} finally {"));
            assertTrue(end.contains("try { if ($d) { $d.Close([ref]$no) } } catch { }"), "closing the document cannot skip the rest");
            assertTrue(end.contains("try { $w.Quit([ref]$no) } catch { }"), "Word is quit without saving");
            assertTrue(end.indexOf("$d.Close") < end.indexOf("$w.Quit"), "the document is closed before Word quits");
            assertFalse(script.contains("$w.Quit()"), "Quit with no argument may ask to save Normal.dotm");
        }
    }

    @Test void powerPointScriptsQuitOnlyAPowerPointTheyStarted() {
        for (String script : List.of(OfficeConvert.POWERPOINT_SCRIPT, OfficePdf.POWERPOINT_SCRIPT)) {
            assertTrue(script.indexOf("$started = @(Get-Process POWERPNT") < script.indexOf("New-Object -ComObject PowerPoint.Application"),
                    "whether PowerPoint was running is checked before joining it");
            assertTrue(script.contains("if ($started -and $p.Presentations.Count -eq 0) { $p.Quit() }"),
                    "a PowerPoint the user has open is left running");
            assertFalse(script.contains("$p.Quit(); "), "no Quit outside that check");
        }
    }

    @Test void aConversionIsCutOffByATimeoutOrAStoppedRunOnly() {
        assertTrue(OfficeAutomation.cutOff(new ActionException("PROCESS.TIMEOUT", "late", "x", true)));
        assertTrue(OfficeAutomation.cutOff(new OoaException("RUN.CANCELLED", "stopped")));
        assertFalse(OfficeAutomation.cutOff(new ActionException("FILE.IO_ERROR", "locked", "x")));
    }
}
