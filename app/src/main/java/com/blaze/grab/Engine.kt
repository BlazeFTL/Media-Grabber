package com.blazeftl.grabber

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.*
import org.mozilla.geckoview.GeckoSession.*

class Tab(val session: GeckoSession) {
    val id = ++count
    var pinned by mutableStateOf(false)
    var desktop by mutableStateOf(false)
    var shot by mutableStateOf<Bitmap?>(null)
    var hidden = false
    var url by mutableStateOf("")
    var title by mutableStateOf("New tab")
    var secure by mutableStateOf(false)
    var issuer by mutableStateOf("")
    var progress by mutableIntStateOf(100)
    var loads by mutableIntStateOf(0)
    var back by mutableStateOf(false)
    var forward by mutableStateOf(false)
    var judge: Runnable? = null
    var loaded = true
    var probe = ""
    var pending: String? = null
    var hold = false
    var state = ""
    var temp = false
    var committed = ""
    var opener: Tab? = null
    var action: WebExtension.Action? = null
    var icon by mutableStateOf<Bitmap?>(null)
    var badge by mutableStateOf("")
    private companion object { var count = 0 }
}
class Popup(val url: String, val from: String, val tab: Tab?, val done: (Boolean) -> Unit)

class AppLink(private val intent: Intent, private val fallback: String?, val id: String, val name: String) {
    fun open(c: Context) {
        runCatching { c.startActivity(intent) }.onFailure {
            if (fallback != null) Engine.load(fallback)
            else Toast.makeText(c, "$name is not installed", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private val web = setOf("http", "https", "about", "data", "blob", "file", "content", "moz-extension", "resource",
            "javascript", "view-source", "ws", "wss", "chrome", "jar")

        fun handles(url: String) = ':' in url && url.substringBefore(':').lowercase() !in web

        fun parse(c: Context, url: String): AppLink? = runCatching {
            val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            check(intent.data?.scheme !in listOf("file", "content"))
            val fallback = intent.getStringExtra("browser_fallback_url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            intent.removeExtra("browser_fallback_url")
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.component = null
            intent.selector = null
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
            val pm = c.packageManager
            val pkg = intent.`package` ?: pm.resolveActivity(intent, 0)?.activityInfo?.packageName?.takeIf { it != "android" }
            val label = pkg?.let { p -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrNull() }
            val guess = pkg?.split('.')?.lastOrNull { it !in listOf("com", "org", "net", "android", "app", "mobile") }
                ?: intent.scheme ?: "another"
            AppLink(intent, fallback, "app:" + (pkg ?: intent.scheme), label ?: guess.replaceFirstChar { it.uppercase() })
        }.getOrNull()
    }
}

class LinkMenu(val url: String, val text: String)

class Ask(val prompt: PromptDelegate.BasePrompt, val done: (PromptDelegate.PromptResponse) -> Unit)

object Engine {
    var asking by mutableStateOf<Ask?>(null)
    var uboIcon by mutableStateOf<Bitmap?>(null)
    var uboPopup by mutableStateOf<GeckoSession?>(null)
    var uboReady by mutableStateOf(false)
    private var uboAction: WebExtension.Action? = null
    private lateinit var runtime: GeckoRuntime
    val tabs = mutableStateListOf<Tab>()
    var current by mutableStateOf<Tab?>(null)
    var uboUrl by mutableStateOf<String?>(null)
    val closed = mutableStateListOf<Site>()
    private var uboError = "still loading"
    var popup by mutableStateOf<Popup?>(null)
    var appLink by mutableStateOf<AppLink?>(null)
    var link by mutableStateOf<LinkMenu?>(null)
    private val blocking get() = Config["popups"] == 1
    private var stayed = ""
    private lateinit var app: Context
    var fullscreen by mutableStateOf(false)
    var opened by mutableIntStateOf(0)
        private set
    var portrait by mutableStateOf(false)
        private set
    private var sniffer: WebExtension? = null
    val detecting get() = Config["detect"] == 1
    private var allowed = ""
    private var scripted = ""
    private var uboExt: WebExtension? = null
    private val main = Handler(Looper.getMainLooper())
    var incoming by mutableStateOf<Incoming?>(null)
    private var booted = false
    private var restored = false
    private val saver = Runnable { save() }

    fun start(c: Context) {
        if (::runtime.isInitialized) return
        app = c.applicationContext
        Rules.load(c.applicationContext)
        Store.load(c.applicationContext)
        runtime = GeckoRuntime.create(c.applicationContext)
        val ext = runtime.webExtensionController
        ext.ensureBuiltIn("resource://android/assets/ubo/", "uBlock0@raymondhill.net")
            .accept({ e -> uboExt = e; uboUrl = e?.metaData?.optionsPageUrl; e?.setActionDelegate(actions(null))
                e?.setTabDelegate(object : WebExtension.TabDelegate {
                    override fun onNewTab(source: WebExtension, createDetails: WebExtension.CreateTabDetails): GeckoResult<GeckoSession>? {
                        closePanel()
                        return GeckoResult.fromValue(newTab(open = false).session)
                    }
                    override fun onOpenOptionsPage(source: WebExtension) { closePanel(); uboUrl?.let { newTab(); load(it) } }
                })
                tabs.forEach { attach(it) } }, { uboError = it?.message ?: "failed to load" })
        ext.ensureBuiltIn("resource://android/assets/sniffer/", "sniffer@blazeftl.grabber").accept({ e ->
            sniffer = e
            e?.setMessageDelegate(object : WebExtension.MessageDelegate {
                override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                    val j = message as? JSONObject ?: return null
                    if (!detecting) return null
                    if (j.optBoolean("sub")) Detector.subtitle(Sub(j.getString("url"), j.optString("page"), j.optString("headers", "{}"), j.optString("lang")))
                    else Detector.found(j.getString("url"), j.optString("page"), j.optString("headers", "{}"), j.optBoolean("hls"), j.optLong("size"))
                    return null
                }
            }, "browser")
            sniff {
                if (detecting) tabs.forEach { if (it.pending == null && it.url.startsWith("http")) it.session.loadUri(it.url) }
                boot()
            }
        }, { boot() })
        main.postDelayed({ boot() }, 4000)
    }

    private fun boot() {
        if (booted) return
        booted = true
        current?.let { wake(it) }
    }

    private fun wake(t: Tab) {
        val state = t.pending ?: return
        if (!t.session.isOpen) t.session.open(runtime)
        if (!booted) return
        t.pending = null
        val saved = state.takeIf { it.isNotEmpty() }?.let { SessionState.fromString(it) }
            ?.takeIf { s -> runCatching { s.getOrNull(s.currentIndex)?.uri == t.url }.getOrDefault(false) }
        if (saved != null) t.session.restoreState(saved) else t.session.loadUri(t.url)
    }

    private fun sniff(done: () -> Unit) {
        val e = sniffer ?: return done()
        val controller = runtime.webExtensionController
        val source = WebExtensionController.EnableSource.APP
        (if (detecting) controller.enable(e, source) else controller.disable(e, source))
            .accept({ x -> x?.let { sniffer = it }; done() }, { done() })
    }

    fun detect(on: Boolean) {
        Config.set("detect", if (on) 1 else 0)
        sniff {
            val t = current
            if (on && detecting && t != null && t.url.startsWith("http")) {
                YouTube.load(t.url)
                Facebook.load(t.url)
                t.session.reload()
            }
        }
    }

    private fun host(u: String) = Uri.parse(u).host?.removePrefix("www.") ?: ""

    private fun show(url: String, from: String, tab: Tab? = null, done: (Boolean) -> Unit) {
        val rule = Rules.get(url)
        if (rule == true) allowed = url
        if (rule != null) return done(rule)
        if (popup != null) return done(false)
        popup = Popup(url, from, tab) { ok -> if (ok) allowed = url; popup = null; done(ok) }
    }

    private fun external(url: String, gesture: Boolean) {
        val link = AppLink.parse(app, url) ?: return
        when (Rules.map[link.id]) {
            false -> {}
            true -> main.post { link.open(app) }
            null -> { if (appLink == null && (gesture || stayed != link.id + current?.url)) appLink = link }
        }
    }

    fun stay() {
        appLink?.let { stayed = it.id + current?.url }
        appLink = null
    }

    private fun attach(t: Tab) {
        val e = uboExt ?: return
        t.session.webExtensionController.setActionDelegate(e, actions(t))
        t.session.webExtensionController.setTabDelegate(e, object : WebExtension.SessionTabDelegate {
            override fun onCloseTab(source: WebExtension?, session: GeckoSession): GeckoResult<AllowOrDeny> {
                main.post { close(t) }
                return GeckoResult.allow()
            }
            override fun onUpdateTab(extension: WebExtension, session: GeckoSession, details: WebExtension.UpdateTabDetails): GeckoResult<AllowOrDeny> {
                if (t.hidden && details.url?.contains("document-blocked.html") == true) {
                    main.post { close(t) }
                    return GeckoResult.deny()
                }
                if (details.active == true && t.judge == null && t != current) main.post { select(t) }
                return GeckoResult.allow()
            }
        })
    }

    private fun actions(t: Tab?) = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            if (t == null) uboAction = action else { t.action = action; action.badgeText?.let { t.badge = it } }
            action.icon?.getBitmap(64)?.accept { if (t == null) uboIcon = it else t.icon = it }
        }
        override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? = panel()
        override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? = panel()
    }

    private fun panel(): GeckoResult<GeckoSession> {
        closePanel()
        val s = GeckoSession()
        s.open(runtime)
        uboReady = false
        s.contentDelegate = object : ContentDelegate {
            override fun onFirstContentfulPaint(session: GeckoSession) { uboReady = true }
            override fun onCloseRequest(session: GeckoSession) { closePanel() }
        }
        s.progressDelegate = object : ProgressDelegate {
            private var page = false
            override fun onPageStart(session: GeckoSession, url: String) { page = url.startsWith("moz-extension:") }
            override fun onPageStop(session: GeckoSession, success: Boolean) { if (page) uboReady = true }
        }
        uboPopup = s
        return GeckoResult.fromValue(s)
    }

    fun closePanel() {
        val s = uboPopup ?: return
        uboPopup = null
        main.post { s.close() }
    }

    fun tapShield(c: Context) {
        val base = uboAction
        val own = current?.action
        val action = if (own != null && base != null) own.withDefault(base) else base
        if (action != null) action.click() else openUbo(c)
    }

    private fun ask(t: Tab, p: PromptDelegate.BasePrompt): GeckoResult<PromptDelegate.PromptResponse> {
        if (t != current || asking != null) return GeckoResult.fromValue(p.dismiss())
        val result = GeckoResult<PromptDelegate.PromptResponse>()
        asking = Ask(p) { asking = null; result.complete(it) }
        return result
    }

    private fun watch(t: Tab, opener: String, allow: () -> Unit) {
        val judge = Runnable {
            if (t in tabs && t != current) {
                t.judge = null
                if (!t.loaded || t.url.isEmpty() || t.url.startsWith("moz-extension:")) close(t)
                else show(t.url, opener, t) { if (it) allow() else close(t) }
            }
        }
        t.hidden = true
        t.judge = judge
        main.postDelayed(judge, 8000)
    }

    private fun reschedule(t: Tab, delay: Long) {
        t.judge?.let { main.removeCallbacks(it); main.postDelayed(it, delay) }
    }

    fun newTab(open: Boolean = true, front: Boolean = true, at: Int = -1): Tab {
        val s = GeckoSession()
        val t = Tab(s)
        s.navigationDelegate = object : NavigationDelegate {
            override fun onLocationChange(session: GeckoSession, url: String?, perms: MutableList<PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                if (t.hold) {
                    if (url == null || url == "about:blank") return
                    t.hold = false
                }
                t.url = url?.takeIf { it != "about:blank" } ?: ""
                t.committed = t.url
                if (detecting) {
                    YouTube.load(t.url)
                    Facebook.load(t.url)
                }
                if (t == current && t.url.startsWith("http")) Store.history.add(t.url, "")
                keep()
            }
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { t.back = canGoBack }
            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) { t.forward = canGoForward }
            override fun onLoadRequest(session: GeckoSession, request: NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
                if (AppLink.handles(request.uri)) {
                    if (t == current || t.judge != null) external(request.uri, request.hasUserGesture)
                    return GeckoResult.deny()
                }
                if (t.url.startsWith("moz-extension:")) return null
                if (t != current && t.judge != null && Rules.get(request.uri) == false) {
                    main.post { close(t) }
                    return GeckoResult.deny()
                }
                if (request.target == NavigationDelegate.TARGET_WINDOW_NEW || !blocking) return null
                val hijack = t == current && !request.hasUserGesture && !request.isDirectNavigation && !request.isRedirect &&
                    t.url.isNotEmpty() && host(request.uri) != host(t.url)
                val rule = Rules.get(request.uri)
                if (!hijack || request.uri == allowed || rule == true) return null
                val target = request.uri
                val opener = t.url
                if (rule != false && tabs.none { it.probe == target }) main.post {
                    val test = newTab(front = false)
                    test.temp = true
                    test.opener = t
                    test.probe = target
                    watch(test, opener) { close(test); select(t); allowed = target; t.session.loadUri(target) }
                    test.session.load(Loader().uri(target).referrer(opener))
                }
                return GeckoResult.deny()
            }
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val extension = t.url.startsWith("moz-extension:")
                val same = host(uri) == host(t.url)
                val rule = Rules.get(uri)
                if (blocking && rule == false && !same && !extension) return null
                val child = newTab(open = false, front = false)
                child.temp = true
                child.opener = t
                if (!blocking || extension || rule == true || (uri != scripted && same)) select(child)
                else watch(child, t.url) { select(child) }
                return GeckoResult.fromValue(child.session)
            }
        }
        s.promptDelegate = object : PromptDelegate {
            override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt) = ask(t, prompt)
            override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt) = ask(t, prompt)
            override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt) = ask(t, prompt)
            override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt) = ask(t, prompt)
            override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt) =
                if (t == current) Transfer.pick(prompt) else GeckoResult.fromValue(prompt.dismiss())
            override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptDelegate.PromptResponse>? {
                scripted = prompt.targetUri ?: ""
                return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))
            }
        }
        s.permissionDelegate = object : PermissionDelegate {
            override fun onContentPermissionRequest(session: GeckoSession, perm: PermissionDelegate.ContentPermission): GeckoResult<Int>? {
                val autoplay = perm.permission == PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE ||
                    perm.permission == PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE
                return GeckoResult.fromValue(if (autoplay) PermissionDelegate.ContentPermission.VALUE_ALLOW
                    else PermissionDelegate.ContentPermission.VALUE_PROMPT)
            }
        }
        s.contentDelegate = object : ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (t.hold) return
                t.title = title ?: t.url
                if (t == current && t.url.startsWith("http")) Store.history.title(t.url, t.title)
                keep()
            }
            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                fullscreen = fullScreen
                if (!fullScreen) portrait = false
            }
            override fun onCloseRequest(session: GeckoSession) { close(t) }
            override fun onExternalResponse(session: GeckoSession, response: org.mozilla.geckoview.WebResponse) {
                if (t.url.startsWith("moz-extension:")) Transfer.save(response) else offer(t, response)
            }
            override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: ContentDelegate.ContextElement) {
                val url = element.linkUri?.takeIf { it.isNotEmpty() } ?: return
                if (t == current) link = LinkMenu(url, element.textContent?.trim().orEmpty())
            }
        }
        s.mediaSessionDelegate = object : MediaSession.Delegate {
            override fun onFullscreen(session: GeckoSession, mediaSession: MediaSession, enabled: Boolean, meta: MediaSession.ElementMetadata?) {
                if (t == current) portrait = enabled && meta != null && meta.height > meta.width
            }
        }
        s.progressDelegate = object : ProgressDelegate {
            override fun onSecurityChange(session: GeckoSession, securityInfo: ProgressDelegate.SecurityInformation) {
                t.secure = securityInfo.isSecure
                t.issuer = securityInfo.certificate?.issuerX500Principal?.name
                    ?.let { Regex("(?:^|,)O=((?:\\\\.|[^,])*)").find(it)?.groupValues?.get(1)?.replace("\\", "") }.orEmpty()
            }
            override fun onProgressChange(session: GeckoSession, progress: Int) { t.progress = progress }
            override fun onSessionStateChange(session: GeckoSession, sessionState: SessionState) {
                if (t.hold) return
                val s: String? = sessionState.toString()
                t.state = s ?: ""
                keep()
            }
            override fun onPageStart(session: GeckoSession, url: String) {
                t.loads++
                YtDlp.reset(t.url)
                YtDlp.reset(url)
                if (t == current) {
                    runtime.webExtensionController.setTabActive(session, true)
                    session.setActive(true)
                }
                reschedule(t, 8000)
            }
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                t.loaded = success
                if (t.pinned) savePins()
                reschedule(t, if (t.url.isEmpty()) 5000 else 1500)
            }
        }
        if (open) s.open(runtime)
        if (at in 0..tabs.size) tabs.add(at, t) else tabs.add(t)
        attach(t)
        if (front) select(t)
        keep()
        return t
    }

    fun select(t: Tab) {
        val ext = runtime.webExtensionController
        if (current != t && fullscreen) {
            current?.session?.exitFullScreen()
            fullscreen = false
            portrait = false
        }
        current?.takeIf { it != t && it.session.isOpen }?.let { ext.setTabActive(it.session, false); it.session.setActive(false) }
        current = t
        t.hidden = false
        wake(t)
        if (t.session.isOpen) {
            ext.setTabActive(t.session, true)
            t.session.setActive(true)
        }
        keep()
    }

    fun close(t: Tab) {
        if (!tabs.remove(t)) return
        if (!t.hidden && t.url.startsWith("http")) {
            closed.add(0, Site(t.url, t.title))
            if (closed.size > 25) closed.removeAt(closed.lastIndex)
        }
        if (popup?.tab == t) popup = null
        if (current == t) { current = null; if (tabs.isEmpty()) newTab() else select(tabs.last()) }
        t.session.close()
        if (t.pinned) savePins()
        keep()
    }

    private fun offer(t: Tab, response: org.mozilla.geckoview.WebResponse) {
        val orphan = t.temp && t.committed.isEmpty()
        val page = t.committed.ifEmpty { t.opener?.committed.orEmpty() }
        if (!orphan) t.url = t.committed
        if (orphan) {
            t.judge?.let { main.removeCallbacks(it) }
            t.judge = null
            if (popup?.tab == t) popup = null
            if (tabs.remove(t) && current == t) {
                current = null
                if (t.session.isOpen) t.session.setActive(false)
                val previous = t.opener?.takeIf { it in tabs } ?: tabs.lastOrNull()
                if (previous != null) select(previous) else newTab()
            }
        }
        val release: () -> Unit = { if (orphan) main.post { t.session.close() } }
        val body = response.body
        if (body == null || incoming != null) {
            body?.close()
            release()
        } else incoming = Incoming.of(response, body, page, release)
    }

    private fun savePins() = Store.pins.set(tabs.filter { it.pinned && it.url.startsWith("http") }.map { Site(it.url, it.title) })

    private fun revive(url: String, title: String, state: String = "", desktop: Boolean = false, pinned: Boolean = false): Tab {
        val t = newTab(open = url.isEmpty(), front = false)
        t.pinned = pinned
        if (desktop) mode(t, true)
        if (url.isNotEmpty()) {
            t.url = url
            t.title = title
            t.state = state
            t.pending = state
            t.hold = true
        }
        return t
    }

    fun restore(fresh: Boolean, link: String?) {
        val mode = Config["restore"]
        val saved = if (fresh && mode == 2) null else runCatching {
            JSONObject(app.getSharedPreferences("tabs", Context.MODE_PRIVATE).getString("data", "")!!)
        }.getOrNull()
        if (saved == null) Store.pins.items.toList().forEach { revive(it.url, it.title, pinned = true) }
        else {
            val list = saved.getJSONArray("tabs")
            var pick: Tab? = null
            for (i in 0 until list.length()) {
                val o = list.getJSONObject(i)
                val t = revive(o.getString("url"), o.optString("title"), o.optString("state"),
                    o.optBoolean("desktop"), o.optBoolean("pinned"))
                if (i == saved.optInt("current")) pick = t
            }
            (pick ?: tabs.lastOrNull())?.let { select(it) }
        }
        if (link != null) {
            newTab()
            load(link)
        } else if (current == null || (fresh && mode == 1 && current?.url != "")) newTab()
        restored = true
        keep()
    }

    fun resume() {
        when (Config["restore"]) {
            1 -> if (current?.url != "") newTab()
            2 -> {
                val old = tabs.filter { !it.pinned }
                newTab()
                old.forEach { close(it) }
            }
        }
    }

    private fun keep() {
        if (!main.hasCallbacks(saver)) main.postDelayed(saver, 1000)
    }

    fun save() {
        if (!restored) return
        main.removeCallbacks(saver)
        val list = tabs.filter { !it.hidden && (it.url.isEmpty() || it.url.startsWith("http")) }
        val data = JSONArray()
        list.forEach {
            data.put(JSONObject().put("url", it.url).put("title", it.title).put("state", if (it.url.isEmpty()) "" else it.state)
                .put("desktop", it.desktop).put("pinned", it.pinned))
        }
        app.getSharedPreferences("tabs", Context.MODE_PRIVATE).edit()
            .putString("data", JSONObject().put("current", list.indexOf(current)).put("tabs", data).toString()).apply()
    }

    fun home(t: Tab) {
        t.pending = null
        t.hold = false
        t.session.loadUri("about:blank")
    }

    fun pin(t: Tab) {
        if (t !in tabs) return
        t.pinned = !t.pinned
        tabs.remove(t)
        tabs.add(tabs.count { it.pinned }, t)
        savePins()
        keep()
    }

    fun newTabAfterCurrent() {
        val at = maxOf(tabs.indexOf(current) + 1, tabs.count { it.pinned })
        newTab(at = at)
    }

    fun openInNewTab(url: String) {
        val t = newTab(front = false, at = maxOf(tabs.indexOf(current) + 1, tabs.count { it.pinned }))
        t.temp = true
        t.opener = current
        t.url = url
        t.session.loadUri(url)
    }

    private fun mode(t: Tab, on: Boolean) {
        t.desktop = on
        t.session.settings.userAgentMode =
            if (on) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        t.session.settings.viewportMode =
            if (on) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
    }

    fun desktop(t: Tab, on: Boolean) {
        mode(t, on)
        keep()
        if (t.url.isEmpty()) return
        val uri = Uri.parse(t.url)
        val host = uri.host ?: ""
        if (on && host.startsWith("m.")) t.session.loadUri(uri.buildUpon().authority("www." + host.drop(2)).toString())
        else t.session.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
    }

    fun clearHistory() {
        Store.history.clear()
        closed.clear()
        tabs.forEach {
            it.state = ""
            if (it.pending != null) it.pending = ""
            if (it.session.isOpen) it.session.purgeHistory()
        }
        keep()
    }

    fun clearCookies(done: () -> Unit) {
        runtime.storageController.clearData(StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.AUTH_SESSIONS)
            .accept({ done() }, {})
    }

    fun clearCache(c: Context, done: () -> Unit) {
        Favicons.clear(c)
        runtime.storageController.clearData(StorageController.ClearFlags.ALL_CACHES).accept({ done() }, {})
    }

    fun clearSite(url: String, cache: Boolean, done: () -> Unit) {
        val host = Uri.parse(url).host ?: return
        val flags = if (cache) StorageController.ClearFlags.ALL_CACHES
            else StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES or
                StorageController.ClearFlags.AUTH_SESSIONS
        val labels = host.split('.')
        val keep = if (labels.size > 2 && labels.last().length == 2 && labels[labels.size - 2].length <= 3) 3 else 2
        val base = if (host.all { it.isDigit() || it == '.' }) host else labels.takeLast(keep).joinToString(".")
        runtime.storageController.clearDataFromHost(host, flags)
        runtime.storageController.clearDataFromBaseDomain(base, flags).accept({ done() }, {})
    }

    fun openUbo(c: Context, page: String = "") {
        val url = uboUrl ?: return Toast.makeText(c, "uBlock: $uboError", Toast.LENGTH_LONG).show()
        newTab()
        load(url + page)
    }

    fun open(url: String) {
        closePanel()
        asking?.let { it.done(it.prompt.dismiss()) }
        popup?.let { it.done(false) }
        stay()
        link = null
        if (fullscreen) current?.session?.exitFullScreen()
        fullscreen = false
        Updater.popup = false
        newTab()
        load(url)
        opened++
    }

    fun load(input: String) {
        val v = input.trim()
        if (v.isEmpty()) return
        val u = when {
            "://" in v -> v
            "." in v && " " !in v -> "https://$v"
            else -> Search.current.query + Uri.encode(v)
        }
        current?.let { it.pending = null; it.hold = false; it.url = u; it.session.loadUri(u) }
    }
}
