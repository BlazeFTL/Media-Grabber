package com.blazeftl.grabber

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.view.WindowInsetsController
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.Job
import kotlin.concurrent.thread
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.delay
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.unit.DpOffset
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.mozilla.geckoview.GeckoView

class MainActivity : ComponentActivity() {
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { Transfer.picked(this, it.data) }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askFiles() }

    private fun askFiles() {
        if (Environment.isExternalStorageManager()) return
        runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        }.onFailure { runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Transfer.app = applicationContext
        Transfer.launch = { picker.launch(it) }
        Engine.start(this)
        Config.load(this)
        Downloads.load(this)
        Updater.start(this)
        NewPipeCheck.start(this)
        val link = if (state == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) intent.dataString else null
        if (Engine.tabs.isEmpty()) Engine.restore(state == null, link)
        else if (link != null) Engine.open(link)
        else if (state == null && intent.action == Intent.ACTION_MAIN) Engine.resume()
        if (state == null) {
            if (Build.VERSION.SDK_INT >= 33) notifications.launch("android.permission.POST_NOTIFICATIONS") else askFiles()
        }
        setContent { MaterialTheme(colorScheme = Themes.scheme()) { key(Engine.opened) { Browser() } } }
    }
    override fun onPause() {
        super.onPause()
        Engine.save()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { Engine.open(it) }
    }
}

@Composable
private fun Mini(icon: ImageVector, label: String, click: () -> Unit) {
    Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = click), Alignment.Center) {
        Icon(icon, label, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun address(url: String) = url.removePrefix("https://").removePrefix("www.")

private fun shield(t: Tab) = if (t.secure) Icons.Outlined.Shield else Icons.Outlined.GppMaybe

@Composable
private fun TabCount() {
    Surface(shape = RoundedCornerShape(6.dp), color = Color.Transparent,
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.onSurfaceVariant)) {
        Text("${Engine.tabs.size}", Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun PeekBar(t: Tab) {
    val http = t.url.startsWith("http")
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 4.dp, vertical = 6.dp),
        Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
        Surface(Modifier.weight(1f).height(44.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
            Row(Modifier.padding(start = if (http) 4.dp else 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (http) Mini(shield(t), "Site info") {}
                Text(if (t.url.isEmpty()) "Search or enter address" else address(t.url), Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                    color = if (t.url.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                if (t.url.isNotEmpty()) Mini(Icons.Rounded.Refresh, "Reload") {}
            }
        }
        UboButton(t)
        BadgeButton("", {}) { Icon(Icons.Rounded.Add, null) }
        BadgeButton("", {}) { TabCount() }
        BadgeButton("", {}) { Icon(Icons.Rounded.MoreVert, null) }
    }
}

@Composable
private fun Peek(t: Tab) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        val shot = t.shot
        if (t.url.isEmpty()) Home()
        else if (shot != null) Image(shot.asImageBitmap(), null, Modifier.fillMaxSize(),
            alignment = Alignment.TopCenter, contentScale = ContentScale.FillWidth)
        else Column(Modifier.align(Alignment.Center).padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            SiteIcon(t.url, 64.dp)
            Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Browser() {
    val tab = Engine.current ?: return
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var sheet by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf(TextFieldValue()) }
    var view by remember { mutableStateOf<GeckoView?>(null) }
    var shift by remember(tab, tab.url, tab.loads) { mutableStateOf(Offset.Zero) }
    val screen = LocalConfiguration.current
    val found = Detector.videos.filter { Detector.same(it.page, tab.url) }.map { Detector.paired(it) }
        .distinctBy { if (it.seconds > 0) listOf(it.height, it.res, it.seconds, it.bytes) else it.url }
        .sortedWith(compareByDescending<Video> { it.height }.thenByDescending { it.bytes })
    fun end(value: String) = TextFieldValue(value, TextRange(value.length))
    fun home() { Engine.home(tab) }
    fun snap() {
        val v = view ?: return
        val t = Engine.current ?: return
        if (t.url.isEmpty() || v.session !== t.session) return
        runCatching {
            v.capturePixels().accept({ b ->
                if (b != null && b.width > 0) thread {
                    val w = minOf(720, b.width)
                    t.shot = Bitmap.createScaledBitmap(b, w, (w * b.height / b.width).coerceAtLeast(1), true)
                        .copy(Bitmap.Config.RGB_565, false)
                }
            }, {})
        }
    }

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val slide = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(0) }
    var side by remember { mutableIntStateOf(1) }
    var peer by remember { mutableStateOf<Tab?>(null) }
    var cover by remember { mutableStateOf<Tab?>(null) }
    var pending by remember { mutableStateOf<Tab?>(null) }
    var settle by remember { mutableStateOf<Job?>(null) }
    var dragging by remember { mutableStateOf(false) }
    val gap = with(density) { 20.dp.roundToPx() }
    fun neighbor(x: Float): Tab? {
        val list = Engine.tabs.filter { !it.hidden }
        val i = list.indexOf(Engine.current)
        return if (i < 0 || x == 0f) null else list.getOrNull(if (x < 0) i + 1 else i - 1)
    }
    fun commit() {
        val next = pending ?: return
        pending = null
        peer = null
        cover = next
        Engine.select(next)
    }
    fun moved() = IntOffset(slide.value.roundToInt(), 0)
    fun beside() = IntOffset(slide.value.roundToInt() + side * (width + gap), 0)
    val swipe = if (editing) Modifier else Modifier.horizontalSwipe(
        { x ->
            if (!dragging) {
                dragging = true
                settle?.cancel()
                val interrupted = pending != null
                commit()
                cover = null
                if (!interrupted) snap()
            }
            val next = neighbor(x)
            peer = next
            if (x != 0f) side = if (x < 0) 1 else -1
            scope.launch { slide.snapTo(if (next != null) x else x / 5) }
        },
        { x, speed ->
            dragging = false
            val far = with(density) { abs(x) > 64.dp.toPx() || (abs(speed) > 500.dp.toPx() && speed * x > 0) }
            val next = neighbor(x).takeIf { far }
            pending = next
            settle = scope.launch {
                slide.animateTo(if (next != null) -side * (width + gap).toFloat() else 0f,
                    tween(if (next != null) 200 else 160, easing = LinearOutSlowInEasing))
                if (next == null) peer = null else {
                    commit()
                    slide.snapTo(0f)
                    delay(250)
                    cover = null
                }
            }
        })

    LaunchedEffect(Engine.fullscreen, Engine.portrait) {
        val activity = context as? Activity ?: return@LaunchedEffect
        activity.requestedOrientation = when {
            !Engine.fullscreen -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            Engine.portrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        activity.window.insetsController?.let {
            val bars = android.view.WindowInsets.Type.systemBars()
            if (Engine.fullscreen) {
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                it.hide(bars)
            } else it.show(bars)
        }
    }

    LaunchedEffect(tab, tab.progress == 100) { if (tab.progress == 100) { delay(700); snap() } }
    LaunchedEffect(tab) { focus.clearFocus() }
    LaunchedEffect(editing) { if (editing) { delay(80); field = end(tab.url) } }

    BackHandler(tab.url.isNotEmpty() || Engine.tabs.size > 1) {
        when {
            Engine.fullscreen -> tab.session.exitFullScreen()
            tab.back -> tab.session.goBack()
            tab.url.isNotEmpty() -> home()
            else -> Engine.close(tab)
        }
    }
    BackHandler(editing) { focus.clearFocus() }

    Scaffold(
        topBar = {
            if (!Engine.fullscreen) Column(swipe.onSizeChanged { width = it.width }.background(MaterialTheme.colorScheme.surface)
                .statusBarsPadding().background(if (peer != null) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surface)) {
                val running = Downloads.jobs.count { it.running }
                Box(Modifier.clipToBounds()) {
                Column(Modifier.offset { moved() }.background(MaterialTheme.colorScheme.surface)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
                    Surface(Modifier.weight(1f).height(44.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                        BasicTextField(
                            value = if (editing) field else TextFieldValue(address(tab.url)),
                            onValueChange = { if (editing) field = it }, singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { val input = field.text; focus.clearFocus(); Engine.load(input) }),
                            modifier = Modifier.fillMaxSize().onFocusChanged {
                                if (it.isFocused && !editing) field = end(tab.url)
                                editing = it.isFocused
                            },
                            decorationBox = { input ->
                                val http = tab.url.startsWith("http")
                                Row(Modifier.padding(start = if (editing || http) 4.dp else 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (editing) {
                                        SearchPicker()
                                        Spacer(Modifier.width(8.dp))
                                    } else if (http) Mini(shield(tab), "Site info") { focus.clearFocus(); sheet = "site" }
                                    Box(Modifier.weight(1f)) {
                                        if (if (editing) field.text.isEmpty() else tab.url.isEmpty()) Text("Search or enter address",
                                            maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        input()
                                    }
                                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                                    if (editing) {
                                        Mini(Icons.Rounded.ContentCopy, "Copy") {
                                            clipboard.setPrimaryClip(ClipData.newPlainText("URL", field.text))
                                        }
                                        Mini(Icons.Rounded.ContentPaste, "Paste") {
                                            clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let {
                                                field = TextFieldValue(it, TextRange(it.length))
                                            }
                                        }
                                        Mini(Icons.Rounded.Close, "Clear") { field = TextFieldValue() }
                                    } else if (tab.url.isNotEmpty()) {
                                        if (tab.progress < 100) Mini(Icons.Rounded.Close, "Stop") { tab.session.stop() }
                                        else Mini(Icons.Rounded.Refresh, "Reload") { tab.session.reload() }
                                    }
                                }
                            })
                    }
                    if (!editing) {
                        UboButton(tab)
                        BadgeButton("", { snap(); Engine.newTab() }) { Icon(Icons.Rounded.Add, "New tab") }
                        BadgeButton("", { snap(); sheet = "tabs" }) { TabCount() }
                        Box {
                            BadgeButton(if (running > 0) "$running" else "", { menu = true }) { Icon(Icons.Rounded.MoreVert, "Menu") }
                            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                            FloatingMenu(menu, { menu = false }, Modifier.width(240.dp),
                                DpOffset((-4).dp, maxOf(48.dp, top + 6.dp) - (top + 48.dp))) {
                                Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val cell = Modifier.weight(1f)
                                    IconButton({ menu = false; tab.session.goBack() }, cell, tab.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                                    IconButton({ menu = false; tab.session.goForward() }, cell, tab.forward) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Forward") }
                                    IconButton({ menu = false; tab.session.reload() }, cell) { Icon(Icons.Rounded.Refresh, "Reload") }
                                    IconButton({ menu = false; home() }, cell) { Icon(Icons.Outlined.Home, "Home") }
                                }
                                HorizontalDivider()
                                MenuItem(Icons.Rounded.Add, "New tab") { menu = false; snap(); Engine.newTab() }
                                MenuItem(Icons.Outlined.Schedule, "History") { menu = false; sheet = "history" }
                                MenuItem(Icons.Outlined.Bookmarks, "Bookmarks") { menu = false; sheet = "bookmarks" }
                                MenuItem(Icons.Outlined.FileDownload, "Downloads", running) { menu = false; sheet = "downloads" }
                                HorizontalDivider()
                                val marked = Store.bookmarks.has(tab.url)
                                MenuItem(if (marked) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                                    if (marked) "Remove bookmark" else "Bookmark page", enabled = tab.url.startsWith("http")) {
                                    menu = false
                                    if (marked) Store.bookmarks.remove(tab.url) else Store.bookmarks.add(tab.url, tab.title)
                                }
                                MenuItem(Icons.Outlined.Laptop, "Desktop site", state = if (tab.desktop) "On" else "Off") {
                                    menu = false; Engine.desktop(tab, !tab.desktop)
                                }
                                MenuItem(Icons.Outlined.OndemandVideo, "Detect media", state = if (Engine.detecting) "On" else "Off") {
                                    menu = false; Engine.detect(!Engine.detecting)
                                }
                                HorizontalDivider()
                                if (Config["popups"] == 1) MenuItem(Icons.Outlined.Block, "Popup rules") { menu = false; sheet = "rules" }
                                MenuItem(Icons.Outlined.Settings, "Settings") { menu = false; sheet = "settings" }
                            }
                        }
                    }
                }
                if (tab.progress < 100) LinearProgressIndicator(progress = { tab.progress / 100f }, modifier = Modifier.fillMaxWidth())
                }
                peer?.let { Box(Modifier.offset { beside() }) { PeekBar(it) } }
                }
            }
        },
        floatingActionButton = {
            if (!Engine.fullscreen && !editing && Engine.detecting && tab.url.startsWith("http") &&
                (found.isNotEmpty() || YtDlp.supports(tab.url)))
                BadgedBox(modifier = Modifier.offset { IntOffset(shift.x.roundToInt(), shift.y.roundToInt()) }
                    .pointerInput(tab, tab.url, tab.loads) {
                        detectDragGestures { change, amount ->
                            change.consume()
                            val edge = 8.dp.toPx()
                            shift = Offset((shift.x + amount.x).coerceIn(-(screen.screenWidthDp - 88).dp.toPx(), edge),
                                (shift.y + amount.y).coerceIn(-(screen.screenHeightDp - 180).dp.toPx(), edge))
                        }
                    }, badge = { if (found.isNotEmpty()) Badge { Text("${found.size}") } }) {
                    FloatingActionButton({ sheet = "download" }, Modifier.shadow(6.dp, RoundedCornerShape(16.dp)).background(Themes.brush()),
                        shape = RoundedCornerShape(16.dp), containerColor = Color.Transparent, contentColor = Color.White,
                        elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp)) {
                        Icon(Icons.Rounded.Download, "Download")
                    }
                }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.fillMaxSize().clipToBounds()
                .background(if (peer != null) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent)) {
                Box(Modifier.offset { moved() }.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    if (tab.url.isEmpty()) Home() else AndroidView(
                        factory = { c -> GeckoView(c).also { view = it } }, modifier = Modifier.fillMaxSize(),
                        update = { if (it.session !== tab.session) { it.releaseSession(); it.setSession(tab.session) } },
                        onRelease = { it.releaseSession(); view = null })
                    if (cover === tab) Peek(tab)
                }
                peer?.let { Box(Modifier.offset { beside() }.fillMaxSize()) { Peek(it) } }
            }
            if (editing) {
                val query = field.text.trim()
                val list = Store.history.items.filter {
                    query.isEmpty() || query == tab.url || it.url.contains(query, true) || it.title.contains(query, true)
                }.take(100)
                Surface(Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.imePadding(), contentPadding = PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (list.isEmpty()) item { Text("No history", Modifier.padding(8.dp)) }
                        items(list, key = { it.url }) { s ->
                            SiteRow(s, { focus.clearFocus(); Engine.load(s.url) }) { Store.history.remove(s.url) }
                        }
                    }
                }
            }
        }
    }

    if (sheet == "download") DownloadSheet(tab.title, tab.url, found, Detector.subs.filter { Detector.same(it.page, tab.url) }, { sheet = "" }) {
        sheet = ""
        Toast.makeText(context, "Download added", Toast.LENGTH_SHORT).show()
    }
    when (sheet) {
        "tabs" -> TabsPage { sheet = "" }
        "history" -> SitesPage("History", Store.history, { Engine.clearHistory() }) { sheet = "" }
        "bookmarks" -> SitesPage("Bookmarks", Store.bookmarks, null) { sheet = "" }
        "downloads" -> DownloadsPage({ sheet = "settings" }) { sheet = "" }
        "rules" -> RulesPage { sheet = "" }
        "settings" -> SettingsPage { sheet = "" }
        "site" -> SiteSheet(tab) { sheet = "" }
    }
    if (!Store.uboAsked && Engine.uboUrl != null) AlertDialog(
        onDismissRequest = { Store.uboAsked = true },
        icon = { Icon(Icons.Rounded.Shield, null) },
        title = { Text("Configure ad filters") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text("Set up uBlock Origin once. Keep it light: extra filter lists can break sites or trigger anti-adblock warnings.")
                listOf(
                    "No external blocking" to "Turn off DNS-level blocking (NextDNS, Pi-hole, AdGuard DNS) and blocking apps (AdGuard app).",
                    "Safe filters to add" to "Keep the default lists. Add only the EasyList and AdGuard lists for Cookie notices, Social widgets and Annoyances, then tap “Apply changes”."
                ).forEach { (title, body) ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Text(body)
                    }
                }
            }
        },
        confirmButton = { Button({ Store.uboAsked = true; Engine.openUbo(context, "#3p-filters.html") }) { Text("Configure filters") } },
        dismissButton = { TextButton({ Store.uboAsked = true }) { Text("Later") } })
    if (Store.uboAsked || Engine.uboUrl == null) UpdateDialog()
    PagePrompt()
    PopupDialog()
    AppLinkDialog()
    LinkDialog()
    FileDialog()
    UboPanel()
}
