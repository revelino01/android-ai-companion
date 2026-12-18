package ai.openclaw.companion.agent.store

import java.time.LocalDate

/** Starting text for a new note, so nobody has to remember the format. */
object NoteTemplates {

    fun app(packageName: String, label: String?, today: LocalDate): String = buildString {
        append("---\n")
        append("package: ").append(NoteNames.PACKAGE.matchEntire(packageName)?.value ?: error("Not a package name: $packageName")).append('\n')
        append("app_version:\n")
        append("updated: ").append(today).append('\n')
        append("---\n")
        append("# ").append(label?.takeIf { it.isNotBlank() } ?: packageName).append("\n\n")
        append("## Screen: Main\n")
        append("What is on this screen and how to get around it. Describe what to look for, not exact ids.\n\n")
        append("## How to\n")
        append("- Do something: open this, tap that.\n\n")
        append("## Rules\n")
        append("- Ask before sending, paying or deleting anything.\n\n")
        append("## Learned\n")
    }

    fun skill(name: String, today: LocalDate): String = buildString {
        val clean = oneLine(name, 80).ifEmpty { "New skill" }
        append("---\n")
        append("skill: ").append(clean).append('\n')
        append("use_when: ").append(clean.lowercase()).append('\n')
        append("updated: ").append(today).append('\n')
        append("---\n")
        append("# ").append(clean).append("\n\n")
        append("Used in any app when the task mentions a word or phrase from use_when (comma separated).\n\n")
        append("## How to\n")
        append("- Step one.\n")
        append("- Step two.\n\n")
        append("## Rules\n")
        append("- When to stop and ask.\n")
    }

    /** Sets the header's `updated:` line to [today], if the note has one. */
    fun touchUpdated(text: String, today: LocalDate): String {
        val lines = text.replace("\r\n", "\n").split('\n').toMutableList()
        if (lines.firstOrNull()?.trim() != "---") return text
        val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" } ?: return text
        val i = (1 until end).firstOrNull { lines[it].trimStart().lowercase().startsWith("updated:") } ?: return text
        lines[i] = "updated: $today"
        return lines.joinToString("\n")
    }
}

/** Picks the skills a task needs by their use_when words. No embeddings: plain word matching. */
object SkillMatch {

    /** Up to [max] skills whose use_when words appear in [task], most matches first. */
    fun pick(task: String, skills: List<AppNote>, max: Int = 2): List<AppNote> =
        skills.map { it to hits(task, it.useWhen) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<AppNote, Int>> { it.second }.thenBy { it.first.packageName })
            .take(max)
            .map { it.first }

    /** How many of [words] appear in [task] as whole words (a plural s or es still counts). */
    fun hits(task: String, words: List<String>): Int = words.count { w ->
        val phrase = w.trim()
        phrase.isNotEmpty() &&
            Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(phrase) + "(?:s|es)?(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
                .containsMatchIn(task)
    }
}
