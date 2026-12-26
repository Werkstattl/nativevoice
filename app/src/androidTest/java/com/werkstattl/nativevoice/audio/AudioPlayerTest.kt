package com.werkstattl.nativevoice.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.tts.PicoAudio
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioPlayerTest {
    @Test
    fun aSlowProducerDoesNotEndPlaybackAndASubsequentSectionResumesIt() = runBlocking {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val player = AudioPlayer(PicoAudio.SAMPLE_RATE, CoroutineScope(coroutineContext + Dispatchers.Main))
        val position = MutableStateFlow(0)
        val complete = CompletableDeferred<Boolean>()
        player.onPositionUpdate = { position.value = it }
        player.onPlaybackComplete = { complete.complete(true) }
        player.onPlaybackError = { complete.complete(false) }
        SpeechAudio(dir).use { audio ->
            val samples = FloatArray(PicoAudio.SAMPLE_RATE / 2)
            audio.append(samples, last = false)
            withContext(Dispatchers.Main) { player.play(audio, 0) }
            try {
                withTimeout(5_000) { position.first { it > 0 } }
                delay(800)
                assertFalse(complete.isCompleted)
                assertTrue(position.value in 1..audio.size)
                audio.append(samples, last = true)
                withTimeout(5_000) { position.first { it > samples.size } }
                assertTrue(withTimeout(5_000) { complete.await() })
            } finally {
                withContext(Dispatchers.Main) { player.pause() }
            }
        }
    }
}
