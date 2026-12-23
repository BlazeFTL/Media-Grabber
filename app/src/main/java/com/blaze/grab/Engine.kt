package com.blaze.grab

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.*
import org.json.JSONObject
import org.mozilla.geckoview.*
import org.mozilla.geckoview.GeckoSession.*

class Tab(val session: GeckoSession) {
    var url by mutableStateOf("")
    var title by mutableStateOf("New tab")
    var progress by mutableIntStateOf(100)
    var back by mutableStateOf(false)
    var forward by mutableStateOf(false)
}
class Popup(val url: String, val from: String, val done: (Boolean) -> Unit)

object Engine {
    private lateinit var runtime: GeckoRuntime
    val tabs = mutableStateListOf<Tab>()
    var current by mutableStateOf<Tab?>(null)
    private var ubo: String? = null
    private var uboError = "still loading"
    var popup by mutableStateOf<Popup?>(null)
    var fullscreen by mutableStateOf(false)
    private val muted = mutableSetOf<String>()
    private var allowed = ""

    fun start(c: Context) {
        if (::runtime.isInitialized) return
        runtime = GeckoRuntime.create(c.applicationContext)
        val ext = runtime.webExtensionController
        ext.ensureBuiltIn("resource://android/assets/ubo/", "uBlock0@raymondhill.net")
            .accept({ ubo = it?.metaData?.optionsPageUrl }, { uboError = it?.message ?: "failed to load" })
        ext.ensureBuiltIn("resource://android/assets/sniffer/", "sniffer@blaze.grab").accept { e ->
            e?.setMessageDelegate(object : WebExtension.MessageDelegate {
                override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                    val j = message as? JSONObject ?: return null
                    Detector.found(j.getString("url"), j.optString("page"), j.optString("headers", "{}"), j.optBoolean("hls"), j.optLong("size"))
                    return null
                }
            }, "browser")
        }
    }

    private fun host(u: String) = Uri.parse(u).host ?: ""

    private fun show(url: String, from: String, done: (Boolean) -> Unit) {
        if (popup != null || host(from) in muted) return done(false)
        popup = Popup(url, from) { ok -> if (ok) allowed = url; popup = null; done(ok) }
    }

    fun mute() { popup?.let { muted += host(it.from); it.done(false) } }

    fun newTab(open: Boolean = true): Tab {
        val s = GeckoSession()
        val t = Tab(s)
        s.navigationDelegate = object : NavigationDelegate {
            override fun onLocationChange(session: GeckoSession, url: String?, perms: MutableList<PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                t.url = url?.takeIf { it != "about:blank" } ?: ""
            }
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { t.back = canGoBack }
            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) { t.forward = canGoForward }
            override fun onLoadRequest(session: GeckoSession, request: NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
                if (t.url.startsWith("moz-extension:")) return null
                val newWindow = request.target == NavigationDelegate.TARGET_WINDOW_NEW
                val hijack = !request.hasUserGesture && !request.isDirectNavigation && !request.isRedirect &&
                    t.url.isNotEmpty() && host(request.uri) != host(t.url)
                if ((!newWindow && !hijack) || request.uri == allowed) return null
                val result = GeckoResult<AllowOrDeny>()
                show(request.uri, t.url) { result.complete(if (it) AllowOrDeny.ALLOW else AllowOrDeny.DENY) }
                return result
            }
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? =
                GeckoResult.fromValue(newTab(false).session)
        }
        s.promptDelegate = object : PromptDelegate {
            override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptDelegate.PromptResponse>? {
                val result = GeckoResult<PromptDelegate.PromptResponse>()
                show(prompt.targetUri ?: "", t.url) { result.complete(prompt.confirm(if (it) AllowOrDeny.ALLOW else AllowOrDeny.DENY)) }
                return result
            }
        }
        s.contentDelegate = object : ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) { t.title = title ?: t.url }
            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) { fullscreen = fullScreen }
            override fun onCloseRequest(session: GeckoSession) { close(t) }
        }
        s.progressDelegate = object : ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) { t.progress = progress }
        }
        if (open) s.open(runtime)
        tabs.add(t)
        select(t)
        return t
    }

    fun select(t: Tab) {
        val ext = runtime.webExtensionController
        current?.session?.takeIf { it.isOpen }?.let { ext.setTabActive(it, false) }
        current = t
        if (t.session.isOpen) ext.setTabActive(t.session, true)
    }

    fun close(t: Tab) {
        tabs.remove(t)
        if (current == t) { current = null; if (tabs.isEmpty()) newTab() else select(tabs.last()) }
        t.session.close()
    }

    fun openUbo(c: Context) {
        val url = ubo ?: return Toast.makeText(c, "uBlock: $uboError", Toast.LENGTH_LONG).show()
        newTab()
        load(url)
    }

    fun load(input: String) {
        val v = input.trim()
        if (v.isEmpty()) return
        val u = when {
            "://" in v -> v
            "." in v && " " !in v -> "https://$v"
            else -> "https://duckduckgo.com/?q=" + Uri.encode(v)
        }
        current?.let { it.url = u; it.session.loadUri(u) }
    }
}
