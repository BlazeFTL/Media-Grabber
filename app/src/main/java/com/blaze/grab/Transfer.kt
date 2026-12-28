package com.blazeftl.grabber

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.widget.Toast
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession.PromptDelegate.FilePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import org.mozilla.geckoview.WebResponse
import java.io.File
import kotlin.concurrent.thread

object Transfer {
    var app: Context? = null
    var launch: ((Intent) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private var pending: Pair<FilePrompt, GeckoResult<PromptResponse>>? = null

    fun pick(prompt: FilePrompt): GeckoResult<PromptResponse> {
        cancel()
        val open = launch ?: return GeckoResult.fromValue(prompt.dismiss())
        val result = GeckoResult<PromptResponse>()
        pending = prompt to result
        val intent = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, prompt.type == FilePrompt.Type.MULTIPLE)
        runCatching { open(intent) }.onFailure { cancel() }
        return result
    }

    private fun cancel() {
        pending?.let { (prompt, result) -> result.complete(prompt.dismiss()) }
        pending = null
    }

    fun picked(c: Context, data: Intent?) {
        val (prompt, result) = pending ?: return
        pending = null
        val clip = data?.clipData
        val uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOfNotNull(data?.data)
        if (uris.isEmpty()) {
            result.complete(prompt.dismiss())
            return
        }
        val context = c.applicationContext
        thread {
            val copies = runCatching { uris.map { copy(context, it) } }.getOrNull()
            main.post {
                if (copies == null) Toast.makeText(context, "Can't read file", Toast.LENGTH_SHORT).show()
                result.complete(when {
                    copies == null -> prompt.dismiss()
                    prompt.type == FilePrompt.Type.MULTIPLE -> prompt.confirm(context, copies.toTypedArray())
                    else -> prompt.confirm(context, copies.first())
                })
            }
        }
    }

    private fun copy(c: Context, uri: Uri): Uri {
        val root = File(c.cacheDir, "uploads")
        root.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.deleteRecursively() }
        val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        val folder = File(root, System.nanoTime().toString()).apply { mkdirs() }
        val file = File(folder, name?.replace('/', '_') ?: "upload")
        c.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(file)
    }

    fun save(response: WebResponse) {
        val context = app ?: return
        val body = response.body ?: return
        val header = response.headers.entries.firstOrNull { it.key.equals("Content-Disposition", true) }?.value
        val name = header?.let { Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)").find(it)?.groupValues?.get(1) }
            ?.let { Uri.decode(it).replace('/', '_') } ?: "ublock-backup-${System.currentTimeMillis()}.txt"
        thread {
            val saved = runCatching {
                val file = File(Config.folder, name).apply { parentFile?.mkdirs() }
                body.use { input -> file.outputStream().use { input.copyTo(it) } }
                file.name
            }
            main.post {
                Toast.makeText(context, saved.fold({ "Saved $it" }, { "Save failed" }), Toast.LENGTH_LONG).show()
            }
        }
    }
}
