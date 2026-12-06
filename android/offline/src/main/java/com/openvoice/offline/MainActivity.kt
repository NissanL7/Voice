package com.openvoice.offline

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.text.Editable
import android.text.TextWatcher
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object NativeEngine {
    init { System.loadLibrary("openvoice_mobile") }
    @JvmStatic external fun generate(models: String, data: String, ort: String, reference: String, output: String, before: String, selected: String, after: String, speed: Float, pitch: Float): String
    @JvmStatic external fun unload()
    @JvmStatic external fun convertHindi(models: String, data: String, ort: String, reference: String, work: String, output: String, factors: String): String
}

/** On-device experimental voice studio, separate from the server-backed app. */
class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.MINUTES).build()
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var consent: CheckBox
    private lateinit var generate: Button
    private lateinit var modelsButton: Button
    private lateinit var hindiButton: Button
    private lateinit var hindiFullButton: Button
    private lateinit var qwenButton: Button
    private lateinit var languageChoice: Spinner
    private lateinit var importButton: Button
    private lateinit var playButton: Button
    private lateinit var exportButton: Button
    private lateinit var speed: SeekBar
    private lateinit var speedLabel: TextView
    private var busy = false
    private var player: MediaPlayer? = null
    private var pitchStart = -1
    private var pitchEnd = -1
    private lateinit var pitchLabel: TextView
    private lateinit var pitchChoice: Spinner
    private val modelDir get() = File(filesDir, "models")
    private val textDataDir get() = File(filesDir, "textdata")
    private val hindiDir get() = File(filesDir, "hindi-model/vits-piper-hi_IN-pratham-medium-int8")
    private val hindiFullDir get() = File(filesDir, "hindi-model-full/vits-piper-hi_IN-pratham-medium")
    private val qwenDir get() = File(filesDir, "qwen-models")
    private val qwenModels = listOf(
        Model("qwen-talker-0.6b-base-Q4_K_M.gguf", 628905056L, "4b468ec7b1f62b90ef4ca316c0aa57deadfd54b2cf9651703ea753cedaf04226"),
        Model("qwen-tokenizer-12hz-Q4_K_M.gguf", 254974752L, "cf3788b4d50aaa665fb6e57c170396aae03a3555fea52d2b5d0cda902d658039")
    )
    private val reference get() = File(filesDir, "reference.wav")
    private val output get() = File(filesDir, "generated.wav")
    private data class Model(val name: String, val size: Long, val sha256: String)
    private val models = listOf(
        Model("bert10.onnx", 189852830, "3a3a9fa7b37812a4231be2e6759e3a485679ac6f3027b90cf5efa013252c20ac"),
        Model("converter.onnx", 64322055, "246dc5f8515a11acf33884ad4d75d8192cfe00c7dd655eb81114c5f9205cade7"),
        Model("melo.onnx", 170490666, "42c12d9681b419976463a83eb9e1a0a4175f64d8f5e8de39f265d8c870fb9997"),
        Model("ref_enc.onnx", 1638822, "ab58edb122c7772394e7528d586479f8a4fa22a25698d9b14323f2919689cc45")
    )
    private val base = "https://github.com/utyujinn/openvoice-server/releases/download/models-v1/"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(12, 18, 44)
        window.navigationBarColor = Color.rgb(10, 14, 35)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        fun glass(fill: Int, stroke: Int, radius: Int = 22) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE; cornerRadius = dp(radius).toFloat()
            setColor(fill); setStroke(dp(1), stroke)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(20), dp(18), dp(36))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(14, 24, 56), Color.rgb(37, 25, 69), Color.rgb(8, 29, 52)))
        }
        var container = root
        fun card(title: String, subtitle: String? = null) {
            container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(16), dp(18), dp(18))
                background = glass(0x383F557E, 0x6AFFFFFF)
                elevation = dp(4).toFloat()
                root.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
            }
            TextView(this).apply { text = title; textSize = 19f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE); container.addView(this) }
            if (subtitle != null) TextView(this).apply { text = subtitle; textSize = 13f; setTextColor(0xFFD4DDF0.toInt()); setPadding(0, dp(5), 0, dp(5)); container.addView(this) }
        }
        fun label(s: String, size: Float = 14f): TextView = TextView(this).apply {
            text = s; textSize = size; setTextColor(0xFFE1E9F9.toInt()); setPadding(0, dp(8), 0, dp(7)); container.addView(this)
        }
        fun button(s: String, action: () -> Unit): Button = Button(this).apply {
            text = s; isAllCaps = false; textSize = 14f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            backgroundTintList = null; background = glass(0x8C617BD4.toInt(), 0x80FFFFFF.toInt(), 16)
            minHeight = dp(48); setPadding(dp(14), dp(8), dp(14), dp(8))
            container.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            setOnClickListener { if (!busy) action() }
        }
        fun spinner(items: List<String>): Spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
            // The framework spinner row uses dark text; keep a light translucent surface for contrast.
            background = glass(0xE6F1F4FF.toInt(), 0x9AFFFFFF.toInt(), 14)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            container.addView(this, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
        }
        label("OPENVOICE  /  ON DEVICE", 12f).apply { setTextColor(0xFFAACDFF.toInt()); letterSpacing = .12f }
        label("OpenVoice Offline", 28f).apply { setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD) }
        label("Your voice studio, privately on your phone.", 15f)
        card("Studio status", "Experimental • English & Hindi • no server")
        status = label("Checking model files…")
        card("01  ·  Models", "One-time downloads. Inference runs locally after setup.")
        modelsButton = button("Download / verify models") { downloadModels() }
        hindiButton = button("Download Hindi model") { downloadHindi(false) }
        hindiFullButton = button("Download Hindi full-precision model") { downloadHindi(true) }
        label("Hindi full precision uses the same Piper voice without int8 quantization (~67 MB); it may sound different, but better quality is not guaranteed.")
        qwenButton = button("Download Qwen English model") { downloadQwen() }
        label("Qwen English is experimental, requires an extra ~884 MB download, and may be very slow or run out of memory on this phone. Quality has not yet been compared.")
        label("Main models: ~426 MB. Hindi adds ~21 MB. Hindi model licensing is uncertain; personal, non-commercial testing only.")
        languageChoice = spinner(listOf("English", "Hindi (experimental)", "English — Qwen (experimental)", "Hindi — full precision (experimental)"))
        card("02  ·  Reference voice", "Select a clear recording of one person with their permission.")
        importButton = button("Choose reference audio or video") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"; putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/mp4")); addCategory(Intent.CATEGORY_OPENABLE)
            }
            startActivityForResult(intent, 10)
        }
        label("MP3, MP4 (audio track), or WAV • converted to WAV automatically. The first 60 seconds are kept; at least 6 seconds of audible audio are needed.")
        consent = CheckBox(this).apply { text = "I own this voice or have explicit permission to use it."; setTextColor(Color.WHITE); buttonTintList = ColorStateList.valueOf(0xFFB7C7FF.toInt()); container.addView(this) }
        card("03  ·  Create", "Write what you want your voice to say.")
        input = EditText(this).apply {
            hint = "Enter text (up to 1,000 words)"
            setTextColor(Color.WHITE); setHintTextColor(0xFFB9C5DD.toInt())
            background = glass(0x3C101B37, 0x55FFFFFF, 16); setPadding(dp(14), dp(12), dp(14), dp(12))
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isVerticalScrollBarEnabled = true
            container.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(144)).apply { topMargin = dp(8) })
        }
        val counter = label("0 / 1,000 words • maximum 12,000 characters")
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                pitchStart = -1; pitchEnd = -1
                if (::pitchLabel.isInitialized) pitchLabel.text = "No words marked for pitch."
                val words = countWords(s?.toString().orEmpty())
                counter.text = "$words / 1,000 words • maximum 12,000 characters"
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        card("04  ·  Fine tune", "Highlight a phrase to adjust its pitch.")
        pitchLabel = label("No words marked for pitch.")
        button("Mark selected words for pitch") {
            val a = minOf(input.selectionStart, input.selectionEnd)
            val b = maxOf(input.selectionStart, input.selectionEnd)
            if (a < 0 || a >= b || input.text.substring(a, b).isBlank()) {
                refresh("Select a word or phrase in the text first, then tap Mark selected words.")
            } else if ((a > 0 && a < input.text.length && Character.isLowSurrogate(input.text[a])) ||
                       (b > 0 && b < input.text.length && Character.isLowSurrogate(input.text[b]))) {
                refresh("Select whole characters for the pitch effect.")
            } else {
                pitchStart = a; pitchEnd = b
                pitchLabel.text = "Marked ${b - a} characters for pitch. Editing the text clears the selection."
            }
        }
        pitchChoice = spinner(listOf("Selected words: normal pitch", "Selected words: higher pitch", "Selected words: lower pitch"))
        label("Pitch is an audio effect, not emotion. Higher pitch is faster; lower pitch is slower. Qwen currently requires normal pitch and 1.0× speed.")
        speedLabel = label("Speed: 1.0×")
        speed = SeekBar(this).apply { max = 15; progress = 5; progressTintList = ColorStateList.valueOf(0xFFAFC3FF.toInt()); thumbTintList = ColorStateList.valueOf(Color.WHITE); container.addView(this); setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { speedLabel.text = "Speed: ${String.format(java.util.Locale.US, "%.1f", .5f + p / 10f)}×" }
            override fun onStartTrackingTouch(s: SeekBar?) {} ; override fun onStopTrackingTouch(s: SeekBar?) {}
        }) }
        card("05  ·  Output", "Generate, listen, and export your AI audio.")
        generate = button("Generate on phone") { generateAudio() }
        playButton = button("Play last output") { play() }
        exportButton = button("Export last output") {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "audio/wav"; putExtra(Intent.EXTRA_TITLE, "AI-generated-voice.wav") }, 11)
        }
        button("Delete reference and generated audio") {
            AlertDialog.Builder(this).setMessage("Delete the private reference and last generated audio from this app? Exported copies are not deleted.").setNegativeButton("Cancel", null).setPositiveButton("Delete") { _, _ ->
                player?.release(); player = null; reference.delete(); output.delete(); consent.isChecked = false; refresh("Private audio deleted.")
            }.show()
        }
        label("Audio is AI-generated. This preview does not embed a watermark; disclose AI use when sharing.")
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                insets
            }
            addView(root)
        })
        task("Checking model files…") { prepareData(); verifyAll(); "Ready. Choose a reference and enter text." }
    }
    private fun refresh(message: String) {
        status.text = message
        modelsButton.isEnabled = !busy; hindiButton.isEnabled = !busy; hindiFullButton.isEnabled = !busy; qwenButton.isEnabled = !busy; importButton.isEnabled = !busy
        generate.isEnabled = !busy && reference.exists()
        playButton.isEnabled = !busy && output.exists(); exportButton.isEnabled = !busy && output.exists()
        listOf(modelsButton, hindiButton, hindiFullButton, qwenButton, importButton, generate, playButton, exportButton).forEach { it.alpha = if (it.isEnabled) 1f else 0.45f }
    }
    private fun task(message: String, work: () -> String) {
        busy = true; refresh(message)
        worker.execute {
            val result = try { work() } catch (e: Throwable) { "Error: ${e.message ?: e.javaClass.simpleName}" }
            runOnUiThread { if (!isFinishing && !isDestroyed) { busy = false; refresh(result) } }
        }
    }
    private fun prepareData() {
        textDataDir.mkdirs()
        for (name in assets.list("textdata") ?: emptyArray()) {
            val dest = File(textDataDir, name)
            if (!dest.exists()) assets.open("textdata/$name").use { src -> dest.outputStream().use { src.copyTo(it) } }
        }
    }
    private fun digest(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input -> val buffer = ByteArray(64 * 1024); while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
    private fun valid(m: Model): Boolean = File(modelDir, m.name).let { it.isFile && it.length() == m.size && digest(it) == m.sha256 }
    private fun verifyAll() { check(models.all { valid(it) }) { "Models not installed. Tap Download / verify models." } }
    private fun downloadModels() = task("Downloading models. Keep the app open; this may take a while…") {
        modelDir.mkdirs()
        for ((i, model) in models.withIndex()) {
            if (valid(model)) continue
            val target = File(modelDir, model.name); val temp = File(modelDir, model.name + ".part")
            temp.delete()
            runOnUiThread { status.text = "Downloading ${i + 1}/${models.size}: ${model.name}…" }
            try {
                http.newCall(Request.Builder().url(base + model.name).build()).execute().use { response ->
                    check(response.isSuccessful) { "Download failed: HTTP ${response.code}" }
                    val body = response.body ?: error("Empty download")
                    body.byteStream().use { input -> temp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024); var total = 0L
                        while (true) { val n = input.read(buffer); if (n < 0) break; total += n; check(total <= model.size) { "Unexpected download size" }; output.write(buffer, 0, n) }
                    } }
                }
                check(temp.length() == model.size && digest(temp) == model.sha256) { "Model checksum mismatch: ${model.name}" }
                check(temp.renameTo(target)) { "Could not save model" }
            } finally { temp.delete() }
        }
        prepareData(); verifyAll(); "Models installed and verified. Choose a reference."
    }
    private fun validQwen(m: Model): Boolean = File(qwenDir, m.name).let { it.isFile && it.length() == m.size && digest(it) == m.sha256 }
    private fun downloadQwen() = task("Downloading Qwen English models (~884 MB). Keep the app open…") {
        qwenDir.mkdirs()
        for ((i, model) in qwenModels.withIndex()) {
            if (validQwen(model)) continue
            val target = File(qwenDir, model.name); val temp = File(qwenDir, model.name + ".part")
            temp.delete()
            runOnUiThread { status.text = "Downloading Qwen ${i + 1}/${qwenModels.size}: ${model.name}…" }
            try {
                val url = "https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF/resolve/968442208ea86f312b6b67ac8ef0c1b551967e35/${model.name}"
                http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    check(response.isSuccessful) { "Qwen download failed: HTTP ${response.code}" }
                    val body = response.body ?: error("Empty Qwen download")
                    body.byteStream().use { source -> temp.outputStream().buffered().use { dest ->
                        val buffer = ByteArray(65536); var total = 0L
                        while (true) { val n = source.read(buffer); if (n < 0) break; total += n; check(total <= model.size) { "Unexpected Qwen download size" }; dest.write(buffer, 0, n) }
                    } }
                }
                check(temp.length() == model.size && digest(temp) == model.sha256) { "Qwen model checksum mismatch: ${model.name}" }
                check(temp.renameTo(target)) { "Could not install Qwen model" }
            } finally { temp.delete() }
        }
        "Qwen English models installed. Choose English — Qwen and test with your voice."
    }
    private fun hindiReady(dir: File): Boolean = File(dir, ".complete").isFile &&
        File(dir, "hi_IN-pratham-medium.onnx").isFile && File(dir, "tokens.txt").isFile &&
        File(dir, "espeak-ng-data/hi_dict").isFile

    private fun downloadHindi(full: Boolean) = task(if (full) "Downloading full-precision Hindi model (~67 MB)…" else "Downloading the experimental Hindi model (~21 MB)…") {
        val dir = if (full) hindiFullDir else hindiDir
        if (hindiReady(dir)) return@task if (full) "Hindi full-precision model already installed." else "Hindi model already installed."
        val archive = File(cacheDir, "hindi-model.part")
        val staging = File(filesDir, "hindi-staging")
        archive.delete(); staging.deleteRecursively(); staging.mkdirs()
        val expectedSize = if (full) 67238438L else 20987965L
        val name = if (full) "vits-piper-hi_IN-pratham-medium" else "vits-piper-hi_IN-pratham-medium-int8"
        val sha = if (full) "2084d321e1d2752f2b64ed3012ba27751df01a80da46f52920098cdcb7e35648" else "20f568c56207c13b9a0d9478aec8b7d1449122e618aeebc7211f6abc942b58b7"
        try {
            val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$name.tar.bz2"
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                check(response.isSuccessful) { "Hindi download failed: HTTP ${response.code}" }
                val body = response.body ?: error("Empty Hindi model download")
                body.byteStream().use { source -> archive.outputStream().use { dest ->
                    val buffer = ByteArray(65536); var total = 0L
                    while (true) { val n = source.read(buffer); if (n < 0) break; total += n; check(total <= expectedSize) { "Unexpected Hindi download size" }; dest.write(buffer, 0, n) }
                } }
            }
            check(archive.length() == expectedSize && digest(archive) == sha) { "Hindi model checksum mismatch" }
            val root = staging.canonicalFile
            var total = 0L; var count = 0
            TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered())).use { tar ->
                while (true) {
                    val entry = tar.nextTarEntry ?: break
                    check(++count <= 2000) { "Hindi model archive contains too many files" }
                    val dest = File(root, entry.name).canonicalFile
                    check(dest.path.startsWith(root.path + File.separator)) { "Unsafe Hindi model archive path" }
                    check(entry.isDirectory || entry.isFile) { "Unsupported Hindi archive entry" }
                    if (entry.isDirectory) { check(dest.mkdirs() || dest.isDirectory); continue }
                    total += entry.size; check(entry.size >= 0 && total <= 200L * 1024 * 1024) { "Hindi model archive is too large" }
                    dest.parentFile?.mkdirs()
                    dest.outputStream().use { tar.copyTo(it) }
                }
            }
            val extracted = File(staging, name)
            check(File(extracted, "hi_IN-pratham-medium.onnx").isFile && File(extracted, "tokens.txt").isFile && File(extracted, "espeak-ng-data/hi_dict").isFile) { "Hindi model is incomplete" }
            File(extracted, ".complete").writeText("verified archive $sha")
            val destination = File(filesDir, if (full) "hindi-model-full" else "hindi-model")
            destination.deleteRecursively()
            check(staging.renameTo(destination)) { "Could not install Hindi model" }
            if (full) "Hindi full-precision model installed. Select Hindi — full precision." else "Hindi model installed. Select Hindi and enter Devanagari text."
        } finally { archive.delete(); staging.deleteRecursively() }
    }

    private fun hindiChunks(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val result = mutableListOf<String>(); val current = StringBuilder()
        for (word in text.trim().split(Regex("\\s+"))) {
            check(word.length <= 160) { "A Hindi word is too long; please use shorter words." }
            if (current.isNotEmpty() && current.length + word.length + 1 > 160) {
                result.add(current.toString()); current.clear()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(word)
        }
        if (current.isNotEmpty()) result.add(current.toString())
        return result
    }

    private fun generateHindi(before: String, selected: String, after: String, speed: Float, pitch: Float, ort: String, output: File, full: Boolean): String {
        val hindiDir = if (full) hindiFullDir else this.hindiDir
        check(hindiReady(hindiDir)) { if (full) "Tap Download Hindi full-precision model first." else "Tap Download Hindi model first." }
        val work = File(cacheDir, "hindi-work")
        work.deleteRecursively(); check(work.mkdirs()) { "Could not create temporary work folder" }
        try {
            val vits = OfflineTtsVitsModelConfig(
                model = File(hindiDir, "hi_IN-pratham-medium.onnx").absolutePath,
                tokens = File(hindiDir, "tokens.txt").absolutePath,
                dataDir = File(hindiDir, "espeak-ng-data").absolutePath)
            val tts = OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(vits = vits, numThreads = 2)))
            val factors = mutableListOf<Float>()
            try {
                // A synthetic sentence from this base voice provides its source embedding;
                // the actual output still comes from the user's text.
                val anchor = tts.generate("नमस्ते, यह हमारी आवाज़ का एक छोटा सा परीक्षण है। आपका दिन शुभ हो।", speed = 1.0f)
                check(anchor.samples.isNotEmpty() && anchor.save(File(work, "anchor.wav").absolutePath)) { "Could not analyze Hindi base voice" }
                for ((segment, factor) in listOf(before to 1f, selected to pitch, after to 1f)) {
                    for (chunk in hindiChunks(segment)) {
                        val audio = tts.generate(chunk, speed = speed)
                        check(audio.samples.isNotEmpty() && audio.save(File(work, "part-${factors.size}.wav").absolutePath)) { "Hindi base speech generation failed" }
                        factors.add(factor)
                    }
                }
            } finally { tts.release() }
            check(factors.isNotEmpty()) { "Enter Hindi text to generate." }
            return NativeEngine.convertHindi(modelDir.absolutePath, textDataDir.absolutePath, ort, reference.absolutePath, work.absolutePath, output.absolutePath, factors.joinToString(","))
        } finally { work.deleteRecursively() }
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, result: Intent?) {
        super.onActivityResult(requestCode, resultCode, result)
        val uri = result?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == 10) {
            consent.isChecked = false
            task("Converting reference on your phone…") {
                val result = ReferenceImporter.import(this, uri, reference)
                val length = String.format(java.util.Locale.US, "%.1f", result.seconds)
                "Reference ready: $length seconds converted to WAV${if (result.trimmed) " (trimmed to the first 60 seconds)" else ""}. Confirm permission."
            }
        }
        if (requestCode == 11) task("Exporting WAV…") {
            contentResolver.openOutputStream(uri)?.use { out -> output.inputStream().use { it.copyTo(out) } } ?: error("Unable to save")
            "Export complete. Disclose that the audio is AI-generated."
        }
    }
    private fun countWords(text: String): Int {
        var words = 0
        var inWord = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val whitespace = Character.isWhitespace(cp) || Character.isSpaceChar(cp)
            if (!whitespace && !inWord) words++
            inWord = !whitespace
            i += Character.charCount(cp)
        }
        return words
    }
    private fun generateAudio() {
        val text = input.text.toString().trim(); val speedValue = .5f + speed.progress / 10f
        if (!consent.isChecked) { refresh("Confirm permission before generating."); return }
        if (countWords(text) !in 1..1000) { refresh("Enter 1–1,000 words of text."); return }
        if (text.codePointCount(0, text.length) > 12000) { refresh("Text must not exceed 12,000 characters."); return }
        val pitch = when (pitchChoice.selectedItemPosition) { 1 -> 1.26f; 2 -> 0.794f; else -> 1f }
        val fullHindi = languageChoice.selectedItemPosition == 3
        val hindi = languageChoice.selectedItemPosition == 1 || fullHindi
        val qwen = languageChoice.selectedItemPosition == 2
        if (qwen && (pitch != 1f || speed.progress != 5)) {
            refresh("Qwen preview currently needs normal pitch and 1.0× speed."); return
        }
        val raw = input.text.toString()
        if (pitch != 1f && (pitchStart < 0 || pitchEnd <= pitchStart || pitchEnd > raw.length)) {
            refresh("Select and mark a word or phrase before using the pitch effect."); return
        }
        val before = if (pitch == 1f) raw else raw.substring(0, pitchStart)
        val selected = if (pitch == 1f) "" else raw.substring(pitchStart, pitchEnd)
        val after = if (pitch == 1f) "" else raw.substring(pitchEnd)
        player?.release(); player = null
        task("Loading models and generating on your phone. Keep the app open; long texts can take many minutes…") {
            if (qwen) check(qwenModels.all { validQwen(it) }) { "Download / verify the Qwen English model first." }
            else { verifyAll(); prepareData() }
            val temp = File(filesDir, "generated.tmp.wav"); temp.delete()
            try {
                val ort = File(applicationInfo.nativeLibraryDir, "libonnxruntime.so").absolutePath
                val error = if (qwen) {
                    NativeEngine.unload()
                    QwenSynthesis.generate(qwenDir, reference, temp, raw)
                    ""
                } else if (hindi) generateHindi(before, selected, after, speedValue, pitch, ort, temp, fullHindi) else
                    NativeEngine.generate(modelDir.absolutePath, textDataDir.absolutePath, ort, reference.absolutePath, temp.absolutePath, before, selected, after, speedValue, pitch)
                check(error.isEmpty()) { error }
                check(temp.renameTo(output)) { "Could not save output" }
                "Finished. Play or export your AI-generated audio."
            } finally { temp.delete() }
        }
    }
    private fun play() {
        try {
            player?.release(); player = MediaPlayer().apply { setDataSource(output.absolutePath); prepare(); start(); setOnCompletionListener { release(); player = null } }
            refresh("Playing generated audio.")
        } catch (e: Exception) { refresh("Playback failed: ${e.message}") }
    }
    override fun onDestroy() { player?.release(); worker.shutdown(); super.onDestroy() }
}
