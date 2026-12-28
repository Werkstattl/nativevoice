package com.werkstattl.nativevoice.tts

import com.werkstattl.nativevoice.model.TTSLanguage
import java.text.Normalizer

/** KittenTTS 2 Pico's v1 phoneme alphabet and sequence framing. */
internal class TextProcessor(private val vocab: Map<Char, Long>) {
    fun tokenize(phones: String): List<LongArray> {
        val clean = phones.filter { it in vocab }.trim()
        require(clean.any { it.isLetter() }) { "Please enter text that can be spoken." }
        return split(clean).map { chunk ->
            // The final 10 is part of the model protocol, even for punctuated sentences.
            LongArray(chunk.length + 3).also { ids ->
                chunk.forEachIndexed { index, c -> ids[index + 1] = vocab.getValue(c) }
                ids[ids.lastIndex - 1] = 10
            }
        }
    }

    private fun split(text: String): List<String> {
        val chunks = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + MAX_PHONES, text.length)
            if (end < text.length) {
                val space = text.lastIndexOf(' ', end)
                val sentence = (end downTo start + 1).firstOrNull {
                    text[it] == ' ' && text[it - 1] in ".!?…"
                }
                end = sentence ?: space.takeIf { it > start } ?: end
            }
            chunks.add(text.substring(start, end).trimEnd())
            start = end
            while (start < text.length && text[start] == ' ') start++
        }
        return chunks
    }

    companion object {
        const val MAX_PHONES = 350
        private const val START_CHARS = 96
        private const val SECTION_CHARS = 220
        private val abbreviation = Regex(
            """(?i)(?:\p{L}|\d{1,2}|dr|prof|hr|fr|mr|mrs|ms|st|sr|sra|mme|bzw|ca|etc|z\.b|e\.g|i\.e)\."""
        )
        private val whitespace = Regex("""[\p{Z}\p{C}\s]+""")
        private val flags = Regex("""\(\^?[a-z](?:\^?[a-z-])+\)""")
        private val syllabic = Regex("""(\S)̩""")
        private val substitutions = mapOf(
            "a^ɪ" to "I", "a^ʊ" to "W", "d^ʒ" to "ʤ", "e^ɪ" to "A",
            "o^ʊ" to "O", "t^ʃ" to "ʧ", "ɔ^ɪ" to "Y"
        )
        private val multilingual = mapOf(
            "d^z" to "ʣ", "ə^ʊ" to "Q", "s^s" to "S", "t^s" to "ʦ",
            "ɭ" to "l", "ɫ" to "l", "ɵ" to "ø", "ε" to "ɛ"
        )
        private val american = mapOf(
            "ʔˌn̩" to "ʔn", "ʔn̩" to "ʔn", "ə^l" to "ᵊl", "ʲo" to "jo", "ʲə" to "jə",
            "ʲ" to "", "ɚ" to "əɹ", "r" to "ɹ", "x" to "k", "ç" to "k",
            "ɐ" to "ə", "ɬ" to "l", "̃" to "", "e" to "A", "ɜːɹ" to "ɜɹ",
            "ɜː" to "ɜɹ", "ɪə" to "iə", "ː" to "", "o" to "ɔ", "ɾ" to "T", "ʔ" to "t"
        )

        fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)
            .replace(whitespace, " ").trim().replace('’', '\'')
            .replace('«', '“').replace('»', '”').replace('।', '.').replace('–', '—')

        // Split before pronunciation so even long articles can start after one short sentence.
        // Keep the second batch small too, as it has only the first sentence to catch up.
        fun sections(text: String): List<String> = plan(text).map { it.text }

        data class Section(val text: String, val breaksBefore: Int)
        private val lineBreak = Regex("""\r\n|[\r\n\u0085\u2028\u2029]""")

        // Section boundaries fall between words. Walk the original UTF-16 spans in lockstep
        // so NFC composition, folded punctuation and collapsed whitespace never shift markers.
        fun sourceRanges(text: String): List<IntRange> = buildList {
            val words = Regex("""[^\p{Z}\p{C}\s]+""").findAll(text).iterator()
            plan(text) { part, spoken ->
                var word = words.next()
                val start = word.range.first
                repeat(part.count { it == ' ' }) { word = words.next() }
                if (spoken) add(start..word.range.last)
            }
        }

        fun plan(text: String, onPart: ((String, Boolean) -> Unit)? = null): List<Section> {
            val sections = mutableListOf<Section>()
            var breaks = 0
            var start = 0
            fun addLine(end: Int) {
                val input = normalize(text.substring(start, end))
                splitLine(input, sections.size) { part, spoken ->
                    if (spoken) {
                        sections.add(Section(part, breaks))
                        breaks = 0
                    }
                    onPart?.invoke(part, spoken)
                }
            }
            // Count CRLF once, including blank lines containing horizontal whitespace.
            for (match in lineBreak.findAll(text)) {
                addLine(match.range.first)
                if (sections.isNotEmpty()) {
                    val count = if (match.value == "\u2029") 2 else 1
                    breaks = (breaks + count).coerceAtMost(3)
                }
                start = match.range.last + 1
            }
            addLine(text.length)
            require(sections.isNotEmpty()) { "Please enter text that can be spoken." }
            return sections
        }

        private inline fun splitLine(input: String, previous: Int, onPart: (String, Boolean) -> Unit) {
            var spokenCount = previous
            var start = 0
            while (start < input.length) {
                val limit = start + if (spokenCount < 2) START_CHARS else SECTION_CHARS
                var end = start
                var sentence = start
                var clause = start
                while (end < input.length) {
                    val next = if (end == start) start else end + 1
                    val space = input.indexOf(' ', next).let { if (it == -1) input.length else it }
                    if (space > limit && end > start) break
                    val word = input.substring(next, space).trimEnd('"', '“', '”', '\'', ')', ']')
                    end = space
                    if (word.endsWith('!') || word.endsWith('?') || word.endsWith('…') ||
                        (word.endsWith('.') && !abbreviation.matches(word))
                    ) {
                        sentence = end
                        if (spokenCount == 0) break
                    } else if (word.isNotEmpty() && word.last() in ",;:—") {
                        clause = end
                    }
                    if (end >= limit) break
                }
                if (end < input.length) {
                    if (sentence > start) end = sentence
                    else if (clause > (start + limit) / 2) end = clause
                }
                val section = input.substring(start, end)
                val spoken = section.any { it.isLetterOrDigit() }
                if (spoken) spokenCount++
                onPart(section, spoken)
                start = end + 1
            }
        }

        // Adapted from KittenML's phonemize_v1 and Misaki's EspeakG2P / EspeakFallback.
        fun fold(ipa: String, language: TTSLanguage): String {
            var result = ipa.replace(flags, "")
            for ((from, to) in substitutions) result = result.replace(from, to)
            val english = language == TTSLanguage.ENGLISH
            for ((from, to) in if (english) american else multilingual) result = result.replace(from, to)
            if (english) result = result.replace(syllabic, "ᵊ$1")
            return result.replace("^", "").replace("-", "").trim()
        }
    }
}

/** Search the sorted UTF-8 asset without building a 200,000-entry object graph. */
internal class EnglishLexicon(private val entries: String) {
    fun lookup(word: String): String? {
        var low = 0
        var high = entries.length
        while (low < high) {
            val mid = (low + high) ushr 1
            val start = entries.lastIndexOf('\n', mid - 1) + 1
            val tab = entries.indexOf('\t', start)
            val end = entries.indexOf('\n', tab)
            val comparison = entries.substring(start, tab).compareTo(word)
            when {
                comparison < 0 -> low = end + 1
                comparison > 0 -> high = start
                else -> return entries.substring(tab + 1, end)
            }
        }
        return null
    }
}
