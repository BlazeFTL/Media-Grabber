package com.blaze.grab

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.yausername.youtubedl_android.YoutubeDL
import org.mozilla.geckoview.GeckoView
import kotlin.concurrent.thread

private val Light = lightColorScheme(
    primary = Color(0xFF006C5B), primaryContainer = Color(0xFF9CF2DB), onPrimaryContainer = Color(0xFF00201A),
    secondaryContainer = Color(0xFFCDE8DF), background = Color(0xFFF7FBF8), surface = Color(0xFFF7FBF8),
    surfaceContainer = Color(0xFFEBF1EE), surfaceContainerHighest = Color(0xFFE0E7E3))

class MainActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Engine.start(this)
        if (Engine.tabs.isEmpty()) { Engine.newTab(); intent?.dataString?.let { Engine.load(it) } }
        thread { runCatching { Ytdl.init(applicationContext); YoutubeDL.getInstance().updateYoutubeDL(applicationContext) } }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 0)
        setContent { MaterialTheme(colorScheme = Light) { Browser() } }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { Engine.newTab(); Engine.load(it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Browser() {
    val tab = Engine.current ?: return
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var sheet by remember { mutableStateOf("") }
    var text by remember(tab, tab.url) { mutableStateOf(tab.url) }
    val found = Engine.media.filter { it.page == tab.url }

    LaunchedEffect(tab.url, found.isNotEmpty()) {
        if (found.isNotEmpty()) runCatching { Ytdl.qualities(context, tab.url, tab.url) }
    }
    BackHandler(tab.url.isNotEmpty() || Engine.tabs.size > 1) {
        when {
            Engine.fullscreen -> tab.session.exitFullScreen()
            tab.back -> tab.session.goBack()
            tab.url.isNotEmpty() -> tab.session.loadUri("about:blank")
            else -> Engine.close(tab)
        }
    }

    Scaffold(
        topBar = {
            if (!Engine.fullscreen) Column(Modifier.background(MaterialTheme.colorScheme.surface).statusBarsPadding()) {
                TextField(
                    value = text, onValueChange = { text = it }, singleLine = true, shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    placeholder = { Text("Search or enter address") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = { IconButton({ tab.session.reload() }) { Icon(Icons.Rounded.Refresh, "Reload") } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { focus.clearFocus(); Engine.load(text) }),
                    colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                if (tab.progress < 100) LinearProgressIndicator(progress = { tab.progress / 100f }, modifier = Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            if (!Engine.fullscreen) BottomAppBar(
                actions = {
                    IconButton({ tab.session.goBack() }, enabled = tab.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    IconButton({ tab.session.goForward() }, enabled = tab.forward) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Forward") }
                    IconButton({ tab.session.loadUri("about:blank") }) { Icon(Icons.Rounded.Home, "Home") }
                    TextButton({ sheet = "tabs" }) { Text("Tabs ${Engine.tabs.size}") }
                },
                floatingActionButton = {
                    if (tab.url.isNotEmpty()) ExtendedFloatingActionButton({ sheet = "download" }) {
                        Text(if (found.isEmpty()) "Download" else "Download (${found.size})")
                    }
                })
        }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (tab.url.isEmpty()) Home() else AndroidView(
                factory = { GeckoView(it) }, modifier = Modifier.fillMaxSize(),
                update = { if (it.session !== tab.session) { it.releaseSession(); it.setSession(tab.session) } },
                onRelease = { it.releaseSession() })
        }
    }

    if (sheet == "download") ModalBottomSheet({ sheet = "" }) {
        val page = remember { tab.url }
        var source by remember { mutableStateOf(page) }
        var list by remember { mutableStateOf<List<Quality>?>(null) }
        var error by remember { mutableStateOf("") }
        LaunchedEffect(source) {
            list = null; error = ""
            runCatching { Ytdl.qualities(context, source, page) }
                .recoverCatching { e -> Ytdl.qualities(context, found.firstOrNull()?.url ?: throw e, page) }
                .onSuccess { list = it }
                .onFailure { error = it.message?.takeLast(200) ?: "No video found" }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text("Choose quality", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
            if (error.isNotEmpty()) Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            else if (list == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            list?.forEach { q ->
                ListItem(
                    headlineContent = { Text(q.label) },
                    trailingContent = { Text(if (q.bytes > 0) "≈ " + Formatter.formatShortFileSize(context, q.bytes) else "Size unknown") },
                    modifier = Modifier.clickable {
                        context.startForegroundService(Intent(context, DownloadService::class.java)
                            .putExtra("url", q.source).putExtra("format", q.format).putExtra("referer", page))
                        sheet = ""
                    })
            }
            found.forEach { m ->
                ListItem(
                    headlineContent = { Text("Detected stream " + if (m.size > 0) Formatter.formatShortFileSize(context, m.size) else "") },
                    supportingContent = { Text(m.url, maxLines = 2) },
                    modifier = Modifier.clickable { source = m.url })
            }
        }
    }

    if (sheet == "tabs") ModalBottomSheet({ sheet = "" }) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Engine.tabs.toList().forEach { t ->
                ListItem(
                    headlineContent = { Text(t.title, maxLines = 1) },
                    supportingContent = { Text(t.url.ifEmpty { "Home" }, maxLines = 1) },
                    trailingContent = { IconButton({ Engine.close(t) }) { Icon(Icons.Rounded.Close, "Close tab") } },
                    modifier = Modifier.clickable { Engine.select(t); sheet = "" })
            }
            FilledTonalButton({ Engine.newTab(); sheet = "" }, Modifier.fillMaxWidth().padding(16.dp)) { Text("New tab") }
        }
    }

    Engine.popup?.let { p ->
        AlertDialog(
            onDismissRequest = { p.done(false) },
            title = { Text("Popup blocked") },
            text = { Column {
                Text(p.url, maxLines = 6)
                TextButton({ Engine.mute() }) { Text("Block all from this site") }
            } },
            confirmButton = { Button({ p.done(true) }) { Text("Allow") } },
            dismissButton = { OutlinedButton({ p.done(false) }) { Text("Block") } })
    }
}

@Composable
fun Home() {
    val sites = listOf("YouTube" to "m.youtube.com", "Facebook" to "m.facebook.com", "Instagram" to "instagram.com",
        "Vimeo" to "vimeo.com", "Dailymotion" to "dailymotion.com", "X" to "x.com")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(12.dp)) {
        Text("Grab", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.primary)
        Text("Open a video page, then tap Download.")
        sites.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (name, url) ->
                    FilledTonalButton({ Engine.load(url) }, Modifier.weight(1f).height(64.dp), shape = MaterialTheme.shapes.large) { Text(name) }
                }
            }
        }
    }
}
