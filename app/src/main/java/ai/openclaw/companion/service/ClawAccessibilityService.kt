package ai.openclaw.companion.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import ai.openclaw.companion.agent.ui.AgentOverlay
import ai.openclaw.companion.agent.ui.OverlayGate
import ai.openclaw.companion.model.TreeNode
import ai.openclaw.companion.server.ClickTarget
import ai.openclaw.companion.server.EditKeys
import ai.openclaw.companion.server.UiVisibility
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ClawAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ClawAccessibilityService? = null
            private set

        private val actions = java.util.concurrent.atomic.AtomicLong(0)

        /**
         * Counts everything that acts on the screen: gestures, keys, clicks, typing, app launches.
         * A parse remembers this count, and its ids expire once it moves on.
         */
        val actionSeq: Long get() = actions.get()

        /** Call before anything that may change the screen. */
        fun noteAction() {
            actions.incrementAndGet()
        }

        private const val LIFE_TAG = "ClawAccessibility"
        private const val NO_WINDOW = "No app window is active to read."
        private const val NO_FOCUS = "No text field has input focus. Tap or click the field first."

        private val failure = ThreadLocal<String?>()

        /**
         * Why the last action on this thread returned false, then forgets it. Each HTTP
         * request runs on its own thread, so one request never sees another's reason.
         */
        fun takeFailure(): String? = failure.get().also { failure.remove() }

        fun clearFailure() = failure.remove()

        internal fun fail(reason: String): Boolean {
            failure.set(reason)
            return false
        }

        fun isEnabled(context: android.content.Context): Boolean {
            val expected = ComponentName(context, ClawAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.contains(expected.flattenToString())
        }
    }

    override fun onServiceConnected() {
        instance = this
        android.util.Log.i(LIFE_TAG, "Accessibility service connected")
        AgentOverlay.attach(this)
    }

    // Logged so an exported logcat shows when and over which app the service went away.
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        android.util.Log.w(LIFE_TAG, "Accessibility service unbound; last app on screen: $activePkg")
        return super.onUnbind(intent)
    }

    /**
     * Root of the app on screen. Like rootInActiveWindow, except that when Claw's own floating
     * panel has focus (you are typing a command) it is the app's window under it: the panel
     * is never part of what /ui reports or the agent reads.
     */
    fun appRoot(): AccessibilityNodeInfo? {
        val root = try { rootInActiveWindow } catch (_: Exception) { null }
        val type = try { root?.window?.type } catch (_: Exception) { null }
        if (root != null && type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return root
        return try {
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }?.root
        } catch (_: Exception) {
            null
        }
    }

    @Volatile
    private var activePkg: String? = null
    @Volatile
    private var activePkgAtMs = 0L

    /**
     * Package of the app in the active window (the one taking input), or null when there is
     * none. [maxAgeMs] > 0 reuses a look taken that recently, for the fast input port.
     */
    fun activePackage(maxAgeMs: Long = 0): String? {
        val now = android.os.SystemClock.uptimeMillis()
        if (maxAgeMs > 0 && activePkgAtMs != 0L && now - activePkgAtMs <= maxAgeMs) return activePkg
        val pkg = try { appRoot()?.packageName?.toString() } catch (_: Exception) { null }
        activePkg = pkg
        activePkgAtMs = now
        return pkg
    }

    /**
     * The app on screen: package, app name, its window title when Android gives one, and
     * whether the keyboard is open. For the top of GET /ui and GET /parse.
     */
    fun foreground(): Map<String, Any?> {
        val pkg = activePackage()
        var title: String? = null
        var keyboard = false
        try {
            val appWindowId = appRoot()?.windowId
            for (w in windows) {
                if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) keyboard = true
                if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    (w.id == appWindowId || (appWindowId == null && w.isActive))) {
                    title = w.title?.toString()?.takeIf { it.isNotBlank() }
                }
            }
        } catch (_: Exception) {}
        val label = pkg?.let {
            try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, 0)).toString()
            } catch (_: Exception) { null }
        }
        return linkedMapOf(
            "package" to pkg,
            "label" to label,
            "windowTitle" to title,
            "keyboardOpen" to keyboard
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Event processing handled on demand via UI queries
    }

    override fun onInterrupt() {
        // No-op
    }

    // Continuous gesture state (touchDown -> touchMove -> touchUp)
    private val strokeLock = Any()
    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var activeStrokeX: Float = 0f
    private var activeStrokeY: Float = 0f

    override fun onDestroy() {
        synchronized(strokeLock) {
            activeStroke = null
        }
        instance = null
        android.util.Log.w(LIFE_TAG, "Accessibility service destroyed; last app on screen: $activePkg")
        AgentOverlay.detach()
        super.onDestroy()
    }

    // ─── Native Screenshot (Android 11+ / API 30+) ─────────────

    fun takeScreenshot(timeoutMs: Long = 3000): Bitmap? = OverlayGate.withoutOverlay { takeScreenshotRaw(timeoutMs) }

    private fun takeScreenshotRaw(timeoutMs: Long): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val latch = CountDownLatch(1)
            val resultRef = AtomicReference<Bitmap?>(null)

            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshotResult: ScreenshotResult) {
                            try {
                                val hwBuffer = screenshotResult.hardwareBuffer
                                val colorSpace = screenshotResult.colorSpace
                                val swBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                                    ?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBuffer.close()
                                resultRef.set(swBitmap)
                            } catch (_: Exception) {
                            } finally {
                                latch.countDown()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            latch.countDown()
                        }
                    }
                )
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
                return resultRef.get()
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    // ─── UI Tree ──────────────────────────────────────────────

    /**
     * Single-pass direct map serialization: bypasses intermediate TreeNode object allocation
     * and redundant trimTree passes, cutting GC pauses and memory allocations dramatically.
     *
     * When [nodes] is given, every node read is added to it and its index is written as the
     * node's "id", so POST /ui/set can find the node again by that id.
     *
     * Bounds are clipped to the screen. Nodes the user can't see get "visibleToUser": false, and
     * interactive nodes drawn under a later clickable node get "coveredBy" (see [UiVisibility]).
     */
    fun dumpUiMap(
        maxDepth: Int = 50,
        pruneEmpty: Boolean = false,
        nodes: MutableList<AccessibilityNodeInfo>? = null
    ): Map<String, Any?> {
        val root = appRoot() ?: return mapOf("className" to "empty", "text" to "No active window")
        val rect = Rect()
        val screen = ScreenCaptureManager.getScreenMetrics(this)
        val map = buildNodeMap(root, 0, maxDepth, pruneEmpty, rect, nodes, screen.width, screen.height)
        UiVisibility.markCovered(map)
        return map
    }

    private fun buildNodeMap(
        node: AccessibilityNodeInfo,
        depth: Int,
        maxDepth: Int,
        pruneEmpty: Boolean,
        rect: Rect,
        nodes: MutableList<AccessibilityNodeInfo>?,
        screenWidth: Int,
        screenHeight: Int
    ): Map<String, Any?> {
        val id = nodes?.let { it.add(node); it.size - 1 }
        val className = node.className?.toString()?.takeLastWhile { it != '.' } ?: ""
        val text = node.text?.toString()?.take(200) ?: ""
        val contentDesc = node.contentDescription?.toString()?.take(200) ?: ""
        val viewId = node.viewIdResourceName?.toString() ?: ""

        node.getBoundsInScreen(rect)
        // Clip to the screen; a node with nothing on screen keeps its (ordered) raw bounds,
        // so a client can still tell which way to scroll to reach it.
        val raw = UiVisibility.normalize(rect.left, rect.top, rect.right, rect.bottom)
        val onScreen = UiVisibility.clip(raw, screenWidth, screenHeight)
        val visible = node.isVisibleToUser && onScreen != null
        val bounds = (onScreen ?: raw).wire()

        val children = mutableListOf<Map<String, Any?>>()
        if (depth < maxDepth) {
            val childCount = node.childCount
            for (i in 0 until childCount) {
                val child = node.getChild(i) ?: continue
                val childMap = buildNodeMap(child, depth + 1, maxDepth, pruneEmpty, rect, nodes, screenWidth, screenHeight)
                if (pruneEmpty && childMap.isEmpty()) {
                    continue
                }
                children.add(childMap)
            }
        }

        val isClickable = node.isClickable
        val isScrollable = node.isScrollable

        // If pruning empty nodes: prune pure non-interactive structural containers without content
        if (pruneEmpty && text.isEmpty() && contentDesc.isEmpty() && viewId.isEmpty() && !isClickable && !isScrollable && children.isEmpty()) {
            return emptyMap()
        }

        val result = mutableMapOf<String, Any?>()
        if (id != null) result["id"] = id
        result.putAll(mapOf(
            "className" to className,
            "text" to text,
            "contentDescription" to contentDesc,
            "viewId" to viewId,
            "bounds" to bounds,
            "clickable" to isClickable,
            "scrollable" to isScrollable,
            "enabled" to node.isEnabled
        ))
        if (!visible) result["visibleToUser"] = false

        if (node.isCheckable) result["checked"] = node.isChecked
        if (node.isSelected) result["selected"] = true
        // Extra action flags, only written when true, so filter=interactive can see every
        // node an agent can act on (not just clickable/scrollable ones).
        if (node.isLongClickable) result["longClickable"] = true
        if (node.isEditable) result["editable"] = true
        if (node.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id }) {
            result["adjustable"] = true
        }
        if (children.isNotEmpty()) {
            result["children"] = children
        }

        return result
    }

    /** Editable fields, plus custom views that say they accept ACTION_SET_TEXT. */
    private fun canSetText(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }

    sealed interface SetNodeTextResult {
        /** [text] is the field's text read back after the change; null for password fields. */
        data class Done(val text: String?, val password: Boolean) : SetNodeTextResult
        object Gone : SetNodeTextResult
        data class NotEditable(val className: String) : SetNodeTextResult
        object Failed : SetNodeTextResult
    }

    /**
     * Sets a node's text with ACTION_SET_TEXT: no tap, no keyboard. The node comes from the
     * latest GET /ui read; it is refreshed first so a node that has left the screen is reported.
     */
    fun setNodeText(node: AccessibilityNodeInfo, text: String): SetNodeTextResult {
        val alive = try { node.refresh() } catch (_: Exception) { false }
        if (!alive) return SetNodeTextResult.Gone
        if (!canSetText(node)) {
            return SetNodeTextResult.NotEditable(node.className?.toString()?.takeLastWhile { it != '.' } ?: "")
        }
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        val ok = try {
            act(node, AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Exception) {
            false
        }
        if (!ok) return SetNodeTextResult.Failed
        try { node.refresh() } catch (_: Exception) {}
        val password = node.isPassword
        // An emptied field may report its hint as its text; read it as empty.
        val now = if (node.isShowingHintText) "" else node.text?.toString()
        return SetNodeTextResult.Done(if (password) null else now, password)
    }

    fun dumpUiTree(): TreeNode {
        val root = appRoot() ?: return TreeNode("empty", "No active window", "", "", "")
        return buildTree(root)
    }

    private fun buildTree(node: AccessibilityNodeInfo, depth: Int = 0): TreeNode {
        val children = mutableListOf<TreeNode>()
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                children.add(buildTree(child, depth + 1))
            }
        }

        return TreeNode(
            className = node.className?.toString() ?: "",
            text = node.text?.toString() ?: "",
            contentDescription = node.contentDescription?.toString() ?: "",
            viewIdResourceName = node.viewIdResourceName?.toString() ?: "",
            bounds = run {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                "${rect.left},${rect.top},${rect.right},${rect.bottom}"
            },
            clickable = node.isClickable,
            scrollable = node.isScrollable,
            checked = if (node.isCheckable) node.isChecked else null,
            enabled = node.isEnabled,
            focusable = node.isFocusable,
            selected = node.isSelected,
            depth = depth,
            children = children
        )
    }

    // ─── Gestures ─────────────────────────────────────────────

    private fun clearActiveStroke() {
        synchronized(strokeLock) {
            activeStroke = null
        }
    }

    fun tap(x: Int, y: Int, duration: Long = 50, async: Boolean = false): Boolean {
        if (x < 0 || y < 0) return fail("Coordinates must be 0 or more, got $x,$y.")
        clearActiveStroke()
        val safeDur = duration.coerceIn(1L, 60_000L)
        return try {
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, safeDur))
                .build()
            OverlayGate.passThrough(listOf(x to y)) { dispatchGestureInternal(gesture, safeDur, async) }
        } catch (e: Exception) {
            fail("Android would not build the gesture: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, duration: Long = 300, async: Boolean = false): Boolean {
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return fail("Coordinates must be 0 or more.")
        clearActiveStroke()
        val safeDur = duration.coerceIn(1L, 60_000L)
        return try {
            val path = Path().apply {
                moveTo(x1.toFloat(), y1.toFloat())
                lineTo(x2.toFloat(), y2.toFloat())
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, safeDur))
                .build()
            OverlayGate.passThrough(listOf(x1 to y1, x2 to y2)) { dispatchGestureInternal(gesture, safeDur, async) }
        } catch (e: Exception) {
            fail("Android would not build the gesture: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun longPress(x: Int, y: Int, duration: Long = 500, async: Boolean = false): Boolean {
        if (x < 0 || y < 0) return fail("Coordinates must be 0 or more, got $x,$y.")
        clearActiveStroke()
        val safeDur = duration.coerceIn(1L, 60_000L)
        return try {
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, safeDur))
                .build()
            OverlayGate.passThrough(listOf(x to y)) { dispatchGestureInternal(gesture, safeDur, async) }
        } catch (e: Exception) {
            fail("Android would not build the gesture: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun multiTap(points: List<Pair<Int, Int>>, duration: Long = 25, async: Boolean = true): Boolean {
        if (points.isEmpty()) return false
        clearActiveStroke()
        val safeDur = duration.coerceIn(1L, 60_000L)
        val maxStrokes = GestureDescription.getMaxStrokeCount().coerceAtLeast(1)
        return try {
            val builder = GestureDescription.Builder()
            var added = 0
            for ((px, py) in points) {
                if (added >= maxStrokes) break
                if (px < 0 || py < 0) continue
                val path = Path().apply { moveTo(px.toFloat(), py.toFloat()) }
                builder.addStroke(GestureDescription.StrokeDescription(path, 0, safeDur))
                added++
            }
            if (added == 0) return false
            OverlayGate.passThrough(points) { dispatchGestureInternal(builder.build(), safeDur, async) }
        } catch (_: Exception) {
            false
        }
    }

    fun touchDown(x: Int, y: Int, stepDuration: Long = 50, async: Boolean = true): Boolean {
        if (x < 0 || y < 0) return false
        val safeDur = stepDuration.coerceIn(1L, 60_000L)
        synchronized(strokeLock) {
            return try {
                val fx = x.toFloat()
                val fy = y.toFloat()
                val path = Path().apply { moveTo(fx, fy) }
                val stroke = GestureDescription.StrokeDescription(path, 0, safeDur, true)
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val ok = dispatchGestureInternal(gesture, safeDur, async)
                if (ok) {
                    activeStroke = stroke
                    activeStrokeX = fx
                    activeStrokeY = fy
                } else {
                    activeStroke = null
                }
                ok
            } catch (_: Exception) {
                activeStroke = null
                false
            }
        }
    }

    fun touchMove(x: Int, y: Int, stepDuration: Long = 50, async: Boolean = true): Boolean {
        if (x < 0 || y < 0) return false
        val safeDur = stepDuration.coerceIn(1L, 60_000L)
        synchronized(strokeLock) {
            val prev = activeStroke ?: return touchDown(x, y, safeDur, async)
            return try {
                val fx = x.toFloat()
                val fy = y.toFloat()
                val path = Path().apply {
                    moveTo(activeStrokeX, activeStrokeY)
                    if (fx != activeStrokeX || fy != activeStrokeY) {
                        lineTo(fx, fy)
                    }
                }
                val next = prev.continueStroke(path, 0, safeDur, true)
                val gesture = GestureDescription.Builder().addStroke(next).build()
                val ok = dispatchGestureInternal(gesture, safeDur, async)
                if (ok) {
                    activeStroke = next
                    activeStrokeX = fx
                    activeStrokeY = fy
                } else {
                    activeStroke = null
                }
                ok
            } catch (_: Exception) {
                activeStroke = null
                touchDown(x, y, safeDur, async)
            }
        }
    }

    fun touchUp(x: Int, y: Int, stepDuration: Long = 10, async: Boolean = true): Boolean {
        if (x < 0 || y < 0) return false
        val safeDur = stepDuration.coerceIn(1L, 60_000L)
        synchronized(strokeLock) {
            val prev = activeStroke
            activeStroke = null
            if (prev == null) {
                return tap(x, y, safeDur, async)
            }
            return try {
                val fx = x.toFloat()
                val fy = y.toFloat()
                val path = Path().apply {
                    moveTo(activeStrokeX, activeStrokeY)
                    if (fx != activeStrokeX || fy != activeStrokeY) {
                        lineTo(fx, fy)
                    }
                }
                val endStroke = prev.continueStroke(path, 0, safeDur, false)
                val gesture = GestureDescription.Builder().addStroke(endStroke).build()
                dispatchGestureInternal(gesture, safeDur, async)
            } catch (_: Exception) {
                false
            }
        }
    }

    /** Same meaning as POST /scroll: "down" brings the content below into view. */
    fun swipeDirection(direction: String, displayWidth: Int = 1080, displayHeight: Int = 2400): Boolean {
        val s = ai.openclaw.companion.server.ScrollGesture.forDirection(direction, displayWidth, displayHeight)
            ?: return false
        return swipe(s.x1, s.y1, s.x2, s.y2)
    }

    // ─── Node Actions ──────────────────────────────────────────

    fun findNodeById(viewId: String): AccessibilityNodeInfo? {
        val root = appRoot() ?: return null
        // Try native lookup first (fastest Binder call)
        try {
            val nativeMatches = root.findAccessibilityNodeInfosByViewId(viewId)
            if (!nativeMatches.isNullOrEmpty()) {
                return nativeMatches[0]
            }
        } catch (_: Exception) {}
        // Fallback to substring recursive search
        return findNodeByIdRecursive(root, viewId)
    }

    private fun findNodeByIdRecursive(node: AccessibilityNodeInfo, viewId: String): AccessibilityNodeInfo? {
        if (node.viewIdResourceName?.contains(viewId) == true) return node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                val found = findNodeByIdRecursive(child, viewId)
                if (found != null) {
                    return found
                }
            }
        }
        return null
    }

    fun findNodesByText(text: String): List<AccessibilityNodeInfo> {
        val root = appRoot() ?: return emptyList()
        try {
            val nativeMatches = root.findAccessibilityNodeInfosByText(text)
            if (!nativeMatches.isNullOrEmpty()) {
                return nativeMatches
            }
        } catch (_: Exception) {}
        val results = mutableListOf<AccessibilityNodeInfo>()
        findNodesByTextRecursive(root, text, results)
        return results
    }

    private fun findNodesByTextRecursive(node: AccessibilityNodeInfo, text: String, results: MutableList<AccessibilityNodeInfo>) {
        if (node.text?.toString()?.contains(text, ignoreCase = true) == true ||
            node.contentDescription?.toString()?.contains(text, ignoreCase = true) == true) {
            results.add(node)
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                findNodesByTextRecursive(child, text, results)
            }
        }
    }

    /** What POST /ui/click by text or viewId did: [data] names the node it matched and clicked. */
    data class ClickOutcome(val success: Boolean, val data: Map<String, Any?>, val error: String?)

    /**
     * Click by text or viewId the way a person would: pick a match the user can see, then click
     * its nearest clickable ancestor (a label inside a row clicks the row). See ClickTarget.
     */
    fun clickMatching(viewId: String?, text: String?): ClickOutcome {
        val query = viewId ?: text ?: return ClickOutcome(false, emptyMap(), "Provide viewId or text.")
        val root = appRoot() ?: return ClickOutcome(false, emptyMap(), NO_WINDOW)
        val matches = if (viewId != null) findNodesById(root, viewId) else findNodesByText(query)
        val screen = ScreenCaptureManager.getScreenMetrics(this)
        val candidates = matches.mapIndexed { i, node ->
            val r = Rect().also { node.getBoundsInScreen(it) }
            val box = UiVisibility.clip(UiVisibility.normalize(r.left, r.top, r.right, r.bottom), screen.width, screen.height)
            val label = node.text?.toString() ?: node.contentDescription?.toString()
            ClickTarget.Candidate(
                index = i,
                visible = node.isVisibleToUser && box != null,
                exact = viewId != null || label?.trim()?.equals(query.trim(), ignoreCase = true) == true,
                clickableDepth = clickableDepth(node),
                box = box
            )
        }
        val noun = if (viewId != null) "viewId \"$viewId\"" else "\"$query\""
        return when (val choice = ClickTarget.pick(noun, candidates)) {
            is ClickTarget.Choice.None -> ClickOutcome(false, mapOf("matches" to matches.size), choice.reason)
            is ClickTarget.Choice.Node -> {
                val match = matches[choice.index]
                val target = ancestor(match, choice.depth) ?: match
                val info = mapOf(
                    "method" to "node",
                    "matches" to matches.size,
                    "matched" to describe(match),
                    "clicked" to describe(target)
                )
                if (act(target, AccessibilityNodeInfo.ACTION_CLICK)) ClickOutcome(true, info, null)
                else ClickOutcome(false, info, takeFailure())
            }
            is ClickTarget.Choice.Tap -> {
                val match = matches[choice.index]
                val info = mapOf(
                    "method" to "tap",
                    "matches" to matches.size,
                    "matched" to describe(match),
                    "tapped" to listOf(choice.x, choice.y)
                )
                if (tap(choice.x, choice.y)) ClickOutcome(true, info, null)
                else ClickOutcome(false, info, takeFailure())
            }
        }
    }

    private fun findNodesById(root: AccessibilityNodeInfo, viewId: String): List<AccessibilityNodeInfo> {
        try {
            val native = root.findAccessibilityNodeInfosByViewId(viewId)
            if (!native.isNullOrEmpty()) return native
        } catch (_: Exception) {}
        return listOfNotNull(findNodeByIdRecursive(root, viewId))
    }

    /** Steps up to the nearest enabled clickable node (0 = itself), or null within 8 levels. */
    private fun clickableDepth(node: AccessibilityNodeInfo): Int? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth <= 8) {
            if (current.isClickable && current.isEnabled) return depth
            current = current.parent
            depth++
        }
        return null
    }

    private fun ancestor(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        repeat(depth) { current = current?.parent }
        return current
    }

    private fun describe(node: AccessibilityNodeInfo): Map<String, Any?> {
        val r = Rect().also { node.getBoundsInScreen(it) }
        return mapOf(
            "text" to (node.text?.toString() ?: node.contentDescription?.toString()),
            "className" to node.className?.toString()?.substringAfterLast('.'),
            "viewId" to node.viewIdResourceName,
            "bounds" to "${r.left},${r.top},${r.right},${r.bottom}"
        )
    }

    /**
     * Clicks a node from a UI read the way a person would: its nearest clickable ancestor
     * (a label inside a row clicks the row), or a tap on its centre when nothing above it
     * is clickable. For the agent, which names nodes by id.
     */
    fun clickNode(node: AccessibilityNodeInfo): Boolean {
        val alive = try { node.refresh() } catch (_: Exception) { false }
        if (!alive) return fail("That element is no longer on screen.")
        val depth = clickableDepth(node)
        if (depth != null) {
            val target = ancestor(node, depth)
            if (target != null && act(target, AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        val r = Rect().also { node.getBoundsInScreen(it) }
        val screen = ScreenCaptureManager.getScreenMetrics(this)
        val box = UiVisibility.clip(UiVisibility.normalize(r.left, r.top, r.right, r.bottom), screen.width, screen.height)
            ?: return fail("That element is off screen. Scroll to it first.")
        return tap((box.left + box.right) / 2, (box.top + box.bottom) / 2)
    }

    fun clickNode(viewId: String): Boolean {
        val node = findNodeById(viewId) ?: return fail("No node with viewId \"$viewId\" on screen.")
        return act(node, AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun setText(viewId: String, text: String): Boolean {
        val node = findNodeById(viewId) ?: return fail("No node with viewId \"$viewId\" on screen.")
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return act(node, AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun typeIntoFocusedNode(text: String): Boolean {
        val root = appRoot() ?: return fail(NO_WINDOW)
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return fail(NO_FOCUS)
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return act(focused, AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scrollNode(viewId: String, direction: Int): Boolean {
        val node = findNodeById(viewId) ?: return fail("No node with viewId \"$viewId\" on screen.")
        val action = if (direction == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return act(node, action)
    }

    fun pressBack(): Boolean {
        return globalAction(GLOBAL_ACTION_BACK)
    }

    fun pressHome(): Boolean {
        return globalAction(GLOBAL_ACTION_HOME)
    }

    fun pressRecents(): Boolean {
        return globalAction(GLOBAL_ACTION_RECENTS)
    }

    fun pressNotifications(): Boolean {
        return globalAction(GLOBAL_ACTION_NOTIFICATIONS)
    }

    fun pressQuickSettings(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            globalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        } else globalAction(GLOBAL_ACTION_NOTIFICATIONS)
    }

    /** Presses the keyboard's action key (Enter, Send, Search) in the focused text field. Android 11+. */
    fun pressEnter(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return fail("enter needs Android 11 or newer.")
        val root = appRoot() ?: return fail(NO_WINDOW)
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return fail(NO_FOCUS)
        if (act(focused, AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return true
        return fail("The focused field has no enter action (it may be a single-line field with no search or send key).")
    }

    /**
     * An editing key (backspace, arrows, select all, ...) in the focused text field, [repeat]
     * times. Uses the accessibility input method, so Android 13 or newer.
     */
    fun pressEditKey(key: EditKeys.Key, repeat: Int = 1): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return fail("Editing keys like ${key.name.lowercase()} need Android 13 or newer.")
        }
        val ic = editorConnection() ?: return false
        val times = repeat.coerceIn(1, EditKeys.MAX_REPEAT)
        noteAction()
        return try {
            for (i in 0 until times) {
                if (key in EditKeys.MENU_KEYS) {
                    ic.performContextMenuAction(menuId(key))
                } else {
                    val code = keyCode(key)
                    val now = android.os.SystemClock.uptimeMillis()
                    ic.sendKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, code, 0))
                    ic.sendKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, code, 0))
                }
            }
            true
        } catch (e: Exception) {
            fail("The text field did not take ${key.name.lowercase()}: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Type [text] at the cursor of the focused field, keeping what is there (Android 13+). */
    fun insertText(text: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return fail("mode insert needs Android 13 or newer. Use mode replace with the whole text.")
        }
        val ic = editorConnection() ?: return false
        noteAction()
        return try {
            ic.commitText(text, 1, null)
            true
        } catch (e: Exception) {
            fail("The text field did not take the text: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.TIRAMISU)
    private fun editorConnection(): android.accessibilityservice.InputMethod.AccessibilityInputConnection? {
        val ime = inputMethod ?: run {
            fail("Android has not connected Claw Companion's text input. Turn its accessibility service off and on, then try again.")
            return null
        }
        val ic = ime.currentInputConnection
        if (ic == null || !ime.currentInputStarted) {
            fail(NO_FOCUS)
            return null
        }
        return ic
    }

    private fun menuId(key: EditKeys.Key): Int = when (key) {
        EditKeys.Key.SELECT_ALL -> android.R.id.selectAll
        EditKeys.Key.CUT -> android.R.id.cut
        EditKeys.Key.COPY -> android.R.id.copy
        else -> android.R.id.paste
    }

    private fun keyCode(key: EditKeys.Key): Int = when (key) {
        EditKeys.Key.BACKSPACE -> android.view.KeyEvent.KEYCODE_DEL
        EditKeys.Key.DELETE -> android.view.KeyEvent.KEYCODE_FORWARD_DEL
        EditKeys.Key.LEFT -> android.view.KeyEvent.KEYCODE_DPAD_LEFT
        EditKeys.Key.RIGHT -> android.view.KeyEvent.KEYCODE_DPAD_RIGHT
        EditKeys.Key.UP -> android.view.KeyEvent.KEYCODE_DPAD_UP
        EditKeys.Key.DOWN -> android.view.KeyEvent.KEYCODE_DPAD_DOWN
        EditKeys.Key.TAB -> android.view.KeyEvent.KEYCODE_TAB
        EditKeys.Key.MOVE_HOME -> android.view.KeyEvent.KEYCODE_MOVE_HOME
        EditKeys.Key.MOVE_END -> android.view.KeyEvent.KEYCODE_MOVE_END
        EditKeys.Key.ESCAPE -> android.view.KeyEvent.KEYCODE_ESCAPE
        else -> android.view.KeyEvent.KEYCODE_SPACE
    }

    fun pressPowerDialog(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            globalAction(GLOBAL_ACTION_POWER_DIALOG)
        } else fail("The power menu needs Android 11 or newer.")
    }

    // ─── Internal ──────────────────────────────────────────────

    private fun globalAction(action: Int): Boolean {
        noteAction()
        if (performGlobalAction(action)) return true
        return fail("Android refused the ${globalActionName(action)} action.")
    }

    private fun globalActionName(action: Int): String = when (action) {
        GLOBAL_ACTION_BACK -> "back"
        GLOBAL_ACTION_HOME -> "home"
        GLOBAL_ACTION_RECENTS -> "recents"
        GLOBAL_ACTION_NOTIFICATIONS -> "notifications"
        GLOBAL_ACTION_QUICK_SETTINGS -> "quick settings"
        else -> "global ($action)"
    }

    /** performAction on a node, counted as an action on the screen. */
    private fun act(node: AccessibilityNodeInfo, action: Int, args: Bundle? = null): Boolean {
        noteAction()
        val done = if (args == null) node.performAction(action) else node.performAction(action, args)
        if (done) return true
        val what = when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> "a click"
            AccessibilityNodeInfo.ACTION_SET_TEXT -> "new text"
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> "a scroll"
            else -> "the action"
        }
        val where = node.className?.toString()?.substringAfterLast('.') ?: "node"
        return fail("The app refused $what on that $where${if (node.isEnabled) "" else " (it is disabled)"}.")
    }

    private fun dispatchGestureInternal(gesture: GestureDescription, duration: Long, async: Boolean = false): Boolean {
        noteAction()
        if (async) {
            return dispatchGesture(gesture, null, null) ||
                fail("Android refused the gesture. The service may have lost its gesture permission; turn Claw Companion's accessibility off and on.")
        }
        var dispatched = false
        val latch = CountDownLatch(1)
        val waitTimeout = (duration + 1000).coerceAtLeast(2000)
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                dispatched = true
                latch.countDown()
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                dispatched = false
                latch.countDown()
            }
        }, null)
        if (!accepted) return fail("Android refused the gesture. The service may have lost its gesture permission; turn Claw Companion's accessibility off and on.")
        if (!latch.await(waitTimeout, TimeUnit.MILLISECONDS)) {
            return fail("The gesture did not finish within $waitTimeout ms.")
        }
        return dispatched || fail("The gesture was cancelled before it finished (another touch or gesture got in the way).")
    }
}
