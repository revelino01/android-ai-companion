package ai.openclaw.companion.agent.store

import java.io.Closeable
import java.io.File
import java.time.Instant
import java.time.LocalDate

/*
 * Storage for the on-device agent: per-app notes, the last-state file and the run log.
 *
 * Everything lives under one folder (see AgentPaths) that you can edit with a file manager or
 * `adb push`. The agent loop codes against the three interfaces below; the file and SQLite
 * implementations in this package are plain Kotlin so they run in JVM unit tests.
 *
 * Formats are written down in docs/agent-storage.md.
 */

/** How a run ended, or that it is still going. `running` only ever appears in runs.db. */
enum class RunStatus(val wire: String) {
    RUNNING("running"),
    DONE("done"),
    FAILED("failed"),
    NEEDS_INPUT("needs_input"),
    /** Stopped by you (the Stop button) or the app closed mid-run. */
    STOPPED("stopped");

    val isFinal: Boolean get() = this != RUNNING

    companion object {
        fun fromWire(value: String): RunStatus =
            entries.firstOrNull { it.wire == value }
                ?: throw IllegalArgumentException("Unknown run status '$value'")
    }
}

// ---------------------------------------------------------------------------------------------
// Notes
// ---------------------------------------------------------------------------------------------

/**
 * Markdown notes: one per app, picked by the exact package name Claw reports, plus skills that
 * any app can use. They live in agent/notes/ or a shared folder you pick (see NotesLocation).
 */
interface AppNotes {
    /** The shared note (_system.md): back, home, recents, search, common dialogs. */
    fun system(): AppNote?

    /** The note for this exact package, or null if there is none. */
    fun forPackage(packageName: String): AppNote?

    /**
     * Adds "- YYYY-MM-DD: text" to the note's Learned section for you to review.
     * Creates a stub note if the app has none. Text is cut to one line; an exact repeat
     * of a line already there is not added again. Pass [AppNotes.SYSTEM] for _system.md.
     */
    fun appendLearned(packageName: String, text: String): AppNote

    /** Package names that have a note (without _system). */
    fun packages(): List<String>

    /** Skill notes (skill-<name>.md): not tied to an app, picked by their use_when words. */
    fun skills(): List<AppNote> = emptyList()

    companion object {
        const val SYSTEM = "_system"
    }
}

data class NoteSection(val title: String, val body: String)

data class LearnedLine(val date: LocalDate?, val text: String)

// ---------------------------------------------------------------------------------------------
// Last state
// ---------------------------------------------------------------------------------------------

/** The hand-off written when a run ends, instead of a chat reply: agent/state/last.json. */
data class LastState(
    val task: String,
    val status: RunStatus,
    /** One line: why it ended this way. */
    val reason: String,
    val appPackage: String? = null,
    val appLabel: String? = null,
    /** Screen name in the note's words, e.g. "Wi-Fi", when the agent knows it. */
    val screen: String? = null,
    /** Key visible labels, most useful first. Capped at 30 labels of 80 characters. */
    val labels: List<String> = emptyList(),
    val steps: Int = 0,
    /** File name next to last.json ("last.jpg"), or null when no screenshot was kept. */
    val screenshot: String? = null,
    val at: Instant,
    val runId: Long? = null
)

interface LastStateStore {
    fun read(): LastState?

    /**
     * Replaces last.json. With [screenshotJpeg] it also writes last.jpg and sets `screenshot`;
     * without it any old last.jpg is removed so it can't be mistaken for this state.
     * [LastState.status] must be final (not running). Returns what was written.
     */
    fun write(state: LastState, screenshotJpeg: ByteArray? = null): LastState

    /** last.jpg if the current state has one. */
    fun screenshotFile(): File?

    fun clear()
}

// ---------------------------------------------------------------------------------------------
// Run log
// ---------------------------------------------------------------------------------------------

/** A run: one prompt from start to finish. */
data class RunRecord(
    val id: Long,
    val prompt: String,
    val status: RunStatus,
    val reason: String?,
    val appStart: String?,
    val appEnd: String?,
    val screenEnd: String?,
    val startedAt: Instant,
    val endedAt: Instant?,
    val stepCount: Int,
    val model: String?,
    val harnessVersion: String?,
    /** Notes the run was given, as "package@sha256-prefix". */
    val notes: List<String>,
    /** Your mark for training: 1 good, -1 bad, null not rated. */
    val rating: Int?
)

/**
 * One model turn: what the model saw, what it said, what the harness did with it.
 * Logged for debugging and as fine-tuning data. Never fed back to the model.
 */
data class StepRecord(
    val step: Int,
    val startedAt: Instant,
    val endedAt: Instant? = null,
    /** Package on screen when the model was asked. */
    val appBefore: String? = null,
    /** Package on screen after the action. */
    val appAfter: String? = null,
    /** sha256 of the exact prompt text; see [StepRecord.hashPrompt]. */
    val promptSha256: String,
    /** The exact prompt the model got. Null when the run log was opened with keepPromptText=false. */
    val promptText: String? = null,
    /** The model's raw output, unedited. */
    val modelOutput: String,
    /** The action the harness parsed from the output, as JSON. Null when it couldn't parse one. */
    val actionJson: String? = null,
    val parseError: String? = null,
    /** What the Claw API answered, as JSON. */
    val resultJson: String? = null,
    /** The action ran without an error. */
    val ok: Boolean,
    /** The harness checked the screen afterwards: true it changed as expected, false it didn't, null not checked. */
    val verified: Boolean? = null,
    val error: String? = null,
    val modelMs: Long? = null,
    val tokensIn: Int? = null,
    val tokensOut: Int? = null,
    /** Set when read back. */
    val id: Long? = null
) {
    companion object {
        fun hashPrompt(prompt: String): String = sha256Hex(prompt)
    }
}

/** What to export as training examples. */
data class TrainingFilter(
    val runStatuses: Set<RunStatus> = setOf(RunStatus.DONE),
    val onlyOk: Boolean = true,
    /** true: only steps the harness verified; false: verified or not checked, never failed checks. */
    val onlyVerified: Boolean = false,
    /** Skip runs you rated below this (null: ratings don't matter, but -1 runs are always left out). */
    val minRating: Int? = null
)

/** A prompt and the model's answer to it, ready for supervised fine-tuning. */
data class TrainingExample(
    val runId: Long,
    val step: Int,
    val task: String,
    val prompt: String,
    val completion: String,
    val actionJson: String?,
    val verified: Boolean?,
    val runStatus: RunStatus,
    val rating: Int?
)

interface RunLog : Closeable {
    /** Starts a run with status running and returns its id. */
    fun startRun(
        prompt: String,
        appPackage: String? = null,
        model: String? = null,
        notes: List<String> = emptyList()
    ): Long

    /** Logs one step. Step numbers start at 1 and are unique within a run. Returns the step row id. */
    fun logStep(runId: Long, step: StepRecord): Long

    /** Ends a run. [status] must be final. step_count is counted from the logged steps. */
    fun finishRun(
        runId: Long,
        status: RunStatus,
        reason: String,
        appPackage: String? = null,
        screen: String? = null
    ): RunRecord

    fun run(id: Long): RunRecord?
    fun steps(runId: Long): List<StepRecord>
    fun recentRuns(limit: Int = 20): List<RunRecord>

    /** Your mark for training: 1, -1 or null to clear. */
    fun rate(runId: Long, rating: Int?)

    /** Marks runs still "running" (the app died mid-run) as stopped. Returns how many. */
    fun closeUnfinished(reason: String = "The app closed before the run finished"): Int

    fun trainingExamples(filter: TrainingFilter = TrainingFilter()): List<TrainingExample>

    /** Writes a consistent copy of the log to [target] (see [SqlDriver.snapshotTo]). */
    fun snapshotTo(target: java.io.File): Unit = throw UnsupportedOperationException("This run log can't be copied")
}
