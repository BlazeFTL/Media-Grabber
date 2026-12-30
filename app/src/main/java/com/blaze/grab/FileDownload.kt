package com.blazeftl.grabber

import android.net.Uri
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebResponse
import java.io.InputStream

class Incoming(val name: String, val size: Long, private val url: String, private val headers: String, private val mime: String,
               val body: InputStream, private val release: () -> Unit) {
    fun spec(): JSONObject = JSONObject().put("file", true).put("url", url).put("headers", headers).put("total", size).put("mime", mime)

    fun close() {
        runCatching { body.close() }
        release()
    }

    companion object {
        fun of(response: WebResponse, body: InputStream, page: String, release: () -> Unit): Incoming {
            fun header(name: String) = response.headers.entries.firstOrNull { it.key.equals(name, true) }?.value
            val url = response.uri.takeIf { it.startsWith("http") }.orEmpty()
            val mime = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val packed = header("Content-Encoding")?.equals("identity", true) == false
            val size = if (packed) 0L else header("Content-Length")?.toLongOrNull() ?: 0L
            val headers = JSONObject().put("User-Agent", GeckoSession.getDefaultUserAgent())
            if (url.isNotEmpty() && page.startsWith("http")) {
                val from = Uri.parse(page)
                headers.put("Referer", if (from.host == Uri.parse(url).host) page else "${from.scheme}://${from.authority}/")
            }
            val name = filename(url, header("Content-Disposition"), mime)
            return Incoming(name, size, url, headers.toString(), mime, body, release)
        }

        private fun filename(url: String, disposition: String?, mime: String): String {
            fun find(pattern: String) = disposition?.let { Regex(pattern, RegexOption.IGNORE_CASE).find(it) }
            val encoded = find("filename\\*\\s*=\\s*[^']*'[^']*'([^;]+)")?.groupValues?.get(1)?.trim()
            val plain = find("filename\\s*=\\s*(?:\"([^\"]*)\"|([^;]+))")
                ?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2].trim() } }?.takeIf { it.isNotBlank() }
            val path = if (url.isEmpty()) null else Uri.parse(url).lastPathSegment
            var name = ((encoded ?: plain)?.let { Uri.decode(it) } ?: path ?: "download")
                .substringAfterLast('/').substringAfterLast('\\').trim().trimStart('.').ifEmpty { "download" }
            if ('.' !in name) MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { name = "$name.$it" }
            return name
        }
    }
}

@Composable
fun FileDialog() {
    val file = Engine.incoming ?: return
    val context = LocalContext.current
    var name by remember(file) { mutableStateOf(file.name) }
    fun cancel() {
        Engine.incoming = null
        file.close()
    }
    AlertDialog(
        onDismissRequest = { cancel() },
        icon = { Icon(Icons.Rounded.Download, null) },
        title = { Text("Download file?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("File name") }, maxLines = 3)
                Text(if (file.size > 0) Formatter.formatShortFileSize(context, file.size) else "Unknown size")
            }
        },
        confirmButton = {
            Button({
                Engine.incoming = null
                Downloads.add(context, name.trim().ifEmpty { file.name }, file.spec(), file)
                Toast.makeText(context, "Download added", Toast.LENGTH_SHORT).show()
            }) { Text("Download") }
        },
        dismissButton = { TextButton({ cancel() }) { Text("Cancel") } })
}
