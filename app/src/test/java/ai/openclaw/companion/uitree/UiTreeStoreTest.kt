package ai.openclaw.companion.uitree

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeStoreTest {

    @Test
    fun storeHandsOutNewTreeIds() {
        val store = UiTreeStore<String>()
        assertNull(store.latestTreeId())
        assertEquals("u1", store.store(listOf("a")))
        assertEquals("u2", store.store(listOf("b")))
        assertEquals("u2", store.latestTreeId())
    }

    @Test
    fun lookupFindsNodeByIndexInLatestTree() {
        val store = UiTreeStore<String>()
        val treeId = store.store(listOf("root", "field", "button"))
        assertEquals(UiTreeStore.Lookup.Found(treeId, 1, "field"), store.lookup(treeId, 1))
    }

    @Test
    fun lookupBeforeAnyReadIsStale() {
        val store = UiTreeStore<String>()
        assertEquals(UiTreeStore.Lookup.Stale(null), store.lookup("u1", 0))
    }

    @Test
    fun olderTreeIdIsStale() {
        val store = UiTreeStore<String>()
        val old = store.store(listOf("a", "b"))
        store.store(listOf("c"))
        assertEquals(UiTreeStore.Lookup.Stale("u2"), store.lookup(old, 0))
    }

    @Test
    fun unknownIdIsReported() {
        val store = UiTreeStore<String>()
        val treeId = store.store(listOf("a", "b"))
        assertEquals(UiTreeStore.Lookup.NoSuchNode(treeId, 2), store.lookup(treeId, 2))
        assertEquals(UiTreeStore.Lookup.NoSuchNode(treeId, 2), store.lookup(treeId, -1))
    }

    @Test
    fun storeKeepsItsOwnCopy() {
        val store = UiTreeStore<String>()
        val nodes = mutableListOf("a")
        val treeId = store.store(nodes)
        nodes.add("b")
        assertEquals(UiTreeStore.Lookup.NoSuchNode(treeId, 1), store.lookup(treeId, 1))
    }

    @Test
    fun setValueNeedsTreeIdIdAndText() {
        assertTrue(validateSetValue(null, 1, "x")!!.startsWith("Missing treeId"))
        assertTrue(validateSetValue(" ", 1, "x")!!.startsWith("Missing treeId"))
        assertTrue(validateSetValue("u1", null, "x")!!.startsWith("Missing id"))
        assertTrue(validateSetValue("u1", 1, null)!!.startsWith("Missing text"))
        assertNull(validateSetValue("u1", 1, ""))
        assertNull(validateSetValue("u1", 1, "hello"))
    }
}
