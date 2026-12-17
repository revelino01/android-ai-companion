package ai.openclaw.companion.agent.android

import ai.openclaw.companion.agent.AgentLoop
import ai.openclaw.companion.agent.AgentUi
import ai.openclaw.companion.agent.llm.LlamaEngine
import ai.openclaw.companion.agent.store.AgentStorage
import ai.openclaw.companion.agent.store.LastState
import ai.openclaw.companion.agent.store.RunStatus
import android.content.Context
import android.util.Log
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.TimeUnit

/**
 * Runs one agent task at a time, on its own thread, for the floating panel and for the
 * HTTP API alike. Loads the model on the first task and frees it after 10 idle minutes.
 */
object AgentController {

    private const val TAG = "AgentController"
    private const val IDLE_UNLOAD_MIN = 10L
    private const val CONFIRM_TIMEOUT_S = 120L

    enum class Phase(val wire: String) { IDLE("idle"), LOADING("loading"), RUNNING("running"), CONFIRM("confirm") }

    data class Status(
        val phase: Phase,
        /** One line for the panel: "tapping Display, step 3". */
        val text: String,
        val task: String? = null,
        /** The question waiting for a yes or no, in [Phase.CONFIRM]. */
        val question: String? = null,
        /** How the last task ended. */
        val last: LastState? = null
    ) {
        val busy: Boolean get() = phase != Phase.IDLE
    }

    fun interface Listener { fun onStatus(status: Status) }

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "agent").apply { isDaemon = true } }
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "agent-idle").apply { isDaemon = true } }
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val answers = SynchronousQueue<Boolean>()

    @Volatile var status = Status(Phase.IDLE, "Ready")
        private set
    @Volatile private var loop: AgentLoop? = null
    @Volatile private var stopRequested = false
    private var engine: LlamaEngine? = null
    private var storage: AgentStorage? = null
    private var unload: ScheduledFuture<*>? = null

    fun addListener(l: Listener) { listeners += l; l.onStatus(status) }
    fun removeListener(l: Listener) { listeners -= l }

    private fun publish(s: Status) {
        status = s
        listeners.forEach { try { it.onStatus(s) } catch (e: Exception) { Log.w(TAG, "listener", e) } }
    }

    /** The storage (notes, last.json, runs.db), opened once. */
    @Synchronized
    fun storage(context: Context): AgentStorage =
        storage ?: AgentStorage.open(context.applicationContext).also { storage = it }

    /** Starts [task]. False when a task is already running. */
    @Synchronized
    fun start(context: Context, task: String): Boolean {
        if (status.busy || task.isBlank()) return false
        val app = context.applicationContext
        stopRequested = false
        unload?.cancel(false)
        publish(Status(Phase.LOADING, "Starting", task.trim(), last = status.last))
        worker.execute { runTask(app, task.trim()) }
        return true
    }

    /** Stops the running task (or the model load) as soon as it can. */
    fun stop() {
        stopRequested = true
        loop?.stop()
        engine?.stop()
        answers.offer(false)
    }

    /** Answers the waiting question. */
    fun answer(yes: Boolean): Boolean = status.phase == Phase.CONFIRM && answers.offer(yes)

    private fun runTask(context: Context, task: String) {
        val settings = AgentSettings.load(context)
        val store = try { storage(context) } catch (e: Exception) {
            Log.w(TAG, "storage", e)
            null
        }
        val model = try {
            loadModel(context, settings, task)
        } catch (e: Exception) {
            val state = LastState(task, RunStatus.FAILED, e.message ?: "The model didn't load", at = Instant.now())
            try { store?.lastState?.write(state) } catch (_: Exception) {}
            publish(Status(Phase.IDLE, "Failed: ${state.reason}", task, last = state))
            return
        }
        val ui = object : AgentUi {
            override fun status(text: String) {
                if (status.phase != Phase.CONFIRM) publish(Status(Phase.RUNNING, text, task, last = status.last))
            }

            override fun confirm(question: String): Boolean? {
                answers.poll()
                publish(Status(Phase.CONFIRM, question, task, question, status.last))
                val yes = answers.poll(CONFIRM_TIMEOUT_S, TimeUnit.SECONDS)
                publish(Status(Phase.RUNNING, if (yes == true) "Going on" else "Stopping", task, last = status.last))
                return if (stopRequested) null else yes ?: false
            }
        }
        val config = AgentLoop.Config(
            maxSteps = settings.maxSteps,
            maxMillis = settings.maxMinutes * 60_000L,
            confirmRisky = settings.confirmRisky
        )
        val l = AgentLoop(AndroidScreen(context), model, ui, store?.notes, store?.lastState, store?.runLog, config)
        loop = l
        if (stopRequested) l.stop()
        val result = try {
            l.run(task)
        } finally {
            loop = null
        }
        publish(Status(Phase.IDLE, summary(result), task, last = result))
        scheduleUnload()
    }

    private val engineLock = Any()

    private fun loadModel(context: Context, settings: AgentSettings.Values, task: String): LlamaEngine = synchronized(engineLock) {
        val file = AgentSettings.modelFile(context, settings)
            ?: throw IllegalStateException("No model yet. Put a .gguf file in ${AgentSettings.modelDir(context).path}")
        engine?.let { if (it.file == file) return@synchronized it }
        engine?.close()
        engine = null
        publish(Status(Phase.LOADING, "Loading ${file.name}", task, last = status.last))
        val e = LlamaEngine.load(
            file,
            LlamaEngine.Settings(contextSize = settings.contextSize, threads = settings.threads, temperature = settings.temperature)
        )
        if (stopRequested) {
            e.close()
            throw IllegalStateException("Stopped")
        }
        engine = e
        e
    }

    private fun scheduleUnload() {
        unload?.cancel(false)
        unload = timer.schedule({ worker.execute { unloadModel() } }, IDLE_UNLOAD_MIN, TimeUnit.MINUTES)
    }

    /** Frees the model's memory now. It loads again on the next task. */
    fun unloadModel() = synchronized(engineLock) {
        if (status.busy) return@synchronized
        engine?.close()
        engine = null
    }

    val modelLoaded: Boolean get() = engine != null

    fun summary(s: LastState): String = when (s.status) {
        RunStatus.DONE -> "Done: ${s.reason}"
        RunStatus.NEEDS_INPUT -> s.reason
        RunStatus.STOPPED -> "Stopped"
        else -> "Failed: ${s.reason}"
    }
}
