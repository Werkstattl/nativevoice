package com.werkstattl.nativevoice.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The rate used for inference stays fixed for the lifetime of a recording. */
data class SpeechTempo(val speed: Float = 1f, val modelSpeed: Float = speed.coerceAtMost(1f)) {
    init {
        require(speed in RANGE && modelSpeed in RANGE.start..1f)
    }

    // Sonic bypasses nearly equal rates. Do not feed an inactive processor.
    val factor = (speed / modelSpeed).let { if (kotlin.math.abs(it - 1f) < 0.0001f) 1f else it }

    // A live slowdown can outgrow the Int timeline even when the source still fits.
    fun playbackFramesOrNull(source: Int): Int? {
        val frames = (source / factor.toDouble()).roundToLong()
        return if (frames in 0L..Int.MAX_VALUE) frames.toInt() else null
    }

    fun playbackFrames(source: Int) = checkNotNull(playbackFramesOrNull(source)) { "Recording too long" }
    fun sourceFrames(playback: Int) = (playback * factor.toDouble()).roundToInt()

    fun positionFrom(previous: SpeechTempo, position: Int, sourceSize: Int): Int {
        // The recording may have grown past the previous tempo's limit since the last update.
        if (position == previous.playbackFramesOrNull(sourceSize)) return playbackFrames(sourceSize)
        return playbackFrames(previous.sourceFrames(position).coerceIn(0, sourceSize))
    }

    companion object {
        val RANGE = 0.5f..2.5f
        const val STEPS = 39 // 0.05 increments, excluding the two endpoints

        fun valid(value: Float) = if (value.isFinite()) value.coerceIn(RANGE) else 1f
    }
}

/** Each play, seek or export has its own cursor and processor, never a second full recording.
 * Start and returned frame count are in the output timeline. Only playback waits for more data.
 */
internal inline fun SpeechAudio.render(
    tempo: SpeechTempo,
    sampleRate: Int,
    start: Int,
    readBlock: (Int, ByteBuffer) -> Int,
    writeBlock: (ByteBuffer) -> Unit
): Int = renderSamples(size, tempo, sampleRate, start, readBlock, writeBlock)

@androidx.annotation.OptIn(UnstableApi::class)
internal inline fun renderSamples(
    size: Int,
    tempo: SpeechTempo,
    sampleRate: Int,
    start: Int,
    readBlock: (Int, ByteBuffer) -> Int,
    writeBlock: (ByteBuffer) -> Unit
): Int {
    val processor = if (tempo.factor == 1f) null else SonicAudioProcessor().apply {
        setSpeed(tempo.factor)
        setPitch(1f)
        configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_FLOAT))
        flush(AudioProcessor.StreamMetadata.DEFAULT)
    }
    val input = ByteBuffer.allocateDirect(sampleRate / 25 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
    var source = tempo.sourceFrames(start).coerceAtMost(size)
    var position = start
    while (true) {
        val frames = readBlock(source, input)
        source += frames
        val output = when {
            processor == null -> input
            frames == 0 -> { processor.queueEndOfStream(); processor.output }
            else -> { processor.queueInput(input); processor.output }
        }
        // Sonic rounds at pitch periods. Keep playback and the declared WAV length in sync.
        val available = tempo.playbackFrames(source) - position
        val count = minOf(output.remaining() / Float.SIZE_BYTES, available)
        if (count > 0) {
            output.limit(output.position() + count * Float.SIZE_BYTES)
            writeBlock(output)
            position += count
        }
        if (frames == 0) break
    }
    val missing = tempo.playbackFrames(source) - position
    if (missing > 0) {
        writeBlock(ByteBuffer.allocateDirect(missing * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()))
        position += missing
    }
    return position - start
}
