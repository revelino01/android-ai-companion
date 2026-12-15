package ai.openclaw.companion.access

/**
 * Which apps and phone data the API may reach, as set by the person in the app
 * (App access screen). There is no token: the limits live on the phone, so anyone who
 * can reach the port gets only what this allows.
 *
 * - [AppMode.OFF] (default): no app limits, the same as before.
 * - [AppMode.BLOCK]: the listed apps are off limits.
 * - [AppMode.ALLOW]: only the listed apps may be seen or controlled.
 *
 * "Off limits" means: no taps, typing, keys or scrolling while that app is on screen,
 * no UI tree, screenshot, parse or frame of it, and no /intent that opens it.
 * Back, home and recents always work, so an agent can always leave.
 *
 * While app limits are on (BLOCK or ALLOW), Claw Companion's own screens are always
 * off limits, so an agent can't change these settings by tapping through them.
 *
 * Phone data routes (SMS, contacts, call log, notifications, clipboard, settings changes)
 * each have their own switch, all on by default. Pure Kotlin, JVM testable.
 */
data class AccessPolicy(
    val mode: AppMode = AppMode.OFF,
    val packages: Set<String> = emptySet(),
    val featuresOff: Set<Feature> = emptySet(),
    val ownPackage: String = ""
) {

    enum class AppMode(val wire: String) {
        OFF("off"), BLOCK("block"), ALLOW("allow");

        companion object {
            fun fromWire(raw: String?): AppMode = values().firstOrNull { it.wire == raw } ?: OFF
        }
    }

    enum class Feature(val wire: String, val label: String) {
        SMS_READ("sms_read", "Read SMS"),
        SMS_SEND("sms_send", "Send SMS"),
        CONTACTS("contacts", "Contacts"),
        CALL_LOG("call_log", "Call log"),
        NOTIFICATIONS("notifications", "Notifications"),
        CLIPBOARD("clipboard", "Clipboard"),
        SETTINGS_WRITE("settings_write", "Change settings");

        companion object {
            fun fromWire(raw: String): Feature? = values().firstOrNull { it.wire == raw }
        }
    }

    sealed class Decision {
        object Allowed : Decision()
        /** [message] is the API's error text, written for the caller. */
        data class Blocked(val message: String) : Decision()
    }

    val appLimitsOn: Boolean get() = mode != AppMode.OFF

    /**
     * Whether the API may see or control [pkg], the app in the active window.
     * A null or blank package (no active window) is allowed: there is nothing to protect.
     */
    fun app(pkg: String?, label: String? = null): Decision {
        if (pkg.isNullOrBlank() || mode == AppMode.OFF) return Decision.Allowed
        val name = if (label.isNullOrBlank() || label == pkg) pkg else "$label ($pkg)"
        if (pkg == ownPackage) {
            return Decision.Blocked("The screen shows Claw Companion itself, which the API can't use while app limits are on.")
        }
        return when (mode) {
            AppMode.BLOCK -> if (pkg in packages)
                Decision.Blocked("$name is blocked in Claw Companion's App access settings.")
            else Decision.Allowed
            AppMode.ALLOW -> if (pkg in packages) Decision.Allowed
            else Decision.Blocked("$name is not on the allowed list in Claw Companion's App access settings.")
            AppMode.OFF -> Decision.Allowed
        }
    }

    fun feature(feature: Feature): Decision =
        if (feature in featuresOff) Decision.Blocked("${feature.label} is turned off in Claw Companion's App access settings.")
        else Decision.Allowed

    /** Global keys that only leave the current app; they work even when the app is blocked. */
    fun isEscapeKey(key: String): Boolean = key.trim().lowercase() in ESCAPE_KEYS

    companion object {
        val ESCAPE_KEYS = setOf("back", "home", "recents", "overview")
    }
}
