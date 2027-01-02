package com.searchbrowser.android

import com.searchbrowser.android.data.Address
import com.searchbrowser.android.data.Suggestion
import org.junit.Assert.assertEquals
import org.junit.Test

class SuggestionFillTest {
    @Test
    fun addressSuggestionRetainsExactDestination() {
        val url = "http://localhost:38877/Query/MiXeD%2FPath?token=MiXeD&n=2#Anchor"
        val choice = Suggestion("localhost/query/mixed/path", "Fixture", url)
        assertEquals(url, choice.fillText)
        assertEquals(url, Address.destination(choice.fillText, "https://example.test/?q=%s"))
    }

    @Test
    fun searchSuggestionRetainsRefinableWordsAndSpace() {
        val choice = Suggestion("search browser", "", "https://example.test/?q=search%20browser", isSearch = true)
        assertEquals("search browser ", choice.fillText)
    }

    @Test
    fun theShortFormStaysWhenItLeadsToTheSamePage() {
        fun fill(url: String) = Suggestion("", "", url).fillText
        assertEquals("example.com", fill("https://example.com/"))
        assertEquals("example.com", fill("https://www.example.com/"))
        assertEquals("example.com/Docs/API", fill("https://www.example.com/Docs/API"))
        assertEquals("example.com/a%2Fb", fill("https://example.com/a%2Fb"))
        assertEquals("example.com/a%20b", fill("https://example.com/a%20b"))
        for (kept in listOf(
            "http://example.com/", "https://example.com:8443/", "https://example.com/?q=1",
            "https://example.com/a#b",
        )) assertEquals(kept, fill(kept))
    }
}
