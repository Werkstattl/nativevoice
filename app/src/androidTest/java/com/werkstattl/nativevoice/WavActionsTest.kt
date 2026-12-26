package com.werkstattl.nativevoice

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.ui.theme.NativeVoiceTheme
import com.werkstattl.nativevoice.viewmodel.WavExport
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WavActionsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun freeUsersSeeOneUnlockActionAndPremiumExportsAreMutuallyExclusive() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val premium = mutableStateOf(false)
        val active = mutableStateOf<WavExport?>(null)
        val actions = mutableListOf<String>()
        compose.setContent {
            NativeVoiceTheme {
                WavActions(premium.value, active.value,
                    onUnlock = { actions.add("unlock") },
                    onSave = { actions.add("save") },
                    onShare = { actions.add("share") })
            }
        }
        val unlock = compose.onNodeWithText(context.getString(R.string.save_wav_premium))
        val save = compose.onNodeWithText(context.getString(R.string.save_wav))
        val share = compose.onNodeWithText(context.getString(R.string.share_wav))
        save.assertDoesNotExist()
        share.assertDoesNotExist()
        unlock.performClick()
        compose.runOnIdle { premium.value = true }
        unlock.assertDoesNotExist()
        save.performClick()
        share.performClick()
        compose.runOnIdle {
            assertEquals(listOf("unlock", "save", "share"), actions)
            active.value = WavExport.SHARE
        }
        save.assertIsNotEnabled()
        share.assertIsNotEnabled()
        compose.runOnIdle { active.value = WavExport.SAVE }
        save.assertIsNotEnabled()
        share.assertIsNotEnabled()
    }
}
