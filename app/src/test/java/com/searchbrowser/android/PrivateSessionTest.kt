package com.searchbrowser.android

import android.view.inputmethod.EditorInfo
import android.webkit.PermissionRequest
import com.searchbrowser.android.browser.Browser
import com.searchbrowser.android.browser.Tab
import com.searchbrowser.android.data.Choice
import com.searchbrowser.android.data.SitePrefs
import com.searchbrowser.android.data.SiteRecordMap
import com.searchbrowser.android.data.Sites
import com.searchbrowser.android.engine.Shield
import com.searchbrowser.android.engine.ShieldPauseStore
import com.searchbrowser.android.ui.withPrivateImeFlag
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateSessionTest {

    @After
    fun clearPrivateStores() {
        Sites.clearPrivateSession()
        Shield.clearPrivateSession()
    }

    @Test
    fun privateDesktopModeDoesNotReadOrOverwriteSavedChoices() {
        val saved = mapOf("example.com" to SitePrefs(desktop = true))
        val records = SiteRecordMap()
        records.replaceSaved(saved)
        assertNull(records.prefs("example.com", private = true).desktop)
        records.change("example.com", private = true) { it.copy(desktop = true) }
        records.change("example.com", private = true) { it.copy(desktop = null) }
        records.change("news.org", private = true) { it.copy(desktop = true) }
        assertEquals(true, records.prefs("news.org", private = true).desktop)
        assertEquals(saved, records.snapshotSaved())
        records.clearPrivateSession()
        assertNull(records.prefs("news.org", private = true).desktop)
        assertEquals(saved, records.snapshotSaved())
    }

    @Test
    fun privateSiteChangesWorkAcrossPagesWithoutOpeningStorage() {
        // Store is deliberately uninitialized in this JVM test. A disk write would throw.
        val url = "https://example.com/other"
        val choices = SitePrefs(desktop = true, camera = Choice.ALLOW, microphone = Choice.DENY)
        Sites.change("https://www.example.com/article", private = true) { choices }
        assertEquals(choices, Sites.prefs(url, private = true))
        assertTrue(Sites.prefs(url).isEmpty)
        assertTrue(Sites.prefs("https://another.example.com/", private = true).isEmpty)
        Sites.clearPrivateSession()
        assertTrue(Sites.prefs(url, private = true).isEmpty)
    }

    @Test
    fun privateAdExceptionsRespectHostBoundariesAndLeaveSavedExceptionsAlone() {
        val store = ShieldPauseStore()
        store.replaceSaved(setOf("allowed.example"))
        assertFalse(store.isPaused("www.allowed.example", private = true))
        assertNull(store.pause("www.Example.com.", off = true, private = true))
        assertTrue(store.isPaused("news.example.com", private = true))
        assertFalse(store.isPaused("otherexample.com", private = true))
        assertFalse(store.isPaused("example.com"))
        assertNull(store.pause("news.example.com", off = false, private = true))
        assertFalse(store.isPaused("news.example.com", private = true))
        assertTrue(store.isPaused("example.com", private = true))
        store.clearPrivateSession()
        assertFalse(store.isPaused("example.com", private = true))
        assertTrue(store.isPaused("www.allowed.example"))
    }

    @Test
    fun shieldUsesPrivateChoicesForNetworkRequestsUntilSessionEnd() {
        fun blocks(private: Boolean) = Shield.shouldBlock(
            reqHost = "pagead2.googlesyndication.com", pageHost = "example.com", private = private,
        )
        Shield.pause("www.example.com", off = true, private = true)
        assertFalse(blocks(private = true))
        assertTrue(blocks(private = false))
        Shield.clearPrivateSession()
        assertTrue(blocks(private = true))
    }

    @Test
    fun mediaRequestsUseOnlyTheCurrentSessionsChoices() {
        val records = SiteRecordMap()
        val host = "meet.example.com"
        val camera = PermissionRequest.RESOURCE_VIDEO_CAPTURE
        val microphone = PermissionRequest.RESOURCE_AUDIO_CAPTURE
        val ask = listOf(camera to Choice.ASK, microphone to Choice.ASK)
        fun request(private: Boolean) =
            captureChoices(arrayOf(camera, microphone), records.prefs(host, private))

        records.change(host, private = false) { it.copy(camera = Choice.ALLOW, microphone = Choice.DENY) }
        assertEquals(ask, request(private = true))
        records.change(host, private = true) { it.copy(camera = Choice.DENY, microphone = Choice.ALLOW) }
        assertEquals(listOf(microphone to Choice.ALLOW), request(private = true))
        assertEquals(listOf(camera to Choice.ALLOW), request(private = false))
        records.clearPrivateSession()
        assertEquals(ask, request(private = true))
        assertEquals(listOf(camera to Choice.ALLOW), request(private = false))
    }

    @Test
    fun privateSessionEndsOnlyWhenNoPrivateTabsRemain() {
        val normal = Tab()
        val first = Tab(isPrivate = true)
        val second = Tab(isPrivate = true)
        assertFalse(Browser.shouldEndPrivateSession(listOf(normal, first, second)))
        assertFalse(Browser.shouldEndPrivateSession(listOf(normal, second)))
        assertTrue(Browser.shouldEndPrivateSession(listOf(normal)))
        assertTrue(Browser.shouldEndPrivateSession(emptyList()))
    }

    @Test
    fun privateAddressFlagPreservesGoAndOtherKeyboardOptions() {
        val flags = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_FULLSCREEN
        val privateFlags = flags or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertEquals(flags, withPrivateImeFlag(flags, isPrivate = false))
        assertEquals(privateFlags, withPrivateImeFlag(flags, isPrivate = true))
        assertEquals(privateFlags, withPrivateImeFlag(privateFlags, isPrivate = true))
    }
}
