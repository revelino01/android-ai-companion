package ai.openclaw.companion.parse

import ai.openclaw.companion.parse.ParseStore.Item
import ai.openclaw.companion.parse.ParseStore.Lookup
import org.junit.Assert.assertEquals
import org.junit.Test

class ParseStoreTest {

    private val play = Item(0, "text", "Play", 100, 200, 300, 260)
    private val gear = Item(1, "icon", "", 1100, 210, 1196, 266)

    @Test
    fun parseIdsCountUp() {
        val store = ParseStore()
        assertEquals("p1", store.store(1080, 2400, 10, listOf(play)).parseId)
        assertEquals("p2", store.store(1080, 2400, 10, listOf(play)).parseId)
    }

    @Test
    fun lookupFindsElementCenterInLatestParse() {
        val store = ParseStore()
        val snap = store.store(1080, 2400, 10, listOf(play, gear))
        val found = store.lookup(snap.parseId, 1) as Lookup.Found
        assertEquals(1148, found.item.centerX)
        assertEquals(238, found.item.centerY)
    }

    @Test
    fun olderParseIdIsStale() {
        val store = ParseStore()
        val first = store.store(1080, 2400, 10, listOf(play))
        store.store(1080, 2400, 10, listOf(gear))
        assertEquals(Lookup.Stale("p2"), store.lookup(first.parseId, 0))
    }

    @Test
    fun noParseYetIsStaleWithNoLatest() {
        assertEquals(Lookup.Stale(null), ParseStore().lookup("p1", 0))
    }

    @Test
    fun unknownElementIdIsReported() {
        val store = ParseStore()
        val snap = store.store(1080, 2400, 10, listOf(play, gear))
        assertEquals(Lookup.NoSuchElement("p1", 2), store.lookup(snap.parseId, 5))
    }

    @Test
    fun linesFormatIsOneElementPerLine() {
        val store = ParseStore()
        val quoted = Item(2, "text", "Say \"hi\"\nnow", 0, 0, 10, 10)
        val snap = store.store(1080, 2400, 2100, listOf(play, gear, quoted))
        assertEquals(
            "p1 1080x2400 2100ms\n" +
                "0 text \"Play\" @200,230\n" +
                "1 icon \"\" @1148,238\n" +
                "2 text \"Say \\\"hi\\\"\\nnow\" @5,5\n",
            ParseStore.formatLines(snap)
        )
    }

    @Test
    fun parseExpiresOnceAnythingActs() {
        val store = ParseStore()
        val snap = store.store(1080, 2400, 10, listOf(play), actionSeq = 7)
        assertEquals(Lookup.Expired("p1"), store.lookup(snap.parseId, 0, currentActionSeq = 8))
    }

    @Test
    fun parseStaysValidWhileNothingActs() {
        val store = ParseStore()
        val snap = store.store(1080, 2400, 10, listOf(play), actionSeq = 7)
        assert(store.lookup(snap.parseId, 0, currentActionSeq = 7) is Lookup.Found)
        assert(store.lookup(snap.parseId, 0) is Lookup.Found)
    }

    @Test
    fun staleWinsOverExpired() {
        val store = ParseStore()
        store.store(1080, 2400, 10, listOf(play), actionSeq = 1)
        store.store(1080, 2400, 10, listOf(play), actionSeq = 2)
        assert(store.lookup("p1", 0, currentActionSeq = 5) is Lookup.Stale)
    }
}
