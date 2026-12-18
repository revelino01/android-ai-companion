package ai.openclaw.companion.agent.ui

import ai.openclaw.companion.agent.store.AppNote
import ai.openclaw.companion.agent.store.AppNotes
import ai.openclaw.companion.agent.store.NoteNames
import ai.openclaw.companion.agent.store.NoteTemplates
import ai.openclaw.companion.agent.store.NotesLocation
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * Edits one note as plain Markdown: Save, Share (as a .md file), Restore the shipped original,
 * Delete. Nothing is written until you tap Save.
 */
class NoteEditActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_NAME = "name"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_HINT = "hint"

        /** Opens [name]; with [text] the editor starts from it (unsaved) instead of the file. */
        fun intent(context: Context, name: String, text: String? = null, hint: String? = null): Intent =
            Intent(context, NoteEditActivity::class.java)
                .putExtra(EXTRA_NAME, NoteNames.checkFile(name))
                .apply { text?.let { putExtra(EXTRA_TEXT, it) }; hint?.let { putExtra(EXTRA_HINT, it) } }
    }

    private lateinit var name: String
    private lateinit var editor: EditText
    private lateinit var info: TextView
    private lateinit var restoreBtn: Button
    private lateinit var deleteBtn: Button
    private var onDisk: String? = null
    private var shipped: (() -> String)? = null
    private var loaded = false
    private val io = Executors.newSingleThreadExecutor()

    private val dirty: Boolean get() = loaded && editor.text.toString() != onDisk

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        name = intent.getStringExtra(EXTRA_NAME)?.takeIf { NoteNames.isNote(it) } ?: run { finish(); return }

        val pad = dp(12)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            fitsSystemWindows = true
        }
        root.addView(TextView(this).apply {
            text = titleFor(name)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
        })
        info = TextView(this).apply {
            text = name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, dp(6))
        }
        root.addView(info)
        editor = EditText(this).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = false
            setHorizontallyScrolling(false)
            isEnabled = false
            hint = "Loading…"
        }
        root.addView(editor, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(button("Save") { save(close = false) }, weighted())
        bar.addView(button("Share") { share() }, weighted())
        restoreBtn = button("Original") { restore() }.also { it.isEnabled = false }
        bar.addView(restoreBtn, weighted())
        deleteBtn = button("Delete") { confirmDelete() }.also { it.isEnabled = false }
        bar.addView(deleteBtn, weighted())
        root.addView(bar)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!dirty) { finish(); return }
                AlertDialog.Builder(this@NoteEditActivity)
                    .setTitle("Save your changes?")
                    .setPositiveButton("Save") { _, _ -> save(close = true) }
                    .setNegativeButton("Discard") { _, _ -> finish() }
                    .setNeutralButton("Keep editing", null)
                    .show()
            }
        })

        val start = intent.getStringExtra(EXTRA_TEXT)
        val hint = intent.getStringExtra(EXTRA_HINT)
        io.execute {
            val result = try {
                val disk = NotesLocation.dir(this).read(name)
                val original = NotesLocation.shipped(this)[name]
                val text = start ?: disk ?: original?.invoke()
                Triple(disk, original, text)
            } catch (e: Exception) {
                runOnUiThread { toast("Couldn't open the note: ${e.message ?: e.javaClass.simpleName}"); finish() }
                return@execute
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val (disk, original, text) = result
                if (text == null) { toast("That note is gone"); finish(); return@runOnUiThread }
                onDisk = disk
                shipped = original
                editor.setText(text)
                editor.isEnabled = true
                editor.hint = null
                loaded = true
                restoreBtn.isEnabled = original != null
                deleteBtn.isEnabled = disk != null
                info.text = hint ?: when {
                    disk == null && original != null -> "This is the original note. Tap Save to bring it back."
                    else -> "$name · ${NotesLocation.status(this).dir.label}"
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdown()
    }

    private fun save(close: Boolean) {
        if (!loaded) return
        val text = NoteTemplates.touchUpdated(editor.text.toString(), LocalDate.now()).let { if (it.endsWith("\n")) it else "$it\n" }
        io.execute {
            val error = try { NotesLocation.dir(this).write(name, text); null } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            runOnUiThread {
                if (error != null) { toast("Couldn't save: $error"); return@runOnUiThread }
                onDisk = text
                if (editor.text.toString() != text) {
                    val cursor = editor.selectionStart
                    editor.setText(text)
                    editor.setSelection(cursor.coerceIn(0, text.length))
                }
                deleteBtn.isEnabled = true
                info.text = "Saved. The agent uses it from the next step."
                warnings(text)?.let { toast(it) }
                if (close) finish()
            }
        }
    }

    /** A short warning when the note can't do what it looks like it should. */
    private fun warnings(text: String): String? {
        val stem = name.removeSuffix(".md")
        val note = AppNote.parse(text, stem)
        return when {
            NoteNames.isSkill(stem) && note.useWhen.isEmpty() -> "Saved, but this skill has no use_when words, so the agent never uses it."
            NoteNames.isPackage(stem) && note.packageName != stem ->
                "Saved. Its package line says ${note.packageName}, but the note is used for $stem, by its file name."
            else -> null
        }
    }

    private fun restore() {
        val original = shipped ?: return
        AlertDialog.Builder(this)
            .setTitle("Put back the original?")
            .setMessage("The editor gets the note as it came with the app. Your version stays saved until you tap Save.")
            .setPositiveButton("Put back") { _, _ ->
                io.execute {
                    val text = try { original() } catch (e: Exception) { null }
                    runOnUiThread {
                        if (text == null) toast("Couldn't read the original") else {
                            editor.setText(text)
                            info.text = "This is the original. Tap Save to use it."
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete() {
        val what = if (NoteNames.isSkill(name.removeSuffix(".md"))) "skill" else "note"
        AlertDialog.Builder(this)
            .setTitle("Delete this $what?")
            .setMessage(
                if (shipped != null) "It came with the app. You can bring it back later from the list."
                else "Share it first if you want a copy. This can't be undone."
            )
            .setPositiveButton("Delete") { _, _ ->
                io.execute {
                    val error = try { NotesLocation.dir(this).delete(name); null } catch (e: Exception) { e.message }
                    runOnUiThread {
                        if (error != null) toast("Couldn't delete: $error") else { toast("Deleted"); finish() }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Shares what is in the editor as a .md file, e.g. to send it to someone or keep a copy. */
    private fun share() {
        if (!loaded) return
        try {
            val dir = File(cacheDir, "shared-notes").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, name)
            file.writeText(editor.text.toString())
            val uri = FileProvider.getUriForFile(this, "$packageName.notes", file)
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/markdown")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, name)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, "Share $name"))
        } catch (e: Exception) {
            toast("Couldn't share: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun titleFor(name: String): String {
        val stem = name.removeSuffix(".md")
        return when {
            stem == AppNotes.SYSTEM -> "General note"
            NoteNames.isSkill(stem) -> "Skill: " + stem.removePrefix(NoteNames.SKILL_PREFIX).replace('-', ' ')
            else -> try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(stem, 0)).toString() } catch (e: Exception) { stem }
        }
    }

    private fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setOnClickListener { onClick() }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
