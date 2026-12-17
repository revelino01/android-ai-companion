package ai.openclaw.companion.agent.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class FileAppNotesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = Clock.fixed(Instant.parse("2026-12-17T10:00:00Z"), ZoneOffset.UTC)

    private fun notes(): Pair<File, FileAppNotes> {
        val dir = tmp.newFolder("notes")
        return dir to FileAppNotes(dir, clock)
    }

    @Test
    fun picksTheNoteByExactPackage() {
        val (dir, notes) = notes()
        File(dir, "com.android.settings.md").writeText("# Settings\n")
        File(dir, "_system.md").writeText("# Phone\n")
        File(dir, "README.txt").writeText("not a note")
        assertEquals("Settings", notes.forPackage("com.android.settings")?.title)
        assertNull(notes.forPackage("com.android.settings.intelligence"))
        assertEquals("Phone", notes.system()?.title)
        assertEquals(listOf("com.android.settings"), notes.packages())
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesPathsAsPackageNames() {
        notes().second.forPackage("../../etc/passwd")
    }

    @Test
    fun appendLearnedCreatesAStubAndSkipsRepeats() {
        val (dir, notes) = notes()
        val first = notes.appendLearned("com.whatsapp", "Send button\nis the green arrow")
        assertEquals("com.whatsapp", first.packageName)
        assertEquals(1, first.learned.size)
        assertEquals("Send button is the green arrow", first.learned[0].text)
        assertEquals(java.time.LocalDate.of(2026, 12, 17), first.learned[0].date)
        val again = notes.appendLearned("com.whatsapp", "send button is the green arrow")
        assertEquals(1, again.learned.size)
        val text = File(dir, "com.whatsapp.md").readText()
        assertTrue(text.startsWith("---\npackage: com.whatsapp\n"))
        assertTrue(text.endsWith("## Learned\n- 2026-12-17: Send button is the green arrow\n"))
    }

    @Test
    fun appendLearnedKeepsEverythingElseInTheNote() {
        val (dir, notes) = notes()
        val original = "---\npackage: com.android.settings\n---\n# Settings\n\n## Learned\n- 2026-12-01: old\n\n## Mine\nkeep me\n"
        File(dir, "com.android.settings.md").writeText(original)
        notes.appendLearned("com.android.settings", "new thing")
        assertEquals(
            original.replace("- 2026-12-01: old\n", "- 2026-12-01: old\n- 2026-12-17: new thing\n"),
            File(dir, "com.android.settings.md").readText()
        )
        assertNotNull(notes.appendLearned(AppNotes.SYSTEM, "Recents can be empty").learned.single())
    }

    @Test
    fun longLearnedTextIsCut() {
        val n = notes().second.appendLearned("com.a.b", "x".repeat(1000))
        assertEquals(FileAppNotes.MAX_LEARNED, n.learned.single().text.length)
    }
}
