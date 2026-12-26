package com.werkstattl.nativevoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTextTest {
    private val source = "https://example.org/a#chapter:~:text=erster%20Satz"
    private val passage = "Erster Satz.\nEin Absatz mit https://example.com und „Zitaten“."

    @Test
    fun recognizesOnlyAStandaloneAddress() {
        for (address in listOf(" HTTPS://Example.org/a?q=b&v=1  ", "www.example.com", source)) {
            assertTrue(address, address.isWebAddress())
        }
        for (other in listOf("https://", "www.", "Hallo https://example.org", passage, " ")) {
            assertFalse(other, other.isWebAddress())
        }
    }

    @Test
    fun removesOnlyRecognizableBrowserMetadata() {
        assertEquals(passage, browserText("\"$passage\"\r\n  $source\n"))
        assertEquals(passage, browserText("$passage\n$source"))
        assertEquals(passage, browserText("\"$passage\"\nhttps://example.org"))
        assertEquals(passage, browserText("\"$passage\"\n"))
        assertEquals(source, browserText("Titelseite\n$source", "Titelseite"))
        assertEquals(source, browserText("Titelseite $source", "Titelseite"))
        assertEquals(source, browserText(source))
    }

    @Test
    fun keepsAuthoredQuotesOrdinaryUrlsAndParagraphs() {
        val plain = "$passage\nhttps://example.org/"
        assertEquals(plain, browserText(plain))
        assertEquals("\"$passage\"", browserText("\"$passage\""))
        assertEquals("   $passage\n\n", browserText("   $passage\n\n"))
        assertNull(browserText("  \n"))
        assertNull(browserText("\"\"\n$source"))
    }
}
