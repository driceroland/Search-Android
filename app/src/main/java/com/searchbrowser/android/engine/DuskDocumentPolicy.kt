package com.searchbrowser.android.engine

/** Per-document automatic measurement is opt-in and respects explicit light. */
internal fun shouldMeasureDuskDocument(enabled: Boolean, frameDark: Boolean, siteChoice: Boolean?): Boolean =
    enabled && frameDark && siteChoice != false
