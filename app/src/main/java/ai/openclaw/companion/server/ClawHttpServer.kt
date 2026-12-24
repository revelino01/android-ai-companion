package ai.openclaw.companion.server

import android.accessibilityservice.AccessibilityService
import android.content.*
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Settings
import android.provider.Telephony
import android.view.accessibility.AccessibilityNodeInfo
import ai.openclaw.companion.access.AccessGate
import ai.openclaw.companion.access.AccessPolicy
import ai.openclaw.companion.access.AccessSettings
import ai.openclaw.companion.model.*
import ai.openclaw.companion.parse.ParseStore
import ai.openclaw.companion.parse.ScreenParser
import ai.openclaw.companion.MainActivity
import ai.openclaw.companion.service.ClawAccessibilityService
import ai.openclaw.companion.service.ClawForegroundService
import ai.openclaw.companion.service.ClawNotificationListener
import ai.openclaw.companion.service.ScreenCaptureManager
import ai.openclaw.companion.uitree.UiTreeStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ClawHttpServer(port: Int, private val context: Context) : NanoHTTPD("127.0.0.1", port) {

    companion object {
        private const val MAX_BODY_BYTES = 4 * 1024 * 1024

        /** Routes that see or control the app on screen; App access limits apply to them. */
        private val APP_ROUTES = setOf("/ui", "/ui/find", "/screenshot", "/parse")
    }

    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val startedAtMs = System.currentTimeMillis()
    private val parseStore = ParseStore()
    private val uiTreeStore = UiTreeStore<AccessibilityNodeInfo>()

    override fun serve(session: IHTTPSession): Response {
        // Handle CORS preflight
        if (session.method == Method.OPTIONS) {
            return newFixedLengthResponse(Response.Status.OK, "text/plain", "").apply {
                addHeader("Access-Control-Allow-Origin", "*")
                addHeader("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
                addHeader("Access-Control-Allow-Headers", "Content-Type")
                addHeader("Access-Control-Max-Age", "86400")
            }
        }

        val uri = session.uri ?: return errorResponse(400, "No URI")
        val method = session.method
        // Keep-alive connections reuse this thread; drop any reason a previous request left.
        ClawAccessibilityService.clearFailure()

        return try {
            val params = parseParams(session)
            accessGate(uri, method)?.let { return it }
            when {
                // ─── Health ─────────────────────────────────
                uri == "/" || uri == "/health" -> json(ApiResponse(true, mapOf(
                    "status" to "running",
                    "port" to listeningPort,
                    "framePort" to ClawForegroundService.actualFramePort,
                    "inputPort" to ClawForegroundService.actualInputPort,
                    "accessibility" to (ClawAccessibilityService.instance != null),
                    "notificationListener" to (ClawNotificationListener.instance != null),
                    "captureGranted" to ScreenCaptureManager.isGranted,
                    "captureWarm" to ScreenCaptureManager.isWarm(),
                    "parse" to ScreenParser.AVAILABLE,
                    "appLimits" to AccessSettings.current(context).mode.wire,
                    "uptime" to ((System.currentTimeMillis() - startedAtMs) / 1000L)
                )))

                // ─── UI Tree ────────────────────────────────
                uri == "/ui" && method == Method.GET -> getUiTree(params)
                uri == "/ui/find" && method == Method.POST -> findNode(session)

                // ─── Single actions: removed, use /batch ────
                uri in removedRoutes -> removedRoute(uri)

                // ─── Intents ────────────────────────────────
                uri == "/intent" && method == Method.POST -> launchIntent(session)

                // ─── Screenshot ─────────────────────────────
                uri == "/screenshot" && method == Method.GET -> screenshot(params)
                uri == "/screenshot/grant" && method == Method.GET -> requestScreenshotGrant()
                uri == "/screenshot/release" && method == Method.POST -> releaseScreenshot()

                // ─── Screen Parsing (OmniParser V2) ─────────
                uri == "/parse" && method == Method.GET -> parseScreen(params)

                // ─── Batch (every action on the screen) ─────
                uri == "/batch" && method == Method.POST -> runBatch(session)

                // ─── Notifications ──────────────────────────
                uri == "/notifications" && method == Method.GET -> getNotifications()
                uri == "/notifications/dismiss" && method == Method.POST -> dismissNotification(session)
                uri == "/notifications/dismiss/all" && method == Method.POST -> dismissAllNotifications()

                // ─── SMS ────────────────────────────────────
                uri == "/sms" && method == Method.GET -> getSms(params)
                uri == "/sms/send" && method == Method.POST -> sendSms(session)

                // ─── Contacts ──────────────────────────────
                uri == "/contacts" && method == Method.GET -> getContacts(params)

                // ─── Call Log ──────────────────────────────
                uri == "/calls" && method == Method.GET -> getCallLog(params)

                // ─── Clipboard ─────────────────────────────
                uri == "/clipboard" && method == Method.GET -> getClipboard()
                uri == "/clipboard" && method == Method.POST -> setClipboard(session)

                // ─── Device Info ────────────────────────────
                uri == "/device" && method == Method.GET -> getDeviceInfo()

                // ─── Packages ──────────────────────────────
                uri == "/packages" && method == Method.GET -> getPackages(params)

                // ─── Settings Database ──────────────────────
                uri.startsWith("/settings/") && method == Method.GET -> getSettings(uri, params)
                uri.startsWith("/settings/") && method == Method.POST -> writeSetting(uri, session)
                uri.startsWith("/settings/") && method == Method.DELETE -> deleteSetting(uri, params, session)

                // ─── Service Control ────────────────────────
                uri == "/stop" && method == Method.POST -> stopService()

                else -> errorResponse(404, "Not found: $uri")
            }
        } catch (e: Exception) {
            errorResponse(500, e.message ?: "Internal error")
        }
    }

    // ─── App access ───────────────────────────────────────────

    /**
     * Limits set on Claw Companion's App access screen. /intent and /batch check
     * inside, because back/home/recents and the app being opened need their own rules.
     */
    private fun accessGate(uri: String, method: Method): Response? {
        val feature = when {
            uri == "/sms" -> AccessPolicy.Feature.SMS_READ
            uri == "/sms/send" -> AccessPolicy.Feature.SMS_SEND
            uri == "/contacts" -> AccessPolicy.Feature.CONTACTS
            uri == "/calls" -> AccessPolicy.Feature.CALL_LOG
            uri.startsWith("/notifications") -> AccessPolicy.Feature.NOTIFICATIONS
            uri == "/clipboard" -> AccessPolicy.Feature.CLIPBOARD
            uri.startsWith("/settings/") && method != Method.GET -> AccessPolicy.Feature.SETTINGS_WRITE
            else -> null
        }
        if (feature != null) return AccessGate.featureBlocked(context, feature)?.let { errorResponse(403, it) }
        if (uri in APP_ROUTES) return AccessGate.appBlocked(context)?.let { errorResponse(403, it) }
        return null
    }

    // ─── UI Tree ──────────────────────────────────────────────

    private fun getUiTree(params: Map<String, String>): Response {
        // filter is required, with no default: the caller must choose all or interactive.
        val mode = when (val parsed = UiTreeFilter.parse(params[UiTreeFilter.PARAM])) {
            is UiTreeFilter.Parsed.Error -> return errorResponse(400, parsed.message)
            is UiTreeFilter.Parsed.Ok -> parsed.mode
        }
        val service = ClawAccessibilityService.instance
            ?: return errorResponse(503, "Accessibility service not enabled")
        val maxDepth = params["depth"]?.toIntOrNull() ?: 50
        val prune = params["prune"]?.toBooleanStrictOrNull() ?: false
        return json(ApiResponse(true, readUiTree(service, mode, maxDepth, prune)))
    }

    /**
     * Reads the tree and keeps its nodes under a new treeId, for ui_click and ui_set in /batch.
     * Shared by GET /ui and /batch. Every node read gets an "id" (its index here).
     */
    private fun readUiTree(
        service: ClawAccessibilityService, mode: UiTreeFilter.Mode, maxDepth: Int = 50, prune: Boolean = false
    ): Map<String, Any?> {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val treeMap = when (mode) {
            UiTreeFilter.Mode.ALL -> service.dumpUiMap(maxDepth, prune, nodes)
            // prune does not apply: non-interactive nodes are dropped anyway, and their
            // text is still needed to label clickable containers.
            UiTreeFilter.Mode.INTERACTIVE -> UiTreeFilter.interactiveOnly(service.dumpUiMap(maxDepth, false, nodes))
        }
        val treeId = uiTreeStore.store(nodes)
        val data = linkedMapOf<String, Any?>("treeId" to treeId, "app" to service.foreground())
        data.putAll(treeMap)
        return data
    }

    /** A node of the latest tree read, or why it can't be used. */
    private fun treeNode(treeId: String, id: Int): Pair<AccessibilityNodeInfo?, BatchRunner.Outcome?> =
        when (val found = uiTreeStore.lookup(treeId, id)) {
            is UiTreeStore.Lookup.Found -> found.node to null
            is UiTreeStore.Lookup.Stale -> null to BatchRunner.Outcome(false, error =
                if (found.latestTreeId == null) "No UI tree read yet. Read it with GET /ui or a {\"ui\":true} step first."
                else "UI tree $treeId is not the latest (${found.latestTreeId}). Read the tree again.", status = 409)
            is UiTreeStore.Lookup.NoSuchNode -> null to BatchRunner.Outcome(false, error =
                if (found.count == 0) "$treeId has no nodes. Read the tree again."
                else "No node $id in $treeId (ids 0..${found.count - 1}).", status = 400)
        }

    private fun setTreeNode(service: ClawAccessibilityService, treeId: String, id: Int, text: String): BatchRunner.Outcome {
        val (node, problem) = treeNode(treeId, id)
        if (node == null) return problem!!
        return when (val result = service.setNodeText(node, text)) {
            is ClawAccessibilityService.SetNodeTextResult.Done -> BatchRunner.Outcome(true, linkedMapOf(
                "text" to result.text,
                "password" to result.password
            ))
            ClawAccessibilityService.SetNodeTextResult.Gone ->
                BatchRunner.Outcome(false, error = "Node $id is no longer on screen. Read the tree again.", status = 409)
            is ClawAccessibilityService.SetNodeTextResult.NotEditable ->
                BatchRunner.Outcome(false, error = "Node $id (${result.className}) is not editable.", status = 400)
            ClawAccessibilityService.SetNodeTextResult.Failed ->
                BatchRunner.Outcome(false, error = "The app refused to set text on node $id. Tap the field and use a type step instead.", status = 500)
        }
    }

    private fun clickTreeNode(service: ClawAccessibilityService, treeId: String, id: Int): BatchRunner.Outcome {
        val (node, problem) = treeNode(treeId, id)
        if (node == null) return problem!!
        val out = service.clickTreeNode(node)
        return BatchRunner.Outcome(out.success, out.data, out.error)
    }

    private fun findNode(session: IHTTPSession): Response {
        val service = ClawAccessibilityService.instance
            ?: return errorResponse(503, "Accessibility service not enabled")

        val req = parseBody(session, FindRequest::class.java) ?: return errorResponse(400, "Invalid request")

        val results = mutableListOf<Map<String, Any?>>()
        if (req.viewId != null) {
            val node = service.findNodeById(req.viewId)
            if (node != null) {
                results.add(mapOf<String, Any?>(
                    "viewId" to node.viewIdResourceName,
                    "text" to node.text?.toString(),
                    "bounds" to run {
                        val rect = Rect()
                        node.getBoundsInScreen(rect)
                        "${rect.left},${rect.top},${rect.right},${rect.bottom}"
                    },
                    "clickable" to node.isClickable
                ))
            }
        }
        if (req.text != null) {
            val nodes = service.findNodesByText(req.text)
            for (node in nodes) {
                results.add(mapOf<String, Any?>(
                    "viewId" to node.viewIdResourceName,
                    "text" to node.text?.toString(),
                    "bounds" to run {
                        val rect = Rect()
                        node.getBoundsInScreen(rect)
                        "${rect.left},${rect.top},${rect.right},${rect.bottom}"
                    },
                    "clickable" to node.isClickable
                ))
            }
        }
        return json(ApiResponse(true, results))
    }

    // ─── Removed action routes ────────────────────────────────

    /** Single action routes that were replaced by POST /batch, with the step to use instead. */
    private val removedRoutes = mapOf(
        "/tap" to """{"tap":{"x":540,"y":1200}}""",
        "/swipe" to """{"swipe":{"x1":540,"y1":1800,"x2":540,"y2":600,"duration":300}}""",
        "/longpress" to """{"longpress":{"x":540,"y":1200,"duration":800}}""",
        "/scroll" to """{"scroll":"down"}""",
        "/press" to """{"press":"back"} or {"press":{"key":"backspace","repeat":3}}""",
        "/type" to """{"type":"hello"} or {"type":{"text":"hello","viewId":"...","mode":"insert"}}""",
        "/ui/click" to """{"ui_click":{"text":"Send"}} or {"ui_click":{"treeId":"u7","id":4}}""",
        "/ui/set" to """{"ui_set":{"treeId":"u7","id":4,"text":"hello"}}""",
        "/parse/tap" to """{"tap":{"parseId":"p41","id":7}}"""
    )

    private fun removedRoute(uri: String): Response = errorResponse(410,
        "$uri was removed: every action goes through POST /batch now, even a single one. " +
        "Send {\"steps\":[${removedRoutes[uri]}]}. The answer ends with the screen it left (\"after\":\"ui\" by default).")

    /** Used by /batch. Returns null for an unknown key name. */
    private fun pressByName(service: ClawAccessibilityService, key: String, repeat: Int = 1): Boolean? =
        when (key.lowercase()) {
            "back" -> service.pressBack()
            "home" -> service.pressHome()
            "recents", "overview" -> service.pressRecents()
            "notifications" -> service.pressNotifications()
            "quick_settings", "settings" -> service.pressQuickSettings()
            "power" -> service.pressPowerDialog()
            "enter" -> service.pressEnter()
            else -> EditKeys.resolve(key)?.let { service.pressEditKey(it, repeat) }
        }

    // ─── Intents ───────────────────────────────────────────────

    private fun launchIntent(session: IHTTPSession): Response {
        val req = parseBody(session, IntentRequest::class.java) ?: return errorResponse(400, "Invalid request")
        val spec = BatchRunner.Launch(req.`package`, req.uri, req.action, req.className, req.extras ?: emptyMap())
        val out = launch(spec)
        return if (out.ok) json(ApiResponse(true, out.data))
        else errorResponse(out.status ?: 400, out.error ?: "Failed to launch")
    }

    /** Starts an activity for /intent and the launch step of /batch. */
    private fun launch(req: BatchRunner.Launch): BatchRunner.Outcome {
        fun bad(msg: String, status: Int = 400) = BatchRunner.Outcome(false, error = msg, status = status)
        try {
            val intent = when {
                req.action != null -> Intent(req.action).apply {
                    req.uri?.let { data = Uri.parse(it) }
                }
                req.uri != null -> Intent(Intent.ACTION_VIEW, Uri.parse(req.uri))
                req.pkg != null -> {
                    context.packageManager.getLaunchIntentForPackage(req.pkg)
                        ?: Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_LAUNCHER)
                            setPackage(req.pkg)
                        }
                }
                else -> return bad("Provide action, uri, or package")
            }

            req.pkg?.let { intent.setPackage(it) }
            req.className?.let { cls ->
                val pkg = req.pkg ?: return bad("Provide package when specifying className")
                intent.component = ComponentName(pkg, cls)
            }
            req.extras.forEach { (key, value) ->
                intent.putExtra(key, value)
            }

            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val target = intent.component?.packageName ?: intent.`package`
                ?: context.packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                    ?.activityInfo?.packageName
                    ?.takeIf { it != "android" }   // the app chooser: the app picked there is checked once it opens
            if (AccessSettings.current(context).appLimitsOn) {
                AccessGate.launchBlocked(context, target)?.let { return bad(it, 403) }
            }
            ClawAccessibilityService.noteAction()
            context.startActivity(intent)
            return BatchRunner.Outcome(true, linkedMapOf(
                "action" to (intent.action ?: ""),
                "uri" to (req.uri ?: ""),
                "package" to (req.pkg ?: ""),
                "opened" to target
            ))
        } catch (e: Exception) {
            return bad("Failed to launch: ${e.message}")
        }
    }


    // ─── Screenshot ────────────────────────────────────────────

    private fun screenshot(params: Map<String, String>): Response {
        if (!ScreenCaptureManager.isGranted) {
            return errorResponse(403, "Screenshot not granted. Turn the server off and on in Claw Companion to enable screen capture.")
        }
        val formatParam = params["format"]?.lowercase() ?: "jpeg"
        val quality = params["quality"]?.toIntOrNull()?.coerceIn(10, 100) ?: 80

        val scale = params["scale"]?.toFloatOrNull()?.coerceIn(0.1f, 1.0f)
        var reqWidth = params["width"]?.toIntOrNull()?.takeIf { it > 0 }
        var reqHeight = params["height"]?.toIntOrNull()?.takeIf { it > 0 }
        val screen = ScreenCaptureManager.getScreenMetrics(context)
        val region = when (val r = ScreenshotRegion.parse(params["region"], screen.width, screen.height)) {
            null -> null
            is ScreenshotRegion.Parsed.Error -> return errorResponse(400, r.message)
            is ScreenshotRegion.Parsed.Ok -> r.box
        }
        if (region != null) {
            if (formatParam == "raw") return errorResponse(400, "region works with format=jpeg, png or webp, not raw.")
            return regionScreenshot(region, screen.width, screen.height, formatParam, quality, scale, reqWidth, reqHeight)
        }
        if (scale != null && reqWidth == null && reqHeight == null) {
            reqWidth = (screen.width * scale).toInt().coerceAtLeast(1)
            reqHeight = (screen.height * scale).toInt().coerceAtLeast(1)
        }

        if (formatParam == "raw") {
            return when (val res = ScreenCaptureManager.acquireFrame(context, reqWidth, reqHeight)) {
                is ScreenCaptureManager.AcquireResult.Frame -> res.lease.use { lease ->
                    val s = lease.slot
                    val copy = s.data.copyOf(s.byteLength)
                    newFixedLengthResponse(
                        Response.Status.OK,
                        "application/octet-stream",
                        ByteArrayInputStream(copy),
                        copy.size.toLong()
                    ).apply {
                        addHeader("Access-Control-Allow-Origin", "*")
                        addHeader("Cache-Control", "no-cache")
                        addHeader("X-Frame-Width", s.width.toString())
                        addHeader("X-Frame-Height", s.height.toString())
                        addHeader("X-Frame-Stride", s.rowStride.toString())
                        addHeader("X-Frame-Seq", s.seq.toString())
                        addHeader("X-Native-Width", s.nativeWidth.toString())
                        addHeader("X-Native-Height", s.nativeHeight.toString())
                    }
                }
                is ScreenCaptureManager.AcquireResult.NotGranted ->
                    errorResponse(403, ScreenCaptureManager.lastError ?: "Screenshot not granted")
                is ScreenCaptureManager.AcquireResult.Error ->
                    errorResponse(500, res.message)
                is ScreenCaptureManager.AcquireResult.Unchanged ->
                    newFixedLengthResponse(Response.Status.NOT_MODIFIED, "text/plain", "")
            }
        }

        val bitmap = ScreenCaptureManager.captureScreenshot(context, reqWidth, reqHeight)
            ?: ClawAccessibilityService.instance?.takeScreenshot()
            ?: return errorResponse(500, ScreenCaptureManager.lastError ?: "Capture failed")

        val (compressFormat, mimeType) = compressFormatFor(formatParam)

        val full = UiVisibility.Box(0, 0, screen.width, screen.height)
        return encodedImage(bitmap, compressFormat, mimeType, quality,
            ScreenshotRegion.headers(full, bitmap.width, bitmap.height, screen.width, screen.height))
    }

    private fun compressFormatFor(formatParam: String): Pair<Bitmap.CompressFormat, String> = when (formatParam) {
        "png" -> Pair(Bitmap.CompressFormat.PNG, "image/png")
        "webp" -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Pair(Bitmap.CompressFormat.WEBP_LOSSY, "image/webp")
            } else {
                @Suppress("DEPRECATION")
                Pair(Bitmap.CompressFormat.WEBP, "image/webp")
            }
        }
        else -> Pair(Bitmap.CompressFormat.JPEG, "image/jpeg")
    }

    /** Compress, recycle [bitmap] and answer with the mapping headers. */
    private fun encodedImage(
        bitmap: Bitmap, compressFormat: Bitmap.CompressFormat, mimeType: String, quality: Int,
        headers: Map<String, String>
    ): Response {
        val stream = ByteArrayOutputStream()
        bitmap.compress(compressFormat, quality, stream)
        bitmap.recycle()

        val bytes = stream.toByteArray()
        return newFixedLengthResponse(
            Response.Status.OK,
            mimeType,
            ByteArrayInputStream(bytes),
            bytes.size.toLong()
        ).apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Cache-Control", "no-cache")
            headers.forEach { (k, v) -> addHeader(k, v) }
        }
    }

    /** GET /screenshot?region=l,t,r,b: capture at full size, crop, then size the crop. */
    private fun regionScreenshot(
        region: UiVisibility.Box, screenWidth: Int, screenHeight: Int,
        formatParam: String, quality: Int, scale: Float?, width: Int?, height: Int?
    ): Response {
        val bitmap = ScreenCaptureManager.captureScreenshot(context, null, null)
            ?: ClawAccessibilityService.instance?.takeScreenshot()
            ?: return errorResponse(500, ScreenCaptureManager.lastError ?: "Capture failed")
        val plan = ScreenshotRegion.plan(region, screenWidth, screenHeight, bitmap.width, bitmap.height, scale, width, height)
        val crop = Bitmap.createBitmap(bitmap, plan.cropLeft, plan.cropTop, plan.cropWidth, plan.cropHeight)
        val out = if (plan.outWidth == crop.width && plan.outHeight == crop.height) crop
            else Bitmap.createScaledBitmap(crop, plan.outWidth, plan.outHeight, true).also { if (it !== crop) crop.recycle() }
        if (out !== bitmap) bitmap.recycle()
        val (compressFormat, mimeType) = compressFormatFor(formatParam)
        return encodedImage(out, compressFormat, mimeType, quality,
            ScreenshotRegion.headers(region, out.width, out.height, screenWidth, screenHeight))
    }

    private fun parseScreen(params: Map<String, String>): Response {
        if (!ScreenParser.AVAILABLE) {
            return errorResponse(501, "This build has no screen parser. Install the -parse APK.")
        }
        val format = params["format"]?.lowercase() ?: "json"
        if (format != "json" && format != "lines") {
            return errorResponse(400, "Unknown format: $format (use json or lines)")
        }
        val snapshot = when (val r = runParse()) {
            is ParseRun.Ok -> r.snapshot
            is ParseRun.Err -> return errorResponse(r.code, r.message)
        }

        val app = ClawAccessibilityService.instance?.foreground()
        if (format == "lines") {
            return newFixedLengthResponse(
                Response.Status.OK,
                "text/plain; charset=utf-8",
                ParseStore.formatLines(snapshot)
            ).apply {
                addHeader("Access-Control-Allow-Origin", "*")
                (app?.get("package") as? String)?.let { addHeader("X-App-Package", it) }
            }
        }

        val data = linkedMapOf<String, Any?>("app" to app)
        data.putAll(parseJson(snapshot))
        return json(ApiResponse(true, data))
    }

    private sealed class ParseRun {
        class Ok(val snapshot: ParseStore.Snapshot) : ParseRun()
        class Err(val code: Int, val message: String) : ParseRun()
    }

    /** Parses the screen and keeps the result as the latest parse. Shared by /parse and /batch. */
    private fun runParse(): ParseRun {
        if (!ScreenParser.AVAILABLE) {
            return ParseRun.Err(501, "This build has no screen parser. Install the -parse APK.")
        }
        // Taken before the capture: anything that acts on the screen after this expires the parse.
        val actionSeq = ClawAccessibilityService.actionSeq
        // No explicit size: resizing would disturb frame-stream clients sharing the VirtualDisplay.
        val bitmap = (if (ScreenCaptureManager.isGranted) ScreenCaptureManager.captureScreenshot(context) else null)
            ?: ClawAccessibilityService.instance?.takeScreenshot()
            ?: return ParseRun.Err(503, "No screen capture available. Grant screen capture or enable the Accessibility Service.")

        val startedMs = System.currentTimeMillis()
        val dims = ScreenCaptureManager.getScreenMetrics(context)
        val items = try {
            val scaleX = dims.width.toFloat() / bitmap.width
            val scaleY = dims.height.toFloat() / bitmap.height
            ScreenParser.parse(context, bitmap).mapIndexed { id, element ->
                ParseStore.Item(
                    id = id,
                    type = element.type,
                    text = element.text ?: "",
                    left = (element.box.left * scaleX).toInt(),
                    top = (element.box.top * scaleY).toInt(),
                    right = (element.box.right * scaleX).toInt(),
                    bottom = (element.box.bottom * scaleY).toInt()
                )
            }
        } catch (e: OutOfMemoryError) {
            return ParseRun.Err(500, "Not enough memory to parse the screen")
        } finally {
            bitmap.recycle()
        }

        // Kept on the phone so a /batch tap step can tap an element by its id.
        return ParseRun.Ok(parseStore.store(dims.width, dims.height, System.currentTimeMillis() - startedMs, items, actionSeq))
    }

    private fun parseJson(snapshot: ParseStore.Snapshot): Map<String, Any?> = mapOf(
        "parseId" to snapshot.parseId,
        "width" to snapshot.width,
        "height" to snapshot.height,
        "elapsedMs" to snapshot.elapsedMs,
        "elements" to snapshot.items.map { item ->
            mapOf(
                "id" to item.id,
                "type" to item.type,
                "text" to item.text,
                "bounds" to "${item.left},${item.top},${item.right},${item.bottom}",
                "center" to listOf(item.centerX, item.centerY)
            )
        }
    )

    // ─── Batch ────────────────────────────────────────────────

    private fun runBatch(session: IHTTPSession): Response {
        val service = ClawAccessibilityService.instance
            ?: return errorResponse(503, "Accessibility service not enabled")

        val body = try {
            readBodyString(session)?.let { gson.fromJson(it, Map::class.java) }
        } catch (_: Exception) {
            null
        }

        // The app the last launch step opened, so the settle after it can wait for its window.
        var launched: String? = null
        val runner = BatchRunner(object : BatchRunner.Device {
            override val parseAvailable: Boolean get() = ScreenParser.AVAILABLE
            override fun blockedFor(step: BatchRunner.Step?): String? = when {
                step is BatchRunner.Step.Press && AccessSettings.current(context).isEscapeKey(step.key) -> null
                // launch checks the app being opened, like /intent.
                step is BatchRunner.Step.Open -> null
                else -> AccessGate.appBlocked(context)
            }
            override fun tap(x: Int, y: Int): Boolean = service.tap(x, y)
            override fun longPress(x: Int, y: Int, durationMs: Long): Boolean = service.longPress(x, y, durationMs)
            override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
                service.swipe(x1, y1, x2, y2, durationMs)
            override fun scroll(direction: String, viewId: String?): Boolean {
                // "down" means the same with or without a viewId: bring the content below into view.
                if (viewId != null) {
                    val action = if (direction == "up" || direction == "left") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    return service.scrollNode(viewId, action)
                }
                val dims = ScreenCaptureManager.getScreenMetrics(context)
                val s = ScrollGesture.forDirection(direction, dims.width, dims.height) ?: return false
                return service.swipe(s.x1, s.y1, s.x2, s.y2)
            }
            override fun press(key: String, repeat: Int): Boolean? {
                // Editing keys repeat inside one call; other keys are pressed again once the screen settles.
                if (EditKeys.resolve(key) != null) return pressByName(service, key, repeat)
                if (repeat > BatchRunner.MAX_KEY_REPEAT) {
                    return ClawAccessibilityService.fail("Press $key at most ${BatchRunner.MAX_KEY_REPEAT} times in one step; repeat goes up to ${BatchRunner.MAX_REPEAT} only for editing keys.")
                }
                for (n in 1..repeat) {
                    if (n > 1) service.awaitSettled(600)
                    when (pressByName(service, key)) {
                        null -> return null
                        false -> return false
                        true -> {}
                    }
                }
                return true
            }
            override fun type(text: String, viewId: String?, insert: Boolean): Boolean = when {
                insert -> service.insertText(text)
                viewId != null -> service.setText(viewId, text)
                else -> service.typeIntoFocusedNode(text)
            }
            override fun clickMatching(text: String?, viewId: String?): BatchRunner.Outcome {
                val out = service.clickMatching(viewId, text)
                return BatchRunner.Outcome(out.success, out.data, out.error)
            }
            override fun clickNode(treeId: String, id: Int): BatchRunner.Outcome = clickTreeNode(service, treeId, id)
            override fun setNode(treeId: String, id: Int, text: String): BatchRunner.Outcome = setTreeNode(service, treeId, id, text)
            override fun launch(spec: BatchRunner.Launch): BatchRunner.Outcome =
                this@ClawHttpServer.launch(spec).also { launched = it.data["opened"] as String? }
            override fun lastFailure(): String? = ClawAccessibilityService.takeFailure()
            override fun sleep(ms: Long) = Thread.sleep(ms)
            override fun settle(maxMs: Long, afterLaunch: Boolean): BatchRunner.Settled {
                val (ms, quiet) = if (afterLaunch) {
                    service.awaitSettled(maxOf(maxMs, ClawAccessibilityService.SETTLE_LAUNCH_MS), true, launched)
                } else {
                    service.awaitSettled(maxMs)
                }
                return BatchRunner.Settled(ms, quiet)
            }
            override fun readUi(all: Boolean): BatchRunner.Read = try {
                val data = readUiTree(service, if (all) UiTreeFilter.Mode.ALL else UiTreeFilter.Mode.INTERACTIVE)
                BatchRunner.Read.Ok(data["treeId"] as String?, data)
            } catch (e: Exception) {
                BatchRunner.Read.Failed("Could not read the UI tree: ${e.message ?: e.javaClass.simpleName}")
            }
            override fun parse(): BatchRunner.Read = when (val r = runParse()) {
                is ParseRun.Ok -> BatchRunner.Read.Ok(r.snapshot.parseId,
                    linkedMapOf<String, Any?>("app" to service.foreground()).apply { putAll(parseJson(r.snapshot)) })
                is ParseRun.Err -> BatchRunner.Read.Failed(r.message)
            }
            override fun screenshot(): BatchRunner.Outcome = batchScreenshot()
            override fun resolve(parseId: String, id: Int): BatchRunner.Resolved =
                when (val found = parseStore.lookup(parseId, id, ClawAccessibilityService.actionSeq)) {
                    is ParseStore.Lookup.Found -> BatchRunner.Resolved.At(found.item.centerX, found.item.centerY)
                    is ParseStore.Lookup.Expired -> BatchRunner.Resolved.Stale(ParseStore.expiredMessage(found.parseId))
                    is ParseStore.Lookup.Stale -> BatchRunner.Resolved.Stale(
                        if (found.latestParseId == null) "No parse on record, call GET /parse first"
                        else "Screen changed, parse again ($parseId is not the latest parse)"
                    )
                    is ParseStore.Lookup.NoSuchElement -> BatchRunner.Resolved.Failed(
                        if (found.count == 0) "$parseId found no elements"
                        else "No element $id in $parseId (ids are 0 to ${found.count - 1})"
                    )
                }
        })

        val plan = try {
            runner.plan(body)
        } catch (e: BatchRunner.Invalid) {
            return errorResponse(e.code, e.message ?: "Invalid batch")
        }
        val result = runner.run(plan)
        return json(ApiResponse(result.success, result.data, result.error))
    }

    /**
     * "after":"screenshot" in /batch: a half-size JPEG as base64, with the screen size so
     * a client can turn image pixels into device pixels (multiply by screenWidth / width).
     */
    private fun batchScreenshot(): BatchRunner.Outcome {
        val screen = ScreenCaptureManager.getScreenMetrics(context)
        val w = (screen.width / 2).coerceAtLeast(1)
        val h = (screen.height / 2).coerceAtLeast(1)
        // No explicit capture size: resizing would disturb frame-stream clients sharing the VirtualDisplay.
        val bitmap = (if (ScreenCaptureManager.isGranted) ScreenCaptureManager.captureScreenshot(context) else null)
            ?: ClawAccessibilityService.instance?.takeScreenshot()
            ?: return BatchRunner.Outcome(false, error = ScreenCaptureManager.lastError
                ?: "No screen capture available. Grant screen capture or use \"after\":\"ui\".")
        val out = if (bitmap.width > w * 1.2) Bitmap.createScaledBitmap(bitmap, w, h, true).also { if (it !== bitmap) bitmap.recycle() } else bitmap
        val stream = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 70, stream)
        val data = linkedMapOf<String, Any?>(
            "format" to "jpeg",
            "width" to out.width,
            "height" to out.height,
            "screenWidth" to screen.width,
            "screenHeight" to screen.height,
            "base64" to android.util.Base64.encodeToString(stream.toByteArray(), android.util.Base64.NO_WRAP)
        )
        out.recycle()
        return BatchRunner.Outcome(true, data)
    }

    private fun releaseScreenshot(): Response {
        ScreenCaptureManager.releaseVirtualDisplay()
        return json(ApiResponse(true, mapOf("captureWarm" to false)))
    }

    private fun requestScreenshotGrant(): Response {
        ScreenCaptureManager.releaseProjection()
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("request_media_projection", true)
        }
        context.startActivity(intent)
        return json(ApiResponse(true, mapOf("message" to "Permission dialog opened. Approve it, then retry /screenshot.")))
    }

    // ─── Notifications ─────────────────────────────────────────

    private fun getNotifications(): Response {
        val notifications = ClawNotificationListener.recentNotifications.toList()
        return json(ApiResponse(true, notifications))
    }

    private fun dismissNotification(session: IHTTPSession): Response {
        val listener = ClawNotificationListener.instance
            ?: return errorResponse(503, "Notification listener not enabled")

        val body = parseJsonBody(session)
            ?: return errorResponse(400, "Invalid request")
        val key = body["key"] ?: return errorResponse(400, "Missing key")
        val success = listener.dismissNotification(key)
        return json(ApiResponse(success))
    }

    private fun dismissAllNotifications(): Response {
        val listener = ClawNotificationListener.instance
            ?: return errorResponse(503, "Notification listener not enabled")
        val success = listener.dismissAll()
        return json(ApiResponse(success))
    }

    // ─── SMS ──────────────────────────────────────────────────

    private fun getSms(params: Map<String, String>): Response {
        val limit = params["limit"]?.toIntOrNull() ?: 25
        val conversations = mutableListOf<Map<String, Any?>>()

        try {
            val uri = Telephony.Sms.CONTENT_URI
            val projection = arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ
            )
            context.contentResolver.query(uri, projection, null, null, "${Telephony.Sms.DATE} DESC")?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)
                val readIdx = cursor.getColumnIndex(Telephony.Sms.READ)

                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    val type = if (typeIdx != -1) cursor.getInt(typeIdx) else 0
                    conversations.add(mapOf(
                        "id" to if (idIdx != -1) cursor.getString(idIdx) else "",
                        "address" to if (addrIdx != -1) cursor.getString(addrIdx) else "",
                        "body" to if (bodyIdx != -1) cursor.getString(bodyIdx) else "",
                        "date" to if (dateIdx != -1) cursor.getLong(dateIdx) else 0L,
                        "type" to when (type) {
                            Telephony.Sms.MESSAGE_TYPE_INBOX -> "received"
                            Telephony.Sms.MESSAGE_TYPE_SENT -> "sent"
                            else -> "other"
                        },
                        "read" to if (readIdx != -1) (cursor.getInt(readIdx) == 1) else false
                    ))
                    count++
                }
            }
        } catch (_: SecurityException) {
            return errorResponse(403, "SMS permission not granted")
        }

        return json(ApiResponse(true, conversations))
    }

    private fun sendSms(session: IHTTPSession): Response {
        val body = parseJsonBody(session)
            ?: return errorResponse(400, "Invalid request")
        val address = body["phone"] ?: body["address"] ?: return errorResponse(400, "Missing phone or address")
        val text = body["message"] ?: body["text"] ?: return errorResponse(400, "Missing message or text")

        return try {
            val smsManager = android.telephony.SmsManager.getDefault()
            smsManager.sendMultipartTextMessage(address, null, smsManager.divideMessage(text), null, null)
            json(ApiResponse(true))
        } catch (e: Exception) {
            errorResponse(500, "Failed to send SMS: ${e.message}")
        }
    }

    // ─── Contacts ─────────────────────────────────────────────

    private fun getContacts(params: Map<String, String>): Response {
        val limit = params["limit"]?.toIntOrNull() ?: 50
        val query = params["q"]
        val contacts = mutableListOf<Map<String, String?>>()

        try {
            val selection = if (query != null) {
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
            } else null
            val selectionArgs = if (query != null) arrayOf("%$query%") else null

            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE
                ),
                selection, selectionArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    contacts.add(mapOf(
                        "name" to cursor.getString(0),
                        "number" to cursor.getString(1),
                        "type" to when (cursor.getInt(2)) {
                            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "mobile"
                            ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "home"
                            ContactsContract.CommonDataKinds.Phone.TYPE_WORK -> "work"
                            else -> "other"
                        }
                    ))
                    count++
                }
            }
        } catch (_: SecurityException) {
            return errorResponse(403, "Contacts permission not granted")
        }

        return json(ApiResponse(true, contacts))
    }

    // ─── Call Log ─────────────────────────────────────────────

    private fun getCallLog(params: Map<String, String>): Response {
        val limit = params["limit"]?.toIntOrNull() ?: 25
        val calls = mutableListOf<Map<String, Any?>>()

        try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.TYPE, CallLog.Calls.CACHED_NAME),
                null, null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    calls.add(mapOf(
                        "number" to cursor.getString(0),
                        "date" to cursor.getLong(1),
                        "duration" to cursor.getString(2),
                        "type" to when (cursor.getInt(3)) {
                            CallLog.Calls.INCOMING_TYPE -> "incoming"
                            CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                            CallLog.Calls.MISSED_TYPE -> "missed"
                            else -> "other"
                        },
                        "name" to cursor.getString(4)
                    ))
                    count++
                }
            }
        } catch (_: SecurityException) {
            return errorResponse(403, "Call log permission not granted")
        }

        return json(ApiResponse(true, calls))
    }

    // ─── Clipboard ─────────────────────────────────────────────

    private fun <T> runWithClipboard(block: (ClipboardManager) -> T): T {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P || Looper.myLooper() != null) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            return block(clipboard)
        }
        // API 26-27 initializes an internal Handler on the calling thread's Looper
        val resultRef = AtomicReference<T>()
        val errorRef = AtomicReference<Throwable?>()
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                resultRef.set(block(clipboard))
            } catch (t: Throwable) {
                errorRef.set(t)
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(2, TimeUnit.SECONDS)) {
            throw IOException("Clipboard operation timed out")
        }
        errorRef.get()?.let { throw it }
        return resultRef.get()
    }

    private fun setClipboardText(text: String) {
        runWithClipboard { clipboard ->
            clipboard.setPrimaryClip(ClipData.newPlainText("ai_companion", text))
        }
    }

    private fun getClipboard(): Response {
        val text = runWithClipboard { clipboard ->
            val clip = clipboard.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0)?.text?.toString() ?: ""
            } else {
                ""
            }
        }
        return json(ApiResponse(true, mapOf("text" to text)))
    }

    private fun setClipboard(session: IHTTPSession): Response {
        val body = parseJsonBody(session)
            ?: return errorResponse(400, "Invalid request")
        val text = body["text"] ?: return errorResponse(400, "Missing text")

        setClipboardText(text)
        return json(ApiResponse(true))
    }

    // ─── Device Info ──────────────────────────────────────────

    private fun getDeviceInfo(): Response {
        val dims = ScreenCaptureManager.getScreenMetrics(context)
        return json(ApiResponse(true, mapOf(
            "brand" to Build.BRAND,
            "model" to Build.MODEL,
            "device" to Build.DEVICE,
            "sdk" to Build.VERSION.SDK_INT,
            "release" to Build.VERSION.RELEASE,
            "widthPixels" to dims.width,
            "heightPixels" to dims.height,
            "densityDpi" to dims.densityDpi,
            "packageName" to context.packageName
        )))
    }

    // ─── Packages ──────────────────────────────────────────────

    /** GET /packages?q=&offset=0&limit=100&launchable=true: one page, sorted by name, with the total. */
    private fun getPackages(params: Map<String, String>): Response {
        val paging = PackagePage.parse(params["offset"], params["limit"])
        if (paging is PackagePage.Parsed.Error) return errorResponse(400, paging.message)
        val ok = paging as PackagePage.Parsed.Ok
        val launchableOnly = params["launchable"]?.toBooleanStrictOrNull() ?: false
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val launchable = pm.queryIntentActivities(launcher, 0).map { it.activityInfo.packageName }.toSet()
        val apps = pm.getInstalledApplications(0).map {
            PackagePage.App(it.packageName, pm.getApplicationLabel(it).toString(), it.packageName in launchable)
        }
        return json(ApiResponse(true, PackagePage.page(apps, params["q"], launchableOnly, ok.offset, ok.limit)))
    }

    // ─── Settings Database ────────────────────────────────────

    private fun getSettingsNamespace(uri: String): String {
        return when {
            uri.startsWith("/settings/system") -> "system"
            uri.startsWith("/settings/secure") -> "secure"
            uri.startsWith("/settings/global") -> "global"
            else -> ""
        }
    }

    private fun canWriteSecureSettings(): Boolean {
        return context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun getSettings(uri: String, params: Map<String, String>): Response {
        val namespace = getSettingsNamespace(uri)
        if (namespace.isEmpty()) return errorResponse(400, "Invalid settings namespace. Use /settings/system, /settings/secure, or /settings/global")

        val key = params["key"]
        val prefix = params["prefix"]

        return try {
            if (key != null) {
                // Read single setting
                val value = when (namespace) {
                    "system" -> Settings.System.getString(context.contentResolver, key)
                    "secure" -> Settings.Secure.getString(context.contentResolver, key)
                    "global" -> Settings.Global.getString(context.contentResolver, key)
                    else -> null
                }
                val type = when {
                    value == null -> "null"
                    value.toIntOrNull() != null -> "int"
                    value.toFloatOrNull() != null -> "float"
                    else -> "string"
                }
                json(ApiResponse(true, mapOf(
                    "namespace" to namespace,
                    "key" to key,
                    "value" to value,
                    "type" to type
                )))
            } else {
                // List all settings with optional prefix filter
                val cursor = when (namespace) {
                    "system" -> context.contentResolver.query(Settings.System.CONTENT_URI, null, null, null, null)
                    "secure" -> context.contentResolver.query(Settings.Secure.CONTENT_URI, null, null, null, null)
                    "global" -> context.contentResolver.query(Settings.Global.CONTENT_URI, null, null, null, null)
                    else -> null
                }

                val settings = mutableListOf<Map<String, Any?>>()
                cursor?.use {
                    val nameIndex = it.getColumnIndex("name")
                    val valueIndex = it.getColumnIndex("value")
                    if (nameIndex != -1 && valueIndex != -1) {
                        while (it.moveToNext()) {
                            val name = it.getString(nameIndex) ?: continue
                            if (prefix == null || name.startsWith(prefix)) {
                                val value = it.getString(valueIndex)
                                val type = when {
                                    value == null -> "null"
                                    value.toIntOrNull() != null -> "int"
                                    value.toFloatOrNull() != null -> "float"
                                    else -> "string"
                                }
                                settings.add(mapOf(
                                    "key" to name,
                                    "value" to value,
                                    "type" to type
                                ))
                            }
                        }
                    }
                }
                json(ApiResponse(true, mapOf(
                    "namespace" to namespace,
                    "count" to settings.size,
                    "settings" to settings
                )))
            }
        } catch (e: Exception) {
            errorResponse(500, "Failed to read settings: ${e.message}")
        }
    }

    private fun writeSetting(uri: String, session: IHTTPSession): Response {
        val namespace = getSettingsNamespace(uri)
        if (namespace.isEmpty()) return errorResponse(400, "Invalid settings namespace. Use /settings/system, /settings/secure, or /settings/global")

        if (namespace == "system" && !Settings.System.canWrite(context)) {
            return errorResponse(403, "WRITE_SETTINGS not granted. Enable 'Modify system settings' for ${context.packageName}.")
        }
        if ((namespace == "secure" || namespace == "global") && !canWriteSecureSettings()) {
            return errorResponse(403, "WRITE_SECURE_SETTINGS not granted. Run: adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
        }

        val req = parseBody(session, SettingsWriteRequest::class.java) ?: return errorResponse(400, "Invalid request. Expected: {\"key\": \"...\", \"value\": \"...\", \"type\": \"string|int|float\"}")
        val key = req.key ?: return errorResponse(400, "Missing key")
        val value = req.value ?: return errorResponse(400, "Missing value")
        val type = (req.type ?: "string").lowercase()

        return try {
            val success = when (namespace) {
                "system" -> {
                    when (type) {
                        "int" -> Settings.System.putInt(context.contentResolver, key, value.toIntOrNull() ?: 0)
                        "float" -> Settings.System.putFloat(context.contentResolver, key, value.toFloatOrNull() ?: 0f)
                        else -> Settings.System.putString(context.contentResolver, key, value)
                    }
                }
                "secure" -> {
                    when (type) {
                        "int" -> Settings.Secure.putInt(context.contentResolver, key, value.toIntOrNull() ?: 0)
                        "float" -> Settings.Secure.putFloat(context.contentResolver, key, value.toFloatOrNull() ?: 0f)
                        else -> Settings.Secure.putString(context.contentResolver, key, value)
                    }
                }
                "global" -> {
                    when (type) {
                        "int" -> Settings.Global.putInt(context.contentResolver, key, value.toIntOrNull() ?: 0)
                        "float" -> Settings.Global.putFloat(context.contentResolver, key, value.toFloatOrNull() ?: 0f)
                        else -> Settings.Global.putString(context.contentResolver, key, value)
                    }
                }
                else -> false
            }
            if (success) {
                json(ApiResponse(true, mapOf(
                    "namespace" to namespace,
                    "key" to key,
                    "value" to value,
                    "type" to type
                )))
            } else {
                errorResponse(500, "Failed to write setting")
            }
        } catch (e: Exception) {
            errorResponse(500, "Failed to write setting: ${e.message}")
        }
    }

    private fun deleteSetting(uri: String, params: Map<String, String>, session: IHTTPSession): Response {
        val namespace = getSettingsNamespace(uri)
        if (namespace.isEmpty()) return errorResponse(400, "Invalid settings namespace. Use /settings/system, /settings/secure, or /settings/global")

        if (namespace == "system" && !Settings.System.canWrite(context)) {
            return errorResponse(403, "WRITE_SETTINGS not granted. Enable 'Modify system settings' for ${context.packageName}.")
        }
        if ((namespace == "secure" || namespace == "global") && !canWriteSecureSettings()) {
            return errorResponse(403, "WRITE_SECURE_SETTINGS not granted. Run: adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
        }

        val req = parseBody(session, SettingsDeleteRequest::class.java)
        val key = req?.key ?: params["key"]
            ?: return errorResponse(400, "Invalid request. Expected JSON {\"key\": \"...\"} or ?key=...")

        return try {
            val success = when (namespace) {
                "system" -> Settings.System.putString(context.contentResolver, key, "")
                "secure" -> Settings.Secure.putString(context.contentResolver, key, "")
                "global" -> Settings.Global.putString(context.contentResolver, key, "")
                else -> false
            }
            if (success) {
                json(ApiResponse(true, mapOf(
                    "namespace" to namespace,
                    "key" to key,
                    "deleted" to true,
                    "note" to "Setting set to empty string. True deletion not supported by Android Settings API."
                )))
            } else {
                errorResponse(500, "Failed to delete setting")
            }
        } catch (e: Exception) {
            errorResponse(500, "Failed to delete setting: ${e.message}")
        }
    }

    // ─── Service Control ───────────────────────────────────────

    private fun stopService(): Response {
        ScreenCaptureManager.releaseProjection()
        ClawForegroundService.setServiceEnabled(context, false)
        // Delay stop slightly so NanoHTTPD can flush this JSON response before closing the socket
        mainHandler.postDelayed({
            try {
                val intent = Intent(context, ClawForegroundService::class.java).apply {
                    action = ClawForegroundService.ACTION_STOP
                }
                context.startService(intent)
                context.stopService(Intent(context, ClawForegroundService::class.java))
            } catch (_: Exception) {}
        }, 150L)
        return json(ApiResponse(true, "Stopping service"))
    }

    // ─── Helpers ───────────────────────────────────────────────

    private fun parseParams(session: IHTTPSession): Map<String, String> {
        val params = mutableMapOf<String, String>()
        session.parms?.forEach { (k, v) -> params[k] = v }
        session.queryParameterString?.split("&")?.forEach { param ->
            val parts = param.split("=", limit = 2)
            if (parts.size == 2) {
                val decoded = try {
                    java.net.URLDecoder.decode(parts[1], "UTF-8")
                } catch (_: IllegalArgumentException) {
                    parts[1]
                }
                params[parts[0]] = decoded
            }
        }
        return params
    }

    /**
     * Read the raw request body directly from the socket InputStream in memory.
     * Avoids both NanoHTTPD 2.3.1's 1 KB temp-file offload (`RandomAccessFile`)
     * and its omission of body parsing for `DELETE` requests.
     */
    private fun readBodyString(session: IHTTPSession): String? {
        val contentLength = session.headers?.get("content-length")?.trim()?.toLongOrNull() ?: 0L
        if (contentLength <= 0L || contentLength > MAX_BODY_BYTES) return null
        val targetLen = contentLength.toInt()
        val buf = ByteArray(targetLen)
        val input = session.inputStream
        var offset = 0
        while (offset < targetLen) {
            val n = input.read(buf, offset, targetLen - offset)
            if (n <= 0) break
            offset += n
        }
        if (offset < targetLen) return null
        return String(buf, 0, offset, StandardCharsets.UTF_8)
    }

    private fun <T> parseBody(session: IHTTPSession, clazz: Class<T>): T? {
        return try {
            val postData = readBodyString(session) ?: return null
            gson.fromJson(postData, clazz)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseJsonBody(session: IHTTPSession): Map<String, String>? {
        return try {
            val postData = readBodyString(session) ?: return null
            val type = object : TypeToken<Map<String, String>>() {}.type
            gson.fromJson<Map<String, String>>(postData, type)
        } catch (_: Exception) {
            null
        }
    }

    private fun json(data: Any): Response {
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json",
            gson.toJson(data)
        ).apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
            addHeader("Access-Control-Allow-Headers", "Content-Type")
        }
    }

    private fun errorResponse(code: Int, message: String): Response {
        return newFixedLengthResponse(
            when (code) {
                400 -> Response.Status.BAD_REQUEST
                403 -> Response.Status.FORBIDDEN
                404 -> Response.Status.NOT_FOUND
                409 -> Response.Status.CONFLICT
                410 -> Response.Status.GONE
                500 -> Response.Status.INTERNAL_ERROR
                501 -> Response.Status.NOT_IMPLEMENTED
                503 -> Response.Status.SERVICE_UNAVAILABLE
                else -> Response.Status.OK
            },
            "application/json",
            gson.toJson(ApiResponse(false, error = message))
        ).apply {
            addHeader("Access-Control-Allow-Origin", "*")
        }
    }
}
