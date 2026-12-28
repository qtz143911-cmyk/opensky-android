package com.opensky.android.service

import com.opensky.android.ai.AiProviders
import com.opensky.android.ai.AiTurnResult
import com.opensky.android.ai.ChatClient
import com.opensky.android.ai.GeminiLiveClient
import com.opensky.android.core.ActionType
import com.opensky.android.core.ActionValidator
import com.opensky.android.core.AgentStep
import com.opensky.android.core.BarState
import com.opensky.android.core.LocalCommands
import com.opensky.android.core.NumberedNode
import com.opensky.android.core.OverlayMark
import com.opensky.android.core.SafetyGuard
import com.opensky.android.core.ValidationResult
import com.opensky.android.storage.PreferencesStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class PendingApproval(
    val step: AgentStep,
    val title: String,
    val detail: String,
    val allowsVoice: Boolean,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class AgentUiState(
    val barState: BarState = BarState.IDLE,
    val statusText: String = "",
    val replyText: String = "",
    val lastRequest: String = "",
    val marks: List<OverlayMark> = emptyList(),
    val numberedNodes: List<NumberedNode> = emptyList(),
    val pendingApproval: PendingApproval? = null,
    val isLiveConnected: Boolean = false,
)

/**
 * Central loop orchestrating Opensky's rules:
 * 1. Local commands run FIRST with zero AI calls (RUN-1).
 * 2. Local "point to X" matches Accessibility nodes without AI.
 * 3. Every AI batch is validated before step 1 runs (RUN-2).
 * 4. Sensitive steps ask first with a 24s auto-cancel timeout (SafetyGuard).
 * 5. Stop always cancels the active job and clears overlays.
 */
class AgentOrchestrator(private val prefs: PreferencesStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val chatClient = ChatClient()
    private val repeatDetector = SafetyGuard.RepeatDetector()
    private val history = mutableListOf<Pair<String, String>>()

    private var activeTaskJob: Job? = null
    private var approvalDeferred: CompletableDeferred<Boolean>? = null
    private var liveClient: GeminiLiveClient? = null
    private var liveCallIdPending: String? = null

    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    fun submit(rawInput: String) {
        val text = rawInput.trim()
        if (text.isEmpty()) return

        // Handle stop immediately
        if (LocalCommands.isStopCommand(text)) {
            stop()
            return
        }

        // If waiting for approval, check voice allow/deny (except pay/delete!)
        val pending = _state.value.pendingApproval
        if (pending != null) {
            if (LocalCommands.isAllowCommand(text)) {
                if (pending.allowsVoice) answerApproval(true)
                else _state.update { it.copy(statusText = "Tap Allow to confirm this action.") }
                return
            }
            if (LocalCommands.isDenyCommand(text)) {
                answerApproval(false)
                return
            }
        }

        activeTaskJob?.cancel()
        _state.update { it.copy(lastRequest = text, replyText = "") }

        // 1. RUN-1: Check local built-in commands first (zero AI, zero screenshot)
        val localStep = LocalCommands.parse(text)
        if (localStep != null) {
            activeTaskJob = scope.launch {
                _state.update { it.copy(barState = BarState.WORKING, statusText = "Running locally…") }
                val ok = executeStep(localStep)
                if (localStep.action == ActionType.SHOW_NUMBERS) {
                    _state.update { it.copy(barState = BarState.IDLE, statusText = "Say \"click <number>\"") }
                } else {
                    showDone(if (ok) "Done" else "Couldn't run that command.")
                }
            }
            return
        }

        // 2. Local "point to <button>" lookup
        LocalCommands.parsePointTarget(text)?.let { target ->
            val service = OpenskyAccessibilityService.instance
            val node = service?.findBestMatchingNode(target)
            if (node != null) {
                val mark = OverlayMark.Box(
                    xNorm = node.left,
                    yNorm = node.top,
                    wNorm = (node.right - node.left).coerceAtLeast(24),
                    hNorm = (node.bottom - node.top).coerceAtLeast(24),
                    label = node.label,
                    expiresAtMs = System.currentTimeMillis() + 6000L,
                )
                setMarks(listOf(mark))
                showDone("Found \"${node.label}\"")
                return
            }
        }

        // 3. Live Gemini session
        if (prefs.liveMode && prefs.providerId == "google" && liveClient != null) {
            activeTaskJob = scope.launch {
                _state.update { it.copy(barState = BarState.WORKING, statusText = "Sending to Gemini Live…") }
                val shot = OpenskyAccessibilityService.instance?.captureJpegBase64()
                liveClient?.sendTextWithScreen(text, shot)
            }
            return
        }

        // 4. Turn-based AI agent loop (OpenAI-compatible Chat Completions)
        if (!prefs.hasKeyForActiveProvider()) {
            _state.update {
                it.copy(
                    barState = BarState.ERROR,
                    statusText = "Add an API key in Settings → Your AI, or try \"scroll down\" or \"open settings\".",
                )
            }
            return
        }

        activeTaskJob = scope.launch {
            runAiLoop(text)
        }
    }

    fun startLiveSession(): Boolean {
        val key = prefs.getApiKey("google")
        if (key.isBlank()) {
            _state.update { it.copy(barState = BarState.ERROR, statusText = "Add a Google API key for Live mode.") }
            return false
        }
        liveClient?.disconnect()
        val replyBuffer = StringBuilder()
        liveClient = GeminiLiveClient(object : GeminiLiveClient.Listener {
            override fun onReady() {
                scope.launch {
                    _state.update { it.copy(isLiveConnected = true, barState = BarState.LISTENING, statusText = "Gemini Live listening…") }
                }
            }

            override fun onTranscript(text: String) {
                scope.launch {
                    if (LocalCommands.isStopCommand(text)) stop()
                    else _state.update { it.copy(lastRequest = text) }
                }
            }

            override fun onReplyDelta(text: String) {
                scope.launch {
                    replyBuffer.append(text)
                    _state.update { it.copy(barState = BarState.REPLY, replyText = replyBuffer.toString()) }
                }
            }

            override fun onToolCalls(callId: String, steps: List<AgentStep>) {
                liveCallIdPending = callId
                activeTaskJob = scope.launch {
                    val resultSummary = runValidatedBatch(steps)
                    val nextShot = OpenskyAccessibilityService.instance?.captureJpegBase64()
                    liveClient?.sendToolResultAndNextScreen(callId, resultSummary, nextShot)
                }
            }

            override fun onTurnComplete() {
                scope.launch {
                    if (_state.value.replyText.isNotBlank()) {
                        replyBuffer.clear()
                    }
                }
            }

            override fun onError(message: String) {
                scope.launch {
                    _state.update { it.copy(isLiveConnected = false, barState = BarState.ERROR, statusText = message) }
                }
            }

            override fun onClosed() {
                scope.launch {
                    _state.update { it.copy(isLiveConnected = false, barState = BarState.IDLE, statusText = "") }
                }
            }
        }).also {
            it.connect(key, prefs.modelId.ifBlank { "gemini-4-live" })
        }
        return true
    }

    fun sendLiveAudioChunk(base64Pcm16k: String) {
        liveClient?.sendPcmAudio(base64Pcm16k)
    }

    fun sendLiveScreenFrame(base64Jpeg: String) {
        liveClient?.sendScreenFrame(base64Jpeg)
    }

    fun answerApproval(allowed: Boolean) {
        approvalDeferred?.complete(allowed)
        approvalDeferred = null
        _state.update { it.copy(pendingApproval = null) }
    }

    fun stop() {
        activeTaskJob?.cancel()
        activeTaskJob = null
        approvalDeferred?.complete(false)
        approvalDeferred = null
        liveClient?.disconnect()
        liveClient = null
        liveCallIdPending = null
        repeatDetector.reset()
        _state.update {
            it.copy(
                barState = BarState.IDLE,
                statusText = "Stopped",
                pendingApproval = null,
                marks = emptyList(),
                isLiveConnected = false,
            )
        }
    }

    fun clearReply() {
        _state.update { it.copy(barState = BarState.IDLE, replyText = "", statusText = "") }
    }

    fun pruneExpiredMarks() {
        val now = System.currentTimeMillis()
        _state.update { st ->
            val kept = st.marks.filter {
                val exp = when (it) {
                    is OverlayMark.Label -> it.expiresAtMs
                    is OverlayMark.Box -> it.expiresAtMs
                    is OverlayMark.Line -> it.expiresAtMs
                    is OverlayMark.Pointer -> it.expiresAtMs
                    is OverlayMark.Numbers -> it.expiresAtMs
                }
                exp > now
            }
            if (kept.size == st.marks.size) st else st.copy(marks = kept)
        }
    }

    private suspend fun runAiLoop(initialRequest: String) {
        val provider = AiProviders.byId(prefs.providerId)
        val baseUrl = if (provider.id == "custom") prefs.customBaseUrl else provider.baseUrl
        val apiKey = prefs.getApiKey(provider.id)
        val model = prefs.modelId.ifBlank { provider.models.first().id }
        repeatDetector.reset()

        var prompt = initialRequest
        var consecutiveErrors = 0

        for (round in 1..SafetyGuard.MAX_ROUNDS) {
            _state.update { it.copy(barState = BarState.WORKING, statusText = if (round == 1) "Looking at screen…" else "Checking screen (step $round)…") }
            val a11y = OpenskyAccessibilityService.instance
            val screenshot = a11y?.captureJpegBase64()
            val nodes = a11y?.collectVisibleNodes().orEmpty()

            when (val result = chatClient.requestTurn(
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = model,
                userMessage = prompt,
                screenshotJpegBase64 = screenshot,
                visibleNodes = nodes,
                history = history,
            )) {
                is AiTurnResult.Error -> {
                    _state.update { it.copy(barState = BarState.ERROR, statusText = result.message) }
                    return
                }
                is AiTurnResult.TextReply -> {
                    history += ("user" to initialRequest)
                    history += ("assistant" to result.text)
                    _state.update { it.copy(barState = BarState.REPLY, replyText = result.text, statusText = "") }
                    return
                }
                is AiTurnResult.Actions -> {
                    val outcome = runValidatedBatch(result.steps)
                    if (outcome.startsWith("INVALID:")) {
                        consecutiveErrors++
                        if (consecutiveErrors >= 2) {
                            _state.update { it.copy(barState = BarState.ERROR, statusText = "Stopped after two invalid AI plans.") }
                            return
                        }
                        prompt = "Your previous plan could not run: $outcome. Please return a valid batch."
                    } else if (outcome == "STOPPED_BY_USER" || outcome == "REPEAT_LIMIT") {
                        return
                    } else {
                        consecutiveErrors = 0
                        prompt = "Result: $outcome. Look at the updated screen. If finished, reply in one short sentence; otherwise take the next step."
                        delay(450L)
                    }
                }
            }
        }

        _state.update {
            it.copy(
                barState = BarState.PAUSED,
                statusText = "Paused after ${SafetyGuard.MAX_ROUNDS} rounds. Tap Stop or ask to continue.",
            )
        }
    }

    private suspend fun runValidatedBatch(steps: List<AgentStep>): String {
        val validSteps = when (val v = ActionValidator.validateBatch(steps)) {
            is ValidationResult.Invalid -> return "INVALID: ${v.reason}"
            is ValidationResult.Valid -> v.steps
        }

        val doneNotes = mutableListOf<String>()
        for (step in validSteps) {
            if (repeatDetector.recordAndCheckLimit(step)) {
                _state.update {
                    it.copy(barState = BarState.PAUSED, statusText = "Stopped repeating the same action.")
                }
                return "REPEAT_LIMIT"
            }

            if (SafetyGuard.needsApproval(step, prefs.askPolicy)) {
                val allowed = requestApproval(step)
                if (!allowed) {
                    _state.update { it.copy(barState = BarState.IDLE, statusText = "Not done. Cancelled.") }
                    return "STOPPED_BY_USER"
                }
            }

            _state.update {
                it.copy(
                    barState = BarState.WORKING,
                    statusText = describeProgress(step),
                )
            }
            val ok = executeStep(step)
            doneNotes += "${step.action.name.lowercase()}:${if (ok) "ok" else "failed"}"
            delay(220L)
        }
        return doneNotes.joinToString(", ")
    }

    private suspend fun requestApproval(step: AgentStep): Boolean {
        val (title, detail) = SafetyGuard.describeForApproval(step)
        val deferred = CompletableDeferred<Boolean>()
        approvalDeferred = deferred
        _state.update {
            it.copy(
                barState = BarState.ASKING,
                statusText = title,
                pendingApproval = PendingApproval(
                    step = step,
                    title = title,
                    detail = detail,
                    allowsVoice = SafetyGuard.allowsVoiceApproval(step),
                ),
            )
        }
        val answer = withTimeoutOrNull(SafetyGuard.APPROVAL_TIMEOUT_MS) { deferred.await() } ?: false
        approvalDeferred = null
        _state.update { it.copy(pendingApproval = null) }
        return answer
    }

    private suspend fun executeStep(step: AgentStep): Boolean {
        val a11y = OpenskyAccessibilityService.instance
        val now = System.currentTimeMillis()
        return when (step.action) {
            ActionType.OPEN -> a11y?.openApp(step.text.orEmpty()) ?: false
            ActionType.CLICK -> {
                val x = step.x ?: return false
                val y = step.y ?: return false
                setMarks(listOf(OverlayMark.Pointer(x, y, now + 1500L)))
                a11y?.tapNorm(x, y) ?: false
            }
            ActionType.DOUBLE_CLICK -> {
                val x = step.x ?: return false
                val y = step.y ?: return false
                setMarks(listOf(OverlayMark.Pointer(x, y, now + 1500L)))
                a11y?.doubleTapNorm(x, y) ?: false
            }
            ActionType.LONG_PRESS -> {
                val x = step.x ?: return false
                val y = step.y ?: return false
                setMarks(listOf(OverlayMark.Pointer(x, y, now + 1800L)))
                a11y?.longPressNorm(x, y) ?: false
            }
            ActionType.SWIPE -> {
                val x1 = step.x ?: return false
                val y1 = step.y ?: return false
                val x2 = step.endX ?: return false
                val y2 = step.endY ?: return false
                setMarks(listOf(OverlayMark.Line(x1, y1, y2, x2, now + 1500L)))
                a11y?.swipeNorm(x1, y1, x2, y2) ?: false
            }
            ActionType.SCROLL -> a11y?.scroll(step.amount ?: 700) ?: false
            ActionType.PRESS -> a11y?.performPressKey(step.text.orEmpty()) ?: false
            ActionType.TYPE -> a11y?.setFocusedText(step.text.orEmpty()) ?: false
            ActionType.LABEL -> {
                setMarks(listOf(OverlayMark.Label(step.text.orEmpty(), step.x ?: 500, step.y ?: 400, now + 6000L)))
                true
            }
            ActionType.BOX -> {
                setMarks(
                    listOf(
                        OverlayMark.Box(
                            xNorm = step.x ?: 0,
                            yNorm = step.y ?: 0,
                            wNorm = step.width ?: 120,
                            hNorm = step.height ?: 80,
                            label = step.text,
                            expiresAtMs = now + 6000L,
                        )
                    )
                )
                true
            }
            ActionType.LINE -> {
                setMarks(listOf(OverlayMark.Line(step.x ?: 0, step.y ?: 0, step.endY ?: 0, step.endX ?: 0, now + 6000L)))
                true
            }
            ActionType.WAIT -> {
                delay(400L)
                true
            }
            ActionType.SHOW_NUMBERS -> {
                val nodes = a11y?.collectVisibleNodes().orEmpty()
                _state.update {
                    it.copy(
                        numberedNodes = nodes,
                        marks = listOf(OverlayMark.Numbers(nodes, now + 15_000L)),
                    )
                }
                nodes.isNotEmpty()
            }
            ActionType.CLICK_NUMBER -> {
                val num = step.amount ?: return false
                val node = _state.value.numberedNodes.firstOrNull { it.index == num } ?: return false
                setMarks(listOf(OverlayMark.Pointer(node.centerX, node.centerY, now + 1500L)))
                a11y?.tapNorm(node.centerX, node.centerY) ?: false
            }
        }
    }

    private fun setMarks(marks: List<OverlayMark>) {
        _state.update { it.copy(marks = marks) }
    }

    private fun describeProgress(step: AgentStep): String = when (step.action) {
        ActionType.OPEN -> "Opening ${step.text}…"
        ActionType.CLICK -> "Tapping…"
        ActionType.DOUBLE_CLICK -> "Double tapping…"
        ActionType.LONG_PRESS -> "Pressing and holding…"
        ActionType.SWIPE -> "Swiping…"
        ActionType.SCROLL -> if ((step.amount ?: 0) > 0) "Scrolling down…" else "Scrolling up…"
        ActionType.PRESS -> "Pressing ${step.text}…"
        ActionType.TYPE -> "Typing…" // BAR-2: never display exact typed words in status
        ActionType.LABEL, ActionType.BOX, ActionType.LINE -> "Pointing it out…"
        ActionType.WAIT -> "Waiting…"
        ActionType.SHOW_NUMBERS -> "Numbering controls…"
        ActionType.CLICK_NUMBER -> "Tapping #${step.amount}…"
    }

    private fun showDone(message: String) {
        _state.update { it.copy(barState = BarState.DONE, statusText = message) }
        scope.launch {
            delay(2000L)
            if (_state.value.barState == BarState.DONE) {
                _state.update { it.copy(barState = BarState.IDLE, statusText = "") }
            }
        }
    }
}
