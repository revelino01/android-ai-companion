package ai.openclaw.companion.server

/**
 * The ui_click step of POST /batch by text or viewId: which of the matching nodes to click, and how.
 * Pure Kotlin so it can be tested off the phone.
 *
 * A match is often a label inside a clickable row, so the click goes to the nearest
 * clickable ancestor. Matches the user can see beat hidden ones, an exact text match beats
 * a partial one, and a match with something clickable beats one without. A visible match
 * with nothing clickable above it is tapped at its center.
 */
object ClickTarget {

    data class Candidate(
        /** Position in the match list (tree order). */
        val index: Int,
        /** On screen and not hidden; see UiVisibility. */
        val visible: Boolean,
        /** Text or description equals the query (ignoring case), not only contains it. */
        val exact: Boolean,
        /** Steps up to the nearest enabled clickable node, 0 = the match itself; null = none. */
        val clickableDepth: Int?,
        /** Clipped on-screen bounds of the match, for a tap when nothing is clickable. */
        val box: UiVisibility.Box?
    )

    sealed class Choice {
        /** Click the ancestor [depth] steps above match [index] (0 = the match). */
        data class Node(val index: Int, val depth: Int) : Choice()
        /** Tap the center of match [index]. */
        data class Tap(val index: Int, val x: Int, val y: Int) : Choice()
        data class None(val reason: String) : Choice()
    }

    /** [query] is shown as is in reasons, e.g. "\"Send\"" or "viewId \"send_btn\"". */
    fun pick(query: String, candidates: List<Candidate>): Choice {
        if (candidates.isEmpty()) return Choice.None("Nothing on screen matches $query.")
        val visible = candidates.filter { it.visible }
        if (visible.isEmpty()) {
            return Choice.None(
                "${count(candidates.size)} $query, but none is on screen. Scroll to it first."
            )
        }
        val best = visible.sortedWith(
            compareByDescending<Candidate> { it.exact }
                .thenBy { if (it.clickableDepth == null) 1 else 0 }
                .thenBy { it.clickableDepth ?: Int.MAX_VALUE }
                .thenBy { it.index }
        ).first()
        best.clickableDepth?.let { return Choice.Node(best.index, it) }
        val box = best.box
            ?: return Choice.None("$query has nothing clickable above it and no bounds to tap.")
        return Choice.Tap(best.index, (box.left + box.right) / 2, (box.top + box.bottom) / 2)
    }

    private fun count(n: Int) = if (n == 1) "1 node matches" else "$n nodes match"
}
