package com.searchbrowser.android.browser

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.searchbrowser.android.WebMediaPermissions
import com.searchbrowser.android.data.Address
import com.searchbrowser.android.data.Bookmarks
import com.searchbrowser.android.data.DevicePage
import com.searchbrowser.android.data.DeviceTabs
import com.searchbrowser.android.data.Downloads
import com.searchbrowser.android.data.Engine
import com.searchbrowser.android.data.Favicons
import com.searchbrowser.android.data.FolderSync
import com.searchbrowser.android.data.History
import com.searchbrowser.android.data.PinDef
import com.searchbrowser.android.data.SyncHost
import com.searchbrowser.android.data.Prefs
import com.searchbrowser.android.data.SearchSite
import com.searchbrowser.android.data.SitePrefs
import com.searchbrowser.android.data.SiteSearch
import com.searchbrowser.android.data.Sites
import com.searchbrowser.android.data.Store
import com.searchbrowser.android.data.WebApps
import com.searchbrowser.android.data.Suggestion
import com.searchbrowser.android.data.Veil
import com.searchbrowser.android.data.Zap
import com.searchbrowser.android.data.Zapping
import com.searchbrowser.android.design.Feel
import com.searchbrowser.android.design.tr
import com.searchbrowser.android.engine.DocumentStartScript
import com.searchbrowser.android.engine.Dusk
import com.searchbrowser.android.engine.Reader
import com.searchbrowser.android.engine.SearchWebView
import com.searchbrowser.android.engine.Shield
import com.searchbrowser.android.engine.SwipeProgress
import com.searchbrowser.android.engine.YouTubeAds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

@Serializable
data class SessionEntry(
    val url: String,
    val title: String = "",
    val pin: String? = null,
    val key: String? = null,
    val seenMs: Long? = null,
    val pinId: String? = null,
    val home: String? = null,
    val pinName: String? = null,
    val stateBase64: String? = null,
)

@Serializable
data class SessionShape(
    val tabs: List<SessionEntry> = emptyList(),
    val active: Int = 0,
)

data class PeekState(
    val id: String = UUID.randomUUID().toString(),
    val tab: Tab,
    val url: String,
)

data class ToastMessage(
    val text: String,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
)

data class SitePermissionPrompt(
    val host: String,
    val message: String,
    val onAllow: () -> Unit,
    val onDeny: () -> Unit,
)

/**
 * Core browser controller matching Browser.swift: manages tabs, pins, private tabs,
 * suggestions, Peek, Hide Elements (Zap), Dusk, Shield, Reader, Find in Page,
 * Downloads, Bookmarks, Folder Sync, and Session restoration.
 */
class Browser(val appContext: Context) : SyncHost {

    val tabs = mutableStateListOf<Tab>()
    var activeId by mutableStateOf<String?>(null)

    var editing by mutableStateOf(false)
    var typed by mutableStateOf("")
        private set
    var site by mutableStateOf<SearchSite?>(null)
        private set
    var siteOffer by mutableStateOf<SearchSite?>(null)
        private set
    var offers by mutableStateOf<List<Suggestion>>(emptyList())
        private set
    var searches by mutableStateOf<List<Suggestion>>(emptyList())
        private set
    var ending by mutableStateOf<String?>(null)
        private set

    var showingTabs by mutableStateOf(false)
    var privateView by mutableStateOf(false)
    var holding by mutableStateOf(false)
    var finding by mutableStateOf(false)
    var findQuery by mutableStateOf("")
    var findCurrentMatch by mutableIntStateOf(0)
    var findTotalMatches by mutableIntStateOf(0)

    var settings by mutableStateOf(false)
    var showingBookmarks by mutableStateOf(false)
    var bookmarkFolderId by mutableStateOf<String?>(null)
    var showingOthers by mutableStateOf(false)
    var siteSheet by mutableStateOf(false)
    var zapping by mutableStateOf<Zapping?>(null)
    var peekedVeil by mutableStateOf<String?>(null)
    var roomy by mutableStateOf(false)
    var askingCloseAll by mutableStateOf(false)
    var askingFire by mutableStateOf(false)
    var locked by mutableStateOf(false)
    var peek by mutableStateOf<PeekState?>(null)
    var swipeProgress by mutableStateOf(SwipeProgress())

    var fullscreenView by mutableStateOf<View?>(null)
        private set
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    var refusals by mutableIntStateOf(0)
        private set
    var toast by mutableStateOf<ToastMessage?>(null)
        private set
    var pendingPermission by mutableStateOf<SitePermissionPrompt?>(null)
        private set

    val closed = mutableStateListOf<SessionEntry>()
    val history = History()
    val chrome = ChromeState()
    val installer = Installer(this)

    /** Private tab veils kept in memory only for that tab. */
    private val passingVeils = mutableMapOf<String, MutableList<Veil>>()
    var passingVeilsRevision by mutableIntStateOf(0)
        private set

    // Activity callbacks (set by MainActivity)
    var onRequestFileChooser: ((ValueCallback<Array<Uri>>, Intent) -> Unit)? = null
    internal var mediaPermissions: WebMediaPermissions? = null
    var onRequestBiometricUnlock: (() -> Unit)? = null
    var onRequestRuntimePermissions: ((Array<String>, (Boolean) -> Unit) -> Unit)? = null
    var onFullscreenChanged: ((Boolean) -> Unit)? = null
    var onShareUrl: ((String, String?) -> Unit)? = null
    var onPrintTab: ((Tab) -> Unit)? = null
    private var activity: Activity? = null

    /** A window a script opened, not shown until its first address is known (settleArrival). */
    private class Arrival(val tab: Tab, val openerId: String, val openerUrl: String?)
    private var arriving: Arrival? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var saveJob: Job? = null
    private var toastJob: Job? = null
    private var suggestJob: Job? = null

    val active: Tab? get() = tabs.firstOrNull { it.id == activeId }
    val activeIndex: Int? get() = tabs.indexOfFirst { it.id == activeId }.takeIf { it >= 0 }
    val completed: String get() = typed + (ending ?: "")
    val pinnedCount: Int get() = tabs.count { it.pin != null }
    val looseCount: Int get() = tabs.count { it.pin == null }

    init {
        Favicons.onArrived = { key, bmp ->
            for (t in tabs) {
                if (Favicons.key(t.address) == key) t.icon = bmp
            }
        }
        FolderSync.host = this
        Bookmarks.onChanged = { publishSync() }
        Prefs.onSettingsSynced = { publishSync() }
        Prefs.onSyncToggled = { enabled ->
            if (enabled) refreshSync() else FolderSync.stop(appContext)
        }
        restoreSession()
    }

    fun attachActivity(activity: Activity) {
        val previous = this.activity
        if (previous != null && previous !== activity) detachActivity(previous)
        this.activity = activity
    }

    // The browser model outlives MainActivity, while its WebViews are owned by that Activity.
    fun detachActivity(activity: Activity) {
        if (this.activity !== activity) return
        this.activity = null
        onRequestFileChooser = null
        mediaPermissions?.close()
        mediaPermissions = null
        pendingPermission?.onDeny?.invoke()
        onRequestRuntimePermissions = null
        onRequestBiometricUnlock = null
        onFullscreenChanged = null
        onShareUrl = null
        onPrintTab = null
        exitFullscreen()
        zapping = null
        peekedVeil = null
        peek?.tab?.close()
        peek = null
        arriving?.tab?.close()
        arriving = null
        tabs.forEach { it.releaseWebView() }
    }

    private fun restoreSession() {
        val saved = readSession()
        closed.clear()
        closed.addAll(readClosed())

        if (saved.tabs.isEmpty()) {
            val fresh = Tab()
            tabs.add(fresh)
            activeId = fresh.id
            editing = Prefs.welcomed
            return
        }

        val limitMs = Prefs.autoClose.intervalMs
        val now = System.currentTimeMillis()
        var restoredActiveIndex = 0
        for ((savedIndex, entry) in saved.tabs.withIndex()) {
            if (Address.url(entry.url) == null) continue
            if (limitMs != null && entry.pin == null && entry.seenMs != null && now - entry.seenMs > limitMs) {
                entry.key?.let { Snapshots.remove(it) }
                continue
            }
            val tab = Tab(key = entry.key ?: UUID.randomUUID().toString())
            tab.pin = entry.pin
            tab.pinId = entry.pinId
            tab.pinHome = entry.home
            tab.pinName = entry.pinName
            tab.seenMs = entry.seenMs ?: now
            val stateBytes = entry.stateBase64?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
            tab.restore(entry.url, entry.title, stateBytes)
            tab.icon = Favicons.cached(entry.url)
            if (tab.icon == null) Favicons.prefetch(entry.url)
            tabs.add(tab)
            if (savedIndex < saved.active) restoredActiveIndex++
        }

        if (tabs.isEmpty() || saved.active < 0) {
            val fresh = Tab()
            tabs.add(fresh)
            activeId = fresh.id
            editing = Prefs.welcomed
        } else {
            val idx = restoredActiveIndex.coerceAtMost(tabs.lastIndex)
            activeId = tabs[idx].id
        }
        Snapshots.prune(tabs.map { it.key }.toSet())
    }

    fun neighbour(step: Int): Tab? {
        val here = activeIndex ?: return null
        val target = here + step
        return tabs.getOrNull(target)
    }

    fun rest() {
        active?.capture(Dusk.frameIsDark)
        remember(now = true)
        history.flush()
    }

    // MARK: - Tabs

    fun newTab(private: Boolean = false) {
        if (private && refusePrivate()) return
        stopZap()
        stopFind()
        val here = active
        if (here != null && here.isBlank && here.pin == null && here.isPrivate == private) {
            chrome.unfold()
            site = null
            updateTyped("")
            editing = true
            showingTabs = false
            return
        }
        if (!showingTabs) active?.capture(Dusk.frameIsDark)
        val tab = Tab(isPrivate = private)
        tabs.add(tab)
        activeId = tab.id
        privateView = private
        chrome.unfold()
        site = null
        updateTyped("")
        editing = true
        showingTabs = false
    }

    /** Without cookies and storage of their own, private tabs would be private in name only. */
    private fun refusePrivate(): Boolean {
        if (SearchWebView.privateSupported) return false
        Feel.refuse()
        say("Private tabs need a newer Android System WebView. Update it in the Play Store.")
        return true
    }

    fun dismissOverlays() {
        settings = false
        showingBookmarks = false
        showingOthers = false
        siteSheet = false
        holding = false
        dropPeek()
        stopZap()
        stopFind()
        exitFullscreen()
    }

    fun openExternal(url: String) {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return
        dismissOverlays()
        showingTabs = false
        editing = false

        val here = active
        if (here != null && here.isBlank && !here.isPrivate) {
            navigateTab(here, url)
        } else {
            active?.capture(Dusk.frameIsDark)
            val tab = Tab()
            tabs.add(tab)
            activeId = tab.id
            privateView = false
            navigateTab(tab, url)
        }
        chrome.unfold()
        remember()
    }

    /** Clears all private-session state once no private tab remains open. */
    private fun endPrivateSession() {
        if (peek?.tab?.isPrivate == true) {
            peek?.tab?.close()
            peek = null
        }
        if (arriving?.tab?.isPrivate == true) {
            arriving?.tab?.close()
            arriving = null
        }
        SearchWebView.clearPrivateProfile()
        Sites.clearPrivateSession()
        Shield.clearPrivateSession()
        locked = false
    }

    /** Drops an untouched blank tab when leaving it for another tab (Search-iOS #32). */
    private fun dropBlank(leaving: Tab) {
        val here = active ?: return
        if (!here.isBlank || here.pin != null || here.id == leaving.id) return
        tabs.remove(here)
        here.close()
        if (here.isPrivate && shouldEndPrivateSession(tabs)) {
            endPrivateSession()
        }
    }

    fun select(tab: Tab) {
        val fromTabs = showingTabs
        showingTabs = false
        if (tab.id == activeId) {
            wakeTab(tab)
            return
        }
        if (!fromTabs) active?.capture(Dusk.frameIsDark)
        dropBlank(leaving = tab)
        stopZap()
        stopFind()
        tab.seenMs = System.currentTimeMillis()
        activeId = tab.id
        privateView = tab.isPrivate
        editing = false
        chrome.unfold()
        wakeTab(tab)
        remember()
    }

    fun pickBeside(tab: Tab) {
        dropBlank(leaving = tab)
        select(tab)
    }

    fun close(tab: Tab) {
        val index = tabs.indexOfFirst { it.id == tab.id }
        if (index < 0) return

        if (activeId == tab.id) {
            stopZap()
            stopFind()
            exitFullscreen()
        }

        // Pinned tab resets back to its home URL instead of disappearing.
        if (tab.pin != null && !tab.isPrivate) {
            val home = tab.pinHome ?: tab.address
            val letter = tab.pin
            val pinId = tab.pinId
            val pinName = tab.pinName
            tab.close()
            val fresh = Tab()
            fresh.pin = letter
            fresh.pinId = pinId
            fresh.pinHome = home
            fresh.pinName = pinName
            tabs[index] = fresh
            if (home != null) navigateTab(fresh, home)
            if (activeId == tab.id) {
                activeId = fresh.id
                if (!showingTabs) privateView = false
            }
            remember()
            return
        }

        bury(tab)
        if (passingVeils.remove(tab.id) != null) passingVeilsRevision++
        tab.close()
        tabs.removeAt(index)

        if (tab.isPrivate && shouldEndPrivateSession(tabs)) {
            endPrivateSession()
        }

        if (tabs.isEmpty()) {
            activeId = null
            newTab()
            remember()
            return
        }

        if (activeId == tab.id) {
            val next = openerOf(tab) ?: neighbourAfterClosing(index, tab.isPrivate)
            activeId = next.id
            if (!showingTabs || tabs.none { it.isPrivate == privateView }) privateView = next.isPrivate
            wakeTab(next)
        }
        remember()
    }

    private fun openerOf(tab: Tab): Tab? = tab.openerId?.let { id -> tabs.firstOrNull { it.id == id } }

    /** Whether Back has something to do here, rather than leave the app. */
    val hasBack: Boolean
        get() = fullscreenView != null || peek != null || zapping != null || finding || holding || editing || showingTabs ||
            active?.let { it.reading || it.canGoBack || opensBack(it) } == true

    private fun opensBack(tab: Tab) = tab.pin == null && openerOf(tab) != null

    fun goBack() {
        val here = active
        when {
            exitFullscreen() -> Unit
            peek != null -> dropPeek()
            zapping != null -> stopZap()
            finding -> stopFind()
            holding -> holding = false
            editing -> dismissField()
            showingTabs -> showingTabs = false
            here == null -> Unit
            here.reading -> read(here)
            here.canGoBack -> here.back()
            // A tab a link opened, at its first page: back to the page with the link.
            opensBack(here) -> close(here)
        }
    }

    /** The tab that takes over from a closed one at [index]: the nearest in the same mode, else the nearest. */
    private fun neighbourAfterClosing(index: Int, private: Boolean): Tab {
        val start = index.coerceAtMost(tabs.lastIndex)
        for (distance in 0..tabs.size) {
            val after = start + distance
            if (after <= tabs.lastIndex && tabs[after].isPrivate == private) return tabs[after]
            val before = index - 1 - distance
            if (before >= 0 && tabs[before].isPrivate == private) return tabs[before]
        }
        return tabs[start]
    }

    private fun bury(tab: Tab) {
        if (tab.isPrivate) return
        val url = tab.address ?: return
        if (!url.startsWith("http", ignoreCase = true)) return
        closed.add(0, SessionEntry(url = url, title = tab.title))
        while (closed.size > 20) closed.removeAt(closed.lastIndex)
        writeClosed(closed.toList())
    }

    fun reopen(entry: SessionEntry? = null) {
        val target = entry ?: closed.firstOrNull()
        if (target == null) {
            say("Nothing to reopen")
            return
        }
        // Reopen one entry; other closings of the same page stay reopenable.
        val at = closed.indexOfFirst { it === target }.takeIf { it >= 0 } ?: closed.indexOf(target)
        if (at >= 0) closed.removeAt(at)
        writeClosed(closed.toList())
        val here = active
        if (here != null && here.isBlank && !here.isPrivate) {
            navigateTab(here, target.url)
        } else {
            active?.capture(Dusk.frameIsDark)
            val tab = Tab()
            val insertAt = (activeIndex?.plus(1) ?: tabs.size).coerceAtMost(tabs.size)
            tabs.add(insertAt, tab)
            navigateTab(tab, target.url)
            activeId = tab.id
        }
        privateView = false
        editing = false
        showingTabs = false
        chrome.unfold()
        remember()
    }

    fun forgetClosed() {
        closed.clear()
        writeClosed(emptyList())
    }

    fun closeAll() {
        val going = tabs.filter { it.pin == null }
        going.reversed().forEach { bury(it) }
        going.forEach {
            passingVeils.remove(it.id)
            it.close()
        }
        tabs.removeAll { it.pin == null }
        endPrivateSession()
        activeId = null
        newTab()
        remember()
    }

    fun canMoveTab(tab: Tab, delta: Int): Boolean {
        val siblings = tabs.filter { (it.pin != null) == (tab.pin != null) && it.isPrivate == tab.isPrivate }
        val pos = siblings.indexOfFirst { it.id == tab.id }
        return pos >= 0 && (pos + delta) in siblings.indices
    }

    fun moveTab(tab: Tab, delta: Int) {
        val siblings = tabs.filter { (it.pin != null) == (tab.pin != null) && it.isPrivate == tab.isPrivate }
        val pos = siblings.indexOfFirst { it.id == tab.id }
        val targetPos = pos + delta
        if (pos < 0 || targetPos !in siblings.indices) return
        val other = siblings[targetPos]
        val idxA = tabs.indexOfFirst { it.id == tab.id }
        val idxB = tabs.indexOfFirst { it.id == other.id }
        if (idxA < 0 || idxB < 0) return
        tabs[idxA] = other
        tabs[idxB] = tab
        remember()
    }

    /**
     * Fire button: closes every non-pinned tab, wipes history, cookies, site data, favicons,
     * and resets pins to their home URLs only AFTER cookies & storage are cleared (matching Browser.burn).
     */
    fun burn() {
        dismissOverlays()
        showingTabs = false
        val going = tabs.filter { it.pin == null }
        going.forEach {
            if (passingVeils.remove(it.id) != null) passingVeilsRevision++
            it.close()
        }
        tabs.removeAll { it.pin == null }
        endPrivateSession()
        history.forget()
        Favicons.forgetAll()
        forgetClosed()

        clearWebsiteData {
            mainHandler.post {
                tabs.filter { it.pin != null }.toList().forEach { close(it) }
                activeId = null
                newTab()
                remember(now = true)
            }
        }
    }

    fun clearWebsiteData(onDone: (() -> Unit)? = null) {
        runCatching {
            active?.webView?.clearCache(true)
            WebStorage.getInstance().deleteAllData()
            val cm = CookieManager.getInstance()
            cm.removeAllCookies {
                cm.flush()
                onDone?.invoke()
            }
        }.onFailure {
            onDone?.invoke()
        }
    }

    fun move(tab: Tab, before: Tab) {
        if (tab.id == before.id) return
        val from = tabs.indexOfFirst { it.id == tab.id }
        val to = tabs.indexOfFirst { it.id == before.id }
        if (from < 0 || to < 0) return
        if ((tab.pin == null) != (before.pin == null)) return
        val moved = tabs.removeAt(from)
        // After removal, `before` shifts left by one when it sat after `tab`.
        val insertAt = if (to > from) to - 1 else to
        tabs.add(insertAt.coerceIn(0, tabs.size), moved)
        remember()
    }

    fun pin(tab: Tab) {
        if (tab.isPrivate) return
        if (tab.pin != null) {
            tab.pinId?.let { FolderSync.removed(listOf(it)) }
            tab.pin = null
            tab.pinId = null
            tab.pinHome = null
            tab.pinName = null
            remember()
            return
        }
        val host = tab.address?.let { Address.host(it) } ?: ""
        tab.pinId = UUID.randomUUID().toString().uppercase()
        tab.pinHome = tab.address
        tab.pin = host.firstOrNull()?.uppercase() ?: "•"

        val here = tabs.indexOfFirst { it.id == tab.id }
        if (here >= 0) {
            val targetIdx = (pinnedCount - 1).coerceAtLeast(0)
            if (here != targetIdx) {
                val moved = tabs.removeAt(here)
                tabs.add(targetIdx.coerceAtMost(tabs.size), moved)
            }
        }
        remember()
    }

    fun openUrlInTab(url: String, private: Boolean, behind: Boolean) {
        if (private && refusePrivate()) return
        val tab = Tab(isPrivate = private)
        tab.openerId = activeId
        val insertAt = (activeIndex?.plus(1) ?: tabs.size).coerceAtMost(tabs.size)
        tabs.add(insertAt, tab)
        navigateTab(tab, url)
        if (behind) {
            Feel.tick()
            say("Opened behind")
        } else {
            active?.capture(Dusk.frameIsDark)
            activeId = tab.id
            privateView = private
            chrome.unfold()
        }
        remember()
    }

    fun stepTab(by: Int) {
        val here = activeIndex ?: return
        if (tabs.isEmpty()) return
        val next = (here + by + tabs.size) % tabs.size
        select(tabs[next])
    }

    fun selectTabNumber(number: Int) {
        if (tabs.isEmpty()) return
        val idx = if (number == 9) tabs.lastIndex else number - 1
        tabs.getOrNull(idx)?.let { select(it) }
    }

    // MARK: - Field, Suggestions, Site Search

    /** A locked private tab on screen: nothing that names its page opens before it is unlocked. */
    private fun heldByLock(): Boolean {
        if (!locked || active?.isPrivate != true) return false
        onRequestBiometricUnlock?.invoke()
        return true
    }

    fun edit() {
        if (heldByLock()) return
        site = null
        val cur = active?.address
        val initial = if (cur != null) {
            Engine.wordsIn(cur, Prefs.customEngine) ?: cur
        } else ""
        updateTyped(initial)
        holding = false
        editing = true
    }

    fun dismissField() {
        editing = false
    }

    fun updateTyped(value: String) {
        if (site == null) {
            val ds = SiteSearch.doubleSpaced(value)
            if (ds != null) {
                val named = SiteSearch.match(ds)
                if (named != null) {
                    enterSite(named)
                    return
                }
            }
        }
        typed = value
        guess()
    }

    fun enterSite(named: SearchSite) {
        Feel.tick()
        siteOffer = null
        site = named
        typed = ""
        offers = emptyList()
        searches = emptyList()
        ending = null
    }

    fun leaveSite() {
        site = null
        guess()
    }

    fun submit() {
        val s = site
        if (s != null) {
            val words = typed.trim()
            val url = if (words.isEmpty()) s.home else s.url(words)
            if (url == null) {
                refusals++
                return
            }
            if (active == null) newTab()
            typingTab()?.let { navigateTab(it, url) }
            editing = false
            remember()
            return
        }

        val target = if (ending != null) {
            Address.destination(completed)
        } else {
            Address.destination(typed)
        }
        if (target == null) {
            refusals++
            return
        }
        if (active == null) newTab()
        typingTab()?.let { navigateTab(it, target) }
        editing = false
        remember()
    }

    /** What a page needs in place before it loads: scripts, desktop mode, text size. */
    private fun prepareLoad(tab: Tab, wv: SearchWebView, url: String) {
        tab.heading = url
        armScripts(tab, url)
        val prefs = Sites.prefs(url, private = tab.isPrivate)
        wv.applyDesktopMode(prefs.desktop == true)
        if (!tab.isPrivate) tab.textZoom = prefs.zoom ?: 1.0
        wv.applyTextZoom(tab.textZoom)
    }

    internal fun navigateTab(tab: Tab, url: String) {
        if (!Address.mayLoad(url)) return
        tab.go(url, activity) { configureWebView(tab, it) }
    }

    private fun wakeTab(tab: Tab) {
        val activity = activity ?: return
        tab.wake(activity) { configureWebView(tab, it) }
    }

    /** Never overwrite a pinned tab's address when typing a new search/URL from it. */
    private fun typingTab(): Tab? {
        val here = active ?: return null
        if (here.pin == null) return here
        here.capture(Dusk.frameIsDark)
        val fresh = Tab()
        tabs.add(fresh)
        activeId = fresh.id
        return fresh
    }

    fun takeSuggestion(offer: Suggestion) {
        if (offer.tabId != null) {
            val target = tabs.firstOrNull { it.id == offer.tabId }
            if (target != null) {
                editing = false
                dropBlank(leaving = target)
                select(target)
                return
            }
        }
        typingTab()?.let { navigateTab(it, offer.url) }
        editing = false
        remember()
    }

    private fun guess() {
        val words = typed.trim()
        if (words.isEmpty() || site != null) {
            offers = emptyList()
            searches = emptyList()
            ending = null
            siteOffer = null
            suggestJob?.cancel()
            return
        }

        siteOffer = SiteSearch.match(words)
        val open = openTabSuggestions(words)
        val taken = open.map { it.key }.toMutableSet()
        val marked = bookmarkSuggestions(words).filter { taken.add(it.key) }
        // Private tabs don't draw on browsing history, as nothing they do is written to it.
        val private = active?.isPrivate == true
        val places = if (private) emptyList() else history.suggestions(typed, limit = 4).filter { taken.add(it.key) }
        offers = (open + marked + places).take(4)
        ending = if (private) null else history.completion(typed, places)
        fetchEngineSuggestions(words)
    }

    private fun bookmarkSuggestions(words: String): List<Suggestion> {
        val needle = words.lowercase()
        if (needle.length < 2) return emptyList()
        return Bookmarks.flat(Bookmarks.roots).mapNotNull { mark ->
            val raw = mark.url ?: return@mapNotNull null
            val key = Address.pretty(raw).lowercase()
            val bare = if (key.startsWith("www.")) key.removePrefix("www.") else key
            if (bare.startsWith(needle) || bare.contains(".$needle") || mark.title.lowercase().contains(needle)) {
                Suggestion(bare, mark.title, raw)
            } else null
        }.take(2)
    }

    private fun openTabSuggestions(words: String): List<Suggestion> {
        val needle = words.lowercase()
        if (needle.length < 2) return emptyList()
        val isPriv = active?.isPrivate ?: false
        return tabs.mapNotNull { tab ->
            if (tab.id == activeId || tab.isPrivate != isPriv) return@mapNotNull null
            val url = tab.address ?: return@mapNotNull null
            val key = Address.pretty(url).lowercase()
            val bare = if (key.startsWith("www.")) key.removePrefix("www.") else key
            if (bare.startsWith(needle) || bare.contains(".$needle") || tab.title.lowercase().contains(needle)) {
                Suggestion(bare, tab.title, url, tabId = tab.id)
            } else null
        }.take(2)
    }

    private fun fetchEngineSuggestions(words: String) {
        suggestJob?.cancel()
        if (!Prefs.engineSuggestions || active?.isPrivate == true || Address.url(words) != null) {
            searches = emptyList()
            return
        }
        val reqUrl = Prefs.engine.suggestionsUrl(words, Prefs.customSuggest) ?: run {
            searches = emptyList()
            return
        }
        val template = Prefs.searchTemplate
        suggestJob = Store.ioScope.launch {
            delay(120)
            val found = runCatching {
                val conn = (URL(reqUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 4000
                }
                try {
                    if (conn.responseCode in 200..299) {
                        Engine.parseSuggestions(conn.inputStream.bufferedReader().use { it.readText() })
                    } else emptyList()
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(emptyList())

            withContext(Dispatchers.Main) {
                if (typed.trim() != words) return@withContext
                searches = found.take(4).mapNotNull { phrase ->
                    Engine.url(phrase, template)?.let { url ->
                        Suggestion(key = phrase, title = "", url = url, isSearch = true)
                    }
                }
            }
        }
    }

    // MARK: - Page Menu Actions

    fun read(tab: Tab) {
        if (tab.isBlank) return
        if (tab.reading) {
            tab.reading = false
            tab.reload()
            return
        }
        val wv = tab.webView ?: return
        wv.evaluateJavascript(Reader.script(appContext)) { res ->
            if (res?.trim()?.removeSurrounding("\"") == "read") {
                tab.reading = true
                if (tab.dusked) {
                    wv.evaluateJavascript(Dusk.LET_GO, null)
                    tab.dusked = false
                    wv.setBackgroundColor(Color.TRANSPARENT)
                }
                mainHandler.postDelayed({ tab.readEdge(force = true) }, 150L)
            } else {
                Feel.refuse()
                say("Nothing to read here")
            }
        }
    }

    fun toggleShieldForSite(tab: Tab) {
        val url = tab.address ?: return
        val host = Address.hostOrNull(url) ?: return
        val pause = !Shield.isPaused(host, private = tab.isPrivate)
        Shield.pause(host, pause, private = tab.isPrivate)
        sayRaw(tr(if (pause) "Ads allowed on %s" else "Ads blocked on %s", Address.host(url)))
        armScripts(tab, url)
        if (pause) {
            tab.webView?.evaluateJavascript(Shield.COSMETIC_REMOVE_SCRIPT, null)
            tab.webView?.evaluateJavascript(Zap.sheetScript("search-shield", ""), null)
        }
        tab.reload()
    }

    fun applyShieldToAllTabs() {
        for (tab in tabs) {
            val url = tab.address ?: continue
            armScripts(tab, url)
            if (!Shield.isActiveFor(Address.hostOrNull(url), private = tab.isPrivate)) {
                tab.webView?.evaluateJavascript(Shield.COSMETIC_REMOVE_SCRIPT, null)
                tab.webView?.evaluateJavascript(Zap.sheetScript("search-shield", ""), null)
            }
        }
    }

    fun copyAddress(tab: Tab) {
        val url = tab.address ?: return
        copyText(url)
        say("Address copied")
    }

    fun copyText(text: String) {
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Address", text))
    }

    /**
     * Privacy-safe clipboard presence check: NEVER reads clip contents, so Android 12+
     * does NOT show "Search pasted from your clipboard" when opening the Held menu.
     */
    fun hasClipboardText(): Boolean {
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        if (!cm.hasPrimaryClip()) return false
        val desc = cm.primaryClipDescription ?: return false
        return desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) ||
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST)
    }

    fun clipboardText(): String? {
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(appContext)?.toString()?.takeIf { it.isNotBlank() }
    }

    fun pasteAndGo() {
        val text = clipboardText()
        val url = text?.let { Address.destination(it) }
        if (url == null) {
            say("Nothing to paste")
            return
        }
        holding = false
        if (active == null) newTab()
        typingTab()?.let { navigateTab(it, url) }
        editing = false
        remember()
    }

    fun share(tab: Tab) {
        val url = tab.address ?: return
        onShareUrl?.invoke(url, tab.title.takeIf { it.isNotBlank() })
    }

    fun printOrPdf(tab: Tab) {
        onPrintTab?.invoke(tab)
    }

    // MARK: - Find on Page

    fun startFind() {
        if (showingTabs || editing || active?.isBlank != false || heldByLock()) return
        holding = false
        stopZap()
        finding = true
        findQuery = ""
        findCurrentMatch = 0
        findTotalMatches = 0
    }

    fun updateFind(query: String) {
        findQuery = query
        val wv = active?.webView ?: return
        if (query.isEmpty()) {
            wv.clearMatches()
            findCurrentMatch = 0
            findTotalMatches = 0
        } else {
            wv.findAllAsync(query)
        }
    }

    fun findNext(forward: Boolean) {
        active?.webView?.findNext(forward)
    }

    fun stopFind() {
        if (!finding) return
        finding = false
        findQuery = ""
        findCurrentMatch = 0
        findTotalMatches = 0
        active?.webView?.clearMatches()
    }

    // MARK: - Zoom & Desktop

    fun zoom(tab: Tab, step: Int) {
        val steps = Sites.zooms
        val here = steps.indexOfFirst { kotlin.math.abs(it - tab.textZoom) < 0.01 }.takeIf { it >= 0 }
            ?: steps.indexOf(1.0)
        val next = if (step == 0) 1.0 else steps[(here + step).coerceIn(0, steps.lastIndex)]
        tab.textZoom = next
        tab.webView?.applyTextZoom(next)
        if (!tab.isPrivate) {
            Sites.change(tab.address) { it.copy(zoom = if (next == 1.0) null else next) }
        }
    }

    fun toggleDesktop(tab: Tab) {
        val url = tab.address ?: return
        val on = !(Sites.prefs(url, private = tab.isPrivate).desktop ?: false)
        Sites.change(url, private = tab.isPrivate) { it.copy(desktop = if (on) true else null) }
        tab.webView?.applyDesktopMode(on)
        tab.reload()
    }

    // MARK: - Hide Elements (Zap)

    fun startZap(tab: Tab) {
        if (tab.address == null) return
        siteSheet = false
        holding = false
        if (peekedVeil != null) {
            peekedVeil = null
            unpeekVeil(tab)
        }
        zapping = Zapping(tabId = tab.id)
        Feel.tick()
        tab.webView?.evaluateJavascript("${Zap.pickerScript}\nwindow.__searchZap.on();", null)
    }

    fun stopZap() {
        val zap = zapping ?: return
        zapping = null
        tabs.firstOrNull { it.id == zap.tabId }?.webView
            ?.evaluateJavascript("window.__searchZap && window.__searchZap.off(true);", null)
    }

    fun zapWider() = zapCall("wider")
    fun zapNarrower() = zapCall("narrower")
    fun zapHide() = zapCall("hide")

    fun zapUndo() {
        val zap = zapping ?: return
        val last = zap.taken.lastOrNull() ?: return
        val tab = tabs.firstOrNull { it.id == zap.tabId } ?: return
        zapping = zap.copy(taken = zap.taken.dropLast(1))
        forgetVeil(last, tab)
        Feel.tick()
    }

    private fun zapCall(fn: String) {
        val zap = zapping ?: return
        tabs.firstOrNull { it.id == zap.tabId }?.webView
            ?.evaluateJavascript("window.__searchZap && window.__searchZap.$fn();", null)
    }

    internal fun onZapMessage(tab: Tab, jsonStr: String, origin: Uri) {
        mainHandler.post {
            val zap = zapping ?: return@post
            if (zap.tabId != tab.id) return@post
            // Said by a page since left: not about the one here now.
            if (!origin.host.equals(Address.hostOrNull(tab.address), ignoreCase = true)) return@post
            val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return@post
            if (obj.optBoolean("off", false)) {
                zapping = null
                return@post
            }
            val picked = obj.optJSONObject("picked")
            if (picked != null) {
                Feel.tick()
                zapping = zap.copy(
                    label = picked.optString("label").takeIf { it.isNotEmpty() },
                    note = picked.optString("note").takeIf { it.isNotEmpty() },
                    wider = picked.optBoolean("wider", false),
                    narrower = picked.optBoolean("narrower", false),
                )
                return@post
            }
            val selector = obj.optString("selector")
            if (selector.isEmpty() || !Zap.isPlain(selector)) return@post
            val veil = Veil(
                selector = selector,
                label = obj.optString("label").ifEmpty { selector },
                note = obj.optString("note").takeIf { it.isNotEmpty() },
            )
            zapping = zap.copy(
                label = null,
                note = null,
                wider = false,
                narrower = false,
                taken = zap.taken + selector,
            )
            if (tab.isPrivate) {
                val list = passingVeils.getOrPut(tab.id) { mutableListOf() }
                if (list.none { it.selector == selector }) {
                    list.add(veil)
                    passingVeilsRevision++
                }
            } else {
                Sites.change(tab.address) { prefs ->
                    val list = prefs.allVeils.toMutableList()
                    if (list.none { it.selector == selector }) list.add(veil)
                    prefs.withVeils(list)
                }
            }
            rehide(tab)
            armScripts(tab, tab.address)

            tab.webView?.evaluateJavascript(Zap.showsScript(selector)) { res ->
                if (res == "true") {
                    zapping = zapping?.copy(taken = zapping!!.taken.filterNot { it == selector })
                    forgetVeil(selector, tab)
                    Feel.refuse()
                    say("The page keeps that on screen. Try Wider.")
                }
            }
        }
    }

    fun veils(tab: Tab): List<Veil> =
        Sites.prefs(tab.address).allVeils + (passingVeils[tab.id] ?: emptyList())

    private fun hidingCss(tab: Tab, sparing: String? = null): String =
        veils(tab).filter { it.selector != sparing }.joinToString("\n") { Zap.rule(it.selector) }

    private fun rehide(tab: Tab) {
        tab.webView?.evaluateJavascript(Zap.sheetScript("search-hidden", hidingCss(tab)), null)
    }

    fun restoreVeil(veil: Veil, tab: Tab) {
        forgetVeil(veil.selector, tab)
        Feel.tick()
    }

    fun restoreAllVeils(tab: Tab) {
        peekedVeil = null
        if (passingVeils.remove(tab.id) != null) passingVeilsRevision++
        // A private tab only edits a site record that already exists; it never starts one.
        if (!tab.isPrivate || Sites.prefs(tab.address).allVeils.isNotEmpty()) {
            Sites.change(tab.address) { it.withVeils(emptyList()) }
        }
        unpeekVeil(tab)
        armScripts(tab, tab.address)
        Feel.tick()
    }

    private fun forgetVeil(selector: String, tab: Tab) {
        if (peekedVeil == selector) peekedVeil = null
        if (passingVeils[tab.id]?.removeAll { it.selector == selector } == true) passingVeilsRevision++
        if (!tab.isPrivate || Sites.prefs(tab.address).allVeils.any { it.selector == selector }) {
            Sites.change(tab.address) { prefs ->
                prefs.withVeils(prefs.allVeils.filterNot { it.selector == selector })
            }
        }
        unpeekVeil(tab)
        armScripts(tab, tab.address)
    }

    fun peekVeil(veil: Veil, tab: Tab) {
        if (peekedVeil == veil.selector) {
            peekedVeil = null
            unpeekVeil(tab)
            return
        }
        peekedVeil = veil.selector
        tab.webView?.evaluateJavascript(
            Zap.peekScript(hidingCss(tab, sparing = veil.selector), veil.selector),
            null,
        )
    }

    fun unpeekVeil(tab: Tab) {
        tab.webView?.evaluateJavascript(Zap.sheetScript("search-hidden", hidingCss(tab)) + Zap.UNPEEK, null)
    }

    // MARK: - Dusk (Dark Pages)

    fun canDusk(tab: Tab): Boolean = Dusk.active && Dusk.frameIsDark && Dusk.host(tab.address) != null

    fun setDusk(on: Boolean, tab: Tab) {
        val host = Dusk.host(tab.address) ?: return
        if (tab.isPrivate) {
            tab.webView?.evaluateJavascript(Dusk.forced(appContext, host, on), null)
        } else {
            Dusk.choose(on, host, tab.duskNative)
            redusk()
        }
    }

    fun redusk() {
        for (tab in tabs) {
            if (tab.isBlank) continue
            armScripts(tab, tab.address)
            val host = Dusk.host(tab.address)
            tab.webView?.evaluateJavascript(Dusk.update(appContext, host), null)
            if (!tab.loading && !tab.waking) tab.webView?.let { refreshPageCanvas(tab, it) }
        }
    }

    /** Restore the browser's default page canvas only after content has committed.
     * Explicit web backgrounds paint above it; do not inject or override site CSS.
     */
    private fun refreshPageCanvas(tab: Tab, view: WebView, expectedUrl: String? = view.url) {
        if (tab.dusked || expectedUrl == null || view.url != expectedUrl || tab.failure != null || tab.webView !== view || !view.isAttachedToWindow) return
        val probe = """
            (function() {
              if (!document.documentElement) return null;
              var scheme = getComputedStyle(document.documentElement).colorScheme.split(/\s+/);
              return scheme.indexOf('dark') >= 0 && (scheme.indexOf('light') < 0 || matchMedia('(prefers-color-scheme: dark)').matches);
            })()
        """.trimIndent()
        view.evaluateJavascript(probe) { result ->
            // Avoid recoloring a replaced tab, failed navigation, or a stale async callback.
            if (tab.dusked || tab.webView !== view || view.url != expectedUrl || tab.failure != null || !view.isAttachedToWindow) return@evaluateJavascript
            val color = when (result) {
                "true" -> android.graphics.Color.rgb(18, 18, 18)
                "false" -> android.graphics.Color.WHITE
                else -> return@evaluateJavascript
            }
            view.setBackgroundColor(color)
        }
    }

    private fun duskLook(tab: Tab) {
        val wv = tab.webView ?: return
        val host = Dusk.host(wv.url) ?: return
        if (tab.dusked || tab.duskNative != null || tab.failure != null) return
        if (!wv.isAttachedToWindow || wv.width <= 0 || wv.height <= 0) return
        // Document-start registration can miss the current navigation. The same
        // idempotent engine measures this committed document, including a native
        // dark page on a host where a previous page happened to be light.
        Dusk.documentScript(appContext, host)?.let { wv.evaluateJavascript(it, null) }
    }

    internal fun onDuskMessage(tab: Tab, jsonStr: String, isPage: Boolean) {
        mainHandler.post {
            val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return@post
            if (obj.optBoolean("frame", false)) {
                tab.webView?.evaluateJavascript(Dusk.tellFrames(tab.dusked), null)
                return@post
            }
            if (!isPage) return@post
            val on = obj.optBoolean("on", false)
            val dark = obj.optBoolean("dark", false)
            if (obj.optBoolean("known", false)) {
                tab.duskNative = dark
                if (!tab.isPrivate) {
                    Dusk.host(tab.address)?.let { Dusk.saw(it, dark) }
                }
            }
            tab.dusked = on
            // While Search darkens the page its canvas is dark too; otherwise it's the page's own.
            if (on) {
                tab.webView?.setBackgroundColor(Color.rgb(23, 23, 23))
            } else if (!tab.loading && !tab.waking) {
                tab.webView?.let { refreshPageCanvas(tab, it) }
            }
            tab.webView?.evaluateJavascript(Dusk.tellFrames(on), null)
            mainHandler.postDelayed({ tab.readEdge() }, 150L)
            mainHandler.postDelayed({ tab.readEdge() }, 500L)
        }
    }

    // MARK: - Peek

    private fun clearSelection(tab: Tab?) {
        tab?.webView?.evaluateJavascript("window.getSelection && window.getSelection().removeAllRanges();", null)
    }

    fun startPeek(url: String, opener: Tab?) {
        if (peek != null || zapping != null) return
        val activity = activity ?: return
        val tab = Tab(isPrivate = opener?.isPrivate ?: false)
        val wv = tab.ensureWebView(activity) { configureWebView(tab, it, forPeek = true) }
        wv.isPeekMode = true
        wv.onPeekTap = { keepPeek(behind = false) }
        tab.go(url, activity) { configureWebView(tab, it, forPeek = true) }
        clearSelection(opener)
        Feel.nudge()
        peek = PeekState(tab = tab, url = url)
    }

    fun keepPeek(behind: Boolean) {
        val p = peek ?: return
        val kept = p.tab
        clearSelection(active)
        kept.webView?.let { wv ->
            wv.isPeekMode = false
            wv.onPeekTap = null
            attachInteractiveCallbacks(kept, wv)
        }
        val insertAt = (activeIndex?.plus(1) ?: tabs.size).coerceAtMost(tabs.size)
        kept.openerId = activeId
        tabs.add(insertAt, kept)
        peek = null
        if (behind) {
            Feel.tick()
            say("Opened behind")
        } else {
            active?.capture(Dusk.frameIsDark)
            activeId = kept.id
            privateView = kept.isPrivate
            chrome.unfold()
        }
        remember()
    }

    fun dropPeek() {
        clearSelection(active)
        val gone = peek?.tab ?: return
        peek = null
        mainHandler.postDelayed({ gone.close() }, 300L)
    }

    // MARK: - Private Lock

    fun lockPrivateIfNeeded() {
        if (Prefs.lockPrivate && tabs.any { it.isPrivate }) {
            locked = true
            // Previews would show locked pages; they're retaken once the tabs are seen again.
            tabs.filter { it.isPrivate }.forEach { it.snapshot = null }
            if (active?.isPrivate == true) {
                // What is open over the page names it too.
                holding = false
                siteSheet = false
                editing = active?.isBlank == true
                updateTyped("")
                dropPeek()
                stopZap()
                stopFind()
                pendingPermission?.onDeny?.invoke()
                mediaPermissions?.close()
            }
        }
    }

    fun askToUnlockIfNeeded() {
        val onScreen = if (showingTabs) privateView else active?.isPrivate == true
        if (locked && onScreen) {
            onRequestBiometricUnlock?.invoke()
        }
    }

    fun unlockPrivate() {
        locked = false
    }

    // MARK: - Toast

    fun say(text: String, actionLabel: String? = null, action: (() -> Unit)? = null) {
        sayRaw(tr(text), actionLabel?.let { tr(it) }, if (actionLabel != null) action else null)
    }

    fun sayRaw(text: String, actionLabel: String? = null, action: (() -> Unit)? = null) {
        toastJob?.cancel()
        toast = ToastMessage(text, actionLabel, action)
        toastJob = Store.ioScope.launch {
            delay(if (action == null) 1800L else 5000L)
            withContext(Dispatchers.Main) { toast = null }
        }
    }

    fun takeToast() {
        val t = toast ?: return
        val act = t.action ?: return
        toastJob?.cancel()
        toast = null
        act()
    }

    // MARK: - Sync

    override val deviceTabs: DeviceTabs
        get() = DeviceTabs(
            name = FolderSync.deviceName,
            platform = "android",
            tabs = tabs.mapNotNull { tab ->
                if (tab.isPrivate || tab.pin != null) return@mapNotNull null
                val url = tab.address ?: return@mapNotNull null
                if (!url.startsWith("http", ignoreCase = true)) return@mapNotNull null
                DevicePage(url = url, title = tab.title)
            },
        )

    override val pinDefs: List<PinDef>
        get() = tabs.mapNotNull { tab ->
            if (tab.isPrivate) return@mapNotNull null
            val letter = tab.pin ?: return@mapNotNull null
            if (tab.pinId == null) tab.pinId = UUID.randomUUID().toString().uppercase()
            val home = tab.pinHome ?: tab.address ?: return@mapNotNull null
            PinDef(
                id = tab.pinId!!,
                letter = letter,
                home = home,
                title = tab.title,
                name = tab.pinName,
            )
        }

    fun refreshSync() = FolderSync.soon(appContext, delayMs = 0)

    fun chooseSyncSpace(spaceId: String) {
        Prefs.updateSyncSpace(spaceId)
        refreshSync()
    }

    fun publishSync() = FolderSync.soon(appContext)

    override fun adoptPins(defs: List<PinDef>, dropping: Boolean) {
        val kept = mutableListOf<Tab>()
        val existingPinned = tabs.filter { it.pin != null }.toMutableList()
        for (def in defs) {
            val matchIdx = existingPinned.indexOfFirst { it.pinId.equals(def.id, ignoreCase = true) }
                .takeIf { it >= 0 }
                ?: existingPinned.indexOfFirst {
                    it.pinId == null && (it.pinHome ?: it.address).equals(def.home, ignoreCase = true)
                }
            if (matchIdx >= 0) {
                val tab = existingPinned.removeAt(matchIdx)
                tab.pinId = def.id
                tab.pin = def.letter
                tab.pinName = def.name
                tab.pinHome = def.home
                kept.add(tab)
            } else {
                val tab = Tab()
                tab.pin = def.letter
                tab.pinId = def.id
                tab.pinName = def.name
                tab.pinHome = def.home
                tab.restore(def.home, def.title)
                tab.icon = Favicons.cached(def.home)
                if (tab.icon == null) Favicons.prefetch(def.home)
                kept.add(tab)
            }
        }
        if (dropping) {
            existingPinned.forEach { it.close() }
        } else {
            existingPinned.forEach {
                it.pin = null
                it.pinId = null
                it.pinHome = null
                it.pinName = null
            }
        }
        val loose = tabs.filter { tab -> tab.pin == null && kept.none { it === tab } && existingPinned.none { it === tab } }
        tabs.clear()
        tabs.addAll(kept)
        if (!dropping) tabs.addAll(existingPinned)
        tabs.addAll(loose)
        if (tabs.isEmpty()) {
            val fresh = Tab()
            tabs.add(fresh)
            activeId = fresh.id
        } else if (tabs.none { it.id == activeId }) {
            activeId = tabs.first().id
        }
        remember()
    }

    // MARK: - WebView Configuration & Delegates

    private val onScreen: Boolean
        get() = (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true

    fun ensureActiveReady() {
        val tab = active ?: return
        if (tab.needsReload && tab.failure != null) return
        wakeTab(tab)
    }

    internal fun armScripts(tab: Tab, url: String?) {
        val wv = tab.webView ?: return
        val host = Address.hostOrNull(url)
        val scripts = mutableListOf(DocumentStartScript(LINK_CALLOUT_SCRIPT))

        if (Shield.isActiveFor(host, private = tab.isPrivate)) {
            scripts.add(DocumentStartScript(Shield.cosmeticScript))
            scripts.add(DocumentStartScript(YouTubeAds.pageScript(appContext), Shield.youtubeOrigins))
            scripts.add(DocumentStartScript(YouTubeAds.skipperScript(appContext), Shield.youtubeOrigins))
        }
        val duskHost = Dusk.host(url)
        Dusk.documentScript(appContext, duskHost)?.let { scripts.add(DocumentStartScript(it)) }

        val css = hidingCss(tab)
        if (css.isNotEmpty()) {
            scripts.add(DocumentStartScript(Zap.sheetScript("search-hidden", css)))
        }
        // Lets a site's own install button work, unless the site is installed already.
        if (!tab.isPrivate && !wv.isPeekMode && WebApps.covering(url) == null) {
            scripts.add(DocumentStartScript(Installer.INSTALL_PROMPT_SCRIPT))
        }

        wv.setDocumentStartScripts(scripts)
    }

    private fun attachInteractiveCallbacks(tab: Tab, wv: SearchWebView) {
        wv.onScrollEvent = { ev ->
            if (tab.id == activeId) chrome.follow(ev)
        }
        wv.onScrollReadEdge = {
            if (tab.id == activeId) tab.readEdge(force = false)
        }
        wv.onPullProgress = { p ->
            tab.pull = p
        }
        wv.onPullRefresh = {
            Feel.tick()
            tab.reload()
        }
        wv.onPeekLink = { link ->
            startPeek(link, tab)
        }
        wv.onSwipeProgress = { sp ->
            if (tab.id == activeId) swipeProgress = sp
        }
        wv.onSwipeNavigate = { isBack ->
            Feel.tick()
            if (isBack) tab.back() else tab.forward()
        }
    }

    private fun configureWebView(tab: Tab, wv: SearchWebView, forPeek: Boolean = false) {
        wv.onBeforeLoad = { url -> prepareLoad(tab, wv, url) }
        tab.address?.let { prepareLoad(tab, wv, it) } ?: armScripts(tab, null)
        wv.isZapActive = { zapping?.tabId == tab.id }

        wv.listen("SearchZapBridge") { json, origin, _ -> onZapMessage(tab, json, origin) }
        wv.listen("SearchDuskBridge", anyFrame = true) { json, _, isPage -> onDuskMessage(tab, json, isPage) }

        wv.setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
            if (tab.id == activeId) {
                findCurrentMatch = if (numberOfMatches > 0) activeMatchOrdinal + 1 else 0
                findTotalMatches = numberOfMatches
            }
        }

        if (!forPeek) {
            attachInteractiveCallbacks(tab, wv)
        }

        if (!forPeek && !tab.isPrivate) {
            wv.listen("SearchInstallBridge") { _, _, _ ->
                mainHandler.post {
                    // Only for the tab on screen, and only right after the person touched it.
                    val touched = System.currentTimeMillis() - wv.lastTouchMs < 5_000L
                    if (tab.id == activeId && tab.webView === wv && touched && installer.offer == null) {
                        installer.offer(tab, fromPage = true)
                    } else {
                        wv.evaluateJavascript("window.__searchInstallChoice && window.__searchInstallChoice('dismissed')", null)
                    }
                }
            }
        }

        wv.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            Downloads.start(
                context = appContext,
                url = url,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = mimetype,
                referer = tab.address,
                cookieManager = wv.profileCookieManager,
            ) { err ->
                say(err)
            }
            if (!tab.hasCommittedPage && !tab.canGoBack && tab.pin == null) {
                close(tab)
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val reqUri = request.url ?: return null
                if (request.isForMainFrame) return null
                // Off for the site on screen is off for everything in it, its frames included.
                if (!Shield.isActiveFor(Address.hostOrNull(tab.address), private = tab.isPrivate)) return null
                val referer = request.requestHeaders?.get("Referer") ?: request.requestHeaders?.get("referer")
                val pageUri = (referer ?: tab.address)?.let { runCatching { Uri.parse(it) }.getOrNull() }
                if (Shield.shouldBlock(reqUri, pageUri, isForMainFrame = false, private = tab.isPrivate)) {
                    return Shield.blockedResponse()
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: return false
                if (wv.isPeekMode && request.hasGesture()) {
                    return true // links inside Peek don't navigate away; tap promotes to full tab
                }
                if (scheme !in setOf("http", "https", "about", "data", "blob", "file")) {
                    if (arriving?.tab === tab) {
                        arriving = null
                        mainHandler.post { tab.close() }
                    }
                    // External app links (mailto:, tel:, intent://, etc.) only open from a user gesture.
                    if (!request.hasGesture()) return true
                    ExternalLinks.open(appContext, uri, view::loadUrl)
                    return true
                }
                if (request.isForMainFrame) {
                    val targetUrl = uri.toString()
                    if (!settleArrival(tab, targetUrl)) return true
                    prepareLoad(tab, wv, targetUrl)
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (!settleArrival(tab, url ?: "about:blank")) return
                tab.loading = true
                tab.failure = null
                tab.reading = false
                tab.dusked = false
                tab.duskNative = null
                wv.setBackgroundColor(Color.TRANSPARENT)
                tab.hasManifest = false
                if (!url.isNullOrBlank() && url != "about:blank") {
                    showAddress(tab, view)
                    tab.icon = Favicons.cached(url)
                    prepareLoad(tab, wv, url)
                }
                tab.canGoBack = view.canGoBack()
                tab.canGoForward = view.canGoForward()
                remember()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank() && url != "about:blank") {
                    view?.let { showAddress(tab, it) }
                    tab.canGoBack = view?.canGoBack() == true
                    tab.canGoForward = view?.canGoForward() == true
                    wv.evaluateJavascript(Dusk.AGAIN, null)
                }
            }

            override fun onScaleChanged(view: WebView?, oldScale: Float, newScale: Float) {
                super.onScaleChanged(view, oldScale, newScale)
                wv.updateZoomScale(newScale)
            }

            override fun onPageCommitVisible(view: WebView, url: String?) {
                tab.waking = false
                if (!url.isNullOrBlank() && url != "about:blank") tab.hasCommittedPage = true
                tab.readEdge(force = false)
                val css = hidingCss(tab)
                if (css.isNotEmpty()) wv.evaluateJavascript(Zap.sheetScript("search-hidden", css), null)
                val shieldCss = Shield.cosmeticCssFor(url, private = tab.isPrivate)
                if (shieldCss.isNotEmpty()) wv.evaluateJavascript(Zap.sheetScript("search-shield", shieldCss), null)
                refreshPageCanvas(tab, view, url)
                mainHandler.postDelayed({ duskLook(tab) }, 350L)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                tab.loading = false
                tab.waking = false
                tab.progress = 1f
                tab.canGoBack = view.canGoBack()
                tab.canGoForward = view.canGoForward()
                if (url != view.url) {
                    // A load that was stopped, or answered without a page, "finishes" under its own
                    // address while the page before it stays: that one's address is the true one.
                    showAddress(tab, view)
                } else if (!url.isNullOrBlank() && url != "about:blank") {
                    tab.hasCommittedPage = true
                    tab.address = url
                    // WebView can also finish a main-frame network error page.
                    // Do not let a failed attempt replace a previously useful history destination.
                    if (!tab.isPrivate && tab.failure == null) {
                        history.record(url, tab.title)
                    }
                    Favicons.fetch(view, url, tab.isPrivate) { bmp -> tab.icon = bmp }
                    view.evaluateJavascript(Installer.HAS_MANIFEST_SCRIPT) { found -> tab.hasManifest = found == "true" }
                    val css = hidingCss(tab)
                    if (css.isNotEmpty()) wv.evaluateJavascript(Zap.sheetScript("search-hidden", css), null)
                    val shieldCss = Shield.cosmeticCssFor(url, private = tab.isPrivate)
                    if (shieldCss.isNotEmpty()) wv.evaluateJavascript(Zap.sheetScript("search-shield", shieldCss), null)
                    duskLook(tab)
                    refreshPageCanvas(tab, view, url)
                    tab.readEdge(force = true)
                    if (tab.id == activeId && !showingTabs) {
                        mainHandler.postDelayed({ tab.capture(Dusk.frameIsDark) }, 250L)
                    }
                }
                remember()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                val code = error.errorCode
                if (code == ERROR_UNSUPPORTED_SCHEME) return
                val failingUrl = request.url?.toString() ?: tab.address ?: return
                tab.loading = false
                tab.waking = false
                tab.edgeColor = null
                tab.bottomEdgeColor = null
                tab.failure = TabFailure(failingUrl, friendlyError(code, error.description?.toString()))
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                // Never let through. Android asks for images and frames too: one of those just stays
                // out of a page that is otherwise fine.
                handler.cancel()
                val failingUrl = error.url?.takeIf { it.isNotBlank() } ?: tab.address ?: return
                val forPage = view.url.isNullOrBlank() || listOfNotNull(tab.heading, view.url).any {
                    Address.sameDestination(it.substringBefore('#'), failingUrl.substringBefore('#'))
                }
                if (!forPage) return
                tab.loading = false
                tab.waking = false
                tab.edgeColor = null
                tab.bottomEdgeColor = null
                tab.failure = TabFailure(failingUrl, tr("The site's secure connection can't be trusted."))
            }

            // Without this, Android ends the whole app when a page's process crashes or is
            // reclaimed for memory.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                val url = tab.address
                tab.detachDeadWebView()
                tab.loading = false
                tab.waking = false
                if (arriving?.tab === tab) arriving = null
                if (peek?.tab === tab) peek = null
                if (url == null) return true
                val now = System.currentTimeMillis()
                val again = detail.didCrash() && now - tab.crashedMs < 30_000L
                if (detail.didCrash()) tab.crashedMs = now
                tab.needsReload = true
                if (again) {
                    // The page itself brings it down: say so rather than load it for ever.
                    tab.failure = TabFailure(url, tr("This page stopped working."))
                } else if (tab.id == activeId && onScreen) {
                    wakeTab(tab)
                }
                return true
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                tab.progress = newProgress / 100f
                if (tab.waking && newProgress >= 60) tab.waking = false
                if (newProgress >= 30) tab.readEdge(force = false)
                tab.canGoBack = view.canGoBack()
                tab.canGoForward = view.canGoForward()
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!title.isNullOrBlank() && title != "about:blank") {
                    tab.title = title
                }
            }

            override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
                if (icon != null && tab.icon == null) {
                    tab.icon = icon
                }
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val activity = activity ?: return false
                val hit = view.hitTestResult
                val isAnchor = hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                    hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                val openerUrl = view.url ?: tab.address
                // A tapped link and a sized window (a sign-in, a payment) always open. Any other
                // window a script asks for is held back until its address is known.
                val held = Shield.isActiveFor(Address.hostOrNull(openerUrl), private = tab.isPrivate) && !isDialog && !isAnchor
                if (held && !isUserGesture) {
                    say("Pop-up blocked")
                    return false
                }

                val child = Tab(isPrivate = tab.isPrivate)
                val childWv = child.ensureWebView(activity) { configureWebView(child, it) }
                if (held) {
                    arriving?.tab?.close()
                    arriving = Arrival(child, openerId = tab.id, openerUrl = openerUrl)
                    // Nothing loaded: the page is writing into the window itself.
                    mainHandler.postDelayed({ settleArrival(child, null) }, 1500L)
                } else {
                    showWindow(child, openerId = tab.id)
                }
                transport.webView = childWv
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                if (arriving?.tab === tab) {
                    arriving = null
                    mainHandler.post { tab.close() }
                    return
                }
                close(tab)
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val owner = activity
                val isCurrent = {
                    owner != null && !owner.isFinishing && !owner.isDestroyed &&
                        activity === owner && tab.webView === wv &&
                        tab.id == activeId && !wv.isPeekMode && (!tab.isPrivate || !locked)
                }
                val handler = mediaPermissions
                if (handler == null || !isCurrent()) {
                    request.deny()
                } else {
                    handler.request(request, private = tab.isPrivate, isCurrent = isCurrent)
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                mediaPermissions?.cancel(request)
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                if (callback == null) return
                if (tab.id != activeId || wv.isPeekMode || (tab.isPrivate && locked)) {
                    callback.invoke(origin, false, false)
                    return
                }
                val host = Address.host(origin ?: "").ifBlank { origin ?: "" }
                pendingPermission?.onDeny?.invoke()
                pendingPermission = SitePermissionPrompt(
                    host = host,
                    message = tr("Allow %s to use your location?", host),
                    onAllow = {
                        pendingPermission = null
                        val requester = onRequestRuntimePermissions
                        if (requester == null) {
                            callback.invoke(origin, false, false)
                        } else {
                            requester(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                ),
                            ) { granted ->
                                callback.invoke(origin, granted, false)
                            }
                        }
                    },
                    onDeny = {
                        pendingPermission = null
                        callback.invoke(origin, false, false)
                    },
                )
            }

            override fun onGeolocationPermissionsHidePrompt() {
                // The page that asked is gone.
                if (tab.id == activeId) pendingPermission = null
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean {
                val intent = runCatching { fileChooserParams.createIntent() }.getOrNull() ?: return false
                val handler = onRequestFileChooser ?: return false
                handler(filePathCallback, intent)
                return true
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                fullscreenView = view
                fullscreenCallback = callback
                onFullscreenChanged?.invoke(true)
            }

            override fun onHideCustomView() {
                fullscreenCallback?.onCustomViewHidden()
                fullscreenCallback = null
                fullscreenView = null
                onFullscreenChanged?.invoke(false)
                mainHandler.postDelayed({ tab.readEdge(force = true) }, 300L)
            }
        }
    }

    /** The address of the page on screen, never of one that is only on its way. */
    private fun showAddress(tab: Tab, view: WebView) {
        val shown = view.url
        if (!shown.isNullOrBlank() && shown != "about:blank") tab.address = shown
    }

    fun exitFullscreen(): Boolean {
        if (fullscreenView == null) return false
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        fullscreenView = null
        onFullscreenChanged?.invoke(false)
        mainHandler.postDelayed({ active?.readEdge(force = true) }, 300L)
        return true
    }

    /**
     * The first address of a window a script opened. False when it is an ad's pop-under, which is
     * dropped. The window stays the page's own, so a sign-in can still report back to its opener.
     */
    private fun settleArrival(tab: Tab, url: String?): Boolean {
        val arrival = arriving?.takeIf { it.tab === tab } ?: return true
        if (url == "about:blank") return true
        arriving = null
        if (url != null && isPopUnder(url, arrival.openerUrl, isUserGesture = true)) {
            mainHandler.post { tab.close() }
            say("Pop-up blocked", actionLabel = "Open") {
                openUrlInTab(url, private = tab.isPrivate, behind = false)
            }
            return false
        }
        showWindow(tab, arrival.openerId)
        return true
    }

    private fun showWindow(child: Tab, openerId: String) {
        active?.capture(Dusk.frameIsDark)
        val insertAt = (tabs.indexOfFirst { it.id == openerId }.takeIf { it >= 0 }?.plus(1) ?: tabs.size)
            .coerceAtMost(tabs.size)
        child.openerId = openerId
        tabs.add(insertAt, child)
        activeId = child.id
        privateView = child.isPrivate
        chrome.unfold()
        remember()
    }

    private fun isPopUnder(targetUrl: String?, openerUrl: String?, isUserGesture: Boolean): Boolean {
        if (!isUserGesture) return true
        val target = targetUrl ?: return false
        val targetUri = runCatching { Uri.parse(target) }.getOrNull() ?: return false
        val openerHost = Address.hostOrNull(openerUrl) ?: return false
        val there = targetUri.host?.lowercase() ?: return false
        val path = (targetUri.path ?: "").lowercase()
        val signing = listOf("accounts.", "login.", "auth.", "appleid.", "id.", "signin.", "sso.").any { there.startsWith(it) } ||
            listOf("oauth", "authorize", "/login", "/signin", "/sso", "/auth").any { path.contains(it) } ||
            Shield.registrableSite(there) in setOf("paypal.com", "stripe.com", "apple.com", "google.com", "microsoftonline.com", "live.com")
        if (signing) return false
        val ext = path.substringAfterLast('.', "")
        if (ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "pages", "numbers", "key", "epub")) return false
        return Shield.registrableSite(openerHost) != Shield.registrableSite(there)
    }

    private fun friendlyError(code: Int, fallback: String?): String {
        if (fallback?.contains("ERR_INTERNET_DISCONNECTED", ignoreCase = true) == true) {
            return tr("You're offline.")
        }
        return when (code) {
            WebViewClient.ERROR_HOST_LOOKUP -> tr("This site can't be found. Check the address.")
            WebViewClient.ERROR_TIMEOUT -> tr("The site took too long to answer.")
            WebViewClient.ERROR_CONNECT -> tr("The site isn't answering.")
            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> tr("The site's secure connection can't be trusted.")
            WebViewClient.ERROR_IO -> tr("You're offline.")
            else -> fallback?.takeIf { it.isNotBlank() } ?: tr("Could not load this page.")
        }
    }

    // MARK: - Session Persistence

    fun remember(now: Boolean = false) {
        if (now) {
            saveJob?.cancel()
            writeSession(buildShape())
            publishSync()
            return
        }
        saveJob?.cancel()
        saveJob = Store.ioScope.launch {
            delay(1000L)
            val shape = withContext(Dispatchers.Main) { buildShape() }
            writeSession(shape)
            publishSync()
        }
    }

    private fun buildShape(): SessionShape {
        val kept = tabs.filter { !it.isPrivate && it.address?.startsWith("http", ignoreCase = true) == true }
        val now = System.currentTimeMillis()
        val entries = kept.map { tab ->
            val stateB64 = tab.saveStateBytes()?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
            SessionEntry(
                url = tab.address!!,
                title = tab.title,
                pin = tab.pin,
                key = tab.key,
                seenMs = if (tab.id == activeId) now else tab.seenMs,
                pinId = tab.pinId,
                home = tab.pinHome,
                pinName = tab.pinName,
                stateBase64 = stateB64,
            )
        }
        val activeIdx = kept.indexOfFirst { it.id == activeId }
        return SessionShape(tabs = entries, active = activeIdx)
    }

    private fun readSession(): SessionShape {
        val file = Store.file("session.json")
        if (!file.exists()) return SessionShape()
        return runCatching { Store.json.decodeFromString<SessionShape>(file.readText()) }
            .getOrDefault(SessionShape())
    }

    private fun writeSession(shape: SessionShape) {
        val bytes = Store.json.encodeToString(shape).toByteArray(Charsets.UTF_8)
        Store.writeAtomic(Store.file("session.json"), bytes)
    }

    private fun readClosed(): List<SessionEntry> {
        val file = Store.file("closed.json")
        if (!file.exists()) return emptyList()
        return runCatching { Store.json.decodeFromString<List<SessionEntry>>(file.readText()) }
            .getOrDefault(emptyList())
    }

    private fun writeClosed(list: List<SessionEntry>) {
        Store.writeAtomicAsync(Store.file("closed.json")) {
            Store.json.encodeToString(list).toByteArray(Charsets.UTF_8)
        }
    }

    companion object {
        internal fun shouldEndPrivateSession(remaining: List<Tab>): Boolean =
            remaining.none { it.isPrivate }

        private val LINK_CALLOUT_SCRIPT = """
            (function () {
              var css = 'a[href] { -webkit-touch-callout: none !important; -webkit-user-select: none !important; user-select: none !important; }' +
                ' a[href*=":"]:not([href^="http:"]):not([href^="https:"]):not([href^="/"]):not([href^="."]):not([href^="#"]):not([href^="?"]) { -webkit-touch-callout: default !important; -webkit-user-select: text !important; user-select: text !important; }';
              var apply = function () {
                try {
                  var s = new CSSStyleSheet();
                  s.replaceSync(css);
                  document.adoptedStyleSheets = document.adoptedStyleSheets.concat([s]);
                } catch (e) {
                  var el = document.createElement('style');
                  el.textContent = css;
                  (document.head || document.documentElement).appendChild(el);
                }
              };
              if (document.documentElement) apply();
              else document.addEventListener('DOMContentLoaded', apply, { once: true });
            })();
        """.trimIndent()

        fun printWebView(activity: Context, tab: Tab) {
            val wv = tab.webView ?: return
            val pm = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
            val jobName = tab.label.replace('/', '-').take(80)
            val adapter = wv.createPrintDocumentAdapter(jobName)
            pm.print(jobName, adapter, PrintAttributes.Builder().build())
        }
    }
}
