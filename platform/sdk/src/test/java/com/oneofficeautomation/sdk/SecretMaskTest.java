package com.oneofficeautomation.sdk;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** RU-019: secrets are masked as whole values, not inside ordinary words. */
class SecretMaskTest {
    @Test void shortSecretsOnlyAsWholeValues() {
        assertEquals("tables and ****", SecretMask.apply("tables and b", List.of("b")));
        assertEquals("user=****&next=1", SecretMask.apply("user=b&next=1", List.of("b")));
        assertEquals("pin ****, not 99123", SecretMask.apply("pin 123, not 99123", List.of("123")));
        assertEquals("****", SecretMask.apply("x-1", List.of("x-1")));
        assertEquals("key ****", SecretMask.apply("key Tr0ub4dor&3", List.of("Tr0ub4dor&3")));
        assertEquals("Bearer****", SecretMask.apply("BearerLongSecret99", List.of("LongSecret99")), "long secrets are masked anywhere");
    }

    @Test void theContextRedactsTheSameWay() {
        ActionContext ctx = new ActionContext("r", "s", null, null, new java.util.HashMap<>(), java.util.Map.of(), new AtomicBoolean(), () -> List.of("ab"), (l, m) -> {});
        assertEquals("tabs ****", ctx.redact("tabs ab"));
    }
}
