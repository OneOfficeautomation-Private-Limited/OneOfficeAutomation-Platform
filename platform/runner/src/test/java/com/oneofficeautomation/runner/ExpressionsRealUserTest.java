package com.oneofficeautomation.runner;

import com.oneofficeautomation.runner.expr.Expressions;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Real-user test findings of 17 Dec 2026 on expressions (F5): RU-026, RU-040, RU-041, RU-033. */
class ExpressionsRealUserTest {
    private static final Map<String, Object> VARS = Map.of("t", "Order ORD-12345 shipped", "sTag", "2026", "s", "Invoice INV-2026-01",
            "d", LocalDateTime.of(2026, 1, 5, 14, 7, 9));

    private static Object eval(String src) { return Expressions.evaluate(src, VARS::get); }

    @Test void backslashOfARegularExpressionIsKept() {
        // RU-026
        assertEquals("ORD-12345", eval("regexExtract($t, 'ORD-\\d{5}')"));
        assertEquals("ORD-12345", eval("regexExtract($t, \"ORD-\\d{5}\")"));
        assertEquals(true, eval("regexMatch($t, '\\sshipped$')"));
        // the known escapes still work
        assertEquals("a\nb\tc'd\\e\"f", eval("'a\\nb\\tc\\'d\\\\e\\\"f'"));
        assertEquals("café", eval("'caf\\u00e9'"));
    }

    @Test void dollarBraceInsideAQuotedTextIsFilledIn() {
        // RU-040
        assertEquals(true, eval("contains($s, 'INV-${sTag}')"));
        assertEquals("INV-2026-01", eval("'INV-${sTag}-${concat(\"0\", \"1\")}'"));
        assertEquals("cost ${x}", eval("'cost \\${x}'"));
        assertEquals("no ${ close", eval("'no ${ close'"));
        assertEquals(Set.of("s", "sTag"), Expressions.references(Map.of("expr", "contains($s, 'INV-${sTag}')")));
        assertThrows(OoaException.class, () -> eval("'empty ${}'"));
    }

    @Test void formatDateTakesLetterPatterns() {
        // RU-041
        assertEquals("2026-01-05", eval("formatDate($d, 'yyyy-MM-dd')"));
        assertEquals("05/01/2026 14:07:09", eval("formatDate($d, 'dd/MM/yyyy HH:mm:ss')"));
        assertEquals("2026-01-05T14:07", eval("formatDate($d, 'YYYY-MM-DDTHH:mm')"));
        assertEquals("Monday 5 Jan 26, 2 PM", eval("formatDate($d, 'dddd d MMM yy, h tt')"));
        assertEquals("on 2026", eval("formatDate($d, \"'on' yyyy\")"));
        assertEquals(LocalDateTime.of(2026, 1, 5, 0, 0), eval("parseDate('05.01.2026', 'dd.MM.yyyy')"));
        assertEquals(LocalDateTime.of(2026, 1, 5, 14, 7), eval("parseDate('2026-01-05 14:07', 'yyyy-MM-dd HH:mm')"));
        // strftime keeps working
        assertEquals("2026-01-05", eval("formatDate($d, '%Y-%m-%d')"));
    }

    @Test void isoWeekAndAClearMessageForAnUnknownCode() {
        // RU-033
        assertEquals("2026-W02-1", eval("formatDate($d, '%G-W%V-%u')"));
        OoaException e = assertThrows(OoaException.class, () -> eval("formatDate($d, '%Q')"));
        assertEquals("EXPR.INVALID", e.code());
        assertTrue(e.getMessage().contains("%Q") && e.getMessage().contains("in: formatDate($d, '%Q')"), e.getMessage());
        assertTrue(e.suggestedFix().contains("%Y") && e.suggestedFix().contains("yyyy-MM-dd"), e.suggestedFix());
    }
}
