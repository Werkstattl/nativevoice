package com.werkstattl.nativevoice

import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.text.SpannableString
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.model.TTSLanguage
import com.werkstattl.nativevoice.preferences.AppPreferences
import com.werkstattl.nativevoice.viewmodel.TTSUiState
import com.werkstattl.nativevoice.viewmodel.TTSViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedTextTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val preferences = AppPreferences(context)

    private fun share(text: CharSequence) = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        setPackage(context.packageName)
        putExtra(Intent.EXTRA_TEXT, text)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test
    fun onlyPlainTextResolvesAndOnlyLiteralTextIsRead() {
        val text = "Grüße aus Wien!\nEin zweiter Satz."
        val intent = share(SpannableString(text))
        val manager = context.packageManager
        assertEquals(
            MainActivity::class.java.name,
            manager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name
        )
        assertEquals(text, intent.sharedText())
        assertNull(share(" ").sharedText())
        assertNull(share(text).setAction(Intent.ACTION_MAIN).sharedText())
        assertNull(share(text).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).sharedText())
        val image = share(text).setType("image/png")
        assertNull(manager.resolveActivity(image, PackageManager.MATCH_DEFAULT_ONLY))
        assertNull(image.sharedText())

        intent.clipData = ClipData.newPlainText("selection", "Fallback")
        assertEquals(text, intent.sharedText())
        intent.removeExtra(Intent.EXTRA_TEXT)
        assertEquals("Fallback", intent.sharedText())
        intent.clipData = ClipData.newRawUri("file", Uri.parse("content://example/document"))
        assertNull(intent.sharedText())
    }

    @Test
    fun formattedTextAndAndroidSelectionUseOnlyLiteralText() {
        val passage = "Ein sonniger Tag."
        val html = share(passage).setType("text/html")
            .putExtra(Intent.EXTRA_HTML_TEXT, "<b>ignored</b>")
        assertEquals(passage, html.sharedText())
        html.removeExtra(Intent.EXTRA_TEXT)
        html.putExtra(Intent.EXTRA_HTML_TEXT, "<p>Ein <b>sonniger</b> Tag.</p>")
        assertEquals(passage, html.sharedText())
        assertEquals(passage, share("<p>Ein <i>sonniger</i> Tag.</p>").setType("text/html").sharedText())
        val selection = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            setPackage(context.packageName)
            type = "text/plain"
            putExtra(Intent.EXTRA_PROCESS_TEXT, SpannableString(passage))
        }
        assertEquals(
            ReadSelectionActivity::class.java.name,
            context.packageManager.resolveActivity(selection, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name
        )
        assertEquals(passage, selection.sharedText())
        selection.removeExtra(Intent.EXTRA_PROCESS_TEXT)
        assertNull(selection.sharedText())
    }

    @Test
    fun browserSelectionExcludesHighlightLinkButPreservesThePassage() {
        val passage = "Heute scheint die Sonne über Wien."
        assertEquals(passage, share("\"$passage\"\n").sharedText())
        val quoted = "Sie sagt: „Guten Morgen!“\nBesuche https://example.com/ für mehr."
        val link = "https://example.com/story#page:~:text=Sie%20sagt"
        assertEquals(quoted, share("\"$quoted\"\r\n $link").sharedText())
        assertEquals(quoted, share(quoted).sharedText())
        assertEquals("\"$passage\"", share("\"$passage\"").sharedText())
        assertEquals(link, share(link).sharedText())
    }

    @Test
    fun shareWaitsForConsentAndSettingsAndPlaysOnlyOncePerDelivery() = runBlocking<Unit> {
        val accepted = preferences.hasAcceptedTerms.first()
        val before = preferences.successfulSpeechGenerations.first()
        try {
            preferences.setHasAcceptedTerms(false)
            preferences.setInputText("Earlier draft")
            preferences.setVoice("de", "Paul")
            preferences.setSpeechSpeed(1.25f)
            val text = "Heute scheint die Sonne über den Bergen. Die Wiesen sind grün."
            val launch = share(text).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ActivityScenario.launch<MainActivity>(launch).use { scenario ->
                val vm = scenario.viewModel()
                vm.await { it.isInitialized }
                instrumentation.waitForIdleSync()
                assertEquals("Earlier draft", vm.uiState.value.inputText)
                assertFalse(vm.uiState.value.isGenerating)
                assertNull(vm.uiState.value.generationInfo)

                scenario.recreate()
                preferences.setHasAcceptedTerms(true)
                val spoken = vm.await { it.generationCount == before + 1 && it.playbackPosition > 0 }
                assertEquals(text, spoken.inputText)
                assertEquals("Paul", spoken.generationInfo?.voice)
                assertEquals(1.25f, spoken.generationInfo?.speed)
                assertEquals("de", spoken.generationInfo?.language?.code)
                assertTrue(spoken.playbackDuration > 0)

                scenario.onActivity { vm.playPauseAudio() }
                val paused = vm.uiState.value
                assertFalse(paused.isPlaying)
                assertTrue(paused.playbackPosition in 1 until paused.playbackDuration)
                scenario.onActivity { vm.playPauseAudio() }
                vm.await { it.isPlaying && it.playbackPosition > paused.playbackPosition }

                scenario.recreate()
                instrumentation.waitForIdleSync()
                assertSame(vm, scenario.viewModel())
                assertSame(spoken.generatedAudio, vm.uiState.value.generatedAudio)
                assertFalse(vm.uiState.value.isGenerating)

                // An intentional second share is a new request even for identical text.
                context.startActivity(share(text))
                vm.await { it.generationCount == before + 2 && it.isPlaying && it.playbackPosition > 0 }
                val next = "Noch ein Satz."
                context.startActivity(share(next))
                val last = vm.await { it.generationCount == before + 3 && it.playbackPosition > 0 }
                assertEquals(next, last.inputText)
                assertEquals("Paul", last.generationInfo?.voice)
                scenario.onActivity { vm.stopAudio() }
                assertFalse(vm.uiState.value.isPlaying)
                assertEquals(0, vm.uiState.value.playbackPosition)
                withTimeout(5_000) { preferences.ttsSettings.first { it.inputText == next } }
            }
        } finally {
            preferences.setHasAcceptedTerms(accepted)
        }
    }

    @Test
    fun consecutiveSharesSpeakAllEightLanguagesOffline() = runBlocking<Unit> {
        val samples = listOf(
            "de" to "Morgen fahren wir mit dem Zug nach Wien.",
            "fr" to "Je voudrais une tasse de café, s’il vous plaît.",
            "hi" to "आपका दिन शुभ हो।",
            "it" to "Domani andiamo al mare con la famiglia.",
            "ru" to "Сегодня на улице хорошая погода.",
            "es" to "¿Dónde está la estación de tren?",
            "pt" to "Você pode me ajudar a encontrar a estação?",
            "en" to "The train leaves in five minutes."
        )
        val accepted = preferences.hasAcceptedTerms.first()
        try {
            preferences.setHasAcceptedTerms(true)
            preferences.setVoice("en", "Eleanor", autoDetectLanguage = true)
            val launch = share(samples.first().second).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ActivityScenario.launch<MainActivity>(launch).use { scenario ->
                val vm = scenario.viewModel()
                for ((index, sample) in samples.withIndex()) {
                    val (code, text) = sample
                    if (index > 0) context.startActivity(share(text))
                    val result = vm.await { it.inputText == text && it.playbackPosition > 0 }
                    assertEquals(text, code, result.generationInfo?.language?.code)
                    assertFalse(text, result.detectionUncertain)
                    assertTrue(result.selectedVoice in result.selectedLanguage.voices)
                    assertEquals(result.selectedVoice, result.generationInfo?.voice)
                }
            }
        } finally {
            preferences.setHasAcceptedTerms(accepted)
        }
    }

    @Test
    fun automaticSharingUsesTheRightModelAndRememberedVoiceAcrossRestarts() = runBlocking<Unit> {
        val accepted = preferences.hasAcceptedTerms.first()
        try {
            preferences.setHasAcceptedTerms(true)
            preferences.setVoice("de", "Paul")
            preferences.setVoice("en", "Otis", autoDetectLanguage = true)
            preferences.setSpeechSpeed(1.25f)
            val german = "Heute scheint die Sonne über Wien."
            val english = "The train is arriving at the station."
            val intent = share(german).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                val vm = scenario.viewModel()
                val first = vm.await { it.playbackPosition > 0 }
                assertEquals(TTSLanguage.GERMAN, first.generationInfo?.language)
                assertEquals("Paul", first.generationInfo?.voice)
                assertEquals(1.25f, first.generationInfo?.speed)
                assertTrue(first.autoDetectLanguage)
                assertEquals("en", preferences.ttsSettings.first().selectedLanguage)
                scenario.onActivity { vm.selectVoice(TTSLanguage.GERMAN, "Mia") }
                context.startActivity(share(english))
                val second = vm.await { it.inputText == english && it.playbackPosition > 0 }
                assertEquals(TTSLanguage.ENGLISH, second.generationInfo?.language)
                assertEquals("Otis", second.generationInfo?.voice)
                assertTrue(second.autoDetectLanguage)
                // Choosing the currently detected language must also disable automatic switching.
                scenario.onActivity { vm.updateLanguage(TTSLanguage.ENGLISH) }
                withTimeout(5_000) { preferences.ttsSettings.first { !it.autoDetectLanguage } }
            }
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                val vm = scenario.viewModel()
                val pinned = vm.await { it.playbackPosition > 0 }
                assertFalse(pinned.autoDetectLanguage)
                assertEquals(TTSLanguage.ENGLISH, pinned.generationInfo?.language)
                assertEquals("Otis", pinned.generationInfo?.voice)
                scenario.onActivity { vm.setAutoDetectLanguage(true) }
                val preview = vm.await { it.selectedLanguage == TTSLanguage.GERMAN }
                assertEquals("Mia", preview.selectedVoice)
                context.startActivity(share("12345"))
                val unclear = vm.await { it.inputText == "12345" && it.playbackPosition > 0 }
                assertTrue(unclear.detectionUncertain)
                assertEquals("Otis", unclear.generationInfo?.voice)
            }
        } finally {
            preferences.setHasAcceptedTerms(accepted)
        }
    }

    @Test
    fun playbackStartsEarlyAndRespectsPauseAndSeekThroughCompletion() = runBlocking<Unit> {
        val accepted = preferences.hasAcceptedTerms.first()
        val before = preferences.successfulSpeechGenerations.first()
        try {
            preferences.setHasAcceptedTerms(true)
            preferences.setVoice("de", "Anna", autoDetectLanguage = true)
            preferences.setSpeechSpeed(1f)
            val first = "Morgen fahren wir mit dem ersten Zug nach Salzburg."
            val article = "$first Am Bahnhof holen wir noch frisches Brot für die Wanderung. ".repeat(7)
            val launch = share(first).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ActivityScenario.launch<MainActivity>(launch).use { scenario ->
                val vm = scenario.viewModel()
                vm.await { it.generationCount == before + 1 && it.playbackPosition > 0 }

                val start = SystemClock.elapsedRealtime()
                context.startActivity(share(article))
                val playing = vm.await { it.inputText == article && it.playbackPosition > 0 }
                Log.i("NativeVoiceTest", "First played frames after ${SystemClock.elapsedRealtime() - start} ms")
                assertTrue(playing.isPlaying && playing.isGenerating)
                assertTrue(playing.sectionsReady in 1 until playing.totalSections)
                assertNull(playing.generationInfo)
                assertEquals(before + 1, playing.generationCount)
                val target = playing.playbackDuration / 2
                scenario.onActivity {
                    vm.playPauseAudio()
                    vm.seekTo(target)
                }
                val more = vm.await { it.playbackDuration > playing.playbackDuration }
                assertFalse(more.isPlaying)
                assertEquals(target, more.playbackPosition)
                scenario.recreate()
                assertSame(vm, scenario.viewModel())
                val complete = vm.await { it.generationCount == before + 2 }
                assertFalse(complete.isPlaying)
                assertFalse(complete.isGenerating)
                assertEquals(target, complete.playbackPosition)
                assertEquals(complete.generatedAudio!!.size, complete.playbackDuration)
                assertSame(playing.generatedAudio, complete.generatedAudio)
                assertEquals("Anna", complete.generationInfo?.voice)

                scenario.onActivity { vm.playPauseAudio() }
                vm.await { it.isPlaying && it.playbackPosition > target }
                scenario.onActivity { vm.seekTo(complete.playbackDuration - 500) }
                vm.await { !it.isPlaying && it.playbackPosition == complete.playbackDuration }
                scenario.onActivity { vm.playPauseAudio() }
                vm.await { it.isPlaying && it.playbackPosition in 1 until target }
                scenario.onActivity { vm.stopAudio() }
                assertEquals(0, vm.uiState.value.playbackPosition)
            }
        } finally {
            preferences.setHasAcceptedTerms(accepted)
        }
    }

    @Test
    fun cancellingOrReplacingPlayingSpeechDiscardsOnlyTheUnfinishedRecording() = runBlocking<Unit> {
        val accepted = preferences.hasAcceptedTerms.first()
        val before = preferences.successfulSpeechGenerations.first()
        try {
            preferences.setHasAcceptedTerms(true)
            preferences.setVoice("de", "Paul", autoDetectLanguage = true)
            val article = "Heute scheint die Sonne über den Bergen. ".repeat(40)
            val launch = share(article).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ActivityScenario.launch<MainActivity>(launch).use { scenario ->
                val vm = scenario.viewModel()
                vm.await { it.playbackPosition > 0 && it.isGenerating }
                scenario.onActivity { vm.cancelGeneration() }
                val cancelled = vm.uiState.value
                assertFalse(cancelled.isPlaying || cancelled.isGenerating)
                assertNull(cancelled.generatedAudio)
                assertNull(cancelled.generationInfo)
                assertEquals(0, cancelled.playbackDuration)
                assertEquals(article, cancelled.inputText)
                assertEquals(before, cancelled.generationCount)
                scenario.onActivity { vm.generateSpeech() }
                vm.await { it.isGenerating && it.playbackPosition > 0 }
                val replacement = "The next train is arriving at the station."
                context.startActivity(share(replacement))
                val spoken = vm.await { it.generationCount > before && it.playbackPosition > 0 }
                assertEquals(replacement, spoken.inputText)
                assertEquals(before + 1, spoken.generationCount)
                assertEquals(TTSLanguage.ENGLISH, spoken.generationInfo?.language)
                assertFalse(spoken.isGenerating)
                assertTrue(spoken.isPlaying)
            }
        } finally {
            preferences.setHasAcceptedTerms(accepted)
        }
    }

    @Test
    fun aShareSupersedesAnUnfinishedGeneration() = runBlocking {
        val accepted = preferences.hasAcceptedTerms.first()
        val before = preferences.successfulSpeechGenerations.first()
        try {
            preferences.setHasAcceptedTerms(true)
            preferences.setVoice("en", "Eleanor", autoDetectLanguage = true)
            val launch = share("This is an earlier request. ".repeat(30))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ActivityScenario.launch<MainActivity>(launch).use { scenario ->
                val vm = scenario.viewModel()
                vm.await { it.isGenerating }
                val replacement = "Die neue Nachricht ist auf Deutsch."
                context.startActivity(share(replacement))
                val spoken = vm.await { it.generationCount > before }
                assertEquals(before + 1, spoken.generationCount)
                assertEquals(replacement, spoken.inputText)
                assertEquals(TTSLanguage.GERMAN, spoken.generationInfo?.language)
                assertTrue(spoken.playbackDuration > 0)
                assertFalse(spoken.isGenerating)
            }
        } finally {
            preferences.setHasAcceptedTerms(accepted)
        }
    }

    private fun ActivityScenario<MainActivity>.viewModel(): TTSViewModel {
        lateinit var vm: TTSViewModel
        onActivity { vm = ViewModelProvider(it)[TTSViewModel::class.java] }
        return vm
    }

    private suspend fun TTSViewModel.await(condition: (TTSUiState) -> Boolean) =
        withTimeout(60_000) { uiState.first(condition) }
}
