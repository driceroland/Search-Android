package com.searchbrowser.android

import com.searchbrowser.android.data.Address
import com.searchbrowser.android.data.Visit
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryVisitTest {
    @Test
    fun groupedHistoryUsesLatestDestinationAndTitle() {
        val firstUrl = "https://youtube.com/watch?v=first"
        val nextUrl = "https://youtube.com/watch?v=next"
        val key = Address.pretty(firstUrl).lowercase()
        assertEquals(key, Address.pretty(nextUrl).lowercase())
        val first = Visit(firstUrl, key, "First video", 1, 10L)
        val latest = first.revisited(nextUrl, "Next video", 20L)
        assertEquals(nextUrl, latest.url)
        assertEquals("Next video", latest.title)
        assertEquals(key, latest.key)
        assertEquals(2, latest.count)
        assertEquals(20L, latest.lastMs)
    }

    @Test
    fun titleWithoutUpdateIsOnlyKeptForSameDestination() {
        val first = Visit("https://example.org/article?a=1", "example.org/article", "Original", 2, 10L)
        assertEquals("Original", first.revisited(first.url, "", 20L).title)
        val next = first.revisited("https://example.org/article?a=2", "", 20L)
        assertEquals("", next.title)
        assertEquals(3, next.count)
    }
}
