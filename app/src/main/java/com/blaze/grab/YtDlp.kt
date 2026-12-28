package com.blazeftl.grabber

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.*
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

object YtDlp {
    class Result(val title: String, val videos: List<Video>, val time: Long)

    private const val DAY = 86_400_000L
    private val sites = Regex("^https?://([\\w-]+\\.)*(facebook\\.com/(reel|watch|share/[rv]/|[^/]+/videos/)|fb\\.watch/|instagram\\.com/([^/]+/)?(reel|reels|p|tv)/|tiktok\\.com/.*video/|(twitter|x)\\.com/[^/]+/status/|youtube\\.com/(watch|shorts/|live/)|youtu\\.be/|vimeo\\.com/\\d|dailymotion\\.com/video/).*")
    private val social = Regex("^https?://([\\w-]+\\.)*(facebook\\.com/(reel/|watch/?\\?|share/[rv]/|[^/]+/videos/|story\\.php|video\\.php)|fb\\.watch/|instagram\\.com/([^/]+/)?(reel|reels|p|tv)/).*")
    private val choices = mutableStateMapOf<String, Int>()
    private val queue = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var ready = false

    val results = mutableStateMapOf<String, Result>()
    val errors = mutableStateMapOf<String, String>()
    val loading = mutableStateMapOf<String, Boolean>()
    var status by mutableStateOf("")

    fun supports(url: String) = sites.matches(url)
    fun engine(page: String) = choices[page] ?: if (social.matches(page)) 1 else 0
    fun choose(page: String, engine: Int) { choices[page] = engine }
    fun reset(page: String) { choices.remove(page) }

    private fun show(text: String) = main.post { status = text }
    private fun prefs(c: Context) = c.getSharedPreferences("ytdlp", Context.MODE_PRIVATE)
    private fun age(c: Context) = System.currentTimeMillis() - prefs(c).getLong("checked", 0L)

    private fun start(c: Context) {
        if (ready) return
        show("Starting yt-dlp…")
        YoutubeDL.getInstance().init(c)
        ready = true
    }

    fun installed(c: Context) = prefs(c).getString("version", "").orEmpty()

    private fun refresh(c: Context): String {
        show("Updating yt-dlp…")
        val done = runCatching { PyPi.install(c, Config["ytchannel"] == 1, installed(c)) }
            .onFailure { Log.e("GrabYtDlp", "update failed", it) }
        val edit = prefs(c).edit()
            .putLong("checked", System.currentTimeMillis() - if (done.isSuccess) 0L else (Config["check"] - 1) * DAY)
        done.getOrNull()?.let { edit.putString("version", it) }
        edit.apply()
        return done.fold({ "Up to date · $it" }, { "Update failed: ${it.message?.take(120)}" })
    }

    fun update(c: Context) {
        val app = c.applicationContext
        status = "Updating yt-dlp…"
        queue.execute {
            show(runCatching { start(app); refresh(app) }.getOrElse { "Update failed: ${it.message?.take(120)}" })
        }
    }

    fun load(c: Context, page: String, force: Boolean = false) {
        if (loading[page] == true) return
        if (!force && results[page]?.let { SystemClock.elapsedRealtime() - it.time < 600_000 } == true) return
        val app = c.applicationContext
        loading[page] = true
        errors.remove(page)
        results.remove(page)
        queue.execute {
            val outcome = runCatching {
                start(app)
                if (!prefs(app).contains("checked")) refresh(app)
                show("Loading formats…")
                extract(page)
            }
            main.post {
                outcome.onSuccess { results[page] = it }.onFailure { e ->
                    Log.e("GrabYtDlp", "extract failed", e)
                    val message = e.message.orEmpty()
                    errors[page] = (message.lines().lastOrNull { it.startsWith("ERROR") } ?: message).take(220).ifEmpty { "yt-dlp failed" }
                }
                loading.remove(page)
                status = ""
            }
            if (ready && age(app) > Config["check"] * DAY) { refresh(app); show("") }
        }
    }

    private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)
    private fun JSONObject.number(key: String) = if (isNull(key)) 0.0 else optDouble(key, 0.0)
    private fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }

    private fun extract(page: String): Result {
        val request = YoutubeDLRequest(page)
        request.addOption("--dump-single-json")
        request.addOption("--no-playlist")
        request.addOption("--no-warnings")
        request.addOption("--socket-timeout", "15")
        val out = YoutubeDL.getInstance().execute(request, null, false, null).out
        val root = JSONObject(out.substring(out.indexOf('{').coerceAtLeast(0)))
        val entries = root.optJSONArray("entries")?.objects() ?: listOf(root)
        var probes = 0
        val videos = entries.flatMap { formats(page, it) }.distinctBy { it.url }.map {
            if (it.bytes > 0 || it.hls || probes++ >= 6) it else it.copy(bytes = length(it))
        }
        if (videos.isEmpty()) error("No downloadable formats")
        return Result(root.text("title"), videos, SystemClock.elapsedRealtime())
    }

    private fun length(v: Video) = runCatching {
        val c = Http.open(v.url, JSONObject(v.headers).put("Range", "bytes=0-0").toString())
        val n = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: c.contentLengthLong
        c.disconnect()
        n
    }.getOrDefault(0L).coerceAtLeast(0L)

    private fun headers(f: JSONObject): String {
        val out = JSONObject()
        f.optJSONObject("http_headers")?.let { h -> h.keys().forEach { out.put(it, h.getString(it)) } }
        val skip = setOf("domain", "path", "expires", "max-age", "samesite")
        val cookie = f.text("cookies").split(';').map { it.trim() }
            .filter { '=' in it && it.substringBefore('=').lowercase() !in skip }.joinToString("; ")
        if (cookie.isNotEmpty()) out.put("Cookie", cookie)
        return out.toString()
    }

    private fun codec(name: String) = when {
        name.startsWith("avc") || name == "h264" -> "H264"
        name.startsWith("av01") -> "AV1"
        name.startsWith("vp9") || name.startsWith("vp09") -> "VP9"
        name.startsWith("hvc") || name.startsWith("hev") -> "HEVC"
        else -> ""
    }

    private fun formats(page: String, info: JSONObject): List<Video> {
        val seconds = info.number("duration")
        val thumb = info.text("thumbnail")
        fun hls(f: JSONObject) = f.text("protocol").startsWith("m3u8")
        fun audioOnly(f: JSONObject) = f.text("vcodec") == "none" ||
            (f.text("video_ext") == "none" && f.text("audio_ext").let { it.isNotEmpty() && it != "none" })
        fun videoOnly(f: JSONObject) = f.text("acodec") == "none"
        val usable = (info.optJSONArray("formats")?.objects() ?: listOf(info)).filter {
            val protocol = it.text("protocol")
            it.text("url").startsWith("http") && (protocol in listOf("", "http", "https") || hls(it)) &&
                it.text("ext") !in listOf("mhtml", "jpg", "png", "webp") && !(audioOnly(it) && videoOnly(it))
        }
        fun size(f: JSONObject) = f.number("filesize").takeIf { it > 0 } ?: f.number("filesize_approx").takeIf { it > 0 }
            ?: (f.number("tbr") * seconds * 125)
        val sounds = usable.filter { audioOnly(it) }
        fun sound(f: JSONObject) = sounds.filter { hls(it) == hls(f) && (it.text("ext") == "webm") == (f.text("ext") == "webm") }
            .maxWithOrNull(compareBy<JSONObject> { it.number("language_preference") }.thenBy { it.number("abr") }.thenBy { it.number("tbr") })
        val preview = usable.lastOrNull { !audioOnly(it) && !videoOnly(it) && !hls(it) }?.text("url") ?: ""
        return usable.filter { !audioOnly(it) }.mapNotNull { f ->
            val name = f.text("vcodec")
            val audio = if (videoOnly(f)) sound(f) else null
            if (videoOnly(f) && audio == null && sounds.isNotEmpty()) return@mapNotNull null
            val w = f.number("width").toInt()
            val h = f.number("height").toInt()
            val own = size(f)
            val total = if (own > 0) own + (audio?.let { size(it) } ?: 0.0) else 0.0
            Video(f.text("url"), audio?.text("url"), page, headers(f), if (w > 0 && h > 0) minOf(w, h) else h, total.toLong(), hls(f),
                thumb, preview, if (w > 0 && h > 0) "${w}×${h}" else "", seconds.toInt(), ext = f.text("ext"), codec = codec(name))
        }
    }
}
