package ai.openclaw.companion.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollGestureTest {

    @Test
    fun downMovesTheFingerUpSoContentBelowShows() {
        val s = ScrollGesture.forDirection("down", 1440, 3168)!!
        assertEquals(720, s.x1)
        assertEquals(720, s.x2)
        assertTrue("finger must move up", s.y2 < s.y1)
    }

    @Test
    fun upMovesTheFingerDown() {
        val s = ScrollGesture.forDirection("up", 1440, 3168)!!
        assertTrue(s.y2 > s.y1)
    }

    @Test
    fun rightMovesTheFingerLeft() {
        val s = ScrollGesture.forDirection("right", 1080, 2400)!!
        assertTrue(s.x2 < s.x1)
        assertEquals(s.y1, s.y2)
    }

    @Test
    fun leftMovesTheFingerRight() {
        val s = ScrollGesture.forDirection("left", 1080, 2400)!!
        assertTrue(s.x2 > s.x1)
    }

    @Test
    fun caseAndSpacesAreIgnored() {
        assertEquals(ScrollGesture.forDirection("down", 100, 300), ScrollGesture.forDirection(" DOWN ", 100, 300))
    }

    @Test
    fun unknownDirectionIsNull() {
        assertNull(ScrollGesture.forDirection("sideways", 100, 300))
    }

    @Test
    fun swipeStaysInsideTheScreen() {
        for (d in ScrollGesture.DIRECTIONS) {
            val s = ScrollGesture.forDirection(d, 1440, 3168)!!
            for (v in listOf(s.x1, s.x2)) assertTrue(v in 0..1440)
            for (v in listOf(s.y1, s.y2)) assertTrue(v in 0..3168)
        }
    }
}
