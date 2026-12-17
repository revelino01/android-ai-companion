package ai.openclaw.companion.agent.store

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class FileLastStateStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store(): Pair<AgentPaths, FileLastStateStore> {
        val paths = AgentPaths(tmp.newFolder("agent")).ensure()
        return paths to FileLastStateStore(paths)
    }

    private val state = LastState(
        task = "Open Wi-Fi settings",
        status = RunStatus.DONE,
        reason = "Wi-Fi page is open",
        appPackage = "com.android.settings",
        appLabel = "Settings",
        screen = "Wi-Fi",
        labels = listOf("Wi-Fi", "Use Wi-Fi", "Wi-Fi", " ", "Saved networks"),
        steps = 3,
        at = Instant.parse("2026-12-17T14:30:00Z"),
        runId = 12
    )

    @Test
    fun writesTheDocumentedFormat() {
        val (paths, s) = store()
        s.write(state)
        assertEquals(
            """
            {
              "format": 1,
              "task": "Open Wi-Fi settings",
              "status": "done",
              "reason": "Wi-Fi page is open",
              "app": {
                "package": "com.android.settings",
                "label": "Settings"
              },
              "screen": "Wi-Fi",
              "labels": [
                "Wi-Fi",
                "Use Wi-Fi",
                "Saved networks"
              ],
              "steps": 3,
              "screenshot": null,
              "at": "2026-12-17T14:30:00Z",
              "run_id": 12
            }
            """.trimIndent() + "\n",
            paths.lastJson.readText()
        )
    }

    @Test
    fun roundTripsAndHandlesTheScreenshot() {
        val (paths, s) = store()
        val jpg = byteArrayOf(1, 2, 3)
        val written = s.write(state, jpg)
        assertEquals("last.jpg", written.screenshot)
        assertEquals(written, s.read())
        assertArrayEquals(jpg, s.screenshotFile()!!.readBytes())

        // A later state without a screenshot removes the old picture.
        s.write(state.copy(status = RunStatus.NEEDS_INPUT, reason = "Which network?"))
        assertFalse(paths.lastJpg.exists())
        assertNull(s.screenshotFile())
        assertEquals(RunStatus.NEEDS_INPUT, s.read()!!.status)

        s.clear()
        assertNull(s.read())
    }

    @Test(expected = IllegalArgumentException::class)
    fun runningIsNotAnEndState() {
        store().second.write(state.copy(status = RunStatus.RUNNING))
    }

    @Test
    fun cutsLongFieldsToOneLine() {
        val (_, s) = store()
        val w = s.write(state.copy(reason = "line one\nline two " + "x".repeat(400), labels = List(50) { "L$it" }))
        assertEquals(FileLastStateStore.MAX_REASON, w.reason.length)
        assertTrue(w.reason.startsWith("line one line two"))
        assertEquals(FileLastStateStore.MAX_LABELS, w.labels.size)
    }

    @Test
    fun readsAHandWrittenFileWithMissingFields() {
        val (paths, s) = store()
        paths.lastJson.writeText("""{"status":"failed","task":"x"}""")
        val r = s.read()!!
        assertEquals(RunStatus.FAILED, r.status)
        assertNull(r.appPackage)
        assertEquals(emptyList<String>(), r.labels)
    }
}
