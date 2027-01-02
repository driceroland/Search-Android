package com.searchbrowser.android.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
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

/** What sync reads from the browser and gives back to it. Called on the main thread. */
interface SyncHost {
    val pinDefs: List<PinDef>
    val deviceTabs: DeviceTabs

    /** [dropping]: the pins shown before are another space's, so they go rather than stay as tabs. */
    fun adoptPins(defs: List<PinDef>, dropping: Boolean = false)
}

/**
 * Sync through a folder the person chooses, the one Search on the Mac uses for "Sync Macs
 * through a folder". Pins, bookmarks and the few shared settings go both ways in the Mac's own
 * format (see SyncMerge.kt); a Mac that also syncs with iCloud carries them on to the iPhone.
 *
 * Open tabs are between phones only: the Mac's folder has no place for them, so they are in
 * "Search Sync/tabs", which a Mac doesn't read.
 *
 * Private tabs, history, passwords and site data never leave the phone.
 */
object FolderSync {
    const val FIRST_SPACE_ID = SyncItems.FIRST_SPACE

    /** The folder Search makes inside the one chosen. */
    private const val INSIDE = "Search Sync"
    private const val TABS = "tabs"
    internal const val MAX_FILE = 32L shl 20

    /** The other phones' open tabs, by device. */
    var others by mutableStateOf<Map<String, DeviceTabs>>(emptyMap())
        private set

    /** The names of the other devices whose files were read. */
    var peers by mutableStateOf<List<String>>(emptyList())
        private set

    var spaces by mutableStateOf<List<SpaceInfo>>(emptyList())
        private set

    var problem by mutableStateOf<String?>(null)
        private set

    var deviceId: String = ""
        private set

    var host: SyncHost? = null

    private var agreed: SyncAgreed? = null

    val pinSpace: String
        get() = pinSpaceFor(Prefs.syncSpace, spaces)

    internal fun pinSpaceFor(chosen: String?, known: List<SpaceInfo>): String {
        if (chosen != null) {
            if (known.isEmpty()) return chosen
            known.firstOrNull { it.id.equals(chosen, ignoreCase = true) }?.let { return it.id }
        }
        return known.firstOrNull()?.id ?: FIRST_SPACE_ID
    }

    internal fun unionPins(theirs: List<PinDef>, ours: List<PinDef>): List<PinDef> {
        val ids = theirs.map { it.id.uppercase() }.toSet()
        val homes = theirs.map { it.home.lowercase() }.toSet()
        return theirs + ours.filter {
            !ids.contains(it.id.uppercase()) && !homes.contains(it.home.lowercase())
        }
    }

    // Passes, and everything else that touches the folder or [agreed], take turns.
    private val turn = Mutex()
    private val inOrder = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var waiting: Job? = null

    private fun inTurn(work: suspend () -> Unit) {
        inOrder.launch { turn.withLock { work() } }
    }

    @SuppressLint("HardwareIds") // Only compared here, never sent: a copied phone must not write the old one's file.
    fun init() {
        val phone = runCatching {
            Settings.Secure.getString(Store.appContext.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()
        val kept = Store.prefs.getString("sync.deviceId", null)
        val keptOn = Store.prefs.getString("sync.deviceOn", null)
        deviceId = if (!kept.isNullOrBlank() && (keptOn == null || phone == null || keptOn == phone)) {
            kept
        } else {
            UUID.randomUUID().toString().uppercase()
        }
        if (deviceId != kept || (keptOn == null && phone != null)) {
            Store.prefs.edit().putString("sync.deviceId", deviceId).putString("sync.deviceOn", phone).apply()
        }
        if (deviceId == kept) {
            agreed = runCatching { Store.json.decodeFromString<SyncAgreed>(stateFile.readText()) }.getOrNull()
        }
        agreed?.let { spaces = SyncItems.spacesIn(SyncMerge.live(it.items)) }
    }

    private val stateFile get() = Store.file("sync_agreed.json")

    val deviceName: String
        get() = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"

    // MARK: - removed by hand

    private const val REMOVED = "sync.removed"

    /** A pin or bookmark removed by hand here: the only thing deleted for the other devices. */
    fun removed(ids: Collection<String>) {
        if (!Prefs.sync || ids.isEmpty()) return
        val all = Store.prefs.getStringSet(REMOVED, null).orEmpty() + ids
        Store.prefs.edit().putStringSet(REMOVED, HashSet(all)).apply()
    }

    private fun forgetRemoved(done: Set<String>) {
        val left = Store.prefs.getStringSet(REMOVED, null).orEmpty() - done
        Store.prefs.edit().putStringSet(REMOVED, HashSet(left)).apply()
    }

    // MARK: - when

    /** A pass in [delayMs]; anything else that changes meanwhile joins it. */
    fun soon(context: Context, delayMs: Long = 2_000L) {
        if (!Prefs.sync) return
        val tree = Prefs.syncFolderUri ?: return
        val app = context.applicationContext
        synchronized(this) {
            waiting?.cancel()
            waiting = inOrder.launch {
                delay(delayMs)
                // Not a child of this job: a later change may cancel the wait, never a pass under way.
                inTurn { run(app, tree) }
            }
        }
    }

    private suspend fun run(context: Context, tree: String) {
        if (!Prefs.sync || Prefs.syncFolderUri != tree) return
        runCatching { pass(PickedFolder(context, Uri.parse(tree)), System.currentTimeMillis() / 1000.0) }
            .onFailure { Log.w("Search", "sync pass", it) }
            .onFailure { withContext(Dispatchers.Main) { problem = "Sync folder isn't accessible. Pick it again." } }
    }

    // MARK: - a pass

    private class Seen(val entry: SyncFolder.Entry, val file: SyncFile?)

    /** The devices' files as last read, so one that hasn't changed isn't read again. */
    private val cache = HashMap<String, Seen>()

    private class Scope(val place: String?, val own: SyncFolder.Entry?, val theirs: List<SyncFile>)

    private fun scope(folder: SyncFolder, root: List<SyncFolder.Entry>, scope: String): Scope {
        val place = root.firstOrNull { it.isFolder && it.name.equals(scope, ignoreCase = true) } ?: return Scope(null, null, emptyList())
        val files = folder.list(place.ref).filter { !it.isFolder && it.name.endsWith(".json", ignoreCase = true) }
        val own = files.firstOrNull { it.name.equals("$deviceId.json", ignoreCase = true) }
        val theirs = files.filter { it !== own }.mapNotNull { file(folder, it, scope) }.filter { it.device != deviceId }
        return Scope(place.ref, own, theirs)
    }

    /** A device's file. One that can't be read just now is left for a later pass. */
    private fun file(folder: SyncFolder, entry: SyncFolder.Entry, scope: String): SyncFile? {
        if (entry.size > MAX_FILE) return null
        val held = cache[entry.ref]
        if (held != null && entry.modified > 0 && held.entry == entry) return held.file
        val bytes = runCatching { folder.read(entry.ref) }.getOrNull() ?: return null
        return SyncMerge.decode(bytes, scope).also { cache[entry.ref] = Seen(entry, it) }
    }

    internal suspend fun pass(chosen: SyncFolder, now: Double) {
        val host = host ?: return
        val top = chosen.list(null)
        val inside = if (isInside(chosen, top)) null else inside(top) ?: chosen.makeFolder(null, INSIDE)
        val root = if (inside == null) top else chosen.list(inside)
        val items = scope(chosen, root, SyncItems.PROFILE)
        val app = scope(chosen, root, SyncItems.APP)
        val tabs = readTabs(chosen, root)

        // Nothing new here or in the folder, as after most page loads: only the open tabs are left.
        val was = last
        if (was != null && items.own != null && was.sameFiles(items, app) && was.here.sameAs(withContext(Dispatchers.Main) { things(host) })) {
            showOthers(items, tabs.second)
            writeTabs(chosen, inside, tabs.first, withContext(Dispatchers.Main) { host.deviceTabs })
            return
        }

        // Merged away from the main thread, then put in place in one go there, unless something
        // was pinned, saved or removed here meanwhile: then it is merged again with that.
        var here = withContext(Dispatchers.Main) { things(host) }
        val held = agreed
        var outcome: SyncOutcome
        var open: DeviceTabs
        while (true) {
            if (!Prefs.sync) return
            val merged = SyncItems.pass(here, held, items.theirs.map { it.items }, app.theirs.map { it.items }, deviceId, now)
            val done = withContext(Dispatchers.Main) {
                val latest = things(host)
                if (!latest.sameAs(here)) {
                    here = latest
                    null
                } else {
                    merged.copy(agreed = merged.agreed?.let { adopt(host, here, held, merged, it) }) to host.deviceTabs
                }
            } ?: continue
            outcome = done.first
            open = done.second
            break
        }
        showOthers(items, tabs.second)

        // What was agreed is kept first: a file written without it would look like a new device's.
        val fresh = outcome.agreed
        if (fresh != null) {
            if (fresh != agreed) {
                agreed = fresh
                Store.writeAtomic(stateFile, Store.json.encodeToString(fresh).toByteArray(Charsets.UTF_8))
            }
            forgetRemoved(here.removed)
        }
        writeItems(chosen, inside, SyncItems.PROFILE, items, outcome.items, now)
        if (outcome.app.isNotEmpty()) writeItems(chosen, inside, SyncItems.APP, app, outcome.app, now)
        writeTabs(chosen, inside, tabs.first, open)
        last = Last(withContext(Dispatchers.Main) { things(host) }, items.theirs, app.theirs)
    }

    /** What the last pass started and ended with. */
    private class Last(val here: PhoneThings, val items: List<SyncFile>, val app: List<SyncFile>) {
        fun sameFiles(items: Scope, app: Scope) = same(this.items, items.theirs) && same(this.app, app.theirs)
        private fun same(a: List<SyncFile>, b: List<SyncFile>) = a.size == b.size && a.indices.all { a[it] === b[it] }
    }

    private var last: Last? = null

    private fun things(host: SyncHost) = PhoneThings(
        pins = if (Prefs.syncPins) host.pinDefs else null,
        bookmarks = Bookmarks.roots,
        settings = Prefs.shared,
        chosenSpace = Prefs.syncSpace,
        removed = Store.prefs.getStringSet(REMOVED, null).orEmpty().toSet(),
    )

    private suspend fun showOthers(items: Scope, tabs: Map<String, DeviceTabs>) = withContext(Dispatchers.Main) {
        problem = null
        others = tabs
        peers = (items.theirs.map { it.name ?: "Search" } + tabs.values.map { it.name }).filter { it.isNotBlank() }.distinct().sorted()
    }

    private fun inside(top: List<SyncFolder.Entry>): String? =
        top.firstOrNull { it.isFolder && it.name.equals(INSIDE, ignoreCase = true) }?.ref

    /** The folder chosen is itself the one Search makes, when that is the one kept in step. */
    private fun isInside(chosen: SyncFolder, top: List<SyncFolder.Entry>): Boolean =
        inside(top) == null && (chosen.name.equals(INSIDE, ignoreCase = true) || top.any { it.isFolder && isProfile(it.name) })

    private fun isProfile(name: String) = name.startsWith("profile-") && SyncItems.isUuid(name.removePrefix("profile-"))

    /** What the pass came to, put in place here. Returns it with what this phone then has. */
    private fun adopt(host: SyncHost, here: PhoneThings, held: SyncAgreed?, out: SyncOutcome, agreed: SyncAgreed): SyncAgreed {
        spaces = out.spaces
        val chosen = Prefs.syncSpace
        if (chosen != null && out.spaces.isNotEmpty() && out.spaces.none { it.id.equals(chosen, ignoreCase = true) }) {
            Prefs.updateSyncSpace(null)
        }
        out.pins?.let { pins ->
            if (shape(pins) != shape(here.pins)) host.adoptPins(pins, dropping = held != null && held.space != agreed.space)
        }
        out.bookmarks?.let { Bookmarks.adopt(it) }
        out.settings?.let { Prefs.adopt(it) }
        return agreed.copy(
            pins = if (out.pins != null) host.pinDefs.map { it.copy(id = SyncItems.uuid(it.id)) } else agreed.pins,
            settings = Prefs.shared,
        )
    }

    private fun writeItems(folder: SyncFolder, inside: String?, scope: String, at: Scope, items: Map<String, SyncEntry>, now: Double) {
        val was = at.own?.let { file(folder, it, scope) }
        if (was != null && was.items == items && was.name == deviceName) return
        if (was == null && items.isEmpty()) return
        val place = at.place ?: folder.makeFolder(inside, scope)
        val file = SyncFile(SyncMerge.FORMAT, deviceId, deviceName, scope, now, items)
        folder.write(place, "$deviceId.json", at.own?.ref, SyncMerge.encode(file))
    }

    // MARK: - open tabs, between phones

    private fun readTabs(folder: SyncFolder, root: List<SyncFolder.Entry>): Pair<Scope, Map<String, DeviceTabs>> {
        val place = root.firstOrNull { it.isFolder && it.name == TABS } ?: return Scope(null, null, emptyList()) to emptyMap()
        val files = folder.list(place.ref).filter { !it.isFolder && it.name.endsWith(".json", ignoreCase = true) }
        val own = files.firstOrNull { it.name.equals("$deviceId.json", ignoreCase = true) }
        val found = LinkedHashMap<String, DeviceTabs>()
        for (entry in files) {
            if (entry === own || entry.size > MAX_FILE) continue
            val id = entry.name.dropLast(".json".length)
            runCatching { folder.read(entry.ref)?.let { Store.json.decodeFromString<DeviceTabs>(it.toString(Charsets.UTF_8)) } }
                .getOrNull()?.let { found[id] = it }
        }
        return Scope(place.ref, own, emptyList()) to found
    }

    /** Written again only when the tabs or the name changed, never for the time alone. */
    private fun writeTabs(folder: SyncFolder, inside: String?, at: Scope, tabs: DeviceTabs) {
        val was = at.own?.let { own ->
            runCatching { folder.read(own.ref)?.let { Store.json.decodeFromString<DeviceTabs>(it.toString(Charsets.UTF_8)) } }.getOrNull()
        }
        if (was != null && was.copy(at = tabs.at) == tabs) return
        val place = at.place ?: folder.makeFolder(inside, TABS)
        folder.write(place, "$deviceId.json", at.own?.ref, Store.json.encodeToString(tabs).toByteArray(Charsets.UTF_8))
    }

    // MARK: - off

    /** Forgets what was agreed, so turning sync on again starts as a device joining. */
    private fun forget() {
        agreed = null
        last = null
        cache.clear()
        stateFile.delete()
        Store.prefs.edit().remove(REMOVED).apply()
    }

    private suspend fun clearShown() = withContext(Dispatchers.Main) {
        others = emptyMap()
        peers = emptyList()
        spaces = emptyList()
        problem = null
    }

    /** Off: this phone's files leave the folder. What is in the browser stays as it is. */
    fun stop(context: Context) = leave(context, Prefs.syncFolderUri) { it.equals("$deviceId.json", ignoreCase = true) }

    /** Another folder: this phone leaves the old one and joins the new one. */
    fun moveTo(context: Context, uri: String) {
        val old = Prefs.syncFolderUri
        Prefs.updateSyncFolderUri(uri)
        if (old != null && old != uri) {
            leave(context, old) { it.equals("$deviceId.json", ignoreCase = true) }
        } else {
            inTurn { forget() }
        }
    }

    /** Deletes everything Search keeps in the folder and turns sync off here. */
    fun erase(context: Context) {
        val tree = Prefs.syncFolderUri
        Prefs.updateSync(false)
        leave(context, tree) { true }
    }

    fun disconnect() {
        Prefs.updateSync(false) // Takes this phone's files out first, through stop().
        Prefs.updateSyncFolderUri(null)
        Prefs.updateSyncSpace(null)
    }

    private fun leave(context: Context, tree: String?, which: (name: String) -> Boolean) {
        val app = context.applicationContext
        synchronized(this) { waiting?.cancel() }
        inTurn {
            forget()
            clearShown()
            if (tree != null) runCatching { clear(PickedFolder(app, Uri.parse(tree)), which) }
        }
    }

    /** Deletes Search's own files that [which] picks, and nothing else in the folder. */
    internal fun clear(chosen: SyncFolder, which: (name: String) -> Boolean) {
        val top = chosen.list(null)
        val root = inside(top)?.let(chosen::list) ?: if (isInside(chosen, top)) top else return
        for (scope in root) {
            if (!scope.isFolder || !(scope.name == SyncItems.APP || scope.name == TABS || isProfile(scope.name))) continue
            for (file in chosen.list(scope.ref)) {
                val device = file.name.dropLast(".json".length)
                if (!file.isFolder && file.name.endsWith(".json", ignoreCase = true) && SyncItems.isUuid(device) && which(file.name)) {
                    runCatching { chosen.delete(file.ref) }
                }
            }
        }
    }
}
