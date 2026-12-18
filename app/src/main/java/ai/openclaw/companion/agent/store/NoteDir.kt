package ai.openclaw.companion.agent.store

import java.io.File
import java.io.IOException

/**
 * A folder of note files. Two kinds: [FileNoteDir] (the app's own storage, and tests) and
 * SafNoteDir (a shared folder you picked, e.g. Documents/AI Companion/notes, that any text
 * editor or sync app can open). Only names that pass [NoteNames.isFile] can be read or written.
 */
interface NoteDir {
    /** Where the notes are, for people: "App storage" or "Documents/AI Companion/notes". */
    val label: String

    /** File names in the folder (notes, .seeded and anything else you put there), sorted. */
    fun names(): List<String>

    /** The file's text, or null if there is no such file. */
    fun read(name: String): String?

    /** Creates or replaces the file. */
    fun write(name: String, text: String)

    /** True if a file was deleted. */
    fun delete(name: String): Boolean
}

/** Notes as plain files in [dir]. Writes go through a temp file and a rename. */
class FileNoteDir(val dir: File, override val label: String = dir.path) : NoteDir {

    override fun names(): List<String> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile }.map { it.name }.sorted()

    override fun read(name: String): String? {
        val f = file(name)
        return if (f.isFile) f.readText() else null
    }

    override fun write(name: String, text: String) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Can't create ${dir.path}")
        writeAtomically(file(name), text.toByteArray(Charsets.UTF_8))
    }

    override fun delete(name: String): Boolean = file(name).let { it.isFile && it.delete() }

    private fun file(name: String) = File(dir, NoteNames.checkFile(name))
}

/**
 * What a note file may be called:
 *
 *     _system.md               the general note, used in every app
 *     com.whatsapp.md          one app, by exact package name
 *     skill-send-a-photo.md    a skill, used when the task mentions one of its use_when words
 *     .seeded                  which shipped notes were already copied in
 */
object NoteNames {
    const val SEEDED = ".seeded"
    const val SKILL_PREFIX = "skill-"

    /** Java package names: segments of letters, digits and _, separated by dots. Blocks paths. */
    val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    private val SKILL = Regex("^skill-[a-z0-9]+(-[a-z0-9]+)*$")

    fun isPackage(stem: String) = PACKAGE.matches(stem)
    fun isSkill(stem: String) = SKILL.matches(stem)

    /** A note file: _system.md, <package>.md or skill-<name>.md. */
    fun isNote(name: String): Boolean {
        if (!name.endsWith(".md")) return false
        val stem = name.removeSuffix(".md")
        return stem == AppNotes.SYSTEM || isPackage(stem) || isSkill(stem)
    }

    fun isFile(name: String) = name == SEEDED || isNote(name)

    fun checkFile(name: String): String {
        require(isFile(name)) { "Not a note file name: '$name'" }
        return name
    }

    /** "Send a photo!" -> "skill-send-a-photo". */
    fun skillStem(title: String): String {
        val slug = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trim('-')
        return SKILL_PREFIX + slug.ifEmpty { "note" }
    }

    /**
     * The file name for a note you import: from its `package:` or `skill:` line, else from the
     * file's own name when that is a note name. Null when it can't tell (then pick the app).
     */
    fun forImport(text: String, fileName: String?): String? {
        val note = AppNote.parse(text, "")
        if (isPackage(note.packageName)) return "${note.packageName}.md"
        note.skill?.let { return skillStem(it) + ".md" }
        if (note.packageName == AppNotes.SYSTEM) return "${AppNotes.SYSTEM}.md"
        val base = fileName?.substringAfterLast('/')?.trim()
        if (base != null && isNote(base)) return base
        return null
    }
}

/** Copying notes in: shipped samples once each, and whole folders when you move your notes. */
object NoteSeeder {

    /** Names of shipped notes already copied in once (deleted or edited ones stay that way). */
    fun seeded(dir: NoteDir): Set<String> =
        (dir.read(NoteNames.SEEDED) ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun writeSeeded(dir: NoteDir, names: Set<String>) =
        dir.write(NoteNames.SEEDED, names.sorted().joinToString("\n") + "\n")

    /**
     * Copies each shipped note into [dir] the first time it is seen. A note you edited is never
     * replaced and one you deleted never comes back (use Restore for that). Returns what was copied.
     */
    fun seed(dir: NoteDir, shipped: Map<String, () -> String>): List<String> {
        val done = seeded(dir).toMutableSet()
        val existing = dir.names().toSet()
        val copied = mutableListOf<String>()
        var changed = false
        for ((name, text) in shipped.toSortedMap()) {
            if (name in done || !NoteNames.isNote(name)) continue
            if (name !in existing) {
                dir.write(name, text())
                copied += name
            }
            done += name
            changed = true
        }
        if (changed) writeSeeded(dir, done)
        return copied
    }

    /**
     * Copies every note from [from] to [to]. A note already in [to] is kept unless [overwrite].
     * The lists of shipped notes already seen are merged, so a sample you deleted stays deleted.
     */
    fun copy(from: NoteDir, to: NoteDir, overwrite: Boolean): List<String> {
        val existing = to.names().toSet()
        val copied = mutableListOf<String>()
        for (name in from.names().filter { NoteNames.isNote(it) }) {
            if (name in existing && !overwrite) continue
            val text = from.read(name) ?: continue
            to.write(name, text)
            copied += name
        }
        val seen = seeded(from) + seeded(to)
        if (seen.isNotEmpty()) writeSeeded(to, seen)
        return copied
    }
}
