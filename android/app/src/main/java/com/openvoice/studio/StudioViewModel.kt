package com.openvoice.studio

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

class StudioViewModel(app: Application) : AndroidViewModel(app) {
    val repo = StudioRepository(app)
    var screen by mutableStateOf("Home")
    var voices by mutableStateOf<List<Item>>(emptyList())
    var audio by mutableStateOf<List<Item>>(emptyList())
    var selected by mutableStateOf("")
    var text by mutableStateOf("")
    var language by mutableStateOf("EN")
    var speed by mutableFloatStateOf(1f)
    var status by mutableStateOf("Not connected")
    var message by mutableStateOf("")
    var busy by mutableStateOf(false)
    var jobId by mutableStateOf("")
    var reference by mutableStateOf<File?>(null)
    var consent by mutableStateOf(false)
    var voiceName by mutableStateOf("")
    var playerFile by mutableStateOf<File?>(null)
    var playerLabel by mutableStateOf("")
    var playSerial by mutableIntStateOf(0)

    fun run(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { message = e.message ?: "Something went wrong" }
    }
    fun refresh() = run {
        try {
            status = if (repo.json("health").optString("status") == "ok") "Backend connected" else "Model setup required"
            voices = repo.sync("voices"); audio = repo.sync("audio")
            if (voices.none { it.id == selected }) selected = voices.firstOrNull()?.id ?: ""
        } catch (e: Exception) {
            status = "Backend offline"; voices = repo.cached("voices"); audio = repo.cached("audio")
            throw e
        }
    }
    fun createVoice() = run {
        val f = reference ?: error("Record or import a reference first")
        require(consent) { "Confirm you have permission to use this voice" }
        require(voiceName.isNotBlank()) { "Enter a voice name" }
        busy = true
        try { repo.upload(voiceName, f); f.delete(); reference = null; voiceName = ""; consent = false; message = "Voice saved"; refresh() } finally { busy = false }
    }
    fun generate() = run {
        require(selected.isNotBlank()) { "Select a voice profile first" }
        require(text.isNotBlank()) { "Enter text to generate" }
        busy = true
        try {
            val result = repo.json("generate", "POST", JSONObject().put("voice_id", selected).put("text", text).put("language", language).put("speed", speed.toDouble()))
            val id = result.getString("id")
            jobId = id
            while (jobId == id) {
                delay(2000)
                if (jobId != id) break
                val job = repo.json("jobs/$id")
                when (job.getString("status")) {
                    "completed" -> { jobId = ""; message = "Audio is ready in History"; refresh(); break }
                    "failed" -> { jobId = ""; error(job.optString("error", "Generation failed")) }
                    "cancelled" -> { jobId = ""; message = "Generation cancelled"; break }
                }
            }
        } finally { busy = false }
    }
    fun cancel() = run { if (jobId.isNotEmpty()) { repo.json("jobs/$jobId", "DELETE"); jobId = ""; message = "Cancelled; active inference may finish in the background" } }
    fun remove(item: Item) = run { repo.json("${item.kind}/${item.id}", "DELETE"); repo.removeCached(item); playerFile = null; refresh() }
    fun rename(item: Item, name: String) = run { repo.json("${item.kind}/${item.id}", "PATCH", JSONObject().put("name", name)); refresh() }
    fun play(item: Item) = run {
        val path = if (item.kind == "voices") "voices/${item.id}/audio" else "audio/${item.id}"
        playerFile = repo.download(path); playerLabel = item.name; playSerial++
    }
    fun playReference() { reference?.let { playerFile = it; playerLabel = "Reference preview"; playSerial++ } }
    fun clearAll() = run { repo.json("data", "DELETE"); repo.clearCache(); voices = emptyList(); audio = emptyList(); selected = ""; playerFile = null; reference = null; message = "Server and local cached data deleted" }
}
