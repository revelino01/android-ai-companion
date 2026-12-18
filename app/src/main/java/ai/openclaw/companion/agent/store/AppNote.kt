package ai.openclaw.companion.agent.store

import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * A parsed note. The format (docs/agent-storage.md):
 *
 *     ---
 *     package: com.android.settings
 *     app_version: 15.0
 *     updated: 2026-12-17
 *     ---
 *     # Settings
 *
 *     ## Screen: Main list
 *     what is on it, how to get around
 *
 *     ## How to
 *     - Turn Wi-Fi on or off: ...
 *
 *     ## Learned
 *     - 2026-12-17: something the agent found out, for you to review
 *
 * Every part is optional and unknown sections are kept, so a hand-written note never fails to load.
 * [text] is the file as it is on disk.
 */
data class AppNote(
    val packageName: String,
    val appVersion: String?,
    val updated: LocalDate?,
    val title: String?,
    val screens: List<NoteSection>,
    val howTo: List<String>,
    val learned: List<LearnedLine>,
    val otherSections: List<NoteSection>,
    val text: String,
    /** A skill's name (`skill:` line), for notes that aren't about one app. */
    val skill: String? = null,
    /** A skill's trigger words (`use_when:` line, comma separated). */
    val useWhen: List<String> = emptyList()
) {
    /** A skill note (skill-<name>.md) rather than an app note. */
    val isSkill: Boolean get() = skill != null || NoteNames.isSkill(packageName)

    val sha256: String by lazy { sha256Hex(text) }

    /** "package@first 12 hex of sha256", for the run log's notes list. */
    val ref: String get() = "$packageName@${sha256.take(12)}"

    /**
     * The note cut to fit a small model's prompt. Order: the section for [screen] if it matches
     * a screen heading, then How to, your other sections (Stops, Tips...), the other screens,
     * and Learned (newest first).
     * Whole blocks are kept while they fit; the first one that doesn't is cut, and the rest dropped.
     */
    fun promptText(maxChars: Int, screen: String? = null): String {
        require(maxChars > 0) { "maxChars must be positive" }
        val head = if (isSkill) "[Skill: ${skill ?: title ?: packageName}]" else buildString {
            append("[Notes: ")
            append(title ?: packageName)
            if (title != null && packageName != AppNotes.SYSTEM) append(" (").append(packageName).append(')')
            if (appVersion != null) append(", checked on version ").append(appVersion)
            append(']')
        }
        val blocks = mutableListOf<String>()
        val current = screen?.let { s -> screens.firstOrNull { it.title.equals(s, true) } }
            ?: screen?.let { s -> screens.firstOrNull { it.title.contains(s, true) || s.contains(it.title, true) } }
        if (current != null) blocks += "Screen: ${current.title}\n${current.body}".trimEnd()
        if (howTo.isNotEmpty()) blocks += "How to:\n" + howTo.joinToString("\n") { "- $it" }
        // Your own sections (rules, stops, tips) before the other screens: they apply on every screen.
        for (s in otherSections) blocks += "${s.title}:\n${s.body}".trimEnd()
        for (s in screens) if (s !== current) blocks += "Screen: ${s.title}\n${s.body}".trimEnd()
        if (learned.isNotEmpty()) {
            blocks += "Learned (unreviewed):\n" + learned.asReversed().joinToString("\n") { l ->
                "- " + (l.date?.let { "$it: " } ?: "") + l.text
            }
        }

        val out = StringBuilder()
        fun room() = maxChars - out.length
        if (head.length > maxChars) return head.take(maxChars)
        out.append(head)
        for (b in blocks) {
            val sep = "\n\n"
            if (sep.length + b.length <= room()) {
                out.append(sep).append(b)
            } else {
                val left = room() - sep.length - 1
                if (left >= 40) out.append(sep).append(b.take(left).trimEnd()).append('…')
                break
            }
        }
        return out.toString()
    }

    companion object {
        private val DATED = Regex("^(\\d{4}-\\d{2}-\\d{2}):\\s*(.*)$")

        /** Parses [text]. [fallbackPackage] is used when the header has no package line. */
        fun parse(text: String, fallbackPackage: String): AppNote {
            val lines = text.replace("\r\n", "\n").split('\n')
            var i = 0
            val header = mutableMapOf<String, String>()
            if (lines.isNotEmpty() && lines[0].trim() == "---") {
                val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" }
                if (end != null) {
                    for (k in 1 until end) {
                        val line = lines[k]
                        val colon = line.indexOf(':')
                        if (colon > 0) header[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                    }
                    i = end + 1
                }
            }

            var title: String? = null
            val sections = mutableListOf<Pair<String, MutableList<String>>>()
            while (i < lines.size) {
                val line = lines[i]
                when {
                    line.startsWith("## ") -> sections += line.removePrefix("## ").trim() to mutableListOf()
                    line.startsWith("# ") && title == null && sections.isEmpty() -> title = line.removePrefix("# ").trim()
                    sections.isNotEmpty() -> sections.last().second += line
                }
                i++
            }

            val screens = mutableListOf<NoteSection>()
            val howTo = mutableListOf<String>()
            val learned = mutableListOf<LearnedLine>()
            val other = mutableListOf<NoteSection>()
            for ((name, body) in sections) {
                val lower = name.lowercase()
                when {
                    lower.startsWith("screen:") ->
                        screens += NoteSection(name.substringAfter(':').trim(), body.joinToString("\n").trim())
                    lower == "how to" -> howTo += bullets(body)
                    lower == "learned" -> learned += bullets(body).map { b ->
                        val m = DATED.find(b)
                        if (m != null) LearnedLine(parseDate(m.groupValues[1]), m.groupValues[2]) else LearnedLine(null, b)
                    }
                    else -> other += NoteSection(name, body.joinToString("\n").trim())
                }
            }

            return AppNote(
                packageName = header["package"]?.takeIf { it.isNotEmpty() } ?: fallbackPackage,
                appVersion = header["app_version"]?.takeIf { it.isNotEmpty() },
                updated = header["updated"]?.let { parseDate(it) },
                title = title,
                screens = screens,
                howTo = howTo,
                learned = learned,
                otherSections = other,
                text = text,
                skill = header["skill"]?.takeIf { it.isNotEmpty() },
                useWhen = header["use_when"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            )
        }

        /** "- item" lines; an indented or plain line continues the item above it. */
        private fun bullets(body: List<String>): List<String> {
            val out = mutableListOf<String>()
            for (raw in body) {
                val line = raw.trimEnd()
                val t = line.trimStart()
                when {
                    t.isEmpty() -> Unit
                    (t.startsWith("- ") || t.startsWith("* ")) && line.length - t.length < 2 -> out += t.substring(2).trim()
                    out.isNotEmpty() -> out[out.size - 1] = out.last() + " " + t
                    else -> out += t
                }
            }
            return out
        }

        private fun parseDate(s: String): LocalDate? =
            try { LocalDate.parse(s.trim()) } catch (e: DateTimeParseException) { null }

        /** The note created when the agent learns something about an app that has no note yet. */
        fun stub(packageName: String, today: LocalDate): String = buildString {
            append("---\n")
            append("package: ").append(packageName).append('\n')
            append("app_version:\n")
            append("updated: ").append(today).append('\n')
            append("---\n")
            append("# ").append(packageName).append("\n\n")
            append("Started by the agent. Add screens and how-to steps when you review it.\n\n")
            append("## Learned\n")
        }

        /** [text] with [line] added as the last bullet of its Learned section (made if missing). */
        fun withLearnedLine(text: String, line: String): String {
            val nl = text.replace("\r\n", "\n")
            val lines = nl.split('\n').toMutableList()
            val start = lines.indexOfFirst { it.trim().equals("## Learned", ignoreCase = true) }
            if (start < 0) {
                val base = nl.trimEnd('\n')
                return (if (base.isEmpty()) "" else "$base\n\n") + "## Learned\n- $line\n"
            }
            val end = (start + 1 until lines.size).firstOrNull { lines[it].startsWith("# ") || lines[it].startsWith("## ") } ?: lines.size
            // Skip blank lines at the end of the section so the bullet follows the last one.
            var insertAt = end
            while (insertAt > start + 1 && lines[insertAt - 1].isBlank()) insertAt--
            lines.add(insertAt, "- $line")
            var result = lines.joinToString("\n")
            if (!result.endsWith("\n")) result += "\n"
            return result
        }
    }
}
