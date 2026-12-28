package com.werkstattl.nativevoice.system

import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import com.werkstattl.nativevoice.audio.SpeechTempo
import com.werkstattl.nativevoice.audio.writePcm16
import com.werkstattl.nativevoice.tts.PicoAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Send one model batch at a time. Never create a recording for another app's text. */
internal class SystemPcm(
    private val callback: SynthesisCallback,
    private val tempo: SpeechTempo,
    private val ranges: List<IntRange>
) {
    private val limit = minOf(callback.maxBufferSize, 8192).let { it - it % 2 }.also { check(it >= 2) }
    private val silence = ByteArray(limit)
    private var frame = 0
    private var section = 0
    private var marked = -1

    suspend fun append(samples: FloatArray, ready: Int, total: Int, gapBefore: Int = PicoAudio.GAP) {
        val context = currentCoroutineContext()
        fun send(bytes: ByteArray, count: Int) {
            context.ensureActive()
            if (callback.audioAvailable(bytes, 0, count) != TextToSpeech.SUCCESS) {
                // Android can return ERROR for a stop before onStop. Leave its status for done().
                throw CancellationException("Android rejected audio")
            }
            context.ensureActive()
            frame += count / 2
        }

        check(total == ranges.size)
        if (frame > 0) {
            var remaining = tempo.playbackFrames(gapBefore) * 2
            while (remaining > 0) {
                val count = minOf(limit, remaining)
                send(silence, count)
                remaining -= count
            }
        }
        // A long section can produce multiple inference batches before 'ready' advances.
        if (section != marked) {
            context.ensureActive()
            val range = ranges[section]
            callback.rangeStart(frame, range.first, range.last + 1)
            marked = section
        }
        writePcm16(samples.size, tempo, PicoAudio.SAMPLE_RATE, limit, read = { offset, block ->
            context.ensureActive()
            val count = minOf(samples.size - offset, block.capacity() / Float.SIZE_BYTES)
            block.clear()
            block.limit(count * Float.SIZE_BYTES)
            block.asFloatBuffer().put(samples, offset, count)
            count
        }, write = ::send)
        section = ready
    }
}
