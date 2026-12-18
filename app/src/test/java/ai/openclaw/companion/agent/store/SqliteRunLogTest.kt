package ai.openclaw.companion.agent.store

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringWriter
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class SqliteRunLogTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-17T10:00:00Z"), ZoneOffset.UTC)
    private val db = JdbcSqlDriver()
    private val log = SqliteRunLog(db, harnessVersion = "0.0.42 (42)", clock = clock)

    @After fun close() = log.close()

    private fun step(n: Int, ok: Boolean = true, verified: Boolean? = true, prompt: String = "prompt $n") = StepRecord(
        step = n,
        startedAt = Instant.parse("2026-12-17T10:00:0${n}Z"),
        endedAt = Instant.parse("2026-12-17T10:00:0${n}.500Z"),
        appBefore = "com.android.launcher",
        appAfter = "com.android.settings",
        promptSha256 = StepRecord.hashPrompt(prompt),
        promptText = prompt,
        modelOutput = """{"action":"tap","id":$n}""",
        actionJson = """{"action":"tap","id":$n}""",
        resultJson = """{"success":$ok}""",
        ok = ok,
        verified = verified,
        modelMs = 800,
        tokensIn = 900,
        tokensOut = 12
    )

    @Test
    fun snapshotCopiesEverythingWhileTheLogStaysOpen() {
        val dir = java.nio.file.Files.createTempDirectory("runlog").toFile()
        try {
            val live = JdbcSqlDriver("jdbc:sqlite:" + java.io.File(dir, "runs.db").path)
            live.execute("PRAGMA journal_mode = WAL")
            val fileLog = SqliteRunLog(live, clock = clock)
            val id = fileLog.startRun("Open YouTube")
            fileLog.logStep(id, step(1))
            val copy = java.io.File(dir, "copy.db")
            copy.writeText("old export")   // replaced, not appended to
            fileLog.snapshotTo(copy)
            // The live log keeps working after the copy.
            fileLog.finishRun(id, RunStatus.DONE, "ok")
            fileLog.close()
            val read = SqliteRunLog(JdbcSqlDriver("jdbc:sqlite:" + copy.path), clock = clock)
            assertEquals(RunStatus.RUNNING, read.run(id)?.status)
            assertEquals(1, read.steps(id).size)
            read.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun createsSchemaVersion1() {
        assertEquals(1, db.userVersion)
        val names = db.query("SELECT name FROM sqlite_master WHERE type IN ('table','view') ORDER BY name").map { it["name"] }
        assertTrue(names.containsAll(listOf("runs", "steps", "training_steps")))
        // Opening again doesn't recreate anything.
        SqliteRunLog(db, clock = clock)
        assertEquals(1, db.userVersion)
    }

    @Test
    fun recordsARunAndItsSteps() {
        val id = log.startRun("Open Wi-Fi", "com.android.launcher", "qwen3-1.7b-q4", listOf("_system@abc", "com.android.settings@def"))
        log.logStep(id, step(1))
        log.logStep(id, step(2, ok = false, verified = null).copy(parseError = null, error = "Nothing on screen matches"))
        val run = log.finishRun(id, RunStatus.DONE, "Wi-Fi page\nis open", "com.android.settings", "Wi-Fi")

        assertEquals(RunStatus.DONE, run.status)
        assertEquals("Wi-Fi page is open", run.reason)
        assertEquals(2, run.stepCount)
        assertEquals("qwen3-1.7b-q4", run.model)
        assertEquals("0.0.42 (42)", run.harnessVersion)
        assertEquals(listOf("_system@abc", "com.android.settings@def"), run.notes)
        assertEquals(clock.instant(), run.endedAt)

        val steps = log.steps(id)
        assertEquals(listOf(1, 2), steps.map { it.step })
        assertEquals(step(1).copy(id = steps[0].id), steps[0])
        assertFalse(steps[1].ok)
        assertNull(steps[1].verified)
        assertEquals("Nothing on screen matches", steps[1].error)
    }

    @Test(expected = IllegalArgumentException::class)
    fun noStepsAfterTheRunEnded() {
        val id = log.startRun("x")
        log.finishRun(id, RunStatus.FAILED, "gave up")
        log.logStep(id, step(1))
    }

    @Test(expected = Exception::class)
    fun stepNumbersAreUniqueInARun() {
        val id = log.startRun("x")
        log.logStep(id, step(1))
        log.logStep(id, step(1))
    }

    @Test
    fun closeUnfinishedMarksCrashedRunsStopped() {
        val a = log.startRun("a")
        log.logStep(a, step(1))
        val b = log.startRun("b")
        log.finishRun(b, RunStatus.DONE, "ok")
        assertEquals(1, log.closeUnfinished())
        val run = log.run(a)!!
        assertEquals(RunStatus.STOPPED, run.status)
        assertEquals(1, run.stepCount)
        assertEquals(0, log.closeUnfinished())
        assertEquals(listOf(b, a), log.recentRuns(5).map { it.id })
    }

    @Test
    fun trainingExportKeepsGoodStepsOnly() {
        val good = log.startRun("Open Wi-Fi")
        log.logStep(good, step(1))
        log.logStep(good, step(2, ok = false))           // action failed
        log.logStep(good, step(3, verified = false))      // screen didn't change as expected
        log.logStep(good, step(4, verified = null))       // not checked
        log.finishRun(good, RunStatus.DONE, "done")

        val failed = log.startRun("Open Bluetooth")
        log.logStep(failed, step(1))
        log.finishRun(failed, RunStatus.FAILED, "lost")

        val bad = log.startRun("Open Display")
        log.logStep(bad, step(1))
        log.finishRun(bad, RunStatus.DONE, "done")
        log.rate(bad, -1)

        val running = log.startRun("still going")
        log.logStep(running, step(1))

        assertEquals(listOf(1, 4), log.trainingExamples().map { it.step })
        assertEquals(listOf(1), log.trainingExamples(TrainingFilter(onlyVerified = true)).map { it.step })
        assertEquals(
            listOf(good to 1, good to 4, failed to 1),
            log.trainingExamples(TrainingFilter(runStatuses = setOf(RunStatus.DONE, RunStatus.FAILED))).map { it.runId to it.step }
        )
        log.rate(good, 1)
        assertEquals(listOf(good), log.trainingExamples(TrainingFilter(minRating = 1)).map { it.runId }.distinct())

        val out = StringWriter()
        assertEquals(1, SqliteRunLog.writeJsonl(log.trainingExamples(TrainingFilter(onlyVerified = true)), out))
        assertEquals(
            """{"messages":[{"role":"user","content":"prompt 1"},{"role":"assistant","content":"{\"action\":\"tap\",\"id\":1}"}],""" +
                """"meta":{"run_id":$good,"step":1,"task":"Open Wi-Fi","action":{"action":"tap","id":1},"verified":true,"run_status":"done","rating":1}}""" + "\n",
            out.toString()
        )
    }

    @Test
    fun withoutPromptTextOnlyTheHashIsKept() {
        val lean = SqliteRunLog(JdbcSqlDriver(), keepPromptText = false, clock = clock)
        val id = lean.startRun("x")
        lean.logStep(id, step(1))
        lean.finishRun(id, RunStatus.DONE, "ok")
        val s = lean.steps(id).single()
        assertNull(s.promptText)
        assertEquals(StepRecord.hashPrompt("prompt 1"), s.promptSha256)
        assertEquals(0, lean.trainingExamples().size)
        lean.close()
    }

    @Test(expected = IllegalArgumentException::class)
    fun ratingIsOneOrMinusOne() {
        log.rate(log.startRun("x"), 5)
    }
}
