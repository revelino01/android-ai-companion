package ai.openclaw.companion.agent.android

import android.app.AppOpsManager
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Copies what a run review needs into Download/AI Companion/agent-<time>/, for debug builds:
 * Android/data can't be read by adb on some phones (vivo), but Downloads can.
 *
 *     runs.db       a consistent copy of the run log (write-ahead log folded in)
 *     last.json     how the last task ended (+ last.jpg, the screen when it didn't finish)
 *     notes/         the app notes, with anything the agent learned
 *     logcat.txt    this app's own log lines (crashes, accessibility service on/off)
 *     info.txt      phone, Android, app version and setup checks
 *
 * Uses MediaStore, so it needs no storage permission (Android 10 and newer).
 */
object AgentExport {

    class Result(val folder: String, val files: List<String>)

    fun toDownloads(context: Context): Result {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw IOException("Export needs Android 10 or newer")
        val app = context.applicationContext
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val folder = "${Environment.DIRECTORY_DOWNLOADS}/AI Companion/agent-$stamp"
        val storage = AgentController.storage(app)
        val paths = storage.paths
        val tmp = File(app.cacheDir, "export-$stamp")
        tmp.deleteRecursively()
        if (!tmp.mkdirs()) throw IOException("Can't make a temporary folder")
        try {
            val items = mutableListOf<Pair<String, File>>()
            val db = File(tmp, "runs.db")
            storage.runLog.snapshotTo(db)
            items += "runs.db" to db
            File(tmp, "runs.db-wal").takeIf { it.isFile && it.length() > 0 }?.let { items += it.name to it }
            if (paths.lastJson.isFile) items += "last.json" to paths.lastJson
            if (paths.lastJpg.isFile) items += "last.jpg" to paths.lastJpg
            // From wherever the notes are kept now: app storage or the shared folder.
            val notes = File(tmp, "notes").apply { mkdirs() }
            val dir = ai.openclaw.companion.agent.store.NotesLocation.dir(app)
            dir.names().filter { ai.openclaw.companion.agent.store.NoteNames.isNote(it) }.forEach { name ->
                dir.read(name)?.let { text -> items += "notes/$name" to File(notes, name).also { it.writeText(text) } }
            }
            val logcat = File(tmp, "logcat.txt").also { writeLogcat(it) }
            items += "logcat.txt" to logcat
            val info = File(tmp, "info.txt").also { it.writeText(info(app)) }
            items += "info.txt" to info
            for ((name, source) in items) copyToDownloads(app, folder, name, source)
            return Result(folder, items.map { it.first })
        } finally {
            tmp.deleteRecursively()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copyToDownloads(context: Context, folder: String, name: String, source: File) {
        val sub = name.substringBeforeLast('/', "")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name.substringAfterLast('/'))
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType(name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (sub.isEmpty()) "$folder/" else "$folder/$sub/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Couldn't make $name in Downloads")
        try {
            val out = resolver.openOutputStream(uri, "w") ?: throw IOException("Couldn't write $name")
            out.use { o -> source.inputStream().use { it.copyTo(o) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            throw e
        }
    }

    /** octet-stream keeps a file's own name; Android renames files whose type and extension disagree. */
    private fun mimeType(name: String): String = when (name.substringAfterLast('.').lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "txt" -> "text/plain"
        "json" -> "application/json"
        else -> "application/octet-stream"
    }

    /** This app's own log lines (an app may read only its own), crashes included. */
    private fun writeLogcat(out: File) {
        out.writeText("")
        for (buffers in listOf("main,system", "crash")) {
            out.appendText("===== logcat -b $buffers =====\n")
            try {
                val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-b", buffers)
                    .redirectErrorStream(true)
                    .start()
                java.io.FileOutputStream(out, true).use { o -> p.inputStream.use { it.copyTo(o) } }
                if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroy()
            } catch (e: Exception) {
                out.appendText("(couldn't read: ${e.message})\n")
            }
            out.appendText("\n")
        }
    }

    @Suppress("DEPRECATION")
    private fun info(context: Context): String {
        val pm = context.packageManager
        val version = try {
            val i = pm.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else i.versionCode.toLong()
            "${i.versionName} ($code)"
        } catch (e: Exception) { "unknown" }
        val settings = AgentSettings.load(context)
        val status = AgentController.status
        return buildString {
            appendLine("Exported: ${Instant.now()}")
            appendLine("App: ${context.packageName} $version")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), build ${Build.DISPLAY}")
            appendLine("Accessibility service on: ${ai.openclaw.companion.service.ClawAccessibilityService.instance != null}")
            appendLine("Restricted settings: ${restrictedSettings(context)}")
            appendLine("Model: ${AgentSettings.modelFile(context, settings)?.name ?: "none"} (loaded: ${AgentController.modelLoaded})")
            appendLine("Agent: ${status.phase.wire}, ${status.text}")
        }
    }

    /**
     * Whether Android lets this app's accessibility service be turned on (Android 13+ blocks it
     * for apps installed outside a store until "Allow restricted settings"). The op has no public
     * name, so this reads it by its string and says "unknown" if the phone won't tell.
     */
    private fun restrictedSettings(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return "not used before Android 13"
        return try {
            val ops = context.getSystemService(AppOpsManager::class.java)
            when (val mode = ops.unsafeCheckOpNoThrow("android:access_restricted_settings",
                context.applicationInfo.uid, context.packageName)) {
                AppOpsManager.MODE_ALLOWED -> "allowed"
                AppOpsManager.MODE_IGNORED -> "blocked (ignore)"
                AppOpsManager.MODE_ERRORED -> "blocked (deny)"
                AppOpsManager.MODE_DEFAULT -> "default"
                else -> "mode $mode"
            }
        } catch (e: Exception) {
            "unknown (${e.javaClass.simpleName})"
        }
    }
}
