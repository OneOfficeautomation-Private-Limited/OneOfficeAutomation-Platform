package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.*;

/**
 * A calculated field's formula (A8): numbers, {field} references, + - * / and brackets, such as {quantity} * {price}.
 * Nothing else is understood, so a formula can never run code. An empty or non-number field makes the result empty.
 * The console's AppView has the same rules (appCalc.ts), to show the value while the person types; the server works
 * it out again when a button is pressed.
 */
public final class Calc {
    private final String s;
    private final Map<String, Object> fields;
    private int i;

    private Calc(String s, Map<String, Object> fields) { this.s = s; this.fields = fields; }

    /** The formula's value, or null when a field it uses is empty or not a number (or it divides by zero). */
    public static BigDecimal eval(String formula, Map<String, Object> fields) {
        Calc c = new Calc(formula == null ? "" : formula, fields);
        try {
            BigDecimal v = c.sum();
            c.space();
            if (c.i != c.s.length()) throw new OoaException("CR.BAD_INPUT", "The formula '" + formula + "' is not understood at '" + c.s.substring(c.i) + "'");
            return v;
        } catch (Empty e) { return null; }
    }

    /** Checks a formula at save: its syntax, and that every {field} it uses is a field of the page. */
    public static void check(String formula, Set<String> pageFields) {
        if (formula == null || formula.isBlank()) throw new OoaException("CR.BAD_INPUT", "A calculated field needs its formula, such as {quantity} * {price}");
        if (formula.length() > 500) throw new OoaException("CR.BAD_INPUT", "A formula is up to 500 characters");
        Map<String, Object> ones = new HashMap<>();
        for (String r : Apps.refs(formula)) {
            if (!pageFields.contains(r)) throw new OoaException("CR.BAD_INPUT", "The formula uses {" + r + "}, which is not a field on its page");
            ones.put(r, 1);
        }
        eval(formula, ones);
    }

    private static final class Empty extends RuntimeException { Empty() { super(null, null, false, false); } }

    private void space() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

    private BigDecimal sum() {
        BigDecimal v = product();
        for (;;) {
            space();
            if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) { char op = s.charAt(i++); BigDecimal r = product(); v = op == '+' ? v.add(r) : v.subtract(r); }
            else return v;
        }
    }

    private BigDecimal product() {
        BigDecimal v = unary();
        for (;;) {
            space();
            if (i < s.length() && (s.charAt(i) == '*' || s.charAt(i) == '/')) {
                char op = s.charAt(i++);
                BigDecimal r = unary();
                if (op == '*') v = v.multiply(r);
                else { if (r.signum() == 0) throw new Empty(); v = v.divide(r, MathContext.DECIMAL64); }
            } else return v;
        }
    }

    private BigDecimal unary() {
        space();
        if (i < s.length() && s.charAt(i) == '-') { i++; return unary().negate(); }
        return atom();
    }

    private BigDecimal atom() {
        space();
        if (i >= s.length()) throw new OoaException("CR.BAD_INPUT", "The formula '" + s + "' ends too soon");
        char ch = s.charAt(i);
        if (ch == '(') { i++; BigDecimal v = sum(); space(); if (i >= s.length() || s.charAt(i) != ')') throw new OoaException("CR.BAD_INPUT", "The formula '" + s + "' misses a )"); i++; return v; }
        if (ch == '{') {
            int end = s.indexOf('}', i);
            if (end < 0) throw new OoaException("CR.BAD_INPUT", "The formula '" + s + "' misses a }");
            String name = s.substring(i + 1, end);
            i = end + 1;
            Object v = fields.get(name);
            if (v == null || String.valueOf(v).isBlank()) throw new Empty();
            try { return new BigDecimal(String.valueOf(v).trim()); } catch (NumberFormatException e) { throw new Empty(); }
        }
        int start = i;
        while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
        if (start == i) throw new OoaException("CR.BAD_INPUT", "The formula '" + s + "' is not understood at '" + s.substring(start) + "'");
        try { return new BigDecimal(s.substring(start, i)); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", "The formula '" + s + "' has a number it cannot read"); }
    }
}
