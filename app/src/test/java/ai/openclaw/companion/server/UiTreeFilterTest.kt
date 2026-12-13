package ai.openclaw.companion.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeFilterTest {

    private fun node(
        className: String,
        text: String = "",
        desc: String = "",
        viewId: String = "",
        clickable: Boolean = false,
        scrollable: Boolean = false,
        extra: Map<String, Any?> = emptyMap(),
        children: List<Map<String, Any?>> = emptyList()
    ): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>(
            "className" to className,
            "text" to text,
            "contentDescription" to desc,
            "viewId" to viewId,
            "bounds" to "0,0,10,10",
            "clickable" to clickable,
            "scrollable" to scrollable,
            "enabled" to true
        )
        m.putAll(extra)
        if (children.isNotEmpty()) m["children"] = children
        return m
    }

    @Suppress("UNCHECKED_CAST")
    private fun kids(n: Map<String, Any?>): List<Map<String, Any?>> =
        (n["children"] as? List<Map<String, Any?>>) ?: emptyList()

    // ─── parse ────────────────────────────────────────────────

    @Test
    fun missingFilterIsAnErrorNamingBothChoices() {
        val r = UiTreeFilter.parse(null)
        assertTrue(r is UiTreeFilter.Parsed.Error)
        val msg = (r as UiTreeFilter.Parsed.Error).message
        assertTrue(msg.contains("filter=all"))
        assertTrue(msg.contains("filter=interactive"))
    }

    @Test
    fun emptyAndUnknownValuesAreErrors() {
        for (v in listOf("", "  ", "full", "true", "interactive,all", "allx")) {
            assertTrue("'$v' should be rejected", UiTreeFilter.parse(v) is UiTreeFilter.Parsed.Error)
        }
    }

    @Test
    fun allAndInteractiveAreAccepted() {
        assertEquals(UiTreeFilter.Parsed.Ok(UiTreeFilter.Mode.ALL), UiTreeFilter.parse("all"))
        assertEquals(UiTreeFilter.Parsed.Ok(UiTreeFilter.Mode.INTERACTIVE), UiTreeFilter.parse("interactive"))
        assertEquals(UiTreeFilter.Parsed.Ok(UiTreeFilter.Mode.INTERACTIVE), UiTreeFilter.parse(" Interactive "))
    }

    // ─── isInteractive ────────────────────────────────────────

    @Test
    fun actionFlagsMakeANodeInteractive() {
        assertTrue(UiTreeFilter.isInteractive(node("Button", clickable = true)))
        assertTrue(UiTreeFilter.isInteractive(node("RecyclerView", scrollable = true)))
        assertTrue(UiTreeFilter.isInteractive(node("View", extra = mapOf("longClickable" to true))))
        assertTrue(UiTreeFilter.isInteractive(node("EditText", extra = mapOf("editable" to true))))
        assertTrue(UiTreeFilter.isInteractive(node("SeekBar", extra = mapOf("adjustable" to true))))
        assertTrue(UiTreeFilter.isInteractive(node("CheckBox", extra = mapOf("checked" to false))))
        assertFalse(UiTreeFilter.isInteractive(node("TextView", text = "HP 80/100")))
        assertFalse(UiTreeFilter.isInteractive(node("ProgressBar", desc = "Health")))
    }

    // ─── interactiveOnly ──────────────────────────────────────

    @Test
    fun displayOnlyNodesAreDroppedAndInteractiveOnesLiftedUp() {
        val tree = node("FrameLayout", children = listOf(
            node("LinearLayout", children = listOf(
                node("TextView", text = "Title"),
                node("ProgressBar", desc = "Health 80%"),
                node("Button", text = "Attack", viewId = "game:id/attack", clickable = true)
            ))
        ))
        val out = UiTreeFilter.interactiveOnly(tree)
        assertEquals("FrameLayout", out["className"])
        val k = kids(out)
        assertEquals(1, k.size)
        assertEquals("Attack", k[0]["text"])
        assertEquals("game:id/attack", k[0]["viewId"])
        assertEquals("0,0,10,10", k[0]["bounds"])
        assertNull(k[0]["label"])
    }

    @Test
    fun clickableRowWithoutOwnTextGetsLabelFromItsChildren() {
        val tree = node("FrameLayout", children = listOf(
            node("LinearLayout", clickable = true, children = listOf(
                node("TextView", text = "Wi-Fi"),
                node("TextView", text = "Connected to Home")
            ))
        ))
        val row = kids(UiTreeFilter.interactiveOnly(tree)).single()
        assertEquals("Wi-Fi Connected to Home", row["label"])
        assertNull(row["children"])
    }

    @Test
    fun labelStopsAtNestedInteractiveNodesWhichStayAsChildren() {
        val tree = node("FrameLayout", children = listOf(
            node("RecyclerView", scrollable = true, children = listOf(
                node("LinearLayout", clickable = true, children = listOf(
                    node("TextView", text = "Alice"),
                    node("ImageButton", desc = "Call", clickable = true)
                )),
                node("LinearLayout", clickable = true, children = listOf(node("TextView", text = "Bob")))
            ))
        ))
        val list = kids(UiTreeFilter.interactiveOnly(tree)).single()
        assertEquals("RecyclerView", list["className"])
        assertNull(list["label"]) // stops at the clickable rows
        val rows = kids(list)
        assertEquals(2, rows.size)
        assertEquals("Alice", rows[0]["label"])
        assertEquals("Call", kids(rows[0]).single()["contentDescription"])
        assertEquals("Bob", rows[1]["label"])
    }

    @Test
    fun nodeWithOwnTextOrDescriptionGetsNoLabel() {
        val tree = node("FrameLayout", children = listOf(
            node("Button", desc = "Menu", clickable = true, children = listOf(node("TextView", text = "x")))
        ))
        assertNull(kids(UiTreeFilter.interactiveOnly(tree)).single()["label"])
    }

    @Test
    fun labelIsCappedAt200Characters() {
        val long = "a".repeat(150)
        val tree = node("FrameLayout", children = listOf(
            node("View", clickable = true, children = listOf(node("TextView", text = long), node("TextView", text = long)))
        ))
        assertEquals(200, (kids(UiTreeFilter.interactiveOnly(tree)).single()["label"] as String).length)
    }

    @Test
    fun extraKeysOnNodesArePassedThrough() {
        val tree = node("FrameLayout", children = listOf(
            node("EditText", extra = mapOf("editable" to true, "nodeId" to "n12", "selected" to true))
        ))
        val field = kids(UiTreeFilter.interactiveOnly(tree)).single()
        assertEquals("n12", field["nodeId"])
        assertEquals(true, field["editable"])
        assertEquals(true, field["selected"])
    }

    @Test
    fun screenWithNothingInteractiveKeepsOnlyTheRoot() {
        val tree = node("FrameLayout", children = listOf(node("TextView", text = "Loading")))
        val out = UiTreeFilter.interactiveOnly(tree)
        assertEquals("FrameLayout", out["className"])
        assertNull(out["children"])
    }

    @Test
    fun inputTreeIsNotModified() {
        val tree = node("FrameLayout", children = listOf(
            node("View", clickable = true, children = listOf(node("TextView", text = "Hi")))
        ))
        val before = tree.toString()
        UiTreeFilter.interactiveOnly(tree)
        assertEquals(before, tree.toString())
    }
}
