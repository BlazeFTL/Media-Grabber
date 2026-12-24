package com.blaze.grab

import android.content.Intent
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.mozilla.geckoview.GeckoSession.PromptDelegate.*
import org.mozilla.geckoview.GeckoView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UboButton(tab: Tab, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bundled = remember { runCatching { BitmapFactory.decodeStream(context.assets.open("ubo/img/icon_64.png")) }.getOrNull() }
    val icon = tab.icon ?: Engine.uboIcon ?: bundled
    IconButton({ Engine.tapShield(context) }, modifier) {
        BadgedBox(badge = { if (tab.badge.isNotEmpty()) Badge { Text(tab.badge) } }) {
            if (icon != null) Image(icon.asImageBitmap(), "uBlock Origin", Modifier.size(26.dp)) else Text("uBO")
        }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsSheet(close: () -> Unit) {
    val context = LocalContext.current
    ModalBottomSheet(close) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Downloads", style = MaterialTheme.typography.titleLarge)
                TextButton({ Downloads.jobs.removeAll { !it.running } }) { Text("Clear finished") }
            }
            if (Downloads.jobs.isEmpty()) Text("No downloads yet", Modifier.padding(16.dp))
            Downloads.jobs.reversed().forEach { d ->
                ListItem(
                    headlineContent = { Text(d.name, maxLines = 2) },
                    supportingContent = {
                        Column {
                            Text(if (d.running) d.detail(context) else d.status)
                            if (d.running) {
                                if (d.percent < 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                                else LinearProgressIndicator(progress = { d.percent / 100f }, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    },
                    trailingContent = {
                        if (d.running) TextButton({ d.cancelled = true }) { Text("Cancel") }
                        else if (d.file != null) TextButton({
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(d.file, "video/*")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            }
                        }) { Text("Open") }
                        else if (d.status != "Saved") TextButton({
                            Downloads.jobs.remove(d)
                            context.startForegroundService(d.intent)
                        }) { Text("Retry") }
                    })
            }
        }
    }
}
