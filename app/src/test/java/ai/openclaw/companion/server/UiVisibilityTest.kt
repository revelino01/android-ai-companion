package ai.openclaw.companion.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiVisibilityTest {

    private fun n(
        id: Int,
        bounds: String,
        text: String = "",
        clickable: Boolean = false,
        visible: Boolean = true,
        children: List<MutableMap<String, Any?>> = emptyList()
    ): MutableMap<String, Any?> {
        val m = linkedMapOf<String, Any?>("id" to id, "text" to text, "bounds" to bounds, "clickable" to clickable)
        if (!visible) m["visibleToUser"] = false
        if (children.isNotEmpty()) m["children"] = children
        return m
    }

    // ─── normalize and clip ──────────────────────────────────

    @Test
    fun upsideDownBoundsAreOrdered() {
        assertEquals(UiVisibility.Box(98, 3168, 394, 3453), UiVisibility.normalize(98, 3453, 394, 3168))
    }

    @Test
    fun belowTheScreenClipsToNothing() {
        val box = UiVisibility.normalize(98, 3453, 394, 3168)
        assertNull(UiVisibility.clip(box, 1440, 3168))
    }

    @Test
    fun partlyOnScreenIsCut() {
        val c = UiVisibility.clip(UiVisibility.Box(-20, 3000, 500, 3400), 1440, 3168)!!
        assertEquals("0,3000,500,3168", c.wire())
    }

    @Test
    fun fullyOnScreenIsUnchanged() {
        val b = UiVisibility.Box(10, 20, 30, 40)
        assertEquals(b, UiVisibility.clip(b, 1440, 3168))
    }

    @Test
    fun zeroSizeIsNotVisible() {
        assertNull(UiVisibility.clip(UiVisibility.Box(10, 10, 10, 50), 1440, 3168))
    }

    @Test
    fun unknownScreenSizeKeepsTheBox() {
        val b = UiVisibility.Box(10, 20, 30, 40)
        assertEquals(b, UiVisibility.clip(b, 0, 0))
    }

    @Test
    fun parseBoundsReadsTheWireForm() {
        assertEquals(UiVisibility.Box(1, 2, 3, 4), UiVisibility.parseBounds("1,2,3,4"))
        assertNull(UiVisibility.parseBounds("1,2,3"))
        assertNull(UiVisibility.parseBounds(null))
    }

    // ─── covered ─────────────────────────────────────────────

    @Test
    fun rowUnderAFloatingBarIsMarkedCovered() {
        // Settings: list with "About phone" row, then a floating search bar drawn on top of it.
        val row = n(2, "0,100,1440,300", "About phone", clickable = true)
        val list = n(1, "0,0,1440,3000", children = listOf(row))
        val bar = n(3, "40,150,1400,280", "Search settings", clickable = true)
        val root = n(0, "0,0,1440,3168", children = listOf(list, bar))
        UiVisibility.markCovered(root)
        assertEquals(3, row["coveredBy"])
        assertFalse(bar.containsKey("coveredBy"))
    }

    @Test
    fun aClickableParentDoesNotCoverItsChild() {
        val child = n(2, "0,0,100,100", "Ok", clickable = true)
        val parent = n(1, "0,0,500,500", clickable = true, children = listOf(child))
        val root = n(0, "0,0,1440,3168", children = listOf(parent))
        UiVisibility.markCovered(root)
        assertFalse(child.containsKey("coveredBy"))
        assertFalse(parent.containsKey("coveredBy"))
    }

    @Test
    fun aClickableChildDoesNotCoverItsParent() {
        val child = n(2, "200,200,300,300", "x", clickable = true)
        val parent = n(1, "0,0,500,500", clickable = true, children = listOf(child))
        val root = n(0, "0,0,1440,3168", children = listOf(parent))
        UiVisibility.markCovered(root)
        assertFalse(parent.containsKey("coveredBy"))
    }

    @Test
    fun anEarlierNodeDoesNotCoverALaterOne() {
        val first = n(1, "0,0,500,500", "a", clickable = true)
        val second = n(2, "0,0,500,500", "b", clickable = true)
        val root = n(0, "0,0,1440,3168", children = listOf(first, second))
        UiVisibility.markCovered(root)
        assertEquals(2, first["coveredBy"])
        assertFalse(second.containsKey("coveredBy"))
    }

    @Test
    fun hiddenNodesNeitherCoverNorGetMarked() {
        val row = n(1, "0,0,500,500", "row", clickable = true)
        val hiddenOverlay = n(2, "0,0,500,500", "overlay", clickable = true, visible = false)
        val root = n(0, "0,0,1440,3168", children = listOf(row, hiddenOverlay))
        UiVisibility.markCovered(root)
        assertFalse(row.containsKey("coveredBy"))
        assertFalse(hiddenOverlay.containsKey("coveredBy"))
    }

    @Test
    fun displayOnlyNodesAreNotMarked() {
        val label = n(1, "0,0,500,500", "Game Over")
        val button = n(2, "0,0,500,500", "Play", clickable = true)
        val root = n(0, "0,0,1440,3168", children = listOf(label, button))
        UiVisibility.markCovered(root)
        assertFalse(label.containsKey("coveredBy"))
    }

    @Test
    fun aSideBySideNeighbourDoesNotCover() {
        val left = n(1, "0,0,700,200", "left", clickable = true)
        val right = n(2, "700,0,1440,200", "right", clickable = true)
        val root = n(0, "0,0,1440,3168", children = listOf(left, right))
        UiVisibility.markCovered(root)
        assertFalse(left.containsKey("coveredBy"))
    }

    // ─── interactive filter ──────────────────────────────────

    @Test
    fun interactiveFilterDropsHiddenNodesAndTheirText() {
        val hiddenLabel = n(3, "0,0,10,10", "Game Over", visible = false)
        val shownLabel = n(4, "0,0,10,10", "Score 12")
        val card = n(2, "0,0,500,500", clickable = true, children = listOf(hiddenLabel, shownLabel))
        val offScreenRow = n(5, "0,3168,500,3300", "Legal", clickable = true, visible = false)
        val root = n(0, "0,0,1440,3168", children = listOf(card, offScreenRow))
        val out = UiTreeFilter.interactiveOnly(root)
        @Suppress("UNCHECKED_CAST")
        val kept = out["children"] as List<Map<String, Any?>>
        assertEquals(1, kept.size)
        assertEquals("Score 12", kept[0]["label"])
        assertTrue(kept.none { it["text"] == "Legal" })
    }
}
