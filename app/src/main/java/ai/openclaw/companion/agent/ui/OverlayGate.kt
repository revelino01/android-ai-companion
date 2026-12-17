package ai.openclaw.companion.agent.ui

import ai.openclaw.companion.service.ScreenCaptureManager
import android.graphics.Rect

/**
 * Keeps the agent's floating panel out of what Claw reports about the screen.
 *
 * - Screenshots and parses: [withoutOverlay] hides the panel, waits for a frame without it,
 *   runs the capture, and shows the panel again.
 * - Gestures at coordinates: [passThrough] lets touches go through the panel when a point
 *   falls on it, so a tap meant for the app never lands on the bubble.
 * - The UI tree never includes it: Claw reads the app's window, not the overlay's (see
 *   ClawAccessibilityService.appRoot).
 *
 * When no panel is showing, both are plain pass-throughs.
 */
object OverlayGate {

    /** Implemented by the panel. All calls come from worker threads; the panel switches to the main thread. */
    interface Panel {
        /** Screen bounds of the panel, or null when it isn't on screen. */
        fun bounds(): Rect?
        /** Hides (false) or shows (true) the panel; returns once the change is laid out. */
        fun setShown(shown: Boolean)
        /** Makes the panel ignore touches (true) or take them again (false). */
        fun setTouchThrough(through: Boolean)
    }

    @Volatile var panel: Panel? = null

    private val lock = Any()
    private var hidden = 0

    fun <T> withoutOverlay(block: () -> T): T {
        val p = panel
        if (p == null || p.bounds() == null) return block()
        synchronized(lock) {
            if (hidden++ == 0) {
                val seq = ScreenCaptureManager.latestSeq()
                p.setShown(false)
                waitForNewFrame(seq)
            }
        }
        try {
            return block()
        } finally {
            synchronized(lock) {
                if (--hidden == 0) p.setShown(true)
            }
        }
    }

    /** Runs [block] (a gesture) with touches passing through the panel if any point is on it. */
    fun <T> passThrough(points: List<Pair<Int, Int>>, block: () -> T): T {
        val p = panel ?: return block()
        val r = p.bounds() ?: return block()
        if (points.none { (x, y) -> r.contains(x, y) }) return block()
        p.setTouchThrough(true)
        try {
            return block()
        } finally {
            p.setTouchThrough(false)
        }
    }

    /** With screen capture running, wait until a frame drawn after the panel was hidden arrives. */
    private fun waitForNewFrame(seqBefore: Long) {
        if (!ScreenCaptureManager.isGranted || !ScreenCaptureManager.isWarm()) {
            Thread.sleep(80)
            return
        }
        val deadline = System.currentTimeMillis() + 300
        // The first new frame may still show the panel; two newer frames make sure it doesn't.
        while (System.currentTimeMillis() < deadline && ScreenCaptureManager.latestSeq() < seqBefore + 2) {
            Thread.sleep(16)
        }
    }
}
