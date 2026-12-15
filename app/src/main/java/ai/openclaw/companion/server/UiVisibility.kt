package ai.openclaw.companion.server

/**
 * What a UI tree read (GET /ui) says about what the user can actually see.
 *
 * The accessibility tree lists nodes that are below the screen, hidden, or drawn under
 * another view. Taps on those land somewhere else. This adds three things to each node:
 * - `bounds` clipped to the screen, so off-screen parts and upside-down boxes are gone;
 * - `"visibleToUser": false` when Android says the node is hidden or nothing of it is on screen
 *   (written only when false, like the other flags);
 * - `"coveredBy": <id>` when the middle of an interactive node sits under a later-drawn
 *   clickable node outside its own branch, such as a floating search bar over a list row.
 *
 * Pure Kotlin, JVM testable. The covered check is a best guess from tree order: a node that
 * comes later in the tree and is not an ancestor or descendant is assumed to be drawn on top.
 */
object UiVisibility {

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val isEmpty: Boolean get() = right <= left || bottom <= top
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom
        fun wire(): String = "$left,$top,$right,$bottom"
    }

    /** Puts the corners in order, so 98,3453,394,3168 becomes 98,3168,394,3453. */
    fun normalize(left: Int, top: Int, right: Int, bottom: Int): Box =
        Box(minOf(left, right), minOf(top, bottom), maxOf(left, right), maxOf(top, bottom))

    /** The part of [box] on a screen of [width] x [height], or null when none of it is. */
    fun clip(box: Box, width: Int, height: Int): Box? {
        if (width <= 0 || height <= 0) return if (box.isEmpty) null else box
        val c = Box(
            box.left.coerceIn(0, width), box.top.coerceIn(0, height),
            box.right.coerceIn(0, width), box.bottom.coerceIn(0, height)
        )
        return if (c.isEmpty) null else c
    }

    /** Parses the "l,t,r,b" form used in node maps. */
    fun parseBounds(raw: Any?): Box? {
        val parts = (raw as? String)?.split(',')?.mapNotNull { it.trim().toIntOrNull() } ?: return null
        if (parts.size != 4) return null
        return Box(parts[0], parts[1], parts[2], parts[3])
    }

    fun isVisible(node: Map<String, Any?>): Boolean = node["visibleToUser"] != false

    private val COVER_KEYS = listOf("clickable", "longClickable", "editable")

    /**
     * Marks interactive nodes whose middle is under a later clickable node outside their
     * branch with "coveredBy" (that node's "id", or true when nodes have no ids).
     * Changes [root] in place; it must hold MutableMaps (as built by the accessibility service).
     */
    fun markCovered(root: Map<String, Any?>) {
        // Pre-order list with each node's subtree end, so "outside my branch" is an index check.
        val flat = mutableListOf<Map<String, Any?>>()
        val subtreeEnd = mutableListOf<Int>()
        fun walk(node: Map<String, Any?>) {
            val index = flat.size
            flat.add(node)
            subtreeEnd.add(index)
            for (child in children(node)) walk(child)
            subtreeEnd[index] = flat.size - 1
        }
        walk(root)

        val boxes = flat.map { if (isVisible(it)) parseBounds(it["bounds"]) else null }
        val covers = flat.indices.filter { i -> boxes[i] != null && COVER_KEYS.any { flat[i][it] == true } }

        for (i in flat.indices) {
            val node = flat[i]
            val box = boxes[i] ?: continue
            if (!UiTreeFilter.isInteractive(node)) continue
            // Later in the tree and not inside my own subtree; ancestors come earlier, so they are skipped too.
            val over = covers.firstOrNull { j ->
                j > subtreeEnd[i] && boxes[j]!!.contains(box.centerX, box.centerY)
            } ?: continue
            @Suppress("UNCHECKED_CAST")
            (node as? MutableMap<String, Any?>)?.put("coveredBy", flat[over]["id"] ?: true)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun children(node: Map<String, Any?>): List<Map<String, Any?>> =
        (node["children"] as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
}
