package com.werkstattl.nativevoice.model

/** Pico has a separate graph and a distinct set of speakers for each language. */
enum class TTSLanguage(
    val code: String,
    val label: String,
    val voices: List<String>,
    val phonemizerVoice: String = code
) {
    GERMAN("de", "Deutsch", listOf("Anna", "Mia", "Lukas", "Paul")),
    ENGLISH("en", "English", listOf("Eleanor", "Edith", "Otis", "Frank"), "en-us"),
    SPANISH("es", "Español", listOf("Sofia", "Elena", "Pablo", "Mateo")),
    FRENCH("fr", "Français", listOf("Amelie", "Lea", "Theo", "Baptiste")),
    ITALIAN("it", "Italiano", listOf("Francesca", "Alessandro", "Giorgio", "Davide")),
    PORTUGUESE("pt", "Português (Brasil)", listOf("Juliana", "Larissa", "Gustavo", "Caio"), "pt-br"),
    RUSSIAN("ru", "Русский", listOf("Olga", "Tatiana", "Sergei", "Alexei")),
    HINDI("hi", "हिन्दी", listOf("Priya", "Arjun"));

    fun restoreVoice(saved: String?): String = saved?.takeIf { it in voices } ?: voices.first()

    companion object {
        fun restore(code: String?): TTSLanguage = entries.find { it.code == code } ?: ENGLISH
    }
}
