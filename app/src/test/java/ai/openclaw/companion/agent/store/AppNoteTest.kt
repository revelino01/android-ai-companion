package ai.openclaw.companion.agent.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AppNoteTest {

    private val note = """
        ---
        package: com.android.settings
        app_version: 15.0
        updated: 2026-12-17
        ---
        # Settings

        ## Screen: Main list
        A scrolling list of groups.
        Search bar at the top.

        ## Screen: Wi-Fi
        A switch at the top, networks below.

        ## How to
        - Turn Wi-Fi on or off: open Wi-Fi, tap the switch.
        - Search: tap the search bar
          and type the setting's name.

        ## Tips
        Back leaves search.

        ## Learned
        - 2026-12-16: The search bar is a container; the text field is inside it.
        - no date on this one
    """.trimIndent() + "\n"

    @Test
    fun parsesHeaderSectionsAndLists() {
        val n = AppNote.parse(note, "fallback")
        assertEquals("com.android.settings", n.packageName)
        assertEquals("15.0", n.appVersion)
        assertEquals(LocalDate.of(2026, 12, 17), n.updated)
        assertEquals("Settings", n.title)
        assertEquals(listOf("Main list", "Wi-Fi"), n.screens.map { it.title })
        assertEquals("A scrolling list of groups.\nSearch bar at the top.", n.screens[0].body)
        assertEquals(2, n.howTo.size)
        assertEquals("Search: tap the search bar and type the setting's name.", n.howTo[1])
        assertEquals(LocalDate.of(2026, 12, 16), n.learned[0].date)
        assertNull(n.learned[1].date)
        assertEquals("no date on this one", n.learned[1].text)
        assertEquals(listOf("Tips"), n.otherSections.map { it.title })
        assertEquals(note, n.text)
    }

    @Test
    fun noteWithoutHeaderStillLoads() {
        val n = AppNote.parse("Just some text\n## How to\n- Do it\n", "com.example.app")
        assertEquals("com.example.app", n.packageName)
        assertNull(n.title)
        assertNull(n.appVersion)
        assertEquals(listOf("Do it"), n.howTo)
    }

    @Test
    fun promptPutsTheCurrentScreenFirstAndFitsTheBudget() {
        val n = AppNote.parse(note, "x")
        val full = n.promptText(10_000, screen = "wi-fi")
        assertTrue(full.startsWith("[Notes: Settings (com.android.settings), checked on version 15.0]"))
        assertTrue(full.indexOf("Screen: Wi-Fi") < full.indexOf("How to:"))
        assertTrue(full.indexOf("How to:") < full.indexOf("Tips:"))
        assertTrue(full.indexOf("Tips:") < full.indexOf("Screen: Main list"))
        assertTrue(full.contains("Learned (unreviewed):\n- no date on this one\n- 2026-12-16:"))

        val small = n.promptText(200, screen = "Wi-Fi")
        assertTrue(small.length <= 200)
        assertTrue(small.contains("Screen: Wi-Fi"))
        assertFalse(small.contains("Learned"))
    }

    @Test
    fun learnedLineGoesAtTheEndOfItsSection() {
        val withSectionAfter = "# A\n\n## Learned\n- 2026-01-01: one\n\n## Other\ntext\n"
        assertEquals(
            "# A\n\n## Learned\n- 2026-01-01: one\n- 2026-01-02: two\n\n## Other\ntext\n",
            AppNote.withLearnedLine(withSectionAfter, "2026-01-02: two")
        )
        assertEquals(
            "# A\nbody\n\n## Learned\n- 2026-01-02: two\n",
            AppNote.withLearnedLine("# A\nbody\n\n", "2026-01-02: two")
        )
        assertEquals(
            "## Learned\n- x\n",
            AppNote.withLearnedLine("## Learned\n", "x")
        )
    }
}
