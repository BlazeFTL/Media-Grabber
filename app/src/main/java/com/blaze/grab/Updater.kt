package com.blazeftl.grabber

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import kotlin.concurrent.thread

object Updater {
    class Release(val version: String, val notes: String, val apk: String)

    private const val API = "https://api.github.com/repos/BlazeFTL/Media-Grabber/releases/latest"
    private const val DAY = 86_400_000L
    private val headers = JSONObject().put("User-Agent", "MediaGrabber").toString()
    private val main = Handler(Looper.getMainLooper())
    private var prefs: SharedPreferences? = null
    private var checking = false

    var release by mutableStateOf<Release?>(null)
        private set
    var popup by mutableStateOf(false)
    var status by mutableStateOf("")
    var percent by mutableIntStateOf(-1)
        private set
    var current = ""
        private set

    fun start(c: Context) {
        val p = c.getSharedPreferences("update", Context.MODE_PRIVATE)
        prefs = p
        current = c.packageManager.getPackageInfo(c.packageName, 0).versionName.orEmpty()
        release = Release(p.getString("version", "").orEmpty(), p.getString("notes", "").orEmpty(), p.getString("apk", "").orEmpty())
            .takeIf { it.apk.isNotEmpty() && newer(it.version) }
        if (System.currentTimeMillis() - p.getLong("checked", 0L) >= Config["check"] * DAY) check(false) else offer(false)
    }

    private fun newer(version: String): Boolean {
        val a = version.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    private fun offer(manual: Boolean) {
        val r = release ?: return
        val p = prefs ?: return
        popup = manual || p.getString("ignored", "") != r.version || System.currentTimeMillis() >= p.getLong("until", 0L)
    }

    fun check(manual: Boolean) {
        if (checking) return
        checking = true
        status = "Checking…"
        thread {
            val result = runCatching {
                val root = JSONObject(Http.text(API, headers))
                val assets = root.getJSONArray("assets")
                val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .firstOrNull { it.getString("name").endsWith("-${BuildConfig.ABI}.apk") }?.getString("browser_download_url").orEmpty()
                val notes = if (root.isNull("body")) "" else root.getString("body")
                Release(root.getString("tag_name").removePrefix("v"),
                    notes.substringBefore("## Changed files").replace(Regex("(?m)^#+ *|\\*\\*"), "").trim(), apk)
            }
            main.post {
                checking = false
                result.onSuccess { r ->
                    prefs?.edit()?.putLong("checked", System.currentTimeMillis())?.putString("version", r.version)
                        ?.putString("notes", r.notes)?.putString("apk", r.apk)?.apply()
                    release = r.takeIf { it.apk.isNotEmpty() && newer(it.version) }
                    status = if (release == null) "Up to date" else ""
                    offer(manual)
                }.onFailure {
                    status = if (it.message == "HTTP 404") "No releases yet" else "Check failed"
                    if (!manual) offer(false)
                }
            }
        }
    }

    private fun snooze(until: Long, note: String) {
        val r = release ?: return
        prefs?.edit()?.putString("ignored", r.version)?.putLong("until", until)?.apply()
        popup = false
        status = note
    }

    fun ignore(days: Int) = snooze(System.currentTimeMillis() + days * DAY, "Ignored for $days days")

    fun never() = snooze(Long.MAX_VALUE, "No reminders for this version")

    fun install(c: Context) {
        val r = release ?: return
        if (percent >= 0) return
        val app = c.applicationContext
        percent = 0
        status = "Downloading…"
        thread {
            val installer = app.packageManager.packageInstaller
            var id = -1
            runCatching {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    val link = Http.open(r.apk, headers)
                    val length = link.contentLengthLong
                    var total = 0L
                    link.inputStream.use { input ->
                        session.openWrite("base.apk", 0, length.coerceAtLeast(-1L)).use { out ->
                            val buffer = ByteArray(1 shl 17)
                            var shown = 0
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                total += n
                                val now = if (length > 0) (total * 100 / length).toInt() else 0
                                if (now != shown) {
                                    shown = now
                                    main.post { percent = now }
                                }
                            }
                            session.fsync(out)
                        }
                    }
                    if (length > 0 && total != length) error("Connection dropped")
                    val result = PendingIntent.getBroadcast(app, id, Intent(app, InstallReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    session.commit(result.intentSender)
                }
            }.onSuccess { main.post { percent = -1; status = "Confirm installation" } }
                .onFailure { e ->
                    if (id >= 0) runCatching { installer.abandonSession(id) }
                    main.post { percent = -1; status = "Update failed: ${e.message?.take(120)}" }
                }
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(c: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                ?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Updater.status = "Update failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}"
        }
    }
}

@Composable
fun IgnoreButton() {
    var open by remember { mutableStateOf(false) }
    Row {
        TextButton({ Updater.never() }) { Text("Never remind") }
        Box {
            TextButton({ open = true }) { Text("Ignore") }
            DropdownMenu(open, { open = false }) {
                listOf(7, 15, 30).forEach { days ->
                    DropdownMenuItem(text = { Text("$days days") }, onClick = { open = false; Updater.ignore(days) })
                }
            }
        }
    }
}

@Composable
fun UpdateDialog() {
    val context = LocalContext.current
    val release = Updater.release ?: return
    if (!Updater.popup) return
    AlertDialog(
        onDismissRequest = { Updater.popup = false },
        icon = { Icon(Icons.Rounded.SystemUpdate, null) },
        title = { Text("Update available") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text("${Updater.current} → ${release.version}", style = MaterialTheme.typography.titleMedium)
                if (Updater.status.isNotEmpty()) Text(Updater.status, color = MaterialTheme.colorScheme.primary)
                if (Updater.percent >= 0) LinearProgressIndicator(progress = { Updater.percent / 100f }, modifier = Modifier.fillMaxWidth())
                Text(release.notes)
            }
        },
        confirmButton = { AccentButton({ Updater.install(context) }, enabled = Updater.percent < 0) { Text("Update") } },
        dismissButton = { IgnoreButton() })
}
