package ai.openclaw.companion.agent.ui

import ai.openclaw.companion.agent.store.AppNote
import ai.openclaw.companion.agent.store.AppNotes
import ai.openclaw.companion.agent.store.NoteNames
import ai.openclaw.companion.agent.store.NoteTemplates
import ai.openclaw.companion.agent.store.NotesLocation
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * Notes and skills: lists the agent's notes, opens one to edit, makes new ones from a template,
 * imports a .md file, and moves the notes to a shared folder that any text editor can open.
 */
class NotesActivity : AppCompatActivity() {

    private data class Row(val name: String, val title: String, val subtitle: String)

    private lateinit var list: ListView
    private lateinit var where: TextView
    private lateinit var folderBtn: Button
    private var rows: List<Row> = emptyList()
    private var shared = false
    private val io = Executors.newSingleThreadExecutor()

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) moveToFolder(uri)
    }
    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importNote(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(16)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, dp(8))
        }
        header.addView(text("Notes and skills", 20f, bold = true))
        header.addView(text(
            "The agent reads these before it acts. An app note is used whenever that app is on screen. " +
                "The general note is used in every app. A skill is used in any app when the task mentions one of its words. " +
                "Changes apply from the next step.",
            13f
        ))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(button("New app note") { pickApp { pkg, label -> newAppNote(pkg, label) } }, weighted())
        buttons.addView(button("New skill") { askSkillName() }, weighted())
        buttons.addView(button("Import") { importFile.launch(arrayOf("*/*")) }, weighted())
        header.addView(buttons)

        header.addView(text("Where they are kept", 16f, bold = true, top = dp(16)))
        where = text("…", 13f)
        header.addView(where)
        folderBtn = button("Use a shared folder") { onFolderButton() }
        header.addView(folderBtn)
        header.addView(text("Notes", 16f, bold = true, top = dp(16)))

        list = ListView(this).apply {
            addHeaderView(header, null, false)
            setOnItemClickListener { _, _, position, _ ->
                rows.getOrNull(position - headerViewsCount)?.let { open(it.name) }
            }
            fitsSystemWindows = true
        }
        list.adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_2, android.R.id.text1, mutableListOf())
        setContentView(list)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdown()
    }

    private fun reload() {
        io.execute {
            // The agent copies the shipped notes on its first run; do it here too, so the screen
            // doesn't show them as removed when it's opened before the agent has ever run.
            NotesLocation.seed(this)
            val status = NotesLocation.status(this)
            val result = try {
                val names = status.dir.names().filter { NoteNames.isNote(it) }
                val shippedNames = NotesLocation.shipped(this).keys
                buildRows(names, shippedNames) { status.dir.read(it) } to null
            } catch (e: Exception) {
                emptyList<Row>() to "Couldn't read the notes: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                shared = status.shared
                rows = result.first
                where.text = listOfNotNull(status.dir.label, status.problem, result.second).joinToString("\n")
                folderBtn.text = if (shared) "Move back to app storage" else "Use a shared folder"
                list.adapter = RowAdapter(this, rows)
            }
        }
    }

    private fun buildRows(names: List<String>, shipped: Set<String>, read: (String) -> String?): List<Row> {
        val pm = packageManager
        val out = mutableListOf<Row>()
        val system = "${AppNotes.SYSTEM}.md"
        if (system in names) out += Row(system, "General note", "Used in every app: back, home, common dialogs")
        val apps = mutableListOf<Row>()
        val skills = mutableListOf<Row>()
        for (name in names) {
            val stem = name.removeSuffix(".md")
            when {
                NoteNames.isPackage(stem) -> {
                    val label = try { pm.getApplicationLabel(pm.getApplicationInfo(stem, 0)).toString() } catch (e: Exception) { null }
                    apps += Row(name, label ?: stem, if (label != null) stem else "$stem (not installed)")
                }
                NoteNames.isSkill(stem) -> {
                    val note = try { read(name)?.let { AppNote.parse(it, stem) } } catch (e: Exception) { null }
                    val words = note?.useWhen?.joinToString(", ")
                    skills += Row(
                        name,
                        "Skill: " + (note?.skill ?: note?.title ?: stem.removePrefix(NoteNames.SKILL_PREFIX)),
                        if (words.isNullOrEmpty()) "No use_when words yet, so it is never used" else "Used when the task says: $words"
                    )
                }
            }
        }
        out += apps.sortedBy { it.title.lowercase() }
        out += skills.sortedBy { it.title.lowercase() }
        for (name in shipped.sorted()) {
            if (name !in names) out += Row(name, labelFor(name) + " (removed)", "Tap to bring back the original")
        }
        return out
    }

    private fun labelFor(name: String): String {
        val stem = name.removeSuffix(".md")
        if (stem == AppNotes.SYSTEM) return "General note"
        return try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(stem, 0)).toString() } catch (e: Exception) { stem }
    }

    private fun open(name: String, text: String? = null, hint: String? = null) =
        startActivity(NoteEditActivity.intent(this, name, text, hint))

    private fun newAppNote(pkg: String, label: String) {
        val name = "$pkg.md"
        if (rows.any { it.name == name && !it.title.endsWith("(removed)") }) return open(name)
        open(name, NoteTemplates.app(pkg, label, LocalDate.now()), "New note for $label. Tap Save to keep it.")
    }

    private fun askSkillName() {
        val input = EditText(this).apply { hint = "e.g. Send a photo"; isSingleLine = true }
        AlertDialog.Builder(this)
            .setTitle("New skill")
            .setMessage("Name it for what it does. You can set the words that turn it on next.")
            .setView(wrap(input))
            .setPositiveButton("Create") { _, _ ->
                val title = input.text.toString().trim()
                if (title.isEmpty()) return@setPositiveButton
                val name = NoteNames.skillStem(title) + ".md"
                if (rows.any { it.name == name }) open(name)
                else open(name, NoteTemplates.skill(title, LocalDate.now()), "New skill. Set use_when to the words that should turn it on, then tap Save.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun importNote(uri: Uri) {
        io.execute {
            val result = try {
                val fileName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
                val bytes = contentResolver.openInputStream(uri)?.use { readUpTo(it, MAX_IMPORT + 1) }
                    ?: throw java.io.IOException("Can't open the file")
                if (bytes.size > MAX_IMPORT) throw java.io.IOException("The file is over ${MAX_IMPORT / 1024} KB")
                Triple(bytes.toString(Charsets.UTF_8), fileName, null)
            } catch (e: Exception) {
                Triple(null, null, e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread {
                val (text, fileName, error) = result
                if (text == null) {
                    toast("Couldn't import: $error")
                    return@runOnUiThread
                }
                val name = NoteNames.forImport(text, fileName)
                if (name != null) {
                    openImported(name, text)
                } else {
                    toast("Pick the app this note is for")
                    pickApp { pkg, _ -> openImported("$pkg.md", text) }
                }
            }
        }
    }

    private fun openImported(name: String, text: String) {
        val exists = rows.any { it.name == name && !it.title.endsWith("(removed)") }
        open(
            name, text,
            if (exists) "Imported. Saving replaces the note you have now." else "Imported. Tap Save to keep it."
        )
    }

    private fun onFolderButton() {
        if (shared) {
            AlertDialog.Builder(this)
                .setTitle("Move back to app storage?")
                .setMessage("The notes are copied from the shared folder into the app. Files in the folder stay there, but the agent stops reading them.")
                .setPositiveButton("Move back") { _, _ ->
                    io.execute {
                        val msg = try { "Copied ${NotesLocation.useAppStorage(this)} notes back into the app" } catch (e: Exception) { "Couldn't move: ${e.message}" }
                        runOnUiThread { toast(msg); reload() }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Use a shared folder")
                .setMessage(
                    "Pick or create a folder, for example Documents/AI Companion/notes. Your notes are copied there, " +
                        "and from then on the agent reads them from that folder, so any text editor, Obsidian or a sync app can change them. " +
                        "Notes already in that folder are kept."
                )
                .setPositiveButton("Pick folder") { _, _ -> pickFolder.launch(NotesLocation.SUGGESTED_START) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun moveToFolder(uri: Uri) {
        io.execute {
            val msg = try {
                val n = NotesLocation.useFolder(this, uri)
                "Notes are now in ${NotesLocation.status(this).dir.label}" + if (n > 0) " ($n copied)" else ""
            } catch (e: Exception) {
                "Couldn't use that folder: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { toast(msg); reload() }
        }
    }

    /** A dialog of launchable apps with a search box. */
    private fun pickApp(onPick: (pkg: String, label: String) -> Unit) {
        val search = EditText(this).apply { hint = "Search apps"; isSingleLine = true }
        val listView = ListView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(search)
            addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)))
        }
        val dialog = AlertDialog.Builder(this).setTitle("Which app?").setView(box).setNegativeButton("Cancel", null).show()
        var all: List<Pair<String, String>> = emptyList()
        var shown: List<Pair<String, String>> = emptyList()
        fun filter() {
            val q = search.text.toString().trim().lowercase()
            shown = if (q.isEmpty()) all else all.filter { it.second.lowercase().contains(q) || it.first.lowercase().contains(q) }
            listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shown.map { "${it.second}\n${it.first}" })
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = filter()
        })
        listView.setOnItemClickListener { _, _, position, _ ->
            shown.getOrNull(position)?.let { (pkg, label) -> dialog.dismiss(); onPick(pkg, label) }
        }
        io.execute {
            val apps = launchableApps()
            runOnUiThread { if (dialog.isShowing) { all = apps; filter() } }
        }
    }

    private fun launchableApps(): List<Pair<String, String>> {
        val pm = packageManager
        val pkgs = linkedSetOf<String>()
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .forEach { pkgs.add(it.activityInfo.packageName) }
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .forEach { pkgs.add(it.activityInfo.packageName) }
        pkgs.add("com.android.systemui")
        pkgs.remove(packageName)
        return pkgs.filter { NoteNames.isPackage(it) }.map { pkg ->
            pkg to (try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg })
        }.sortedBy { it.second.lowercase() }
    }

    private class RowAdapter(context: Context, private val items: List<Row>) :
        ArrayAdapter<Row>(context, android.R.layout.simple_list_item_2, android.R.id.text1, items) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = super.getView(position, convertView, parent)
            val row = items[position]
            v.findViewById<TextView>(android.R.id.text1).text = row.title
            v.findViewById<TextView>(android.R.id.text2).text = row.subtitle
            return v
        }
    }

    private fun wrap(v: View) = LinearLayout(this).apply {
        setPadding(dp(20), dp(4), dp(20), 0)
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setOnClickListener { onClick() }
    }

    private fun text(value: String, sizeSp: Float, bold: Boolean = false, top: Int = 0) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, top, 0, dp(4))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val MAX_IMPORT = 256 * 1024

        private fun readUpTo(input: java.io.InputStream, max: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < max) {
                val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
