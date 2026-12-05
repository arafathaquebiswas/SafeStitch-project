package com.safestitch.app.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

/**
 * On-device database.
 *  - v1: checkpoints, inspections, checklist items, photos.
 *  - v2: users, factory/building/floor/area, editable questions, finding priority/due date,
 *        corrective actions, sync bookkeeping, and captured camera inspections with status tags.
 *        Existing data is converted by [Migration1To2].
 *  - v3: the same tables as the final v2. [Migration2To3] repairs phones holding an early v2 layout
 *        (v2 changed on 9–11 Nov 2026 without a version bump, which made the app close on launch).
 *  - v4: "photo required" on checklist questions and items (added automatically, default off).
 *  - v5: hazard reports from workers and their history (new tables, added automatically).
 *  - v6: no table changes. [Migration5To6] removes the three sample captured inspections that older versions
 *        created by themselves, and only when it can tell them apart from real records with certainty.
 *        The database file is copied first ([DatabaseBackup]).
 * Bump [version] and add a migration for every future entity change; schemas are exported to app/schemas.
 */
@Database(
    entities = [
        CheckpointEntity::class, InspectionEntity::class, ChecklistItemEntity::class, PhotoEntity::class,
        UserEntity::class, FactoryEntity::class, BuildingEntity::class, FloorEntity::class, AreaEntity::class,
        TemplateQuestionEntity::class, CorrectiveActionEntity::class, ActionEventEntity::class,
        Inspection::class, HazardReportEntity::class, HazardEventEntity::class,
    ],
    version = SafeStitchDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2, spec = Migration1To2::class),
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
    ],
)
@TypeConverters(StatusTagConverters::class)
abstract class SafeStitchDatabase : RoomDatabase() {
    abstract fun checkpointDao(): CheckpointDao
    abstract fun inspectionDao(): InspectionDao
    abstract fun userDao(): UserDao
    abstract fun locationDao(): LocationDao
    abstract fun templateQuestionDao(): TemplateQuestionDao
    abstract fun correctiveActionDao(): CorrectiveActionDao
    abstract fun hazardDao(): HazardDao

    /**
     * Fresh installs start with the built-in checklists only. No sample equipment, inspections or captured photos
     * are created: every record in the app is something a person entered or captured.
     */
    private object SeedOnCreate : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) = DatabaseSeed.seedQuestions(db)

        /** Equipment types added by an app update get their built-in checklist on existing phones. */
        override fun onOpen(db: SupportSQLiteDatabase) = DatabaseSeed.seedMissingTypes(db)
    }

    private object SeedQuestionsOnly : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) = DatabaseSeed.seedQuestions(db)
    }

    companion object {
        const val FILE_NAME = "safestitch.db"
        const val VERSION = 6

        /** Hand-written migrations (1 -> 2 is automatic). Tests open database files with the same list. */
        val MIGRATIONS: Array<Migration> = arrayOf(Migration2To3, Migration5To6())

        /**
         * The app's database. Before an upgrade the file is copied ([DatabaseBackup]); if that copy fails, the
         * upgrade still runs (the tables are unchanged) but the old sample records are left in place.
         */
        fun create(context: Context): SafeStitchDatabase {
            val app = context.applicationContext
            val backup = DatabaseBackup.beforeUpgrade(app, FILE_NAME, VERSION)
            val cleanup = Migration5To6(
                cleanupAllowed = backup !is DatabaseBackup.Result.Failed,
                photoFileExists = { path -> File(path).exists() || File(app.filesDir, path).exists() },
            )
            return Room.databaseBuilder(app, SafeStitchDatabase::class.java, FILE_NAME)
                .addMigrations(Migration2To3, cleanup)
                .addCallback(SeedOnCreate)
                .build()
        }

        fun inMemory(context: Context): SafeStitchDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, SafeStitchDatabase::class.java)
                .addCallback(SeedQuestionsOnly)
                .build()
    }
}
