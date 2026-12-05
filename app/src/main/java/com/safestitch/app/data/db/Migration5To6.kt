package com.safestitch.app.data.db

import android.util.Log
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v6: no table changes. Removes the three sample "captured inspection" rows that app versions up to
 * 1 Dec 2026 inserted by themselves on install or upgrade. Their photos never existed; the app showed
 * them with invented equipment details and a drawn picture.
 *
 * A row is removed only when it is certainly one of those three (see [SampleCapturedRecords.findExact]).
 * Anything that could be a person's own record stays. Nothing else in the database is touched, and no
 * photo file is deleted. The app copies the database file before this runs ([DatabaseBackup]); when that
 * copy could not be made, [cleanupAllowed] is false and nothing is removed.
 */
class Migration5To6(
    private val cleanupAllowed: Boolean = true,
    private val photoFileExists: (String) -> Boolean = { false },
) : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        if (!cleanupAllowed) {
            Log.w(TAG, "No database backup could be made, so the old sample records were left in place.")
            return
        }
        val ids = SampleCapturedRecords.findExact(db, photoFileExists)
        ids.forEach { id -> db.execSQL("DELETE FROM captured_inspections WHERE id = ?", arrayOf<Any>(id)) }
        Log.i(TAG, "Removed ${ids.size} app-generated sample captured inspection record(s).")
    }

    private companion object {
        const val TAG = "SafeStitchMigration"
    }
}

/** The three rows the old seeding code wrote into `captured_inspections`, and how to recognise them exactly. */
object SampleCapturedRecords {
    /** One sample row as the old code wrote it: the photo path, the tags, and how long before "now" its timestamp was. */
    data class Sample(val imagePath: String, val statusTags: String, val millisBeforeSeeding: Long)

    /** In the order they were inserted (consecutive ids), all in one call with one clock reading. */
    val SAMPLES: List<Sample> = listOf(
        Sample("photos/IMG_FE101_gauge_check.jpg", "PASS", 7_200_000L),
        Sample("photos/IMG_EX102_corridor_obstruction.jpg", "FAIL,FOLLOW_UP", 3_600_000L),
        Sample("photos/IMG_EL204_panel_mat.jpg", "NEEDS_REVIEW", 900_000L),
    )

    private data class Row(val id: Long, val timestamp: Long, val imagePath: String, val statusTags: String)

    /**
     * Ids of the rows that are certainly the app-generated samples. A row qualifies only if all of these hold:
     *  - its photo path is exactly one of the three relative sample paths. Photos taken in the app are always
     *    stored with a full path (`/data/user/0/…/files/photos/IMG_<time>_<random>.jpg`), so a person's own
     *    record never has one of these paths;
     *  - its tags are exactly what the sample was given (if someone changed them, a person decides instead);
     *  - no photo file exists for it on the phone;
     *  - that path appears in only one row;
     *  - together with the other qualifying rows, its id and timestamp fit one run of the old seeding code:
     *    consecutive ids in insertion order and timestamps exactly 2 h, 1 h and 15 min before one moment.
     * If any of the last two checks fails, no row is returned at all.
     */
    fun findExact(db: SupportSQLiteDatabase, photoFileExists: (String) -> Boolean = { false }): List<Long> {
        val paths: Array<Any?> = SAMPLES.map { it.imagePath }.toTypedArray()
        val rows = db.query(
            "SELECT id, timestamp, imagePath, statusTags FROM captured_inspections WHERE imagePath IN (?, ?, ?) ORDER BY id",
            paths,
        ).use { c ->
            buildList { while (c.moveToNext()) add(Row(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3))) }
        }
        if (rows.groupBy { it.imagePath }.any { it.value.size > 1 }) return emptyList()

        val matches = rows.mapNotNull { row ->
            val index = SAMPLES.indexOfFirst { it.imagePath == row.imagePath }
            val sample = SAMPLES[index]
            if (row.statusTags != sample.statusTags || photoFileExists(row.imagePath)) null else index to row
        }
        if (matches.isEmpty()) return emptyList()

        val (firstIndex, first) = matches.first()
        val seededAt = first.timestamp + SAMPLES[firstIndex].millisBeforeSeeding
        val firstId = first.id - firstIndex
        val oneSeedingRun = matches.all { (index, row) ->
            row.id == firstId + index && row.timestamp == seededAt - SAMPLES[index].millisBeforeSeeding
        }
        return if (oneSeedingRun) matches.map { it.second.id } else emptyList()
    }
}
