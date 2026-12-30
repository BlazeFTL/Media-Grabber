@file:OptIn(ExperimentalMaterial3Api::class)

package com.blazeftl.grabber

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import android.os.SystemClock
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import kotlin.math.roundToInt
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.painterResource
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
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

object Config {
    private val values = mutableStateMapOf("connections" to 8, "parallel" to 3, "limit" to 0, "retries" to 3, "sort" to 0, "min" to 0, "theme" to 0, "check" to 7, "popups" to 1, "ytchannel" to 0, "npchannel" to 0, "detect" to 1, "restore" to 0, "search" to 2)
    private var prefs: SharedPreferences? = null
    private var busy = 0
    private var window = 0L
    private var used = 0L
    private val gate = Any()

    private var chosen by mutableStateOf("")
    var folder: String
        get() = chosen.ifEmpty { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path }
        set(value) { chosen = value; prefs?.edit()?.putString("folder", value)?.apply() }
    val custom get() = chosen.isNotEmpty()

    fun load(c: Context) {
        val p = c.getSharedPreferences("config", Context.MODE_PRIVATE)
        prefs = p
        chosen = p.getString("folder", "") ?: ""
        values.keys.toList().forEach { values[it] = p.getInt(it, values.getValue(it)) }
        values["connections"] = values.getValue("connections").coerceAtMost(32)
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
fun FloatingMenu(open: Boolean, close: () -> Unit, modifier: Modifier = Modifier, offset: DpOffset = DpOffset.Zero,
    focusable: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(open, close, modifier, offset = offset, properties = PopupProperties(focusable = focusable), shape = RoundedCornerShape(16.dp),
        containerColor = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp, content = content)
}

@Composable
fun MenuItem(icon: ImageVector, text: String, badge: Int = 0, enabled: Boolean = true, state: String = "", danger: Boolean = false, click: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    DropdownMenuItem(text = { Text(text, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodyLarge) },
        onClick = click, enabled = enabled, modifier = Modifier.height(48.dp),
        leadingIcon = { Icon(icon, null, Modifier.size(24.dp)) },
        colors = MenuDefaults.itemColors(textColor = color, leadingIconColor = color),
        contentPadding = PaddingValues(horizontal = 16.dp),
        trailingIcon = if (badge > 0 || state.isNotEmpty()) ({
            if (badge > 0) Badge { Text("$badge") }
            else Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text(state, Modifier.padding(horizontal = 12.dp, vertical = 2.dp), style = MaterialTheme.typography.labelLarge)
            }
        }) else null)
}

@Composable
fun BadgeButton(count: String, click: () -> Unit, icon: @Composable () -> Unit) {
    Box(Modifier.size(40.dp).clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 20.dp), onClick = click)) {
        Box(Modifier.align(Alignment.Center)) { icon() }
        if (count.isNotEmpty()) Badge(Modifier.align(Alignment.TopEnd)) { Text(count, maxLines = 1) }
    }
}

@Composable
private fun Choice(icon: ImageVector, name: String, options: List<Pair<Int, String>>) {
    var open by remember { mutableStateOf(false) }
    val value = Config[name]
    Box {
        FilterChip(value != 0, { open = true }, { Text(options.first { it.first == value }.second) },
            leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) })
        DropdownMenu(open, { open = false }) {
            options.forEach { (option, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { Config.set(name, option); open = false })
            }
        }
    }
}

@Composable
fun DownloadSheet(title: String, page: String, grabbed: List<Video>, subs: List<Sub>, close: () -> Unit, started: () -> Unit) {
    val context = LocalContext.current
    val engine = YtDlp.engine(page)
    val result = if (engine == 1) YtDlp.results[page] else null
    var edited by remember { mutableStateOf<String?>(null) }
    var pick by remember { mutableStateOf("") }
    val chosen = remember { mutableStateListOf<String>() }
    LaunchedEffect(engine, page) { if (engine == 1) YtDlp.load(context, page) }
    val name = edited ?: result?.title?.ifEmpty { null } ?: title
    val all = if (engine == 1) result?.videos ?: emptyList() else grabbed
    val rank = compareBy<Video> { it.height }.thenBy { it.bytes }
    val min = Config["min"] * 1024L
    val videos = all.filter { it.bytes <= 0 || it.bytes >= min }.sortedWith(when (Config["sort"]) {
        1 -> rank
        2 -> compareByDescending<Video> { it.bytes }
        3 -> compareBy<Video> { it.bytes }
        else -> rank.reversed()
    })
    val best = videos.maxWithOrNull(rank)?.url
    val video = videos.firstOrNull { it.url == pick } ?: videos.firstOrNull()
    fun size(v: Video) = if (v.bytes > 0) (if (v.hls) "≈ " else "") + Formatter.formatShortFileSize(context, v.bytes) else "Size unknown"
    fun webm(v: Video) = v.ext == "webm" || v.url.substringBefore('?').endsWith(".webm") || v.url.contains("mime=video%2Fwebm")
    fun quality(v: Video) = if (v.height > 0) "${v.height}p" else "Original"
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(16.dp, 0.dp, 16.dp, 16.dp), Arrangement.spacedBy(10.dp)) {
            Text("Download", style = MaterialTheme.typography.titleLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(if (YouTube.owns(page)) "NewPipe" else "Grab", "yt-dlp").forEachIndexed { i, label ->
                    SegmentedButton(engine == i, { YtDlp.choose(page, i); pick = "" }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(label) }
                }
            }
            OutlinedTextField(name, { edited = it }, Modifier.fillMaxWidth(), label = { Text("File name") },
                leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, null) },
                suffix = { Text(if (video != null && webm(video)) ".webm" else ".mp4") },
                singleLine = true, shape = RoundedCornerShape(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(Icons.Rounded.SwapVert, "sort",
                    listOf(0 to "Highest quality", 1 to "Lowest quality", 2 to "Largest size", 3 to "Smallest size"))
                Choice(Icons.Rounded.FilterList, "min",
                    listOf(0 to "All sizes", 500 to "Hide < 500 KB", 1024 to "Hide < 1 MB", 5120 to "Hide < 5 MB", 10240 to "Hide < 10 MB"))
            }
            Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                if (videos.isEmpty()) Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                    val error = if (engine == 1) YtDlp.errors[page] else null
                    when {
                        engine == 1 && YtDlp.loading[page] == true -> {
                            CircularProgressIndicator()
                            Text(YtDlp.status.ifEmpty { "Waiting…" })
                        }
                        error != null -> {
                            Text(error)
                            TextButton({ YtDlp.load(context, page, true) }) { Text("Retry") }
                        }
                        all.isNotEmpty() -> Text("All files are hidden by the size filter")
                        else -> Text("Nothing detected. Play the video or switch to yt-dlp.")
                    }
                }
                videos.forEach { v ->
                    key(v.url) {
                        val on = v.url == video?.url
                        val mark = if (v.url == best && videos.size > 1) "  •  Best" else ""
                        val tags = listOfNotNull(size(v), if (v.hls) "HLS" else if (webm(v)) "WEBM" else "MP4", v.codec.ifEmpty { null },
                            if (v.seconds > 0) DateUtils.formatElapsedTime(v.seconds.toLong()) else null)
                        Item(Icons.Rounded.HighQuality, v.res.ifEmpty { quality(v) } + mark, "", on, { pick = v.url },
                            lead = { Thumb(v) }, below = {
                                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                                    tags.forEach { tag ->
                                        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                                            Text(tag, Modifier.padding(8.dp, 3.dp), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }) { RadioButton(on, null) }
                    }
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
                AccentButton({
                    video?.let { v ->
                        val extra = subs.filter { it.url in chosen }
                            .map { JSONObject().put("url", it.url).put("lang", it.lang).put("headers", it.headers) }
                        Downloads.add(context, name.ifBlank { title }, JSONObject().put("url", v.url)
                            .put("audio", v.audio ?: "").put("headers", v.headers).put("hls", v.hls).put("ext", v.ext)
                            .put("total", v.bytes).put("res", quality(v)).put("subs", JSONArray(extra)))
                        started()
                    }
                }, Modifier.weight(1f).height(52.dp), enabled = video != null) { Label(Icons.Rounded.Download, "Download") }
            }
        }
    }
}

@Composable
fun Item(icon: ImageVector, title: String, sub: String, selected: Boolean = false, onClick: () -> Unit = {},
         lead: @Composable () -> Unit = { Tile(icon) },
         below: @Composable () -> Unit = {}, end: @Composable () -> Unit = {}) {
    Surface(onClick, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.White) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            lead()
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), Arrangement.spacedBy(4.dp)) {
                Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                below()
                if (sub.isNotEmpty()) Text(sub, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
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
fun Home() {
    val sites = listOf(
        "YouTube" to "youtube.com", "Facebook" to "facebook.com", "Instagram" to "instagram.com", "TikTok" to "tiktok.com",
        "X" to "x.com", "Reddit" to "reddit.com", "Vimeo" to "vimeo.com", "Dailymotion" to "dailymotion.com",
        "Pinterest" to "pinterest.com", "Twitch" to "twitch.tv", "SoundCloud" to "soundcloud.com", "Threads" to "threads.net")
    val mobile = setOf("youtube.com", "facebook.com")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(16.dp))) {
                Image(painterResource(R.drawable.icon_bg), null, Modifier.fillMaxSize())
                Image(painterResource(R.drawable.icon_fg), null, Modifier.fillMaxSize().scale(1.3f))
            }
            Text("Media Grabber", style = MaterialTheme.typography.headlineMedium.copy(brush = Themes.brush()))
        }
        Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
            Icon(Icons.Rounded.Download, null, Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
            Text("Open a video page, then tap the download button.", Modifier.padding(start = 6.dp))
        }
        sites.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (name, host) ->
                    Surface({ Engine.load(if (host in mobile) "m.$host" else host) }, Modifier.weight(1f),
                        shape = RoundedCornerShape(18.dp), color = Color.White) {
                        Column(Modifier.padding(vertical = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                            SiteIcon("https://$host", 44.dp, known = true)
                            Text(name, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SiteRow(site: Site, open: () -> Unit, remove: () -> Unit) {
    Surface(open, Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Color.White) {
        Row(Modifier.padding(start = 10.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SiteIcon(site.url, 36.dp)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(site.title.ifEmpty { site.url }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(site.url, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            IconButton(remove) { Icon(Icons.Rounded.Close, "Remove", Modifier.size(20.dp)) }
        }
    }
}

@Composable
fun SitesPage(title: String, list: SiteList, clear: (() -> Unit)?, close: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Page(title, close, actions = {
        if (clear != null && list.items.isNotEmpty()) IconButton({ confirm = true }) { Icon(Icons.Rounded.DeleteSweep, "Clear all") }
    }) {
        if (list.items.isEmpty()) item { Text("Nothing here yet") }
        items(list.items.toList(), key = { it.url }) { s ->
            SiteRow(s, { Engine.load(s.url); close() }) { list.remove(s.url) }
        }
    }
    if (confirm && clear != null) Confirm("Clear history?", "All visited pages will be removed.", { confirm = false }) { clear() }
}

@Composable
fun Confirm(title: String, message: String, close: () -> Unit, ok: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton({ ok(); close() }) { Text("Clear") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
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
            val app = name.startsWith("app:")
            Item(if (allow) Icons.Rounded.CheckCircle else Icons.Rounded.Block, name.removePrefix("app:"),
                if (app) (if (allow) "App opens without asking" else "App never opens")
                else if (allow) "Always allowed" else "Always blocked") {
                Switch(allow, { Rules.set(name, it) })
                IconButton({ Rules.remove(name) }) { Icon(Icons.Rounded.Delete, "Delete") }
            }
        }
    }
}

private fun send(c: Context, uri: Uri, share: Boolean, type: String) {
    runCatching {
        val i = Intent(if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        c.startActivity(if (share) Intent.createChooser(i.setType(type).putExtra(Intent.EXTRA_STREAM, uri), null)
            else i.setDataAndType(uri, type))
    }.onFailure { Toast.makeText(c, "No app can open this file", Toast.LENGTH_SHORT).show() }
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
            Item(if (d.running) Icons.Rounded.Downloading else if (saved) (if (d.spec.optBoolean("file")) Icons.Rounded.Description else Icons.Rounded.Movie)
                    else if (paused) Icons.Rounded.Pause else Icons.Rounded.ErrorOutline,
                d.name, d.detail(context), onClick = { if (uri != null) send(context, uri, false, d.mime) },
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
                            MenuItem(Icons.Rounded.PlayArrow, "Open") { menu = false; send(context, uri, false, d.mime) }
                            MenuItem(Icons.Rounded.Share, "Share") { menu = false; send(context, uri, true, d.mime) }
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
    val context = LocalContext.current
    var ask by remember { mutableStateOf("") }
    fun done() { Toast.makeText(context, "Cleared", Toast.LENGTH_SHORT).show() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) folderPath(uri)?.let { Config.folder = it }
            ?: Toast.makeText(context, "Pick a folder from phone storage or SD card", Toast.LENGTH_LONG).show()
    }
    val opened = remember { mutableStateMapOf<String, Boolean>() }
    fun isOpen(name: String) = opened[name] ?: (name != "Updates")
    fun flip(name: String) { opened[name] = !isOpen(name) }
    fun visit(url: String) { Engine.newTab(); Engine.load(url); close() }
    Page("Settings", close) {
        item {
            Group("Theme", Icons.Rounded.Palette, isOpen("Theme"), { flip("Theme") }) { ThemePicker() }
        }
        item {
            Group("Browsing", Icons.Rounded.Language, isOpen("Browsing"), { flip("Browsing") }) {
                Setting(Icons.Rounded.Restore, "Restore tabs", "What to show when the app starts", "restore",
                    listOf(0, 1, 2)) { listOf("Last tab", "New tab", "Off")[it] }
                HorizontalDivider()
                Toggle(Icons.Rounded.Block, "Popup blocker", "Block popups and redirects", "popups")
            }
        }
        item {
            Group("Downloads", Icons.Rounded.Download, isOpen("Downloads"), { flip("Downloads") }) {
                Action(Icons.Rounded.Folder, "Download folder", Config.folder) {
                    if (Environment.isExternalStorageManager()) pick.launch(null)
                    else context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:${context.packageName}")))
                }
                if (Config.custom) {
                    HorizontalDivider()
                    Action(Icons.Rounded.RestartAlt, "Use default folder", "Download") { Config.folder = "" }
                }
                HorizontalDivider()
                Range(Icons.Rounded.Hub, "Connections per download", "More can be faster", "connections", 1..32)
                HorizontalDivider()
                Range(Icons.Rounded.DynamicFeed, "Simultaneous downloads", "Others wait in the queue", "parallel", 1..10)
                HorizontalDivider()
                Range(Icons.Rounded.Speed, "Speed limit", "In MB per second", "limit", 0..100) { if (it == 0) "Off" else "$it MB/s" }
                HorizontalDivider()
                Range(Icons.Rounded.Replay, "Retries", "For each failed part", "retries", 0..20)
            }
        }
        item {
            Group("Browsing data", Icons.Rounded.DeleteSweep, isOpen("Browsing data"), { flip("Browsing data") }) {
                Action(Icons.Rounded.History, "Clear history", "Visited pages and recently closed tabs") { ask = "history" }
                HorizontalDivider()
                Action(Icons.Rounded.Cookie, "Clear cookies", "Signs you out of websites") { ask = "cookies" }
                HorizontalDivider()
                Action(Icons.Rounded.Cached, "Clear cache", "Cached pages, images and site icons") { ask = "cache" }
            }
        }
        item {
            Group("Updates", Icons.Rounded.SystemUpdate, isOpen("Updates"), { flip("Updates") },
                if (Updater.release != null) "App update available" else "") { Updates() }
        }
        item {
            Group("About", Icons.Rounded.Info, isOpen("About"), { flip("About") }) { About(::visit) }
        }
    }
    if (ask.isNotEmpty()) Confirm("Clear $ask?", "This cannot be undone.", { ask = "" }) {
        when (ask) {
            "history" -> { Engine.clearHistory(); done() }
            "cookies" -> Engine.clearCookies { done() }
            "cache" -> Engine.clearCache(context) { done() }
            else -> {}
        }
    }
}

private fun folderPath(uri: Uri): String? {
    if (uri.authority != "com.android.externalstorage.documents") return null
    val id = DocumentsContract.getTreeDocumentId(uri)
    val root = when (val volume = id.substringBefore(':')) {
        "primary" -> Environment.getExternalStorageDirectory()
        "home" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        else -> File("/storage/$volume")
    }
    return File(root, id.substringAfter(':', "")).path
}

@Composable
private fun Group(title: String, icon: ImageVector, open: Boolean, toggle: () -> Unit, note: String = "",
                  content: @Composable ColumnScope.() -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(24.dp), color = Color.White,
        border = BorderStroke(1.5.dp, primary.copy(alpha = 0.4f))) {
        Column(Modifier.animateContentSize()) {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).clickable(onClick = toggle)
                .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = primary)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = primary)
                    if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
                }
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Collapse" else "Expand", tint = primary)
            }
            if (open) content()
        }
    }
}

@Composable
private fun Heading(icon: ImageVector, title: String, sub: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Setting(icon: ImageVector, title: String, sub: String, name: String,
                    options: List<Int>, label: (Int) -> String = { "$it" }) {
    Column(Modifier.padding(14.dp), Arrangement.spacedBy(12.dp)) {
        Heading(icon, title, sub)
        Chips(name, options, label)
    }
}

@Composable
private fun Range(icon: ImageVector, title: String, sub: String, name: String, range: IntRange,
                  label: (Int) -> String = { "$it" }) {
    val value = Config[name]
    Column(Modifier.padding(14.dp), Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Heading(icon, title, sub) }
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Text(label(value), Modifier.padding(12.dp, 4.dp), maxLines = 1, style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
        Slider(value.toFloat(), { Config.set(name, it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat())
    }
}

@Composable
private fun Chips(name: String, options: List<Int>, label: (Int) -> String, quiet: Boolean = false) {
    val value = Config[name]
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        (options + value).distinct().sorted().forEach { option ->
            key(option) {
                val on = option == value
                val corner by animateDpAsState(if (on) 22.dp else 10.dp, label = "corner")
                Surface({ Config.set(name, option) }, Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(corner))
                    .then(if (on && !quiet) Modifier.background(Themes.brush()) else Modifier), shape = RoundedCornerShape(corner),
                    color = if (!on) MaterialTheme.colorScheme.surfaceContainerHighest
                        else if (quiet) Color.White else Color.Transparent,
                    border = if (on && quiet) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    contentColor = if (!on) MaterialTheme.colorScheme.onSurface
                        else if (quiet) MaterialTheme.colorScheme.primary else Color.White) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(label(option), maxLines = 1, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun Toggle(icon: ImageVector, title: String, sub: String, name: String) {
    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Heading(icon, title, sub) }
        Switch(Config[name] == 1, { Config.set(name, if (it) 1 else 0) })
    }
}

@Composable
private fun ThemePicker() {
        Column(Modifier.padding(14.dp), Arrangement.spacedBy(8.dp)) {
            listOf("Solid" to Themes.solid, "Mixed" to Themes.mixed).forEach { (title, list) ->
                Text(title, style = MaterialTheme.typography.titleSmall)
                list.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { accent ->
                            val index = Themes.all.indexOf(accent)
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable { Config.set("theme", index) }.padding(vertical = 6.dp),
                                Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                                Box(Modifier.size(44.dp).clip(CircleShape).background(Themes.brush(accent)), Alignment.Center) {
                                    if (index == Config["theme"]) Icon(Icons.Rounded.Check, "Selected", tint = Color.White)
                                }
                                Text(accent.name, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
}

@Composable
private fun Updates() {
    val context = LocalContext.current
    val release = Updater.release
    val app = Updater.status
    val ytdlp = YtDlp.status
    val newpipe = NewPipeCheck.text()
    val channel: (Int) -> String = { if (it == 0) "Stable" else "Nightly" }
    UpdateRow(Icons.Rounded.SystemUpdate, "Media Grabber app",
        if (release != null) "Version ${release.version} available · installed ${Updater.current}"
        else "Installed ${Updater.current}" + if (app.isEmpty()) "" else " · $app",
        if (release != null) "Update" else "Check",
        app == "Checking…" || Updater.percent >= 0,
        { if (release != null) Updater.install(context) else Updater.check(true) }) {
        if (release != null && app.isNotEmpty()) Text(app, style = MaterialTheme.typography.bodySmall)
        if (Updater.percent >= 0) LinearProgressIndicator(progress = { Updater.percent / 100f }, modifier = Modifier.fillMaxWidth())
        if (release != null) IgnoreButton()
    }
    HorizontalDivider()
    UpdateRow(Icons.Rounded.Download, "yt-dlp",
        ytdlp.ifEmpty { YtDlp.installed(context).let { if (it.isEmpty()) "Bundled version" else "Installed $it" } },
        "Update", ytdlp.startsWith("Updating") || ytdlp.startsWith("Starting"),
        { YtDlp.update(context) }) {
        Text("Video engine for most sites. Version type:", style = MaterialTheme.typography.bodySmall)
        Chips("ytchannel", listOf(0, 1), channel, quiet = true)
    }
    HorizontalDivider()
    UpdateRow(Icons.Rounded.Extension, "NewPipeExtractor", newpipe,
        "Check", newpipe == "Checking…", { NewPipeCheck.check(context) }) {
        Text("YouTube engine. New versions arrive with app updates. Version type:", style = MaterialTheme.typography.bodySmall)
        Chips("npchannel", listOf(0, 1), channel, quiet = true)
    }
    HorizontalDivider()
    Range(Icons.Rounded.Schedule, "Automatic checks", "For all three. yt-dlp also installs by itself.", "check", 1..30) {
        if (it == 1) "Daily" else "$it days"
    }
}

@Composable
private fun UpdateRow(icon: ImageVector, name: String, state: String, button: String, busy: Boolean,
                      click: () -> Unit, extra: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(14.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Heading(icon, name, state) }
            AccentButton(click, Modifier.padding(start = 8.dp).height(40.dp), enabled = !busy) { Text(button) }
        }
        extra()
    }
}

@Composable
private fun Action(icon: ImageVector, title: String, sub: String, click: () -> Unit) {
    Box(Modifier.fillMaxWidth().clickable(onClick = click).padding(14.dp)) { Heading(icon, title, sub) }
}

@Composable
private fun About(visit: (String) -> Unit) {
    val repo = "https://github.com/BlazeFTL/Media-Grabber"
    Column(Modifier.padding(14.dp), Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))) {
                Image(painterResource(R.drawable.icon_bg), null, Modifier.fillMaxSize())
                Image(painterResource(R.drawable.icon_fg), null, Modifier.fillMaxSize().scale(1.3f))
            }
            Column(Modifier.padding(start = 14.dp)) {
                Text("Media Grabber", style = MaterialTheme.typography.titleMedium)
                Text("Version ${Updater.current}", style = MaterialTheme.typography.bodySmall)
            }
        }
        Text("An Android browser with built-in ad blocking and a fast video downloader.")
        listOf("Finds MP4, WEBM and HLS streams and subtitles", "Multi-connection downloads with pause and resume",
            "uBlock Origin and popup blocker built in", "GeckoView browser with tabs, history and bookmarks"
        ).forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        Text("Built with GeckoView, uBlock Origin, youtubedl-android, yt-dlp, NewPipeExtractor, Media3 and Jetpack Compose.",
            style = MaterialTheme.typography.bodySmall)
        Text("Download only content you have the right to save.", style = MaterialTheme.typography.bodySmall)
    }
    HorizontalDivider()
    Action(Icons.Rounded.Code, "Source code", "github.com/BlazeFTL/Media-Grabber") { visit(repo) }
    HorizontalDivider()
    Action(Icons.Rounded.NewReleases, "Releases", "Download APKs") { visit("$repo/releases/latest") }
}
