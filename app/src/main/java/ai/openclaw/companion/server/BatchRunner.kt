package ai.openclaw.companion.server

/**
 * POST /batch: the only way to act on the screen. One action or a short sequence per call.
 *
 * Every call ends with a look at the screen it left ("after", default "ui"), so a client
 * never needs a second request to see what its action did.
 *
 * Steps (one key each):
 *   {"tap":{"x":540,"y":1200}}                       tap device pixels
 *   {"tap":{"parseId":"p41","id":7}}                 tap an element of your own parse
 *   {"tap":{"id":7}}                                 tap an element of the latest parse step in this batch
 *   {"longpress":{"x":540,"y":1200,"duration":800}}  press and hold (duration optional, ms)
 *   {"swipe":{"x1":..,"y1":..,"x2":..,"y2":..,"duration":300}}
 *   {"scroll":"down"} or {"scroll":{"direction":"down","viewId":"..."}}
 *   {"type":"hi"} or {"type":{"text":"hi","viewId":"...","mode":"insert"}}
 *   {"press":"back"} or {"press":{"key":"backspace","repeat":3}}
 *   {"ui_click":{"text":"Send"}} / {"ui_click":{"viewId":"..."}} / {"ui_click":{"treeId":"u7","id":4}}
 *   {"ui_set":{"treeId":"u7","id":4,"text":"hello"}}  fill a field by its node, no keyboard
 *   {"launch":"com.android.settings"} or {"launch":{"package":..,"uri":..,"action":..,"className":..,"extras":{..}}}
 *   {"wait":500}                                     sleep, 0..5000 ms
 *   {"ui":true} or {"ui":"all"}                      read the UI tree again (ids for later ui_click / ui_set)
 *   {"parse":true}                                   parse the screen again (-parse APK)
 *
 * Options next to "steps":
 *   "after": "ui" (default) | "parse" | "screenshot" | "none"   the closing look at the screen
 *   "filter": "interactive" (default) | "all"                   for "after":"ui" and {"ui":true}
 *   "settle": true (default) | false | max ms                   wait for the screen to go quiet after actions
 *
 * Element and node IDs describe one screen. After a step that may change the screen
 * (tap, long press, swipe, scroll, key, click, launch) an ID is accepted only if a
 * {"parse":true} or {"ui":true} step comes after it. Typing and ui_set keep IDs valid.
 * The whole request is checked before anything runs; a bad request runs nothing.
 *
 * Pure Kotlin on purpose (no Android, no Gson) so it can be unit tested on the JVM.
 */
class BatchRunner(private val device: Device) {

    companion object {
        const val MAX_STEPS = 8
        const val MAX_WAIT_MS = 5000L
        const val MAX_GESTURE_MS = 10_000L
        /** Editing keys; the phone allows other keys (back, home...) at most [MAX_KEY_REPEAT] times. */
        const val MAX_REPEAT = 200
        const val MAX_KEY_REPEAT = 10
        /** Longest the runner waits for the screen to go quiet after an action, unless "settle" says otherwise. */
        const val DEFAULT_SETTLE_MAX_MS = 1000L
        val AFTER_MODES = listOf("ui", "parse", "screenshot", "none")
        val STEP_NAMES = listOf("tap", "longpress", "swipe", "scroll", "type", "press",
            "ui_click", "ui_set", "launch", "wait", "ui", "parse")
    }

    /** What /batch needs from the phone. ClawHttpServer supplies the real one. */
    interface Device {
        val parseAvailable: Boolean
        fun tap(x: Int, y: Int): Boolean
        fun longPress(x: Int, y: Int, durationMs: Long): Boolean
        fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean
        fun scroll(direction: String, viewId: String?): Boolean
        /** null means the key name is unknown. */
        fun press(key: String, repeat: Int): Boolean?
        fun type(text: String, viewId: String?, insert: Boolean): Boolean
        /** Click the visible match for [text] or [viewId] (one of them is set). */
        fun clickMatching(text: String?, viewId: String?): Outcome
        fun clickNode(treeId: String, id: Int): Outcome
        fun setNode(treeId: String, id: Int, text: String): Outcome
        fun launch(spec: Launch): Outcome
        fun sleep(ms: Long)
        /**
         * Waits until the screen stops changing, at most [maxMs]. [afterLaunch]: an app was just
         * opened, so a new window is on its way even if nothing has changed yet.
         */
        fun settle(maxMs: Long, afterLaunch: Boolean): Settled
        fun readUi(all: Boolean): Read
        fun parse(): Read
        fun screenshot(): Outcome
        /** Look up an element of a parse the client made earlier (GET /parse). */
        fun resolve(parseId: String, id: Int): Resolved
        /**
         * App access limits: an error message when [step] may not run on the app now on
         * screen, or null. [step] is null for the closing look. Waits are never checked.
         */
        fun blockedFor(step: Step?): String? = null
        /** Why the last tap, key or type returned false, if the phone said; then forgotten. */
        fun lastFailure(): String? = null
    }

    /** A finished action that has more to say than yes or no. [status] is an HTTP-like code on failure. */
    data class Outcome(
        val ok: Boolean,
        val data: Map<String, Any?> = emptyMap(),
        val error: String? = null,
        val status: Int? = null
    )

    data class Settled(val ms: Long, val quiet: Boolean)

    /** A look at the screen. id is the parseId or treeId (null if the phone keeps none). */
    sealed class Read {
        data class Ok(val id: String?, val payload: Map<String, Any?>) : Read()
        data class Failed(val message: String) : Read()
    }

    sealed class Resolved {
        data class At(val x: Int, val y: Int) : Resolved()
        /** The parse is no longer the latest one; the client must parse again. */
        data class Stale(val message: String) : Resolved()
        data class Failed(val message: String) : Resolved()
    }

    data class Launch(
        val pkg: String? = null,
        val uri: String? = null,
        val action: String? = null,
        val className: String? = null,
        val extras: Map<String, String> = emptyMap()
    )

    sealed class Step {
        abstract val op: String
        data class TapAt(val x: Int, val y: Int) : Step() { override val op = "tap" }
        /** parseId null: the latest parse step in this batch. */
        data class TapId(val parseId: String?, val id: Int) : Step() { override val op = "tap" }
        data class LongPress(val x: Int, val y: Int, val ms: Long) : Step() { override val op = "longpress" }
        data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val ms: Long) : Step() { override val op = "swipe" }
        data class Scroll(val direction: String, val viewId: String?) : Step() { override val op = "scroll" }
        data class Type(val text: String, val viewId: String? = null, val insert: Boolean = false) : Step() { override val op = "type" }
        data class Press(val key: String, val repeat: Int = 1) : Step() { override val op = "press" }
        data class ClickMatch(val text: String?, val viewId: String?) : Step() { override val op = "ui_click" }
        /** treeId null: the latest ui step in this batch. */
        data class ClickNode(val treeId: String?, val id: Int) : Step() { override val op = "ui_click" }
        data class SetNode(val treeId: String?, val id: Int, val text: String) : Step() { override val op = "ui_set" }
        data class Open(val spec: Launch) : Step() { override val op = "launch" }
        data class Wait(val ms: Long) : Step() { override val op = "wait" }
        data class Ui(val all: Boolean) : Step() { override val op = "ui" }
        object Parse : Step() { override val op = "parse" }

        /** Steps that can change the screen, so element and node IDs stop being trusted after them. */
        val changesScreen: Boolean get() = when (this) {
            is TapAt, is TapId, is LongPress, is Swipe, is Scroll, is Press, is ClickMatch, is ClickNode, is Open -> true
            else -> false
        }

        /** Steps that act on the phone (everything but waiting and looking). The screen is let settle after them. */
        val acts: Boolean get() = changesScreen || this is Type || this is SetNode
    }

    class Invalid(val code: Int, message: String) : Exception(message)

    data class Plan(
        val steps: List<Step>,
        val after: String,
        val allNodes: Boolean = false,
        val settleMaxMs: Long = DEFAULT_SETTLE_MAX_MS
    )

    data class Result(val success: Boolean, val data: Map<String, Any?>, val error: String?)

    // ─── Checking ─────────────────────────────────────────────

    /** body is the request JSON as plain maps and lists (numbers may be Double). */
    fun plan(body: Map<*, *>?): Plan {
        if (body == null) throw Invalid(400, "Expected JSON {\"steps\": [...]}")
        if (body.containsKey("parse")) throw Invalid(400,
            "\"parse\" next to \"steps\" was replaced by \"after\": use \"after\":\"parse\", \"ui\", \"screenshot\" or \"none\"")
        val raw = body["steps"] as? List<*> ?: throw Invalid(400, "Missing \"steps\" list")
        if (raw.isEmpty()) throw Invalid(400, "\"steps\" is empty")
        if (raw.size > MAX_STEPS) throw Invalid(400, "At most $MAX_STEPS steps per batch, got ${raw.size}")

        val afterError = "\"after\" must be one of ${AFTER_MODES.joinToString(", ")}"
        val after = when (val a = body["after"]) {
            null -> "ui"
            is String -> a.trim().lowercase().takeIf { it in AFTER_MODES } ?: throw Invalid(400, afterError)
            else -> throw Invalid(400, afterError)
        }
        if (after == "parse" && !device.parseAvailable) {
            throw Invalid(501, "\"after\":\"parse\" needs the -parse APK. Use \"after\":\"ui\" or \"screenshot\".")
        }
        val allNodes = when (body["filter"]) {
            null, "interactive" -> false
            "all" -> true
            else -> throw Invalid(400, "\"filter\" must be \"interactive\" or \"all\"")
        }
        val settleMaxMs = when (val s = body["settle"]) {
            null, true -> DEFAULT_SETTLE_MAX_MS
            false -> 0L
            else -> longOf(s)?.takeIf { it in 0..MAX_WAIT_MS }
                ?: throw Invalid(400, "\"settle\" must be true, false or 0 to $MAX_WAIT_MS ms")
        }

        val steps = raw.mapIndexed { i, s -> parseStep(i, s, allNodes) }

        // IDs: the client's own parse or tree only before the first step that can change the
        // screen; the batch's own parse or ui read only while nothing has changed the screen since.
        var actedYet = false
        var batchParseFresh = false
        var batchTreeFresh = false
        steps.forEachIndexed { i, step ->
            when (step) {
                is Step.Parse -> {
                    if (!device.parseAvailable) {
                        throw Invalid(501, "Step $i: this build has no screen parser. Install the -parse APK, or use {\"ui\":true}.")
                    }
                    batchParseFresh = true
                }
                is Step.Ui -> batchTreeFresh = true
                is Step.TapId -> checkId(i, "parse", "parseId", "{\"parse\":true}", step.parseId, actedYet, batchParseFresh)
                is Step.ClickNode -> checkId(i, "ui read", "treeId", "{\"ui\":true}", step.treeId, actedYet, batchTreeFresh)
                is Step.SetNode -> checkId(i, "ui read", "treeId", "{\"ui\":true}", step.treeId, actedYet, batchTreeFresh)
                else -> {}
            }
            if (step.changesScreen) {
                actedYet = true
                batchParseFresh = false
                batchTreeFresh = false
            }
        }
        return Plan(steps, after, allNodes, settleMaxMs)
    }

    private fun checkId(
        i: Int, what: String, key: String, readStep: String,
        ownId: String?, actedYet: Boolean, batchFresh: Boolean
    ) {
        when {
            ownId == null && !batchFresh -> throw Invalid(400,
                if (actedYet) "Step $i: ids are not allowed after a step that may change the screen. Put a $readStep step before it."
                else "Step $i: an id needs \"$key\" from your own $what, or a $readStep step before it.")
            ownId != null && actedYet -> throw Invalid(400,
                "Step $i: $key $ownId may no longer match the screen after a step that may change it. Put a $readStep step before it and leave out $key.")
            ownId != null && batchFresh -> throw Invalid(400,
                "Step $i: after a $readStep step, leave out $key; the id refers to that $what.")
        }
    }

    private fun parseStep(i: Int, raw: Any?, allNodes: Boolean): Step {
        val obj = raw as? Map<*, *> ?: throw Invalid(400, "Step $i must be an object such as {\"press\":\"back\"}")
        if (obj.size != 1) throw Invalid(400, "Step $i must have exactly one key: ${STEP_NAMES.joinToString(", ")}")
        val (key, value) = obj.entries.first()
        fun bad(msg: String): Nothing = throw Invalid(400, "Step $i: $msg")
        fun objOf(example: String): Map<*, *> = value as? Map<*, *> ?: bad("$key needs $example")
        fun stringOrNull(m: Map<*, *>, k: String): String? = when (val v = m[k]) {
            null -> null
            is String -> v
            else -> bad("$k must be a string")
        }
        fun duration(m: Map<*, *>, default: Long): Long {
            val d = m["duration"] ?: return default
            return longOf(d)?.takeIf { it in 1..MAX_GESTURE_MS } ?: bad("duration must be 1 to $MAX_GESTURE_MS ms")
        }
        fun point(m: Map<*, *>, xk: String, yk: String): Pair<Int, Int> {
            val x = intOf(m[xk]) ?: bad("$key needs whole numbers $xk and $yk")
            val y = intOf(m[yk]) ?: bad("$key needs whole numbers $xk and $yk")
            if (x < 0 || y < 0) bad("coordinates must be 0 or more")
            return x to y
        }

        return when (key) {
            "tap" -> {
                val t = objOf("{\"x\":..,\"y\":..} or {\"id\":..}")
                val id = intOf(t["id"])
                when {
                    id != null && (t["x"] != null || t["y"] != null) -> bad("tap takes either id or x,y, not both")
                    id != null -> Step.TapId(stringOrNull(t, "parseId"), id)
                    else -> point(t, "x", "y").let { (x, y) -> Step.TapAt(x, y) }
                }
            }
            "longpress" -> {
                val t = objOf("{\"x\":..,\"y\":..}")
                point(t, "x", "y").let { (x, y) -> Step.LongPress(x, y, duration(t, 600L)) }
            }
            "swipe" -> {
                val t = objOf("{\"x1\":..,\"y1\":..,\"x2\":..,\"y2\":..}")
                val (x1, y1) = point(t, "x1", "y1")
                val (x2, y2) = point(t, "x2", "y2")
                Step.Swipe(x1, y1, x2, y2, duration(t, 300L))
            }
            "scroll" -> {
                val (dir, viewId) = when (value) {
                    is String -> value to null
                    is Map<*, *> -> (stringOrNull(value, "direction") ?: "down") to stringOrNull(value, "viewId")
                    else -> bad("scroll needs a direction, such as {\"scroll\":\"down\"}")
                }
                val d = dir.trim().lowercase()
                if (d !in ScrollGesture.DIRECTIONS) bad("unknown scroll direction \"$dir\" (use up, down, left or right)")
                Step.Scroll(d, viewId)
            }
            "type" -> when (value) {
                is String -> Step.Type(value)
                is Map<*, *> -> {
                    val text = stringOrNull(value, "text") ?: bad("type needs \"text\"")
                    val viewId = stringOrNull(value, "viewId")
                    val insert = when (stringOrNull(value, "mode")?.lowercase()) {
                        null, "replace" -> false
                        "insert" -> true
                        else -> bad("type mode must be replace or insert")
                    }
                    if (insert && viewId != null) bad("mode insert types into the focused field; leave out viewId")
                    Step.Type(text, viewId, insert)
                }
                else -> bad("type needs a string, such as {\"type\":\"hi\"}")
            }
            "press" -> when (value) {
                is String -> Step.Press(value)
                is Map<*, *> -> {
                    val k = stringOrNull(value, "key") ?: bad("press needs \"key\"")
                    val repeat = value["repeat"]?.let { r ->
                        intOf(r)?.takeIf { it in 1..MAX_REPEAT } ?: bad("repeat must be 1 to $MAX_REPEAT")
                    } ?: 1
                    Step.Press(k, repeat)
                }
                else -> bad("press needs a key name, such as {\"press\":\"back\"}")
            }
            "ui_click" -> {
                val t = objOf("{\"text\":..}, {\"viewId\":..} or {\"treeId\":..,\"id\":..}")
                val text = stringOrNull(t, "text")
                val viewId = stringOrNull(t, "viewId")
                val id = t["id"]?.let { intOf(it) ?: bad("id must be a whole number") }
                if (listOfNotNull(text, viewId, id).size != 1) bad("ui_click takes exactly one of text, viewId or id")
                if (id != null) Step.ClickNode(stringOrNull(t, "treeId"), id)
                else {
                    if (t["treeId"] != null) bad("treeId goes with id")
                    Step.ClickMatch(text, viewId)
                }
            }
            "ui_set" -> {
                val t = objOf("{\"treeId\":..,\"id\":..,\"text\":..}")
                val id = intOf(t["id"]) ?: bad("ui_set needs the node's id")
                val text = stringOrNull(t, "text") ?: bad("ui_set needs \"text\" (an empty string clears the field)")
                Step.SetNode(stringOrNull(t, "treeId"), id, text)
            }
            "launch" -> when (value) {
                is String -> {
                    val v = value.trim()
                    if (v.isEmpty()) bad("launch needs a package name or a URI")
                    Step.Open(if (v.contains(':')) Launch(uri = v) else Launch(pkg = v))
                }
                is Map<*, *> -> {
                    val extras = when (val e = value["extras"]) {
                        null -> emptyMap()
                        is Map<*, *> -> e.entries.associate { (k, v) ->
                            (k as? String ?: bad("extras keys must be strings")) to (v?.toString() ?: "")
                        }
                        else -> bad("extras must be an object")
                    }
                    val spec = Launch(
                        pkg = stringOrNull(value, "package"),
                        uri = stringOrNull(value, "uri"),
                        action = stringOrNull(value, "action"),
                        className = stringOrNull(value, "className"),
                        extras = extras
                    )
                    if (spec.pkg == null && spec.uri == null && spec.action == null) bad("launch needs package, uri or action")
                    if (spec.className != null && spec.pkg == null) bad("launch needs package with className")
                    Step.Open(spec)
                }
                else -> bad("launch needs a package name, a URI or {\"package\":..}")
            }
            "wait" -> {
                val ms = longOf(value) ?: bad("wait needs milliseconds, such as {\"wait\":500}")
                if (ms < 0 || ms > MAX_WAIT_MS) bad("wait must be 0 to $MAX_WAIT_MS ms")
                Step.Wait(ms)
            }
            "ui" -> when (value) {
                true -> Step.Ui(allNodes)
                "all" -> Step.Ui(true)
                "interactive" -> Step.Ui(false)
                else -> bad("write the ui step as {\"ui\":true}, {\"ui\":\"interactive\"} or {\"ui\":\"all\"}")
            }
            "parse" -> {
                if (value != true) bad("write the parse step as {\"parse\":true}")
                Step.Parse
            }
            else -> bad("unknown step \"$key\". Use ${STEP_NAMES.joinToString(", ")}")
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
        val results = mutableListOf<MutableMap<String, Any?>>()
        var batchParse: List<*>? = null   // elements of the latest parse step
        var batchTreeId = ""              // treeId of the latest ui step
        var failure: String? = null
        var unsettled: MutableMap<String, Any?>? = null   // result of an action the screen hasn't settled after
        var unsettledLaunch = false

        fun settleIfNeeded() {
            val out = unsettled ?: return
            unsettled = null
            if (plan.settleMaxMs <= 0) return
            val s = device.settle(plan.settleMaxMs, unsettledLaunch)
            out["settledMs"] = s.ms
            if (!s.quiet) out["stillChanging"] = true
        }

        for ((i, step) in plan.steps.withIndex()) {
            // A wait step counts as settling; anything else waits for the screen first.
            if (step is Step.Wait) unsettled = null else settleIfNeeded()

            val out = linkedMapOf<String, Any?>("step" to i, "op" to step.op)
            val blocked = if (step is Step.Wait) null else device.blockedFor(step)
            if (blocked != null) {
                out["status"] = 403
                out["error"] = blocked
                out["ok"] = false
                results.add(out)
                failure = "Step $i (${step.op}) failed: $blocked"
                break
            }
            var ok = true
            fun failed(fallback: String) { ok = false; out["error"] = device.lastFailure() ?: fallback }
            fun take(o: Outcome) {
                out.putAll(o.data)
                if (!o.ok) {
                    ok = false
                    out["error"] = o.error ?: device.lastFailure() ?: "The action was not performed"
                    o.status?.let { out["status"] = it }
                }
            }
            when (step) {
                is Step.TapAt -> {
                    out["x"] = step.x; out["y"] = step.y
                    if (!device.tap(step.x, step.y)) failed("Tap was not performed")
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
                            if (!device.tap(target.x, target.y)) failed("Tap was not performed")
                        }
                        is Resolved.Stale -> { ok = false; out["status"] = 409; out["error"] = target.message }
                        is Resolved.Failed -> { ok = false; out["error"] = target.message }
                    }
                }
                is Step.LongPress -> {
                    out["x"] = step.x; out["y"] = step.y; out["duration"] = step.ms
                    if (!device.longPress(step.x, step.y, step.ms)) failed("Long press was not performed")
                }
                is Step.Swipe -> {
                    out["from"] = listOf(step.x1, step.y1); out["to"] = listOf(step.x2, step.y2); out["duration"] = step.ms
                    if (!device.swipe(step.x1, step.y1, step.x2, step.y2, step.ms)) failed("Swipe was not performed")
                }
                is Step.Scroll -> {
                    out["direction"] = step.direction
                    step.viewId?.let { out["viewId"] = it }
                    if (!device.scroll(step.direction, step.viewId)) failed("Scroll was not performed")
                }
                is Step.Type -> {
                    out["text"] = step.text
                    step.viewId?.let { out["viewId"] = it }
                    if (step.insert) out["mode"] = "insert"
                    if (!device.type(step.text, step.viewId, step.insert)) failed("No focused text field to type into")
                }
                is Step.Press -> {
                    out["key"] = step.key
                    if (step.repeat != 1) out["repeat"] = step.repeat
                    when (device.press(step.key, step.repeat)) {
                        true -> {}
                        false -> failed("Key ${step.key} was not performed")
                        null -> { ok = false; out["error"] = "Unknown key: ${step.key}" }
                    }
                }
                is Step.ClickMatch -> {
                    step.text?.let { out["text"] = it }
                    step.viewId?.let { out["viewId"] = it }
                    take(device.clickMatching(step.text, step.viewId))
                }
                is Step.ClickNode -> {
                    val treeId = step.treeId ?: batchTreeId
                    out["treeId"] = treeId; out["id"] = step.id
                    take(device.clickNode(treeId, step.id))
                }
                is Step.SetNode -> {
                    val treeId = step.treeId ?: batchTreeId
                    out["treeId"] = treeId; out["id"] = step.id
                    take(device.setNode(treeId, step.id, step.text))
                }
                is Step.Open -> take(device.launch(step.spec))
                is Step.Wait -> {
                    out["ms"] = step.ms
                    device.sleep(step.ms)
                }
                is Step.Ui -> when (val r = device.readUi(step.all)) {
                    is Read.Ok -> {
                        batchTreeId = r.id ?: ""
                        out["treeId"] = r.id
                        out["ui"] = r.payload
                    }
                    is Read.Failed -> { ok = false; out["error"] = r.message }
                }
                is Step.Parse -> when (val p = device.parse()) {
                    is Read.Ok -> {
                        batchParse = p.payload["elements"] as? List<*>
                        if (p.id != null) out["parseId"] = p.id
                        out["elements"] = batchParse?.size ?: 0
                    }
                    is Read.Failed -> { ok = false; out["error"] = p.message }
                }
            }
            out["ok"] = ok
            results.add(out)
            // Settle after an action that ran; a failed one changed nothing worth waiting for.
            if (step.acts && ok) { unsettled = out; unsettledLaunch = step is Step.Open }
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

        // Settle after the last action too, also with "after":"none", so the next request
        // never reads a screen that is still changing.
        settleIfNeeded()
        if (plan.after != "none") {
            // The look at the end shows the screen the batch left, also after a failed step.
            data["after"] = plan.after
            val blocked = device.blockedFor(null)
            if (blocked != null) {
                data[plan.after] = null
                data["afterError"] = blocked
                return Result(failure == null, data, failure)
            }
            when (plan.after) {
                "ui" -> when (val r = device.readUi(plan.allNodes)) {
                    is Read.Ok -> data["ui"] = r.payload
                    is Read.Failed -> { data["ui"] = null; data["afterError"] = r.message }
                }
                "parse" -> when (val r = device.parse()) {
                    is Read.Ok -> data["parse"] = r.payload
                    is Read.Failed -> { data["parse"] = null; data["afterError"] = r.message }
                }
                "screenshot" -> {
                    val s = device.screenshot()
                    if (s.ok) data["screenshot"] = s.data
                    else { data["screenshot"] = null; data["afterError"] = s.error ?: "Screenshot failed" }
                }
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
