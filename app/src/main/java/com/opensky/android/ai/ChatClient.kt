package com.opensky.android.ai

import com.opensky.android.core.ActionEffect
import com.opensky.android.core.ActionType
import com.opensky.android.core.AgentStep
import com.opensky.android.core.NumberedNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

sealed interface AiTurnResult {
    data class TextReply(val text: String) : AiTurnResult
    data class Actions(val steps: List<AgentStep>, val note: String?) : AiTurnResult
    data class Error(val message: String, val isAuthOrQuota: Boolean = false) : AiTurnResult
}

/**
 * OpenAI-compatible Chat Completions client supporting screenshots + native `screen` tool calling.
 * Works with OpenAI, Google OpenAI endpoint, OpenRouter, Vercel AI Gateway, DeepSeek,
 * TrustedRouter, Ollama, LM Studio, and any OpenAI-compatible server.
 */
class ChatClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun requestTurn(
        baseUrl: String,
        apiKey: String,
        model: String,
        userMessage: String,
        screenshotJpegBase64: String?,
        visibleNodes: List<NumberedNode> = emptyList(),
        history: List<Pair<String, String>> = emptyList(),
    ): AiTurnResult = withContext(Dispatchers.IO) {
        if (!AiProviders.isAllowedBaseUrl(baseUrl)) {
            return@withContext AiTurnResult.Error(
                "Use HTTPS for public servers. Plain HTTP only works on localhost or your local network."
            )
        }

        val endpoint = baseUrl.trimEnd('/') + "/chat/completions"
        val messages = buildJsonArray {
            add(buildJsonObject {
                put("role", "system")
                put("content", AiProviders.systemPrompt)
            })
            for ((role, text) in history.takeLast(8)) {
                add(buildJsonObject {
                    put("role", role)
                    put("content", text)
                })
            }
            add(buildJsonObject {
                put("role", "user")
                put("content", buildJsonArray {
                    val nodesSummary = if (visibleNodes.isNotEmpty()) {
                        val lines = visibleNodes.take(40).joinToString("\n") {
                            "[${it.index}] \"${it.label}\" @ (${it.centerX},${it.centerY})" +
                                if (it.isEditable) " [input]" else ""
                        }
                        "\n\nVisible controls (0..1000 normalized):\n$lines"
                    } else ""
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", userMessage + nodesSummary)
                    })
                    if (!screenshotJpegBase64.isNullOrBlank()) {
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject {
                                put("url", "data:image/jpeg;base64,$screenshotJpegBase64")
                            })
                        })
                    }
                })
            })
        }

        val bodyJson = buildJsonObject {
            put("model", model)
            put("messages", messages)
            put("tools", buildJsonArray { add(screenToolSchema()) })
            put("tool_choice", "auto")
            put("temperature", 0.1)
        }

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(bodyJson.toString().toRequestBody(jsonMedia))
            .header("X-Title", "Opensky Android")
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }

        try {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val isAuth = resp.code == 401 || resp.code == 402 || resp.code == 403 || resp.code == 429
                    val msg = when (resp.code) {
                        401, 403 -> "That API key wasn't accepted (HTTP ${resp.code}). Check Settings → Your AI."
                        402, 429 -> "Rate limit or quota reached (HTTP ${resp.code})."
                        404 -> "Model '$model' wasn't found on this server."
                        else -> "AI request failed (HTTP ${resp.code})."
                    }
                    return@withContext AiTurnResult.Error(msg, isAuthOrQuota = isAuth)
                }

                parseResponse(rawBody)
            }
        } catch (e: Exception) {
            AiTurnResult.Error("Couldn't reach AI: ${e.message ?: "network error"}")
        }
    }

    private fun parseResponse(rawBody: String): AiTurnResult {
        return try {
            val root = json.parseToJsonElement(rawBody).jsonObject
            val message = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
                ?: return AiTurnResult.Error("AI returned an empty reply.")

            val textContent = message["content"]?.let {
                if (it is JsonPrimitive) it.contentOrNull else null
            }?.trim().orEmpty()

            val toolCalls = message["tool_calls"]?.jsonArray
            if (toolCalls != null && toolCalls.isNotEmpty()) {
                val firstCall = toolCalls.first().jsonObject
                val fn = firstCall["function"]?.jsonObject
                val fnName = fn?.get("name")?.jsonPrimitive?.contentOrNull
                val argsRaw = fn?.get("arguments")?.jsonPrimitive?.contentOrNull
                if (fnName == "screen" && !argsRaw.isNullOrBlank()) {
                    val argsObj = json.parseToJsonElement(argsRaw).jsonObject
                    val stepsArr = argsObj["steps"]?.jsonArray ?: JsonArray(emptyList())
                    val steps = stepsArr.mapNotNull { parseStep(it.jsonObject) }
                    if (steps.isNotEmpty()) {
                        return AiTurnResult.Actions(steps, textContent.ifBlank { null })
                    }
                }
            }

            if (textContent.isNotBlank()) {
                AiTurnResult.TextReply(textContent)
            } else {
                AiTurnResult.Error("AI returned neither text nor actions.")
            }
        } catch (e: Exception) {
            AiTurnResult.Error("Couldn't parse AI response: ${e.message}")
        }
    }

    private fun parseStep(obj: JsonObject): AgentStep? {
        val actionStr = obj["action"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: return null
        val action = ActionType.entries.firstOrNull { it.name == actionStr } ?: return null
        val effectStr = obj["effect"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "NOTHING"
        val effect = ActionEffect.entries.firstOrNull { it.name == effectStr } ?: ActionEffect.NOTHING

        return AgentStep(
            action = action,
            effect = effect,
            x = obj["x"]?.jsonPrimitive?.intOrNull,
            y = obj["y"]?.jsonPrimitive?.intOrNull,
            endX = obj["endX"]?.jsonPrimitive?.intOrNull,
            endY = obj["endY"]?.jsonPrimitive?.intOrNull,
            width = obj["width"]?.jsonPrimitive?.intOrNull,
            height = obj["height"]?.jsonPrimitive?.intOrNull,
            amount = obj["amount"]?.jsonPrimitive?.intOrNull,
            text = obj["text"]?.jsonPrimitive?.contentOrNull,
            target = obj["target"]?.jsonPrimitive?.contentOrNull,
        )
    }

    companion object {
        fun screenToolSchema(): JsonObject = buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "screen")
                put("description", "Control or annotate the Android screen. Use normalized coordinates 0..1000.")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("required", buildJsonArray { add(JsonPrimitive("steps")) })
                    put("properties", buildJsonObject {
                        put("steps", buildJsonObject {
                            put("type", "array")
                            put("minItems", 1)
                            put("maxItems", 8)
                            put("items", buildJsonObject {
                                put("type", "object")
                                put("required", buildJsonArray {
                                    add(JsonPrimitive("action"))
                                    add(JsonPrimitive("effect"))
                                })
                                put("properties", buildJsonObject {
                                    put("action", buildJsonObject {
                                        put("type", "string")
                                        put("enum", buildJsonArray {
                                            ActionType.entries.forEach { add(JsonPrimitive(it.name.lowercase())) }
                                        })
                                    })
                                    put("effect", buildJsonObject {
                                        put("type", "string")
                                        put("enum", buildJsonArray {
                                            ActionEffect.entries.forEach { add(JsonPrimitive(it.name.lowercase())) }
                                        })
                                    })
                                    put("x", buildJsonObject { put("type", "integer") })
                                    put("y", buildJsonObject { put("type", "integer") })
                                    put("endX", buildJsonObject { put("type", "integer") })
                                    put("endY", buildJsonObject { put("type", "integer") })
                                    put("width", buildJsonObject { put("type", "integer") })
                                    put("height", buildJsonObject { put("type", "integer") })
                                    put("amount", buildJsonObject { put("type", "integer") })
                                    put("text", buildJsonObject { put("type", "string") })
                                    put("target", buildJsonObject { put("type", "string") })
                                })
                            })
                        })
                    })
                })
            })
        }
    }
}
