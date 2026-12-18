package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.RunResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** RU-013: Calculate and Set Yes/No formulas take $a as well as $a$, as conditions do. */
class FormulaVariablesTest {
    private static final String VARS = "[{\"name\":\"a\",\"type\":\"Number\",\"default\":6},{\"name\":\"b\",\"type\":\"Number\",\"default\":7},"
            + "{\"name\":\"c\",\"type\":\"String\",\"default\":\"IN\"},"
            + "{\"name\":\"r1\",\"type\":\"Number\",\"direction\":\"output\"},{\"name\":\"r2\",\"type\":\"Number\",\"direction\":\"output\"},"
            + "{\"name\":\"y1\",\"type\":\"Boolean\",\"direction\":\"output\"},{\"name\":\"y2\",\"type\":\"Boolean\",\"direction\":\"output\"}]";

    @Test void formulasReadVariablesWrittenEitherWay() throws Exception {
        Map<String, Object> o = PackagesTest.run(Files.createTempDirectory("ooa-formula"), VARS,
                "[{\"id\":\"1\",\"action\":\"ooa.number/calculate\",\"args\":{\"formula\":\"$a * $b\"},\"out\":{\"result\":\"r1\"}},"
                + "{\"id\":\"2\",\"action\":\"ooa.number/calculate\",\"args\":{\"formula\":\"($a$ + $b$) * 2\"},\"out\":{\"result\":\"r2\"}},"
                + "{\"id\":\"3\",\"action\":\"ooa.boolean/set\",\"args\":{\"formula\":\"$a > 5 and $c == 'IN'\"},\"out\":{\"result\":\"y1\"}},"
                + "{\"id\":\"4\",\"action\":\"ooa.boolean/set\",\"args\":{\"formula\":\"$c$ == 'US'\"},\"out\":{\"result\":\"y2\"}}]", Map.of());
        PackagesTest.eqNum("42", o.get("r1"));
        PackagesTest.eqNum("26", o.get("r2"));
        assertEquals(true, o.get("y1"));
        assertEquals(false, o.get("y2"));
    }

    @Test void anUndeclaredVariableInAFormulaIsFoundByValidate() throws Exception {
        RunResult r = PackagesTest.runRaw(Files.createTempDirectory("ooa-formula"), "[{\"name\":\"r\",\"type\":\"Number\"}]",
                "[{\"id\":\"1\",\"action\":\"ooa.number/calculate\",\"args\":{\"formula\":\"$price * 2\"},\"out\":{\"result\":\"r\"}}]");
        assertFalse(r.ok());
        assertTrue(String.valueOf(r.error()).contains("price"), String.valueOf(r.error()));
    }
}
