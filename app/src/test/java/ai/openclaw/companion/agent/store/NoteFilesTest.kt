package ai.openclaw.companion.agent.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class NoteFilesTest {

    private val today = LocalDate.of(2026, 12, 18)
    private val clock = Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC)
    private fun tempDir(): FileNoteDir = FileNoteDir(Files.createTempDirectory("notes").toFile())

    /** A shared folder stand-in: same calls, kept in memory. */
    private class MemDir(override val label: String = "mem") : NoteDir {
        val files = sortedMapOf<String, String>()
        override fun names() = files.keys.toList()
        override fun read(name: String) = files[NoteNames.checkFile(name)]
        override fun write(name: String, text: String) { files[NoteNames.checkFile(name)] = text }
        override fun delete(name: String) = files.remove(NoteNames.checkFile(name)) != null
    }

    @Test fun namesAllowOnlyNotes() {
        assertTrue(NoteNames.isNote("_system.md"))
        assertTrue(NoteNames.isNote("com.whatsapp.md"))
        assertTrue(NoteNames.isNote("skill-send-a-photo.md"))
        assertFalse(NoteNames.isNote("../evil.md"))
        assertFalse(NoteNames.isNote("notes.txt"))
        assertFalse(NoteNames.isNote("skill-Bad Name.md"))
        assertTrue(NoteNames.isFile(".seeded"))
        assertEquals("skill-send-a-photo", NoteNames.skillStem("Send a photo!"))
        assertEquals("skill-note", NoteNames.skillStem("!!!"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun fileDirRefusesPaths() {
        tempDir().write("../x.md", "nope")
    }

    @Test fun fileDirRoundTrip() {
        val d = tempDir()
        d.write("com.whatsapp.md", "# WhatsApp\n")
        assertEquals("# WhatsApp\n", d.read("com.whatsapp.md"))
        assertNull(d.read("com.other.md"))
        assertEquals(listOf("com.whatsapp.md"), d.names())
        assertTrue(d.delete("com.whatsapp.md"))
        assertFalse(d.delete("com.whatsapp.md"))
    }

    @Test fun importNameComesFromHeaderOrFileName() {
        assertEquals("com.whatsapp.md", NoteNames.forImport("---\npackage: com.whatsapp\n---\n# WhatsApp", "whatever.md"))
        assertEquals("skill-send-a-photo.md", NoteNames.forImport("---\nskill: Send a photo\nuse_when: photo\n---\n", null))
        assertEquals("com.spotify.music.md", NoteNames.forImport("# Spotify\n## How to\n- Play", "com.spotify.music.md"))
        assertEquals("_system.md", NoteNames.forImport("---\npackage: _system\n---\n", "x.md"))
        assertNull(NoteNames.forImport("# Something\n", "my notes.md"))
    }

    @Test fun seedingCopiesOnceAndKeepsYourEditsAndDeletes() {
        val d = MemDir()
        val shipped = mapOf("_system.md" to { "system v1" }, "com.android.settings.md" to { "settings v1" })
        assertEquals(listOf("_system.md", "com.android.settings.md").sorted(), NoteSeeder.seed(d, shipped).sorted())
        d.write("_system.md", "my edit")
        d.delete("com.android.settings.md")
        // A new app version ships changed notes and one more: only the new one is copied.
        val v2 = mapOf("_system.md" to { "system v2" }, "com.android.settings.md" to { "settings v2" }, "com.whatsapp.md" to { "wa" })
        assertEquals(listOf("com.whatsapp.md"), NoteSeeder.seed(d, v2))
        assertEquals("my edit", d.read("_system.md"))
        assertNull(d.read("com.android.settings.md"))
        assertEquals(setOf("_system.md", "com.android.settings.md", "com.whatsapp.md"), NoteSeeder.seeded(d))
        assertTrue(NoteSeeder.seed(d, v2).isEmpty())
    }

    @Test fun movingToAFolderKeepsWhatIsThereAndCarriesSeenSamples() {
        val app = MemDir()
        NoteSeeder.seed(app, mapOf("_system.md" to { "s" }, "com.android.settings.md" to { "x" }))
        app.delete("com.android.settings.md")
        app.write("com.whatsapp.md", "mine")
        val shared = MemDir()
        shared.write("com.whatsapp.md", "from my other phone")
        assertEquals(listOf("_system.md"), NoteSeeder.copy(app, shared, overwrite = false))
        assertEquals("from my other phone", shared.read("com.whatsapp.md"))
        // The deleted sample doesn't come back in the new folder.
        assertTrue(NoteSeeder.seed(shared, mapOf("com.android.settings.md" to { "x" })).isEmpty())
        // Moving back: the folder was the live copy, so it wins.
        NoteSeeder.copy(shared, app, overwrite = true)
        assertEquals("from my other phone", app.read("com.whatsapp.md"))
    }

    @Test fun notesFollowTheCurrentFolder() {
        val a = MemDir()
        val b = MemDir()
        var current: NoteDir = a
        val notes = FileAppNotes({ current }, clock)
        a.write("com.whatsapp.md", "# WhatsApp A")
        b.write("com.whatsapp.md", "# WhatsApp B")
        assertEquals("WhatsApp A", notes.forPackage("com.whatsapp")?.title)
        current = b
        assertEquals("WhatsApp B", notes.forPackage("com.whatsapp")?.title)
        notes.appendLearned("com.whatsapp", "Chats tab is at the bottom")
        assertTrue(b.read("com.whatsapp.md")!!.contains("- 2026-12-18: Chats tab is at the bottom"))
        assertFalse(a.read("com.whatsapp.md")!!.contains("Chats tab"))
    }

    @Test fun skillsAreListedApartFromApps() {
        val d = MemDir()
        d.write("com.whatsapp.md", "# WhatsApp")
        d.write("skill-send-a-photo.md", NoteTemplates.skill("Send a photo", today))
        val notes = FileAppNotes({ d }, clock)
        assertEquals(listOf("com.whatsapp"), notes.packages())
        val s = notes.skills().single()
        assertTrue(s.isSkill)
        assertEquals("Send a photo", s.skill)
        assertEquals(listOf("send a photo"), s.useWhen)
        assertTrue(s.promptText(500).startsWith("[Skill: Send a photo]"))
    }

    @Test fun skillsArePickedByTheTasksWords() {
        fun skill(stem: String, words: String) = AppNote.parse("---\nskill: $stem\nuse_when: $words\n---\n# $stem", "skill-$stem")
        val photo = skill("photo", "photo, picture")
        val alarm = skill("alarm", "alarm, wake me")
        val pay = skill("pay", "pay")
        val all = listOf(alarm, pay, photo)
        assertEquals(listOf(photo), SkillMatch.pick("Send the last photos to Eko", all))
        assertEquals(listOf(alarm), SkillMatch.pick("Wake me at 6", all))
        assertTrue(SkillMatch.pick("Open paypal", all).isEmpty())   // whole words only
        assertTrue(SkillMatch.pick("Open Settings", all).isEmpty())
        // Most matches first, at most two.
        val picked = SkillMatch.pick("Pay for the picture and set an alarm for the photo shop", all, max = 2)
        assertEquals(listOf(photo, alarm), picked)
    }

    @Test fun templatesParseAndTouchUpdatesTheDate() {
        val app = AppNote.parse(NoteTemplates.app("com.whatsapp", "WhatsApp", today), "com.whatsapp")
        assertEquals("com.whatsapp", app.packageName)
        assertEquals("WhatsApp", app.title)
        assertEquals(listOf("Main"), app.screens.map { it.title })
        assertEquals(listOf("Rules"), app.otherSections.map { it.title })
        assertFalse(app.isSkill)
        val later = NoteTemplates.touchUpdated(app.text, LocalDate.of(2027, 1, 2))
        assertEquals(LocalDate.of(2027, 1, 2), AppNote.parse(later, "x").updated)
        assertEquals("# No header\n", NoteTemplates.touchUpdated("# No header\n", today))
    }
}
