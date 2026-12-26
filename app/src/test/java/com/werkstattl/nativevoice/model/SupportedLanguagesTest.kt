package com.werkstattl.nativevoice.model

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

class SupportedLanguagesTest {
    @Test
    fun catalogMatchesPicoVoiceNamesAndOrder() {
        val config = javaClass.getResourceAsStream("/voices.json")!!.bufferedReader().use {
            JsonParser.parseReader(it).asJsonObject
        }
        val catalog = config.getAsJsonObject("voices")
        assertEquals(catalog.keySet(), TTSLanguage.entries.map { it.code }.toSet())
        for (language in TTSLanguage.entries) {
            val names = catalog.getAsJsonArray(language.code).map { it.asJsonObject["name"].asString }
            assertEquals(names, language.voices)
        }
        assertEquals(30, TTSLanguage.entries.flatMap { it.voices }.toSet().size)
    }

    @Test
    fun restoresOnlyVoicesThatBelongToTheLanguage() {
        val german = TTSLanguage.restore("de")
        assertEquals(TTSLanguage.GERMAN, german)
        assertEquals("Paul", german.restoreVoice("Paul"))
        assertEquals("Anna", german.restoreVoice("F1.json"))
        assertEquals("Anna", german.restoreVoice("Eleanor"))
        assertEquals(TTSLanguage.ENGLISH, TTSLanguage.restore("ja"))
        assertEquals("Eleanor", TTSLanguage.restore(null).restoreVoice(null))
    }
}
