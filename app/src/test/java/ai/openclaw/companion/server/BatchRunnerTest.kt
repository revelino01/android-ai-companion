package ai.openclaw.companion.server

import ai.openclaw.companion.server.BatchRunner.ParseOutcome
import ai.openclaw.companion.server.BatchRunner.Resolved
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BatchRunnerTest {

    /** Records what the batch did; parse returns elements 0 and 1. */
    private class FakeDevice(
        override val parseAvailable: Boolean = true,
        val tapOk: Boolean = true,
        val typeOk: Boolean = true,
        /** App access: block every step except "press back". */
        val blockApp: Boolean = false,
        /** What the phone says when an action fails. */
        val reason: String? = null
    ) : BatchRunner.Device {
        override fun lastFailure(): String? = reason
        override fun blockedFor(step: BatchRunner.Step?): String? =
            if (!blockApp || (step is BatchRunner.Step.Press && step.key == "back")) null else "Bank is blocked"
        val log = mutableListOf<String>()
        var parses = 0
        override fun tap(x: Int, y: Int): Boolean { log += "tap $x,$y"; return tapOk }
        override fun press(key: String): Boolean? = when (key) {
            "back", "enter" -> { log += "press $key"; true }
            else -> null
        }
        override fun type(text: String): Boolean { log += "type $text"; return typeOk }
        override fun sleep(ms: Long) { log += "sleep $ms" }
        override fun parse(): ParseOutcome {
            parses++
            log += "parse"
            return ParseOutcome.Ok("p$parses", mapOf(
                "parseId" to "p$parses",
                "elements" to listOf(
                    mapOf("id" to 0, "center" to listOf(10, 20)),
                    mapOf("id" to 1, "center" to listOf(30, 40))
                )
            ))
        }
        override fun resolve(parseId: String, id: Int): Resolved =
            if (parseId == "p41") Resolved.At(100 + id, 200 + id) else Resolved.Stale("parse $parseId is stale")
    }

    private fun steps(vararg s: Map<String, Any?>, finalParse: Boolean? = null): Map<String, Any?> =
        if (finalParse == null) mapOf("steps" to s.toList()) else mapOf("steps" to s.toList(), "parse" to finalParse)

    private fun invalid(dev: FakeDevice, body: Map<String, Any?>?): BatchRunner.Invalid {
        try {
            BatchRunner(dev).plan(body)
        } catch (e: BatchRunner.Invalid) {
            return e
        }
        fail("expected the batch to be refused")
        throw IllegalStateException()
    }

    @Test
    fun typeThenEnterRunsInOrderAndEndsWithParse() {
        val dev = FakeDevice()
        val r = BatchRunner(dev).let { it.run(it.plan(steps(mapOf("type" to "hi"), mapOf("press" to "enter")))) }
        assertTrue(r.success)
        assertEquals(listOf("type hi", "press enter", "sleep 300", "parse"), dev.log)
        assertEquals(2, r.data["completed"])
        assertTrue((r.data["parse"] as Map<*, *>).containsKey("elements"))
    }

    @Test
    fun numbersFromGsonArriveAsDoubles() {
        val dev = FakeDevice()
        val body = steps(mapOf("tap" to mapOf("x" to 540.0, "y" to 1200.0)), mapOf("wait" to 500.0), finalParse = false)
        val r = BatchRunner(dev).let { it.run(it.plan(body)) }
        assertTrue(r.success)
        assertEquals(listOf("tap 540,1200", "sleep 500"), dev.log)
        assertFalse(r.data.containsKey("parse"))
    }

    @Test
    fun stopsAtFirstFailure() {
        val dev = FakeDevice(typeOk = false)
        val r = BatchRunner(dev).let { it.run(it.plan(steps(mapOf("type" to "hi"), mapOf("press" to "back")))) }
        assertFalse(r.success)
        assertEquals(0, r.data["failedStep"])
        assertEquals(0, r.data["completed"])
        assertEquals(listOf("type hi", "sleep 300", "parse"), dev.log)
    }

    @Test
    fun failedStepCarriesThePhonesReason() {
        val dev = FakeDevice(typeOk = false, reason = "No text field has input focus. Tap or click the field first.")
        val r = BatchRunner(dev).let { it.run(it.plan(steps(mapOf("type" to "hi")))) }
        assertFalse(r.success)
        @Suppress("UNCHECKED_CAST")
        val first = (r.data["steps"] as List<Map<String, Any?>>)[0]
        assertEquals("No text field has input focus. Tap or click the field first.", first["error"])
    }

    @Test
    fun ownParseIdAllowedBeforeFirstAction() {
        val dev = FakeDevice()
        val r = BatchRunner(dev).let { it.run(it.plan(steps(mapOf("tap" to mapOf("parseId" to "p41", "id" to 7.0)), finalParse = false))) }
        assertTrue(r.success)
        assertEquals(listOf("tap 107,207"), dev.log)
    }

    @Test
    fun staleParseIdFailsWith409() {
        val dev = FakeDevice()
        val r = BatchRunner(dev).let { it.run(it.plan(steps(mapOf("tap" to mapOf("parseId" to "p9", "id" to 1)), finalParse = false))) }
        assertFalse(r.success)
        val step = (r.data["steps"] as List<*>)[0] as Map<*, *>
        assertEquals(409, step["status"])
        assertTrue(dev.log.isEmpty())
    }

    @Test
    fun idAfterKeyPressIsRefusedBeforeAnythingRuns() {
        val dev = FakeDevice()
        val e = invalid(dev, steps(mapOf("press" to "back"), mapOf("tap" to mapOf("parseId" to "p41", "id" to 1))))
        assertEquals(400, e.code)
        assertTrue(dev.log.isEmpty())
        val e2 = invalid(dev, steps(mapOf("press" to "back"), mapOf("tap" to mapOf("id" to 1))))
        assertEquals(400, e2.code)
    }

    @Test
    fun idAfterParseStepUsesThatParse() {
        val dev = FakeDevice()
        val body = steps(mapOf("press" to "back"), mapOf("parse" to true), mapOf("tap" to mapOf("id" to 1)), finalParse = false)
        val r = BatchRunner(dev).let { it.run(it.plan(body)) }
        assertTrue(r.success)
        assertEquals(listOf("press back", "sleep 300", "parse", "tap 30,40"), dev.log)
    }

    @Test
    fun idIsRefusedAgainAfterTheNextTap() {
        val dev = FakeDevice()
        val e = invalid(dev, steps(mapOf("parse" to true), mapOf("tap" to mapOf("id" to 0)), mapOf("tap" to mapOf("id" to 1))))
        assertEquals(400, e.code)
    }

    @Test
    fun parseIdIsRefusedAfterABatchParse() {
        val e = invalid(FakeDevice(), steps(mapOf("parse" to true), mapOf("tap" to mapOf("parseId" to "p41", "id" to 0))))
        assertEquals(400, e.code)
    }

    @Test
    fun unknownIdInBatchParseFails() {
        val dev = FakeDevice()
        val r = BatchRunner(dev).let { it.run(it.plan(steps(mapOf("parse" to true), mapOf("tap" to mapOf("id" to 9)), finalParse = false))) }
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
        assertTrue(dev.log.isEmpty())
    }

    @Test
    fun unknownKeyFailsTheStep() {
        val r = BatchRunner(FakeDevice()).let { it.run(it.plan(steps(mapOf("press" to "volume_up"), finalParse = false))) }
        assertFalse(r.success)
        assertTrue(r.error!!.contains("Unknown key"))
    }

    @Test
    fun standardBuildRefusesParseStepsAndSkipsFinalParse() {
        val dev = FakeDevice(parseAvailable = false)
        assertEquals(501, invalid(dev, steps(mapOf("parse" to true))).code)
        val r = BatchRunner(dev).let { it.run(it.plan(steps(mapOf("press" to "back")))) }
        assertTrue(r.success)
        assertNull(r.data["parse"])
        assertEquals(listOf("press back"), dev.log)
    }

    @Test
    fun blockedAppStopsTheBatchBeforeTheStepRuns() {
        val dev = FakeDevice(blockApp = true)
        val r = BatchRunner(dev).let { it.run(it.plan(steps(mapOf("press" to "back"), mapOf("tap" to mapOf("x" to 1, "y" to 2))))) }
        assertFalse(r.success)
        assertEquals(listOf("press back", "sleep 300"), dev.log)  // settle, then the closing parse is checked
        @Suppress("UNCHECKED_CAST")
        val stepsOut = r.data["steps"] as List<Map<String, Any?>>
        assertEquals(403, stepsOut[1]["status"])
        assertEquals("Bank is blocked", stepsOut[1]["error"])
        assertEquals(1, r.data["failedStep"])
        // The closing parse is refused too, without reading the screen.
        assertNull(r.data["parse"])
        assertEquals("Bank is blocked", r.data["parseError"])
        assertEquals(0, dev.parses)
    }
}
