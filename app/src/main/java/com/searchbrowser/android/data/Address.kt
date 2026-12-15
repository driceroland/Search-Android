package com.searchbrowser.android.data

import java.net.URI

/**
 * Exact port of Address.swift: distinguishes URLs from search queries,
 * normalizes hosts, and formats clean display strings.
 */
object Address {
    private val allowedSchemes = setOf("http", "https", "file", "about", "data")

    internal data class ParsedUrl(
        val scheme: String?,
        val host: String?,
        val path: String,
        val rawQuery: String?,
    )

    /**
     * RFC-tolerant URL parser that never throws on real-world URLs containing
     * unescaped query/fragment characters like `|`, `[`, `]`, `{`, `}`, `^`.
     */
    internal fun parseLenient(urlString: String): ParsedUrl? {
        val text = urlString.trim()
        if (text.isEmpty()) return null
        val schemeIdx = text.indexOf("://")
        if (schemeIdx <= 0) return null
        val scheme = text.substring(0, schemeIdx).lowercase()
        if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null

        val rest = text.substring(schemeIdx + 3)
        val fragIdx = rest.indexOf('#')
        val withoutFrag = if (fragIdx >= 0) rest.substring(0, fragIdx) else rest
        val queryIdx = withoutFrag.indexOf('?')
        val beforeQuery = if (queryIdx >= 0) withoutFrag.substring(0, queryIdx) else withoutFrag
        val rawQuery = if (queryIdx >= 0) withoutFrag.substring(queryIdx + 1) else null

        val pathIdx = beforeQuery.indexOf('/')
        val authority = if (pathIdx >= 0) beforeQuery.substring(0, pathIdx) else beforeQuery
        val path = if (pathIdx >= 0) beforeQuery.substring(pathIdx) else ""

        // Strip optional userinfo (`user:pass@`)
        val hostPort = authority.substringAfterLast('@')
        val host = when {
            hostPort.isEmpty() -> null
            hostPort.startsWith('[') -> {
                val end = hostPort.indexOf(']')
                if (end > 1) hostPort.substring(0, end + 1).lowercase() else null
            }
            else -> hostPort.substringBefore(':').lowercase().takeIf { it.isNotEmpty() }
        }
        return ParsedUrl(scheme = scheme, host = host, path = path, rawQuery = rawQuery)
    }

    private fun isValidUrlCandidate(candidate: String): Boolean {
        if (candidate.any { it.isWhitespace() || it.code < 0x20 }) return false
        val schemeIdx = candidate.indexOf("://")
        if (schemeIdx > 0) {
            val scheme = candidate.substring(0, schemeIdx).lowercase()
            if (scheme == "http" || scheme == "https") {
                val rest = candidate.substring(schemeIdx + 3)
                val auth = rest.substringBefore('/').substringBefore('?').substringBefore('#')
                val hostPort = auth.substringAfterLast('@')
                if (hostPort.isEmpty()) return false
                val colon = if (hostPort.startsWith('[')) {
                    val close = hostPort.indexOf(']')
                    if (close < 0) return false
                    if (close + 1 < hostPort.length && hostPort[close + 1] == ':') close + 1 else -1
                } else {
                    hostPort.indexOf(':')
                }
                if (colon >= 0) {
                    val portStr = hostPort.substring(colon + 1)
                    val port = portStr.toIntOrNull() ?: return false
                    if (port !in 1..65535 || !portStr.all { it.isDigit() }) return false
                }
            }
        }
        return true
    }

    fun url(typed: String): String? {
        val text = typed.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null

        val split = text.indexOf("://")
        if (split >= 0) {
            val scheme = text.substring(0, split).lowercase()
            if (scheme !in allowedSchemes) return null
            if (!isValidUrlCandidate(text)) return null
            return text
        }

        val headEnd = text.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) text.length else it }
        val head = text.substring(0, headEnd)
        if (head.contains('@')) return null
        val host = head.substringBefore(':')
        if (!looksLikeHost(host)) return null

        val local = host.equals("localhost", ignoreCase = true) || host.startsWith("192.168.") || host.startsWith("10.")
        val candidate = (if (local) "http://" else "https://") + text
        return if (isValidUrlCandidate(candidate)) candidate else null
    }

    internal fun looksLikeHost(host: String): Boolean {
        if (host.equals("localhost", ignoreCase = true)) return true
        val labels = host.split('.')
        if (labels.size == 4 && labels.all { label ->
                label.isNotEmpty() && label.all { it.isDigit() } && (label.toIntOrNull() in 0..255)
            }
        ) {
            return true
        }
        if (labels.size < 2) return false
        val validLabels = labels.all { label ->
            label.isNotEmpty() &&
                !label.startsWith('-') &&
                !label.endsWith('-') &&
                label.all { it.isLetterOrDigit() || it == '-' }
        }
        if (!validLabels) return false
        val tld = labels.last()
        return tld.length >= 2 && tld.all { it.isLetter() }
    }

    fun pretty(urlString: String): String {
        val parsed = parseLenient(urlString)
        val host = parsed?.host ?: runCatching { URI(urlString).host?.lowercase() }.getOrNull() ?: return urlString
        val bare = if (host.startsWith("www.")) host.substring(4) else host
        val path = parsed?.path ?: runCatching { URI(urlString).path ?: "" }.getOrDefault("")
        return if (path.isEmpty() || path == "/") bare else bare + path
    }

    /** Just the site domain (without www.): what the Pill shows. */
    fun host(urlString: String): String {
        val host = hostOrNull(urlString) ?: return urlString
        return if (host.startsWith("www.")) host.substring(4) else host
    }

    fun hostOrNull(urlString: String?): String? {
        if (urlString.isNullOrBlank()) return null
        parseLenient(urlString)?.host?.let { return it }
        val uri = runCatching { URI(urlString) }.getOrNull() ?: return null
        return uri.host?.lowercase()?.takeIf { it.isNotEmpty() }
    }

    fun destination(typed: String, searchTemplate: String = Prefs.searchTemplate): String? {
        url(typed)?.let { return it }
        return Engine.url(typed, searchTemplate)
    }
}
