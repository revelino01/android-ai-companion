package ai.openclaw.companion.agent.llm

import ai.openclaw.companion.agent.ActionGrammar
import ai.openclaw.companion.agent.AgentModel
import java.io.File
import java.io.IOException

/**
 * The base model running in the app through llama.cpp, as the agent's [AgentModel].
 * Replies are held to [ActionGrammar], so they are always one action in the expected JSON shape.
 * Load once and reuse; [close] frees the memory (about 1.5 GB for Qwen3.5-2B Q4).
 */
class LlamaEngine private constructor(
    private var handle: Long,
    val file: File,
    private val settings: Settings
) : AgentModel, AutoCloseable {

    data class Settings(
        val contextSize: Int = 4096,
        val threads: Int = 4,
        val maxTokens: Int = 160,
        val temperature: Float = 0.2f,
        val topK: Int = 20
    )

    data class Stats(val tokensIn: Int, val tokensOut: Int, val prefixReused: Boolean, val promptMs: Long, val generateMs: Long)

    override val name: String get() = file.name

    @Volatile var lastStats: Stats? = null
        private set

    private var seed = 1

    @Synchronized
    override fun generate(prefix: String, suffix: String): AgentModel.Reply {
        check(handle != 0L) { "The model is closed" }
        val t0 = System.currentTimeMillis()
        val out = LlamaNative.nativeGenerate(
            handle, prefix.toByteArray(), suffix.toByteArray(), ActionGrammar.GBNF.toByteArray(),
            settings.maxTokens, settings.temperature, settings.topK, seed++
        )
        val s = LlamaNative.nativeLastStats(handle)
        val stats = Stats(s[0].toInt(), s[1].toInt(), s[2] != 0L, s[3], s[4]).also { lastStats = it }
        if (out == null) throw IOException(LlamaNative.nativeLastError().ifBlank { "The model failed" })
        return AgentModel.Reply(String(out, Charsets.UTF_8), System.currentTimeMillis() - t0, stats.tokensIn, stats.tokensOut)
    }

    /** Safe from any thread: the running [generate] returns early with an error. */
    override fun stop() {
        val h = handle
        if (h != 0L) LlamaNative.nativeAbort(h)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            LlamaNative.nativeFree(handle)
            handle = 0L
        }
    }

    companion object {
        /** Loads [file]. Takes a few seconds and as much memory as the file. */
        fun load(file: File, settings: Settings = Settings()): LlamaEngine {
            LlamaNative.loadError?.let { throw IOException(it) }
            if (!file.isFile) throw IOException("No model file at ${file.path}")
            val h = LlamaNative.nativeLoad(file.absolutePath.toByteArray(), settings.contextSize, settings.threads)
            if (h == 0L) throw IOException(LlamaNative.nativeLastError().ifBlank { "Couldn't load ${file.name}" })
            return LlamaEngine(h, file, settings)
        }
    }
}
