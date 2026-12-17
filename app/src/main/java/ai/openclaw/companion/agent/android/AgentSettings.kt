package ai.openclaw.companion.agent.android

import android.content.Context
import java.io.File

/** The agent's settings, kept in shared preferences. */
object AgentSettings {
    private const val PREFS = "agent"

    data class Values(
        /** Show the floating bubble (drawn by Claw's accessibility service). */
        val panelEnabled: Boolean = true,
        /** A model file chosen by path; empty: the newest .gguf in the agent's model folder. */
        val modelPath: String = "",
        val threads: Int = 4,
        val contextSize: Int = 4096,
        val maxSteps: Int = 15,
        /** Time limit for one task. */
        val maxMinutes: Int = 5,
        val temperature: Float = 0.2f,
        /** Ask before taps on send, pay, delete and the like. */
        val confirmRisky: Boolean = true
    )

    fun load(context: Context): Values {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = Values()
        return Values(
            panelEnabled = p.getBoolean("panel", d.panelEnabled),
            modelPath = p.getString("model", d.modelPath) ?: "",
            threads = p.getInt("threads", d.threads).coerceIn(1, 8),
            contextSize = p.getInt("ctx", d.contextSize).coerceIn(2048, 16384),
            maxSteps = p.getInt("steps", d.maxSteps).coerceIn(1, 50),
            maxMinutes = p.getInt("minutes", d.maxMinutes).coerceIn(1, 60),
            temperature = p.getFloat("temp", d.temperature).coerceIn(0f, 1.5f),
            confirmRisky = p.getBoolean("confirm", d.confirmRisky)
        )
    }

    fun setPanelEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("panel", on).apply()

    fun setModelPath(context: Context, path: String) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("model", path).apply()

    /** <external files>/agent/model: where `adb push` or "Choose model" puts the file. */
    fun modelDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "agent/model").also { it.mkdirs() }

    /** The model file to load, or null when there is none. */
    fun modelFile(context: Context, values: Values = load(context)): File? {
        if (values.modelPath.isNotBlank()) return File(values.modelPath).takeIf { it.isFile }
        return modelDir(context).listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) }
            ?.maxByOrNull { it.lastModified() }
    }
}
