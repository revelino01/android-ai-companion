package ai.openclaw.companion.agent.android

import ai.openclaw.companion.access.AccessGate
import ai.openclaw.companion.agent.AgentAction
import ai.openclaw.companion.agent.AgentScreen
import ai.openclaw.companion.agent.AppMatch
import ai.openclaw.companion.agent.ScreenText
import ai.openclaw.companion.agent.ui.OverlayGate
import ai.openclaw.companion.server.UiTreeFilter
import ai.openclaw.companion.service.ClawAccessibilityService
import ai.openclaw.companion.service.ScreenCaptureManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * The phone as the agent sees it, through the same code as Claw's HTTP API: the UI tree
 * (GET /ui?filter=interactive) to read, node clicks and Claw's gestures to act. App Access
 * limits apply exactly as they do to API clients.
 */
class AndroidScreen(private val context: Context) : AgentScreen {

    /** Nodes of the last read; an action's id is an index into this list. */
    private var nodes: List<AccessibilityNodeInfo> = emptyList()

    private fun service(): ClawAccessibilityService =
        ClawAccessibilityService.instance ?: throw IllegalStateException("Claw's accessibility service is off")

    /** The app the last open action launched. */
    private var opened: AppMatch.App? = null

    override fun snapshot(): AgentScreen.Snapshot {
        val service = service()
        val fg = service.foreground()
        val pkg = fg["package"] as String?
        val label = fg["label"] as String?
        val blocked = AccessGate.appBlocked(context)
        if (blocked != null) {
            nodes = emptyList()
            return AgentScreen.Snapshot(pkg, label, emptyList(), emptyList(), null, blocked, signature(pkg, emptyList(), emptyList()))
        }
        var read = mutableListOf<AccessibilityNodeInfo>()
        var full = service.dumpUiMap(nodes = read)
        var elements = ScreenText.elements(UiTreeFilter.interactiveOnly(full))
        // A screen that is still loading can read as empty; give it a moment before the model sees it.
        var tries = 0
        while (elements.isEmpty() && tries++ < 3) {
            Thread.sleep(700)
            read = mutableListOf()
            full = service.dumpUiMap(nodes = read)
            elements = ScreenText.elements(UiTreeFilter.interactiveOnly(full))
        }
        nodes = read
        val texts = ScreenText.visibleTexts(full)
        val height = ScreenCaptureManager.getScreenMetrics(context).height
        val name = ScreenText.screenName(full, fg["windowTitle"] as String?, height)
        return AgentScreen.Snapshot(pkg, label, elements, texts, name, null, signature(pkg, elements.map { it.line }, texts))
    }

    override fun perform(action: AgentAction, before: AgentScreen.Snapshot): AgentScreen.Result {
        val service = service()
        ClawAccessibilityService.clearFailure()
        val (ok, detail) = when (action) {
            is AgentAction.Tap -> {
                val node = nodes.getOrNull(action.id) ?: return AgentScreen.Result(false, "No element [${action.id}]")
                service.clickNode(node) to "ok"
            }
            is AgentAction.Type -> {
                val node = nodes.getOrNull(action.id) ?: return AgentScreen.Result(false, "No element [${action.id}]")
                when (val r = service.setNodeText(node, action.text)) {
                    is ClawAccessibilityService.SetNodeTextResult.Done -> true to "typed"
                    ClawAccessibilityService.SetNodeTextResult.Gone -> false to "the field is gone"
                    is ClawAccessibilityService.SetNodeTextResult.NotEditable -> false to "that is not a text field"
                    ClawAccessibilityService.SetNodeTextResult.Failed -> false to "the app refused the text"
                }
            }
            is AgentAction.Scroll -> {
                val m = ScreenCaptureManager.getScreenMetrics(context)
                service.swipeDirection(action.direction, m.width, m.height) to "ok"
            }
            AgentAction.Back -> service.pressBack() to "ok"
            AgentAction.Home -> service.pressHome() to "ok"
            AgentAction.Wait -> {
                Thread.sleep(1500)
                true to "waited"
            }
            is AgentAction.Open -> { opened = null; open(service, action.app) }
            else -> return AgentScreen.Result(false, "Not an action on the screen")
        }
        if (!ok) {
            val why = ClawAccessibilityService.takeFailure() ?: detail
            return AgentScreen.Result(false, why, service.activePackage())
        }
        val after = settle(if (action is AgentAction.Open) 1200L else 350L)
        val app = opened
        if (action is AgentAction.Open && app != null && app.packageName == before.appPackage && after == before.signature) {
            return AgentScreen.Result(false, "${app.label} is already open on this screen. Use the elements on the screen",
                service.activePackage(), after)
        }
        return AgentScreen.Result(true, detail, service.activePackage(), after)
    }

    /** Waits [first] ms, then until two reads in a row match (at most about 2 s). Returns the last signature. */
    private fun settle(first: Long): String? {
        Thread.sleep(first)
        var last: String? = null
        val deadline = System.currentTimeMillis() + 2000
        while (true) {
            val sig = try { quickSignature() } catch (_: Exception) { null }
            if (sig != null && sig == last) return sig
            last = sig
            if (System.currentTimeMillis() > deadline) return sig
            Thread.sleep(250)
        }
    }

    private fun quickSignature(): String {
        val service = service()
        val pkg = service.activePackage()
        if (AccessGate.appBlocked(context) != null) return signature(pkg, emptyList(), emptyList())
        val full = service.dumpUiMap()
        val lines = ScreenText.elements(UiTreeFilter.interactiveOnly(full)).map { it.line }
        return signature(pkg, lines, ScreenText.visibleTexts(full))
    }

    private fun signature(pkg: String?, lines: List<String>, texts: List<String>): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update((pkg ?: "").toByteArray())
        lines.forEach { md.update(0); md.update(it.toByteArray()) }
        texts.take(80).forEach { md.update(1); md.update(it.toByteArray()) }
        return md.digest().take(12).joinToString("") { "%02x".format(it) }
    }

    /** Apps with a launcher icon. */
    private fun launcherApps(): List<AppMatch.App> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0).map {
            AppMatch.App(it.loadLabel(pm).toString(), it.activityInfo.packageName)
        }.distinctBy { it.packageName }
    }

    override fun findApp(name: String, exact: Boolean): AppMatch.App? {
        val apps = launcherApps()
        return if (exact) AppMatch.pickExact(name, apps) else AppMatch.pick(name, apps)
    }

    private fun open(service: ClawAccessibilityService, query: String): Pair<Boolean, String> {
        val pm = context.packageManager
        val apps = launcherApps()
        val app = AppMatch.pick(query, apps) ?: run {
            val close = AppMatch.suggest(query, apps)
            return false to if (close.isEmpty()) {
                "No app called \"$query\". Go home and look in the app drawer"
            } else {
                "No app called \"$query\". Similar: " + close.joinToString(", ") { "${it.label} (${it.packageName})" }
            }
        }
        opened = app
        AccessGate.launchBlocked(context, app.packageName)?.let { return false to it }
        val intent = pm.getLaunchIntentForPackage(app.packageName) ?: return false to "${app.label} can't be opened"
        // Back to the app's first screen, like a fresh start, but without clearing its task.
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        ClawAccessibilityService.noteAction()
        return try {
            service.startActivity(intent)
            true to "opened ${app.label}"
        } catch (e: Exception) {
            false to "Android wouldn't open ${app.label}: ${e.message}"
        }
    }

    override fun screenshotJpeg(): ByteArray? {
        val bitmap = OverlayGate.withoutOverlay {
            (if (ScreenCaptureManager.isGranted) ScreenCaptureManager.captureScreenshot(context) else null)
                ?: ClawAccessibilityService.instance?.takeScreenshot()
        } ?: return null
        val width = 720
        val scaled = if (bitmap.width > width) {
            Bitmap.createScaledBitmap(bitmap, width, bitmap.height * width / bitmap.width, true).also { bitmap.recycle() }
        } else bitmap
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
        scaled.recycle()
        return out.toByteArray()
    }
}
