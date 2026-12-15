package ai.openclaw.companion.server

/**
 * POST /batch: a short, fixed sequence of steps in one call.
 *
 * Meant for sequences that need no looking in between (type then Enter, back twice).
 * Anything that depends on what the screen shows next should go one call at a time.
 *
 * Steps (one key each):
 *   {"tap":{"x":540,"y":1200}}             tap device pixels
 *   {"tap":{"parseId":"p41","id":7}}       tap an element of your own parse (only before any tap or key press)
 *   {"tap":{"id":7}}                       tap an element of the latest parse step in this batch
 *   {"type":"hi"}                          type into the focused text field
 *   {"press":"back"}                       same keys as /press
 *   {"wait":500}                           sleep, 0..5000 ms
 *   {"parse":true}                         parse the screen again
 *
 * Element IDs describe one screen. After a tap or key press the screen may have changed,
 * so an ID is accepted only until the first tap or key press, unless a parse step comes after it.
 * The whole request is checked before anything runs; a bad request runs nothing.
 *
 * Pure Kotlin on purpose (no Android, no Gson) so it can be unit tested on the JVM.
 */
class BatchRunner(private val device: Device) {

    companion object {
        const val MAX_STEPS = 8
        const val MAX_WAIT_MS = 5000L
        /** Pause before the closing parse when the last step changed the screen. */
        const val SETTLE_MS = 300L
    }

    /** What /batch needs from the phone. ClawHttpServer supplies the real one. */
    interface Device {
        val parseAvailable: Boolean
        fun tap(x: Int, y: Int): Boolean
        /** null means the key name is unknown. */
        fun press(key: String): Boolean?
        fun type(text: String): Boolean
        fun sleep(ms: Long)
        fun parse(): ParseOutcome
        /** Look up an element of a parse the client made earlier (GET /parse). */
        fun resolve(parseId: String, id: Int): Resolved
        /**
         * App access limits: an error message when [step] may not run on the app now on
         * screen, or null. [step] is null for the closing parse. Waits are never checked.
         */
        fun blockedFor(step: Step?): String? = null
        /** Why the last tap, key or type returned false, if the phone said; then forgotten. */
        fun lastFailure(): String? = null
    }

    sealed class ParseOutcome {
        /** payload is what GET /parse returns in "data"; parseId is null until parse IDs exist. */
        data class Ok(val parseId: String?, val payload: Map<String, Any?>) : ParseOutcome()
        data class Failed(val message: String) : ParseOutcome()
    }

    sealed class Resolved {
        data class At(val x: Int, val y: Int) : Resolved()
        /** The parse is no longer the latest one; the client must parse again. */
        data class Stale(val message: String) : Resolved()
        data class Failed(val message: String) : Resolved()
    }

    sealed class Step {
        abstract val op: String
        data class TapAt(val x: Int, val y: Int) : Step() { override val op = "tap" }
        /** parseId null: the latest parse step in this batch. */
        data class TapId(val parseId: String?, val id: Int) : Step() { override val op = "tap" }
        data class Type(val text: String) : Step() { override val op = "type" }
        data class Press(val key: String) : Step() { override val op = "press" }
        data class Wait(val ms: Long) : Step() { override val op = "wait" }
        object Parse : Step() { override val op = "parse" }

        /** Taps and key presses can change the screen, so element IDs stop being trusted after them. */
        val changesScreen: Boolean get() = this is TapAt || this is TapId || this is Press
    }

    class Invalid(val code: Int, message: String) : Exception(message)

    data class Plan(val steps: List<Step>, val finalParse: Boolean)

    data class Result(val success: Boolean, val data: Map<String, Any?>, val error: String?)

    // ─── Checking ─────────────────────────────────────────────

    /** body is the request JSON as plain maps and lists (numbers may be Double). */
    fun plan(body: Map<*, *>?): Plan {
        if (body == null) throw Invalid(400, "Expected JSON {\"steps\": [...]}")
        val raw = body["steps"] as? List<*> ?: throw Invalid(400, "Missing \"steps\" list")
        if (raw.isEmpty()) throw Invalid(400, "\"steps\" is empty")
        if (raw.size > MAX_STEPS) throw Invalid(400, "At most $MAX_STEPS steps per batch, got ${raw.size}")
        val finalParse = when (val p = body["parse"]) {
            null -> true
            is Boolean -> p
            else -> throw Invalid(400, "\"parse\" must be true or false")
        }

        val steps = raw.mapIndexed { i, s -> parseStep(i, s) }

        // Element IDs: own parse IDs only before the first tap or key press; batch parse IDs
        // only after a parse step with no tap or key press since.
        var actedYet = false
        var batchParseFresh = false
        steps.forEachIndexed { i, step ->
            when (step) {
                is Step.Parse -> {
                    if (!device.parseAvailable) {
                        throw Invalid(501, "Step $i: this build has no screen parser. Install the -parse APK.")
                    }
                    batchParseFresh = true
                }
                is Step.TapId -> when {
                    step.parseId == null && !batchParseFresh -> throw Invalid(400,
                        if (actedYet) "Step $i: element IDs are not allowed after a tap or key press. Put a {\"parse\":true} step before it, or tap x,y."
                        else "Step $i: tapping by id needs \"parseId\" from your parse, or a {\"parse\":true} step before it.")
                    step.parseId != null && actedYet -> throw Invalid(400,
                        "Step $i: parse ${step.parseId} may no longer match the screen after a tap or key press. Put a {\"parse\":true} step before it and leave out parseId.")
                    step.parseId != null && batchParseFresh -> throw Invalid(400,
                        "Step $i: after a {\"parse\":true} step, leave out parseId; the id refers to that parse.")
                }
                else -> {}
            }
            if (step.changesScreen) {
                actedYet = true
                batchParseFresh = false
            }
        }
        return Plan(steps, finalParse && device.parseAvailable)
    }

    private fun parseStep(i: Int, raw: Any?): Step {
        val obj = raw as? Map<*, *> ?: throw Invalid(400, "Step $i must be an object such as {\"press\":\"back\"}")
        if (obj.size != 1) throw Invalid(400, "Step $i must have exactly one key: tap, type, press, wait or parse")
        val (key, value) = obj.entries.first()
        return when (key) {
            "tap" -> {
                val t = value as? Map<*, *> ?: throw Invalid(400, "Step $i: tap needs {\"x\":..,\"y\":..} or {\"id\":..}")
                val id = intOf(t["id"])
                val x = intOf(t["x"])
                val y = intOf(t["y"])
                when {
                    id != null && (x != null || y != null) -> throw Invalid(400, "Step $i: tap takes either id or x,y, not both")
                    id != null -> {
                        val pid = t["parseId"]
                        if (pid != null && pid !is String) throw Invalid(400, "Step $i: parseId must be a string")
                        Step.TapId(pid as String?, id)
                    }
                    x != null && y != null -> Step.TapAt(x, y)
                    else -> throw Invalid(400, "Step $i: tap needs whole numbers x and y, or id")
                }
            }
            "type" -> {
                val text = value as? String ?: throw Invalid(400, "Step $i: type needs a string, such as {\"type\":\"hi\"}")
                Step.Type(text)
            }
            "press" -> {
                val k = value as? String ?: throw Invalid(400, "Step $i: press needs a key name, such as {\"press\":\"back\"}")
                Step.Press(k)
            }
            "wait" -> {
                val ms = longOf(value) ?: throw Invalid(400, "Step $i: wait needs milliseconds, such as {\"wait\":500}")
                if (ms < 0 || ms > MAX_WAIT_MS) throw Invalid(400, "Step $i: wait must be 0 to $MAX_WAIT_MS ms")
                Step.Wait(ms)
            }
            "parse" -> {
                if (value != true) throw Invalid(400, "Step $i: write the parse step as {\"parse\":true}")
                Step.Parse
            }
            else -> throw Invalid(400, "Step $i: unknown step \"$key\". Use tap, type, press, wait or parse")
        }
    }

    private fun intOf(v: Any?): Int? = longOf(v)?.takeIf { it >= Int.MIN_VALUE && it <= Int.MAX_VALUE }?.toInt()

    private fun longOf(v: Any?): Long? = when (v) {
        is Int -> v.toLong()
        is Long -> v
        is Number -> v.toDouble().takeIf { it == Math.floor(it) && !it.isInfinite() }?.toLong()
        else -> null
    }

    // ─── Running ──────────────────────────────────────────────

    fun run(plan: Plan): Result {
        val results = mutableListOf<Map<String, Any?>>()
        var batchParse: List<*>? = null   // elements of the latest parse step
        var failure: String? = null
        var lastChangedScreen = false

        for ((i, step) in plan.steps.withIndex()) {
            val out = linkedMapOf<String, Any?>("step" to i, "op" to step.op)
            var ok = true
            val blocked = if (step is Step.Wait) null else device.blockedFor(step)
            if (blocked != null) {
                out["status"] = 403
                out["error"] = blocked
                out["ok"] = false
                results.add(out)
                failure = "Step $i (${step.op}) failed: $blocked"
                break
            }
            when (step) {
                is Step.TapAt -> {
                    out["x"] = step.x; out["y"] = step.y
                    ok = device.tap(step.x, step.y)
                    if (!ok) out["error"] = device.lastFailure() ?: "Tap was not performed"
                }
                is Step.TapId -> {
                    out["id"] = step.id
                    val target: Resolved = if (step.parseId != null) {
                        out["parseId"] = step.parseId
                        device.resolve(step.parseId, step.id)
                    } else {
                        centerOf(batchParse, step.id)
                    }
                    when (target) {
                        is Resolved.At -> {
                            out["x"] = target.x; out["y"] = target.y
                            ok = device.tap(target.x, target.y)
                            if (!ok) out["error"] = device.lastFailure() ?: "Tap was not performed"
                        }
                        is Resolved.Stale -> { ok = false; out["status"] = 409; out["error"] = target.message }
                        is Resolved.Failed -> { ok = false; out["error"] = target.message }
                    }
                }
                is Step.Type -> {
                    out["text"] = step.text
                    ok = device.type(step.text)
                    if (!ok) out["error"] = device.lastFailure() ?: "No focused text field to type into"
                }
                is Step.Press -> {
                    out["key"] = step.key
                    when (device.press(step.key)) {
                        true -> {}
                        false -> { ok = false; out["error"] = device.lastFailure() ?: "Key ${step.key} was not performed" }
                        null -> { ok = false; out["error"] = "Unknown key: ${step.key}" }
                    }
                }
                is Step.Wait -> {
                    out["ms"] = step.ms
                    device.sleep(step.ms)
                }
                is Step.Parse -> {
                    if (lastChangedScreen) device.sleep(SETTLE_MS)
                    when (val p = device.parse()) {
                        is ParseOutcome.Ok -> {
                            batchParse = p.payload["elements"] as? List<*>
                            if (p.parseId != null) out["parseId"] = p.parseId
                            out["elements"] = batchParse?.size ?: 0
                        }
                        is ParseOutcome.Failed -> { ok = false; out["error"] = p.message }
                    }
                }
            }
            out["ok"] = ok
            results.add(out)
            // A wait step counts as settling, so only taps, keys and typing leave the screen unsettled.
            lastChangedScreen = step.changesScreen || step is Step.Type
            if (!ok) {
                failure = "Step $i (${step.op}) failed: ${out["error"]}"
                break
            }
        }

        val data = linkedMapOf<String, Any?>(
            "completed" to results.count { it["ok"] == true },
            "total" to plan.steps.size,
            "steps" to results
        )
        if (failure != null) data["failedStep"] = results.size - 1

        if (plan.finalParse) {
            if (lastChangedScreen) device.sleep(SETTLE_MS)
            val blocked = device.blockedFor(null)
            if (blocked != null) {
                data["parse"] = null
                data["parseError"] = blocked
                return Result(failure == null, data, failure)
            }
            when (val p = device.parse()) {
                is ParseOutcome.Ok -> data["parse"] = p.payload
                is ParseOutcome.Failed -> { data["parse"] = null; data["parseError"] = p.message }
            }
        }
        return Result(failure == null, data, failure)
    }

    private fun centerOf(elements: List<*>?, id: Int): Resolved {
        val el = elements?.firstOrNull { (it as? Map<*, *>)?.get("id")?.let { v -> intOf(v) } == id } as? Map<*, *>
            ?: return Resolved.Failed("No element $id in the last parse")
        val c = el["center"] as? List<*>
        val x = intOf(c?.getOrNull(0))
        val y = intOf(c?.getOrNull(1))
        return if (x != null && y != null) Resolved.At(x, y) else Resolved.Failed("Element $id has no center")
    }
}
