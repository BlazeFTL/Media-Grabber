package com.blaze.grab

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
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
import org.mozilla.geckoview.GeckoView

private val Light = lightColorScheme(
    primary = Color(0xFF006C5B), primaryContainer = Color(0xFF9CF2DB), onPrimaryContainer = Color(0xFF00201A),
    secondaryContainer = Color(0xFFCDE8DF), background = Color(0xFFF7FBF8), surface = Color(0xFFF7FBF8),
    surfaceContainer = Color(0xFFEBF1EE), surfaceContainerHighest = Color(0xFFE0E7E3))

class MainActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Engine.start(this)
        if (Engine.tabs.isEmpty()) { Engine.newTab(); intent?.dataString?.let { Engine.load(it) } }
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
    val found = Detector.videos.filter { it.page == tab.url }.sortedByDescending { it.height }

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
                    trailingIcon = { Row {
                        IconButton({ tab.session.reload() }) { Icon(Icons.Rounded.Refresh, "Reload") }
                        UboButton(tab)
                    } },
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
                    IconButton({ sheet = "downloads" }) {
                        val n = Downloads.jobs.count { it.running }
                        BadgedBox(badge = { if (n > 0) Badge { Text("$n") } }) { Icon(Icons.AutoMirrored.Rounded.List, "Downloads") }
                    }
                    IconButton({ sheet = "tabs" }) {
                        Surface(shape = RoundedCornerShape(6.dp), color = Color.Transparent,
                            border = BorderStroke(2.dp, MaterialTheme.colorScheme.onSurfaceVariant)) {
                            Text("${Engine.tabs.size}", Modifier.padding(horizontal = 7.dp), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                },
                floatingActionButton = {
                    if (found.isNotEmpty()) FloatingActionButton({ sheet = "download" }) {
                        BadgedBox(badge = { Badge { Text("${found.size}") } }) {
                            Icon(painterResource(R.drawable.ic_download), "Download video")
                        }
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
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text("Choose quality", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
            found.forEach { v ->
                val label = if (v.height > 0) "${v.height}p" else "Video"
                ListItem(
                    headlineContent = { Text(label) },
                    supportingContent = { Text((if (v.hls) "HLS, " else "File, ") + android.net.Uri.parse(v.url).host, maxLines = 1) },
                    trailingContent = { Text(if (v.bytes > 0) "≈ " + Formatter.formatShortFileSize(context, v.bytes) else "Size unknown") },
                    modifier = Modifier.clickable {
                        context.startForegroundService(Intent(context, DownloadService::class.java)
                            .putExtra("url", v.url).putExtra("audio", v.audio).putExtra("headers", v.headers)
                            .putExtra("hls", v.hls).putExtra("name", "${tab.title} $label"))
                        sheet = "downloads"
                    })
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

    if (sheet == "downloads") DownloadsSheet { sheet = "" }
    PagePrompt()
    UboPanel()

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
    val context = LocalContext.current
    val sites = listOf("YouTube" to "m.youtube.com", "Facebook" to "m.facebook.com", "Instagram" to "instagram.com",
        "Vimeo" to "vimeo.com", "Dailymotion" to "dailymotion.com", "X" to "x.com")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(12.dp)) {
        Text("Grab", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.primary)
        Text("Open a video page, then tap Download.")
        OutlinedButton({ Engine.openUbo(context) }, Modifier.fillMaxWidth()) { Text("uBlock Origin filter lists") }
        sites.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (name, url) ->
                    FilledTonalButton({ Engine.load(url) }, Modifier.weight(1f).height(64.dp), shape = MaterialTheme.shapes.large) { Text(name) }
                }
            }
        }
    }
}
