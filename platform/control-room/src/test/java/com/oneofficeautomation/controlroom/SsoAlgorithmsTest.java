package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.auth.Sso;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** An ID token cannot choose a weaker signature check (code scanning, 28 Nov 2026): it is refused before any key is fetched. */
class SsoAlgorithmsTest {
    static String token(String alg) {
        Base64.Encoder e = Base64.getUrlEncoder().withoutPadding();
        return e.encodeToString(JsonLite.write(Map.of("alg", alg, "kid", "k1")).getBytes(StandardCharsets.UTF_8)) + "."
                + e.encodeToString("{\"sub\":\"ann\"}".getBytes(StandardCharsets.UTF_8)) + "." + e.encodeToString(new byte[]{1, 2, 3});
    }

    @Test void weakOrUnknownAlgorithmsAreRefused() {
        Sso sso = new Sso(null);   // the check comes before the identity provider is asked for its keys
        for (String alg : new String[]{"RS1", "RS224", "none", "HS256", "PS256", "ES512"}) {
            OoaException e = assertThrows(OoaException.class, () -> sso.verify(token(alg), "client", "nonce"), alg);
            assertEquals("SSO.BAD_TOKEN", e.code(), alg);
            assertTrue(e.getMessage().contains("Unsupported ID token algorithm " + alg), e.getMessage());
        }
    }
}
