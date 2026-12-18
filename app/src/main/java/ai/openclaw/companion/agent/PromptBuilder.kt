package ai.openclaw.companion.agent

import ai.openclaw.companion.agent.store.LastState

/**
 * Builds the prompt for one step in Qwen's chat format (ChatML), with thinking switched off.
 *
 * The prompt is split in two so the native engine can keep the first part evaluated between
 * steps: [Prompt.prefix] (rules and notes) stays the same while the app on screen stays the
 * same; [Prompt.suffix] (task, last state, recent actions, the screen) changes every step.
 *
 * Inside a task the prompt holds only: the rules, the general note, skills the task mentions, the note for the app on
 * screen, the last-state file, the current screen (interactive elements) and the last few
 * actions. Nothing else carries over; each task is a fresh, short conversation.
 */
class PromptBuilder(
    private val rules: String = DEFAULT_RULES,
    private val maxGeneralNote: Int = 1500,
    private val maxAppNote: Int = 2500,
    private val maxSkills: Int = 1200
) {

    data class Prompt(val prefix: String, val suffix: String) {
        val text: String get() = prefix + suffix
    }

    data class Input(
        val task: String,
        val generalNote: String?,
        val appNote: String?,
        val appPackage: String?,
        val appLabel: String?,
        val lastState: LastState?,
        val history: List<String>,
        val screen: List<String>,
        val blocked: String?,
        val step: Int,
        val maxSteps: Int,
        val feedback: String?,
        /** The screen's title, when one can be found. */
        val screenName: String? = null,
        /** What the harness already did for the task, and what is left (shown every step). */
        val progress: String? = null,
        /** Skill notes whose use_when words the task mentions, already cut to fit. */
        val skillNote: String? = null
    )

    fun build(input: Input): Prompt {
        val system = StringBuilder(rules.trim())
        input.generalNote?.trim()?.takeIf { it.isNotEmpty() }?.let {
            system.append("\n\n# General note\n").append(clip(it, maxGeneralNote))
        }
        input.skillNote?.trim()?.takeIf { it.isNotEmpty() }?.let {
            system.append("\n\n# Skills for this task\n").append(clip(it, maxSkills))
        }
        val pkg = input.appPackage
        input.appNote?.trim()?.takeIf { it.isNotEmpty() && pkg != null }?.let {
            system.append("\n\n# Note for ").append(pkg).append('\n').append(clip(it, maxAppNote))
        }
        val prefix = "<|im_start|>system\n$system<|im_end|>\n"

        val user = StringBuilder()
        user.append("# Task\n").append(input.task.trim()).append('\n')
        input.progress?.takeIf { it.isNotBlank() }?.let { user.append("\n# Done for you\n").append(it.trim()).append('\n') }
        input.lastState?.let { user.append("\n# Previous task (may be unrelated)\n").append(lastStateLine(it)).append('\n') }
        if (input.history.isNotEmpty()) {
            user.append("\n# Your last actions\n")
            input.history.forEach { user.append("- ").append(it).append('\n') }
        }
        input.feedback?.takeIf { it.isNotBlank() }?.let { user.append("\n# Note\n").append(it.trim()).append('\n') }
        user.append("\n# Screen\n")
        val app = listOfNotNull(input.appLabel?.takeIf { it.isNotBlank() }, pkg).distinct().joinToString(" / ")
        user.append("App: ").append(app.ifEmpty { "unknown" }).append('\n')
        input.screenName?.trim()?.takeIf { it.isNotEmpty() }?.let { user.append("Title: ").append(it.take(60)).append('\n') }
        when {
            input.blocked != null -> user.append("(This app is blocked by App Access: ").append(input.blocked)
                .append(" Use back, home or open another app.)\n")
            input.screen.isEmpty() -> user.append("(Nothing to tap on this screen.)\n")
            else -> input.screen.forEach { user.append(it).append('\n') }
        }
        user.append("\nStep ").append(input.step).append(" of ").append(input.maxSteps)
            .append(". If this screen already shows what the task asked for, reply done. Otherwise reply with one JSON action.")

        val suffix = "<|im_start|>user\n$user<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
        return Prompt(prefix, suffix)
    }

    private fun lastStateLine(s: LastState): String {
        val parts = mutableListOf("\"${s.task.take(120)}\" ended ${s.status.wire}: ${s.reason.take(160)}")
        s.appPackage?.let { parts.add("app $it") }
        s.screen?.let { parts.add("screen \"${it.take(60)}\"") }
        return parts.joinToString("; ")
    }

    private fun clip(text: String, max: Int): String =
        if (text.length <= max) text else text.take(max) + "\n(note cut)"

    companion object {
        val DEFAULT_RULES = """
You control an Android phone to finish one short task. Each turn you see the screen as a list of elements with ids, and you reply with exactly one JSON action:
{"why":"...","action":"tap","id":12}  tap element 12
{"why":"...","action":"type","id":15,"text":"hello"}  replace the text in field 15
{"why":"...","action":"scroll","direction":"down"}  down shows what is below; also up, left, right
{"why":"...","action":"back"}  go back one screen
{"why":"...","action":"home"}  go to the home screen
{"why":"...","action":"wait"}  wait for the screen to load
{"why":"...","action":"open","app":"Settings"}  open an app by its name or package
{"why":"...","action":"done","app":"Settings","label":"Display"}  the task is finished; app is the app on screen now, label is a text on screen now that proves it
{"why":"...","action":"ask","question":"..."}  you need the user to tell you something
{"why":"...","action":"fail","reason":"..."}  the task can't be done
Rules:
- Use only ids from the current screen.
- Keep "why" to a few words.
- Do the task and nothing more. Never send, pay, buy, post or delete unless the task asks for it.
- If an action did not change the screen, try something else. Never repeat the same action twice in a row.
- Never open the app that is already on screen. Open only the app the task names.
- To find an item in an app, tap the element with that label. If it isn't in the list, scroll down.
- Say done as soon as the current screen shows the result. Use the Title or a label from the screen list.
- When the notes say to stop with needs_input, use ask. When they say to stop with failed, use fail.
""".trimIndent()
    }
}
