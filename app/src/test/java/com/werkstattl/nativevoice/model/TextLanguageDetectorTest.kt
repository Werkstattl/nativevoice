package com.werkstattl.nativevoice.model

import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextLanguageDetectorTest {
    private val detector = TextLanguageDetector(checkNotNull(javaClass.getResourceAsStream("/profiles.bin")))

    @Test
    fun detectsAllVoiceLanguagesFromOrdinarySentences() {
        val samples = mapOf(
            "de" to "Morgen fahren wir mit dem Zug von Salzburg nach Wien.",
            "en" to "Please read the next paragraph while I finish packing.",
            "es" to "Me gustaría escuchar un cuento antes de dormir.",
            "fr" to "Nous partirons demain matin pour visiter la vieille ville.",
            "it" to "Vorrei ascoltare questo articolo mentre torno a casa.",
            "pt" to "Você pode ler este texto enquanto eu preparo o café?",
            "ru" to "Сегодня мы отправимся на прогулку по городу.",
            "hi" to "आज सुबह हम अपने दोस्तों के साथ घूमने गए।"
        )
        assertEquals(TTSLanguage.entries.map { it.code }.toSet(), samples.keys)
        for ((language, text) in samples) assertEquals(text, language, detector.detect(text)?.code)
    }

    @Test
    fun recognisesShortSelectionsAndNormalizesOnlyTheSample() {
        val samples = listOf(
            "de" to "Hallo Welt!", "de" to "Guten Morgen", "de" to "Wie geht es dir?",
            "en" to "Hello world!", "en" to "How are you?", "es" to "¡Hola mundo!",
            "fr" to "Bonjour le monde", "it" to "Ciao mondo!", "pt" to "Olá, mundo!",
            "ru" to "Привет, мир!", "hi" to "नमस्ते दुनिया"
        )
        for ((code, text) in samples) {
            val selection = Normalizer.normalize(text.uppercase(), Normalizer.Form.NFD)
            assertEquals(text, code, detector.detect(selection)?.code)
        }
    }

    @Test
    fun ignoresLinksEmailAndNumbersAndBoundsHugeInputs() {
        val text = "https://example.org/how-to-get-started?lang=en\nHeute scheint die Sonne über Wien."
        assertEquals(TTSLanguage.GERMAN, detector.detect(text))
        assertEquals(TTSLanguage.ENGLISH, detector.detect("hallo@welt.de This is a long article. ".repeat(5000)))
        assertEquals(TTSLanguage.SPANISH, detector.detect("¡Buenos días! ¿Cómo estás? 🇪🇸 2026"))
    }

    @Test
    fun leavesAmbiguousAndUnsupportedSelectionsToTheUser() {
        listOf(
            "", "  ", "☕ 123,45", "OK", "Android", "La casa", "Paris Berlin",
            "https://example.com/this-is-a-test", "hello@my-company.com", "www.hello.world",
            "Dit is een Nederlandse zin.", "Dzień dobry, jak się masz?",
            "こんにちは、今日はいい天気ですね。", "مرحبًا، كيف حالك اليوم؟"
        ).forEach { assertNull(it, detector.detect(it)) }
    }
}
