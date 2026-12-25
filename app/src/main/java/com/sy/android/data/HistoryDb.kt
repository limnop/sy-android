package com.sy.android.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

enum class Direction(val value: String) {
    UP("up"),
    DOWN("down");

    companion object {
        fun from(s: String): Direction = if (s == "up") UP else DOWN
    }
}

data class HistoryRecord(
    val id: String,
    val createdMs: Long,
    val direction: Direction,
    val source: String,
    val kind: String,
    val primaryMime: String,
    val preview: String,
    val totalBytes: Long,
    val sha256: String,
    val localUri: String?,
    val localDisplayPath: String?,
    val inlineText: String?,
)

class HistoryDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "history.db", null, 1) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.rawQuery("PRAGMA busy_timeout = 5000", null).close()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS items (
                id TEXT PRIMARY KEY,
                created_ms INTEGER NOT NULL,
                direction TEXT NOT NULL,
                source TEXT NOT NULL,
                kind TEXT NOT NULL,
                primary_mime TEXT NOT NULL,
                preview TEXT NOT NULL,
                total_bytes INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                local_uri TEXT,
                local_display_path TEXT,
                inline_text TEXT
            );
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_created ON items(created_ms DESC);")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun insert(record: HistoryRecord, maxItems: Int = 500) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("id", record.id)
            put("created_ms", record.createdMs)
            put("direction", record.direction.value)
            put("source", record.source)
            put("kind", record.kind)
            put("primary_mime", record.primaryMime)
            put("preview", record.preview)
            put("total_bytes", record.totalBytes)
            put("sha256", record.sha256)
            put("local_uri", record.localUri)
            put("local_display_path", record.localDisplayPath)
            put("inline_text", record.inlineText)
        }
        db.insertWithOnConflict("items", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        if (maxItems > 0) {
            db.execSQL(
                """
                DELETE FROM items WHERE id NOT IN (
                    SELECT id FROM items ORDER BY created_ms DESC LIMIT ?
                )
                """.trimIndent(),
                arrayOf(maxItems.toString())
            )
        }
    }

    /**
     * Lightweight list for UI display: omits potentially large `inline_text` (up to 64 KiB/row).
     * Call [getInlineText] on demand when copying a text item.
     */
    fun listMetadata(limit: Int = 100): List<HistoryRecord> {
        val out = ArrayList<HistoryRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, created_ms, direction, source, kind, primary_mime, preview,
                   total_bytes, sha256, local_uri, local_display_path
            FROM items ORDER BY created_ms DESC LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readRecord(c, includeInlineText = false))
            }
        }
        return out
    }

    fun getInlineText(id: String): String? {
        readableDatabase.rawQuery(
            "SELECT inline_text FROM items WHERE id = ? LIMIT 1",
            arrayOf(id)
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    /**
     * SQL-filtered lookup for deduplication/reuse, avoiding loading all 500 rows
     * and megabytes of `inline_text` on every clipboard event.
     */
    fun findReuseCandidates(
        totalBytes: Long,
        isFile: Boolean,
        primaryMime: String,
        requireSavedFile: Boolean,
    ): List<HistoryRecord> {
        val where = StringBuilder("total_bytes = ?")
        val args = ArrayList<String>(4)
        args.add(totalBytes.toString())
        if (isFile) {
            where.append(" AND kind = 'file'")
        } else {
            where.append(" AND kind != 'file' AND primary_mime = ?")
            args.add(primaryMime)
        }
        if (requireSavedFile) {
            where.append(" AND local_display_path IS NOT NULL")
        }
        val out = ArrayList<HistoryRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, created_ms, direction, source, kind, primary_mime, preview,
                   total_bytes, sha256, local_uri, local_display_path, inline_text
            FROM items WHERE $where ORDER BY created_ms DESC
            """.trimIndent(),
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readRecord(c, includeInlineText = true))
            }
        }
        return out
    }

    private fun readRecord(c: Cursor, includeInlineText: Boolean): HistoryRecord = HistoryRecord(
        id = c.getString(0),
        createdMs = c.getLong(1),
        direction = Direction.from(c.getString(2)),
        source = c.getString(3),
        kind = c.getString(4),
        primaryMime = c.getString(5),
        preview = c.getString(6),
        totalBytes = c.getLong(7),
        sha256 = c.getString(8),
        localUri = c.getString(9),
        localDisplayPath = c.getString(10),
        inlineText = if (includeInlineText) c.getString(11) else null,
    )

    fun promote(id: String, time: Long) {
        writableDatabase.execSQL(
            "UPDATE items SET created_ms=max(?,(SELECT max(created_ms)+1 FROM items)) WHERE id=?",
            arrayOf<Any>(time, id)
        )
    }

    fun delete(id: String) {
        writableDatabase.delete("items", "id = ?", arrayOf(id))
    }

    companion object {
        @Volatile
        private var instance: HistoryDb? = null

        fun get(context: Context): HistoryDb =
            instance ?: synchronized(this) {
                instance ?: HistoryDb(context.applicationContext).also { instance = it }
            }
    }
}
