package com.werkstattl.nativevoice.audio

import android.content.ContentUris
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.tts.PicoAudio
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioSaverTest {
    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun downloadsOnlyContainsTheCompletedRecording() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val name = "nativevoice-test-${UUID.randomUUID()}.wav"
        fun findDownload() = resolver.query(
            downloads, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(name), null
        )!!.use { cursor ->
            if (cursor.moveToFirst()) ContentUris.withAppendedId(downloads, cursor.getLong(0)) else null
        }

        try {
            val saver = AudioSaver(context)
            SpeechAudio(context.cacheDir).use { audio ->
                audio.append(FloatArray(24_000) { 0.1f }, last = false)
                assertTrue(saver.saveAudioToDownloads(audio, PicoAudio.SAMPLE_RATE, name).isFailure)
                assertNull(findDownload())
                audio.append(FloatArray(12_000) { -0.5f }, last = true)
                saver.saveAudioToDownloads(audio, PicoAudio.SAMPLE_RATE, name).getOrThrow()
            }
            val uri = checkNotNull(findDownload())
            val bytes = resolver.openInputStream(uri)!!.use { it.readBytes() }
            val wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(44 + 2 * (36_000 + PicoAudio.GAP), bytes.size)
            assertEquals(3276, wav.getShort(44).toInt())
            assertEquals(0, wav.getShort(44 + 48_000).toInt())
            assertEquals(-16383, wav.getShort(bytes.size - 2).toInt())
        } finally {
            findDownload()?.let { resolver.delete(it, null, null) }
        }
    }
}
