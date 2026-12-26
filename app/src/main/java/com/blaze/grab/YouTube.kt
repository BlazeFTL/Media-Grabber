package com.blazeftl.grabber

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

object YouTube {
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    private val headers = JSONObject().put("User-Agent", AGENT).toString()
    private val link = Regex("^https?://((www|m|music)\\.)?(youtube\\.com/(watch\\?|shorts/|live/)|youtu\\.be/).*")
    private val site = Regex("^https?://([^/]+\\.)?(youtube\\.com|youtu\\.be)/.*")
    private val main = Handler(Looper.getMainLooper())
    private val busy = ConcurrentHashMap.newKeySet<String>()

    init {
        NewPipe.init(object : org.schabi.newpipe.extractor.downloader.Downloader() {
            override fun execute(request: Request): Response {
                val c = URL(request.url()).openConnection() as HttpURLConnection
                c.connectTimeout = 10000
                c.readTimeout = 20000
                c.requestMethod = request.httpMethod()
                c.setRequestProperty("User-Agent", AGENT)
                request.headers().forEach { (name, values) ->
                    values.forEachIndexed { i, v -> if (i == 0) c.setRequestProperty(name, v) else c.addRequestProperty(name, v) }
                }
                request.dataToSend()?.let { data -> c.doOutput = true; c.outputStream.use { it.write(data) } }
                val code = c.responseCode
                val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                return Response(code, c.responseMessage, c.headerFields.filterKeys { it != null }, body, c.url.toString())
            }
        })
    }

    fun owns(page: String) = site.matches(page)

    private fun usable(v: VideoStream) = v.isUrl && v.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP

    private fun height(v: VideoStream) = v.resolution.substringBefore('p').toIntOrNull() ?: 0

    fun load(page: String) {
        if (!link.matches(page) || Detector.videos.any { it.page == page } || !busy.add(page)) return
        thread {
            runCatching {
                val info = StreamInfo.getInfo(ServiceList.YouTube, page)
                val thumb = info.thumbnails.lastOrNull()?.url ?: ""
                val preview = info.videoStreams.firstOrNull { usable(it) }?.content ?: ""
                fun length(n: Long?) = (n ?: 0L).coerceAtLeast(0L)
                fun sound(format: MediaFormat) = info.audioStreams.filter {
                    it.isUrl && it.format == format && (it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL)
                }.maxByOrNull { it.averageBitrate }
                fun video(v: VideoStream, audio: AudioStream?) = Video(v.content, audio?.content, page, headers, height(v),
                    length(v.itagItem?.contentLength) + length(audio?.itagItem?.contentLength), false, thumb, preview,
                    if (v.width > 0) "${v.width}×${v.height}" else "", info.duration.toInt())
                fun split(format: MediaFormat, audio: AudioStream?, codec: (String) -> Boolean) =
                    if (audio == null) emptyList() else info.videoOnlyStreams
                        .filter { usable(it) && it.format == format && codec(it.codec ?: "") }
                        .map { video(it, audio) }
                val avc = split(MediaFormat.MPEG_4, sound(MediaFormat.M4A)) { it.startsWith("avc1") }
                val whole = info.videoStreams.filter { usable(it) && it.format == MediaFormat.MPEG_4 }.map { video(it, null) }
                val vp9 = split(MediaFormat.WEBM, sound(MediaFormat.WEBMA_OPUS)) { it == "vp9" || it.startsWith("vp09.00") }
                val list = (avc + whole + vp9).distinctBy { it.height }
                main.post {
                    Detector.videos.removeAll { it.page == page }
                    Detector.videos.addAll(0, list)
                }
            }.onFailure { Log.e("GrabYouTube", "extract failed", it) }
            busy.remove(page)
        }
    }
}
