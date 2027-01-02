package com.searchbrowser.android

import com.searchbrowser.android.data.Address
import com.searchbrowser.android.data.OutsideFiles
import com.searchbrowser.android.data.WebAppManifests
import com.searchbrowser.android.data.Zap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What comes from other apps, other sites and sync is checked before Search acts on it. */
class BoundaryTest {
    private val me = "com.searchbrowser.android"

    @Test
    fun filesOfSearchItselfAreNeverSentToASite() {
        assertTrue(OutsideFiles.accepts("content", "com.android.providers.media.documents", me))
        assertTrue(OutsideFiles.accepts("content", "10@media", me))
        assertFalse(OutsideFiles.accepts("content", "$me.fileprovider", me))
        assertFalse(OutsideFiles.accepts("content", "0@$me.fileprovider", me))
        assertFalse(OutsideFiles.accepts("file", "", me))
        assertFalse(OutsideFiles.accepts("file", null, me))
        assertFalse(OutsideFiles.accepts(null, null, me))
    }

    @Test
    fun onlyPagesLoadFromBookmarksAndSync() {
        assertTrue(Address.mayLoad("https://example.com/"))
        assertTrue(Address.mayLoad("HTTP://example.com/"))
        assertTrue(Address.mayLoad("about:blank"))
        assertFalse(Address.mayLoad("javascript:alert(1)"))
        assertFalse(Address.mayLoad(" \tJavaScript:alert(1)"))
        assertFalse(Address.mayLoad("java\nscript:alert(1)"))
        assertFalse(Address.mayLoad("content://media/1"))
        assertFalse(Address.mayLoad("intent://x#Intent;end"))
        assertFalse(Address.mayLoad("example.com"))
    }

    @Test
    fun aHiddenElementIsASelectorAndNothingMore() {
        assertTrue(Zap.isPlain("#banner"))
        assertTrue(Zap.isPlain("div.ad > p:nth-of-type(2)"))
        assertTrue(Zap.isPlain("""div[data-testid="a\{b\}"]"""))
        assertFalse(Zap.isPlain("h1) {} body { background: red } :is(x"))
        assertFalse(Zap.isPlain("""a\\{color:red}"""))
        assertFalse(Zap.isPlain("a".repeat(3_000)))
    }

    @Test
    fun aPagesCookiesStayOnItsOrigin() {
        val page = "https://example.com/app/"
        assertTrue(WebAppManifests.sharesCookies("https://example.com/m.json", page))
        assertTrue(WebAppManifests.sharesCookies("https://example.com:443/m.json", page))
        assertFalse(WebAppManifests.sharesCookies("http://example.com/m.json", page))
        assertFalse(WebAppManifests.sharesCookies("https://example.com:8443/m.json", page))
        assertFalse(WebAppManifests.sharesCookies("https://cdn.example.com/m.json", page))
        assertFalse(WebAppManifests.sharesCookies("data:image/png;base64,AA==", page))
    }
}
