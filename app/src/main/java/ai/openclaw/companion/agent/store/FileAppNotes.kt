package ai.openclaw.companion.agent.store

import java.io.File
import java.time.Clock
import java.time.LocalDate

/**
 * Notes as markdown files in [dir]: _system.md and <package>.md. Files are read fresh on every
 * call, so your edits show up on the next run without restarting anything.
 */
class FileAppNotes(
    private val dir: File,
    private val clock: Clock = Clock.systemDefaultZone()
) : AppNotes {

    private val lock = Any()

    override fun system(): AppNote? = read(AppNotes.SYSTEM)

    override fun forPackage(packageName: String): AppNote? {
        if (packageName == AppNotes.SYSTEM) return system()
        return read(checkPackage(packageName))
    }

    override fun appendLearned(packageName: String, text: String): AppNote {
        val pkg = if (packageName == AppNotes.SYSTEM) packageName else checkPackage(packageName)
        val clean = oneLine(text.trim().removePrefix("- ").trim(), MAX_LEARNED)
        require(clean.isNotEmpty()) { "Nothing to add" }
        synchronized(lock) {
            val file = fileFor(pkg)
            val today = LocalDate.now(clock)
            val current = if (file.isFile) file.readText() else AppNote.stub(pkg, today)
            val note = AppNote.parse(current, pkg)
            if (note.learned.any { it.text.equals(clean, ignoreCase = true) }) {
                if (!file.isFile) writeAtomically(file, current.toByteArray(Charsets.UTF_8))
                return note
            }
            val updated = AppNote.withLearnedLine(current, "$today: $clean")
            writeAtomically(file, updated.toByteArray(Charsets.UTF_8))
            return AppNote.parse(updated, pkg)
        }
    }

    override fun packages(): List<String> =
        (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".md") }
            .map { it.name.removeSuffix(".md") }
            .filter { it != AppNotes.SYSTEM && PACKAGE.matches(it) }
            .sorted()

    private fun read(pkg: String): AppNote? {
        val file = fileFor(pkg)
        if (!file.isFile) return null
        return AppNote.parse(file.readText(), pkg)
    }

    private fun fileFor(pkg: String) = File(dir, "$pkg.md")

    companion object {
        const val MAX_LEARNED = 300

        /** Java package names: segments of letters, digits and _, separated by dots. Blocks paths. */
        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

        fun checkPackage(name: String): String {
            require(PACKAGE.matches(name)) { "Not a package name: '$name'" }
            return name
        }
    }
}
