package ai.openclaw.companion

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import ai.openclaw.companion.access.AccessPolicy
import ai.openclaw.companion.access.AccessSettings
import ai.openclaw.companion.agent.android.AgentController
import ai.openclaw.companion.agent.android.AgentExport
import ai.openclaw.companion.agent.android.AgentSettings
import ai.openclaw.companion.agent.ui.AgentOverlay
import androidx.activity.result.contract.ActivityResultContracts
import android.provider.OpenableColumns
import java.io.File
import ai.openclaw.companion.service.ClawAccessibilityService
import ai.openclaw.companion.service.ClawForegroundService
import ai.openclaw.companion.service.ClawNotificationListener
import ai.openclaw.companion.service.ScreenCaptureManager

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQUEST_MEDIA_PROJECTION = 1001
    }

    private lateinit var statusText: TextView
    private lateinit var addressText: TextView
    private lateinit var screenshotStatusText: TextView
    private lateinit var toggleServiceBtn: com.google.android.material.button.MaterialButton
    private lateinit var statusDot: View
    private lateinit var statusAccentBar: View
    private lateinit var accessibilityBadge: TextView
    private lateinit var notificationBadge: TextView
    private lateinit var overlayBadge: TextView

    private var isServiceRunning = false

    private val agentListener = AgentController.Listener { s -> runOnUiThread { updateAgentCard(s) } }

    /** "Choose model": copies a .gguf file into the agent's model folder. */
    private val pickModel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importModel(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        addressText = findViewById(R.id.addressText)
        screenshotStatusText = findViewById(R.id.screenshotStatusText)
        toggleServiceBtn = findViewById(R.id.toggleServiceBtn)
        statusDot = findViewById(R.id.statusDot)
        statusAccentBar = findViewById(R.id.statusAccentBar)
        accessibilityBadge = findViewById(R.id.accessibilityBadge)
        notificationBadge = findViewById(R.id.notificationBadge)
        overlayBadge = findViewById(R.id.overlayBadge)

        // Permission buttons
        findViewById<Button>(R.id.enableAccessibilityBtn).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.enableNotificationBtn).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        findViewById<Button>(R.id.enableOverlayBtn).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }

        findViewById<Button>(R.id.openAppAccessBtn).setOnClickListener {
            startActivity(Intent(this, AppAccessActivity::class.java))
        }

        findViewById<Button>(R.id.agentModelBtn).setOnClickListener {
            pickModel.launch(arrayOf("*/*"))
        }
        findViewById<Button>(R.id.agentNotesBtn).setOnClickListener {
            startActivity(Intent(this, ai.openclaw.companion.agent.ui.NotesActivity::class.java))
        }
        if (BuildConfig.DEBUG) {
            findViewById<Button>(R.id.agentExportBtn).apply {
                visibility = View.VISIBLE
                setOnClickListener { exportAgentFiles() }
            }
        }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.agentPanelSwitch).apply {
            isChecked = AgentSettings.load(this@MainActivity).panelEnabled
            setOnCheckedChangeListener { _, on ->
                AgentSettings.setPanelEnabled(this@MainActivity, on)
                AgentOverlay.refresh(ClawAccessibilityService.instance)
            }
        }

        // Request runtime permissions
        requestRuntimePermissions()

        // Toggle service: starting triggers both server and screen recording prompt
        toggleServiceBtn.setOnClickListener {
            if (isServiceRunning) {
                stopClawService()
            } else {
                startClawService()
                if (!ScreenCaptureManager.isGranted) {
                    requestMediaProjection()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ClawForegroundService.onStateChanged = {
            updateServiceStatus()
        }
        updatePermissionStatuses()
        updateServiceStatus()
        updateAppAccessStatus()
        AgentController.addListener(agentListener)

        // Check if launched from /screenshot/grant
        if (intent?.getBooleanExtra("request_media_projection", false) == true) {
            requestMediaProjection()
            intent.removeExtra("request_media_projection")
        }
    }

    override fun onPause() {
        super.onPause()
        ClawForegroundService.onStateChanged = null
        AgentController.removeListener(agentListener)
    }

    private fun updateAgentCard(s: AgentController.Status) {
        findViewById<TextView>(R.id.agentStatus).text = when {
            s.busy -> s.text
            s.last != null -> AgentController.summary(s.last)
            ClawAccessibilityService.instance == null -> "Turn on Accessibility to use the agent"
            else -> "Ready. Tap the bubble to give it a task."
        }
        if (copying) return
        val model = AgentSettings.modelFile(this)
        findViewById<TextView>(R.id.agentModel).text = model?.let {
            "Model: ${it.name} (${it.length() / (1024 * 1024)} MB)"
        } ?: "No model yet. Choose a .gguf file, e.g. Qwen3.5-2B Q4_0."
    }

    @Volatile private var copying = false

    private fun importModel(uri: Uri) {
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "model.gguf"
        val modelText = findViewById<TextView>(R.id.agentModel)
        if (!name.endsWith(".gguf", ignoreCase = true)) {
            modelText.text = "That isn't a .gguf model file."
            return
        }
        copying = true
        modelText.text = "Copying $name…"
        Thread {
            val dir = AgentSettings.modelDir(this)
            val tmp = File(dir, "$name.part")
            val msg = try {
                contentResolver.openInputStream(uri)!!.use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 20) } }
                val target = File(dir, name)
                target.delete()
                if (!tmp.renameTo(target)) throw java.io.IOException("Couldn't save $name")
                AgentSettings.setModelPath(this, "")   // use the newest file in the folder
                AgentController.unloadModel()
                null
            } catch (e: Exception) {
                tmp.delete()
                "Copy failed: ${e.message}"
            }
            runOnUiThread {
                copying = false
                updateAgentCard(AgentController.status)
                msg?.let { modelText.text = it }
            }
        }.start()
    }

    /** Debug builds: copies the agent's run log, last state, notes and logs to Downloads. */
    private fun exportAgentFiles() {
        val button = findViewById<Button>(R.id.agentExportBtn)
        val status = findViewById<TextView>(R.id.agentExportStatus)
        button.isEnabled = false
        status.visibility = View.VISIBLE
        status.text = "Exporting…"
        Thread {
            val msg = try {
                val r = AgentExport.toDownloads(this)
                "Saved ${r.files.size} files to ${r.folder}: ${r.files.joinToString(", ")}"
            } catch (e: Exception) {
                "Export failed: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread {
                button.isEnabled = true
                status.text = msg
                android.widget.Toast.makeText(this, msg.substringBefore(':'), android.widget.Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // onResume() runs immediately after onNewIntent() and consumes request_media_projection once
        setIntent(intent)
    }

    private fun requestMediaProjection() {
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST_MEDIA_PROJECTION)
        } catch (_: Exception) {}
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_MEDIA_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                ScreenCaptureManager.setPermissionResult(resultCode, data)
                // Promote FGS type immediately after user consent while Activity is still foregrounded (Android 14+)
                ClawForegroundService.instance?.updateForegroundServiceTypeForMediaProjection()
            } else {
                // User declined: do not stop the server, keep screenshot disabled
                ScreenCaptureManager.releaseProjection()
            }
            updatePermissionStatuses()
            updateServiceStatus()
        }
    }

    private fun requestRuntimePermissions() {
        val permissions = mutableListOf(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALL_LOG,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityCompat.requestPermissions(this, permissions.toTypedArray(), 100)
    }

    private fun updatePermissionStatuses() {
        val hasAccessibility = ClawAccessibilityService.instance != null
        val hasNotification = ClawNotificationListener.instance != null
        val hasOverlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else true

        updateBadge(accessibilityBadge, hasAccessibility)
        updateBadge(notificationBadge, hasNotification)
        updateBadge(overlayBadge, hasOverlay)
    }

    private fun updateAppAccessStatus() {
        val p = AccessSettings.current(this)
        val apps = when (p.mode) {
            AccessPolicy.AppMode.OFF -> "No app limits"
            AccessPolicy.AppMode.BLOCK -> "${p.packages.size} app(s) blocked"
            AccessPolicy.AppMode.ALLOW -> "Only ${p.packages.size} app(s) allowed"
        }
        val data = if (p.featuresOff.isEmpty()) "" else " • ${p.featuresOff.size} data type(s) off"
        findViewById<TextView>(R.id.appAccessStatus).text = apps + data
    }

    private fun updateBadge(badge: TextView, granted: Boolean) {
        badge.text = if (granted) "✓" else "✗"
        badge.setTextColor(getColor(if (granted) R.color.status_running else R.color.status_stopped))
    }

    private fun updateServiceStatus() {
        isServiceRunning = isServiceRunning(this)
        if (isServiceRunning) {
            statusText.text = "Running"
            statusText.setTextColor(getColor(R.color.status_running))
            statusDot.setBackgroundResource(R.drawable.status_dot_running)
            statusAccentBar.setBackgroundColor(getColor(R.color.status_running))
            val fp = ClawForegroundService.actualFramePort
            val ip = ClawForegroundService.actualInputPort
            addressText.text = if (fp > 0 && ip > 0) {
                "http://localhost:${ClawForegroundService.actualPort}  •  frame :$fp  •  input :$ip"
            } else {
                "http://localhost:${ClawForegroundService.actualPort}"
            }
            toggleServiceBtn.text = "Stop"
            toggleServiceBtn.setIconResource(android.R.drawable.ic_media_pause)
            toggleServiceBtn.backgroundTintList = ColorStateList.valueOf(getColor(R.color.status_stopped))

            if (ScreenCaptureManager.isGranted) {
                screenshotStatusText.text = "Screen capture: Active ✓"
                screenshotStatusText.setTextColor(getColor(R.color.status_running))
            } else {
                screenshotStatusText.text = "Screen capture: Disabled (restart to enable)"
                screenshotStatusText.setTextColor(getColor(R.color.text_secondary))
            }
            screenshotStatusText.visibility = View.VISIBLE
        } else {
            statusText.text = "Stopped"
            statusText.setTextColor(getColor(R.color.status_stopped))
            statusDot.setBackgroundResource(R.drawable.status_dot_stopped)
            statusAccentBar.setBackgroundColor(getColor(R.color.status_stopped))
            addressText.text = ""
            screenshotStatusText.visibility = View.GONE
            toggleServiceBtn.text = "Start"
            toggleServiceBtn.setIconResource(android.R.drawable.ic_media_play)
            toggleServiceBtn.backgroundTintList = ColorStateList.valueOf(getColor(R.color.primary))
        }
    }

    private fun isServiceRunning(context: Context): Boolean {
        return ClawForegroundService.isRunning()
    }

    private fun startClawService() {
        ClawForegroundService.setServiceEnabled(this, true)
        val intent = Intent(this, ClawForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        window.decorView.postDelayed({ updateServiceStatus() }, 150)
        window.decorView.postDelayed({ updateServiceStatus() }, 500)
    }

    private fun stopClawService() {
        ClawForegroundService.setServiceEnabled(this, false)
        val intent = Intent(this, ClawForegroundService::class.java).apply {
            action = ClawForegroundService.ACTION_STOP
        }
        startService(intent)
        stopService(Intent(this, ClawForegroundService::class.java))
        ScreenCaptureManager.releaseProjection()
        window.decorView.postDelayed({ updateServiceStatus() }, 150)
        updatePermissionStatuses()
        updateServiceStatus()
    }
}
