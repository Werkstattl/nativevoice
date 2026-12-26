package com.werkstattl.nativevoice.preferences

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.werkstattl.nativevoice.model.TTSLanguage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

internal data class Reading(
    val text: String,
    val language: TTSLanguage,
    val voice: String,
    val speed: Float
)

internal data class ReadingItem(
    val id: Long,
    val preview: String,
    val language: TTSLanguage,
    val voice: String,
    val speed: Float,
    val lastRead: Long?,
    val favorite: Boolean
)

internal data class LibraryState(
    val enabled: Boolean,
    val items: List<ReadingItem>
)

/**
 * History and favorites share one copy of each text. A null last_read keeps a favorite
 * outside history, including after clearing it. Only load full texts for explicit opens.
 * This database, including its journal, stays outside Android backup and device transfer.
 */
internal class ReadingLibrary(context: Context, name: String = "readings.db") : SQLiteOpenHelper(
    context.applicationContext, File(context.noBackupFilesDir, name).absolutePath, null, 1
) {
    private val changes = MutableStateFlow(0L)
    val state = changes.map { snapshot() }.flowOn(Dispatchers.IO)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE settings (enabled INTEGER NOT NULL)")
        db.execSQL("INSERT INTO settings VALUES (1)")
        db.execSQL(
            """CREATE TABLE readings (
                id INTEGER PRIMARY KEY AUTOINCREMENT, body TEXT NOT NULL,
                language TEXT NOT NULL, voice TEXT NOT NULL, speed REAL NOT NULL,
                last_read INTEGER, favorite INTEGER NOT NULL DEFAULT 0
            )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun SQLiteDatabase.enabled() =
        rawQuery("SELECT enabled FROM settings", null).use { it.moveToFirst() && it.getInt(0) == 1 }

    private fun snapshot(): LibraryState {
        val db = readableDatabase
        val items = db.rawQuery(
            """SELECT id, substr(body, 1, 200), language, voice, speed, last_read, favorite
               FROM readings ORDER BY last_read DESC, id DESC""", null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val language = TTSLanguage.restore(cursor.getString(2))
                    add(ReadingItem(
                        cursor.getLong(0), cursor.getString(1), language,
                        language.restoreVoice(cursor.getString(3)), cursor.getFloat(4),
                        if (cursor.isNull(5)) null else cursor.getLong(5), cursor.getInt(6) == 1
                    ))
                }
            }
        }
        return LibraryState(db.enabled(), items)
    }

    suspend fun open(id: Long): Reading? = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery(
            "SELECT body, language, voice, speed FROM readings WHERE id = ?", arrayOf(id.toString())
        ).use {
            if (!it.moveToFirst()) return@withContext null
            val language = TTSLanguage.restore(it.getString(1))
            Reading(it.getString(0), language, language.restoreVoice(it.getString(2)), it.getFloat(3))
        }
    }

    suspend fun isFavorite(text: String): Boolean = withContext(Dispatchers.IO) {
        text.isNotBlank() && readableDatabase.rawQuery(
            "SELECT 1 FROM readings WHERE favorite = 1 AND body = ? LIMIT 1", arrayOf(text)
        ).use { it.moveToFirst() }
    }

    private suspend fun write(block: SQLiteDatabase.() -> Unit) = withContext(Dispatchers.IO) {
        writableDatabase.transaction { block() }
        changes.update { it + 1 }
    }

    suspend fun setEnabled(enabled: Boolean) = write {
        execSQL("UPDATE settings SET enabled = ?", arrayOf(if (enabled) 1 else 0))
    }

    suspend fun record(reading: Reading) = write {
        if (!enabled() || reading.text.isBlank()) return@write
        val values = reading.values().apply { put("last_read", System.currentTimeMillis()) }
        if (update("readings", values, "body = ?", arrayOf(reading.text)) == 0) {
            insertOrThrow("readings", null, values)
        }
        execSQL(
            """UPDATE readings SET last_read = NULL WHERE id IN
               (SELECT id FROM readings WHERE last_read IS NOT NULL
                ORDER BY last_read DESC, id DESC LIMIT -1 OFFSET $HISTORY_LIMIT)"""
        )
        prune()
    }

    /** Adjust a completed reading without creating history or changing its order. */
    suspend fun updateSpeed(text: String, speed: Float) = write {
        if (enabled()) {
            val values = ContentValues().apply { put("speed", speed) }
            update("readings", values, "body = ? AND last_read IS NOT NULL", arrayOf(text))
        }
    }

    suspend fun toggleFavorite(reading: Reading) = write {
        if (reading.text.isBlank()) return@write
        val id = rawQuery("SELECT id FROM readings WHERE body = ?", arrayOf(reading.text))
            .use { if (it.moveToFirst()) it.getLong(0) else null }
        if (id == null) {
            insertOrThrow("readings", null, reading.values().apply { put("favorite", 1) })
        } else {
            flipStar(id)
        }
    }

    suspend fun toggleFavorite(id: Long) = write { flipStar(id) }

    private fun SQLiteDatabase.flipStar(id: Long) {
        execSQL("UPDATE readings SET favorite = 1 - favorite WHERE id = ?", arrayOf(id))
        prune()
    }

    suspend fun removeFromHistory(id: Long) = write {
        execSQL("UPDATE readings SET last_read = NULL WHERE id = ?", arrayOf(id))
        prune()
    }

    suspend fun clearHistory() = write {
        execSQL("UPDATE readings SET last_read = NULL")
        prune()
    }

    private fun SQLiteDatabase.prune() =
        execSQL("DELETE FROM readings WHERE last_read IS NULL AND favorite = 0")

    private fun Reading.values() = ContentValues().apply {
        put("body", text)
        put("language", language.code)
        put("voice", voice)
        put("speed", speed)
    }

    companion object {
        const val HISTORY_LIMIT = 30
    }
}
