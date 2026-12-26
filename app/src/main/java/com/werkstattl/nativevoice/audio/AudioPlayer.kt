package com.werkstattl.nativevoice.audio

import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class AudioPlayer(private val sampleRate: Int, private val scope: CoroutineScope) {
    private var playbackJob: Job? = null
    private val outputLock = Mutex()

    var onPositionUpdate: ((position: Int) -> Unit)? = null
    var onPlaybackComplete: (() -> Unit)? = null
    var onPlaybackError: (() -> Unit)? = null

    fun play(audio: SpeechAudio, start: Int, tempo: SpeechTempo = SpeechTempo()) {
        pause()
        playbackJob = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    outputLock.withLock { stream(audio, start, tempo) }
                }
                onPlaybackComplete?.invoke()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                Log.e("AudioPlayer", "Could not play speech", error)
                onPlaybackError?.invoke()
            }
        }
    }

    private suspend fun stream(audio: SpeechAudio, start: Int, tempo: SpeechTempo) {
        val minimum = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        check(minimum > 0) { "Invalid audio buffer size" }

        // One track per playback, including while waiting for the next section.
        val track = AudioTrack.Builder()
            .setAudioAttributes(SpeechAudioFocus.attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minimum, sampleRate / 8 * Float.SIZE_BYTES))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        try {
            coroutineScope {
                // Use rendered frames, not queued frames. Pausing must not skip buffered words.
                val updates = launch {
                    while (isActive) {
                        val position = start + track.playbackHeadPosition
                        withContext(Dispatchers.Main.immediate) {
                            onPositionUpdate?.invoke(position.coerceAtMost(tempo.playbackFrames(audio.size)))
                        }
                        delay(50)
                    }
                }
                try {
                    feed(track, audio, start, tempo)
                } finally {
                    updates.cancel()
                }
            }
            track.stop()
        } finally {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
            }
            track.release()
        }
    }

    private suspend fun feed(track: AudioTrack, audio: SpeechAudio, start: Int, tempo: SpeechTempo) {
        var started = false
        val total = audio.render(tempo, sampleRate, start, readBlock = { position, block ->
            currentCoroutineContext().ensureActive()
            audio.read(position, block)
        }) { block ->
            if (!started) {
                track.play()
                started = true
            }
            while (block.hasRemaining()) {
                currentCoroutineContext().ensureActive()
                val written = track.write(block, block.remaining(), AudioTrack.WRITE_BLOCKING)
                check(written > 0) { "Audio write failed ($written)" }
            }
        }
        // A seek close to EOF can leave less than the device's startup threshold.
        if (total in 1 until track.bufferSizeInFrames) {
            val padding = ByteBuffer.allocateDirect((track.bufferSizeInFrames - total) * Float.SIZE_BYTES)
            track.write(padding, padding.remaining(), AudioTrack.WRITE_BLOCKING)
        }
        // Give the last queued frames time to play, even on devices with large buffers.
        val drainMs = track.bufferSizeInFrames * 1000L / sampleRate + 500
        val deadline = android.os.SystemClock.elapsedRealtime() + drainMs
        while (track.playbackHeadPosition < total && android.os.SystemClock.elapsedRealtime() < deadline) {
            delay(10)
        }
    }

    fun pause() {
        playbackJob?.cancel()
    }
}
