package com.werkstattl.nativevoice.system

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import com.werkstattl.nativevoice.audio.SpeechTempo
import com.werkstattl.nativevoice.model.TTSLanguage
import com.werkstattl.nativevoice.preferences.AppPreferences
import com.werkstattl.nativevoice.tts.KittenTTS
import com.werkstattl.nativevoice.tts.PicoAudio
import com.werkstattl.nativevoice.tts.TextProcessor
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Android owns the queue, playback and audio focus. Never send reader text to ReadingSession. */
class NativeVoiceService : TextToSpeechService() {
    private val preferences by lazy { AppPreferences(applicationContext) }
    private val voices = SystemVoices.all.associateBy { it.name }
    private val engine = lazy { KittenTTS(applicationContext) }
    private val lifetime = SupervisorJob()
    @Volatile private var current = TTSLanguage.ENGLISH

    override fun onCreate() {
        super.onCreate()
        // onDestroy can race a native call. Release this service's model only after it returns.
        lifetime.invokeOnCompletion { if (engine.isInitialized()) engine.value.close() }
    }

    override fun onGetLanguage(): Array<String> {
        val locale = SystemVoices.locale(current)
        return arrayOf(locale.getISO3Language(), locale.getISO3Country(), "")
    }

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?) =
        SystemVoices.availability(lang, country)

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        SystemVoices.language(lang)?.let { current = it }
        return onIsLanguageAvailable(lang, country, variant)
    }

    override fun onGetVoices(): List<Voice> = voices.values.map {
        Voice(it.name, it.locale, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, emptySet())
    }

    override fun onIsValidVoiceName(voiceName: String?) =
        if (voiceName in voices) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String?): Int {
        val voice = voices[voiceName] ?: return TextToSpeech.ERROR
        current = voice.language
        return TextToSpeech.SUCCESS
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? {
        val language = SystemVoices.language(lang) ?: return null
        // setLanguage is synchronous. A slow or unreadable preferences file must not block a reader.
        val speaker = try {
            runBlocking { withTimeoutOrNull(500) { preferences.preferredSpeaker(language) } }
        } catch (_: IOException) {
            null
        }
        return SystemVoice(language, language.restoreVoice(speaker)).name
    }

    private suspend fun resolve(request: SynthesisRequest): SystemVoice? {
        val name = request.voiceName
        if (!name.isNullOrEmpty()) return voices[name]
        val language = SystemVoices.language(request.language) ?: return null
        return SystemVoice(language, preferences.preferredSpeaker(language))
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        try {
            // Android serializes requests and requires every callback on this thread before return.
            runBlocking(lifetime) {
                if (!preferences.hasAcceptedTerms.first()) {
                    callback.error(TextToSpeech.ERROR_SERVICE)
                    return@runBlocking
                }
                val voice = requireNotNull(resolve(request))
                val text = request.charSequenceText.toString()
                val ranges = TextProcessor.sourceRanges(text)
                val tempo = SpeechTempo(SpeechTempo.valid(request.speechRate / 100f))
                ensureActive()
                if (callback.start(PicoAudio.SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) {
                    return@runBlocking
                }
                current = voice.language
                val output = SystemPcm(callback, tempo, ranges)
                engine.value.generateSpeech(text, voice.language, voice.speaker, tempo.modelSpeed, output::append)
            }
        } catch (_: CancellationException) {
            // Android stopped the callback before invoking onStop. Do not turn a skip into an error.
        } catch (_: IllegalArgumentException) {
            callback.error(TextToSpeech.ERROR_INVALID_REQUEST)
        } catch (_: Exception) {
            // Never log a reader request, even on failure.
            callback.error(TextToSpeech.ERROR_SYNTHESIS)
        } finally {
            callback.done()
        }
    }

    override fun onStop() {
        lifetime.cancelChildren()
    }

    override fun onDestroy() {
        lifetime.cancel()
        super.onDestroy()
    }
}
