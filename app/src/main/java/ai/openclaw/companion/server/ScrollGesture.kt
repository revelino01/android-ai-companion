package ai.openclaw.companion.server

/**
 * The swipe the scroll step of POST /batch uses when no viewId is given.
 *
 * The direction names where the content you want to see lies, the same meaning as
 * a scroll step with a viewId (ACTION_SCROLL_FORWARD for down/right): "down" brings what is
 * below into view, so the finger moves up the screen. Pure Kotlin, JVM testable.
 */
object ScrollGesture {

    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int)

    val DIRECTIONS = listOf("up", "down", "left", "right")

    /** Returns null for an unknown direction. Swipes over the middle third of the screen. */
    fun forDirection(direction: String, width: Int, height: Int): Swipe? {
        val cx = width / 2
        val cy = height / 2
        val top = height / 3
        val bottom = height * 2 / 3
        val left = width / 3
        val right = width * 2 / 3
        return when (direction.trim().lowercase()) {
            "down" -> Swipe(cx, bottom, cx, top)     // finger up: content below comes into view
            "up" -> Swipe(cx, top, cx, bottom)       // finger down: content above comes into view
            "right" -> Swipe(right, cy, left, cy)    // finger left: content to the right comes into view
            "left" -> Swipe(left, cy, right, cy)     // finger right: content to the left comes into view
            else -> null
        }
    }
}
