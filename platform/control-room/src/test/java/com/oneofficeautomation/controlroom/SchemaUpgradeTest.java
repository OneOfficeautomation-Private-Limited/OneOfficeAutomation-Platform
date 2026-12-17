package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Schema version 33 (Document Automation's mail table) after this branch's 25-32. The Document Automation release (on
 * master) numbered that table version 25, which here is the runners' version, so a database it upgraded is put right.
 */
class SchemaUpgradeTest {

    static Db fresh() { return new Db("jdbc:h2:mem:schema-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""); }

    /** Applies this release's versions 1..upTo by hand, as an older release would have left the database. */
    static void upTo(Db db, int upTo) throws Exception {
        Field f = Db.class.getDeclaredField("SCHEMA");
        f.setAccessible(true);
        String[][] schema = (String[][]) f.get(null);
        db.update("CREATE TABLE IF NOT EXISTS schema_version (version INT NOT NULL)");
        for (int v = 1; v <= upTo; v++) {
            for (String ddl : schema[v - 1]) db.update(Db.ddl(ddl, false));
            db.update("INSERT INTO schema_version (version) VALUES (" + v + ")");
        }
    }

    static boolean has(Db db, String select) {
        try { db.query(select); return true; } catch (OoaException e) { return false; }
    }

    @Test void aNewDatabaseGetsEveryVersion() {
        try (Db db = fresh()) {
            db.migrate();
            assertEquals(Db.LATEST, db.schemaVersion());
            assertTrue(has(db, "SELECT process_id, mail_cursor FROM docflow_mail WHERE 1 = 0"));
            assertTrue(has(db, "SELECT nickname, cpu_max FROM devices WHERE 1 = 0"));
        }
    }

    @Test void aDatabaseOfThisBranchAt32GetsTheMailTable() throws Exception {
        try (Db db = fresh()) {
            upTo(db, 32);
            assertFalse(has(db, "SELECT 1 FROM docflow_mail WHERE 1 = 0"));
            db.migrate();
            assertEquals(Db.LATEST, db.schemaVersion());
            assertTrue(has(db, "SELECT process_id FROM docflow_mail WHERE 1 = 0"));
        }
    }

    @Test void aDatabaseTheDocumentAutomationReleaseUpgradedIsPutRight() throws Exception {
        try (Db db = fresh()) {
            // master's release: this release's 1..24, then its own version 25, the mail table, with a row in it
            upTo(db, 24);
            db.update("CREATE TABLE docflow_mail (process_id VARCHAR(120) PRIMARY KEY, mail_cursor VARCHAR(200), last_check TIMESTAMP, last_error VARCHAR(1000), documents INT)");
            db.update("INSERT INTO schema_version (version) VALUES (25)");
            db.update("INSERT INTO docflow_mail (process_id, mail_cursor, documents) VALUES ('invoices', 'uid-42', 3)");
            assertFalse(has(db, "SELECT nickname FROM devices WHERE 1 = 0"), "the runners' version 25 is missing");
            db.migrate();
            assertEquals(Db.LATEST, db.schemaVersion());
            assertTrue(has(db, "SELECT nickname, maintenance, cpu_max FROM devices WHERE 1 = 0"), "the runners' version 25 was applied");
            assertTrue(has(db, "SELECT owners FROM device_pools WHERE 1 = 0"));
            assertTrue(has(db, "SELECT kind FROM runner_files WHERE 1 = 0"));
            assertTrue(has(db, "SELECT id FROM alert_rules WHERE 1 = 0"), "26-32 ran after it");
            assertEquals("uid-42", db.one("SELECT mail_cursor FROM docflow_mail WHERE process_id = 'invoices'").get("mail_cursor"), "the mail table and its rows are kept");
            db.migrate();   // and nothing more happens the next time
            assertEquals(Db.LATEST, db.schemaVersion());
        }
    }

    @Test void aDatabaseAt33GetsTheCredentialExpiry() throws Exception {
        try (Db db = fresh()) {
            upTo(db, 33);
            db.update("INSERT INTO credential_meta (locker, name, owner, created) VALUES ('erp', 'sap', 'jane', CURRENT_TIMESTAMP)");
            assertFalse(has(db, "SELECT expires FROM credential_meta WHERE 1 = 0"));
            db.migrate();
            assertEquals(Db.LATEST, db.schemaVersion());
            assertNull(db.one("SELECT expires FROM credential_meta WHERE locker = 'erp'").get("expires"), "existing credentials do not expire");
            assertEquals("jane", db.one("SELECT owner FROM credential_meta WHERE locker = 'erp'").get("owner"));
        }
    }

    /** Version 35 (G31): items added before keep the references they share; references added as unique are refused twice. */
    @Test void workQueueUpgradeFrom33KeepsItemsAndGuardsUniqueReferences() throws Exception {
        try (Db db = fresh()) {
            upTo(db, 33);
            db.update("INSERT INTO queues (id, name, max_attempts, processing, created) VALUES ('q1', 'Invoices', 1, FALSE, CURRENT_TIMESTAMP)");
            for (String id : new String[] { "i1", "i2" })
                db.update("INSERT INTO queue_items (id, queue_id, reference, data, status, priority, attempts, created, updated) VALUES (?, 'q1', 'INV-1', '{}', 'new', 0, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)", id);
            db.migrate();
            assertEquals(Db.LATEST, db.schemaVersion());
            assertEquals(2, db.query("SELECT id FROM queue_items WHERE reference = 'INV-1'").size(), "items with the same reference from before stay");
            assertNull(db.one("SELECT encrypt_data FROM queues WHERE id = 'q1'").get("encrypt_data"));
            assertTrue(has(db, "SELECT tags, error_kind, unique_ref FROM queue_items WHERE 1 = 0"));
            db.update("INSERT INTO queue_items (id, queue_id, reference, data, status, priority, attempts, created, updated, unique_ref) VALUES ('i3', 'q1', 'INV-2', '{}', 'new', 0, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'INV-2')");
            db.update("INSERT INTO queue_items (id, queue_id, reference, data, status, priority, attempts, created, updated, unique_ref) VALUES ('i4', 'q2', 'INV-2', '{}', 'new', 0, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'INV-2')");
            assertThrows(OoaException.class, () -> db.update("INSERT INTO queue_items (id, queue_id, reference, data, status, priority, attempts, created, updated, unique_ref) VALUES ('i5', 'q1', 'INV-2', '{}', 'new', 0, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'INV-2')"),
                    "a unique reference once per queue");
        }
    }

    /** Version 56 (Phase 3): runs count their healed steps; runs from before keep none. */
    @Test void aDatabaseAt55GetsVersion56() throws Exception {
        try (Db db = fresh()) {
            upTo(db, 55);
            db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, cancel_requested, pause_requested) "
                + "VALUES ('r_old', 'A/B.flow.json', 1, 'd1', 'success', 'jane', 'manual', CURRENT_TIMESTAMP, FALSE, FALSE)");
            assertFalse(has(db, "SELECT healed_steps FROM runs WHERE 1 = 0"));
            assertFalse(has(db, "SELECT id FROM trigger_firings WHERE 1 = 0"));
            db.migrate();
            assertEquals(Db.LATEST, db.schemaVersion());
            assertNull(db.one("SELECT healed_steps FROM runs WHERE id = 'r_old'").get("healed_steps"), "old runs show nothing");
            assertTrue(Db.script("sqlserver").contains(Db.ddl("ALTER TABLE runs ADD COLUMN healed_steps INT", true)));
            // Phase 3.9: each trigger's firings, read newest first by trigger
            db.update("INSERT INTO trigger_firings (id, trigger_id, fired, outcome, run_id, source, detail) VALUES ('tfr_1', 'trg_1', CURRENT_TIMESTAMP, 'started', 'r_old', 'trigger:trg_1', NULL)");
            assertEquals("started", db.one("SELECT outcome FROM trigger_firings WHERE trigger_id = 'trg_1'").get("outcome"));
            assertTrue(Db.tables().contains("trigger_firings"), "backed up and moved with the rest");
            assertTrue(Db.script("sqlserver").contains("CREATE INDEX trigger_firings_trigger ON trigger_firings (trigger_id, fired)"));
        }
    }

    /** Version 57 (Phase 4): key scopes, fallback connections, AI calls placed in a run, feedback on AI answers. */
    @Test void aDatabaseAt56GetsVersion57() throws Exception {
        try (Db db = fresh()) {
            upTo(db, 56);
            db.update("INSERT INTO api_keys (id, user_id, name, key_hash, created) VALUES ('k_old', 'u1', 'Old key', 'h1', CURRENT_TIMESTAMP)");
            assertFalse(has(db, "SELECT scope FROM api_keys WHERE 1 = 0"));
            assertFalse(has(db, "SELECT id FROM ai_feedback WHERE 1 = 0"));
            db.migrate();
            assertEquals(Db.LATEST, db.schemaVersion());
            assertNull(db.one("SELECT scope FROM api_keys WHERE id = 'k_old'").get("scope"), "an old key keeps doing everything its owner may");
            assertTrue(has(db, "SELECT fallback, data_region FROM model_connections WHERE 1 = 0"));
            assertTrue(has(db, "SELECT step_id, sub_run_id, cost FROM ai_calls WHERE 1 = 0"));
            db.update("INSERT INTO ai_feedback (id, ts, username, kind, rating, comment_text) VALUES ('fb_1', CURRENT_TIMESTAMP, 'jane', 'chat', 1, 'Clear')");
            assertEquals(1, ((Number) db.one("SELECT rating FROM ai_feedback WHERE id = 'fb_1'").get("rating")).intValue());
            assertTrue(Db.tables().contains("ai_feedback"), "backed up and moved with the rest");
            assertTrue(TenantMove.HISTORY.contains("ai_feedback"), "moved with the history");
            assertTrue(Db.script("sqlserver").contains("CREATE INDEX ai_calls_run ON ai_calls (run_id, ts)"));
        }
    }

    @Test void theUniqueIndexIsFilteredOnSqlServerOnly() {
        String ddl = "CREATE UNIQUE INDEX queue_items_unique_ref ON queue_items (queue_id, unique_ref) WHERE unique_ref IS NOT NULL";
        assertEquals("CREATE UNIQUE INDEX queue_items_unique_ref ON queue_items (queue_id, unique_ref)", Db.ddl(ddl, false));
        assertEquals(ddl, Db.ddl(ddl, true));
    }

    @Test void aDatabaseOfThisBranchAt25IsNotMistakenForOne() throws Exception {
        try (Db db = fresh()) {
            upTo(db, 25);   // this branch's version 25: the runners' columns, no mail table
            db.migrate();
            assertEquals(Db.LATEST, db.schemaVersion());
            assertTrue(has(db, "SELECT process_id FROM docflow_mail WHERE 1 = 0"));
        }
    }
}
