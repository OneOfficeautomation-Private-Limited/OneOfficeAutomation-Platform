package com.oneofficeautomation.runner;

import com.oneofficeautomation.sdk.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** RU-043 and RU-039: a command output into a variable of another type is found by validate, and the run names a Table as one. */
class OutputTypesTest {
    @TempDir Path ws;

    @OoaPackage(id = "acme.cloud", name = "Cloud", version = "1.0.0", description = "Returns a table.", publisher = "acme")
    public static final class Cloud {
        @Action(id = "describe", name = "Describe", description = "Lists instances.", panel = "")
        @Output(name = "instances", type = OoaType.TABLE, description = "Columns: id, state.")
        @Output(name = "ids", type = OoaType.LIST, description = "The ids.")
        @Output(name = "count", type = OoaType.NUMBER, description = "How many.")
        @Output(name = "raw", type = OoaType.ANY, description = "The table again, undeclared.")
        public Map<String, Object> describe(ActionContext ctx) {
            Object t = Values.table(List.of("id", "state"), List.of(List.of("i-1", "running")));
            return Map.of("instances", t, "ids", List.of("i-1"), "count", java.math.BigDecimal.ONE, "raw", t);
        }
    }

    static PackageRegistry registry() {
        PackageSigning.PublisherKey first = PackageSigning.PublisherKey.generate("oneofficeautomation"), acme = PackageSigning.PublisherKey.generate("acme");
        PackageRegistry r = new PackageRegistry();
        r.trust(first); r.trust(acme);
        r.install(CorePackage.class, PackageSigning.sign(CorePackage.class, first));
        r.install(Cloud.class, PackageSigning.sign(Cloud.class, acme));
        return r;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> flow(String out) {
        return (Map<String, Object>) JsonLite.parse("""
                {"kind": "TaskBot", "id": "t", "name": "t", "variables": [{"name": "lst", "type": "List"}, {"name": "dict", "type": "Dictionary"},
                  {"name": "tbl", "type": "Table"}, {"name": "num", "type": "Number"}, {"name": "txt", "type": "String"}],
                 "steps": [{"id": "s1", "action": "acme.cloud/describe", "args": {}, "out": %s}]}""".formatted(out));
    }

    List<Map<String, Object>> problems(String out) { return new FlowValidator(registry(), FlowSchemaValidator.NONE).validate(flow(out)); }

    @Test void validateFindsAnOutputItsVariableCannotHold() {
        List<Map<String, Object>> p = problems("{\"instances\": \"lst\"}");
        assertEquals(1, p.size(), String.valueOf(p));
        assertEquals("out/instances", p.get(0).get("path"));
        assertTrue(String.valueOf(p.get(0).get("message")).contains("is a Table, which List variable 'lst' cannot hold"), String.valueOf(p));
        assertEquals(1, problems("{\"ids\": \"dict\"}").size());
        assertEquals(1, problems("{\"count\": \"lst\"}").size());
        assertEquals(1, problems("{\"instances\": \"num\"}").size());
    }

    @Test void pairsTheRunAcceptsPassValidate() {
        // a Table is a Dictionary, a Number reads as text, a List of rows may be a Table, Any is never checked
        assertEquals(List.of(), problems("{\"instances\": \"dict\", \"count\": \"txt\", \"ids\": \"lst\", \"raw\": \"lst\"}"));
        assertEquals(List.of(), problems("{\"instances\": \"tbl\", \"ids\": \"tbl\"}"));
        RunResult r = Runner.builder(registry()).workDir(ws).build().run(flow("{\"instances\": \"dict\", \"count\": \"txt\"}"), Map.of());
        assertTrue(r.ok(), String.valueOf(r.error()));
    }

    @Test void theRunNamesATableAsATable() {
        // an output declared Any passes validate; when it turns out a Table, the message says so (not "got Dictionary")
        RunResult r = Runner.builder(registry()).workDir(ws).build().run(flow("{\"raw\": \"lst\"}"), Map.of());
        assertFalse(r.ok());
        String msg = String.valueOf(r.error());
        assertTrue(msg.contains("VAR.TYPE_MISMATCH") && msg.contains("Output 'raw' is a Table") && msg.contains("got Table"), msg);
        assertEquals("Table", Values.typeName(Values.table(List.of("a"), List.of())));
        assertEquals("Dictionary", Values.typeName(Map.of("columns", "x")));
    }
}
