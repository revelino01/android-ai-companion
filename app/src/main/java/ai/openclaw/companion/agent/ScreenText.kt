package ai.openclaw.companion.agent

import ai.openclaw.companion.server.UiTreeFilter
import ai.openclaw.companion.server.UiVisibility

/**
 * Turns the UI tree maps (the GET /ui shapes) into the few short lines a small model reads:
 *
 *     [12] button "Display"
 *     [15] field "Search settings"
 *     [22] switch "Wi-Fi" on
 *     [30] list (scrollable)
 *
 * Ids are the node ids of the full read, so an action names a node directly.
 * Pure Kotlin, JVM tested.
 */
object ScreenText {

    const val MAX_LINES = 60
    const val MAX_LABEL = 60

    /** An element the model can act on. [label] is what the user would call it. */
    data class Element(val id: Int, val kind: String, val label: String, val line: String)

    /**
     * The interactive elements of [interactive] (the `filter=interactive` map), in screen order.
     * The window root is skipped. Elements without an id are skipped (they can't be acted on).
     */
    fun elements(interactive: Map<String, Any?>, maxLines: Int = MAX_LINES): List<Element> {
        val out = mutableListOf<Element>()
        for (child in children(interactive)) collect(child, out, maxLines)
        return out.mapIndexed { i, e -> borrowLabel(e, out.getOrNull(i - 1)) }
    }

    /**
     * A switch or checkbox with no label of its own (only a view id like "#switch_widget")
     * usually sits at the end of a row whose title is the element just before it.
     */
    private fun borrowLabel(e: Element, before: Element?): Element {
        if (e.kind != "switch" && e.kind != "checkbox") return e
        if (e.label.isNotEmpty() && !e.label.startsWith("#")) return e
        val label = before?.label?.takeIf { before.kind == "item" && it.isNotEmpty() && !it.startsWith("#") } ?: return e
        val old = if (e.label.isEmpty()) "] ${e.kind}" else "] ${e.kind} \"${e.label}\""
        val line = e.line.replaceFirst(old, "] ${e.kind} \"$label\"")
        return e.copy(label = label, line = line)
    }

    private fun collect(node: Map<String, Any?>, out: MutableList<Element>, maxLines: Int) {
        if (out.size >= maxLines) return
        val id = (node["id"] as? Number)?.toInt()
        if (id != null && UiTreeFilter.isInteractive(node)) {
            val kind = kindOf(node)
            val label = labelOf(node)
            out.add(Element(id, kind, label, render(id, kind, label, node)))
        }
        for (child in children(node)) collect(child, out, maxLines)
    }

    private fun render(id: Int, kind: String, label: String, node: Map<String, Any?>): String {
        val sb = StringBuilder("[").append(id).append("] ").append(kind)
        if (label.isNotEmpty()) sb.append(" \"").append(label).append('"')
        when (node["checked"]) {
            true -> sb.append(" on")
            false -> sb.append(" off")
        }
        if (node["selected"] == true) sb.append(" selected")
        if (node["scrollable"] == true) sb.append(" (scrollable)")
        if (node["enabled"] == false) sb.append(" (disabled)")
        return sb.toString()
    }

    /** What the model calls the element: button, field, switch, checkbox, list, item... */
    fun kindOf(node: Map<String, Any?>): String {
        val cls = (node["className"] as? String ?: "").lowercase()
        return when {
            node["editable"] == true || cls.contains("edittext") -> "field"
            cls.contains("switch") || cls.contains("toggle") -> "switch"
            cls.contains("checkbox") -> "checkbox"
            cls.contains("radio") -> "radio"
            cls.contains("seekbar") || node["adjustable"] == true -> "slider"
            cls.contains("recyclerview") || cls.contains("listview") || cls.contains("scrollview") ||
                cls.contains("viewpager") || cls.contains("gridview") -> "list"
            cls.contains("button") -> "button"
            cls.contains("image") -> "icon"
            cls.contains("tab") -> "tab"
            node["checked"] != null -> "checkbox"
            else -> "item"
        }
    }

    /** text, else contentDescription, else the label gathered from children, else the viewId's name. */
    fun labelOf(node: Map<String, Any?>): String {
        val raw = listOf("text", "contentDescription", "label")
            .firstNotNullOfOrNull { (node[it] as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?: (node["viewId"] as? String)?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { "#$it" }
            ?: ""
        val oneLine = raw.replace(Regex("\\s+"), " ").replace("\"", "'")
        return if (oneLine.length > MAX_LABEL) oneLine.take(MAX_LABEL - 1) + "…" else oneLine
    }

    /**
     * Every text the user can see on the screen, from the full tree (`filter=all`), in order,
     * without repeats. Used to check "done" and for the labels in the last-state file.
     */
    fun visibleTexts(full: Map<String, Any?>, max: Int = 200): List<String> {
        val out = LinkedHashSet<String>()
        fun walk(node: Map<String, Any?>) {
            if (out.size >= max || !UiVisibility.isVisible(node)) return
            for (key in listOf("text", "contentDescription")) {
                val s = (node[key] as? String)?.trim()?.replace(Regex("\\s+"), " ")
                if (!s.isNullOrEmpty() && s.length <= 200) out.add(s)
            }
            for (c in children(node)) walk(c)
        }
        walk(full)
        return out.toList()
    }

    /**
     * A name for the screen: the window title when Android gives one, else the first visible
     * display-only text in the top quarter of the screen (usually the toolbar title).
     */
    fun screenName(full: Map<String, Any?>, windowTitle: String?, screenHeight: Int): String? {
        windowTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val limit = if (screenHeight > 0) screenHeight / 4 else Int.MAX_VALUE
        var found: String? = null
        fun walk(node: Map<String, Any?>) {
            if (found != null || !UiVisibility.isVisible(node)) return
            val text = (node["text"] as? String)?.trim()
            if (!text.isNullOrEmpty() && !UiTreeFilter.isInteractive(node) && top(node) in 0..limit && text.length <= 60) {
                found = text
                return
            }
            for (c in children(node)) walk(c)
        }
        walk(full)
        return found
    }

    private fun top(node: Map<String, Any?>): Int {
        val b = node["bounds"] as? String ?: return -1
        return b.split(',').getOrNull(1)?.trim()?.toIntOrNull() ?: -1
    }

    @Suppress("UNCHECKED_CAST")
    private fun children(node: Map<String, Any?>): List<Map<String, Any?>> =
        (node["children"] as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
}
