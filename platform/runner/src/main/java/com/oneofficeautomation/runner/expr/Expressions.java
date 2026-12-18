package com.oneofficeautomation.runner.expr;

import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.SecureString;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OOA Flow expression language: a small sandboxed grammar (no reflection, no method calls,
 * allow-listed functions only). Hand-written Pratt parser with the same semantics as the Python
 * reference; the conformance suite keeps both identical.
 *
 * <pre>  $invoice.total > 1000 and contains(lower($vendor), 'acme')   dateAdd(now(), 30, 'days')  </pre>
 */
public final class Expressions {
    private Expressions() {}

    public static final MathContext MC = MathContext.DECIMAL128;

    // ---------- AST ----------
    sealed interface Node permits Lit, Var, ListLit, Get, Unary, Bin, Call, Interp {}
    record Lit(Object value) implements Node {}
    record Var(String name) implements Node {}
    record ListLit(List<Node> items) implements Node {}
    record Get(Node base, Node key) implements Node {}
    record Unary(String op, Node arg) implements Node {}
    record Bin(String op, Node left, Node right) implements Node {}
    record Call(String fn, List<Node> args) implements Node {}
    /** RU-040: a quoted text with ${...} in it, as 'INV-${tag}': its parts, joined as text when worked out. */
    record Interp(List<Node> parts) implements Node {}

    // ---------- lexer ----------
    record Tok(String kind, String text) {}

    private static final Pattern TOKEN = Pattern.compile(
            "(?<ws>\\s+)|(?<num>\\d+(?:\\.\\d+)?)|(?<str>'(?:[^'\\\\]|\\\\.)*'|\"(?:[^\"\\\\]|\\\\.)*\")"
            + "|(?<var>\\$[A-Za-z_][A-Za-z0-9_]*)|(?<ident>[A-Za-z_][A-Za-z0-9_]*)"
            + "|(?<op>==|!=|<=|>=|&&|\\|\\||[-+*/%<>()\\[\\],.!])");
    private static final String[] GROUPS = {"ws", "num", "str", "var", "ident", "op"};

    public static List<Tok> tokenize(String src) {
        List<Tok> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(src);
        int pos = 0;
        while (pos < src.length()) {
            if (!m.find(pos) || m.start() != pos)
                throw new OoaException("EXPR.INVALID", "Unexpected character '" + src.charAt(pos) + "' at position " + pos + " in: " + src,
                        "Check quotes and operators in the expression.");
            String kind = null;
            for (String g : GROUPS) if (m.group(g) != null) { kind = g; break; }
            String text = m.group(kind);
            pos = m.end();
            if (kind.equals("ws")) continue;
            if (kind.equals("ident") && Set.of("and", "or", "not").contains(text)) kind = "op";
            out.add(new Tok(kind, text));
        }
        out.add(new Tok("eof", ""));
        return out;
    }

    // ---------- parser ----------
    private static final Map<String, Integer> PREC = Map.ofEntries(
            Map.entry("or", 1), Map.entry("||", 1), Map.entry("and", 2), Map.entry("&&", 2),
            Map.entry("==", 3), Map.entry("!=", 3), Map.entry("<", 4), Map.entry("<=", 4), Map.entry(">", 4), Map.entry(">=", 4),
            Map.entry("+", 5), Map.entry("-", 5), Map.entry("*", 6), Map.entry("/", 6), Map.entry("%", 6));

    private static final Map<String, Node> CACHE = new ConcurrentHashMap<>();

    public static Object parse(String src) { return parseNode(src); }

    static Node parseNode(String src) {
        src = plain(src);
        Node n = CACHE.get(src);
        if (n == null) {
            n = new Parser(src).parse();
            if (CACHE.size() < 5000) CACHE.put(src, n);
        }
        return n;
    }

    private static final class Parser {
        final String src; final List<Tok> toks; int i;
        Parser(String src) { this.src = src; this.toks = tokenize(src); }
        Tok peek() { return toks.get(i); }
        Tok next() { return toks.get(i++); }
        OoaException err(String m) { return new OoaException("EXPR.INVALID", m + " in: " + src, "Correct the expression the message names; Help > Expressions lists the functions and their arguments."); }
        void expect(String t) {
            Tok k = next();
            if (!k.text().equals(t)) throw err("Expected '" + t + "' but found '" + (k.text().isEmpty() ? "end" : k.text()) + "'");
        }
        Node parse() {
            Node n = expr(0);
            if (!peek().kind().equals("eof")) throw err("Unexpected '" + peek().text() + "'");
            return n;
        }
        Node expr(int minPrec) {
            Node left = unary();
            while (true) {
                Tok t = peek();
                Integer p = t.kind().equals("op") ? PREC.get(t.text()) : null;
                if (p == null || p < minPrec) return left;
                next();
                left = new Bin(t.text(), left, expr(p + 1));
            }
        }
        Node unary() {
            Tok t = peek();
            if (t.kind().equals("op") && Set.of("not", "!", "-").contains(t.text())) { next(); return new Unary(t.text(), unary()); }
            return postfix(primary());
        }
        Node primary() {
            Tok t = next();
            switch (t.kind()) {
                case "num": return new Lit(new BigDecimal(t.text()));
                case "str": return quoted(t.text().substring(1, t.text().length() - 1));
                case "var": return new Var(t.text().substring(1));
                case "ident": {
                    if (t.text().equals("true") || t.text().equals("false")) return new Lit(t.text().equals("true"));
                    if (t.text().equals("null")) return new Lit(null);
                    expect("(");
                    List<Node> args = new ArrayList<>();
                    if (!peek().text().equals(")")) {
                        args.add(expr(0));
                        while (peek().text().equals(",")) { next(); args.add(expr(0)); }
                    }
                    expect(")");
                    if (!Functions.ALL.containsKey(t.text()))
                        throw new OoaException("EXPR.INVALID", "Unknown function '" + t.text() + "'",
                                "Available: " + String.join(", ", new TreeSet<>(Functions.ALL.keySet())) + ".");
                    return new Call(t.text(), args);
                }
                default:
            }
            if (t.text().equals("(")) { Node n = expr(0); expect(")"); return n; }
            if (t.text().equals("[")) {
                List<Node> items = new ArrayList<>();
                if (!peek().text().equals("]")) {
                    items.add(expr(0));
                    while (peek().text().equals(",")) { next(); items.add(expr(0)); }
                }
                expect("]");
                return new ListLit(items);
            }
            throw err("Unexpected '" + (t.text().isEmpty() ? "end of expression" : t.text()) + "'");
        }
        Node postfix(Node n) {
            while (true) {
                String t = peek().text();
                if (t.equals(".")) {
                    next();
                    Tok k = next();
                    if (!k.kind().equals("ident") && !k.kind().equals("num")) throw err("Expected field name after '.'");
                    n = new Get(n, new Lit(k.text()));
                } else if (t.equals("[")) {
                    next();
                    Node idx = expr(0);
                    expect("]");
                    n = new Get(n, idx);
                } else return n;
            }
        }
        /**
         * RU-040: ${...} inside a quoted text is worked out, as it is in a text field ('INV-${tag}'); \${ keeps it as
         * typed. A text without ${ is a plain literal, as before.
         */
        Node quoted(String body) {
            if (!body.contains("${")) return new Lit(unescape(body));
            List<Node> parts = new ArrayList<>();
            StringBuilder raw = new StringBuilder();
            int k = 0;
            while (k < body.length()) {
                char c = body.charAt(k);
                if (c == '\\' && k + 1 < body.length()) {
                    if (body.charAt(k + 1) == '$') raw.append("\\u0024");   // \$ is a plain $, never the start of ${...}
                    else raw.append(c).append(body.charAt(k + 1));
                    k += 2;
                    continue;
                }
                int close = c == '$' && k + 1 < body.length() && body.charAt(k + 1) == '{' ? body.indexOf('}', k + 2) : -1;
                if (close < 0) { raw.append(c); k++; continue; }
                if (raw.length() > 0) { parts.add(new Lit(unescape(raw.toString()))); raw.setLength(0); }
                String inner = body.substring(k + 2, close);
                if (inner.isBlank()) throw err("Empty ${} in the text '" + body + "'");
                parts.add(parseNode(interpSrc(inner)));
                k = close + 1;
            }
            if (raw.length() > 0) parts.add(new Lit(unescape(raw.toString())));
            return new Interp(parts);
        }

        /**
         * A quoted text's escapes: \\n \\t \\r \\0 \\b \\f \\\\ \\' \\" and \\uXXXX. RU-026: any other backslash stays
         * as typed, so a regular expression keeps it ('ORD-\\d{5}'), as in the Python reference.
         */
        static String unescape(String s) {
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < s.length(); k++) {
                char c = s.charAt(k);
                if (c == '\\' && k + 1 < s.length()) {
                    char e = s.charAt(k + 1);
                    if (e == 'u' && k + 6 <= s.length() && s.substring(k + 2, k + 6).matches("[0-9a-fA-F]{4}")) {
                        sb.append((char) Integer.parseInt(s.substring(k + 2, k + 6), 16));
                        k += 5;
                        continue;
                    }
                    Character r = switch (e) {
                        case 'n' -> '\n'; case 't' -> '\t'; case 'r' -> '\r'; case '0' -> '\0'; case 'b' -> '\b'; case 'f' -> '\f';
                        case '\\', '\'', '"' -> e;
                        default -> null;
                    };
                    if (r == null) sb.append(c);   // not an escape: the backslash stays
                    else { sb.append(r); k++; }
                } else sb.append(c);
            }
            return sb.toString();
        }
    }

    // ---------- evaluation ----------
    public static Object evaluate(String src, Function<String, Object> lookup) {
        try { return eval(parseNode(src), lookup); }
        catch (OoaException e) {
            // RU-033: an error from inside a function names the expression it came from
            if (!"EXPR.INVALID".equals(e.code()) || e.getMessage() == null || e.getMessage().contains(" in: ")) throw e;
            throw new OoaException(e.code(), e.getMessage() + " in: " + src, e.suggestedFix(), e.retryable(), e.details());
        }
    }

    static Object guard(Object v, String where) {
        if (v instanceof SecureString) throw Values.secureLeak(where);
        return v;
    }

    @SuppressWarnings("unchecked")
    static Object eval(Node n, Function<String, Object> lookup) {
        if (n instanceof Lit l) return l.value();
        if (n instanceof Var v) return lookup.apply(v.name());
        if (n instanceof ListLit l) { List<Object> o = new ArrayList<>(); for (Node x : l.items()) o.add(eval(x, lookup)); return o; }
        if (n instanceof Interp t) {
            StringBuilder sb = new StringBuilder();
            for (Node x : t.parts()) sb.append(Values.text(guard(eval(x, lookup), "text interpolation")));
            return sb.toString();
        }
        if (n instanceof Get g) {
            Object base = guard(eval(g.base(), lookup), "field access");
            Object key = eval(g.key(), lookup);
            if (base == null) return null;
            if (base instanceof Map<?, ?> m) {
                String k = key instanceof BigDecimal d ? d.toBigInteger().toString() : String.valueOf(key);
                if (m.containsKey(k) || !(key instanceof BigDecimal d)) return ((Map<String, Object>) m).get(k);
                // a record's column by its position, as $row[0]$ (the first column), when it has no column named 0
                if (m.containsKey("columns") && m.containsKey("rows")) return null;
                try {
                    int idx = d.intValueExact();
                    if (idx < 0 || idx >= m.size()) return null;
                    int i = 0;
                    for (Object v : m.values()) if (i++ == idx) return v;
                } catch (ArithmeticException e) { return null; }
                return null;
            }
            if (base instanceof List<?> list) {
                try { int idx = Values.toNumber(key).intValueExact(); return idx >= 0 && idx < list.size() ? list.get(idx) : null; }
                catch (ArithmeticException | OoaException e) { return null; }
            }
            if (base instanceof String s) {
                try { int idx = Values.toNumber(key).intValueExact(); return idx >= 0 && idx < s.length() ? String.valueOf(s.charAt(idx)) : null; }
                catch (ArithmeticException | OoaException e) { return null; }
            }
            throw new OoaException("EXPR.INVALID", "Cannot read field '" + key + "' of a " + Values.typeName(base), "Read fields only from a dictionary or a record.");
        }
        if (n instanceof Unary u) {
            Object v = eval(u.arg(), lookup);
            if (u.op().equals("-")) return v instanceof Duration d ? d.negated() : num(v, "arithmetic").negate();
            return !truthy(v);
        }
        if (n instanceof Bin b) {
            switch (b.op()) {
                case "and", "&&": return truthy(eval(b.left(), lookup)) && truthy(eval(b.right(), lookup));
                case "or", "||": return truthy(eval(b.left(), lookup)) || truthy(eval(b.right(), lookup));
                default: return binary(b.op(), eval(b.left(), lookup), eval(b.right(), lookup));
            }
        }
        Call c = (Call) n;
        List<Object> args = new ArrayList<>();
        for (Node x : c.args()) args.add(eval(x, lookup));
        if (!Set.of("coalesce", "isEmpty", "if").contains(c.fn())) for (Object a : args) guard(a, "function " + c.fn() + "()");
        return Functions.call(c.fn(), args);
    }

    static BigDecimal num(Object v, String where) { return Values.toNumber(guard(v, where)); }

    public static Object binary(String op, Object a, Object b) {
        guard(a, "operator " + op);
        guard(b, "operator " + op);
        if (Set.of("-", "*", "/", "%").contains(op) && (timeLike(a) || timeLike(b))) return timeArithmetic(op, a, b);
        switch (op) {
            case "+":
                if (a instanceof String || b instanceof String) return Values.text(a) + Values.text(b);
                if (a instanceof List<?> la && b instanceof List<?> lb) { List<Object> o = new ArrayList<>(la); o.addAll(lb); return o; }
                if (timeLike(a) || timeLike(b)) return timeArithmetic(op, a, b);
                return num(a, "arithmetic").add(num(b, "arithmetic"), MC);
            case "-": return num(a, "arithmetic").subtract(num(b, "arithmetic"), MC);
            case "*": return num(a, "arithmetic").multiply(num(b, "arithmetic"), MC);
            case "/": case "%": {
                BigDecimal x = num(a, "arithmetic"), y = num(b, "arithmetic");
                if (y.signum() == 0) throw new OoaException("EXPR.DIV_ZERO", "Division by zero", "Check the divisor before dividing.");
                return op.equals("/") ? x.divide(y, MC) : x.remainder(y, MC);
            }
            case "==": return eqPair(a, b);
            case "!=": return !eqPair(a, b);
            default: {
                Object[] p = cmpPair(a, b);
                int r;
                if (p[0] instanceof BigDecimal x && p[1] instanceof BigDecimal y) r = x.compareTo(y);
                else if (p[0] instanceof String x && p[1] instanceof String y) r = x.compareTo(y);
                else if (p[0] instanceof java.time.LocalDateTime x && p[1] instanceof java.time.LocalDateTime y) r = x.compareTo(y);
                else if (p[0] instanceof LocalTime x && p[1] instanceof LocalTime y) r = x.compareTo(y);
                else if (p[0] instanceof Duration x && p[1] instanceof Duration y) r = x.compareTo(y);
                else throw new OoaException("EXPR.INVALID", "Cannot compare " + Values.typeName(a) + " with " + Values.typeName(b) + " using " + op, "Compare values of the same type; convert one first (number(), text()).");
                return switch (op) { case "<" -> r < 0; case "<=" -> r <= 0; case ">" -> r > 0; default -> r >= 0; };
            }
        }
    }

    private static boolean eqPair(Object a, Object b) {
        Object[] p = cmpPair(a, b);
        return Values.looseEquals(p[0], p[1]);
    }

    private static Object[] cmpPair(Object a, Object b) {
        try {
            if (a instanceof java.time.LocalDateTime && b instanceof String s) return new Object[]{a, Values.toDateTime(s)};
            if (b instanceof java.time.LocalDateTime && a instanceof String s) return new Object[]{Values.toDateTime(s), b};
            if (a instanceof BigDecimal && b instanceof String s) return new Object[]{a, Values.toNumber(s)};
            if (b instanceof BigDecimal && a instanceof String s) return new Object[]{Values.toNumber(s), b};
            if (a instanceof LocalTime && b instanceof String s) return new Object[]{a, Values.toTime(s)};
            if (b instanceof LocalTime && a instanceof String s) return new Object[]{Values.toTime(s), b};
            if (a instanceof Duration && b instanceof String s) return new Object[]{a, Values.toTimeSpan(s)};
            if (b instanceof Duration && a instanceof String s) return new Object[]{Values.toTimeSpan(s), b};
        } catch (OoaException ignored) { }
        return new Object[]{a, b};
    }

    static boolean timeLike(Object v) { return v instanceof Duration || v instanceof LocalTime; }

    /**
     * Arithmetic with a Time or TimeSpan: DateTime or Time plus or minus a TimeSpan, TimeSpan plus or minus a TimeSpan,
     * a TimeSpan times or divided by a Number, and a TimeSpan divided by a TimeSpan (a Number). The time between two
     * DateTimes is timeBetween(), not "-".
     */
    static Object timeArithmetic(String op, Object a, Object b) {
        switch (op) {
            case "+":
                if (b instanceof Duration d) {
                    if (a instanceof LocalDateTime t) return t.plus(d);
                    if (a instanceof LocalTime t) return t.plus(d);
                    if (a instanceof Duration x) return x.plus(d);
                }
                if (a instanceof Duration d) {
                    if (b instanceof LocalDateTime t) return t.plus(d);
                    if (b instanceof LocalTime t) return t.plus(d);
                }
                break;
            case "-":
                if (b instanceof Duration d) {
                    if (a instanceof LocalDateTime t) return t.minus(d);
                    if (a instanceof LocalTime t) return t.minus(d);
                    if (a instanceof Duration x) return x.minus(d);
                }
                if (a instanceof LocalTime && b instanceof LocalTime)
                    throw new OoaException("EXPR.INVALID", "Cannot subtract a Time from a Time with '-'", "Use timeBetween(start, end) for the TimeSpan between two times.");
                break;
            case "*":
                if (a instanceof Duration d && !timeLike(b)) return scale(d, num(b, "arithmetic"));
                if (b instanceof Duration d && !timeLike(a)) return scale(d, num(a, "arithmetic"));
                break;
            case "/":
                if (a instanceof Duration d) {
                    if (b instanceof Duration y) {
                        if (y.isZero()) throw new OoaException("EXPR.DIV_ZERO", "Division by zero", "Check the divisor before dividing.");
                        return Values.totalSeconds(d).divide(Values.totalSeconds(y), MC);
                    }
                    if (!timeLike(b)) {
                        BigDecimal n = num(b, "arithmetic");
                        if (n.signum() == 0) throw new OoaException("EXPR.DIV_ZERO", "Division by zero", "Check the divisor before dividing.");
                        return Duration.ofNanos(Values.totalSeconds(d).movePointRight(9).divide(n, 0, RoundingMode.HALF_UP).longValueExact());
                    }
                }
                break;
            default:
        }
        throw new OoaException("EXPR.INVALID", "Cannot use " + op + " with " + Values.typeName(a) + " and " + Values.typeName(b),
                "Add or subtract a TimeSpan to a DateTime or Time, e.g. $start + timeSpan('2h'); use timeBetween(a, b) for the time between two values.");
    }

    private static Duration scale(Duration d, BigDecimal n) {
        return Duration.ofNanos(Values.totalSeconds(d).movePointRight(9).multiply(n, MC).setScale(0, RoundingMode.HALF_UP).longValueExact());
    }

    public static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof BigDecimal d) return d.signum() != 0;
        if (v instanceof String s) return !s.isEmpty();
        if (v instanceof Collection<?> c) return !c.isEmpty();
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        if (v instanceof SecureString s) return !s.reveal().isEmpty();
        if (v instanceof Duration d) return !d.isZero();
        if (v instanceof com.oneofficeautomation.sdk.BinaryValue b) return b.length() > 0;
        return true;
    }

    // ---------- argument resolution ----------
    /** A variable path: name, then .field or [index] parts. */
    private static final String PATH = "[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+|\\[[^\\]$]+\\])*";
    /** A path as earlier agents wrote it, whose [index] may hold a variable: $policy.rates[$reason]. */
    private static final String EARLIER_PATH = "[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+|\\[[^\\]]+\\])*";
    /**
     * A whole value that is one variable: $path$ (14 Nov 2026) or $path (earlier agents, read as
     * before); keeps its type (a Number stays a Number).
     */
    private static final Pattern REF = Pattern.compile("^\\$(?:" + PATH + "\\$?|" + EARLIER_PATH + ")$");
    /**
     * In text, ${expression} or $path$ is replaced by the value as text; a $ without a closing $ stays as it is, and
     * so does $F$1 (a closing $ followed by a digit): that is a spreadsheet's fixed cell reference, as in =B2*$F$1.
     */
    private static final Pattern INTERP = Pattern.compile("\\$\\{([^}]*)\\}|\\$(" + PATH + ")\\$(?![0-9])");
    private static final Pattern DELIMITED = Pattern.compile("\\$(" + PATH + ")\\$(?![0-9])");

    /** An expression with every $path$ written $path, the form the parser reads. */
    public static String plain(String src) {
        return src.indexOf('$') < 0 ? src : DELIMITED.matcher(src).replaceAll(m -> Matcher.quoteReplacement("$" + m.group(1)));
    }

    /** A variable name as people may write it ($name$, $name or name): the name alone. */
    public static String nameOf(String ref) {
        String t = ref == null ? "" : ref.trim();
        if (t.startsWith("$")) t = t.substring(1);
        if (t.endsWith("$")) t = t.substring(0, t.length() - 1);
        return t;
    }
    private static final Pattern BARE = Pattern.compile("^\\s*[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+|\\[[^\\]]+\\])*\\s*$");

    /** Inside ${...} a bare path means a variable: ${name} == ${$name}. */
    static String interpSrc(String inner) {
        String t = inner.trim();
        if (BARE.matcher(inner).matches() && !Set.of("true", "false", "null").contains(t)) return "$" + t;
        return inner;
    }

    /**
     * Resolve a step argument: "$a.b[0]" keeps type; "Hi ${name}" interpolates; {"expr": "..."} evaluates;
     * {"literal": "$x"} escapes; maps and lists resolve recursively.
     */
    @SuppressWarnings("unchecked")
    public static Object resolve(Object value, Function<String, Object> lookup) {
        if (value instanceof String s) {
            if (REF.matcher(s).matches()) return evaluate(s, lookup);
            if (s.indexOf('$') >= 0) {
                Matcher m = INTERP.matcher(s);
                StringBuilder sb = new StringBuilder();
                while (m.find()) {
                    String src = m.group(1) != null ? interpSrc(m.group(1)) : "$" + m.group(2);
                    Object v = guard(evaluate(src, lookup), "text interpolation");
                    m.appendReplacement(sb, Matcher.quoteReplacement(Values.text(v)));
                }
                m.appendTail(sb);
                return sb.toString();
            }
            return s;
        }
        if (value instanceof Map<?, ?> m) {
            if (m.size() == 1 && m.containsKey("expr")) return evaluate(String.valueOf(m.get("expr")), lookup);
            if (m.size() == 1 && m.containsKey("literal")) return m.get("literal");
            Map<String, Object> o = new LinkedHashMap<>();
            ((Map<String, Object>) m).forEach((k, v) -> o.put(k, resolve(v, lookup)));
            return o;
        }
        if (value instanceof List<?> l) { List<Object> o = new ArrayList<>(); for (Object x : l) o.add(resolve(x, lookup)); return o; }
        return value;
    }

    /** Variable names referenced by an argument; also surfaces syntax errors at validation time. */
    public static Set<String> references(Object value) {
        Set<String> found = new TreeSet<>();
        walk(value, found);
        return found;
    }

    private static void walk(Object v, Set<String> found) {
        if (v instanceof String s) {
            List<String> srcs = new ArrayList<>();
            if (REF.matcher(s).matches()) srcs.add(s);
            else { Matcher m = INTERP.matcher(s); while (m.find()) srcs.add(m.group(1) != null ? interpSrc(m.group(1)) : "$" + m.group(2)); }
            for (String src : srcs) scan(src, found);
        } else if (v instanceof Map<?, ?> m) {
            if (m.size() == 1 && m.containsKey("literal")) return;
            if (m.size() == 1 && m.containsKey("expr")) { scan(String.valueOf(m.get("expr")), found); return; }
            for (Object x : m.values()) walk(x, found);
        } else if (v instanceof List<?> l) for (Object x : l) walk(x, found);
    }

    private static void scan(String src, Set<String> found) {
        vars(parseNode(src), found);
    }

    /** The variables an expression reads, those inside a quoted text's ${...} (RU-040) included. */
    private static void vars(Node n, Set<String> found) {
        switch (n) {
            case Var v -> found.add(v.name());
            case ListLit l -> l.items().forEach(x -> vars(x, found));
            case Get g -> { vars(g.base(), found); vars(g.key(), found); }
            case Unary u -> vars(u.arg(), found);
            case Bin b -> { vars(b.left(), found); vars(b.right(), found); }
            case Call c -> c.args().forEach(x -> vars(x, found));
            case Interp t -> t.parts().forEach(x -> vars(x, found));
            case Lit l -> { }
        }
    }

    static BigDecimal roundHalfUp(BigDecimal n, int digits) { return n.setScale(digits, RoundingMode.HALF_UP); }
}
