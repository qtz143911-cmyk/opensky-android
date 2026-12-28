package com.opensky.android

import com.opensky.android.ai.AiProviders
import com.opensky.android.ai.KeyRecognition
import com.opensky.android.core.ActionEffect
import com.opensky.android.core.ActionType
import com.opensky.android.core.ActionValidator
import com.opensky.android.core.AgentStep
import com.opensky.android.core.AskPolicy
import com.opensky.android.core.LocalCommands
import com.opensky.android.core.SafetyGuard
import com.opensky.android.core.ValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenskyCoreTest {

    @Test
    fun parsesMultilingualScrollCommandsLocally() {
        assertEquals(700, LocalCommands.parse("scroll down")?.amount)
        assertEquals(-700, LocalCommands.parse("scroll up")?.amount)
        assertEquals(700, LocalCommands.parse("Desplázate hacia abajo")?.amount)
        assertEquals(700, LocalCommands.parse("مرر للأسفل")?.amount)
        assertEquals(700, LocalCommands.parse("Sogeza chini")?.amount)
        assertEquals(700, LocalCommands.parse("向下滚动")?.amount)
        assertEquals(700, LocalCommands.parse("niche scroll karo")?.amount)
        assertEquals(-400, LocalCommands.parse("scroll up 400")?.amount)
    }

    @Test
    fun parsesAppOpenAndNumbersCommands() {
        val openSettings = LocalCommands.parse("open the settings app")
        assertNotNull(openSettings)
        assertEquals(ActionType.OPEN, openSettings?.action)
        assertEquals("settings", openSettings?.text)

        val showNums = LocalCommands.parse("show numbers")
        assertEquals(ActionType.SHOW_NUMBERS, showNums?.action)

        val clickTwo = LocalCommands.parse("click 2")
        assertEquals(ActionType.CLICK_NUMBER, clickTwo?.action)
        assertEquals(2, clickTwo?.amount)

        val label = LocalCommands.parse("label Hello World")
        assertEquals(ActionType.LABEL, label?.action)
        assertEquals("Hello World", label?.text)
    }

    @Test
    fun validatesRun2BatchLimitsAndCoordinates() {
        val valid = ActionValidator.validateBatch(
            listOf(AgentStep(ActionType.CLICK, effect = ActionEffect.NOTHING, x = 500, y = 500))
        )
        assertTrue(valid is ValidationResult.Valid)

        val outOfBounds = ActionValidator.validateBatch(
            listOf(AgentStep(ActionType.CLICK, effect = ActionEffect.NOTHING, x = 1200, y = 500))
        )
        assertTrue(outOfBounds is ValidationResult.Invalid)

        val tooMany = ActionValidator.validateBatch(
            List(9) { AgentStep(ActionType.WAIT) }
        )
        assertTrue(tooMany is ValidationResult.Invalid)
    }

    @Test
    fun enforcesSafetyGuardPolicies() {
        val payStep = AgentStep(ActionType.CLICK, effect = ActionEffect.PAY, x = 100, y = 200)
        val normalClick = AgentStep(ActionType.CLICK, effect = ActionEffect.NOTHING, x = 100, y = 200)

        assertTrue(SafetyGuard.needsApproval(payStep, AskPolicy.ONLY_WHEN_IT_MATTERS))
        assertFalse(SafetyGuard.allowsVoiceApproval(payStep)) // pay requires a tap!
        assertFalse(SafetyGuard.needsApproval(normalClick, AskPolicy.ONLY_WHEN_IT_MATTERS))
        assertTrue(SafetyGuard.needsApproval(normalClick, AskPolicy.EVERY_ACTION))

        val detector = SafetyGuard.RepeatDetector()
        repeat(5) { assertFalse(detector.recordAndCheckLimit(normalClick)) }
        assertTrue(detector.recordAndCheckLimit(normalClick)) // 6th triggers RUN-5 limit
    }

    @Test
    fun recognizesApiKeysAndEnforcesHttpsRule() {
        assertTrue(AiProviders.recognizeKey("AIzaSy123456789") is KeyRecognition.Recognized)
        assertTrue(AiProviders.recognizeKey("sk-proj-abc12345") is KeyRecognition.Recognized)
        assertTrue(AiProviders.recognizeKey("sk-or-v1-abc123") is KeyRecognition.Recognized)
        assertTrue(AiProviders.recognizeKey("sk-unknown12345") is KeyRecognition.Ambiguous)

        assertTrue(AiProviders.isAllowedBaseUrl("https://api.openai.com/v1"))
        assertTrue(AiProviders.isAllowedBaseUrl("http://127.0.0.1:11434/v1"))
        assertTrue(AiProviders.isAllowedBaseUrl("http://192.168.1.20:8080/v1"))
        assertFalse(AiProviders.isAllowedBaseUrl("http://example.com/v1"))
    }
}
