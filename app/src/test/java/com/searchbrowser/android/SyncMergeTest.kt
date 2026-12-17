package com.searchbrowser.android

import com.searchbrowser.android.data.Bookmark
import com.searchbrowser.android.data.PhoneThings
import com.searchbrowser.android.data.PinDef
import com.searchbrowser.android.data.SharedSettings
import com.searchbrowser.android.data.SyncAgreed
import com.searchbrowser.android.data.SyncEntry
import com.searchbrowser.android.data.SyncFile
import com.searchbrowser.android.data.SyncItems
import com.searchbrowser.android.data.SyncMerge
import com.searchbrowser.android.data.SyncOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The merge behind sync through a folder, against items as Search on the Mac writes them. */
class SyncMergeTest {
    private val home = SyncItems.FIRST_SPACE
    private val work = id(0xE)

    private fun id(n: Int) = "AAAAAAAA-0000-4000-8000-%012X".format(n)
    private fun pin(n: Int, site: String, name: String? = null) = PinDef(id(n), site.take(1).uppercase(), "https://$site/", site, name)
    private fun mark(n: Int, title: String) = Bookmark(id(n), title, "https://$title.example/")
    private fun folder(n: Int, title: String, vararg held: Bookmark) = Bookmark(id(n), title, null, held.toList())

    /** A Mac: two spaces, a pin row in a folder, a shared pin and a little tree of bookmarks. */
    private fun mac(at: Double = 1000.0, vararg more: Pair<String, String?>): Map<String, SyncEntry> = (
        mapOf(
            "space:$home" to """{"colour":0,"icon":"house","name":"Personal"}""",
            "space:$work" to """{"colour":3,"icon":"briefcase","name":"Work","sharesSignIns":true}""",
            "gradient:$work" to """{"angle":135,"colours":["#FF0000","#00FF00"],"grain":false}""",
            "order:spaces" to """["$home","$work"]""",
            "pin:$home:${id(1)}" to """{"home":"https://mail.example/","letter":"M"}""",
            "pin:$home:${id(2)}" to """{"home":"https://git.example/","letter":"G","listed":true}""",
            "title:pin:${id(1)}" to "\"Inbox\"",
            "title:pin:${id(2)}" to "\"Git\"",
            "infolder:${id(2)}" to "\"${id(0xF)}\"",
            "order:pins:$home" to """["${id(1)}","${id(2)}"]""",
            "pin:$work:${id(3)}" to """{"home":"https://work.example/","letter":"W"}""",
            "title:pin:${id(3)}" to "\"Work\"",
            "order:pins:$work" to """["${id(3)}"]""",
            "pin:shared:${id(4)}" to """{"home":"https://all.example/","letter":"A"}""",
            "title:pin:${id(4)}" to "\"All\"",
            "order:pins:shared" to """["${id(4)}"]""",
            "pinfolder:$home:${id(0xF)}" to """{"name":"Code"}""",
            "pinfolders:$home" to """["${id(0xF)}"]""",
            "bm:${id(20)}" to """{"title":"Reading"}""",
            "bm:${id(21)}" to """{"title":"one","url":"https://one.example/"}""",
            "bm:${id(22)}" to """{"title":"two","url":"https://two.example/"}""",
            "kids:root" to """["${id(20)}","${id(22)}"]""",
            "kids:${id(20)}" to """["${id(21)}"]""",
            "future:thing" to """{"x":1}""",
        ) + more
        ).mapValues { SyncEntry(it.value, at, "MAC") }

    private val noSettings = SharedSettings()

    private fun pass(
        agreed: SyncAgreed?,
        theirs: Map<String, SyncEntry>,
        pins: List<PinDef>? = emptyList(),
        marks: List<Bookmark> = emptyList(),
        settings: SharedSettings = noSettings,
        theirsApp: Map<String, SyncEntry> = emptyMap(),
        chosen: String? = null,
        removed: Set<String> = emptySet(),
        now: Double = 2000.0,
    ): SyncOutcome = SyncItems.pass(
        PhoneThings(pins, marks, settings, chosen, removed),
        agreed,
        listOf(theirs).filter { it.isNotEmpty() },
        listOf(theirsApp).filter { it.isNotEmpty() },
        "PHONE",
        now,
    )

    /** What a pass leaves the phone with goes into the next one. */
    private fun SyncOutcome.again(
        theirs: Map<String, SyncEntry>,
        pins: List<PinDef>? = this.pins,
        marks: List<Bookmark> = this.bookmarks!!,
        chosen: String? = null,
        removed: Set<String> = emptySet(),
        now: Double = 3000.0,
    ) = pass(agreed, theirs, pins, marks, settings ?: noSettings, emptyMap(), chosen, removed, now)

    private val SyncOutcome.deleted get() = items.filterValues { it.v == null }.keys

    @Test
    fun aPhoneJoiningTakesWhatTheMacHas() {
        val out = pass(null, mac())
        assertEquals(listOf("Personal", "Work"), out.spaces.map { it.name })
        assertEquals(listOf("https://mail.example/", "https://git.example/"), out.pins!!.map { it.home })
        assertEquals("Inbox", out.pins!!.first().title)
        assertEquals(listOf(folder(20, "Reading", mark(21, "one")), mark(22, "two")), out.bookmarks)
        assertEquals("nothing of the Mac's is changed", mac(), out.items)
    }

    @Test
    fun joiningAddsWhatOnlyThePhoneHasAndNothingTwice() {
        val out = pass(
            null,
            mac(),
            pins = listOf(PinDef("bbbbbbbb-0000-4000-8000-000000000001", "M", "https://mail.example/", "Mail"), pin(9, "new.example")),
            marks = listOf(mark(30, "two").copy(url = "https://two.example/"), mark(31, "three"), folder(20, "Reading", mark(32, "four"))),
        )
        assertEquals(listOf("https://mail.example/", "https://git.example/", "https://new.example/"), out.pins!!.map { it.home })
        assertEquals(
            listOf(folder(20, "Reading", mark(21, "one"), mark(32, "four")), mark(22, "two"), mark(31, "three")),
            out.bookmarks,
        )
        assertTrue(out.deleted.isEmpty())
    }

    @Test
    fun joiningDoesNotBringBackWhatWasDeleted() {
        val theirs = mac(1000.0, "bm:${id(40)}" to null, "pin:$home:${id(41)}" to null)
        val out = pass(null, theirs, pins = listOf(pin(41, "gone.example")), marks = listOf(mark(40, "gone")))
        assertFalse(out.pins!!.any { it.id == id(41) })
        assertFalse(out.bookmarks!!.any { it.id == id(40) })
    }

    @Test
    fun anUnchangedPhoneWritesNothingNew() {
        val first = pass(null, mac(), pins = listOf(pin(9, "new.example")), marks = listOf(mark(31, "three")))
        val second = first.again(mac())
        assertEquals(first.items, second.items)
        assertEquals(first.agreed!!.items, second.agreed!!.items)
    }

    @Test
    fun whatIsMissingHereIsNeverTakenForADeletion() {
        val first = pass(null, mac())
        val second = first.again(mac(), pins = emptyList(), marks = emptyList())
        assertTrue(second.deleted.isEmpty())
        assertEquals(first.pins, second.pins)
        assertEquals(first.bookmarks, second.bookmarks)
    }

    @Test
    fun onlyWhatWasRemovedByHandIsDeletedAndWithItsPlace() {
        val first = pass(null, mac())
        val second = first.again(
            mac(),
            pins = first.pins!!.filter { it.id != id(2) },
            marks = listOf(mark(22, "two")),
            removed = setOf(id(2), id(20).lowercase(), id(21)),
        )
        assertEquals(
            setOf("pin:$home:${id(2)}", "title:pin:${id(2)}", "infolder:${id(2)}", "bm:${id(20)}", "bm:${id(21)}", "kids:${id(20)}"),
            second.deleted,
        )
        assertEquals("""["${id(1)}"]""", second.items["order:pins:$home"]!!.v)
        assertEquals("""["${id(22)}"]""", second.items["kids:root"]!!.v)
    }

    @Test
    fun whatThePhoneDoesNotShowRidesAlong() {
        val first = pass(null, mac())
        val renamed = first.pins!!.map { if (it.id == id(2)) it.copy(name = "Code") else it }
        val second = first.again(mac(), pins = renamed.reversed())
        assertEquals("""{"home":"https://git.example/","letter":"G","listed":true,"name":"Code"}""", second.items["pin:$home:${id(2)}"]!!.v)
        assertEquals("""["${id(2)}","${id(1)}"]""", second.items["order:pins:$home"]!!.v)
        val touched = setOf("pin:$home:${id(2)}", "order:pins:$home")
        assertEquals(mac() - touched, second.items - touched)
    }

    @Test
    fun aPinThatIsNotAWebPageIsCarriedWhereItWas() {
        val theirs = mac(
            1000.0,
            "pin:$home:${id(5)}" to """{"home":"file:///Users/me/notes.html","letter":"N"}""",
            "order:pins:$home" to """["${id(1)}","${id(5)}","${id(2)}"]""",
        )
        val first = pass(null, theirs)
        assertEquals(listOf(id(1), id(2)), first.pins!!.map { it.id })
        val second = first.again(theirs, pins = first.pins!! + pin(9, "new.example"))
        assertEquals("""["${id(1)}","${id(5)}","${id(2)}","${id(9)}"]""", second.items["order:pins:$home"]!!.v)
    }

    @Test
    fun theLaterChangeWins() {
        val first = pass(null, mac())
        val theirs = mac() + ("pin:$home:${id(1)}" to SyncEntry("""{"home":"https://mail.example/","letter":"M","name":"Post"}""", 5000.0, "MAC"))
        assertEquals("Post", first.again(theirs).pins!!.first().name)
        val mine = first.pins!!.map { if (it.id == id(1)) it.copy(name = "Mail") else it }
        assertEquals("Post", first.again(theirs, pins = mine, now = 4000.0).pins!!.first().name)
        assertEquals("Mail", first.again(theirs, pins = mine, now = 6000.0).pins!!.first().name)
    }

    @Test
    fun aDeletionOnTheMacArrives() {
        val first = pass(null, mac())
        val theirs = mac() + listOf("pin:$home:${id(1)}", "title:pin:${id(1)}", "bm:${id(22)}").associateWith { SyncEntry(null, 2500.0, "MAC") }
        val second = first.again(theirs)
        assertEquals(listOf(id(2)), second.pins!!.map { it.id })
        assertEquals(listOf("Reading"), second.bookmarks!!.map { it.title })
    }

    @Test
    fun anotherSpaceShowsItsOwnPinsAndChangesNothing() {
        val first = pass(null, mac())
        val second = first.again(mac(), chosen = work.lowercase())
        assertEquals(listOf("https://work.example/"), second.pins!!.map { it.home })
        assertEquals(work, second.agreed!!.space)
        assertEquals(first.items, second.items)
    }

    @Test
    fun aSpaceDeletedOnTheMacFallsBackToTheFirst() {
        val first = pass(null, mac(), chosen = work)
        val gone = listOf("space:$work", "pin:$work:${id(3)}", "title:pin:${id(3)}", "order:pins:$work").associateWith { SyncEntry(null, 2500.0, "MAC") }
        val second = first.again(mac() + gone + ("order:spaces" to SyncEntry("""["$home"]""", 2500.0, "MAC")), chosen = work)
        assertEquals(home, second.agreed!!.space)
        assertEquals(listOf(id(1), id(2)), second.pins!!.map { it.id })
        assertTrue("pin:$work:${id(3)}" in second.deleted)
    }

    @Test
    fun aPhoneAloneClaimsNoOrderAndNoSettings() {
        val out = pass(null, emptyMap(), listOf(pin(9, "new.example")), listOf(folder(20, "Mine", mark(31, "three"))), SharedSettings("bing", "", "", "dark"))
        assertNull(out.agreed)
        assertTrue(out.app.isEmpty())
        assertTrue(out.items.values.all { it.t == 0.0 && it.v != null })
        assertEquals(
            setOf("pin:$home:${id(9)}", "title:pin:${id(9)}", "bm:${id(20)}", "bm:${id(31)}", "kids:${id(20)}"),
            out.items.keys,
        )
    }

    @Test
    fun pinsMadeBeforeAMacWasSeenMoveToItsSpace() {
        val mine = listOf(pin(9, "new.example"))
        val alone = pass(null, emptyMap(), mine)
        // A Mac whose first space was deleted: it has no place for pins of that one.
        val theirs = (mac().filterKeys { !it.contains(home) } + ("order:spaces" to SyncEntry("""["$work"]""", 1000.0, "MAC")) + alone.items)
        val joined = pass(null, theirs, mine)
        assertEquals(listOf(id(3), id(9)), joined.pins!!.map { it.id })
        assertNotNull(joined.items["pin:$work:${id(9)}"]!!.v)
    }

    @Test
    fun settingsAreTheMacsUntilChangedHere() {
        val theirs = mapOf("set:look" to "\"dark\"", "set:search.engine" to "\"lumen\"", "set:shield" to "true").mapValues { SyncEntry(it.value, 1000.0, "MAC") }
        val here = SharedSettings("google", "", "", "system")
        val first = pass(null, mac(), settings = here, theirsApp = theirs)
        assertEquals("dark", first.settings!!.look)
        // This phone doesn't know that engine and keeps its own, which isn't a choice made here.
        val shown = here.copy(look = "dark")
        val kept = first.agreed!!.copy(settings = shown)
        val second = pass(kept, mac(), settings = shown, theirsApp = theirs, now = 3000.0)
        assertEquals("\"lumen\"", second.app["set:search.engine"]!!.v)
        val third = pass(kept, mac(), settings = shown.copy(engine = "kagi"), theirsApp = theirs, now = 3000.0)
        assertEquals(SyncEntry("\"kagi\"", 3000.0, "PHONE"), third.app["set:search.engine"])
        assertEquals(theirs["set:shield"], third.app["set:shield"])
    }

    @Test
    fun withPinsOffNoPinChanges() {
        val first = pass(null, mac(), pins = null, marks = listOf(mark(31, "three")))
        assertNull(first.pins)
        assertEquals(mac().filterKeys { "pin" in it }, first.items.filterKeys { "pin" in it })
        assertEquals(listOf(id(1), id(2)), first.again(mac(), pins = emptyList()).pins!!.map { it.id })
    }

    @Test
    fun aFileReadsBackAndOthersAreRefused() {
        val file = SyncFile(SyncMerge.FORMAT, id(1), "Pixel", SyncItems.PROFILE, 1.5, mac())
        assertEquals(file, SyncMerge.decode(SyncMerge.encode(file), SyncItems.PROFILE))
        assertNull(SyncMerge.decode(SyncMerge.encode(file), SyncItems.APP))
        assertNull(SyncMerge.decode(SyncMerge.encode(file.copy(format = 2)), SyncItems.PROFILE))
        assertNull(SyncMerge.decode(SyncMerge.encode(file).copyOf(200), SyncItems.PROFILE))
        assertNull(SyncMerge.decode("{}".toByteArray(), SyncItems.PROFILE))
    }

    @Test
    fun foldersThatHoldEachOtherAreShownOnce() {
        val loop = mapOf(
            "bm:${id(1)}" to """{"title":"a"}""", "bm:${id(2)}" to """{"title":"b"}""",
            "kids:${id(1)}" to """["${id(2)}"]""", "kids:${id(2)}" to """["${id(1)}"]""",
        )
        assertEquals(listOf(folder(1, "a", folder(2, "b"))), SyncItems.bookmarksIn(loop))
    }
}
