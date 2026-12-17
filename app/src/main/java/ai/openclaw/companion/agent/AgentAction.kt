package ai.openclaw.companion.agent

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** One action the model may take in a step. Ids are node ids from the screen the model saw. */
sealed class AgentAction(val name: String) {
    data class Tap(val id: Int) : AgentAction("tap")
    data class Type(val id: Int, val text: String) : AgentAction("type")
    data class Scroll(val direction: String) : AgentAction("scroll")
    object Back : AgentAction("back")
    object Home : AgentAction("home")
    object Wait : AgentAction("wait")
    data class Open(val app: String) : AgentAction("open")
    /** The task is finished: [app] is on screen and [label] is visible and proves it. */
    data class Done(val app: String, val label: String) : AgentAction("done")
    data class Ask(val question: String) : AgentAction("ask")
    data class Fail(val reason: String) : AgentAction("fail")

    /** The node this action works on, if any. */
    val targetId: Int?
        get() = when (this) {
            is Tap -> id
            is Type -> id
            else -> null
        }

    /** Ends the task without touching the screen. */
    val isFinal: Boolean get() = this is Done || this is Ask || this is Fail

    /** Short text for the history the next step sees, e.g. `tap [12] "Display"`. */
    fun describe(label: String? = null): String {
        val target = label?.takeIf { it.isNotBlank() }?.let { " \"${it.take(40)}\"" } ?: ""
        return when (this) {
            is Tap -> "tap [$id]$target"
            is Type -> "type [$id]$target \"${text.take(40)}\""
            is Scroll -> "scroll $direction"
            is Open -> "open \"$app\""
            is Done -> "done \"$label\""
            is Ask -> "ask \"$question\""
            is Fail -> "fail \"$reason\""
            else -> name
        }
    }
}

/** A parsed model reply: why it acts, the action, and the reply as the model wrote it. */
data class ModelStep(val why: String, val action: AgentAction, val raw: String)

/**
 * Reads the model's one-object JSON reply. The grammar in [ActionGrammar] already keeps the
 * model to this shape; this still checks everything, so a reply from a model run without the
 * grammar (or a broken one) gives a reason instead of a crash.
 */
object ActionParser {

    sealed class Result {
        data class Ok(val step: ModelStep) : Result()
        data class Error(val message: String) : Result()
    }

    val DIRECTIONS = setOf("up", "down", "left", "right")

    fun parse(raw: String): Result {
        val text = raw.trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return Result.Error("The reply is not a JSON object.")
        val obj = try {
            JsonParser.parseString(text.substring(start, end + 1)).asJsonObject
        } catch (e: Exception) {
            return Result.Error("The reply is not valid JSON.")
        }
        val why = str(obj, "why") ?: ""
        val name = str(obj, "action")?.trim()?.lowercase()
            ?: return Result.Error("The reply has no \"action\".")
        val action: AgentAction = when (name) {
            "tap" -> AgentAction.Tap(int(obj, "id") ?: return missing("tap", "id"))
            "type" -> AgentAction.Type(
                int(obj, "id") ?: return missing("type", "id"),
                str(obj, "text") ?: return missing("type", "text")
            )
            "scroll" -> {
                val d = str(obj, "direction")?.trim()?.lowercase() ?: return missing("scroll", "direction")
                if (d !in DIRECTIONS) return Result.Error("scroll direction must be up, down, left or right.")
                AgentAction.Scroll(d)
            }
            "back" -> AgentAction.Back
            "home" -> AgentAction.Home
            "wait" -> AgentAction.Wait
            "open" -> AgentAction.Open(nonBlank(obj, "app") ?: return missing("open", "app"))
            "done" -> AgentAction.Done(str(obj, "app")?.trim() ?: "", nonBlank(obj, "label") ?: return missing("done", "label"))
            "ask" -> AgentAction.Ask(nonBlank(obj, "question") ?: return missing("ask", "question"))
            "fail" -> AgentAction.Fail(nonBlank(obj, "reason") ?: return missing("fail", "reason"))
            else -> return Result.Error("Unknown action \"$name\".")
        }
        return Result.Ok(ModelStep(why.trim(), action, text))
    }

    private fun missing(action: String, key: String) = Result.Error("$action needs \"$key\".")

    private fun str(obj: JsonObject, key: String): String? {
        val el = obj.get(key) ?: return null
        return if (el.isJsonPrimitive) el.asString else null
    }

    private fun nonBlank(obj: JsonObject, key: String): String? = str(obj, key)?.trim()?.takeIf { it.isNotEmpty() }

    private fun int(obj: JsonObject, key: String): Int? {
        val el = obj.get(key) ?: return null
        if (!el.isJsonPrimitive) return null
        return el.asString.trim().toIntOrNull()?.takeIf { it >= 0 }
    }
}
