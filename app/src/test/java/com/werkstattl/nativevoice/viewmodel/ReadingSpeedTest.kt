package com.werkstattl.nativevoice.viewmodel

import com.werkstattl.nativevoice.audio.SpeechAudio
import com.werkstattl.nativevoice.audio.SpeechTempo
import com.werkstattl.nativevoice.model.TTSLanguage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReadingSpeedTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun liveChangeReusesTheRecordingAndMovesAllTimesTogether() {
        SpeechAudio(folder.root).use { audio ->
            audio.append(FloatArray(240_000), last = true)
            val state = TTSUiState(
                generatedAudio = audio, playbackPosition = 120_000, playbackDuration = audio.size,
                generationInfo = GenerationInfo(1f, "Anna", TTSLanguage.GERMAN, 10f, 3f, 24_000)
            )
            val fast = state.withSpeed(2.5f)
            assertSame(audio, fast.generatedAudio)
            assertEquals(48_000, fast.playbackPosition)
            assertEquals(96_000, fast.playbackDuration)
            assertEquals(2.5f, fast.generationInfo?.speed)
            assertEquals(4f, fast.generationInfo?.audioDuration)
            assertFalse(fast.isPlaying)
            assertFalse(fast.editedSinceReading)
            val playing = fast.copy(isPlaying = true).withSpeed(1f)
            assertTrue(playing.isPlaying)
            assertEquals(state.playbackPosition, playing.playbackPosition)
            assertEquals(state.playbackDuration, playing.playbackDuration)
        }
    }

    @Test
    fun tripleSpeedWorksForFreshReadingsReplaysAndLiveChanges() {
        val state = TTSUiState().withSpeed(3f)
        assertEquals(3f, state.controlSpeed)
        assertEquals(SpeechTempo(3f), state.generationTempo(null, null))
        assertEquals(SpeechTempo(3f), TTSUiState().generationTempo("Saved text", 3f))
        SpeechAudio(folder.root).use { audio ->
            audio.append(FloatArray(240_000), last = true)
            val slow = TTSUiState(generatedAudio = audio, tempo = SpeechTempo(0.5f),
                playbackPosition = 120_000, playbackDuration = audio.size)
            val fast = slow.withSpeed(3f)
            assertSame(audio, fast.generatedAudio)
            assertEquals(6f, fast.tempo.factor)
            assertEquals(20_000, fast.playbackPosition)
            assertEquals(40_000, fast.playbackDuration)
            assertEquals(slow.playbackPosition, fast.withSpeed(0.5f).playbackPosition)
        }
    }

    @Test
    fun pendingReplayUsesSavedRateWithoutChangingDefaultsAndRetainsItsSourceSpeed() {
        val pending = TTSUiState(speed = 1.5f, isGenerating = true, tempo = SpeechTempo(0.75f))
        assertEquals(1.5f, pending.speed)
        assertEquals(0.75f, pending.controlSpeed)
        val faster = pending.withSpeed(2.25f)
        assertEquals(3f, faster.tempo.factor)
        assertEquals(2.25f, faster.controlSpeed)
        assertNull(faster.generatedAudio)
        assertNull(faster.generationInfo)
    }

    @Test
    fun retainedReplayStillOwnsTheSliderAfterMediaControlsEnd() {
        SpeechAudio(folder.root).use { audio ->
            audio.append(FloatArray(24_000), last = true)
            val replay = TTSUiState(
                generatedAudio = audio, tempo = SpeechTempo(0.75f), speed = 1.5f,
                playbackPosition = audio.size, playbackDuration = audio.size, mediaActive = false
            )
            assertEquals(0.75f, replay.controlSpeed)
            assertEquals(1.5f, replay.speed)
            val faster = replay.withSpeed(2.25f)
            assertEquals(2.25f, faster.controlSpeed)
            assertEquals(faster.controlSpeed, faster.tempo.speed)
            assertEquals(faster.playbackDuration, faster.playbackPosition)
        }
    }

    @Test
    fun manualGenerationUsesTheSliderButNewSharesAndSavedReadingsDoNotInheritIt() {
        SpeechAudio(folder.root).use { audio ->
            val replay = TTSUiState(generatedAudio = audio, speed = 1.5f, tempo = SpeechTempo(0.75f))
            assertEquals(SpeechTempo(0.75f), replay.generationTempo(newText = null, savedSpeed = null))
            assertEquals(SpeechTempo(1.5f), replay.generationTempo(newText = "Share", savedSpeed = null))
            assertEquals(SpeechTempo(2f), replay.generationTempo(newText = "Saved", savedSpeed = 2f))
        }
    }

    @Test
    fun mediaControlsAloneDoNotGiveTheSliderToAnOldTempo() {
        val editor = TTSUiState(speed = 1.5f, tempo = SpeechTempo(0.75f), mediaActive = true)
        assertEquals(1.5f, editor.controlSpeed)
        assertEquals(editor.copy(speed = 2f), editor.withSpeed(2f))
    }

    @Test
    fun speedForAnEditedDraftDoesNotRetimeThePreviousRecording() {
        SpeechAudio(folder.root).use { audio ->
            audio.append(FloatArray(24_000), last = true)
            val previous = TTSUiState(
                generatedAudio = audio, editedSinceReading = true, playbackDuration = audio.size,
                speed = 1.5f, mediaActive = true,
                generationInfo = GenerationInfo(1f, "Anna", TTSLanguage.GERMAN, 1f, 0.3f, 24_000)
            )
            assertEquals(1.5f, previous.controlSpeed)
            assertEquals(previous.copy(speed = 2.5f), previous.withSpeed(2.5f))
        }
    }
}
