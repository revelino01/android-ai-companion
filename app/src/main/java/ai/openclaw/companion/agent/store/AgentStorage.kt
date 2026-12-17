package ai.openclaw.companion.agent.store

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.Closeable
import java.io.File

/**
 * Opens the agent folder on the phone and hands out the three stores.
 *
 *     val storage = AgentStorage.open(context)
 *     storage.notes.forPackage("com.android.settings")
 *     storage.lastState.write(...)
 *     storage.runLog.startRun(...)
 *
 * Opening it seeds the sample notes from assets/agent/notes once each (a sample you delete or
 * edit is never put back) and marks runs left "running" by a crash as stopped.
 */
class AgentStorage private constructor(
    val paths: AgentPaths,
    val notes: AppNotes,
    val lastState: LastStateStore,
    val runLog: RunLog
) : Closeable {

    override fun close() = runLog.close()

    companion object {
        private const val TAG = "AgentStorage"
        private const val ASSET_NOTES = "agent/notes"
        private const val SEEDED = ".seeded"

        fun open(context: Context): AgentStorage {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val paths = AgentPaths(File(base, "agent")).ensure()
            seedNotes(context, paths.notes)
            val log = SqliteRunLog(AndroidSqlDriver.open(paths.runsDb), harnessVersion = appVersion(context))
            val closed = log.closeUnfinished()
            if (closed > 0) Log.i(TAG, "Marked $closed unfinished run(s) as stopped")
            return AgentStorage(paths, FileAppNotes(paths.notes), FileLastStateStore(paths), log)
        }

        private fun seedNotes(context: Context, dir: File) {
            val names = try {
                context.assets.list(ASSET_NOTES)?.filter { it.endsWith(".md") } ?: emptyList()
            } catch (e: Exception) {
                Log.w(TAG, "No sample notes in assets", e)
                return
            }
            val marker = File(dir, SEEDED)
            val done = if (marker.isFile) marker.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet() else mutableSetOf()
            var changed = false
            for (name in names) {
                if (name in done) continue
                val target = File(dir, name)
                if (!target.exists()) {
                    context.assets.open("$ASSET_NOTES/$name").use { input ->
                        writeAtomically(target, input.readBytes())
                    }
                }
                done += name
                changed = true
            }
            if (changed) writeAtomically(marker, (done.sorted().joinToString("\n") + "\n").toByteArray())
        }

        @Suppress("DEPRECATION")
        private fun appVersion(context: Context): String? = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            "${info.versionName} ($code)"
        } catch (e: Exception) {
            null
        }
    }
}
