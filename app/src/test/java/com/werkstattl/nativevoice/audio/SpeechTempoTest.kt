package com.werkstattl.nativevoice.audio

import com.werkstattl.nativevoice.tts.PicoAudio
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Test

class SpeechTempoTest {
    @Test
    fun fastReadingsUseNormalSynthesisAndSlowReadingsKeepTheirOriginalModelRate() {
        assertEquals(0.5f, SpeechTempo(0.5f).modelSpeed)
        assertEquals(1f, SpeechTempo(0.5f).factor)
        assertEquals(1f, SpeechTempo(1f).factor)
        assertEquals(1f, SpeechTempo(2.5f).modelSpeed)
        assertEquals(2.5f, SpeechTempo(2.5f).factor)
        assertEquals(3f, SpeechTempo.valid(3f))
        assertEquals(3f, SpeechTempo.valid(4f))
        assertEquals(1f, SpeechTempo(3f).modelSpeed)
        assertEquals(3f, SpeechTempo(3f).factor)
        assertEquals(0.05f, (SpeechTempo.RANGE.endInclusive - SpeechTempo.RANGE.start) /
            (SpeechTempo.STEPS + 1), 0.00001f)
        assertEquals(0.5f, SpeechTempo.valid(-1f))
        assertEquals(1f, SpeechTempo.valid(Float.NaN))
    }

    @get:Rule val folder = TemporaryFolder()
    private val rate = PicoAudio.SAMPLE_RATE

    @Test
    fun liveSlowdownRejectsTheFirstFrameBeyondThePlaybackTimeline() {
        val slow = SpeechTempo().copy(speed = 0.5f)
        val limit = Int.MAX_VALUE / 2
        assertEquals(Int.MAX_VALUE - 1, slow.playbackFramesOrNull(limit))
        assertNull(slow.playbackFramesOrNull(limit + 1))
        assertThrows(IllegalStateException::class.java) { slow.playbackFrames(limit + 1) }
    }

    @Test
    fun speedingUpAfterGrowthDoesNotMistakeTheOldLimitForTheNewEnd() {
        val normal = SpeechTempo()
        val slow = normal.copy(speed = 0.75f)
        val oldEnd = 1_610_612_735 // rounds to exactly Int.MAX_VALUE playback frames
        val position = slow.playbackFrames(oldEnd)
        assertEquals(Int.MAX_VALUE, position)
        assertEquals(oldEnd, normal.positionFrom(slow, position, oldEnd + rate))
    }

    @Test
    fun retimedWavHasTheExpectedLengthAndKeepsTheOriginalPitch() {
        SpeechAudio(folder.root).use { audio ->
            val tone = FloatArray(2 * rate) { sin(2 * PI * 200 * it / rate).toFloat() * 0.6f }
            audio.append(tone, last = true)
            for (speed in listOf(0.5f, 1.05f, 1.5f, 2f, 2.5f, 2.95f, 3f)) {
                val tempo = SpeechTempo().copy(speed = speed)
                val out = ByteArrayOutputStream()
                audio.writeWav(out, rate, tempo)
                val wav = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
                val frames = tempo.playbackFrames(tone.size)
                assertEquals(2.0 * rate / speed, frames.toDouble(), 0.51)
                assertEquals(44 + 2 * frames, out.size())
                assertEquals(frames * 2, wav.getInt(40))
                assertEquals(rate, wav.getInt(24))
                wav.position(44)
                var previous = 0
                var cycles = 0
                while (wav.hasRemaining()) {
                    val sample = wav.short.toInt()
                    if (previous <= 0 && sample > 0) cycles++
                    previous = sample
                }
                assertEquals(200.0, cycles.toDouble() * rate / frames, 4.0)
            }
        }
    }

    @Test
    fun seekAfterLiveSlowdownReadsFromTheOriginalPositionAndPlaysTheWholeTail() {
        SpeechAudio(folder.root).use { audio ->
            audio.append(FloatArray(2 * rate) { 0.25f }, last = true)
            val normal = SpeechTempo()
            val slow = normal.copy(speed = 0.5f)
            val start = slow.positionFrom(normal, rate, audio.size)
            assertEquals(2 * rate, start)
            var firstRead: Int? = null
            var written = 0
            audio.render(slow, rate, start, { offset, block ->
                if (firstRead == null) firstRead = offset
                audio.readAvailable(offset, block)
            }) { written += it.remaining() / Float.SIZE_BYTES }
            assertEquals(rate, firstRead)
            assertEquals(2 * rate, written)
        }
    }

    @Test
    fun streamingWaitsAtTheGrowingEndAndRetimesTheGapOnlyOnce() = runBlocking {
        SpeechAudio(folder.root).use { audio ->
            val tempo = SpeechTempo(2.5f)
            audio.append(FloatArray(rate) { 0.25f }, last = false)
            var frames = 0
            val player = async(start = CoroutineStart.UNDISPATCHED) {
                audio.render(tempo, rate, 0, { offset, block -> audio.read(offset, block) }) { block ->
                    frames += block.remaining() / Float.SIZE_BYTES
                }
            }
            assertFalse(player.isCompleted)
            assertTrue(frames in 1 until rate)
            audio.append(FloatArray(rate) { -0.5f }, last = true)
            val expected = (2 * rate + PicoAudio.GAP) * 2 / 5
            assertEquals(expected, withTimeout(1_000) { player.await() })
            assertEquals(expected, frames)
            val start = expected - 1
            assertEquals(1, audio.render(tempo, rate, start, audio::readAvailable) {})
        }
    }

    @Test
    fun speedChangeKeepsSourcePositionAndRespectsTheOriginalModelRate() {
        val normal = SpeechTempo()
        val fast = normal.copy(speed = 2.5f)
        assertEquals(2 * rate, fast.positionFrom(normal, 5 * rate, rate * 10))
        assertEquals(5 * rate, normal.positionFrom(fast, 2 * rate, rate * 10))
        val slow = SpeechTempo(0.5f)
        assertEquals(3f, slow.copy(speed = 1.5f).factor)
        val odd = 12_347
        assertEquals(odd, normal.positionFrom(fast, fast.playbackFrames(odd), odd))
        assertEquals(1f, SpeechTempo(1.000001f).factor)
    }
}
