package com.searchbrowser.android.engine

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.searchbrowser.android.data.Prefs
import com.searchbrowser.android.data.Store
import com.searchbrowser.android.design.Feel
import kotlin.math.abs
import kotlin.math.roundToInt

sealed class ScrollEvent {
    data class By(val dyPx: Float) : ScrollEvent()
    data object Top : ScrollEvent()
    data object Rest : ScrollEvent()
}

data class SwipeProgress(
    val active: Boolean = false,
    val isBack: Boolean = true,
    val fraction: Float = 0f,
)

internal data class DocumentStartScript(
    val source: String,
    val origins: Set<String> = setOf("*"),
)

/**
 * Custom hardware-accelerated Android System WebView subclass tuned for Search:
 * - Zero-jank scroll delta reporting for Pill fold + custom pull-to-refresh
 * - Long-press link detection for live Peek preview
 * - Optional Swipe Anywhere back/forward with horizontal-scroll awareness
 * - Document-start script injection via androidx.webkit (Shield, YouTubeAds, Veils, Dusk)
 * - Isolated Private Profile via ProfileStore when supported
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
class SearchWebView(
    activity: Activity,
    val isPrivate: Boolean,
) : WebView(activity) {

    var onScrollEvent: ((ScrollEvent) -> Unit)? = null
    var onScrollReadEdge: (() -> Unit)? = null
    var onPullProgress: ((Float) -> Unit)? = null
    var onPullRefresh: (() -> Unit)? = null
    var onPeekLink: ((String) -> Unit)? = null
    var onSwipeProgress: ((SwipeProgress) -> Unit)? = null
    var onSwipeNavigate: ((Boolean) -> Unit)? = null
    var isZapActive: () -> Boolean = { false }
    var isPeekMode: Boolean = false
    var onPeekTap: (() -> Unit)? = null
    internal var onBeforeLoad: ((String) -> Unit)? = null
    /** When the person last touched the page: lets a page ask for things only right after a tap. */
    @Volatile var lastTouchMs: Long = 0L

    private val defaultUserAgent: String
    private val touchSlop get() = ViewConfiguration.get(context).scaledTouchSlop
    private val density get() = resources.displayMetrics.density
    private val pullReachPx get() = 80f * density
    private val swipeReachPx get() = 110f * density
    private val swipeFlickVelocityPx get() = 700f * density
    private val edgeDeadzonePx get() = 28f * density

    private val docStartHandlers = mutableListOf<ScriptHandler>()
    private var documentStartScripts = emptyList<DocumentStartScript>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var velocityTracker: VelocityTracker? = null
    private var scrollIdleRunnable: Runnable? = null

    // Touch tracking
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var downTime = 0L
    private var startedAtTop = false
    private var pulling = false
    private var pullCrossed = false
    private var swiping = false
    private var swipeBack = true
    private var swipeCrossed = false
    private var swipeDecided = false
    private var longPressTriggered = false
    private var longPressRunnable: Runnable? = null
    private var currentZoomScale: Float = density

    val profileCookieManager: CookieManager
        get() = if (isPrivate) WebViewCompat.getProfile(this).cookieManager else CookieManager.getInstance()

    init {
        setBackgroundColor(Color.TRANSPARENT)
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = false

        // Private tabs have cookies and storage of their own. Never caught: a private page that can't
        // have them must not load with the normal ones. Browser doesn't open any without
        // [privateSupported].
        if (isPrivate) {
            Store.prefs.edit().putBoolean(PRIVATE_LEFTOVERS, true).apply()
            WebViewCompat.setProfile(this, privateProfileName)
        }

        defaultUserAgent = browserUserAgent(settings.userAgentString)
        settings.apply {
            userAgentString = defaultUserAgent
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            // Pages have no business with other apps' content:// addresses; picked files don't need it.
            allowContentAccess = false
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = if (isPrivate) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
        }
        // Let Dusk own smart darkening instead of Android's algorithmic inversion
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            runCatching { WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false) }
        }

        val cm = profileCookieManager
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(this, !isPrivate)
    }

    fun updateZoomScale(newScale: Float) {
        if (newScale > 0f) currentZoomScale = newScale
    }

    fun applyDesktopMode(desktop: Boolean) {
        val targetUa = if (desktop) DESKTOP_UA else defaultUserAgent
        if (settings.userAgentString != targetUa) {
            settings.userAgentString = targetUa
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
        }
    }

    fun applyTextZoom(zoom: Double) {
        val pct = (zoom * 100.0).roundToInt().coerceIn(50, 300)
        if (settings.textZoom != pct) {
            settings.textZoom = pct
        }
    }

    /**
     * Installs document-start scripts using WebViewCompat.addDocumentStartJavaScript
     * (runs before page scripts & first frame, matching WKUserScript(.atDocumentStart)).
     */
    internal fun setDocumentStartScripts(scripts: List<DocumentStartScript>) {
        if (scripts == documentStartScripts ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) return

        docStartHandlers.forEach { runCatching { it.remove() } }
        docStartHandlers.clear()
        for (script in scripts) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(this, script.source, script.origins)
            }.onSuccess { handler ->
                docStartHandlers.add(handler)
            }
        }
        documentStartScripts = if (docStartHandlers.size == scripts.size) scripts else emptyList()
    }

    override fun loadUrl(url: String) {
        onBeforeLoad?.invoke(url)
        super.loadUrl(url)
    }

    /**
     * Lets page scripts call `window.[name].postMessage(text)`. Every page and frame sees the
     * object, so unless [anyFrame], only the page itself is listened to, never a frame in it.
     */
    fun listen(name: String, anyFrame: Boolean = false, onMessage: (text: String, origin: Uri, isPage: Boolean) -> Unit) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(this, name, setOf("*")) { _, message, origin, isPage, _ ->
            val text = message.takeIf { it.type == WebMessageCompat.TYPE_STRING }?.data
            if (text != null && (isPage || anyFrame)) onMessage(text, origin, isPage)
        }
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs)
        // The keyboard shouldn't learn what is typed in a private page.
        if (isPrivate) outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        return connection
    }

    fun captureSnapshot(fillColor: Int): Bitmap? {
        if (width <= 0 || height <= 0) return null
        return runCatching {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            canvas.drawColor(fillColor)
            canvas.translate(-scrollX.toFloat(), -scrollY.toFloat())
            draw(canvas)
            bmp
        }.getOrNull()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (isPeekMode) return
        val dy = (t - oldt).toFloat()
        if (t <= 2) {
            onScrollEvent?.invoke(ScrollEvent.Top)
        } else if (abs(dy) > 0.5f) {
            onScrollEvent?.invoke(ScrollEvent.By(dy))
        }
        onScrollReadEdge?.invoke()
        scheduleScrollIdle()
    }

    private fun scheduleScrollIdle() {
        scrollIdleRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!pulling && !swiping) {
                onScrollEvent?.invoke(ScrollEvent.Rest)
            }
        }
        scrollIdleRunnable = r
        mainHandler.postDelayed(r, 140L)
    }

    private fun cancelWebViewTouch(x: Float, y: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, x, y, 0)
        super.onTouchEvent(cancel)
        cancel.recycle()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP) {
            lastTouchMs = System.currentTimeMillis()
        }
        if (isPeekMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = System.currentTimeMillis()
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop
                    if (!moved && System.currentTimeMillis() - downTime < 350) {
                        onPeekTap?.invoke()
                        return true
                    }
                }
            }
            return super.onTouchEvent(event)
        }

        if (isZapActive()) {
            return super.onTouchEvent(event)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                downX = event.x
                downY = event.y
                lastY = event.y
                downTime = System.currentTimeMillis()
                startedAtTop = scrollY <= 2
                pulling = false
                pullCrossed = false
                swiping = false
                swipeCrossed = false
                swipeDecided = false
                longPressTriggered = false
                scheduleLongPress(event.x, event.y)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // Multi-touch (pinch zoom): cancel peek long-press and swipe/pull.
                cancelPeekLongPress()
                if (swiping) {
                    swiping = false
                    swipeCrossed = false
                    onSwipeProgress?.invoke(SwipeProgress(active = false))
                }
                if (pulling) {
                    pulling = false
                    pullCrossed = false
                    onPullProgress?.invoke(0f)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                lastY = event.y

                if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    cancelPeekLongPress()
                }

                // Pull to refresh at top of page
                if (startedAtTop && !swiping && event.pointerCount == 1 &&
                    dy > touchSlop && abs(dy) > abs(dx) * 1.3f && scrollY <= 2
                ) {
                    if (!pulling) {
                        pulling = true
                        cancelWebViewTouch(event.x, event.y)
                    }
                    val p = ((dy - touchSlop) / pullReachPx).coerceIn(0f, 1.15f)
                    val crossed = p >= 1f
                    if (crossed != pullCrossed) {
                        pullCrossed = crossed
                        Feel.cross()
                    }
                    onPullProgress?.invoke(p.coerceAtMost(1f))
                    return true
                } else if (pulling) {
                    val p = ((dy - touchSlop) / pullReachPx).coerceIn(0f, 1f)
                    val crossed = p >= 1f
                    if (crossed != pullCrossed) {
                        pullCrossed = crossed
                        Feel.cross()
                    }
                    onPullProgress?.invoke(p)
                    return true
                }

                // Swipe anywhere to go back / forward
                if (!pulling && !swipeDecided && Prefs.swipeAnywhere && event.pointerCount == 1 &&
                    (abs(dx) > touchSlop * 1.5f || abs(dy) > touchSlop * 1.5f)
                ) {
                    swipeDecided = true
                    val awayFromEdge = downX > edgeDeadzonePx && downX < width - edgeDeadzonePx
                    val clearlySideways = abs(dx) > abs(dy) * 1.6f
                    val wantBack = dx > 0
                    val canNav = if (wantBack) canGoBack() else canGoForward()
                    val pageScrollsSide = canScrollHorizontally(if (wantBack) -1 else 1)
                    if (awayFromEdge && clearlySideways && canNav && !pageScrollsSide) {
                        swiping = true
                        swipeBack = wantBack
                        swipeCrossed = false
                        cancelWebViewTouch(event.x, event.y)
                    }
                }

                if (swiping) {
                    val travel = dx * (if (swipeBack) 1f else -1f)
                    val frac = (travel / swipeReachPx).coerceAtLeast(0f)
                    val crossed = frac >= 1f
                    if (crossed != swipeCrossed) {
                        swipeCrossed = crossed
                        Feel.cross()
                    }
                    onSwipeProgress?.invoke(
                        SwipeProgress(
                            active = true,
                            isBack = swipeBack,
                            fraction = frac,
                        )
                    )
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelPeekLongPress()
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                val dx = event.x - downX
                val dy = event.y - downY
                var consumed = false
                if (pulling) {
                    val shouldRefresh = event.actionMasked == MotionEvent.ACTION_UP &&
                        (dy - touchSlop) >= pullReachPx
                    pulling = false
                    pullCrossed = false
                    onPullProgress?.invoke(0f)
                    if (shouldRefresh) onPullRefresh?.invoke()
                    consumed = true
                }
                if (swiping) {
                    val travel = dx * (if (swipeBack) 1f else -1f)
                    val dirSpeed = vx * (if (swipeBack) 1f else -1f)
                    val shouldNav = event.actionMasked == MotionEvent.ACTION_UP &&
                        (travel >= swipeReachPx || (travel > swipeReachPx * 0.45f && dirSpeed > swipeFlickVelocityPx))
                    val backDir = swipeBack
                    swiping = false
                    swipeCrossed = false
                    onSwipeProgress?.invoke(SwipeProgress(active = false, isBack = backDir, fraction = if (shouldNav) 1.5f else 0f))
                    if (shouldNav) onSwipeNavigate?.invoke(backDir)
                    consumed = true
                }
                scheduleScrollIdle()
                if (consumed || longPressTriggered) {
                    longPressTriggered = false
                    return true
                }
            }
        }

        return super.onTouchEvent(event)
    }

    private fun scheduleLongPress(x: Float, y: Float) {
        cancelPeekLongPress()
        val r = Runnable {
            if (pulling || swiping || isZapActive()) return@Runnable
            val hit = hitTestResult
            val directUrl = when (hit.type) {
                HitTestResult.SRC_ANCHOR_TYPE, HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> hit.extra
                else -> null
            }
            if (!directUrl.isNullOrBlank() && (directUrl.startsWith("http://") || directUrl.startsWith("https://"))) {
                triggerPeek(directUrl)
                return@Runnable
            }
            // Fallback DOM probe for complex SPA links (account for page zoom scale).
            val scale = currentZoomScale.coerceAtLeast(0.5f)
            val cssX = x / scale
            val cssY = y / scale
            val probe = "(function(x,y){var e=document.elementFromPoint(x,y);var a=e&&e.closest&&e.closest('a[href]');return a&&/^https?:/.test(a.href)?a.href:null;})($cssX,$cssY)"
            evaluateJavascript(probe) { res ->
                val cleaned = res?.trim()?.removeSurrounding("\"")
                if (!cleaned.isNullOrBlank() && cleaned != "null" && cleaned.startsWith("http")) {
                    triggerPeek(cleaned)
                }
            }
        }
        longPressRunnable = r
        // Fire slightly before Android WebView's 400ms text-selection long-press threshold
        mainHandler.postDelayed(r, 350L)
    }

    private fun triggerPeek(url: String) {
        longPressTriggered = true
        cancelWebViewTouch(downX, downY)
        onPeekLink?.invoke(url)
    }

    private fun cancelPeekLongPress() {
        longPressRunnable?.let { mainHandler.removeCallbacks(it) }
        longPressRunnable = null
    }

    fun teardown() {
        cancelPeekLongPress()
        scrollIdleRunnable?.let { mainHandler.removeCallbacks(it) }
        scrollIdleRunnable = null
        velocityTracker?.recycle()
        velocityTracker = null
        docStartHandlers.forEach { runCatching { it.remove() } }
        docStartHandlers.clear()
        onBeforeLoad = null
        onScrollEvent = null
        onScrollReadEdge = null
        onPullProgress = null
        onPullRefresh = null
        onPeekLink = null
        onSwipeProgress = null
        onSwipeNavigate = null
        stopLoading()
        // pauseTimers() would also pause every surviving tab's WebView.
        onPause()
        (parent as? ViewGroup)?.removeView(this)
        destroy()
    }

    companion object {
        private const val PRIVATE_PROFILE_PREFIX = "SearchPrivateProfile"
        private const val PRIVATE_LEFTOVERS = "private.leftovers"

        /**
         * The profile of the private tabs open now. WebView can't delete a profile once it has been
         * used in this process, so each private session gets its own and never sees an earlier one's.
         */
        private var privateProfileName = newPrivateProfileName()

        /** Whether this phone's WebView can keep private tabs' cookies and storage apart. */
        val privateSupported: Boolean
            get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

        private fun newPrivateProfileName() = PRIVATE_PROFILE_PREFIX + java.util.UUID.randomUUID().toString().replace("-", "")
        const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /** Without WebView's own marks, so sign-in pages treat Search as the full browser it is. */
        fun browserUserAgent(userAgent: String): String =
            userAgent.replace("; wv)", ")").replace("; wv;", ";").replace(" Version/4.0 ", " ")

        /**
         * The cookie store a tab's requests use. Call on the main thread. Null when a private
         * tab's profile doesn't exist yet (so it has no cookies).
         */
        fun cookieManager(isPrivate: Boolean): android.webkit.CookieManager? {
            if (!isPrivate) {
                return runCatching { android.webkit.CookieManager.getInstance() }.getOrNull()
            }
            return runCatching { ProfileStore.getInstance().getProfile(privateProfileName)?.cookieManager }.getOrNull()
        }

        /**
         * Ends the private session, once its tabs are closed: what its sites stored is cleared now,
         * and the emptied profile's files go at the next start ([deletePrivateLeftovers]).
         */
        fun clearPrivateProfile() {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
            if (!Store.prefs.getBoolean(PRIVATE_LEFTOVERS, true)) return
            val ended = privateProfileName
            privateProfileName = newPrivateProfileName()
            runCatching {
                ProfileStore.getInstance().getProfile(ended)?.let { profile ->
                    profile.cookieManager.removeAllCookies(null)
                    profile.cookieManager.flush()
                    profile.webStorage.deleteAllData()
                    profile.geolocationPermissions.clearAll()
                }
            }
        }

        /**
         * Deletes the profiles of earlier private sessions, also those cut short when Android ended
         * the app. Call at start, before any private tab: a profile in use can't be deleted.
         */
        fun deletePrivateLeftovers() {
            if (!Store.prefs.getBoolean(PRIVATE_LEFTOVERS, true)) return
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
            runCatching {
                val store = ProfileStore.getInstance()
                store.allProfileNames.filter { it.startsWith(PRIVATE_PROFILE_PREFIX) }.forEach { store.deleteProfile(it) }
                Store.prefs.edit().putBoolean(PRIVATE_LEFTOVERS, false).apply()
            }
        }
    }
}
