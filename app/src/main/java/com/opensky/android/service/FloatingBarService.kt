package com.opensky.android.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.opensky.android.OpenskyApplication
import com.opensky.android.R
import com.opensky.android.core.BarState
import com.opensky.android.core.OverlayMark
import com.opensky.android.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Floating always-on-top Opensky bar + non-touchable annotation overlay.
 * Matches DESIGN.md:
 * - Night-sky pill surface (#22365F -> #101C3A) with 1dp light border
 * - Always-visible Stop button while listening/working/asking
 * - Dedicated approval card for sensitive actions (BAR-5)
 * - Overlay canvas for labels, boxes, lines, pointer ring, and numbered badges
 */
class FloatingBarService : Service() {
    private lateinit var windowManager: WindowManager
    private lateinit var orchestrator: AgentOrchestrator
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var barContainer: LinearLayout? = null
    private var barParams: WindowManager.LayoutParams? = null
    private var overlayView: AnnotationOverlayView? = null
    private var approvalCard: LinearLayout? = null

    private var statusTextView: TextView? = null
    private var replyTextView: TextView? = null
    private var inputField: EditText? = null
    private var micButton: Button? = null
    private var stopButton: Button? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var liveStreamer: GeminiLiveMediaStreamer? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val prefs = (application as OpenskyApplication).prefs
        orchestrator = AgentOrchestrator(prefs)
        startForeground(NOTIFICATION_ID, buildNotification())
        attachOverlayCanvas()
        attachFloatingBar()
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            orchestrator.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        liveStreamer?.stop()
        liveStreamer = null
        speechRecognizer?.destroy()
        speechRecognizer = null
        orchestrator.stop()
        barContainer?.let { runCatching { windowManager.removeView(it) } }
        overlayView?.let { runCatching { windowManager.removeView(it) } }
        approvalCard?.let { runCatching { windowManager.removeView(it) } }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeState() {
        serviceScope.launch {
            while (true) {
                orchestrator.pruneExpiredMarks()
                delay(400L)
            }
        }
        serviceScope.launch {
            orchestrator.state.collectLatest { st ->
                overlayView?.updateMarks(st.marks)
                statusTextView?.apply {
                    val label = when {
                        st.statusText.isNotBlank() -> st.statusText
                        st.barState == BarState.LISTENING -> "Listening…"
                        st.barState == BarState.WORKING -> "Working…"
                        st.barState == BarState.DONE -> "Done"
                        else -> "Opensky ready"
                    }
                    text = label
                    setTextColor(
                        when (st.barState) {
                            BarState.LISTENING -> Color.parseColor("#66D7FF")
                            BarState.DONE -> Color.parseColor("#4FE0B0")
                            BarState.ERROR -> Color.parseColor("#FF8D85")
                            BarState.ASKING, BarState.PAUSED -> Color.parseColor("#FFC861")
                            else -> Color.WHITE
                        }
                    )
                }

                replyTextView?.apply {
                    if (st.replyText.isNotBlank()) {
                        visibility = View.VISIBLE
                        text = st.replyText
                    } else {
                        visibility = View.GONE
                    }
                }

                val busy = st.barState in setOf(BarState.LISTENING, BarState.WORKING, BarState.ASKING)
                stopButton?.visibility = if (busy) View.VISIBLE else View.GONE
                micButton?.visibility = if (busy) View.GONE else View.VISIBLE

                if (st.pendingApproval != null) {
                    showApprovalCard(st.pendingApproval)
                } else {
                    removeApprovalCard()
                }
            }
        }
    }

    private fun attachOverlayCanvas() {
        val view = AnnotationOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        overlayView = view
        runCatching { windowManager.addView(view, params) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFloatingBar() {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#F222365F"), Color.parseColor("#F5101C3A")),
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            elevation = dp(10).toFloat()
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dragHandle = TextView(this).apply {
            text = "▲"
            setTextColor(Color.parseColor("#66D7FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(4), 0, dp(8), 0)
        }

        val status = TextView(this).apply {
            text = "Opensky ready"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusTextView = status

        val mic = Button(this).apply {
            text = "Mic"
            isAllCaps = false
            setTextColor(Color.parseColor("#0A2350"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.WHITE)
            }
            minimumWidth = 0
            minimumHeight = 0
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { startVoiceListening() }
        }
        micButton = mic

        val stop = Button(this).apply {
            text = "Stop"
            isAllCaps = false
            setTextColor(Color.parseColor("#0A2350"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#FF8D85"))
            }
            visibility = View.GONE
            minimumWidth = 0
            minimumHeight = 0
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                liveStreamer?.stop()
                speechRecognizer?.cancel()
                orchestrator.stop()
            }
        }
        stopButton = stop

        val close = TextView(this).apply {
            text = "×"
            setTextColor(Color.parseColor("#D3E3FA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(dp(8), 0, dp(4), 0)
            setOnClickListener { stopSelf() }
        }

        topRow.addView(dragHandle)
        topRow.addView(status)
        topRow.addView(mic)
        topRow.addView(stop)
        topRow.addView(close)

        val reply = TextView(this).apply {
            visibility = View.GONE
            setTextColor(Color.parseColor("#E6FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(4), dp(6), dp(4), dp(4))
        }
        replyTextView = reply

        val input = EditText(this).apply {
            hint = "Ask or type a command…"
            setHintTextColor(Color.parseColor("#B8C9DCF8"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#9904102C"))
            }
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    val cmd = text?.toString().orEmpty()
                    if (cmd.isNotBlank()) {
                        setText("")
                        orchestrator.submit(cmd)
                    }
                    true
                } else false
            }
        }
        inputField = input

        root.addView(topRow)
        root.addView(reply)
        root.addView(
            input,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) },
        )

        val params = WindowManager.LayoutParams(
            dp(296),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }

        // Allow dragging the bar by its header handle
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        dragHandle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    runCatching { windowManager.updateViewLayout(root, params) }
                    true
                }
                else -> false
            }
        }

        barContainer = root
        barParams = params
        runCatching { windowManager.addView(root, params) }
    }

    private fun showApprovalCard(pending: PendingApproval) {
        removeApprovalCard()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#FA22365F"), Color.parseColor("#FA101C3A")),
            ).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#66FFC861"))
            }
            elevation = dp(12).toFloat()
        }

        card.addView(TextView(this).apply {
            text = pending.title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        })
        card.addView(TextView(this).apply {
            text = pending.detail
            setTextColor(Color.parseColor("#D3E3FA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(12))
        })

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        buttons.addView(Button(this).apply {
            text = "Don't do it"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#2EFFFFFF"))
            }
            setOnClickListener { orchestrator.answerApproval(false) }
        })
        buttons.addView(Button(this).apply {
            text = "Allow"
            isAllCaps = false
            setTextColor(Color.parseColor("#0A2350"))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(8) }
            setOnClickListener { orchestrator.answerApproval(true) }
        })
        card.addView(buttons)

        val params = WindowManager.LayoutParams(
            dp(320),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
        }
        approvalCard = card
        runCatching { windowManager.addView(card, params) }
    }

    private fun removeApprovalCard() {
        approvalCard?.let {
            runCatching { windowManager.removeView(it) }
            approvalCard = null
        }
    }

    private fun startVoiceListening() {
        val prefs = (application as OpenskyApplication).prefs
        if (prefs.liveMode && prefs.providerId == "google") {
            if (!orchestrator.startLiveSession()) return
            if (liveStreamer == null) {
                liveStreamer = GeminiLiveMediaStreamer(
                    onAudioChunk = { orchestrator.sendLiveAudioChunk(it) },
                    onScreenFrame = { orchestrator.sendLiveScreenFrame(it) },
                    onError = { msg ->
                        serviceScope.launch { statusTextView?.text = msg }
                    },
                )
            }
            if (liveStreamer?.start(frameIntervalMs = 1000L) == true) {
                statusTextView?.text = "Gemini Live streaming…"
            }
            return
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            statusTextView?.text = "Speech recognizer unavailable"
            return
        }
        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        statusTextView?.text = "Listening…"
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        statusTextView?.text = "Thinking…"
                    }
                    override fun onError(error: Int) {
                        statusTextView?.text = "Didn't catch that"
                    }
                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (!spoken.isNullOrBlank()) {
                            orchestrator.submit(spoken)
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (!partial.isNullOrBlank()) {
                            statusTextView?.text = partial
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        speechRecognizer?.startListening(intent)
    }

    private fun buildNotification(): Notification {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            mgr.createNotificationChannel(channel)
        }
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_opensky_logo)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "opensky_bar_channel"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP_SERVICE = "com.opensky.android.STOP_BAR"

        fun start(context: Context) {
            val intent = Intent(context, FloatingBarService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingBarService::class.java))
        }
    }
}

/** Transparent full-screen canvas drawing Opensky's labels, boxes, lines, pointer ring, and numbered badges. */
private class AnnotationOverlayView(context: Context) : View(context) {
    private var marks: List<OverlayMark> = emptyList()

    private val accentStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1763E6")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val iceFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D9101C3A")
        style = Paint.Style.FILL
    }
    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E61763E6")
        style = Paint.Style.FILL
    }
    private val pointerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8066D7FF")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 36f
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        textAlign = Paint.Align.CENTER
    }

    fun updateMarks(newMarks: List<OverlayMark>) {
        marks = newMarks
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        for (mark in marks) {
            when (mark) {
                is OverlayMark.Pointer -> {
                    val px = (mark.xNorm / 1000f) * w
                    val py = (mark.yNorm / 1000f) * h
                    canvas.drawCircle(px, py, 36f, pointerFill)
                    canvas.drawCircle(px, py, 36f, accentStroke)
                }
                is OverlayMark.Box -> {
                    val left = (mark.xNorm / 1000f) * w
                    val top = (mark.yNorm / 1000f) * h
                    val right = left + (mark.wNorm / 1000f) * w
                    val bottom = top + (mark.hNorm / 1000f) * h
                    canvas.drawRoundRect(RectF(left, top, right, bottom), 16f, 16f, accentStroke)
                    mark.label?.let { drawPillLabel(canvas, it, left, (top - 56f).coerceAtLeast(16f)) }
                }
                is OverlayMark.Line -> {
                    canvas.drawLine(
                        (mark.x1Norm / 1000f) * w,
                        (mark.y1Norm / 1000f) * h,
                        (mark.x2Norm / 1000f) * w,
                        (mark.y2Norm / 1000f) * h,
                        accentStroke,
                    )
                }
                is OverlayMark.Label -> {
                    drawPillLabel(canvas, mark.text, (mark.xNorm / 1000f) * w, (mark.yNorm / 1000f) * h)
                }
                is OverlayMark.Numbers -> {
                    for (node in mark.nodes) {
                        val cx = ((node.left / 1000f) * w + 24f).coerceIn(28f, w - 28f)
                        val cy = ((node.top / 1000f) * h + 24f).coerceIn(28f, h - 28f)
                        canvas.drawCircle(cx, cy, 24f, badgeFill)
                        canvas.drawText(node.index.toString(), cx, cy + 10f, badgeTextPaint)
                    }
                }
            }
        }
    }

    private fun drawPillLabel(canvas: Canvas, text: String, x: Float, y: Float) {
        val tw = textPaint.measureText(text)
        val rect = RectF(x, y, x + tw + 36f, y + 58f)
        canvas.drawRoundRect(rect, 20f, 20f, iceFill)
        canvas.drawRoundRect(rect, 20f, 20f, accentStroke)
        canvas.drawText(text, x + 18f, y + 40f, textPaint)
    }
}
