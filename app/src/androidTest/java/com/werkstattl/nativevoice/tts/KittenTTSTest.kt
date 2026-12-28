package com.werkstattl.nativevoice.tts

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.werkstattl.nativevoice.model.TTSLanguage
import com.werkstattl.nativevoice.audio.SpeechAudio
import com.werkstattl.nativevoice.audio.writeWav
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class KittenTTSTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun installedAssetsSpeakAllThirtyVoices() = runBlocking {
        val prompts = mapOf(
            "de" to "Guten Morgen, wie geht es dir?",
            "en" to "Hello there, how are you?",
            "es" to "Buenos días, ¿cómo estás?",
            "fr" to "Bonjour, comment allez-vous ?",
            "it" to "Buongiorno, come stai?",
            "pt" to "Bom dia, como você está?",
            "ru" to "Доброе утро, как дела?",
            "hi" to "नमस्ते, आप कैसे हैं?"
        )
        KittenTTS(context).use { engine ->
            for (language in TTSLanguage.entries) {
                val text = prompts.getValue(language.code)
                for (voice in language.voices) {
                    lateinit var audio: FloatArray
                    engine.generateSpeech(text, language, voice, 1f) { samples, ready, total, _ ->
                        assertEquals(1, total)
                        assertEquals(1, ready)
                        audio = samples
                    }
                    assertTrue(voice, audio.size > PicoAudio.SAMPLE_RATE / 3)
                    assertTrue(voice, audio.all { it in -1f..1f })
                    assertTrue(voice, audio.count { abs(it) > 0.01f } > 1000)
                    val wav = SpeechAudio(context.cacheDir).use { recording ->
                        recording.append(audio, last = true)
                        ByteArrayOutputStream().also {
                            recording.writeWav(it, PicoAudio.SAMPLE_RATE)
                        }.toByteArray()
                    }
                    val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
                    assertEquals("RIFF", wav.decodeToString(0, 4))
                    assertEquals(1, header.getShort(22).toInt())
                    assertEquals(24000, header.getInt(24))
                    assertEquals(16, header.getShort(34).toInt())
                    assertEquals(audio.size * 2, header.getInt(40))
                    assertEquals(44 + audio.size * 2, wav.size)
                    if (InstrumentationRegistry.getArguments().getString("exportSamples") == "true") {
                        context.cacheDir.resolve("${language.code}-$voice.wav").writeBytes(wav)
                    }
                }
            }
        }
    }

    @Test
    fun pronunciationPreservesPunctuationAndUsesPicoSymbols() = runBlocking {
        val phones = Phonemizer(context)
        val sections = mutableListOf<String>()
        phones.phonemize(listOf("Guten Morgen!", "Guten Morgen!"), TTSLanguage.GERMAN) { _, ipa ->
            sections.add(ipa)
        }
        phones.phonemize(listOf("Hello, world!"), TTSLanguage.ENGLISH) { _, ipa -> sections.add(ipa) }
        assertEquals(listOf("ɡˈuːtən mˈɔɾɡən!", "ɡˈuːtən mˈɔɾɡən!", "həlˈO, wˈɜɹld!"), sections)
    }

    @Test
    fun passesThePauseBeforeEachSpokenLineToTheRecording() = runBlocking {
        val text = "\nEin Morgen am See\r\nDie Sonne scheint.\n\nEin Boot.\n\n\n\nStille.\n"
        KittenTTS(context).use { engine ->
            SpeechAudio(context.cacheDir).use { recording ->
                val gaps = mutableListOf<Int>()
                var previousEnd = 0
                engine.generateSpeech(text, TTSLanguage.GERMAN, "Anna", 1f) { samples, ready, total, gap ->
                    val start = recording.size + gap
                    recording.append(samples, last = ready == total, gapBefore = gap)
                    val first = samples.indexOfFirst { abs(it) >= 0.003f }
                    val last = samples.indexOfLast { abs(it) >= 0.003f }
                    gaps.add(if (ready == 1) 0 else start + first - previousEnd)
                    previousEnd = start + last + 1
                }
                assertEquals(listOf(0, 6000, 12000, 18000), gaps)
            }
        }
    }

    @Test
    fun modelHonoursSpeedAndLongText() = runBlocking {
        KittenTTS(context).use { engine ->
            val sentence = "Heute scheint die Sonne über den Bergen. "
            suspend fun speak(text: String, speed: Float): List<Int> {
                val lengths = mutableListOf<Int>()
                val expected = TextProcessor.sections(text).size
                engine.generateSpeech(text, TTSLanguage.GERMAN, "Paul", speed) { samples, ready, total, _ ->
                    lengths.add(samples.size)
                    assertEquals(lengths.size, ready)
                    assertEquals(expected, total)
                }
                assertEquals(expected, lengths.size)
                return lengths
            }
            val normal = speak(sentence, 1f)
            assertTrue(speak(sentence, 0.5f).single() > normal.single())
            val long = speak(sentence.repeat(10), 1f)
            assertTrue(long.size > 1)
            assertTrue(long.sum() > normal.single() * 5)
        }
    }
}
