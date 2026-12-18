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
        if (app.isNotEmpty() && !appMatches(app, appPackage, appLabel) &&
            visibleTexts.none { it.equals(app, ignoreCase = true) }) {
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
        // Same words, ignoring filler: "Google Play Store" or "open play store" is the app "Play Store",
        // and "Google" alone never wins over it.
        val qWords = nameWords(q)
        if (qWords.isNotEmpty()) {
            apps.filter { nameWords(it.label) == qWords }.minByOrNull { it.label.length }?.let { return it }
        }
        apps.filter { it.label.lowercase().startsWith(q) }.minByOrNull { it.label.length }?.let { return it }
        apps.filter { it.label.lowercase().contains(q) }.minByOrNull { it.label.length }?.let { return it }
        val compact = q.replace(" ", "")
        return apps.filter { it.packageName.lowercase().contains(compact) }.minByOrNull { it.packageName.length }
    }

    /**
     * Like [pick], but only an exact package, an exact name or the same name words ("the Clock app"
     * is "Clock"), never a name that merely starts with or contains the query. For the harness's own
     * opens, where a loose guess would open the wrong app without the model ever choosing it.
     */
    fun pickExact(query: String, apps: List<App>): App? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        apps.firstOrNull { it.packageName.lowercase() == q }?.let { return it }
        apps.firstOrNull { it.label.trim().lowercase() == q }?.let { return it }
        val qWords = nameWords(q)
        if (qWords.isEmpty()) return null
        return apps.filter { nameWords(it.label) == qWords }.minByOrNull { it.label.length }
    }

    private val NOISE = setOf("com", "android", "google", "app", "apps", "the", "org", "net", "open")

    /** The words of an app name without filler, for matching names that differ only by "Google", "app" and the like. */
    private fun nameWords(name: String): Set<String> =
        name.lowercase().split(Regex("[^\\p{L}0-9]+")).filter { it.length >= 2 && it !in NOISE }.toSet()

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


/**
 * Points out when the screen already looks like the task's result, because a small model
 * often keeps going after it got there. Generic: it compares the task's words with the
 * screen title, selected elements and switches; nothing per app.
 */
object TaskHint {

    private val STOP = setOf(
        "open", "show", "go", "to", "the", "a", "an", "app", "apps", "settings", "setting", "screen", "page",
        "menu", "turn", "on", "off", "switch", "enable", "disable", "set", "and", "my", "me", "please", "find",
        "tap", "in", "of", "for", "it", "then", "view", "see", "check",
        "buka", "dan", "ke", "di", "yang", "pengaturan", "aplikasi", "lihat", "nyalakan", "matikan", "aktifkan"
    )

    /** Maker names in app labels that a task often leaves out ("Google Play Store" for "Play Store"). */
    private val BRAND = setOf("google", "android")

    /** First words that make a task plain navigation ("open X", "go to X", "show X"). */
    private val NAV = setOf("open", "go", "show", "view", "see", "buka", "lihat")

    /** First words of a task that opens an app ("open YouTube and ..."). */
    private val OPEN = setOf("open", "launch", "buka")

    /** Where the app's name ends in "open X and ...", "open X, then ...", "buka X lalu ...". */
    private val SPLIT = Regex(
        """\s*(?:,|;|&|\band then\b|\band\b|\bthen\b|\bto\b|\blalu\b|\bdan\b|\bkemudian\b|\bterus\b)\s*""",
        RegexOption.IGNORE_CASE
    )

    private val JOIN = setOf("and", "then", "to", "lalu", "dan", "kemudian", "terus")

    /** [app] as the task names it, and [rest], what is left of the task once it is open (may be empty). */
    data class OpenPart(val app: String, val rest: String)

    /**
     * Splits "Open YouTube and show Subscriptions" into the app ("YouTube") and the rest
     * ("show Subscriptions"). Null unless the task starts with an open verb. The app part is only
     * what the task says; whether it names an installed app is for [AppMatch.pickExact] to say.
     */
    fun openPart(task: String): OpenPart? {
        val m = Regex("""^\s*(\S+)\s+(.+)$""", RegexOption.DOT_MATCHES_ALL).find(task.trim()) ?: return null
        if (m.groupValues[1].lowercase() !in OPEN) return null
        val tail = m.groupValues[2].trim()
        val split = SPLIT.find(tail)
        val app = (if (split != null) tail.substring(0, split.range.first) else tail).trim().trimEnd('.', '!', '?')
        var rest = if (split != null) tail.substring(split.range.last + 1).trim().trimEnd('.', '!') else ""
        // ", then ..." or "and then ...": drop the joining words left at the start.
        while (true) {
            val first = rest.substringBefore(' ').lowercase()
            if (first !in JOIN || first == rest.lowercase()) break
            rest = rest.substringAfter(' ').trim()
        }
        return if (app.isEmpty()) null else OpenPart(app, rest)
    }

    /** True when [rest] itself opens an app ("open Termux"), so opening a second app is part of the task. */
    fun opensAnotherApp(rest: String): Boolean = tokens(rest).firstOrNull()?.let { it in OPEN } == true

    /** Words that mean the task changes something, so reaching a screen is not enough. */
    private val CHANGE = setOf(
        "turn", "on", "off", "enable", "disable", "switch", "set", "toggle", "add", "create", "delete", "remove",
        "send", "type", "write", "change", "nyalakan", "matikan", "aktifkan", "hapus", "kirim", "ubah"
    )

    private fun tokens(text: String): List<String> =
        text.lowercase().split(Regex("\\s+"))
            .map { w -> w.filter { it.isLetterOrDigit() } }
            .filter { it.isNotEmpty() }

    fun words(text: String): Set<String> =
        tokens(text).filter { it.length >= 3 && it !in STOP }.map { stem(it) }.toSet()

    private fun stem(w: String) = if (w.length > 4 && w.endsWith("s")) w.dropLast(1) else w

    /** "on" or "off" when the task asks for a switch state, else null. */
    private fun wantedState(task: String): String? {
        val t = tokens(task)
        return when {
            t.any { it == "off" || it == "disable" || it == "matikan" } -> "off"
            t.any { it == "on" || it == "enable" || it == "nyalakan" || it == "aktifkan" } -> "on"
            else -> null
        }
    }

    /**
     * Where the task's words can show up: the title, the app, selected elements, switch states, and
     * [tapped], the label of the element the last action tapped when that tap changed the screen and
     * the label is still on it (a tab or button the app doesn't mark as selected, in a screen with no title).
     */
    private fun parts(task: String, title: String?, appLabel: String?, elements: List<ScreenText.Element>,
                      withSwitches: Boolean, tapped: String? = null): List<String> {
        val want = wantedState(task)
        val parts = mutableListOf<String>()
        title?.takeIf { it.isNotBlank() }?.let { parts.add("title \"$it\"") }
        appLabel?.takeIf { it.isNotBlank() }?.let { parts.add("app \"$it\"") }
        tapped?.takeIf { it.isNotBlank() }?.let { parts.add("you tapped \"$it\"") }
        for (e in elements) {
            if (e.label.isEmpty()) continue
            val tail = e.line.substringAfterLast('"')
            val state = when {
                tail.contains(" on") -> "on"
                tail.contains(" off") -> "off"
                else -> null
            }
            when {
                (e.kind == "switch" || e.kind == "checkbox") && state != null -> {
                    // A switch only counts when it is in the state the task asks for.
                    if (withSwitches && (want == null || want == state)) parts.add("${e.kind} \"${e.label}\" is $state")
                }
                tail.contains(" selected") -> parts.add("\"${e.label}\" is selected")
            }
        }
        return parts
    }

    /** A note for the model when every content word of [task] shows up on screen. */
    fun note(task: String, title: String?, appLabel: String?, elements: List<ScreenText.Element>,
             tapped: String? = null): String? {
        val wanted = words(task)
        if (wanted.isEmpty()) return null
        val parts = parts(task, title, appLabel, elements, withSwitches = true, tapped = tapped)
        if (!words(parts.joinToString(" ")).containsAll(wanted)) return null
        val matching = parts.filter { p -> words(p).any { it in wanted } }
        return "This screen matches your task: ${matching.joinToString("; ")}. If the task is finished, reply done."
    }

    /**
     * True when [task] is plain navigation ("open battery settings") and the title, app or a
     * selected tab already shows every content word, so the harness can end the run as done.
     * [tapped] (see [parts]) stands in for a title on screens that have none.
     */
    fun reached(task: String, title: String?, appLabel: String?, elements: List<ScreenText.Element>,
                tapped: String? = null): Boolean {
        val t = tokens(task)
        if (t.isEmpty() || t.first() !in NAV || t.any { it in CHANGE }) return false
        val wanted = words(task)
        if (wanted.isEmpty() || (title.isNullOrBlank() && tapped.isNullOrBlank())) return false
        return words(parts(task, title, appLabel, elements, withSwitches = false, tapped = tapped).joinToString(" "))
            .containsAll(wanted)
    }

    /**
     * True when a navigation task ("open X ...") just opened an app other than X, e.g. the Google
     * app, or Termux, for "Open Play Store and search for Termux". Apps named only by filler
     * ("Settings") never count as other.
     */
    fun openedOtherApp(task: String, openedLabel: String?): Boolean {
        val t = tokens(task)
        if (t.isEmpty() || t.first() !in NAV || openedLabel.isNullOrBlank()) return false
        val all = words(openedLabel)
        val app = (all - BRAND).ifEmpty { all }
        if (app.isEmpty()) return false
        // In "open X and ...", only X is the app; the rest may name what to search for ("Termux").
        val named = openPart(task)?.let { p -> words(p.app).takeIf { it.isNotEmpty() } } ?: words(task)
        return !named.containsAll(app)
    }
}
