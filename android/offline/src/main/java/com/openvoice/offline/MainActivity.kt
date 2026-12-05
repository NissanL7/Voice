package com.openvoice.offline

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.MediaPlayer
import android.text.Editable
import android.text.TextWatcher
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object NativeEngine {
    init { System.loadLibrary("openvoice_mobile") }
    @JvmStatic external fun generate(models: String, data: String, ort: String, reference: String, output: String, text: String, speed: Float): String
}

/** English-only offline experiment, deliberately separate from the server-backed app. */
class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.MINUTES).build()
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var consent: CheckBox
    private lateinit var generate: Button
    private lateinit var modelsButton: Button
    private lateinit var importButton: Button
    private lateinit var playButton: Button
    private lateinit var exportButton: Button
    private lateinit var speed: SeekBar
    private lateinit var speedLabel: TextView
    private var busy = false
    private var player: MediaPlayer? = null
    private val modelDir get() = File(filesDir, "models")
    private val textDataDir get() = File(filesDir, "textdata")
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
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 40) }
        fun label(s: String, size: Float = 16f): TextView = TextView(this).apply { text = s; textSize = size; setPadding(0, 12, 0, 8); root.addView(this) }
        fun button(s: String, action: () -> Unit): Button = Button(this).apply { text = s; root.addView(this); setOnClickListener { if (!busy) action() } }
        label("OpenVoice Offline", 26f)
        label("Experimental • English only • no server", 16f)
        label("Download approximately 426 MB of model files once from a third-party GitHub release. Generation then runs on this phone; speed and memory use are unverified. Use only a voice you own or have permission to use.")
        status = label("Checking model files…")
        modelsButton = button("Download / verify models") { downloadModels() }
        importButton = button("Choose reference WAV") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "audio/*"; addCategory(Intent.CATEGORY_OPENABLE) }
            startActivityForResult(intent, 10)
        }
        label("Reference must be a clear 6–60 second uncompressed WAV. MP3 and M4A are not supported in this preview.")
        consent = CheckBox(this).apply { text = "I own this voice or have explicit permission to use it."; root.addView(this) }
        input = EditText(this).apply {
            hint = "Enter English text (up to 1,000 words)"
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isVerticalScrollBarEnabled = true
            val height = (144 * resources.displayMetrics.density).toInt()
            root.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height))
        }
        val counter = label("0 / 1,000 words • maximum 12,000 characters")
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val words = countWords(s?.toString().orEmpty())
                counter.text = "$words / 1,000 words • maximum 12,000 characters"
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        speedLabel = label("Speed: 1.0×")
        speed = SeekBar(this).apply { max = 15; progress = 5; root.addView(this); setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { speedLabel.text = "Speed: ${String.format(java.util.Locale.US, "%.1f", .5f + p / 10f)}×" }
            override fun onStartTrackingTouch(s: SeekBar?) {} ; override fun onStopTrackingTouch(s: SeekBar?) {}
        }) }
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
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })
        task("Checking model files…") { prepareData(); verifyAll(); "Ready. Choose a reference WAV and enter English text." }
    }
    private fun refresh(message: String) {
        status.text = message
        modelsButton.isEnabled = !busy; importButton.isEnabled = !busy
        generate.isEnabled = !busy && reference.exists()
        playButton.isEnabled = !busy && output.exists(); exportButton.isEnabled = !busy && output.exists()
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
        prepareData(); verifyAll(); "Models installed and verified. Choose a reference WAV."
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, result: Intent?) {
        super.onActivityResult(requestCode, resultCode, result)
        val uri = result?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == 10) task("Importing reference…") {
            val temp = File(filesDir, "reference.tmp")
            try {
                contentResolver.openInputStream(uri)?.use { input -> temp.outputStream().use { out ->
                    val buffer = ByteArray(65536); var total = 0L
                    while (true) { val n = input.read(buffer); if (n < 0) break; total += n; check(total <= 20 * 1024 * 1024) { "Reference exceeds 20 MB" }; out.write(buffer, 0, n) }
                } } ?: error("Unable to open file")
                check(temp.renameTo(reference)) { "Could not save reference" }
                "Reference imported. Confirm permission and enter English text."
            } finally { temp.delete() }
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
        if (countWords(text) !in 1..1000) { refresh("Enter 1–1,000 words of English text."); return }
        if (text.codePointCount(0, text.length) > 12000) { refresh("Text must not exceed 12,000 characters."); return }
        player?.release(); player = null
        task("Loading models and generating on your phone. Keep the app open; long texts can take many minutes…") {
            verifyAll(); prepareData()
            val temp = File(filesDir, "generated.tmp.wav"); temp.delete()
            try {
                val error = NativeEngine.generate(modelDir.absolutePath, textDataDir.absolutePath, File(applicationInfo.nativeLibraryDir, "libonnxruntime.so").absolutePath, reference.absolutePath, temp.absolutePath, text, speedValue)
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
