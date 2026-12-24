package com.blaze.grab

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
import java.io.RandomAccessFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

data class Video(val url: String, val audio: String?, val page: String, val headers: String, val height: Int, val bytes: Long, val hls: Boolean)

object Http {
    fun open(url: String, headers: String, method: String = "GET"): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 20000
        c.requestMethod = method
        c.setRequestProperty("Accept-Encoding", "identity")
        val json = JSONObject(headers)
        json.keys().forEach { c.setRequestProperty(it, json.getString(it)) }
        if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
        return c
    }

    fun bytes(url: String, headers: String, read: (Int) -> Unit = {}): ByteArray {
        var last: Exception? = null
        repeat(Config["retries"] + 1) {
            var got = 0
            try {
                return open(url, headers).inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(1 shl 14)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        got += n
                        read(n)
                    }
                    out.toByteArray()
                }
            } catch (e: Exception) { read(-got); last = e }
        }
        throw last!!
    }

    fun text(url: String, headers: String) = String(bytes(url, headers))
}

class Segment(val url: String, val seconds: Double, val key: String?, val iv: ByteArray)

object Hls {
    fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    fun resolve(base: String, ref: String) = URL(URL(base), ref).toString()
    fun attr(line: String, name: String) =
        Regex("[:,]$name=(\"[^\"]*\"|[^,]*)").find(line)?.groupValues?.get(1)?.trim('"')

    fun segments(url: String, text: String): Pair<String?, List<Segment>> {
        var head: String? = null
        var key: String? = null
        var iv: String? = null
        var sequence = 0L
        var seconds = 0.0
        val list = mutableListOf<Segment>()
        for (line in lines(text)) when {
            line.startsWith("#EXT-X-BYTERANGE") -> error("Byte-range HLS not supported")
            line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').toLong()
            line.startsWith("#EXT-X-KEY") -> {
                val method = attr(line, "METHOD")
                if (method != "NONE" && method != "AES-128") error("DRM stream")
                key = if (method == "NONE") null else resolve(url, attr(line, "URI")!!)
                iv = attr(line, "IV")
            }
            line.startsWith("#EXT-X-MAP") -> head = resolve(url, attr(line, "URI")!!)
            line.startsWith("#EXTINF:") -> seconds = line.substring(8).substringBefore(',').toDouble()
            !line.startsWith("#") -> {
                val vector = iv?.drop(2)?.padStart(32, '0')?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
                    ?: ByteBuffer.allocate(16).putLong(8, sequence).array()
                list.add(Segment(resolve(url, line), seconds, key, vector))
                sequence++
            }
        }
        return head to list
    }
}

object Detector {
    val videos = mutableStateListOf<Video>()
    private val variants = ConcurrentHashMap.newKeySet<String>()
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())
    private fun path(url: String) = url.substringBefore('?')

    fun found(url: String, page: String, headers: String, hls: Boolean, size: Long) {
        pool.execute { runCatching {
            if (hls) inspect(url, page, headers) else put(Video(url, null, page, headers, 0, size, false))
        } }
    }

    private fun put(v: Video) = main.post {
        if (path(v.url) !in variants) {
            videos.removeAll { path(it.url) == path(v.url) }
            videos.add(0, v)
            if (videos.size > 60) videos.removeAt(videos.lastIndex)
        }
    }

    private fun inspect(url: String, page: String, headers: String) {
        val text = Http.text(url, headers)
        val lines = Hls.lines(text)
        if (lines.none { it.startsWith("#EXT-X-STREAM-INF") }) {
            val segments = Hls.segments(url, text).second
            if (segments.isEmpty()) return
            val sample = segments[segments.size / 2]
            val length = runCatching { Http.open(sample.url, headers, "HEAD").contentLengthLong }.getOrDefault(-1L)
            val total = segments.sumOf { it.seconds }
            val bytes = if (length > 0 && sample.seconds > 0) (length * total / sample.seconds).toLong() else 0L
            val height = Regex("(\\d{3,4})x(\\d{3,4})").find(url)?.destructured?.let { (w, h) -> minOf(w.toInt(), h.toInt()) }
                ?: Regex("(\\d{3,4})p").find(path(url))?.groupValues?.get(1)?.toInt() ?: 0
            put(Video(url, null, page, headers, height, bytes, true))
            return
        }
        val audio = lines.filter { it.startsWith("#EXT-X-MEDIA:") && Hls.attr(it, "TYPE") == "AUDIO" && Hls.attr(it, "URI") != null }
            .sortedBy { Hls.attr(it, "DEFAULT") == "YES" }
            .associate { Hls.attr(it, "GROUP-ID") to Hls.resolve(url, Hls.attr(it, "URI")!!) }
        val entries = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") && it + 1 < lines.size }
            .map { lines[it] to Hls.resolve(url, lines[it + 1]) }
        val first = entries.first().second
        val seconds = Hls.segments(first, Http.text(first, headers)).second.sumOf { it.seconds }
        val list = entries.map { (info, link) ->
            val height = Hls.attr(info, "RESOLUTION")?.split('x')?.minOf { it.toInt() } ?: 0
            val rate = (Hls.attr(info, "AVERAGE-BANDWIDTH") ?: Hls.attr(info, "BANDWIDTH"))?.toLong() ?: 0L
            Video(link, audio[Hls.attr(info, "AUDIO")], page, headers, height, (rate * seconds / 8).toLong(), true)
        }.distinctBy { it.height to it.bytes }
        val paths = entries.map { path(it.second) } + audio.values.map { path(it) }
        variants.addAll(paths)
        main.post {
            videos.removeAll { path(it.url) in paths }
            videos.addAll(0, list)
        }
    }
}

class Download(val id: Int, val name: String, val intent: Intent) {
    var percent by mutableIntStateOf(0)
    var bytes by mutableLongStateOf(0L)
    var speed by mutableLongStateOf(0L)
    private var mark = 0L
    private var at = SystemClock.elapsedRealtime()
    var status by mutableStateOf("Downloading")
    var running by mutableStateOf(true)
    var file by mutableStateOf<Uri?>(null)
    @Volatile var cancelled = false

    fun sample() {
        val now = SystemClock.elapsedRealtime()
        speed = ((bytes - mark) * 1000 / (now - at).coerceAtLeast(1)).coerceAtLeast(0)
        mark = bytes
        at = now
    }

    fun detail(c: Context): String {
        var text = status
        if (percent >= 0) text += " $percent%"
        if (status.startsWith("Downloading"))
            text += " · ${Formatter.formatShortFileSize(c, bytes)} · ${Formatter.formatShortFileSize(c, speed)}/s"
        return text
    }
}

object Downloads {
    val jobs = mutableStateListOf<Download>()
    private val last = AtomicInteger(1)
    fun next() = last.incrementAndGet()
    private var prefs: SharedPreferences? = null

    fun load(c: Context) {
        if (prefs != null) return
        val p = c.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        prefs = p
        val list = JSONArray(p.getString("done", "[]"))
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            jobs.add(Download(next(), o.getString("name"), Intent()).also {
                it.running = false
                it.status = "Saved"
                it.bytes = o.getLong("bytes")
                it.file = Uri.parse(o.getString("uri"))
            })
        }
    }

    fun save() {
        val list = JSONArray()
        jobs.filter { it.status == "Saved" && it.file != null }.forEach {
            list.put(JSONObject().put("name", it.name).put("bytes", it.bytes).put("uri", it.file.toString()))
        }
        prefs?.edit()?.putString("done", list.toString())?.apply()
    }
}

class DownloadService : Service() {
    private val active = AtomicInteger()
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            Downloads.jobs.forEach { if (it.running) it.sample() }
            if (active.get() > 0) main.postDelayed(this, 1000)
        }
    }
    override fun onBind(intent: Intent?) = null

    private fun note(text: String, percent: Int = -1, cancel: Int = 0, detail: String? = null): Notification {
        val builder = Notification.Builder(this, "dl").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(text).setContentText(detail).setOnlyAlertOnce(true)
        if (cancel != 0) {
            builder.setProgress(100, percent.coerceAtLeast(0), percent < 0)
            val stop = Intent(this, DownloadService::class.java).setAction("cancel").putExtra("id", cancel)
            val pending = PendingIntent.getService(this, cancel, stop, PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(null, "Cancel", pending).build())
        }
        return builder.build()
    }

    private fun target(name: String, ext: String): File {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val clean = name.replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").take(80)
        var file = File(dir, "$clean.$ext")
        var n = 1
        while (file.exists()) file = File(dir, "$clean (${n++}).$ext")
        return file
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "cancel") {
            Downloads.jobs.firstOrNull { it.id == intent.getIntExtra("id", 0) }?.cancelled = true
            if (active.get() == 0) stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, note("Downloads running"))
        val url = intent?.getStringExtra("url") ?: return START_NOT_STICKY
        val audio = intent.getStringExtra("audio")
        val headers = intent.getStringExtra("headers") ?: "{}"
        val hls = intent.getBooleanExtra("hls", false)
        val job = Download(Downloads.next(), intent.getStringExtra("name") ?: "video", intent)
        Downloads.jobs.add(job)
        active.incrementAndGet()
        main.removeCallbacks(tick)
        main.postDelayed(tick, 1000)
        thread {
            val progress = { p: Int, size: Long ->
                job.percent = p
                job.bytes = size
                manager.notify(job.id, note(job.name, p, job.id, job.detail(this)))
            }
            job.status = "Queued"
            job.percent = -1
            var slot = false
            while (!slot && !job.cancelled) {
                slot = Config.acquire()
                if (!slot) Thread.sleep(500)
            }
            val result = runCatching {
                if (job.cancelled) error("Cancelled")
                job.status = "Downloading"
                if (hls) saveHls(job, url, audio, headers, progress) else saveFile(job, url, headers, progress)
            }
            if (slot) Config.release()
            job.running = false
            job.status = when {
                result.isSuccess -> "Saved"
                job.cancelled -> "Cancelled"
                else -> "Failed: ${result.exceptionOrNull()?.message?.take(120)}"
            }
            if (job.status == "Cancelled") manager.cancel(job.id)
            else manager.notify(job.id, note("${job.status}: ${job.name}"))
            result.getOrNull()?.let { saved ->
                MediaScannerConnection.scanFile(applicationContext, saved.map { it.path }.toTypedArray(), null) { _, uri ->
                    if (job.file == null) job.file = uri
                    main.post { Downloads.save() }
                }
            }
            if (active.decrementAndGet() == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        }
        return START_NOT_STICKY
    }

    private fun saveFile(job: Download, url: String, headers: String, progress: (Int, Long) -> Unit): List<File> {
        val out = target(job.name, if (url.substringBefore('?').endsWith(".webm")) "webm" else "mp4")
        try {
            fun ranged(a: Long, b: Long) = Http.open(url, JSONObject(headers).put("Range", "bytes=$a-$b").toString())
            val parts = Config["connections"]
            val length = if (parts < 2) null else runCatching {
                val c = ranged(0, 0)
                c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull().also { c.disconnect() }
            }.getOrNull()?.takeIf { it > 0 }
            val single = if (length == null) Http.open(url, headers) else null
            val total = length ?: single!!.contentLengthLong
            val done = AtomicLong()
            var shown = 0L
            fun pump(connection: HttpURLConnection, file: RandomAccessFile) {
                connection.inputStream.use { input ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        if (job.cancelled) error("Cancelled")
                        val n = input.read(buffer)
                        if (n < 0) break
                        file.write(buffer, 0, n)
                        Config.throttle(n)
                        val sum = done.addAndGet(n.toLong())
                        synchronized(done) {
                            val now = SystemClock.elapsedRealtime()
                            if (now - shown >= 500) { shown = now; progress(if (total > 0) (sum * 100 / total).toInt() else -1, sum) }
                        }
                    }
                }
            }
            progress(if (total > 0) 0 else -1, 0L)
            if (length != null) {
                RandomAccessFile(out, "rw").use { it.setLength(length) }
                val size = (length + parts - 1) / parts
                val pool = Executors.newFixedThreadPool(parts)
                try {
                    pool.invokeAll((0L until length step size).map { start -> Callable {
                        val c = ranged(start, minOf(start + size, length) - 1)
                        if (c.responseCode != 206) error("Range refused")
                        RandomAccessFile(out, "rw").use { it.seek(start); pump(c, it) }
                    } }).forEach { it.get() }
                } finally { pool.shutdownNow() }
            } else RandomAccessFile(out, "rw").use { pump(single!!, it) }
            if (total > 0 && done.get() < total) error("Incomplete download")
            job.bytes = done.get()
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        return listOf(out)
    }

    private fun stream(job: Download, url: String, headers: String, into: File, progress: (Int, Long) -> Unit): Boolean {
        val (head, segments) = Hls.segments(url, Http.text(url, headers))
        val keys = ConcurrentHashMap<String, ByteArray>()
        val parts = Config["connections"]
        val pool = Executors.newFixedThreadPool(parts)
        val base = job.bytes
        val received = AtomicLong()
        val finished = AtomicInteger()
        var shown = 0L
        val lock = Any()
        fun report(force: Boolean = false) { synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            if (force || now - shown >= 500) {
                shown = now
                progress(finished.get() * 100 / segments.size.coerceAtLeast(1), base + received.get())
            }
        } }
        val read = { n: Int ->
            if (job.cancelled) error("Cancelled")
            received.addAndGet(n.toLong())
            if (n > 0) Config.throttle(n)
            report()
        }
        try {
            report(true)
            into.outputStream().use { out ->
                head?.let { out.write(Http.bytes(it, headers)) }
                segments.chunked(parts).forEach { chunk ->
                    if (job.cancelled) error("Cancelled")
                    val calls = chunk.map { s -> Callable {
                        if (job.cancelled) error("Cancelled")
                        val data = Http.bytes(s.url, headers, read)
                        finished.incrementAndGet()
                        report()
                        if (s.key == null) data else {
                            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                            val key = keys.getOrPut(s.key) { Http.bytes(s.key, headers) }
                            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(s.iv))
                            cipher.doFinal(data)
                        }
                    } }
                    pool.invokeAll(calls).forEach { out.write(it.get()) }
                }
                report(true)
            }
        } finally { pool.shutdownNow() }
        return head != null
    }

    private fun saveHls(job: Download, url: String, audio: String?, headers: String, progress: (Int, Long) -> Unit): List<File> {
        val video = File(cacheDir, "${job.id}.video")
        val sound = audio?.let { File(cacheDir, "${job.id}.audio") }
        val muxed = File(cacheDir, "${job.id}.mp4")
        try {
            val fragmented = stream(job, url, headers, video, progress)
            if (audio != null && sound != null) {
                job.status = "Downloading audio"
                stream(job, audio, headers, sound, progress)
            }
            val inputs = listOfNotNull(video, sound)
            job.status = "Converting"
            progress(0, job.bytes)
            val converted = runCatching { remux(job, inputs, muxed, progress) }
            if (job.cancelled) error("Cancelled")
            if (converted.isFailure) return inputs.mapIndexed { i, f ->
                f.copyTo(target(if (i == 0) job.name else "${job.name} audio", if (fragmented) "mp4" else "ts"), true)
            }
            inputs.forEach { it.delete() }
            job.status = "Saving"
            val out = target(job.name, "mp4")
            try {
                copy(job, muxed, out, progress)
            } catch (e: Exception) {
                out.delete()
                throw e
            }
            return listOf(out)
        } finally {
            video.delete()
            sound?.delete()
            muxed.delete()
        }
    }

    private fun copy(job: Download, from: File, to: File, progress: (Int, Long) -> Unit) {
        val total = from.length().coerceAtLeast(1)
        var done = 0L
        from.inputStream().use { input -> to.outputStream().use { output ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                if (job.cancelled) error("Cancelled")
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
                    if (job.cancelled) error("Cancelled")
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
