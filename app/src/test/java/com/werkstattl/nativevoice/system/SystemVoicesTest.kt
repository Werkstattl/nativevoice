package com.werkstattl.nativevoice.system

import android.speech.tts.TextToSpeech
import com.werkstattl.nativevoice.model.TTSLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class SystemVoicesTest {
    @Test
    fun everyBundledSpeakerHasAStableUniqueNameAndLocale() {
        val voices = SystemVoices.all
        assertEquals(TTSLanguage.entries.sumOf { it.voices.size }, voices.map { it.name }.toSet().size)
        for (language in TTSLanguage.entries) {
            val locale = SystemVoices.locale(language)
            val speakers = voices.filter { it.language == language }
            assertEquals(language.voices, speakers.map { it.speaker })
            for (voice in speakers) {
                assertEquals(locale, voice.locale)
                assertEquals("${locale.toLanguageTag()}-${voice.speaker}", voice.name)
            }
        }
        assertEquals("de-DE-Anna", SystemVoice(TTSLanguage.GERMAN, "Anna").name)
    }

    @Test
    fun acceptsAndroidAndStandardLocaleCodesWithoutClaimingOtherAccents() {
        for (language in TTSLanguage.entries) {
            val locale = SystemVoices.locale(language)
            assertEquals(language, SystemVoices.language(language.code))
            assertEquals(language, SystemVoices.language(locale.getISO3Language()))
            assertEquals(TextToSpeech.LANG_COUNTRY_AVAILABLE,
                SystemVoices.availability(locale.getISO3Language(), locale.getISO3Country()))
            assertEquals(TextToSpeech.LANG_AVAILABLE, SystemVoices.availability(language.code, null))
        }
        assertEquals(TextToSpeech.LANG_COUNTRY_AVAILABLE, SystemVoices.availability("PT", "br"))
        assertEquals(TextToSpeech.LANG_AVAILABLE, SystemVoices.availability("por", "PRT"))
        assertEquals(TextToSpeech.LANG_AVAILABLE, SystemVoices.availability("deu", "AUT"))
        assertEquals(TextToSpeech.LANG_AVAILABLE, SystemVoices.availability("en", ""))
    }

    @Test
    fun unsupportedLanguagesDoNotFallBackToEnglish() {
        for (code in listOf(null, "", "ja", "jpn", "en-US")) {
            assertNull(SystemVoices.language(code))
            assertEquals(TextToSpeech.LANG_NOT_SUPPORTED, SystemVoices.availability(code, "USA"))
        }
    }

    @Test
    fun settingsGetsIso3LocalesPlusTheSupportedDeviceLocaleOnlyOnce() {
        val bundled = setOf("deu-DEU", "eng-USA", "spa-ESP", "fra-FRA", "ita-ITA", "por-BRA", "rus-RUS", "hin-IND")
        assertEquals(bundled, SystemVoices.availableLocales(Locale.JAPAN).toSet())
        assertEquals(bundled.size, SystemVoices.availableLocales(Locale.US).size)
        assertEquals(bundled + "deu-AUT", SystemVoices.availableLocales(Locale.forLanguageTag("de-AT")).toSet())
        assertEquals(bundled + "deu", SystemVoices.availableLocales(Locale.GERMAN).toSet())
        assertEquals(bundled, SystemVoices.availableLocales(Locale.forLanguageTag("es-419")).toSet())
    }
}
