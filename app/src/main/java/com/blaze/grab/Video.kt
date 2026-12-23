package com.blaze.grab

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Environment
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

data class Quality(val label: String, val format: String, val source: String, val bytes: Long)

object Ytdl {
    private var ready = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = ConcurrentHashMap<String, Deferred<List<Quality>>>()

    @Synchronized fun init(c: Context) {
        if (ready) return
        YoutubeDL.getInstance().init(c)
        FFmpeg.getInstance().init(c)
        ready = true
    }

    suspend fun qualities(c: Context, url: String, referer: String): List<Quality> {
        val job = cache.getOrPut(url) { scope.async { fetch(c.applicationContext, url, referer) } }
        return try { job.await() } catch (e: Exception) { cache.remove(url, job); throw e }
    }

    private fun fetch(c: Context, url: String, referer: String): List<Quality> {
        init(c)
        val req = YoutubeDLRequest(url)
        req.addOption("-J")
        req.addOption("--no-playlist")
        req.addOption("--no-check-formats")
        req.addOption("--socket-timeout", "15")
        req.addOption("--add-header", "Referer:$referer")
        val json = JSONObject(YoutubeDL.getInstance().execute(req, null, null).out)
        val all = (json.optJSONArray("formats")?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: listOf(json))
            .filter { it.optString("ext") != "mhtml" }
        var seconds = json.optDouble("duration", 0.0)
        if (seconds <= 0) seconds = all.firstOrNull { "m3u8" in it.optString("protocol") }
            ?.let { hlsSeconds(it.optString("url"), referer) } ?: 0.0
        fun size(f: JSONObject) = f.optLong("filesize").takeIf { it > 0 }
            ?: f.optLong("filesize_approx").takeIf { it > 0 }
            ?: (f.optDouble("tbr", 0.0) * 125 * seconds).toLong()
        val (audio, video) = all.partition { it.optString("vcodec") == "none" }
        val audioSize = audio.maxOfOrNull { size(it) } ?: 0L
        val list = video.groupBy { it.optInt("height") }.toSortedMap(reverseOrder()).map { (height, group) ->
            val f = group.last()
            val id = f.optString("format_id", "best")
            val silent = f.optString("acodec") == "none"
            val bytes = size(f)
            Quality(
                (if (height > 0) "${height}p" else "Video") + " " + f.optString("ext").uppercase(),
                if (silent) "$id+bestaudio/$id" else id, url,
                if (silent && bytes > 0) bytes + audioSize else bytes)
        }
        return if (audio.isEmpty()) list else list + Quality("Audio only", "bestaudio", url, audioSize)
    }

    private fun hlsSeconds(url: String, referer: String): Double = runCatching {
        val c = URL(url).openConnection()
        c.setRequestProperty("Referer", referer)
        c.connectTimeout = 5000
        c.readTimeout = 5000
        c.getInputStream().bufferedReader().useLines { lines ->
            lines.filter { it.startsWith("#EXTINF:") }.sumOf { it.substring(8).substringBefore(',').toDouble() }
        }
    }.getOrDefault(0.0)
}

class DownloadService : Service() {
    private val active = AtomicInteger()
    override fun onBind(intent: Intent?) = null

    private fun note(text: String, percent: Int = -1): Notification =
        Notification.Builder(this, "dl").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(text).setOnlyAlertOnce(true)
            .apply { if (percent >= 0) setProgress(100, percent, false) }.build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, note("Downloads running"))
        val url = intent?.getStringExtra("url") ?: return START_NOT_STICKY
        val format = intent.getStringExtra("format") ?: "best"
        val referer = intent.getStringExtra("referer") ?: url
        active.incrementAndGet()
        thread {
            val id = startId + 1
            val result = runCatching {
                Ytdl.init(applicationContext)
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
                val req = YoutubeDLRequest(url)
                req.addOption("-f", format)
                req.addOption("-o", "$dir/%(title).80B [%(height|)s %(id).8B].%(ext)s")
                req.addOption("--merge-output-format", "mp4")
                req.addOption("--no-playlist")
                req.addOption("--no-mtime")
                req.addOption("--add-header", "Referer:$referer")
                YoutubeDL.getInstance().execute(req, "dl$startId", { p: Float, _: Long, _: String ->
                    manager.notify(id, note("Downloading", p.toInt()))
                })
            }
            manager.notify(id, note(if (result.isSuccess) "Saved to Downloads"
                else "Failed: ${result.exceptionOrNull()?.message?.takeLast(120)}"))
            if (active.decrementAndGet() == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        }
        return START_NOT_STICKY
    }
}
