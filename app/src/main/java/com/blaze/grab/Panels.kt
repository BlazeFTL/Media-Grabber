package com.blazeftl.grabber

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import android.net.Uri
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import org.mozilla.geckoview.GeckoSession.PromptDelegate.*
import org.mozilla.geckoview.GeckoView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UboButton(tab: Tab) {
    val context = LocalContext.current
    val bundled = remember { runCatching { BitmapFactory.decodeStream(context.assets.open("ubo/img/icon_64.png")) }.getOrNull() }
    val icon = tab.icon ?: Engine.uboIcon ?: bundled
    BadgeButton(tab.badge, { Engine.tapShield(context) }) {
        if (icon != null) Image(icon.asImageBitmap(), "uBlock Origin", Modifier.size(26.dp)) else Text("uBO")
    }
}

@Composable
fun UboPanel() {
    val session = Engine.uboPopup ?: return
    BackHandler { Engine.closePanel() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ Engine.closePanel() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text("uBlock Origin", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleLarge)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                key(session) {
                    AndroidView({ GeckoView(it).apply { setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW); setSession(session) } },
                        Modifier.fillMaxSize(), onRelease = { it.releaseSession() })
                }
                if (!Engine.uboReady) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteSheet(tab: Tab, close: () -> Unit) {
    val context = LocalContext.current
    var cache by remember { mutableStateOf<Boolean?>(null) }
    val url = remember { tab.url }
    val host = Uri.parse(url).host ?: url
    ModalBottomSheet(close) {
        Column(Modifier.padding(16.dp, 0.dp, 16.dp, 24.dp), Arrangement.spacedBy(8.dp)) {
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                SiteIcon(url, 44.dp)
                Column(Modifier.padding(start = 14.dp)) {
                    Text(tab.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    Text(host, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Item(if (tab.secure) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                if (tab.secure) "Secure connection" else "Connection not secure",
                if (tab.secure && tab.issuer.isNotEmpty()) "Verified by ${tab.issuer}" else "")
            Item(Icons.Rounded.Delete, "Clear cookies and site data", "Signs you out of this site", onClick = { cache = false })
            Item(Icons.Rounded.Cached, "Clear cache", "Cached pages and images of this site", onClick = { cache = true })
        }
    }
    cache?.let { files ->
        Confirm(if (files) "Clear cache?" else "Clear cookies and site data?", "This cannot be undone. Site: $host", { cache = null }) {
            Engine.clearSite(url, files) {
                Toast.makeText(context, "Cleared", Toast.LENGTH_SHORT).show()
                tab.session.reload()
            }
            close()
        }
    }
}

private fun flatten(choices: Array<ChoicePrompt.Choice>?): List<ChoicePrompt.Choice> =
    choices?.flatMap { listOf(it) + flatten(it.items) } ?: emptyList()

@Composable
fun PagePrompt() {
    val ask = Engine.asking ?: return
    val p = ask.prompt
    var input by remember(p) { mutableStateOf((p as? TextPrompt)?.defaultValue ?: "") }
    val items = remember(p) { flatten((p as? ChoicePrompt)?.choices) }
    val picked = remember(p) { mutableStateListOf<String>().apply { addAll(items.filter { it.selected }.map { it.id }) } }
    val multiple = (p as? ChoicePrompt)?.type == ChoicePrompt.Type.MULTIPLE
    AlertDialog(
        onDismissRequest = { ask.done(p.dismiss()) },
        title = { p.title?.takeIf { it.isNotEmpty() }?.let { Text(it) } },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                when (p) {
                    is AlertPrompt -> Text(p.message ?: "")
                    is ButtonPrompt -> Text(p.message ?: "")
                    is TextPrompt -> { Text(p.message ?: ""); OutlinedTextField(input, { input = it }) }
                    is ChoicePrompt -> items.forEach { c ->
                        if (c.separator) HorizontalDivider()
                        else Row(Modifier.fillMaxWidth().clickable(enabled = !c.disabled && c.items == null) {
                            if (!multiple) ask.done(p.confirm(c.id)) else if (!picked.remove(c.id)) picked.add(c.id)
                        }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (c.items == null) {
                                if (multiple) Checkbox(c.id in picked, null) else RadioButton(c.id in picked, null)
                                Spacer(Modifier.width(12.dp))
                            }
                            Text(c.label)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (p !is ChoicePrompt || multiple) TextButton({
                ask.done(when (p) {
                    is ButtonPrompt -> p.confirm(ButtonPrompt.Type.POSITIVE)
                    is TextPrompt -> p.confirm(input)
                    is ChoicePrompt -> p.confirm(picked.toTypedArray())
                    else -> p.dismiss()
                })
            }) { Text("OK") }
        },
        dismissButton = {
            if (p !is AlertPrompt) TextButton({
                ask.done(if (p is ButtonPrompt) p.confirm(ButtonPrompt.Type.NEGATIVE) else p.dismiss())
            }) { Text("Cancel") }
        })
}

@Composable
fun LinkDialog() {
    val link = Engine.link ?: return
    val context = LocalContext.current
    fun copy(value: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Link", value))
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }
    @Composable
    fun Entry(label: String, click: () -> Unit) {
        Text(label, Modifier.fillMaxWidth().clickable { Engine.link = null; click() }.padding(horizontal = 24.dp, vertical = 16.dp),
            style = MaterialTheme.typography.bodyLarge)
    }
    Dialog({ Engine.link = null }) {
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                Text(link.url, Modifier.padding(horizontal = 24.dp, vertical = 16.dp), maxLines = 4,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                if (link.url.startsWith("http")) Entry("Open link in new tab") {
                    Engine.openInNewTab(link.url)
                    Toast.makeText(context, "Opened in new tab", Toast.LENGTH_SHORT).show()
                }
                Entry("Copy link") { copy(link.url) }
                if (link.text.isNotEmpty()) Entry("Copy link text") { copy(link.text) }
                Entry("Share link") {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link.url)
                    runCatching { context.startActivity(Intent.createChooser(send, null)) }
                }
            }
        }
    }
}
