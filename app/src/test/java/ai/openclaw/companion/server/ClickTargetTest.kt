package ai.openclaw.companion.server

import ai.openclaw.companion.server.ClickTarget.Candidate
import ai.openclaw.companion.server.ClickTarget.Choice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickTargetTest {

    private val box = UiVisibility.Box(100, 200, 300, 260)

    private fun c(i: Int, visible: Boolean = true, exact: Boolean = true, depth: Int? = 0) =
        Candidate(i, visible, exact, depth, if (visible) box else null)

    @Test
    fun noMatchSaysSo() {
        val none = ClickTarget.pick("\"Send\"", emptyList()) as Choice.None
        assertEquals("Nothing on screen matches \"Send\".", none.reason)
    }

    @Test
    fun hiddenMatchesAskForAScroll() {
        val none = ClickTarget.pick("\"Send\"", listOf(c(0, visible = false), c(1, visible = false))) as Choice.None
        assertTrue(none.reason.startsWith("2 nodes match \"Send\", but none is on screen"))
    }

    @Test
    fun labelInsideARowClicksTheRow() {
        assertEquals(Choice.Node(0, 2), ClickTarget.pick("x", listOf(c(0, depth = 2))))
    }

    @Test
    fun visibleBeatsHidden() {
        assertEquals(Choice.Node(1, 0), ClickTarget.pick("x", listOf(c(0, visible = false), c(1))))
    }

    @Test
    fun exactBeatsPartial() {
        assertEquals(Choice.Node(1, 3), ClickTarget.pick("x", listOf(c(0, exact = false, depth = 0), c(1, depth = 3))))
    }

    @Test
    fun clickableBeatsNothingClickable() {
        assertEquals(Choice.Node(1, 4), ClickTarget.pick("x", listOf(c(0, depth = null), c(1, depth = 4))))
    }

    @Test
    fun nothingClickableTapsTheCenter() {
        assertEquals(Choice.Tap(0, 200, 230), ClickTarget.pick("x", listOf(c(0, depth = null))))
    }

    @Test
    fun tieGoesToTreeOrder() {
        assertEquals(Choice.Node(0, 1), ClickTarget.pick("x", listOf(c(0, depth = 1), c(1, depth = 1))))
    }
}
