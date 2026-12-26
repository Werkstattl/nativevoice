package com.werkstattl.nativevoice.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.werkstattl.nativevoice.model.TTSLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "app_preferences")

class AppPreferences(private val context: Context) {
    private val HAS_ACCEPTED_TERMS = booleanPreferencesKey("has_accepted_terms")
    private val SUCCESSFUL_SPEECH_GENERATIONS =
        intPreferencesKey("successful_speech_generations")
    private val HAS_REQUESTED_REVIEW = booleanPreferencesKey("has_requested_review")
    private val SELECTED_VOICE_STYLE = stringPreferencesKey("selected_voice_style")
    private val SELECTED_LANGUAGE = stringPreferencesKey("selected_language")
    private val AUTO_DETECT_LANGUAGE = booleanPreferencesKey("auto_detect_language")
    private val voiceKeys = TTSLanguage.entries.associate { it.code to stringPreferencesKey("voice_${it.code}") }
    private val SPEECH_SPEED = floatPreferencesKey("speech_speed")
    private val INPUT_TEXT = stringPreferencesKey("input_text")

    val hasAcceptedTerms: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[HAS_ACCEPTED_TERMS] ?: false
    }

    val successfulSpeechGenerations: Flow<Int> = context.dataStore.data.map { preferences ->
        preferences[SUCCESSFUL_SPEECH_GENERATIONS] ?: 0
    }

    val shouldRequestReview: Flow<Boolean> = context.dataStore.data.map { preferences ->
        val generationCount = preferences[SUCCESSFUL_SPEECH_GENERATIONS] ?: 0
        val hasRequestedReview = preferences[HAS_REQUESTED_REVIEW] ?: false
        generationCount >= REVIEW_PROMPT_GENERATION_COUNT && !hasRequestedReview
    }

    // Android setLanguage needs just a speaker, not the editor draft or the app's tempo.
    internal suspend fun preferredSpeaker(language: TTSLanguage): String {
        val settings = context.dataStore.data.first()
        val saved = settings[voiceKeys.getValue(language.code)]
            ?: settings[SELECTED_VOICE_STYLE]?.takeIf { settings[SELECTED_LANGUAGE] == language.code }
        return language.restoreVoice(saved)
    }

    val ttsSettings: Flow<SavedTTSSettings> = context.dataStore.data.map { preferences ->
        SavedTTSSettings(
            selectedLanguage = preferences[SELECTED_LANGUAGE],
            selectedVoice = preferences[SELECTED_VOICE_STYLE],
            autoDetectLanguage = preferences[AUTO_DETECT_LANGUAGE] ?: true,
            voices = voiceKeys.mapValues { preferences[it.value] },
            speed = preferences[SPEECH_SPEED],
            inputText = preferences[INPUT_TEXT]
        )
    }

    suspend fun setHasAcceptedTerms(accepted: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[HAS_ACCEPTED_TERMS] = accepted
        }
    }

    suspend fun recordSuccessfulSpeechGeneration() {
        context.dataStore.edit { preferences ->
            val currentCount = preferences[SUCCESSFUL_SPEECH_GENERATIONS] ?: 0
            preferences[SUCCESSFUL_SPEECH_GENERATIONS] =
                if (currentCount < Int.MAX_VALUE) currentCount + 1 else Int.MAX_VALUE
        }
    }

    suspend fun setHasRequestedReview() {
        context.dataStore.edit { preferences ->
            preferences[HAS_REQUESTED_REVIEW] = true
        }
    }

    suspend fun setAutoDetectLanguage(enabled: Boolean) {
        context.dataStore.edit { it[AUTO_DETECT_LANGUAGE] = enabled }
    }

    suspend fun setVoice(language: String, voice: String, autoDetectLanguage: Boolean? = null) {
        context.dataStore.edit { preferences ->
            // Migrate the single speaker saved by older builds before the first change.
            val previousKey = voiceKeys[preferences[SELECTED_LANGUAGE]]
            val previousVoice = preferences[SELECTED_VOICE_STYLE]
            if (previousKey != null && previousVoice != null) preferences[previousKey] = previousVoice
            preferences[SELECTED_LANGUAGE] = language
            preferences[SELECTED_VOICE_STYLE] = voice
            voiceKeys[language]?.let { preferences[it] = voice }
            if (autoDetectLanguage != null) preferences[AUTO_DETECT_LANGUAGE] = autoDetectLanguage
        }
    }

    suspend fun setSpeechSpeed(speed: Float) {
        context.dataStore.edit { preferences ->
            preferences[SPEECH_SPEED] = speed
        }
    }

    suspend fun setInputText(text: String) {
        context.dataStore.edit { preferences ->
            preferences[INPUT_TEXT] = text.take(MAX_STORED_INPUT_TEXT_LENGTH)
        }
    }

    private companion object {
        const val REVIEW_PROMPT_GENERATION_COUNT = 10
        const val MAX_STORED_INPUT_TEXT_LENGTH = 20_000
    }
}

data class SavedTTSSettings(
    val selectedLanguage: String?,
    val selectedVoice: String?,
    val autoDetectLanguage: Boolean,
    val voices: Map<String, String?>,
    val speed: Float?,
    val inputText: String?
)
