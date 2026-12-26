package com.blazeftl.grabber

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

object Rules {
    val map = mutableStateMapOf<String, Boolean>()
    private var prefs: SharedPreferences? = null

    fun load(c: Context) {
        val stored = c.getSharedPreferences("popup_rules", Context.MODE_PRIVATE)
        prefs = stored
        stored.all.forEach { (name, allow) -> if (allow is Boolean) map[name] = allow }
    }

    fun domain(url: String): String {
        val host = Uri.parse(url).host?.lowercase()?.removePrefix("www.") ?: return ""
        val parts = host.split('.')
        if (parts.size < 2 || parts.last().all { it.isDigit() }) return host
        var i = parts.size - 2
        if (i > 0 && parts.last().length == 2 && parts[i] in setOf("co", "com", "net", "org", "gov", "edu", "ac")) i--
        return parts.drop(i).joinToString(".")
    }

    fun get(url: String): Boolean? = map[domain(url)]

    fun set(name: String, allow: Boolean) {
        if (name.isEmpty()) return
        map[name] = allow
        prefs?.edit()?.putBoolean(name, allow)?.apply()
    }

    fun add(input: String, allow: Boolean) {
        val v = input.trim()
        set(domain(if ("://" in v) v else "http://$v"), allow)
    }

    fun remove(name: String) {
        map.remove(name)
        prefs?.edit()?.remove(name)?.apply()
    }
}

@Composable
fun AppLinkDialog() {
    val link = Engine.appLink ?: return
    val context = LocalContext.current
    val wide = Modifier.fillMaxWidth()
    AlertDialog(
        onDismissRequest = { Engine.stay() },
        icon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
        title = { Text("Open ${link.name}?") },
        text = { Text("This page wants to continue in the ${link.name} app.") },
        confirmButton = {
            Column(wide, Arrangement.spacedBy(4.dp)) {
                Button({ Engine.appLink = null; link.open(context) }, wide) { Label(Icons.AutoMirrored.Rounded.OpenInNew, "Open app") }
                FilledTonalButton({ Engine.stay() }, wide) { Label(Icons.Rounded.Close, "Stay here") }
                OutlinedButton({ Rules.set(link.id, false); Engine.appLink = null }, wide) { Label(Icons.Rounded.Block, "Never ask again") }
            }
        })
}

@Composable
fun PopupDialog() {
    val p = Engine.popup ?: return
    val name = Rules.domain(p.url)
    val wide = Modifier.fillMaxWidth()
    AlertDialog(
        onDismissRequest = { p.done(false) },
        icon = { Icon(Icons.Rounded.Block, null) },
        title = { Text("Popup blocked") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(p.url, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (name.isNotEmpty()) Text("Rule: $name", style = MaterialTheme.typography.labelLarge)
        } },
        confirmButton = {
            Column(wide, Arrangement.spacedBy(4.dp)) {
                Button({ Rules.set(name, false); p.done(false) }, wide) { Label(Icons.Rounded.Block, "Always Block") }
                FilledTonalButton({ p.done(false) }, wide) { Label(Icons.Rounded.Close, "Block") }
                FilledTonalButton({ p.done(true) }, wide) { Label(Icons.Rounded.Check, "Allow Once") }
                OutlinedButton({ Rules.set(name, true); p.done(true) }, wide) { Label(Icons.Rounded.CheckCircle, "Always Allow") }
            }
        })
}

