package com.opensky.android.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Port of Opensky's desktop tool schema (app/commands.js & PRODUCT.md "The 14 actions")
 * adapted for Android touch/accessibility controls.
 *
 * Coordinates use normalized 0..1000 space (matching Opensky's screen coordinate system)
 * so the model never has to know physical screen pixel dimensions.
 */
@Serializable
enum class ActionType {
    @SerialName("open") OPEN,
    @SerialName("click") CLICK,
    @SerialName("double_click") DOUBLE_CLICK,
    @SerialName("long_press") LONG_PRESS,
    @SerialName("swipe") SWIPE,
    @SerialName("scroll") SCROLL,
    @SerialName("press") PRESS,
    @SerialName("type") TYPE,
    @SerialName("label") LABEL,
    @SerialName("box") BOX,
    @SerialName("line") LINE,
    @SerialName("wait") WAIT,
    @SerialName("show_numbers") SHOW_NUMBERS,
    @SerialName("click_number") CLICK_NUMBER,
}

/**
 * Every AI-proposed step MUST declare its effect. This can only make Opensky ask more often,
 * never less (PRODUCT.md RUN-2 / DESIGN.md rule 4).
 */
@Serializable
enum class ActionEffect(val requiresTapConfirmation: Boolean, val description: String) {
    @SerialName("pay") PAY(true, "Paying or checkout"),
    @SerialName("delete") DELETE(true, "Deleting data"),
    @SerialName("send") SEND(false, "Sending a message or post"),
    @SerialName("move") MOVE(false, "Moving or modifying files"),
    @SerialName("run") RUN(false, "Running a sensitive action"),
    @SerialName("agree") AGREE(false, "Accepting terms or permissions"),
    @SerialName("nothing") NOTHING(false, "No lasting effect"),
}

@Serializable
data class AgentStep(
    val action: ActionType,
    val effect: ActionEffect = ActionEffect.NOTHING,
    val x: Int? = null,
    val y: Int? = null,
    val endX: Int? = null,
    val endY: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val amount: Int? = null,
    val text: String? = null,
    val target: String? = null,
)

@Serializable
data class AgentBatch(
    val steps: List<AgentStep> = emptyList(),
    val summary: String? = null,
)

@Serializable
data class NumberedNode(
    val index: Int,
    val label: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val isClickable: Boolean,
    val isEditable: Boolean,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

sealed interface OverlayMark {
    data class Label(val text: String, val xNorm: Int, val yNorm: Int, val expiresAtMs: Long) : OverlayMark
    data class Box(val xNorm: Int, val yNorm: Int, val wNorm: Int, val hNorm: Int, val label: String?, val expiresAtMs: Long) : OverlayMark
    data class Line(val x1Norm: Int, val y1Norm: Int, val y2Norm: Int, val x2Norm: Int, val expiresAtMs: Long) : OverlayMark
    data class Pointer(val xNorm: Int, val yNorm: Int, val expiresAtMs: Long) : OverlayMark
    data class Numbers(val nodes: List<NumberedNode>, val expiresAtMs: Long) : OverlayMark
}

enum class BarState {
    IDLE,
    LISTENING,
    WORKING,
    ASKING,
    PAUSED,
    DONE,
    REPLY,
    ERROR,
}

enum class AskPolicy(val label: String, val detail: String) {
    ONLY_WHEN_IT_MATTERS("Only when it matters", "Ask before paying, deleting, sending, moving, or agreeing."),
    EVERY_ACTION("Every action", "Review every tap, swipe, and text entry before it runs."),
    NEVER("Never", "Act immediately without asking (Stop still works)."),
}

sealed interface ValidationResult {
    data class Valid(val steps: List<AgentStep>) : ValidationResult
    data class Invalid(val reason: String) : ValidationResult
}

/**
 * Port of RUN-2 batch validation:
 * 1 to 8 steps validated BEFORE the first step runs. If one is wrong, none of them run.
 */
object ActionValidator {
    const val MAX_STEPS_PER_BATCH = 8
    const val MAX_TYPE_LENGTH = 5000
    const val MAX_SCROLL_AMOUNT = 3000

    val allowedPressKeys = setOf(
        "back", "home", "recents", "notifications", "quick_settings",
        "power_dialog", "screenshot", "enter", "delete", "backspace",
        "up", "down", "left", "right",
    )

    fun validateBatch(steps: List<AgentStep>): ValidationResult {
        if (steps.isEmpty()) return ValidationResult.Invalid("Batch has no steps.")
        if (steps.size > MAX_STEPS_PER_BATCH) {
            return ValidationResult.Invalid("Too many steps (${steps.size}). Maximum is $MAX_STEPS_PER_BATCH per batch.")
        }
        for ((idx, step) in steps.withIndex()) {
            val error = validateStep(step)
            if (error != null) return ValidationResult.Invalid("Step ${idx + 1} (${step.action}): $error")
        }
        return ValidationResult.Valid(steps)
    }

    private fun validateStep(step: AgentStep): String? {
        return when (step.action) {
            ActionType.OPEN -> {
                if (step.text.isNullOrBlank()) "Missing app or target name."
                else null
            }
            ActionType.CLICK, ActionType.DOUBLE_CLICK, ActionType.LONG_PRESS -> {
                validatePoint(step.x, step.y)
            }
            ActionType.SWIPE -> {
                validatePoint(step.x, step.y) ?: validatePoint(step.endX, step.endY)
            }
            ActionType.SCROLL -> {
                val amt = step.amount ?: 600
                if (amt !in -MAX_SCROLL_AMOUNT..MAX_SCROLL_AMOUNT || amt == 0) {
                    "Scroll amount must be between -$MAX_SCROLL_AMOUNT and $MAX_SCROLL_AMOUNT (non-zero)."
                } else null
            }
            ActionType.PRESS -> {
                val key = step.text?.trim()?.lowercase()
                if (key.isNullOrEmpty() || key !in allowedPressKeys) {
                    "Unsupported key '$key'. Allowed: ${allowedPressKeys.sorted().joinToString(", ")}."
                } else null
            }
            ActionType.TYPE -> {
                val txt = step.text
                when {
                    txt.isNullOrEmpty() -> "Missing text to type."
                    txt.length > MAX_TYPE_LENGTH -> "Text exceeds $MAX_TYPE_LENGTH characters."
                    else -> null
                }
            }
            ActionType.LABEL -> {
                if (step.text.isNullOrBlank()) "Missing label text."
                else validatePoint(step.x ?: 500, step.y ?: 400)
            }
            ActionType.BOX -> {
                val pointErr = validatePoint(step.x, step.y)
                if (pointErr != null) return pointErr
                val w = step.width ?: return "Missing box width."
                val h = step.height ?: return "Missing box height."
                if (w !in 1..1000 || h !in 1..1000) "Box size must be within 1..1000."
                else null
            }
            ActionType.LINE -> {
                validatePoint(step.x, step.y) ?: validatePoint(step.endX, step.endY)
            }
            ActionType.WAIT -> null
            ActionType.SHOW_NUMBERS -> null
            ActionType.CLICK_NUMBER -> {
                val n = step.amount ?: return "Missing badge number."
                if (n <= 0) "Badge number must be positive." else null
            }
        }
    }

    private fun validatePoint(x: Int?, y: Int?): String? {
        if (x == null || y == null) return "Missing x or y coordinate (0..1000)."
        if (x !in 0..1000 || y !in 0..1000) return "Coordinate ($x, $y) is outside screen bounds (0..1000)."
        return null
    }
}
