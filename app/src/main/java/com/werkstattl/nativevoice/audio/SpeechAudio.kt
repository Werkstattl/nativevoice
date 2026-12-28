package com.werkstattl.nativevoice.audio

import com.werkstattl.nativevoice.tts.PicoAudio
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * One append-only recording. Playback, seeking and WAV export read the same float samples
 * by offset. Only complete writes become visible, and the end can move until the last batch.
 */
class SpeechAudio internal constructor(cacheDir: File) : Closeable {
    private val channel = File.createTempFile("speech-", ".pcm", cacheDir).let { file ->
        val handle = RandomAccessFile(file, "rw")
        // Unlink before writing any private audio. The OS reclaims it on close or process death.
        if (!file.delete()) {
            handle.close()
            error("Cannot prepare private audio storage")
        }
        handle.channel
    }
    private val buffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder())
    private data class Extent(val size: Int, val complete: Boolean)
    private val extent = MutableStateFlow(Extent(0, false))
    val size: Int get() = extent.value.size
    internal val complete: Boolean get() = extent.value.complete

    internal fun append(samples: FloatArray, last: Boolean, gapBefore: Int = PicoAudio.GAP) {
        check(!complete && samples.isNotEmpty())
        require(gapBefore >= 0)
        val gap = if (size == 0) 0 else gapBefore
        val newSize = size.toLong() + gap + samples.size
        check(newSize <= Int.MAX_VALUE) { "Recording too long" }

        // Skipping ahead in this new file inserts exactly one silent gap between batches.
        var offset = (size.toLong() + gap) * Float.SIZE_BYTES
        var start = 0
        while (start < samples.size) {
            val count = minOf(samples.size - start, buffer.capacity() / Float.SIZE_BYTES)
            buffer.clear()
            buffer.limit(count * Float.SIZE_BYTES)
            buffer.asFloatBuffer().put(samples, start, count)
            while (buffer.hasRemaining()) {
                val written = channel.write(buffer, offset)
                check(written > 0) { "Could not store speech" }
                offset += written
            }
            start += count
        }
        extent.value = Extent(newSize.toInt(), last)
    }

    /** Wait only at the growing end of a recording. A zero result means final EOF. */
    internal suspend fun read(position: Int, target: ByteBuffer): Int {
        if (position == size && !complete) extent.first { it.size > position || it.complete }
        return readAvailable(position, target)
    }

    internal fun readAvailable(position: Int, target: ByteBuffer): Int {
        val count = minOf(size - position, target.capacity() / Float.SIZE_BYTES)
        target.clear()
        target.limit(count * Float.SIZE_BYTES)
        while (target.hasRemaining()) {
            val offset = position.toLong() * Float.SIZE_BYTES + target.position()
            check(channel.read(target, offset) > 0) { "Could not read speech" }
        }
        target.flip()
        return count
    }

    override fun close() {
        extent.value = Extent(size, true)
        channel.close()
    }
}
