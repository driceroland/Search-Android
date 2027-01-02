package com.searchbrowser.android.data

/**
 * Files other apps hand to Search, shared to it or picked for an upload. Search opens them with
 * its own rights, so one that names Search's own files would send cookies or downloads to a site.
 */
object OutsideFiles {
    fun accepts(scheme: String?, authority: String?, packageName: String): Boolean {
        if (scheme != "content" || authority == null) return false
        // Android reads "0@name" as the provider "name" for user 0.
        return !authority.substringAfterLast('@').startsWith(packageName, ignoreCase = true)
    }
}
