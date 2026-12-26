package com.werkstattl.nativevoice.system

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.os.BadParcelableException
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeech.Engine
import com.werkstattl.nativevoice.R

class VoiceDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent.action) {
            Engine.ACTION_CHECK_TTS_DATA -> {
                val device = Resources.getSystem().configuration.locales[0]
                setResult(Engine.CHECK_VOICE_DATA_PASS, Intent().apply {
                    putStringArrayListExtra(Engine.EXTRA_AVAILABLE_VOICES, SystemVoices.availableLocales(device))
                    putStringArrayListExtra(Engine.EXTRA_UNAVAILABLE_VOICES, arrayListOf())
                })
            }
            Engine.ACTION_GET_SAMPLE_TEXT -> sampleText()
        }
        finish()
    }

    private fun sampleText() {
        val language = try {
            SystemVoices.language(intent.getStringExtra("language"))
        } catch (_: BadParcelableException) {
            null
        }
        if (language == null) {
            setResult(TextToSpeech.LANG_NOT_SUPPORTED)
            return
        }
        val config = Configuration().apply { setLocale(SystemVoices.locale(language)) }
        val sample = createConfigurationContext(config).getString(R.string.example_text)
        setResult(TextToSpeech.LANG_AVAILABLE, Intent().putExtra(Engine.EXTRA_SAMPLE_TEXT, sample))
    }
}
