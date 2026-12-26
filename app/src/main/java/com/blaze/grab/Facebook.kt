package com.blazeftl.grabber

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

object Facebook {
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    private val plain = JSONObject().put("User-Agent", AGENT).toString()
    private val browser = JSONObject(plain).put("Accept", "text/html,application/xhtml+xml").put("Sec-Fetch-Mode", "navigate").toString()
    private val link = Regex("^https?://(?:[\\w-]+\\.)?facebook\\.com/(?:reel/|watch/?\\?(?:[^#]*&)?v=|[^/?]+/videos/(?:[^/?]+/)?)(\\d+)")
    private val script = Regex("<script type=\"application/json\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
    private val representation = Regex("<Representation\\b([^>]*)>(.*?)</Representation>", RegexOption.DOT_MATCHES_ALL)
    private val main = Handler(Looper.getMainLooper())
    private val busy = ConcurrentHashMap.newKeySet<String>()
    val done: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private class Rep(val attrs: String, val url: String) {
        fun get(name: String) = Regex("\\b$name=\"([^\"]*)\"").find(attrs)?.groupValues?.get(1) ?: ""
        val bytes get() = get("FBContentLength").toLongOrNull() ?: 0L
    }

    private fun walk(value: Any?, visit: (JSONObject) -> Unit) {
        if (value is JSONObject) {
            visit(value)
            value.keys().forEach { walk(value.opt(it), visit) }
        } else if (value is JSONArray) for (i in 0 until value.length()) walk(value.opt(i), visit)
    }

    fun load(page: String) {
        val id = link.find(page)?.groupValues?.get(1) ?: return
        if (Detector.videos.any { it.page == page && it.thumb.isNotEmpty() } || !busy.add(page)) return
        thread {
            runCatching {
                val manifests = LinkedHashSet<String>()
                val direct = LinkedHashSet<String>()
                var thumb = ""
                script.findAll(Http.text("https://m.facebook.com/watch/?v=$id&_rdr", browser)).forEach { match ->
                    val root = runCatching { JSONObject(match.groupValues[1]) }.getOrNull()
                    walk(root) { node ->
                        if (node.optString("id") == id || node.optString("videoId") == id) walk(node) { n ->
                            listOf("manifest_xml", "dash_manifest", "dash_manifest_xml_string").forEach { key ->
                                n.optString(key).takeIf { "<MPD" in it }?.let { manifests.add(it) }
                            }
                            listOf("progressive_url", "browser_native_sd_url", "playable_url", "browser_native_hd_url", "playable_url_quality_hd").forEach { key ->
                                n.optString(key).takeIf { it.startsWith("http") }?.let { direct.add(it) }
                            }
                            n.optJSONObject("preferred_thumbnail")?.optJSONObject("image")?.optString("uri")?.let { thumb = it }
                        }
                    }
                }
                val reps = manifests.flatMap { xml ->
                    representation.findAll(xml).mapNotNull { m ->
                        val url = Regex("<BaseURL>(.*?)</BaseURL>").find(m.groupValues[2])?.groupValues?.get(1)
                        url?.let { Rep(m.groupValues[1], it.replace("&amp;", "&")) }
                    }.toList()
                }
                val audio = reps.filter { it.get("mimeType").startsWith("audio") }.maxByOrNull { it.get("bandwidth").toLongOrNull() ?: 0L }
                val preview = direct.firstOrNull() ?: ""
                val dash = reps.filter { it.get("mimeType").startsWith("video") && (Build.VERSION.SDK_INT >= 34 || !it.get("codecs").startsWith("av01")) }
                    .map {
                        val height = minOf(it.get("width").toIntOrNull() ?: 0, it.get("height").toIntOrNull() ?: 0)
                        Video(it.url, audio?.url, page, plain, height, it.bytes + (audio?.bytes ?: 0L), false, thumb, preview)
                    }.sortedByDescending { it.bytes }.distinctBy { it.height }
                val list = dash + direct.distinctBy { it.substringBefore('?') }
                    .map { Video(it, null, page, plain, 0, 0L, false, thumb, preview) }
                if (list.isNotEmpty()) main.post {
                    if (list.size > 1) {
                        done.add(page)
                        Detector.videos.removeAll { it.page == page }
                    }
                    Detector.videos.addAll(0, list)
                    list.forEach { Detector.probe(it) }
                }
            }.onFailure { Log.e("GrabFacebook", "extract failed", it) }
            busy.remove(page)
        }
    }
}
