package com.searchbrowser.android

import com.searchbrowser.android.engine.shouldMeasureDuskDocument
import org.junit.Assert.*
import org.junit.Test

class DuskDocumentPolicyTest {
    @Test fun automaticMeasuresEachDocumentOnlyWhenEnabledInDarkFrame() {
        assertTrue(shouldMeasureDuskDocument(true, true, null))
        assertFalse(shouldMeasureDuskDocument(false, true, null))
        assertFalse(shouldMeasureDuskDocument(true, false, null))
    }

    @Test fun explicitChoiceIsAuthoritative() {
        for (enabled in listOf(false, true)) for (frameDark in listOf(false, true)) {
            assertFalse(shouldMeasureDuskDocument(enabled, frameDark, false))
            assertEquals(enabled && frameDark, shouldMeasureDuskDocument(enabled, frameDark, true))
        }
    }
}
