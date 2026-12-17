package ai.openclaw.companion.agent.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The notes shipped in assets/agent/notes parse the way the loop expects. */
class SampleNotesTest {

    private fun assetDir(): File =
        listOf("src/main/assets/agent/notes", "app/src/main/assets/agent/notes")
            .map { File(it) }
            .first { it.isDirectory }

    private fun load(name: String) = AppNote.parse(File(assetDir(), name).readText(), name.removeSuffix(".md"))

    @Test
    fun systemNote() {
        val n = load("_system.md")
        assertEquals(AppNotes.SYSTEM, n.packageName)
        assertTrue(n.screens.map { it.title }.containsAll(listOf("Home screen", "Recents", "Permission dialog")))
        assertTrue(n.howTo.any { it.startsWith("Go back") })
        assertTrue(n.howTo.any { it.startsWith("Go to the home screen") })
        assertEquals(listOf("Stops"), n.otherSections.map { it.title })
        assertTrue(n.learned.isEmpty())
    }

    @Test
    fun settingsNote() {
        val n = load("com.android.settings.md")
        assertEquals("com.android.settings", n.packageName)
        assertTrue(n.screens.any { it.title == "Wi-Fi" })
        assertTrue(n.howTo.size >= 5)
        // The stop rules survive a tight budget when the agent is on the Wi-Fi page.
        val p = n.promptText(1500, screen = "Wi-Fi")
        assertTrue(p.length <= 1500)
        assertTrue(p.contains("Screen: Wi-Fi"))
        assertTrue(p.contains("Stops:"))
    }

    @Test
    fun appendingToTheSampleKeepsItParsable() {
        val text = File(assetDir(), "com.android.settings.md").readText()
        val after = AppNote.parse(AppNote.withLearnedLine(text, "2026-12-18: Wi-Fi is under Network on this phone"), "x")
        assertEquals("Wi-Fi is under Network on this phone", after.learned.single().text)
        assertEquals(AppNote.parse(text, "x").screens, after.screens)
    }
}
