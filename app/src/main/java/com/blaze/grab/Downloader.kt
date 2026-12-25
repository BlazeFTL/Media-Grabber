package com.blazeftl.grabber

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.*
import android.net.Uri
import android.os.*
import android.text.format.Formatter
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

private val ACTIVE = setOf("Queued", "Downloading", "Converting")

class Download(val uid: Long, val name: String, val spec: JSONObject) {
    var status by mutableStateOf("Paused")
    var percent by mutableIntStateOf(0)
    var bytes by mutableLongStateOf(0L)
    var speed by mutableLongStateOf(0L)
    var file by mutableStateOf<Uri?>(null)
    @Volatile var stop: String? = null
    @Volatile var busy = false
    private var mark = 0L
    private var at = SystemClock.elapsedRealtime()
    val id get() = (uid % 1_000_000_000).toInt() + 2
    val running get() = status in ACTIVE

    fun sample() {
        val now = SystemClock.elapsedRealtime()
        speed = ((bytes - mark) * 1000 / (now - at).coerceAtLeast(1)).coerceAtLeast(0)
        mark = bytes
        at = now
    }

    fun halt(c: Context, cancel: Boolean) {
        val next = if (cancel) "Cancelled" else "Paused"
        stop = next
        if (busy) return
        status = next
        if (cancel) Downloads.work(c, uid).deleteRecursively()
        c.getSystemService(NotificationManager::class.java).cancel(id)
        Downloads.save()
    }

    fun detail(c: Context): String {
        fun size(n: Long) = Formatter.formatShortFileSize(c, n)
        val total = spec.optLong("total")
        val state = if ((running || status == "Paused") && percent >= 0) "$status $percent%" else status
        val amount = if (bytes <= 0) null else if (total > 0 && status != "Saved") "${size(bytes)} / ${size(total)}" else size(bytes)
        return listOfNotNull(spec.optString("res").ifEmpty { null }, state, amount,
            if (status == "Downloading") size(speed) + "/s" else null,
            spec.optString("note").ifEmpty { null }).joinToString(" · ")
    }
}

object Downloads {
    val jobs = mutableStateListOf<Download>()
    private var prefs: SharedPreferences? = null

    fun work(c: Context, uid: Long) = File(c.filesDir, "jobs/$uid")

    fun load(c: Context) {
        if (prefs != null) return
        val p = c.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        prefs = p
        val list = JSONArray(p.getString("jobs", "[]"))
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            val job = Download(o.getLong("uid"), o.getString("name"), o.getJSONObject("spec"))
            val saved = o.getString("status")
            job.status = if (saved in ACTIVE) "Paused" else saved
            job.percent = o.optInt("percent")
            job.bytes = o.optLong("bytes")
            job.file = o.optString("file").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
            jobs.add(job)
        }
    }

    @Synchronized fun save() {
        val list = JSONArray()
        jobs.toList().forEach {
            list.put(JSONObject().put("uid", it.uid).put("name", it.name).put("spec", it.spec).put("status", it.status)
                .put("percent", it.percent).put("bytes", it.bytes).put("file", it.file?.toString() ?: ""))
        }
        prefs?.edit()?.putString("jobs", list.toString())?.apply()
    }

    fun add(c: Context, name: String, spec: JSONObject) {
        val job = Download(System.currentTimeMillis(), name, spec)
        job.status = "Queued"
        jobs.add(job)
        save()
        start(c, job)
    }

    fun start(c: Context, job: Download) {
        c.startForegroundService(Intent(c, DownloadService::class.java).putExtra("uid", job.uid))
    }

    fun remove(c: Context, job: Download) {
        job.halt(c, true)
        jobs.remove(job)
        save()
    }
}

private class Piece(val url: String, val from: Long = 0, val to: Long = -1, val key: String? = null, val iv: ByteArray = ByteArray(0))

private fun srt(text: String): String {
    if ("-->" !in text) return text
    val stamp = Regex("(?:(\\d+):)?(\\d\\d):(\\d\\d)[.,](\\d{3})")
    val tags = Regex("</?(c|v|lang|ruby|rt)\\b[^>]*>|<\\d[^>]*>")
    val cues = LinkedHashSet<Pair<String, String>>()
    text.replace("\r", "").split(Regex("\n{2,}")).forEach { block ->
        val lines = block.trim().lines()
        val i = lines.indexOfFirst { "-->" in it }
        if (i >= 0) {
            val time = stamp.findAll(lines[i]).map {
                val (h, m, s, ms) = it.destructured
                h.padStart(2, '0') + ":$m:$s,$ms"
            }.toList()
            val body = lines.drop(i + 1).joinToString("\n").replace(tags, "")
            if (time.size >= 2 && body.isNotEmpty()) cues.add("${time[0]} --> ${time[1]}" to body)
        }
    }
    return cues.sortedBy { it.first }.mapIndexed { n, c -> "${n + 1}\n${c.first}\n${c.second}\n" }.joinToString("\n")
}

class DownloadService : Service() {
    private val active = AtomicInteger()
    private val main = Handler(Looper.getMainLooper())
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val wake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "grab:download")
            .also { it.setReferenceCounted(false) }
    }
    private val tick = object : Runnable {
        override fun run() {
            Downloads.jobs.forEach { if (it.running) it.sample() }
            if (active.get() > 0) main.postDelayed(this, 1000)
        }
    }
    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        Config.load(this)
        Downloads.load(this)
        manager.createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
    }

    private fun note(job: Download?): Notification {
        val builder = Notification.Builder(this, "dl").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(job?.name ?: "Downloads running").setOnlyAlertOnce(true)
        if (job == null) return builder.build()
        builder.setContentText(job.detail(this))
        fun button(label: String, action: String) {
            val intent = Intent(this, DownloadService::class.java).setAction(action).putExtra("uid", job.uid)
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val pending = if (action == "resume") PendingIntent.getForegroundService(this, job.id, intent, flags)
                else PendingIntent.getService(this, job.id, intent, flags)
            builder.addAction(Notification.Action.Builder(null, label, pending).build())
        }
        if (job.running) {
            builder.setProgress(100, job.percent.coerceAtLeast(0), job.percent < 0)
            button("Pause", "pause")
            button("Cancel", "cancel")
        } else if (job.status != "Saved") button("Resume", "resume")
        return builder.build()
    }

    private fun idle() {
        if (active.get() > 0) return
        if (wake.isHeld) wake.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val job = Downloads.jobs.firstOrNull { it.uid == intent?.getLongExtra("uid", 0L) }
        val action = intent?.action
        if (action == "pause" || action == "cancel") {
            job?.halt(this, action == "cancel")
            idle()
            return START_NOT_STICKY
        }
        startForeground(1, note(null))
        if (job == null || job.busy) {
            idle()
            return START_NOT_STICKY
        }
        job.busy = true
        job.stop = null
        job.status = "Queued"
        job.spec.remove("note")
        active.incrementAndGet()
        wake.acquire()
        main.removeCallbacks(tick)
        main.postDelayed(tick, 1000)
        thread {
            var slot = false
            while (!slot && job.stop == null) {
                slot = Config.acquire()
                if (!slot) Thread.sleep(500)
            }
            val progress = { p: Int, size: Long ->
                job.percent = p
                job.bytes = size
                manager.notify(job.id, note(job))
            }
            val result = runCatching {
                check(job.stop == null)
                job.status = "Downloading"
                Downloads.save()
                val saved = if (job.spec.optBoolean("hls")) saveHls(job, progress) else saveFile(job, progress)
                subtitles(job, saved[0])
                saved
            }
            if (slot) Config.release()
            val error = result.exceptionOrNull()?.let { it.cause ?: it }
            job.status = if (result.isSuccess) "Saved" else job.stop ?: "Failed: ${error?.message?.take(120)}"
            if (job.status == "Saved") {
                job.percent = 100
                job.bytes = result.getOrThrow().sumOf { it.length() }
            }
            if (job.status == "Saved" || job.status == "Cancelled") Downloads.work(this, job.uid).deleteRecursively()
            job.busy = false
            if (job.status == "Cancelled") manager.cancel(job.id) else manager.notify(job.id, note(job))
            result.getOrNull()?.let { saved ->
                MediaScannerConnection.scanFile(applicationContext, saved.map { it.path }.toTypedArray(), null) { path, uri ->
                    if (path == saved[0].path) { job.file = uri; Downloads.save() }
                }
            }
            Downloads.save()
            active.decrementAndGet()
            main.post { idle() }
        }
        return START_NOT_STICKY
    }

    private fun one(job: Download, p: Piece, out: File, headers: String, dead: AtomicReference<Throwable?>, add: (Int) -> Unit) {
        if (out.exists()) return
        val temp = File(out.path + ".part")
        val ranged = p.to >= 0
        var attempt = 0
        while (true) {
            check(job.stop == null && dead.get() == null)
            try {
                if (!ranged) temp.delete()
                val have = temp.length()
                if (!ranged || have < p.to - p.from + 1) {
                    val c = Http.open(p.url, if (!ranged) headers
                        else JSONObject(headers).put("Range", "bytes=${p.from + have}-${p.to}").toString())
                    if (ranged && c.responseCode != 206) error("Server refused resume")
                    c.inputStream.use { input -> FileOutputStream(temp, ranged).use { output ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            check(job.stop == null && dead.get() == null)
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            Config.throttle(n)
                            add(n)
                        }
                    } }
                    val expected = if (ranged) p.to - p.from + 1 else c.contentLengthLong
                    if (temp.length() < expected) error("Connection dropped")
                }
                check(temp.renameTo(out))
                return
            } catch (e: Exception) {
                if (job.stop != null || dead.get() != null) throw e
                if (++attempt > Config["retries"]) {
                    dead.compareAndSet(null, e)
                    throw e
                }
                Thread.sleep(1000L * attempt)
            }
        }
    }

    private fun fetch(job: Download, dir: File, pieces: List<Piece>, headers: String, length: Long, base: Long,
                      progress: (Int, Long) -> Unit): List<File> {
        check(pieces.isNotEmpty()) { "Empty playlist" }
        dir.mkdirs()
        val files = pieces.indices.map { File(dir, "$it") }
        val got = AtomicLong(files.sumOf { it.length() + File(it.path + ".part").length() })
        val done = AtomicInteger()
        val dead = AtomicReference<Throwable?>()
        var shown = 0L
        fun report(force: Boolean) {
            synchronized(got) {
                val now = SystemClock.elapsedRealtime()
                if (force || now - shown >= 500) {
                    shown = now
                    val percent = if (length > 0) got.get() * 100 / length
                        else if (pieces.size == 1) -1L else done.get() * 100L / pieces.size
                    progress(percent.toInt().coerceIn(-1, 100), base + got.get())
                }
            }
        }
        report(true)
        val pool = Executors.newFixedThreadPool(Config["connections"])
        try {
            val results = pool.invokeAll(pieces.indices.map { i -> Callable {
                one(job, pieces[i], files[i], headers, dead) { got.addAndGet(it.toLong()); report(false) }
                done.incrementAndGet()
            } })
            dead.get()?.let { throw it }
            check(job.stop == null)
            results.forEach { it.get() }
        } finally { pool.shutdownNow() }
        return files
    }

    private fun merge(job: Download, pieces: List<Piece>, files: List<File>, out: File, headers: String) {
        val keys = HashMap<String, ByteArray>()
        out.outputStream().use { output ->
            pieces.zip(files).forEach { (p, f) ->
                check(job.stop == null)
                val key = p.key
                if (key == null) f.inputStream().use { it.copyTo(output) } else {
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    val secret = keys.getOrPut(key) { Http.bytes(key, headers) }
                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(p.iv))
                    output.write(cipher.doFinal(f.readBytes()))
                }
            }
        }
    }

    private fun saveFile(job: Download, progress: (Int, Long) -> Unit): List<File> {
        val url = job.spec.getString("url")
        val headers = job.spec.getString("headers")
        val probe = Http.open(url, JSONObject(headers).put("Range", "bytes=0-0").toString())
        val length = probe.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
        probe.disconnect()
        if (length != null) job.spec.put("total", length)
        val size = 4L shl 20
        val pieces = if (length == null) listOf(Piece(url))
            else (0L until length step size).map { Piece(url, it, minOf(it + size, length) - 1) }
        val dir = File(Downloads.work(this, job.uid), "f")
        val files = fetch(job, dir, pieces, headers, length ?: 0L, 0L, progress)
        val out = target(job.name, if (url.substringBefore('?').endsWith(".webm")) "webm" else "mp4")
        try {
            merge(job, pieces, files, out, headers)
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        return listOf(out)
    }

    private fun track(job: Download, url: String, tag: String, base: Long, progress: (Int, Long) -> Unit): File {
        val dir = Downloads.work(this, job.uid)
        listOf("mp4", "ts").map { File(dir, "$tag.$it") }.firstOrNull { it.exists() }?.let { return it }
        val headers = job.spec.getString("headers")
        val (head, segments) = Hls.segments(url, Http.text(url, headers))
        val pieces = listOfNotNull(head?.let { Piece(it) }) + segments.map { Piece(it.url, key = it.key, iv = it.iv) }
        val files = fetch(job, File(dir, tag), pieces, headers, 0L, base, progress)
        val temp = File(dir, "$tag.tmp")
        merge(job, pieces, files, temp, headers)
        val out = File(dir, "$tag.${if (head != null) "mp4" else "ts"}")
        check(temp.renameTo(out))
        File(dir, tag).deleteRecursively()
        return out
    }

    private fun saveHls(job: Download, progress: (Int, Long) -> Unit): List<File> {
        val video = track(job, job.spec.getString("url"), "v", 0L, progress)
        val audio = job.spec.optString("audio").takeIf { it.isNotEmpty() }?.let { track(job, it, "a", video.length(), progress) }
        val inputs = listOfNotNull(video, audio)
        val muxed = File(Downloads.work(this, job.uid), "mux.mp4")
        job.status = "Converting"
        progress(0, inputs.sumOf { it.length() })
        val converted = runCatching { remux(job, inputs, muxed, progress) }
        check(job.stop == null)
        if (converted.isFailure) return inputs.mapIndexed { i, f ->
            f.copyTo(target(if (i == 0) job.name else "${job.name} audio", f.extension), true)
        }
        val out = target(job.name, "mp4")
        try {
            copy(job, muxed, out, progress)
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        return listOf(out)
    }

    private fun subtitles(job: Download, video: File) {
        val list = job.spec.optJSONArray("subs") ?: return
        for (i in 0 until list.length()) runCatching {
            val s = list.getJSONObject(i)
            val url = s.getString("url")
            val merged = JSONObject(job.spec.getString("headers"))
            val own = JSONObject(s.getString("headers"))
            own.keys().forEach { merged.put(it, own.getString(it)) }
            val headers = merged.toString()
            var text = Http.text(url, headers).removePrefix("\uFEFF")
            if (text.startsWith("#EXTM3U"))
                text = Hls.segments(url, text).second.joinToString("\n\n") { Http.text(it.url, headers) }
            val keep = listOf("ass", "ssa", "ttml").firstOrNull { url.substringBefore('?').endsWith(".$it", true) }
            val lang = s.optString("lang").replace(Regex("[^\\p{L}\\p{N}-]"), "_").take(20)
            val parts = listOf(video.nameWithoutExtension, lang, if (i > 0) "$i" else "", keep ?: "srt")
            File(video.parentFile, parts.filter { it.isNotEmpty() }.joinToString("."))
                .writeText(if (keep == null) srt(text) else text)
        }.onFailure { job.spec.put("note", "Subtitle failed") }
    }

    private fun target(name: String, ext: String): File {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val clean = name.replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").take(80)
        var file = File(dir, "$clean.$ext")
        var n = 1
        while (file.exists()) file = File(dir, "$clean (${n++}).$ext")
        return file
    }

    private fun copy(job: Download, from: File, to: File, progress: (Int, Long) -> Unit) {
        val total = from.length().coerceAtLeast(1)
        var done = 0L
        from.inputStream().use { input -> to.outputStream().use { output ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                if (job.stop != null) error("Cancelled")
                val n = input.read(buffer)
                if (n < 0) break
                output.write(buffer, 0, n)
                done += n
                val percent = (done * 100 / total).toInt()
                if (percent != job.percent) progress(percent, job.bytes)
            }
        } }
    }

    private fun remux(job: Download, inputs: List<File>, out: File, progress: (Int, Long) -> Unit) {
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val sources = mutableListOf<MediaExtractor>()
        val total = inputs.sumOf { it.length() }.coerceAtLeast(1)
        var written = 0L
        try {
            val tracks = inputs.map { file ->
                val source = MediaExtractor().also { sources.add(it); it.setDataSource(file.path) }
                (0 until source.trackCount).filter {
                    val mime = source.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ?: ""
                    mime.startsWith("video/") || mime.startsWith("audio/")
                }.associateWith { source.selectTrack(it); muxer.addTrack(source.getTrackFormat(it)) }
            }
            muxer.start()
            val buffer = ByteBuffer.allocate(8 shl 20)
            val info = MediaCodec.BufferInfo()
            sources.zip(tracks).forEach { (source, map) ->
                while (true) {
                    val n = source.readSampleData(buffer, 0)
                    if (n < 0) break
                    val key = source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    info.set(0, n, source.sampleTime, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(map.getValue(source.sampleTrackIndex), buffer, info)
                    if (job.stop != null) error("Cancelled")
                    written += n
                    val percent = (written * 100 / total).toInt().coerceAtMost(99)
                    if (percent != job.percent) progress(percent, job.bytes)
                    source.advance()
                }
            }
            muxer.stop()
        } finally {
            sources.forEach { it.release() }
            muxer.release()
        }
    }
}
