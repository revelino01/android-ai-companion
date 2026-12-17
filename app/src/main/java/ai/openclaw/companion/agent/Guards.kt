package ai.openclaw.companion.agent

/**
 * Checks the harness makes around the model's actions. Pure Kotlin, JVM tested.
 */
object RiskCheck {

    /** Words on a button that mean the tap may send, pay, buy, post or delete something. */
    private val RISKY = listOf(
        // English
        "send", "pay", "payment", "buy", "purchase", "order", "place order", "checkout", "check out",
        "delete", "remove", "uninstall", "erase", "wipe", "reset", "factory reset", "transfer", "top up",
        "subscribe", "post", "publish", "share", "submit", "call", "confirm", "sign out", "log out",
        // Indonesian
        "kirim", "bayar", "beli", "pesan", "hapus", "buang", "copot", "transfer", "isi ulang",
        "langganan", "unggah", "bagikan", "panggil", "telepon", "konfirmasi", "keluar"
    )

    private val WORD = RISKY.map { Regex("(^|[^\\p{L}])" + Regex.escape(it) + "($|[^\\p{L}])", RegexOption.IGNORE_CASE) }

    /** The risky word in [label], or null. */
    fun riskyWord(label: String?): String? {
        if (label.isNullOrBlank()) return null
        val i = WORD.indexOfFirst { it.containsMatchIn(label) }
        return if (i >= 0) RISKY[i] else null
    }

    /**
     * The question to ask the user before this action, or null when it can go ahead.
     * Only taps are checked: typing text, scrolling and opening apps send nothing by themselves.
     */
    fun confirmQuestion(action: AgentAction, targetLabel: String?, appLabel: String?): String? {
        if (action !is AgentAction.Tap) return null
        riskyWord(targetLabel) ?: return null
        val where = appLabel?.takeIf { it.isNotBlank() }?.let { " in $it" } ?: ""
        return "Tap \"${targetLabel!!.take(40)}\"$where?"
    }
}

/**
 * The harness, not the model, decides whether a task is done: the app the model names must be
 * on screen, and the label it names must be visible now.
 */
object DoneCheck {

    /** Null when done holds, otherwise why not (shown to the model on its next step). */
    fun check(done: AgentAction.Done, appPackage: String?, appLabel: String?, visibleTexts: List<String>): String? {
        val app = done.app.trim()
        if (app.isNotEmpty() && !appMatches(app, appPackage, appLabel)) {
            return "You said done in \"$app\", but the app on screen is ${appLabel ?: appPackage ?: "unknown"}."
        }
        val label = done.label.trim()
        if (label.length < 2) return "Give a label that is visible on screen to say done."
        val shown = visibleTexts.any { it.contains(label, ignoreCase = true) }
        return if (shown) null else "\"$label\" is not on the screen, so the task is not done yet."
    }

    fun appMatches(app: String, appPackage: String?, appLabel: String?): Boolean {
        val a = app.trim().lowercase()
        if (a.isEmpty()) return true
        val pkg = appPackage?.lowercase() ?: ""
        val label = appLabel?.lowercase() ?: ""
        return a == pkg || a == label ||
            (label.isNotEmpty() && (label.contains(a) || a.contains(label))) ||
            (pkg.isNotEmpty() && pkg.contains(a.replace(" ", "")))
    }
}

/** Picks the launcher app the model means by name. */
object AppMatch {

    data class App(val label: String, val packageName: String)

    fun pick(query: String, apps: List<App>): App? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        apps.firstOrNull { it.packageName.lowercase() == q }?.let { return it }
        apps.firstOrNull { it.label.trim().lowercase() == q }?.let { return it }
        apps.filter { it.label.lowercase().startsWith(q) }.minByOrNull { it.label.length }?.let { return it }
        apps.filter { it.label.lowercase().contains(q) }.minByOrNull { it.label.length }?.let { return it }
        val compact = q.replace(" ", "")
        return apps.filter { it.packageName.lowercase().contains(compact) }.minByOrNull { it.packageName.length }
    }

    private val NOISE = setOf("com", "android", "google", "app", "apps", "the", "org", "net", "open")

    /** Apps whose name or package shares a word with [query], for a "did you mean" hint. */
    fun suggest(query: String, apps: List<App>, max: Int = 3): List<App> {
        val words = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 && it !in NOISE }
        if (words.isEmpty()) return emptyList()
        return apps.filter { app ->
            val label = app.label.lowercase()
            val pkg = app.packageName.lowercase()
            words.any { label.contains(it) || pkg.contains(it) }
        }.sortedBy { it.label.length }.take(max)
    }
}
