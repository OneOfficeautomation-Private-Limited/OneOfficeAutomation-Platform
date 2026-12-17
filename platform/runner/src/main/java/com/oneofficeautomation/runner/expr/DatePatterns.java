package com.oneofficeautomation.runner.expr;

import com.oneofficeautomation.sdk.OoaException;

import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.time.temporal.IsoFields;
import java.util.Locale;

/**
 * The date patterns formatDate() and parseDate() take: strftime codes (%Y-%m-%d, the Flow format) or, RU-041, the
 * common letter style (yyyy-MM-dd, dd/MM/yyyy HH:mm), told apart by the absence of %. The Python reference reads the
 * same patterns.
 */
final class DatePatterns {
    private DatePatterns() {}

    static final String STRFTIME_CODES = "%Y %y %m %d %H %I %M %S %p %b %B %a %A %j %f %V %G %u %%";
    static final String LETTER_CODES = "yyyy yy MMMM MMM MM M dddd ddd dd d HH H hh h mm m ss s fff (or SSS) tt (or a) EEEE EEE";

    /** A formatter for the pattern, either style. */
    static DateTimeFormatter of(String fmt) {
        return fmt.indexOf('%') >= 0 ? strftime(fmt) : DateTimeFormatter.ofPattern(letters(fmt), Locale.ENGLISH);
    }

    /** True when the pattern writes a time of day, so parseDate reads a date and time rather than a date alone. */
    static boolean hasTime(String fmt) {
        if (fmt.indexOf('%') >= 0) return fmt.contains("%H") || fmt.contains("%I");
        String p = letters(fmt).replaceAll("'[^']*'", "");
        return p.indexOf('H') >= 0 || p.indexOf('h') >= 0;
    }

    /** Translates Python/C strftime patterns (the Flow format) to java.time; %V, %G and %u are the ISO week (RU-033). */
    static DateTimeFormatter strftime(String fmt) {
        DateTimeFormatterBuilder b = new DateTimeFormatterBuilder();
        StringBuilder lit = new StringBuilder();
        for (int i = 0; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c != '%' || i + 1 >= fmt.length()) { lit.append(c); continue; }
            char d = fmt.charAt(++i);
            if (d == '%') { lit.append('%'); continue; }
            if (lit.length() > 0) { b.appendLiteral(lit.toString()); lit.setLength(0); }
            switch (d) {
                case 'V' -> b.appendValue(IsoFields.WEEK_OF_WEEK_BASED_YEAR, 2);
                case 'G' -> b.appendValue(IsoFields.WEEK_BASED_YEAR, 4);
                case 'u' -> b.appendValue(ChronoField.DAY_OF_WEEK, 1);
                default -> b.appendPattern(switch (d) {
                    case 'Y' -> "yyyy"; case 'y' -> "yy"; case 'm' -> "MM"; case 'd' -> "dd"; case 'H' -> "HH";
                    case 'I' -> "hh"; case 'M' -> "mm"; case 'S' -> "ss"; case 'p' -> "a"; case 'b' -> "MMM";
                    case 'B' -> "MMMM"; case 'a' -> "EEE"; case 'A' -> "EEEE"; case 'j' -> "DDD"; case 'f' -> "SSSSSS";
                    default -> throw new OoaException("EXPR.INVALID",
                            "The date format '" + fmt + "' has the code %" + d + ", which is not supported",
                            "Use these codes: " + STRFTIME_CODES + "; or write the pattern with letters, such as yyyy-MM-dd.");
                });
            }
        }
        if (lit.length() > 0) b.appendLiteral(lit.toString());
        return b.toFormatter(Locale.ENGLISH);
    }

    /**
     * RU-041: a letter pattern as people write it in other tools, as a java.time pattern. dddd/ddd are the day's name,
     * tt/t the AM/PM mark, f the fraction of a second; YYYY and DD mean the year and the day of the month (not the week
     * year and the day of the year, which surprise people); other letters and quoted 'text' are kept as written.
     */
    static String letters(String fmt) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < fmt.length()) {
            char c = fmt.charAt(i);
            if (c == '\'') {   // quoted text, '' is a quote
                int end = fmt.indexOf('\'', i + 1);
                if (end < 0) end = fmt.length();
                out.append(fmt, i, Math.min(end + 1, fmt.length()));
                if (end == fmt.length()) out.append('\'');
                i = end + 1;
                continue;
            }
            int j = i;
            while (j < fmt.length() && fmt.charAt(j) == c) j++;
            int n = j - i;
            i = j;
            if (!Character.isLetter(c)) { for (int k = 0; k < n; k++) quote(out, c); continue; }
            String p = switch (c) {
                case 'y', 'Y' -> n == 2 ? "yy" : "yyyy";
                case 'M' -> n >= 4 ? "MMMM" : "M".repeat(n);
                case 'd', 'D' -> n >= 4 ? "EEEE" : n == 3 ? "EEE" : "d".repeat(n);
                case 'E' -> n >= 4 ? "EEEE" : "EEE";
                case 'H', 'h', 'm', 's' -> String.valueOf(c).repeat(Math.min(n, 2));
                case 'f', 'F', 'S' -> "S".repeat(Math.min(n, 9));
                case 't', 'a' -> "a";
                default -> null;
            };
            if (p != null) out.append(p);
            else for (int k = 0; k < n; k++) quote(out, c);
        }
        return out.toString();
    }

    private static void quote(StringBuilder out, char c) {
        if (c == '\'') out.append("''");
        else if (Character.isLetter(c) || "[]{}#".indexOf(c) >= 0) out.append('\'').append(c).append('\'');
        else out.append(c);
    }
}
