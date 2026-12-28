package com.werkstattl.nativevoice.audio

import com.werkstattl.nativevoice.tts.PicoAudio
import com.werkstattl.nativevoice.tts.TextProcessor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechAudioTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun waitsForTheNextSectionAndReadsTheSameSamplesWhenSeeking() = runBlocking {
        SpeechAudio(folder.root).use { audio ->
            val samples = FloatArray(900) { it / 1000f }
            audio.append(samples, last = false)
            assertEquals(0, folder.root.listFiles()!!.size)
            val block = ByteBuffer.allocate(32_768).order(ByteOrder.nativeOrder())
            assertEquals(900, audio.read(0, block))
            assertArrayEquals(samples, FloatArray(900).also { block.asFloatBuffer().get(it) }, 0f)
            assertThrows(IllegalStateException::class.java) {
                audio.writeWav(ByteArrayOutputStream(), PicoAudio.SAMPLE_RATE)
            }

            val waiting = async(start = CoroutineStart.UNDISPATCHED) { audio.read(900, block) }
            assertFalse(waiting.isCompleted)
            audio.append(samples, last = true)
            assertEquals(900 + PicoAudio.GAP, withTimeout(1_000) { waiting.await() })
            val second = block.asFloatBuffer()
            repeat(PicoAudio.GAP) { assertEquals(0f, second.get(), 0f) }
            assertArrayEquals(samples, FloatArray(900).also { second.get(it) }, 0f)
            assertEquals(900 * 2 + 3600, audio.size)
            assertEquals(0, audio.read(audio.size, block))
            assertEquals(1, audio.read(audio.size - 1, block))
            assertEquals(samples.last(), block.float, 0f)
            audio.read(77, block)
            assertEquals(samples[77], block.float, 0f)
            assertThrows(IllegalStateException::class.java) { audio.append(samples, last = true) }
            Unit
        }
    }

    @Test
    fun cancellingAWaitingReaderDoesNotConsumeOrCloseTheRecording() = runBlocking {
        SpeechAudio(folder.root).use { audio ->
            val block = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder())
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { audio.read(0, block) }
            waiting.cancelAndJoin()
            audio.append(floatArrayOf(0.75f), last = true)
            assertEquals(1, audio.read(0, block))
            assertEquals(0.75f, block.float, 0f)
        }
    }

    @Test
    fun wavReplacesBatchGapsWithTempoAwareLineAndParagraphPauses() {
        val plan = TextProcessor.plan("\nTitel\r\nZeile\n \nAbsatz\n\n\n\nEnde\n")
        for (rate in listOf(1f, 0.5f)) SpeechAudio(folder.root).use { audio ->
            plan.forEachIndexed { index, part ->
                audio.append(floatArrayOf(1f), last = index == plan.lastIndex,
                    gapBefore = PicoAudio.gapFrames(part.breaksBefore, rate))
            }
            val bytes = ByteArrayOutputStream().also {
                audio.writeWav(it, PicoAudio.SAMPLE_RATE, SpeechTempo(rate))
            }.toByteArray()
            val wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            wav.position(44)
            for (frames in listOf(0, 6000, 12000, 18000)) {
                repeat((frames / rate).toInt()) { assertEquals(0, wav.short.toInt()) }
                assertEquals(32767, wav.short.toInt())
            }
            assertFalse(wav.hasRemaining())
        }
    }

    @Test
    fun wavStreamsAllBlocksWithTheSameGapsAndNoExtraTail() {
        SpeechAudio(folder.root).use { audio ->
            val samples = FloatArray(35_333) { ((it % 2001) - 1000) / 1000f }
            audio.append(samples, last = false)
            audio.append(samples, last = true)
            val bytes = ByteArrayOutputStream().also { audio.writeWav(it, PicoAudio.SAMPLE_RATE) }.toByteArray()
            val wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", bytes.decodeToString(0, 4))
            assertEquals(bytes.size - 8, wav.getInt(4))
            assertEquals(1, wav.getShort(22).toInt())
            assertEquals(24_000, wav.getInt(24))
            assertEquals(16, wav.getShort(34).toInt())
            assertEquals(2 * (2 * samples.size + PicoAudio.GAP), wav.getInt(40))
            wav.position(44)
            repeat(2) { section ->
                if (section > 0) repeat(PicoAudio.GAP) { assertEquals(0, wav.short.toInt()) }
                for (value in samples) assertEquals((value * 32767).toInt(), wav.short.toInt())
            }
            assertEquals(0, wav.remaining())
        }
    }
}
