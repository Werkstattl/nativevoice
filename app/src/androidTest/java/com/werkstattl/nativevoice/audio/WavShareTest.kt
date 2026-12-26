package com.werkstattl.nativevoice.audio

import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.tts.PicoAudio
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WavShareTest {
    @Test
    fun chooserGrantsReadAccessToOneCompleteWavOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = SpeechAudio(context.cacheDir).use { audio ->
            audio.append(FloatArray(48_000) { 0.1f }, last = true)
            audio.writeSharedWav(context.cacheDir, PicoAudio.SAMPLE_RATE, SpeechTempo(2f))
        }
        try {
            val chooser = wavShareChooser(context, file)
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("audio/wav", send.type)
            assertFalse(send.hasExtra(Intent.EXTRA_TEXT))
            val uri = checkNotNull(IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals("content", uri.scheme)
            assertEquals("${context.packageName}.wav", uri.authority)
            for (intent in listOf(send, chooser)) {
                assertEquals(1, intent.clipData!!.itemCount)
                assertEquals(uri, intent.clipData!!.getItemAt(0).uri)
                assertNotEquals(0, intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
                assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            assertEquals(44 + 24_000 * 2, bytes.size)
            assertArrayEquals(file.readBytes(), bytes)
            assertThrows(IllegalArgumentException::class.java) {
                FileProvider.getUriForFile(context, uri.authority!!, File(context.cacheDir, "private.wav"))
            }
        } finally {
            file.delete()
        }
    }
}
