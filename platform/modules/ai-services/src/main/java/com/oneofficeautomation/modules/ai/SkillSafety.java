package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.sdk.OoaException;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/**
 * A Prompt Skill's Safety section (upgrade review 20 Dec 2026, B11): the longest answer (max_tokens), how long a call
 * may take (timeout_seconds), personal data masked before the model sees it (mask_pii), the model connections it may
 * use (allowed_connections) and a monthly cost cap (monthly_cost_cap, in the currency of the connections' prices). The
 * first three the toolkit applies on every call; the connections and the cap are checked here on the server before a
 * run is given the skill and before a Try or test calls a model. The month's cost is read from AI governance (each
 * call a skill makes is recorded there as purpose "skill:NAME").
 */
final class SkillSafety {
    private final Db db;

    SkillSafety(Db db) { this.db = db; }

    static void check(Map<?, ?> d) {
        Object max = d.get("max_tokens");
        if (max != null && (!(max instanceof Number n) || n.intValue() < 1 || n.intValue() > 200_000)) throw new OoaException("CR.BAD_INPUT", "Longest answer is between 1 and 200,000 tokens");
        Object t = d.get("timeout_seconds");
        if (t != null && (!(t instanceof Number n) || n.intValue() < 0 || n.intValue() > 3600)) throw new OoaException("CR.BAD_INPUT", "Time limit is between 0 (the model's own) and 3,600 seconds");
        if (d.get("mask_pii") != null && !(d.get("mask_pii") instanceof Boolean)) throw new OoaException("CR.BAD_INPUT", "mask_pii is true or false");
        Object a = d.get("allowed_connections");
        if (a != null) {
            if (!(a instanceof List<?> l) || l.size() > 50) throw new OoaException("CR.BAD_INPUT", "Allowed model connections is a list of up to 50 names");
            for (Object o : l) if (!(o instanceof String s) || s.isBlank() || s.length() > 60) throw new OoaException("CR.BAD_INPUT", "Allowed model connections are names of model connections");
        }
        Object cap = d.get("monthly_cost_cap");
        if (cap != null && (!(cap instanceof Number n) || n.doubleValue() < 0)) throw new OoaException("CR.BAD_INPUT", "The monthly cost cap is a number, 0 or more (empty: no cap)");
    }

    /** The connection must be one the skill allows (when it names any). */
    static void connectionAllowed(Map<?, ?> d, String connection) {
        if (d.get("allowed_connections") instanceof List<?> l && !l.isEmpty() && (connection == null || !l.contains(connection)))
            throw new OoaException("AI.MODEL_NOT_ALLOWED", "This skill may only use the model connections " + String.join(", ", l.stream().map(String::valueOf).toList()),
                "Choose one of them, or change Allowed model connections in the skill's Safety section.");
    }

    /** What the skill's model calls cost this month so far (every currency added up, as the cap is one number). */
    BigDecimal costThisMonth(String skill) {
        Instant from = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        String like = "skill:" + skill.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "@%";
        Map<String, Object> r = db.one("SELECT SUM(cost) AS c FROM ai_calls WHERE ts >= ? AND (purpose = ? OR purpose LIKE ? ESCAPE '!')", from, "skill:" + skill, like);
        Object c = r == null ? null : r.get("c");
        return c instanceof BigDecimal b ? b : c instanceof Number n ? BigDecimal.valueOf(n.doubleValue()) : BigDecimal.ZERO;
    }

    /** Stops when the skill reached its monthly cost cap. */
    void withinCap(String skill, Map<?, ?> d) {
        if (!(d.get("monthly_cost_cap") instanceof Number cap)) return;
        BigDecimal spent = costThisMonth(skill);
        if (spent.compareTo(new BigDecimal(cap.toString())) >= 0)
            throw new OoaException("AI.SKILL_COST_CAP", "The Prompt Skill " + skill + " reached its monthly cost cap (" + spent.stripTrailingZeros().toPlainString() + " of " + cap + ")",
                "The owner raises the cap in the skill's Safety section, or it runs again next month.");
    }
}
