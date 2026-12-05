package com.safestitch.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.safestitch.app.data.db.SafeStitchDatabase
import com.safestitch.app.data.db.SqlDatabaseInspector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Security regression tests for the admin SQL inspector: nothing typed into it may change the database.
 * Each test checks the database file afterwards rather than trusting the inspector's own answer.
 */
@RunWith(AndroidJUnit4::class)
class SqlInspectorReadOnlySecurityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var file: File
    private lateinit var writer: SQLiteDatabase
    private lateinit var outside: File

    @Before
    fun setUp() {
        file = context.getDatabasePath("inspector-security.db").apply { parentFile?.mkdirs(); delete() }
        outside = File(context.filesDir, "copied-out.db").apply { delete() }
        // Like Room: a long-lived writable connection in write-ahead-log mode stays open while the inspector runs.
        writer = SQLiteDatabase.openOrCreateDatabase(file, null)
        writer.enableWriteAheadLogging()
        writer.execSQL("CREATE TABLE items (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
        writer.execSQL("INSERT INTO items VALUES (1, 'Extinguisher'), (2, 'Hydrant')")
        writer.execSQL("PRAGMA user_version = 7")
    }

    @After
    fun tearDown() {
        writer.close()
        context.deleteDatabase("inspector-security.db")
        outside.delete()
    }

    private data class Snapshot(val rows: List<String>, val userVersion: Long, val schema: List<String>, val journal: String)

    private fun snapshot(): Snapshot {
        val rows = writer.rawQuery("SELECT id || ':' || name FROM items ORDER BY id", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        val version = writer.rawQuery("PRAGMA user_version", null).use { c -> c.moveToFirst(); c.getLong(0) }
        val schema = writer.rawQuery("SELECT type || ' ' || name || ' ' || IFNULL(sql, '') FROM sqlite_master ORDER BY name", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        val journal = writer.rawQuery("PRAGMA journal_mode", null).use { c -> c.moveToFirst(); c.getString(0) }
        return Snapshot(rows, version, schema, journal.lowercase())
    }

    private fun run(sql: String) =
        SqlDatabaseInspector.readOnly(file.path) { db -> SqlDatabaseInspector.executeReadOnlyQuery(db, sql) }

    @Test
    fun everyKindOfWriteIsRefusedAndTheFileIsUnchanged() {
        val before = snapshot()
        val attempts = listOf(
            "INSERT INTO items VALUES (9, 'Injected')",
            "UPDATE items SET name = 'Changed'",
            "DELETE FROM items",
            "DROP TABLE items",
            "ALTER TABLE items ADD COLUMN extra TEXT",
            "CREATE TABLE extra (x)",
            "REPLACE INTO items VALUES (1, 'Replaced')",
            "PRAGMA user_version = 99",
            "PRAGMA user_version(5)",
            "PRAGMA query_only = 0",
            "PRAGMA query_only=OFF",
            "PRAGMA journal_mode = DELETE",
            "PRAGMA writable_schema = ON",
            "PRAGMA main.user_version = 3",
            "WITH x AS (SELECT 1) DELETE\nFROM items",
            "WITH x AS (SELECT 1) INSERT INTO items SELECT 10, 'cte' FROM x",
            "SELECT 1; DELETE FROM items",
            "select * from items where name = 'a'; drop table items",
            "/* comment */ DELETE FROM items",
            "ATTACH DATABASE '" + outside.path + "' AS other",
            "VACUUM INTO '" + outside.path + "'",
            "VACUUM",
            "REINDEX",
            "ANALYZE",
            "BEGIN IMMEDIATE",
            "EXPLAIN DELETE FROM items",
        )
        for (sql in attempts) {
            val result = run(sql)
            assertNotNull("The inspector must refuse: $sql", result.error)
            assertTrue("No rows for: $sql", result.rows.isEmpty())
        }
        assertEquals(before, snapshot())
        assertFalse("Nothing may be copied out of the database", outside.exists())
    }

    @Test
    fun theConnectionItselfCannotWriteEvenWithoutTheTextCheck() {
        val before = snapshot()
        SqlDatabaseInspector.readOnly(file.path) { db ->
            assertTrue(db.isReadOnly)
            // Bypass isReadOnlySql entirely and send writes straight to the inspector's connection.
            assertThrows(SQLiteException::class.java) { db.execSQL("DELETE FROM items") }
            assertThrows(SQLiteException::class.java) { db.execSQL("INSERT INTO items VALUES (9, 'x')") }
            assertThrows(SQLiteException::class.java) { db.execSQL("PRAGMA user_version = 99") }
            assertThrows(SQLiteException::class.java) { db.execSQL("CREATE TABLE extra (x)") }
            // Even after switching query_only off, the connection was opened read-only and still cannot write.
            runCatching { db.execSQL("PRAGMA query_only = 0") }
            assertThrows(SQLiteException::class.java) { db.execSQL("UPDATE items SET name = 'Changed'") }
        }
        assertEquals(before, snapshot())
    }

    @Test
    fun readingStillWorksAndSeesCommittedData() {
        val rows = run("SELECT id, name FROM items ORDER BY id")
        assertNull(rows.error)
        assertEquals(listOf(listOf("1", "Extinguisher"), listOf("2", "Hydrant")), rows.rows)
        assertEquals(listOf(listOf("7")), run("PRAGMA user_version").rows)
        assertNull(run("PRAGMA table_info(items)").error)
        assertNull(run("WITH c AS (SELECT id FROM items) SELECT COUNT(*) FROM c").error)
        assertNull(run("EXPLAIN QUERY PLAN SELECT * FROM items WHERE id = 1").error)
        assertEquals(listOf(listOf("Ext-inguisher")), run("SELECT replace(name, 'Ext', 'Ext-') FROM items WHERE id = 1").rows)
        // A row written by the app after the inspector was opened is seen on the next query.
        writer.execSQL("INSERT INTO items VALUES (3, 'Alarm')")
        assertEquals(listOf(listOf("3")), run("SELECT COUNT(*) FROM items").rows)
    }

    @Test
    fun presetQueriesAndTableListRunReadOnlyOnTheRealSchema() {
        context.deleteDatabase(SafeStitchDatabase.FILE_NAME)
        val room = SafeStitchDatabase.create(context)
        try {
            val path = checkNotNull(room.openHelper.readableDatabase.path)
            val before = room.openHelper.readableDatabase.query("SELECT COUNT(*) FROM sqlite_master").use { it.moveToFirst(); it.getLong(0) }
            SqlDatabaseInspector.readOnly(path) { db ->
                val tables = SqlDatabaseInspector.inspectTables(db).map { it.tableName }
                assertTrue(tables.containsAll(listOf("checkpoints", "inspections", "captured_inspections", "corrective_actions")))
                for (preset in SqlDatabaseInspector.PRESET_QUERIES) {
                    assertNull("Preset ${preset.title}", SqlDatabaseInspector.executeReadOnlyQuery(db, preset.sql).error)
                }
            }
            val after = room.openHelper.readableDatabase.query("SELECT COUNT(*) FROM sqlite_master").use { it.moveToFirst(); it.getLong(0) }
            assertEquals(before, after)
        } finally {
            room.close()
            context.deleteDatabase(SafeStitchDatabase.FILE_NAME)
        }
    }

    @Test
    fun textCheckAllowsOnlyReportingPragmasAndSingleReadStatements() {
        listOf(
            "PRAGMA table_info(items)", "PRAGMA index_list(items)", "PRAGMA user_version", "PRAGMA integrity_check",
            "SELECT\n* FROM items", "with c as (select 1) select * from c", "EXPLAIN QUERY PLAN SELECT 1",
            "SELECT updatedAt FROM items",   // a column name that merely contains a write word is fine
        ).forEach { assertTrue(it, SqlDatabaseInspector.isReadOnlySql(it)) }
        listOf(
            "PRAGMA user_version = 1", "PRAGMA user_version(1)", "PRAGMA journal_mode=WAL", "PRAGMA wal_checkpoint",
            "PRAGMA writable_schema", "PRAGMA table_info(items) = 1", "PRAGMA main.table_info(items)",
            "VACUUM INTO 'x.db'", "WITH a AS (SELECT 1) UPDATE items SET name = 'x'", "SELECT 1; SELECT 2",
        ).forEach { assertFalse(it, SqlDatabaseInspector.isReadOnlySql(it)) }
    }
}
