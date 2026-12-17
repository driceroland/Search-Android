package com.searchbrowser.android.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.TreeMap
import java.util.UUID

// The merge behind FolderSync, in the format of Search on the Mac ("Sync Macs through a
// folder", its Sync.swift and SyncMerge.swift). Plain values in, plain values out: nothing
// is read or written here, so every rule can be tested on its own.
//
// In the folder, "Search Sync/<scope>/<device>.json": one file per device per scope, written
// only by that device. Each is a flat map of items, key -> a small JSON text, with the time it
// was set and the device that set it; a deletion is the same entry with no text (a tombstone).
// The latest time wins, item by item.
//
// Where this phone differs from a Mac: it shows one space's pins and none of the pin folders,
// shared pins or spaces' looks. Whatever it doesn't show is carried along untouched, and
// something missing here is never taken for a deletion. Only what was removed by hand
// ([PhoneThings.removed]) is deleted for the other devices.

@Serializable
data class SyncEntry(
    /** The item's JSON; null for one deleted. */
    val v: String? = null,
    /** When it was set, in seconds since 1970, or just later than anything seen. */
    val t: Double,
    /** The device that set it. */
    val d: String,
)

@Serializable
data class SyncFile(
    val format: Int,
    val device: String,
    val name: String? = null,
    val scope: String,
    val written: Double,
    val items: Map<String, SyncEntry>,
)

/** What this phone has at the moment of a pass. */
data class PhoneThings(
    /** Its pins in order; null when pins don't sync. */
    val pins: List<PinDef>?,
    val bookmarks: List<Bookmark>,
    val settings: SharedSettings,
    /** The space chosen for its pins, if one was. */
    val chosenSpace: String? = null,
    /** Pins and bookmarks removed by hand since the last pass. */
    val removed: Set<String> = emptySet(),
) {
    /** The same for sync. A pin's title is its page's here and changes as it loads. */
    fun sameAs(other: PhoneThings) = shape(pins) == shape(other.pins) && bookmarks == other.bookmarks &&
        settings == other.settings && chosenSpace == other.chosenSpace && removed == other.removed
}

/** What sync goes by in a list of pins: all but their titles. */
internal fun shape(pins: List<PinDef>?): List<PinDef>? = pins?.map { it.copy(id = it.id.uppercase(), title = "") }

/** What this phone and the folder last agreed on. Null before the first other device is seen. */
@Serializable
data class SyncAgreed(
    val items: Map<String, SyncEntry> = emptyMap(),
    val app: Map<String, SyncEntry> = emptyMap(),
    /** The space whose pins were shown. */
    val space: String = SyncItems.FIRST_SPACE,
    /** The pins and settings as this phone had them afterwards, so a change here is seen as one. */
    val pins: List<PinDef> = emptyList(),
    val settings: SharedSettings? = null,
)

/** What a pass comes to. [pins], [bookmarks] and [settings] are what this phone should now show. */
data class SyncOutcome(
    /** Null while no other device has written in the folder. */
    val agreed: SyncAgreed?,
    val items: Map<String, SyncEntry>,
    val app: Map<String, SyncEntry>,
    val spaces: List<SpaceInfo> = emptyList(),
    val pins: List<PinDef>? = null,
    val bookmarks: List<Bookmark>? = null,
    val settings: SharedSettings? = null,
)

object SyncMerge {
    const val FORMAT = 1

    /** How long a deletion is remembered, as on the Mac. */
    const val TOMBSTONE_LIFE = 365.0 * 24 * 60 * 60

    /** Whether [a] beats [b] for the same item: the same answer on every device. */
    fun wins(a: SyncEntry, b: SyncEntry): Boolean {
        if (a.t != b.t) return a.t > b.t
        if (a.d != b.d) return a.d > b.d
        val x = a.v
        val y = b.v
        return when {
            x == null && y == null -> false
            x == null -> true
            y == null -> false
            else -> x > y
        }
    }

    fun merge(maps: List<Map<String, SyncEntry>>): Map<String, SyncEntry> {
        val out = HashMap<String, SyncEntry>()
        for (map in maps) {
            for ((key, entry) in map) {
                val held = out[key]
                if (held == null || wins(entry, held)) out[key] = entry
            }
        }
        return out
    }

    fun live(map: Map<String, SyncEntry>): Map<String, String> {
        val out = HashMap<String, String>()
        for ((key, entry) in map) entry.v?.let { out[key] = it }
        return out
    }

    fun prune(map: Map<String, SyncEntry>, now: Double): Map<String, SyncEntry> =
        map.filterValues { it.v != null || it.t >= now - TOMBSTONE_LIFE }

    /** [edits] written over [base]: a null text is a deletion. Later than anything in [base]. */
    fun stamp(base: Map<String, SyncEntry>, edits: Map<String, String?>, device: String, now: Double): Map<String, SyncEntry> {
        if (edits.isEmpty()) return base
        val clock = maxOf(now, (base.values.maxOfOrNull { it.t } ?: 0.0) + 0.001)
        return base + edits.mapValues { SyncEntry(it.value, clock, device) }
    }

    /** Another device's file, or null for one that is damaged, of another format or misplaced. */
    fun decode(bytes: ByteArray, scope: String): SyncFile? {
        val file = runCatching { Store.json.decodeFromString<SyncFile>(bytes.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
        if (file.format != FORMAT || file.scope != scope || file.device.isEmpty()) return null
        return file.copy(items = file.items.filterValues { it.t.isFinite() && it.t >= 0 && it.d.isNotEmpty() })
    }

    fun encode(file: SyncFile): ByteArray =
        Store.json.encodeToString(file.copy(items = TreeMap(file.items))).toByteArray(Charsets.UTF_8)
}

object SyncItems {
    const val FIRST_SPACE = "00000000-0000-0000-0000-000000000001"
    const val APP = "app"

    /** The Personal profile, the same one on every Mac and the only one this phone has. */
    const val PROFILE = "profile-00000000-0000-0000-0000-0000000000A1"

    private const val SPACES_ORDER = "order:spaces"
    private const val ROOT = "root"
    private const val SHARED = "shared"

    private fun pinKey(space: String, id: String) = "pin:$space:$id"
    private fun pinOrder(space: String) = "order:pins:$space"
    private fun pinTitle(id: String) = "title:pin:$id"
    private fun inFolder(id: String) = "infolder:$id"
    private fun markKey(id: String) = "bm:$id"
    private fun kidsKey(folder: String) = "kids:$folder"

    private val uuidShape = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

    fun isUuid(id: String) = uuidShape.matches(id)

    /** An id as the Mac writes it. One that isn't a UUID gets one, always the same. */
    fun uuid(id: String): String =
        (if (uuidShape.matches(id)) id else UUID.nameUUIDFromBytes(id.toByteArray()).toString()).uppercase()

    // MARK: - a pass

    /**
     * One pass. [agreed] is what this phone and the folder last agreed on, [theirs] and
     * [theirsApp] the other devices' items for the Personal profile and for the settings.
     */
    fun pass(
        here: PhoneThings,
        agreed: SyncAgreed?,
        theirs: List<Map<String, SyncEntry>>,
        theirsApp: List<Map<String, SyncEntry>>,
        device: String,
        now: Double,
    ): SyncOutcome {
        val pins = here.pins?.map { it.copy(id = uuid(it.id)) }
        val marks = tidy(here.bookmarks)
        val removed = here.removed.mapTo(HashSet()) { uuid(it) }

        if (agreed == null && theirs.all { it.isEmpty() }) {
            return SyncOutcome(null, alone(pins.orEmpty(), marks, here.chosenSpace, device), emptyMap())
        }

        val joining = agreed == null
        val base: Map<String, SyncEntry> = agreed?.items ?: SyncMerge.merge(theirs)
        val baseLive = SyncMerge.live(base)
        val oldSpace = agreed?.space ?: spaceFor(here.chosenSpace, spacesIn(baseLive))

        // What changed here since, written over what was agreed.
        val edits = HashMap<String, String?>()
        if (pins != null) {
            if (joining) {
                val known = pinsIn(baseLive, oldSpace)
                val gone = base.keys.filter { it.startsWith("pin:") && it !in baseLive }.mapTo(HashSet()) { it.substringAfterLast(':') }
                val fresh = pins.filter { it.id !in gone && it.id !in removed }
                pinEdits(baseLive, oldSpace, held = known, now = FolderSync.unionPins(known, fresh), removed, edits)
            } else {
                pinEdits(baseLive, oldSpace, held = agreed!!.pins.map { it.copy(id = uuid(it.id)) }, now = pins, removed, edits)
            }
        }
        val tree = bookmarksIn(baseLive)
        val wanted = if (joining) {
            val gone = base.keys.filter { it.startsWith("bm:") && it !in baseLive }.mapTo(HashSet()) { it.removePrefix("bm:") }
            joinBookmarks(tree, marks, gone + removed)
        } else {
            marks
        }
        bookmarkEdits(baseLive, tree, wanted, removed, edits)

        var merged = SyncMerge.merge(listOf(SyncMerge.stamp(base, edits, device, now)) + theirs)
        var live = SyncMerge.live(merged)
        val spaces = spacesIn(live)
        val space = spaceFor(here.chosenSpace, spaces)

        // Pins left in a space that doesn't exist (pinned here before any Mac was seen, or while
        // the space was being deleted there) move to the one shown.
        if (spaces.isNotEmpty() && spaces.none { it.id.equals(oldSpace, ignoreCase = true) }) {
            val stray = pinsIn(live, oldSpace)
            if (stray.isNotEmpty()) {
                val moves = HashMap<String, String?>()
                val shown = pinsIn(live, space)
                pinEdits(live, space, held = shown, now = FolderSync.unionPins(shown, stray), emptySet(), moves)
                stray.forEach { moves[pinKey(oldSpace, it.id)] = null }
                moves[pinOrder(oldSpace)] = null
                merged = SyncMerge.stamp(merged, moves, device, now)
                live = SyncMerge.live(merged)
            }
        }
        merged = SyncMerge.prune(merged, now)

        // The settings: the folder's win where both have one, unless changed here since.
        val appBase = agreed?.app.orEmpty()
        val appSeen = SyncMerge.merge(listOf(appBase) + theirsApp)
        val mine = settingItems(here.settings)
        val before = agreed?.settings?.let(::settingItems)
        val changed = if (before == null) emptyMap() else mine.filter { (key, text) -> before[key] != text }
        val unset = mine.filterKeys { it !in appSeen }.mapValues { SyncEntry(it.value, 0.0, device) }
        val app = SyncMerge.prune(
            SyncMerge.merge(listOf(unset, SyncMerge.stamp(appBase, changed, device, now)) + theirsApp),
            now,
        )

        val shownPins = if (pins == null) null else pinsIn(live, space)
        val settings = settingsIn(SyncMerge.live(app))
        return SyncOutcome(
            agreed = SyncAgreed(
                items = merged,
                app = app,
                space = if (pins == null) oldSpace else space,
                pins = shownPins ?: agreed?.pins.orEmpty(),
                settings = settings,
            ),
            items = merged,
            app = app,
            spaces = spaces,
            pins = shownPins,
            bookmarks = bookmarksIn(live),
            settings = settings,
        )
    }

    /**
     * What this phone writes while it is the only one in the folder: its pins and bookmarks at
     * time 0 and no order of its own, nor settings, so a device that joins keeps its own.
     */
    private fun alone(pins: List<PinDef>, marks: List<Bookmark>, chosen: String?, device: String): Map<String, SyncEntry> {
        val edits = HashMap<String, String?>()
        pinEdits(emptyMap(), spaceFor(chosen, emptyList()), emptyList(), pins, emptySet(), edits)
        bookmarkEdits(emptyMap(), emptyList(), marks, emptySet(), edits)
        return edits.filterKeys { !it.startsWith("order:") && it != kidsKey(ROOT) }
            .mapValues { SyncEntry(it.value, 0.0, device) }
    }

    // MARK: - spaces

    fun spaceFor(chosen: String?, known: List<SpaceInfo>): String = FolderSync.pinSpaceFor(chosen, known).uppercase()

    fun spacesIn(live: Map<String, String>): List<SpaceInfo> {
        val found = LinkedHashMap<String, SpaceInfo>()
        for ((key, text) in live) {
            if (!key.startsWith("space:")) continue
            val id = key.removePrefix("space:")
            val obj = obj(text) ?: continue
            if (!uuidShape.matches(id)) continue
            val name = obj.string("name") ?: continue
            found[id] = SpaceInfo(id, name.ifEmpty { "Space" }, obj.string("icon"))
        }
        return ordered(found.keys, list(live[SPACES_ORDER]).orEmpty()).mapNotNull { found[it] }
    }

    // MARK: - pins

    /** A space's pins this phone can show: web pages, and not one every space has. */
    fun pinsIn(live: Map<String, String>, space: String): List<PinDef> {
        val prefix = "pin:$space:"
        val found = LinkedHashMap<String, PinDef>()
        for ((key, text) in live) {
            if (!key.startsWith(prefix)) continue
            val id = key.removePrefix(prefix)
            if (!uuidShape.matches(id) || live.containsKey(pinKey(SHARED, id))) continue
            val obj = obj(text) ?: continue
            val letter = obj.string("letter") ?: continue
            val home = obj.string("home") ?: continue
            if (!home.startsWith("http://", ignoreCase = true) && !home.startsWith("https://", ignoreCase = true)) continue
            found[id] = PinDef(id, letter, home, string(live[pinTitle(id)]) ?: home, obj.string("name"))
        }
        return ordered(found.keys, list(live[pinOrder(space)]).orEmpty()).mapNotNull { found[it] }
    }

    /** What changed from [held], the pins as they last were here, to [now]. */
    private fun pinEdits(
        live: Map<String, String>,
        space: String,
        held: List<PinDef>,
        now: List<PinDef>,
        removed: Set<String>,
        edits: MutableMap<String, String?>,
    ) {
        val before = held.associateBy { it.id }
        for (pin in now) {
            val old = before[pin.id]
            if (old != null && old.letter == pin.letter && old.home == pin.home && old.name == pin.name) continue
            val key = pinKey(space, pin.id)
            edits[key] = over(live[key], "letter" to pin.letter, "home" to pin.home, "name" to pin.name)
            if (pinTitle(pin.id) !in live) edits[pinTitle(pin.id)] = quoted(pin.title)
        }
        val there = now.mapTo(HashSet()) { it.id }
        val gone = removed.filter { it !in there && pinKey(space, it) in live }.toSet()
        for (id in gone) {
            edits[pinKey(space, id)] = null
            if (live.keys.none { it.startsWith("pin:") && it.endsWith(":$id") && it != pinKey(space, id) }) {
                for (key in listOf(pinTitle(id), inFolder(id))) if (key in live) edits[key] = null
            }
        }
        if (now.map { it.id } != held.map { it.id } || gone.isNotEmpty()) {
            listEdit(live, pinOrder(space), list(live[pinOrder(space)]).orEmpty(), now.map { it.id }, gone, edits)
        }
    }

    // MARK: - bookmarks

    /** The tree the items say there is. One no folder lists goes at the end of the top level. */
    fun bookmarksIn(live: Map<String, String>): List<Bookmark> {
        val nodes = HashMap<String, Pair<String, String?>>()
        for ((key, text) in live) {
            if (!key.startsWith("bm:")) continue
            val id = key.removePrefix("bm:")
            if (!uuidShape.matches(id)) continue
            val obj = obj(text) ?: continue
            nodes[id] = (obj.string("title") ?: continue) to obj.string("url")
        }
        val placed = HashSet<String>()
        fun build(id: String): Bookmark? {
            val (title, url) = nodes[id] ?: return null
            if (!placed.add(id)) return null
            val children = if (url == null) list(live[kidsKey(id)]).orEmpty().mapNotNull(::build) else null
            return Bookmark(id, title, url, children)
        }
        val roots = list(live[kidsKey(ROOT)]).orEmpty().mapNotNull(::build)
        return roots + nodes.keys.sorted().mapNotNull(::build)
    }

    /** [ours] added to [theirs], matched by id, then by address; [gone] stays gone. */
    internal fun joinBookmarks(theirs: List<Bookmark>, ours: List<Bookmark>, gone: Set<String>): List<Bookmark> {
        val known = Bookmarks.flat(theirs)
        val ids = known.mapTo(HashSet()) { it.id }
        val urls = known.mapNotNullTo(HashSet()) { it.url }
        fun extra(nodes: List<Bookmark>): List<Bookmark> = nodes.mapNotNull { node ->
            val children = node.children.orEmpty()
            when {
                node.id in ids || node.id in gone -> null
                !node.isFolder -> node.takeIf { it.url !in urls }
                else -> extra(children).let { left -> if (left.isEmpty() && children.isNotEmpty()) null else node.copy(children = left) }
            }
        }
        // A folder both have: what only ours holds goes in theirs.
        val added = Bookmarks.flat(ours).filter { it.isFolder && it.id in ids }.associate { it.id to extra(it.children.orEmpty()) }
        fun grown(nodes: List<Bookmark>): List<Bookmark> = nodes.map { node ->
            if (node.isFolder) node.copy(children = grown(node.children.orEmpty()) + added[node.id].orEmpty()) else node
        }
        return grown(theirs) + extra(ours)
    }

    private fun bookmarkEdits(
        live: Map<String, String>,
        tree: List<Bookmark>,
        now: List<Bookmark>,
        removed: Set<String>,
        edits: MutableMap<String, String?>,
    ) {
        if (now == tree && removed.isEmpty()) return
        val before = Bookmarks.flat(tree).associateBy { it.id }
        val here = Bookmarks.flat(now).mapTo(HashSet()) { it.id }
        val gone = removed.filter { it !in here && markKey(it) in live }.toSet()
        fun walk(nodes: List<Bookmark>, folder: String) {
            val held = if (folder == ROOT) tree else before[folder]?.children.orEmpty()
            val ids = nodes.map { it.id }
            if (held.map { it.id } != ids) {
                // One now in another folder here isn't left behind in this one.
                val away = here - ids.toSet()
                listEdit(live, kidsKey(folder), list(live[kidsKey(folder)]).orEmpty(), ids, gone + away, edits)
            }
            for (node in nodes) {
                val old = before[node.id]
                if (old == null || old.title != node.title || old.url != node.url) {
                    edits[markKey(node.id)] = over(live[markKey(node.id)], "title" to node.title, "url" to node.url)
                }
                if (node.isFolder) walk(node.children.orEmpty(), node.id)
            }
        }
        walk(now, ROOT)
        for (id in gone) {
            edits[markKey(id)] = null
            if (kidsKey(id) in live) edits[kidsKey(id)] = null
        }
    }

    private fun tidy(nodes: List<Bookmark>): List<Bookmark> =
        nodes.map { it.copy(id = uuid(it.id), children = if (it.isFolder) tidy(it.children.orEmpty()) else null) }

    // MARK: - settings

    private const val ENGINE = "set:search.engine"
    private const val CUSTOM = "set:search.custom"
    private const val SUGGEST = "set:search.customSuggest"
    private const val LOOK = "set:look"

    private fun settingItems(settings: SharedSettings): Map<String, String> = buildMap {
        settings.engine?.let { put(ENGINE, quoted(it)) }
        settings.custom?.let { put(CUSTOM, quoted(it)) }
        settings.suggest?.let { put(SUGGEST, quoted(it)) }
        settings.look?.let { put(LOOK, quoted(it)) }
    }

    private fun settingsIn(live: Map<String, String>) =
        SharedSettings(string(live[ENGINE]), string(live[CUSTOM]), string(live[SUGGEST]), string(live[LOOK]))

    // MARK: - lists and texts

    /** The order's ids that are there, then the rest by id, as every device ends up with. */
    private fun ordered(ids: Set<String>, order: List<String>): List<String> {
        val first = order.filter { it in ids }.distinct()
        return first + (ids - first.toSet()).sorted()
    }

    /**
     * A list as it should now read: [now], with what [held] lists that this phone doesn't show
     * kept where it was. Nothing is written when that is what it says already.
     */
    private fun listEdit(
        live: Map<String, String>,
        key: String,
        held: List<String>,
        now: List<String>,
        gone: Set<String>,
        edits: MutableMap<String, String?>,
    ) {
        val here = now.toSet()
        val out = now.toMutableList()
        held.forEachIndexed { index, id ->
            if (id in here || id in gone || id in out) return@forEachIndexed
            val after = held.subList(0, index).lastOrNull { it in out }
            out.add(if (after == null) 0 else out.indexOf(after) + 1, id)
        }
        when {
            out == held -> Unit
            out.isNotEmpty() -> edits[key] = Store.json.encodeToString(out.toList())
            key in live -> edits[key] = null
        }
    }

    /** [text]'s object with these fields set, or taken out when null; its other fields stay. */
    private fun over(text: String?, vararg fields: Pair<String, String?>): String {
        val out = TreeMap<String, JsonElement>(text?.let(::obj).orEmpty())
        for ((name, value) in fields) if (value == null) out.remove(name) else out[name] = JsonPrimitive(value)
        return Store.json.encodeToString(JsonElement.serializer(), JsonObject(out))
    }

    private fun quoted(text: String) = Store.json.encodeToString(text)

    private fun element(text: String?): JsonElement? =
        text?.let { runCatching { Store.json.parseToJsonElement(it) }.getOrNull() }

    private fun obj(text: String): JsonObject? = element(text) as? JsonObject

    private fun text(element: JsonElement?): String? =
        (element as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

    private fun string(text: String?): String? = text(element(text))

    private fun JsonObject.string(name: String): String? = text(this[name])

    private fun list(text: String?): List<String>? = (element(text) as? JsonArray)?.mapNotNull(::text)
}
