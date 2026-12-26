package com.werkstattl.nativevoice.audio

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

private const val SHARE_DIR = "shared_wav"

// Recipients may open the URI after the chooser closes. Never reuse their filename.
internal fun pruneSharedWavs(cacheDir: File) {
    val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
    cacheDir.resolve(SHARE_DIR).listFiles()?.forEach { file ->
        if (file.isFile && file.lastModified() < cutoff) file.delete()
    }
}

internal fun SpeechAudio.writeSharedWav(cacheDir: File, sampleRate: Int, tempo: SpeechTempo): File {
    pruneSharedWavs(cacheDir)
    val directory = cacheDir.resolve(SHARE_DIR)
    check(directory.mkdirs() || directory.isDirectory)
    val file = File.createTempFile("NativeVoice-", ".wav", directory)
    try {
        file.outputStream().use { writeWav(it, sampleRate, tempo) }
        check(file.isFile) { "Android reclaimed the shared WAV" }
        return file
    } catch (error: Exception) {
        file.delete()
        throw error
    }
}

internal suspend fun SpeechAudio.shareWav(
    cacheDir: File, sampleRate: Int, tempo: SpeechTempo, openChooser: (File) -> Unit
) {
    var pending: File? = null
    try {
        // Assign before switching back: the caller may be cancelled during the dispatch.
        withContext(Dispatchers.IO) { pending = writeSharedWav(cacheDir, sampleRate, tempo) }
        openChooser(checkNotNull(pending))
        pending = null
    } finally {
        pending?.let { file -> withContext(NonCancellable + Dispatchers.IO) { file.delete() } }
    }
}
