package com.videovault.app

import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*

data class Item(val id: Long, val title: String, val url: String, val status: Int, val done: Long, val total: Long)

class MainActivity : ComponentActivity() {
    private var link by mutableStateOf("")
    private val manager by lazy { getSystemService(DownloadManager::class.java) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(intent)
        setContent {
            MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Box(Modifier.safeDrawingPadding()) { Screen() } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); receive(intent) }

    private fun receive(i: Intent) {
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        link = Regex("https://\\S+").find(text)?.value ?: text
    }

    private fun start(v: Video) {
        val request = DownloadManager.Request(Uri.parse(v.url))
            .setTitle(v.name).setMimeType(v.mime)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        if (Build.VERSION.SDK_INT >= 29)
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_MOVIES, "VideoVault/${v.name}")
        else request.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_MOVIES, v.name)
        manager.enqueue(request)
    }

    private fun downloads(): List<Item> = buildList {
        manager.query(DownloadManager.Query())?.use { c ->
            fun col(n: String) = c.getColumnIndexOrThrow(n)
            while (c.moveToNext()) add(Item(
                c.getLong(col(DownloadManager.COLUMN_ID)),
                c.getString(col(DownloadManager.COLUMN_TITLE)).orEmpty(),
                c.getString(col(DownloadManager.COLUMN_URI)).orEmpty(),
                c.getInt(col(DownloadManager.COLUMN_STATUS)),
                c.getLong(col(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                c.getLong(col(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))))
        }
    }.sortedByDescending { it.id }

    @Composable
    private fun Screen() {
        var items by remember { mutableStateOf(emptyList<Item>()) }
        var message by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var playing by remember { mutableStateOf<Uri?>(null) }
        val scope = rememberCoroutineScope()
        var fast by remember { mutableStateOf(false) }
        var files by remember { mutableStateOf(emptyList<java.io.File>()) }

        fun download(url: String) = scope.launch {
            busy = true
            message = "Checking link…"
            message = try {
                val v = withContext(Dispatchers.IO) { Links.analyze(url) }
                if (items.any { it.url == v.url && it.status != DownloadManager.STATUS_FAILED }) "Already in your list"
                else {
                    val tag = if (fast && v.size > 0) withContext(Dispatchers.IO) { FastService.probe(v.url) } else null
                    if (tag != null && !FastService.active) startForegroundService(Intent(this@MainActivity, FastService::class.java)
                        .putExtra("url", v.url).putExtra("name", v.name).putExtra("size", v.size).putExtra("tag", tag))
                    else start(v)
                    "Started: ${v.name}" + if (v.size > 0) " (${v.size / 1_000_000} MB)" else ""
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { e.message ?: "Could not open that link" }
            busy = false
        }

        playing?.let { Player(it) { playing = null }; return }

        LaunchedEffect(Unit) {
            while (true) { items = withContext(Dispatchers.IO) { downloads() }
                files = java.io.File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "fast").listFiles()?.filterNot { it.name.endsWith(".part") }.orEmpty()
                delay(1000) }
        }

        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("VideoVault", style = MaterialTheme.typography.headlineMedium)
            OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), label = { Text("Direct video link") }, singleLine = true)
            Button({ download(link) }, Modifier.fillMaxWidth(), enabled = !busy && link.isNotBlank()) { Text("Download") }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Switch(fast, { fast = it })
                Text("Fast mode: Wi-Fi + mobile data (uses your data plan)", Modifier.weight(1f))
            }
            if (message.isNotEmpty()) Text(message)
            if (FastService.status.isNotEmpty()) Text(FastService.status)
            if (FastService.active) TextButton({ FastService.cancelled = true }) { Text("Cancel fast download") }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(files, key = { it.path }) { f ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(f.name)
                            Row {
                                TextButton({ playing = Uri.fromFile(f) }) { Text("Play") }
                                TextButton({ f.delete(); files = files - f }) { Text("Delete") }
                            }
                        }
                    }
                }
                items(items, key = { it.id }) { d ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(d.title)
                            val percent = if (d.total > 0) (d.done * 100 / d.total).toInt() else 0
                            Text(when (d.status) {
                                DownloadManager.STATUS_SUCCESSFUL -> "Saved, ${d.done / 1_000_000} MB"
                                DownloadManager.STATUS_FAILED -> "Failed"
                                DownloadManager.STATUS_PAUSED -> "Waiting for network, $percent%"
                                else -> "Downloading, $percent%"
                            })
                            Row {
                                if (d.status == DownloadManager.STATUS_SUCCESSFUL)
                                    TextButton({ playing = manager.getUriForDownloadedFile(d.id) }) { Text("Play") }
                                if (d.status == DownloadManager.STATUS_FAILED)
                                    TextButton({ manager.remove(d.id); items = items - d; download(d.url) }) { Text("Retry") }
                                TextButton({ manager.remove(d.id) }) {
                                    Text(if (d.status == DownloadManager.STATUS_SUCCESSFUL) "Delete" else "Cancel")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Player(uri: Uri, close: () -> Unit) {
        val context = LocalContext.current
        val player = remember(uri) { ExoPlayer.Builder(context).build().apply { setMediaItem(MediaItem.fromUri(uri)); prepare(); play() } }
        DisposableEffect(player) { onDispose { player.release() } }
        BackHandler(onBack = close)
        AndroidView({ PlayerView(it).apply { this.player = player } }, Modifier.fillMaxSize())
    }

}
