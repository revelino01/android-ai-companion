package ai.openclaw.companion.agent.ui

import ai.openclaw.companion.agent.android.AgentController
import ai.openclaw.companion.agent.android.AgentSettings
import ai.openclaw.companion.agent.store.RunStatus
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The agent's floating panel, drawn by Claw's accessibility service as an accessibility
 * overlay (no "draw over other apps" permission needed).
 *
 * - A small bubble docked to the screen edge. Drag it anywhere; it snaps back to the nearest edge.
 * - Tap it for the panel: a text box for the command, and Run.
 * - While a task runs: a status line ("tapping Display, step 3") and Stop.
 * - Before a risky tap: the question with Yes and No.
 * - When a task needs your input: the panel opens with the question and a box for the answer.
 *
 * It is left out of /ui, /parse and screenshots (see [OverlayGate]).
 */
@SuppressLint("SetTextI18n", "ClickableViewAccessibility")
object AgentOverlay : OverlayGate.Panel, AgentController.Listener {

    private enum class Mode { BUBBLE, PANEL }

    private val main = Handler(Looper.getMainLooper())
    private var service: AccessibilityService? = null
    private var wm: WindowManager? = null
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var mode = Mode.BUBBLE
    private var onRight = true

    private lateinit var bubble: TextView
    private lateinit var panel: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var input: EditText
    private lateinit var runBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var yesBtn: Button
    private lateinit var noBtn: Button
    private lateinit var closeBtn: Button

    /** The task that ended with a question, so an answer can run it again with the answer. */
    private var askedTask: String? = null
    private var askedQuestion: String? = null

    fun attach(service: AccessibilityService) = main.post {
        if (root != null || !AgentSettings.load(service).panelEnabled) return@post
        this.service = service
        wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        build(service)
        OverlayGate.panel = this
        AgentController.addListener(this)
    }

    fun detach() = main.post {
        AgentController.removeListener(this)
        if (OverlayGate.panel === this) OverlayGate.panel = null
        root?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        root = null
        service = null
    }

    /** Shows or removes the bubble after the setting changes. */
    fun refresh(service: AccessibilityService?) {
        val s = service ?: return
        if (AgentSettings.load(s).panelEnabled) attach(s) else detach()
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), service!!.resources.displayMetrics
    ).toInt()

    private fun build(ctx: Context) {
        val container = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        bubble = TextView(ctx).apply {
            text = "AI"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E61F6FEB"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            contentDescription = "Claw agent"
        }
        bubble.setOnTouchListener(BubbleDrag())

        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#F2202124"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(300), LinearLayout.LayoutParams.WRAP_CONTENT)
            visibility = View.GONE
        }
        statusText = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 4
        }
        input = EditText(ctx).apply {
            hint = "Tell the agent what to do"
            setHintTextColor(Color.parseColor("#99FFFFFF"))
            setTextColor(Color.WHITE)
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_GO) { run(); true } else false }
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        fun button(label: String, onClick: () -> Unit) = Button(ctx).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }
        closeBtn = button("Close") { collapse() }
        noBtn = button("No") { AgentController.answer(false) }
        yesBtn = button("Yes") { AgentController.answer(true) }
        stopBtn = button("Stop") { AgentController.stop() }
        runBtn = button("Run") { run() }
        listOf(closeBtn, noBtn, yesBtn, stopBtn, runBtn).forEach { row.addView(it) }
        panel.addView(statusText)
        panel.addView(input)
        panel.addView(row)

        container.addView(bubble)
        container.addView(panel)
        root = container

        val metrics = ctx.resources.displayMetrics
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = metrics.widthPixels - dp(48)
            y = metrics.heightPixels / 3
        }
        wm?.addView(container, params)
        render(AgentController.status)
    }

    // ─── Modes ─────────────────────────────────────────────────

    private fun expand(focus: Boolean) {
        mode = Mode.PANEL
        panel.visibility = View.VISIBLE
        val p = params ?: return
        val width = service!!.resources.displayMetrics.widthPixels
        p.x = if (onRight) (width - dp(300) - dp(8)).coerceAtLeast(0) else 0
        setFocusable(focus)
        render(AgentController.status)
        if (focus) {
            input.requestFocus()
            main.postDelayed({
                (service?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                    ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }, 150)
        }
    }

    private fun collapse() {
        mode = Mode.BUBBLE
        hideKeyboard()
        panel.visibility = View.GONE
        val p = params ?: return
        p.x = if (onRight) service!!.resources.displayMetrics.widthPixels - dp(48) else 0
        setFocusable(false)
    }

    private fun setFocusable(focusable: Boolean) {
        val p = params ?: return
        p.flags = if (focusable) p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        root?.let { try { wm?.updateViewLayout(it, p) } catch (_: Exception) {} }
    }

    private fun hideKeyboard() {
        (service?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
    }

    private fun run() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        val task = askedTask?.let { t -> "$t\n(You asked: ${askedQuestion ?: ""} The answer: $text)" } ?: text
        askedTask = null
        askedQuestion = null
        hideKeyboard()
        setFocusable(false)   // the app on screen gets input back while the agent works
        if (!AgentController.start(service!!, task)) statusText.text = "A task is already running"
        else input.setText("")
    }

    // ─── Status ────────────────────────────────────────────────

    override fun onStatus(status: AgentController.Status) {
        main.post { if (root != null) render(status) }
    }

    private var lastFinished: Any? = null

    private fun render(s: AgentController.Status) {
        val phase = s.phase
        val idle = phase == AgentController.Phase.IDLE
        val confirm = phase == AgentController.Phase.CONFIRM
        statusText.text = s.text
        input.visibility = if (idle) View.VISIBLE else View.GONE
        runBtn.visibility = if (idle) View.VISIBLE else View.GONE
        closeBtn.visibility = if (idle) View.VISIBLE else View.GONE
        stopBtn.visibility = if (idle) View.GONE else View.VISIBLE
        yesBtn.visibility = if (confirm) View.VISIBLE else View.GONE
        noBtn.visibility = if (confirm) View.VISIBLE else View.GONE
        bubble.text = if (idle) "AI" else "…"

        if (!idle && mode == Mode.BUBBLE) expand(focus = false)
        if (confirm) setFocusable(false)

        val last = s.last
        if (idle && last != null && last !== lastFinished && s.task != null) {
            lastFinished = last
            runBtn.text = "Run"
            input.hint = "Tell the agent what to do"
            when (last.status) {
                RunStatus.NEEDS_INPUT -> {
                    askedTask = last.task
                    askedQuestion = last.reason
                    input.hint = "Your answer"
                    runBtn.text = "Answer"
                    expand(focus = false)
                }
                RunStatus.DONE -> main.postDelayed({
                    if (AgentController.status.phase == AgentController.Phase.IDLE && mode == Mode.PANEL && !input.hasFocus()) collapse()
                }, 5000)
                else -> expand(focus = false)
            }
        }
        if (idle && s.task == null) statusText.text = "What should I do?"
    }

    // ─── Dragging ──────────────────────────────────────────────

    private class BubbleDrag : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val p = params ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > 12 || abs(dy) > 12) moved = true
                    if (moved) {
                        p.x = (startX + dx).toInt()
                        p.y = (startY + dy).toInt().coerceAtLeast(0)
                        root?.let { try { wm?.updateViewLayout(it, p) } catch (_: Exception) {} }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        val width = service!!.resources.displayMetrics.widthPixels
                        onRight = e.rawX > width / 2
                        if (mode == Mode.BUBBLE) collapse() else expand(focus = false)
                    } else if (mode == Mode.BUBBLE) {
                        expand(focus = AgentController.status.phase == AgentController.Phase.IDLE)
                    } else {
                        if (AgentController.status.phase == AgentController.Phase.IDLE) collapse()
                    }
                }
            }
            return true
        }
    }

    // ─── OverlayGate.Panel ─────────────────────────────────────

    override fun bounds(): Rect? {
        val v = root ?: return null
        return onMain {
            if (!v.isAttachedToWindow || v.visibility != View.VISIBLE || v.width == 0) null
            else {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
            }
        }
    }

    override fun setShown(shown: Boolean) {
        val v = root ?: return
        onMain { v.visibility = if (shown) View.VISIBLE else View.INVISIBLE }
        // Let the change reach the screen before a capture.
        if (!shown) onMain { v.invalidate() }
    }

    override fun setTouchThrough(through: Boolean) {
        val v = root ?: return
        val p = params ?: return
        onMain {
            p.flags = if (through) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            try { wm?.updateViewLayout(v, p) } catch (_: Exception) {}
        }
        if (through) Thread.sleep(32)
    }

    private fun <T> onMain(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var out: T? = null
        val latch = CountDownLatch(1)
        main.post {
            try { out = block() } finally { latch.countDown() }
        }
        latch.await(500, TimeUnit.MILLISECONDS)
        return out
    }
}
