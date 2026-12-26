package com.blazeftl.grabber

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class Site(val url: String, val title: String = "")

class SiteList(private val key: String, private val cap: Int) {
    val items = mutableStateListOf<Site>()
    private var prefs: SharedPreferences? = null

    fun load(p: SharedPreferences) {
        prefs = p
        val list = JSONArray(p.getString(key, "[]"))
        items.clear()
        for (i in 0 until list.length()) list.getJSONObject(i).let { items.add(Site(it.getString("url"), it.optString("title"))) }
    }

    private fun save() {
        val list = JSONArray()
        items.forEach { list.put(JSONObject().put("url", it.url).put("title", it.title)) }
        prefs?.edit()?.putString(key, list.toString())?.apply()
    }

    fun has(url: String) = items.any { it.url == url }

    fun add(url: String, title: String) {
        val old = items.firstOrNull { it.url == url }
        if (old != null) items.remove(old)
        items.add(0, Site(url, title.ifEmpty { old?.title ?: "" }))
        while (items.size > cap) items.removeAt(items.lastIndex)
        save()
    }

    fun title(url: String, title: String) {
        val i = items.indexOfFirst { it.url == url }
        if (i < 0 || title.isEmpty()) return
        items[i] = Site(url, title)
        save()
    }

    fun remove(url: String) {
        items.removeAll { it.url == url }
        save()
    }

    fun set(list: List<Site>) {
        items.clear()
        items.addAll(list)
        save()
    }

    fun clear() = set(emptyList())
}

object Store {
    val history = SiteList("history", 500)
    val bookmarks = SiteList("bookmarks", 500)
    val pins = SiteList("pins", 50)
    private var prefs: SharedPreferences? = null
    private var showHints by mutableStateOf(true)
    private var asked by mutableStateOf(false)

    var hints: Boolean
        get() = showHints
        set(value) { showHints = value; prefs?.edit()?.putBoolean("guide", value)?.apply() }

    var uboAsked: Boolean
        get() = asked
        set(value) { asked = value; prefs?.edit()?.putBoolean("uboAsked", value)?.apply() }

    fun load(c: Context) {
        val p = c.getSharedPreferences("browser", Context.MODE_PRIVATE)
        prefs = p
        showHints = p.getBoolean("guide", true)
        asked = p.getBoolean("uboAsked", false)
        history.load(p)
        bookmarks.load(p)
        pins.load(p)
    }
}

object Favicons {
    private val cache = mutableStateMapOf<String, Bitmap>()
    private val tried = ConcurrentHashMap.newKeySet<String>()
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun get(host: String): Bitmap? = cache[host]

    fun fetch(c: Context, host: String, known: Boolean) {
        if (host.isEmpty() || !tried.add(host)) return
        val file = File(c.cacheDir, "icons/$host")
        pool.execute {
            val urls = if (known) listOf("https://www.google.com/s2/favicons?sz=128&domain=$host")
                else listOf("https://$host/apple-touch-icon.png", "https://$host/favicon.ico")
            val bitmap = (if (file.exists()) BitmapFactory.decodeFile(file.path) else null) ?: urls.firstNotNullOfOrNull { url ->
                runCatching {
                    val data = Http.open(url, "{}").inputStream.use { it.readBytes() }
                    BitmapFactory.decodeByteArray(data, 0, data.size)?.also {
                        file.parentFile?.mkdirs()
                        file.writeBytes(data)
                    }
                }.getOrNull()
            }
            if (bitmap != null) main.post { cache[host] = bitmap }
        }
    }

    fun clear(c: Context) {
        tried.clear()
        File(c.cacheDir, "icons").deleteRecursively()
    }
}

@Composable
fun SiteIcon(url: String, size: Dp = 40.dp, known: Boolean = false) {
    val context = LocalContext.current
    val host = remember(url) { Uri.parse(url).host ?: "" }
    LaunchedEffect(host) { Favicons.fetch(context, host, known) }
    Surface(Modifier.size(size), shape = RoundedCornerShape(size / 4), color = MaterialTheme.colorScheme.primaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            val icon = Favicons.get(host)
            if (icon != null) Image(icon.asImageBitmap(), null, Modifier.size(size * 0.65f))
            else Icon(if (host.isEmpty()) Icons.Rounded.Home else Icons.Rounded.Public, null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}
