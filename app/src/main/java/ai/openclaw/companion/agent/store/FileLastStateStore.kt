package ai.openclaw.companion.agent.store

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.time.Instant

/**
 * agent/state/last.json (+ last.jpg). Format 1:
 *
 *     {
 *       "format": 1,
 *       "task": "Open Wi-Fi settings",
 *       "status": "done",                 // done | failed | needs_input | stopped
 *       "reason": "Wi-Fi page is open",
 *       "app": {"package": "com.android.settings", "label": "Settings"},
 *       "screen": "Wi-Fi",
 *       "labels": ["Wi-Fi", "Use Wi-Fi", "Saved networks"],
 *       "steps": 3,
 *       "screenshot": "last.jpg",         // or null
 *       "at": "2026-12-17T14:30:00Z",
 *       "run_id": 12
 *     }
 */
class FileLastStateStore(private val json: File, private val jpg: File) : LastStateStore {

    constructor(paths: AgentPaths) : this(paths.lastJson, paths.lastJpg)

    private val lock = Any()

    override fun read(): LastState? = synchronized(lock) {
        if (!json.isFile) return null
        decode(json.readText())
    }

    override fun write(state: LastState, screenshotJpeg: ByteArray?): LastState = synchronized(lock) {
        require(state.status.isFinal) { "last.json is written when a run ends, not while it runs" }
        val clean = state.copy(
            task = oneLine(state.task, MAX_TASK),
            reason = oneLine(state.reason, MAX_REASON),
            labels = state.labels.map { oneLine(it, MAX_LABEL) }.filter { it.isNotEmpty() }.distinct().take(MAX_LABELS),
            steps = state.steps.coerceAtLeast(0),
            screenshot = if (screenshotJpeg != null) jpg.name else null
        )
        if (screenshotJpeg != null) writeAtomically(jpg, screenshotJpeg) else jpg.delete()
        writeAtomically(json, encode(clean).toByteArray(Charsets.UTF_8))
        clean
    }

    override fun screenshotFile(): File? = read()?.screenshot?.let { File(json.parentFile, it) }?.takeIf { it.isFile }

    override fun clear() = synchronized(lock) {
        json.delete()
        jpg.delete()
        Unit
    }

    companion object {
        const val FORMAT = 1
        const val MAX_TASK = 500
        const val MAX_REASON = 200
        const val MAX_LABEL = 80
        const val MAX_LABELS = 30

        private val gson = GsonBuilder().disableHtmlEscaping().serializeNulls().setPrettyPrinting().create()

        fun encode(s: LastState): String {
            val o = JsonObject()
            o.addProperty("format", FORMAT)
            o.addProperty("task", s.task)
            o.addProperty("status", s.status.wire)
            o.addProperty("reason", s.reason)
            if (s.appPackage == null && s.appLabel == null) {
                o.add("app", null)
            } else {
                val app = JsonObject()
                app.addProperty("package", s.appPackage)
                app.addProperty("label", s.appLabel)
                o.add("app", app)
            }
            o.addProperty("screen", s.screen)
            o.add("labels", JsonArray().also { a -> s.labels.forEach { a.add(it) } })
            o.addProperty("steps", s.steps)
            o.addProperty("screenshot", s.screenshot)
            o.addProperty("at", s.at.toString())
            o.addProperty("run_id", s.runId)
            return gson.toJson(o) + "\n"
        }

        fun decode(text: String): LastState {
            val o = JsonParser.parseString(text).asJsonObject
            fun str(obj: JsonObject?, key: String): String? =
                obj?.get(key)?.takeIf { !it.isJsonNull }?.asString
            val format = o.get("format")?.takeIf { !it.isJsonNull }?.asInt ?: FORMAT
            require(format <= FORMAT) { "last.json format $format is newer than this app ($FORMAT)" }
            val app = o.get("app")?.takeIf { it.isJsonObject }?.asJsonObject
            return LastState(
                task = str(o, "task") ?: "",
                status = RunStatus.fromWire(str(o, "status") ?: throw IllegalArgumentException("last.json has no status")),
                reason = str(o, "reason") ?: "",
                appPackage = str(app, "package"),
                appLabel = str(app, "label"),
                screen = str(o, "screen"),
                labels = o.get("labels")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.filter { !it.isJsonNull }?.map { it.asString } ?: emptyList(),
                steps = o.get("steps")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                screenshot = str(o, "screenshot"),
                at = str(o, "at")?.let { Instant.parse(it) } ?: Instant.EPOCH,
                runId = o.get("run_id")?.takeIf { !it.isJsonNull }?.asLong
            )
        }
    }
}
