package com.werkstattl.nativevoice.viewmodel

import android.app.Activity
import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import com.werkstattl.nativevoice.R
import com.werkstattl.nativevoice.audio.SpeechAudio
import com.werkstattl.nativevoice.audio.SpeechTempo
import com.werkstattl.nativevoice.billing.PremiumOffers
import com.werkstattl.nativevoice.billing.PremiumPlan
import com.werkstattl.nativevoice.model.TTSLanguage
import com.werkstattl.nativevoice.tts.PicoAudio
import java.io.File
import java.util.regex.Pattern
import kotlin.math.roundToInt

class TTSViewModel(application: Application) : AndroidViewModel(application) {
    private val session = ReadingSession.attach(application)
    val uiState = session.uiState
    internal val libraryState = session.libraryState
    internal val favorite = session.favorite

    fun updateText(text: String) = session.updateText(text)
    fun setAutoDetectLanguage(enabled: Boolean) = session.setAutoDetectLanguage(enabled)
    fun updateLanguage(language: TTSLanguage) = session.updateLanguage(language)
    fun selectVoice(language: TTSLanguage, voice: String) = session.selectVoice(language, voice)
    fun updateSpeed(speed: Float) = session.updateSpeed(speed)
    fun generateSpeech(newText: String? = null) = session.generateSpeech(newText)
    fun cancelGeneration() = session.cancelGeneration()
    fun playPauseAudio() = session.playPauseAudio()
    fun stopAudio() = session.stopAudio()
    fun seekTo(position: Int) = session.seekTo(position)
    fun skip(seconds: Int) = session.skip(seconds)
    fun saveAudio() = session.saveAudio()
    internal suspend fun shareAudio(openChooser: (File) -> Unit) = session.shareAudio(openChooser)
    fun launchPremiumPurchase(activity: Activity?, plan: PremiumPlan) =
        session.launchPremiumPurchase(activity, plan)

    fun toggleFavorite() = session.toggleFavorite()
    fun toggleFavorite(id: Long) = session.editLibrary { toggleFavorite(id) }
    fun setHistoryEnabled(enabled: Boolean) = session.editLibrary { setEnabled(enabled) }
    fun removeFromHistory(id: Long) = session.editLibrary { removeFromHistory(id) }
    fun clearHistory() = session.editLibrary { clearHistory() }
    fun openReading(id: Long, playNow: Boolean) = session.openReading(id, playNow)

    override fun onCleared() = session.detach()
}

enum class WavExport { SAVE, SHARE }

data class TTSUiState(
    val inputText: String = "",
    val selectedLanguage: TTSLanguage = TTSLanguage.ENGLISH,
    val selectedVoice: String = selectedLanguage.voices.first(),
    val autoDetectLanguage: Boolean = true,
    val detectionUncertain: Boolean = false,
    val usingFallbackLanguage: Boolean = false,
    val speed: Float = 1.0f,
    val tempo: SpeechTempo = SpeechTempo(),
    val isGenerating: Boolean = false,
    val isInitialized: Boolean = false,
    @StringRes val status: Int = R.string.initializing,
    val savedFileName: String = "",
    val generatedAudio: SpeechAudio? = null,
    val sectionsReady: Int = 0,
    val totalSections: Int = 0,
    val wavExport: WavExport? = null,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val mediaActive: Boolean = false,
    val editedSinceReading: Boolean = false,
    val mediaDescription: String = "",
    val playbackPosition: Int = 0,
    val playbackDuration: Int = 0,
    val sampleRate: Int = PicoAudio.SAMPLE_RATE,
    val hasPremium: Boolean = false,
    val premiumOffers: PremiumOffers = PremiumOffers(),
    val generationCount: Int = 0,
    val generationInfo: GenerationInfo? = null
) {
    internal val canExportWav: Boolean
        get() = hasPremium && wavExport == null && !isGenerating &&
            generationInfo != null && generatedAudio?.complete == true

    // The recording outlives media controls, but a text or speaker edit starts a new draft.
    private val controlsReading: Boolean
        get() = !editedSinceReading && (isGenerating || generatedAudio != null)

    val controlSpeed: Float
        get() = if (controlsReading) tempo.speed else speed

    internal fun generationTempo(newText: String?, savedSpeed: Float?): SpeechTempo {
        val requested = savedSpeed ?: if (newText == null) controlSpeed else speed
        return SpeechTempo(SpeechTempo.valid(requested))
    }

    internal fun withSpeed(requested: Float): TTSUiState {
        val next = SpeechTempo.valid(requested)
        if (!controlsReading) return copy(speed = next)
        val playback = tempo.copy(speed = next)
        val frames = generatedAudio?.size ?: 0
        val duration = playback.playbackFramesOrNull(frames)
            ?: return copy(status = R.string.playback_error)
        return copy(
            speed = next,
            tempo = playback,
            playbackPosition = playback.positionFrom(tempo, playbackPosition, frames),
            playbackDuration = duration,
            generationInfo = generationInfo?.copy(speed = next, audioDuration = duration.toFloat() / sampleRate)
        )
    }
}

data class GenerationInfo(
    val speed: Float,
    val voice: String,
    val language: TTSLanguage,
    val audioDuration: Float,
    val generationTime: Float,
    val sampleRate: Int,
    val wordCount: Int = 0
) {
    // audioDuration includes pauses and already reflects the current playback speed.
    val wordsPerMinute: Int?
        get() = if (wordCount > 0 && audioDuration > 0f) (wordCount * 60.0 / audioDuration).roundToInt() else null
}

// Keep contractions, hyphenated words and decimal numbers together across locales.
private val wordPattern = Pattern.compile("""[\p{L}\p{N}](?:[\p{L}\p{M}\p{N}'’‐‑-]|(?<=\p{N})[.,](?=\p{N}))*+""")

internal fun countWords(text: String): Int {
    val words = wordPattern.matcher(text)
    var count = 0
    while (words.find()) count++
    return count
}
