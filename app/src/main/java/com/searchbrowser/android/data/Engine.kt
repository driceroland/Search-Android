package com.searchbrowser.android.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Exact port of Engine.swift: 9 built-in search engines + custom %s template,
 * search-results query extraction, and OpenSearch / Qwant live suggestions.
 * Pure Kotlin (java.net.URI + kotlinx.serialization) for zero overhead and full JVM testability.
 */
enum class Engine(val rawValue: String, val title: String) {
    GOOGLE("google", "Google"),
    DUCKDUCKGO("duckduckgo", "DuckDuckGo"),
    BING("bing", "Bing"),
    ECOSIA("ecosia", "Ecosia"),
    STARTPAGE("startpage", "Startpage"),
    KAGI("kagi", "Kagi"),
    BRAVE("brave", "Brave Search"),
    QWANT("qwant", "Qwant"),
    CUSTOM("custom", "Custom");

    fun template(custom: String): String = when (this) {
        GOOGLE -> "https://www.google.com/search?q=%s"
        DUCKDUCKGO -> "https://duckduckgo.com/?q=%s"
        BING -> "https://www.bing.com/search?q=%s"
        ECOSIA -> "https://www.ecosia.org/search?q=%s"
        STARTPAGE -> "https://www.startpage.com/sp/search?query=%s"
        KAGI -> "https://kagi.com/search?q=%s"
        BRAVE -> "https://search.brave.com/search?q=%s"
        QWANT -> "https://www.qwant.com/?q=%s"
        CUSTOM -> {
            val trimmed = custom.trim()
            if (accepts(trimmed)) trimmed else STANDARD.template("")
        }
    }

    fun displayName(custom: String): String {
        if (this != CUSTOM) return title
        return bareHost(custom) ?: STANDARD.title
    }

    /**
     * Where the engine's suggestions come from, for the words so far. None for a
     * custom engine unless it has a suggestions address (Settings), as on iOS.
     */
    fun suggestionsUrl(words: String, custom: String = ""): String? {
        if (this == CUSTOM) {
            if (!suggestionAccepts(custom)) return null
            return url(words, written(custom))
        }
        val q = encodeQuery(words)
        val base = when (this) {
            GOOGLE -> "https://suggestqueries.google.com/complete/search?client=firefox&q="
            DUCKDUCKGO -> "https://duckduckgo.com/ac/?type=list&q="
            BING -> "https://api.bing.com/osjson.aspx?query="
            ECOSIA -> "https://ac.ecosia.org/autocomplete?type=list&q="
            STARTPAGE -> "https://www.startpage.com/osuggestions?q="
            KAGI -> "https://kagi.com/api/autosuggest?q="
            BRAVE -> "https://search.brave.com/api/suggest?q="
            QWANT -> "https://api.qwant.com/v3/suggest?q="
            CUSTOM -> return null
        }
        return base + q
    }

    companion object {
        val STANDARD = GOOGLE
        private const val MARK = "SEARCHWORDSGOHERE"

        fun fromRaw(raw: String?): Engine = entries.firstOrNull { it.rawValue == raw } ?: STANDARD

        /** Exact RFC 3986 unreserved percent-encoding matching Engine.swift. */
        fun encodeQuery(text: String): String {
            val sb = StringBuilder(text.length * 2)
            for (b in text.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xFF
                val unreserved = (c in 'A'.code..'Z'.code) ||
                    (c in 'a'.code..'z'.code) ||
                    (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
                if (unreserved) {
                    sb.append(c.toChar())
                } else {
                    sb.append('%')
                    sb.append("0123456789ABCDEF"[c ushr 4])
                    sb.append("0123456789ABCDEF"[c and 0x0F])
                }
            }
            return sb.toString()
        }

        fun accepts(template: String): Boolean = hostOf(template) != null

        /**
         * A custom address as people bring it: copied from another browser with
         * {searchTerms} where the words go, or typed without its https://.
         */
        fun written(template: String): String {
            var text = template.trim().replace("{searchTerms}", "%s")
            if (text.isNotEmpty() && !text.contains("://")) text = "https://$text"
            return text
        }

        /** Whether a custom engine's suggestions address can be asked: https, with %s where the words go. */
        fun suggestionAccepts(template: String): Boolean {
            val w = written(template)
            return w.lowercase().startsWith("https://") && accepts(w)
        }

        fun bareHost(template: String): String? {
            val h = hostOf(template) ?: return null
            return if (h.startsWith("www.")) h.removePrefix("www.") else h
        }

        private fun hostOf(template: String): String? {
            val trimmed = template.trim()
            if (!trimmed.contains("%s")) return null
            val a = runCatching { URI(trimmed.replace("%s", "a")) }.getOrNull() ?: return null
            val b = runCatching { URI(trimmed.replace("%s", "b")) }.getOrNull() ?: return null
            val scheme = a.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val hostA = a.host ?: return null
            if (hostA.isEmpty() || hostA != b.host) return null
            return hostA.lowercase()
        }

        fun url(text: String, template: String): String? {
            val words = text.trim()
            if (words.isEmpty()) return null
            val base = template.replace("%s", MARK)
            if (runCatching { URI(base) }.getOrNull() == null) return null
            val escaped = encodeQuery(words)
            return base.replace(MARK, escaped)
        }

        /**
         * Extracts the searched words from a search engine results URL so tapping the pill
         * lets you edit your query directly instead of a long Google/DDG URL.
         */
        fun wordsIn(urlString: String, custom: String): String? {
            val parsed = Address.parseLenient(urlString) ?: return null
            val host = parsed.host?.let(::bare) ?: return null
            val path = parsed.path
            val queryParams = parseQuery(parsed.rawQuery)

            for (engine in entries) {
                val shape = Address.parseLenient(engine.template(custom).replace("%s", "WORDS"))
                    ?: continue
                val engineHost = shape.host?.let(::bare) ?: continue
                val shapeParams = parseQuery(shape.rawQuery)
                val key = shapeParams.entries.firstOrNull { it.value == "WORDS" }?.key ?: continue
                val sameSite = host == engineHost || (engineHost == "google.com" && host.startsWith("google."))
                if (!sameSite || path != shape.path) continue
                val words = queryParams[key]
                if (!words.isNullOrBlank()) return words
            }
            return null
        }

        private fun parseQuery(rawQuery: String?): Map<String, String> {
            if (rawQuery.isNullOrEmpty()) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for (pair in rawQuery.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val k = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrDefault(pair.substring(0, eq))
                if (out.containsKey(k)) continue
                val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault(pair.substring(eq + 1))
                out[k] = v
            }
            return out
        }

        private fun bare(host: String): String {
            val lower = host.lowercase()
            return if (lower.startsWith("www.")) lower.removePrefix("www.") else lower
        }

        /** Parses OpenSearch ["words", ["one", "two"]] or Qwant v3 JSON responses. */
        fun parseSuggestions(rawJson: String): List<String> {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return emptyList()
            return runCatching {
                when (val elem = Json.parseToJsonElement(trimmed)) {
                    is JsonArray -> {
                        val inner = elem.getOrNull(1) as? JsonArray ?: return@runCatching emptyList()
                        inner.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                            .filter { it.isNotEmpty() }
                    }
                    is JsonObject -> {
                        val data = elem["data"] as? JsonObject ?: return@runCatching emptyList()
                        val items = data["items"] as? JsonArray ?: return@runCatching emptyList()
                        items.mapNotNull { item ->
                            ((item as? JsonObject)?.get("value") as? JsonPrimitive)?.takeIf { it.isString }?.content
                        }.filter { it.isNotEmpty() }
                    }
                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
        }
    }
}
