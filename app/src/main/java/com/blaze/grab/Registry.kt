package com.blazeftl.grabber

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.*
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

object Registry {
    fun bytes(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 60000
        c.setRequestProperty("User-Agent", "MediaGrabber")
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    fun text(url: String) = String(bytes(url))
}

object PyPi {
    private fun json(path: String) = JSONObject(Registry.text("https://pypi.org/pypi/$path/json"))

    private fun release(nightly: Boolean): JSONObject {
        if (!nightly) return json("yt-dlp")
        val feed = Registry.text("https://pypi.org/rss/project/yt-dlp/releases.xml")
        val version = Regex("<title>(\\d[\\w.]*)</title>").find(feed)?.groupValues?.get(1) ?: error("No release found")
        return json("yt-dlp/$version")
    }

    private fun wheel(release: JSONObject): ByteArray {
        val urls = release.getJSONArray("urls")
        val file = (0 until urls.length()).map { urls.getJSONObject(it) }.first { it.getString("filename").endsWith(".whl") }
        val data = Registry.bytes(file.getString("url"))
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        check(hash == file.getJSONObject("digests").getString("sha256")) { "Checksum mismatch" }
        return data
    }

    private fun copy(wheel: ByteArray, root: String, zip: ZipOutputStream) = ZipInputStream(wheel.inputStream()).use { input ->
        generateSequence { input.nextEntry }.filter { it.name.startsWith(root) && !it.isDirectory }.forEach { entry ->
            val data = input.readBytes()
            fun add(name: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            add(entry.name)
            if (entry.name == "yt_dlp/__main__.py") add("__main__.py")
        }
    }

    fun install(c: Context, nightly: Boolean, installed: String): String {
        val release = release(nightly)
        val info = release.getJSONObject("info")
        val version = info.getString("version")
        if (version == installed) return version
        val needs = info.getJSONArray("requires_dist")
        val solver = (0 until needs.length()).firstNotNullOfOrNull {
            Regex("^yt-dlp-ejs==([\\w.]+)").find(needs.getString(it))?.groupValues?.get(1)
        } ?: error("yt-dlp-ejs version not found")
        val binary = File(c.noBackupFilesDir, "${YoutubeDL.baseName}/${YoutubeDL.ytdlpDirName}/${YoutubeDL.ytdlpBin}")
        val fresh = File(binary.path + ".new")
        val old = File(binary.path + ".old")
        ZipOutputStream(fresh.outputStream().buffered()).use { zip ->
            copy(wheel(release), "yt_dlp/", zip)
            copy(wheel(json("yt-dlp-ejs/$solver")), "yt_dlp_ejs/", zip)
        }
        old.delete()
        binary.renameTo(old)
        try {
            check(fresh.renameTo(binary)) { "Install failed" }
            val request = YoutubeDLRequest(emptyList<String>()).apply { addOption("--version") }
            YoutubeDL.getInstance().execute(request, null, false, null)
        } catch (e: Exception) {
            binary.delete()
            old.renameTo(binary)
            throw e
        }
        old.delete()
        return version
    }
}

object NewPipeCheck {
    private const val STABLE = "https://jitpack.io/api/builds/com.github.TeamNewPipe/NewPipeExtractor"
    private const val NIGHTLY = "https://central.sonatype.com/repository/maven-snapshots/net/newpipe/extractor/maven-metadata.xml"
    private const val DAY = 86_400_000L
    private val main = Handler(Looper.getMainLooper())
    private val latest = mutableStateMapOf<Int, String>()
    private var status by mutableStateOf("")
    private var checking = false

    private fun prefs(c: Context) = c.getSharedPreferences("newpipe", Context.MODE_PRIVATE)

    fun start(c: Context) {
        val p = prefs(c)
        for (channel in 0..1) latest[channel] = p.getString("latest$channel", "").orEmpty()
        if (System.currentTimeMillis() - p.getLong("checked", 0L) >= Config["check"] * DAY) check(c)
    }

    fun text(): String {
        val found = latest[Config["npchannel"]].orEmpty()
        val mine = BuildConfig.NEWPIPE.removeSuffix("-SNAPSHOT")
        return status.ifEmpty {
            when (found) {
                "" -> "Installed $mine"
                BuildConfig.NEWPIPE -> "Up to date · $mine"
                else -> "${found.removeSuffix("-SNAPSHOT")} available, needs new build · installed $mine"
            }
        }
    }

    private fun stable(): String {
        val root = JSONObject(Registry.text(STABLE))
        val group = root.getJSONObject(root.keys().next())
        val builds = group.getJSONObject(group.keys().next())
        val tag = Regex("v\\d+\\.\\d+\\.\\d+")
        return builds.keys().asSequence().filter { tag.matches(it) && builds.getString(it) == "ok" }
            .maxByOrNull { v -> v.drop(1).split('.').fold(0L) { n, part -> n * 1000 + part.toLong() } }
            ?: error("No release found")
    }

    private fun nightly() = Regex("<version>([0-9a-f]+-SNAPSHOT)</version>").findAll(Registry.text(NIGHTLY))
        .lastOrNull()?.groupValues?.get(1) ?: error("No snapshot found")

    fun check(c: Context) {
        if (checking) return
        checking = true
        status = "Checking…"
        val app = c.applicationContext
        val channel = Config["npchannel"]
        thread {
            val result = runCatching { if (channel == 1) nightly() else stable() }
                .onFailure { Log.e("GrabNewPipe", "check failed", it) }
            main.post {
                checking = false
                status = result.exceptionOrNull()?.let { "Check failed: ${it.message?.take(120)}" }.orEmpty()
                result.getOrNull()?.let {
                    latest[channel] = it
                    prefs(app).edit().putString("latest$channel", it).putLong("checked", System.currentTimeMillis()).apply()
                }
            }
        }
    }
}
