package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.sdk.OoaException;

import java.time.*;
import java.util.*;

/**
 * Monitor review AL8: when a rule keeps quiet. A rule can be snoozed until a time (its alerts are still raised and
 * listed, but nobody is told), and can have quiet hours: on some weekdays (or every day), from a time to a time in a
 * time zone (a window may pass midnight: 22:00 to 06:00). Escalation: an alert still open (not acknowledged) after
 * escalate_minutes is sent once more, to the rule's second list (escalate_to), unless the rule keeps quiet then.
 */
public final class AlertTiming {
    private AlertTiming() { }

    static final List<String> DAYS = List.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN");

    /** Why the rule tells nobody at this moment (snoozed, quiet hours), or null when it tells as usual. */
    public static String held(Map<String, Object> rule, Instant now) {
        Object snooze = rule.get("snooze_until");
        if (snooze != null && !String.valueOf(snooze).isBlank()) {
            Instant until = Instant.parse(String.valueOf(snooze));
            if (until.isAfter(now)) return "snoozed until " + until;
        }
        if (rule.get("quiet_from") instanceof String from && rule.get("quiet_to") instanceof String to && !from.isBlank() && !to.isBlank()) {
            ZoneId zone;
            try { zone = ZoneId.of(rule.get("quiet_zone") instanceof String z && !z.isBlank() ? z : "UTC"); } catch (DateTimeException e) { zone = ZoneOffset.UTC; }
            if (quiet(now.atZone(zone), csvDays(rule.get("quiet_days")), LocalTime.parse(from), LocalTime.parse(to))) return "quiet hours (" + from + " to " + to + ")";
        }
        return null;
    }

    /** Whether the moment falls in the window on one of the days (a window past midnight belongs to the day it starts). */
    static boolean quiet(ZonedDateTime t, Set<String> days, LocalTime from, LocalTime to) {
        LocalTime clock = t.toLocalTime();
        boolean allDays = days.isEmpty();
        if (!from.isAfter(to)) {   // the same day: 09:00 to 17:00
            return (allDays || days.contains(day(t.getDayOfWeek()))) && !clock.isBefore(from) && clock.isBefore(to);
        }
        if (!clock.isBefore(from)) return allDays || days.contains(day(t.getDayOfWeek()));             // the evening part
        if (clock.isBefore(to)) return allDays || days.contains(day(t.getDayOfWeek().minus(1)));        // the morning after
        return false;
    }

    static String day(DayOfWeek d) { return DAYS.get(d.getValue() - 1); }

    static Set<String> csvDays(Object v) {
        Set<String> out = new LinkedHashSet<>();
        if (v != null) for (String s : String.valueOf(v).split(",")) if (!s.isBlank()) out.add(s.trim().toUpperCase(Locale.ROOT));
        return out;
    }

    /** Checked quiet hours from a rule's body: {days, from, to, zone} or nulls; returns {days, from, to, zone}. */
    static String[] quietOf(Map<String, Object> b) {
        String from = b.get("quiet_from") instanceof String f && !f.isBlank() ? f.trim() : null, to = b.get("quiet_to") instanceof String x && !x.isBlank() ? x.trim() : null;
        if (from == null && to == null) return new String[4];
        if (from == null || to == null || !from.matches("^([01]\\d|2[0-3]):[0-5]\\d$") || !to.matches("^([01]\\d|2[0-3]):[0-5]\\d$") || from.equals(to))
            throw new OoaException("CR.BAD_INPUT", "Quiet hours have a start and an end time, such as 22:00 and 06:00", "Give both times as HH:MM, or leave both empty.");
        List<String> days = new ArrayList<>();
        if (b.get("quiet_days") instanceof List<?> l) for (Object o : l) {
            String d = String.valueOf(o).trim().toUpperCase(Locale.ROOT);
            if (!DAYS.contains(d)) throw new OoaException("CR.BAD_INPUT", "Quiet days are MON to SUN", "Choose weekdays from the list, or none for every day.");
            if (!days.contains(d)) days.add(d);
        }
        String zone = b.get("quiet_zone") instanceof String z && !z.isBlank() ? z.trim() : "UTC";
        try { ZoneId.of(zone); } catch (DateTimeException e) { throw new OoaException("CR.BAD_INPUT", "Unknown time zone " + zone, "Use a name such as Europe/London or Asia/Kolkata."); }
        return new String[] {days.isEmpty() ? null : String.join(",", days), from, to, zone};
    }
}
