package com.openvoice.offline

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Decodes the selected audio track locally, retaining at most the first 60 seconds. */
internal object ReferenceImporter {
    private const val MAX_INPUT_BYTES = 200L * 1024 * 1024
    private const val MIN_SECONDS = 6
    private const val MAX_SECONDS = 60

    data class Result(val seconds: Double, val trimmed: Boolean)

    fun import(context: Context, uri: Uri, destination: File): Result {
        val source = File(context.cacheDir, "reference-source.tmp")
        val staged = File(destination.parentFile, "reference-converted.tmp.wav")
        source.delete(); staged.delete()
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                source.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_INPUT_BYTES) { "File exceeds the 200 MB import limit." }
                        output.write(buffer, 0, n)
                    }
                }
            } ?: error("Unable to open the selected file.")
            val result = decode(source, staged)
            // Same directory, atomic replacement: a failed import never destroys the old reference.
            check(staged.renameTo(destination)) { "Could not save the converted reference." }
            return result
        } finally {
            source.delete(); staged.delete()
        }
    }

    private fun decode(source: File, output: File): Result {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(source.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track found. Choose an MP3, MP4 with audio, or WAV.")
            extractor.selectTrack(track)
            val inputFormat = extractor.getTrackFormat(track)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: error("Unknown audio format.")
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()
            var rate = 0
            var channels = 0
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var frames = 0L
            var sumSquares = 0.0
            var inputEnd = false
            var outputEnd = false
            var truncated = false
            var idle = 0
            val info = MediaCodec.BufferInfo()
            RandomAccessFile(output, "rw").use { wav ->
                wav.setLength(0); wav.write(ByteArray(44))
                while (!outputEnd) {
                    var progressed = false
                    if (!inputEnd) {
                        val index = decoder.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val buffer = decoder.getInputBuffer(index) ?: error("Audio decoder input unavailable.")
                            buffer.clear()
                            val count = extractor.readSampleData(buffer, 0)
                            if (count < 0) {
                                decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnd = true
                            } else {
                                decoder.queueInputBuffer(index, 0, count, extractor.sampleTime.coerceAtLeast(0), 0)
                                extractor.advance()
                            }
                            progressed = true
                        }
                    }
                    when (val index = decoder.dequeueOutputBuffer(info, 10_000)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val format = decoder.outputFormat
                            val newRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            val newChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            require(newRate in 8000..96000 && newChannels in 1..8) { "Unsupported audio sample rate or channel count." }
                            check(frames == 0L || (rate == newRate && channels == newChannels)) { "Audio format changes during the file." }
                            rate = newRate; channels = newChannels
                            encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                            progressed = true
                        }
                        MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                        else -> if (index >= 0) {
                            progressed = true
                            if (info.size > 0) {
                                check(rate > 0 && channels > 0) { "Audio decoder returned no format." }
                                val bytesPerSample = when (encoding) {
                                    AudioFormat.ENCODING_PCM_8BIT -> 1
                                    AudioFormat.ENCODING_PCM_16BIT -> 2
                                    AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                                    else -> error("Unsupported decoded PCM format ($encoding).")
                                }
                                val buffer = decoder.getOutputBuffer(index) ?: error("Audio decoder output unavailable.")
                                buffer.order(ByteOrder.LITTLE_ENDIAN)
                                buffer.position(info.offset); buffer.limit(info.offset + info.size)
                                val frameBytes = channels * bytesPerSample
                                check(info.size % frameBytes == 0) { "Incomplete decoded audio frame." }
                                val samples = minOf(buffer.remaining() / frameBytes, (rate.toLong() * MAX_SECONDS - frames).toInt())
                                val pcmBytes = ByteArray(samples * 2)
                                var pcmOffset = 0
                                while (buffer.remaining() >= frameBytes && frames < rate.toLong() * MAX_SECONDS) {
                                    var mono = 0.0
                                    repeat(channels) { mono += readSample(buffer, encoding) }
                                    mono = (mono / channels).coerceIn(-1.0, 1.0)
                                    sumSquares += mono * mono
                                    val pcm = (mono * 32767.0).roundToInt().coerceIn(-32768, 32767)
                                    pcmBytes[pcmOffset++] = (pcm and 255).toByte()
                                    pcmBytes[pcmOffset++] = ((pcm shr 8) and 255).toByte()
                                    frames++
                                }
                                wav.write(pcmBytes, 0, pcmOffset)
                                if (buffer.remaining() >= frameBytes) { truncated = true; outputEnd = true }
                            }
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputEnd = true
                            decoder.releaseOutputBuffer(index, false)
                        }
                    }
                    idle = if (progressed) 0 else idle + 1
                    check(idle < 1500) { "Audio decoder timed out." }
                }
                require(rate > 0 && frames >= rate.toLong() * MIN_SECONDS) { "Reference must contain at least 6 seconds of audio." }
                require(sumSquares / frames > 0.00001) { "Reference is too quiet; choose a clear voice recording." }
                wav.seek(0); writeHeader(wav, rate, frames.toInt() * 2)
            }
            return Result(frames.toDouble() / rate, truncated)
        } finally {
            try { decoder?.stop() } catch (_: Exception) { }
            decoder?.release()
            extractor.release()
        }
    }

    private fun readSample(buffer: ByteBuffer, encoding: Int): Double = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 255) - 128) / 128.0
        AudioFormat.ENCODING_PCM_16BIT -> buffer.short / 32768.0
        AudioFormat.ENCODING_PCM_FLOAT -> buffer.float.toDouble().let { if (it.isFinite()) it else 0.0 }
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
            val n = (buffer.get().toInt() and 255) or ((buffer.get().toInt() and 255) shl 8) or (buffer.get().toInt() shl 16)
            n / 8388608.0
        }
        AudioFormat.ENCODING_PCM_32BIT -> buffer.int / 2147483648.0
        else -> error("Unsupported PCM encoding.")
    }
    private fun writeHeader(out: RandomAccessFile, rate: Int, bytes: Int) {
        fun word(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        fun dword(v: Int) { word(v and 65535); word((v ushr 16) and 65535) }
        out.writeBytes("RIFF"); dword(bytes + 36); out.writeBytes("WAVEfmt ")
        dword(16); word(1); word(1); dword(rate); dword(rate * 2); word(2); word(16)
        out.writeBytes("data"); dword(bytes)
    }
}
