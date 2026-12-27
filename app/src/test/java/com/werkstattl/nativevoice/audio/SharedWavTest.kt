package com.werkstattl.nativevoice.audio

import com.werkstattl.nativevoice.tts.PicoAudio
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedWavTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun sharesTheWholeReadingAtTheSelectedSpeedWithoutReplacingPreviousFiles() {
        SpeechAudio(folder.root).use { audio ->
            audio.append(FloatArray(48_000) { (it % 100) / 100f }, last = true)
            val tempo = SpeechTempo(2.5f)
            val rate = PicoAudio.SAMPLE_RATE
            val expected = ByteArrayOutputStream().also { audio.writeWav(it, rate, tempo) }
            val first = audio.writeSharedWav(folder.root, rate, tempo)
            val next = audio.writeSharedWav(folder.root, rate, SpeechTempo())
            assertEquals(folder.root.resolve("shared_wav"), first.parentFile)
            assertTrue(first.name.startsWith("PocketAloud-"))
            assertEquals("wav", first.extension)
            assertNotEquals(first, next)
            assertArrayEquals(expected.toByteArray(), first.readBytes())
            assertEquals(44L + audio.size * 2L, next.length())
        }
    }

    @Test
    fun failedExportLeavesNoPartialWav() {
        SpeechAudio(folder.root).use { audio ->
            audio.append(floatArrayOf(1f), last = false)
            assertThrows(IllegalStateException::class.java) {
                audio.writeSharedWav(folder.root, PicoAudio.SAMPLE_RATE, SpeechTempo())
            }
            assertTrue(folder.root.walk().none { it.isFile })
        }
    }

    @Test
    fun expiresOnlyOldSharesAndKeepsRecentFilesReadableForRecipients() {
        val unrelated = folder.newFile("private.wav")
        SpeechAudio(folder.root).use { audio ->
            audio.append(floatArrayOf(1f), last = true)
            fun share() = audio.writeSharedWav(folder.root, PicoAudio.SAMPLE_RATE, SpeechTempo())
            val expired = share()
            val recent = share()
            val now = System.currentTimeMillis()
            assertTrue(expired.setLastModified(now - 25 * 60 * 60 * 1000L))
            assertTrue(unrelated.setLastModified(expired.lastModified()))
            assertTrue(recent.setLastModified(now - 23 * 60 * 60 * 1000L))
            share()
            assertFalse(expired.exists())
            assertTrue(recent.isFile)
            assertTrue(unrelated.isFile)
        }
    }

    @Test
    fun failedHandoffDeletesTheFileButSuccessKeepsItReadable() = runBlocking {
        SpeechAudio(folder.root).use { audio ->
            audio.append(floatArrayOf(1f), last = true)
            val error = runCatching {
                audio.shareWav(folder.root, PicoAudio.SAMPLE_RATE, SpeechTempo()) {
                    assertTrue(it.isFile)
                    throw IllegalStateException("No chooser")
                }
            }.exceptionOrNull()
            assertEquals("No chooser", error?.message)
            assertTrue(folder.root.walk().none { it.isFile })
            audio.shareWav(folder.root, PicoAudio.SAMPLE_RATE, SpeechTempo()) { assertTrue(it.isFile) }
            assertEquals(1, folder.root.walk().count { it.isFile })
        }
    }

    @Test(timeout = 15_000)
    fun cancellationBetweenWritingAndReturningToTheScreenDiscardsTheFile() = runBlocking {
        val queue = LinkedBlockingQueue<Runnable>()
        val screen = Executor { queue.add(it) }.asCoroutineDispatcher()
        fun next() = checkNotNull(queue.poll(5, TimeUnit.SECONDS))
        SpeechAudio(folder.root).use { audio ->
            audio.append(floatArrayOf(1f), last = true)
            val job = launch(screen) {
                audio.shareWav(folder.root, PicoAudio.SAMPLE_RATE, SpeechTempo()) { fail("stale chooser") }
            }
            next().run() // Tap Share, then hold the screen until the writer has finished.
            val handoff = next()
            val ready = folder.root.walk().any { it.isFile }
            job.cancel()
            handoff.run()
            while (!job.isCompleted) next().run()
            assertTrue(ready)
            assertTrue(folder.root.walk().none { it.isFile })
        }
    }
}
