package com.opensky.android.core

/**
 * Port of Opensky's safety/approval rules (PRODUCT.md "Asking first", DESIGN.md rules 4 & 5):
 * - Paying and deleting NEVER allow voice-only confirmation (a tap is required).
 * - Timeout is 24 seconds; silence means "no".
 * - Loop guard (RUN-5): max 20 AI rounds per request, and repeated identical actions pause.
 */
object SafetyGuard {
    const val APPROVAL_TIMEOUT_MS = 24_000L
    const val MAX_ROUNDS = 20
    const val MAX_IDENTICAL_REPEATS = 6

    private val sensitiveEffects = setOf(
        ActionEffect.PAY,
        ActionEffect.DELETE,
        ActionEffect.SEND,
        ActionEffect.MOVE,
        ActionEffect.RUN,
        ActionEffect.AGREE,
    )

    fun needsApproval(step: AgentStep, policy: AskPolicy): Boolean {
        return when (policy) {
            AskPolicy.NEVER -> false
            AskPolicy.EVERY_ACTION -> {
                step.action !in setOf(ActionType.WAIT, ActionType.LABEL, ActionType.BOX, ActionType.LINE, ActionType.SHOW_NUMBERS)
            }
            AskPolicy.ONLY_WHEN_IT_MATTERS -> step.effect in sensitiveEffects
        }
    }

    fun allowsVoiceApproval(step: AgentStep): Boolean = !step.effect.requiresTapConfirmation

    fun describeForApproval(step: AgentStep): Pair<String, String> {
        val title = when (step.effect) {
            ActionEffect.PAY -> "Allow this payment action?"
            ActionEffect.DELETE -> "Allow deleting this?"
            ActionEffect.SEND -> "Allow sending this?"
            ActionEffect.MOVE -> "Allow moving this?"
            ActionEffect.RUN -> "Allow running this action?"
            ActionEffect.AGREE -> "Allow accepting this?"
            ActionEffect.NOTHING -> "Allow this ${step.action.name.lowercase().replace('_', ' ')}?"
        }
        val detail = when {
            !step.target.isNullOrBlank() -> step.target
            step.action == ActionType.TYPE -> "Type ${step.text?.length ?: 0} characters"
            step.action == ActionType.OPEN -> "Open ${step.text}"
            step.action == ActionType.PRESS -> "Press ${step.text}"
            step.action == ActionType.CLICK -> "Tap at (${step.x}, ${step.y})"
            step.action == ActionType.DOUBLE_CLICK -> "Double tap at (${step.x}, ${step.y})"
            step.action == ActionType.LONG_PRESS -> "Long press at (${step.x}, ${step.y})"
            step.action == ActionType.SWIPE -> "Swipe from (${step.x}, ${step.y}) to (${step.endX}, ${step.endY})"
            step.action == ActionType.SCROLL -> "Scroll ${if ((step.amount ?: 0) > 0) "down" else "up"}"
            else -> step.effect.description
        }
        return title to detail
    }

    /** Tracks repeated identical actions inside a single task (RUN-5). */
    class RepeatDetector {
        private val counts = mutableMapOf<String, Int>()

        fun recordAndCheckLimit(step: AgentStep): Boolean {
            val signature = "${step.action}|${step.x}|${step.y}|${step.text}|${step.amount}"
            val next = (counts[signature] ?: 0) + 1
            counts[signature] = next
            return next >= MAX_IDENTICAL_REPEATS
        }

        fun reset() {
            counts.clear()
        }
    }
}
