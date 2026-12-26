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
import kotlin.math.abs

data class Video(val url: String, val audio: String?, val page: String, val headers: String, val height: Int, val bytes: Long, val hls: Boolean, val thumb: String = "", val preview: String = "",
    val res: String = "", val seconds: Int = 0, val silent: Boolean = false, val ext: String = "", val codec: String = "")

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

data class Sub(val url: String, val page: String, val headers: String, val lang: String)

object Detector {
    val videos = mutableStateListOf<Video>()
    val sounds = mutableStateListOf<Video>()
    val subs = mutableStateListOf<Sub>()
    private val probes = Executors.newFixedThreadPool(3)
    private val variants = ConcurrentHashMap.newKeySet<String>()
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())
    private fun path(url: String) = url.substringBefore('?')

    private val tracking = Regex("utm_\\w+|igsh|igshid|img_index|fbclid|mibextid|rdid|share_url|sfnsn|ref|s|t|si|feature|__cft__.*|__tn__")

    private fun key(url: String): String {
        val plain = url.substringBefore('#')
        val query = plain.substringAfter('?', "").split('&')
            .filter { it.isNotEmpty() && !tracking.matches(it.substringBefore('=')) }.joinToString("&")
        return plain.substringBefore('?').substringAfter("://").removePrefix("www.").removePrefix("m.")
            .replace("/reels/", "/reel/").removeSuffix("/") + "?" + query
    }

    fun same(a: String, b: String) = a == b || key(a) == key(b)

    fun found(url: String, page: String, headers: String, hls: Boolean, size: Long) {
        if (YouTube.owns(page) || page in Facebook.done) return
        pool.execute { runCatching {
            if (hls) inspect(url, page, headers) else put(Video(url, null, page, headers, 0, size, false))
        } }
    }

    fun subtitle(s: Sub) = main.post {
        if (s.lang.isNotEmpty()) subs.removeAll { path(it.url) == path(s.url) && it.lang.isEmpty() }
        if (subs.none { path(it.url) == path(s.url) }) subs.add(0, s)
        if (subs.size > 60) subs.removeAt(subs.lastIndex)
    }

    private fun put(v: Video) = main.post {
        val key = path(v.url)
        if (key in variants || sounds.any { path(it.url) == key }) return@post
        val i = videos.indexOfFirst { path(it.url) == key }
        if (i >= 0) {
            val old = videos[i]
                val keep = old.headers.contains("\"cookie\"", true) && !v.headers.contains("\"cookie\"", true)
                if (old.thumb.isEmpty()) videos[i] = if (keep) old.copy(page = v.page) else old.copy(url = v.url, page = v.page, headers = v.headers)
            return@post
        }
        videos.add(0, v)
        if (videos.size > 60) videos.removeAt(videos.lastIndex)
        probe(v)
    }

    fun probe(v: Video) {
        if (v.hls || v.seconds > 0) return
        probes.execute {
            val key = path(v.url)
            var bytes = v.bytes
            if (bytes <= 0) bytes = runCatching {
                val c = Http.open(v.url, JSONObject(v.headers).put("Range", "bytes=0-0").toString())
                val length = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: c.contentLengthLong
                c.disconnect()
                length
            }.getOrDefault(0L).coerceAtLeast(0L)
            var info = v.copy(bytes = bytes)
            var sound = false
            runCatching {
                MediaMetadataRetriever().use { r ->
                    r.setDataSource(v.url, headers(v))
                    fun number(field: Int) = r.extractMetadata(field)?.toLongOrNull() ?: 0L
                    var w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
                    var h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                    if (number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180L != 0L) w = h.also { h = w }
                    val audible = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
                    sound = audible && r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == null
                    val seconds = ((number(MediaMetadataRetriever.METADATA_KEY_DURATION) + 500) / 1000).toInt()
                    val sized = w > 0 && h > 0
                    info = info.copy(seconds = seconds, silent = !audible,
                        res = if (sized) "${w}×${h}" else info.res, height = if (sized) minOf(w, h) else info.height)
                }
            }
            main.post {
                val i = videos.indexOfFirst { path(it.url) == key }
                if (i < 0) return@post
                if (!sound) {
                    videos[i] = videos[i].copy(bytes = info.bytes, height = info.height, res = info.res,
                        seconds = info.seconds, silent = info.silent)
                    return@post
                }
                videos.removeAt(i)
                sounds.add(0, info)
                if (sounds.size > 60) sounds.removeAt(sounds.lastIndex)
            }
        }
    }

    fun paired(v: Video): Video {
        if (!v.silent || v.audio != null) return v
        val sound = sounds.firstOrNull { it.page == v.page && abs(it.seconds - v.seconds) <= 1 } ?: return v
        return v.copy(audio = sound.url, bytes = v.bytes + sound.bytes)
    }

    private fun inspect(url: String, page: String, headers: String) {
        val text = Http.text(url, headers)
        val lines = Hls.lines(text)
        if (lines.none { it.startsWith("#EXT-X-STREAM-INF") }) {
            val segments = Hls.segments(url, text).second
            if (segments.isEmpty()) return
            if (segments.all { path(it.url).endsWith("vtt", true) }) {
                subtitle(Sub(url, page, headers, ""))
                return
            }
            val sample = segments[segments.size / 2]
            val length = runCatching { Http.open(sample.url, headers, "HEAD").contentLengthLong }.getOrDefault(-1L)
            val total = segments.sumOf { it.seconds }
            val bytes = if (length > 0 && sample.seconds > 0) (length * total / sample.seconds).toLong() else 0L
            val height = Regex("(\\d{3,4})x(\\d{3,4})").find(url)?.destructured?.let { (w, h) -> minOf(w.toInt(), h.toInt()) }
                ?: Regex("(\\d{3,4})p").find(path(url))?.groupValues?.get(1)?.toInt() ?: 0
            put(Video(url, null, page, headers, height, bytes, true, seconds = total.toInt()))
            return
        }
        val audio = lines.filter { it.startsWith("#EXT-X-MEDIA:") && Hls.attr(it, "TYPE") == "AUDIO" && Hls.attr(it, "URI") != null }
            .sortedBy { Hls.attr(it, "DEFAULT") == "YES" }
            .associate { Hls.attr(it, "GROUP-ID") to Hls.resolve(url, Hls.attr(it, "URI")!!) }
        lines.filter { it.startsWith("#EXT-X-MEDIA:") && Hls.attr(it, "TYPE") == "SUBTITLES" }.forEach {
            val link = Hls.resolve(url, Hls.attr(it, "URI") ?: return@forEach)
            variants.add(path(link))
            subtitle(Sub(link, page, headers, Hls.attr(it, "NAME") ?: Hls.attr(it, "LANGUAGE") ?: ""))
        }
        val entries = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") && it + 1 < lines.size }
            .map { lines[it] to Hls.resolve(url, lines[it + 1]) }
        val first = entries.first().second
        val seconds = Hls.segments(first, Http.text(first, headers)).second.sumOf { it.seconds }
        val list = entries.map { (info, link) ->
            val height = Hls.attr(info, "RESOLUTION")?.split('x')?.minOf { it.toInt() } ?: 0
            val rate = (Hls.attr(info, "AVERAGE-BANDWIDTH") ?: Hls.attr(info, "BANDWIDTH"))?.toLong() ?: 0L
            Video(link, audio[Hls.attr(info, "AUDIO")], page, headers, height, (rate * seconds / 8).toLong(), true,
                res = Hls.attr(info, "RESOLUTION")?.replace('x', '×') ?: "", seconds = seconds.toInt())
        }.distinctBy { it.height to it.bytes }
        val paths = entries.map { path(it.second) } + audio.values.map { path(it) }
        variants.addAll(paths)
        main.post {
            videos.removeAll { path(it.url) in paths }
            videos.addAll(0, list)
        }
    }
}

