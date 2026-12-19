package com.oneofficeautomation.sdk;

import java.util.Collection;

/**
 * RU-019: replaces the run's secrets in text with ****. A secret of 4 or more characters is masked wherever it appears,
 * also inside other words, as before. Only a very short secret (1 to 3 characters) is masked just where it stands as a
 * value of its own, so a one-letter secret does not turn "tables" into "ta****es". A JSON or string escape before the
 * secret (\n, \t, \", a backslash u escape) counts as a boundary, so text that was JSON-encoded is masked the same way.
 */
public final class SecretMask {
    private SecretMask() {}

    /** Secrets this long or longer are masked anywhere; shorter ones only as whole values. */
    public static final int ANYWHERE_FROM = 4;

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
            boolean alone = startsAlone(text, at, secret.charAt(0))
                    && (end == text.length() || !joins(text.charAt(end), secret.charAt(secret.length() - 1)));
            b.append(text, from, at).append(alone ? SecureString.MASK : secret);
            from = end;
        }
        return b.append(text, from, text.length()).toString();
    }

    private static boolean startsAlone(String text, int at, char first) {
        if (at == 0 || !joins(text.charAt(at - 1), first)) return true;
        // an escape just before the secret is a boundary: \n \t \r \b \f \" and \\uXXXX
        if (at >= 2 && text.charAt(at - 2) == '\\' && "ntrbf".indexOf(text.charAt(at - 1)) >= 0) return true;
        return at >= 6 && text.charAt(at - 6) == '\\' && text.charAt(at - 5) == 'u' && text.substring(at - 4, at).matches("[0-9a-fA-F]{4}");
    }

    /** A neighbour joins the secret into a longer word only when both are letters or digits. */
    private static boolean joins(char neighbour, char edge) {
        return Character.isLetterOrDigit(neighbour) && Character.isLetterOrDigit(edge);
    }
}
