package com.oneofficeautomation.runner;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** RU-019 review: values shown in events are JSON-encoded before masking; secrets must still be masked there. */
class SafeReprMaskTest {
    @Test void jsonEncodedValuesAreMasked() {
        List<String> secrets = List.of("123456", "ab");
        String shown = Values.safeRepr(List.of("\n123456", "a\t123456", Map.of("k", "pin123456"), "x\tab"), secrets);
        assertFalse(shown.contains("123456"), shown);
        assertFalse(shown.contains("\\tab"), shown);
        assertEquals("\"tables\"", Values.safeRepr("tables", secrets), "a short secret inside a word stays");
    }
}
