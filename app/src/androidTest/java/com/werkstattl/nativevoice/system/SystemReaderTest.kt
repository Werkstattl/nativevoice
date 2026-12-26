package com.werkstattl.nativevoice.system

import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.preferences.AppPreferences
import com.werkstattl.nativevoice.preferences.ReadingLibrary
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise a real framework client without changing the device's default engine or playing sound. */
@RunWith(AndroidJUnit4::class)
class SystemReaderTest {
    @Test
    fun androidClientCanSelectASpeakerAndReadWithoutEditingTheLibrary() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = AppPreferences(context)
        val accepted = preferences.hasAcceptedTerms.first()
        val settings = preferences.ttsSettings.first()
        val count = preferences.successfulSpeechGenerations.first()
        val library = ReadingLibrary(context)
        val before = library.state.first()
        val initialized = CompletableDeferred<Int>()
        val file = File.createTempFile("reader-", ".wav", context.cacheDir)
        val tts = TextToSpeech(context, { initialized.complete(it) }, context.packageName)
        try {
            preferences.setHasAcceptedTerms(true)
            assertEquals(TextToSpeech.SUCCESS, withTimeout(15_000) { initialized.await() })
            // Android can silently fall back to another engine. Check the catalog before submitting text.
            assertEquals(SystemVoices.all.map { it.name }.toSet(), tts.voices.map { it.name }.toSet())
            assertTrue(tts.setLanguage(Locale.forLanguageTag("de-AT")) >= TextToSpeech.LANG_AVAILABLE)
            val voice = tts.voices.single { it.name == "de-DE-Mia" }
            assertFalse(voice.isNetworkConnectionRequired)
            assertEquals(TextToSpeech.SUCCESS, tts.setVoice(voice))
            assertEquals(TextToSpeech.SUCCESS, tts.setSpeechRate(2.5f))
            val completed = CompletableDeferred<Boolean>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) = Unit
                override fun onDone(id: String) { completed.complete(true) }
                @Deprecated("Required by UtteranceProgressListener")
                override fun onError(id: String) { completed.complete(false) }
            })
            val text = "Guten Morgen! Heute scheint die Sonne über den Bergen."
            assertEquals(TextToSpeech.SUCCESS, tts.synthesizeToFile(text, Bundle(), file, "reader"))
            assertTrue(withTimeout(60_000) { completed.await() })
            val bytes = file.readBytes()
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", bytes.decodeToString(0, 4))
            assertEquals(1, header.getShort(22).toInt())
            assertEquals(24_000, header.getInt(24))
            assertEquals(16, header.getShort(34).toInt())
            assertTrue(bytes.size > 10_000 && (44 until bytes.size).any { bytes[it] != 0.toByte() })
            assertEquals(settings, preferences.ttsSettings.first())
            assertEquals(count, preferences.successfulSpeechGenerations.first())
            assertEquals(before, library.state.first())
        } finally {
            tts.shutdown()
            file.delete()
            library.close()
            preferences.setHasAcceptedTerms(accepted)
        }
    }
}
