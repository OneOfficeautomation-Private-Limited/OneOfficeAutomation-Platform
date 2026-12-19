package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** RU-007 catalog bytes, RU-020 Git Bash paths and missing files, RU-021 validate on items that are not agents. */
class CliFilesTest {
    @TempDir Path dir;

    @Test void catalogTextIsUtf8WhateverTheConsoleCodePage() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream ansi = new PrintStream(bytes, true, java.nio.charset.Charset.forName("windows-1252"));
        Ooa.printUtf8(ansi, "Wait\u2026 Gr\u00fc\u00dfe\n");
        assertArrayEquals("Wait\u2026 Gr\u00fc\u00dfe\n".getBytes(StandardCharsets.UTF_8), bytes.toByteArray());
    }

    @Test void gitBashPathsAndMissingFiles() throws Exception {
        assertEquals(Path.of("C:/Users/me/a.flow.json"), CliFiles.path("/c/Users/me/a.flow.json", true));
        assertEquals(Path.of("D:/"), CliFiles.path("/d", true));
        assertEquals(Path.of("/c/Users/me/a.flow.json"), CliFiles.path("/c/Users/me/a.flow.json", false), "other systems keep the path");
        Path f = Files.writeString(dir.resolve("Bob's invoices.flow.json"), "{}");
        assertEquals("{}", CliFiles.read(f.toString()));
        OoaException e = assertThrows(OoaException.class, () -> CliFiles.read(dir.resolve("Bobs invoices.flow.json").toString()));
        assertEquals("CLI.FILE_NOT_FOUND", e.code());
        assertTrue(e.suggestedFix().contains("double quotes"), e.suggestedFix());
    }

    @Test void validateSaysWhenAFileIsNotAnAgent() throws Exception {
        Path form = Files.writeString(dir.resolve("expense.form.json"), "{\"title\": \"Expense\", \"fields\": []}");
        Path proc = Files.writeString(dir.resolve("onboarding.process.json"), "{\"name\": \"Onboarding\"}");
        Path other = Files.writeString(dir.resolve("settings.json"), "{\"theme\": \"light\"}");
        Path skill = Files.writeString(dir.resolve("SKILL.md"), "# A skill");
        for (Path p : List.of(form, proc, other, skill)) {
            List<Map<String, Object>> problems = Ooa.validateOne(null, p.toString());
            assertEquals(1, problems.size(), p.toString());
            assertTrue(String.valueOf(problems.get(0).get("message")).contains("not an agent"), String.valueOf(problems.get(0)));
        }
        assertTrue(String.valueOf(Ooa.validateOne(null, form.toString()).get(0).get("message")).contains("a form"));
        assertNull(CliFiles.notAnAgent("x.flow.json", Map.of()));
        assertNull(CliFiles.notAnAgent("old-name.json", Map.of("kind", "TaskBot")));
        assertEquals("a Prompt Skill", CliFiles.notAnAgent("ws/ai-skills/summarise.json", Map.of("name", "s")));
    }
}
