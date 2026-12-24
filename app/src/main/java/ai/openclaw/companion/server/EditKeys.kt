package ai.openclaw.companion.server

/**
 * Editing keys for the press step of POST /batch, sent to the focused text field through Android 13's
 * accessibility input method. Pure Kotlin so the names can be tested off the phone.
 */
object EditKeys {

    enum class Key {
        BACKSPACE, DELETE, LEFT, RIGHT, UP, DOWN, TAB, MOVE_HOME, MOVE_END, ESCAPE, SPACE,
        SELECT_ALL, CUT, COPY, PASTE
    }

    /** Keys that are menu commands rather than key presses. */
    val MENU_KEYS = setOf(Key.SELECT_ALL, Key.CUT, Key.COPY, Key.PASTE)

    const val MAX_REPEAT = 200

    private val aliases: Map<String, Key> = buildMap {
        Key.values().forEach { put(it.name.lowercase(), it) }
        put("del", Key.BACKSPACE)
        put("forward_delete", Key.DELETE)
        put("forward_del", Key.DELETE)
        put("arrow_left", Key.LEFT); put("dpad_left", Key.LEFT)
        put("arrow_right", Key.RIGHT); put("dpad_right", Key.RIGHT)
        put("arrow_up", Key.UP); put("dpad_up", Key.UP)
        put("arrow_down", Key.DOWN); put("dpad_down", Key.DOWN)
        put("home_of_line", Key.MOVE_HOME); put("line_start", Key.MOVE_HOME)
        put("end", Key.MOVE_END); put("line_end", Key.MOVE_END)
        put("esc", Key.ESCAPE)
        put("selectall", Key.SELECT_ALL); put("ctrl+a", Key.SELECT_ALL)
        put("ctrl+x", Key.CUT); put("ctrl+c", Key.COPY); put("ctrl+v", Key.PASTE)
    }

    /** null when [name] is not an editing key. "home" stays the home button, not line start. */
    fun resolve(name: String): Key? = aliases[name.trim().lowercase().replace('-', '_').replace(' ', '_')]

    /** The names the press step lists for editing keys, for error messages and docs. */
    val NAMES: List<String> = Key.values().map { it.name.lowercase() }
}
