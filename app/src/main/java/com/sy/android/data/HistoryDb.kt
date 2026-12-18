package com.sy.android.data

import android.content.ContentValues
import android.content.Context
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

class HistoryDb(context: Context) : SQLiteOpenHelper(context, "history.db", null, 1) {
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

    fun list(limit: Int = 100): List<HistoryRecord> {
        val out = ArrayList<HistoryRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, created_ms, direction, source, kind, primary_mime, preview,
                   total_bytes, sha256, local_uri, local_display_path, inline_text
            FROM items ORDER BY created_ms DESC LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    HistoryRecord(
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
                        inlineText = c.getString(11),
                    )
                )
            }
        }
        return out
    }

    fun promote(id: String, time: Long) {
        writableDatabase.execSQL(
            "UPDATE items SET created_ms=max(?,(SELECT max(created_ms)+1 FROM items)) WHERE id=?",
            arrayOf(time, id)
        )
    }

    fun delete(id: String) {
        writableDatabase.delete("items", "id = ?", arrayOf(id))
    }
}
