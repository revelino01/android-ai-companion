package ai.openclaw.companion.agent.store

import java.io.File
import java.time.Clock
import java.time.LocalDate

/**
 * Notes as markdown files in a [NoteDir]: _system.md, <package>.md and skill-<name>.md.
 * [dir] is asked for the folder on every call and files are read fresh, so edits (in the app,
 * a text editor or a synced folder) and a move to another folder apply on the next step.
 */
class FileAppNotes(
    private val dir: () -> NoteDir,
    private val clock: Clock = Clock.systemDefaultZone()
) : AppNotes {

    constructor(dir: File, clock: Clock = Clock.systemDefaultZone()) : this(fixed(FileNoteDir(dir)), clock)

    private val lock = Any()

    override fun system(): AppNote? = read(dir(), AppNotes.SYSTEM)

    override fun forPackage(packageName: String): AppNote? {
        if (packageName == AppNotes.SYSTEM) return system()
        return read(dir(), checkPackage(packageName))
    }

    override fun appendLearned(packageName: String, text: String): AppNote {
        val pkg = if (packageName == AppNotes.SYSTEM) packageName else checkPackage(packageName)
        val clean = oneLine(text.trim().removePrefix("- ").trim(), MAX_LEARNED)
        require(clean.isNotEmpty()) { "Nothing to add" }
        synchronized(lock) {
            val d = dir()
            val name = "$pkg.md"
            val existing = d.read(name)
            val today = LocalDate.now(clock)
            val current = existing ?: AppNote.stub(pkg, today)
            val note = AppNote.parse(current, pkg)
            if (note.learned.any { it.text.equals(clean, ignoreCase = true) }) {
                if (existing == null) d.write(name, current)
                return note
            }
            val updated = AppNote.withLearnedLine(current, "$today: $clean")
            d.write(name, updated)
            return AppNote.parse(updated, pkg)
        }
    }

    override fun packages(): List<String> =
        stems(dir()).filter { NoteNames.isPackage(it) }

    override fun skills(): List<AppNote> {
        val d = dir()
        return stems(d).filter { NoteNames.isSkill(it) }.mapNotNull { read(d, it) }
    }

    private fun stems(d: NoteDir) =
        d.names().filter { NoteNames.isNote(it) }.map { it.removeSuffix(".md") }.sorted()

    private fun read(d: NoteDir, stem: String): AppNote? =
        d.read("$stem.md")?.let { AppNote.parse(it, stem) }

    companion object {
        const val MAX_LEARNED = 300

        private fun fixed(d: NoteDir): () -> NoteDir = { d }

        fun checkPackage(name: String): String {
            require(NoteNames.isPackage(name)) { "Not a package name: '$name'" }
            return name
        }
    }
}
