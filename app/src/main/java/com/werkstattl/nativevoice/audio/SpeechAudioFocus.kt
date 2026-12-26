package com.werkstattl.nativevoice.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/** Pausing spoken words is preferable to missing them under a call or navigation prompt. */
internal class SpeechAudioFocus(
    context: Context,
    private val interrupt: () -> Boolean,
    private val resume: () -> Unit
) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null
    private var interrupted = false
    private var resumeOnGain = false

    fun acquire(): Boolean {
        if (request != null && !interrupted) return true
        release()
        lateinit var next: AudioFocusRequest
        next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                // An old callback must never restart a newer reading or undo a manual pause.
                if (request === next) onChange(change)
            }
            .build()
        if (manager.requestAudioFocus(next) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        request = next
        return true
    }

    private fun onChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (!interrupted) {
                    interrupted = true
                    resumeOnGain = interrupt()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                release()
                interrupt()
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (interrupted) {
                interrupted = false
                val shouldResume = resumeOnGain
                resumeOnGain = false
                if (shouldResume) resume()
            }
        }
    }

    // Keep focus through a short transport pause so a headset can resume while the screen
    // is off. A manual pause or disconnect always wins over a pending automatic restart.
    fun cancelAutoResume() {
        resumeOnGain = false
    }

    fun release() {
        val old = request
        request = null
        interrupted = false
        resumeOnGain = false
        if (old != null) manager.abandonAudioFocusRequest(old)
    }

    companion object {
        val attributes: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
