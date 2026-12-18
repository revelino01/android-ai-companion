package ai.openclaw.companion.agent

import ai.openclaw.companion.agent.store.AppNotes
import ai.openclaw.companion.agent.store.SkillMatch
import ai.openclaw.companion.agent.store.LastState
import ai.openclaw.companion.agent.store.LastStateStore
import ai.openclaw.companion.agent.store.RunLog
import ai.openclaw.companion.agent.store.RunStatus
import ai.openclaw.companion.agent.store.StepRecord
import com.google.gson.Gson
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/** What the loop needs from the phone. The Android side reads Claw's UI tree and acts through its service. */
interface AgentScreen {

    data class Snapshot(
        val appPackage: String?,
        val appLabel: String?,
        /** Interactive elements, as the model sees them. */
        val elements: List<ScreenText.Element>,
        /** Every visible text, for the done check and the last-state labels. */
        val visibleTexts: List<String>,
        val screenName: String?,
        /** Set when App Access blocks the app on screen; then [elements] is empty. */
        val blocked: String? = null,
        /** Changes when the screen changes; used to tell whether an action did anything. */
        val signature: String
    ) {
        fun element(id: Int): ScreenText.Element? = elements.firstOrNull { it.id == id }
    }

    data class Result(
        val ok: Boolean,
        /** One line for the model and the log: what happened or why it failed. */
        val detail: String,
        val appAfter: String? = null,
        /** The screen's signature once it settled after the action, if it was read. */
        val signatureAfter: String? = null
    )

    fun snapshot(): Snapshot

    /** Runs a non-final action against the screen [before] it was chosen on, and waits for it to settle. */
    fun perform(action: AgentAction, before: Snapshot): Result

    /** A JPEG of the screen (without the agent's own panel), or null. */
    fun screenshotJpeg(): ByteArray?

    /**
     * The installed app [name] means, or null when none (or when the screen can't tell).
     * [exact] allows only an exact package, name or the same name words (see [AppMatch.pickExact]).
     */
    fun findApp(name: String, exact: Boolean): AppMatch.App? = null
}

/** The model: one reply per call. */
interface AgentModel {
    data class Reply(val text: String, val millis: Long, val tokensIn: Int? = null, val tokensOut: Int? = null)

    val name: String

    /** [prefix] stays the same while the app on screen stays the same, so an engine can keep it evaluated. */
    fun generate(prefix: String, suffix: String): Reply

    /** Makes a running [generate] return early. */
    fun stop()
}

/** The floating panel, or anything else that shows progress. */
interface AgentUi {
    fun status(text: String)

    /** Asks before a risky tap. true go on, false no, null the run was stopped while waiting. */
    fun confirm(question: String): Boolean?
}

/**
 * One short, stateless task: read the screen, ask the model for one action, run it, repeat,
 * until the model says done (and the harness agrees), asks, fails, or runs out of steps.
 * When it ends it writes last.json and closes the run in runs.db, then forgets everything.
 */
class AgentLoop(
    private val screen: AgentScreen,
    private val model: AgentModel,
    private val ui: AgentUi,
    private val notes: AppNotes?,
    private val lastState: LastStateStore?,
    private val runLog: RunLog?,
    private val config: Config = Config(),
    private val prompts: PromptBuilder = PromptBuilder(),
    private val clock: () -> Long = System::currentTimeMillis
) {

    data class Config(
        val maxSteps: Int = 15,
        val maxMillis: Long = 5 * 60_000L,
        val historySize: Int = 3,
        val generalNoteChars: Int = 1500,
        val appNoteChars: Int = 2500,
        /** Room for skills picked by the task's words, shared by up to [maxSkills] of them. */
        val skillChars: Int = 1200,
        val maxSkills: Int = 2,
        /** Give up after this many replies in a row that can't be used. */
        val maxBadReplies: Int = 3,
        /** Give up after this many actions in a row that left the screen as it was. */
        val maxStuck: Int = 4,
        /** Ask before taps on send, pay, delete and the like. */
        val confirmRisky: Boolean = true
    )

    private val stopped = AtomicBoolean(false)
    private val gson = Gson()

    /** Stops the run at the next point it can: the model returns early and the run ends stopped. */
    fun stop() {
        stopped.set(true)
        model.stop()
    }

    val isStopped: Boolean get() = stopped.get()

    fun run(task: String): LastState {
        val started = clock()
        val previous = try { lastState?.read() } catch (e: Exception) { null }
        var snap = screen.snapshot()
        // Skills are picked once from the task's words, so they stay put for the whole run.
        val skills = try { SkillMatch.pick(task, notes?.skills() ?: emptyList(), config.maxSkills) } catch (e: Exception) { emptyList() }
        val skillNote = skills.takeIf { it.isNotEmpty() }?.let { list ->
            val each = config.skillChars / list.size - 2
            list.joinToString("\n\n") { it.promptText(each.coerceAtLeast(80)) }
        }
        val runId = try {
            runLog?.startRun(task, snap.appPackage, model.name, noteRefs(snap.appPackage) + skills.map { it.ref })
        } catch (e: Exception) { null }

        val history = ArrayDeque<String>()
        var feedback: String? = null
        var badReplies = 0
        var stuck = 0
        var step = 0
        // What the last action was and whether it did anything, and the recent actions, to catch loops.
        var lastKey: String? = null
        var lastOutcome: String? = null
        val recent = ArrayDeque<String>()
        // Label of the element the last action tapped, when that tap changed the screen.
        var tapped: String? = null
        // "Open X and ...": the harness opens X itself, so the model only does the rest.
        val openPart = TaskHint.openPart(task)
        val taskApp = openPart?.let { p -> try { screen.findApp(p.app, exact = true) } catch (e: Exception) { null } }
        // Shown with every step once the harness has opened the task's app: what is left to do.
        var progress: String? = null

        fun end(status: RunStatus, reason: String, at: AgentScreen.Snapshot?) =
            finish(task, status, reason, at, step, runId)

        try {
            if (openPart != null && taskApp != null) {
                if (snap.appPackage != taskApp.packageName) {
                    ui.status("Opening ${taskApp.label}")
                    val r = try {
                        screen.perform(AgentAction.Open(taskApp.packageName), snap)
                    } catch (e: Exception) {
                        AgentScreen.Result(false, e.message ?: e.javaClass.simpleName)
                    }
                    snap = screen.snapshot()
                    if (!r.ok || snap.appPackage != taskApp.packageName) {
                        feedback = "${taskApp.label} didn't open: ${if (r.ok) "the app on screen is ${snap.appLabel ?: snap.appPackage ?: "unknown"}" else r.detail}."
                    } else {
                        history.addLast("open \"${taskApp.label}\" -> opened (done for you)")
                    }
                }
                if (snap.appPackage == taskApp.packageName) {
                    if (openPart.rest.isBlank()) return end(RunStatus.DONE, "${taskApp.label} is open", snap)
                    progress = "${taskApp.label} is open. Don't open it again. What's left of the task: ${openPart.rest}."
                }
            }
            while (true) {
                if (stopped.get()) return end(RunStatus.STOPPED, "Stopped", snap)
                if (step >= config.maxSteps) return end(RunStatus.FAILED, "Ran out of steps (${config.maxSteps})", snap)
                if (clock() - started > config.maxMillis) return end(RunStatus.FAILED, "Ran out of time", snap)
                // Plain navigation that has already arrived ends here; the model isn't asked.
                // A tapped tab or button counts only while its label is still on screen.
                val shownTap = tapped?.takeIf { t -> snap.visibleTexts.any { it.contains(t, ignoreCase = true) } }
                if (TaskHint.reached(task, snap.screenName, snap.appLabel, snap.elements, shownTap)) {
                    val name = snap.screenName?.takeIf { it.isNotBlank() } ?: shownTap
                    return end(RunStatus.DONE, "The screen shows \"$name\"", snap)
                }
                step++

                ui.status("Thinking, step $step")
                TaskHint.note(task, snap.screenName, snap.appLabel, snap.elements, shownTap)?.let { hint ->
                    feedback = listOfNotNull(feedback, hint).joinToString(" ")
                }
                val prompt = prompts.build(
                    PromptBuilder.Input(
                        task = task,
                        generalNote = noteText(AppNotes.SYSTEM, config.generalNoteChars),
                        appNote = snap.appPackage?.let { noteText(it, config.appNoteChars) },
                        appPackage = snap.appPackage,
                        appLabel = snap.appLabel,
                        lastState = previous,
                        history = history.toList(),
                        screen = snap.elements.map { it.line },
                        blocked = snap.blocked,
                        step = step,
                        maxSteps = config.maxSteps,
                        feedback = feedback,
                        screenName = snap.screenName,
                        progress = progress,
                        skillNote = skillNote
                    )
                )
                feedback = null
                val t0 = clock()
                val reply = try {
                    model.generate(prompt.prefix, prompt.suffix)
                } catch (e: Exception) {
                    if (stopped.get()) return end(RunStatus.STOPPED, "Stopped", snap)
                    return end(RunStatus.FAILED, "The model failed: ${e.message ?: e.javaClass.simpleName}", snap)
                }
                if (stopped.get()) return end(RunStatus.STOPPED, "Stopped", snap)

                fun log(action: AgentAction?, parseError: String?, result: AgentScreen.Result?, ok: Boolean,
                        verified: Boolean?, error: String?) {
                    val id = runId ?: return
                    try {
                        runLog?.logStep(id, StepRecord(
                            step = step,
                            startedAt = Instant.ofEpochMilli(t0),
                            endedAt = Instant.ofEpochMilli(clock()),
                            appBefore = snap.appPackage,
                            appAfter = result?.appAfter ?: snap.appPackage,
                            promptSha256 = StepRecord.hashPrompt(prompt.text),
                            promptText = prompt.text,
                            modelOutput = reply.text,
                            actionJson = action?.let { actionJson(it) },
                            parseError = parseError,
                            resultJson = result?.let { gson.toJson(mapOf("ok" to it.ok, "detail" to it.detail)) },
                            ok = ok,
                            verified = verified,
                            error = error,
                            modelMs = reply.millis,
                            tokensIn = reply.tokensIn,
                            tokensOut = reply.tokensOut
                        ))
                    } catch (_: Exception) {
                    }
                }

                val parsed = ActionParser.parse(reply.text)
                if (parsed is ActionParser.Result.Error) {
                    log(null, parsed.message, null, false, null, parsed.message)
                    if (++badReplies >= config.maxBadReplies) {
                        return end(RunStatus.FAILED, "The model's replies couldn't be used: ${parsed.message}", snap)
                    }
                    feedback = "Your last reply couldn't be used: ${parsed.message} Reply with one JSON action."
                    continue
                }
                val action = (parsed as ActionParser.Result.Ok).step.action

                when (action) {
                    is AgentAction.Done -> {
                        val why = DoneCheck.check(action, snap.appPackage, snap.appLabel, snap.visibleTexts)
                        if (why == null) {
                            log(action, null, null, true, true, null)
                            return end(RunStatus.DONE, "The screen shows \"${action.label}\"", snap)
                        }
                        log(action, null, null, false, false, why)
                        if (++badReplies >= config.maxBadReplies) return end(RunStatus.FAILED, why, snap)
                        feedback = why
                        continue
                    }
                    is AgentAction.Ask -> {
                        log(action, null, null, true, null, null)
                        return end(RunStatus.NEEDS_INPUT, action.question, snap)
                    }
                    is AgentAction.Fail -> {
                        log(action, null, null, true, null, null)
                        return end(RunStatus.FAILED, action.reason, snap)
                    }
                    else -> Unit
                }

                if (action is AgentAction.Open) {
                    // Opening the app that is already on screen restarts it at best; a small model
                    // otherwise keeps doing it. Opening another app mid-task, when the task names
                    // only one, is the wrong app (often the thing to search for, like "Termux").
                    val wanted = try { screen.findApp(action.app, exact = false) } catch (e: Exception) { null }
                    val why = when {
                        wanted != null && wanted.packageName == snap.appPackage ->
                            "${wanted.label} is already open. Don't open it again; use the elements on this screen."
                        wanted != null && openPart != null && taskApp != null && snap.appPackage == taskApp.packageName &&
                            wanted.packageName != taskApp.packageName && !TaskHint.opensAnotherApp(openPart.rest) ->
                            "This task is done in ${taskApp.label}, not ${wanted.label}. Stay in ${taskApp.label} and use the elements on this screen."
                        else -> null
                    }
                    if (why != null) {
                        log(action, null, null, false, null, why)
                        if (++badReplies >= config.maxBadReplies) return end(RunStatus.FAILED, why, snap)
                        feedback = why
                        continue
                    }
                }

                val targetId = action.targetId
                val target = targetId?.let { snap.element(it) }
                if (targetId != null && target == null) {
                    val why = "There is no [$targetId] on this screen."
                    log(action, null, null, false, null, why)
                    if (++badReplies >= config.maxBadReplies) return end(RunStatus.FAILED, "The model picked elements that aren't on screen", snap)
                    feedback = "$why Use an id from the list."
                    continue
                }
                badReplies = 0

                val key = action.describe(target?.label)
                val outcome0 = lastOutcome
                if (key == lastKey && outcome0 != null && action !is AgentAction.Wait) {
                    // The same action again right after it failed or did nothing: don't do it again.
                    log(action, null, null, false, null, "Repeated: $outcome0")
                    if (++stuck >= config.maxStuck) return end(RunStatus.FAILED, "Stuck: kept repeating $key", snap)
                    feedback = "You just did \"$key\" and it $outcome0. Choose a different action."
                    continue
                }
                recent.addLast(key)
                while (recent.size > 8) recent.removeFirst()
                // Scrolling, waiting and going back can rightly repeat; a tap or open 4 times in 8 is a loop.
                val loops = action is AgentAction.Tap || action is AgentAction.Type || action is AgentAction.Open
                val repeats = if (loops) recent.count { it == key } else 0
                if (repeats >= 4) {
                    log(action, null, null, false, null, "Repeated $repeats times")
                    return end(RunStatus.FAILED, "Going in circles: \"$key\" $repeats times", snap)
                }

                if (config.confirmRisky) {
                    val question = RiskCheck.confirmQuestion(action, target?.label, snap.appLabel)
                    if (question != null) {
                        ui.status("Waiting for your answer")
                        when (ui.confirm(question)) {
                            true -> Unit
                            false -> {
                                log(action, null, null, false, null, "You said no")
                                return end(RunStatus.NEEDS_INPUT, "You said no to: $question", snap)
                            }
                            null -> return end(RunStatus.STOPPED, "Stopped", snap)
                        }
                    }
                }

                ui.status("${statusVerb(action, target)}, step $step")
                val result = try {
                    screen.perform(action, snap)
                } catch (e: Exception) {
                    AgentScreen.Result(false, e.message ?: e.javaClass.simpleName)
                }
                val changed = result.signatureAfter?.let { it != snap.signature }
                val verified = if (action is AgentAction.Wait) null else changed
                tapped = if (action is AgentAction.Tap && result.ok && changed == true) target?.label?.takeIf { it.isNotBlank() } else null
                log(action, null, result, result.ok, verified, if (result.ok) null else result.detail)

                val outcome = when {
                    !result.ok -> "failed: ${result.detail}"
                    changed == false -> "nothing changed"
                    else -> result.detail.ifBlank { "ok" }
                }
                history.addLast("$key -> $outcome")
                while (history.size > config.historySize) history.removeFirst()
                lastKey = key
                lastOutcome = when {
                    !result.ok -> "failed (${result.detail})"
                    changed == false && action !is AgentAction.Wait -> "changed nothing"
                    else -> null
                }

                stuck = if (changed == false || !result.ok) stuck + 1 else 0
                if (stuck >= config.maxStuck) {
                    snap = screen.snapshot()
                    return end(RunStatus.FAILED, "Stuck: the last $stuck actions didn't change the screen", snap)
                }
                if (stuck >= 2) feedback = "Your last $stuck actions didn't change the screen. Try something different."
                if (repeats == 3) {
                    feedback = listOfNotNull(feedback, "You have done \"$key\" 3 times. If the task is finished, reply done; if not, try something else.").joinToString(" ")
                }

                snap = screen.snapshot()
                if (action is AgentAction.Open && result.ok && TaskHint.openedOtherApp(task, snap.appLabel)) {
                    feedback = listOfNotNull(
                        feedback,
                        "You opened ${snap.appLabel}, which the task doesn't name. If it is the wrong app, open the app the task names."
                    ).joinToString(" ")
                }
            }
        } catch (e: Exception) {
            val status = if (stopped.get()) RunStatus.STOPPED else RunStatus.FAILED
            return end(status, if (status == RunStatus.STOPPED) "Stopped" else "Error: ${e.message ?: e.javaClass.simpleName}", snap)
        }
    }

    private fun finish(
        task: String, status: RunStatus, reason: String, snap: AgentScreen.Snapshot?, steps: Int, runId: Long?
    ): LastState {
        val oneLine = reason.replace(Regex("\\s+"), " ").trim().take(200)
        val state = LastState(
            task = task,
            status = status,
            reason = oneLine,
            appPackage = snap?.appPackage,
            appLabel = snap?.appLabel,
            screen = snap?.screenName,
            labels = snap?.visibleTexts?.take(30)?.map { it.take(80) } ?: emptyList(),
            steps = steps,
            at = Instant.ofEpochMilli(clock()),
            runId = runId
        )
        // Keep a picture when the task didn't finish, so you can see where it stopped.
        val jpeg = if (status != RunStatus.DONE) try { screen.screenshotJpeg() } catch (e: Exception) { null } else null
        val written = try { lastState?.write(state, jpeg) ?: state } catch (e: Exception) { state }
        if (runId != null) {
            try { runLog?.finishRun(runId, status, oneLine, snap?.appPackage, snap?.screenName) } catch (_: Exception) {}
        }
        return written
    }

    private fun noteText(pkg: String, max: Int): String? = try {
        val note = if (pkg == AppNotes.SYSTEM) notes?.system() else notes?.forPackage(pkg)
        note?.promptText(max)
    } catch (e: Exception) {
        null
    }

    private fun noteRefs(pkg: String?): List<String> = try {
        listOfNotNull(notes?.system()?.ref, pkg?.let { notes?.forPackage(it)?.ref })
    } catch (e: Exception) {
        emptyList()
    }

    private fun actionJson(action: AgentAction): String {
        val m = linkedMapOf<String, Any>("action" to action.name)
        when (action) {
            is AgentAction.Tap -> m["id"] = action.id
            is AgentAction.Type -> { m["id"] = action.id; m["text"] = action.text }
            is AgentAction.Scroll -> m["direction"] = action.direction
            is AgentAction.Open -> m["app"] = action.app
            is AgentAction.Done -> { m["app"] = action.app; m["label"] = action.label }
            is AgentAction.Ask -> m["question"] = action.question
            is AgentAction.Fail -> m["reason"] = action.reason
            else -> Unit
        }
        return gson.toJson(m)
    }

    companion object {
        /** "tapping Display", "typing in Search", "scrolling down"... */
        fun statusVerb(action: AgentAction, target: ScreenText.Element?): String {
            val label = target?.label?.takeIf { it.isNotBlank() }?.take(30)
            return when (action) {
                is AgentAction.Tap -> "tapping ${label ?: "[${action.id}]"}"
                is AgentAction.Type -> "typing in ${label ?: "[${action.id}]"}"
                is AgentAction.Scroll -> "scrolling ${action.direction}"
                is AgentAction.Open -> "opening ${action.app.take(30)}"
                AgentAction.Back -> "going back"
                AgentAction.Home -> "going home"
                AgentAction.Wait -> "waiting"
                else -> action.name
            }
        }
    }
}
