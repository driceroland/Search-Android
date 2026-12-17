package com.searchbrowser.android.data

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.TreeMap
import java.util.UUID

@Serializable
data class PinDef(
    val id: String = UUID.randomUUID().toString().uppercase(),
    val letter: String,
    val home: String,
    val title: String,
    val name: String? = null,
)

@Serializable
data class SpaceInfo(
    val id: String,
    val name: String,
    val icon: String? = null,
)

@Serializable
data class DevicePage(
    val url: String,
    val title: String,
)

@Serializable
data class DeviceTabs(
    val name: String,
    val platform: String = "android",
    val at: Double = (System.currentTimeMillis() / 1000.0) - 978_307_200.0,
    val tabs: List<DevicePage> = emptyList(),
)

@Serializable
data class SharedSettings(
    val engine: String? = null,
    val custom: String? = null,
    val suggest: String? = null,
    val look: String? = null,
)

@Serializable
private data class SyncMeta(
    var joined: Boolean = false,
    var lastJson: MutableMap<String, String> = LinkedHashMap(),
    /** Raw JSON objects per pin space -> (uppercased pin id -> raw json object string) to preserve Mac-only fields & title. */
    var rawPins: MutableMap<String, MutableMap<String, String>> = LinkedHashMap(),
)

/**
 * Folder-based Sync compatible with Search's SYNC.md JSON schema.
 *
 * Enforces SYNC.md rules:
 * - First-join fetch-and-merge gate (never overwrites remote before first refresh succeeds).
 * - Preserves unknown Mac-only fields on PinDef (folder, listed, pair...) and original pin title.
 * - Chunked big bookmark lists (`bookmarks.json`, `bookmarks.2.json`, ...) at 700,000 bytes,
 *   merging same-id folders across parts on read and pruning stale trailing parts on write.
 * - Canonical sorted-key JSON no-echo comparison (and never rewrites device tabs for `at` alone).
 * - Empty-list protection for pins (restores remote pins when local is empty and not cleared by hand).
 * - Space fallback & switcher, case-insensitive UUID matching, stop() & erase().
 */
object FolderSync {
    const val FIRST_SPACE_ID = "00000000-0000-0000-0000-000000000001"
    const val BOOKMARK_PART_LIMIT = 700_000

    var others by mutableStateOf<Map<String, DeviceTabs>>(emptyMap())
        private set

    var spaces by mutableStateOf<List<SpaceInfo>>(emptyList())
        private set

    var problem by mutableStateOf<String?>(null)
        private set

    var deviceId: String = ""
        private set

    private var meta = SyncMeta()

    var pinsClearedByHand: Boolean
        get() = Store.prefs.getBoolean("sync.pinsCleared", false)
        set(value) = Store.prefs.edit().putBoolean("sync.pinsCleared", value).apply()

    val pinSpace: String
        get() = pinSpaceFor(Prefs.syncSpace, spaces)

    internal fun pinSpaceFor(chosen: String?, known: List<SpaceInfo>): String {
        if (chosen != null) {
            if (known.isEmpty()) return chosen
            known.firstOrNull { it.id.equals(chosen, ignoreCase = true) }?.let { return it.id }
        }
        return known.firstOrNull()?.id ?: FIRST_SPACE_ID
    }

    // Reads and writes of the folder, and of [meta], take turns: two saves can't write the
    // same file at once, and a save can't land in the middle of a read.
    private val turn = Mutex()
    private val inOrder = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private fun inTurn(work: suspend () -> Unit) {
        inOrder.launch { turn.withLock { work() } }
    }

    fun init() {
        var id = Store.prefs.getString("sync.deviceId", null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString().uppercase()
            Store.prefs.edit().putString("sync.deviceId", id).apply()
        }
        deviceId = id
        val file = Store.file("sync_meta.json")
        if (file.exists()) {
            runCatching {
                meta = Store.json.decodeFromString<SyncMeta>(file.readText())
            }
        }
    }

    private fun saveMeta() {
        val snapshot = meta.copy(
            lastJson = LinkedHashMap(meta.lastJson),
            rawPins = meta.rawPins.mapValuesTo(LinkedHashMap()) { LinkedHashMap(it.value) },
        )
        Store.writeAtomicAsync(Store.file("sync_meta.json")) {
            Store.json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
        }
    }

    val deviceName: String
        get() = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"

    fun refresh(
        context: Context,
        localPins: () -> List<PinDef> = { emptyList() },
        onAdoptPins: (List<PinDef>) -> Unit,
        onAfterJoin: (() -> Unit)? = null,
    ) {
        if (!Prefs.sync) return
        val treeUriStr = Prefs.syncFolderUri ?: return
        inTurn {
            runCatching {
                val treeUri = Uri.parse(treeUriStr)
                val root = DocumentFile.fromTreeUri(context, treeUri)
                if (root == null || !root.exists() || !root.canRead()) {
                    withContext(Dispatchers.Main) { problem = "Sync folder isn't accessible. Pick it again." }
                    return@inTurn
                }

                // Read all JSON files once into memory so spaces.json is always resolved before pins.<space>.json.
                val filesByLower = LinkedHashMap<String, Pair<String, String>>()
                for (doc in root.listFiles()) {
                    val name = doc.name ?: continue
                    if (!name.endsWith(".json", ignoreCase = true)) continue
                    val raw = context.contentResolver.openInputStream(doc.uri)?.bufferedReader()?.use { it.readText() }
                        ?: continue
                    filesByLower[name.lowercase()] = name to raw
                }

                val foundOthers = LinkedHashMap<String, DeviceTabs>()
                var foundSpaces: List<SpaceInfo>? = null
                var foundSettings: SharedSettings? = null
                var foundSettingsRaw: String? = null
                val bookmarkParts = TreeMap<Int, List<Bookmark>>()
                val bookmarkPartRaws = TreeMap<Int, String>()

                for ((lower, entry) in filesByLower) {
                    val (origName, raw) = entry
                    when {
                        lower.startsWith("device.") && !lower.equals("device.$deviceId.json", ignoreCase = true) -> {
                            runCatching { Store.json.decodeFromString<DeviceTabs>(raw) }.getOrNull()?.let {
                                val devKey = origName.removePrefix("device.").removeSuffix(".json")
                                foundOthers[devKey] = it
                            }
                        }
                        lower == "spaces.json" -> {
                            foundSpaces = runCatching { Store.json.decodeFromString<List<SpaceInfo>>(raw) }.getOrNull()
                        }
                        lower == "bookmarks.json" -> {
                            runCatching { Store.json.decodeFromString<List<Bookmark>>(raw) }.getOrNull()?.let {
                                bookmarkParts[1] = it
                                bookmarkPartRaws[1] = canonicalJson(raw)
                            }
                        }
                        lower.startsWith("bookmarks.") -> {
                            val idxStr = lower.removePrefix("bookmarks.").removeSuffix(".json")
                            val idx = idxStr.toIntOrNull()
                            if (idx != null && idx >= 2) {
                                runCatching { Store.json.decodeFromString<List<Bookmark>>(raw) }.getOrNull()?.let {
                                    bookmarkParts[idx] = it
                                    bookmarkPartRaws[idx] = canonicalJson(raw)
                                }
                            }
                        }
                        lower == "settings.json" -> {
                            foundSettings = runCatching { Store.json.decodeFromString<SharedSettings>(raw) }.getOrNull()
                            foundSettingsRaw = canonicalJson(raw)
                        }
                    }
                }

                // Resolve active pinSpace AFTER reading spaces.json.
                val resolvedSpaces = foundSpaces ?: spaces
                val chosenSpace = Prefs.syncSpace
                val chosenStillExists = chosenSpace != null &&
                    (resolvedSpaces.isEmpty() || resolvedSpaces.any { it.id.equals(chosenSpace, ignoreCase = true) })
                val effectiveSpace = pinSpaceFor(chosenSpace, resolvedSpaces)

                val pinsEntry = filesByLower["pins.${effectiveSpace.lowercase()}.json"]
                val foundPinsRaw = pinsEntry?.second
                val foundPins = foundPinsRaw?.let { raw ->
                    runCatching { Store.json.decodeFromString<List<PinDef>>(raw) }.getOrNull()
                }
                val parsedRawPins = foundPinsRaw?.let { extractRawPinObjects(it) }

                val mergedBookmarks = if (bookmarkParts.isNotEmpty()) {
                    mergeBookmarkParts(bookmarkParts.values.toList())
                } else {
                    null
                }

                withContext(Dispatchers.Main) {
                    val wasJoined = meta.joined
                    problem = null
                    others = foundOthers
                    if (foundSpaces != null) {
                        spaces = foundSpaces
                        if (chosenSpace != null && !chosenStillExists) {
                            Prefs.updateSyncSpace(null)
                        }
                    }

                    // Remember canonical JSON we read to prevent echo.
                    for ((partNum, rawCanon) in bookmarkPartRaws) {
                        val key = if (partNum == 1) "bookmarks" else "bookmarks.$partNum"
                        meta.lastJson[key] = rawCanon
                    }
                    if (foundSettingsRaw != null) meta.lastJson["settings"] = foundSettingsRaw
                    if (foundPinsRaw != null) meta.lastJson["pins.${effectiveSpace.uppercase()}"] = canonicalJson(foundPinsRaw)
                    if (parsedRawPins != null) {
                        meta.rawPins[effectiveSpace.uppercase()] = parsedRawPins
                    }

                    if (mergedBookmarks != null) {
                        if (!wasJoined) {
                            val unioned = Bookmarks.union(mergedBookmarks, Bookmarks.roots)
                            Bookmarks.adopt(unioned, pushBack = unioned != mergedBookmarks)
                        } else if (mergedBookmarks.isNotEmpty() || Bookmarks.emptiedByHand) {
                            Bookmarks.adopt(mergedBookmarks, pushBack = false)
                        }
                    }

                    foundSettings?.let { Prefs.adopt(it) }

                    if (Prefs.syncPins && foundPins != null) {
                        if (!wasJoined) {
                            val unionedPins = unionPins(foundPins, localPins())
                            if (unionedPins.isNotEmpty()) onAdoptPins(unionedPins)
                        } else if (foundPins.isNotEmpty()) {
                            onAdoptPins(foundPins)
                        }
                    }

                    meta.joined = true
                    saveMeta()
                    if (!wasJoined) {
                        onAfterJoin?.invoke()
                    }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    problem = err.localizedMessage ?: "Couldn't read sync folder."
                }
            }
        }
    }

    fun chooseSpace(
        context: Context,
        spaceId: String,
        localPins: () -> List<PinDef>,
        onAdoptPins: (List<PinDef>) -> Unit,
    ) {
        Prefs.updateSyncSpace(spaceId)
        refresh(context, localPins = localPins, onAdoptPins = onAdoptPins)
    }

    fun publish(
        context: Context,
        deviceTabs: DeviceTabs,
        pinDefs: List<PinDef>,
        onRestorePins: ((List<PinDef>) -> Unit)? = null,
    ) {
        if (!Prefs.sync) return
        val treeUriStr = Prefs.syncFolderUri ?: return
        // SYNC.md: never write over remote before the first fetch has succeeded.
        if (!meta.joined) return

        val currentSpace = pinSpace
        val spaceKey = currentSpace.uppercase()
        val syncPinsEnabled = Prefs.syncPins
        val clearedByHand = pinsClearedByHand
        val bookmarksSnapshot = Bookmarks.roots
        val bookmarksEmptied = Bookmarks.emptiedByHand
        val sharedSettings = Prefs.shared

        inTurn {
            // Sync may have been switched off while this waited.
            if (!Prefs.sync || !meta.joined) return@inTurn
            runCatching {
                val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUriStr)) ?: return@inTurn
                if (!root.canWrite()) return@inTurn

                // 1. Device tabs: never rewrite for `at` alone (compare name + platform + tabs).
                val deviceCompareKey = canonicalJson(
                    Store.json.encodeToString(deviceTabs.copy(at = 0.0))
                )
                if (meta.lastJson["device"] != deviceCompareKey) {
                    val encoded = canonicalJson(Store.json.encodeToString(deviceTabs))
                    writeJson(context, root, "device.$deviceId.json", encoded)
                    meta.lastJson["device"] = deviceCompareKey
                }

                // 2. Pins: empty-list protection + preserve Mac-only fields & original pin title.
                if (syncPinsEnabled) {
                    if (pinDefs.isEmpty() && !clearedByHand) {
                        val existingFile = root.listFiles().firstOrNull {
                            it.name.equals("pins.$currentSpace.json", ignoreCase = true)
                        }
                        val remoteRaw = existingFile?.let {
                            context.contentResolver.openInputStream(it.uri)?.bufferedReader()?.use { r -> r.readText() }
                        }
                        val remotePins = remoteRaw?.let {
                            runCatching { Store.json.decodeFromString<List<PinDef>>(it) }.getOrNull()
                        }
                        if (!remotePins.isNullOrEmpty() && onRestorePins != null) {
                            withContext(Dispatchers.Main) { onRestorePins(remotePins) }
                        }
                    } else {
                        val mergedPinsJson = mergePinsWithRaw(pinDefs, meta.rawPins[spaceKey] ?: emptyMap())
                        val canonPins = canonicalJson(mergedPinsJson)
                        val recordKey = "pins.$spaceKey"
                        if (meta.lastJson[recordKey] != canonPins) {
                            writeJson(context, root, "pins.$currentSpace.json", canonPins)
                            meta.lastJson[recordKey] = canonPins
                            meta.rawPins[spaceKey] = extractRawPinObjects(canonPins)
                        }
                        if (clearedByHand) pinsClearedByHand = false
                    }
                }

                // 3. Bookmarks: chunk at 700,000 bytes, write changed parts, prune trailing parts.
                if (bookmarksSnapshot.isNotEmpty() || bookmarksEmptied) {
                    val parts = splitBookmarks(bookmarksSnapshot, BOOKMARK_PART_LIMIT)
                    parts.forEachIndexed { idx, part ->
                        val partNum = idx + 1
                        val fileName = if (partNum == 1) "bookmarks.json" else "bookmarks.$partNum.json"
                        val key = if (partNum == 1) "bookmarks" else "bookmarks.$partNum"
                        val canon = canonicalJson(Store.json.encodeToString(part))
                        if (meta.lastJson[key] != canon) {
                            writeJson(context, root, fileName, canon)
                            meta.lastJson[key] = canon
                        }
                    }
                    // Delete stale trailing bookmark part files if the tree got shorter.
                    for (doc in root.listFiles()) {
                        val name = doc.name ?: continue
                        val lower = name.lowercase()
                        if (lower.startsWith("bookmarks.") && lower.endsWith(".json")) {
                            val num = lower.removePrefix("bookmarks.").removeSuffix(".json").toIntOrNull()
                            if (num != null && num > parts.size) {
                                doc.delete()
                                meta.lastJson.remove("bookmarks.$num")
                            }
                        }
                    }
                }

                // 4. Settings: write only when canonical JSON differs.
                val canonSettings = canonicalJson(Store.json.encodeToString(sharedSettings))
                if (meta.lastJson["settings"] != canonSettings) {
                    writeJson(context, root, "settings.json", canonSettings)
                    meta.lastJson["settings"] = canonSettings
                }

                saveMeta()
            }
        }
    }

    /** Turning sync off deletes this device's tabs file so its tabs leave other devices. */
    fun stop(context: Context) {
        val treeUriStr = Prefs.syncFolderUri
        others = emptyMap()
        problem = null
        inTurn {
            meta.joined = false
            meta.lastJson.clear()
            saveMeta()
            if (treeUriStr != null) {
                runCatching {
                    val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUriStr)) ?: return@inTurn
                    root.listFiles().firstOrNull {
                        it.name.equals("device.$deviceId.json", ignoreCase = true)
                    }?.delete()
                }
            }
        }
    }

    /** Deletes Search's sync files from the sync folder and turns sync off. */
    fun erase(context: Context) {
        val treeUriStr = Prefs.syncFolderUri
        others = emptyMap()
        spaces = emptyList()
        problem = null
        Prefs.updateSync(false)
        inTurn {
            meta = SyncMeta()
            saveMeta()
            if (treeUriStr != null) {
                runCatching {
                    val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUriStr)) ?: return@inTurn
                    for (doc in root.listFiles()) {
                        val lower = doc.name?.lowercase() ?: continue
                        if (lower.startsWith("device.") ||
                            lower.startsWith("pins.") ||
                            lower.startsWith("bookmarks") ||
                            lower == "spaces.json" ||
                            lower == "settings.json"
                        ) {
                            doc.delete()
                        }
                    }
                }
            }
        }
    }

    fun disconnect(context: Context) {
        stop(context)
        spaces = emptyList()
        Prefs.updateSync(false)
        Prefs.updateSyncFolderUri(null)
        Prefs.updateSyncSpace(null)
    }

    private fun writeJson(context: Context, dir: DocumentFile, fileName: String, content: String) {
        val existing = dir.listFiles().firstOrNull { it.name.equals(fileName, ignoreCase = true) }
        val file = existing ?: dir.createFile("application/json", fileName) ?: error("Couldn't create $fileName")
        val out = context.contentResolver.openOutputStream(file.uri, "wt") ?: error("Couldn't write $fileName")
        out.use { it.write(content.toByteArray(Charsets.UTF_8)) }
    }

    // ---- SYNC.md helpers (internal for JVM unit testing) ----

    internal fun unionPins(theirs: List<PinDef>, ours: List<PinDef>): List<PinDef> {
        val ids = theirs.map { it.id.uppercase() }.toSet()
        val homes = theirs.map { it.home.lowercase() }.toSet()
        return theirs + ours.filter {
            !ids.contains(it.id.uppercase()) && !homes.contains(it.home.lowercase())
        }
    }

    /**
     * Merges owned fields (id, letter, home, title, name) onto the last-read raw JSON objects
     * so Mac-only fields (folder, listed, pair, ...) ride along untouched and original `title`
     * is never overwritten by the live page title.
     */
    internal fun mergePinsWithRaw(pins: List<PinDef>, rawById: Map<String, String>): String {
        val out = pins.map { pin ->
            val key = pin.id.uppercase()
            val baseObj = rawById[key]?.let {
                runCatching { Store.json.parseToJsonElement(it) as? JsonObject }.getOrNull()
            }
            val map = LinkedHashMap<String, JsonElement>()
            if (baseObj != null) map.putAll(baseObj)
            map["id"] = JsonPrimitive(pin.id)
            map["letter"] = JsonPrimitive(pin.letter)
            map["home"] = JsonPrimitive(pin.home)
            if (!map.containsKey("title")) {
                map["title"] = JsonPrimitive(pin.title)
            }
            if (pin.name != null) {
                map["name"] = JsonPrimitive(pin.name)
            } else {
                map.remove("name")
            }
            JsonObject(map)
        }
        return Store.json.encodeToString(JsonArray(out))
    }

    internal fun extractRawPinObjects(rawArrayJson: String): MutableMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val arr = runCatching { Store.json.parseToJsonElement(rawArrayJson) as? JsonArray }.getOrNull()
            ?: return out
        for (elem in arr) {
            val obj = elem as? JsonObject ?: continue
            val id = (obj["id"] as? JsonPrimitive)?.content ?: continue
            out[id.uppercase()] = Store.json.encodeToString(JsonElement.serializer(), obj)
        }
        return out
    }

    /**
     * Merges chunked bookmark parts (`bookmarks`, `bookmarks.2`, ...) into one tree,
     * combining folders with the same `id` across parts in part order (SYNC.md).
     */
    internal fun mergeBookmarkParts(parts: List<List<Bookmark>>): List<Bookmark> {
        var result = mutableListOf<Bookmark>()
        for (part in parts) {
            result = mergeBookmarkLists(result, part)
        }
        return result
    }

    private fun mergeBookmarkLists(base: MutableList<Bookmark>, incoming: List<Bookmark>): MutableList<Bookmark> {
        for (node in incoming) {
            if (node.isFolder) {
                val idx = base.indexOfFirst { it.isFolder && it.id.equals(node.id, ignoreCase = true) }
                if (idx >= 0) {
                    val existing = base[idx]
                    val mergedChildren = mergeBookmarkLists(
                        (existing.children ?: emptyList()).toMutableList(),
                        node.children ?: emptyList(),
                    )
                    base[idx] = existing.copy(children = mergedChildren)
                    continue
                }
            }
            base.add(node)
        }
        return base
    }

    /**
     * Splits a bookmark tree depth-first into parts each <= [limitBytes] UTF-8 bytes
     * (SYNC.md "Big bookmark lists"). A folder that continues in the next part keeps its
     * exact same `id` and `title`.
     */
    internal fun splitBookmarks(roots: List<Bookmark>, limitBytes: Int = BOOKMARK_PART_LIMIT): List<List<Bookmark>> {
        if (roots.isEmpty()) return listOf(emptyList())
        val wholeBytes = Store.json.encodeToString(roots).toByteArray(Charsets.UTF_8).size
        if (wholeBytes <= limitBytes) return listOf(roots)

        val parts = mutableListOf<List<Bookmark>>()
        var current = mutableListOf<Bookmark>()

        fun byteSize(list: List<Bookmark>): Int =
            Store.json.encodeToString(list).toByteArray(Charsets.UTF_8).size

        fun flush() {
            if (current.isNotEmpty()) {
                parts.add(current)
                current = mutableListOf()
            }
        }

        fun append(node: Bookmark) {
            current.add(node)
            if (byteSize(current) <= limitBytes) return
            current.removeAt(current.lastIndex)

            if (!node.isFolder || node.children.isNullOrEmpty()) {
                flush()
                current.add(node)
                return
            }

            // Split folder children across parts, repeating folder id & title.
            var slice = mutableListOf<Bookmark>()
            for (child in node.children) {
                slice.add(child)
                val probe = current + node.copy(children = slice)
                if (byteSize(probe) > limitBytes) {
                    slice.removeAt(slice.lastIndex)
                    if (slice.isNotEmpty()) {
                        current.add(node.copy(children = slice))
                    }
                    flush()
                    slice = mutableListOf(child)
                }
            }
            if (slice.isNotEmpty()) {
                current.add(node.copy(children = slice))
                if (byteSize(current) > limitBytes) {
                    val last = current.removeAt(current.lastIndex)
                    flush()
                    current.add(last)
                }
            }
        }

        for (root in roots) append(root)
        flush()
        return parts.ifEmpty { listOf(emptyList()) }
    }

    /** Produces compact JSON with deterministically sorted object keys for no-echo comparison. */
    internal fun canonicalJson(raw: String): String {
        val elem = runCatching { Store.json.parseToJsonElement(raw) }.getOrNull() ?: return raw.trim()
        return Store.json.encodeToString(JsonElement.serializer(), sortKeys(elem))
    }

    private fun sortKeys(elem: JsonElement): JsonElement = when (elem) {
        is JsonObject -> JsonObject(TreeMap(elem.mapValues { sortKeys(it.value) }))
        is JsonArray -> JsonArray(elem.map(::sortKeys))
        is JsonPrimitive, JsonNull -> elem
    }
}
