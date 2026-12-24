package com.blaze.grab

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
fun PopupDialog() {
    val p = Engine.popup ?: return
    val name = Rules.domain(p.url)
    val wide = Modifier.fillMaxWidth()
    AlertDialog(
        onDismissRequest = { p.done(false) },
        title = { Text("Popup blocked") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(p.url, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (name.isNotEmpty()) Text("Rule: $name", style = MaterialTheme.typography.labelLarge)
        } },
        confirmButton = {
            Column(wide, Arrangement.spacedBy(4.dp)) {
                Button({ Rules.set(name, false); p.done(false) }, wide) { Text("Always Block") }
                FilledTonalButton({ p.done(false) }, wide) { Text("Block") }
                FilledTonalButton({ p.done(true) }, wide) { Text("Allow Once") }
                OutlinedButton({ Rules.set(name, true); p.done(true) }, wide) { Text("Always Allow") }
            }
        })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesSheet(close: () -> Unit) {
    var input by remember { mutableStateOf("") }
    ModalBottomSheet(close) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text("Popup rules", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                label = { Text("Domain") }, singleLine = true)
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                Button({ Rules.add(input, false); input = "" }, Modifier.weight(1f)) { Text("Block") }
                OutlinedButton({ Rules.add(input, true); input = "" }, Modifier.weight(1f)) { Text("Allow") }
            }
            if (Rules.map.isEmpty()) Text("No rules yet", Modifier.padding(16.dp))
            Rules.map.entries.map { it.key to it.value }.sortedBy { it.first }.forEach { (name, allow) ->
                ListItem(
                    headlineContent = { Text(name) },
                    supportingContent = { Text(if (allow) "Always allowed" else "Always blocked") },
                    trailingContent = { Row {
                        TextButton({ Rules.set(name, !allow) }) { Text(if (allow) "Block" else "Allow") }
                        IconButton({ Rules.remove(name) }) { Icon(Icons.Rounded.Delete, "Delete") }
                    } })
            }
        }
    }
}
