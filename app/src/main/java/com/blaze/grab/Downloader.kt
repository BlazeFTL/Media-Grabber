package com.blazeftl.grabber

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.*
import android.net.Uri
import android.os.*
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.compose.runtime.*
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.muxer.Mp4Muxer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

private val ACTIVE = setOf("Queued", "Downloading", "Converting")
private const val CHUNK = 4L shl 20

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
    val mime get() = if (!spec.optBoolean("file")) "video/*"
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: spec.optString("mime").ifEmpty { "*/*" }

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
        if (cancel) Downloads.clear(c, this)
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
    val live = ConcurrentHashMap<Long, Incoming>()
    private var prefs: SharedPreferences? = null

    fun work(c: Context, uid: Long) = File(c.filesDir, "jobs/$uid")

    fun dir(job: Download) = File(job.spec.optString("dir").ifEmpty {
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
    })

    fun part(job: Download) = File(dir(job), "mg-${job.uid}.part")

    fun clear(c: Context, job: Download) {
        live.remove(job.uid)?.close()
        work(c, job.uid).deleteRecursively()
        part(job).delete()
    }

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

    fun add(c: Context, name: String, spec: JSONObject, source: Incoming? = null) {
        val job = Download(System.currentTimeMillis(), name, spec.put("dir", Config.folder))
        job.status = "Queued"
        if (source != null) live[job.uid] = source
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

private class Piece(val url: String, val key: String? = null, val iv: ByteArray = ByteArray(0))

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
            if (job.status == "Saved" || job.status == "Cancelled") Downloads.clear(this, job)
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

    private fun retry(job: Download, dead: AtomicReference<Throwable?>, block: () -> Unit) {
        var attempt = 0
        while (true) {
            check(job.stop == null && dead.get() == null)
            try {
                return block()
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

    private fun parallel(job: Download, range: IntRange, task: (Int, AtomicReference<Throwable?>) -> Unit) {
        val dead = AtomicReference<Throwable?>()
        val pool = Executors.newFixedThreadPool(Config["connections"])
        try {
            val results = pool.invokeAll(range.map { i -> Callable { retry(job, dead) { task(i, dead) } } })
            dead.get()?.let { throw it }
            check(job.stop == null)
            results.forEach { it.get() }
        } finally { pool.shutdownNow() }
    }

    private fun meter(progress: (Int, Long) -> Unit, state: () -> Pair<Long, Long>): () -> Unit {
        val lock = Any()
        var shown = 0L
        return {
            synchronized(lock) {
                val now = SystemClock.elapsedRealtime()
                if (now - shown >= 500) {
                    shown = now
                    val (percent, bytes) = state()
                    progress(percent.toInt().coerceIn(-1, 100), bytes)
                }
            }
        }
    }

    private fun probe(url: String, headers: String): Long? {
        val c = Http.open(url, JSONObject(headers).put("Range", "bytes=0-0").toString())
        val length = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
        c.disconnect()
        return length
    }

    private fun fetch(job: Download, url: String, headers: String, length: Long?, progress: (Int, Long) -> Unit): File {
        val size = CHUNK
        val count = if (length == null) 1 else ((length + size - 1) / size).toInt()
        val work = Downloads.work(this, job.uid)
        work.mkdirs()
        val state = File(work, "state")
        val part = Downloads.part(job)
        part.parentFile?.mkdirs()
        if (length == null || part.length() != length || state.length() != count * 8L) {
            state.delete()
            part.delete()
        }
        RandomAccessFile(part, "rw").use { file -> RandomAccessFile(state, "rw").use { marks ->
            if (length != null) file.setLength(length)
            marks.setLength(count * 8L)
            val done = LongArray(count) { marks.readLong() }
            val got = AtomicLong(done.sum())
            val report = meter(progress) { (if (length != null) got.get() * 100 / length else -1L) to got.get() }
            report()
            parallel(job, 0 until count) { i, dead ->
                val from = i * size
                val total = if (length == null) Long.MAX_VALUE else minOf(size, length - from)
                if (done[i] >= total) return@parallel
                if (length == null) {
                    got.set(0)
                    done[i] = 0
                    file.setLength(0)
                }
                val c = Http.open(url, if (length == null) headers
                    else JSONObject(headers).put("Range", "bytes=${from + done[i]}-${from + total - 1}").toString())
                if (length != null && c.responseCode != 206) error("Server refused resume")
                c.inputStream.use { input ->
                    val buffer = ByteArray(1 shl 17)
                    val mark = ByteBuffer.allocate(8)
                    var end = false
                    while (!end) {
                        val room = minOf(buffer.size.toLong(), total - done[i]).toInt()
                        var filled = 0
                        while (filled < room) {
                            check(job.stop == null && dead.get() == null)
                            val n = input.read(buffer, filled, room - filled)
                            if (n < 0) break
                            filled += n
                            Config.throttle(n)
                        }
                        end = filled < room || room == 0
                        val data = ByteBuffer.wrap(buffer, 0, filled)
                        var position = from + done[i]
                        while (data.hasRemaining()) position += file.channel.write(data, position)
                        done[i] += filled.toLong()
                        mark.clear()
                        mark.putLong(0, done[i])
                        marks.channel.write(mark, i * 8L)
                        got.addAndGet(filled.toLong())
                        report()
                    }
                }
                val expected = if (length == null) c.contentLengthLong else total
                if (done[i] < expected) error("Connection dropped")
            }
        } }
        return part
    }

    private fun stream(job: Download, input: InputStream, total: Long, part: File, progress: (Int, Long) -> Unit) {
        File(Downloads.work(this, job.uid), "state").delete()
        part.parentFile?.mkdirs()
        var got = 0L
        val report = meter(progress) { (if (total > 0) got * 100 / total else -1L) to got }
        report()
        FileOutputStream(part).use { out ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                check(job.stop == null)
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                got += n
                Config.throttle(n)
                report()
            }
        }
        if (got < total) error("Connection dropped")
    }

    private fun saveAny(job: Download, progress: (Int, Long) -> Unit): File {
        val url = job.spec.getString("url")
        val headers = job.spec.getString("headers")
        val total = job.spec.optLong("total")
        val source = Downloads.live.remove(job.uid)
        val part = Downloads.part(job)
        try {
            var done = false
            if (total > 0 && url.isNotEmpty() && runCatching { probe(url, headers) }.getOrNull() == total) {
                val result = runCatching { fetch(job, url, headers, total, progress) }
                done = result.isSuccess
                if (!done && (source == null || job.stop != null)) result.getOrThrow()
            }
            if (!done) {
                if (source != null) stream(job, source.body, total, part, progress)
                else {
                    check(url.isNotEmpty()) { "Link expired, download it again" }
                    val c = Http.open(url, headers)
                    val length = c.contentLengthLong
                    val page = c.contentType?.startsWith("text/html") == true && !job.spec.optString("mime").startsWith("text/html")
                    check(!page && (total <= 0 || length < 0 || length == total)) { "Link expired, download it again" }
                    c.inputStream.use { stream(job, it, if (length > 0) length else total, part, progress) }
                }
            }
        } finally { source?.close() }
        val extension = job.name.substringAfterLast('.', "")
        return publish(job, part, extension, job.name.removeSuffix(".$extension"))
    }

    private fun saveFile(job: Download, progress: (Int, Long) -> Unit): List<File> {
        if (job.spec.optBoolean("file")) return listOf(saveAny(job, progress))
        val url = job.spec.getString("url")
        val headers = job.spec.getString("headers")
        val length = probe(url, headers)
        check(length != 0L) { "Empty file" }
        if (length != null) job.spec.put("total", length)
        val work = Downloads.work(this, job.uid)
        File(work, "f").deleteRecursively()
        val part = fetch(job, url, headers, length, progress)
        val size = CHUNK
        val audio = job.spec.optString("audio")
        val webm = job.spec.optString("ext") == "webm" || url.substringBefore('?').endsWith(".webm") || url.contains("mime=video%2Fwebm")
        val extension = if (webm) "webm" else "mp4"
        if (audio.isEmpty()) return listOf(publish(job, part, extension))
        fun range(from: Long, to: Long) = JSONObject(headers).put("Range", "bytes=$from-$to").toString()
        val info = Http.open(audio, range(0, 0))
        val total = info.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: error("Audio size unknown")
        info.disconnect()
        val sound = File(work, "a.m4a")
        sound.outputStream().use { out ->
            var from = 0L
            while (from < total) {
                check(job.stop == null)
                val chunk = Http.bytes(audio, range(from, minOf(from + size, total) - 1)) { if (it > 0) Config.throttle(it) }
                if (chunk.isEmpty()) error("Connection dropped")
                out.write(chunk)
                from += chunk.size
            }
        }
        val muxed = File(part.path + ".mux")
        muxed.delete()
        job.status = "Converting"
        val converted = runCatching {
            remux(job, listOf(part, sound), muxed, progress,
                if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }
        check(job.stop == null)
        if (converted.isFailure) {
            muxed.delete()
            job.spec.put("note", "Merge failed, saved separately")
            val track = sound.copyTo(target(job, "${job.name} audio", if (webm) "webm" else "m4a"), true)
            return listOf(publish(job, part, extension), track)
        }
        val saved = publish(job, muxed, extension)
        part.delete()
        return listOf(saved)
    }

    private fun one(job: Download, p: Piece, out: File, headers: String, dead: AtomicReference<Throwable?>, add: (Int) -> Unit) {
        val temp = File(out.path + ".part")
        val c = Http.open(p.url, headers)
        c.inputStream.use { input -> FileOutputStream(temp).use { output ->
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
        if (temp.length() < c.contentLengthLong) error("Connection dropped")
        check(temp.renameTo(out))
    }

    private fun track(job: Download, url: String, tag: String, base: Long, progress: (Int, Long) -> Unit): File {
        val dir = Downloads.work(this, job.uid)
        listOf("mp4", "ts").map { File(dir, "$tag.$it") }.firstOrNull { it.exists() }?.let { return it }
        val headers = job.spec.getString("headers")
        val (head, segments) = Hls.segments(url, Http.text(url, headers))
        val pieces = listOfNotNull(head?.let { Piece(it) }) + segments.map { Piece(it.url, it.key, it.iv) }
        check(pieces.isNotEmpty()) { "Empty playlist" }
        val parts = File(dir, tag).apply { mkdirs() }
        val temp = File(dir, "$tag.tmp")
        val log = File(dir, "$tag.log")
        val saved = runCatching { log.readText().split(' ').map { it.toLong() } }.getOrNull()
            ?.takeIf { it.size == 2 && it[1] <= temp.length() }
        val next = AtomicInteger(saved?.get(0)?.toInt() ?: 0)
        var size = saved?.get(1) ?: 0L
        val got = AtomicLong(size + (next.get() until pieces.size).sumOf { File(parts, "$it").length() })
        val done = AtomicInteger(next.get())
        val report = meter(progress) { done.get() * 100L / pieces.size to base + got.get() }
        val keys = HashMap<String, ByteArray>()
        val lock = Any()
        RandomAccessFile(temp, "rw").use { out ->
            fun join() = synchronized(lock) {
                while (next.get() < pieces.size) {
                    val file = File(parts, "${next.get()}")
                    if (!file.exists()) break
                    val p = pieces[next.get()]
                    out.setLength(size)
                    out.seek(size)
                    val key = p.key
                    if (key == null) file.inputStream().use { input ->
                        val source = input.channel
                        var at = 0L
                        while (at < source.size()) at += source.transferTo(at, source.size() - at, out.channel)
                    } else {
                        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                        val secret = keys.getOrPut(key) { Http.bytes(key, headers) }
                        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(p.iv))
                        out.write(cipher.doFinal(file.readBytes()))
                    }
                    size = out.filePointer
                    val fresh = File(dir, "$tag.log.new")
                    fresh.writeText("${next.incrementAndGet()} $size")
                    check(fresh.renameTo(log))
                    file.delete()
                }
            }
            report()
            parallel(job, next.get() until pieces.size) { i, dead ->
                val file = File(parts, "$i")
                val have = synchronized(lock) { i < next.get() || file.exists() }
                if (!have) {
                    one(job, pieces[i], file, headers, dead) { got.addAndGet(it.toLong()); report() }
                    done.incrementAndGet()
                }
                join()
            }
            join()
            check(next.get() == pieces.size) { "Merge incomplete" }
        }
        val result = File(dir, "$tag.${if (head != null) "mp4" else "ts"}")
        check(temp.renameTo(result))
        log.delete()
        parts.deleteRecursively()
        return result
    }

    private fun saveHls(job: Download, progress: (Int, Long) -> Unit): List<File> {
        val video = track(job, job.spec.getString("url"), "v", 0L, progress)
        val audio = job.spec.optString("audio").takeIf { it.isNotEmpty() }?.let { track(job, it, "a", video.length(), progress) }
        val inputs = listOfNotNull(video, audio)
        val muxed = Downloads.part(job)
        muxed.parentFile?.mkdirs()
        muxed.delete()
        job.status = "Converting"
        progress(0, inputs.sumOf { it.length() })
        val converted = runCatching { remux(job, inputs, muxed, progress) }
        check(job.stop == null)
        if (converted.isSuccess) return listOf(publish(job, muxed, "mp4"))
        muxed.delete()
        return inputs.mapIndexed { i, f ->
            f.copyTo(target(job, if (i == 0) job.name else "${job.name} audio", f.extension), true, 1 shl 20)
        }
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

    private fun target(job: Download, name: String, ext: String): File {
        val dir = Downloads.dir(job)
        val clean = name.replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").take(80)
        val tail = if (ext.isEmpty()) "" else ".$ext"
        var file = File(dir, "$clean$tail")
        var n = 1
        while (file.exists()) file = File(dir, "$clean (${n++})$tail")
        return file
    }

    private fun publish(job: Download, part: File, ext: String, name: String = job.name): File = synchronized(Downloads) {
        val out = target(job, name, ext)
        check(part.renameTo(out)) { "Save failed" }
        out
    }

    private fun remux(job: Download, inputs: List<File>, out: File, progress: (Int, Long) -> Unit, format: Int = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) {
        val sources = mutableListOf<MediaExtractor>()
        var muxer: MediaMuxer? = null
        var stream: FileOutputStream? = null
        val total = inputs.sumOf { it.length() }.coerceAtLeast(1)
        var written = 0L
        try {
            val formats = inputs.map { file ->
                val source = MediaExtractor().also { sources.add(it); it.setDataSource(file.path) }
                (0 until source.trackCount).map { it to source.getTrackFormat(it) }.filter { (_, f) ->
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
                    mime.startsWith("video/") || mime.startsWith("audio/")
                }.onEach { (i, _) -> source.selectTrack(i) }.toMap()
            }
            val mimes = formats.flatMap { map -> map.values.map { it.getString(MediaFormat.KEY_MIME) } }
            val own = format == MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 && (MediaFormat.MIMETYPE_VIDEO_VP9 in mimes ||
                Build.VERSION.SDK_INT < 34 && MediaFormat.MIMETYPE_VIDEO_AV1 in mimes)
            val media3 = if (own) Mp4Muxer.Builder(FileOutputStream(out).also { stream = it }).build() else null
            if (!own) muxer = MediaMuxer(out.path, format)
            val tracks = formats.map { map ->
                map.mapValues { (_, f) ->
                    if (media3 != null && f.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_VP9 && !f.containsKey("csd-0"))
                        f.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(1, 1, 0, 2, 1, 50, 3, 1, 8, 4, 1, 1)))
                    media3?.addTrack(MediaFormatUtil.createFormatFromMediaFormat(f)) ?: muxer!!.addTrack(f)
                }
            }
            muxer?.start()
            val buffer = ByteBuffer.allocateDirect(8 shl 20)
            val info = MediaCodec.BufferInfo()
            val active = sources.zip(tracks).toMutableList()
            while (active.isNotEmpty()) {
                val next = active.minBy { it.first.sampleTime }
                val (source, map) = next
                buffer.clear()
                val n = source.readSampleData(buffer, 0)
                if (n < 0) {
                    active.remove(next)
                    continue
                }
                val flags = if (source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                val track = map.getValue(source.sampleTrackIndex)
                if (media3 != null) {
                    buffer.position(0)
                    buffer.limit(n)
                    media3.writeSampleData(track, buffer, androidx.media3.muxer.BufferInfo(source.sampleTime, n, flags))
                } else {
                    info.set(0, n, source.sampleTime, flags)
                    muxer!!.writeSampleData(track, buffer, info)
                }
                if (job.stop != null) error("Cancelled")
                written += n
                val percent = (written * 100 / total).toInt().coerceAtMost(99)
                if (percent != job.percent) progress(percent, job.bytes)
                source.advance()
            }
            muxer?.stop()
            media3?.close()
        } finally {
            sources.forEach { it.release() }
            muxer?.release()
            stream?.close()
        }
    }
}
