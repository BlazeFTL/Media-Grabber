package com.blaze.grab

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
    var judge: Runnable? = null
    var loaded = true
    var probe = ""
}
class Popup(val url: String, val from: String, val tab: Tab?, val done: (Boolean) -> Unit)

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
    private var scripted = ""
    private var uboExt: WebExtension? = null
    private val main = Handler(Looper.getMainLooper())

    fun start(c: Context) {
        if (::runtime.isInitialized) return
        runtime = GeckoRuntime.create(c.applicationContext)
        val ext = runtime.webExtensionController
        ext.ensureBuiltIn("resource://android/assets/ubo/", "uBlock0@raymondhill.net")
            .accept({ e -> uboExt = e; ubo = e?.metaData?.optionsPageUrl; tabs.forEach { attach(it) } }, { uboError = it?.message ?: "failed to load" })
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

    private fun show(url: String, from: String, tab: Tab? = null, done: (Boolean) -> Unit) {
        if (popup != null || host(from) in muted) return done(false)
        popup = Popup(url, from, tab) { ok -> if (ok) allowed = url; popup = null; done(ok) }
    }

    private fun attach(t: Tab) {
        val e = uboExt ?: return
        t.session.webExtensionController.setTabDelegate(e, object : WebExtension.SessionTabDelegate {
            override fun onCloseTab(source: WebExtension?, session: GeckoSession): GeckoResult<AllowOrDeny> {
                main.post { close(t) }
                return GeckoResult.allow()
            }
            override fun onUpdateTab(extension: WebExtension, session: GeckoSession, details: WebExtension.UpdateTabDetails): GeckoResult<AllowOrDeny> {
                if (t != current && details.url?.contains("document-blocked.html") == true) {
                    main.post { close(t) }
                    return GeckoResult.deny()
                }
                return GeckoResult.allow()
            }
        })
    }

    fun mute() { popup?.let { muted += host(it.from); it.done(false) } }

    private fun watch(t: Tab, opener: String, allow: () -> Unit) {
        val judge = Runnable {
            if (t in tabs && t != current) {
                t.judge = null
                if (!t.loaded || t.url.isEmpty() || t.url.startsWith("moz-extension:")) close(t)
                else show(t.url, opener, t) { if (it) allow() else close(t) }
            }
        }
        t.judge = judge
        main.postDelayed(judge, 8000)
    }

    private fun reschedule(t: Tab, delay: Long) {
        t.judge?.let { main.removeCallbacks(it); main.postDelayed(it, delay) }
    }

    fun newTab(open: Boolean = true, front: Boolean = true): Tab {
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
                if (request.target == NavigationDelegate.TARGET_WINDOW_NEW) return null
                val hijack = t == current && !request.hasUserGesture && !request.isDirectNavigation && !request.isRedirect &&
                    t.url.isNotEmpty() && host(request.uri) != host(t.url)
                if (!hijack || request.uri == allowed) return null
                val target = request.uri
                val opener = t.url
                if (host(opener) !in muted && tabs.none { it.probe == target }) main.post {
                    val test = newTab(front = false)
                    test.probe = target
                    watch(test, opener) { close(test); select(t); allowed = target; t.session.loadUri(target) }
                    test.session.loadUri(target)
                }
                return GeckoResult.deny()
            }
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val child = newTab(open = false, front = false)
                if (t.url.startsWith("moz-extension:") || (uri != scripted && host(uri) == host(t.url))) select(child)
                else watch(child, t.url) { select(child) }
                return GeckoResult.fromValue(child.session)
            }
        }
        s.promptDelegate = object : PromptDelegate {
            override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptDelegate.PromptResponse>? {
                scripted = prompt.targetUri ?: ""
                return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))
            }
        }
        s.contentDelegate = object : ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) { t.title = title ?: t.url }
            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) { fullscreen = fullScreen }
            override fun onCloseRequest(session: GeckoSession) { close(t) }
        }
        s.progressDelegate = object : ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) { t.progress = progress }
            override fun onPageStart(session: GeckoSession, url: String) { reschedule(t, 8000) }
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                t.loaded = success
                reschedule(t, if (t.url.isEmpty()) 5000 else 1500)
            }
        }
        if (open) s.open(runtime)
        tabs.add(t)
        attach(t)
        if (front) select(t)
        return t
    }

    fun select(t: Tab) {
        val ext = runtime.webExtensionController
        current?.session?.takeIf { it.isOpen }?.let { ext.setTabActive(it, false) }
        current = t
        if (t.session.isOpen) ext.setTabActive(t.session, true)
    }

    fun close(t: Tab) {
        if (!tabs.remove(t)) return
        if (popup?.tab == t) popup = null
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
