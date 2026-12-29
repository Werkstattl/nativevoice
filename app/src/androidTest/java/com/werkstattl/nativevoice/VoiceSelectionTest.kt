package com.werkstattl.nativevoice

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.billing.PremiumOffers
import com.werkstattl.nativevoice.model.TTSLanguage
import com.werkstattl.nativevoice.preferences.AppPreferences
import com.werkstattl.nativevoice.ui.theme.NativeVoiceTheme
import com.werkstattl.nativevoice.viewmodel.TTSViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VoiceSelectionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun favoriteReplaysWithStoredSettingsAndKeepsCurrentDefaults() {
        val text = "Komm mit mir an den See. Dort singen die Vögel."
        runBlocking {
            val preferences = AppPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
            preferences.setVoice("de", "Mia", autoDetectLanguage = false)
            preferences.setSpeechSpeed(0.75f)
            preferences.setInputText(text)
        }
        lateinit var vm: TTSViewModel
        compose.setContent {
            vm = viewModel()
            NativeVoiceTheme { TTSScreen(viewModel = vm) }
        }
        compose.waitUntil(5_000) { vm.uiState.value.isInitialized && vm.libraryState.value != null }
        compose.onNodeWithContentDescription("Add to favorites").performClick()
        compose.waitUntil(5_000) { vm.favorite.value }
        compose.runOnIdle {
            vm.updateLanguage(TTSLanguage.ENGLISH)
            vm.updateSpeed(1.5f)
            vm.updateText("A new draft")
        }
        // A library with more than one "Read again" button must replay the tapped card.
        compose.runOnIdle { vm.toggleFavorite() }
        compose.waitUntil(5_000) { vm.libraryState.value!!.items.count { it.favorite } >= 2 }
        compose.onNodeWithContentDescription("History & favorites").performClick()
        compose.onNodeWithText("Favorites").performClick()
        compose.onNodeWithText(text).assertExists()
        compose.onNode(hasText("Read again") and hasAnySibling(hasText(text))).performClick()
        compose.waitUntil(20_000) { vm.uiState.value.generationInfo != null }
        val state = vm.uiState.value
        assertEquals(text, state.inputText)
        assertEquals("Mia", state.generationInfo?.voice)
        assertEquals(0.75f, state.generationInfo?.speed)
        assertEquals(TTSLanguage.ENGLISH, state.selectedLanguage)
        assertEquals(1.5f, state.speed)
        compose.runOnIdle { vm.stopAudio() }
    }

    @Test
    fun upgradeKeepsTextAndSpeedAndExplainsTheLanguageFallback() {
        val preferences = AppPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            preferences.setVoice("en", "Eleanor")
            preferences.setVoice("ja", "F1.json", autoDetectLanguage = true)
            preferences.setInputText("保存したテキスト")
            preferences.setSpeechSpeed(1.25f)
        }
        lateinit var vm: TTSViewModel
        compose.setContent {
            vm = viewModel()
            NativeVoiceTheme { TTSScreen(viewModel = vm) }
        }
        compose.waitUntil(5_000) { vm.uiState.value.isInitialized }
        val state = vm.uiState.value
        assertEquals("保存したテキスト", state.inputText)
        assertEquals(1.25f, state.speed)
        assertEquals(TTSLanguage.ENGLISH, state.selectedLanguage)
        assertEquals("Eleanor", state.selectedVoice)
        val notice = compose.onNodeWithText("previous language is unavailable", substring = true)
        notice.assertExists()
        compose.runOnIdle { vm.updateLanguage(TTSLanguage.ENGLISH) }
        notice.assertDoesNotExist()
    }

    @Test
    fun offlineExportExplainsAvailabilityWithoutOfferingAPurchase() {
        compose.setContent {
            NativeVoiceTheme {
                PremiumPlanDialog(
                    offers = PremiumOffers(isLoading = false),
                    onSelectPlan = { error("No plan is available") },
                    onDismiss = {}
                )
            }
        }
        compose.onNodeWithText("24 kHz WAV", substring = true).assertExists()
        compose.onNodeWithText("Premium offers are unavailable", substring = true).assertExists()
        compose.onNodeWithText("Loading options", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Monthly").assertDoesNotExist()
        compose.onNodeWithText("Lifetime").assertDoesNotExist()
    }

    @Test
    fun aboutShowsCurrentVersionAndPolicyLinksWithoutAskingForAcceptance() {
        compose.setContent {
            NativeVoiceTheme { TTSScreen() }
        }
        compose.onNodeWithText("PocketAloud").assertExists()
        compose.onNodeWithText("About PocketAloud · ${BuildConfig.VERSION_NAME}")
            .performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("PocketAloud ${BuildConfig.VERSION_NAME}").assertExists()
        compose.onNodeWithText("KittenTTS 2 Pico INT4", substring = true).assertExists()
        compose.onNodeWithText("Terms of Use", substring = true).assertExists()
        compose.onNodeWithText("Privacy Policy", substring = true).assertExists()
        compose.onNodeWithText("I Accept").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Privacy Policy", substring = true).assertDoesNotExist()
    }

    @Test
    fun firstStartStillOffersAcceptanceOrDecline() {
        var accepted = false
        compose.setContent {
            NativeVoiceTheme {
                NativeVoiceInfoDialog(onDismiss = {}, onAccept = { accepted = true })
            }
        }
        compose.onNodeWithText("Decline").assertExists()
        compose.onNodeWithText("I Accept").performClick()
        compose.runOnIdle { assertTrue(accepted) }
    }

    @Test
    fun previewFollowsEditsAndTheSwitchCanPinAndResumeDetection() {
        val preferences = AppPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            preferences.setVoice("en", "Otis", autoDetectLanguage = true)
            preferences.setInputText("This is an English sentence.")
        }
        lateinit var vm: TTSViewModel
        compose.setContent {
            vm = viewModel()
            NativeVoiceTheme { TTSScreen(viewModel = vm) }
        }
        compose.waitUntil(5_000) { vm.uiState.value.isInitialized }
        compose.onNode(hasSetTextAction()).performTextReplacement("Das ist ein deutscher Satz.")
        compose.waitUntil(5_000) { vm.uiState.value.selectedLanguage == TTSLanguage.GERMAN }
        compose.onNodeWithText("Voice & options").performClick()
        val toggle = compose.onNodeWithText("Auto-detect")
        toggle.assertIsOn().performSemanticsAction(SemanticsActions.OnClick)
        toggle.assertIsOff()
        compose.onNode(hasSetTextAction()).performTextReplacement("Please read this sentence to me.")
        compose.runOnIdle { vm.generateSpeech() }
        compose.waitUntil(20_000) { vm.uiState.value.generationInfo != null }
        assertEquals(TTSLanguage.GERMAN, vm.uiState.value.generationInfo?.language)
        toggle.performSemanticsAction(SemanticsActions.OnClick)
        toggle.assertIsOn()
        compose.waitUntil(5_000) { vm.uiState.value.selectedLanguage == TTSLanguage.ENGLISH }
        assertEquals("Otis", vm.uiState.value.selectedVoice)
        // The shortcuts for a new selection must override the pending preview immediately.
        compose.runOnIdle {
            vm.updateText("Le prochain train arrive dans quelques minutes.")
            vm.generateSpeech("Me gustaría escuchar un cuento antes de dormir.")
        }
        compose.waitUntil(20_000) { vm.uiState.value.generationInfo?.language == TTSLanguage.SPANISH }
        assertEquals(TTSLanguage.SPANISH, vm.uiState.value.selectedLanguage)
    }

    @Test
    fun cancelStaysAvailableBeforeAndDuringPlaybackAndExportWaitsForCompletion() {
        val text = "Morgen fahren wir mit dem ersten Zug nach Salzburg. ".repeat(40)
        val preferences = AppPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            preferences.setVoice("de", "Anna")
            preferences.setInputText(text)
        }
        lateinit var vm: TTSViewModel
        compose.setContent {
            vm = viewModel()
            NativeVoiceTheme { TTSScreen(viewModel = vm) }
        }
        compose.waitUntil(5_000) { vm.uiState.value.isInitialized }
        val generate = compose.onNodeWithText("Generate Speech")
        val cancel = compose.onNodeWithText("Cancel")
        generate.performClick()
        cancel.assertExists().performClick()
        compose.onNodeWithText("Cancelled").assertExists()
        generate.performClick()
        compose.waitUntil(20_000) { vm.uiState.value.playbackPosition > 0 }
        compose.onNodeWithText("sections ready", substring = true).assertExists()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (label in listOf(R.string.save_wav, R.string.share_wav, R.string.save_wav_premium)) {
            compose.onNodeWithText(context.getString(label)).assertDoesNotExist()
        }
        compose.onNodeWithContentDescription("Pause speech").performClick()
        compose.onNodeWithContentDescription("Resume speech").performClick()
        cancel.performClick()
        compose.onNodeWithText("Cancelled").assertExists()
        generate.assertExists()
        assertEquals(text, vm.uiState.value.inputText)
        assertTrue(!vm.uiState.value.isPlaying && !vm.uiState.value.isGenerating)
    }

    @Test
    fun changingLanguagesUpdatesVoiceAndGeneratesWithSelectedSpeaker() {
        runBlocking {
            val preferences = AppPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
            preferences.setVoice("de", "Anna")
            preferences.setSpeechSpeed(1f)
        }
        lateinit var vm: TTSViewModel
        compose.setContent {
            vm = viewModel()
            NativeVoiceTheme { TTSScreen(viewModel = vm, onThemeToggle = {}) }
        }
        compose.waitUntil(5_000) { vm.uiState.value.isInitialized }
        compose.runOnIdle { vm.updateLanguage(TTSLanguage.ENGLISH) }
        // Open the dropdowns before editing the text, so the IME cannot cover their anchors.
        compose.onNodeWithText("Voice & options").performClick()
        compose.onNodeWithText("English").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Deutsch").performClick()
        compose.onNodeWithText("Auto-detect").assertIsOff()
        compose.onNodeWithText("Anna").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Paul").performClick()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        compose.runOnIdle { assertEquals(3f, vm.uiState.value.speed) }
        compose.onNodeWithText("Voice & options").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Guten Morgen!")
        compose.onNodeWithText("Generate Speech").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(20_000) { vm.uiState.value.generationInfo != null }
        val state = vm.uiState.value
        assertEquals("Paul", state.generationInfo?.voice)
        assertEquals(TTSLanguage.GERMAN, state.generationInfo?.language)
        assertEquals(24_000, state.sampleRate)
        assertEquals(3f, state.generationInfo?.speed)
        val info = requireNotNull(state.generationInfo)
        assertEquals(2, info.wordCount)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(context.getString(R.string.speed_with_wpm, 3f, info.wordsPerMinute)).assertExists()
        assertEquals(state.generatedAudio!!.size / 3.0, state.playbackDuration.toDouble(), 0.51)
    }
}
