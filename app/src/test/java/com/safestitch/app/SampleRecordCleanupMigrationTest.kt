package com.safestitch.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.safestitch.app.data.db.DatabaseBackup
import com.safestitch.app.data.db.Migration5To6
import com.safestitch.app.data.db.SafeStitchDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Upgrading to database v6 removes the three sample captured inspections that older versions created by
 * themselves, and nothing else. Every test compares the whole database before and after, table by table.
 */
@RunWith(AndroidJUnit4::class)
class SampleRecordCleanupMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        SafeStitchDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val backups get() = File(context.filesDir, DatabaseBackup.DIRECTORY)

    @Before
    @After
    fun cleanUp() {
        listOf(HELPER_DB, SafeStitchDatabase.FILE_NAME).forEach { context.deleteDatabase(it) }
        backups.deleteRecursively()
    }

    // --- building a version 5 database --------------------------------------------------------------------

    /** The rows exactly as the old seeding code wrote them: one clock reading, ids 1-3 in this order. */
    private fun SupportSQLiteDatabase.insertOldSamples(seededAt: Long = SEEDED_AT, firstId: Long = 1, skip: Set<Int> = emptySet()) {
        val samples = listOf(
            Triple(7_200_000L, "photos/IMG_FE101_gauge_check.jpg", "PASS"),
            Triple(3_600_000L, "photos/IMG_EX102_corridor_obstruction.jpg", "FAIL,FOLLOW_UP"),
            Triple(900_000L, "photos/IMG_EL204_panel_mat.jpg", "NEEDS_REVIEW"),
        )
        samples.forEachIndexed { i, (before, path, tags) ->
            if (i !in skip) captured(firstId + i, seededAt - before, path, tags)
        }
    }

    private fun SupportSQLiteDatabase.captured(id: Long, timestamp: Long, path: String, tags: String) =
        execSQL("INSERT INTO captured_inspections (id, timestamp, imagePath, statusTags) VALUES (?, ?, ?, ?)", arrayOf<Any>(id, timestamp, path, tags))

    /** A person's real work in every table, including real captured photos that look a little like the samples. */
    private fun SupportSQLiteDatabase.insertGenuineData() {
        execSQL("INSERT INTO users (id, username, displayName, role, passwordHash, active, createdAt) VALUES (1, 'nadia', 'Nadia', 'INSPECTOR', 'pbkdf2-sha256\$1\$c2FsdA==\$aGFzaA==', 1, 1000)")
        execSQL("INSERT INTO factories (id, name) VALUES (1, 'Plant 1')")
        execSQL("INSERT INTO buildings (id, factoryId, name) VALUES (1, 1, 'Main')")
        execSQL("INSERT INTO floors (id, buildingId, name) VALUES (1, 1, 'Floor 1')")
        execSQL("INSERT INTO areas (id, floorId, name) VALUES (1, 1, 'Cutting')")
        execSQL("INSERT INTO template_questions (id, type, position, section, question, critical, active, photoRequired) VALUES (1, 'FIRE_EXTINGUISHER', 0, 'Body', 'Pin in place?', 1, 1, 0)")
        // A real extinguisher with the same code the samples named: it must stay.
        execSQL("INSERT INTO checkpoints (id, code, name, area, type, createdAt, areaId) VALUES (1, 'FE-101', 'Extinguisher by door', 'Cutting', 'FIRE_EXTINGUISHER', 1000, 1)")
        execSQL("INSERT INTO inspections (id, checkpointId, inspectorName, siteName, startedAt, completedAt, generalNotes, inspectorUserId, equipmentCode) VALUES (1, 1, 'Nadia', 'Plant 1', 2000, 3000, 'Weekly check', 1, 'FE-101')")
        execSQL("INSERT INTO checklist_items (id, inspectionId, position, section, question, critical, result, note) VALUES (1, 1, 0, 'Body', 'Pin in place?', 1, 'FAIL', 'Pin missing')")
        execSQL("INSERT INTO photos (id, inspectionId, itemId, fileName, takenAt) VALUES (1, 1, 1, 'IMG_1764000000000_ab12cd34.jpg', 2500)")
        execSQL("INSERT INTO corrective_actions (id, inspectionId, itemId, description, priority, dueAt, status, createdAt) VALUES (1, 1, 1, 'Replace pin', 'HIGH', 9000, 'OPEN', 3000)")
        execSQL("INSERT INTO action_events (id, actionId, fromStatus, toStatus, byName, at) VALUES (1, 1, NULL, 'OPEN', 'Nadia', 3000)")
        execSQL("INSERT INTO hazard_reports (id, category, description, urgency, status, photoFileName, checkpointId, areaId, locationText, reporterUserId, reporterName, reportedAt, updatedAt) VALUES (1, 'BLOCKED_EXIT', 'Boxes at exit', 'HIGH', 'REPORTED', 'IMG_1764000100000_ef56ab78.jpg', 1, 1, 'Cutting', 1, 'Nadia', 4000, 4000)")
        execSQL("INSERT INTO hazard_events (id, hazardId, fromStatus, toStatus, byName, at, note) VALUES (1, 1, NULL, 'REPORTED', 'Nadia', 4000, '')")
        // Real captured photos: full paths, as the camera screen stores them.
        captured(10, SEEDED_AT + 60_000, "/data/user/0/com.safestitch.inspection/files/photos/IMG_1764000200000_aa11bb22.jpg", "PASS")
        captured(11, SEEDED_AT + 120_000, "/data/user/0/com.safestitch.inspection/files/photos/IMG_FE101_gauge_check.jpg", "PASS")
        captured(12, SEEDED_AT - 7_200_000, "photos/IMG_FE101_gauge_check_2.jpg", "PASS")
    }

    // --- whole-database comparison ---------------------------------------------------------------------

    private fun SupportSQLiteDatabase.snapshot(): Map<String, List<String>> {
        val tables = query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT IN ('android_metadata', 'sqlite_sequence', 'room_master_table') ORDER BY name")
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        return tables.associateWith { table ->
            query("SELECT * FROM `$table` ORDER BY rowid").use { c ->
                buildList {
                    while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { if (c.isNull(it)) "∅" else c.getString(it) })
                }
            }
        }
    }

    private fun SupportSQLiteDatabase.capturedIds(): List<Long> =
        query("SELECT id FROM captured_inspections ORDER BY id").use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }

    /**
     * Everything except the listed captured rows is exactly as it was. With [openedByApp], the app's usual
     * start-up step may also have added built-in checklist questions for equipment types that had none
     * (DatabaseSeed.seedMissingTypes, unrelated to the upgrade); the existing questions must be unchanged.
     */
    private fun assertOnlyRemoved(
        before: Map<String, List<String>>,
        after: Map<String, List<String>>,
        removedIds: Set<Long>,
        openedByApp: Boolean = false,
    ) {
        assertEquals(before.keys, after.keys)
        for (table in before.keys) {
            val expected = if (table == "captured_inspections") {
                before.getValue(table).filterNot { it.substringBefore('|').toLong() in removedIds }
            } else {
                before.getValue(table)
            }
            val actual = after.getValue(table)
            if (openedByApp && table == "template_questions") {
                assertEquals("Existing checklist questions", expected, actual.take(expected.size))
            } else {
                assertEquals("Table $table", expected, actual)
            }
        }
    }

    private fun migrate(build: SupportSQLiteDatabase.() -> Unit, migration: Migration5To6 = Migration5To6()): Pair<Map<String, List<String>>, SupportSQLiteDatabase> {
        val before = helper.createDatabase(HELPER_DB, 5).run {
            build()
            snapshot().also { close() }
        }
        return before to helper.runMigrationsAndValidate(HELPER_DB, 6, true, migration)
    }

    // --- the migration ---------------------------------------------------------------------------------

    @Test
    fun exactlyTheThreeSamplesAreRemovedAndEveryGenuineRecordIsKept() {
        val (before, db) = migrate({ insertOldSamples(); insertGenuineData() })
        assertEquals(listOf(10L, 11L, 12L), db.capturedIds())
        assertOnlyRemoved(before, db.snapshot(), setOf(1, 2, 3))
        db.close()
    }

    @Test
    fun theSamplesAreRecognisedWhereverTheirIdsStart() {
        val (before, db) = migrate({ insertGenuineData(); insertOldSamples(firstId = 20) })
        assertEquals(listOf(10L, 11L, 12L), db.capturedIds())
        assertOnlyRemoved(before, db.snapshot(), setOf(20, 21, 22))
        db.close()
    }

    @Test
    fun aSampleThePersonAlreadyDeletedLeavesTheOtherTwoRecognisable() {
        val (before, db) = migrate({ insertOldSamples(skip = setOf(1)); insertGenuineData() })
        assertOnlyRemoved(before, db.snapshot(), setOf(1, 3))
        db.close()
    }

    @Test
    fun aSampleWhoseTagsWereChangedByAPersonIsKept() {
        val (before, db) = migrate({
            insertOldSamples(skip = setOf(1))
            captured(2, SEEDED_AT - 3_600_000, "photos/IMG_EX102_corridor_obstruction.jpg", "FAIL,FOLLOW_UP,PASS")
            insertGenuineData()
        })
        assertTrue(2L in db.capturedIds())
        assertOnlyRemoved(before, db.snapshot(), setOf(1, 3))
        db.close()
    }

    @Test
    fun aSampleWithARealPhotoFileOnThePhoneIsKept() {
        val (before, db) = migrate(
            { insertOldSamples(); insertGenuineData() },
            Migration5To6(photoFileExists = { it == "photos/IMG_FE101_gauge_check.jpg" }),
        )
        assertOnlyRemoved(before, db.snapshot(), setOf(2, 3))
        db.close()
    }

    @Test
    fun nothingIsRemovedWhenTheTimesDoNotFitOneRunOfTheOldCode() {
        val (before, db) = migrate({
            insertOldSamples(skip = setOf(2))
            captured(3, SEEDED_AT - 900_000 + 1, "photos/IMG_EL204_panel_mat.jpg", "NEEDS_REVIEW") // 1 ms off
            insertGenuineData()
        })
        assertOnlyRemoved(before, db.snapshot(), emptySet())
        db.close()
    }

    @Test
    fun nothingIsRemovedWhenTheIdsAreNotConsecutive() {
        val (before, db) = migrate({
            insertOldSamples(skip = setOf(2))
            captured(7, SEEDED_AT - 900_000, "photos/IMG_EL204_panel_mat.jpg", "NEEDS_REVIEW")
            insertGenuineData()
        })
        assertOnlyRemoved(before, db.snapshot(), emptySet())
        db.close()
    }

    @Test
    fun nothingIsRemovedWhenASamplePathAppearsTwice() {
        val (before, db) = migrate({
            insertOldSamples()
            captured(4, SEEDED_AT, "photos/IMG_FE101_gauge_check.jpg", "PASS")
            insertGenuineData()
        })
        assertOnlyRemoved(before, db.snapshot(), emptySet())
        db.close()
    }

    @Test
    fun withoutABackupNothingIsRemoved() {
        val (before, db) = migrate({ insertOldSamples(); insertGenuineData() }, Migration5To6(cleanupAllowed = false))
        assertOnlyRemoved(before, db.snapshot(), emptySet())
        db.close()
    }

    @Test
    fun aDatabaseWithOnlyGenuineRecordsIsUnchanged() {
        val (before, db) = migrate({ insertGenuineData() })
        assertOnlyRemoved(before, db.snapshot(), emptySet())
        db.close()
    }

    // --- through the app's own start-up, with the backup ---------------------------------------------

    private fun versionOf(file: File): Int = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }

    private fun capturedPathsIn(file: File): List<String> =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT imagePath FROM captured_inspections ORDER BY id", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        }

    @Test
    fun theAppCopiesTheDatabaseBeforeUpgradingAndTheCopyHoldsEverything() = runBlocking {
        val before = helper.createDatabase(SafeStitchDatabase.FILE_NAME, 5).run {
            insertOldSamples(); insertGenuineData()
            snapshot().also { close() }
        }
        val room = SafeStitchDatabase.create(context)
        try {
            val remaining = room.inspectionDao().observeCapturedInspections().first().map { it.id }.sorted()
            assertEquals(listOf(10L, 11L, 12L), remaining)
            assertOnlyRemoved(before, room.openHelper.readableDatabase.snapshot(), setOf(1, 2, 3), openedByApp = true)
        } finally {
            room.close()
        }
        val folder = backups.listFiles().orEmpty().single()
        assertTrue(folder.name, folder.name.startsWith("safestitch-v5-"))
        val copy = File(folder, SafeStitchDatabase.FILE_NAME)
        assertEquals(5, versionOf(copy))
        assertEquals("The copy still holds all six captured rows", 6, capturedPathsIn(copy).size)
        assertEquals(SafeStitchDatabase.VERSION, versionOf(context.getDatabasePath(SafeStitchDatabase.FILE_NAME)))
        // Opening the upgraded database again makes no second copy.
        assertEquals(DatabaseBackup.Result.NotNeeded, DatabaseBackup.beforeUpgrade(context, SafeStitchDatabase.FILE_NAME, SafeStitchDatabase.VERSION))
        SafeStitchDatabase.create(context).apply { openHelper.readableDatabase; close() }
        assertEquals(1, backups.listFiles().orEmpty().size)
    }

    @Test
    fun ifTheCopyCannotBeMadeTheSamplesStay() = runBlocking {
        helper.createDatabase(SafeStitchDatabase.FILE_NAME, 5).apply { insertOldSamples(); insertGenuineData(); close() }
        backups.parentFile!!.mkdirs()
        backups.writeText("a file where the backup folder should go")   // makes the copy fail
        val result = DatabaseBackup.beforeUpgrade(context, SafeStitchDatabase.FILE_NAME, SafeStitchDatabase.VERSION)
        assertTrue(result.toString(), result is DatabaseBackup.Result.Failed)
        val room = SafeStitchDatabase.create(context)
        try {
            assertEquals(6, room.inspectionDao().observeCapturedInspections().first().size)
        } finally {
            room.close()
        }
        assertEquals(SafeStitchDatabase.VERSION, versionOf(context.getDatabasePath(SafeStitchDatabase.FILE_NAME)))
    }

    @Test
    fun aFreshInstallNeedsNoCopyAndHasNoCapturedRecords() = runBlocking {
        assertEquals(DatabaseBackup.Result.NotNeeded, DatabaseBackup.beforeUpgrade(context, SafeStitchDatabase.FILE_NAME, SafeStitchDatabase.VERSION))
        val room = SafeStitchDatabase.create(context)
        try {
            assertTrue(room.inspectionDao().observeCapturedInspections().first().isEmpty())
            assertTrue("Built-in checklists are seeded", room.openHelper.readableDatabase.query("SELECT COUNT(*) FROM template_questions").use { it.moveToFirst(); it.getInt(0) } > 0)
        } finally {
            room.close()
        }
        assertFalse(backups.exists())
    }

    private companion object {
        const val HELPER_DB = "sample-cleanup-test.db"
        const val SEEDED_AT = 1_794_700_800_000L   // 15 Nov 2026, when the old seeding code ran on a phone
    }
}
