package com.werkstattl.nativevoice

import android.Manifest
import android.content.Intent
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.audio.SpeechAudioFocus
import com.werkstattl.nativevoice.preferences.AppPreferences
import com.werkstattl.nativevoice.viewmodel.TTSUiState
import com.werkstattl.nativevoice.viewmodel.TTSViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = AppPreferences(context)
    private var before = 0
    private val text = "Die Sonne geht über den Bergen auf. Am Bahnhof warten wir auf den Zug nach Wien. ".repeat(6)

    private fun share(value: String) = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        setPackage(context.packageName)
        putExtra(Intent.EXTRA_TEXT, value)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun reading(test: suspend (ActivityScenario<MainActivity>, TTSViewModel) -> Unit) = runBlocking {
        val accepted = prefs.hasAcceptedTerms.first()
        before = prefs.successfulSpeechGenerations.first()
        prefs.setHasAcceptedTerms(true)
        prefs.setVoice("de", "Paul", autoDetectLanguage = false)
        prefs.setSpeechSpeed(1f)
        try {
            ActivityScenario.launch<MainActivity>(share(text).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)).use { scenario ->
                lateinit var vm: TTSViewModel
                scenario.onActivity { vm = ViewModelProvider(it)[TTSViewModel::class.java] }
                try {
                    vm.await { it.inputText == text && it.isPlaying && it.playbackPosition > 0 }
                    test(scenario, vm)
                } finally {
                    instrumentation.runOnMainSync { vm.stopAudio() }
                }
            }
        } finally {
            prefs.setHasAcceptedTerms(accepted)
        }
    }

    @Test
    fun liveTempoChangesPreserveTheReadingWhilePlayingAndPaused() = reading { scenario, vm ->
        val audio = checkNotNull(vm.uiState.value.generatedAudio)
        scenario.onActivity { vm.updateSpeed(2.5f) }
        val fast = vm.await {
            it.generationInfo?.speed == 2.5f && it.generationCount == before + 1 && it.playbackPosition > 0
        }
        assertSame(audio, fast.generatedAudio)
        assertEquals(audio.size / 2.5, fast.playbackDuration.toDouble(), 0.51)
        scenario.onActivity {
            vm.playPauseAudio()
            vm.seekTo(fast.sampleRate)
            vm.updateSpeed(1.25f)
        }
        val paused = vm.uiState.value
        assertFalse(paused.isPlaying)
        assertSame(audio, paused.generatedAudio)
        assertEquals(2 * fast.sampleRate, paused.playbackPosition)
        scenario.onActivity { vm.playPauseAudio() }
        vm.await { it.isPlaying && it.playbackPosition > paused.playbackPosition }
        assertEquals(before + 1, prefs.successfulSpeechGenerations.first())
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun systemPlayerControlsSpeechWithTheActivityStopped() = reading { scenario, vm ->
        val sessionManager = context.getSystemService(MediaSessionManager::class.java)
        instrumentation.uiAutomation.adoptShellPermissionIdentity(Manifest.permission.MEDIA_CONTENT_CONTROL)
        try {
            scenario.moveToState(Lifecycle.State.CREATED)
            val initial = vm.uiState.value
            vm.await { it.playbackPosition > initial.playbackPosition && it.playbackDuration > 20 * it.sampleRate }
            fun controller(): MediaController? =
                sessionManager.getActiveSessions(null).find { it.packageName == context.packageName }
            val player = requireNotNull(controller())
            assertEquals("NativeVoice", requireNotNull(player.metadata).getString(MediaMetadata.METADATA_KEY_TITLE))
            assertFalse(requireNotNull(player.metadata).description.toString().contains("Sonne"))
            val transport = player.transportControls
            transport.pause()
            val paused = vm.await { !it.isPlaying && it.mediaActive }
            val from = paused.playbackPosition
            transport.fastForward()
            vm.await { it.playbackPosition == from + 15 * paused.sampleRate && !it.isPlaying }
            transport.rewind()
            vm.await { it.playbackPosition == from && !it.isPlaying }
            vm.await { !it.isGenerating }
            transport.seekTo(Long.MAX_VALUE)
            vm.await { it.mediaActive && !it.isPlaying && it.playbackPosition == it.playbackDuration }
            transport.rewind()
            vm.await { it.playbackPosition == it.playbackDuration - 15 * it.sampleRate }
            transport.seekTo(2400)
            vm.await { it.playbackPosition == 24 * it.sampleRate / 10 }
            transport.play()
            vm.await { it.isPlaying && it.playbackPosition > 3 * it.sampleRate }
            assertEquals(PlaybackState.STATE_PLAYING, player.playbackState?.state)
            transport.stop()
            vm.await { !it.mediaActive && !it.isPlaying && it.playbackPosition == 0 }
            withTimeout(5_000) { while (controller() != null) delay(50) }
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
    }

    @Test
    fun transientAudioFocusLossPausesAndOnlyAutomaticPausesResume() = reading { _, vm ->
        val manager = context.getSystemService(AudioManager::class.java)
        val other = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(SpeechAudioFocus.attributes)
            .setOnAudioFocusChangeListener { }
            .build()
        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(other))
            val position = vm.await { !it.isPlaying && it.mediaActive }.playbackPosition
            manager.abandonAudioFocusRequest(other)
            vm.await { it.isPlaying && it.playbackPosition > position }
            instrumentation.runOnMainSync { vm.playPauseAudio() }
            assertFalse(vm.uiState.value.isPlaying)
            manager.requestAudioFocus(other)
            manager.abandonAudioFocusRequest(other)
            delay(300)
            assertFalse(vm.uiState.value.isPlaying)
        } finally {
            manager.abandonAudioFocusRequest(other)
        }
    }

    @Test
    fun linkOnlyShareLeavesTheDraftPlaybackAndHistoryIntact() = reading { _, vm ->
        val original = vm.await { it.generationInfo != null && it.generationCount == before + 1 }
        context.startActivity(share("https://example.org/article#section"))
        withTimeout(5_000) {
            val title = context.getString(R.string.only_link)
            while (instrumentation.uiAutomation.rootInActiveWindow?.containsLabel(title) != true) delay(100)
        }
        val state = vm.uiState.value
        assertEquals(text, state.inputText)
        assertSame(original.generatedAudio, state.generatedAudio)
        assertEquals(before + 1, state.generationCount)
        assertTrue(state.isPlaying)
        assertFalse(vm.libraryState.value!!.items.any { it.preview.contains("example.org/article") })
    }

    private fun AccessibilityNodeInfo.containsLabel(label: String): Boolean =
        text?.toString() == label || (0 until childCount).any { getChild(it)?.containsLabel(label) == true }

    private suspend fun TTSViewModel.await(condition: (TTSUiState) -> Boolean) =
        withTimeout(25_000) { uiState.first(condition) }
}
