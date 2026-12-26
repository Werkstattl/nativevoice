package com.werkstattl.nativevoice.viewmodel

import com.werkstattl.nativevoice.audio.SpeechAudio
import com.werkstattl.nativevoice.audio.SpeechTempo
import com.werkstattl.nativevoice.model.TTSLanguage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WavExportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun onlyFinishedPremiumReadingsAllowOneExportAtATime() {
        SpeechAudio(folder.root).use { audio ->
            val state = TTSUiState(
                hasPremium = true, generatedAudio = audio, tempo = SpeechTempo(2f),
                generationInfo = GenerationInfo(2f, "Anna", TTSLanguage.GERMAN, 1f, 1f, 24_000)
            )
            assertFalse(state.canExportWav)
            audio.append(FloatArray(48_000), last = true)
            assertTrue(state.canExportWav)
            assertFalse(state.copy(hasPremium = false).canExportWav)
            assertFalse(state.copy(isGenerating = true).canExportWav)
            assertFalse(state.copy(generationInfo = null).canExportWav)
            assertFalse(state.copy(generatedAudio = null).canExportWav)
            for (action in WavExport.entries) {
                assertFalse(state.copy(wavExport = action).canExportWav)
            }
        }
    }
}
