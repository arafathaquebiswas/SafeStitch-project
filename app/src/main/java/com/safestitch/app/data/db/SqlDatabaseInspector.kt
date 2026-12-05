package com.safestitch.app.data.db

import android.database.sqlite.SQLiteDatabase
import java.util.Locale

data class SqlTableStat(
    val tableName: String,
    val rowCount: Long,
    val columns: List<String>,
    val createSql: String,
)

data class SqlPresetQuery(
    val id: String,
    val title: String,
    val sql: String,
)

data class SqlQueryResult(
    val sql: String,
    val columns: List<String>,
    val rows: List<List<String>>,
    val executionTimeMs: Long,
    val error: String? = null,
) {
    val isSuccess: Boolean
        get() = error == null
}

/**
 * Inspects the on-device SQLite / Room database ([SafeStitchDatabase]): live table statistics, column
 * schemas and read-only SQL queries.
 *
 * Read-only is enforced by SQLite itself, not by the text check alone: every query runs on a separate
 * connection opened with [SQLiteDatabase.OPEN_READONLY] and `PRAGMA query_only = 1`, so any statement that
 * would change the file fails inside SQLite. [isReadOnlySql] is an extra first check that gives a clear
 * message and also refuses statements that a read-only connection would still run (such as `VACUUM INTO`,
 * which writes a copy of the database to another file).
 */
object SqlDatabaseInspector {

    /**
     * Opens the database file at [path] on a new connection that cannot write, runs [block] on it and
     * closes it. The app's own Room connection is not used, so nothing typed here can change the data.
     */
    fun <T> readOnly(path: String, block: (SQLiteDatabase) -> T): T {
        val db = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            db.rawQuery("PRAGMA query_only = 1", null).use { it.moveToFirst() }
            check(db.isReadOnly) { "The inspector connection is not read-only." }
            return block(db)
        } finally {
            db.close()
        }
    }

    val PRESET_QUERIES: List<SqlPresetQuery> = listOf(
        SqlPresetQuery(
            id = "equipment_summary",
            title = "Equipment & Inspections",
            sql = "SELECT c.code, c.name, c.type, COUNT(i.id) AS inspections " +
                "FROM checkpoints c LEFT JOIN inspections i ON i.checkpointId = c.id " +
                "GROUP BY c.id ORDER BY c.code",
        ),
        SqlPresetQuery(
            id = "captured_photos",
            title = "Captured Photos",
            sql = "SELECT id, timestamp, imagePath, statusTags FROM captured_inspections ORDER BY timestamp DESC",
        ),
        SqlPresetQuery(
            id = "open_actions",
            title = "Corrective Actions",
            sql = "SELECT id, priority, status, responsibleName, description FROM corrective_actions ORDER BY dueAt ASC",
        ),
        SqlPresetQuery(
            id = "locations",
            title = "Factory Locations",
            sql = "SELECT fa.name AS factory, b.name AS building, f.name AS floor, a.name AS area " +
                "FROM areas a JOIN floors f ON a.floorId = f.id " +
                "JOIN buildings b ON f.buildingId = b.id " +
                "JOIN factories fa ON b.factoryId = fa.id " +
                "ORDER BY fa.name, b.name, f.name, a.name",
        ),
    )

    private val INTERNAL_TABLES = setOf(
        "android_metadata",
        "sqlite_sequence",
        "room_master_table",
    )

    /**
     * Returns all user tables in the SQLite database ordered alphabetically, with live row counts and column names.
     */
    fun inspectTables(db: SQLiteDatabase): List<SqlTableStat> {
        val tableEntries = mutableListOf<Pair<String, String>>()
        db.rawQuery(
            "SELECT name, sql FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name COLLATE NOCASE",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0).orEmpty()
                val createSql = cursor.getString(1).orEmpty()
                if (name.isNotBlank() && name !in INTERNAL_TABLES) {
                    tableEntries.add(name to createSql)
                }
            }
        }

        return tableEntries.map { (tableName, createSql) ->
            val safeIdent = quoteIdentifier(tableName)
            val count = db.rawQuery("SELECT COUNT(*) FROM $safeIdent", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            }
            val columns = mutableListOf<String>()
            db.rawQuery("PRAGMA table_info($safeIdent)", null).use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                val typeIdx = cursor.getColumnIndex("type")
                while (cursor.moveToNext()) {
                    val colName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val colType = if (typeIdx >= 0) cursor.getString(typeIdx).orEmpty() else ""
                    if (colName.isNotBlank()) {
                        columns.add(if (colType.isNotBlank()) "$colName ($colType)" else colName)
                    }
                }
            }
            SqlTableStat(
                tableName = tableName,
                rowCount = count,
                columns = columns,
                createSql = createSql,
            )
        }
    }

    /**
     * Executes a read-only SQL query (`SELECT`, `WITH`, `EXPLAIN` or an allowed `PRAGMA`) against [db] and
     * returns up to [maxRows] rows. [db] must come from [readOnly].
     */
    fun executeReadOnlyQuery(
        db: SQLiteDatabase,
        rawSql: String,
        maxRows: Int = 100,
    ): SqlQueryResult {
        val startNs = System.nanoTime()
        val trimmed = rawSql.trim().trimEnd(';').trim()
        if (trimmed.isEmpty()) {
            return SqlQueryResult(
                sql = rawSql,
                columns = emptyList(),
                rows = emptyList(),
                executionTimeMs = 0L,
                error = "Enter a SQL SELECT query.",
            )
        }

        if (!isReadOnlySql(trimmed)) {
            return SqlQueryResult(
                sql = trimmed,
                columns = emptyList(),
                rows = emptyList(),
                executionTimeMs = 0L,
                error = "Only one read-only SELECT, WITH … SELECT, EXPLAIN or listed PRAGMA query is allowed. " +
                    "The inspector cannot change the database.",
            )
        }
        if (!db.isReadOnly) {
            return SqlQueryResult(
                sql = trimmed,
                columns = emptyList(),
                rows = emptyList(),
                executionTimeMs = 0L,
                error = "The inspector only runs queries on a read-only connection.",
            )
        }

        return try {
            db.rawQuery(trimmed, null).use { cursor ->
                val cols = cursor.columnNames?.toList().orEmpty()
                val rows = mutableListOf<List<String>>()
                while (cursor.moveToNext() && rows.size < maxRows) {
                    val row = List(cols.size) { idx ->
                        when (cursor.getType(idx)) {
                            android.database.Cursor.FIELD_TYPE_NULL -> "NULL"
                            android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(idx).toString()
                            android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(idx).toString()
                            android.database.Cursor.FIELD_TYPE_BLOB -> "<BLOB ${cursor.getBlob(idx)?.size ?: 0}B>"
                            else -> cursor.getString(idx) ?: "NULL"
                        }
                    }
                    rows.add(row)
                }
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                SqlQueryResult(
                    sql = trimmed,
                    columns = cols,
                    rows = rows,
                    executionTimeMs = elapsedMs,
                    error = null,
                )
            }
        } catch (e: Exception) {
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            SqlQueryResult(
                sql = trimmed,
                columns = emptyList(),
                rows = emptyList(),
                executionTimeMs = elapsedMs,
                error = e.message ?: "SQL execution failed.",
            )
        }
    }

    // Words that only appear in statements that change a database, matched as whole words in any case.
    // (REPLACE is left out so the read-only replace() function works; REPLACE INTO does not start with SELECT.)
    private val WRITE_WORDS = Regex(
        "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|CREATE|UPSERT|TRUNCATE|ATTACH|DETACH|VACUUM|REINDEX|ANALYZE|SAVEPOINT|RELEASE|BEGIN|COMMIT|ROLLBACK)\\b",
        RegexOption.IGNORE_CASE,
    )

    // PRAGMA forms that only report: a name alone, or a name with one table or index name. Never "=".
    private val PRAGMA_FORM = Regex("^PRAGMA\\s+([A-Za-z_]+)\\s*(?:\\(\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*\\))?$", RegexOption.IGNORE_CASE)
    private val REPORTING_PRAGMAS = setOf(
        "user_version", "schema_version", "journal_mode", "page_count", "page_size", "freelist_count", "encoding",
        "foreign_keys", "database_list", "table_list", "compile_options", "integrity_check", "quick_check", "foreign_key_check",
    )
    private val TABLE_PRAGMAS = setOf("table_info", "table_xinfo", "index_list", "index_info", "index_xinfo", "foreign_key_list")

    /**
     * Checks whether [sql] is a single read-only `SELECT`, `WITH … SELECT`, `EXPLAIN` or reporting `PRAGMA`.
     * This is a first check only; [readOnly] is what makes writes impossible.
     */
    fun isReadOnlySql(sql: String): Boolean {
        val cleaned = sql.trim().trimEnd(';').trim()
        if (cleaned.isEmpty() || cleaned.contains(';')) return false
        val upper = cleaned.uppercase(Locale.ROOT)
        if (upper.startsWith("PRAGMA")) {
            val match = PRAGMA_FORM.matchEntire(cleaned) ?: return false
            val name = match.groupValues[1].lowercase(Locale.ROOT)
            val argument = match.groupValues[2]
            return if (argument.isEmpty()) name in REPORTING_PRAGMAS else name in TABLE_PRAGMAS
        }
        if (!Regex("^(SELECT|WITH|EXPLAIN)\\b").containsMatchIn(upper)) return false
        return !WRITE_WORDS.containsMatchIn(cleaned)
    }

    private fun quoteIdentifier(ident: String): String =
        "\"" + ident.replace("\"", "\"\"") + "\""
}
