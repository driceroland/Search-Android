package com.searchbrowser.android.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Hierarchical bookmark or folder in the Mac's own shape.
 */
@Serializable
data class Bookmark(
    val id: String = UUID.randomUUID().toString().uppercase(),
    val title: String,
    val url: String? = null,
    val children: List<Bookmark>? = null,
) {
    val isFolder: Boolean get() = url == null
}

object Bookmarks {
    var roots by mutableStateOf<List<Bookmark>>(emptyList())
        private set

    var onChanged: (() -> Unit)? = null

    fun init() {
        val file = Store.file("bookmarks.json")
        if (!file.exists()) return
        runCatching {
            roots = Store.json.decodeFromString<List<Bookmark>>(file.readText())
        }.onFailure {
            // Keep the unreadable file: the next save would otherwise replace it with nothing.
            val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss", Locale.US).format(Date())
            runCatching { file.copyTo(Store.file("bookmarks.unreadable-$stamp.json"), overwrite = false) }
        }
    }

    fun add(url: String, title: String) {
        val label = title.ifBlank { Address.pretty(url) }
        roots = roots + Bookmark(title = label, url = url)
        changed()
    }

    fun addFolder(title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        roots = roots + Bookmark(title = clean, url = null, children = emptyList())
        changed()
    }

    fun remove(id: String) {
        findById(id)?.let { gone -> FolderSync.removed(flat(listOf(gone)).map { it.id }) }
        roots = removing(id, roots)
        changed()
    }

    fun contains(url: String?): Boolean {
        if (url == null) return false
        return flat(roots).any { it.url == url }
    }

    fun findById(id: String): Bookmark? = flat(roots).firstOrNull { it.id == id }

    /** The bookmarks as sync says they now are. */
    fun adopt(fresh: List<Bookmark>) {
        if (fresh == roots) return
        val oldIds = flat(roots).map { it.id.uppercase() }.toSet()
        val newIds = flat(fresh).map { it.id.uppercase() }.toSet()
        if ((oldIds - newIds).isNotEmpty()) {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val stamp = fmt.format(Date())
            val backup = roots
            Store.writeAtomicAsync(Store.file("bookmarks.before-$stamp.json")) {
                Store.json.encodeToString(backup).toByteArray(Charsets.UTF_8)
            }
            // The last few are enough to go back to.
            Store.ioScope.launch {
                Store.folder.listFiles { file -> file.name.startsWith("bookmarks.before-") && file.name.endsWith(".json") }
                    ?.sortedByDescending { it.name }?.drop(10)?.forEach { it.delete() }
            }
        }
        roots = fresh
        write()
    }

    private fun changed() {
        write()
        onChanged?.invoke()
    }

    private fun write() {
        val snapshot = roots
        Store.writeAtomicAsync(Store.file("bookmarks.json")) {
            Store.json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
        }
    }

    fun flat(nodes: List<Bookmark>): List<Bookmark> =
        nodes.flatMap { listOf(it) + flat(it.children ?: emptyList()) }

    private fun removing(id: String, nodes: List<Bookmark>): List<Bookmark> =
        nodes.mapNotNull { node ->
            if (node.id == id) null
            else if (node.children != null) node.copy(children = removing(id, node.children))
            else node
        }
}
