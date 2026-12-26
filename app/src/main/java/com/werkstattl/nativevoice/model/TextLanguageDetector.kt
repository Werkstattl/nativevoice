package com.werkstattl.nativevoice.model

import java.io.DataInputStream
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale

/** Returns null when the user’s preferred language is safer than an automatic switch. */
internal class TextLanguageDetector(input: InputStream) {
    private val languages: List<TTSLanguage?>
    private val weights: Map<String, ByteArray>

    init {
        DataInputStream(input.buffered()).use { stream ->
            val supported = TTSLanguage.entries.associateBy { it.code }
            languages = stream.readUTF().split(' ').map { supported[it] }
            val size = stream.readInt()
            weights = buildMap(size) {
                repeat(size) {
                    put(stream.readUTF(), ByteArray(languages.size).also(stream::readFully))
                }
            }
        }
    }

    fun detect(text: String): TTSLanguage? {
        // Bound the work on every edit. Only this sample is normalized, never the TTS input.
        val sample = Normalizer.normalize(text.take(2048), Normalizer.Form.NFC).lowercase(Locale.ROOT)
        val words = word.findAll(links.replace(sample, " ")).map { it.value }.toList()
        if (words.size < 2 || words.sumOf { it.length } < 7) return null

        // The build stores log weights in tenths. Give supported languages a small prior.
        val scores = IntArray(languages.size) { if (languages[it] == null) -30 else 0 }
        val seen = hashSetOf<String>()
        var matches = 0
        for (token in words) {
            val padded = " $token "
            for (length in 2..3) {
                for (start in 0..padded.length - length) {
                    val gram = padded.substring(start, start + length)
                    if (!seen.add(gram)) continue
                    val row = weights[gram] ?: continue
                    matches++
                    for (i in scores.indices) scores[i] += row[i].toInt()
                }
            }
        }
        if (matches < seen.size / 2) return null

        // Greetings in very short selections can be more distinctive than individual trigrams.
        if (words.size <= 4) {
            for (i in scores.indices) {
                val clues = greetings[languages[i]] ?: continue
                if (words.any { it in clues }) scores[i] += 60
            }
        }
        val best = scores.indices.maxBy { scores[it] }
        val runnerUp = scores.indices.filter { it != best }.maxOf { scores[it] }
        // Require a clear lead even on small samples and reject near-ties on longer ones.
        if (scores[best] - runnerUp < maxOf(40, scores[best] / 60)) return null
        return languages[best]
    }

    private companion object {
        val links = Regex("""(?:https?://|www\.)\S+|[\w.+-]+@[\w.-]+""")
        val word = Regex("""\p{L}[\p{L}\p{M}]*""")
        val greetings = mapOf(
            TTSLanguage.GERMAN to setOf("hallo", "guten", "danke"),
            TTSLanguage.ENGLISH to setOf("hello", "thanks"),
            TTSLanguage.SPANISH to setOf("hola", "gracias"),
            TTSLanguage.FRENCH to setOf("bonjour", "merci"),
            TTSLanguage.ITALIAN to setOf("ciao", "grazie"),
            TTSLanguage.PORTUGUESE to setOf("olá", "obrigado", "obrigada"),
            TTSLanguage.RUSSIAN to setOf("привет", "спасибо"),
            TTSLanguage.HINDI to setOf("नमस्ते", "धन्यवाद")
        )
    }
}
