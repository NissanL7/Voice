package com.openvoice.offline

import com.qwen.tts.studio.engine.QwenEngine
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.roundToInt

/** Experimental Qwen3-TTS CPU voice cloning. No network is used during synthesis. */
internal object QwenSynthesis {
    fun generate(modelDir: File, reference: File, output: File, text: String) {
        require(text.isNotBlank()) { "Enter English text." }
        require(!text.contains('\u0000') && text.codePoints().allMatch { it <= 0xffff }) { "Qwen preview does not support emoji or NUL characters." }
        val embedding = File(output.parentFile, "qwen-reference.tmp.json")
        embedding.delete()
        try {
            QwenEngine().use { qwen ->
                check(qwen.setBackendPreference(QwenEngine.BACKEND_CPU)) { "Qwen CPU backend is unavailable." }
                check(qwen.setCpuThreads(2)) { "Could not configure Qwen CPU threads." }
                check(qwen.loadModels(modelDir.absolutePath, "qwen-talker-0.6b-base-Q4_K_M.gguf")) { qwen.getLastError() ?: "Could not load Qwen models." }
                check(qwen.extractSpeakerEmbedding(reference.absolutePath, embedding.absolutePath)) { qwen.getLastError() ?: "Could not analyze reference voice." }
                var rate = 0
                var bytes = 0L
                RandomAccessFile(output, "rw").use { wav ->
                    wav.setLength(0); wav.write(ByteArray(44))
                    for (chunk in chunks(text)) {
                        val result = qwen.synthesize(chunk, speakerEmbeddingPath = embedding.absolutePath,
                            params = QwenEngine.NativeParams(languageId = 2050, maxAudioTokens = 512))
                        val audio = result.audio
                        check(result.success && audio != null && audio.isNotEmpty()) { result.errorMsg ?: "Qwen did not generate audio." }
                        check(result.sampleRate in 8000..96000 && (rate == 0 || rate == result.sampleRate)) { "Unexpected Qwen output format." }
                        rate = result.sampleRate
                        check(audio.size <= rate * 45) { "Qwen generated an unexpectedly long segment." }
                        val pcm = ByteArray(audio.size * 2)
                        for (i in audio.indices) {
                            val v = audio[i]
                            check(v.isFinite()) { "Qwen returned invalid audio." }
                            val sample = (v.coerceIn(-1f, 1f) * 32767f).roundToInt()
                            pcm[2*i] = (sample and 255).toByte(); pcm[2*i+1] = ((sample shr 8) and 255).toByte()
                        }
                        wav.write(pcm); bytes += pcm.size
                        val gap = ByteArray(rate / 20 * 2); wav.write(gap); bytes += gap.size
                        check(bytes < Int.MAX_VALUE - 36L) { "Generated audio is too long." }
                    }
                    check(rate > 0 && bytes > 0) { "No speech was generated." }
                    wav.seek(0); header(wav, rate, bytes.toInt())
                }
            }
        } finally { embedding.delete() }
    }
    internal fun chunks(text: String): List<String> {
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        for (word in text.trim().split(Regex("\\s+"))) {
            require(word.length <= 80) { "Qwen cannot process a word longer than 80 characters." }
            if (current.isNotEmpty() && current.length + 1 + word.length > 80) {
                chunks.add(current.toString()); current.clear()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(word)
            if (word.endsWith('.') || word.endsWith('!') || word.endsWith('?')) {
                chunks.add(current.toString()); current.clear()
            }
        }
        if (current.isNotEmpty()) chunks.add(current.toString())
        return chunks
    }
    private fun header(wav: RandomAccessFile, rate: Int, bytes: Int) {
        fun word(v: Int) { wav.write(v and 255); wav.write((v ushr 8) and 255) }
        fun dword(v: Int) { word(v and 65535); word((v ushr 16) and 65535) }
        wav.writeBytes("RIFF"); dword(bytes + 36); wav.writeBytes("WAVEfmt "); dword(16); word(1); word(1)
        dword(rate); dword(rate * 2); word(2); word(16); wav.writeBytes("data"); dword(bytes)
    }
}
