package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.sdk.OoaException;

import java.sql.*;
import java.util.*;

/**
 * JDBC access with a small connection pool and versioned schema migrations. Portable SQL that runs on embedded H2
 * (default, PostgreSQL compatibility mode), on PostgreSQL and on Microsoft SQL Server (translated by
 * {@link SqlServerDialect}). The connection comes from {@code config/ooa-db.properties} ({@link DbConfig}).
 */
public final class Db implements AutoCloseable {
    private final String url, user, password;
    private final int poolMax;
    /** A tenant's schema in a shared database (SaaS), or null: every connection of this Db works in it. */
    private final String schema;
    private final Deque<Connection> pool = new ArrayDeque<>();
    private final ThreadLocal<Connection> txConn = new ThreadLocal<>();
    public final boolean postgres, sqlServer, h2;
    private volatile Boolean anyCase;

    /**
     * Text taken as written in a LIKE pattern: always write the condition as LIKE ? ESCAPE '!'. Without an ESCAPE the
     * databases differ (PostgreSQL and H2 take a backslash, SQL Server nothing), and _ matches any character.
     */
    public static String likeText(String text) { return text.replace("!", "!!").replace("%", "!%").replace("_", "!_").replace("[", "!["); }

    /** The pattern for everything below a folder: "Finance/AP" gives "Finance/AP/%". */
    public static String likeBelow(String folder) { return likeText(folder) + "/%"; }

    /** Whether this database takes "finance" and "Finance" for the same text (SQL Server's usual collation does). */
    public boolean ignoresCase() {
        Boolean b = anyCase;
        if (b == null) anyCase = b = ((Number) one("SELECT CASE WHEN 'a' = 'A' THEN 1 ELSE 0 END AS n").get("n")).intValue() == 1;
        return b;
    }

    public Db(String url, String user, String password) { this(url, user, password, 10); }

    public Db(String url, String user, String password, int poolMax) { this(url, user, password, poolMax, null); }

    private Db(String url, String user, String password, int poolMax, String schema) {
        this.url = url; this.user = user; this.password = password; this.poolMax = poolMax; this.schema = schema;
        this.postgres = url.startsWith("jdbc:postgresql:");
        this.sqlServer = url.startsWith("jdbc:sqlserver:");
        this.h2 = url.startsWith("jdbc:h2:");
        try (Connection c = open()) { /* fail fast on a wrong URL or missing driver */ }
        catch (SQLException e) { throw new OoaException("CR.DB_UNAVAILABLE", "Cannot open the database: " + e.getMessage(), "Check the database settings (config\\ooa-db.properties or --db-url), the user and password, and that the database server is running."); }
    }

    /** The database described by a configuration file, signed in as the runtime account (or, with setup, the setup account). */
    public static Db open(DbConfig cfg, java.nio.file.Path dataDir, Vault vault, boolean setup) {
        if (cfg.engine().equals("h2")) return embedded(dataDir);
        if (setup && !cfg.hasSetupAccount()) throw new OoaException("CR.DB_CONFIG", "No setup account in " + cfg.file, "Add setup.user and run: ooa db set-password --setup");
        // Windows sign-in: the process's own account, unless a SQL login is named for setting up the schema
        if (cfg.integrated(setup)) return new Db(cfg.url(dataDir, false, setup), "", "", cfg.poolMax());
        return new Db(cfg.url(dataDir, false, setup), setup ? cfg.get("setup.user") : cfg.get("user"), cfg.password(vault, setup), cfg.poolMax());
    }

    public static Db embedded(java.nio.file.Path dir) {
        String test = System.getProperty("ooa.test.db");
        if (test != null && !test.isBlank()) return testDatabase(test, dir);
        return h2File(dir);
    }

    /** The embedded H2 database file (controlroom.mv.db) of a data folder. */
    public static Db h2File(java.nio.file.Path dir) {
        return new Db("jdbc:h2:file:" + dir.resolve("controlroom").toAbsolutePath() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;AUTO_SERVER=FALSE", "ooa", "");
    }

    /**
     * Test runs only (-Pooa.test.db=jdbc:sqlserver://host:port;encrypt=false, or jdbc:postgresql://host:port/, with
     * ooa.test.db.user and ooa.test.db.password): each data folder gets its own database named after the folder, so the
     * whole test suite runs against SQL Server or PostgreSQL unchanged. The databases are named ooa_t_*.
     */
    private static Db testDatabase(String base, java.nio.file.Path dir) {
        String user = System.getProperty("ooa.test.db.user", ""), pw = System.getProperty("ooa.test.db.password", "");
        String name = "ooa_t_" + Security.sha256(dir.toAbsolutePath().normalize().toString()).substring(0, 20);
        if (base.startsWith("jdbc:postgresql:")) {
            String server = base.endsWith("/") ? base : base + "/";
            try (Connection c = DriverManager.getConnection(server + "postgres", user, pw); Statement s = c.createStatement()) {
                try (ResultSet r = s.executeQuery("SELECT 1 FROM pg_database WHERE datname = '" + name + "'")) {
                    if (!r.next()) s.execute("CREATE DATABASE " + name);
                }
            } catch (SQLException e) { throw new OoaException("CR.DB_UNAVAILABLE", "Cannot create the test database: " + e.getMessage(), "Check that the test database (H2) can be created in the data folder."); }
            return new Db(server + name, user, pw);
        }
        try (Connection c = DriverManager.getConnection(base + ";databaseName=master", user, pw); Statement s = c.createStatement()) {
            s.execute("IF DB_ID('" + name + "') IS NULL BEGIN CREATE DATABASE [" + name + "]; ALTER DATABASE [" + name + "] SET READ_COMMITTED_SNAPSHOT ON; END");
        } catch (SQLException e) { throw new OoaException("CR.DB_UNAVAILABLE", "Cannot create the test database: " + e.getMessage(), "Check that the test database (H2) can be created in the data folder."); }
        return new Db(base + ";databaseName=" + name + ";sendTimeAsDatetime=false", user, pw);
    }

    static final java.util.regex.Pattern SCHEMA_NAME = java.util.regex.Pattern.compile("^[a-z][a-z0-9_]{0,62}$");

    /**
     * The same database server, working in another schema (created when missing): a SaaS tenant's own tables, or the
     * region's tenant catalog. PostgreSQL and H2 only. A small pool, since a region holds many tenants.
     */
    public Db inSchema(String name, int poolMax) {
        if (!SCHEMA_NAME.matcher(name).matches()) throw new OoaException("CR.DB_CONFIG", "Not a schema name: " + name, "Use lower-case letters, digits and _ in a schema name.");
        if (sqlServer) throw new OoaException("CR.DB_CONFIG", "Tenants need PostgreSQL (or H2 for tests), not SQL Server", "Host tenants on PostgreSQL; SQL Server serves one organisation only.");
        try (Connection c = open(); Statement s = c.createStatement()) { s.execute("CREATE SCHEMA IF NOT EXISTS " + name); }
        catch (SQLException e) { throw new OoaException("CR.DB_UNAVAILABLE", "Cannot create schema " + name + ": " + e.getMessage(), "Check that the database user may create schemas (CREATE on the database)."); }
        return new Db(url, user, password, poolMax, name);
    }

    /** Removes a schema with everything in it (a deleted tenant). */
    public void dropSchema(String name) {
        if (!SCHEMA_NAME.matcher(name).matches() || name.equals(schema)) throw new OoaException("CR.DB_CONFIG", "Not a schema to remove: " + name, "Remove only a tenant's own schema.");
        try (Connection c = open(); Statement s = c.createStatement()) { s.execute("DROP SCHEMA IF EXISTS " + name + " CASCADE"); }
        catch (SQLException e) { throw new OoaException("CR.DB_ERROR", "Cannot remove schema " + name + ": " + e.getMessage(), "Check that the database user may drop the schema, and that nothing else is using it."); }
    }

    /** The schema this Db works in, or null for the database's default. */
    public String schema() { return schema; }

    /** Closes the pooled connections that wait unused (a tenant nobody used for a while); the next use opens new ones. */
    public synchronized void closeIdle() {
        for (Connection c : pool) try { c.close(); } catch (SQLException ignored) { }
        pool.clear();
    }

    /** The account this connection signs in with (shown on the console, never the password). */
    public String user() { return user; }

    private Connection open() throws SQLException {
        Connection c = user.isEmpty() && password.isEmpty() && url.contains("integratedSecurity=true") ? DriverManager.getConnection(url) : DriverManager.getConnection(url, user, password);
        if (schema != null) {
            try { c.setSchema(schema); }
            catch (SQLException e) { c.close(); throw e; }
        }
        return c;
    }

    private synchronized Connection borrow() throws SQLException {
        Connection c = pool.pollFirst();
        if (c != null && c.isValid(2)) return c;
        if (c != null) try { c.close(); } catch (SQLException ignored) { }
        return open();
    }

    private synchronized void giveBack(Connection c) {
        try {
            if (c.isClosed()) return;
            if (!c.getAutoCommit()) { c.rollback(); c.setAutoCommit(true); }
            if (pool.size() < poolMax) pool.addLast(c); else c.close();
        } catch (SQLException ignored) { }
    }

    public interface Work<T> { T run() throws SQLException; }

    /** Whether this thread is inside a transaction (a nested tx() joins it rather than starting its own). */
    public boolean inTransaction() { return txConn.get() != null; }

    /** Runs work in one transaction; nested calls join it. Any exception rolls everything back. */
    public <T> T tx(Work<T> work) {
        if (txConn.get() != null) { try { return work.run(); } catch (SQLException e) { throw dbError(e); } }
        Connection c = null;
        try {
            c = borrow();
            c.setAutoCommit(false);
            txConn.set(c);
            T r = work.run();
            c.commit();
            return r;
        } catch (SQLException e) {
            try { if (c != null) c.rollback(); } catch (SQLException ignored) { }
            throw dbError(e);
        } catch (RuntimeException e) {
            try { if (c != null) c.rollback(); } catch (SQLException ignored) { }
            throw e;
        } finally {
            txConn.remove();
            if (c != null) giveBack(c);
        }
    }

    /** Records to write once the change is saved (see {@link #saveAll}); null outside it. */
    private final ThreadLocal<List<Runnable>> afterSave = new ThreadLocal<>();

    /**
     * Saves everything the work writes, or nothing when any of it is refused, so a refused form never leaves half of
     * itself behind. Audit records of the work are written after the commit: the audit has a lock of its own, which must
     * not wait for a transaction that is still open.
     */
    public <T> T saveAll(Work<T> work) {
        if (afterSave.get() != null) { try { return work.run(); } catch (SQLException e) { throw dbError(e); } }
        List<Runnable> later = new ArrayList<>();
        T r;
        afterSave.set(later);
        try { r = tx(work); } finally { afterSave.remove(); }
        for (Runnable l : later) l.run();
        return r;
    }

    /** Keeps this for after the commit when a saveAll is going on (true); false: do it now. */
    boolean afterSave(Runnable r) {
        List<Runnable> later = afterSave.get();
        return later != null && later.add(r);
    }

    private static final java.util.regex.Pattern LONG_COLUMN = java.util.regex.Pattern.compile("(?i)column [\"'](\\w+)(?: [A-Z ]*\\((\\d+)\\))?");

    /** The database names the column a text does not fit in: the person reads which one, in words, and how much fits (L4-07). */
    static OoaException tooLong(String detail) {
        java.util.regex.Matcher m = LONG_COLUMN.matcher(detail);
        if (!m.find()) return new OoaException("CR.BAD_INPUT", "Some of the text is too long to save", "Shorten the name, description or other long text, then save again.");
        String what = m.group(1).toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
        return new OoaException("CR.BAD_INPUT", "The " + what + " is too long to save" + (m.group(2) == null ? "" : ": at most " + m.group(2) + " characters fit"), "Shorten the " + what + ", then save again.");
    }

    private static OoaException dbError(SQLException e) {
        String state = e.getSQLState() == null ? "" : e.getSQLState();
        int no = e.getErrorCode();   // SQL Server tells these apart by its error number only
        String detail = e.getMessage() == null ? "" : e.getMessage().split("\n")[0];
        // the person gets plain words; the database's own text (its tables, constraints and SQL) goes to the server log
        if (state.startsWith("23")) {
            System.err.println("Database refused a change: " + detail);
            return new OoaException("CR.CONFLICT", state.equals("23505") || no == 2627 || no == 2601 ? "Something with the same name or id already exists" : "The change conflicts with existing data",
                    "Refresh and try again, or use another name.");
        }
        if (state.equals("22001") || no == 2628 || no == 8152) {
            System.err.println("Database refused a change: " + detail);
            return tooLong(detail);
        }
        System.err.println("Database error: " + detail + " (" + state + " " + no + ")");
        return new OoaException("CR.DB_ERROR", "The database could not do this", "Check that the database is running and reachable; the server log has the full error.");
    }

    private <T> T withConn(Work2<T> w) {
        Connection tc = txConn.get();
        if (tc != null) { try { return w.run(tc); } catch (SQLException e) { throw dbError(e); } }
        Connection c = null;
        try { c = borrow(); return w.run(c); }
        catch (SQLException e) { throw dbError(e); }
        finally { if (c != null) giveBack(c); }
    }

    private interface Work2<T> { T run(Connection c) throws SQLException; }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            Object p = params[i];
            if (p instanceof java.time.Instant t) ps.setTimestamp(i + 1, Timestamp.from(t));
            // L4-08: a list or record where a text or number is kept is the caller's to correct (the database would answer in its own words)
            else if (p instanceof Map || p instanceof java.util.Collection) throw new OoaException("CR.BAD_INPUT", "A list or record was sent where a text or a number belongs", "Check the values sent against the API reference, then try again.");
            // the empty character (code 0) is no text anyone types, and not every database can keep it
            else if (p instanceof String s && s.indexOf('\0') >= 0) ps.setObject(i + 1, s.replace("\0", ""));
            else ps.setObject(i + 1, p);
        }
    }

    public List<Map<String, Object>> query(String sql0, Object... params0) {
        SqlServerDialect.Statement st = sqlServer ? SqlServerDialect.statement(sql0) : null;
        String sql = st == null ? sql0 : st.sql();
        Object[] params = st == null ? params0 : st.reorder(params0);
        return withConn(c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    List<Map<String, Object>> out = new ArrayList<>();
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            Object v = rs.getObject(i);
                            if (v instanceof Timestamp t) v = t.toInstant().toString();
                            if (v instanceof Clob cl) v = cl.getSubString(1, (int) cl.length());
                            row.put(md.getColumnLabel(i).toLowerCase(Locale.ROOT), v);
                        }
                        out.add(row);
                    }
                    return out;
                }
            }
        });
    }

    public Map<String, Object> one(String sql, Object... params) {
        List<Map<String, Object>> r = query(sql, params);
        return r.isEmpty() ? null : r.get(0);
    }

    public int update(String sql0, Object... params0) {
        SqlServerDialect.Statement st = sqlServer ? SqlServerDialect.statement(sql0) : null;
        String sql = st == null ? sql0 : st.sql();
        Object[] params = st == null ? params0 : st.reorder(params0);
        int n = withConn(c -> { try (PreparedStatement ps = c.prepareStatement(sql)) { bind(ps, params); return ps.executeUpdate(); } });
        if (n > 0 && shown(sql0)) changed();
        return n;
    }

    // ---------- the change feed for the console (live updates) ----------

    /** Counts writes that people see in the console on this node; the console's change feed waits on it. */
    private final java.util.concurrent.atomic.AtomicLong changes = new java.util.concurrent.atomic.AtomicLong();
    private final Object changeSignal = new Object();

    long changeCount() { return changes.get(); }

    private void changed() {
        changes.incrementAndGet();
        synchronized (changeSignal) { changeSignal.notifyAll(); }
    }

    /** Waits up to ms for a write (returns at once if one came after the count seen). */
    void awaitChange(long seen, long ms) throws InterruptedException {
        synchronized (changeSignal) { if (changes.get() == seen) changeSignal.wait(Math.max(1, ms)); }
    }

    /** Writes that change what the console shows: not heartbeats, sign-in bookkeeping or the cluster lease. */
    private static boolean shown(String sql) {
        String s = sql.length() > 60 ? sql.substring(0, 60) : sql;
        return !(s.startsWith("UPDATE devices SET last_seen") || s.contains("cluster_") || s.contains("auth_pending") || s.contains("sessions")
            || s.startsWith("UPDATE users SET last_") || s.contains("settings") || s.contains("license_usage"));
    }

    private static final String[] SCHEMA_V1 = {
        "CREATE TABLE users (id VARCHAR(40) PRIMARY KEY, username VARCHAR(80) NOT NULL UNIQUE, display_name VARCHAR(200), password_hash VARCHAR(300) NOT NULL, " +
            "role VARCHAR(30) NOT NULL, enabled BOOLEAN NOT NULL, must_change BOOLEAN NOT NULL, failed INT NOT NULL, locked_until TIMESTAMP, created TIMESTAMP NOT NULL, last_login TIMESTAMP)",
        "CREATE TABLE sessions (token_hash VARCHAR(64) PRIMARY KEY, user_id VARCHAR(40) NOT NULL, created TIMESTAMP NOT NULL, expires TIMESTAMP NOT NULL, ip VARCHAR(64))",
        "CREATE TABLE audit (seq BIGINT PRIMARY KEY, ts TIMESTAMP NOT NULL, actor VARCHAR(120) NOT NULL, action VARCHAR(80) NOT NULL, object_type VARCHAR(40), object_id VARCHAR(400), " +
            "details VARCHAR(4000), result VARCHAR(20) NOT NULL, ip VARCHAR(64), prev_hash VARCHAR(64) NOT NULL, hash VARCHAR(64) NOT NULL)",
        "CREATE TABLE bots (path VARCHAR(400) PRIMARY KEY, bot_id VARCHAR(100) NOT NULL UNIQUE, name VARCHAR(200), description VARCHAR(2000), latest_version INT NOT NULL, " +
            "production_version INT, locked_by VARCHAR(80), locked_at TIMESTAMP, created TIMESTAMP NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE TABLE bot_versions (path VARCHAR(400) NOT NULL, version INT NOT NULL, content VARCHAR(1000000) NOT NULL, sha256 VARCHAR(64) NOT NULL, comment VARCHAR(1000), " +
            "author VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL, PRIMARY KEY (path, version))",
        "CREATE TABLE devices (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL, hostname VARCHAR(200), os VARCHAR(120), agent_version VARCHAR(40), secret_hash VARCHAR(64) NOT NULL, " +
            "enabled BOOLEAN NOT NULL, last_seen TIMESTAMP, registered TIMESTAMP NOT NULL, registered_by VARCHAR(80))",
        "CREATE TABLE registration_keys (key_hash VARCHAR(64) PRIMARY KEY, created_by VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL, expires TIMESTAMP NOT NULL, used_by VARCHAR(40))",
        "CREATE TABLE runs (id VARCHAR(40) PRIMARY KEY, bot_path VARCHAR(400) NOT NULL, version INT NOT NULL, device_id VARCHAR(40) NOT NULL, status VARCHAR(20) NOT NULL, " +
            "inputs VARCHAR(100000), requested_by VARCHAR(80) NOT NULL, source VARCHAR(40) NOT NULL, created TIMESTAMP NOT NULL, started TIMESTAMP, finished TIMESTAMP, " +
            "duration_ms BIGINT, error VARCHAR(10000), outputs VARCHAR(100000), cancel_requested BOOLEAN NOT NULL, pause_requested BOOLEAN NOT NULL, steps INT)",
        "CREATE INDEX runs_status ON runs (status, device_id)",
        "CREATE TABLE run_events (run_id VARCHAR(40) NOT NULL, seq BIGINT NOT NULL, event VARCHAR(20000) NOT NULL, PRIMARY KEY (run_id, seq))",
        "CREATE TABLE schedules (id VARCHAR(40) PRIMARY KEY, name VARCHAR(200) NOT NULL, bot_path VARCHAR(400) NOT NULL, device_id VARCHAR(40) NOT NULL, kind VARCHAR(20) NOT NULL, " +
            "every_minutes INT, at_time VARCHAR(5), days VARCHAR(40), time_zone VARCHAR(60) NOT NULL, inputs VARCHAR(100000), enabled BOOLEAN NOT NULL, next_run TIMESTAMP, last_run TIMESTAMP, created_by VARCHAR(80))",
        "CREATE TABLE triggers (id VARCHAR(40) PRIMARY KEY, name VARCHAR(200) NOT NULL, bot_path VARCHAR(400) NOT NULL, device_id VARCHAR(40) NOT NULL, kind VARCHAR(20) NOT NULL, " +
            "folder VARCHAR(500), pattern VARCHAR(200), secret_hash VARCHAR(64), enabled BOOLEAN NOT NULL, created_by VARCHAR(80))",
        "CREATE TABLE lockers (name VARCHAR(80) PRIMARY KEY, description VARCHAR(500), owners VARCHAR(1000) NOT NULL, consumers VARCHAR(1000) NOT NULL, created_by VARCHAR(80))",
        "CREATE TABLE credentials (locker VARCHAR(80) NOT NULL, name VARCHAR(80) NOT NULL, attribute VARCHAR(80) NOT NULL, ciphertext VARCHAR(20000) NOT NULL, " +
            "updated TIMESTAMP NOT NULL, updated_by VARCHAR(80), PRIMARY KEY (locker, name, attribute))",
        "CREATE TABLE global_values (name VARCHAR(80) PRIMARY KEY, json_value VARCHAR(100000) NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
    };

    /** Version 2 (Part 4): settings, custom roles, API keys, runner pools, work queues, model connections, holiday calendars, toolkit switches. */
    private static final String[] SCHEMA_V2 = {
        "CREATE TABLE settings (name VARCHAR(80) PRIMARY KEY, json_value VARCHAR(10000) NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE TABLE roles (name VARCHAR(40) PRIMARY KEY, description VARCHAR(500), permissions VARCHAR(4000) NOT NULL, created_by VARCHAR(80), created TIMESTAMP NOT NULL)",
        "CREATE TABLE api_keys (id VARCHAR(40) PRIMARY KEY, user_id VARCHAR(40) NOT NULL, name VARCHAR(120) NOT NULL, key_hash VARCHAR(64) NOT NULL UNIQUE, " +
            "created TIMESTAMP NOT NULL, expires TIMESTAMP, last_used TIMESTAMP)",
        "CREATE TABLE device_pools (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL UNIQUE, description VARCHAR(500), devices VARCHAR(4000) NOT NULL, created_by VARCHAR(80), created TIMESTAMP NOT NULL)",
        "CREATE TABLE queues (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL UNIQUE, description VARCHAR(1000), bot_path VARCHAR(400), pool_id VARCHAR(40), " +
            "sla_minutes INT, max_attempts INT NOT NULL, processing BOOLEAN NOT NULL, run_as VARCHAR(80), created_by VARCHAR(80), created TIMESTAMP NOT NULL)",
        "CREATE TABLE queue_items (id VARCHAR(40) PRIMARY KEY, queue_id VARCHAR(40) NOT NULL, reference VARCHAR(200), data VARCHAR(100000) NOT NULL, status VARCHAR(20) NOT NULL, " +
            "priority INT NOT NULL, attempts INT NOT NULL, run_id VARCHAR(40), device_id VARCHAR(40), error VARCHAR(10000), result VARCHAR(100000), " +
            "created TIMESTAMP NOT NULL, updated TIMESTAMP NOT NULL, finished TIMESTAMP)",
        "CREATE INDEX queue_items_next ON queue_items (queue_id, status, priority, created)",
        "CREATE TABLE model_connections (name VARCHAR(60) PRIMARY KEY, provider VARCHAR(40) NOT NULL, model VARCHAR(200), base_url VARCHAR(500), key_ref VARCHAR(300), " +
            "description VARCHAR(500), updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE TABLE holiday_calendars (name VARCHAR(80) PRIMARY KEY, dates VARCHAR(20000) NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE TABLE toolkit_settings (id VARCHAR(120) PRIMARY KEY, enabled BOOLEAN NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "ALTER TABLE runs ADD COLUMN callback_url VARCHAR(1000)",
        "ALTER TABLE runs ADD COLUMN priority INT",
        "ALTER TABLE runs ADD COLUMN queue_item_id VARCHAR(40)",
        "ALTER TABLE schedules ADD COLUMN holiday_calendar VARCHAR(80)",
        "ALTER TABLE schedules ADD COLUMN pool_id VARCHAR(40)",
        "ALTER TABLE schedules ALTER COLUMN device_id DROP NOT NULL",
        "ALTER TABLE triggers ADD COLUMN config VARCHAR(10000)",
        "ALTER TABLE triggers ADD COLUMN last_fired TIMESTAMP",
        "ALTER TABLE triggers ADD COLUMN fire_count INT",
        "ALTER TABLE triggers ADD COLUMN last_error VARCHAR(2000)",
        "ALTER TABLE triggers ADD COLUMN last_hash VARCHAR(64)",
        "ALTER TABLE bots ADD COLUMN minutes_saved INT",
        "ALTER TABLE users ADD COLUMN email VARCHAR(200)",
    };

    /** Version 3: external vault links, AI usage records, the human task inbox, workflow runs and single sign-on. */
    private static final String[] SCHEMA_V3 = {
        "ALTER TABLE lockers ADD COLUMN external VARCHAR(4000)",
        "ALTER TABLE lockers ADD COLUMN external_secret VARCHAR(8000)",
        "CREATE TABLE ai_calls (id VARCHAR(40) PRIMARY KEY, run_id VARCHAR(40), bot_path VARCHAR(400), requested_by VARCHAR(80), ts TIMESTAMP NOT NULL, purpose VARCHAR(80), " +
            "provider VARCHAR(40), model VARCHAR(200), input_tokens INT, output_tokens INT, latency_ms BIGINT, masked VARCHAR(1000), tool_calls VARCHAR(2000), prompt_sha256 VARCHAR(64))",
        "CREATE INDEX ai_calls_ts ON ai_calls (ts)",
        "CREATE TABLE workflow_runs (id VARCHAR(40) PRIMARY KEY, path VARCHAR(400) NOT NULL, version INT NOT NULL, status VARCHAR(20) NOT NULL, stage VARCHAR(80), " +
            "data VARCHAR(100000) NOT NULL, history VARCHAR(100000) NOT NULL, started_by VARCHAR(80), created TIMESTAMP NOT NULL, updated TIMESTAMP NOT NULL, finished TIMESTAMP, error VARCHAR(4000))",
        "CREATE TABLE human_tasks (id VARCHAR(40) PRIMARY KEY, workflow_run_id VARCHAR(40), stage VARCHAR(80), kind VARCHAR(20) NOT NULL, title VARCHAR(300) NOT NULL, " +
            "description VARCHAR(4000), form VARCHAR(100000), data VARCHAR(100000), assignee VARCHAR(300) NOT NULL, status VARCHAR(20) NOT NULL, claimed_by VARCHAR(80), " +
            "outcome VARCHAR(40), result VARCHAR(100000), created TIMESTAMP NOT NULL, due TIMESTAMP, completed TIMESTAMP, completed_by VARCHAR(80))",
        "CREATE INDEX human_tasks_status ON human_tasks (status, created)",
        "ALTER TABLE users ADD COLUMN sso_subject VARCHAR(300)",
    };

    /**
     * Version 4: repository folders and folder permissions, deleted (recoverable) agents, version labels, run-as users
     * (each user's default runner), run modes, work item models and queue members.
     */
    private static final String[] SCHEMA_V4 = {
        "CREATE TABLE repo_folders (path VARCHAR(400) PRIMARY KEY, description VARCHAR(500), created TIMESTAMP NOT NULL, created_by VARCHAR(80))",
        "CREATE TABLE folder_permissions (folder VARCHAR(400) NOT NULL, principal VARCHAR(120) NOT NULL, access VARCHAR(20) NOT NULL, " +
            "updated TIMESTAMP NOT NULL, updated_by VARCHAR(80), PRIMARY KEY (folder, principal))",
        "ALTER TABLE bots ADD COLUMN deleted_at TIMESTAMP",
        "ALTER TABLE bots ADD COLUMN deleted_by VARCHAR(80)",
        "CREATE TABLE bot_labels (path VARCHAR(400) NOT NULL, label VARCHAR(40) NOT NULL, version INT NOT NULL, created TIMESTAMP NOT NULL, created_by VARCHAR(80), PRIMARY KEY (path, label))",
        "CREATE TABLE user_devices (username VARCHAR(80) PRIMARY KEY, device_id VARCHAR(40) NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "ALTER TABLE runs ADD COLUMN run_as VARCHAR(80)",
        "ALTER TABLE runs ADD COLUMN run_mode VARCHAR(20)",
        "CREATE TABLE work_item_models (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL UNIQUE, description VARCHAR(1000), fields VARCHAR(20000) NOT NULL, " +
            "created TIMESTAMP NOT NULL, created_by VARCHAR(80))",
        "ALTER TABLE queues ADD COLUMN model_id VARCHAR(40)",
        "CREATE TABLE queue_members (queue_id VARCHAR(40) NOT NULL, principal VARCHAR(120) NOT NULL, member_role VARCHAR(20) NOT NULL, " +
            "updated TIMESTAMP NOT NULL, updated_by VARCHAR(80), PRIMARY KEY (queue_id, principal, member_role))",
    };

    /**
     * Version 5: teams, vault folder managers and participants, credential owners and user-provided attributes (each
     * person's own value), and indexes for audit search.
     */
    private static final String[] SCHEMA_V5 = {
        "CREATE TABLE teams (id VARCHAR(40) PRIMARY KEY, name VARCHAR(80) NOT NULL UNIQUE, description VARCHAR(500), created TIMESTAMP NOT NULL, created_by VARCHAR(80))",
        "CREATE TABLE team_members (team_id VARCHAR(40) NOT NULL, username VARCHAR(80) NOT NULL, team_role VARCHAR(20) NOT NULL, PRIMARY KEY (team_id, username))",
        "ALTER TABLE lockers ADD COLUMN managers VARCHAR(1000)",
        "ALTER TABLE lockers ADD COLUMN participants VARCHAR(1000)",
        "CREATE TABLE credential_meta (locker VARCHAR(80) NOT NULL, name VARCHAR(80) NOT NULL, owner VARCHAR(80), description VARCHAR(500), " +
            "user_attributes VARCHAR(1000), created TIMESTAMP NOT NULL, PRIMARY KEY (locker, name))",
        "CREATE TABLE credential_user_values (locker VARCHAR(80) NOT NULL, name VARCHAR(80) NOT NULL, attribute VARCHAR(80) NOT NULL, username VARCHAR(80) NOT NULL, " +
            "ciphertext VARCHAR(20000) NOT NULL, updated TIMESTAMP NOT NULL, PRIMARY KEY (locker, name, attribute, username))",
        "CREATE INDEX audit_ts ON audit (ts)",
        "CREATE INDEX runs_created ON runs (created)",
    };

    /**
     * Version 6: run-as users for schedules and triggers, workflow run references, the code analysis policy and stored
     * reports, and Agent APIs (an agent behind its own URL and token).
     */
    private static final String[] SCHEMA_V6 = {
        "ALTER TABLE schedules ADD COLUMN run_as VARCHAR(80)",
        "ALTER TABLE triggers ADD COLUMN run_as VARCHAR(80)",
        "ALTER TABLE workflow_runs ADD COLUMN reference VARCHAR(200)",
        "CREATE TABLE code_policy (id INT PRIMARY KEY, json_value VARCHAR(20000) NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE TABLE code_analysis (path VARCHAR(400) NOT NULL, version INT NOT NULL, errors INT NOT NULL, warnings INT NOT NULL, violations VARCHAR(100000) NOT NULL, " +
            "analyzed TIMESTAMP NOT NULL, analyzed_by VARCHAR(80), PRIMARY KEY (path, version))",
        "CREATE TABLE api_tasks (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL, bot_path VARCHAR(400) NOT NULL, device_id VARCHAR(40), pool_id VARCHAR(40), " +
            "token_hash VARCHAR(64) NOT NULL, timeout_seconds INT NOT NULL, enabled BOOLEAN NOT NULL, created_by VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL, last_used TIMESTAMP, calls INT NOT NULL)",
    };

    /**
     * Version 7: repository files, credential attribute details (description, masked, password fields only), several
     * roles per user and name details, shared values people may change for themselves, runner log level and type,
     * roles allowed to use a model connection, and Prompt skills kept in One CommandCenter.
     */
    private static final String[] SCHEMA_V7 = {
        "CREATE TABLE repo_files (path VARCHAR(400) PRIMARY KEY, size BIGINT NOT NULL, sha256 VARCHAR(64) NOT NULL, content_type VARCHAR(120), created TIMESTAMP NOT NULL, " +
            "updated TIMESTAMP NOT NULL, updated_by VARCHAR(80), version INT NOT NULL)",
        "ALTER TABLE credential_meta ADD COLUMN attributes_info VARCHAR(10000)",
        "CREATE TABLE user_roles (username VARCHAR(80) NOT NULL, role VARCHAR(40) NOT NULL, PRIMARY KEY (username, role))",
        "ALTER TABLE users ADD COLUMN first_name VARCHAR(100)",
        "ALTER TABLE users ADD COLUMN last_name VARCHAR(100)",
        "ALTER TABLE users ADD COLUMN description VARCHAR(500)",
        "ALTER TABLE global_values ADD COLUMN changeable BOOLEAN",
        "CREATE TABLE user_global_values (name VARCHAR(80) NOT NULL, username VARCHAR(80) NOT NULL, json_value VARCHAR(100000) NOT NULL, updated TIMESTAMP NOT NULL, PRIMARY KEY (name, username))",
        "ALTER TABLE devices ADD COLUMN log_level VARCHAR(20)",
        "ALTER TABLE devices ADD COLUMN device_type VARCHAR(20)",
        "ALTER TABLE model_connections ADD COLUMN allowed_roles VARCHAR(1000)",
        "ALTER TABLE model_connections ADD COLUMN model_type VARCHAR(20)",
        "CREATE TABLE prompt_skills (name VARCHAR(80) PRIMARY KEY, description VARCHAR(500), definition VARCHAR(100000) NOT NULL, version INT NOT NULL, " +
            "shared BOOLEAN NOT NULL, template BOOLEAN NOT NULL, created TIMESTAMP NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80), owner VARCHAR(80))",
        "CREATE TABLE prompt_skill_versions (name VARCHAR(80) NOT NULL, version INT NOT NULL, definition VARCHAR(100000) NOT NULL, updated TIMESTAMP NOT NULL, " +
            "updated_by VARCHAR(80), comment VARCHAR(500), PRIMARY KEY (name, version))",
    };

    /** Version 8: saved connections (a connector's address and vault references, chosen by name on steps). */
    private static final String[] SCHEMA_V8 = {
        "CREATE TABLE connections (name VARCHAR(80) PRIMARY KEY, package VARCHAR(120) NOT NULL, description VARCHAR(500), json_values VARCHAR(100000) NOT NULL, " +
            "json_credentials VARCHAR(10000) NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
    };

    /** Version 9: the installed license file and who holds which seat (Licensing). */
    private static final String[] SCHEMA_V9 = {
        "CREATE TABLE licenses (id VARCHAR(80) PRIMARY KEY, content VARCHAR(20000) NOT NULL, customer VARCHAR(200), expires VARCHAR(10) NOT NULL, " +
            "installed TIMESTAMP NOT NULL, installed_by VARCHAR(80) NOT NULL, active BOOLEAN NOT NULL)",
        "CREATE TABLE license_assignments (principal_type VARCHAR(10) NOT NULL, principal VARCHAR(120) NOT NULL, license_type VARCHAR(40) NOT NULL, " +
            "assigned TIMESTAMP NOT NULL, assigned_by VARCHAR(80), PRIMARY KEY (principal_type, principal, license_type))",
    };

    /** Version 10: each runner's screen (unlocked, locked, no desktop) and what it does after unattended runs. */
    private static final String[] SCHEMA_V10 = {
        "ALTER TABLE devices ADD COLUMN session_state VARCHAR(20)",
        "ALTER TABLE devices ADD COLUMN after_run VARCHAR(20)",
    };

    /** Version 11: two-step sign-in (the secret encrypted with the vault key, recovery codes as hashes, the last code used). */
    private static final String[] SCHEMA_V11 = {
        "ALTER TABLE users ADD COLUMN mfa_enabled BOOLEAN",
        "ALTER TABLE users ADD COLUMN mfa_secret VARCHAR(500)",
        "ALTER TABLE users ADD COLUMN mfa_recovery VARCHAR(1000)",
        "ALTER TABLE users ADD COLUMN mfa_last_step BIGINT",
    };

    /** Version 12: requests for a version to go live in production, approved by someone else (ProductionApproval). */
    private static final String[] SCHEMA_V12 = {
        "CREATE TABLE production_requests (id VARCHAR(40) PRIMARY KEY, path VARCHAR(400) NOT NULL, version INT NOT NULL, requested_by VARCHAR(80) NOT NULL, " +
            "requested TIMESTAMP NOT NULL, comment VARCHAR(2000), status VARCHAR(20) NOT NULL, decided_by VARCHAR(80), decided TIMESTAMP, note VARCHAR(2000))",
        "CREATE INDEX production_requests_status ON production_requests (status)",
    };

    /** Version 13: the build of each runner's program files, and an update an administrator asked for (RunnerUpdates). */
    private static final String[] SCHEMA_V13 = {
        "ALTER TABLE devices ADD COLUMN build VARCHAR(40)",
        "ALTER TABLE devices ADD COLUMN update_requested BOOLEAN",
    };

    /** Version 14: temporary runners (VDI) and runner secret rotation (the previous secret stays valid a few minutes). */
    private static final String[] SCHEMA_V14 = {
        "ALTER TABLE registration_keys ADD COLUMN temporary BOOLEAN",
        "ALTER TABLE devices ADD COLUMN lifespan VARCHAR(20)",
        "ALTER TABLE devices ADD COLUMN secret_set TIMESTAMP",
        "ALTER TABLE devices ADD COLUMN secret_prev_hash VARCHAR(64)",
        "ALTER TABLE devices ADD COLUMN secret_prev_until TIMESTAMP",
    };

    /** Version 15: the toolkits each runner has (id@version, comma separated). */
    private static final String[] SCHEMA_V15 = {
        "ALTER TABLE devices ADD COLUMN toolkits VARCHAR(20000)",
    };

    /** Version 16: how each audit entry is chained (null: SHA-256; h1: HMAC-SHA256 with the audit key). */
    private static final String[] SCHEMA_V16 = {
        "ALTER TABLE audit ADD COLUMN alg VARCHAR(8)",
    };

    /** Version 17: password history (recent hashes) and when the password was last changed (expiry). */
    private static final String[] SCHEMA_V17 = {
        "ALTER TABLE users ADD COLUMN password_history VARCHAR(4000)",
        "ALTER TABLE users ADD COLUMN password_changed TIMESTAMP",
    };

    /** Version 18: several nodes (Cluster): the leader lease, the nodes, and sign-ins in progress shared by them. */
    private static final String[] SCHEMA_V18 = {
        "CREATE TABLE cluster_lease (name VARCHAR(40) PRIMARY KEY, holder VARCHAR(120) NOT NULL, expires TIMESTAMP NOT NULL)",
        "CREATE TABLE cluster_nodes (node_id VARCHAR(120) PRIMARY KEY, started TIMESTAMP NOT NULL, last_seen TIMESTAMP NOT NULL, leader_since TIMESTAMP)",
        "CREATE TABLE auth_pending (token VARCHAR(200) PRIMARY KEY, kind VARCHAR(20) NOT NULL, data VARCHAR(2000), expires TIMESTAMP NOT NULL)",
    };

    /** Version 19: licence use per day, for the usage trend (Licensing.usage); model connection budgets and limits. */
    private static final String[] SCHEMA_V19 = {
        "CREATE TABLE license_usage (snap_day VARCHAR(10) NOT NULL, license_type VARCHAR(40) NOT NULL, used INT NOT NULL, total INT NOT NULL, PRIMARY KEY (snap_day, license_type))",
        // model budgets and limits (A4): tokens a month, calls a minute and calls a run per connection (0 = none)
        "ALTER TABLE model_connections ADD COLUMN monthly_tokens BIGINT",
        "ALTER TABLE model_connections ADD COLUMN calls_per_minute INT",
        "ALTER TABLE model_connections ADD COLUMN calls_per_run INT",
        "ALTER TABLE ai_calls ADD COLUMN connection VARCHAR(60)",
    };

    /** Version 20: test sets and scores (TestSets). */
    private static final String[] SCHEMA_V20 = {
        "CREATE TABLE test_sets (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL, bot_path VARCHAR(400) NOT NULL, description VARCHAR(2000), cases VARCHAR(100000) NOT NULL, "
            + "created_by VARCHAR(80), updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE TABLE test_runs (id VARCHAR(40) PRIMARY KEY, set_id VARCHAR(40) NOT NULL, bot_path VARCHAR(400) NOT NULL, version INT, started TIMESTAMP NOT NULL, started_by VARCHAR(80), "
            + "finished TIMESTAMP, total INT NOT NULL, passed INT NOT NULL, status VARCHAR(20) NOT NULL)",
        "CREATE INDEX test_runs_set ON test_runs (set_id, started)",
        "CREATE TABLE test_results (run_id VARCHAR(40) PRIMARY KEY, test_run_id VARCHAR(40) NOT NULL, case_name VARCHAR(200), status VARCHAR(20) NOT NULL, passed BOOLEAN NOT NULL, "
            + "detail VARCHAR(4000), finished TIMESTAMP)",
        "CREATE INDEX test_results_run ON test_results (test_run_id)",
    };

    /** Version 21: PII analyzer and content check per model connection (A3). */
    private static final String[] SCHEMA_V21 = {
        "ALTER TABLE model_connections ADD COLUMN pii_analyzer_url VARCHAR(500)",
        "ALTER TABLE model_connections ADD COLUMN content_check VARCHAR(20)",
    };

    /** Version 22: business KPIs recorded by runs, and dashboards (Dashboards). */
    private static final String[] SCHEMA_V22 = {
        "CREATE TABLE kpi_values (id VARCHAR(40) PRIMARY KEY, run_id VARCHAR(40), bot_path VARCHAR(400) NOT NULL, name VARCHAR(80) NOT NULL, num DECIMAL(24,6), "
            + "text_value VARCHAR(200), ts TIMESTAMP NOT NULL)",
        "CREATE INDEX kpi_values_name ON kpi_values (name, ts)",
        "CREATE TABLE dashboards (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL, description VARCHAR(1000), owner VARCHAR(80) NOT NULL, "
            + "shared_with VARCHAR(2000), widgets VARCHAR(100000) NOT NULL, updated TIMESTAMP NOT NULL)",
    };

    /** Version 23: custom toolkits uploaded as signed jars, and the publishers trusted to sign them (CustomToolkits). */
    private static final String[] SCHEMA_V23 = {
        "CREATE TABLE toolkit_publishers (publisher VARCHAR(80) PRIMARY KEY, public_key VARCHAR(200) NOT NULL, added_by VARCHAR(80), added TIMESTAMP NOT NULL)",
        "CREATE TABLE custom_toolkits (id VARCHAR(40) PRIMARY KEY, toolkit_id VARCHAR(120) NOT NULL, version VARCHAR(40) NOT NULL, name VARCHAR(200), "
            + "publisher VARCHAR(80) NOT NULL, sha256 VARCHAR(64) NOT NULL, size_bytes BIGINT, uploaded_by VARCHAR(80), uploaded TIMESTAMP NOT NULL)",
        "CREATE UNIQUE INDEX custom_toolkits_version ON custom_toolkits (toolkit_id, version)",
    };

    /**
     * Version 24: a time until which a work item is deferred (picked up again by itself after it), and what a schedule
     * does with times it missed (run once or skip) and when its previous run is still going (start anyway or skip).
     */
    private static final String[] SCHEMA_V24 = {
        "ALTER TABLE queue_items ADD COLUMN defer_until TIMESTAMP",
        "ALTER TABLE schedules ADD COLUMN missed_runs VARCHAR(10)",
        "ALTER TABLE schedules ADD COLUMN overlap VARCHAR(10)",
    };

    /**
     * Version 25: looking after runners (Runners page): a nickname and description; maintenance (drain: let runs
     * finish, stop: stop them) during which a runner takes no new work; the CPU and memory use it reports and its own
     * limits above which it takes no new work; when logs or a screen picture were asked for, and the latest of each
     * (runner_files); the owners and users (roles) of a runner pool.
     */
    private static final String[] SCHEMA_V25 = {
        "ALTER TABLE devices ADD COLUMN nickname VARCHAR(120)",
        "ALTER TABLE devices ADD COLUMN description VARCHAR(1000)",
        "ALTER TABLE devices ADD COLUMN maintenance VARCHAR(10)",
        "ALTER TABLE devices ADD COLUMN maintenance_since TIMESTAMP",
        "ALTER TABLE devices ADD COLUMN maintenance_by VARCHAR(80)",
        "ALTER TABLE devices ADD COLUMN cpu_pct INT",
        "ALTER TABLE devices ADD COLUMN mem_pct INT",
        "ALTER TABLE devices ADD COLUMN cpu_max INT",
        "ALTER TABLE devices ADD COLUMN mem_max INT",
        "ALTER TABLE devices ADD COLUMN logs_requested TIMESTAMP",
        "ALTER TABLE devices ADD COLUMN screen_requested TIMESTAMP",
        "CREATE TABLE runner_files (device_id VARCHAR(40) NOT NULL, kind VARCHAR(10) NOT NULL, taken TIMESTAMP NOT NULL, requested_by VARCHAR(80), "
            + "error VARCHAR(1000), content VARCHAR(1000000), PRIMARY KEY (device_id, kind))",
        "ALTER TABLE device_pools ADD COLUMN owners VARCHAR(2000)",
        "ALTER TABLE device_pools ADD COLUMN consumers VARCHAR(2000)",
    };

    /** Version 26: alert rules and the alerts they raised (Alerts). */
    private static final String[] SCHEMA_V26 = {
        "CREATE TABLE alert_rules (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL, kind VARCHAR(30) NOT NULL, scope VARCHAR(400), threshold DECIMAL(24,6), "
            + "window_minutes INT, notify_to VARCHAR(2000), webhook_url VARCHAR(1000), severity VARCHAR(10) NOT NULL, enabled BOOLEAN NOT NULL, created_by VARCHAR(80), "
            + "created TIMESTAMP NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80), last_checked TIMESTAMP)",
        "CREATE TABLE alerts (id VARCHAR(40) PRIMARY KEY, rule_id VARCHAR(40) NOT NULL, rule_name VARCHAR(120), kind VARCHAR(30) NOT NULL, subject VARCHAR(400) NOT NULL, "
            + "subject_label VARCHAR(400), message VARCHAR(2000) NOT NULL, severity VARCHAR(10) NOT NULL, status VARCHAR(20) NOT NULL, raised TIMESTAMP NOT NULL, "
            + "cleared TIMESTAMP, acknowledged TIMESTAMP, acknowledged_by VARCHAR(80), link VARCHAR(400), bot_path VARCHAR(400), delivery VARCHAR(4000))",
        "CREATE INDEX alerts_status ON alerts (status, raised)",
        "CREATE INDEX alerts_rule_subject ON alerts (rule_id, subject)",
    };

    /**
     * Version 27: named policies given to folders (Manage > Policies, 1 Nov 2026): code analysis rules and AI
     * guardrails. The default code analysis policy stays in code_policy.
     */
    private static final String[] SCHEMA_V27 = {
        "CREATE TABLE policies (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL, kind VARCHAR(20) NOT NULL, description VARCHAR(500), "
            + "rules VARCHAR(20000) NOT NULL, folders VARCHAR(4000) NOT NULL, created TIMESTAMP NOT NULL, created_by VARCHAR(80), updated TIMESTAMP NOT NULL, "
            + "updated_by VARCHAR(80))",
    };

    /**
     * Version 28: savings for Business (Operational Insights step 2, 1 Nov 2026): an agent's own cost of an hour and the
     * runs a month expected when it was approved (estimated against actual), and a work queue's minutes saved and cost of
     * an hour per item, so queue work is counted by its items.
     */
    private static final String[] SCHEMA_V28 = {
        "ALTER TABLE bots ADD COLUMN hourly_cost INT",
        "ALTER TABLE bots ADD COLUMN estimated_runs_month INT",
        "ALTER TABLE queues ADD COLUMN minutes_saved INT",
        "ALTER TABLE queues ADD COLUMN hourly_cost INT",
    };

    /**
     * Version 29: dashboards e-mailed on a schedule (Operational Insights step 3, 1 Nov 2026): to whom, how often (each
     * day, week or month) and when, in a time zone; the figures are worked out as the person who set it up sees them.
     */
    private static final String[] SCHEMA_V29 = {
        "CREATE TABLE dashboard_mail (id VARCHAR(40) PRIMARY KEY, dashboard_id VARCHAR(40) NOT NULL, recipients VARCHAR(2000) NOT NULL, every VARCHAR(10) NOT NULL, "
            + "at_time VARCHAR(5) NOT NULL, weekday VARCHAR(3), time_zone VARCHAR(60) NOT NULL, created_by VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL, "
            + "next_send TIMESTAMP NOT NULL, last_sent TIMESTAMP, last_error VARCHAR(1000))",
    };

    /**
     * Version 30: accounts from a directory (Settings item 4f, 1 Nov 2026): where the account comes from (ldap, or scim)
     * and its id there (the LDAP entry, or the SCIM id), so the person is found again after a rename.
     */
    private static final String[] SCHEMA_V30 = {
        "ALTER TABLE users ADD COLUMN directory VARCHAR(10)",
        "ALTER TABLE users ADD COLUMN external_id VARCHAR(400)",
    };

    /**
     * Version 31: SCIM provisioning (Settings item 4f, 1 Nov 2026): the identity providers' tokens (kept as hashes),
     * the groups they push and their members, and each SCIM account's own active flag (the account is on only when
     * active and given a role).
     */
    private static final String[] SCHEMA_V31 = {
        "CREATE TABLE scim_tokens (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL, token_hash VARCHAR(64) NOT NULL UNIQUE, created TIMESTAMP NOT NULL, "
            + "created_by VARCHAR(80) NOT NULL, last_used TIMESTAMP)",
        "CREATE TABLE scim_groups (id VARCHAR(40) PRIMARY KEY, display_name VARCHAR(256) NOT NULL, external_id VARCHAR(400), created TIMESTAMP NOT NULL, updated TIMESTAMP NOT NULL)",
        "CREATE TABLE scim_members (group_id VARCHAR(40) NOT NULL, user_id VARCHAR(40) NOT NULL, PRIMARY KEY (group_id, user_id))",
        "ALTER TABLE users ADD COLUMN directory_active BOOLEAN",
    };

    /**
     * Version 32 (gap round 2, 2 Nov 2026): shared global values get a type the server checks (text, number, boolean,
     * date, list, record or any), and values per team (user group) that runs of the team's members use, unless the
     * person set their own.
     */
    private static final String[] SCHEMA_V32 = {
        "ALTER TABLE global_values ADD COLUMN value_type VARCHAR(20)",
        "CREATE TABLE team_global_values (name VARCHAR(80) NOT NULL, team_id VARCHAR(40) NOT NULL, json_value VARCHAR(100000) NOT NULL, updated TIMESTAMP NOT NULL, "
            + "updated_by VARCHAR(80), PRIMARY KEY (name, team_id))",
    };

    /**
     * Version 33: where each Document Automation process's email inbox was read up to, and how the last check went.
     * Made on master as version 25, the number this branch had already used: a database upgraded by that release is
     * put right in migrate().
     */
    private static final String[] SCHEMA_V33 = {
        "CREATE TABLE docflow_mail (process_id VARCHAR(120) PRIMARY KEY, mail_cursor VARCHAR(200), last_check TIMESTAMP, last_error VARCHAR(1000), documents INT)",
    };

    /**
     * Version 34 (gap G30, 4 Nov 2026): a credential's expiry date (yyyy-MM-dd, text so it compares the same on every
     * database), shown in the Credential vault and checked by agents; empty means it does not expire.
     */
    private static final String[] SCHEMA_V34 = {
        "ALTER TABLE credential_meta ADD COLUMN expires VARCHAR(10)",
    };

    /**
     * Version 35 (gap G31, work queue upgrades, 4 Nov 2026): a queue may keep its items' data encrypted with the vault's
     * key; items get tags (kept as ",a,b,"), the kind of their last exception (business or system) and, when they were
     * added with a unique reference, that reference again in unique_ref, which a unique index guards per queue (items
     * added before have none, so references they share stay allowed).
     */
    private static final String[] SCHEMA_V35 = {
        "ALTER TABLE queues ADD COLUMN encrypt_data BOOLEAN",
        "ALTER TABLE queue_items ADD COLUMN tags VARCHAR(1000)",
        "ALTER TABLE queue_items ADD COLUMN error_kind VARCHAR(20)",
        "ALTER TABLE queue_items ADD COLUMN unique_ref VARCHAR(200)",
        "CREATE UNIQUE INDEX queue_items_unique_ref ON queue_items (queue_id, unique_ref) WHERE unique_ref IS NOT NULL",
    };

    /**
     * Version 36 (gap G33, environment locks): a named lock that one run holds at a time, so two runners
     * never use the same single-user system together. lock_key is the name in lower case (names are compared without
     * case on every engine); the row says which run, runner and person hold it, since when and until when (the lease).
     * Taking a lock is one INSERT, or one conditional UPDATE when the row is there, so the database decides who gets it.
     */
    private static final String[] SCHEMA_V36 = {
        "CREATE TABLE environment_locks (lock_key VARCHAR(200) PRIMARY KEY, name VARCHAR(200) NOT NULL, run_id VARCHAR(40) NOT NULL, device_id VARCHAR(40), "
            + "device_name VARCHAR(120), bot_path VARCHAR(400), held_by VARCHAR(80), acquired TIMESTAMP NOT NULL, expires TIMESTAMP NOT NULL, note VARCHAR(1000))",
        "CREATE INDEX environment_locks_run ON environment_locks (run_id)",
    };

    /**
     * Version 37 (gap G34, 5 Nov 2026): business calendars. A holiday calendar also says which days of the week are its
     * weekend, as a comma list of MON..SUN (e.g. FRI,SAT); empty or null means SAT,SUN, so calendars made before keep
     * their meaning; NONE means every day of the week is a working day. Agents count working days with it (ooa.datetime).
     */
    private static final String[] SCHEMA_V37 = {
        "ALTER TABLE holiday_calendars ADD COLUMN weekend VARCHAR(40)",
    };

    /**
     * Version 38 (gap G35, 5 Nov 2026): monthly and cron schedules. A schedule's rule (column timing_rule, as RULE is a
     * reserved word in SQL Server; the API calls it rule): for kind monthly the days
     * (days=1,15,last or weekday=first MON, with every=N months from start=YYYY-MM and missing=skip|last), for kind
     * cron the expression (five fields, or Quartz's six or seven). Read by ScheduleRules.
     */
    private static final String[] SCHEMA_V38 = {
        "ALTER TABLE schedules ADD COLUMN timing_rule VARCHAR(200)",
    };

    /**
     * Version 39 (gap G36, 5 Nov 2026): long-running agents. A run that suspends keeps here what it waits for (kind
     * time, task, queue_item, callback or job, and ref: the time, task, work item, callback or run), the step it stopped
     * at, its variable values (JSON), when it resumes or times out, and who and where it runs; status is waiting,
     * resumed, timed_out or cancelled; payload is what ended the wait (a callback's body, a task's answer); the run that
     * carried on is resumed_run_id, so the chain of runs is kept. A callback URL's token is kept only as its SHA-256 hash.
     * The clock looks for waits by (status, resume_at) and (status, timeout_at).
     */
    private static final String[] SCHEMA_V39 = {
        "CREATE TABLE run_waits (id VARCHAR(40) PRIMARY KEY, run_id VARCHAR(40) NOT NULL, bot_path VARCHAR(400) NOT NULL, version INT NOT NULL, step_id VARCHAR(200), "
            + "saved_values VARCHAR(1000000), kind VARCHAR(20) NOT NULL, ref VARCHAR(400), token_hash VARCHAR(64), resume_at TIMESTAMP, timeout_at TIMESTAMP, "
            + "status VARCHAR(20) NOT NULL, resumed_run_id VARCHAR(40), payload VARCHAR(100000), created TIMESTAMP NOT NULL, created_by VARCHAR(80), run_as VARCHAR(80), "
            + "device_id VARCHAR(40), pool_id VARCHAR(40), finished TIMESTAMP)",
        "CREATE INDEX run_waits_resume ON run_waits (status, resume_at)",
        "CREATE INDEX run_waits_timeout ON run_waits (status, timeout_at)",
        "CREATE INDEX run_waits_run ON run_waits (run_id)",
        "CREATE INDEX run_waits_resumed ON run_waits (resumed_run_id)",
        "CREATE INDEX run_waits_ref ON run_waits (kind, ref)",
        "CREATE UNIQUE INDEX run_waits_token ON run_waits (token_hash) WHERE token_hash IS NOT NULL",
    };

    /**
     * Version 40 (gap G38, 5 Nov 2026): event subscriptions, where One CommandCenter posts its events (runs, work items,
     * runners, alerts, audit entries, run log lines) as they happen. events is a comma list of event types (a type may
     * end in * for a family); format is json or splunk; secret is the signing key, or Splunk's collector token,
     * encrypted with the vault's key and never shown again; filters is a comma list of folder or agent path prefixes;
     * last_status, last_error, last_delivery and failures (deliveries that failed in a row) say how delivery goes.
     */
    private static final String[] SCHEMA_V40 = {
        "CREATE TABLE event_subscriptions (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL, url VARCHAR(1000) NOT NULL, events VARCHAR(2000) NOT NULL, "
            + "format VARCHAR(20) NOT NULL, secret VARCHAR(2000), enabled BOOLEAN NOT NULL, filters VARCHAR(2000), last_status VARCHAR(20), last_error VARCHAR(1000), "
            + "last_delivery TIMESTAMP, failures INT NOT NULL, created TIMESTAMP NOT NULL, created_by VARCHAR(80))",
    };

    /**
     * Version 41 (gap G65, 6 Nov 2026): automation ideas. Anyone signed in suggests a process (title, description,
     * department, who runs it, cases a month, minutes each) and votes (voters: a comma list of user names); the
     * automation team assesses it (status, how rule-based, structured and stable it is, 1-5 each, complexity low, medium
     * or high, the cost of an hour, notes) and links the agent built (bot_path). The score is worked out when read.
     */
    private static final String[] SCHEMA_V41 = {
        "CREATE TABLE ideas (id VARCHAR(40) PRIMARY KEY, title VARCHAR(200) NOT NULL, description VARCHAR(4000), department VARCHAR(120), process_owner VARCHAR(120), "
            + "status VARCHAR(20) NOT NULL, volume_month INT, minutes_each INT, hourly_cost INT, complexity VARCHAR(10), rules_score INT, structured_score INT, "
            + "stable_score INT, bot_path VARCHAR(400), notes VARCHAR(4000), voters VARCHAR(20000), submitted_by VARCHAR(80) NOT NULL, submitted TIMESTAMP NOT NULL, "
            + "updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE INDEX ideas_status ON ideas (status)",
    };

    /**
     * Version 42 (gap G66, 6 Nov 2026): the business data store. entities: tables whose fields (JSON: name, type text,
     * number, boolean, date or choice, required, unique, choices) an administrator defines, optionally only for agents in
     * a folder; entity_records: their records, the values as JSON; buckets: named file areas runs read and write (files
     * under the data folder, buckets/&lt;id&gt;/), with the largest file allowed in MB.
     */
    private static final String[] SCHEMA_V42 = {
        "CREATE TABLE entities (id VARCHAR(40) PRIMARY KEY, name VARCHAR(80) NOT NULL UNIQUE, folder VARCHAR(400) NOT NULL, description VARCHAR(500), "
            + "fields VARCHAR(20000) NOT NULL, created TIMESTAMP NOT NULL, created_by VARCHAR(80), updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE TABLE entity_records (id VARCHAR(40) PRIMARY KEY, entity_id VARCHAR(40) NOT NULL, data VARCHAR(100000) NOT NULL, created TIMESTAMP NOT NULL, "
            + "created_by VARCHAR(200), updated TIMESTAMP NOT NULL, updated_by VARCHAR(200))",
        "CREATE INDEX entity_records_entity ON entity_records (entity_id, created)",
        "CREATE TABLE buckets (id VARCHAR(40) PRIMARY KEY, name VARCHAR(80) NOT NULL UNIQUE, folder VARCHAR(400) NOT NULL, description VARCHAR(500), "
            + "max_mb INT NOT NULL, created TIMESTAMP NOT NULL, created_by VARCHAR(80))",
    };

    /**
     * Version 43 (gap G67, 6 Nov 2026): low-code apps. apps: the pages and components (JSON), who may use it (a comma
     * list of roles; empty: everyone signed in) and who published it last, whose rights its buttons use; app_runs: the
     * runs a button started and for whom, so only that person follows the run from the app.
     */
    private static final String[] SCHEMA_V43 = {
        "CREATE TABLE apps (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL UNIQUE, description VARCHAR(500), definition VARCHAR(200000) NOT NULL, "
            + "audience VARCHAR(400), published_by VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL, created_by VARCHAR(80), updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE TABLE app_runs (run_id VARCHAR(40) PRIMARY KEY, app_id VARCHAR(40) NOT NULL, username VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL)",
    };

    /**
     * Version 44 (gap G68, 6 Nov 2026): embed links for apps. Each names the sites that may show the app in a frame
     * (origins, separated by spaces) and keeps its key only as a SHA-256 hash; last_used says when a page last used it.
     */
    private static final String[] SCHEMA_V44 = {
        "CREATE TABLE app_embeds (id VARCHAR(40) PRIMARY KEY, app_id VARCHAR(40) NOT NULL, name VARCHAR(80) NOT NULL, key_hash VARCHAR(64) NOT NULL, "
            + "origins VARCHAR(2000) NOT NULL, created TIMESTAMP NOT NULL, created_by VARCHAR(80), last_used TIMESTAMP)",
        "CREATE INDEX app_embeds_app ON app_embeds (app_id)",
    };

    /**
     * Version 45: One Chat's conversations (messages, inputs filled in so far, a confirmation waiting for yes), kept so a
     * chat survives a restart and continues on any node of a cluster; chats idle for a working day are dropped. And the
     * runs each chat started, so the chat says when they finish (notified once). (Numbered 25 on the One Chat branch,
     * which master uses for runners.)
     */
    private static final String[] SCHEMA_V45 = {
        "CREATE TABLE chat_sessions (id VARCHAR(40) PRIMARY KEY, username VARCHAR(80) NOT NULL, data VARCHAR(100000) NOT NULL, updated TIMESTAMP NOT NULL)",
        "CREATE INDEX chat_sessions_updated ON chat_sessions (updated)",
        "CREATE TABLE chat_runs (run_id VARCHAR(40) PRIMARY KEY, session_id VARCHAR(40) NOT NULL, username VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL, notified BOOLEAN NOT NULL)",
        "CREATE INDEX chat_runs_notified ON chat_runs (notified)",
    };

    /**
     * Version 46 (modularisation phase 1, 7 Nov 2026): module_schema, where each feature module's own schema is
     * (module id, its version). The kernel's versions 1-46 stay one list; a module adds its tables as its own numbered
     * steps (CommandCenterModule.schema), so two modules never compete for a version number.
     */
    private static final String[] SCHEMA_V46 = {
        "CREATE TABLE module_schema (module VARCHAR(80) PRIMARY KEY, version INT NOT NULL, updated TIMESTAMP NOT NULL)",
    };

    /**
     * Version 47 (DA-1, 15 Nov 2026): ms_signins, "Sign in with Microsoft" for reading a Microsoft 365 mailbox
     * (Document Automation's email inboxes and the Outlook trigger; MicrosoftSignIn): who signed in, the Microsoft
     * account and directory, and one secret encrypted with the vault key (the device code while pending, then the
     * lasting sign-in).
     */
    private static final String[] SCHEMA_V47 = {
        "CREATE TABLE ms_signins (id VARCHAR(40) PRIMARY KEY, status VARCHAR(20) NOT NULL, started_by VARCHAR(80) NOT NULL, client_id VARCHAR(80) NOT NULL, "
            + "account VARCHAR(320), tenant VARCHAR(80), secret VARCHAR(20000), poll_every INT, next_poll TIMESTAMP, "
            + "expires TIMESTAMP, last_used TIMESTAMP, last_error VARCHAR(1000), created TIMESTAMP NOT NULL, updated TIMESTAMP NOT NULL)",
    };

    /**
     * Version 48 (Mail accounts, 15 Nov 2026): mail_accounts, a mailbox set up once and chosen by name (vendor, address,
     * settings as JSON, the vault reference or Microsoft sign-in it uses, its owner and who may use it, how rules apply,
     * how often it is read, its health and where reading has got to per folder); mail_rules, which emails of an account
     * go to which process, trigger or agent, in order; mail_seen, the emails already handled (per account, and per
     * target so a forwarded copy is handled once); mail_unmatched, emails no rule took. ms_signins gains audience
     * (organizations, or consumers for personal Microsoft accounts) and scopes (what the sign-in asked for).
     */
    private static final String[] SCHEMA_V48 = {
        "CREATE TABLE mail_accounts (id VARCHAR(40) PRIMARY KEY, name VARCHAR(120) NOT NULL UNIQUE, provider VARCHAR(40) NOT NULL, address VARCHAR(320) NOT NULL, "
            + "settings VARCHAR(4000) NOT NULL, secret_ref VARCHAR(300), ms_signin VARCHAR(40), owner VARCHAR(80) NOT NULL, allowed VARCHAR(2000), "
            + "rule_mode VARCHAR(10) NOT NULL, interval_seconds INT NOT NULL, status VARCHAR(20) NOT NULL, last_check TIMESTAMP, last_error VARCHAR(1000), "
            + "last_mail TIMESTAMP, cursors VARCHAR(20000), created TIMESTAMP NOT NULL, created_by VARCHAR(80), updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE TABLE mail_rules (id VARCHAR(40) PRIMARY KEY, account_id VARCHAR(40) NOT NULL, position INT NOT NULL, name VARCHAR(200) NOT NULL, enabled BOOLEAN NOT NULL, "
            + "folder VARCHAR(200), conditions VARCHAR(20000) NOT NULL, target_kind VARCHAR(20) NOT NULL, target VARCHAR(400) NOT NULL, read_what VARCHAR(20) NOT NULL, "
            + "after_read VARCHAR(300), owner VARCHAR(80) NOT NULL, matched INT NOT NULL, last_matched TIMESTAMP, created TIMESTAMP NOT NULL, "
            + "updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "CREATE INDEX mail_rules_account ON mail_rules (account_id, position)",
        "CREATE TABLE mail_seen (scope VARCHAR(120) NOT NULL, message_key VARCHAR(300) NOT NULL, seen TIMESTAMP NOT NULL, PRIMARY KEY (scope, message_key))",
        "CREATE INDEX mail_seen_time ON mail_seen (seen)",
        "CREATE TABLE mail_unmatched (id VARCHAR(40) PRIMARY KEY, account_id VARCHAR(40) NOT NULL, received TIMESTAMP NOT NULL, sender VARCHAR(400), subject VARCHAR(500), "
            + "message VARCHAR(20000) NOT NULL, status VARCHAR(20) NOT NULL)",
        "CREATE INDEX mail_unmatched_account ON mail_unmatched (account_id, received)",
        "ALTER TABLE ms_signins ADD COLUMN audience VARCHAR(20)",
        "ALTER TABLE ms_signins ADD COLUMN scopes VARCHAR(600)",
    };

    // item 1, 21 Nov 2026: the run window a person chose for one run in Run now (hidden, small, medium, large); null: Settings decide
    private static final String[] SCHEMA_V49 = {
        "ALTER TABLE runs ADD COLUMN run_window VARCHAR(20)",
    };

    /**
     * Version 50 (review round, 26 Nov 2026): Agent tests left the platform, so its tables go (test sets, their runs and
     * each case's result), and a runner that held a Testing Runner seat holds a Non-production Runner seat instead (a
     * licence file's Testing Runner seats count as Non-production ones, License.parse).
     */
    private static final String[] SCHEMA_V50 = {
        "DROP TABLE test_results",
        "DROP TABLE test_runs",
        "DROP TABLE test_sets",
        "DELETE FROM license_assignments WHERE license_type = 'testing_runner' AND EXISTS (SELECT 1 FROM license_assignments n "
            + "WHERE n.principal_type = license_assignments.principal_type AND n.principal = license_assignments.principal AND n.license_type = 'nonproduction_runner')",
        "UPDATE license_assignments SET license_type = 'nonproduction_runner' WHERE license_type = 'testing_runner'",
    };

    /**
     * Version 51 (review round, 26 Nov 2026, workflows): a workflow run may belong to another one (parent_id), as a
     * branch of its Parallel step (branch: which one) or as its Sub-workflow; wake_at is when a Wait step goes on; a
     * human task records when it escalated (late: reminded or handed to someone else), once.
     */
    private static final String[] SCHEMA_V51 = {
        "ALTER TABLE workflow_runs ADD COLUMN parent_id VARCHAR(40)",
        "ALTER TABLE workflow_runs ADD COLUMN branch VARCHAR(400)",
        "ALTER TABLE workflow_runs ADD COLUMN wake_at TIMESTAMP",
        "CREATE INDEX workflow_runs_parent ON workflow_runs (parent_id)",
        "ALTER TABLE human_tasks ADD COLUMN escalated TIMESTAMP",
    };

    /**
     * Version 52 (29 Nov 2026, work queues): a retry policy per queue (wait before trying a failed item again, doubled each
     * time up to a longest wait) and a dead-letter queue that items failing for good are moved to; moved_from says which
     * queue an item came from.
     */
    private static final String[] SCHEMA_V52 = {
        "ALTER TABLE queues ADD COLUMN retry_delay_seconds INT",
        "ALTER TABLE queues ADD COLUMN retry_doubling BOOLEAN",
        "ALTER TABLE queues ADD COLUMN retry_max_delay_seconds INT",
        "ALTER TABLE queues ADD COLUMN dead_letter_queue VARCHAR(40)",
        "ALTER TABLE queue_items ADD COLUMN moved_from VARCHAR(40)",
    };

    /**
     * Version 53 (29 Nov 2026, schedules): one run of a schedule skipped or moved to another time, without changing its
     * timing (original_at: the run as the timing has it; new_at: where a moved run goes), with who and why; and each
     * runner's CPU and memory over time (runner_samples), for the Runners tab of Operations.
     */
    private static final String[] SCHEMA_V53 = {
        "CREATE TABLE schedule_run_changes (id VARCHAR(40) PRIMARY KEY, schedule_id VARCHAR(40) NOT NULL, original_at TIMESTAMP NOT NULL, change_kind VARCHAR(10) NOT NULL, "
            + "new_at TIMESTAMP, reason VARCHAR(500), created_by VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL)",
        "CREATE INDEX schedule_run_changes_schedule ON schedule_run_changes (schedule_id)",
        // runner usage (step 8): a runner's CPU and memory, at most every 5 minutes, kept runner_usage_retention_days
        "CREATE TABLE runner_samples (device_id VARCHAR(40) NOT NULL, ts TIMESTAMP NOT NULL, cpu_pct INT, mem_pct INT, PRIMARY KEY (device_id, ts))",
    };

    /**
     * Version 54 (1 Dec 2026, the AI gateway, ADR-002): model aliases (a name callers ask for, mapped to a model
     * connection and its fallbacks); each connection's region, prices per 1,000 tokens and the provider's retirement
     * date (the model catalogue); and on each AI call the calling service, the document and process, pages and cost.
     */
    private static final String[] SCHEMA_V54 = {
        "CREATE TABLE ai_model_aliases (alias VARCHAR(60) PRIMARY KEY, connection VARCHAR(60) NOT NULL, fallbacks VARCHAR(1000), description VARCHAR(500), "
            + "updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
        "ALTER TABLE model_connections ADD COLUMN region VARCHAR(60)",
        "ALTER TABLE model_connections ADD COLUMN price_in_per_1k DECIMAL(24,6)",
        "ALTER TABLE model_connections ADD COLUMN price_out_per_1k DECIMAL(24,6)",
        "ALTER TABLE model_connections ADD COLUMN currency VARCHAR(3)",
        "ALTER TABLE model_connections ADD COLUMN retires_on VARCHAR(10)",
        "ALTER TABLE ai_calls ADD COLUMN caller VARCHAR(60)",
        "ALTER TABLE ai_calls ADD COLUMN document_id VARCHAR(80)",
        "ALTER TABLE ai_calls ADD COLUMN process_id VARCHAR(80)",
        "ALTER TABLE ai_calls ADD COLUMN pages INT",
        "ALTER TABLE ai_calls ADD COLUMN cost DECIMAL(24,6)",
    };

    /**
     * Version 55 (1 Dec 2026, console screens for the AI gateway): the model name (alias) a service asked for on each AI
     * call, so Model names can show calls, tokens and cost per name and which connection answered.
     */
    private static final String[] SCHEMA_V55 = {
        "ALTER TABLE ai_calls ADD COLUMN alias VARCHAR(60)",
    };

    /**
     * Version 56 (Phase 3.7, 5 Dec 2026): how many steps of a run found their element by a fallback locator
     * (self-healing), counted from the runner's step.healed events; null for runs from before, or from older runners.
     * Phase 3.9: one row each time a trigger fires (outcome started with its run, or failed with the error), kept
     * trigger_history_retention_days (default 90); event data is not kept, as it can hold personal data.
     */
    private static final String[] SCHEMA_V56 = {
        "ALTER TABLE runs ADD COLUMN healed_steps INT",
        "CREATE TABLE trigger_firings (id VARCHAR(40) PRIMARY KEY, trigger_id VARCHAR(40) NOT NULL, fired TIMESTAMP NOT NULL, outcome VARCHAR(20) NOT NULL, "
            + "run_id VARCHAR(40), source VARCHAR(60), detail VARCHAR(2000))",
        "CREATE INDEX trigger_firings_trigger ON trigger_firings (trigger_id, fired)",
        // Phase 3.6: Completed runs are counted by when they ended (as the Home figures are), so the period needs this
        "CREATE INDEX runs_finished ON runs (finished)",
    };

    /**
     * Version 57 (Phase 4, 6 Dec 2026): an API key's scope (null or "all": everything its owner may do; "repo": the
     * repository routes only, for pipelines); each model connection's one fallback connection and the region where the
     * provider keeps the data (data_region, separate from region, which signs AWS calls); on each AI call the step and
     * the sub-run (a child agent or an AI agent's tool run) it came from, so a run's trace can place it; and people's
     * thumbs up or down on AI answers (ai_feedback), with a masked snapshot of question and answer, kept
     * ai_feedback_retention_days.
     */
    private static final String[] SCHEMA_V57 = {
        "ALTER TABLE api_keys ADD COLUMN scope VARCHAR(20)",
        "ALTER TABLE model_connections ADD COLUMN fallback VARCHAR(60)",
        "ALTER TABLE model_connections ADD COLUMN data_region VARCHAR(60)",
        "ALTER TABLE ai_calls ADD COLUMN step_id VARCHAR(200)",
        "ALTER TABLE ai_calls ADD COLUMN sub_run_id VARCHAR(200)",
        "CREATE INDEX ai_calls_run ON ai_calls (run_id, ts)",
        "CREATE TABLE ai_feedback (id VARCHAR(40) PRIMARY KEY, ts TIMESTAMP NOT NULL, username VARCHAR(80) NOT NULL, kind VARCHAR(30) NOT NULL, "
            + "rating INT NOT NULL, comment_text VARCHAR(1000), ref VARCHAR(200), run_id VARCHAR(40), bot_path VARCHAR(400), step_id VARCHAR(200), "
            + "connection VARCHAR(60), question VARCHAR(2000), answer VARCHAR(2000))",
        "CREATE INDEX ai_feedback_ts ON ai_feedback (ts)",
        "CREATE INDEX ai_feedback_path ON ai_feedback (bot_path, ts)",
    };

    /**
     * Version 58 (run review, 21 Dec 2026): who may run agents as another person (run_as_grants; the owners of today's
     * schedules and triggers that run as someone keep that right); trigger events whose run could not start, kept to
     * try again and then set aside (trigger_pending), and a claim so one trigger is checked once at a time
     * (polling_until); a queue whose agent could not start holds its dispatch for a while and says why.
     */
    private static final String[] SCHEMA_V58 = {
        // run review R7: the run list's Started by filter and the per-schedule lookups read these
        "CREATE INDEX runs_requested_by ON runs (requested_by, created)",
        "CREATE INDEX runs_source ON runs (source, status)",
        // run review R7b: a running run's step progress kept on the run as its events arrive (it was worked out from every event per list read)
        "ALTER TABLE runs ADD COLUMN progress_total INT",
        "ALTER TABLE runs ADD COLUMN progress_done INT",
        "ALTER TABLE runs ADD COLUMN progress_step VARCHAR(200)",
        "ALTER TABLE runs ADD COLUMN progress_action VARCHAR(200)",
        "ALTER TABLE runs ADD COLUMN progress_seq BIGINT",
        // run review S12: overlap takes wait_one and stop_previous (13 characters; it was VARCHAR(10))
        "ALTER TABLE schedules ALTER COLUMN overlap SET DATA TYPE VARCHAR(20)",
        "CREATE TABLE run_as_grants (run_as VARCHAR(80) NOT NULL, principal VARCHAR(200) NOT NULL, granted_by VARCHAR(80), granted TIMESTAMP, PRIMARY KEY (run_as, principal))",
        "INSERT INTO run_as_grants (run_as, principal, granted_by, granted) SELECT DISTINCT run_as, CONCAT('user:', created_by), 'upgrade', CURRENT_TIMESTAMP FROM schedules "
            + "WHERE run_as IS NOT NULL AND created_by IS NOT NULL AND run_as <> created_by",
        "INSERT INTO run_as_grants (run_as, principal, granted_by, granted) SELECT DISTINCT t.run_as, CONCAT('user:', t.created_by), 'upgrade', CURRENT_TIMESTAMP FROM triggers t "
            + "WHERE t.run_as IS NOT NULL AND t.created_by IS NOT NULL AND t.run_as <> t.created_by "
            + "AND NOT EXISTS (SELECT 1 FROM run_as_grants g WHERE g.run_as = t.run_as AND g.principal = CONCAT('user:', t.created_by))",
        "CREATE TABLE trigger_pending (id VARCHAR(40) PRIMARY KEY, trigger_id VARCHAR(40) NOT NULL, created TIMESTAMP NOT NULL, event VARCHAR(100000), "
            + "attempts INT NOT NULL, next_try TIMESTAMP, last_error VARCHAR(2000), status VARCHAR(10) NOT NULL, source VARCHAR(60))",
        "CREATE INDEX trigger_pending_due ON trigger_pending (status, next_try)",
        "CREATE INDEX trigger_pending_trigger ON trigger_pending (trigger_id, created)",
        "ALTER TABLE triggers ADD COLUMN polling_until TIMESTAMP",
        "ALTER TABLE queues ADD COLUMN dispatch_error VARCHAR(2000)",
        "ALTER TABLE queues ADD COLUMN dispatch_held_until TIMESTAMP",
        // run review R3: the pool a run was started on, so Run again uses the pool rather than the runner it got
        "ALTER TABLE runs ADD COLUMN pool_id VARCHAR(40)",
        // run review S4: a schedule's latest time without a run, and why (holiday, missed, overlap, could not start)
        "ALTER TABLE schedules ADD COLUMN last_skipped TIMESTAMP",
        "ALTER TABLE schedules ADD COLUMN last_skip_reason VARCHAR(300)",
        // run review Q2: a queue may pause its service-level clock while an item is deferred
        "ALTER TABLE queues ADD COLUMN sla_pause_deferred BOOLEAN",
        // run review Q16/Q17: the comment given when a task was completed, or why it was cancelled
        "ALTER TABLE human_tasks ADD COLUMN task_comment VARCHAR(2000)",
        // run review S8/S9/S11: a schedule's first and last day, daily window, retry of a failed start, owner told, priority
        "ALTER TABLE schedules ADD COLUMN starts_on VARCHAR(10)",
        "ALTER TABLE schedules ADD COLUMN ends_on VARCHAR(10)",
        "ALTER TABLE schedules ADD COLUMN window_from VARCHAR(5)",
        "ALTER TABLE schedules ADD COLUMN window_to VARCHAR(5)",
        "ALTER TABLE schedules ADD COLUMN start_retry_minutes INT",
        "ALTER TABLE schedules ADD COLUMN start_retries INT",
        "ALTER TABLE schedules ADD COLUMN notify_failed BOOLEAN",
        "ALTER TABLE schedules ADD COLUMN priority INT",
        // run review R19: what a pool does when no runner is free (wait: the run waits on the pool; fail) and how it shares work
        "ALTER TABLE device_pools ADD COLUMN when_none VARCHAR(10)",
        "ALTER TABLE device_pools ADD COLUMN distribution VARCHAR(20)",
        // a run sent to a pool with no free runner waits with no runner yet (SQL Server alters no column an index uses)
        "DROP INDEX runs_status ON runs",
        "ALTER TABLE runs ALTER COLUMN device_id DROP NOT NULL",
        "CREATE INDEX runs_status ON runs (status, device_id)",
        "CREATE INDEX runs_pool_wait ON runs (pool_id, status)",
        // run review S10: what a calendar day does to a schedule's run: skip (also on weekend days), or move to the next/previous working day
        "ALTER TABLE schedules ADD COLUMN calendar_action VARCHAR(20)",
        // run review S19: a trigger may send its runs to a pool (with its runner as the first choice), or to the run-as person's default runner
        "ALTER TABLE triggers ADD COLUMN pool_id VARCHAR(40)",
        "ALTER TABLE triggers ALTER COLUMN device_id DROP NOT NULL",
        // run review S21: at most this many runs at once, duplicates ignored, events gathered into one run, hours it starts runs in
        "ALTER TABLE triggers ADD COLUMN max_running INT",
        "ALTER TABLE triggers ADD COLUMN dedupe_minutes INT",
        "ALTER TABLE triggers ADD COLUMN dedupe_field VARCHAR(120)",
        "ALTER TABLE triggers ADD COLUMN batch_seconds INT",
        "ALTER TABLE triggers ADD COLUMN active_from VARCHAR(5)",
        "ALTER TABLE triggers ADD COLUMN active_to VARCHAR(5)",
        "ALTER TABLE triggers ADD COLUMN time_zone VARCHAR(60)",
        "ALTER TABLE trigger_firings ADD COLUMN dedupe_key VARCHAR(64)",
        "CREATE INDEX trigger_firings_dedupe ON trigger_firings (trigger_id, dedupe_key)",
        // run review S22: the replaced webhook secret still works until this time
        "ALTER TABLE triggers ADD COLUMN old_secret_hash VARCHAR(64)",
        "ALTER TABLE triggers ADD COLUMN old_secret_until TIMESTAMP",
        // run review Q9: who last changed an item, and what happened to each item (besides its runs)
        "ALTER TABLE queue_items ADD COLUMN updated_by VARCHAR(80)",
        "CREATE TABLE queue_item_events (id VARCHAR(40) PRIMARY KEY, item_id VARCHAR(40) NOT NULL, queue_id VARCHAR(40) NOT NULL, at TIMESTAMP NOT NULL, actor VARCHAR(120), "
            + "action VARCHAR(40) NOT NULL, detail VARCHAR(2000))",
        "CREATE INDEX queue_item_events_item ON queue_item_events (item_id, at)",
        // run review Q10: per queue, at most this many runners, its share when queues wait for the same runners, hours it starts items in;
        // per item, a deadline that raises it to the front when near
        "ALTER TABLE queues ADD COLUMN max_runners INT",
        "ALTER TABLE queues ADD COLUMN share_weight INT",
        "ALTER TABLE queues ADD COLUMN window_from VARCHAR(5)",
        "ALTER TABLE queues ADD COLUMN window_to VARCHAR(5)",
        "ALTER TABLE queues ADD COLUMN time_zone VARCHAR(60)",
        "ALTER TABLE queues ADD COLUMN deadline_minutes INT",
        "ALTER TABLE queue_items ADD COLUMN deadline TIMESTAMP",
        // run review Q18/Q20: a task's priority (from its workflow step), and whose task it was when a delegate sees it
        "ALTER TABLE human_tasks ADD COLUMN priority INT",
        // run review Q22/Q24: a step may forbid acting on someone else's task, and may turn off taking a shared task when it is opened
        // run review Q12: items are found by their reference without reading the whole queue
        "CREATE INDEX queue_items_ref ON queue_items (queue_id, reference)",
        // run review Q13: each queue's list of exception and defer reasons; the reason an item failed or was deferred for
        "ALTER TABLE queues ADD COLUMN exception_reasons VARCHAR(2000)",
        "ALTER TABLE queues ADD COLUMN defer_reasons VARCHAR(2000)",
        "ALTER TABLE queue_items ADD COLUMN reason VARCHAR(200)",
        // run review S12: how late a due time may be before it counts as missed (minutes; empty: 15)
        "ALTER TABLE schedules ADD COLUMN missed_grace_minutes INT",
        "ALTER TABLE human_tasks ADD COLUMN others_may_act INT",
        "ALTER TABLE human_tasks ADD COLUMN take_on_open INT",
        // run review R31: custom roles that could see runners keep seeing environment locks, now its own permission
        "UPDATE roles SET permissions = CONCAT(permissions, ',locks.view') WHERE CONCAT(',', permissions, ',') LIKE '%,devices.view,%' AND CONCAT(',', permissions, ',') NOT LIKE '%,locks.view,%'",
        "CREATE TABLE task_delegations (id VARCHAR(40) PRIMARY KEY, from_user VARCHAR(80) NOT NULL, to_target VARCHAR(300) NOT NULL, starts VARCHAR(10) NOT NULL, "
            + "ends VARCHAR(10) NOT NULL, reason VARCHAR(500), created TIMESTAMP NOT NULL)",
        "CREATE INDEX task_delegations_from ON task_delegations (from_user)",
        // run review R26: runs waiting for a lock (the runner asks again while it waits)
        "CREATE TABLE lock_waiters (lock_key VARCHAR(200) NOT NULL, run_id VARCHAR(40) NOT NULL, bot_path VARCHAR(400), device_name VARCHAR(120), since TIMESTAMP NOT NULL, "
            + "last_seen TIMESTAMP NOT NULL, PRIMARY KEY (lock_key, run_id))",
        // run review R28/R29: the lock catalogue: optional definitions (how many runs at once, default lease, wait limit) and the last holder
        "CREATE TABLE lock_definitions (lock_key VARCHAR(200) PRIMARY KEY, name VARCHAR(200) NOT NULL, description VARCHAR(500), capacity INT, default_lease INT, wait_limit INT, "
            + "defined BOOLEAN, last_run VARCHAR(40), last_bot VARCHAR(400), last_released TIMESTAMP, last_comment VARCHAR(1000), created_by VARCHAR(80), created TIMESTAMP)",
        // run review M3/M4/M10: a run started from an app keeps the button, how it ended and when (its submissions list
        // and the end notice), and the run says whom it was started for (runs.requested_by stays the app's owner)
        "ALTER TABLE app_runs ADD COLUMN button VARCHAR(200)",
        "ALTER TABLE app_runs ADD COLUMN status VARCHAR(20)",
        "ALTER TABLE app_runs ADD COLUMN ended TIMESTAMP",
        "CREATE INDEX app_runs_person ON app_runs (username, app_id, created)",
        "CREATE INDEX app_runs_created ON app_runs (created)",
        "ALTER TABLE runs ADD COLUMN on_behalf_of VARCHAR(80)",
        // run review part 2 W6/W8: why the workflow clock could not move a run on, and the data a run was started with
        "ALTER TABLE workflow_runs ADD COLUMN clock_error VARCHAR(2000)",
        "ALTER TABLE workflow_runs ADD COLUMN clock_error_at TIMESTAMP",
        "ALTER TABLE workflow_runs ADD COLUMN start_data VARCHAR(100000)",
        // W3/W4: the Workflow runs list pages by status and time; a page's open tasks are read by run
        "CREATE INDEX workflow_runs_list ON workflow_runs (status, created)",
        "CREATE INDEX human_tasks_workflow_run ON human_tasks (workflow_run_id, status)",
        // run review C6: One Chat's own permission (chat.use); custom roles that could run or see runs keep chatting
        "UPDATE roles SET permissions = CONCAT(permissions, ',chat.use') WHERE (CONCAT(',', permissions, ',') LIKE '%,runs.start,%' OR CONCAT(',', permissions, ',') LIKE '%,runs.view,%') "
            + "AND CONCAT(',', permissions, ',') NOT LIKE '%,chat.use,%'",
        // manage review AU2: one row every audit writer locks first, so two server nodes never take the same sequence number
        // (the row is made by the first entry written, so a new database stays empty for a backup restore)
        "CREATE TABLE audit_lock (id INT PRIMARY KEY, last_seq BIGINT NOT NULL)",
        // manage review AU4: the Who filter asks the server for the people in the trail; exporting is its own permission
        "CREATE INDEX audit_actor ON audit (actor)",
        "UPDATE roles SET permissions = CONCAT(permissions, ',audit.export') WHERE CONCAT(',', permissions, ',') LIKE '%,audit.view,%' "
            + "AND CONCAT(',', permissions, ',') NOT LIKE '%,audit.export,%'",
        // manage review CN2: seeing model connections and model names is its own permission; custom roles that could manage them see them
        "UPDATE roles SET permissions = CONCAT(permissions, ',connections.view') WHERE CONCAT(',', permissions, ',') LIKE '%,connections.manage,%' "
            + "AND CONCAT(',', permissions, ',') NOT LIKE '%,connections.view,%'",
        // manage review SD5: earlier values of shared values, app connections and data store records (the last 50 per item)
        "CREATE TABLE item_versions (id VARCHAR(40) PRIMARY KEY, kind VARCHAR(40) NOT NULL, item_key VARCHAR(300) NOT NULL, action VARCHAR(20) NOT NULL, "
            + "json_value VARCHAR(200000) NOT NULL, changed TIMESTAMP NOT NULL, changed_by VARCHAR(80))",
        "CREATE INDEX item_versions_item ON item_versions (kind, item_key, changed)",
        // manage review SD9: a shared value's description
        "ALTER TABLE global_values ADD COLUMN description VARCHAR(500)",
        // manage review CN10: an app connection's last test and when a run last used it
        "ALTER TABLE connections ADD COLUMN last_used TIMESTAMP",
        "ALTER TABLE connections ADD COLUMN last_test TIMESTAMP",
        "ALTER TABLE connections ADD COLUMN last_test_ok BOOLEAN",
        "ALTER TABLE connections ADD COLUMN last_test_message VARCHAR(500)",
        // manage review CN7: a model name kept as unavailable (its callers get an error) instead of going to the default connection
        "ALTER TABLE ai_model_aliases ADD COLUMN unavailable BOOLEAN",
        // manage review P11/P5: custom roles that could manage users keep each part of it, and running agents as anyone
        "UPDATE roles SET permissions = CONCAT(permissions, ',users.create,users.edit,users.delete,users.reset,roles.manage,runs.run_as_anyone') "
            + "WHERE CONCAT(',', permissions, ',') LIKE '%,users.manage,%' AND CONCAT(',', permissions, ',') NOT LIKE '%,users.create,%'",
        // manage review PL8: event deliveries kept in the database (sent once by the node that claims them, tried again,
        // redelivered on request), each attempt's answer, and a subscription paused after failing too often
        "CREATE TABLE event_outbox (id VARCHAR(40) PRIMARY KEY, event_id VARCHAR(40) NOT NULL, sub_id VARCHAR(40) NOT NULL, event_type VARCHAR(60) NOT NULL, "
            + "event_time VARCHAR(40) NOT NULL, data VARCHAR(100000), status VARCHAR(12) NOT NULL, attempts INT NOT NULL, round_tries INT NOT NULL, next_try TIMESTAMP, "
            + "claimed_by VARCHAR(80), claimed_until TIMESTAMP, last_status VARCHAR(20), last_error VARCHAR(1000), created TIMESTAMP NOT NULL, delivered_at TIMESTAMP)",
        "CREATE INDEX event_outbox_due ON event_outbox (status, next_try)",
        "CREATE INDEX event_outbox_sub ON event_outbox (sub_id, status, created)",
        "CREATE TABLE event_delivery_attempts (id VARCHAR(40) PRIMARY KEY, delivery_id VARCHAR(40) NOT NULL, at TIMESTAMP NOT NULL, status VARCHAR(20), "
            + "error VARCHAR(1000), duration_ms INT, node VARCHAR(80))",
        "CREATE INDEX event_delivery_attempts_delivery ON event_delivery_attempts (delivery_id, at)",
        "ALTER TABLE event_subscriptions ADD COLUMN paused_at TIMESTAMP",
        "ALTER TABLE event_subscriptions ADD COLUMN paused_reason VARCHAR(500)",
        // manage review PL9: where each template was installed, with the exact paths of its agents (was installed.json on one node)
        "CREATE TABLE template_installs (id VARCHAR(40) PRIMARY KEY, template_key VARCHAR(200) NOT NULL, folder VARCHAR(1000) NOT NULL, version VARCHAR(40), "
            + "paths VARCHAR(100000), installed TIMESTAMP, installed_by VARCHAR(80))",
        "CREATE INDEX template_installs_key ON template_installs (template_key)",
        // manage review K2/K5/K6: each toolkit version keeps the key it was checked with and its signature format (1: re-sign
        // recommended), and the default version stays until an administrator promotes another
        "ALTER TABLE custom_toolkits ADD COLUMN public_key VARCHAR(200)",
        "ALTER TABLE custom_toolkits ADD COLUMN sig_format INT",
        "ALTER TABLE custom_toolkits ADD COLUMN is_default BOOLEAN",
        "UPDATE custom_toolkits SET public_key = (SELECT p.public_key FROM toolkit_publishers p WHERE p.publisher = custom_toolkits.publisher), sig_format = 1",
        // manage review K8: which toolkits (and required ranges) each agent version uses, kept per version so lists need not read every agent
        "CREATE TABLE toolkit_usage (path VARCHAR(400) NOT NULL, version INT NOT NULL, sha256 VARCHAR(64) NOT NULL, toolkit_id VARCHAR(120) NOT NULL, "
            + "range_text VARCHAR(100), PRIMARY KEY (path, version, toolkit_id))",
        "CREATE INDEX toolkit_usage_toolkit ON toolkit_usage (toolkit_id)",
        // manage review PL5: one row seat changes lock first, so two requests cannot pass a seat limit together (an empty
        // table at upgrade, so a new database stays empty for a restore)
        "CREATE TABLE license_lock (id INT PRIMARY KEY, changed TIMESTAMP)",   // its one row is made on the first seat change
        // manage review PL4: seats still held under the names of people deleted earlier are free (a new person of that name starts with none)
        "DELETE FROM license_assignments WHERE principal_type = 'user' AND principal NOT IN (SELECT username FROM users)",
        // manage review V8: a credential can be turned off; which expiry reminder was sent (soon:DATE or expired:DATE)
        "ALTER TABLE credential_meta ADD COLUMN disabled BOOLEAN",
        "ALTER TABLE credential_meta ADD COLUMN expiry_notified VARCHAR(30)",
        // manage review V6: deleted credentials kept restorable (values stay encrypted as they were, bound to the same name)
        "CREATE TABLE credential_trash (id VARCHAR(40) PRIMARY KEY, locker VARCHAR(80) NOT NULL, name VARCHAR(80) NOT NULL, deleted TIMESTAMP NOT NULL, "
            + "deleted_by VARCHAR(80), reason VARCHAR(1000) NOT NULL, meta VARCHAR(20000))",
        "CREATE INDEX credential_trash_deleted ON credential_trash (deleted)",
        "CREATE TABLE credential_trash_values (id VARCHAR(40) PRIMARY KEY, trash_id VARCHAR(40) NOT NULL, locker VARCHAR(80) NOT NULL, name VARCHAR(80) NOT NULL, "
            + "attribute VARCHAR(80) NOT NULL, username VARCHAR(80), ciphertext VARCHAR(20000) NOT NULL, updated TIMESTAMP, updated_by VARCHAR(80))",
        "CREATE INDEX credential_trash_values_trash ON credential_trash_values (trash_id)",
        // manage review V7: every credential has a details row, so the paged list reads one table
        "INSERT INTO credential_meta (locker, name, created) SELECT DISTINCT c.locker, c.name, CURRENT_TIMESTAMP FROM credentials c "
            + "WHERE NOT EXISTS (SELECT 1 FROM credential_meta m WHERE m.locker = c.locker AND m.name = c.name)",
        // monitor review AG5/AG7: each AI call keeps the currency of its cost (as its connection had it when recorded; earlier
        // calls take the connection's current one once), how it ended (success, failed, blocked), its error code and attempt
        "ALTER TABLE ai_calls ADD COLUMN currency VARCHAR(3)",
        "ALTER TABLE ai_calls ADD COLUMN outcome VARCHAR(10)",
        "ALTER TABLE ai_calls ADD COLUMN error_code VARCHAR(60)",
        "ALTER TABLE ai_calls ADD COLUMN attempt INT",
        "UPDATE ai_calls SET currency = (SELECT m.currency FROM model_connections m WHERE m.name = ai_calls.connection) WHERE connection IS NOT NULL",
        "UPDATE ai_calls SET outcome = 'success' WHERE outcome IS NULL",
        // AG4: nothing masked is kept as no value (it was an empty map)
        "UPDATE ai_calls SET masked = NULL WHERE masked IN ('{}', '[]', '')",
        // AG12: AI governance reads calls by agent, connection and person over a period
        "CREATE INDEX ai_calls_bot ON ai_calls (bot_path, ts)",
        "CREATE INDEX ai_calls_connection ON ai_calls (connection, ts)",
        "CREATE INDEX ai_calls_requested_by ON ai_calls (requested_by, ts)",
        // monitor review AL2/AL10: an alert rule's webhook address and signing secret kept encrypted (bound to alert-rule:ID);
        // plain addresses of earlier rules move here when the rule is next read or saved
        "ALTER TABLE alert_rules ADD COLUMN webhook_vault VARCHAR(4000)",
        // AL9: an "any agent" failure rate counts each agent on its own, from this many finished runs
        "ALTER TABLE alert_rules ADD COLUMN min_runs INT",
        // AL8: snoozed until; quiet days and hours in a time zone; escalation after minutes unacknowledged to a second list
        "ALTER TABLE alert_rules ADD COLUMN snooze_until TIMESTAMP",
        "ALTER TABLE alert_rules ADD COLUMN quiet_days VARCHAR(30)",
        "ALTER TABLE alert_rules ADD COLUMN quiet_from VARCHAR(5)",
        "ALTER TABLE alert_rules ADD COLUMN quiet_to VARCHAR(5)",
        "ALTER TABLE alert_rules ADD COLUMN quiet_zone VARCHAR(60)",
        "ALTER TABLE alert_rules ADD COLUMN escalate_minutes INT",
        "ALTER TABLE alert_rules ADD COLUMN escalate_to VARCHAR(2000)",
        // AL6: one open alert per rule and subject, kept by the database (open_key is empty once an alert on a state clears)
        "ALTER TABLE alerts ADD COLUMN open_key VARCHAR(450)",
        "CREATE UNIQUE INDEX alerts_open_key ON alerts (open_key) WHERE open_key IS NOT NULL",
        // AL5: clean checks in a row before an alert on a state clears; AL4: who is on it, the acknowledgement's comment; AL8: escalated when
        "ALTER TABLE alerts ADD COLUMN clean_checks INT",
        "ALTER TABLE alerts ADD COLUMN taken_by VARCHAR(80)",
        "ALTER TABLE alerts ADD COLUMN ack_comment VARCHAR(1000)",
        "ALTER TABLE alerts ADD COLUMN escalated TIMESTAMP",
        "CREATE INDEX alerts_bot_path ON alerts (bot_path)",
        // AL4: what happened to each alert (acknowledged, undone, taken, comments, escalated, cleared)
        "CREATE TABLE alert_events (id VARCHAR(40) PRIMARY KEY, alert_id VARCHAR(40) NOT NULL, at TIMESTAMP NOT NULL, actor VARCHAR(120), action VARCHAR(30) NOT NULL, "
            + "detail VARCHAR(1000))",
        "CREATE INDEX alert_events_alert ON alert_events (alert_id, at)",
        // AL10: webhook and Teams posts of alerts kept in the database, sent by the node that claims them, tried again, outcome kept
        "CREATE TABLE alert_sends (id VARCHAR(40) PRIMARY KEY, alert_id VARCHAR(40) NOT NULL, rule_id VARCHAR(40) NOT NULL, target VARCHAR(300) NOT NULL, "
            + "purpose VARCHAR(12) NOT NULL, body VARCHAR(100000) NOT NULL, status VARCHAR(12) NOT NULL, attempts INT NOT NULL, next_try TIMESTAMP, claimed_until TIMESTAMP, "
            + "last_status VARCHAR(20), last_error VARCHAR(1000), created TIMESTAMP NOT NULL, sent TIMESTAMP)",
        "CREATE INDEX alert_sends_due ON alert_sends (status, next_try)",
        "CREATE INDEX alert_sends_alert ON alert_sends (alert_id)",
        // AL4: acknowledging is its own permission; custom roles that manage alert rules keep it
        "UPDATE roles SET permissions = CONCAT(permissions, ',alerts.acknowledge') WHERE CONCAT(',', permissions, ',') LIKE '%,alerts.manage,%' "
            + "AND CONCAT(',', permissions, ',') NOT LIKE '%,alerts.acknowledge,%'",
        // monitor review BU7: a deleted dashboard and its e-mail schedules are kept for a while and can be restored
        "ALTER TABLE dashboards ADD COLUMN deleted TIMESTAMP",
        "ALTER TABLE dashboards ADD COLUMN deleted_by VARCHAR(80)",
        "ALTER TABLE dashboard_mail ADD COLUMN deleted TIMESTAMP",
        // monitor review X1 (Insights figures): run figures per quarter hour (UTC) by agent, runner, person, how started, work queue,
        // result and error; each run counted once (rollup_bucket) with its minutes saved and cost of an hour fixed on it (BU5);
        // rows are made as runs end and older runs are counted in the background, so a new database stays empty
        "CREATE TABLE run_rollup (id VARCHAR(40) PRIMARY KEY, bucket TIMESTAMP NOT NULL, bot_path VARCHAR(400) NOT NULL, device_id VARCHAR(40) NOT NULL, "
            + "requested_by VARCHAR(80) NOT NULL, source VARCHAR(60) NOT NULL, queue_id VARCHAR(40) NOT NULL, status VARCHAR(12) NOT NULL, error_code VARCHAR(100) NOT NULL, "
            + "runs BIGINT NOT NULL, timed BIGINT NOT NULL, ms_sum BIGINT NOT NULL, ms_max BIGINT NOT NULL, h0 BIGINT NOT NULL, h1 BIGINT NOT NULL, h2 BIGINT NOT NULL, "
            + "h3 BIGINT NOT NULL, h4 BIGINT NOT NULL, h5 BIGINT NOT NULL, h6 BIGINT NOT NULL, h7 BIGINT NOT NULL, h8 BIGINT NOT NULL, h9 BIGINT NOT NULL, h10 BIGINT NOT NULL, "
            + "h11 BIGINT NOT NULL, h12 BIGINT NOT NULL, h13 BIGINT NOT NULL, minutes_saved BIGINT NOT NULL, money60 BIGINT NOT NULL, with_values BIGINT NOT NULL, last_at TIMESTAMP)",
        "CREATE INDEX run_rollup_bucket ON run_rollup (bucket, bot_path)",
        "CREATE INDEX run_rollup_bot ON run_rollup (bot_path, bucket)",
        "ALTER TABLE runs ADD COLUMN rollup_bucket TIMESTAMP",
        "ALTER TABLE runs ADD COLUMN minutes_saved INT",
        "ALTER TABLE runs ADD COLUMN hourly_cost INT",
        "CREATE INDEX runs_rollup ON runs (rollup_bucket, finished)",
        "CREATE INDEX runs_bot_created ON runs (bot_path, created)",
        // BU5: each agent's and queue's minutes saved and cost of an hour from when they were first used ("rate changed on")
        "CREATE TABLE savings_rates (id VARCHAR(40) PRIMARY KEY, subject VARCHAR(400) NOT NULL, since TIMESTAMP NOT NULL, minutes_saved INT, hourly_cost INT)",
        "CREATE INDEX savings_rates_subject ON savings_rates (subject, since)",
        // BU10: the names of each agent's outputs and when each was last returned (Business > Agents reads these, not every run)
        "CREATE TABLE run_output_names (id VARCHAR(40) PRIMARY KEY, bot_path VARCHAR(400) NOT NULL, name VARCHAR(200) NOT NULL, last_seen TIMESTAMP NOT NULL)",
        "CREATE INDEX run_output_names_bot ON run_output_names (bot_path, name)",
    };

    /** Full product test, layer 5: the work items a run holds, found at once when the run fails (many items, many runs). */
    private static final String[] SCHEMA_V59 = {
        "CREATE INDEX queue_items_run ON queue_items (run_id)",
    };

    /** The schema version this release needs. */
    public static final int LATEST = 59;
    private static final String[][] SCHEMA = { SCHEMA_V1, SCHEMA_V2, SCHEMA_V3, SCHEMA_V4, SCHEMA_V5, SCHEMA_V6, SCHEMA_V7, SCHEMA_V8, SCHEMA_V9, SCHEMA_V10, SCHEMA_V11, SCHEMA_V12, SCHEMA_V13, SCHEMA_V14, SCHEMA_V15, SCHEMA_V16, SCHEMA_V17, SCHEMA_V18, SCHEMA_V19, SCHEMA_V20, SCHEMA_V21, SCHEMA_V22, SCHEMA_V23, SCHEMA_V24, SCHEMA_V25, SCHEMA_V26, SCHEMA_V27, SCHEMA_V28, SCHEMA_V29, SCHEMA_V30, SCHEMA_V31, SCHEMA_V32, SCHEMA_V33, SCHEMA_V34, SCHEMA_V35, SCHEMA_V36, SCHEMA_V37, SCHEMA_V38, SCHEMA_V39, SCHEMA_V40, SCHEMA_V41, SCHEMA_V42, SCHEMA_V43, SCHEMA_V44, SCHEMA_V45, SCHEMA_V46, SCHEMA_V47, SCHEMA_V48, SCHEMA_V49, SCHEMA_V50, SCHEMA_V51, SCHEMA_V52, SCHEMA_V53, SCHEMA_V54, SCHEMA_V55, SCHEMA_V56, SCHEMA_V57, SCHEMA_V58, SCHEMA_V59 };

    /** A feature module's schema version recorded in module_schema (0 when it has none yet). */
    public int moduleVersion(String module) {
        Map<String, Object> r = one("SELECT version FROM module_schema WHERE module = ?", module);
        return r == null ? 0 : ((Number) r.get("version")).intValue();
    }

    /**
     * Applies the steps of a feature module's schema the database does not have yet, in one transaction, and records
     * the module's version. Refuses when the database is newer than the module (a downgrade), and, like the kernel's
     * schema, when the account may not change tables (then `ooa db migrate` does it with the setup account).
     */
    public void migrateModule(String module, List<List<String>> steps) {
        int current = moduleVersion(module);
        if (current > steps.size()) throw new OoaException("CR.DB_NEWER", "The database holds schema version " + current + " of module " + module
            + ", made by a newer release of it; this one knows version " + steps.size(), "Install the module's newer release, or restore a backup taken before the upgrade");
        if (current == steps.size()) return;
        try {
            tx(() -> {
                for (int v = current + 1; v <= steps.size(); v++) for (String ddl : steps.get(v - 1)) execute(ddl(ddl, sqlServer));
                if (current == 0) update("INSERT INTO module_schema (module, version, updated) VALUES (?,?,?)", module, steps.size(), java.time.Instant.now());
                else update("UPDATE module_schema SET version = ?, updated = ? WHERE module = ?", steps.size(), java.time.Instant.now(), module);
                return null;
            });
        } catch (OoaException e) {
            if (!h2 && e.getMessage() != null && e.getMessage().toLowerCase(Locale.ROOT).contains("permission"))
                throw new OoaException("CR.DB_UPGRADE_NEEDED", "Module " + module + " needs schema version " + steps.size() + " (the database has " + current
                    + "); the account " + user + " may not change tables", "Run: ooa db migrate (it signs in with the setup account)");
            throw e;
        }
    }

    /** The schema version recorded in the database (0 when it is empty). */
    public int schemaVersion() {
        try {
            Map<String, Object> v = one("SELECT MAX(version) AS v FROM schema_version");
            return v == null || v.get("v") == null ? 0 : ((Number) v.get("v")).intValue();
        } catch (OoaException e) { return 0; }
    }

    /**
     * Creates or upgrades the schema; versions are recorded so upgrades run once and in order. Nothing runs when the
     * schema is current, so a runtime account with data rights only can start the server. When an upgrade is due and
     * the account may not change tables, the error names the command that does it with the setup account.
     */
    public void migrate() {
        int current = schemaVersion();
        if (current > LATEST) throw new OoaException("CR.DB_NEWER", "The database holds schema version " + current + ", made by a newer release; this release knows version " + LATEST,
            "Start the release that upgraded the database, or restore a backup taken before the upgrade");
        if (current == LATEST) return;
        // the Document Automation release numbered its docflow_mail table version 25, which here is the runners' version
        // (its table is version 33 here): a database it upgraded gets the runners' version 25 now, and keeps its table
        boolean docflowAt25 = current == 25 && hasTable("docflow_mail");
        try {
            tx(() -> {
                if (docflowAt25) for (String ddl : SCHEMA_V25) execute(ddl(ddl, sqlServer));
                if (current == 0) execute(sqlServer ? "IF OBJECT_ID('schema_version', 'U') IS NULL CREATE TABLE schema_version (version INT NOT NULL)"
                    : "CREATE TABLE IF NOT EXISTS schema_version (version INT NOT NULL)");
                for (int v = current + 1; v <= LATEST; v++) {
                    if (!(v == 33 && docflowAt25)) for (String ddl : SCHEMA[v - 1]) execute(ddl(ddl, sqlServer));
                    update("INSERT INTO schema_version (version) VALUES (" + v + ")");
                }
                return null;
            });
        } catch (OoaException e) {
            if (!h2 && e.getMessage() != null && e.getMessage().toLowerCase(Locale.ROOT).contains("permission"))
                throw new OoaException("CR.DB_UPGRADE_NEEDED", "The database schema is at version " + current + " and this release needs " + LATEST
                    + "; the account " + user + " may not change tables", "Run: ooa db migrate (it signs in with the setup account)");
            throw e;
        }
    }

    /** True when the table is there (read before an upgrade, outside its transaction: a failed read would spoil it). */
    public boolean hasTable(String table) {
        try { one("SELECT 1 AS x FROM " + table + " WHERE 1 = 0"); return true; }
        catch (OoaException e) { return false; }
    }

    private void execute(String sql) { withConn(c -> { try (Statement s = c.createStatement()) { s.execute(sql); } return null; }); }

    private static final java.util.regex.Pattern UNIQUE_NOT_NULL = java.util.regex.Pattern.compile("^(CREATE UNIQUE INDEX .+\\)) WHERE \\w+ IS NOT NULL$");

    /**
     * A schema statement for the engine; SQL Server needs its own types and the type of a column made nullable. A
     * unique index "WHERE column IS NOT NULL" stays filtered on SQL Server (which lets only one NULL into a unique
     * index); H2 and PostgreSQL get it without the WHERE, since their unique indexes let any number of NULLs in.
     */
    static String ddl(String ddl, boolean sqlServer) {
        // DROP INDEX name ON table: SQL Server names the table, H2 and PostgreSQL do not
        java.util.regex.Matcher drop = java.util.regex.Pattern.compile("DROP INDEX (\\w+) ON (\\w+)").matcher(ddl);
        if (drop.matches()) return sqlServer ? ddl : "DROP INDEX " + drop.group(1);
        if (!sqlServer) { java.util.regex.Matcher u = UNIQUE_NOT_NULL.matcher(ddl); return u.matches() ? u.group(1) : ddl; }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("ALTER TABLE (\\w+) ALTER COLUMN (\\w+) DROP NOT NULL").matcher(ddl);
        if (m.matches()) return SqlServerDialect.ddl("ALTER TABLE " + m.group(1) + " ALTER COLUMN " + m.group(2) + " " + columnType(m.group(1), m.group(2)) + " NULL");
        // a wider column: SQL Server names the type (and that it may be NULL) after the column
        java.util.regex.Matcher wider = java.util.regex.Pattern.compile("ALTER TABLE (\\w+) ALTER COLUMN (\\w+) SET DATA TYPE (.+)").matcher(ddl);
        if (wider.matches()) return SqlServerDialect.ddl("ALTER TABLE " + wider.group(1) + " ALTER COLUMN " + wider.group(2) + " " + wider.group(3) + " NULL");
        return SqlServerDialect.ddl(ddl);
    }

    /** The declared type of a column, read from the CREATE TABLE statement of the schema. */
    private static String columnType(String table, String column) {
        for (String[] version : SCHEMA) for (String ddl : version)
            if (ddl.startsWith("CREATE TABLE " + table + " (")) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("[(,] ?" + column + " (\\w+(\\(\\d+\\))?)").matcher(ddl);
                if (m.find()) return m.group(1);
            }
        throw new IllegalStateException("No column " + table + "." + column);
    }

    /** Every schema statement up to the latest version, for a DBA who prefers to run them by hand ("ooa db script"). */
    public static List<String> script(String engine) {
        boolean ss = engine.equals("sqlserver");
        List<String> out = new ArrayList<>();
        out.add(ss ? "IF OBJECT_ID('schema_version', 'U') IS NULL CREATE TABLE schema_version (version INT NOT NULL)" : "CREATE TABLE IF NOT EXISTS schema_version (version INT NOT NULL)");
        for (int v = 1; v <= LATEST; v++) {
            for (String ddl : SCHEMA[v - 1]) out.add(ddl(ddl, ss));
            out.add("INSERT INTO schema_version (version) VALUES (" + v + ")");
        }
        return out;
    }

    /** The tables of the schema, in creation order (for copying data between databases); a table a later version dropped is left out. */
    public static List<String> tables() {
        List<String> out = new ArrayList<>();
        for (String[] version : SCHEMA) for (String ddl : version) {
            if (ddl.startsWith("CREATE TABLE ")) out.add(ddl.substring(13, ddl.indexOf(' ', 13)));
            if (ddl.startsWith("DROP TABLE ")) out.remove(ddl.substring(11).trim());
        }
        return out;
    }

    /** Runs work with a raw connection of this database (borrowed from the pool, or the open transaction's). */
    public <T> T withConnection(java.util.function.Function<Connection, T> f) { return withConn(c -> f.apply(c)); }

    /** What the console shows about the database: engine and version, database, account, schema, encryption, size. */
    public Map<String, Object> info() {
        Map<String, Object> m = new LinkedHashMap<>();
        withConn(c -> {
            DatabaseMetaData md = c.getMetaData();
            m.put("engine", sqlServer ? "Microsoft SQL Server" : postgres ? "PostgreSQL" : h2 ? "H2 (embedded)" : md.getDatabaseProductName());
            m.put("version", md.getDatabaseProductVersion());
            m.put("driver", md.getDriverName() + " " + md.getDriverVersion());
            m.put("database", c.getCatalog());
            return null;
        });
        m.put("account", h2 ? null : user);
        m.put("schema_version", schemaVersion());
        m.put("schema_latest", LATEST);
        m.put("pool_max", poolMax);
        if (sqlServer) {
            // A data-only account may not read sys.dm_exec_connections, but with encrypt=true the driver refuses any unencrypted session
            Map<String, Object> r = one("SELECT CAST(SERVERPROPERTY('Edition') AS NVARCHAR(128)) AS edition, " +
                "CAST(SERVERPROPERTY('Collation') AS NVARCHAR(128)) AS coll, CAST(@@SERVERNAME AS NVARCHAR(128)) AS server, " +
                "(SELECT SUM(CAST(size AS BIGINT)) * 8 / 1024 FROM sys.database_files) AS size_mb");
            if (r != null) {
                m.put("server", r.get("server")); m.put("edition", r.get("edition")); m.put("collation", r.get("coll"));
                m.put("encrypted", url.contains(";encrypt=true")); m.put("size_mb", r.get("size_mb"));
            }
        } else if (postgres) {
            Map<String, Object> r = one("SELECT pg_database_size(current_database()) / 1048576 AS size_mb, (SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()) AS ssl");
            if (r != null) { m.put("size_mb", r.get("size_mb")); m.put("encrypted", Boolean.TRUE.equals(r.get("ssl"))); }
        } else {
            m.put("encrypted", false);
            m.put("note", "Embedded database for evaluation; use SQL Server or PostgreSQL in production");
        }
        return m;
    }

    @Override public synchronized void close() {
        for (Connection c : pool) try { c.close(); } catch (SQLException ignored) { }
        pool.clear();
        if (url.startsWith("jdbc:h2:file:") && schema == null) try (Connection c = open(); Statement s = c.createStatement()) { s.execute("SHUTDOWN"); } catch (SQLException ignored) { }
    }
}
