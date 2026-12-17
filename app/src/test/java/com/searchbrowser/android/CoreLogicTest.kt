package com.searchbrowser.android

import com.searchbrowser.android.browser.Tab
import java.net.URL
import com.searchbrowser.android.engine.SearchWebView
import com.searchbrowser.android.data.Downloads
import com.searchbrowser.android.data.Address
import com.searchbrowser.android.data.Bookmark
import com.searchbrowser.android.data.Bookmarks
import com.searchbrowser.android.data.Engine
import com.searchbrowser.android.data.FolderSync
import com.searchbrowser.android.data.PinDef
import com.searchbrowser.android.data.SpaceInfo
import com.searchbrowser.android.data.SitePrefs
import com.searchbrowser.android.data.SiteSearch
import com.searchbrowser.android.data.Sites
import com.searchbrowser.android.data.Veil
import com.searchbrowser.android.design.Strings
import com.searchbrowser.android.engine.Shield
import com.searchbrowser.android.ui.balancedPinRows
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {

    @Test
    fun addressParsesUrlsAndSearches() {
        assertEquals("https://example.com", Address.url("example.com"))
        assertEquals("https://news.ycombinator.com/item?id=1", Address.url("news.ycombinator.com/item?id=1"))
        assertEquals("http://localhost:3000", Address.url("localhost:3000"))
        assertEquals("http://192.168.1.5/admin", Address.url("192.168.1.5/admin"))
        assertEquals("https://github.com/driceroland/Search-iOS", Address.url("https://github.com/driceroland/Search-iOS"))
        assertNull(Address.url("hello world"))
        assertNull(Address.url("user@example.com"))
        assertNull(Address.url("javascript:alert(1)"))
        assertNull(Address.url("data:text/html,hi"))
        assertEquals("github.com/driceroland/Search-iOS", Address.pretty("https://www.github.com/driceroland/Search-iOS"))
        assertEquals("github.com", Address.host("https://www.github.com/driceroland/Search-iOS"))
        assertEquals("example.com", Address.host("https://EXAMPLE.COM/"))
        assertEquals("localhost:8081", Address.site("http://localhost:8081/b/"))
        assertEquals("example.com", Address.site("https://www.example.com:443/x"))
        assertEquals("example.com", Address.site("http://example.com:80/"))
        assertEquals("example.com:8443", Address.site("https://example.com:8443/"))
    }

    @Test
    fun engineTemplatesSuggestionsAndQueryExtraction() {
        assertTrue(Engine.accepts("https://kagi.com/search?q=%s"))
        assertFalse(Engine.accepts("https://kagi.com/search"))
        assertFalse(Engine.accepts("ftp://example.com/?q=%s"))
        assertEquals(
            "https://www.google.com/search?q=kotlin%20compose",
            Engine.url("kotlin compose", Engine.GOOGLE.template("")),
        )
        val openSearch = Engine.parseSuggestions("""["kot",["kotlin","kotlin coroutines"]]""")
        assertEquals(listOf("kotlin", "kotlin coroutines"), openSearch)
        val qwant = Engine.parseSuggestions("""{"data":{"items":[{"value":"search browser"}]}}""")
        assertEquals(listOf("search browser"), qwant)

        // Query extraction for search refinement across engines & country domains
        assertEquals("kotlin compose", Engine.wordsIn("https://www.google.com/search?q=kotlin+compose", ""))
        assertEquals("bonjour", Engine.wordsIn("https://www.google.fr/search?q=bonjour", ""))
        assertEquals("android browser", Engine.wordsIn("https://duckduckgo.com/?q=android+browser", ""))
        assertEquals("rust", Engine.wordsIn("https://kagi.com/search?q=rust", ""))
        assertEquals("custom query", Engine.wordsIn("https://search.example.org/?term=custom+query", "https://search.example.org/?term=%s"))
        assertNull(Engine.wordsIn("https://en.wikipedia.org/wiki/Smartphone", ""))
    }

    @Test
    fun customEngineSuggestionsAddress() {
        // Empty or unusable: a custom engine still sends nothing.
        assertNull(Engine.CUSTOM.suggestionsUrl("kotlin", ""))
        assertNull(Engine.CUSTOM.suggestionsUrl("kotlin", "http://example.com/suggest?q=%s"))
        assertNull(Engine.CUSTOM.suggestionsUrl("kotlin", "https://example.com/suggest"))
        assertFalse(Engine.suggestionAccepts("http://example.com/suggest?q=%s"))
        // https with %s, typed without its scheme, or copied with {searchTerms}.
        assertEquals(
            "https://example.com/suggest?q=kotlin%20compose",
            Engine.CUSTOM.suggestionsUrl("kotlin compose", "https://example.com/suggest?q=%s"),
        )
        assertEquals(
            "https://example.com/ac?q=rust",
            Engine.CUSTOM.suggestionsUrl("rust", "  example.com/ac?q=%s "),
        )
        assertEquals(
            "https://example.com/ac?q=rust",
            Engine.CUSTOM.suggestionsUrl("rust", "https://example.com/ac?q={searchTerms}"),
        )
        assertTrue(Engine.suggestionAccepts("example.com/ac?q={searchTerms}"))
        // Built-in engines ignore the custom address.
        assertEquals(
            "https://duckduckgo.com/ac/?type=list&q=rust",
            Engine.DUCKDUCKGO.suggestionsUrl("rust", "https://example.com/ac?q=%s"),
        )
    }

    @Test
    fun siteSearchMatchingAndDoubleSpace() {
        assertEquals("YouTube", SiteSearch.match("yt")?.name)
        assertEquals("Reddit", SiteSearch.match("red")?.name)
        assertEquals("GitHub", SiteSearch.match("gh")?.name)
        assertEquals("Google", SiteSearch.match("goo")?.name)
        assertEquals("Google Maps", SiteSearch.match("google m")?.name)
        assertEquals("Wikipedia", SiteSearch.match("wiki")?.name)
        assertNull(SiteSearch.match("a"))

        assertEquals("reddit", SiteSearch.doubleSpaced("reddit  "))
        assertEquals("reddit", SiteSearch.doubleSpaced("reddit. "))
        assertNull(SiteSearch.doubleSpaced("reddit "))
    }

    @Test
    fun shieldBlockingRulesAndYoutubeParity() {
        assertEquals("example.com", Shield.registrableSite("sub.example.com"))
        assertEquals("bbc.co.uk", Shield.registrableSite("news.bbc.co.uk"))
        assertEquals("localhost", Shield.registrableSite("localhost"))

        // Third-party ad & tracker domains blocked
        assertTrue(Shield.shouldBlock("pagead2.googlesyndication.com", "/pagead/js/adsbygoogle.js", "", "news.ycombinator.com"))
        assertTrue(Shield.shouldBlock("www.google-analytics.com", "/g/collect", "", "example.com"))
        assertTrue(Shield.shouldBlock("cdn.taboola.com", "/libtrc/loader.js", "", "cnn.com"))

        // First-party assets allowed
        assertFalse(Shield.shouldBlock("cdn.example.com", "/app.js", "", "www.example.com"))
        assertFalse(Shield.shouldBlock("en.wikipedia.org", "/wiki/Smartphone", "", "en.wikipedia.org"))

        // YouTube first-party ad endpoints & IMA SDK blocked
        assertTrue(Shield.shouldBlock("www.youtube.com", "/api/stats/ads", "", "www.youtube.com"))
        assertTrue(Shield.shouldBlock("m.youtube.com", "/youtubei/v1/player/ad_break", "", "m.youtube.com"))
        assertTrue(Shield.shouldBlock("tv.youtube.com", "/api/stats/ads", "", "tv.youtube.com"))
        assertTrue(Shield.isYouTubeHost("player.embed.youtube-nocookie.com"))
        assertFalse(Shield.isYouTubeHost("youtube.com.example.org"))
        assertTrue("https://*.youtube.com" in Shield.youtubeOrigins)
        assertTrue("https://youtube.com" in Shield.youtubeOrigins)
        assertTrue(Shield.shouldBlock("www.youtube.com", "/api/stats/qoe", "docid=1&adformat=15", "www.youtube.com"))
        assertFalse(Shield.shouldBlock("www.youtube.com", "/api/stats/qoe", "docid=1", "www.youtube.com"))
        assertTrue(Shield.shouldBlock("imasdk.googleapis.com", "/js/sdkloader/ima3.js", "", "m.youtube.com"))

        // YouTube ad_status.js explicitly allowed on YouTube (anti-adblock probe)
        assertFalse(Shield.shouldBlock("static.doubleclick.net", "/instream/ad_status.js", "", "www.youtube.com"))
        // Still blocked on non-YouTube pages
        assertTrue(Shield.shouldBlock("static.doubleclick.net", "/instream/ad_status.js", "", "example.com"))
    }

    @Test
    fun navigationWithoutActivityKeepsTheDestination() {
        val tab = Tab()
        val destination = "https://example.com/path?value=1"

        tab.go(destination, activity = null) { error("A detached tab must not create a WebView") }

        assertEquals(destination, tab.address)
        assertNull(tab.webView)
        assertFalse(tab.isBlank)
    }

    @Test
    fun sitesKeyNormalizationAndPrefsEmptiness() {
        assertEquals("example.com", Sites.key("https://www.example.com/page"))
        assertEquals("news.ycombinator.com", Sites.key("https://NEWS.YCOMBINATOR.COM/"))
        assertNull(Sites.key(null))

        val empty = SitePrefs()
        assertTrue(empty.isEmpty)
        val withVeil = empty.withVeils(listOf(Veil(".banner", "Banner")))
        assertFalse(withVeil.isEmpty)
        assertTrue(withVeil.withVeils(emptyList()).isEmpty)
    }

    @Test
    fun tabParseCssColorHandlesRgbRgbaAndTransparency() {
        assertEquals(0xFFFFFFFF.toInt(), Tab.parseCssColor("rgb(255, 255, 255)"))
        assertEquals(0xFF141414.toInt(), Tab.parseCssColor("rgba(20, 20, 20, 1)"))
        assertEquals(0xFF0A84FF.toInt(), Tab.parseCssColor("rgba(10, 132, 255, 0.9)"))
        assertNull(Tab.parseCssColor("rgba(0, 0, 0, 0)"))
        assertNull(Tab.parseCssColor("rgba(255, 255, 255, 0.4)"))
        assertNull(Tab.parseCssColor(""))
        assertNull(Tab.parseCssColor("null"))
    }

    @Test
    fun balancedPinRowsFollowsSearchRule() {
        fun make(n: Int) = List(n) { Tab() }
        assertEquals(listOf(1), balancedPinRows(make(1)).map { it.size })
        assertEquals(listOf(4), balancedPinRows(make(4)).map { it.size })
        assertEquals(listOf(3, 2), balancedPinRows(make(5)).map { it.size })
        assertEquals(listOf(3, 3), balancedPinRows(make(6)).map { it.size })
        assertEquals(listOf(4, 3), balancedPinRows(make(7)).map { it.size })
        assertEquals(listOf(4, 4), balancedPinRows(make(8)).map { it.size })
    }

    @Test
    fun bookmarksUnionDeduplicatesByIdAndUrl() {
        val a = Bookmark(id = "1", title = "Example", url = "https://example.com")
        val b = Bookmark(id = "2", title = "Example Dup", url = "https://example.com")
        val c = Bookmark(id = "3", title = "Kotlin", url = "https://kotlinlang.org")
        val merged = Bookmarks.union(listOf(a), listOf(b, c))
        assertEquals(2, merged.size)
        assertEquals("1", merged[0].id)
        assertEquals("3", merged[1].id)
        assertNotNull(merged[1].url)
    }

    @Test
    fun frenchLocalizationMatchesSearchIos() {
        val fr = Locale.FRENCH
        val en = Locale.ENGLISH
        assertEquals("Favoris", Strings.tr("Bookmarks", locale = fr))
        assertEquals("Bookmarks", Strings.tr("Bookmarks", locale = en))
        assertEquals("Nouvel onglet privé", Strings.tr("New Private Tab", locale = fr))
        assertEquals("Fermer 3 onglets", Strings.tr("Close %d Tabs", 3, locale = fr))
        assertEquals("Rechercher sur YouTube", Strings.tr("Search %s", "YouTube", locale = fr))
        assertEquals("Bloquer pubs et traqueurs", Strings.tr("Block ads and trackers", locale = fr))
        assertEquals("Sombre", Strings.tr("Dark", locale = fr))
        assertEquals("Comme l'appareil", Strings.tr("Same as device", locale = fr))
        assertEquals("Comme le téléphone", Strings.tr("Same as phone", locale = fr))
        assertEquals(
            "Adresse des suggestions (facultatif)",
            Strings.tr("Suggestions address (optional)", locale = fr),
        )
        assertEquals(
            "Pas de suggestions tant que le moteur personnalisé n'a pas d'adresse de suggestions https.",
            Strings.tr("No suggestions until the custom engine has an https suggestions address.", locale = fr),
        )
    }

    @Test
    fun customEngineSuggestionsAndWrittenNormalizationMatchIos() {
        assertEquals("https://kagi.com/api/autosuggest?q=%s", Engine.written("kagi.com/api/autosuggest?q={searchTerms}"))
        assertEquals("https://example.com/s?q=%s", Engine.written("  https://example.com/s?q=%s  "))
        assertTrue(Engine.suggestionAccepts("https://example.com/suggest?q=%s"))
        assertTrue(Engine.suggestionAccepts("example.com/suggest?q={searchTerms}"))
        assertFalse(Engine.suggestionAccepts("http://example.com/suggest?q=%s"))
        assertFalse(Engine.suggestionAccepts("https://example.com/suggest"))
        assertFalse(Engine.suggestionAccepts(""))

        assertEquals(
            "https://example.com/suggest?q=hello%20world",
            Engine.CUSTOM.suggestionsUrl("hello world", custom = "example.com/suggest?q={searchTerms}"),
        )
        assertNull(Engine.CUSTOM.suggestionsUrl("hello", custom = ""))
        assertNull(Engine.CUSTOM.suggestionsUrl("hello", custom = "http://insecure.example/s?q=%s"))

        // RFC 3986 encoding preserves ~ and encodes *
        assertEquals("a~b%2Ac", Engine.encodeQuery("a~b*c"))
    }

    @Test
    fun addressHandlesUnescapedCharsAndStrictIpv4() {
        assertEquals("example.com", Address.host("https://www.example.com/search?q=a|b&arr[0]=1"))
        assertEquals("example.com/search", Address.pretty("https://www.example.com/search?q=a|b&arr[0]=1"))
        assertEquals("a|b", Engine.wordsIn("https://www.google.com/search?q=a|b&x=[1]", ""))
        assertNull(Address.url("+1.2.3.4"))
        assertNull(Address.url("-0.0.0.1"))
        assertEquals("https://1.2.3.4", Address.url("1.2.3.4"))
    }

    @Test
    fun syncPreservesMacPinFieldsChunksBookmarksAndCanonicalizes() {
        val rawPinsJson = """[{"id":"0E4B-1","letter":"M","home":"https://mail.google.com/","title":"Original Title","folder":"FOLDER-1","listed":true,"pair":"https://other.com/"}]"""
        val rawMap = FolderSync.extractRawPinObjects(rawPinsJson)
        val mergedJson = FolderSync.mergePinsWithRaw(
            listOf(PinDef(id = "0e4b-1", letter = "M", home = "https://mail.google.com/", title = "Changed Live Title")),
            rawMap,
        )
        assertTrue(mergedJson.contains(""""folder":"FOLDER-1""""))
        assertTrue(mergedJson.contains(""""listed":true"""))
        assertTrue(mergedJson.contains(""""pair":"https://other.com/""""))
        assertTrue(mergedJson.contains(""""title":"Original Title""""))

        // Chunked big bookmark list splits and merges same-id folders cleanly
        val bigFolder = Bookmark(
            id = "FOLDER-BIG",
            title = "Reading",
            children = (1..40).map { i ->
                Bookmark(id = "BM-$i", title = "Article Number $i With Long Title", url = "https://example.com/article/$i")
            },
        )
        val parts = FolderSync.splitBookmarks(listOf(bigFolder), limitBytes = 900)
        assertTrue(parts.size > 1)
        val reassembled = FolderSync.mergeBookmarkParts(parts)
        assertEquals(1, reassembled.size)
        assertEquals("FOLDER-BIG", reassembled[0].id)
        assertEquals(40, reassembled[0].children?.size)

        // Canonical JSON sorting eliminates false echoes
        assertEquals(
            FolderSync.canonicalJson("""{"b":1,"a":{"y":2,"x":3}}"""),
            FolderSync.canonicalJson("""{"a":{"x":3,"y":2},"b":1}"""),
        )

        // Case-insensitive pin union deduplicates Mac uppercase UUIDs against lowercase
        val union = FolderSync.unionPins(
            theirs = listOf(PinDef(id = "ABC-123", letter = "A", home = "https://a.com", title = "A")),
            ours = listOf(
                PinDef(id = "abc-123", letter = "A", home = "https://a.com", title = "A dup"),
                PinDef(id = "DEF-456", letter = "B", home = "https://b.com", title = "B"),
            ),
        )
        assertEquals(2, union.size)
    }

    @Test
    fun localAddressesUseHttpAndLookalikesDoNot() {
        assertEquals("http://127.0.0.1:8080", Address.url("127.0.0.1:8080"))
        assertEquals("http://172.20.0.4", Address.url("172.20.0.4"))
        assertEquals("https://172.32.0.4", Address.url("172.32.0.4"))
        assertEquals("http://[::1]:3000/", Address.url("[::1]:3000/"))
        assertEquals("https://192.168.example.com", Address.url("192.168.example.com"))
        assertEquals("https://10.example.com", Address.url("10.example.com"))
        assertNull(Address.url("[::1"))
        assertNull(Address.url("999.1.1.1"))
    }

    @Test
    fun siteSearchHomeKeepsItsSection() {
        val maps = SiteSearch.builtIn.first { it.name == "Google Maps" }
        assertEquals("https://www.google.com/maps", maps.home)
        val figma = SiteSearch.builtIn.first { it.name == "Figma Community" }
        assertEquals("https://www.figma.com/community", figma.home)
        val github = SiteSearch.builtIn.first { it.name == "GitHub" }
        assertEquals("https://www.github.com", github.home)
    }

    @Test
    fun pinSpaceFollowsTheSpacesJustRead() {
        val spaces = listOf(SpaceInfo("a", "Home"), SpaceInfo("b", "Work"))
        assertEquals("b", FolderSync.pinSpaceFor("b", spaces))
        assertEquals("a", FolderSync.pinSpaceFor("gone", spaces))
        assertEquals("gone", FolderSync.pinSpaceFor("gone", emptyList()))
        assertEquals(FolderSync.FIRST_SPACE_ID, FolderSync.pinSpaceFor(null, emptyList()))
    }

    @Test
    fun frenchCoversAppearanceChoices() {
        val french = Locale.FRENCH
        assertEquals("Comme l'appareil", Strings.tr("Same as device", locale = french))
        assertEquals("Comme le téléphone", Strings.tr("Same as phone", locale = french))
        assertEquals("Annuler", Strings.tr("Cancel", locale = french))
    }

    @Test
    fun downloadsTellOtherSitesOnlyWhereTheyCameFrom() {
        val page = "https://shop.example.com/orders/42?token=secret#top"
        fun to(url: String) = Downloads.refererFor(page, URL(url))
        assertEquals("https://shop.example.com/orders/42?token=secret", to("https://shop.example.com/file.pdf"))
        assertEquals("https://shop.example.com/", to("https://cdn.example.net/file.pdf"))
        assertNull(to("http://cdn.example.net/file.pdf"))
        assertNull(Downloads.refererFor(null, URL("https://cdn.example.net/file.pdf")))
        assertNull(Downloads.refererFor("about:blank", URL("https://cdn.example.net/file.pdf")))
    }

    @Test
    fun pinSpaceIgnoresTheCaseOfIds() {
        val spaces = listOf(SpaceInfo("AAAA", "Home"), SpaceInfo("BBBB", "Work"))
        assertEquals("BBBB", FolderSync.pinSpaceFor("bbbb", spaces))
        assertEquals("AAAA", FolderSync.pinSpaceFor("cccc", spaces))
    }

    @Test
    fun userAgentIsABrowsers() {
        val webView = "Mozilla/5.0 (Linux; Android 16; Pixel 9 Build/BP2A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/140.0.0.0 Mobile Safari/537.36"
        assertEquals(webView.replace("; wv", "").replace("Version/4.0 ", ""), SearchWebView.browserUserAgent(webView))
    }
}
