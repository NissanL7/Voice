package com.openvoice.studio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val purple = Color(0xFFB9A2FF)
private val dark = Color(0xFF0E1019)
private val surface = Color(0xFF191C2B)
private val studioColors = darkColorScheme(primary = purple, background = dark, surface = surface, secondary = Color(0xFF80C9F8))

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { MaterialTheme(colorScheme = studioColors) { StudioApp() } } }
    @Composable fun StudioApp(vm: StudioViewModel = viewModel()) {
        val ctx = this
        var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
        var recordingFile by remember { mutableStateOf<File?>(null) }
        var exportFile by remember { mutableStateOf<File?>(null) }
        val player = remember { ExoPlayer.Builder(ctx).build() }
        var isPlaying by remember { mutableStateOf(false) }
        var position by remember { mutableLongStateOf(0) }
        var duration by remember { mutableLongStateOf(0) }
        DisposableEffect(Unit) { onDispose { try { recorder?.stop(); recorder?.release() } catch (_: Exception) {}; player.release() } }
        LaunchedEffect(vm.playSerial, vm.playerFile) {
            val file = vm.playerFile
            if (file == null) { player.stop(); player.clearMediaItems() } else { player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file))); player.prepare(); player.play() }
        }
        LaunchedEffect(player) { while (true) { isPlaying = player.isPlaying; position = player.currentPosition.coerceAtLeast(0); duration = player.duration.coerceAtLeast(0); delay(350) } }
        fun startRecording() {
            try {
                val f = File(cacheDir, "reference-${System.currentTimeMillis()}.m4a")
                @Suppress("DEPRECATION") val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
                r.setAudioSource(MediaRecorder.AudioSource.MIC); r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4); r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC); r.setAudioEncodingBitRate(128000); r.setAudioSamplingRate(44100); r.setOutputFile(f.absolutePath); r.prepare(); r.start()
                recorder = r; recordingFile = f
            } catch (e: Exception) { vm.message = "Recording failed: ${e.message}" }
        }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) startRecording() else vm.message = "Microphone permission is required to record" }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) vm.run {
                val f = withContext(Dispatchers.IO) {
                    val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "reference.wav"
                    val ext = name.substringAfterLast('.', "").lowercase()
                    require(ext in listOf("wav", "mp3", "m4a")) { "Choose a WAV, MP3 or M4A file" }
                    val dest = File(cacheDir, "import-${System.currentTimeMillis()}.$ext")
                    try { contentResolver.openInputStream(uri)!!.use { input -> dest.outputStream().use { output ->
                        val buffer = ByteArray(8192); var total = 0L
                        while (true) { val n = input.read(buffer); if (n < 0) break; total += n; require(total <= 20 * 1024 * 1024) { "Recording exceeds 20 MB" }; output.write(buffer, 0, n) }
                    } } } catch (e: Exception) { dest.delete(); throw e }; dest
                }
                vm.reference?.delete(); vm.reference = f
            }
        }
        val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
            if (uri != null) vm.run { withContext(Dispatchers.IO) { contentResolver.openOutputStream(uri)?.use { out -> exportFile!!.inputStream().use { it.copyTo(out) } } ?: error("Cannot write to destination") }; vm.message = "Audio exported" }
        }
        LaunchedEffect(Unit) { if (vm.repo.url.isNotBlank()) vm.refresh() }
        var renameItem by remember { mutableStateOf<Item?>(null) }
        var renameText by remember { mutableStateOf("") }
        var deleteItem by remember { mutableStateOf<Item?>(null) }
        var confirmAll by remember { mutableStateOf(false) }
        renameItem?.let { item -> AlertDialog(onDismissRequest = { renameItem = null }, title = { Text("Rename") }, text = { OutlinedTextField(renameText, { renameText = it.take(80) }, singleLine = true) }, confirmButton = { TextButton(onClick = { vm.rename(item, renameText); renameItem = null }) { Text("Save") } }, dismissButton = { TextButton(onClick = { renameItem = null }) { Text("Cancel") } }) }
        deleteItem?.let { item -> AlertDialog(onDismissRequest = { deleteItem = null }, title = { Text("Delete ${item.name}?") }, text = { Text("This cannot be undone.") }, confirmButton = { TextButton(onClick = { vm.remove(item); deleteItem = null }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { deleteItem = null }) { Text("Cancel") } }) }
        if (confirmAll) AlertDialog(onDismissRequest = { confirmAll = false }, title = { Text("Delete all data?") }, text = { Text("This deletes all server voices, generated audio, jobs, and local cached metadata and audio. Exported files are not affected.") }, confirmButton = { TextButton(onClick = { vm.clearAll(); confirmAll = false }) { Text("Delete all") } }, dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } })
        Scaffold(bottomBar = {
            NavigationBar(containerColor = surface) {
                listOf("Home" to Icons.Default.Home, "Studio" to Icons.Default.Mic, "Library" to Icons.Default.Person, "History" to Icons.Default.List, "Settings" to Icons.Default.Settings).forEach { (label, icon) ->
                    NavigationBarItem(selected = vm.screen == label, onClick = { vm.screen = label }, icon = { Icon(icon, label) }, label = { Text(label, fontSize = 10.sp) })
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column { Text("OPENVOICE  /  STUDIO", color = purple, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp); Text(vm.screen, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
                    IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "Refresh") }
                }
                if (vm.message.isNotBlank()) Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF34304A))) { Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) { Text(vm.message, Modifier.weight(1f)); TextButton(onClick = { vm.message = "" }) { Text("Dismiss") } } }
                when (vm.screen) {
                    "Home" -> {
                        Panel { Text("YOUR VOICE, YOUR CANVAS", color = purple, fontSize = 11.sp, letterSpacing = 1.sp); Spacer(Modifier.height(8.dp)); Text("Make something\nworth hearing.", fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold); Spacer(Modifier.height(8.dp)); Text("Create with voices you have permission to use.", color = Color.LightGray); Spacer(Modifier.height(18.dp)); Button(onClick = { vm.screen = "Studio" }) { Text("Open voice studio  →") } }
                        Panel { Row(verticalAlignment = Alignment.CenterVertically) { Text("●", color = if (vm.status == "Backend connected") Color(0xFF7FE2B1) else Color(0xFFFFCA82)); Spacer(Modifier.width(8.dp)); Text(vm.status); Spacer(Modifier.weight(1f)); TextButton(onClick = { vm.screen = "Settings" }) { Text("Configure") } } }
                        Section("Recent audio", "${vm.audio.size} recordings")
                        if (vm.audio.isEmpty()) Empty("Your generated audio will appear here.") else vm.audio.take(3).forEach { item -> ItemCard(item, { vm.play(item) }, { renameItem = item; renameText = item.name }, { deleteItem = item }, null, null) }
                        Section("Voice library", "${vm.voices.size} voices")
                        if (vm.voices.isEmpty()) Empty("Create your first voice in Studio.") else vm.voices.take(3).forEach { item -> ItemCard(item, { vm.play(item) }, { renameItem = item; renameText = item.name }, { deleteItem = item }, null, null) }
                    }
                    "Studio" -> {
                        Section("01  Reference voice", "WAV · MP3 · M4A")
                        Panel {
                            Text("Create a voice profile", fontWeight = FontWeight.SemiBold); Text("Use a clear 6–60 second recording of one speaker.", color = Color.LightGray, fontSize = 13.sp)
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(vm.voiceName, { vm.voiceName = it.take(80) }, label = { Text("Voice name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = {
                                    if (recorder != null) {
                                        try { recorder?.stop(); recorder?.release(); vm.reference?.delete(); vm.reference = recordingFile; vm.message = "Recording ready to preview" } catch (e: Exception) { recordingFile?.delete(); vm.message = "Recording too short or failed" } finally { recorder = null; recordingFile = null }
                                    } else if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording() else permission.launch(Manifest.permission.RECORD_AUDIO)
                                }) { Text(if (recorder == null) "● Record" else "■ Stop") }
                                Spacer(Modifier.width(8.dp)); OutlinedButton(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("Import") }
                            }
                            vm.reference?.let { Row(verticalAlignment = Alignment.CenterVertically) { Text(it.name, Modifier.weight(1f), maxLines = 1, fontSize = 12.sp); TextButton(onClick = { vm.playReference() }) { Text("Preview") } } }
                            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(vm.consent, onCheckedChange = { vm.consent = it }); Text("I own this voice or have explicit permission to use it.", fontSize = 12.sp, lineHeight = 16.sp) }
                            Button(onClick = { vm.createVoice() }, enabled = !vm.busy && recorder == null, modifier = Modifier.fillMaxWidth()) { Text("Save voice profile") }
                        }
                        Section("02  Generate speech", "OPENVOICE V2")
                        Panel {
                            OutlinedTextField(vm.text, { vm.text = it.take(2000) }, label = { Text("What should your voice say?") }, modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp), supportingText = { Text("${vm.text.length} / 2000") })
                            Choice("Voice", vm.voices.map { it.id to it.name }, vm.selected) { vm.selected = it }
                            Choice("Language", listOf("EN" to "English", "ES" to "Spanish", "FR" to "French", "ZH" to "Chinese", "JP" to "Japanese", "KR" to "Korean"), vm.language) { vm.language = it }
                            Text("Speaking speed  ${"%.1f".format(vm.speed)}×", fontSize = 13.sp); Slider(value = vm.speed, onValueChange = { vm.speed = it }, valueRange = 0.5f..2f)
                            if (vm.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Spacer(Modifier.height(8.dp)) }
                            Button(onClick = { vm.generate() }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) { Text("Generate speech  ✦") }
                            if (vm.jobId.isNotEmpty()) TextButton(onClick = { vm.cancel() }) { Text("Cancel generation") }
                            Text("Generated speech should be disclosed as AI-generated where it matters.", fontSize = 12.sp, color = Color.LightGray)
                        }
                    }
                    "Library", "History" -> {
                        val items = if (vm.screen == "Library") vm.voices else vm.audio
                        Section(if (vm.screen == "Library") "Saved voices" else "Generated audio", "${items.size} total")
                        if (items.isEmpty()) Empty("Nothing here yet.")
                        items.forEach { item -> ItemCard(item, { vm.play(item) }, { renameItem = item; renameText = item.name }, { deleteItem = item },
                            if (item.kind == "audio") ({ vm.run { exportFile = vm.repo.download("audio/${item.id}"); exporter.launch("ai-generated-${item.id.take(8)}.wav") } }) else null,
                            if (item.kind == "audio") ({ vm.run { val f = vm.repo.download("audio/${item.id}"); val uri = FileProvider.getUriForFile(ctx, "$packageName.files", f); startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TEXT, "AI-generated audio").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share AI-generated audio")) } }) else null) }
                    }
                    "Settings" -> {
                        var url by remember { mutableStateOf(vm.repo.url) }; var token by remember { mutableStateOf(vm.repo.token) }
                        Section("Connection", "SELF-HOSTED")
                        Panel { Text("Connect to your private backend", fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(8.dp)); OutlinedTextField(url, { url = it }, label = { Text("HTTPS backend URL") }, modifier = Modifier.fillMaxWidth(), singleLine = true); OutlinedTextField(token, { token = it }, label = { Text("API token") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), singleLine = true); Spacer(Modifier.height(8.dp)); Button(enabled = !vm.busy, onClick = { if (!url.trim().startsWith("https://", true)) vm.message = "An HTTPS URL is required" else { vm.run { if (vm.repo.url != url.trim().trimEnd('/')) { vm.repo.clearCache(); vm.voices = emptyList(); vm.audio = emptyList(); vm.selected = ""; vm.reference = null; vm.playerFile = null }; vm.repo.url = url; vm.repo.token = token; vm.refresh() } } }) { Text("Save & connect") } }
                        Section("About the engine", "")
                        Panel { Text("OpenVoice V2 + MeloTTS", fontWeight = FontWeight.Bold); Spacer(Modifier.height(6.dp)); Text("Runs on your configured server, not on this device. Output is WAV; speed is the only exposed model control.", color = Color.LightGray, fontSize = 13.sp) }
                        Section("Privacy & storage", "")
                        Panel { Text("Recordings are sent only to your configured backend. Keep the server private and use only authorized voices.", fontSize = 13.sp); TextButton(onClick = { vm.run { vm.repo.clearCache(); vm.reference = null; vm.playerFile = null; vm.message = "Local cached audio and metadata cleared" } }) { Text("Clear local cache") }; TextButton(onClick = { confirmAll = true }) { Text("Delete all server & local data", color = Color(0xFFFFA5AD)) } }
                    }
                }
                vm.playerFile?.let {
                    Panel { Text("NOW PLAYING", color = purple, fontSize = 10.sp, letterSpacing = 1.sp); Text(vm.playerLabel, maxLines = 1, fontWeight = FontWeight.SemiBold); Row(verticalAlignment = Alignment.CenterVertically) { IconButton(onClick = { if (player.isPlaying) player.pause() else player.play() }) { Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (isPlaying) "Pause" else "Play") }; Slider(value = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f, onValueChange = { player.seekTo((it * duration).toLong()) }, modifier = Modifier.weight(1f)); Text("${position / 1000}s / ${duration / 1000}s", fontSize = 11.sp) } }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable private fun Panel(content: @Composable ColumnScope.() -> Unit) { Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = surface), shape = MaterialTheme.shapes.large) { Column(Modifier.padding(16.dp), content = content) } }
@Composable private fun Section(title: String, hint: String) { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp); Text(hint, color = Color.Gray, fontSize = 11.sp) } }
@Composable private fun Empty(text: String) { Panel { Text(text, color = Color.LightGray, fontSize = 13.sp) } }
@Composable private fun Choice(label: String, choices: List<Pair<String,String>>, selected: String, choose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box { OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text("$label: ${choices.firstOrNull { it.first == selected }?.second ?: "Select"}  ▾") }; DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) { choices.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { choose(id); expanded = false }) } } }
}
@Composable private fun ItemCard(item: Item, play: () -> Unit, rename: () -> Unit, delete: () -> Unit, export: (() -> Unit)?, share: (() -> Unit)?) {
    Panel { Row(verticalAlignment = Alignment.CenterVertically) { IconButton(onClick = play) { Icon(Icons.Default.PlayArrow, "Play") }; Column(Modifier.weight(1f)) { Text(item.name, maxLines = 1, fontWeight = FontWeight.SemiBold); Text("${item.date.take(10)}  ·  ${item.info}", color = Color.LightGray, fontSize = 12.sp) }; var menu by remember { mutableStateOf(false) }; Box { IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }; DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) { DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; rename() }); if (export != null) DropdownMenuItem(text = { Text("Export") }, onClick = { menu = false; export() }); if (share != null) DropdownMenuItem(text = { Text("Share") }, onClick = { menu = false; share() }); DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; delete() }) } } } }
}
