package com.werkstattl.nativevoice.system

import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import com.werkstattl.nativevoice.audio.SpeechTempo
import com.werkstattl.nativevoice.tts.PicoAudio
import com.werkstattl.nativevoice.tts.TextProcessor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SystemPcmTest {
    @Test
    fun highlightsOriginalUtf16SectionsEvenAfterNormalization() {
        val text = "  …  «Grüß\tGott!»  \n😀  «Grüß Gott!» "
        val ranges = TextProcessor.sourceRanges(text)
        assertEquals(listOf("«Grüß\tGott!»", "😀  «Grüß Gott!»"), ranges.map(text::substring))
        val long = "  Hallo!  ".repeat(90)
        assertEquals(TextProcessor.sections(long), TextProcessor.sourceRanges(long).map {
            TextProcessor.normalize(long.substring(it))
        })
    }

    @Test
    fun streamsAlignedPcmWithOneMarkerPerSectionAndOneGapPerBatch() = runBlocking {
        val sink = Sink(101)
        val pcm = SystemPcm(sink, SpeechTempo(), listOf(2..7, 9..16))
        val samples = floatArrayOf(1f, 0f, -1f)
        pcm.append(samples, 0, 2)
        assertEquals(6, sink.audio.size())
        pcm.append(samples, 1, 2)
        pcm.append(samples, 2, 2)
        val stride = samples.size + PicoAudio.GAP
        assertEquals(listOf(Triple(0, 2, 8), Triple(2 * stride, 9, 17)), sink.markers)
        val shorts = ShortArray(2 * stride + samples.size)
        repeat(3) { shorts[it * stride] = 32767; shorts[it * stride + 2] = -32767 }
        val expected = ByteBuffer.allocate(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        expected.asShortBuffer().put(shorts)
        assertArrayEquals(expected.array(), sink.audio.toByteArray())
    }

    @Test
    fun fastMarkersUseRenderedFramesAndNoTrailingSilence() = runBlocking {
        val sink = Sink(8192)
        val tempo = SpeechTempo(2.5f)
        val pcm = SystemPcm(sink, tempo, listOf(0..1, 3..5))
        val samples = FloatArray(PicoAudio.SAMPLE_RATE) { 0.25f }
        pcm.append(samples, 1, 2)
        pcm.append(samples, 2, 2)
        val frames = tempo.playbackFrames(samples.size)
        val next = frames + tempo.playbackFrames(PicoAudio.GAP)
        assertEquals(Triple(next, 3, 6), sink.markers.last())
        assertEquals(2 * (frames + next), sink.audio.size())
        assertTrue(sink.audio.toByteArray().any { it != 0.toByte() })
    }

    @Test
    fun paragraphPauseMovesTheMarkerOnceEvenWhenTheSectionHasTwoBatches() = runBlocking {
        val text = "Titel\r\n\r\nText"
        val samples = FloatArray(PicoAudio.SAMPLE_RATE) { 0.25f }
        for (speed in listOf(0.5f, 1f, 2f, 2.5f, 3f)) {
            val sink = Sink(101)
            val tempo = SpeechTempo(speed)
            val pcm = SystemPcm(sink, tempo, TextProcessor.sourceRanges(text))
            val breaks = TextProcessor.plan(text).last().breaksBefore
            pcm.append(samples, 1, 2, 0)
            pcm.append(samples, 1, 2, PicoAudio.gapFrames(breaks, tempo.modelSpeed))
            pcm.append(samples, 2, 2, PicoAudio.GAP)
            val next = tempo.playbackFrames(samples.size) + (12_000 / speed).toInt()
            assertEquals(listOf(Triple(0, 0, 5), Triple(next, 9, 13)), sink.markers)
            assertEquals(2 * (next + tempo.playbackFrames(2 * samples.size + PicoAudio.GAP)), sink.audio.size())
        }
    }

    @Test
    fun invalidBufferSizeFailsBeforeSendingAudio() {
        for (limit in listOf(0, 1)) {
            val sink = Sink(limit)
            val failure = assertThrows(IllegalStateException::class.java) {
                SystemPcm(sink, SpeechTempo(), listOf(0..2))
            }
            assertFalse(failure is CancellationException)
            assertEquals(0, sink.calls)
        }
    }

    @Test
    fun rejectedAudioCancelsTheBatchBeforeOnStop() {
        for (status in listOf(TextToSpeech.STOPPED, TextToSpeech.ERROR)) {
            val sink = Sink(63, status)
            assertThrows(CancellationException::class.java) {
                runBlocking { SystemPcm(sink, SpeechTempo(), listOf(0..2)).append(FloatArray(200), 1, 1) }
            }
            assertEquals(1, sink.calls)
        }
    }

    private class Sink(val limit: Int, val status: Int = TextToSpeech.SUCCESS) : SynthesisCallback {
        val audio = ByteArrayOutputStream()
        val markers = mutableListOf<Triple<Int, Int, Int>>()
        var calls = 0
        override fun getMaxBufferSize() = limit
        override fun rangeStart(markerInFrames: Int, start: Int, end: Int) {
            markers.add(Triple(markerInFrames, start, end))
        }
        override fun audioAvailable(buffer: ByteArray, offset: Int, length: Int): Int {
            calls++
            assertTrue(length in 2..limit && length % 2 == 0)
            audio.write(buffer, offset, length)
            return status
        }
        override fun start(sampleRateInHz: Int, audioFormat: Int, channelCount: Int) = error("Unexpected start")
        override fun done() = error("Unexpected done")
        override fun error() = error("Unexpected error")
        override fun error(errorCode: Int) = error("Unexpected error: $errorCode")
        override fun hasStarted() = true
        override fun hasFinished() = false
    }
}
