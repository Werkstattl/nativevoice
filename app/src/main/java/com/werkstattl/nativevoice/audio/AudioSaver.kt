package com.werkstattl.nativevoice.audio

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer

class AudioSaver(private val context: Context) {

    fun saveAudioToDownloads(
        audioData: SpeechAudio,
        sampleRate: Int,
        fileName: String,
        format: AudioFormat = AudioFormat.WAV,
        tempo: SpeechTempo = SpeechTempo()
    ): Result<String> {
        return try {
            check(audioData.complete) { "Speech is still being prepared" }
            val write: (OutputStream) -> Unit = { output ->
                when (format) {
                    AudioFormat.WAV -> audioData.writeWav(output, sampleRate, tempo)
                    AudioFormat.M4A -> output.write(convertToM4a(audioData, sampleRate, tempo))
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStore(fileName, format, write)
            } else {
                saveToLegacyStorage(fileName, write)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToMediaStore(
        fileName: String, format: AudioFormat, write: (OutputStream) -> Unit
    ): Result<String> {
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, format.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri = context.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            contentValues
        ) ?: return Result.failure(Exception("Failed to create file"))

        try {
            val output = context.contentResolver.openOutputStream(uri) ?: error("Failed to open output stream")
            output.use(write)
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(context.contentResolver.update(uri, ready, null, null) > 0) { "Could not finish saving" }
        } catch (error: Exception) {
            context.contentResolver.delete(uri, null, null)
            throw error
        }

        return Result.success("Saved to Downloads/$fileName")
    }

    private fun saveToLegacyStorage(fileName: String, write: (OutputStream) -> Unit): Result<String> {
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val file = File(downloadsDir, fileName)
        check(file.createNewFile()) { "A file with this name already exists" }

        try {
            FileOutputStream(file).use(write)
        } catch (error: Exception) {
            file.delete()
            throw error
        }

        return Result.success("Saved to ${file.absolutePath}")
    }

    private fun convertToM4a(audioData: SpeechAudio, sampleRate: Int, tempo: SpeechTempo): ByteArray {
        // Create a temporary file for muxing
        val tempFile = File.createTempFile("temp_audio", ".m4a", context.cacheDir)

        try {
            // Convert float to 16-bit PCM first
            val pcmData = ByteBuffer.allocate(tempo.playbackFrames(audioData.size) * 2)
            audioData.writePcm16(tempo, sampleRate) { bytes, count -> pcmData.put(bytes, 0, count) }
            pcmData.rewind()

            // Setup MediaCodec for AAC encoding
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, 128000)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)

            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            // Setup MediaMuxer
            val muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            var muxerStarted = false

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var presentationTimeUs = 0L

            try {
                while (!outputDone) {
                    // Feed input
                    if (!inputDone) {
                        val inputBufferId = codec.dequeueInputBuffer(10000)
                        if (inputBufferId >= 0) {
                            val inputBuffer = codec.getInputBuffer(inputBufferId)
                            if (inputBuffer != null) {
                                inputBuffer.clear()

                                val chunkSize = minOf(inputBuffer.remaining(), pcmData.remaining())
                                if (chunkSize > 0) {
                                    val chunk = ByteArray(chunkSize)
                                    pcmData.get(chunk)
                                    inputBuffer.put(chunk)
                                    codec.queueInputBuffer(inputBufferId, 0, chunkSize, presentationTimeUs, 0)
                                    presentationTimeUs += (chunkSize / 2 * 1000000L) / sampleRate
                                } else {
                                    codec.queueInputBuffer(inputBufferId, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                }
                            }
                        }
                    }

                    // Get output
                    val outputBufferId = codec.dequeueOutputBuffer(bufferInfo, 10000)
                    when {
                        outputBufferId == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFormat = codec.outputFormat
                            trackIndex = muxer.addTrack(newFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outputBufferId >= 0 -> {
                            val outputBuffer = codec.getOutputBuffer(outputBufferId)
                            if (bufferInfo.size > 0 && outputBuffer != null && muxerStarted) {
                                outputBuffer.position(bufferInfo.offset)
                                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, outputBuffer, bufferInfo)
                            }

                            codec.releaseOutputBuffer(outputBufferId, false)

                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            } finally {
                if (muxerStarted) {
                    muxer.stop()
                }
                muxer.release()
                codec.stop()
                codec.release()
            }

            // Read the muxed file
            return tempFile.readBytes()
        } finally {
            tempFile.delete()
        }
    }
}
