package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.figures.RunFigures;
import com.oneofficeautomation.controlroom.module.figures.RunFigures.Sums;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

/**
 * Monitor review BU6/X3 (22 Dec 2026): a dashboard widget's figure from the runs (runs, failed, success rate, average
 * seconds, hours saved), worked out by the kernel's run figures: summed in SQL from the quarter-hour rollup with the
 * folder check in SQL (it read every run of up to a year and checked each one's folder), with the same rules as Status,
 * Runs and Value: ended runs count when they ended, stopped runs are left out of the success rate, and hours saved are
 * the minutes fixed on each successful run.
 */
final class WidgetRunFigures {
    private WidgetRunFigures() { }

    static Map<String, Object> figures(ModuleContext ctx, User by, String metric, String group, String type, Instant since, String bot, ZoneId zone) {
        List<String> dims = new ArrayList<>();
        if (Set.of("day", "week", "month").contains(group)) dims.add("bucket");
        if (group.equals("agent")) dims.add("bot_path");
        RunFigures.Query q = RunFigures.Query.of(since, Instant.now().plusMillis(1)).finishedOnly();
        if (bot != null) q = q.bot(bot);
        RunFigures.Result res = ctx.runFigures().rows(by, q, dims);
        Map<String, Sums> groups = new TreeMap<>(res.by(r -> Dashboards.key(group, r.bucket() == null ? since : r.bucket(), zone, r.get("bot_path"), null)));
        if (type.equals("number")) {
            Sums all = res.total();
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("value", valueOf(metric, all));
            one.put("count", all.runs);
            return one;
        }
        List<Map<String, Object>> points = new ArrayList<>();
        groups.forEach((k, s) -> { Map<String, Object> p = new LinkedHashMap<>(); p.put("label", k); p.put("value", valueOf(metric, s)); points.add(p); });
        if (group.equals("agent"))
            points.sort((x, y) -> x.get("value") == null ? 1 : y.get("value") == null ? -1 : ((BigDecimal) y.get("value")).compareTo((BigDecimal) x.get("value")));
        return Map.of("points", points.size() > 100 ? points.subList(0, 100) : points);
    }

    /** A group's figure, as the widget's metric names it (null when there is nothing to average). */
    static BigDecimal valueOf(String metric, Sums s) {
        return switch (metric) {
            case "failed" -> BigDecimal.valueOf(s.failed);
            case "success_rate" -> s.successRate() == null ? null : BigDecimal.valueOf(s.successRate()).setScale(1, RoundingMode.HALF_UP);
            case "avg_seconds" -> s.timed == 0 ? null : BigDecimal.valueOf(s.msSum).divide(BigDecimal.valueOf(s.timed * 1000L), 1, RoundingMode.HALF_UP);
            case "hours_saved" -> BigDecimal.valueOf(s.minutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
            default -> BigDecimal.valueOf(s.runs);
        };
    }
}
