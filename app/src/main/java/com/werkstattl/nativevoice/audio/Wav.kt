package com.werkstattl.nativevoice.audio

import com.werkstattl.nativevoice.tts.PicoAudio
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Convert in blocks, also for recordings that exceed the app's Java heap. */
internal fun SpeechAudio.writePcm16(
    tempo: SpeechTempo = SpeechTempo(),
    sampleRate: Int = PicoAudio.SAMPLE_RATE,
    write: (bytes: ByteArray, count: Int) -> Unit
) {
    writePcm16(size, tempo, sampleRate, 32 * 1024, ::readAvailable, write)
}

internal fun writePcm16(
    frames: Int,
    tempo: SpeechTempo,
    sampleRate: Int,
    bufferSize: Int,
    read: (Int, ByteBuffer) -> Int,
    write: (ByteArray, Int) -> Unit
) {
    val output = ByteBuffer.allocate(bufferSize).order(ByteOrder.LITTLE_ENDIAN)
    renderSamples(frames, tempo, sampleRate, 0, read) { block ->
        val samples = block.asFloatBuffer()
        while (samples.hasRemaining()) {
            output.putShort((samples.get() * 32767f).toInt().coerceIn(-32768, 32767).toShort())
            if (!output.hasRemaining()) {
                write(output.array(), output.position())
                output.clear()
            }
        }
    }
    if (output.position() > 0) write(output.array(), output.position())
}

internal fun SpeechAudio.writeWav(output: OutputStream, sampleRate: Int, tempo: SpeechTempo = SpeechTempo()) {
    check(complete && size > 0) { "Speech is still being prepared" }
    val dataSize = tempo.playbackFrames(size) * 2L
    check(36 + dataSize <= 0xffff_ffffL) { "Recording too long for WAV" }
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray())
        putInt((36 + dataSize).toInt())
        put("WAVEfmt ".toByteArray())
        putInt(16)
        putShort(1) // PCM
        putShort(1) // mono
        putInt(sampleRate)
        putInt(sampleRate * 2)
        putShort(2)
        putShort(16)
        put("data".toByteArray())
        putInt(dataSize.toInt())
    }
    output.write(header.array())
    writePcm16(tempo, sampleRate) { bytes, count -> output.write(bytes, 0, count) }
}
