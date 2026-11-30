package com.safestitch.app.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Version 2 -> 3: repairs phones that installed an early build of version 2.
 *
 * The version-2 layout changed three times (9–11 Nov 2026) without a version bump, so a phone can hold
 * any of these version-2 databases. Room refused to open the two older ones ("Room cannot verify the data
 * integrity") and the app closed on launch. Version 3 has exactly the final version-2 tables; this
 * migration adds whatever the phone's database is missing (columns, whole tables, indices) and fills the
 * new columns the way the app would have. Nothing is deleted. A database that already has the final
 * version-2 layout is left as it is.
 */
object Migration2To3 : Migration(2, 3) {

    /** Columns added to existing tables while version 2 was in development, defined exactly as Room expects. */
    private val ADDED_COLUMNS: List<Pair<String, String>> = listOf(
        "inspections" to "`equipmentCode` TEXT NOT NULL DEFAULT ''",
        "inspections" to "`equipmentName` TEXT NOT NULL DEFAULT ''",
        "inspections" to "`equipmentType` TEXT",
        "inspections" to "`syncConflict` TEXT",
        "inspections" to "`timestamp` INTEGER NOT NULL DEFAULT 0",
        "inspections" to "`imagePath` TEXT NOT NULL DEFAULT ''",
        "inspections" to "`statusTags` TEXT NOT NULL DEFAULT ''",
        "checklist_items" to "`responsibleName` TEXT",
        "checklist_items" to "`responsibleUserId` INTEGER",
        "photos" to "`actionId` INTEGER",
        "photos" to "`sha256` TEXT",
        "photos" to "`syncedAt` INTEGER",
        "photos" to "`syncConflict` TEXT",
        "corrective_actions" to "`responsibleName` TEXT NOT NULL DEFAULT ''",
        "corrective_actions" to "`responsibleUserId` INTEGER",
        "corrective_actions" to "`createdByName` TEXT NOT NULL DEFAULT ''",
        "corrective_actions" to "`startedByName` TEXT",
        "corrective_actions" to "`startedAt` INTEGER",
        "corrective_actions" to "`syncConflict` TEXT",
    )

    /** Tables that the earliest version-2 builds did not have. */
    private val TABLES: Map<String, String> = linkedMapOf(
        "action_events" to "CREATE TABLE IF NOT EXISTS `action_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`actionId` INTEGER NOT NULL, `fromStatus` TEXT, `toStatus` TEXT NOT NULL, `byName` TEXT NOT NULL, `byUserId` INTEGER, " +
            "`at` INTEGER NOT NULL, `note` TEXT NOT NULL DEFAULT '', FOREIGN KEY(`actionId`) REFERENCES `corrective_actions`(`id`) " +
            "ON UPDATE NO ACTION ON DELETE CASCADE )",
        "captured_inspections" to "CREATE TABLE IF NOT EXISTS `captured_inspections` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`timestamp` INTEGER NOT NULL, `imagePath` TEXT NOT NULL, `statusTags` TEXT NOT NULL DEFAULT '')",
    )

    /** Every index of the final layout; IF NOT EXISTS leaves the ones a phone already has untouched. */
    private val INDICES: List<String> = listOf(
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_checkpoints_code` ON `checkpoints` (`code`)",
        "CREATE INDEX IF NOT EXISTS `index_checkpoints_areaId` ON `checkpoints` (`areaId`)",
        "CREATE INDEX IF NOT EXISTS `index_inspections_checkpointId` ON `inspections` (`checkpointId`)",
        "CREATE INDEX IF NOT EXISTS `index_checklist_items_inspectionId` ON `checklist_items` (`inspectionId`)",
        "CREATE INDEX IF NOT EXISTS `index_photos_inspectionId` ON `photos` (`inspectionId`)",
        "CREATE INDEX IF NOT EXISTS `index_photos_actionId` ON `photos` (`actionId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_users_username` ON `users` (`username`)",
        "CREATE INDEX IF NOT EXISTS `index_buildings_factoryId` ON `buildings` (`factoryId`)",
        "CREATE INDEX IF NOT EXISTS `index_floors_buildingId` ON `floors` (`buildingId`)",
        "CREATE INDEX IF NOT EXISTS `index_areas_floorId` ON `areas` (`floorId`)",
        "CREATE INDEX IF NOT EXISTS `index_template_questions_type_position` ON `template_questions` (`type`, `position`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_corrective_actions_itemId` ON `corrective_actions` (`itemId`)",
        "CREATE INDEX IF NOT EXISTS `index_corrective_actions_inspectionId` ON `corrective_actions` (`inspectionId`)",
        "CREATE INDEX IF NOT EXISTS `index_corrective_actions_status` ON `corrective_actions` (`status`)",
        "CREATE INDEX IF NOT EXISTS `index_action_events_actionId` ON `action_events` (`actionId`)",
        "CREATE INDEX IF NOT EXISTS `index_captured_inspections_timestamp` ON `captured_inspections` (`timestamp`)",
    )

    override fun migrate(db: SupportSQLiteDatabase) {
        val createdTables = TABLES.filterKeys { !db.hasTable(it) }.onEach { (_, sql) -> db.execSQL(sql) }.keys
        val added = mutableSetOf<String>()
        ADDED_COLUMNS.forEach { (table, definition) ->
            val column = definition.substringAfter('`').substringBefore('`')
            if (column !in db.columnsOf(table)) {
                db.execSQL("ALTER TABLE `$table` ADD COLUMN $definition")
                added += "$table.$column"
            }
        }
        INDICES.forEach(db::execSQL)

        // Fill the new columns the way the app fills them for new rows.
        if ("inspections.equipmentCode" in added) {
            db.execSQL(
                "UPDATE inspections SET " +
                    "equipmentCode = COALESCE((SELECT c.code FROM checkpoints c WHERE c.id = inspections.checkpointId), ''), " +
                    "equipmentName = COALESCE((SELECT c.name FROM checkpoints c WHERE c.id = inspections.checkpointId), ''), " +
                    "equipmentType = (SELECT c.type FROM checkpoints c WHERE c.id = inspections.checkpointId)",
            )
        }
        if ("inspections.timestamp" in added) db.execSQL("UPDATE inspections SET timestamp = startedAt")
        if ("checklist_items.responsibleName" in added) {
            db.execSQL(
                "UPDATE checklist_items SET responsibleName = (SELECT i.inspectorName FROM inspections i " +
                    "WHERE i.id = checklist_items.inspectionId) WHERE result = 'FAIL' AND responsibleName IS NULL",
            )
        }
        if ("corrective_actions.createdByName" in added) {
            db.execSQL(
                "UPDATE corrective_actions SET createdByName = COALESCE((SELECT i.inspectorName FROM inspections i " +
                    "WHERE i.id = corrective_actions.inspectionId), '')",
            )
        }
        if ("corrective_actions.responsibleName" in added) {
            db.execSQL(
                "UPDATE corrective_actions SET responsibleName = COALESCE((SELECT ci.responsibleName FROM checklist_items ci " +
                    "WHERE ci.id = corrective_actions.itemId), createdByName) WHERE responsibleName = ''",
            )
        }
        if ("action_events" in createdTables) {
            db.execSQL(
                "INSERT INTO action_events (actionId, fromStatus, toStatus, byName, at, note) " +
                    "SELECT ca.id, NULL, 'OPEN', ca.createdByName, ca.createdAt, 'Created when the app was upgraded' FROM corrective_actions ca",
            )
        }
        if ("captured_inspections" in createdTables) DatabaseSeed.seedSampleCapturedInspections(db)
    }

    private fun SupportSQLiteDatabase.hasTable(name: String): Boolean =
        query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(name)).use { it.moveToFirst() }

    private fun SupportSQLiteDatabase.columnsOf(table: String): Set<String> =
        query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            buildSet { while (cursor.moveToNext()) add(cursor.getString(nameIndex)) }
        }
}
