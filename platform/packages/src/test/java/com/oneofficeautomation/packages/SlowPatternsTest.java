package com.oneofficeautomation.packages;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/** Patterns code scanning found slow on long input (28 Nov 2026): the same answers, at once. */
class SlowPatternsTest {

    @Test void theReadOnlyCheckGivesTheSameAnswers() {
        for (String sql : new String[]{"SELECT 1", "  select * from t", "-- note\nSELECT 1", "/* a */ /* b */ WITH x AS (SELECT 1) SELECT * FROM x",
                "(SELECT 1)", "VALUES (1)", "show tables", "DESC t", "EXPLAIN SELECT 1", "TABLE t", "PRAGMA table_info(t)", "SELECT 'delete me' FROM t"})
            assertTrue(DatabasePackage.reads(sql.replaceAll("'(?:[^']|'')*'", "''")), sql);
        for (String sql : new String[]{"DELETE FROM t", "UPDATE t SET a=1", "WITH x AS (SELECT 1) DELETE FROM t", "SELECT 1; DROP TABLE t",
                "selector", "-- only a comment", "/* never closed SELECT 1", "", "SELECTX 1", "INSERT INTO t VALUES (1)", "SELECT 1\nDELETE\tFROM t"})
            assertFalse(DatabasePackage.reads(sql), sql);
    }

    @Test void longInputIsCheckedAtOnce() {
        String comments = "/* x */".repeat(20_000) + " SELECT " + "a, ".repeat(50_000) + "b";
        String unclosed = "<script" + " ".repeat(100_000);
        String deep = "<p" + " a=".repeat(30_000) + "x";
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertTrue(DatabasePackage.reads(comments));
            assertEquals("(empty page)", HttpJson.snippet(unclosed));
            assertTrue(HttpJson.snippet("<html><style>p{}</style><script>var x='<b>'</script><p>Sign in</p>" + "x".repeat(50_000)).startsWith("Sign in"));
            HttpJson.snippet(deep);
        });
    }
}
