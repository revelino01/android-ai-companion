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
 * edit is never put back) and marks runs left "running" by a crash as stopped. Notes are read
 * from wherever NotesLocation says: app storage, or a shared folder you picked.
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

        fun open(context: Context): AgentStorage {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val paths = AgentPaths(File(base, "agent")).ensure()
            val app = context.applicationContext
            NotesLocation.seed(app)
            val log = SqliteRunLog(AndroidSqlDriver.open(paths.runsDb), harnessVersion = appVersion(context))
            val closed = log.closeUnfinished()
            if (closed > 0) Log.i(TAG, "Marked $closed unfinished run(s) as stopped")
            return AgentStorage(paths, FileAppNotes({ NotesLocation.dir(app) }), FileLastStateStore(paths), log)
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
