package com.safestitch.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import org.json.JSONArray
import org.json.JSONObject
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.safestitch.app.data.db.SafeStitchDatabase
import com.safestitch.app.domain.ActionStatus
import com.safestitch.app.domain.CheckpointType
import com.safestitch.app.domain.ChecklistTemplates
import com.safestitch.app.domain.FindingDefaults
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real version-1 database FILES on the device (disposable names, never the app's safestitch.db),
 * migrated to version 2: no inspection or evidence photo may be lost.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), SafeStitchDatabase::class.java)

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @After
    fun cleanUp() {
        listOf(HELPER_DB, ROOM_DB).forEach { context.deleteDatabase(it) }
    }

    private fun SupportSQLiteDatabase.long(sql: String): Long = query(sql).use { it.moveToFirst(); it.getLong(0) }
    private fun SupportSQLiteDatabase.string(sql: String): String? = query(sql).use { it.moveToFirst(); if (it.isNull(0)) null else it.getString(0) }

    /** The same data a phone running version 1.0.0 (database v1) would have. */
    private fun createVersion1(name: String) {
        helper.createDatabase(name, 1).apply {
            execSQL("INSERT INTO checkpoints (id, code, name, area, type, createdAt) VALUES (1, 'SS-LINE-04', 'Sewing line 4', 'Floor 2', 'SEWING_LINE', 1000)")
            execSQL("INSERT INTO checkpoints (id, code, name, area, type, createdAt) VALUES (2, 'FE-12', 'Fire point 12', '', 'FIRE_SAFETY', 1000)")
            execSQL(
                "INSERT INTO inspections (id, checkpointId, inspectorName, siteName, startedAt, completedAt, generalNotes, reportFileName) " +
                    "VALUES (1, 1, 'R. Ahmed', 'Unit 3', 2000, 3000, 'All lines running', 'report1.pdf')",
            )
            execSQL(
                "INSERT INTO inspections (id, checkpointId, inspectorName, siteName, startedAt, completedAt, generalNotes, reportFileName) " +
                    "VALUES (2, 2, 'R. Ahmed', '', 4000, NULL, '', NULL)",
            )
            execSQL("INSERT INTO checklist_items (id, inspectionId, position, section, question, critical, result, note) VALUES (1, 1, 0, 'Machine safety', 'Guards fitted', 1, 'FAIL', 'Guard missing on M12')")
            execSQL("INSERT INTO checklist_items (id, inspectionId, position, section, question, critical, result, note) VALUES (2, 1, 1, 'Machine safety', 'Belts covered', 0, 'PASS', '')")
            execSQL("INSERT INTO checklist_items (id, inspectionId, position, section, question, critical, result, note) VALUES (3, 2, 0, 'Fire', 'Charged', 0, 'FAIL', 'Draft finding')")
            execSQL("INSERT INTO photos (id, inspectionId, itemId, fileName, takenAt) VALUES (1, 1, 1, 'IMG_evidence_1.jpg', 2500)")
            execSQL("INSERT INTO photos (id, inspectionId, itemId, fileName, takenAt) VALUES (2, 1, NULL, 'IMG_general_1.jpg', 2600)")
            close()
        }
    }

    @Test
    fun version1DataSurvivesAndGetsHierarchySnapshotsQuestionsAndActions() {
        createVersion1(HELPER_DB)
        val db = helper.runMigrationsAndValidate(HELPER_DB, 2, true)

        // Existing rows are all still there, unchanged where it matters.
        assertEquals(2, db.long("SELECT COUNT(*) FROM checkpoints"))
        assertEquals(2, db.long("SELECT COUNT(*) FROM inspections"))
        assertEquals(3, db.long("SELECT COUNT(*) FROM checklist_items"))
        assertEquals(2, db.long("SELECT COUNT(*) FROM photos"))
        assertEquals("IMG_evidence_1.jpg", db.string("SELECT fileName FROM photos WHERE id = 1"))
        assertEquals(1, db.long("SELECT itemId FROM photos WHERE id = 1"))
        assertEquals("report1.pdf", db.string("SELECT reportFileName FROM inspections WHERE id = 1"))
        assertEquals("All lines running", db.string("SELECT generalNotes FROM inspections WHERE id = 1"))
        assertEquals("Guard missing on M12", db.string("SELECT note FROM checklist_items WHERE id = 1"))
        assertEquals(3000, db.long("SELECT updatedAt FROM inspections WHERE id = 1"))

        // Equipment snapshot and legacy types are kept exactly.
        assertEquals("SS-LINE-04", db.string("SELECT equipmentCode FROM inspections WHERE id = 1"))
        assertEquals("Sewing line 4", db.string("SELECT equipmentName FROM inspections WHERE id = 1"))
        assertEquals("SEWING_LINE", db.string("SELECT equipmentType FROM inspections WHERE id = 1"))
        assertEquals("FIRE_SAFETY", db.string("SELECT type FROM checkpoints WHERE id = 2"))

        // Free-text areas became a hierarchy and the equipment points at it.
        assertEquals("My factory", db.string("SELECT name FROM factories"))
        assertEquals("Floor 2", db.string("SELECT a.name FROM checkpoints c JOIN areas a ON a.id = c.areaId WHERE c.id = 1"))
        assertEquals("General area", db.string("SELECT a.name FROM checkpoints c JOIN areas a ON a.id = c.areaId WHERE c.id = 2"))

        // Editable questions were seeded for every type (current + earlier ones).
        val expectedQuestions = CheckpointType.entries.sumOf { ChecklistTemplates.forType(it).size }.toLong()
        assertEquals(expectedQuestions, db.long("SELECT COUNT(*) FROM template_questions"))

        // Failed items got priority, due date and a responsible person; only the SUBMITTED one got an action + event.
        assertEquals("CRITICAL", db.string("SELECT priority FROM checklist_items WHERE id = 1"))
        assertEquals(3000 + FindingDefaults.DAY_MILLIS, db.long("SELECT dueAt FROM checklist_items WHERE id = 1"))
        assertEquals("R. Ahmed", db.string("SELECT responsibleName FROM checklist_items WHERE id = 1"))
        assertEquals("MEDIUM", db.string("SELECT priority FROM checklist_items WHERE id = 3"))
        assertEquals(1, db.long("SELECT COUNT(*) FROM corrective_actions"))
        assertEquals("OPEN", db.string("SELECT status FROM corrective_actions"))
        assertEquals("R. Ahmed", db.string("SELECT responsibleName FROM corrective_actions"))
        assertEquals(1, db.long("SELECT COUNT(*) FROM action_events"))
        assertEquals("OPEN", db.string("SELECT toStatus FROM action_events"))
        assertEquals(0, db.long("SELECT COUNT(*) FROM captured_inspections")) // no invented sample rows
        db.close()
    }

    @Test
    fun upgradedFileOpensThroughTheAppsRoomDatabaseWithInspectionAndEvidenceIntact() = runBlocking {
        createVersion1(ROOM_DB)
        helper.closeWhenFinished(Room.databaseBuilder(context, SafeStitchDatabase::class.java, ROOM_DB)
            .addMigrations(*SafeStitchDatabase.MIGRATIONS).build().also { roomDb ->
            val details = roomDb.inspectionDao().get(1)
            assertNotNull(details)
            details!!
            assertEquals("Sewing line 4", details.equipmentName)
            assertEquals(2, details.photos.size)
            assertEquals(listOf("IMG_evidence_1.jpg", "IMG_general_1.jpg"), details.sortedPhotos.map { it.fileName })
            assertEquals(1, details.actions.size)
            val row = roomDb.correctiveActionDao().observeRows().first().single()
            assertEquals(ActionStatus.OPEN, row.action.status)
            assertEquals("Guard missing on M12", row.action.description)
            assertEquals(1, roomDb.correctiveActionDao().observeEvents(row.action.id).first().size)
            // The draft keeps its unanswered/failed items and stays a draft.
            assertEquals(null, roomDb.inspectionDao().get(2)!!.inspection.completedAt)
            assertEquals(0, roomDb.inspectionDao().observeCapturedInspections().first().size) // no invented sample rows
        })
    }

    /**
     * A database exactly as an early version-2 build left it on a phone: built from that build's exported
     * schema (copied from git history into the test assets), stamped version 2 with its own identity hash.
     * Before version 3 the app refused to open these and closed on launch.
     */
    private fun createLegacyVersion2(name: String, schemaAsset: String) {
        val schema = InstrumentationRegistry.getInstrumentation().context.assets.open(schemaAsset).bufferedReader().use { it.readText() }
            .let { JSONObject(it).getJSONObject("database") }
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: JSONArray()
                for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            // Columns every version-2 layout has.
            db.execSQL("INSERT INTO users (id, username, displayName, role, passwordHash, active, createdAt) VALUES (1, 'rina', 'Rina Akter', 'INSPECTOR', 'x', 1, 1000)")
            db.execSQL("INSERT INTO checkpoints (id, code, name, area, type, createdAt) VALUES (1, 'FE-12', 'Extinguisher 12', 'Stair B', 'FIRE_EXTINGUISHER', 1000)")
            db.execSQL(
                "INSERT INTO inspections (id, checkpointId, inspectorName, siteName, startedAt, completedAt, generalNotes, reportFileName, inspectorUserId, updatedAt) " +
                    "VALUES (1, 1, 'Rina Akter', 'Unit 3', 2000, 3000, 'Checked', 'report1.pdf', 1, 3000)",
            )
            db.execSQL(
                "INSERT INTO checklist_items (id, inspectionId, position, section, question, critical, result, note, priority, dueAt) " +
                    "VALUES (1, 1, 0, 'Fire', 'Gauge in the green', 1, 'FAIL', 'Gauge in red', 'CRITICAL', 90000)",
            )
            db.execSQL("INSERT INTO photos (id, inspectionId, itemId, fileName, takenAt) VALUES (1, 1, 1, 'IMG_evidence_1.jpg', 2500)")
            db.execSQL(
                "INSERT INTO corrective_actions (id, inspectionId, itemId, description, priority, dueAt, status, createdAt, updatedAt) " +
                    "VALUES (1, 1, 1, 'Gauge in red', 'CRITICAL', 90000, 'OPEN', 3000, 3000)",
            )
            db.version = 2
        }
    }

    @Test
    fun earliestVersion2PhoneDatabaseIsRepairedWithoutLosingData() {
        createLegacyVersion2(HELPER_DB, LEGACY_FE04F3EC)
        val db = helper.runMigrationsAndValidate(HELPER_DB, 3, true, *SafeStitchDatabase.MIGRATIONS)

        assertEquals("report1.pdf", db.string("SELECT reportFileName FROM inspections WHERE id = 1"))
        assertEquals("Checked", db.string("SELECT generalNotes FROM inspections WHERE id = 1"))
        assertEquals("IMG_evidence_1.jpg", db.string("SELECT fileName FROM photos WHERE id = 1"))
        assertEquals("Gauge in red", db.string("SELECT description FROM corrective_actions WHERE id = 1"))
        // New columns are filled the way the app fills them.
        assertEquals("FE-12", db.string("SELECT equipmentCode FROM inspections WHERE id = 1"))
        assertEquals("Extinguisher 12", db.string("SELECT equipmentName FROM inspections WHERE id = 1"))
        assertEquals("FIRE_EXTINGUISHER", db.string("SELECT equipmentType FROM inspections WHERE id = 1"))
        assertEquals(2000, db.long("SELECT timestamp FROM inspections WHERE id = 1"))
        assertEquals("Rina Akter", db.string("SELECT responsibleName FROM checklist_items WHERE id = 1"))
        assertEquals("Rina Akter", db.string("SELECT createdByName FROM corrective_actions WHERE id = 1"))
        assertEquals("Rina Akter", db.string("SELECT responsibleName FROM corrective_actions WHERE id = 1"))
        // Tables that build did not have now exist (the action got its "created" history entry).
        assertEquals(1, db.long("SELECT COUNT(*) FROM action_events WHERE actionId = 1"))
        assertEquals(0, db.long("SELECT COUNT(*) FROM captured_inspections")) // no invented sample rows
        db.close()
    }

    @Test
    fun nov9Version2PhoneDatabaseThatCrashedTheAppIsRepaired() {
        createLegacyVersion2(HELPER_DB, LEGACY_5DE8D7C2)
        val db = helper.runMigrationsAndValidate(HELPER_DB, 3, true, *SafeStitchDatabase.MIGRATIONS)

        assertEquals(2000, db.long("SELECT timestamp FROM inspections WHERE id = 1"))
        assertEquals("", db.string("SELECT statusTags FROM inspections WHERE id = 1"))
        assertEquals("Gauge in red", db.string("SELECT description FROM corrective_actions WHERE id = 1"))
        // action_events already existed in this layout: nothing is invented.
        assertEquals(0, db.long("SELECT COUNT(*) FROM action_events"))
        assertEquals(0, db.long("SELECT COUNT(*) FROM captured_inspections")) // no invented sample rows
        db.close()
    }

    @Test
    fun finalVersion2DatabaseIsLeftAsItIs() {
        helper.createDatabase(HELPER_DB, 2).apply {
            execSQL("INSERT INTO captured_inspections (id, timestamp, imagePath, statusTags) VALUES (1, 5000, 'photos/a.jpg', 'PASS')")
            close()
        }
        val db = helper.runMigrationsAndValidate(HELPER_DB, 3, true, *SafeStitchDatabase.MIGRATIONS)
        assertEquals(1, db.long("SELECT COUNT(*) FROM captured_inspections"))
        assertEquals("PASS", db.string("SELECT statusTags FROM captured_inspections WHERE id = 1"))
        db.close()
    }

    @Test
    fun version3GetsPhotoRequiredSwitchedOffForExistingQuestionsAndItems() {
        helper.createDatabase(HELPER_DB, 3).apply {
            execSQL("INSERT INTO template_questions (id, type, position, section, question, critical, active) VALUES (1, 'BOILER', 0, 'Valves', 'Safety valve tested', 1, 1)")
            close()
        }
        val db = helper.runMigrationsAndValidate(HELPER_DB, 4, true, *SafeStitchDatabase.MIGRATIONS)
        assertEquals("Safety valve tested", db.string("SELECT question FROM template_questions WHERE id = 1"))
        assertEquals(0, db.long("SELECT photoRequired FROM template_questions WHERE id = 1"))
        db.close()
    }

    @Test
    fun version4GetsEmptyHazardReportTablesAndKeepsItsData() {
        helper.createDatabase(HELPER_DB, 4).apply {
            execSQL("INSERT INTO checkpoints (id, code, name, area, type, createdAt) VALUES (1, 'EX-3', 'Exit 3', '', 'EMERGENCY_EXIT', 1000)")
            close()
        }
        val db = helper.runMigrationsAndValidate(HELPER_DB, 5, true, *SafeStitchDatabase.MIGRATIONS)
        assertEquals("Exit 3", db.string("SELECT name FROM checkpoints WHERE id = 1"))
        assertEquals(0, db.long("SELECT COUNT(*) FROM hazard_reports"))
        assertEquals(0, db.long("SELECT COUNT(*) FROM hazard_events"))
        db.close()
    }

    @Test
    fun version5LosesOnlyTheThreeOldSampleCapturedRecords() {
        val seededAt = 1_794_700_800_000L
        helper.createDatabase(HELPER_DB, 5).apply {
            execSQL("INSERT INTO checkpoints (id, code, name, area, type, createdAt) VALUES (1, 'FE-101', 'Extinguisher by door', '', 'FIRE_EXTINGUISHER', 1000)")
            execSQL("INSERT INTO captured_inspections (id, timestamp, imagePath, statusTags) VALUES (1, ${seededAt - 7_200_000}, 'photos/IMG_FE101_gauge_check.jpg', 'PASS')")
            execSQL("INSERT INTO captured_inspections (id, timestamp, imagePath, statusTags) VALUES (2, ${seededAt - 3_600_000}, 'photos/IMG_EX102_corridor_obstruction.jpg', 'FAIL,FOLLOW_UP')")
            execSQL("INSERT INTO captured_inspections (id, timestamp, imagePath, statusTags) VALUES (3, ${seededAt - 900_000}, 'photos/IMG_EL204_panel_mat.jpg', 'NEEDS_REVIEW')")
            execSQL("INSERT INTO captured_inspections (id, timestamp, imagePath, statusTags) VALUES (4, $seededAt, '/data/user/0/com.safestitch.inspection/files/photos/IMG_1794700800000_aa11bb22.jpg', 'PASS')")
            close()
        }
        val db = helper.runMigrationsAndValidate(HELPER_DB, 6, true, *SafeStitchDatabase.MIGRATIONS)
        assertEquals(1, db.long("SELECT COUNT(*) FROM captured_inspections"))
        assertEquals(4, db.long("SELECT id FROM captured_inspections"))
        assertEquals("Extinguisher by door", db.string("SELECT name FROM checkpoints WHERE id = 1"))
        db.close()
    }

    @Test
    fun repairedPhoneDatabaseOpensThroughTheAppsRoomDatabase() = runBlocking {
        createLegacyVersion2(ROOM_DB, LEGACY_5DE8D7C2)
        helper.closeWhenFinished(Room.databaseBuilder(context, SafeStitchDatabase::class.java, ROOM_DB)
            .addMigrations(*SafeStitchDatabase.MIGRATIONS).build().also { roomDb ->
                val details = roomDb.inspectionDao().get(1)
                assertNotNull(details)
                assertEquals(1, details!!.photos.size)
                assertEquals(1, details.actions.size)
                assertEquals(0, roomDb.inspectionDao().observeCapturedInspections().first().size) // no invented sample rows
            })
    }

    private companion object {
        const val HELPER_DB = "disposable-migration-test.db"
        const val ROOM_DB = "disposable-upgrade-test.db"
        const val LEGACY_FE04F3EC = "legacy-v2/v2-2026-11-09-fe04f3ec.json"
        const val LEGACY_5DE8D7C2 = "legacy-v2/v2-2026-11-09-5de8d7c2.json"
    }
}
