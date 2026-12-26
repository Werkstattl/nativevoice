package com.werkstattl.nativevoice

import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.billing.formatPeriod
import com.werkstattl.nativevoice.model.TTSLanguage
import com.werkstattl.nativevoice.model.TextLanguageDetector
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalizationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun localizedExamplesMatchTheOfflineLanguageDetectorAndUi() {
        val detector = TextLanguageDetector(context.assets.open("language/profiles.bin"))
        val actionLabels = mutableSetOf<String>()
        val samples = mutableSetOf<String>()
        TTSLanguage.entries.forEach { language ->
            val locale = Locale.forLanguageTag(language.code)
            val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
            val resources = context.createConfigurationContext(config).resources
            val example = resources.getString(R.string.example_text)
            assertEquals(language, detector.detect(example))
            assertTrue(actionLabels.add(resources.getString(R.string.generate)))
            assertTrue(samples.add(example))
            assertTrue(resources.getString(R.string.sections_ready, 2, 4).isNotBlank())
            assertFalse(resources.getString(R.string.language_unclear, language.label).contains("%1"))
        }
    }

    @Test
    fun billingPeriodsUseTheAppLocaleAndQuantity() {
        assertEquals("1 Monat", formatPeriod("P1M", Locale.GERMAN))
        assertEquals("3 Monate", formatPeriod("P3M", Locale.GERMAN))
        assertEquals("2 weeks", formatPeriod("P2W", Locale.US))
        assertNull(formatPeriod("not a period", Locale.US))
    }
}
