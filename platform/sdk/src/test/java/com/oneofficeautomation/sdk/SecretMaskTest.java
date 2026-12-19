package com.oneofficeautomation.sdk;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** RU-019: very short secrets are masked as whole values only; secrets of 4 or more characters everywhere. */
class SecretMaskTest {
    @Test void veryShortSecretsOnlyAsWholeValues() {
        assertEquals("tables and ****", SecretMask.apply("tables and b", List.of("b")));
        assertEquals("user=****&next=1", SecretMask.apply("user=b&next=1", List.of("b")));
        assertEquals("pin ****, not 99123", SecretMask.apply("pin 123, not 99123", List.of("123")));
        assertEquals("****", SecretMask.apply("x-1", List.of("x-1")));
    }

    @Test void secretsOfFourOrMoreAreMaskedEverywhere() {
        List<String> s = List.of("123456");
        assertEquals("pin****", SecretMask.apply("pin123456", s), "joined to letters");
        assertEquals("otp=****x", SecretMask.apply("otp=123456x", s), "joined to a letter after it");
        assertEquals("Passw0rd****", SecretMask.apply("Passw0rd123456", s), "joined to digits");
        assertEquals("https://h/x?code=****&a=1", SecretMask.apply("https://h/x?code=123456&a=1", s), "URL query");
        assertEquals("\"****\"", SecretMask.apply("\"123456\"", s), "quoted");
        assertEquals("[\"\\n****\",\"a\\t****\"]", SecretMask.apply(JsonLite.write(List.of("\n123456", "a\t123456")), s), "JSON-escaped newline and tab");
        assertEquals("{\"k\":\"****\"}", SecretMask.apply(JsonLite.write(java.util.Map.of("k", "123456")), s), "a Map's JSON");
    }

    @Test void escapesBeforeAShortSecretAreBoundaries() {
        List<String> s = List.of("ab");
        assertEquals("[\"\\n****\",\"x\\t****\",\"\\u00e9****\"]", SecretMask.apply("[\"\\nab\",\"x\\tab\",\"\\u00e9ab\"]", s));
        assertEquals("\"****\"", SecretMask.apply("\"ab\"", s));
        assertEquals("tabs", SecretMask.apply("tabs", s));
    }

    @Test void theContextRedactsTheSameWay() {
        ActionContext ctx = new ActionContext("r", "s", null, null, new java.util.HashMap<>(), java.util.Map.of(), new AtomicBoolean(), () -> List.of("ab", "pass9"), (l, m) -> {});
        assertEquals("tabs ****, my****word", ctx.redact("tabs ab, mypass9word"));
    }
}
