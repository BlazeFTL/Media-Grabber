package com.blaze.grab

import android.content.Intent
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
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

private val Light = lightColorScheme(
    primary = Color(0xFF5E35B1), primaryContainer = Color(0xFFEDE7FB), onPrimaryContainer = Color(0xFF22005D),
    secondaryContainer = Color(0xFFEDE7FB), background = Color(0xFFF6F5FA), surface = Color(0xFFF6F5FA),
    surfaceContainerLow = Color(0xFFF6F5FA), surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE9E7F0))

class MainActivity : ComponentActivity() {
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askFiles() }

    private fun askFiles() {
        if (Environment.isExternalStorageManager()) return
        runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        }.onFailure { runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Engine.start(this)
        Config.load(this)
        Downloads.load(this)
        if (Engine.tabs.isEmpty()) { Engine.newTab(); intent?.dataString?.let { Engine.load(it) } }
        if (state == null) {
            if (Build.VERSION.SDK_INT >= 33) notifications.launch("android.permission.POST_NOTIFICATIONS") else askFiles()
        }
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
    var menu by remember { mutableStateOf(false) }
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
                val running = Downloads.jobs.count { it.running }
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    IconButton({ tab.session.loadUri("about:blank") }) { Icon(Icons.Rounded.Home, "Home") }
                    Surface(Modifier.weight(1f).height(44.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                        BasicTextField(
                            value = text, onValueChange = { text = it }, singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { focus.clearFocus(); Engine.load(text) }),
                            modifier = Modifier.fillMaxSize(),
                            decorationBox = { field ->
                                Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                                    if (text.isEmpty()) Text("Search or enter address", maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    field()
                                }
                            })
                    }
                    if (found.isNotEmpty()) BadgeButton("${found.size}", { sheet = "download" }) {
                        Icon(Icons.Rounded.Download, "Download", tint = MaterialTheme.colorScheme.primary)
                    }
                    IconButton({ sheet = "tabs" }) {
                        Surface(shape = RoundedCornerShape(6.dp), color = Color.Transparent,
                            border = BorderStroke(2.dp, MaterialTheme.colorScheme.onSurfaceVariant)) {
                            Text("${Engine.tabs.size}", Modifier.padding(horizontal = 7.dp), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    UboButton(tab)
                    Box {
                        BadgeButton(if (running > 0) "$running" else "", { menu = true }) { Icon(Icons.Rounded.MoreVert, "Menu") }
                        DropdownMenu(menu, { menu = false }, Modifier.width(264.dp), shape = RoundedCornerShape(24.dp)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), Arrangement.SpaceBetween) {
                                FilledTonalIconButton({ menu = false; tab.session.goBack() }, enabled = tab.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                                FilledTonalIconButton({ menu = false; tab.session.goForward() }, enabled = tab.forward) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Forward") }
                                FilledTonalIconButton({ menu = false; tab.session.reload() }) { Icon(Icons.Rounded.Refresh, "Reload") }
                                FilledTonalIconButton({ menu = false; tab.session.loadUri("about:blank") }) { Icon(Icons.Rounded.Home, "Home") }
                            }
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                            MenuItem(Icons.Rounded.Add, "New tab") { menu = false; Engine.newTab() }
                            MenuItem(Icons.Rounded.Download, "Downloads", running) { menu = false; sheet = "downloads" }
                            MenuItem(Icons.Rounded.Block, "Popup rules") { menu = false; sheet = "rules" }
                            MenuItem(Icons.Rounded.Settings, "Settings") { menu = false; sheet = "settings" }
                        }
                    }
                }
                if (tab.progress < 100) LinearProgressIndicator(progress = { tab.progress / 100f }, modifier = Modifier.fillMaxWidth())
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (tab.url.isEmpty()) Home { sheet = it } else AndroidView(
                factory = { GeckoView(it) }, modifier = Modifier.fillMaxSize(),
                update = { if (it.session !== tab.session) { it.releaseSession(); it.setSession(tab.session) } },
                onRelease = { it.releaseSession() })
        }
    }

    if (sheet == "download") DownloadSheet(tab.title, found, Detector.subs.filter { it.page == tab.url },
        { sheet = "" }) { sheet = "downloads" }
    when (sheet) {
        "tabs" -> TabsPage { sheet = "" }
        "downloads" -> DownloadsPage({ sheet = "settings" }) { sheet = "" }
        "rules" -> RulesPage { sheet = "" }
        "settings" -> SettingsPage { sheet = "" }
    }
    PagePrompt()
    PopupDialog()
    UboPanel()
}

