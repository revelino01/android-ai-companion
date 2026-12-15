package ai.openclaw.companion.access

import android.content.Context
import android.content.pm.PackageManager
import ai.openclaw.companion.ClawApp
import ai.openclaw.companion.service.ClawAccessibilityService
import java.util.concurrent.ConcurrentHashMap

/** Loads and saves the [AccessPolicy] the person set on the App access screen. */
object AccessSettings {

    private const val PREFS = "app_access"
    private const val KEY_MODE = "mode"
    private const val KEY_PACKAGES = "packages"
    private const val KEY_FEATURES_OFF = "features_off"

    @Volatile
    private var cached: AccessPolicy? = null

    fun current(context: Context? = ClawApp.instance): AccessPolicy {
        cached?.let { return it }
        val ctx = context ?: return AccessPolicy()
        return load(ctx).also { cached = it }
    }

    private fun load(context: Context): AccessPolicy {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AccessPolicy(
            mode = AccessPolicy.AppMode.fromWire(prefs.getString(KEY_MODE, null)),
            packages = prefs.getStringSet(KEY_PACKAGES, emptySet())?.toSet() ?: emptySet(),
            featuresOff = prefs.getStringSet(KEY_FEATURES_OFF, emptySet())
                ?.mapNotNull { AccessPolicy.Feature.fromWire(it) }?.toSet() ?: emptySet(),
            ownPackage = context.packageName
        )
    }

    fun save(context: Context, policy: AccessPolicy) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODE, policy.mode.wire)
            .putStringSet(KEY_PACKAGES, policy.packages.toSet())
            .putStringSet(KEY_FEATURES_OFF, policy.featuresOff.map { it.wire }.toSet())
            .apply()
        cached = policy.copy(ownPackage = context.packageName)
    }
}

/** Applies the [AccessPolicy] to the app on screen. Used by the HTTP, frame and input servers. */
object AccessGate {

    private val labels = ConcurrentHashMap<String, String>()

    /**
     * Null when the API may see and control the app in the active window, otherwise the
     * error message. [maxAgeMs] lets the fast input port reuse a recent look at the window.
     */
    fun appBlocked(context: Context, maxAgeMs: Long = 0): String? {
        val policy = AccessSettings.current(context)
        if (!policy.appLimitsOn) return null
        val service = ClawAccessibilityService.instance
            ?: return "App limits are on, and Claw Companion can't tell which app is on screen without its Accessibility Service."
        val pkg = service.activePackage(maxAgeMs)
        return (policy.app(pkg, pkg?.let { labelOf(context, it) }) as? AccessPolicy.Decision.Blocked)?.message
    }

    /** Null when an app may be opened with /intent, otherwise the error message. */
    fun launchBlocked(context: Context, pkg: String?): String? {
        val policy = AccessSettings.current(context)
        return (policy.app(pkg, pkg?.let { labelOf(context, it) }) as? AccessPolicy.Decision.Blocked)?.message
    }

    fun featureBlocked(context: Context, feature: AccessPolicy.Feature): String? =
        (AccessSettings.current(context).feature(feature) as? AccessPolicy.Decision.Blocked)?.message

    private fun labelOf(context: Context, pkg: String): String = labels.getOrPut(pkg) {
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        } catch (_: Exception) {
            pkg
        }
    }
}
