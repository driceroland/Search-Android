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

    @Test
    fun aSitesOwnRowKeepsItsPlainAddress() {
        val home = Visit("https://example.com/", "example.com", "Example", 3, 10L)
        val campaign = home.revisited("https://example.com/?utm_source=x", "Example, from a mail", 20L)
        assertEquals("https://example.com/", campaign.url)
        assertEquals("Example", campaign.title)
        assertEquals(4, campaign.count)

        // Visited with a query first, it still starts out plain; its host, port and scheme are kept.
        val local = Visit("http://www.localhost:8080/?a=1", "localhost", "", 0, 10L)
            .revisited("http://www.localhost:8080/?a=1", "Only this page", 20L)
        assertEquals("http://www.localhost:8080/", local.url)
        assertEquals("", local.title)
        assertEquals("New name", home.revisited("https://www.example.com", "New name", 30L).title)
    }
}
