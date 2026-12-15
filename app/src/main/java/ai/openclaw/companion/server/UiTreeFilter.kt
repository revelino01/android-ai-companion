package ai.openclaw.companion.server

/**
 * The required `filter` choice for UI tree reads (`GET /ui`).
 *
 * There is deliberately no default: a caller has to say `all` or `interactive`
 * every time, so even a weak model makes the choice on purpose instead of
 * silently getting one view of the screen.
 *
 * Pure Kotlin (no Android types) so it can be unit tested on the JVM.
 */
object UiTreeFilter {

    enum class Mode(val wire: String) { ALL("all"), INTERACTIVE("interactive") }

    sealed class Parsed {
        data class Ok(val mode: Mode) : Parsed()
        data class Error(val message: String) : Parsed()
    }

    const val PARAM = "filter"

    const val ERROR_MESSAGE =
        "Missing or invalid \"filter\". Choose one: " +
            "filter=all (the full tree, including display-only nodes such as text, images, health bars and progress bars) " +
            "or filter=interactive (only nodes you can tap, long press, type into, scroll, check or adjust)."

    /** Parses the raw query value. Case and surrounding spaces are ignored; anything else is an error. */
    fun parse(raw: String?): Parsed {
        val value = raw?.trim()?.lowercase() ?: return Parsed.Error(ERROR_MESSAGE)
        return Mode.values().firstOrNull { it.wire == value }?.let { Parsed.Ok(it) }
            ?: Parsed.Error(ERROR_MESSAGE)
    }

    /** Node map keys that mark a node as something you can act on. */
    private val ACTION_KEYS = listOf("clickable", "longClickable", "editable", "scrollable", "adjustable")

    fun isInteractive(node: Map<String, Any?>): Boolean =
        ACTION_KEYS.any { node[it] == true } || node.containsKey("checked")

    private const val MAX_LABEL = 200

    /**
     * Reduces a full node map (the `filter=all` shape) to its interactive nodes.
     *
     * - The root (the window) is always kept, so the result has the same shape as `filter=all`.
     * - Every other node is kept only if it is interactive. Its `children` become the nearest
     *   interactive nodes below it, so a scrollable list still holds its tappable rows.
     * - An interactive node with no `text` and no `contentDescription` of its own gets a `label`
     *   built from the text of the display-only nodes inside it (stopping at nested interactive
     *   nodes). This is how a clickable row whose title sits in a child TextView stays readable.
     * - Every key the full tree has on a node (bounds, viewId, and anything added later) is kept.
     * - Nodes with `"visibleToUser": false` are left out with everything under them, and their
     *   text is not used for labels: the user can't see them, so they can't be acted on.
     */
    fun interactiveOnly(root: Map<String, Any?>): Map<String, Any?> {
        val result = LinkedHashMap(root)
        result.remove("children")
        val kept = collectInteractive(children(root))
        if (kept.isNotEmpty()) result["children"] = kept
        if (isInteractive(root)) addLabel(root, result)
        return result
    }

    private fun collectInteractive(nodes: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val out = mutableListOf<Map<String, Any?>>()
        for (node in nodes) {
            if (!UiVisibility.isVisible(node)) continue
            if (isInteractive(node)) {
                val copy = LinkedHashMap(node)
                copy.remove("children")
                val kept = collectInteractive(children(node))
                if (kept.isNotEmpty()) copy["children"] = kept
                addLabel(node, copy)
                out.add(copy)
            } else {
                out.addAll(collectInteractive(children(node)))
            }
        }
        return out
    }

    private fun addLabel(original: Map<String, Any?>, target: MutableMap<String, Any?>) {
        if (!text(original, "text").isNullOrEmpty() || !text(original, "contentDescription").isNullOrEmpty()) return
        val parts = mutableListOf<String>()
        gatherText(children(original), parts)
        if (parts.isEmpty()) return
        val label = parts.joinToString(" ")
        target["label"] = if (label.length > MAX_LABEL) label.take(MAX_LABEL) else label
    }

    private fun gatherText(nodes: List<Map<String, Any?>>, parts: MutableList<String>) {
        for (node in nodes) {
            if (isInteractive(node) || !UiVisibility.isVisible(node)) continue
            val t = text(node, "text")
            val d = text(node, "contentDescription")
            if (!t.isNullOrBlank()) parts.add(t.trim())
            if (!d.isNullOrBlank() && d.trim() != t?.trim()) parts.add(d.trim())
            gatherText(children(node), parts)
        }
    }

    private fun text(node: Map<String, Any?>, key: String): String? = node[key] as? String

    @Suppress("UNCHECKED_CAST")
    private fun children(node: Map<String, Any?>): List<Map<String, Any?>> =
        (node["children"] as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
}
