package ai.openclaw.companion

import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import ai.openclaw.companion.access.AccessPolicy
import ai.openclaw.companion.access.AccessSettings

/**
 * App access: which apps and phone data the API may reach. Settings take effect at once
 * for the HTTP, frame and input ports. The API itself can't open or use this screen while
 * app limits are on.
 */
class AppAccessActivity : AppCompatActivity() {

    private data class AppRow(val pkg: String, val label: String)

    private lateinit var list: ListView
    private lateinit var modeGroup: RadioGroup
    private lateinit var hint: TextView
    private val featureSwitches = linkedMapOf<AccessPolicy.Feature, Switch>()
    private var rows: List<AppRow> = emptyList()
    private var loading = true

    private val modeIds = mapOf(
        AccessPolicy.AppMode.OFF to 1,
        AccessPolicy.AppMode.BLOCK to 2,
        AccessPolicy.AppMode.ALLOW to 3
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "App access"
        val policy = AccessSettings.current(this)

        val pad = dp(16)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, dp(8))
        }
        header.addView(text("App access", 20f, bold = true))
        header.addView(text(
            "Anyone who can reach Claw Companion's address can use these apps and this data. " +
                "Back, home and recents always work. While app limits are on, the API can't use this app's own screens.",
            13f
        ))

        header.addView(text("Apps", 16f, bold = true, top = dp(16)))
        modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        modeGroup.addView(radio(1, "No app limits"))
        modeGroup.addView(radio(2, "Block the apps ticked below"))
        modeGroup.addView(radio(3, "Only allow the apps ticked below"))
        modeGroup.check(modeIds.getValue(policy.mode))
        modeGroup.setOnCheckedChangeListener { _, _ -> save() }
        header.addView(modeGroup)
        hint = text("", 12f)
        header.addView(hint)

        header.addView(text("Phone data", 16f, bold = true, top = dp(16)))
        for (feature in AccessPolicy.Feature.values()) {
            val sw = Switch(this).apply {
                text = feature.label
                isChecked = feature !in policy.featuresOff
                setPadding(0, dp(6), 0, dp(6))
                setOnCheckedChangeListener { _, _ -> save() }
            }
            featureSwitches[feature] = sw
            header.addView(sw, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        header.addView(text("Apps on this phone", 16f, bold = true, top = dp(16)))

        list = ListView(this).apply {
            choiceMode = AbsListView.CHOICE_MODE_MULTIPLE
            addHeaderView(header, null, false)
            setOnItemClickListener { _, _, _, _ -> save() }
        }
        list.adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_multiple_choice, mutableListOf())
        setContentView(list)
        updateHint()

        // Reading app names takes a moment on phones with many apps.
        Thread {
            val loaded = loadApps(policy.packages)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                rows = loaded
                list.adapter = ArrayAdapter(
                    this, android.R.layout.simple_list_item_multiple_choice,
                    loaded.map { "${it.label}\n${it.pkg}" }
                )
                val current = AccessSettings.current(this).packages
                loaded.forEachIndexed { i, r -> list.setItemChecked(i + list.headerViewsCount, r.pkg in current) }
                loading = false
            }
        }.start()
    }

    /** Launchable apps, the home screen, System UI, and anything already on the list. */
    private fun loadApps(saved: Set<String>): List<AppRow> {
        val pm = packageManager
        val pkgs = linkedSetOf<String>()
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .forEach { pkgs.add(it.activityInfo.packageName) }
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .forEach { pkgs.add(it.activityInfo.packageName) }
        pkgs.add("com.android.systemui")
        pkgs.addAll(saved)
        pkgs.remove(packageName)
        return pkgs.map { pkg ->
            val label = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) {
                pkg
            }
            AppRow(pkg, if (pkg == "com.android.systemui") "System UI (notification shade, quick settings)" else label)
        }.sortedBy { it.label.lowercase() }
    }

    private fun save() {
        if (!::list.isInitialized) return
        val mode = modeIds.entries.firstOrNull { it.value == modeGroup.checkedRadioButtonId }?.key ?: AccessPolicy.AppMode.OFF
        val old = AccessSettings.current(this)
        val packages = if (loading) old.packages else {
            val checked = list.checkedItemPositions
            rows.indices.filter { checked.get(it + list.headerViewsCount) }.map { rows[it].pkg }.toSet()
        }
        val off = featureSwitches.filterValues { !it.isChecked }.keys
        AccessSettings.save(this, AccessPolicy(mode, packages, off, packageName))
        updateHint()
    }

    private fun updateHint() {
        val p = AccessSettings.current(this)
        hint.text = when (p.mode) {
            AccessPolicy.AppMode.OFF -> "The API can see and control every app."
            AccessPolicy.AppMode.BLOCK -> "${p.packages.size} app(s) blocked."
            AccessPolicy.AppMode.ALLOW ->
                if (p.packages.isEmpty()) "Nothing is ticked, so the API can't use any app."
                else "Only ${p.packages.size} app(s) allowed. Tick your home screen app to let the API open apps from it."
        }
    }

    private fun radio(id: Int, label: String) = RadioButton(this).apply {
        this.id = id
        text = label
    }

    private fun text(value: String, sizeSp: Float, bold: Boolean = false, top: Int = 0) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, top, 0, dp(4))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
