package com.opensky.android.core

/**
 * Port of app/commands.js (RUN-1):
 * Built-in commands, numbers, and app launches recognized BEFORE any AI is called.
 * Zero screenshots, zero model calls, zero latency.
 *
 * Includes English + Hindi/Hinglish quick commands for voice responsiveness.
 */
object LocalCommands {
    private val appAliases = mapOf(
        "settings" to "settings",
        "system settings" to "settings",
        "सेटिंग्स" to "settings",
        "browser" to "browser",
        "chrome" to "chrome",
        "google chrome" to "chrome",
        "क्रोम" to "chrome",
        "calculator" to "calculator",
        "calc" to "calculator",
        "files" to "files",
        "file manager" to "files",
        "downloads" to "downloads",
        "camera" to "camera",
        "कैमरा" to "camera",
        "calendar" to "calendar",
        "mail" to "mail",
        "gmail" to "mail",
        "email" to "mail",
        "notes" to "notes",
        "music" to "music",
        "spotify" to "spotify",
        "youtube" to "youtube",
        "whatsapp" to "whatsapp",
        "maps" to "maps",
        "phone" to "phone",
        "dialer" to "phone",
        "messages" to "messages",
        "sms" to "messages",
    )

    private val appPackages = mapOf(
        "chrome" to "com.android.chrome",
        "youtube" to "com.google.android.youtube",
        "whatsapp" to "com.whatsapp",
        "spotify" to "com.spotify.music",
        "maps" to "com.google.android.apps.maps",
        "mail" to "com.google.android.gm",
        "calendar" to "com.google.android.calendar",
        "notes" to "com.google.android.keep",
        "calculator" to "com.google.android.calculator",
        "files" to "com.google.android.documentsui",
    )

    fun packageFor(name: String): String? = appPackages[name.lowercase()]

    fun parse(rawInput: String): AgentStep? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        // Direct text typing (preserves casing)
        Regex("""^type\s+([\s\S]+)$""", RegexOption.IGNORE_CASE).matchEntire(trimmed)?.let {
            val payload = it.groupValues[1]
            if (payload.isNotBlank()) return AgentStep(action = ActionType.TYPE, text = payload)
        }

        // Direct overlay label
        Regex("""^label\s+([\s\S]+)$""", RegexOption.IGNORE_CASE).matchEntire(trimmed)?.let {
            return AgentStep(action = ActionType.LABEL, text = it.groupValues[1].trim(), x = 500, y = 400)
        }

        val normalized = cleanTranscript(trimmed)

        // Show numbered UI badges
        if (normalized in setOf("show numbers", "numbers", "number buttons", "नंबर दिखाओ")) {
            return AgentStep(action = ActionType.SHOW_NUMBERS)
        }

        // Click a numbered badge (e.g., "click 2", "tap 3")
        Regex("""^(?:click|tap|press)\s+(?:number\s+)?(\d+)$""").matchEntire(normalized)?.let {
            val index = it.groupValues[1].toIntOrNull()
            if (index != null && index > 0) {
                return AgentStep(action = ActionType.CLICK_NUMBER, amount = index)
            }
        }

        // Scroll commands (English, Spanish, Arabic, Swahili, Chinese, Hindi/Hinglish)
        Regex("""^scroll\s+down(?:\s+(\d+))?(?:\s+a\s+bit)?$""").matchEntire(normalized)?.let {
            val amount = it.groupValues[1].toIntOrNull()?.coerceIn(100, ActionValidator.MAX_SCROLL_AMOUNT) ?: 700
            return AgentStep(action = ActionType.SCROLL, amount = amount)
        }
        Regex("""^scroll\s+up(?:\s+(\d+))?(?:\s+a\s+bit)?$""").matchEntire(normalized)?.let {
            val amount = it.groupValues[1].toIntOrNull()?.coerceIn(100, ActionValidator.MAX_SCROLL_AMOUNT) ?: 700
            return AgentStep(action = ActionType.SCROLL, amount = -amount)
        }
        if (normalized in setOf(
                "desplázate hacia abajo", "مرر للأسفل", "sogeza chini", "向下滚动",
                "नीचे स्क्रॉल करो", "नीचे जाओ", "niche scroll karo", "neeche scroll karo", "page down"
            )
        ) {
            return AgentStep(action = ActionType.SCROLL, amount = 700)
        }
        if (normalized in setOf(
                "desplázate hacia arriba", "مرر للأعلى", "sogeza juu", "向上滚动",
                "ऊपर स्क्रॉल करो", "ऊपर जाओ", "upar scroll karo", "page up"
            )
        ) {
            return AgentStep(action = ActionType.SCROLL, amount = -700)
        }

        // Global Android navigation keys
        when (normalized) {
            "back", "go back", "पीछे", "पीछे जाओ", "wapas jao" ->
                return AgentStep(action = ActionType.PRESS, text = "back")
            "home", "go home", "होम", "होम पर जाओ" ->
                return AgentStep(action = ActionType.PRESS, text = "home")
            "recents", "recent apps", "switch app", "recent" ->
                return AgentStep(action = ActionType.PRESS, text = "recents")
            "notifications", "open notifications", "show notifications", "नोटिफिकेशन" ->
                return AgentStep(action = ActionType.PRESS, text = "notifications")
            "quick settings", "control center" ->
                return AgentStep(action = ActionType.PRESS, text = "quick_settings")
            "screenshot", "take screenshot", "स्क्रीनशॉट" ->
                return AgentStep(action = ActionType.PRESS, text = "screenshot")
            "enter", "press enter" ->
                return AgentStep(action = ActionType.PRESS, text = "enter")
        }

        // Open known apps / folders
        Regex("""^open\s+(?:up\s+)?(?:(?:my|the)\s+)?([a-z\s]+?)(?:\s+(?:app|folder))?$""").matchEntire(normalized)?.let {
            val rawName = it.groupValues[1].trim()
            val mapped = appAliases[rawName]
            if (mapped != null) return AgentStep(action = ActionType.OPEN, text = mapped)
        }
        Regex("""^(.+?)\s+खोलो$""").matchEntire(normalized)?.let {
            val rawName = it.groupValues[1].trim()
            val mapped = appAliases[rawName]
            if (mapped != null) return AgentStep(action = ActionType.OPEN, text = mapped)
        }

        // Explicit local stop
        return null
    }

    /** Matches "point to the Search button" / "find Save" for local Accessibility tree lookup without AI. */
    fun parsePointTarget(rawInput: String): String? {
        val normalized = cleanTranscript(rawInput)
        val patterns = listOf(
            Regex("""^point\s+to\s+(?:the\s+)?(.+?)(?:\s+button)?$"""),
            Regex("""^show\s+me\s+(?:the\s+)?(.+?)(?:\s+button)?$"""),
            Regex("""^where\s+is\s+(?:the\s+)?(.+?)(?:\s+button)?$"""),
            Regex("""^find\s+(?:the\s+)?(.+?)(?:\s+button)?$"""),
        )
        for (p in patterns) {
            p.matchEntire(normalized)?.let {
                val target = it.groupValues[1].trim()
                if (target.isNotEmpty() && target.length <= 40) return target
            }
        }
        return null
    }

    fun isStopCommand(rawInput: String): Boolean {
        val normalized = cleanTranscript(rawInput)
        return normalized in setOf("stop", "cancel", "रुक जाओ", "रुको", "ruko", "band karo")
    }

    fun isAllowCommand(rawInput: String): Boolean {
        val normalized = cleanTranscript(rawInput)
        return normalized in setOf("allow", "yes", "go ahead", "approve", "हां", "हा", "अनुमति दो")
    }

    fun isDenyCommand(rawInput: String): Boolean {
        val normalized = cleanTranscript(rawInput)
        return normalized in setOf("no", "deny", "don't", "dont", "cancel", "नहीं", "मत करो")
    }

    fun cleanTranscript(input: String): String =
        input.trim()
            .lowercase()
            .replace(Regex("""[.!?।。]+$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
}
