package com.searchbrowser.android.data

import java.net.URI

/**
 * Exact port of Address.swift: distinguishes URLs from search queries,
 * normalizes hosts, and formats clean display strings.
 */
object Address {
    private val allowedSchemes = setOf("http", "https", "file", "about", "data")

    /** Whether an address from outside the field (a bookmark, sync) is one a tab may load: never javascript:. */
    fun mayLoad(urlString: String): Boolean = urlString.trim().substringBefore(':', "").lowercase() in allowedSchemes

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
        val host = if (head.startsWith('[')) {
            // IPv6 literal, optionally followed by :port.
            val close = head.indexOf(']')
            if (close < 0) return null
            val rest = head.substring(close + 1)
            if (rest.isNotEmpty() && !(rest.startsWith(':') && rest.drop(1).all { it.isDigit() })) return null
            head.substring(0, close + 1)
        } else {
            head.substringBefore(':')
        }
        if (!looksLikeHost(host)) return null

        val candidate = (if (isLocal(host)) "http://" else "https://") + text
        return if (isValidUrlCandidate(candidate)) candidate else null
    }

    /** Hosts on this device or the local network, which rarely serve HTTPS. */
    internal fun isLocal(host: String): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h.endsWith(".localhost")) return true
        if (h.startsWith('[')) {
            val ip = h.removePrefix("[").removeSuffix("]")
            return ip == "::1" || ip.startsWith("fe80:") || ip.startsWith("fc") || ip.startsWith("fd")
        }
        val octets = ipv4(h) ?: return false
        val (a, b) = octets
        return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
    }

    private fun ipv4(host: String): List<Int>? {
        val labels = host.split('.')
        if (labels.size != 4) return null
        val octets = labels.map { label -> label.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull() ?: return null }
        return octets.takeIf { it.all { n -> n in 0..255 } }
    }

    private fun isIpv6Literal(host: String): Boolean {
        if (!host.startsWith('[') || !host.endsWith(']')) return false
        val ip = host.substring(1, host.length - 1)
        return ip.count { it == ':' } >= 2 && ip.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.' }
    }

    internal fun looksLikeHost(host: String): Boolean {
        if (host.equals("localhost", ignoreCase = true)) return true
        if (isIpv6Literal(host)) return true
        if (ipv4(host) != null) return true
        val labels = host.split('.')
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

    /**
     * The site as an app window's bar names it: [host], plus the port when it isn't the usual one
     * for the scheme, since another port is another site.
     */
    fun site(urlString: String): String {
        val uri = runCatching { URI(urlString) }.getOrNull() ?: return host(urlString)
        val host = host(urlString)
        val port = uri.port
        val usual = when (uri.scheme?.lowercase()) {
            "http" -> 80
            "https" -> 443
            else -> -1
        }
        return if (uri.host != null && port != -1 && port != usual) "$host:$port" else host
    }

    /** The site's own page for any address on it: scheme, host and port, nothing after. */
    fun front(urlString: String): String? {
        val uri = runCatching { URI(urlString) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        return "$scheme://$host" + (if (uri.port >= 0) ":${uri.port}" else "") + "/"
    }

    /** Whether two addresses open the same page. `www.` doesn't count; a port, a query or a fragment does. */
    fun sameDestination(first: String, second: String): Boolean = runCatching {
        val a = URI(first)
        val b = URI(second)
        a.scheme.equals(b.scheme, ignoreCase = true) &&
            a.host != null && b.host != null && host(first) == host(second) &&
            a.port == b.port &&
            a.rawUserInfo == b.rawUserInfo &&
            a.rawPath.orEmpty().ifEmpty { "/" } == b.rawPath.orEmpty().ifEmpty { "/" } &&
            a.rawQuery == b.rawQuery &&
            a.rawFragment == b.rawFragment
    }.getOrDefault(false)

    /** What to put in the field for an address: the short form when it leads to the same page, else all of it. */
    fun fillText(urlString: String): String {
        val short = pretty(urlString)
        val opens = url(short) ?: return urlString
        return if (sameDestination(opens, urlString)) short else urlString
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
