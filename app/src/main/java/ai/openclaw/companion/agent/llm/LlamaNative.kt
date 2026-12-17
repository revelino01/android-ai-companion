package ai.openclaw.companion.agent.llm

/** The JNI functions in libclaw_llm.so (app/src/main/cpp/claw_llm.cpp). Strings go in and out as UTF-8 bytes. */
object LlamaNative {

    /** Null when the library loaded; otherwise why not. */
    val loadError: String? = try {
        System.loadLibrary("claw_llm")
        nativeInit()
        null
    } catch (e: UnsatisfiedLinkError) {
        "The model runtime isn't in this build or this phone's CPU (${e.message})"
    }

    @JvmStatic external fun nativeInit()
    @JvmStatic external fun nativeLastError(): String
    @JvmStatic external fun nativeLoad(path: ByteArray, nCtx: Int, nThreads: Int): Long
    @JvmStatic external fun nativeAbort(handle: Long)
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeLastStats(handle: Long): LongArray
    @JvmStatic external fun nativeGenerate(
        handle: Long, prefix: ByteArray, suffix: ByteArray, grammar: ByteArray,
        maxTokens: Int, temperature: Float, topK: Int, seed: Int
    ): ByteArray?
}
