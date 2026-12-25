@file:OptIn(ExperimentalMaterial3Api::class)

package com.blaze.grab

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

object Config {
    private val values = mutableStateMapOf("connections" to 8, "parallel" to 3, "limit" to 0, "retries" to 3)
    private var prefs: SharedPreferences? = null
    private var busy = 0
    private var window = 0L
    private var used = 0L
    private val gate = Any()

    fun load(c: Context) {
        val p = c.getSharedPreferences("config", Context.MODE_PRIVATE)
        prefs = p
        values.keys.toList().forEach { values[it] = p.getInt(it, values.getValue(it)) }
    }
    operator fun get(key: String) = values.getValue(key)
    fun set(key: String, value: Int) {
        values[key] = value
        prefs?.edit()?.putInt(key, value)?.apply()
    }
    @Synchronized fun acquire() = if (busy < get("parallel")) { busy++; true } else false
    @Synchronized fun release() { busy-- }
    fun throttle(n: Int) = synchronized(gate) {
        val cap = get("limit") * 1048576L
        if (cap > 0) {
            val now = SystemClock.elapsedRealtime()
            if (now - window >= 1000) { window = now; used = 0 }
            used += n
            if (used >= cap) Thread.sleep((window + 1000 - now).coerceAtLeast(0))
        }
    }
}

@Composable
fun Tile(icon: ImageVector) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Icon(icon, null, Modifier.padding(10.dp), MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun Label(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(text)
}

@Composable
fun MenuItem(icon: ImageVector, text: String, badge: Int = 0, click: () -> Unit) {
    DropdownMenuItem(text = { Text(text, style = MaterialTheme.typography.titleMedium) }, onClick = click,
        modifier = Modifier.padding(vertical = 2.dp), leadingIcon = { Tile(icon) },
        trailingIcon = { if (badge > 0) Badge { Text("$badge") } })
}

@Composable
fun BadgeButton(count: String, click: () -> Unit, icon: @Composable () -> Unit) {
    Box(Modifier.size(44.dp).clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 22.dp), onClick = click)) {
        Box(Modifier.align(Alignment.Center)) { icon() }
        if (count.isNotEmpty()) Badge(Modifier.align(Alignment.TopEnd)) { Text(count, maxLines = 1) }
    }
}

@Composable
fun DownloadSheet(title: String, videos: List<Video>, subs: List<Sub>, close: () -> Unit, started: () -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(title) }
    var pick by remember { mutableStateOf("") }
    val chosen = remember { mutableStateListOf<String>() }
    val video = videos.firstOrNull { it.url == pick } ?: videos.firstOrNull() ?: return
    fun size(v: Video) = if (v.bytes > 0) "≈ " + Formatter.formatShortFileSize(context, v.bytes) else "Size unknown"
    fun quality(v: Video) = if (v.height > 0) "${v.height}p" else "Original"
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(16.dp, 0.dp, 16.dp, 16.dp), Arrangement.spacedBy(10.dp)) {
            Text("Download", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("File name") },
                leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, null) },
                suffix = { Text(if (video.url.substringBefore('?').endsWith(".webm")) ".webm" else ".mp4") },
                singleLine = true, shape = RoundedCornerShape(16.dp))
            Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                videos.forEach { v ->
                    val on = v.url == video.url
                    Item(Icons.Rounded.HighQuality, quality(v) + "  •  " + size(v),
                        (if (v.hls) "HLS" else "File") + " · " + Uri.parse(v.url).host, on, { pick = v.url }) { RadioButton(on, null) }
                }
                if (subs.isNotEmpty()) Text("Subtitles (${subs.size})", style = MaterialTheme.typography.titleSmall)
                subs.forEach { s ->
                    val on = s.url in chosen
                    val file = s.url.substringBefore('?').substringAfterLast('/')
                    Item(Icons.Rounded.Subtitles, s.lang.ifEmpty { file }, file, on,
                        { if (!chosen.remove(s.url)) chosen.add(s.url) }) { Checkbox(on, null) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(close, Modifier.weight(1f).height(52.dp)) { Label(Icons.Rounded.Close, "Cancel") }
                Button({
                    val extra = subs.filter { it.url in chosen }
                        .map { JSONObject().put("url", it.url).put("lang", it.lang).put("headers", it.headers) }
                    Downloads.add(context, name.ifBlank { title }, JSONObject().put("url", video.url)
                        .put("audio", video.audio ?: "").put("headers", video.headers).put("hls", video.hls)
                        .put("total", video.bytes).put("res", quality(video)).put("subs", JSONArray(extra)))
                    started()
                }, Modifier.weight(1f).height(52.dp)) { Label(Icons.Rounded.Download, "Download") }
            }
        }
    }
}

@Composable
fun Item(icon: ImageVector, title: String, sub: String, selected: Boolean = false, onClick: () -> Unit = {},
         below: @Composable () -> Unit = {}, end: @Composable () -> Unit = {}) {
    Surface(onClick, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.White) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Tile(icon)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), Arrangement.spacedBy(4.dp)) {
                Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                below()
                Text(sub, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            end()
        }
    }
}

@Composable
fun Page(title: String, close: () -> Unit, actions: @Composable RowScope.() -> Unit = {},
         fab: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit) {
    BackHandler(onBack = close)
    Scaffold(
        topBar = { TopAppBar(title = { Text(title) }, actions = actions,
            navigationIcon = { IconButton(close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } }) },
        floatingActionButton = fab
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@Composable
fun Home(open: (String) -> Unit) {
    val context = LocalContext.current
    val sites = listOf(
        Triple("YouTube", "m.youtube.com", Icons.Rounded.SmartDisplay),
        Triple("Facebook", "m.facebook.com", Icons.Rounded.Facebook),
        Triple("Instagram", "instagram.com", Icons.Rounded.CameraAlt),
        Triple("Vimeo", "vimeo.com", Icons.Rounded.Videocam),
        Triple("Dailymotion", "dailymotion.com", Icons.Rounded.PlayCircle),
        Triple("X", "x.com", Icons.Rounded.Tag))
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Text("Grab", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
        Text("Open a video page, then tap Download.")
        sites.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (name, url, icon) ->
                    Surface({ Engine.load(url) }, Modifier.weight(1f), shape = RoundedCornerShape(20.dp), color = Color.White) {
                        Column(Modifier.padding(vertical = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                            Tile(icon)
                            Text(name, maxLines = 1, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        Item(Icons.Rounded.Download, "Downloads", "Manage files", onClick = { open("downloads") })
        Item(Icons.Rounded.Shield, "uBlock Origin", "Filter lists", onClick = { Engine.openUbo(context) })
        Item(Icons.Rounded.Settings, "Settings", "Connections and speed", onClick = { open("settings") })
    }
}

@Composable
fun TabsPage(close: () -> Unit) {
    Page("Tabs (${Engine.tabs.size})", close, fab = {
        ExtendedFloatingActionButton(text = { Text("New tab") }, icon = { Icon(Icons.Rounded.Add, null) },
            onClick = { Engine.newTab(); close() })
    }) {
        items(Engine.tabs.toList()) { t ->
            Item(if (t.url.isEmpty()) Icons.Rounded.Home else Icons.Rounded.Public, t.title, t.url.ifEmpty { "Home" },
                selected = t === Engine.current, onClick = { Engine.select(t); close() }) {
                IconButton({ Engine.close(t) }) { Icon(Icons.Rounded.Close, "Close tab") }
            }
        }
    }
}

@Composable
fun RulesPage(close: () -> Unit) {
    var input by remember { mutableStateOf("") }
    Page("Popup rules", close) {
        item {
            OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(), label = { Text("Domain") },
                leadingIcon = { Icon(Icons.Rounded.Public, null) }, singleLine = true)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ Rules.add(input, false); input = "" }, Modifier.weight(1f)) { Label(Icons.Rounded.Block, "Block") }
                FilledTonalButton({ Rules.add(input, true); input = "" }, Modifier.weight(1f)) { Label(Icons.Rounded.CheckCircle, "Allow") }
            }
        }
        if (Rules.map.isEmpty()) item { Text("No rules yet") }
        items(Rules.map.entries.map { it.key to it.value }.sortedBy { it.first }) { (name, allow) ->
            Item(if (allow) Icons.Rounded.CheckCircle else Icons.Rounded.Block, name,
                if (allow) "Always allowed" else "Always blocked") {
                Switch(allow, { Rules.set(name, it) })
                IconButton({ Rules.remove(name) }) { Icon(Icons.Rounded.Delete, "Delete") }
            }
        }
    }
}

private fun send(c: Context, uri: Uri, share: Boolean) {
    runCatching {
        val i = Intent(if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        c.startActivity(if (share) Intent.createChooser(i.setType("video/*").putExtra(Intent.EXTRA_STREAM, uri), null)
            else i.setDataAndType(uri, "video/*"))
    }
}

@Composable
fun DownloadsPage(settings: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var filter by remember { mutableIntStateOf(0) }
    val all = Downloads.jobs.asReversed().toList()
    val groups = listOf(all, all.filter { it.running || it.status == "Paused" }, all.filter { it.status == "Saved" },
        all.filter { it.status == "Cancelled" || it.status.startsWith("Failed") })
    val running = all.filter { it.running }
    Page("Downloads", close, actions = {
        IconButton({ running.forEach { it.halt(context, false) } }) { Icon(Icons.Rounded.Pause, "Pause all") }
        IconButton({ all.filter { it.status == "Paused" }.forEach { Downloads.start(context, it) } }) { Icon(Icons.Rounded.PlayArrow, "Resume all") }
        IconButton({ all.filter { it.status == "Saved" || it.status == "Cancelled" }.forEach { Downloads.remove(context, it) } }) {
            Icon(Icons.Rounded.ClearAll, "Clear finished")
        }
        IconButton(settings) { Icon(Icons.Rounded.Settings, "Settings") }
    }) {
        item {
            Item(Icons.Rounded.Speed, Formatter.formatShortFileSize(context, running.sumOf { it.speed }) + "/s",
                "${running.size} active", selected = true)
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                listOf("All", "Active", "Finished", "Errors").forEachIndexed { i, name ->
                    FilterChip(filter == i, { filter = i }, { Text("$name ${groups[i].size}") })
                }
            }
        }
        if (groups[filter].isEmpty()) item { Text("No downloads") }
        items(groups[filter], key = { it.uid }) { d ->
            var menu by remember { mutableStateOf(false) }
            val uri = d.file
            val saved = d.status == "Saved"
            val paused = d.status == "Paused"
            Item(if (d.running) Icons.Rounded.Downloading else if (saved) Icons.Rounded.Movie
                    else if (paused) Icons.Rounded.Pause else Icons.Rounded.ErrorOutline,
                d.name, d.detail(context), onClick = { if (uri != null) send(context, uri, false) },
                below = {
                    if (d.running && d.percent < 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (d.running || paused) LinearProgressIndicator(progress = { d.percent / 100f }, modifier = Modifier.fillMaxWidth())
                }) {
                if (d.running) IconButton({ d.halt(context, false) }) { Icon(Icons.Rounded.Pause, "Pause") }
                else if (!saved) IconButton({ Downloads.start(context, d) }) {
                    Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Refresh, "Resume")
                }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Options") }
                    DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
                        if (uri != null) {
                            MenuItem(Icons.Rounded.PlayArrow, "Open") { menu = false; send(context, uri, false) }
                            MenuItem(Icons.Rounded.Share, "Share") { menu = false; send(context, uri, true) }
                            MenuItem(Icons.Rounded.Delete, "Delete file") {
                                menu = false
                                runCatching { context.contentResolver.delete(uri, null, null) }
                                    .onSuccess { Downloads.remove(context, d) }
                            }
                        }
                        if (d.running || paused) MenuItem(Icons.Rounded.Close, "Cancel") { menu = false; d.halt(context, true) }
                        if (!d.running) MenuItem(Icons.Rounded.Clear, "Remove from list") { menu = false; Downloads.remove(context, d) }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsPage(close: () -> Unit) {
    Page("Settings", close) {
        item { Setting(Icons.Rounded.Hub, "Connections per download", "connections", 1..32) { "$it" } }
        item { Setting(Icons.Rounded.DynamicFeed, "Simultaneous downloads", "parallel", 1..6) { "$it" } }
        item { Setting(Icons.Rounded.Speed, "Speed limit", "limit", 0..50) { if (it == 0) "Unlimited" else "$it MB/s" } }
        item { Setting(Icons.Rounded.Replay, "Segment retries (HLS)", "retries", 0..10) { "$it" } }
    }
}

@Composable
private fun Setting(icon: ImageVector, title: String, key: String, range: IntRange, label: (Int) -> String) {
    val value = Config[key]
    Surface(shape = RoundedCornerShape(20.dp), color = Color.White) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tile(icon)
                Text(title, Modifier.weight(1f).padding(horizontal = 12.dp))
                Text(label(value), color = MaterialTheme.colorScheme.primary)
            }
            Slider(value.toFloat(), { Config.set(key, it.roundToInt()) },
                valueRange = range.first.toFloat()..range.last.toFloat())
        }
    }
}
