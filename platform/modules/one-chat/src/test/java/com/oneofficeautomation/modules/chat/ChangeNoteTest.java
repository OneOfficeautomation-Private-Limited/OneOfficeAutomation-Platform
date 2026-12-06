package com.oneofficeautomation.modules.chat;

import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 4.4: the check-in note's outline (names only) and the tidying of the model's answer (two sentences, 300 characters). */
class ChangeNoteTest {
    @Test void theOutlineCarriesNamesCommandsAndFieldNamesOnly() {
        Map<String, Object> step = new LinkedHashMap<>(Map.of("change", "changed", "name", "Send email", "action", "ooa.email/send", "fields", List.of("to", "subject")));
        step.put("args", Map.of("to", "someone@example.com"));
        step.put("before", "old text");
        String p = ChangeNote.prompt(Map.of("agent", "Invoice\nintake", "steps", List.of(step, Map.of("change", "weird", "action", "core/log")),
                "variables", List.of(Map.of("change", "added", "name", "total", "default", 42)), "settings", List.of("Description", 7)));
        assertTrue(p.startsWith("Agent \"Invoice intake\", what changed:"), p);
        assertTrue(p.contains("- changed step \"Send email\" (ooa.email/send): fields to, subject"), p);
        assertTrue(p.contains("- changed step core/log"), "an unknown change reads as changed");
        assertTrue(p.contains("- added variable \"total\""), p);
        assertTrue(p.contains("- changed agent settings: Description"), p);
        assertFalse(p.contains("someone@example.com") || p.contains("old text") || p.contains("42") || p.contains("7"), "only the outline's names are read");

        List<Object> many = new ArrayList<>();
        for (int i = 0; i < ChangeNote.MAX_ITEMS + 5; i++) many.add(Map.of("change", "added", "name", "Step " + i, "action", "core/log"));
        assertTrue(ChangeNote.prompt(Map.of("first", true, "steps", many)).contains("- and 5 more"));
        assertTrue(ChangeNote.prompt(Map.of("first", true, "steps", many)).startsWith("A new agent, its steps in order:"));

        OoaException none = assertThrows(OoaException.class, () -> ChangeNote.prompt(Map.of("steps", List.of(), "settings", List.of())));
        assertEquals("ASSISTANT.EMPTY", none.code());
    }

    @Test void theAnswerIsTidiedToTwoSentencesAndThreeHundredCharacters() {
        assertEquals("Adds a check of the amount. Logs the total.", ChangeNote.tidy("Note: \"Adds a check of the amount. Logs the total. Also renames things.\"", false));
        assertEquals("Adds a check. Logs the total.", ChangeNote.tidy("```\n- Adds a check.\n- **Logs** the total.\n```", false));
        assertEquals("First version: Reads invoices and logs the total.", ChangeNote.tidy("reads invoices and logs the total.", true));
        assertEquals("First version: Reads invoices.", ChangeNote.tidy("first version:  reads invoices.", true));

        String word = "verylongword ";
        String long1 = word.repeat(40).trim();
        String t = ChangeNote.tidy(long1, false);
        assertTrue(t.length() <= ChangeNote.MAX_CHARS, t.length() + " " + t);
        assertTrue(t.endsWith("verylongword…"), "cut at a word, with an ellipsis: " + t);
        assertTrue(ChangeNote.tidy(long1, true).length() <= ChangeNote.MAX_CHARS);
        assertTrue(ChangeNote.tidy("x".repeat(500), false).length() <= ChangeNote.MAX_CHARS, "one long word is cut too");

        OoaException empty = assertThrows(OoaException.class, () -> ChangeNote.tidy(" \n ``` ``` ", false));
        assertEquals("ASSISTANT.EMPTY", empty.code());
    }

    @Test void theInstructionsAskForPlainSentencesWithoutValues() {
        String s = ChangeNote.system(false, null);
        assertTrue(s.contains("one or two plain sentences") && s.contains("300 characters") && s.contains("never given values"), s);
        assertFalse(s.contains("First version"));
        String f = ChangeNote.system(true, "German");
        assertTrue(f.contains("start with \"First version:\"") && f.endsWith("Write it in German."), f);
    }
}
