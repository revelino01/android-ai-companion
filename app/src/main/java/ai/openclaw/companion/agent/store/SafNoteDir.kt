package ai.openclaw.companion.agent.store

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException

/**
 * Notes in a folder you picked with the system file picker (Storage Access Framework), e.g.
 * Documents/AI Companion/notes. Any text editor, Obsidian or a sync app can open that folder,
 * which isn't true of the app's own Android/data folder.
 */
class SafNoteDir(context: Context, val tree: Uri) : NoteDir {

    private val resolver: ContentResolver = context.applicationContext.contentResolver
    private val treeDocId: String = DocumentsContract.getTreeDocumentId(tree)
    private val folderUri: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, treeDocId)

    override val label: String = describe(tree)

    /** File name -> document id, for the files directly in the folder. */
    private fun children(): Map<String, String> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDocId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val out = linkedMapOf<String, String>()
        val cursor = resolver.query(uri, cols, null, null, null)
            ?: throw IOException("Can't open the notes folder $label")
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                out.putIfAbsent(name, id)
            }
        }
        return out
    }

    private fun docUri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    override fun names(): List<String> = children().keys.sorted()

    override fun read(name: String): String? {
        NoteNames.checkFile(name)
        val id = children()[name] ?: return null
        val input = resolver.openInputStream(docUri(id)) ?: throw IOException("Can't read $name")
        return input.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    override fun write(name: String, text: String) {
        NoteNames.checkFile(name)
        val uri = children()[name]?.let { docUri(it) }
            // octet-stream keeps the name as given; some providers add an extension for other types.
            ?: DocumentsContract.createDocument(resolver, folderUri, "application/octet-stream", name)
            ?: throw IOException("Can't create $name in $label")
        val out = resolver.openOutputStream(uri, "wt") ?: throw IOException("Can't write $name")
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    override fun delete(name: String): Boolean {
        NoteNames.checkFile(name)
        val id = children()[name] ?: return false
        return DocumentsContract.deleteDocument(resolver, docUri(id))
    }

    companion object {
        /** "primary:Documents/AI Companion/notes" -> "Documents/AI Companion/notes". */
        fun describe(tree: Uri): String {
            val id = try { DocumentsContract.getTreeDocumentId(tree) } catch (e: Exception) { return tree.toString() }
            val path = id.substringAfter(':', id)
            val volume = id.substringBefore(':', "")
            return when {
                volume == "primary" || volume.isEmpty() -> path.ifEmpty { "Phone storage" }
                else -> "$volume: $path"
            }
        }
    }
}
