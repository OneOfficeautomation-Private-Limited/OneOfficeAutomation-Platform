package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.*;

import java.math.BigDecimal;
import java.util.*;

/** In-memory tables: {"columns": [...], "rows": [[...], ...]}. Actions return new tables. */
@OoaPackage(id = "ooa.datatable", name = "Data Table", version = "1.0.0",
        description = "Build, filter, sort, search and change in-memory tables.")
public final class DataTablePackage {
    private static final String[] OPS = {"eq", "ne", "gt", "ge", "lt", "le", "contains", "starts_with", "empty", "not_empty"};

    @SuppressWarnings("unchecked")
    static List<String> cols(Map<String, Object> t) { return (List<String>) (List<?>) t.get("columns"); }

    @SuppressWarnings("unchecked")
    static List<List<Object>> rows(Map<String, Object> t) { return (List<List<Object>>) (List<?>) t.get("rows"); }

    static int col(Map<String, Object> t, String name) {
        int i = cols(t).indexOf(name);
        // databases often change the case of column names (CITY for city): one match that differs only in case is used
        if (i < 0 && name != null) {
            for (int k = 0; k < cols(t).size(); k++) if (cols(t).get(k) != null && cols(t).get(k).equalsIgnoreCase(name.strip())) {
                if (i >= 0) { i = -1; break; }
                i = k;
            }
        }
        if (i < 0) throw new ActionException("TABLE.NO_COLUMN", "Column '" + name + "' not found", "Columns: " + String.join(", ", cols(t)) + ".");
        return i;
    }

    static Map<String, Object> copy(Map<String, Object> t, List<List<Object>> newRows) {
        List<Object> rs = new ArrayList<>();
        for (List<Object> r : newRows) rs.add(new ArrayList<>(r));
        return Values.table(new ArrayList<>(cols(t)), rs);
    }

    static Object cell(List<Object> row, int i) { return i < row.size() ? row.get(i) : null; }

    /** Column chosen by name, or by zero-based index when no name is given. */
    static int col(Map<String, Object> t, String name, Integer index) {
        if (name != null && !name.isBlank()) return col(t, name);
        if (index == null) throw new ActionException("TABLE.NO_COLUMN", "Give a column name or a column index", "Fill in 'column' or 'column_index'.");
        if (index < 0 || index >= cols(t).size())
            throw new ActionException("TABLE.NO_COLUMN", "Column index " + index + " is outside the table (" + cols(t).size() + " columns)", "Column indexes start at 0.");
        return index;
    }

    private static final String COL_INDEX = "Zero-based column index; used when 'column' is empty.";

    @Action(id = "from_records", name = "Create from records", category = "Table", idempotent = true, description = "Build a table from a list of dictionaries.",
            panel = "records")
    @Output(name = "table", type = OoaType.TABLE, description = "New table.")
    public Map<String, Object> fromRecords(ActionContext ctx, @Input(name = "records", type = OoaType.LIST, description = "List of dictionaries.") List<Object> records) {
        return Out.of("table", Values.coerce(records, "Table", "records"));
    }

    @Action(id = "to_records", name = "Convert to records", category = "Table", idempotent = true, description = "Turn each row into a dictionary keyed by column name.",
            panel = "table")
    @Output(name = "records", type = OoaType.LIST, description = "List of dictionaries.")
    public Map<String, Object> toRecords(ActionContext ctx, @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table) {
        List<Object> out = new ArrayList<>();
        for (List<Object> r : rows(table)) {
            Map<String, Object> rec = new LinkedHashMap<>();
            for (int i = 0; i < cols(table).size(); i++) rec.put(cols(table).get(i), cell(r, i));
            out.add(rec);
        }
        return Out.of("records", out);
    }

    @Action(id = "filter", name = "Filter rows", category = "Table", idempotent = true,
            description = "Keep (or remove) the rows that meet one or more conditions on their columns, and keep only the columns you need.",
            panel = "table, column, operator, value, match_case, more_conditions, match, keep | columns")
    @Output(name = "table", type = OoaType.TABLE, description = "Filtered table.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Rows kept.")
    public Map<String, Object> filter(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, description = "Column name.") String column,
            @Input(name = "operator", type = OoaType.STRING, enumValues = {"eq", "ne", "gt", "ge", "lt", "le", "contains", "not_contains", "starts_with", "ends_with", "matches", "empty", "not_empty"},
                    description = "Comparison; matches takes a regular expression.") String op,
            @Input(name = "value", required = false, visibleWhen = "operator!=empty|not_empty", description = "Value to compare with (not needed for empty/not_empty).") Object value,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "false", visibleWhen = "operator=eq|ne|contains|not_contains|starts_with|ends_with|matches", description = "Compare text with upper/lower case taken into account.") boolean matchCase,
            // command review D3 (10 Nov 2026), Filter Data Table: more conditions, all or any, keep or remove, some columns
            @Input(name = "more_conditions", type = OoaType.LIST, required = false, description = "More conditions, each a column, a comparison and a value (column, operator, value, match_case).") List<Object> more,
            @Input(name = "match", type = OoaType.STRING, required = false, defaultValue = "\"all\"", enumValues = {"all", "any"},
                    description = "With more conditions: a row must meet all of them, or any one.") String match,
            @Input(name = "keep", type = OoaType.STRING, required = false, defaultValue = "\"matching\"", enumValues = {"matching", "not_matching"},
                    description = "Keep the rows that meet the conditions, or remove them and keep the rest.") String keep,
            @Input(name = "columns", type = OoaType.LIST, required = false, description = "Only these columns in the result, in this order; all of them when empty.") List<Object> columns) {
        List<Object[]> checks = new ArrayList<>();
        checks.add(new Object[] { col(table, column), op, value, matchCase });
        if (more != null) for (int i = 0; i < more.size(); i++) {
            if (!(more.get(i) instanceof Map<?, ?> m)) throw new ActionException("TABLE.BAD_CONDITION", "Condition " + (i + 2) + " is not a column, a comparison and a value",
                    "Give each a column, an operator and a value.");
            String o = m.get("operator") == null ? "eq" : Values.text(m.get("operator"));
            if (!FILTER_OPS.contains(o)) throw new ActionException("TABLE.BAD_CONDITION", "Condition " + (i + 2) + " has an unknown comparison '" + o + "'", "Use one of " + String.join(", ", FILTER_OPS) + ".");
            checks.add(new Object[] { col(table, m.get("column") == null ? null : Values.text(m.get("column"))), o, m.get("value"), Boolean.TRUE.equals(m.get("match_case")) });
        }
        boolean any = "any".equalsIgnoreCase(match == null ? "" : match.strip());
        boolean removing = "not_matching".equalsIgnoreCase(keep == null ? "" : keep.strip());
        List<List<Object>> kept = new ArrayList<>();
        for (List<Object> r : rows(table)) {
            boolean hit = !any;
            for (Object[] k : checks) {
                boolean m = matches(cell(r, (Integer) k[0]), (String) k[1], k[2], (Boolean) k[3]);
                if (any && m) { hit = true; break; }
                if (!any && !m) { hit = false; break; }
            }
            if (hit != removing) kept.add(r);
        }
        Map<String, Object> out = copy(table, kept);
        if (columns != null && !columns.isEmpty()) out = only(out, columns);
        return Out.of("table", out, "count", BigDecimal.valueOf(kept.size()));
    }

    static final List<String> FILTER_OPS = List.of("eq", "ne", "gt", "ge", "lt", "le", "contains", "not_contains", "starts_with", "ends_with", "matches", "empty", "not_empty");

    /** The table with only these columns, in this order. */
    static Map<String, Object> only(Map<String, Object> t, List<Object> names) {
        List<Integer> at = new ArrayList<>();
        List<String> header = new ArrayList<>();
        for (Object n : names) { int i = col(t, Values.text(n)); at.add(i); header.add(cols(t).get(i)); }
        List<Object> rs = new ArrayList<>();
        for (List<Object> r : rows(t)) { List<Object> row = new ArrayList<>(); for (int i : at) row.add(cell(r, i)); rs.add(row); }
        return Values.table(header, rs);
    }

    static boolean matches(Object cell, String op, Object value) { return matches(cell, op, value, false); }

    static boolean matches(Object cell, String op, Object value, boolean matchCase) {
        java.util.function.Function<Object, String> t = v -> matchCase ? Values.text(v) : Values.text(v).toLowerCase(Locale.ROOT);
        switch (op) {
            case "empty": return cell == null || "".equals(cell);
            case "not_empty": return !(cell == null || "".equals(cell));
            case "contains": return t.apply(cell).contains(t.apply(value));
            case "not_contains": return !t.apply(cell).contains(t.apply(value));
            case "starts_with": return t.apply(cell).startsWith(t.apply(value));
            case "ends_with": return t.apply(cell).endsWith(t.apply(value));
            case "matches":
                try { return java.util.regex.Pattern.compile(Values.text(value), matchCase ? 0 : java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE).matcher(Values.text(cell)).find(); }
                catch (java.util.regex.PatternSyntaxException e) { throw new ActionException("TABLE.BAD_REGEX", "Invalid regular expression: " + e.getDescription(), "Escape special characters such as ( ) [ ] . *"); }
            default:
                int r = ListPackage.compare(cell, value, !matchCase);
                return switch (op) { case "eq" -> r == 0; case "ne" -> r != 0; case "gt" -> r > 0; case "ge" -> r >= 0; case "lt" -> r < 0; default -> r <= 0; };
        }
    }

    @Action(id = "sort", name = "Sort", category = "Table", idempotent = true, description = "Sort rows by a column.",
            panel = "table, (Sort by column: Name = column / Position = column_index), descending | ignore_case, then_by")
    @Output(name = "table", type = OoaType.TABLE, description = "Sorted table.")
    public Map<String, Object> sort(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Column name.") String column,
            @Input(name = "descending", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Largest first.") boolean desc,
            @Input(name = "column_index", type = OoaType.NUMBER, required = false, min = 0, description = COL_INDEX) Integer columnIndex,
            @Input(name = "ignore_case", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Sort text without regard to upper/lower case.") boolean ignoreCase,
            @Input(name = "then_by", type = OoaType.LIST, required = false, description = "Further column names that order rows with equal values, in the same direction.") List<Object> thenBy) {
        List<Integer> keys = new ArrayList<>();
        keys.add(col(table, column, columnIndex));
        if (thenBy != null) for (Object k : thenBy) keys.add(col(table, Values.text(k)));
        List<List<Object>> rs = new ArrayList<>(rows(table));
        Comparator<List<Object>> cmp = (a, b) -> {
            for (int c : keys) { int r = ListPackage.compare(cell(a, c), cell(b, c), ignoreCase); if (r != 0) return r; }
            return 0;
        };
        rs.sort(desc ? cmp.reversed() : cmp);
        return Out.of("table", copy(table, rs));
    }

    @Action(id = "get_value", name = "Get value", category = "Table", idempotent = true, description = "Read one cell by zero-based row number and column name.",
            panel = "table, row, (Column: By name = column / By position = column_index)")
    @Output(name = "value", description = "Cell value.")
    public Map<String, Object> getValue(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "row", type = OoaType.NUMBER, min = 0, description = "Zero-based row number.") int row,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Column name.") String column,
            @Input(name = "column_index", type = OoaType.NUMBER, required = false, min = 0, description = COL_INDEX) Integer columnIndex) {
        int c = col(table, column, columnIndex);
        if (row < 0 || row >= rows(table).size()) throw new ActionException("TABLE.NO_ROW", "Row " + row + " does not exist (table has " + rows(table).size() + " rows)", "Row numbers start at 0.");
        return Out.of("value", cell(rows(table).get(row), c));
    }

    @Action(id = "set_value", name = "Set value", category = "Table", idempotent = true, description = "Change one cell.",
            panel = "table, row, (Column: By name = column / By position = column_index), value")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    public Map<String, Object> setValue(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "row", type = OoaType.NUMBER, min = 0, description = "Zero-based row number.") int row,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Column name.") String column,
            @Input(name = "value", required = false, description = "New value.") Object value,
            @Input(name = "column_index", type = OoaType.NUMBER, required = false, min = 0, description = COL_INDEX) Integer columnIndex) {
        int c = col(table, column, columnIndex);
        Map<String, Object> out = copy(table, rows(table));
        if (row < 0 || row >= rows(out).size()) throw new ActionException("TABLE.NO_ROW", "Row " + row + " does not exist", "Give a row number that the table has (the first row is 1).");
        List<Object> r = rows(out).get(row);
        while (r.size() <= c) r.add(null);
        r.set(c, value);
        return Out.of("table", out);
    }

    @Action(id = "add_row", name = "Add row", category = "Table", idempotent = true,
            description = "Append a row: a Dictionary of column values, or a List of values in column order.",
            panel = "table, values")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    @SuppressWarnings("unchecked")
    public Map<String, Object> addRow(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "values", type = OoaType.ANY, description = "Column name to value (Dictionary), or the values in column order (List).") Object values) {
        List<String> columns = cols(table);
        List<Object> r = new ArrayList<>();
        if (values instanceof List<?> list) {
            if (list.size() > columns.size())
                throw new ActionException("TABLE.TOO_MANY_VALUES", list.size() + " values for " + columns.size() + " columns", "Give at most one value per column: " + String.join(", ", columns) + ".");
            r.addAll(list);
            while (r.size() < columns.size()) r.add(null);
        } else if (values instanceof Map<?, ?> m) {
            for (Object k : m.keySet()) col(table, String.valueOf(k));
            for (String c : columns) r.add(((Map<String, Object>) m).get(c));
        } else throw new ActionException("TABLE.BAD_ROW", "The row must be a Dictionary of column values or a List of values", "For example {\"Name\": \"Ann\"} or [\"Ann\", 42].");
        Map<String, Object> out = copy(table, rows(table));
        rows(out).add(r);
        return Out.of("table", out);
    }

    @Action(id = "remove_duplicates", name = "Remove duplicate rows", category = "Table", idempotent = true,
            description = "Keep the first row for each distinct value of the chosen columns (all columns when empty).",
            panel = "table, columns")
    @Output(name = "table", type = OoaType.TABLE, description = "Table without duplicates.")
    public Map<String, Object> removeDuplicates(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "columns", type = OoaType.LIST, required = false, description = "Columns that define a duplicate.") List<Object> columns) {
        List<Integer> idx = new ArrayList<>();
        if (columns == null || columns.isEmpty()) for (int i = 0; i < cols(table).size(); i++) idx.add(i);
        else for (Object c : columns) idx.add(col(table, Values.text(c)));
        Set<String> seen = new HashSet<>();
        List<List<Object>> kept = new ArrayList<>();
        for (List<Object> r : rows(table)) {
            List<Object> key = new ArrayList<>();
            for (int i : idx) key.add(Values.toJsonable(cell(r, i)) instanceof BigDecimal d ? d.stripTrailingZeros() : cell(r, i));
            if (seen.add(JsonLite.canonical(key))) kept.add(r);
        }
        return Out.of("table", copy(table, kept));
    }

    @Action(id = "row_count", name = "Row count", category = "Table", idempotent = true, description = "Number of rows.",
            panel = "table, non_empty_only")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of rows.")
    public Map<String, Object> rowCount(ActionContext ctx, @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "non_empty_only", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Count only rows with at least one value; rows whose cells are all empty are skipped.") boolean nonEmptyOnly) {
        if (!nonEmptyOnly) return Out.of("count", BigDecimal.valueOf(rows(table).size()));
        int n = 0;
        for (List<Object> r : rows(table)) if (r.stream().anyMatch(v -> !matches(v, "empty", null))) n++;
        return Out.of("count", BigDecimal.valueOf(n));
    }

    public Map<String, Object> rowCount(ActionContext ctx, Map<String, Object> table) { return rowCount(ctx, table, false); }

    public Map<String, Object> sumColumn(ActionContext ctx, Map<String, Object> table, String column) { return sumColumn(ctx, table, column, "error", null); }

    @Action(id = "sum_column", name = "Sum column", category = "Table", idempotent = true,
            description = "Add up the numeric values in a column; empty cells are ignored, and text such as 1,000.50 or $ 12 is read as a number.",
            panel = "table, column | if_not_number, locale")
    @Output(name = "total", type = OoaType.NUMBER, description = "Sum.")
    @Output(name = "skipped", type = OoaType.NUMBER, description = "Cells that were not numbers and were left out (if_not_number = skip).")
    public Map<String, Object> sumColumn(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, description = "Column name.") String column,
            @Input(name = "if_not_number", type = OoaType.STRING, required = false, defaultValue = "\"error\"", enumValues = {"error", "skip"},
                    description = "A cell that is not a number: error stops and names its row; skip leaves it out and counts it in skipped.") String ifNotNumber,
            @Input(name = "locale", type = OoaType.STRING, required = false, defaultValue = "\"en-US\"",
                    description = "How numbers written as text use separators, e.g. en-US (1,000.50) or de-DE (1.000,50).") String locale) {
        int c = col(table, column);
        boolean skip = "skip".equalsIgnoreCase(ifNotNumber);
        StringPackage text = new StringPackage();
        BigDecimal t = BigDecimal.ZERO;
        int row = 0, skipped = 0;
        for (List<Object> r : rows(table)) {
            row++;
            Object v = cell(r, c);
            if (v == null || (v instanceof String s && s.isBlank())) continue;
            BigDecimal n;
            if (v instanceof Number num) n = Values.toNumber(num);
            else {
                // text written with grouping separators or a currency sign ("1,000.50", "$ 12") counts too
                try { n = (BigDecimal) text.toNumber(ctx, Values.text(v), locale, null, null, true).get("result"); }
                catch (ActionException e) {
                    if (skip) { skipped++; continue; }
                    throw new ActionException("DATATABLE.NOT_A_NUMBER", "Row " + row + " of column '" + column + "' is '" + Values.text(v) + "', not a number",
                            "Fix the value, or set if_not_number to skip to leave such cells out.", false, Map.of("row", BigDecimal.valueOf(row)));
                }
            }
            t = t.add(n);
        }
        return Out.of("total", t, "skipped", BigDecimal.valueOf(skipped));
    }

    @Action(id = "aggregate", name = "Group and summarise", category = "Table", idempotent = true,
            description = "Group rows by one or more columns and compute count, sum, average, minimum, maximum, first or last per group; without group columns, one summary row.",
            panel = "table, group_by, summaries | sort_groups")
    @Output(name = "table", type = OoaType.TABLE, description = "One row per group: the group columns, then one column per summary.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of groups.")
    public Map<String, Object> aggregate(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "group_by", type = OoaType.LIST, required = false, description = "Columns to group by, e.g. [\"Vendor\"]; one summary row for the whole table when empty.") List<Object> groupBy,
            @Input(name = "summaries", type = OoaType.DICTIONARY, description = "New column name to 'function:column', e.g. {\"Total\": \"sum:Amount\", \"Invoices\": \"count\"}. Functions: count, sum, avg, min, max, first, last, count_distinct.",
                    example = "{\"Total\": \"sum:Amount\", \"Invoices\": \"count\"}") Map<String, Object> summaries,
            @Input(name = "sort_groups", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Order the groups by their group values; in order of first appearance when off.") boolean sortGroups) {
        List<String> keys = new ArrayList<>();
        if (groupBy != null) for (Object g : groupBy) {
            if (g == null || String.valueOf(g).isBlank()) throw new ActionException("TABLE.NO_COLUMN", "An empty column name in Group by", "Remove the empty entry or give the column's name.");
            keys.add(String.valueOf(g));
        }
        int[] keyCols = keys.stream().mapToInt(k -> col(table, k)).toArray();
        record Sum(String name, String fn, int col) {}
        List<Sum> sums = new ArrayList<>();
        if (summaries == null || summaries.isEmpty())
            throw new ActionException("TABLE.BAD_SUMMARY", "No summaries given", "Give at least one, e.g. {\"Total\": \"sum:Amount\"}.");
        for (Map.Entry<String, Object> e : summaries.entrySet()) {
            String spec = e.getValue() == null ? "" : String.valueOf(e.getValue()).strip();
            if (spec.isEmpty()) throw new ActionException("TABLE.BAD_SUMMARY", "The new column '" + e.getKey() + "' has no summary", "Write what it holds, e.g. sum:Amount or count.");
            String fn = (spec.contains(":") ? spec.substring(0, spec.indexOf(':')) : spec).strip().toLowerCase(Locale.ROOT);
            String column = spec.contains(":") ? spec.substring(spec.indexOf(':') + 1).strip() : null;
            if (!Set.of("count", "sum", "avg", "min", "max", "first", "last", "count_distinct").contains(fn))
                throw new ActionException("TABLE.BAD_SUMMARY", "Unknown summary '" + fn + "' for " + e.getKey(), "Use count, sum, avg, min, max, first, last or count_distinct.");
            if (column == null && !fn.equals("count"))
                throw new ActionException("TABLE.BAD_SUMMARY", "Summary '" + fn + "' for " + e.getKey() + " needs a column", "Write it as " + fn + ":ColumnName.");
            sums.add(new Sum(e.getKey(), fn, column == null ? -1 : col(table, column)));
        }
        Map<List<Object>, List<List<Object>>> groups = new LinkedHashMap<>();
        for (List<Object> r : rows(table)) {
            List<Object> key = new ArrayList<>();
            for (int c : keyCols) key.add(keyOf(cell(r, c)));
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
        }
        List<Map.Entry<List<Object>, List<List<Object>>>> ordered = new ArrayList<>(groups.entrySet());
        if (sortGroups) ordered.sort((a, b) -> {
            for (int i = 0; i < a.getKey().size(); i++) {
                int c = compareCells(a.getKey().get(i), b.getKey().get(i));
                if (c != 0) return c;
            }
            return 0;
        });
        List<List<Object>> out = new ArrayList<>();
        for (Map.Entry<List<Object>, List<List<Object>>> g : ordered) {
            List<Object> row = new ArrayList<>();
            List<Object> first = g.getValue().get(0);
            for (int c : keyCols) row.add(cell(first, c));
            for (Sum s : sums) {
                List<Object> vals = new ArrayList<>();
                if (s.col() >= 0) for (List<Object> r : g.getValue()) { Object v = cell(r, s.col()); if (v != null && !"".equals(v)) vals.add(v); }
                row.add(switch (s.fn()) {
                    case "count" -> BigDecimal.valueOf(s.col() < 0 ? g.getValue().size() : vals.size());
                    case "count_distinct" -> BigDecimal.valueOf(vals.stream().map(DataTablePackage::keyOf).distinct().count());
                    case "sum" -> vals.stream().map(Values::toNumber).reduce(BigDecimal.ZERO, BigDecimal::add);
                    case "avg" -> vals.isEmpty() ? null : vals.stream().map(Values::toNumber).reduce(BigDecimal.ZERO, BigDecimal::add)
                            .divide(BigDecimal.valueOf(vals.size()), java.math.MathContext.DECIMAL64).stripTrailingZeros();
                    case "min" -> vals.stream().min(DataTablePackage::compareCells).orElse(null);
                    case "max" -> vals.stream().max(DataTablePackage::compareCells).orElse(null);
                    case "first" -> vals.isEmpty() ? null : vals.get(0);
                    default -> vals.isEmpty() ? null : vals.get(vals.size() - 1);
                });
            }
            out.add(row);
        }
        List<String> columns = new ArrayList<>(keys);
        for (Sum s : sums) columns.add(s.name());
        return Out.of("table", Values.table(columns, new ArrayList<>(out)), "count", BigDecimal.valueOf(out.size()));
    }

    /** Numbers by value, then text; empty cells first. */
    private static int compareCells(Object a, Object b) {
        if (a == null || "".equals(a)) return b == null || "".equals(b) ? 0 : -1;
        if (b == null || "".equals(b)) return 1;
        try { return Values.toNumber(a).compareTo(Values.toNumber(b)); }
        catch (RuntimeException e) { return String.valueOf(a).compareToIgnoreCase(String.valueOf(b)); }
    }

    @Condition(id = "is_empty", name = "Table is empty", description = "True when the table has no rows.")
    public boolean isEmpty(ActionContext ctx, @Input(name = "table", type = OoaType.TABLE, description = "Table.") Map<String, Object> table) {
        return rows(table).isEmpty();
    }

    private static boolean countIs(int actual, String op, int expected) {
        return switch (op == null ? "eq" : op) {
            case "eq" -> actual == expected; case "ne" -> actual != expected; case "gt" -> actual > expected;
            case "ge" -> actual >= expected; case "lt" -> actual < expected; case "le" -> actual <= expected;
            default -> throw new ActionException("TABLE.BAD_OPERATOR", "Unknown operator '" + op + "'", "Use eq, ne, gt, ge, lt or le.");
        };
    }

    @Condition(id = "row_count_is", name = "Row count is", description = "Compare the number of rows with a number, e.g. more than 0 rows.")
    public boolean rowCountIs(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Table.") Map<String, Object> table,
            @Input(name = "operator", type = OoaType.STRING, required = false, defaultValue = "\"eq\"", enumValues = {"eq", "ne", "gt", "ge", "lt", "le"}, description = "Comparison.") String op,
            @Input(name = "count", type = OoaType.NUMBER, description = "Number to compare with.") int count) {
        return countIs(rows(table).size(), op, count);
    }

    @Condition(id = "column_count_is", name = "Column count is", description = "Compare the number of columns with a number.")
    public boolean columnCountIs(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Table.") Map<String, Object> table,
            @Input(name = "operator", type = OoaType.STRING, required = false, defaultValue = "\"eq\"", enumValues = {"eq", "ne", "gt", "ge", "lt", "le"}, description = "Comparison.") String op,
            @Input(name = "count", type = OoaType.NUMBER, description = "Number to compare with.") int count) {
        return countIs(cols(table).size(), op, count);
    }

    @Condition(id = "has_column", name = "Table has column", description = "True when the table has a column with this name.")
    public boolean hasColumn(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Table.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, description = "Column name.") String column) {
        return cols(table).contains(column);
    }

    @Condition(id = "contains_value", name = "Column contains value", description = "True when any row has this value in the column.")
    public boolean containsValue(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Table.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, description = "Column name.") String column,
            @Input(name = "value", description = "Value to look for.") Object value) {
        int c = col(table, column);
        return rows(table).stream().anyMatch(r -> matches(cell(r, c), "eq", value));
    }

    // ---- Rows and columns ----

    private static List<Object> rowFrom(Map<String, Object> table, Map<String, Object> values) {
        List<Object> r = new ArrayList<>();
        if (values != null) for (String k : values.keySet()) col(table, k);
        for (String c : cols(table)) r.add(values == null ? null : values.get(c));
        return r;
    }

    private static Object keyOf(Object v) {
        Object j = Values.toJsonable(v);
        return j instanceof BigDecimal d ? d.stripTrailingZeros() : j;
    }

    @Action(id = "insert_row", name = "Insert row", category = "Table", idempotent = true,
            description = "Insert a row, given as a dictionary of column values, at a zero-based position.",
            panel = "table, (Insert at: The end = / A position = row), values")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    public Map<String, Object> insertRow(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "row", type = OoaType.NUMBER, required = false, min = 0, description = "Zero-based position for the new row; at the end when empty.") Integer rowAt,
            @Input(name = "values", type = OoaType.DICTIONARY, required = false, description = "Column name to value; missing columns stay empty.") Map<String, Object> values) {
        int n = rows(table).size();
        int row = rowAt == null ? n : rowAt;
        if (row < 0 || row > n) throw new ActionException("TABLE.NO_ROW", "Row position " + row + " is outside the table (" + n + " rows)", "Use a position from 0 to " + n + ".");
        Map<String, Object> out = copy(table, rows(table));
        rows(out).add(row, rowFrom(table, values));
        return Out.of("table", out);
    }

    @Action(id = "delete_row", name = "Delete rows", category = "Table", idempotent = true,
            description = "Delete the row at a position, or every row where a column equals a value.",
            panel = "table, (Rows to delete: The row at a position = row / Rows where a column matches = column, value)")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Rows deleted.")
    public Map<String, Object> deleteRow(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "row", type = OoaType.NUMBER, required = false, min = 0, description = "Zero-based row to delete.") Integer row,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Column to match (used when row is empty).") String column,
            @Input(name = "value", required = false, visibleWhen = "column!=", description = "Delete rows whose column equals this value.") Object value) {
        List<List<Object>> kept = new ArrayList<>(rows(table));
        int before = kept.size();
        if (row != null) {
            if (row < 0 || row >= before) throw new ActionException("TABLE.NO_ROW", "Row " + row + " does not exist (table has " + before + " rows)", "Row numbers start at 0.");
            kept.remove((int) row);
        } else if (column != null && !column.isBlank()) {
            int c = col(table, column);
            kept.removeIf(r -> matches(cell(r, c), "eq", value));
        } else throw new ActionException("TABLE.NOTHING_TO_DELETE", "Give a row number, or a column and value", "Fill in 'row' or 'column' and 'value'.");
        return Out.of("table", copy(table, kept), "count", BigDecimal.valueOf(before - kept.size()));
    }

    @Action(id = "insert_column", name = "Insert column", category = "Table", idempotent = true,
            description = "Add a column at the end or at a zero-based position, filled with a default value or with the values of a column of another table.",
            panel = "table, (Insert at: The end = / A position = position), name, (Fill with: A default value = default_value / A column of another table = source_table, source_column, source_column_index) | column_type")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    @SuppressWarnings("unchecked")
    public Map<String, Object> insertColumn(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "name", type = OoaType.STRING, description = "New column name.") String name,
            @Input(name = "default_value", required = false, description = "Value for every existing row; empty when not set.") Object def,
            @Input(name = "position", type = OoaType.NUMBER, required = false, min = 0, description = "Zero-based column position; at the end when empty.") Integer position,
            @Input(name = "source_table", type = OoaType.TABLE, required = false, description = "Table whose column is copied into the new column, row by row; rows it does not have get the default value.") Map<String, Object> sourceTable,
            @Input(name = "source_column", type = OoaType.STRING, required = false, description = "Name of the column of source_table to copy.") String sourceColumn,
            @Input(name = "source_column_index", type = OoaType.NUMBER, required = false, min = 0, description = "Zero-based index of the column of source_table to copy; used when source_column is empty.") Integer sourceColumnIndex,
            @Input(name = "column_type", type = OoaType.STRING, required = false, enumValues = {"String", "Number", "DateTime", "Boolean"},
                    description = "Convert the new column's values to this type; kept as they are when empty.") String columnType) {
        if (name == null || name.isBlank()) throw new ActionException("TABLE.BAD_COLUMN_NAME", "Column name is empty", "Give the new column a name.");
        if (cols(table).contains(name)) throw new ActionException("TABLE.COLUMN_EXISTS", "Column '" + name + "' already exists", "Choose a different name.");
        boolean typed = columnType != null && !columnType.isBlank();
        if (typed && !List.of("String", "Number", "DateTime", "Boolean").contains(columnType))
            throw new ActionException("TABLE.BAD_TYPE", "Unknown column type '" + columnType + "'", "Use String, Number, DateTime or Boolean.");
        int width = cols(table).size();
        int at = position == null ? width : position;
        if (at < 0 || at > width) throw new ActionException("TABLE.BAD_POSITION", "Column position " + at + " is outside 0.." + width, "Use a position from 0 to " + width + ".");
        List<Object> source = null;
        if (sourceTable != null) {
            boolean byName = sourceColumn != null && !sourceColumn.isBlank();
            if (!byName && sourceColumnIndex == null)
                throw new ActionException("TABLE.NO_COLUMN", "No column of source_table chosen", "Fill in 'source_column' or 'source_column_index'.");
            int sc = col(sourceTable, sourceColumn, sourceColumnIndex);
            source = new ArrayList<>();
            for (List<Object> r : rows(sourceTable)) source.add(cell(r, sc));
        }
        List<String> newCols = new ArrayList<>(cols(table));
        newCols.add(at, name);
        List<Object> rs = new ArrayList<>();
        List<List<Object>> old = rows(table);
        int count = source == null ? old.size() : Math.max(old.size(), source.size());
        for (int i = 0; i < count; i++) {
            List<Object> nr = new ArrayList<>(i < old.size() ? old.get(i) : List.of());
            while (nr.size() < width) nr.add(null);
            nr.add(at, source != null && i < source.size() ? source.get(i) : def);
            rs.add(nr);
        }
        Map<String, Object> out = Values.table(newCols, rs);
        if (typed) out = (Map<String, Object>) changeColumnType(ctx, out, name, columnType, null, null).get("table");
        return Out.of("table", out);
    }

    public Map<String, Object> insertColumn(ActionContext ctx, Map<String, Object> table, String name, Object def, Integer position) {
        return insertColumn(ctx, table, name, def, position, null, null, null, null);
    }

    @Action(id = "add_column_from_list", name = "Add column from list", category = "Table", idempotent = true,
            description = "Add a column at the start, the end or a zero-based position, filled with the items of a list row by row; a longer list adds rows.",
            panel = "table, list, name, (Insert at: The end = / A position = position)")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    public Map<String, Object> addColumnFromList(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Table to add the column to.") Map<String, Object> table,
            @Input(name = "list", type = OoaType.LIST, description = "Items for the new column: the first item goes in the first row, and so on. Rows beyond the list stay empty.") List<Object> list,
            @Input(name = "name", type = OoaType.STRING, description = "New column name.") String name,
            @Input(name = "position", type = OoaType.NUMBER, required = false, min = 0, description = "Zero-based column position (0 = first); at the end when empty.") Integer position) {
        if (list == null) throw new ActionException("TABLE.NO_LIST", "No list given", "Pass the list whose items fill the new column.");
        List<Object> asRows = new ArrayList<>();
        for (Object x : list) asRows.add(new ArrayList<>(Collections.singletonList(x)));
        Map<String, Object> source = Values.table(new ArrayList<>(List.of("items")), asRows);
        return insertColumn(ctx, table, name, null, position, source, null, 0, null);
    }

    @Action(id = "delete_column", name = "Delete column", category = "Table", idempotent = true, description = "Remove a column and its values.",
            panel = "table, (Column to delete: By name = column / By position = column_index)")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    public Map<String, Object> deleteColumn(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Column to remove.") String column,
            @Input(name = "column_index", type = OoaType.NUMBER, required = false, min = 0, description = COL_INDEX) Integer columnIndex) {
        int c = col(table, column, columnIndex);
        List<String> newCols = new ArrayList<>(cols(table));
        newCols.remove(c);
        List<Object> rs = new ArrayList<>();
        for (List<Object> r : rows(table)) { List<Object> nr = new ArrayList<>(r); if (c < nr.size()) nr.remove(c); rs.add(nr); }
        return Out.of("table", Values.table(newCols, rs));
    }

    @Action(id = "column_count", name = "Column count", category = "Table", idempotent = true, description = "Number of columns.",
            panel = "table, non_empty_only")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of columns.")
    public Map<String, Object> columnCount(ActionContext ctx, @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "non_empty_only", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Count only columns with at least one value.") boolean nonEmptyOnly) {
        if (!nonEmptyOnly) return Out.of("count", BigDecimal.valueOf(cols(table).size()));
        int n = 0;
        for (int c = 0; c < cols(table).size(); c++) { final int ci = c; if (rows(table).stream().anyMatch(r -> !matches(cell(r, ci), "empty", null))) n++; }
        return Out.of("count", BigDecimal.valueOf(n));
    }

    @Action(id = "column_name", name = "Column name", category = "Table", idempotent = true, description = "Return the name of the column at a zero-based index.",
            panel = "table, column_index")
    @Output(name = "name", type = OoaType.STRING, description = "Column name.")
    public Map<String, Object> columnName(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "column_index", type = OoaType.NUMBER, min = 0, description = "Zero-based column index.") int index) {
        return Out.of("name", cols(table).get(col(table, null, index)));
    }

    @Action(id = "rename_column", name = "Rename column", category = "Table", idempotent = true, description = "Give a column a new name; its values stay as they are.",
            panel = "table, (Column: By name = column / By position = column_index), new_name")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    public Map<String, Object> renameColumn(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Current column name.") String column,
            @Input(name = "new_name", type = OoaType.STRING, description = "New column name.") String newName,
            @Input(name = "column_index", type = OoaType.NUMBER, required = false, min = 0, description = COL_INDEX) Integer columnIndex) {
        int c = col(table, column, columnIndex);
        if (newName == null || newName.isBlank()) throw new ActionException("TABLE.BAD_COLUMN_NAME", "The new column name is empty", "Give the column a name.");
        if (cols(table).contains(newName) && !cols(table).get(c).equals(newName)) throw new ActionException("TABLE.COLUMN_EXISTS", "Column '" + newName + "' already exists", "Choose a different name.");
        Map<String, Object> out = copy(table, rows(table));
        @SuppressWarnings("unchecked") List<Object> names = (List<Object>) out.get("columns");
        names.set(c, newName);
        return Out.of("table", out);
    }

    @Action(id = "column_names", name = "Column names", category = "Table", idempotent = true, description = "List the column names in order.",
            panel = "table")
    @Output(name = "names", type = OoaType.LIST, description = "Column names.")
    public Map<String, Object> columnNames(ActionContext ctx, @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table) {
        return Out.of("names", new ArrayList<Object>(cols(table)));
    }

    /**
     * G1/G2: ready-made date formats, by name, for Change column type: ISO 8601 and RFC 1123 forms.
     * A value with a time zone or offset is turned into UTC, as every DateTime is.
     */
    static final Map<String, java.time.format.DateTimeFormatter> NAMED_FORMATS = Map.ofEntries(
            Map.entry("ISO_DATE", java.time.format.DateTimeFormatter.ISO_DATE),
            Map.entry("ISO_LOCAL_DATE", java.time.format.DateTimeFormatter.ISO_LOCAL_DATE),
            Map.entry("ISO_OFFSET_DATE", java.time.format.DateTimeFormatter.ISO_OFFSET_DATE),
            Map.entry("BASIC_ISO_DATE", java.time.format.DateTimeFormatter.BASIC_ISO_DATE),
            Map.entry("ISO_DATE_TIME", java.time.format.DateTimeFormatter.ISO_DATE_TIME),
            Map.entry("ISO_LOCAL_DATE_TIME", java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME),
            Map.entry("ISO_OFFSET_DATE_TIME", java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            Map.entry("ISO_ZONED_DATE_TIME", java.time.format.DateTimeFormatter.ISO_ZONED_DATE_TIME),
            Map.entry("ISO_INSTANT", java.time.format.DateTimeFormatter.ISO_INSTANT.withZone(java.time.ZoneOffset.UTC)),
            Map.entry("ISO_ORDINAL_DATE", java.time.format.DateTimeFormatter.ISO_ORDINAL_DATE),
            Map.entry("ISO_WEEK_DATE", java.time.format.DateTimeFormatter.ISO_WEEK_DATE),
            Map.entry("RFC_1123_DATE_TIME", java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME));

    private static java.time.LocalDateTime asDateTime(java.time.temporal.TemporalAccessor t) {
        if (t instanceof java.time.ZonedDateTime z) return z.withZoneSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime();
        if (t instanceof java.time.LocalDate d) return d.atStartOfDay();
        return (java.time.LocalDateTime) t;
    }

    @Action(id = "create_table", name = "Create empty table", category = "Table", idempotent = true,
            description = "Make a table with the columns you name (or a number of columns) and a number of empty rows, ready to fill.",
            panel = "(Columns: By name = columns / A number of them = column_count), rows")
    @Output(name = "table", type = OoaType.TABLE, description = "The new table.")
    public Map<String, Object> createTable(ActionContext ctx,
            @Input(name = "columns", type = OoaType.LIST, required = false, description = "Column names, in order.") List<Object> columns,
            @Input(name = "column_count", type = OoaType.NUMBER, required = false, min = 1, max = 1000, description = "Number of columns, named Column1, Column2 ...") Integer columnCount,
            @Input(name = "rows", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, max = 100000, description = "Number of empty rows.") int rows) {
        List<String> names = new ArrayList<>();
        if (columns != null && !columns.isEmpty()) for (Object o : columns) names.add(String.valueOf(o).strip());
        else if (columnCount != null) for (int i = 1; i <= columnCount; i++) names.add("Column" + i);
        else throw new ActionException("TABLE.NO_COLUMNS", "Give the columns, or how many there are", "Fill in columns (names) or column_count.");
        if (new HashSet<>(names).size() != names.size() || names.contains(""))
            throw new ActionException("TABLE.BAD_COLUMN", "Column names must be filled in and different", "Check the list of column names.");
        if (rows < 0 || rows > 100000) throw new ActionException("TABLE.BAD_ROWS", "rows must be between 0 and 100000", "Use a smaller number of rows.");
        List<Object> rs = new ArrayList<>();
        for (int i = 0; i < rows; i++) { List<Object> r = new ArrayList<>(); for (int j = 0; j < names.size(); j++) r.add(null); rs.add(r); }
        return Out.of("table", Values.table(new ArrayList<>(names), rs));
    }

    @Action(id = "change_column_type", name = "Change column type", category = "Table", idempotent = true,
            description = "Convert every value in a column to String, Number, DateTime or Boolean; empty cells stay empty.",
            panel = "table, (Column: By name = column / By position = column_index), type, date_format")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    public Map<String, Object> changeColumnType(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Column to convert.") String column,
            @Input(name = "type", type = OoaType.STRING, enumValues = {"String", "Number", "DateTime", "Boolean"}, description = "Target type.") String type,
            @Input(name = "column_index", type = OoaType.NUMBER, required = false, min = 0, description = COL_INDEX) Integer columnIndex,
            @Input(name = "date_format", type = OoaType.STRING, required = false, visibleWhen = "type=DateTime", description = "Pattern of the text when converting to DateTime, e.g. dd/MM/yyyy, or a ready format: ISO_DATE, ISO_LOCAL_DATE_TIME, ISO_OFFSET_DATE_TIME, BASIC_ISO_DATE, RFC_1123_DATE_TIME...; ISO dates when empty.") String dateFormat) {
        int c = col(table, column, columnIndex);
        if (column == null || column.isBlank()) column = cols(table).get(c);
        if (!List.of("String", "Number", "DateTime", "Boolean").contains(type))
            throw new ActionException("TABLE.BAD_TYPE", "Unknown column type '" + type + "'", "Use String, Number, DateTime or Boolean.");
        Map<String, Object> out = copy(table, rows(table));
        List<List<Object>> rs = rows(out);
        for (int i = 0; i < rs.size(); i++) {
            List<Object> r = rs.get(i);
            Object v = cell(r, c);
            if (c >= r.size()) continue;
            if (v == null || (!type.equals("String") && v instanceof String s && s.isBlank())) { r.set(c, null); continue; }
            Object conv;
            try {
                if (type.equals("DateTime") && dateFormat != null && !dateFormat.isBlank() && v instanceof String s) {
                    java.time.format.DateTimeFormatter named = NAMED_FORMATS.get(dateFormat.strip().toUpperCase(Locale.ROOT));
                    java.time.format.DateTimeFormatter f = named != null ? named : DateTimePackage.strictPattern(dateFormat, Locale.ENGLISH);
                    try { conv = named != null ? asDateTime(f.parseBest(s.trim(), java.time.ZonedDateTime::from, java.time.LocalDateTime::from, java.time.LocalDate::from))
                            : dateFormat.contains("H") || dateFormat.contains("h") ? java.time.LocalDateTime.parse(s.trim(), f) : java.time.LocalDate.parse(s.trim(), f).atStartOfDay(); }
                    catch (RuntimeException e) { throw new OoaException("VAR.TYPE_MISMATCH", "not a date", "Give the value as a date, for example 2026-11-13."); }
                    r.set(c, conv);
                    continue;
                }
                conv = Values.coerce(v, type, column);
                if (type.equals("Boolean") && !(conv instanceof Boolean)) throw new OoaException("VAR.TYPE_MISMATCH", "not a Boolean", "Give the value as true or false.");
            } catch (OoaException e) {
                throw new ActionException("TABLE.CONVERT_FAILED", "Row " + i + ", column '" + column + "': cannot convert " + Values.safeRepr(v) + " to " + type,
                        type.equals("Number") ? "Clean the value so it is numeric, e.g. 1234.50." : type.equals("DateTime") ? "Use ISO dates such as 2026-10-18 or 2026-10-18T14:30:00."
                                : type.equals("Boolean") ? "Use true/false, yes/no or 1/0." : "Check the value.");
            }
            r.set(c, conv);
        }
        return Out.of("table", out);
    }

    @Action(id = "clear", name = "Clear rows", category = "Table", idempotent = true, description = "Remove every row but keep the columns.",
            panel = "table")
    @Output(name = "table", type = OoaType.TABLE, description = "Empty table with the same columns.")
    public Map<String, Object> clear(ActionContext ctx, @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table) {
        return Out.of("table", copy(table, List.of()));
    }

    // ---- Combining tables ----

    @Action(id = "join", name = "Join tables", category = "Table", idempotent = true,
            description = "Combine two tables on matching key columns; inner keeps matches only, left keeps every row of the first table.",
            panel = "table, key_columns, other, other_key_columns, join_type")
    @Output(name = "table", type = OoaType.TABLE, description = "Joined table: first table columns, then the second table's other columns.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Rows in the result.")
    public Map<String, Object> join(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "First (left) table.") Map<String, Object> left,
            @Input(name = "other", type = OoaType.TABLE, description = "Second (right) table.") Map<String, Object> right,
            @Input(name = "key_columns", type = OoaType.LIST, description = "Columns present in both tables that must match.") List<Object> keys,
            @Input(name = "join_type", type = OoaType.STRING, required = false, defaultValue = "\"inner\"", enumValues = {"inner", "left", "right", "full"},
                    description = "inner keeps matches only; left keeps every row of the first table, right every row of the second, full every row of both.") String joinType,
            @Input(name = "other_key_columns", type = OoaType.LIST, required = false,
                    description = "Key columns of the second table when their names differ, in the same order as key_columns.") List<Object> otherKeys) {
        if (keys == null || keys.isEmpty()) throw new ActionException("TABLE.NO_KEYS", "No key columns given", "List the columns to match, e.g. [\"id\"].");
        String jt = joinType == null ? "inner" : joinType;
        if (!List.of("inner", "left", "right", "full").contains(jt)) throw new ActionException("TABLE.BAD_JOIN_TYPE", "Unknown join type '" + jt + "'", "Use inner, left, right or full.");
        List<Object> rkeys = otherKeys == null || otherKeys.isEmpty() ? keys : otherKeys;
        if (rkeys.size() != keys.size()) throw new ActionException("TABLE.NO_KEYS", "key_columns and other_key_columns have different lengths", "Give one second-table column for each key column.");
        List<Integer> lk = new ArrayList<>(), rk = new ArrayList<>();
        for (Object k : keys) lk.add(col(left, Values.text(k)));
        for (Object k : rkeys) rk.add(col(right, Values.text(k)));
        List<Integer> rOther = new ArrayList<>();
        List<String> outCols = new ArrayList<>(cols(left));
        for (int i = 0; i < cols(right).size(); i++) {
            if (rk.contains(i)) continue;
            rOther.add(i);
            String name = cols(right).get(i);
            String n = name;
            for (int s = 2; outCols.contains(n); s++) n = name + "_" + s;
            outCols.add(n);
        }
        Map<String, List<List<Object>>> index = new HashMap<>();
        for (List<Object> r : rows(right)) {
            List<Object> key = new ArrayList<>();
            for (int i : rk) key.add(keyOf(cell(r, i)));
            index.computeIfAbsent(JsonLite.canonical(key), x -> new ArrayList<>()).add(r);
        }
        List<Object> out = new ArrayList<>();
        int lw = cols(left).size();
        Set<List<Object>> usedRight = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean keepLeft = jt.equals("left") || jt.equals("full"), keepRight = jt.equals("right") || jt.equals("full");
        for (List<Object> r : rows(left)) {
            List<Object> key = new ArrayList<>();
            for (int i : lk) key.add(keyOf(cell(r, i)));
            List<List<Object>> m = index.getOrDefault(JsonLite.canonical(key), List.of());
            if (m.isEmpty() && keepLeft) m = Collections.singletonList(null);
            for (List<Object> rr : m) {
                if (rr != null) usedRight.add(rr);
                List<Object> nr = new ArrayList<>();
                for (int i = 0; i < lw; i++) nr.add(cell(r, i));
                for (int i : rOther) nr.add(rr == null ? null : cell(rr, i));
                out.add(nr);
            }
        }
        if (keepRight) for (List<Object> rr : rows(right)) {
            if (usedRight.contains(rr)) continue;
            List<Object> nr = new ArrayList<>();
            for (int i = 0; i < lw; i++) { int k = lk.indexOf(i); nr.add(k >= 0 ? cell(rr, rk.get(k)) : null); }
            for (int i : rOther) nr.add(cell(rr, i));
            out.add(nr);
        }
        return Out.of("table", Values.table(outCols, out), "count", BigDecimal.valueOf(out.size()));
    }

    @Action(id = "merge", name = "Merge tables", category = "Table", idempotent = true,
            description = "Stack the rows of several tables; columns are matched by name, using the union of all columns or requiring the same ones.",
            panel = "tables | columns")
    @Output(name = "table", type = OoaType.TABLE, description = "Merged table.")
    public Map<String, Object> merge(ActionContext ctx,
            @Input(name = "tables", type = OoaType.LIST, description = "Tables to merge, in order.") List<Object> tables,
            @Input(name = "columns", type = OoaType.STRING, required = false, defaultValue = "\"union\"", enumValues = {"union", "same"},
                    description = "union adds missing columns as empty; same fails when columns differ.") String mode) {
        if (tables == null || tables.isEmpty()) throw new ActionException("TABLE.NO_TABLES", "No tables to merge", "Pass a list of at least one table.");
        List<Map<String, Object>> ts = new ArrayList<>();
        for (int i = 0; i < tables.size(); i++) {
            try { @SuppressWarnings("unchecked") Map<String, Object> t = (Map<String, Object>) Values.coerce(tables.get(i), "Table", "tables[" + i + "]"); ts.add(t); }
            catch (OoaException e) { throw new ActionException("TABLE.NOT_A_TABLE", "Item " + i + " in 'tables' is not a table", "Pass only tables."); }
        }
        LinkedHashSet<String> all = new LinkedHashSet<>(cols(ts.get(0)));
        for (Map<String, Object> t : ts) {
            if ("same".equals(mode) && !new HashSet<>(cols(t)).equals(new HashSet<>(cols(ts.get(0)))))
                throw new ActionException("TABLE.COLUMNS_DIFFER", "Tables have different columns: " + cols(ts.get(0)) + " vs " + cols(t), "Use columns = union, or make the columns match.");
            all.addAll(cols(t));
        }
        List<String> outCols = new ArrayList<>(all);
        List<Object> out = new ArrayList<>();
        for (Map<String, Object> t : ts) {
            List<String> tc = cols(t);
            for (List<Object> r : rows(t)) {
                List<Object> nr = new ArrayList<>();
                for (String c : outCols) { int i = tc.indexOf(c); nr.add(i < 0 ? null : cell(r, i)); }
                out.add(nr);
            }
        }
        return Out.of("table", Values.table(outCols, out));
    }

    @Action(id = "find", name = "Find value", category = "Table", idempotent = true,
            description = "Return the zero-based numbers of rows containing a value, in one column or in any column.",
            panel = "table, value, match_case | column, match")
    @Output(name = "rows", type = OoaType.LIST, description = "Zero-based row numbers that match.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of matching rows.")
    @Output(name = "found", type = OoaType.BOOLEAN, description = "True when at least one row matches.")
    @Output(name = "cells", type = OoaType.LIST, description = "Every matching cell as a dictionary with zero-based row and column numbers and the column name.")
    @Output(name = "first_row", type = OoaType.NUMBER, description = "Zero-based number of the first matching row, or -1.")
    public Map<String, Object> find(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "value", description = "Value to look for.") Object value,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Search only this column; all columns when empty.") String column,
            @Input(name = "match", type = OoaType.STRING, required = false, defaultValue = "\"equals\"", enumValues = {"equals", "contains"},
                    description = "equals (numbers compare by value) or contains (text).") String match,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Compare text with upper/lower case taken into account.") boolean matchCase) {
        String op = "contains".equals(match) ? "contains" : "eq";
        List<Integer> search = new ArrayList<>();
        if (column != null && !column.isBlank()) search.add(col(table, column));
        else for (int i = 0; i < cols(table).size(); i++) search.add(i);
        List<Object> hits = new ArrayList<>(), cells = new ArrayList<>();
        List<List<Object>> rs = rows(table);
        for (int r = 0; r < rs.size(); r++) {
            boolean rowHit = false;
            for (int c : search) if (matches(cell(rs.get(r), c), op, value, matchCase)) {
                rowHit = true;
                cells.add(Out.of("row", BigDecimal.valueOf(r), "column", BigDecimal.valueOf(c), "column_name", cols(table).get(c)));
            }
            if (rowHit) hits.add(BigDecimal.valueOf(r));
        }
        return Out.of("rows", hits, "count", BigDecimal.valueOf(hits.size()), "found", !hits.isEmpty(), "cells", cells,
                "first_row", hits.isEmpty() ? BigDecimal.valueOf(-1) : hits.get(0));
    }

    @Action(id = "lookup", name = "Look up value", category = "Table", idempotent = true,
            description = "Find the first row whose column holds a value and return another column of that row, or a fallback value when no row matches.",
            panel = "table, column, value, return_column, if_not_found | match_case")
    @Output(name = "value", description = "The value from the return column, or the fallback when nothing matches.")
    @Output(name = "found", type = OoaType.BOOLEAN, description = "True when a row matches.")
    @Output(name = "row", type = OoaType.NUMBER, description = "Zero-based number of the matching row, or -1.")
    public Map<String, Object> lookup(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Table to look in.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, label = "Look in column", example = "Order", description = "Column that holds the value to look for.") String column,
            @Input(name = "value", label = "Value to look for", description = "Numbers compare by value; text by equality.") Object value,
            @Input(name = "return_column", type = OoaType.STRING, label = "Return the value of column", example = "Status", description = "Column whose value is returned from the matching row.") String returnColumn,
            @Input(name = "if_not_found", required = false, label = "Value when not found", description = "Returned when no row matches; empty when not set.") Object fallback,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Compare text with upper/lower case taken into account.") boolean matchCase) {
        int c = col(table, column), rc = col(table, returnColumn);
        List<List<Object>> rs = rows(table);
        for (int r = 0; r < rs.size(); r++)
            if (matches(cell(rs.get(r), c), "eq", value, matchCase)) return Out.of("value", cell(rs.get(r), rc), "found", true, "row", BigDecimal.valueOf(r));
        return Out.of("value", fallback == null ? "" : fallback, "found", false, "row", BigDecimal.valueOf(-1));
    }

    @Action(id = "write_to_file", name = "Write to file", category = "Table", capabilities = "filesystem",
            description = "Save a table as a CSV file or as a JSON list of records, replacing the file.",
            panel = "table, path, append, row_delimiter, delimiter, encoding | format, header, line_ending, create_folders")
    @Output(name = "path", type = OoaType.FILE, description = "Full path of the written file.")
    public Map<String, Object> writeToFile(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Table to save.") Map<String, Object> table,
            @Input(name = "path", type = OoaType.FILE, required = false,
                    description = "Target file, e.g. output/report.csv; a folder keeps the file there; a temporary file in the run's folder when empty.") String path,
            @Input(name = "format", type = OoaType.STRING, required = false, defaultValue = "\"csv\"", enumValues = {"csv", "json"}, description = "csv or json.") String format,
            @Input(name = "delimiter", type = OoaType.STRING, required = false, defaultValue = "\",\"", visibleWhen = "format=csv", description = "CSV delimiter (one character).") String delimiter,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, defaultValue = "true", visibleWhen = "format=csv", description = "Write the column names as the first CSV line.") boolean header,
            @Input(name = "encoding", type = OoaType.STRING, required = false, defaultValue = "\"utf-8\"", description = "Text encoding, e.g. utf-8, utf-8-bom, ansi (windows-1252), utf-16.") String encoding,
            @Input(name = "append", type = OoaType.BOOLEAN, required = false, defaultValue = "false", visibleWhen = "format=csv", description = "Add the rows to the end of an existing CSV file (no header is repeated).") boolean append,
            @Input(name = "line_ending", type = OoaType.STRING, required = false, defaultValue = "\"crlf\"", enumValues = {"crlf", "lf"}, visibleWhen = "format=csv", description = "Line ending of CSV rows.") String lineEnding,
            @Input(name = "row_delimiter", type = OoaType.STRING, required = false, visibleWhen = "format=csv", example = "|",
                    description = "Text written after each CSV row instead of the line ending, e.g. | or ;\\n (\\n, \\r and \\t are understood).") String rowDelimiter,
            @Input(name = "create_folders", type = OoaType.BOOLEAN, required = false, defaultValue = "true",
                    description = "Create the file's folder when it does not exist; when off, a missing folder is an error.") boolean createFolders) {
        String fmt = format == null ? "csv" : format.toLowerCase(Locale.ROOT);
        java.nio.file.Path p = path == null || path.isBlank() ? ctx.outputPath(null, "table." + (fmt.equals("json") ? "json" : "csv")) : ctx.resolvePath(path);
        if (!createFolders && p.getParent() != null && !java.nio.file.Files.isDirectory(p.getParent()))
            throw new ActionException("TABLE.NO_FOLDER", "The folder " + p.getParent() + " does not exist", "Create the folder first, or turn on create_folders.");
        boolean appending = append && fmt.equals("csv") && java.nio.file.Files.exists(p);
        if (appending) header = false;
        String eol = rowDelimiter != null && !rowDelimiter.isEmpty() ? rowDelimiter.replace("\\r", "\r").replace("\\n", "\n").replace("\\t", "\t")
                : "lf".equals(lineEnding) ? "\n" : "\r\n";
        String text;
        if (fmt.equals("json")) {
            text = JsonLite.write(Values.toJsonable(toRecords(ctx, table).get("records")));
        } else if (fmt.equals("csv")) {
            String d = CsvPackage.delimiterText(delimiter);
            if (d.length() != 1) throw new ActionException("TABLE.BAD_DELIMITER", "Delimiter must be one character, got '" + d + "'", "Use , ; | or a tab.");
            char dc = d.charAt(0);
            StringBuilder sb = new StringBuilder();
            if (header) sb.append(csvLine(new ArrayList<>(cols(table)), dc, eol));
            for (List<Object> r : rows(table)) {
                List<Object> vals = new ArrayList<>();
                for (int i = 0; i < cols(table).size(); i++) vals.add(cell(r, i));
                sb.append(csvLine(vals, dc, eol));
            }
            text = sb.toString();
        } else throw new ActionException("TABLE.BAD_FORMAT", "Unknown file format '" + format + "'", "Use csv or json.");
        CsvPackage.Enc enc = CsvPackage.encoding(encoding);
        try {
            if (createFolders && p.getParent() != null) java.nio.file.Files.createDirectories(p.getParent());
            byte[] bytes = (enc.bom() && !appending ? "\uFEFF" + text : text).getBytes(enc.charset());
            if (appending) java.nio.file.Files.write(p, bytes, java.nio.file.StandardOpenOption.APPEND);
            else java.nio.file.Files.write(p, bytes);
        } catch (java.io.IOException e) { throw new ActionException("FILE.IO_ERROR", "Cannot write " + p + ": " + e.getMessage(), "Check that the file or folder exists, is not open in another program, and that the runner's account may read and write it.", true); }
        return Out.of("path", p.toString());
    }

    public Map<String, Object> writeToFile(ActionContext ctx, Map<String, Object> table, String path, String format, String delimiter, boolean header,
            String encoding, boolean append, String lineEnding) {
        return writeToFile(ctx, table, path, format, delimiter, header, encoding, append, lineEnding, null, true);
    }

    public Map<String, Object> writeToFile(ActionContext ctx, Map<String, Object> table, String path, String format, String delimiter, boolean header,
            String encoding, boolean append, String lineEnding, String rowDelimiter) {
        return writeToFile(ctx, table, path, format, delimiter, header, encoding, append, lineEnding, rowDelimiter, true);
    }

    // ---------- text forms, replace, empty rows and column to list (gap G06, 3 Nov 2026) ----------

    private static char oneDelimiter(String delimiter) {
        String d = CsvPackage.delimiterText(delimiter);
        if (d.length() != 1) throw new ActionException("TABLE.BAD_DELIMITER", "Delimiter must be one character, got '" + d + "'", "Use , ; | or tab.");
        return d.charAt(0);
    }

    @Action(id = "from_csv_text", name = "Create from CSV text", category = "Table", idempotent = true,
            description = "Build a table from CSV text held in a variable (for example an e-mail body or an API answer), with quoted fields understood.",
            panel = "text, delimiter, header | convert_numbers")
    @Output(name = "table", type = OoaType.TABLE, description = "New table.")
    @Output(name = "row_count", type = OoaType.NUMBER, description = "Number of data rows.")
    public Map<String, Object> fromCsvText(ActionContext ctx,
            @Input(name = "text", type = OoaType.STRING, description = "CSV text, one row per line.") String text,
            @Input(name = "delimiter", type = OoaType.STRING, required = false, defaultValue = "\",\"", description = "One character between fields: , ; | or tab.") String delimiter,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "The first line holds the column names; Column1, Column2 … when off.") boolean header,
            @Input(name = "convert_numbers", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Store fields that are plain numbers, such as 12.5, as numbers; codes with a leading 0 stay text.") boolean convertNumbers) {
        List<List<String>> lines = CsvPackage.parse(text == null ? "" : text, oneDelimiter(delimiter));
        int width = lines.stream().mapToInt(List::size).max().orElse(0);
        List<String> columns = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < width; i++) {
            String n = header && !lines.isEmpty() && i < lines.get(0).size() && !lines.get(0).get(i).isBlank() ? lines.get(0).get(i).strip() : "Column" + (i + 1);
            String u = n;
            for (int k = 2; !seen.add(u.toLowerCase(Locale.ROOT)); k++) u = n + k;
            columns.add(u);
        }
        List<Object> rs = new ArrayList<>();
        for (List<String> line : header && !lines.isEmpty() ? lines.subList(1, lines.size()) : lines) {
            List<Object> r = new ArrayList<>();
            for (int i = 0; i < width; i++) {
                String v = i < line.size() ? line.get(i) : "";
                r.add(convertNumbers && v.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)") && !(v.length() > 1 && v.startsWith("0") && !v.startsWith("0.")) ? new BigDecimal(v) : v);
            }
            rs.add(r);
        }
        return Out.of("table", Values.table(columns, rs), "row_count", BigDecimal.valueOf(rs.size()));
    }

    @Action(id = "to_csv_text", name = "Convert to CSV text", category = "Table", idempotent = true,
            description = "Turn a table into CSV text in a variable, for an e-mail, an API call or a message, without writing a file.",
            panel = "table, delimiter, header | line_ending")
    @Output(name = "text", type = OoaType.STRING, description = "The CSV text.")
    public Map<String, Object> toCsvText(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "delimiter", type = OoaType.STRING, required = false, defaultValue = "\",\"", description = "One character between fields: , ; | or tab.") String delimiter,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Put the column names on the first line.") boolean header,
            @Input(name = "line_ending", type = OoaType.STRING, required = false, defaultValue = "\"crlf\"", enumValues = {"crlf", "lf"}, description = "Line ending after each row.") String lineEnding) {
        char d = oneDelimiter(delimiter);
        String eol = "lf".equals(lineEnding) ? "\n" : "\r\n";
        StringBuilder sb = new StringBuilder();
        if (header) sb.append(csvLine(new ArrayList<>(cols(table)), d, eol));
        for (List<Object> r : rows(table)) {
            List<Object> vals = new ArrayList<>();
            for (int i = 0; i < cols(table).size(); i++) vals.add(cell(r, i));
            sb.append(csvLine(vals, d, eol));
        }
        return Out.of("text", sb.toString());
    }

    private static String html(Object v) {
        String t = v == null ? "" : Values.text(Values.toJsonable(v));
        return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    @Action(id = "to_html", name = "Convert to HTML table", category = "Table", idempotent = true,
            description = "Turn a table into an HTML <table> for an e-mail body or a report; cell text is escaped so it shows as written.",
            panel = "table, header, borders")
    @Output(name = "html", type = OoaType.STRING, description = "The HTML table.")
    public Map<String, Object> toHtml(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Put the column names in a header row.") boolean header,
            @Input(name = "borders", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Draw thin grey lines around the cells (inline styles, so e-mail programs keep them).") boolean borders) {
        String cellStyle = borders ? " style=\"border:1px solid #999;padding:4px 8px\"" : "";
        StringBuilder sb = new StringBuilder("<table").append(borders ? " style=\"border-collapse:collapse\"" : "").append(">\n");
        if (header) {
            sb.append("<thead><tr>");
            for (String c : cols(table)) sb.append("<th").append(cellStyle).append(">").append(html(c)).append("</th>");
            sb.append("</tr></thead>\n");
        }
        sb.append("<tbody>\n");
        for (List<Object> r : rows(table)) {
            sb.append("<tr>");
            for (int i = 0; i < cols(table).size(); i++) sb.append("<td").append(cellStyle).append(">").append(html(cell(r, i))).append("</td>");
            sb.append("</tr>\n");
        }
        return Out.of("html", sb.append("</tbody>\n</table>").toString());
    }

    @Action(id = "replace_values", name = "Replace values", category = "Table", idempotent = true,
            description = "Replace text in the cells of one column or of every column: inside the cell text, or whole cells only.",
            panel = "table, find, replace_with, column | whole_cell, match_case")
    @Output(name = "table", type = OoaType.TABLE, description = "Updated table.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of cells changed.")
    public Map<String, Object> replaceValues(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "find", type = OoaType.STRING, description = "Text to replace.") String find,
            @Input(name = "replace_with", type = OoaType.STRING, required = false, defaultValue = "\"\"", description = "New text; empty removes the text found.") String replaceWith,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Only this column; every column when empty.") String column,
            @Input(name = "whole_cell", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Replace only cells whose whole value is the text, e.g. N/A.") boolean wholeCell,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Match upper and lower case exactly.") boolean matchCase) {
        if (find == null || find.isEmpty()) throw new ActionException("TABLE.EMPTY_FIND", "Nothing to replace", "Fill in the text to find.");
        int only = column == null || column.isBlank() ? -1 : col(table, column);
        String with = replaceWith == null ? "" : replaceWith;
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(find), matchCase ? 0 : java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
        List<List<Object>> out = new ArrayList<>();
        int changed = 0;
        for (List<Object> r : rows(table)) {
            List<Object> nr = new ArrayList<>(r);
            for (int i = 0; i < cols(table).size(); i++) {
                if (only >= 0 && i != only) continue;
                Object v = cell(nr, i);
                if (v == null || v instanceof Map || v instanceof List) continue;
                String t = Values.text(v);
                String n = wholeCell ? (matchCase ? t.equals(find) : t.equalsIgnoreCase(find)) ? with : t
                        : p.matcher(t).replaceAll(java.util.regex.Matcher.quoteReplacement(with));
                if (!n.equals(t)) {
                    while (nr.size() <= i) nr.add(null);
                    nr.set(i, n);
                    changed++;
                }
            }
            out.add(nr);
        }
        return Out.of("table", copy(table, out), "count", BigDecimal.valueOf(changed));
    }

    @Action(id = "remove_empty_rows", name = "Remove empty rows", category = "Table", idempotent = true,
            description = "Drop the rows in which every cell is empty (or only spaces).",
            panel = "table")
    @Output(name = "table", type = OoaType.TABLE, description = "Table without empty rows.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of rows removed.")
    public Map<String, Object> removeEmptyRows(ActionContext ctx, @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table) {
        List<List<Object>> kept = new ArrayList<>();
        for (List<Object> r : rows(table))
            if (r.stream().anyMatch(v -> v != null && !(v instanceof CharSequence cs && cs.toString().isBlank()))) kept.add(r);
        return Out.of("table", copy(table, kept), "count", BigDecimal.valueOf(rows(table).size() - kept.size()));
    }

    @Action(id = "column_to_list", name = "Column to list", category = "Table", idempotent = true,
            description = "Return the values of one column as a list, e.g. every invoice number.",
            panel = "table, column | column_index, skip_empty")
    @Output(name = "list", type = OoaType.LIST, description = "The column's values, top to bottom.")
    public Map<String, Object> columnToList(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Source table.") Map<String, Object> table,
            @Input(name = "column", type = OoaType.STRING, required = false, description = "Column name.") String column,
            @Input(name = "column_index", type = OoaType.NUMBER, required = false, min = 0, description = COL_INDEX) Integer columnIndex,
            @Input(name = "skip_empty", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Leave out empty cells.") boolean skipEmpty) {
        int c = col(table, column, columnIndex);
        List<Object> out = new ArrayList<>();
        for (List<Object> r : rows(table)) {
            Object v = cell(r, c);
            if (skipEmpty && (v == null || "".equals(v))) continue;
            out.add(v);
        }
        return Out.of("list", out);
    }

    private static String csvLine(List<Object> values, char d, String eol) {
        StringJoiner j = new StringJoiner(String.valueOf(d), "", eol);
        for (Object v : values) j.add(CsvPackage.quote(v == null ? "" : Values.text(Values.toJsonable(v)), d));
        return j.toString();
    }
}
