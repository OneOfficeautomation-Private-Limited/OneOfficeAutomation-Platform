package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.*;

import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;

/**
 * JDBC databases (SQL Server, Oracle, PostgreSQL, MySQL, DB2, ...). Values are always passed as
 * parameters (? placeholders), never concatenated into SQL, so bots are protected from SQL injection.
 * Drivers are added to the Agent's classpath per tenant.
 */
@OoaPackage(id = "ooa.database", name = "Database", version = "1.0.0", description = "Connect to databases and run parameterised queries, updates and transactions.")
public final class DatabasePackage {

    static final class DbSession implements AutoCloseable {
        final Connection conn;
        /** read_only was asked for; enforced says the database itself refuses changes (otherwise OOA refuses them). */
        final boolean readOnly, enforced;
        DbSession(Connection c) { this(c, false, false); }
        DbSession(Connection c, boolean readOnly, boolean enforced) { conn = c; this.readOnly = readOnly; this.enforced = enforced; }

        /**
         * A connection opened read-only refuses changing statements. Many drivers (H2, SQL Server) treat setReadOnly as a
         * hint only, so a DELETE still ran: OOA now checks the statement itself unless the database enforces read-only.
         */
        void guard(String what, String sql) {
            if (!readOnly) return;
            // quoted text and quoted names cannot hold statements: 'please delete me' does not make a SELECT a change
            boolean reading = sql != null && reads(sql.replaceAll("'(?:[^']|'')*'", "''").replaceAll("\"(?:[^\"]|\"\")*\"", "\"\""));
            if (what == null && (enforced || reading)) return;
            if (what != null && what.equals("procedure") && enforced) return;
            throw new ActionException("DB.READ_ONLY", "The session was opened read-only, so " + (what == null ? "this statement" : what.equals("procedure") ? "stored procedures (which may change data)" : what)
                    + " cannot run" + (what == null ? ": only SELECT, WITH, VALUES, SHOW, DESCRIBE and EXPLAIN are allowed" : ""),
                    "Connect again with read_only off to change data.");
        }

        @Override public void close() throws SQLException { if (!conn.isClosed()) { if (!conn.getAutoCommit()) conn.rollback(); conn.close(); } }
    }

    /** Words a statement that only reads starts with: SELECT, WITH ... SELECT, VALUES, SHOW, DESCRIBE/DESC, EXPLAIN, TABLE, PRAGMA. */
    static final java.util.Set<String> READING_WORDS = java.util.Set.of("SELECT", "WITH", "VALUES", "SHOW", "DESCRIBE", "DESC", "EXPLAIN", "TABLE", "PRAGMA");
    /** A word that changes data, followed by a space, anywhere after the first word. */
    static final java.util.regex.Pattern CHANGING = java.util.regex.Pattern.compile("(?i)\\b(?:INSERT|UPDATE|DELETE|MERGE|DROP|ALTER|CREATE|TRUNCATE|GRANT|REVOKE)\\b\\s");

    /**
     * Whether a statement (its quoted text already blanked) only reads: after spaces and -- or /* comments and an
     * optional "(", its first word is a reading word, and no changing word follows. Done step by step, not with one
     * pattern, so a long statement cannot make it slow (code scanning, 28 Nov 2026).
     */
    static boolean reads(String sql) {
        int i = 0, n = sql.length();
        while (i < n) {
            if (Character.isWhitespace(sql.charAt(i))) { i++; continue; }
            if (sql.startsWith("--", i)) { int e = sql.indexOf('\n', i); if (e < 0) return false; i = e + 1; continue; }
            if (sql.startsWith("/*", i)) { int e = sql.indexOf("*/", i + 2); if (e < 0) return false; i = e + 2; continue; }
            break;
        }
        if (i < n && sql.charAt(i) == '(') { i++; while (i < n && Character.isWhitespace(sql.charAt(i))) i++; }
        int start = i;
        while (i < n && Character.isLetter(sql.charAt(i))) i++;
        if (i == start || (i < n && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_'))) return false;
        if (!READING_WORDS.contains(sql.substring(start, i).toUpperCase(java.util.Locale.ROOT))) return false;
        return !CHANGING.matcher(sql).region(i, n).find();
    }

    /** Drivers whose read-only connections are enforced by the database server. */
    static boolean enforcesReadOnly(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        return u.startsWith("jdbc:postgresql:") || u.startsWith("jdbc:mysql:") || u.startsWith("jdbc:mariadb:") || u.startsWith("jdbc:oracle:");
    }

    static DbSession db(ActionContext ctx, String session) { return ctx.session(session, DbSession.class); }

    private static ActionException sql(SQLException e) {
        boolean transientErr = e instanceof SQLTransientException || e instanceof SQLRecoverableException;
        return new ActionException("DB.SQL_ERROR", e.getMessage() + (e.getSQLState() != null ? " (SQLState " + e.getSQLState() + ")" : ""),
                "Check the SQL and that parameters match the ? placeholders.", transientErr);
    }

    @Action(id = "connect", name = "Connect", category = "Database", capabilities = "network", description = "Open a database connection as a named session.",
            panel = "(Connect using: Connection details = database_type, server, port, instance, database, oracle_connect, file / A JDBC address = jdbc_url), user, password | session, share, secrets, [Load a specific driver class: driver_class], login_timeout_seconds, properties, read_only, auto_commit")
    public Map<String, Object> connect(ActionContext ctx,
            @Input(name = "jdbc_url", type = OoaType.STRING, required = false, acceptsCredential = true, pattern = "^(jdbc:|$)", description = "JDBC URL, e.g. jdbc:sqlserver://host;databaseName=erp; when empty it is built from database_type and the fields below.") String jdbcUrl,
            @Input(name = "database_type", type = OoaType.STRING, required = false, enumValues = {"sqlserver", "postgresql", "mysql", "oracle", "sqlite", "h2", "access", "odbc", "excel"},
                    description = "Kind of database, used to build the URL when jdbc_url is empty. odbc: any ODBC data source on a Windows runner (a DSN name or an ODBC connection string in database); excel: an Excel workbook through the Excel ODBC driver (sheets are tables, e.g. [Sheet1$]).") String type,
            @Input(name = "server", type = OoaType.STRING, required = false, visibleWhen = "database_type=sqlserver|postgresql|mysql|oracle", example = "dbserver01", description = "Database server name or address.") String server,
            @Input(name = "port", type = OoaType.NUMBER, required = false, visibleWhen = "database_type=sqlserver|postgresql|mysql|oracle", min = 1, max = 65535, description = "Server port; the database's usual port when empty.") Integer port,
            @Input(name = "database", type = OoaType.STRING, required = false, visibleWhen = "database_type=sqlserver|postgresql|mysql|oracle|odbc",
                    description = "Database name (service name for Oracle; for odbc a DSN name, or a connection string such as Driver={SQL Server};Server=db01;Trusted_Connection=Yes).") String database,
            @Input(name = "file", type = OoaType.FILE, required = false, visibleWhen = "database_type=sqlite|h2|access|excel", description = "Database file for SQLite, H2 or Access, or the workbook for excel.") String file,
            @Input(name = "user", type = OoaType.STRING, required = false, acceptsCredential = true, description = "User name, typed or from the vault.") String user,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "Password from the vault.") Object password,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name for later steps.") String session,
            @Input(name = "driver_class", type = OoaType.STRING, required = false, example = "org.postgresql.Driver", description = "JDBC driver class to load first, for drivers that do not register themselves.") String driverClass,
            @Input(name = "login_timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, description = "Give up connecting after this many seconds; 0 uses the driver's default.") int loginTimeout,
            @Input(name = "properties", type = OoaType.DICTIONARY, required = false, description = "Extra driver properties, e.g. {\"encrypt\": \"true\"}; Credential values are revealed only to the driver.") Map<String, Object> properties,
            @Input(name = "read_only", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Open the connection read-only, so the agent cannot change data by mistake: the database enforces it where it can (PostgreSQL, MySQL/MariaDB, Oracle), and otherwise OOA refuses statements that change data.") boolean readOnly,
            @Input(name = "auto_commit", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Save each statement at once; false starts in a transaction that needs Commit.") boolean autoCommit,
            @Input(name = "instance", type = OoaType.STRING, required = false, visibleWhen = "database_type=sqlserver", example = "SQLEXPRESS",
                    description = "A named SQL Server instance on the server.") String instance,
            @Input(name = "oracle_connect", type = OoaType.STRING, required = false, defaultValue = "\"service\"", enumValues = {"service", "sid", "tns"}, visibleWhen = "database_type=oracle",
                    description = "What database names for Oracle: a service name, a SID, or a TNS alias from tnsnames.ora (its folder in properties as oracle.net.tns_admin).") String oracleConnect,
            @Input(name = "share", type = OoaType.BOOLEAN, required = false, defaultValue = "false", label = "Agents this one runs may use it",
                    description = "Child agents this one runs may use the connection by its session name.") boolean share,
            @Input(name = "secrets", type = OoaType.DICTIONARY, required = false, example = "{\"pwd\": {\"$credential\": \"Finance/ERP/password\"}}",
                    description = "Values from the vault for {{name}} places in jdbc_url, e.g. jdbc:sqlserver://db;password={{pwd}}; never logged.") Map<String, Object> secrets) {
        String url = jdbcUrl != null && !jdbcUrl.isBlank() ? fillSecrets(jdbcUrl.strip(), secrets)
                : jdbcUrl(type, server, port, database, file == null || file.isBlank() ? null : ctx.resolvePath(file).toString(), instance, oracleConnect);
        // the runner ships the MariaDB driver (LGPL), which speaks MySQL's protocol; a jdbc:mysql: address uses it when
        // MySQL's own Connector/J has not been added
        if (url.startsWith("jdbc:mysql:") && !hasDriver("com.mysql.cj.jdbc.Driver") && hasDriver("org.mariadb.jdbc.Driver")) url = "jdbc:mariadb:" + url.substring("jdbc:mysql:".length());
        if (driverClass != null && !driverClass.isBlank()) {
            if (!driverClass.strip().matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
                throw new ActionException("DB.BAD_DRIVER", "Invalid driver class '" + driverClass + "'", "Give the full class name, e.g. org.postgresql.Driver.");
            try { Class.forName(driverClass.strip(), true, Thread.currentThread().getContextClassLoader() != null ? Thread.currentThread().getContextClassLoader() : DatabasePackage.class.getClassLoader()); }
            catch (ClassNotFoundException | LinkageError e) { throw new ActionException("DB.NO_DRIVER", "JDBC driver " + driverClass + " is not installed on the runner", "Ask an administrator to install the database driver on the runner."); }
        }
        try {
            Properties p = new Properties();
            if (properties != null) properties.forEach((k, v) -> { if (v != null) p.setProperty(k, v instanceof SecureString ss ? ss.reveal() : Values.text(v)); });
            if (user != null) p.setProperty("user", user);
            if (password instanceof SecureString s) p.setProperty("password", s.reveal());
            Connection conn;
            synchronized (DriverManager.class) {  // the login timeout is global in JDBC, so set it only around this connection
                int previous = DriverManager.getLoginTimeout();
                if (loginTimeout > 0) DriverManager.setLoginTimeout(loginTimeout);
                try { conn = DriverManager.getConnection(url, p); } finally { DriverManager.setLoginTimeout(previous); }
            }
            boolean enforced = false;
            try {
                if (readOnly) {
                    try { conn.setReadOnly(true); enforced = enforcesReadOnly(url) && conn.isReadOnly(); }
                    catch (SQLException e) { /* some drivers cannot switch after connecting: OOA enforces it */ }
                    if (!enforced) ctx.info("This database driver does not enforce read-only connections; OOA refuses statements that change data in session '" + session + "'");
                }
                if (!autoCommit) conn.setAutoCommit(false);
            } catch (SQLException e) { conn.close(); throw e; }
            ctx.sessions().put(session, new DbSession(conn, readOnly, enforced));
            if (share) ctx.shareSession(session);
            ctx.info("Connected session '" + session + "' to " + ctx.redact(url.replaceAll("(?i)password=[^;&]+", "password=****")));
        } catch (SQLException e) {
            if (String.valueOf(e.getMessage()).contains("No suitable driver"))
                throw new ActionException("DB.NO_DRIVER", "No JDBC driver found for " + url.split(":")[1],
                        "The runner includes drivers for SQL Server, PostgreSQL, MySQL/MariaDB, Oracle, SQLite, H2 and Access, and reaches any ODBC data source on Windows (database_type odbc); for another database ask an administrator to put its driver JAR in the runner's lib folder.");
            throw new ActionException("DB.CONNECT_FAILED", "Cannot connect: " + NetErrors.clean(e.getMessage()), "Check the URL, network access and credentials.", true);
        }
        return Map.of();
    }

    public Map<String, Object> connect(ActionContext ctx, String jdbcUrl, String type, String server, Integer port, String database, String file, String user, Object password,
            String session, String driverClass, int loginTimeout, Map<String, Object> properties, boolean readOnly, boolean autoCommit) {
        return connect(ctx, jdbcUrl, type, server, port, database, file, user, password, session, driverClass, loginTimeout, properties, readOnly, autoCommit, null, null, false, null);
    }

    static { OdbcBridge.register(); }   // jdbc:odbc: addresses (ODBC data sources on Windows runners)

    static boolean hasDriver(String cls) {
        try { Class.forName(cls, false, DatabasePackage.class.getClassLoader()); return true; } catch (ClassNotFoundException | LinkageError e) { return false; }
    }

    /** JDBC URL in each driver's usual form; server databases use server/port/database, file databases the file path. */
    /** {{name}} places of an address filled from the vault values given (G2); a place without a value is an error. */
    static String fillSecrets(String url, Map<String, Object> secrets) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.-]+)\\s*}}").matcher(url);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Object v = secrets == null ? null : secrets.get(m.group(1));
            if (v == null) throw new ActionException("DB.NO_SECRET", "The address needs {{" + m.group(1) + "}}, which secrets does not give", "Add " + m.group(1) + " to secrets, with a vault reference.");
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(v instanceof SecureString ss ? ss.reveal() : Values.text(v)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    static String jdbcUrl(String type, String server, Integer port, String database, String file) { return jdbcUrl(type, server, port, database, file, null, null); }

    static String jdbcUrl(String type, String server, Integer port, String database, String file, String instance, String oracleConnect) {
        if (type == null || type.isBlank())
            throw new ActionException("DB.BAD_INPUT", "Give a jdbc_url or a database_type", "Choose the database type and fill in its server or file, or type the full JDBC URL.");
        String t = type.strip().toLowerCase(Locale.ROOT);
        boolean fileDb = t.equals("sqlite") || t.equals("h2") || t.equals("access") || t.equals("excel");
        if (fileDb) {
            if (file == null || file.isBlank()) throw new ActionException("DB.BAD_INPUT", t + " needs a database file", "Fill in file with the path of the database file.");
            return switch (t) {
                case "sqlite" -> "jdbc:sqlite:" + file;
                case "h2" -> "jdbc:h2:" + file.replaceFirst("(?i)\\.mv\\.db$", "");  // H2 adds .mv.db itself
                // Office's driver (32- or 64-bit, whichever is installed; Windows' own .xls driver when Office has none)
                case "excel" -> OdbcBridge.PREFIX + "Driver={Microsoft Excel Driver (*.xls, *.xlsx, *.xlsm, *.xlsb)};DBQ=" + file + ";ReadOnly=0";
                default -> "jdbc:ucanaccess://" + file;
            };
        }
        if (t.equals("odbc")) {
            if (database == null || database.isBlank())
                throw new ActionException("DB.BAD_INPUT", "odbc needs a data source", "Fill in database with a DSN name (see Windows' ODBC Data Sources) or an ODBC connection string.");
            return OdbcBridge.PREFIX + database.strip();
        }
        if (server == null || server.isBlank()) throw new ActionException("DB.BAD_INPUT", t + " needs a server", "Fill in server with the database server name or address.");
        String host = server.strip(), db = database == null || database.isBlank() ? null : database.strip();
        String hp = host + (port != null ? ":" + port : "");
        return switch (t) {
            case "sqlserver" -> "jdbc:sqlserver://" + hp + (instance != null && !instance.isBlank() ? ";instanceName=" + instance.strip() : "") + (db != null ? ";databaseName=" + db : "");
            case "postgresql" -> "jdbc:postgresql://" + hp + "/" + (db != null ? db : "");
            case "mysql" -> "jdbc:mysql://" + hp + "/" + (db != null ? db : "");
            case "oracle" -> {
                if (db == null) throw new ActionException("DB.BAD_INPUT", "oracle needs a database (service name, SID or TNS alias)", "Fill in database, e.g. ORCLPDB1.");
                String how = oracleConnect == null || oracleConnect.isBlank() ? "service" : oracleConnect.strip();
                yield switch (how) {
                    case "sid" -> "jdbc:oracle:thin:@" + host + ":" + (port != null ? port : 1521) + ":" + db;
                    case "tns" -> "jdbc:oracle:thin:@" + db;
                    case "service" -> "jdbc:oracle:thin:@//" + host + ":" + (port != null ? port : 1521) + "/" + db;
                    default -> throw new ActionException("DB.BAD_INPUT", "Unknown Oracle connection '" + oracleConnect + "'", "Use service, sid or tns.");
                };
            }
            default -> throw new ActionException("DB.BAD_INPUT", "Unknown database_type '" + type + "'", "Use sqlserver, postgresql, mysql, oracle, sqlite, h2, access, odbc or excel.");
        };
    }

    private static PreparedStatement prepare(Connection c, String sql, List<Object> params) throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        if (params != null) for (int i = 0; i < params.size(); i++) {
            Object v = params.get(i);
            if (v instanceof LocalDateTime t) ps.setTimestamp(i + 1, Timestamp.valueOf(t));
            else if (v instanceof SecureString s) ps.setString(i + 1, s.reveal());
            else ps.setObject(i + 1, v);
        }
        return ps;
    }

    @Action(id = "query", name = "Read from (query)", category = "Database", capabilities = "network",
            description = "Run a SELECT with ? parameters and return the rows as a table.",
            panel = "sql, parameters, max_rows, query_timeout_seconds | session")
    @Output(name = "table", type = OoaType.TABLE, description = "Result rows.")
    @Output(name = "row_count", type = OoaType.NUMBER, description = "Number of rows.")
    public Map<String, Object> query(ActionContext ctx,
            @Input(name = "sql", type = OoaType.STRING, description = "SELECT statement with ? placeholders.") String sql,
            @Input(name = "parameters", type = OoaType.LIST, required = false, description = "Values for the ? placeholders, in order.") List<Object> params,
            @Input(name = "max_rows", type = OoaType.NUMBER, required = false, defaultValue = "100000", min = 1, description = "Safety limit on rows returned.") int maxRows,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session,
            @Input(name = "query_timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, description = "Cancel the statement after this many seconds; 0 waits as long as the step allows.") int queryTimeout) {
        DbSession dbs = db(ctx, session);
        dbs.guard(null, sql);
        Connection c = dbs.conn;
        try (PreparedStatement ps = prepare(c, sql, params)) {
            ps.setMaxRows(maxRows);
            if (queryTimeout > 0) ps.setQueryTimeout(queryTimeout);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                List<String> cols = new ArrayList<>();
                for (int i = 1; i <= md.getColumnCount(); i++) cols.add(md.getColumnLabel(i));
                List<Object> rows = new ArrayList<>();
                while (rs.next()) {
                    List<Object> r = new ArrayList<>();
                    for (int i = 1; i <= cols.size(); i++) r.add(value(rs.getObject(i)));
                    rows.add(r);
                }
                return Out.of("table", Values.table(cols, rows), "row_count", BigDecimal.valueOf(rows.size()));
            }
        } catch (SQLException e) { throw sql(e); }
    }

    @LoopIterator(id = "query_rows", name = "Each row of a SQL query", description = "Run a SELECT with ? parameters and yield each row as a record keyed by column name.")
    @SuppressWarnings("unchecked")
    public Iterable<Object> queryRows(ActionContext ctx,
            @Input(name = "sql", type = OoaType.STRING, description = "SELECT statement with ? placeholders.") String sql,
            @Input(name = "parameters", type = OoaType.LIST, required = false, description = "Values for the ? placeholders, in order.") List<Object> params,
            @Input(name = "max_rows", type = OoaType.NUMBER, required = false, defaultValue = "100000", min = 1, description = "Safety limit on rows read.") int maxRows,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session,
            @Input(name = "query_timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, description = "Cancel the statement after this many seconds; 0 waits as long as the step allows.") int queryTimeout) {
        // rows are read before the loop starts, so steps inside it can use the same session freely
        Map<String, Object> t = query(ctx, sql, params, maxRows, session, queryTimeout);
        Map<String, Object> table = (Map<String, Object>) t.get("table");
        List<String> cols = DataTablePackage.cols(table);
        List<Object> out = new ArrayList<>();
        for (List<Object> r : DataTablePackage.rows(table)) {
            Map<String, Object> rec = new LinkedHashMap<>();
            for (int i = 0; i < cols.size(); i++) rec.put(cols.get(i), DataTablePackage.cell(r, i));
            out.add(rec);
        }
        return out;
    }

    static Object value(Object v) throws SQLException {
        if (v == null || v instanceof String || v instanceof Boolean || v instanceof BigDecimal) return v;
        if (v instanceof Number n) return new BigDecimal(n.toString());
        if (v instanceof Timestamp t) return t.toLocalDateTime();
        if (v instanceof java.sql.Date d) return d.toLocalDate().atStartOfDay();
        if (v instanceof Clob c) return c.getSubString(1, (int) c.length());
        return v.toString();
    }

    @Action(id = "execute", name = "Insert/update/delete", category = "Database", capabilities = "network",
            description = "Run an INSERT, UPDATE, DELETE or DDL statement with ? parameters.",
            panel = "sql, parameters, query_timeout_seconds | session")
    @Output(name = "rows_affected", type = OoaType.NUMBER, description = "Rows changed.")
    public Map<String, Object> execute(ActionContext ctx,
            @Input(name = "sql", type = OoaType.STRING, description = "Statement with ? placeholders.") String sql,
            @Input(name = "parameters", type = OoaType.LIST, required = false, description = "Values for the ? placeholders, in order.") List<Object> params,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session,
            @Input(name = "query_timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, description = "Cancel the statement after this many seconds; 0 waits as long as the step allows.") int queryTimeout) {
        DbSession dbs = db(ctx, session);
        dbs.guard("Insert/update/delete", sql);
        Connection c = dbs.conn;
        try (PreparedStatement ps = prepare(c, sql, params)) {
            if (queryTimeout > 0) ps.setQueryTimeout(queryTimeout);
            return Out.of("rows_affected", BigDecimal.valueOf(ps.executeUpdate()));
        } catch (SQLException e) { throw sql(e); }
    }

    @Action(id = "begin_transaction", name = "Begin transaction", category = "Transactions", description = "Start a transaction; changes are kept only after Commit.",
            panel = "session")
    public Map<String, Object> begin(ActionContext ctx, @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session) {
        try { ctx.session(session, DbSession.class).conn.setAutoCommit(false); } catch (SQLException e) { throw sql(e); }
        return Map.of();
    }

    @Action(id = "commit", name = "Commit", category = "Transactions", description = "Save the changes made since Begin transaction.",
            panel = "session")
    public Map<String, Object> commit(ActionContext ctx, @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session) {
        try { Connection c = ctx.session(session, DbSession.class).conn; c.commit(); c.setAutoCommit(true); } catch (SQLException e) { throw sql(e); }
        return Map.of();
    }

    @Action(id = "rollback", name = "Roll back", category = "Transactions", description = "Undo the changes made since Begin transaction.",
            panel = "session")
    public Map<String, Object> rollback(ActionContext ctx, @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session) {
        try { Connection c = ctx.session(session, DbSession.class).conn; c.rollback(); c.setAutoCommit(true); } catch (SQLException e) { throw sql(e); }
        return Map.of();
    }

    // ---------- Bulk, procedures, export and schema ----------

    private static final String IDENT = "[A-Za-z_][A-Za-z0-9_$#]*";

    /** Table, column or procedure name: plain identifiers, optionally qualified (schema.table). Quoted names are not accepted. */
    static String identifier(String name, String what) {
        if (name == null || !name.strip().matches(IDENT + "(\\." + IDENT + "){0,2}"))
            throw new ActionException("DB.BAD_NAME", "Invalid " + what + " name '" + name + "'", "Use letters, digits and underscores, optionally schema.name.");
        return name.strip();
    }

    private static void bind(PreparedStatement ps, int i, Object v) throws SQLException {
        if (v instanceof LocalDateTime t) ps.setTimestamp(i, Timestamp.valueOf(t));
        else if (v instanceof SecureString s) ps.setString(i, s.reveal());
        else if (v instanceof Map || v instanceof List) ps.setString(i, JsonLite.write(Values.toJsonable(v)));
        else ps.setObject(i, v);
    }

    static Map<String, Object> table(ResultSet rs, int maxRows) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        List<String> cols = new ArrayList<>();
        for (int i = 1; i <= md.getColumnCount(); i++) cols.add(md.getColumnLabel(i));
        List<Object> rows = new ArrayList<>();
        while (rows.size() < maxRows && rs.next()) {
            List<Object> r = new ArrayList<>();
            for (int i = 1; i <= cols.size(); i++) r.add(value(rs.getObject(i)));
            rows.add(r);
        }
        return Values.table(cols, rows);
    }

    @Action(id = "bulk_insert", name = "Bulk insert", category = "Database", timeoutSeconds = 3600, capabilities = "network",
            description = "Insert every row of a Data Table, or of a delimited text file read line by line, into a database table in batches, all or nothing.",
            panel = "table, (Rows from: A Data Table = data / A delimited file = source_file, delimiter, start_row, has_header, encoding), (Columns: In order = columns / By name = column_map), batch_size | timeout_seconds, session")
    @Output(name = "rows_inserted", type = OoaType.NUMBER, description = "Rows inserted.")
    public Map<String, Object> bulkInsert(ActionContext ctx,
            @Input(name = "table", type = OoaType.STRING, example = "dbo.invoices", description = "Database table to insert into.") String tableName,
            @Input(name = "data", type = OoaType.TABLE, required = false, description = "Data Table whose rows are inserted (or use source_file).") Map<String, Object> data,
            @Input(name = "columns", type = OoaType.LIST, required = false, description = "Database column for each Data Table or file column, in order; the Data Table's column names (or the file's header) when empty.") List<Object> columns,
            @Input(name = "batch_size", type = OoaType.NUMBER, required = false, defaultValue = "500", min = 1, max = 100000, description = "Rows sent to the database per batch.") int batchSize,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session,
            @Input(name = "source_file", type = OoaType.FILE, required = false, example = "input/invoices.csv",
                    description = "Delimited text file (CSV) whose rows are inserted instead of a Data Table; it is read as it goes, so large files fit. Empty fields are inserted as NULL.") String sourceFile,
            @Input(name = "delimiter", type = OoaType.STRING, required = false, defaultValue = "\",\"", visibleWhen = "source_file!=", description = "Field separator of the file: one character, or tab.") String delimiter,
            @Input(name = "start_row", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, visibleWhen = "source_file!=",
                    description = "Line of the file where reading starts (1 = the first line); lines above it, such as a title, are skipped.") int startRow,
            @Input(name = "has_header", type = OoaType.BOOLEAN, required = false, defaultValue = "true", visibleWhen = "source_file!=",
                    description = "The first line read holds the column names, used as database columns when columns is empty.") boolean hasHeader,
            @Input(name = "encoding", type = OoaType.STRING, required = false, defaultValue = "\"utf-8\"", visibleWhen = "source_file!=", description = "Text encoding of the file, e.g. utf-8 or windows-1252.") String encoding,
            @Input(name = "column_map", type = OoaType.DICTIONARY, required = false, example = "{\"Invoice No\": \"invoice_no\", \"Amount\": \"amount\"}",
                    description = "Source column (Data Table column, or a name in the file's header line) to database column; columns left out are not inserted.") Map<String, Object> columnMap,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0,
                    description = "Cancel a batch the database takes longer than this many seconds over; 0 waits as long as the step allows.") int timeoutSeconds) {
        String t = identifier(tableName, "table");
        boolean fromFile = sourceFile != null && !sourceFile.isBlank();
        if (fromFile == (data != null))
            throw new ActionException("DB.BAD_INPUT", fromFile ? "Both data and source_file are given" : "No rows to insert", "Give either a Data Table in data or a file in source_file.");
        if (!fromFile && columnMap != null && !columnMap.isEmpty()) {   // by name: only the mapped columns, in the table's order
            List<String> srcCols = DataTablePackage.cols(data);
            List<Integer> keep = new ArrayList<>();
            List<String> dbCols = new ArrayList<>();
            for (int i = 0; i < srcCols.size(); i++) if (columnMap.get(srcCols.get(i)) != null) { keep.add(i); dbCols.add(identifier(Values.text(columnMap.get(srcCols.get(i))).strip(), "column")); }
            for (String k : columnMap.keySet()) if (!srcCols.contains(k))
                throw new ActionException("DB.COLUMN_MISMATCH", "The Data Table has no column '" + k + "'", "Use the Data Table's column names on the left of column_map.");
            if (dbCols.isEmpty()) throw new ActionException("DB.NO_COLUMNS", "column_map maps no column", "Map at least one Data Table column to a database column.");
            Iterator<List<Object>> it = DataTablePackage.rows(data).iterator();
            return insertBatches(ctx, t, dbCols, () -> { if (!it.hasNext()) return null; List<Object> r = it.next(); List<Object> out = new ArrayList<>(); for (int i : keep) out.add(i < r.size() ? r.get(i) : null); return out; },
                    batchSize, session, timeoutSeconds);
        }
        if (!fromFile) {
            List<String> srcCols = DataTablePackage.cols(data);
            List<String> cols = columnNames(columns, srcCols);
            if (cols.isEmpty()) throw new ActionException("DB.NO_COLUMNS", "The Data Table has no columns", "Give a Data Table with at least one column.");
            if (cols.size() != srcCols.size())
                throw new ActionException("DB.COLUMN_MISMATCH", "columns lists " + cols.size() + " names but the Data Table has " + srcCols.size() + " columns", "Give one database column per Data Table column.");
            Iterator<List<Object>> it = DataTablePackage.rows(data).iterator();
            return insertBatches(ctx, t, cols, () -> it.hasNext() ? it.next() : null, batchSize, session, timeoutSeconds);
        }
        String d = CsvPackage.delimiterText(delimiter);
        char dc = d.equalsIgnoreCase("tab") || d.equals("\\t") ? '\t' : d.length() == 1 ? d.charAt(0) : 0;
        if (dc == 0 || dc == '"' || dc == '\r' || dc == '\n') throw new ActionException("DB.BAD_DELIMITER", "The delimiter must be one character, got '" + d + "'", "Use , ; | or tab.");
        if (startRow < 1) throw new ActionException("DB.BAD_INPUT", "start_row must be 1 or more", "Lines are counted from 1.");
        java.nio.file.Path p = ctx.resolvePath(sourceFile);
        if (!java.nio.file.Files.isRegularFile(p)) throw new ActionException("FILE.NOT_FOUND", "File not found: " + p, "Check the path of source_file.");
        java.nio.charset.Charset cs = CsvPackage.encoding(encoding).charset();
        try (java.io.BufferedReader r = java.nio.file.Files.newBufferedReader(p, cs)) {
            DelimitedReader in = new DelimitedReader(r, dc);
            for (int i = 1; i < startRow; i++) if (!in.skipLine()) break;
            List<String> header = hasHeader ? in.next() : null;
            // RU-042: column_map works for a file too, by the names in its header line.
            List<Integer> keep = columnMap == null || columnMap.isEmpty() ? null : new ArrayList<>();
            List<String> cols = keep == null ? columnNames(columns, header == null ? List.of() : header) : fileColumnMap(columnMap, header, keep);
            if (cols.isEmpty()) throw new ActionException("DB.NO_COLUMNS", "No database columns", hasHeader ? "The file has no header line at start_row; fill in columns." : "Fill in columns with the database column of each field.");
            return insertBatches(ctx, t, cols, () -> {
                List<String> row;
                try { row = in.next(); }
                catch (java.io.IOException e) { throw new ActionException("FILE.IO_ERROR", "Cannot read " + p + ": " + e.getMessage(), "Check that the file or folder exists, is not open in another program, and that the runner's account may read and write it.", true); }
                if (row == null) return null;
                if (keep != null) {
                    List<Object> picked = new ArrayList<>();
                    for (int i : keep) picked.add(i < row.size() && !row.get(i).isEmpty() ? row.get(i) : null);
                    return picked;
                }
                if (row.size() > cols.size())
                    throw new ActionException("DB.COLUMN_MISMATCH", "Line " + in.line + " has " + row.size() + " fields but " + cols.size() + " columns are inserted", "Give one database column per field in columns, or check the delimiter.");
                List<Object> vals = new ArrayList<>();
                for (String v : row) vals.add(v.isEmpty() ? null : v);
                return vals;
            }, batchSize, session, timeoutSeconds);
        } catch (java.io.IOException e) { throw new ActionException("FILE.IO_ERROR", "Cannot read " + p + ": " + e.getMessage(), "Check that the file or folder exists, is not open in another program, and that the runner's account may read and write it.", true); }
    }

    public Map<String, Object> bulkInsert(ActionContext ctx, String tableName, Map<String, Object> data, List<Object> columns, int batchSize, String session) {
        return bulkInsert(ctx, tableName, data, columns, batchSize, session, null, ",", 1, true, "utf-8", null, 0);
    }

    public Map<String, Object> bulkInsert(ActionContext ctx, String tableName, Map<String, Object> data, List<Object> columns, int batchSize, String session,
            String sourceFile, String delimiter, int startRow, boolean hasHeader, String encoding) {
        return bulkInsert(ctx, tableName, data, columns, batchSize, session, sourceFile, delimiter, startRow, hasHeader, encoding, null, 0);
    }

    /** RU-042: the database columns for a file's column_map, and in keep the file's field number of each, in the file's order. */
    static List<String> fileColumnMap(Map<String, Object> columnMap, List<String> header, List<Integer> keep) {
        if (header == null)
            throw new ActionException("DB.BAD_INPUT", "column_map needs the file's header line to find the columns by name", "Tick has_header, or list the database columns in order in columns.");
        List<String> names = new ArrayList<>();
        // DelimitedReader drops a byte order mark at the start of the file; one left on the first name is dropped here too
        for (String h : header) names.add(h == null ? "" : h.replace("\uFEFF", "").strip());
        // the map's names are trimmed (and a stray byte order mark dropped) the same way as the header's
        Map<String, Object> byName = new LinkedHashMap<>();
        for (Map.Entry<String, Object> m : columnMap.entrySet()) byName.putIfAbsent(m.getKey().replace("\uFEFF", "").strip(), m.getValue());
        List<String> dbCols = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            Object to = byName.get(names.get(i));
            if (to != null) { keep.add(i); dbCols.add(identifier(Values.text(to).strip(), "column")); }
        }
        for (String k : byName.keySet()) if (!names.contains(k))
            throw new ActionException("DB.COLUMN_MISMATCH", "The file's header has no column '" + k + "'", "Use the names in the file's header line on the left of column_map (found: " + String.join(", ", names) + ").");
        if (dbCols.isEmpty()) throw new ActionException("DB.NO_COLUMNS", "column_map maps no column", "Map at least one file column to a database column.");
        return dbCols;
    }

    private static List<String> columnNames(List<Object> columns, List<String> fallback) {
        List<String> cols = new ArrayList<>();
        for (Object c : columns == null || columns.isEmpty() ? new ArrayList<Object>(fallback) : columns) cols.add(identifier(Values.text(c).strip(), "column"));
        return cols;
    }

    /** Next row to insert, or null at the end. */
    private interface RowSource { List<Object> next(); }

    private static Map<String, Object> insertBatches(ActionContext ctx, String t, List<String> cols, RowSource rows, int batchSize, String session, int timeoutSeconds) {
        String sql = "INSERT INTO " + t + " (" + String.join(", ", cols) + ") VALUES (" + String.join(", ", Collections.nCopies(cols.size(), "?")) + ")";
        DbSession dbs = db(ctx, session);
        dbs.guard("Bulk insert", sql);
        Connection c = dbs.conn;
        int size = Math.max(1, Math.min(10_000, batchSize)), done = 0;
        try {
            boolean auto = c.getAutoCommit();
            if (auto) c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                if (timeoutSeconds > 0) ps.setQueryTimeout(timeoutSeconds);
                int pending = 0;
                for (List<Object> row = rows.next(); row != null; row = rows.next()) {
                    for (int i = 0; i < cols.size(); i++) bind(ps, i + 1, i < row.size() ? row.get(i) : null);
                    ps.addBatch();
                    if (++pending == size) { ps.executeBatch(); done += pending; pending = 0; ctx.checkCancelled(); }
                }
                if (pending > 0) { ps.executeBatch(); done += pending; }
                if (auto) c.commit();
            } catch (SQLException | RuntimeException e) {
                if (auto) c.rollback();
                throw e;
            } finally {
                if (auto) c.setAutoCommit(true);
            }
        } catch (SQLException e) { throw sql(e); }
        return Map.of("rows_inserted", BigDecimal.valueOf(done));
    }

    /** Reads RFC 4180 delimited rows one at a time (quoted fields may hold delimiters, quotes and line breaks). */
    static final class DelimitedReader {
        private final java.io.Reader in;
        private final char d;
        private int peeked = -2;
        /** Line number where the last row returned by next() started (1-based). */
        int line;
        private int at = 1;
        private boolean first = true;

        DelimitedReader(java.io.Reader in, char d) { this.in = in; this.d = d; }

        private int read() throws java.io.IOException {
            int c = peeked != -2 ? peeked : in.read();
            peeked = -2;
            if (first) { first = false; if (c == '\uFEFF') return read(); }
            return c;
        }

        private void endOfLine(int c) throws java.io.IOException {
            at++;
            if (c == '\r') { int n = in.read(); if (n != '\n') peeked = n; }
        }

        /** Skips one physical line; false at the end of the file. */
        boolean skipLine() throws java.io.IOException {
            int c = read();
            if (c == -1) return false;
            while (c != -1 && c != '\n' && c != '\r') c = read();
            if (c != -1) endOfLine(c);
            return true;
        }

        /** The next row's fields, skipping empty lines; null at the end of the file. */
        List<String> next() throws java.io.IOException {
            while (true) {
                int c = read();
                if (c == -1) return null;
                if (c == '\n' || c == '\r') { endOfLine(c); continue; }
                line = at;
                List<String> row = new ArrayList<>();
                StringBuilder f = new StringBuilder();
                boolean quoted = false;
                while (true) {
                    if (c == -1) {
                        if (quoted) throw new ActionException("DB.BAD_FILE", "A quoted field that starts on line " + line + " is not closed", "Check for a missing closing quote.");
                        row.add(f.toString());
                        return row;
                    }
                    if (quoted) {
                        if (c == '"') {
                            int n = read();
                            if (n == '"') f.append('"'); else { quoted = false; c = n; continue; }
                        } else { if (c == '\n') at++; f.append((char) c); }
                    } else if (c == '"') quoted = true;
                    else if (c == d) { row.add(f.toString()); f.setLength(0); }
                    else if (c == '\n' || c == '\r') { endOfLine(c); row.add(f.toString()); return row; }
                    else f.append((char) c);
                    c = read();
                }
            }
        }
    }

    public Map<String, Object> callProcedure(ActionContext ctx, String procedure, List<Object> params, int maxRows, String session, int queryTimeout) {
        return callProcedure(ctx, procedure, params, maxRows, session, queryTimeout, false, null);
    }

    /** SQL types an output parameter can be registered with. */
    private static final Map<String, Integer> OUT_TYPES = Map.of("varchar", Types.VARCHAR, "integer", Types.INTEGER, "bigint", Types.BIGINT,
            "decimal", Types.DECIMAL, "double", Types.DOUBLE, "boolean", Types.BOOLEAN, "date", Types.DATE, "timestamp", Types.TIMESTAMP);

    @Action(id = "call_procedure", name = "Run stored procedure", category = "Database", timeoutSeconds = 600, capabilities = "network",
            description = "Call a stored procedure or function with input, output and in-out parameters; return the rows it produces, its output values and a function's return value.",
            panel = "procedure, parameters, [It is a function that returns a value: returns_value, return_type], max_rows, query_timeout_seconds | session")
    @Output(name = "table", type = OoaType.TABLE, description = "First result set, or an empty table.")
    @Output(name = "row_count", type = OoaType.NUMBER, description = "Rows in the result table.")
    @Output(name = "rows_affected", type = OoaType.NUMBER, description = "Rows changed, when the database reports it; otherwise -1.")
    @Output(name = "out_parameters", type = OoaType.DICTIONARY, description = "Output and in-out values by parameter name (or position 1, 2 ... when unnamed); the function's value as \"return\".")
    public Map<String, Object> callProcedure(ActionContext ctx,
            @Input(name = "procedure", type = OoaType.STRING, example = "dbo.close_period", description = "Procedure name, optionally schema.name.") String procedure,
            @Input(name = "parameters", type = OoaType.LIST, required = false,
                    description = "Parameters in the procedure's order: a plain value is an input; {\"value\": v, \"direction\": \"out\" or \"inout\", \"type\": \"varchar|integer|bigint|decimal|double|boolean|date|timestamp\", \"name\": \"p_total\"} declares an output.") List<Object> params,
            @Input(name = "max_rows", type = OoaType.NUMBER, required = false, defaultValue = "100000", min = 1, description = "Safety limit on rows returned.") int maxRows,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session,
            @Input(name = "query_timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, description = "Cancel the statement after this many seconds; 0 waits as long as the step allows.") int queryTimeout,
            @Input(name = "returns_value", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Call it as a function ({? = call ...}) and return its value as out_parameters.return.") boolean returnsValue,
            @Input(name = "return_type", type = OoaType.STRING, required = false, enumValues = {"varchar", "integer", "bigint", "decimal", "double", "boolean", "date", "timestamp"},
                    description = "SQL type of the function's value; varchar when empty.") String returnType) {
        String name = identifier(procedure, "procedure");
        int n = params == null ? 0 : params.size();
        int shift = returnsValue ? 1 : 0;
        String call = "{" + (returnsValue ? "? = " : "") + "call " + name + "(" + String.join(", ", Collections.nCopies(n, "?")) + ")}";
        // directions and types are checked before the database is asked anything
        if (returnsValue) sqlType(returnType);
        for (int i = 0; i < n; i++)
            if (params.get(i) instanceof Map<?, ?> m && m.containsKey("direction")) {
                String dir = String.valueOf(m.get("direction")).strip().toLowerCase(Locale.ROOT);
                if (!dir.equals("in") && !dir.equals("out") && !dir.equals("inout"))
                    throw new ActionException("DB.BAD_PARAMETER", "Parameter " + (i + 1) + " has direction '" + m.get("direction") + "'", "Use in, out or inout.");
                if (!dir.equals("in")) sqlType(m.get("type") == null ? null : String.valueOf(m.get("type")));
            }
        DbSession dbs = db(ctx, session);
        dbs.guard("procedure", call);
        Connection c = dbs.conn;
        try (CallableStatement cs = c.prepareCall(call)) {
            // index -> output name, in the order the values are read back
            Map<Integer, String> outs = new LinkedHashMap<>();
            if (returnsValue) { cs.registerOutParameter(1, sqlType(returnType)); outs.put(1, "return"); }
            for (int i = 0; i < n; i++) {
                Object p = params.get(i);
                int at = i + 1 + shift;
                if (p instanceof Map<?, ?> m && m.containsKey("direction")) {
                    String dir = String.valueOf(m.get("direction")).strip().toLowerCase(Locale.ROOT);
                    if (!dir.equals("in") && !dir.equals("out") && !dir.equals("inout"))
                        throw new ActionException("DB.BAD_PARAMETER", "Parameter " + (i + 1) + " has direction '" + m.get("direction") + "'", "Use in, out or inout.");
                    if (!dir.equals("out")) bind(cs, at, m.get("value"));
                    if (!dir.equals("in")) {
                        cs.registerOutParameter(at, sqlType(m.get("type") == null ? null : String.valueOf(m.get("type"))));
                        outs.put(at, m.get("name") == null || String.valueOf(m.get("name")).isBlank() ? String.valueOf(i + 1) : String.valueOf(m.get("name")));
                    }
                } else bind(cs, at, p);
            }
            if (queryTimeout > 0) cs.setQueryTimeout(queryTimeout);
            boolean hasRs = cs.execute();
            Map<String, Object> table = Values.table(List.of(), new ArrayList<>());
            long affected = -1;
            while (true) {
                if (hasRs) {
                    if (DataTablePackage.cols(table).isEmpty()) try (ResultSet rs = cs.getResultSet()) { table = table(rs, Math.max(1, maxRows)); }
                } else {
                    int u = cs.getUpdateCount();
                    if (u == -1) break;
                    affected = Math.max(affected, 0) + u;
                }
                hasRs = cs.getMoreResults();
            }
            // output values are read after the result sets, as JDBC asks; some drivers (H2) hand a function's value back as a
            // one-cell result set instead, which then stands for it
            Map<String, Object> outValues = new LinkedHashMap<>();
            for (Map.Entry<Integer, String> o : outs.entrySet()) {
                try { outValues.put(o.getValue(), value(cs.getObject(o.getKey()))); }
                catch (SQLException e) {
                    List<List<Object>> rows = DataTablePackage.rows(table);
                    if (!"return".equals(o.getValue()) || rows.size() != 1 || rows.get(0).size() != 1) throw e;
                    outValues.put("return", rows.get(0).get(0));
                }
            }
            return Out.of("table", table, "row_count", BigDecimal.valueOf(DataTablePackage.rows(table).size()), "rows_affected", BigDecimal.valueOf(affected),
                    "out_parameters", outValues);
        } catch (SQLException e) { throw sql(e); }
    }

    private static int sqlType(String name) {
        if (name == null || name.isBlank()) return Types.VARCHAR;
        Integer t = OUT_TYPES.get(name.strip().toLowerCase(Locale.ROOT));
        if (t == null) throw new ActionException("DB.BAD_PARAMETER", "Unknown parameter type '" + name + "'", "Use one of " + String.join(", ", new TreeSet<>(OUT_TYPES.keySet())) + ".");
        return t;
    }

    @Action(id = "export_to_file", name = "Export to CSV file", category = "Database", timeoutSeconds = 3600, capabilities = {"network", "filesystem"},
            description = "Run a SELECT or a stored procedure with ? parameters and write its rows to a CSV file without loading them into memory.",
            panel = "(Rows from: A SELECT = sql / A stored procedure = procedure), parameters, path, encoding, header | delimiter, overwrite, append, skip_when_no_rows, max_rows, query_timeout_seconds, session")
    @Output(name = "path", type = OoaType.FILE, description = "Written file.")
    @Output(name = "row_count", type = OoaType.NUMBER, description = "Rows written.")
    public Map<String, Object> exportToFile(ActionContext ctx,
            @Input(name = "sql", type = OoaType.STRING, required = false, description = "SELECT statement with ? placeholders (or use procedure).") String sql,
            @Input(name = "path", type = OoaType.FILE, description = "CSV file to create.") String path,
            @Input(name = "parameters", type = OoaType.LIST, required = false, description = "Values for the ? placeholders, in order.") List<Object> params,
            @Input(name = "delimiter", type = OoaType.STRING, required = false, defaultValue = "\",\"", description = "Field separator, e.g. , or ; or tab.") String delimiter,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Write the column names as the first line.") boolean header,
            @Input(name = "encoding", type = OoaType.STRING, required = false, defaultValue = "\"utf-8\"", description = "Text encoding of the file.") String encoding,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session,
            @Input(name = "query_timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, description = "Cancel the statement after this many seconds; 0 waits as long as the step allows.") int queryTimeout,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Replace an existing file; when false an existing file stops the step.") boolean overwrite,
            @Input(name = "procedure", type = OoaType.STRING, required = false, example = "dbo.month_report",
                    description = "Stored procedure whose first result set is written, used instead of sql; parameters are its input values in order.") String procedure,
            @Input(name = "max_rows", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, description = "Stop after writing this many rows; 0 writes them all.") int maxRows,
            @Input(name = "append", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Add the rows to the end of the file when it is there (without a second header line).") boolean append,
            @Input(name = "skip_when_no_rows", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Make no file when the query gives no rows (path is then empty).") boolean skipWhenNone) {
        boolean byProc = procedure != null && !procedure.isBlank(), bySql = sql != null && !sql.isBlank();
        if (byProc == bySql)
            throw new ActionException("DB.BAD_INPUT", byProc ? "Both sql and procedure are given" : "No SELECT or procedure given", "Fill in either sql or procedure.");
        if (maxRows < 0) throw new ActionException("DB.BAD_INPUT", "max_rows cannot be negative", "Use 0 for all rows, or a positive limit.");
        String proc = byProc ? identifier(procedure, "procedure") : null;
        char d = CsvPackage.delimiterText(delimiter).charAt(0);
        java.nio.file.Path p = ctx.resolvePath(path);
        boolean adding = append && java.nio.file.Files.exists(p);
        if (!overwrite && !adding && java.nio.file.Files.exists(p)) throw new ActionException("DB.FILE_EXISTS", "File already exists: " + p, "Set overwrite to true or choose another name.");
        DbSession dbs = db(ctx, session);
        dbs.guard(byProc ? "procedure" : null, sql);
        Connection c = dbs.conn;
        long count = 0;
        try (PreparedStatement ps = byProc ? c.prepareCall("{call " + proc + "(" + String.join(", ", Collections.nCopies(params == null ? 0 : params.size(), "?")) + ")}") : prepare(c, sql, params)) {
            if (byProc && params != null) for (int i = 0; i < params.size(); i++) bind(ps, i + 1, params.get(i));
            ps.setFetchSize(1000);
            if (maxRows > 0) ps.setMaxRows(maxRows);
            if (queryTimeout > 0) ps.setQueryTimeout(queryTimeout);
            try (ResultSet rs = byProc ? firstResultSet(ps, proc) : ps.executeQuery()) {
                boolean first = rs.next();
                if (!first && skipWhenNone) return Out.of("path", "", "row_count", BigDecimal.ZERO);   // no rows: no file
                if (p.getParent() != null) java.nio.file.Files.createDirectories(p.getParent());
                java.nio.file.OpenOption[] how = adding ? new java.nio.file.OpenOption[]{java.nio.file.StandardOpenOption.APPEND}
                        : new java.nio.file.OpenOption[]{java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, java.nio.file.StandardOpenOption.WRITE};
                try (java.io.BufferedWriter w = java.nio.file.Files.newBufferedWriter(p, FilePackage.charset(encoding), how)) {
                    ResultSetMetaData md = rs.getMetaData();
                    int n = md.getColumnCount();
                    if (header && !adding) {
                        for (int i = 1; i <= n; i++) { if (i > 1) w.write(d); w.write(CsvPackage.quote(md.getColumnLabel(i), d)); }
                        w.write("\r\n");
                    }
                    for (boolean more = first; more && (maxRows == 0 || count < maxRows); more = rs.next()) {
                        for (int i = 1; i <= n; i++) { if (i > 1) w.write(d); w.write(CsvPackage.quote(Values.text(value(rs.getObject(i))), d)); }
                        w.write("\r\n");
                        if (++count % 10_000 == 0) ctx.checkCancelled();
                    }
                }
            }
        } catch (SQLException e) { throw sql(e);
        } catch (java.io.IOException e) { throw new ActionException("DB.EXPORT_FAILED", "Cannot write " + p + ": " + e.getMessage(), "Check the folder exists and the file is not open.", true); }
        return Out.of("path", p.toString(), "row_count", BigDecimal.valueOf(count));
    }

    public Map<String, Object> exportToFile(ActionContext ctx, String sql, String path, List<Object> params, String delimiter, boolean header, String encoding,
            String session, int queryTimeout, boolean overwrite) {
        return exportToFile(ctx, sql, path, params, delimiter, header, encoding, session, queryTimeout, overwrite, null, 0, false, false);
    }

    public Map<String, Object> exportToFile(ActionContext ctx, String sql, String path, List<Object> params, String delimiter, boolean header, String encoding,
            String session, int queryTimeout, boolean overwrite, String procedure, int maxRows) {
        return exportToFile(ctx, sql, path, params, delimiter, header, encoding, session, queryTimeout, overwrite, procedure, maxRows, false, false);
    }

    /** Runs the procedure call and returns its first result set, skipping update counts before it. */
    private static ResultSet firstResultSet(PreparedStatement ps, String proc) throws SQLException {
        boolean hasRs = ps.execute();
        while (!hasRs) {
            if (ps.getUpdateCount() == -1)
                throw new ActionException("DB.NO_RESULT", "The procedure " + proc + " returned no rows to export", "Choose a procedure that ends with a SELECT, or use Run stored procedure.");
            hasRs = ps.getMoreResults();
        }
        return ps.getResultSet();
    }

    @Action(id = "list_tables", name = "List tables", category = "Schema", idempotent = true, capabilities = "network",
            description = "List the tables and views the connection can see, optionally in one schema.",
            panel = "[Only one schema: schema], include_views | session")
    @Output(name = "table", type = OoaType.TABLE, description = "Columns: schema, name, type.")
    public Map<String, Object> listTables(ActionContext ctx,
            @Input(name = "schema", type = OoaType.STRING, required = false, description = "Only this schema; all schemas when empty.") String schema,
            @Input(name = "include_views", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Also list views.") boolean views,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session) {
        Connection c = ctx.session(session, DbSession.class).conn;
        String[] types = views ? new String[]{"TABLE", "VIEW", "BASE TABLE"} : new String[]{"TABLE", "BASE TABLE"};
        List<Object> rows = new ArrayList<>();
        try (ResultSet rs = c.getMetaData().getTables(null, schema == null || schema.isBlank() ? null : schema, "%", types)) {
            while (rs.next()) rows.add(new ArrayList<>(Arrays.asList(rs.getString("TABLE_SCHEM"), rs.getString("TABLE_NAME"), rs.getString("TABLE_TYPE"))));
        } catch (SQLException e) { throw sql(e); }
        return Map.of("table", Values.table(List.of("schema", "name", "type"), rows));
    }

    @Action(id = "describe_table", name = "Describe table", category = "Schema", idempotent = true, capabilities = "network",
            description = "Return the columns of a table with their types, sizes and whether they accept empty values.",
            panel = "table | session")
    @Output(name = "table", type = OoaType.TABLE, description = "Columns: name, type, size, nullable, position.")
    public Map<String, Object> describeTable(ActionContext ctx,
            @Input(name = "table", type = OoaType.STRING, description = "Table name, optionally schema.table.") String tableName,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session) {
        String t = identifier(tableName, "table");
        String schema = t.contains(".") ? t.substring(0, t.lastIndexOf('.')) : null, name = t.substring(t.lastIndexOf('.') + 1);
        if (schema != null && schema.contains(".")) schema = schema.substring(schema.lastIndexOf('.') + 1);
        Connection c = ctx.session(session, DbSession.class).conn;
        List<Object> rows = new ArrayList<>();
        try {
            DatabaseMetaData md = c.getMetaData();
            for (String[] v : List.of(new String[]{schema, name}, new String[]{schema == null ? null : schema.toUpperCase(Locale.ROOT), name.toUpperCase(Locale.ROOT)},
                    new String[]{schema == null ? null : schema.toLowerCase(Locale.ROOT), name.toLowerCase(Locale.ROOT)})) {
                String esc = md.getSearchStringEscape();
                String pattern = esc == null || esc.isEmpty() ? v[1] : v[1].replace(esc, esc + esc).replace("_", esc + "_");
                try (ResultSet rs = md.getColumns(null, v[0], pattern, "%")) {
                    while (rs.next()) if (rs.getString("TABLE_NAME").equalsIgnoreCase(name)) rows.add(new ArrayList<>(Arrays.asList(rs.getString("COLUMN_NAME"), rs.getString("TYPE_NAME"),
                            BigDecimal.valueOf(rs.getInt("COLUMN_SIZE")), rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls, BigDecimal.valueOf(rs.getInt("ORDINAL_POSITION")))));
                }
                if (!rows.isEmpty()) break;
            }
        } catch (SQLException e) { throw sql(e); }
        if (rows.isEmpty()) throw new ActionException("DB.TABLE_NOT_FOUND", "Table '" + t + "' was not found", "Use List tables to see the exact names.");
        return Map.of("table", Values.table(List.of("name", "type", "size", "nullable", "position"), rows));
    }

    @Action(id = "disconnect", name = "Disconnect", category = "Database", description = "Close the session. Uncommitted changes are rolled back.",
            panel = "session")
    public Map<String, Object> disconnect(ActionContext ctx, @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"db\"", description = "Session name.") String session) {
        Object s = ctx.sessions().remove(session);
        if (s instanceof DbSession d) try { d.close(); } catch (SQLException e) { throw sql(e); }
        return Map.of();
    }
}
