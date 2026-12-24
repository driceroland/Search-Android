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
}
