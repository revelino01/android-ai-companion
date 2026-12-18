package ai.openclaw.companion.agent.store

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.Writer
import java.time.Clock
import java.time.Instant

/**
 * runs.db. Debugging and later fine-tuning data; never fed to the model.
 * Times are epoch milliseconds (UTC). Schema in [SCHEMA_V1] and docs/agent-storage.md.
 */
class SqliteRunLog(
    private val db: SqlDriver,
    /** Claw Companion's version, stored with each run. */
    private val harnessVersion: String? = null,
    /** false stores only the prompt's sha256, not its text (smaller file, but no training export). */
    private val keepPromptText: Boolean = true,
    private val clock: Clock = Clock.systemUTC()
) : RunLog {

    init {
        migrate()
    }

    private fun migrate() {
        val v = db.userVersion
        require(v <= SCHEMA_VERSION) { "runs.db is schema $v, newer than this app ($SCHEMA_VERSION)" }
        if (v < 1) {
            db.transaction {
                SCHEMA_V1.forEach { db.execute(it) }
                db.userVersion = 1
            }
        }
        db.execute("PRAGMA foreign_keys = ON")
    }

    private fun now() = clock.millis()

    override fun snapshotTo(target: java.io.File) = db.snapshotTo(target)

    override fun startRun(prompt: String, appPackage: String?, model: String?, notes: List<String>): Long {
        require(prompt.isNotBlank()) { "A run needs a prompt" }
        return db.insert(
            "INSERT INTO runs(prompt, status, app_start, started_at, model, harness_version, notes_json) VALUES (?,?,?,?,?,?,?)",
            listOf(prompt, RunStatus.RUNNING.wire, appPackage, now(), model, harnessVersion, jsonList(notes))
        )
    }

    override fun logStep(runId: Long, step: StepRecord): Long {
        require(step.step >= 1) { "Step numbers start at 1" }
        val run = run(runId) ?: throw IllegalArgumentException("No run $runId")
        require(run.status == RunStatus.RUNNING) { "Run $runId already ended (${run.status.wire})" }
        return db.insert(
            """INSERT INTO steps(run_id, step, started_at, ended_at, app_before, app_after, prompt_sha256,
               prompt_text, model_output, action_json, parse_error, result_json, ok, verified, error,
               model_ms, tokens_in, tokens_out) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            listOf(
                runId, step.step.toLong(), step.startedAt.toEpochMilli(), step.endedAt?.toEpochMilli(),
                step.appBefore, step.appAfter, step.promptSha256,
                if (keepPromptText) step.promptText else null,
                step.modelOutput, step.actionJson, step.parseError, step.resultJson,
                bool(step.ok), step.verified?.let { bool(it) }, step.error,
                step.modelMs, step.tokensIn?.toLong(), step.tokensOut?.toLong()
            )
        )
    }

    override fun finishRun(runId: Long, status: RunStatus, reason: String, appPackage: String?, screen: String?): RunRecord {
        require(status.isFinal) { "finishRun needs a final status, not running" }
        db.transaction {
            val run = run(runId) ?: throw IllegalArgumentException("No run $runId")
            require(run.status == RunStatus.RUNNING) { "Run $runId already ended (${run.status.wire})" }
            db.execute(
                """UPDATE runs SET status = ?, reason = ?, app_end = ?, screen_end = ?, ended_at = ?,
                   step_count = (SELECT COUNT(*) FROM steps WHERE run_id = ?) WHERE id = ?""",
                listOf(status.wire, oneLine(reason, 500), appPackage, screen, now(), runId, runId)
            )
        }
        return run(runId)!!
    }

    override fun run(id: Long): RunRecord? =
        db.query("SELECT * FROM runs WHERE id = ?", listOf(id)).firstOrNull()?.let(::toRun)

    override fun steps(runId: Long): List<StepRecord> =
        db.query("SELECT * FROM steps WHERE run_id = ? ORDER BY step", listOf(runId)).map(::toStep)

    override fun recentRuns(limit: Int): List<RunRecord> =
        db.query("SELECT * FROM runs ORDER BY id DESC LIMIT ?", listOf(limit.coerceIn(1, 1000).toLong())).map(::toRun)

    override fun rate(runId: Long, rating: Int?) {
        require(rating == null || rating == 1 || rating == -1) { "Rating is 1, -1 or null" }
        requireNotNull(run(runId)) { "No run $runId" }
        db.execute("UPDATE runs SET rating = ? WHERE id = ?", listOf(rating?.toLong(), runId))
    }

    override fun closeUnfinished(reason: String): Int = db.transaction {
        val ids = db.query("SELECT id FROM runs WHERE status = ?", listOf(RunStatus.RUNNING.wire)).map { it["id"] as Long }
        for (id in ids) {
            db.execute(
                """UPDATE runs SET status = ?, reason = ?, ended_at = ?,
                   step_count = (SELECT COUNT(*) FROM steps WHERE run_id = ?) WHERE id = ?""",
                listOf(RunStatus.STOPPED.wire, reason, now(), id, id)
            )
        }
        ids.size
    }

    override fun trainingExamples(filter: TrainingFilter): List<TrainingExample> {
        val where = mutableListOf("prompt_text IS NOT NULL", "(rating IS NULL OR rating >= 0)")
        val args = mutableListOf<Any?>()
        if (filter.runStatuses.isNotEmpty()) {
            where += "run_status IN (" + filter.runStatuses.joinToString(",") { "?" } + ")"
            args.addAll(filter.runStatuses.map { it.wire })
        }
        if (filter.onlyOk) where += "ok = 1"
        where += if (filter.onlyVerified) "verified = 1" else "(verified IS NULL OR verified = 1)"
        if (filter.minRating != null) {
            where += "rating >= ?"
            args += filter.minRating.toLong()
        }
        return db.query(
            "SELECT * FROM training_steps WHERE " + where.joinToString(" AND ") + " ORDER BY run_id, step",
            args
        ).map { r ->
            TrainingExample(
                runId = r["run_id"] as Long,
                step = (r["step"] as Long).toInt(),
                task = r["task"] as String,
                prompt = r["prompt_text"] as String,
                completion = r["model_output"] as String,
                actionJson = r["action_json"] as String?,
                verified = (r["verified"] as Long?)?.let { it == 1L },
                runStatus = RunStatus.fromWire(r["run_status"] as String),
                rating = (r["rating"] as Long?)?.toInt()
            )
        }
    }

    override fun close() = db.close()

    // ---- rows ----

    private fun toRun(r: Map<String, Any?>) = RunRecord(
        id = r["id"] as Long,
        prompt = r["prompt"] as String,
        status = RunStatus.fromWire(r["status"] as String),
        reason = r["reason"] as String?,
        appStart = r["app_start"] as String?,
        appEnd = r["app_end"] as String?,
        screenEnd = r["screen_end"] as String?,
        startedAt = Instant.ofEpochMilli(r["started_at"] as Long),
        endedAt = (r["ended_at"] as Long?)?.let { Instant.ofEpochMilli(it) },
        stepCount = (r["step_count"] as Long).toInt(),
        model = r["model"] as String?,
        harnessVersion = r["harness_version"] as String?,
        notes = parseList(r["notes_json"] as String?),
        rating = (r["rating"] as Long?)?.toInt()
    )

    private fun toStep(r: Map<String, Any?>) = StepRecord(
        id = r["id"] as Long,
        step = (r["step"] as Long).toInt(),
        startedAt = Instant.ofEpochMilli(r["started_at"] as Long),
        endedAt = (r["ended_at"] as Long?)?.let { Instant.ofEpochMilli(it) },
        appBefore = r["app_before"] as String?,
        appAfter = r["app_after"] as String?,
        promptSha256 = r["prompt_sha256"] as String,
        promptText = r["prompt_text"] as String?,
        modelOutput = r["model_output"] as String,
        actionJson = r["action_json"] as String?,
        parseError = r["parse_error"] as String?,
        resultJson = r["result_json"] as String?,
        ok = r["ok"] as Long == 1L,
        verified = (r["verified"] as Long?)?.let { it == 1L },
        error = r["error"] as String?,
        modelMs = r["model_ms"] as Long?,
        tokensIn = (r["tokens_in"] as Long?)?.toInt(),
        tokensOut = (r["tokens_out"] as Long?)?.toInt()
    )

    companion object {
        const val SCHEMA_VERSION = 1

        val SCHEMA_V1 = listOf(
            """CREATE TABLE runs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                prompt TEXT NOT NULL,
                status TEXT NOT NULL CHECK (status IN ('running','done','failed','needs_input','stopped')),
                reason TEXT,
                app_start TEXT,
                app_end TEXT,
                screen_end TEXT,
                started_at INTEGER NOT NULL,
                ended_at INTEGER,
                step_count INTEGER NOT NULL DEFAULT 0,
                model TEXT,
                harness_version TEXT,
                notes_json TEXT NOT NULL DEFAULT '[]',
                rating INTEGER CHECK (rating IN (-1, 1))
            )""",
            """CREATE TABLE steps (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                run_id INTEGER NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
                step INTEGER NOT NULL CHECK (step >= 1),
                started_at INTEGER NOT NULL,
                ended_at INTEGER,
                app_before TEXT,
                app_after TEXT,
                prompt_sha256 TEXT NOT NULL,
                prompt_text TEXT,
                model_output TEXT NOT NULL,
                action_json TEXT,
                parse_error TEXT,
                result_json TEXT,
                ok INTEGER NOT NULL CHECK (ok IN (0, 1)),
                verified INTEGER CHECK (verified IN (0, 1)),
                error TEXT,
                model_ms INTEGER,
                tokens_in INTEGER,
                tokens_out INTEGER,
                UNIQUE (run_id, step)
            )""",
            "CREATE INDEX steps_by_run ON steps(run_id)",
            "CREATE INDEX steps_by_prompt ON steps(prompt_sha256)",
            """CREATE VIEW training_steps AS
               SELECT r.id AS run_id, r.prompt AS task, r.status AS run_status, r.rating AS rating,
                      r.model AS model, s.step AS step, s.prompt_sha256 AS prompt_sha256,
                      s.prompt_text AS prompt_text, s.model_output AS model_output,
                      s.action_json AS action_json, s.ok AS ok, s.verified AS verified,
                      s.app_before AS app_before, s.app_after AS app_after
               FROM steps s JOIN runs r ON r.id = s.run_id
               WHERE r.status <> 'running'"""
        )

        private val gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()

        private fun bool(b: Boolean) = if (b) 1L else 0L

        private fun jsonList(items: List<String>) = gson.toJson(JsonArray().also { a -> items.forEach { a.add(it) } })

        private fun parseList(json: String?): List<String> =
            if (json.isNullOrBlank()) emptyList()
            else JsonParser.parseString(json).asJsonArray.map { it.asString }

        /**
         * One JSON object per line, chat format for supervised fine-tuning:
         * {"messages":[{"role":"user","content":<prompt>},{"role":"assistant","content":<raw output>}],
         *  "meta":{"run_id":..,"step":..,"task":..,"action":..,"verified":..,"run_status":..,"rating":..}}
         * Returns how many lines were written.
         */
        fun writeJsonl(examples: List<TrainingExample>, out: Writer): Int {
            for (e in examples) {
                val o = JsonObject()
                val msgs = JsonArray()
                msgs.add(JsonObject().apply { addProperty("role", "user"); addProperty("content", e.prompt) })
                msgs.add(JsonObject().apply { addProperty("role", "assistant"); addProperty("content", e.completion) })
                o.add("messages", msgs)
                val meta = JsonObject()
                meta.addProperty("run_id", e.runId)
                meta.addProperty("step", e.step)
                meta.addProperty("task", e.task)
                meta.add("action", e.actionJson?.let { runCatching { JsonParser.parseString(it) }.getOrNull() })
                meta.addProperty("verified", e.verified)
                meta.addProperty("run_status", e.runStatus.wire)
                meta.addProperty("rating", e.rating)
                o.add("meta", meta)
                out.write(gson.toJson(o))
                out.write("\n")
            }
            out.flush()
            return examples.size
        }
    }
}
