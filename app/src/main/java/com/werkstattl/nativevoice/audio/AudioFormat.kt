package com.werkstattl.nativevoice.audio

enum class AudioFormat(val extension: String, val mimeType: String, val displayName: String) {
    WAV("wav", "audio/wav", "WAV"),
    M4A("m4a", "audio/mp4", "M4A")
}
