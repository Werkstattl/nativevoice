package com.werkstattl.nativevoice.viewmodel

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import com.werkstattl.nativevoice.audio.SpeechAudioFocus
import com.werkstattl.nativevoice.audio.SpeechPlaybackService
import com.werkstattl.nativevoice.preferences.Reading
import com.werkstattl.nativevoice.preferences.ReadingLibrary
import com.werkstattl.nativevoice.preferences.LibraryState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.werkstattl.nativevoice.R
import com.werkstattl.nativevoice.audio.AudioPlayer
import com.werkstattl.nativevoice.audio.SpeechAudio
import com.werkstattl.nativevoice.audio.SpeechTempo
import com.werkstattl.nativevoice.audio.pruneSharedWavs
import com.werkstattl.nativevoice.audio.shareWav
import com.werkstattl.nativevoice.billing.PremiumBillingManager
import com.werkstattl.nativevoice.billing.PremiumOffers
import com.werkstattl.nativevoice.billing.PremiumPlan
import com.werkstattl.nativevoice.model.TTSLanguage
import com.werkstattl.nativevoice.model.TextLanguageDetector
import com.werkstattl.nativevoice.preferences.AppPreferences
import com.werkstattl.nativevoice.tts.KittenTTS
import com.werkstattl.nativevoice.tts.PicoAudio
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One owner for synthesis, playback and its private recording. The media service and the
 * screen reconnect to the same session if Android destroys the UI while audio is playing.
 * No activity or view is retained. All playback commands run on the main thread.
 */
@MainThread
internal class ReadingSession private constructor(private val application: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var screens = 0
    private val library = ReadingLibrary(application)
    private val libraryLock = Mutex()
    val libraryState = MutableStateFlow<LibraryState?>(null)
    val favorite = MutableStateFlow(false)
    private val focus = SpeechAudioFocus(application, interrupt = ::interruptPlayback, resume = ::play)

    private val tts = KittenTTS(application)
    private val audioPlayer = AudioPlayer(PicoAudio.SAMPLE_RATE, scope)
    private val audioSaver = com.werkstattl.nativevoice.audio.AudioSaver(application)
    private val appPreferences = AppPreferences(application)
    private val detector by lazy {
        try {
            TextLanguageDetector(application.assets.open("language/profiles.bin"))
        } catch (error: IOException) {
            Log.w("TTSViewModel", "Could not load language profiles", error)
            null
        }
    }
    private var preferredLanguage = TTSLanguage.ENGLISH
    private val voices = mutableMapOf<TTSLanguage, String>()
    private var languagePreviewJob: Job? = null
    private var inputTextSaveJob: Job? = null
    private var generationJob: Job? = null
    private var saveJob: Job? = null
    private val synthesisLock = Mutex()

    private val _uiState = MutableStateFlow(TTSUiState())
    val uiState: StateFlow<TTSUiState> = _uiState

    private val premiumBillingManager = PremiumBillingManager(
        application = application,
        lifetimeProductId = application.getString(R.string.premium_lifetime_product_id),
        subscriptionProductId = application.getString(R.string.premium_subscription_product_id),
        subscriptionBasePlanId = application.getString(R.string.premium_subscription_base_plan_id),
        onPremiumChanged = { hasPremium ->
            _uiState.value = _uiState.value.copy(hasPremium = hasPremium)
        },
        onOffersChanged = { offers ->
            _uiState.value = _uiState.value.copy(premiumOffers = offers)
        },
        onStatus = { message ->
            _uiState.value = _uiState.value.copy(status = message)
        }
    )

    init {
        // Wait for any in-flight native inference to finish before releasing the session.
        scope.coroutineContext.job.invokeOnCompletion {
            tts.close()
            library.close()
        }
        audioPlayer.onPositionUpdate = { position ->
            _uiState.update { it.copy(playbackPosition = position.coerceIn(0, it.playbackDuration)) }
        }
        audioPlayer.onPlaybackComplete = {
            _uiState.update { it.copy(isPlaying = false, playbackPosition = it.playbackDuration) }
            endMediaControls()
        }
        audioPlayer.onPlaybackError = {
            _uiState.update { it.copy(isPlaying = false, status = R.string.playback_error) }
            endMediaControls()
        }
        scope.launch(Dispatchers.IO) { pruneSharedWavs(application.cacheDir) }
        scope.launch { restoreTTSSettings() }
        scope.launch {
            library.state.catch { libraryError(it) }.collect { libraryState.value = it }
        }
        scope.launch {
            combine(uiState.map { it.inputText }.distinctUntilChanged(), libraryState) { text, data ->
                data != null && data.items.any { it.favorite } && library.isFavorite(text)
            }.catch { libraryError(it) }.collect { favorite.value = it }
        }
        scope.launch {
            appPreferences.successfulSpeechGenerations.collect { generationCount ->
                _uiState.value = _uiState.value.copy(generationCount = generationCount)
            }
        }
    }

    private suspend fun restoreTTSSettings() {
        val saved = try {
            appPreferences.ttsSettings.first()
        } catch (error: Exception) {
            Log.w("TTSViewModel", "Could not restore TTS settings", error)
            null
        }
        val deviceLanguage = application.resources.configuration.locales[0].language
        val language = TTSLanguage.restore(saved?.selectedLanguage ?: deviceLanguage)
        val changedLanguage = saved?.selectedLanguage != null && saved.selectedLanguage != language.code
        preferredLanguage = language
        for (entry in TTSLanguage.entries) {
            voices[entry] = entry.restoreVoice(saved?.voices?.get(entry.code))
        }
        if (saved?.selectedLanguage == language.code) {
            voices[language] = language.restoreVoice(saved.selectedVoice)
        }
        _uiState.value = _uiState.value.copy(
            selectedLanguage = language,
            selectedVoice = voices.getValue(language),
            autoDetectLanguage = saved?.autoDetectLanguage ?: true,
            speed = SpeechTempo.valid(saved?.speed ?: 1f),
            inputText = saved?.inputText ?: application.getString(R.string.example_text),
            isInitialized = true,
            usingFallbackLanguage = changedLanguage,
            status = R.string.ready
        )
        previewLanguage()
    }

    fun updateText(text: String) {
        _uiState.update { it.copy(inputText = text, editedSinceReading = true) }
        previewLanguage()
        saveInputText(text)
    }

    private fun saveInputText(text: String) {
        inputTextSaveJob?.cancel()
        inputTextSaveJob = persistSetting("input text") {
            delay(INPUT_TEXT_SAVE_DEBOUNCE_MS)
            appPreferences.setInputText(text)
        }
    }

    private fun previewLanguage() {
        languagePreviewJob?.cancel()
        val state = _uiState.value
        if (!state.autoDetectLanguage || !state.isInitialized) return
        languagePreviewJob = scope.launch {
            delay(250)
            detectLanguage(state.inputText)
        }
    }

    private suspend fun detectLanguage(text: String) {
        val detected = withContext(Dispatchers.IO) { detector?.detect(text) }
        val language = detected ?: preferredLanguage
        _uiState.update {
            it.copy(
                selectedLanguage = language,
                selectedVoice = voices.getValue(language),
                detectionUncertain = detected == null && text.isNotBlank(),
                usingFallbackLanguage = it.usingFallbackLanguage && detected == null
            )
        }
    }

    fun setAutoDetectLanguage(enabled: Boolean) {
        if (!enabled) {
            updateLanguage(_uiState.value.selectedLanguage)
            return
        }
        _uiState.update { it.copy(autoDetectLanguage = true, editedSinceReading = true) }
        persistSetting("automatic language") { appPreferences.setAutoDetectLanguage(true) }
        previewLanguage()
    }

    fun updateLanguage(language: TTSLanguage) {
        // Even choosing the currently detected language explicitly pins it for later shares.
        rememberVoice(language, voices.getValue(language), autoDetect = false)
    }

    fun selectVoice(language: TTSLanguage, voice: String) {
        if (voice !in language.voices) return
        rememberVoice(language, voice, _uiState.value.autoDetectLanguage)
    }

    private fun rememberVoice(language: TTSLanguage, voice: String, autoDetect: Boolean) {
        languagePreviewJob?.cancel()
        preferredLanguage = language
        voices[language] = voice
        _uiState.update {
            it.copy(
                selectedLanguage = language, selectedVoice = voice, usingFallbackLanguage = false,
                editedSinceReading = true,
                autoDetectLanguage = autoDetect, detectionUncertain = autoDetect && it.detectionUncertain
            )
        }
        persistSetting("language and voice") {
            appPreferences.setVoice(language.code, voice, autoDetect)
        }
    }

    fun updateSpeed(speed: Float) {
        val previous = _uiState.value
        val state = previous.withSpeed(speed)
        _uiState.value = state
        if (previous.tempo != state.tempo) {
            if (state.isPlaying && state.generatedAudio != null) {
                audioPlayer.play(state.generatedAudio, state.playbackPosition, state.tempo)
            }
            // While generating, record() will pick up the final speed instead.
            if (state.generationInfo != null) {
                editLibrary { updateSpeed(state.inputText, state.tempo.speed) }
            }
        }
        persistSetting("speech speed") { appPreferences.setSpeechSpeed(state.speed) }
    }

    private fun persistSetting(name: String, update: suspend () -> Unit) = scope.launch {
        try {
            update()
        } catch (error: Exception) {
            Log.w("TTSViewModel", "Could not persist $name", error)
        }
    }

    fun generateSpeech(newText: String? = null, saved: Reading? = null) {
        val request = _uiState.value
        if (!request.isInitialized || (request.isGenerating && newText == null)) return
        val text = newText ?: request.inputText
        if (text.isBlank()) {
            if (newText == null) _uiState.value = request.copy(status = R.string.enter_text)
            return
        }

        if (newText != null) saveInputText(text)
        languagePreviewJob?.cancel()
        releaseAudio()
        val initialTempo = request.generationTempo(newText, saved?.speed)
        _uiState.value = request.withoutAudio().copy(
            inputText = text,
            tempo = initialTempo,
            detectionUncertain = false,
            isGenerating = true,
            playWhenReady = true,
            editedSinceReading = false,
            mediaDescription = "",
            status = R.string.preparing_speech
        )
        startMediaControls()
        // Request while the user's action is still visible, even if the first section
        // takes long enough for the user to lock the device or switch to another app.
        if (!focus.acquire()) {
            _uiState.update { it.copy(playWhenReady = false, status = R.string.focus_denied) }
        }
        generationJob = scope.launch {
            // The producer owns the file until success, including cancellation before the
            // first chunk reaches the main thread. A replacement has its own recording.
            var pending: SpeechAudio? = null
            try {
                val startTime = SystemClock.elapsedRealtime()
                if (request.autoDetectLanguage) detectLanguage(text)
                // A replay uses the original speaker and speed without changing the user's defaults.
                val settings = saved ?: _uiState.value.reading()
                _uiState.update { it.copy(mediaDescription = "${settings.language.label} · ${settings.voice}") }
                val audio = withContext(Dispatchers.IO) {
                    synthesisLock.withLock {
                        ensureActive()
                        val recording = SpeechAudio(application.cacheDir)
                        pending = recording
                        tts.generateSpeech(
                            text, settings.language, settings.voice, initialTempo.modelSpeed
                        ) { samples, ready, total, gapBefore ->
                            recording.append(samples, last = ready == total, gapBefore = gapBefore)
                            if (ready < total) {
                                withContext(Dispatchers.Main.immediate) {
                                    ensureActive()
                                    publishAudio(recording, ready, total)
                                }
                            }
                        }
                        recording
                    }
                }
                val generationTime = (SystemClock.elapsedRealtime() - startTime) / 1000f
                val wordCount = withContext(Dispatchers.Default) { countWords(text) }
                val tempo = _uiState.value.tempo
                val info = GenerationInfo(
                    speed = tempo.speed,
                    voice = settings.voice,
                    language = settings.language,
                    audioDuration = tempo.playbackFrames(audio.size).toFloat() / PicoAudio.SAMPLE_RATE,
                    generationTime = generationTime,
                    sampleRate = PicoAudio.SAMPLE_RATE,
                    wordCount = wordCount
                )
                publishAudio(audio, info = info)
                pending = null
                editLibrary { record(settings.copy(speed = tempo.speed)) }
                try {
                    appPreferences.recordSuccessfulSpeechGeneration()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w("TTSViewModel", "Could not persist the successful generation count", error)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                audioPlayer.pause()
                Log.e("ReadingSession", "Speech generation failed", error)
                _uiState.update { it.withoutAudio().copy(status = R.string.generation_error) }
                endMediaControls()
            } finally {
                pending?.close()
            }
        }
    }

    private fun publishAudio(
        audio: SpeechAudio, ready: Int = 0, total: Int = 0, info: GenerationInfo? = null
    ) {
        val state = _uiState.value
        val first = state.generatedAudio == null
        _uiState.value = state.copy(
            generatedAudio = audio,
            playbackDuration = state.tempo.playbackFrames(audio.size),
            isGenerating = info == null,
            sectionsReady = ready,
            totalSections = total,
            generationInfo = info,
            status = when {
                state.status == R.string.playback_error || state.status == R.string.focus_denied -> state.status
                info == null -> R.string.preparing_speech
                else -> R.string.ready
            }
        )
        // Publishing more audio or finishing synthesis must never undo a pause or seek.
        if (first && state.playWhenReady) play()
    }

    private fun TTSUiState.withoutAudio() = copy(
        generatedAudio = null,
        generationInfo = null,
        isGenerating = false,
        sectionsReady = 0,
        totalSections = 0,
        isPlaying = false,
        playWhenReady = false,
        wavExport = null,
        playbackPosition = 0,
        playbackDuration = 0
    )

    private fun releaseAudio() {
        focus.release()
        audioPlayer.pause()
        val state = _uiState.value
        if (state.isGenerating) {
            generationJob?.cancel()
        } else {
            // Downloads can finish, but a replaced reading must never open the chooser.
            val audio = state.generatedAudio
            val export = saveJob
            if (state.wavExport == WavExport.SHARE) export?.cancel()
            if (export == null) audio?.close() else export.invokeOnCompletion { audio?.close() }
        }
        saveJob = null
    }

    fun cancelGeneration() {
        if (!_uiState.value.isGenerating) return
        releaseAudio()
        _uiState.update { it.withoutAudio().copy(status = R.string.cancelled) }
        endMediaControls()
    }

    fun playPauseAudio() {
        val state = _uiState.value
        if (state.isPlaying || state.playWhenReady) pause() else play()
    }

    fun pause() {
        focus.cancelAutoResume()
        interruptPlayback()
    }

    private fun interruptPlayback(): Boolean {
        val state = _uiState.value
        audioPlayer.pause()
        _uiState.update { it.copy(isPlaying = false, playWhenReady = false) }
        return state.isPlaying || state.playWhenReady
    }

    fun play() {
        val state = _uiState.value
        if (state.isPlaying) return
        val audio = state.generatedAudio
        if (audio == null) {
            if (state.isGenerating) _uiState.update { it.copy(playWhenReady = true) }
            return
        }
        startMediaControls()
        if (!focus.acquire()) {
            _uiState.update { it.copy(playWhenReady = false, status = R.string.focus_denied) }
            return
        }
        val atEnd = !state.isGenerating && state.playbackPosition >= state.playbackDuration
        val position = if (atEnd) 0 else state.playbackPosition
        _uiState.update {
            it.copy(
                isPlaying = true,
                playWhenReady = false,
                playbackPosition = position,
                status = if (it.isGenerating) R.string.preparing_speech else R.string.ready
            )
        }
        audioPlayer.play(audio, position, state.tempo)
    }

    fun stopAudio() {
        if (_uiState.value.isGenerating) return cancelGeneration()
        pause()
        _uiState.update { it.copy(playbackPosition = 0, status = R.string.ready) }
        endMediaControls()
    }

    fun skip(seconds: Int) {
        val state = _uiState.value
        val frames = state.playbackPosition + seconds.toLong() * state.sampleRate
        seekTo(frames.coerceIn(0L, state.playbackDuration.toLong()).toInt())
    }

    fun seekTo(position: Int) {
        val state = _uiState.value
        val audio = state.generatedAudio ?: return
        val target = position.coerceIn(0, state.playbackDuration)
        val play = state.isPlaying && (state.isGenerating || target < state.playbackDuration)
        if (play) audioPlayer.play(audio, target, state.tempo) else pause()
        _uiState.update { it.copy(playbackPosition = target, isPlaying = play) }
        if (state.isPlaying && !state.isGenerating && target == state.playbackDuration) endMediaControls()
    }

    private fun beginExport(action: WavExport): TTSUiState? {
        val state = _uiState.value
        if (!state.hasPremium) _uiState.value = state.copy(status = R.string.premium_required)
        if (!state.canExportWav) return null
        val status = if (action == WavExport.SAVE) R.string.saving_wav else R.string.preparing_share
        _uiState.value = state.copy(wavExport = action, status = status)
        return state
    }

    fun saveAudio() {
        val state = beginExport(WavExport.SAVE) ?: return
        val audio = checkNotNull(state.generatedAudio)
        saveJob = scope.launch {
            val fileName = "ai_generated_speech_${System.currentTimeMillis()}.wav"
            val result = withContext(Dispatchers.IO) {
                audioSaver.saveAudioToDownloads(audio, state.sampleRate, fileName, tempo = state.tempo)
            }
            if (_uiState.value.generatedAudio === audio) {
                _uiState.update {
                    it.copy(
                        wavExport = null,
                        status = if (result.isSuccess) R.string.saved_wav else R.string.save_error,
                        savedFileName = fileName
                    )
                }
            }
        }
    }

    // The foreground caller owns this job; the session only defers closing its source.
    suspend fun shareAudio(openChooser: (File) -> Unit) = coroutineScope {
        val state = beginExport(WavExport.SHARE) ?: return@coroutineScope
        val audio = checkNotNull(state.generatedAudio)
        saveJob = coroutineContext.job
        var status = R.string.ready
        try {
            audio.shareWav(application.cacheDir, state.sampleRate, state.tempo) { file ->
                val current = _uiState.value
                if (current.generatedAudio !== audio || !current.hasPremium) throw CancellationException()
                openChooser(file)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            status = R.string.share_error
        } finally {
            if (saveJob === coroutineContext.job) {
                saveJob = null
                _uiState.update {
                    val showResult = status == R.string.share_error || it.status == R.string.preparing_share
                    it.copy(wavExport = null, status = if (showResult) status else it.status)
                }
            }
        }
    }

    fun launchPremiumPurchase(activity: Activity?, plan: PremiumPlan) {
        val currentState = _uiState.value

        if (currentState.hasPremium) {
            _uiState.value = currentState.copy(status = R.string.premium_owned)
            return
        }

        if (activity == null) {
            _uiState.value = currentState.copy(status = R.string.purchase_start_failed)
            return
        }

        if (!premiumBillingManager.launchPurchase(activity, plan)) {
            _uiState.value = currentState.copy(status = R.string.premium_unavailable)
        }
    }

    private fun TTSUiState.reading() = Reading(inputText, selectedLanguage, selectedVoice, speed)

    fun toggleFavorite() {
        val state = _uiState.value
        val draft = state.reading()
        val fallback = preferredLanguage
        editLibrary {
            // A star immediately after Paste can beat the editor's debounced preview.
            val language = if (state.autoDetectLanguage) {
                withContext(Dispatchers.IO) { detector?.detect(draft.text) } ?: fallback
            } else draft.language
            toggleFavorite(draft.copy(language = language, voice = voices.getValue(language)))
        }
    }

    fun openReading(id: Long, playNow: Boolean) {
        editLibrary {
            val item = open(id) ?: return@editLibrary
            if (playNow) {
                generateSpeech(item.text, item)
            } else {
                if (uiState.value.isGenerating) cancelGeneration() else stopAudio()
                releaseAudio()
                _uiState.update { it.withoutAudio() }
                updateText(item.text)
            }
        }
    }

    fun editLibrary(action: suspend ReadingLibrary.() -> Unit) {
        scope.launch {
            try {
                libraryLock.withLock { library.action() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                libraryError(error)
            }
        }
    }

    private fun libraryError(error: Throwable) {
        Log.w("ReadingSession", "Reading library unavailable", error)
        _uiState.update { it.copy(status = R.string.library_error) }
    }

    private fun startMediaControls() {
        if (uiState.value.mediaActive) return
        active = this
        _uiState.update { it.copy(mediaActive = true) }
        try {
            SpeechPlaybackService.start(application)
        } catch (error: IllegalStateException) {
            // The user might have switched apps before the OS accepted the start request.
            Log.w("ReadingSession", "Background playback not available", error)
            endMediaControls()
        }
    }

    fun endMediaControls() {
        focus.release()
        if (active === this) active = null
        _uiState.update { it.copy(mediaActive = false) }
        closeIfIdle()
    }

    fun detach() {
        screens--
        closeIfIdle()
    }

    private fun closeIfIdle() {
        if (screens > 0 || active === this) return
        releaseAudio()
        premiumBillingManager.endConnection()
        scope.cancel()
    }

    companion object {
        private const val INPUT_TEXT_SAVE_DEBOUNCE_MS = 500L

        // Retain a session only while the user has media controls, including a short pause.
        var active: ReadingSession? = null
            private set

        fun attach(application: Application) =
            (active ?: ReadingSession(application)).also { it.screens++ }
    }
}
