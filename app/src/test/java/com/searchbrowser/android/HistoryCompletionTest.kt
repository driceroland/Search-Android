package com.searchbrowser.android

import com.searchbrowser.android.data.Address
import com.searchbrowser.android.data.historyCompletion
import com.searchbrowser.android.data.Suggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryCompletionTest {
    private fun choice(url: String) = listOf(Suggestion(Address.pretty(url).lowercase(), "", url))

    @Test
    fun validHostCompletionStillWorks() {
        assertEquals("rg", historyCompletion("example.o", choice("https://example.org/")))
    }

    @Test
    fun caseSensitivePathSuffixIsPreserved() {
        assertEquals("PI", historyCompletion("example.org/Docs/A", choice("https://example.org/Docs/API")))
        assertNull(historyCompletion("example.org/docs/A", choice("https://example.org/Docs/API")))
    }

    @Test
    fun omittedUrlComponentsDoNotCreateDifferentDestination() {
        assertNull(historyCompletion("example.org/wa", choice("https://example.org/watch?v=2")))
        assertNull(historyCompletion("example.org/pa", choice("https://example.org:8443/path")))
        assertNull(historyCompletion("example.org/pa", choice("http://example.org/path")))
        assertNull(historyCompletion("example.org/pa", choice("https://example.org/path#section")))
    }

    @Test
    fun aSiteVisitedWithWwwStillCompletes() {
        assertEquals("ple.com", historyCompletion("exam", choice("https://www.example.com/")))
        assertEquals("xample.com", historyCompletion("e", choice("https://www.example.com/")))
        assertNull(historyCompletion("exam", choice("http://www.example.com/")))
        assertNull(historyCompletion("exam", choice("https://www.example.com/?q=1")))
    }
}
