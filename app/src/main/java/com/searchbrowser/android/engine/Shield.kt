package com.searchbrowser.android.engine

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.searchbrowser.android.data.Store
import java.io.ByteArrayInputStream

/** Edits happen on the UI thread. Request interception reads immutable snapshots off it. */
internal class ShieldPauseStore {
    @Volatile private var saved: Set<String> = emptySet()
    @Volatile private var privateSession: Map<String, Boolean> = emptyMap()

    fun replaceSaved(hosts: Set<String>) {
        saved = hosts.map(::normalizeHost).filter { it.isNotEmpty() }.toSet()
    }

    fun isPaused(host: String?, private: Boolean = false): Boolean {
        if (host.isNullOrEmpty()) return false
        val session = privateSession
        val normal = saved
        if (private && session.isEmpty() || !private && normal.isEmpty()) return false
        // The most specific choice wins, so a subdomain can opt back into blocking.
        var site = normalizeHost(host)
        while (true) {
            if (private) session[site]?.let { return it }
            else if (site in normal) return true
            val dot = site.indexOf('.')
            if (dot < 0 || site.indexOf('.', dot + 1) < 0) return false
            site = site.substring(dot + 1)
        }
    }

    /** Only a normal tab returns a list of sites to persist. */
    fun pause(host: String, off: Boolean, private: Boolean = false): Set<String>? {
        val site = normalizeHost(host)
        if (site.isEmpty()) return null
        if (private) {
            privateSession = privateSession + (site to off)
            return null
        }
        saved = if (off) saved + site else saved - site
        return saved
    }

    fun clearPrivateSession() {
        privateSession = emptyMap()
    }

    private fun normalizeHost(host: String): String = host.lowercase().trimEnd('.').removePrefix("www.")
}

/**
 * Network-level + cosmetic ad & tracker blocker matching Search-iOS Shield.swift & YouTubeAds.swift.
 *
 * Enforced directly inside WebViewClient.shouldInterceptRequest before requests leave the device,
 * plus document-start cosmetic CSS injection for ad slots, Reddit promoted posts, and Google search ads.
 */
object Shield {
    private const val KEY_ENABLED = "shield.enabled"
    private const val KEY_PAUSED = "shield.paused"

    @Volatile
    var enabled: Boolean = true
        set(value) {
            field = value
            Store.prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    private val pauses = ShieldPauseStore()

    var revision by mutableIntStateOf(0)
        private set

    fun init() {
        enabled = Store.prefs.getBoolean(KEY_ENABLED, true)
        pauses.replaceSaved(Store.prefs.getStringSet(KEY_PAUSED, emptySet())?.toSet() ?: emptySet())
    }

    fun isPaused(host: String?, private: Boolean = false): Boolean =
        pauses.isPaused(host, private = private)

    fun pause(host: String, off: Boolean, private: Boolean = false) {
        val persisted = pauses.pause(host, off, private = private)
        if (persisted != null) {
            Store.prefs.edit().putStringSet(KEY_PAUSED, persisted).apply()
        }
        revision++
    }

    fun clearPrivateSession() {
        pauses.clearPrivateSession()
        revision++
    }

    fun isActiveFor(pageHost: String?, private: Boolean = false): Boolean =
        enabled && !isPaused(pageHost, private = private)

    /**
     * All 44 unwanted third-party ad/tracker domains from Shield.swift.
     */
    private val unwantedHosts: Set<String> = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "googletagservices.com", "google-analytics.com", "googletagmanager.com",
        "adservice.google.com", "amazon-adsystem.com", "adnxs.com", "adsrvr.org",
        "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
        "rubiconproject.com", "pubmatic.com", "openx.net", "casalemedia.com",
        "smartadserver.com", "sharethrough.com", "indexww.com", "bidswitch.net",
        "33across.com", "teads.tv", "moatads.com", "adroll.com",
        "scorecardresearch.com", "quantserve.com", "chartbeat.com",
        "hotjar.com", "mouseflow.com", "fullstory.com", "clarity.ms",
        "mixpanel.com", "amplitude.com", "segment.com", "segment.io",
        "branch.io", "appsflyer.com", "adjust.com", "analytics.tiktok.com",
        "connect.facebook.net", "ads-twitter.com", "analytics.twitter.com",
    )

    private val youtubeAdPaths = listOf(
        "/api/stats/ads", "/pagead/", "/ptracking", "/get_midroll_info",
        "/youtubei/v1/player/ad_break", "/pcs/activeview",
    )

    private val youtubeDomains = setOf("youtube.com", "youtube-nocookie.com")

    val youtubeOrigins = buildSet {
        for (domain in youtubeDomains) {
            for (scheme in listOf("https", "http")) {
                add("$scheme://$domain")
                add("$scheme://*.$domain")
            }
        }
    }

    private val genericSlots = listOf(
        ".adsbygoogle", "ins.adsbygoogle", "[id^=\"google_ads_\"]",
        "[id^=\"div-gpt-ad\"]", "[id^=\"taboola-\"]", "#taboola-below-article",
        "iframe[src*=\"doubleclick.net\"]", "iframe[src*=\"googlesyndication\"]",
        "iframe[src*=\"amazon-adsystem\"]",
        ".ad-slot", ".ad-slot-container", ".top-banner-ad-container",
        ".ad-leaderboard", ".ad-billboard", ".ad-giga", ".ad-mpu", ".ad-mrec",
        ".ad-unit", ".adunit", ".adslot", ".dfp-ad", ".gpt-ad", ".w_ad",
    )

    private val slotsBySite: List<Pair<List<String>, String>> = listOf(
        listOf("as.com", "elpais.com") to ".ad",
        listOf("theguardian.com") to ".top-fronts-banner-ad-container",
        listOf("independent.co.uk", "the-independent.com") to "#billboard-wrapper",
        listOf("cnn.com") to ".ad-slot-header__wrapper",
    )

    private val redditSelectors = listOf(
        "shreddit-ad-post", "shreddit-comments-page-ad", "shreddit-sidebar-ad",
        "shreddit-dynamic-ad-link", "comment-tree-ad", ".promotedlink",
    )

    private val googleAdSelectors = listOf(
        "#tads", "#tadsb", "#bottomads", "#atvcap", "[data-text-ad]",
        ".commercial-unit-mobile-top", ".commercial-unit-mobile-bottom",
    )

    private val emptyResponse: WebResourceResponse
        get() = WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /**
     * Fast O(host labels) check called on background IO threads from shouldInterceptRequest.
     */
    fun shouldBlock(
        requestUrl: Uri,
        pageUrl: Uri?,
        isForMainFrame: Boolean = false,
        private: Boolean = false,
    ): Boolean {
        if (isForMainFrame) return false
        val reqHost = requestUrl.host ?: return false
        return shouldBlock(
            reqHost = reqHost,
            reqPath = requestUrl.path ?: "",
            reqQuery = requestUrl.query ?: "",
            pageHost = pageUrl?.host,
            private = private,
        )
    }

    /**
     * Pure Kotlin network-blocking evaluation (used by both WebViewClient and JVM unit tests).
     */
    fun shouldBlock(
        reqHost: String,
        reqPath: String = "",
        reqQuery: String = "",
        pageHost: String? = null,
        private: Boolean = false,
    ): Boolean {
        val page = pageHost?.lowercase()
        if (!isActiveFor(page, private = private)) return false

        val host = reqHost.lowercase()
        val onYouTube = page != null && (
            page == "youtube.com" || page.endsWith(".youtube.com") ||
                page == "youtube-nocookie.com" || page.endsWith(".youtube-nocookie.com")
            )

        // YouTube's blocker check script (ad_status.js): explicitly allowed on YouTube pages.
        if (onYouTube && host == "static.doubleclick.net" && reqPath == "/instream/ad_status.js") {
            return false
        }

        // YouTube first-party ad paths & ad QoE stats
        if (host == "youtube.com" || host.endsWith(".youtube.com")) {
            if (youtubeAdPaths.any { reqPath.startsWith(it) }) return true
            if (reqPath == "/api/stats/qoe" && reqQuery.contains("adformat=")) return true
        }

        // Google ad paths & IMA SDK on YouTube pages
        if (onYouTube) {
            if ((host == "google.com" || host.endsWith(".google.com")) && reqPath.startsWith("/pagead/")) {
                return true
            }
            if (host == "imasdk.googleapis.com") return true
        }

        // Third-party unwanted ad & tracker networks
        if (!matchesDomainSet(host, unwantedHosts)) return false
        return page == null || registrableSite(host) != registrableSite(page)
    }

    fun blockedResponse(): WebResourceResponse = emptyResponse

    /**
     * Builds the cosmetic CSS string for a given page URL.
     */
    fun cosmeticCssFor(url: String?, private: Boolean = false): String {
        val uri = url?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val host = uri?.host?.lowercase()
        if (!isActiveFor(host, private = private)) return ""

        val selectors = ArrayList<String>(genericSlots.size + 12)
        selectors.addAll(genericSlots)

        if (host != null) {
            for ((domains, sel) in slotsBySite) {
                if (domains.any { d -> host == d || host.endsWith(".$d") }) {
                    selectors.add(sel)
                }
            }
            if (host == "reddit.com" || host.endsWith(".reddit.com")) {
                selectors.addAll(redditSelectors)
            }
            val path = uri.path ?: ""
            if ((host == "google.com" || host.startsWith("google.") || host.startsWith("www.google.")) &&
                path.startsWith("/search")
            ) {
                selectors.addAll(googleAdSelectors)
            }
        }

        return "${selectors.joinToString(", ")} { display: none !important; }"
    }

    /**
     * Document-start JS that applies Shield cosmetic CSS via adoptedStyleSheets / <style>.
     */
    val cosmeticScript: String by lazy {
        val genericJson = org.json.JSONObject.quote(genericSlots.joinToString(", ") + " { display: none !important; }")
        val redditJson = org.json.JSONObject.quote(redditSelectors.joinToString(", ") + " { display: none !important; }")
        val googleJson = org.json.JSONObject.quote(googleAdSelectors.joinToString(", ") + " { display: none !important; }")
        """
        (function() {
          var h = location.hostname.toLowerCase();
          var css = $genericJson;
          if (h === 'reddit.com' || h.endsWith('.reddit.com')) css += '\n' + $redditJson;
          if ((h === 'google.com' || /^(www\.)?google\.[a-z.]+$/.test(h)) && location.pathname.indexOf('/search') === 0) css += '\n' + $googleJson;
          if (h === 'as.com' || h.endsWith('.as.com') || h === 'elpais.com' || h.endsWith('.elpais.com')) css += '\n.ad { display: none !important; }';
          if (h === 'theguardian.com' || h.endsWith('.theguardian.com')) css += '\n.top-fronts-banner-ad-container { display: none !important; }';
          if (h === 'independent.co.uk' || h.endsWith('.independent.co.uk') || h === 'the-independent.com' || h.endsWith('.the-independent.com')) css += '\n#billboard-wrapper { display: none !important; }';
          if (h === 'cnn.com' || h.endsWith('.cnn.com')) css += '\n.ad-slot-header__wrapper { display: none !important; }';
          try {
            var s = window.__searchShieldSheet || (window.__searchShieldSheet = new CSSStyleSheet());
            s.replaceSync(css);
            if (document.adoptedStyleSheets.indexOf(s) < 0) {
              document.adoptedStyleSheets = document.adoptedStyleSheets.concat([s]);
            }
          } catch (e) {
            var el = document.getElementById('search-shield-cosmetic') || document.createElement('style');
            el.id = 'search-shield-cosmetic';
            el.textContent = css;
            if (!el.parentNode) (document.head || document.documentElement).appendChild(el);
          }
        })();
        """.trimIndent()
    }

    /** Removes live Shield cosmetic CSS immediately when Shield is turned off or paused. */
    const val COSMETIC_REMOVE_SCRIPT = """
        (function() {
          try {
            if (window.__searchShieldSheet) {
              window.__searchShieldSheet.replaceSync('');
            }
          } catch (e) {}
          var el = document.getElementById('search-shield-cosmetic');
          if (el) el.remove();
        })();
    """

    fun isYouTubeHost(host: String?): Boolean = host != null && matchesDomainSet(host.lowercase(), youtubeDomains)

    private fun matchesDomainSet(host: String, set: Set<String>): Boolean {
        if (set.contains(host)) return true
        var idx = host.indexOf('.')
        while (idx != -1 && idx + 1 < host.length) {
            val suffix = host.substring(idx + 1)
            if (set.contains(suffix)) return true
            idx = host.indexOf('.', idx + 1)
        }
        return false
    }

    /**
     * Registrable site helper matching Browser.site(_:) in Browser.swift.
     */
    fun registrableSite(host: String): String {
        val labels = host.lowercase().split('.').filter { it.isNotEmpty() }
        if (labels.size <= 2) return host.lowercase()
        val second = labels[labels.size - 2]
        val last = labels.last()
        val keep = if (last.length == 2 && second in setOf("co", "com", "org", "net", "ac", "gov", "edu", "ne", "or")) 3 else 2
        return labels.takeLast(keep).joinToString(".")
    }
}

object JsAssets {
    private val cache = HashMap<String, String>()

    fun load(context: Context, name: String): String {
        return cache.getOrPut(name) {
            context.assets.open("js/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }
}

object Reader {
    fun script(context: Context): String = JsAssets.load(context, "reader.js")
}

object YouTubeAds {
    fun pageScript(context: Context): String = JsAssets.load(context, "youtube_page.js")
    fun skipperScript(context: Context): String = JsAssets.load(context, "youtube_skipper.js")
}
