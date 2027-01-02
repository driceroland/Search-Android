package com.searchbrowser.android.data

internal fun historyCompletion(typed: String, options: List<Suggestion>): String? {
    val lower = typed.lowercase()
    if (lower.isEmpty()) return null
    val single = lower.length == 1
    val candidates = if (single) options.take(1) else options
    val hit = candidates.firstOrNull { it.key.startsWith(lower) } ?: return null
    if (single && hit.key.contains('/')) return null
    // The key is only for matching/ranking and can lose case, port, query or fragment.
    // Do not turn a displayed completion into a different navigation destination.
    val display = Address.pretty(hit.url)
    if (!display.startsWith(typed, ignoreCase = true)) return null
    val rest = display.drop(typed.length).takeIf { it.isNotEmpty() } ?: return null
    val completed = Address.url(typed + rest) ?: return null
    return rest.takeIf { Address.sameDestination(completed, hit.url) }
}
