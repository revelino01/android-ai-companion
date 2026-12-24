package ai.openclaw.companion.server

import ai.openclaw.companion.server.BatchRunner.Outcome
import ai.openclaw.companion.server.BatchRunner.Read
import ai.openclaw.companion.server.BatchRunner.Resolved
import ai.openclaw.companion.server.BatchRunner.Settled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BatchRunnerTest {

    /** Records what the batch did; parse returns elements 0 and 1, ui reads are u1, u2, ... */
    private class FakeDevice(
        override val parseAvailable: Boolean = true,
        val tapOk: Boolean = true,
        val typeOk: Boolean = true,
        /** App access: block every step except "press back". */
        val blockApp: Boolean = false,
        /** What the phone says when an action fails. */
        val reason: String? = null,
        /** settle answers "still changing" when true. */
        val busy: Boolean = false
    ) : BatchRunner.Device {
        override fun lastFailure(): String? = reason
        override fun blockedFor(step: BatchRunner.Step?): String? =
            if (!blockApp || (step is BatchRunner.Step.Press && step.key == "back")) null else "Bank is blocked"
        val log = mutableListOf<String>()
        var parses = 0
        var reads = 0
        override fun tap(x: Int, y: Int): Boolean { log += "tap $x,$y"; return tapOk }
        override fun longPress(x: Int, y: Int, durationMs: Long): Boolean { log += "longpress $x,$y $durationMs"; return true }
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
            log += "swipe $x1,$y1>$x2,$y2 $durationMs"; return true
        }
        override fun scroll(direction: String, viewId: String?): Boolean { log += "scroll $direction${viewId?.let { " $it" } ?: ""}"; return true }
        override fun press(key: String, repeat: Int): Boolean? = when (key) {
            "back", "enter", "backspace" -> { log += "press $key x$repeat"; true }
            else -> null
        }
        override fun type(text: String, viewId: String?, insert: Boolean): Boolean {
            log += "type $text${viewId?.let { " @$it" } ?: ""}${if (insert) " insert" else ""}"; return typeOk
        }
        override fun clickMatching(text: String?, viewId: String?): Outcome {
            log += "click ${text ?: viewId}"
            return if (text == "Missing") Outcome(false, mapOf("matches" to 0), "No visible match for \"Missing\"")
            else Outcome(true, mapOf("method" to "node"))
        }
        override fun clickNode(treeId: String, id: Int): Outcome {
            log += "clicknode $treeId/$id"
            return if (treeId == "old") Outcome(false, error = "UI tree old is not the latest", status = 409) else Outcome(true)
        }
        override fun setNode(treeId: String, id: Int, text: String): Outcome { log += "set $treeId/$id $text"; return Outcome(true, mapOf("text" to text)) }
        override fun launch(spec: BatchRunner.Launch): Outcome {
            log += "launch ${spec.pkg ?: spec.uri ?: spec.action}"
            return if (spec.pkg == "blocked.app") Outcome(false, error = "blocked.app is off limits", status = 403) else Outcome(true)
        }
        override fun sleep(ms: Long) { log += "sleep $ms" }
        override fun settle(maxMs: Long, afterLaunch: Boolean): Settled { log += if (afterLaunch) "settle launch" else "settle"; return if (busy) Settled(maxMs, false) else Settled(120, true) }
        override fun readUi(all: Boolean): Read {
            reads++
            log += if (all) "ui all" else "ui"
            return Read.Ok("u$reads", mapOf("treeId" to "u$reads"))
        }
        override fun parse(): Read {
            parses++
            log += "parse"
            return Read.Ok("p$parses", mapOf(
                "parseId" to "p$parses",
                "elements" to listOf(
                    mapOf("id" to 0, "center" to listOf(10, 20)),
                    mapOf("id" to 1, "center" to listOf(30, 40))
                )
            ))
        }
        override fun screenshot(): Outcome { log += "screenshot"; return Outcome(true, mapOf("format" to "jpeg")) }
        override fun resolve(parseId: String, id: Int): Resolved =
            if (parseId == "p41") Resolved.At(100 + id, 200 + id) else Resolved.Stale("parse $parseId is stale")
    }

    private fun steps(vararg s: Map<String, Any?>, after: String? = null, extra: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val body = linkedMapOf<String, Any?>("steps" to s.toList())
        if (after != null) body["after"] = after
        body.putAll(extra)
        return body
    }

    private fun run(dev: FakeDevice, body: Map<String, Any?>): BatchRunner.Result =
        BatchRunner(dev).let { it.run(it.plan(body)) }

    private fun invalid(dev: FakeDevice, body: Map<String, Any?>?): BatchRunner.Invalid {
        try {
            BatchRunner(dev).plan(body)
        } catch (e: BatchRunner.Invalid) {
            return e
        }
        fail("expected the batch to be refused")
        throw IllegalStateException()
    }

    @Suppress("UNCHECKED_CAST")
    private fun stepOut(r: BatchRunner.Result, i: Int): Map<String, Any?> = (r.data["steps"] as List<Map<String, Any?>>)[i]

    // ─── The closing look and settling ────────────────────────

    @Test
    fun singleTapSettlesAndEndsWithTheUiTreeByDefault() {
        val dev = FakeDevice()
        val r = run(dev, steps(mapOf("tap" to mapOf("x" to 5, "y" to 6))))
        assertTrue(r.success)
        assertEquals(listOf("tap 5,6", "settle", "ui"), dev.log)
        assertEquals("ui", r.data["after"])
        assertEquals("u1", (r.data["ui"] as Map<*, *>)["treeId"])
        assertEquals(120L, stepOut(r, 0)["settledMs"])
    }

    @Test
    fun standardBuildStillGetsTheClosingLook() {
        val dev = FakeDevice(parseAvailable = false)
        val r = run(dev, steps(mapOf("press" to "back")))
        assertTrue(r.success)
        assertEquals(listOf("press back x1", "settle", "ui"), dev.log)
        assertTrue(r.data.containsKey("ui"))
    }

    @Test
    fun afterChoosesTheClosingLook() {
        val parse = FakeDevice()
        run(parse, steps(mapOf("press" to "back"), after = "parse"))
        assertEquals(listOf("press back x1", "settle", "parse"), parse.log)

        val shot = FakeDevice()
        val r = run(shot, steps(mapOf("press" to "back"), after = "screenshot"))
        assertEquals(listOf("press back x1", "settle", "screenshot"), shot.log)
        assertEquals("jpeg", (r.data["screenshot"] as Map<*, *>)["format"])

        val none = FakeDevice()
        val n = run(none, steps(mapOf("press" to "back"), after = "none"))
        assertEquals(listOf("press back x1", "settle"), none.log)
        assertFalse(n.data.containsKey("after"))

        val all = FakeDevice()
        run(all, steps(mapOf("press" to "back"), extra = mapOf("filter" to "all")))
        assertEquals(listOf("press back x1", "settle", "ui all"), all.log)
    }

    @Test
    fun afterParseNeedsTheParseBuild() {
        assertEquals(501, invalid(FakeDevice(parseAvailable = false), steps(mapOf("press" to "back"), after = "parse")).code)
        assertEquals(400, invalid(FakeDevice(), steps(mapOf("press" to "back"), after = "everything")).code)
    }

    @Test
    fun oldParseOptionIsRefusedWithAHint() {
        val e = invalid(FakeDevice(), mapOf("steps" to listOf(mapOf("press" to "back")), "parse" to false))
        assertEquals(400, e.code)
        assertTrue(e.message!!.contains("after"))
    }

    @Test
    fun settlesBetweenActionsButNotBeforeAWait() {
        val dev = FakeDevice()
        run(dev, steps(mapOf("tap" to mapOf("x" to 1, "y" to 2)), mapOf("type" to "hi"),
            mapOf("press" to "enter"), mapOf("wait" to 500), after = "none"))
        assertEquals(listOf("tap 1,2", "settle", "type hi", "settle", "press enter x1", "sleep 500"), dev.log)
    }

    @Test
    fun settleCanBeTurnedOffOrCapped() {
        val off = FakeDevice()
        run(off, steps(mapOf("tap" to mapOf("x" to 1, "y" to 2)), mapOf("tap" to mapOf("x" to 3, "y" to 4)), extra = mapOf("settle" to false)))
        assertEquals(listOf("tap 1,2", "tap 3,4", "ui"), off.log)

        val busy = FakeDevice(busy = true)
        val r = run(busy, steps(mapOf("tap" to mapOf("x" to 1, "y" to 2)), extra = mapOf("settle" to 400.0)))
        assertEquals(400L, stepOut(r, 0)["settledMs"])
        assertEquals(true, stepOut(r, 0)["stillChanging"])

        assertEquals(400, invalid(FakeDevice(), steps(mapOf("wait" to 1), extra = mapOf("settle" to 9000))).code)
    }

    // ─── New steps ────────────────────────────────────────────

    @Test
    fun gesturesScrollAndRepeat() {
        val dev = FakeDevice()
        val r = run(dev, steps(
            mapOf("longpress" to mapOf("x" to 1, "y" to 2)),
            mapOf("swipe" to mapOf("x1" to 1, "y1" to 900, "x2" to 1, "y2" to 100, "duration" to 250.0)),
            mapOf("scroll" to "down"),
            mapOf("scroll" to mapOf("direction" to "UP", "viewId" to "list")),
            mapOf("press" to mapOf("key" to "backspace", "repeat" to 3.0)),
            after = "none", extra = mapOf("settle" to false)
        ))
        assertTrue(r.success)
        assertEquals(listOf("longpress 1,2 600", "swipe 1,900>1,100 250", "scroll down", "scroll up list", "press backspace x3"), dev.log)
        assertEquals(3, stepOut(r, 4)["repeat"])
    }

    @Test
    fun typeTakesViewIdAndInsert() {
        val dev = FakeDevice()
        run(dev, steps(mapOf("type" to mapOf("text" to "a", "viewId" to "field")), mapOf("type" to mapOf("text" to "b", "mode" to "insert")),
            after = "none", extra = mapOf("settle" to false)))
        assertEquals(listOf("type a @field", "type b insert"), dev.log)
        assertEquals(400, invalid(dev, steps(mapOf("type" to mapOf("text" to "a", "viewId" to "f", "mode" to "insert")))).code)
    }

    @Test
    fun uiClickByTextOrViewId() {
        val dev = FakeDevice()
        val r = run(dev, steps(mapOf("ui_click" to mapOf("text" to "Send")), after = "none"))
        assertTrue(r.success)
        assertEquals("node", stepOut(r, 0)["method"])
        val miss = run(FakeDevice(), steps(mapOf("ui_click" to mapOf("text" to "Missing"))))
        assertFalse(miss.success)
        assertEquals("No visible match for \"Missing\"", stepOut(miss, 0)["error"])
        assertEquals(400, invalid(dev, steps(mapOf("ui_click" to mapOf("text" to "a", "viewId" to "b")))).code)
        assertEquals(400, invalid(dev, steps(mapOf("ui_click" to mapOf("text" to "a", "treeId" to "u1")))).code)
    }

    @Test
    fun ownTreeIdBeforeAnyActionThenRefused() {
        val dev = FakeDevice()
        val r = run(dev, steps(mapOf("ui_set" to mapOf("treeId" to "u7", "id" to 4, "text" to "hi")),
            mapOf("ui_click" to mapOf("treeId" to "u7", "id" to 5)), after = "none", extra = mapOf("settle" to false)))
        assertTrue(r.success)
        assertEquals(listOf("set u7/4 hi", "clicknode u7/5"), dev.log)
        // After a click the tree may be gone.
        assertEquals(400, invalid(dev, steps(mapOf("ui_click" to mapOf("treeId" to "u7", "id" to 5)),
            mapOf("ui_set" to mapOf("treeId" to "u7", "id" to 4, "text" to "x")))).code)
        assertEquals(400, invalid(dev, steps(mapOf("ui_click" to mapOf("id" to 5)))).code)
    }

    @Test
    fun uiStepGivesIdsToTheStepsAfterIt() {
        val dev = FakeDevice()
        val r = run(dev, steps(mapOf("tap" to mapOf("x" to 1, "y" to 2)), mapOf("ui" to true),
            mapOf("ui_set" to mapOf("id" to 3, "text" to "hello")), mapOf("ui_click" to mapOf("id" to 4)),
            extra = mapOf("settle" to false)))
        assertTrue(r.success)
        assertEquals(listOf("tap 1,2", "ui", "set u1/3 hello", "clicknode u1/4", "ui"), dev.log)
        assertEquals("u1", stepOut(r, 1)["treeId"])
        // A treeId after a batch ui read is refused: the ids refer to that read.
        assertEquals(400, invalid(dev, steps(mapOf("ui" to true), mapOf("ui_click" to mapOf("treeId" to "u9", "id" to 1)))).code)
        // ui_click changes the screen, so the next id needs another ui step.
        assertEquals(400, invalid(dev, steps(mapOf("ui" to true), mapOf("ui_click" to mapOf("id" to 1)), mapOf("ui_click" to mapOf("id" to 2)))).code)
    }

    @Test
    fun staleTreeFailsWithItsStatus() {
        val r = run(FakeDevice(), steps(mapOf("ui_click" to mapOf("treeId" to "old", "id" to 1))))
        assertFalse(r.success)
        assertEquals(409, stepOut(r, 0)["status"])
    }

    @Test
    fun launchTakesAPackageAUriOrAnObject() {
        val dev = FakeDevice()
        run(dev, steps(mapOf("launch" to "com.android.settings"), mapOf("launch" to "https://example.com"),
            mapOf("launch" to mapOf("action" to "android.settings.WIFI_SETTINGS")), after = "none", extra = mapOf("settle" to false)))
        assertEquals(listOf("launch com.android.settings", "launch https://example.com", "launch android.settings.WIFI_SETTINGS"), dev.log)
        val waits = FakeDevice()
        run(waits, steps(mapOf("launch" to "com.android.settings"), mapOf("tap" to mapOf("x" to 1, "y" to 2))))
        assertEquals(listOf("launch com.android.settings", "settle launch", "tap 1,2", "settle", "ui"), waits.log)
        val blocked = run(FakeDevice(), steps(mapOf("launch" to "blocked.app")))
        assertFalse(blocked.success)
        assertEquals(403, stepOut(blocked, 0)["status"])
        assertEquals(400, invalid(dev, steps(mapOf("launch" to mapOf("className" to "X")))).code)
    }

    // ─── Kept from before ─────────────────────────────────────

    @Test
    fun numbersFromGsonArriveAsDoubles() {
        val dev = FakeDevice()
        val r = run(dev, steps(mapOf("tap" to mapOf("x" to 540.0, "y" to 1200.0)), mapOf("wait" to 500.0), after = "none"))
        assertTrue(r.success)
        assertEquals(listOf("tap 540,1200", "sleep 500"), dev.log)
        assertFalse(r.data.containsKey("ui"))
    }

    @Test
    fun stopsAtFirstFailureAndStillLooksAtTheScreen() {
        val dev = FakeDevice(typeOk = false)
        val r = run(dev, steps(mapOf("type" to "hi"), mapOf("press" to "back")))
        assertFalse(r.success)
        assertEquals(0, r.data["failedStep"])
        assertEquals(0, r.data["completed"])
        assertEquals(listOf("type hi", "ui"), dev.log)
    }

    @Test
    fun failedStepCarriesThePhonesReason() {
        val dev = FakeDevice(typeOk = false, reason = "No text field has input focus. Tap or click the field first.")
        val r = run(dev, steps(mapOf("type" to "hi")))
        assertFalse(r.success)
        assertEquals("No text field has input focus. Tap or click the field first.", stepOut(r, 0)["error"])
    }

    @Test
    fun ownParseIdAllowedBeforeFirstAction() {
        val dev = FakeDevice()
        val r = run(dev, steps(mapOf("tap" to mapOf("parseId" to "p41", "id" to 7.0)), after = "none"))
        assertTrue(r.success)
        assertEquals(listOf("tap 107,207", "settle"), dev.log)
    }

    @Test
    fun staleParseIdFailsWith409() {
        val dev = FakeDevice()
        val r = run(dev, steps(mapOf("tap" to mapOf("parseId" to "p9", "id" to 1)), after = "none"))
        assertFalse(r.success)
        assertEquals(409, stepOut(r, 0)["status"])
        assertTrue(dev.log.isEmpty())
    }

    @Test
    fun idAfterKeyPressIsRefusedBeforeAnythingRuns() {
        val dev = FakeDevice()
        assertEquals(400, invalid(dev, steps(mapOf("press" to "back"), mapOf("tap" to mapOf("parseId" to "p41", "id" to 1)))).code)
        assertEquals(400, invalid(dev, steps(mapOf("press" to "back"), mapOf("tap" to mapOf("id" to 1)))).code)
        assertTrue(dev.log.isEmpty())
    }

    @Test
    fun idAfterParseStepUsesThatParse() {
        val dev = FakeDevice()
        val r = run(dev, steps(mapOf("press" to "back"), mapOf("parse" to true), mapOf("tap" to mapOf("id" to 1)), after = "none"))
        assertTrue(r.success)
        assertEquals(listOf("press back x1", "settle", "parse", "tap 30,40", "settle"), dev.log)
    }

    @Test
    fun idIsRefusedAgainAfterTheNextTap() {
        val e = invalid(FakeDevice(), steps(mapOf("parse" to true), mapOf("tap" to mapOf("id" to 0)), mapOf("tap" to mapOf("id" to 1))))
        assertEquals(400, e.code)
    }

    @Test
    fun parseIdIsRefusedAfterABatchParse() {
        assertEquals(400, invalid(FakeDevice(), steps(mapOf("parse" to true), mapOf("tap" to mapOf("parseId" to "p41", "id" to 0)))).code)
    }

    @Test
    fun unknownIdInBatchParseFails() {
        val r = run(FakeDevice(), steps(mapOf("parse" to true), mapOf("tap" to mapOf("id" to 9)), after = "none"))
        assertFalse(r.success)
        assertEquals(1, r.data["failedStep"])
    }

    @Test
    fun limitsAndShapesAreChecked() {
        val dev = FakeDevice()
        assertEquals(400, invalid(dev, null).code)
        assertEquals(400, invalid(dev, mapOf("steps" to emptyList<Any>())).code)
        assertEquals(400, invalid(dev, mapOf("steps" to List(9) { mapOf("wait" to 1) })).code)
        assertEquals(400, invalid(dev, steps(mapOf("wait" to 6000))).code)
        assertEquals(400, invalid(dev, steps(mapOf("swipe" to true))).code)
        assertEquals(400, invalid(dev, steps(mapOf("press" to "back", "type" to "x"))).code)
        assertEquals(400, invalid(dev, steps(mapOf("tap" to mapOf("x" to 1.5, "y" to 2)))).code)
        assertEquals(400, invalid(dev, steps(mapOf("tap" to mapOf("x" to -1, "y" to 2)))).code)
        assertEquals(400, invalid(dev, steps(mapOf("scroll" to "sideways"))).code)
        assertEquals(400, invalid(dev, steps(mapOf("press" to mapOf("key" to "back", "repeat" to 0)))).code)
        assertEquals(400, invalid(dev, steps(mapOf("longpress" to mapOf("x" to 1, "y" to 2, "duration" to 0)))).code)
        assertEquals(400, invalid(dev, steps(mapOf("dance" to true))).code)
        assertTrue(dev.log.isEmpty())
    }

    @Test
    fun unknownKeyFailsTheStep() {
        val r = run(FakeDevice(), steps(mapOf("press" to "volume_up"), after = "none"))
        assertFalse(r.success)
        assertTrue(r.error!!.contains("Unknown key"))
    }

    @Test
    fun standardBuildRefusesParseSteps() {
        assertEquals(501, invalid(FakeDevice(parseAvailable = false), steps(mapOf("parse" to true))).code)
    }

    @Test
    fun blockedAppStopsTheBatchBeforeTheStepRuns() {
        val dev = FakeDevice(blockApp = true)
        val r = run(dev, steps(mapOf("press" to "back"), mapOf("tap" to mapOf("x" to 1, "y" to 2))))
        assertFalse(r.success)
        assertEquals(listOf("press back x1", "settle"), dev.log)
        assertEquals(403, stepOut(r, 1)["status"])
        assertEquals("Bank is blocked", stepOut(r, 1)["error"])
        assertEquals(1, r.data["failedStep"])
        // The closing look is refused too, without reading the screen.
        assertNull(r.data["ui"])
        assertEquals("Bank is blocked", r.data["afterError"])
        assertEquals(0, dev.reads)
    }
}
