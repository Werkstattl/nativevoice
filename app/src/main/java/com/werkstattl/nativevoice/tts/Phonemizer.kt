package com.werkstattl.nativevoice.tts

import android.content.Context
import com.werkstattl.nativevoice.model.TTSLanguage
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class Phonemizer(private val context: Context) {
    private val lexicon by lazy {
        EnglishLexicon(context.assets.open("pico/en.tsv").bufferedReader().use { it.readText() })
    }

    private fun dataDirectory(): File {
        val root = context.noBackupFilesDir
        val directory = File(root, DATA)
        if (directory.isDirectory) return directory
        // Publish only a complete extraction, including after interrupted first runs.
        val temp = Files.createTempDirectory(root.toPath(), "ipa").toFile()
        try {
            ZipInputStream(context.assets.open("$DATA.zip").buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val file = temp.resolve(entry.name)
                    check(file.canonicalPath.startsWith(temp.canonicalPath + File.separator))
                    file.parentFile?.mkdirs()
                    file.outputStream().use { zip.copyTo(it) }
                }
            }
            check(temp.renameTo(directory) || directory.isDirectory) { "Cannot install pronunciation data" }
        } finally {
            temp.deleteRecursively()
        }
        return directory
    }

    suspend fun phonemize(
        sections: List<String>,
        language: TTSLanguage,
        onSection: suspend (index: Int, phones: String) -> Unit
    ) {
        val executable = File(context.applicationInfo.nativeLibraryDir, "libipa.so")
        // No shell, user text in stdin only. A single filter process serves the whole request.
        val process = ProcessBuilder(executable.path, dataDirectory().path, language.phonemizerVoice)
            .apply { environment().clear() }
            .redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
        try {
            process.outputStream.bufferedWriter().use { writer ->
                process.inputStream.bufferedReader().use { reader ->
                    fun pronounce(phrase: String): String {
                        writer.write(phrase)
                        writer.newLine()
                        writer.flush()
                        val ipa = reader.readLine() ?: error("Pronunciation failed for ${language.label}")
                        return TextProcessor.fold(ipa, language)
                    }

                    // Reinsert punctuation outside eSpeak so the model can express prosody.
                    fun phonesFor(section: String) = buildString {
                        fun appendPhrase(phrase: String) {
                            if (phrase.isBlank()) return
                            if (phrase.first() == ' ') append(' ')
                            val words = phrase.trim().split(' ')
                            if (language == TTSLanguage.ENGLISH) {
                                append(words.joinToString(" ") { word ->
                                    english(word) ?: pronounce(word)
                                })
                            } else {
                                append(pronounce(words.joinToString(" ")))
                            }
                            if (phrase.last() == ' ') append(' ')
                        }
                        var start = 0
                        for (mark in punctuation.findAll(section)) {
                            appendPhrase(section.substring(start, mark.range.first))
                            append(mark.value)
                            start = mark.range.last + 1
                        }
                        appendPhrase(section.substring(start))
                    }
                    for ((index, section) in sections.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        onSection(index, phonesFor(section))
                    }
                }
            }
        } finally {
            process.destroy()
        }
    }

    private fun english(word: String): String? {
        // Reduce common function words in connected speech, preserving capitals in names.
        return when (val lower = word.lowercase()) {
            "a" -> "ə"
            "the" -> "ðə"
            "of" -> "əv"
            "to" -> "tə"
            "and" -> "ənd"
            else -> lexicon.lookup(word) ?: if (word != lower) lexicon.lookup(lower) else null
        }
    }

    private companion object {
        const val DATA = "espeak-ng-1.52.0"
        // Keep decimal, grouping and time separators between digits.
        val punctuation = Regex("""[!?;…—"“”()]|(?<!\d)[.,:]|[.,:](?!\d)""")
    }
}
