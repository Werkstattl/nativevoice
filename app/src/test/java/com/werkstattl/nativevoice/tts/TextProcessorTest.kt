package com.werkstattl.nativevoice.tts

import com.werkstattl.nativevoice.model.TTSLanguage
import org.junit.Assert.*
import org.junit.Test

class TextProcessorTest {
    private val processor = TextProcessor(mapOf('a' to 43L, ' ' to 16L, '.' to 4L, 'ʏ' to 28L))

    @Test
    fun preservesAccentsAndReplacesLineBreaksAndControlCharacters() {
        assertEquals("Übermäßig schön!", TextProcessor.normalize(" U\u0308bermäßig\n\u0000 schön! "))
        assertEquals("नमस्ते.", TextProcessor.normalize("नमस्ते।"))
    }

    @Test
    fun separatesHeadingsAndParagraphsBeforeFoldingWhitespace() {
        val text = "\nKapitel eins\r\nU\u0308ber\tden Bergen.\n \nNeuer Absatz\rEnde\n"
        assertEquals(listOf("Kapitel eins", "Über den Bergen.", "Neuer Absatz", "Ende"),
            TextProcessor.sections(text))
        assertEquals(listOf("Kapitel eins", "U\u0308ber\tden Bergen.", "Neuer Absatz", "Ende"),
            TextProcessor.sourceRanges(text).map(text::substring))
    }

    @Test
    fun countsOnlyBreaksBeforeSpokenSectionsAndCapsLongRuns() {
        val text = "\n\nErster Satz. Zweiter Satz.\r\nTitel\n \t\nText\r\r\r\rEnde\u2028Zeile\u2029Absatz\n"
        val plan = TextProcessor.plan(text)
        assertEquals(listOf(0, 0, 1, 2, 3, 1, 2), plan.map { it.breaksBefore })
        assertEquals(plan.map { it.text }, TextProcessor.sourceRanges(text).map(text::substring))
        val long = TextProcessor.plan("Titel\n\n" + "Wort ".repeat(150))
        assertTrue(long.size > 2)
        assertEquals(2, long[1].breaksBefore)
        assertTrue(long.drop(2).all { it.breaksBefore == 0 })
        assertThrows(IllegalArgumentException::class.java) { TextProcessor.sections("\n … \n !!! \n") }
    }

    @Test
    fun foldsTiedPhonesAndLanguageSwitches() {
        assertEquals("ʦIʧ", TextProcessor.fold("t^sa^ɪt^ʃ", TTSLanguage.GERMAN))
        assertEquals("ʤˈO", TextProcessor.fold("d^ʒˈo^ʊ", TTSLanguage.ENGLISH))
        assertEquals("l", TextProcessor.fold("(^e^n)ɭ(^r^u)", TTSLanguage.RUSSIAN))
    }

    @Test
    fun looksUpFirstLastAndMissingEnglishWords() {
        val lexicon = EnglishLexicon("a\tə\nhello\thəlˈO\nworld\twˈɜɹld\n")
        assertEquals("ə", lexicon.lookup("a"))
        assertEquals("həlˈO", lexicon.lookup("hello"))
        assertEquals("wˈɜɹld", lexicon.lookup("world"))
        for (word in listOf("A", "hello!", "other", "zzz")) assertNull(lexicon.lookup(word))
    }

    @Test
    fun framesEachSequenceUsingPicoEndAndPaddingTokens() {
        assertArrayEquals(longArrayOf(0, 43, 16, 28, 4, 10, 0), processor.tokenize("a ☀ʏ.").single())
        assertThrows(IllegalArgumentException::class.java) { processor.tokenize("☀ ...") }
    }

    @Test
    fun cutsAtSentencesThenSpacesAndBoundsUnbrokenInput() {
        val parts = processor.tokenize("a. " + "a ".repeat(175) + "a".repeat(800))
        assertArrayEquals(longArrayOf(0, 43, 4, 10, 0), parts.first())
        assertEquals(976, parts.sumOf { ids -> ids.count { it == 43L } })
        assertTrue(parts.all { it.size in 4..353 && it.first() == 0L && it[it.size - 2] == 10L })
    }

    @Test
    fun firstSentenceIsIndependentOfTheArticleLengthAndLanguage() {
        val openings = listOf(
            "Morgen fahren wir mit dem ersten Zug nach Salzburg.",
            "Herr Dr. Hahn bezahlt 2.50 Euro.",
            "We arrive at 10:30 in the morning!",
            "Sie fragt: „Wann geht es los?“",
            "¿Dónde está la estación?",
            "आपका दिन शुभ हो।"
        )
        for (opening in openings) {
            val text = opening + " Weitere Sätze folgen hier. ".repeat(100)
            val sections = TextProcessor.sections(text)
            assertEquals(TextProcessor.normalize(opening), sections.first())
            assertEquals(TextProcessor.normalize(text), sections.joinToString(" "))
        }
    }

    @Test
    fun boundsTheFirstClauseAndPreservesEveryWordEvenWithoutPunctuation() {
        for (length in 85..175) {
            val text = ("A".repeat(length) + " next   phrase and another\n").repeat(4)
            assertEquals(TextProcessor.normalize(text), TextProcessor.sections(text).joinToString(" "))
        }
        val words = "keep every word in the passage ".repeat(500)
        val sections = TextProcessor.sections(words)
        assertTrue(sections.first().length <= 96)
        assertTrue(sections.all { it.length <= 220 })
        assertEquals(words.trim(), sections.joinToString(" "))
        assertEquals(listOf("Hallo!"), TextProcessor.sections("Hallo!"))
        assertThrows(IllegalArgumentException::class.java) { TextProcessor.sections(" … !!! ") }
    }

    @Test
    fun lineEdgesKeepQuietConsonantsAndLeaveOrdinaryBatchesAlone() {
        val samples = FloatArray(24_000) { 0.001f }
        samples[8000] = 0.75f
        samples[8500] = -0.5f
        assertSame(samples, PicoAudio.lineEdges(samples, false, false).samples)
        val trimmed = PicoAudio.lineEdges(samples, true, true)
        assertEquals(1440, trimmed.lead)
        assertEquals(1440, trimmed.tail)
        assertEquals(1440 + 501 + 1440, trimmed.samples.size)
        assertEquals(0f, trimmed.samples.first(), 0f)
        assertEquals(0f, trimmed.samples.last(), 0f)
        assertEquals(0.001f, trimmed.samples[1300], 0f)
        assertEquals(0.75f, trimmed.samples[1440], 0f)
        assertEquals(-0.5f, trimmed.samples[1940], 0f)
        val short = floatArrayOf(0f, 0.2f, 0f)
        assertEquals(PicoAudio.Batch(short, 1, 0), PicoAudio.lineEdges(short, true, false))
        val quiet = FloatArray(5000) { 0.001f }
        assertSame(quiet, PicoAudio.lineEdges(quiet, true, true).samples)
    }

    @Test
    fun trimsDurationFramesClipsAndFades() {
        val durations = longArrayOf(3, 5, 2)
        val first = PicoAudio.finish(FloatArray(1000) { 2f }, durations, true)
        val later = PicoAudio.finish(FloatArray(1000) { 2f }, durations, false)
        assertEquals(900, first.size)
        assertEquals(700, later.size)
        assertEquals(0f, first.first(), 0f)
        assertEquals(0f, later.last(), 0f)
        assertEquals(1f, later[300], 0f)
    }
}
