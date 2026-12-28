package com.werkstattl.nativevoice.tts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import com.google.gson.JsonParser
import com.werkstattl.nativevoice.model.TTSLanguage
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

/** Single-request engine. Only the most recently used Pico INT4 graph stays resident. */
internal class KittenTTS(context: Context) : AutoCloseable {
    private val assets = context.assets
    private val phonemizer = Phonemizer(context)
    private val env by lazy { OrtEnvironment.getEnvironment() }
    private val processor by lazy {
        assets.open("pico/vocab.json").bufferedReader().use { reader ->
            val vocab = JsonParser.parseReader(reader).asJsonObject.entrySet()
                .associate { it.key.single() to it.value.asLong }
            TextProcessor(vocab)
        }
    }

    private var loadedLanguage: TTSLanguage? = null
    private var session: OrtSession? = null

    private fun sessionFor(language: TTSLanguage): OrtSession {
        if (loadedLanguage == language) return checkNotNull(session)
        close()
        val path = "pico/kitten_tts_2_pico_${language.code}_int4.onnx"
        val bytes = assets.open(path).use { it.readBytes() }
        val model = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(minOf(4, Runtime.getRuntime().availableProcessors()))
            options.setInterOpNumThreads(1)
            env.createSession(bytes, options)
        }
        loadedLanguage = language
        session = model
        return model
    }

    suspend fun generateSpeech(
        text: String,
        language: TTSLanguage,
        voice: String,
        speed: Float,
        onChunk: suspend (samples: FloatArray, sectionsReady: Int, totalSections: Int, gapBefore: Int) -> Unit
    ) {
        require(voice in language.voices) { "Select a voice for ${language.label}." }
        // Faster readings use normal articulation and are shortened after synthesis.
        require(speed in 0.5f..1f) { "Invalid synthesis speed" }
        val sections = TextProcessor.plan(text)
        currentCoroutineContext().ensureActive()
        val model = sessionFor(language)
        currentCoroutineContext().ensureActive()
        var previousTail = 0
        phonemizer.phonemize(sections.map { it.text }, language) { section, phones ->
            val chunks = processor.tokenize(phones)
            for ((index, tokens) in chunks.withIndex()) {
                currentCoroutineContext().ensureActive()
                val style = readStyle(voice, tokens.size)
                val audio = synthesize(model, tokens, style, speed, section == 0 && index == 0)
                currentCoroutineContext().ensureActive()
                val ready = if (index == chunks.lastIndex) section + 1 else section
                val breaks = if (index == 0) sections[section].breaksBefore else 0
                val endsLine = index == chunks.lastIndex && (sections.getOrNull(section + 1)?.breaksBefore ?: 0) > 0
                val batch = PicoAudio.lineEdges(audio, breaks > 0, endsLine)
                val gap = when {
                    section == 0 && index == 0 -> 0
                    breaks == 0 -> PicoAudio.GAP
                    else -> PicoAudio.gapFrames(breaks, speed) - previousTail - batch.lead
                }
                previousTail = batch.tail
                onChunk(batch.samples, ready, sections.size, gap)
            }
        }
    }

    private fun readStyle(voice: String, tokenCount: Int): FloatArray {
        // Reference index includes the padding and end tokens.
        val bytes = ByteArray(256 * Float.SIZE_BYTES)
        DataInputStream(assets.open("pico/${voice.lowercase()}.f32")).use { stream ->
            val offset = (tokenCount - 1) * bytes.size
            check(stream.skipBytes(offset) == offset) { "Missing voice data for $voice" }
            stream.readFully(bytes)
        }
        return FloatArray(256).also {
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it)
        }
    }

    private suspend fun synthesize(
        model: OrtSession, tokens: LongArray, style: FloatArray, speed: Float, first: Boolean
    ): FloatArray = suspendCancellableCoroutine { continuation ->
        // A replacement share or Cancel can interrupt even a running native inference.
        // Serialize termination with disposal, never with the inference itself.
        val options = OrtSession.RunOptions()
        var open = true
        continuation.invokeOnCancellation {
            synchronized(options) {
                if (open) {
                    try {
                        options.setTerminate(true)
                    } catch (error: OrtException) {
                        // The normal cancellation check after inference still discards its output.
                        Log.w("KittenTTS", "Could not interrupt the current section", error)
                    }
                }
            }
        }
        val result = try {
            runCatching { runModel(model, tokens, style, speed, first, options) }
        } finally {
            synchronized(options) {
                open = false
                options.close()
            }
        }
        continuation.resumeWith(result)
    }

    private fun runModel(
        model: OrtSession, tokens: LongArray, style: FloatArray, speed: Float, first: Boolean,
        options: OrtSession.RunOptions
    ): FloatArray {
        OnnxTensor.createTensor(env, arrayOf(tokens)).use { ids ->
            OnnxTensor.createTensor(env, arrayOf(style)).use { speaker ->
                OnnxTensor.createTensor(env, floatArrayOf(speed)).use { rate ->
                    val inputs = mapOf("input_ids" to ids, "style" to speaker, "speed" to rate)
                    model.run(inputs, options).use { outputs ->
                        val wave = outputs.get("waveform").get().value as FloatArray
                        val durations = outputs.get("durations").get().value as LongArray
                        return PicoAudio.finish(wave, durations, first)
                    }
                }
            }
        }
    }

    override fun close() {
        session?.close()
        session = null
        loadedLanguage = null
    }
}

internal object PicoAudio {
    const val SAMPLE_RATE = 24_000
    const val GAP = SAMPLE_RATE * 150 / 1000

    // Replace the batch gap, don't add to it. Playback scales these source frames by
    // speed / modelSpeed, including live tempo changes after synthesis.
    fun gapFrames(breaks: Int, modelSpeed: Float): Int =
        if (breaks == 0) GAP else (SAMPLE_RATE * 0.25f * breaks / modelSpeed).roundToInt()

    data class Batch(val samples: FloatArray, val lead: Int, val tail: Int)

    // Pico can leave hundreds of milliseconds of near-silence after a sentence. Count it
    // toward authored pauses only. Protect 60 ms on each side for quiet consonants.
    fun lineEdges(samples: FloatArray, trimStart: Boolean, trimEnd: Boolean): Batch {
        val guard = SAMPLE_RATE * 60 / 1000
        val threshold = 0.003f // about -50 dBFS
        val first = if (trimStart) samples.indexOfFirst { kotlin.math.abs(it) >= threshold } else 0
        val last = if (trimEnd) samples.indexOfLast { kotlin.math.abs(it) >= threshold } else samples.lastIndex
        if (first < 0 || last < 0) return Batch(samples, 0, 0)
        val start = (first - guard).coerceAtLeast(0)
        val end = (last + guard).coerceAtMost(samples.lastIndex)
        val kept = if (start == 0 && end == samples.lastIndex) samples else {
            samples.copyOfRange(start, end + 1).also { fade(it, start > 0, end < samples.lastIndex) }
        }
        return Batch(kept, first - start, end - last)
    }

    // KittenML's duration-based trimming leaves one frame on each side and a 5 ms fade.
    fun finish(wave: FloatArray, durations: LongArray, first: Boolean): FloatArray {
        check(wave.isNotEmpty() && durations.isNotEmpty()) { "Empty speech output" }
        val frame = (wave.size.toDouble() / durations.sum().coerceAtLeast(1)).roundToInt().coerceAtLeast(1)
        val lead = if (first) 0 else (durations.first().toInt() - 1).coerceAtLeast(0) * frame
        val trail = (durations.last().toInt() - 1).coerceAtLeast(0) * frame
        val samples = if (lead + trail + frame < wave.size) {
            wave.copyOfRange(lead, wave.size - trail)
        } else wave
        for (i in samples.indices) {
            check(samples[i].isFinite()) { "Invalid speech output" }
            samples[i] = samples[i].coerceIn(-1f, 1f)
        }
        fade(samples, true, true)
        return samples
    }

    private fun fade(samples: FloatArray, start: Boolean, end: Boolean) {
        val length = minOf(120, samples.size / 8)
        for (i in 0 until length) {
            val scale = i.toFloat() / (length - 1).coerceAtLeast(1)
            if (start) samples[i] *= scale
            if (end) samples[samples.lastIndex - i] *= scale
        }
    }
}
