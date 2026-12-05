package com.safestitch.app.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Copies the database before Room upgrades it, so an upgrade can never lose something that cannot be
 * recovered. Runs before the database is opened, so the copied files are exactly what is on the phone.
 *
 * The copy goes to the app's private storage: `files/database-backups/<name>-v<old version>-<date-time>/`.
 * It holds the database file and its `-wal` / `-shm` / `-journal` companions as they were. Nothing is ever
 * deleted here; an existing backup is never overwritten.
 */
object DatabaseBackup {
    const val DIRECTORY = "database-backups"
    private const val TAG = "SafeStitchBackup"

    sealed interface Result {
        /** No database file yet (fresh install) or it is already at the new version: nothing to protect. */
        data object NotNeeded : Result
        data class Saved(val folder: File, val fromVersion: Int) : Result
        data class Failed(val reason: String) : Result
    }

    fun beforeUpgrade(
        context: Context,
        name: String,
        targetVersion: Int,
        now: () -> Long = System::currentTimeMillis,
    ): Result {
        val database = context.getDatabasePath(name)
        if (!database.isFile || database.length() == 0L) return Result.NotNeeded
        return try {
            // The header is cheap to read but can lag behind the write-ahead log; it never shows a higher version
            // than the real one, so a header already at the target means no upgrade is coming.
            if (headerUserVersion(database) >= targetVersion) return Result.NotNeeded
            val version = SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }
            if (version <= 0 || version >= targetVersion) return Result.NotNeeded

            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(now()))
            val folder = uniqueFolder(File(context.filesDir, DIRECTORY), "${name.removeSuffix(".db")}-v$version-$stamp")
            check(folder.mkdirs()) { "Could not create $folder" }
            for (suffix in listOf("", "-wal", "-shm", "-journal")) {
                val source = File(database.path + suffix)
                if (source.isFile) source.copyTo(File(folder, source.name), overwrite = false)
            }
            // The copy must open and report the same version, or it is not a backup.
            val copied = File(folder, database.name)
            val copiedVersion = SQLiteDatabase.openDatabase(copied.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }
            check(copiedVersion == version) { "The copy reports version $copiedVersion instead of $version" }
            Log.i(TAG, "Saved a copy of database version $version in $folder before upgrading to $targetVersion.")
            Result.Saved(folder, version)
        } catch (e: Exception) {
            Log.e(TAG, "Could not back up the database before upgrading", e)
            Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** SQLite keeps `PRAGMA user_version` as a 4-byte big-endian number at offset 60 of the file header. */
    private fun headerUserVersion(file: File): Int = RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < 64) return 0
        raf.seek(60)
        raf.readInt()
    }

    private fun uniqueFolder(parent: File, base: String): File {
        var candidate = File(parent, base)
        var n = 2
        while (candidate.exists()) candidate = File(parent, "$base-${n++}")
        return candidate
    }
}
