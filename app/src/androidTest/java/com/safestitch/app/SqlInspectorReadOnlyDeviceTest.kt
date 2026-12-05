package com.safestitch.app

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.RoomDatabase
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
 * The SQL inspector on Android's own SQLite, with a real Room database in write-ahead-log mode held open
 * by the app at the same time: nothing typed into the inspector may change the file.
 */
@RunWith(AndroidJUnit4::class)
class SqlInspectorReadOnlyDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "inspector-device-test.db"
    private lateinit var room: SafeStitchDatabase
    private lateinit var outside: File

    @Before
    fun setUp() {
        context.deleteDatabase(name)
        outside = File(context.filesDir, "inspector-copy.db").apply { delete() }
        room = Room.databaseBuilder(context, SafeStitchDatabase::class.java, name)
            .addMigrations(*SafeStitchDatabase.MIGRATIONS)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)   // the hardest case for a second connection
            .build()
        room.openHelper.writableDatabase.execSQL(
            "INSERT INTO factories (id, name) VALUES (900, 'Inspector test factory')",
        )
    }

    @After
    fun tearDown() {
        room.close()
        context.deleteDatabase(name)
        outside.delete()
    }

    private fun state(): List<Any> {
        val db = room.openHelper.writableDatabase
        val factories = db.query("SELECT COUNT(*) FROM factories").use { it.moveToFirst(); it.getLong(0) }
        val version = db.query("PRAGMA user_version").use { it.moveToFirst(); it.getLong(0) }
        val schema = db.query("SELECT COUNT(*) FROM sqlite_master").use { it.moveToFirst(); it.getLong(0) }
        return listOf(factories, version, schema)
    }

    @Test
    fun writesAreRefusedOnTheDeviceAndTheDatabaseIsUnchanged() {
        val path = checkNotNull(room.openHelper.readableDatabase.path)
        assertEquals("Room keeps this database in write-ahead-log mode",
            "wal", room.openHelper.writableDatabase.query("PRAGMA journal_mode").use { it.moveToFirst(); it.getString(0) }.lowercase())
        val before = state()
        SqlDatabaseInspector.readOnly(path) { db ->
            listOf(
                "DELETE FROM factories", "PRAGMA user_version = 99", "PRAGMA user_version(5)", "PRAGMA query_only = 0",
                "WITH x AS (SELECT 1) DELETE\nFROM factories", "DROP TABLE factories",
                "ATTACH DATABASE '" + outside.path + "' AS other", "VACUUM INTO '" + outside.path + "'",
            ).forEach { sql -> assertNotNull(sql, SqlDatabaseInspector.executeReadOnlyQuery(db, sql).error) }
            // Straight to the connection, skipping the text check: SQLite itself refuses.
            assertTrue(db.isReadOnly)
            assertThrows(SQLiteException::class.java) { db.execSQL("DELETE FROM factories") }
            runCatching { db.execSQL("PRAGMA query_only = 0") }
            assertThrows(SQLiteException::class.java) { db.execSQL("UPDATE factories SET name = 'Changed'") }
            // Reading works and sees what the app wrote.
            val read = SqlDatabaseInspector.executeReadOnlyQuery(db, "SELECT name FROM factories WHERE id = 900")
            assertNull(read.error)
            assertEquals(listOf(listOf("Inspector test factory")), read.rows)
            SqlDatabaseInspector.PRESET_QUERIES.forEach { assertNull(it.title, SqlDatabaseInspector.executeReadOnlyQuery(db, it.sql).error) }
        }
        assertEquals(before, state())
        assertFalse(outside.exists())
    }
}
