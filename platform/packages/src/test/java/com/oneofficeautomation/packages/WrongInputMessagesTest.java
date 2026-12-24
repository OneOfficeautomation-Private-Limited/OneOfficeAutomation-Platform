package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.RunResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

/** Full product test, 23 Dec 2026: wrong input from data answers in words, never "null" or a Java class. */
class WrongInputMessagesTest {
    private static void fails(String variables, String step, String code, String part) throws Exception {
        RunResult r = PackagesTest.runRaw(Files.createTempDirectory("ooa-wrong"), variables, "[" + step + "]");
        assertFalse(r.ok());
        String e = String.valueOf(r.error());
        assertTrue(e.contains(code) && e.contains(part), e);
        assertFalse(e.contains("'null'") || e.contains(": null") || e.contains("ArithmeticException"), e);
    }

    @Test void aWrongNumberNamesItsInput() throws Exception {
        fails("[{\"name\":\"n\",\"type\":\"Any\",\"default\":\"two\"}]",
                "{\"id\":\"1\",\"action\":\"ooa.number/round\",\"args\":{\"value\":2.5,\"decimals\":\"$n$\"}}", "VAR.INVALID", "Input 'decimals'");
    }

    @Test void tooManyDecimalsAreRefused() throws Exception {
        fails("[{\"name\":\"n\",\"type\":\"Any\",\"default\":1999999999}]",
                "{\"id\":\"1\",\"action\":\"ooa.number/round\",\"args\":{\"value\":2.5,\"decimals\":\"$n$\"}}", "NUMBER.BAD_DECIMALS", "between -1000 and 1000");
    }

    @Test void aSummaryWithoutAFunctionAndAnEmptyGroupAreNamed() throws Exception {
        String t = "{\"name\":\"t\",\"type\":\"Table\",\"default\":{\"columns\":[\"a\"],\"rows\":[[1]]}}";
        fails("[" + t + ",{\"name\":\"s\",\"type\":\"Any\",\"default\":{\"Total\":\"\"}}]",
                "{\"id\":\"1\",\"action\":\"ooa.datatable/aggregate\",\"args\":{\"table\":\"$t$\",\"summaries\":\"$s$\"}}", "TABLE.BAD_SUMMARY", "'Total' has no summary");
        fails("[" + t + ",{\"name\":\"g\",\"type\":\"Any\",\"default\":[\"\"]}]",
                "{\"id\":\"1\",\"action\":\"ooa.datatable/aggregate\",\"args\":{\"table\":\"$t$\",\"group_by\":\"$g$\",\"summaries\":{\"N\":\"count\"}}}", "TABLE.NO_COLUMN", "empty column name");
    }
}
