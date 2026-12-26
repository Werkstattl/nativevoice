package com.werkstattl.nativevoice.preferences

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.model.TTSLanguage
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingLibraryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "test-readings-${System.nanoTime()}.db"
    private val file = File(context.noBackupFilesDir, name)
    private var library = ReadingLibrary(context, name)
    private val sample = Reading("Heute scheint die Sonne.", TTSLanguage.GERMAN, "Paul", 1.25f)

    @After
    fun cleanup() {
        library.close()
        SQLiteDatabase.deleteDatabase(file)
    }

    @Test
    fun duplicateReadsKeepOneFavoriteAndTheLastSuccessfulSettings() = runBlocking {
        library.record(sample)
        library.toggleFavorite(sample)
        val changed = sample.copy(voice = "Anna", speed = 0.75f)
        library.record(changed)
        assertTrue(file.isFile)
        library.close()
        library = ReadingLibrary(context, name)
        val item = library.state.first().items.single()
        assertTrue(item.favorite)
        assertEquals(changed, library.open(item.id))
        assertTrue(library.isFavorite(changed.text))
        assertFalse(library.isFavorite(changed.text.lowercase()))
    }

    @Test
    fun clearingOrDisablingHistoryDoesNotEraseFavoritesAndDoesNotSaveNewTexts() = runBlocking {
        library.record(sample)
        library.toggleFavorite(sample)
        library.record(sample.copy(text = "Ein zweiter Text"))
        library.clearHistory()
        val kept = library.state.first().items.single()
        assertNull(kept.lastRead)
        assertTrue(kept.favorite)
        library.setEnabled(false)
        library.close()
        library = ReadingLibrary(context, name)
        library.record(sample)
        library.record(sample.copy(text = "Privat"))
        assertFalse(library.state.first().enabled)
        assertEquals(kept, library.state.first().items.single())
        library.toggleFavorite(kept.id)
        assertNull(library.open(kept.id))
        assertTrue(library.state.first().items.isEmpty())
        library.toggleFavorite(sample)
        assertTrue(library.isFavorite(sample.text))
        assertNull(library.state.first().items.single().lastRead)
    }

    @Test
    fun historyEvictsOldReadingsAndRetainsStarredTextsInFull() = runBlocking {
        val long = sample.copy(text = "Hallo 🌍, schöne Grüße aus Österreich!\n".repeat(900))
        library.record(long)
        library.toggleFavorite(long)
        repeat(ReadingLibrary.HISTORY_LIMIT + 2) {
            library.record(sample.copy(text = "Ein Text $it"))
        }
        val state = library.state.first()
        assertEquals(ReadingLibrary.HISTORY_LIMIT, state.items.count { it.lastRead != null })
        assertFalse(state.items.any { it.preview == "Ein Text 0" })
        val kept = state.items.single { it.favorite }
        assertNull(kept.lastRead)
        assertTrue(kept.preview.length < 300)
        assertEquals(long, library.open(kept.id))
        val remove = state.items.first()
        library.removeFromHistory(remove.id)
        assertNull(library.open(remove.id))
        assertEquals(ReadingLibrary.HISTORY_LIMIT, library.state.first().items.size)
    }

    @Test
    fun liveSpeedUpdatesOnlyExistingHistoryWithoutRestoringClearedReadings() = runBlocking {
        library.record(sample)
        val entry = library.state.first().items.single()
        library.updateSpeed(sample.text, 2.5f)
        assertEquals(entry.copy(speed = 2.5f), library.state.first().items.single())
        assertEquals(sample.copy(speed = 2.5f), library.open(entry.id))
        library.setEnabled(false)
        library.updateSpeed(sample.text, 1f)
        assertEquals(2.5f, library.open(entry.id)?.speed)
        library.clearHistory()
        library.setEnabled(true)
        library.updateSpeed(sample.text, 1.5f)
        assertTrue(library.state.first().items.isEmpty())
    }
}
