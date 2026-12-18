package com.oneofficeautomation.sdk;

import java.util.Collection;

/**
 * RU-019: replaces the run's secrets in text with ****. A short secret (under 8 characters) is masked only where it
 * stands as a value of its own, not inside a longer word, so a one-letter secret does not turn "tables" into "ta****es".
 * A longer secret is masked wherever it appears.
 */
public final class SecretMask {
    private SecretMask() {}

    /** Shorter secrets are masked only where no letter or digit touches them. */
    public static final int ANYWHERE_FROM = 8;

    public static String apply(String text, Collection<String> secrets) {
        if (text == null || secrets == null) return text;
        String out = text;
        for (String s : secrets) if (s != null && !s.isEmpty()) out = apply(out, s);
        return out;
    }

    public static String apply(String text, String secret) {
        if (text == null || secret == null || secret.isEmpty()) return text;
        if (secret.length() >= ANYWHERE_FROM) return text.replace(secret, SecureString.MASK);
        StringBuilder b = new StringBuilder(text.length());
        int from = 0, at;
        while ((at = text.indexOf(secret, from)) >= 0) {
            int end = at + secret.length();
            boolean alone = (at == 0 || !wordChar(text.charAt(at - 1), secret.charAt(0)))
                    && (end == text.length() || !wordChar(text.charAt(end), secret.charAt(secret.length() - 1)));
            b.append(text, from, at).append(alone ? SecureString.MASK : secret);
            from = end;
        }
        return b.append(text, from, text.length()).toString();
    }

    /** A neighbour joins the secret into a longer word only when both are letters or digits. */
    private static boolean wordChar(char neighbour, char edge) {
        return Character.isLetterOrDigit(neighbour) && Character.isLetterOrDigit(edge);
    }
}
