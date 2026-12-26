package com.werkstattl.nativevoice.system

import android.speech.tts.TextToSpeech
import com.werkstattl.nativevoice.model.TTSLanguage
import java.util.Locale
import java.util.MissingResourceException

internal data class SystemVoice(val language: TTSLanguage, val speaker: String) {
    val locale: Locale = SystemVoices.locale(language)
    val name: String = "${locale.toLanguageTag()}-$speaker"
}

internal object SystemVoices {
    private val locales = TTSLanguage.entries.associateWith { language ->
        val country = when (language) {
            TTSLanguage.GERMAN -> "DE"
            TTSLanguage.ENGLISH -> "US"
            TTSLanguage.SPANISH -> "ES"
            TTSLanguage.FRENCH -> "FR"
            TTSLanguage.ITALIAN -> "IT"
            TTSLanguage.PORTUGUESE -> "BR"
            TTSLanguage.RUSSIAN -> "RU"
            TTSLanguage.HINDI -> "IN"
        }
        Locale.forLanguageTag("${language.code}-$country")
    }

    private val byCode = buildMap {
        for ((language, locale) in locales) {
            put(language.code, language)
            put(locale.getISO3Language(), language)
        }
    }

    val all: List<SystemVoice> = TTSLanguage.entries.flatMap { language ->
        language.voices.map { SystemVoice(language, it) }
    }

    fun locale(language: TTSLanguage): Locale = locales.getValue(language)

    fun language(code: String?): TTSLanguage? = byCode[code?.lowercase()]

    fun availability(code: String?, country: String?): Int {
        val language = language(code) ?: return TextToSpeech.LANG_NOT_SUPPORTED
        val locale = locale(language)
        return if (locale.country.equals(country, true) || locale.getISO3Country().equals(country, true)) {
            TextToSpeech.LANG_COUNTRY_AVAILABLE
        } else {
            TextToSpeech.LANG_AVAILABLE
        }
    }

    // Settings checks the exact device locale even when a language-only match can speak it.
    fun availableLocales(device: Locale): ArrayList<String> {
        val codes = locales.values.mapTo(linkedSetOf()) { it.dataCode() }
        if (language(device.language) != null) {
            try {
                codes.add(device.dataCode())
            } catch (_: MissingResourceException) {
                // Some regions (e.g. es-419) have no ISO3 country code.
            }
        }
        return ArrayList(codes)
    }

    private fun Locale.dataCode() = if (country.isEmpty()) getISO3Language() else "${getISO3Language()}-${getISO3Country()}"
}
