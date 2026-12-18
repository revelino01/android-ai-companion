package ai.openclaw.companion.agent.store

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import java.io.File

/**
 * Where the notes live: the app's own folder (Android/data/.../files/agent/notes, which only
 * this app and adb can reach) or a shared folder you picked, so any text editor works.
 * The choice is asked for on every note read, so a move applies on the next step.
 */
object NotesLocation {
    private const val TAG = "NotesLocation"
    private const val PREFS = "agent"
    private const val KEY = "notes_tree"
    private const val ASSET_NOTES = "agent/notes"

    /** The suggested place to start the folder picker: Documents on the phone's storage. */
    val SUGGESTED_START: Uri =
        DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents")

    data class Status(val dir: NoteDir, val shared: Boolean, val problem: String?)

    fun appDir(context: Context): FileNoteDir {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return FileNoteDir(File(base, "agent/notes"), "App storage (only this app and adb can open it)")
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun pickedTree(context: Context): Uri? = prefs(context).getString(KEY, null)?.let { Uri.parse(it) }

    private fun hasAccess(context: Context, tree: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }

    /** The folder in use, and why it fell back to app storage if it did. */
    fun status(context: Context): Status {
        val tree = pickedTree(context) ?: return Status(appDir(context), false, null)
        return if (hasAccess(context, tree)) {
            Status(SafNoteDir(context, tree), true, null)
        } else {
            Status(appDir(context), false, "The app lost access to ${SafNoteDir.describe(tree)}. Pick the folder again.")
        }
    }

    fun dir(context: Context): NoteDir = status(context).dir

    /** Shipped notes in assets/agent/notes, by file name. */
    fun shipped(context: Context): Map<String, () -> String> {
        val names = try {
            context.assets.list(ASSET_NOTES)?.filter { NoteNames.isNote(it) } ?: emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "No sample notes in assets", e)
            emptyList()
        }
        val app = context.applicationContext
        return names.associateWith { name -> { app.assets.open("$ASSET_NOTES/$name").use { it.readBytes().toString(Charsets.UTF_8) } } }
    }

    /** Copies in shipped notes not seen before. Never replaces or brings back your notes. */
    fun seed(context: Context) {
        try {
            val copied = NoteSeeder.seed(dir(context), shipped(context))
            if (copied.isNotEmpty()) Log.i(TAG, "Copied sample notes: $copied")
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't copy the sample notes", e)
        }
    }

    /**
     * Moves the notes to [tree] (from the folder picker). Notes already in that folder are kept,
     * so a folder synced from another phone wins. Returns how many notes were copied in.
     */
    fun useFolder(context: Context, tree: Uri): Int {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(tree, flags)
        val target = SafNoteDir(context, tree)
        target.names()   // fails here, before anything changes, if the folder can't be read
        val copied = NoteSeeder.copy(dir(context), target, overwrite = false)
        val old = pickedTree(context)
        prefs(context).edit().putString(KEY, tree.toString()).apply()
        if (old != null && old != tree) release(context, old)
        NoteSeeder.seed(target, shipped(context))
        return copied.size
    }

    /** Moves the notes back to app storage. The shared folder was the live copy, so it wins. */
    fun useAppStorage(context: Context): Int {
        val tree = pickedTree(context) ?: return 0
        val copied = try {
            if (hasAccess(context, tree)) NoteSeeder.copy(SafNoteDir(context, tree), appDir(context), overwrite = true).size else 0
        } finally {
            prefs(context).edit().remove(KEY).apply()
            release(context, tree)
        }
        seed(context)
        return copied
    }

    private fun release(context: Context, tree: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
            Log.w(TAG, "release", e)
        }
    }
}
