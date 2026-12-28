package com.opensky.android.ai

import com.opensky.android.core.ActionEffect
import com.opensky.android.core.ActionType
import com.opensky.android.core.AgentStep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Port of app/gemini-wire.js:
 * Connects to Google's Gemini Live BidiGenerateContent WebSocket API.
 * - Streams 16kHz PCM audio (`realtimeInput.audio`) and JPEG screen frames (`realtimeInput.video`).
 * - Uses `MEDIA_RESOLUTION_HIGH` so small phone buttons stay sharp (gemini-wire.js line 59).
 * - Uses ordered `clientContent` turns for typed requests and post-action screenshots.
 * - Sends tool responses with `scheduling: "SILENT"` followed by the full-detail screen turn.
 */
class GeminiLiveClient(
    private val listener: Listener,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build(),
) {
    interface Listener {
        fun onReady()
        fun onTranscript(text: String)
        fun onReplyDelta(text: String)
        fun onToolCalls(callId: String, steps: List<AgentStep>)
        fun onTurnComplete()
        fun onError(message: String)
        fun onClosed()
    }

    private val json = Json { ignoreUnknownKeys = true }
    private var webSocket: WebSocket? = null
    private var resumptionHandle: String? = null

    fun connect(apiKey: String, model: String = "gemini-4-live") {
        disconnect()
        val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$encodedKey"
        val request = Request.Builder().url(url).build()

        webSocket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                ws.send(buildSetupFrame(model))
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleIncoming(text)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                val msg = if (code == 401 || code == 403 || code == 429) {
                    "Gemini Live rejected the connection (HTTP $code)."
                } else {
                    "Gemini Live connection failed: ${t.message ?: "unknown error"}"
                }
                listener.onError(msg)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                listener.onClosed()
            }
        })
    }

    fun sendPcmAudio(base64Pcm16k: String) {
        val frame = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audio", buildJsonObject {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", base64Pcm16k)
                })
            })
        }
        webSocket?.send(frame.toString())
    }

    fun sendScreenFrame(base64Jpeg: String) {
        val frame = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("video", buildJsonObject {
                    put("mimeType", "image/jpeg")
                    put("data", base64Jpeg)
                })
            })
        }
        webSocket?.send(frame.toString())
    }

    fun sendTextWithScreen(text: String, base64Jpeg: String?) {
        val frame = buildJsonObject {
            put("clientContent", buildJsonObject {
                put("turns", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            if (!base64Jpeg.isNullOrBlank()) {
                                add(buildJsonObject {
                                    put("inlineData", buildJsonObject {
                                        put("mimeType", "image/jpeg")
                                        put("data", base64Jpeg)
                                    })
                                })
                            }
                            add(buildJsonObject { put("text", text) })
                        })
                    })
                })
                put("turnComplete", true)
            })
        }
        webSocket?.send(frame.toString())
    }

    fun sendToolResultAndNextScreen(callId: String, summary: String, nextScreenJpegBase64: String?) {
        val toolResp = buildJsonObject {
            put("toolResponse", buildJsonObject {
                put("functionResponses", buildJsonArray {
                    add(buildJsonObject {
                        put("id", callId)
                        put("name", "screen")
                        put("scheduling", "SILENT")
                        put("response", buildJsonObject { put("result", summary) })
                    })
                })
            })
        }
        webSocket?.send(toolResp.toString())
        if (!nextScreenJpegBase64.isNullOrBlank()) {
            sendTextWithScreen(
                "The screen after that step. If nothing is left to do, answer in one short sentence. Otherwise do the next step.",
                nextScreenJpegBase64
            )
        }
    }

    fun disconnect() {
        webSocket?.close(1000, "Stopped by user")
        webSocket = null
    }

    private fun buildSetupFrame(model: String): String {
        val modelPath = if (model.startsWith("models/")) model else "models/$model"
        return buildJsonObject {
            put("setup", buildJsonObject {
                put("model", modelPath)
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                    put("mediaResolution", "MEDIA_RESOLUTION_HIGH")
                })
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", AiProviders.systemPrompt) })
                    })
                })
                put("inputAudioTranscription", buildJsonObject {})
                put("outputAudioTranscription", buildJsonObject {})
                put("realtimeInputConfig", buildJsonObject {
                    put("automaticActivityDetection", buildJsonObject {
                        put("silenceDurationMs", 260)
                    })
                })
                put("contextWindowCompression", buildJsonObject {
                    put("slidingWindow", buildJsonObject {})
                })
                put("sessionResumption", buildJsonObject {
                    resumptionHandle?.let { put("handle", it) }
                })
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            add(buildJsonObject {
                                put("name", "screen")
                                put("description", "Control or annotate the Android screen (0..1000 normalized coordinates).")
                                put("behavior", "NON_BLOCKING")
                                put(
                                    "parametersJsonSchema",
                                    ChatClient.screenToolSchema()["function"]!!.jsonObject["parameters"]!!
                                )
                            })
                        })
                    })
                })
            })
        }.toString()
    }

    private fun handleIncoming(raw: String) {
        runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            if (root.containsKey("setupComplete")) {
                listener.onReady()
                return
            }
            root["sessionResumptionUpdate"]?.jsonObject?.get("newHandle")?.jsonPrimitive?.contentOrNull?.let {
                resumptionHandle = it
            }
            root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull?.let {
                listener.onError("Gemini Live error: $it")
                return
            }
            val serverContent = root["serverContent"]?.jsonObject
            serverContent?.get("inputTranscription")?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull?.let {
                if (it.isNotBlank()) listener.onTranscript(it)
            }
            serverContent?.get("outputTranscription")?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull?.let {
                if (it.isNotBlank()) listener.onReplyDelta(it)
            }
            root["toolCall"]?.jsonObject?.get("functionCalls")?.jsonArray?.forEach { elem ->
                val call = elem.jsonObject
                val id = call["id"]?.jsonPrimitive?.contentOrNull ?: "call-1"
                val name = call["name"]?.jsonPrimitive?.contentOrNull
                if (name == "screen") {
                    val args = call["args"]?.jsonObject
                    val steps = args?.get("steps")?.jsonArray?.mapNotNull { s ->
                        val o = s.jsonObject
                        val actionName = o["action"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: return@mapNotNull null
                        val action = ActionType.entries.firstOrNull { it.name == actionName } ?: return@mapNotNull null
                        val effectName = o["effect"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "NOTHING"
                        val effect = ActionEffect.entries.firstOrNull { it.name == effectName } ?: ActionEffect.NOTHING
                        AgentStep(
                            action = action,
                            effect = effect,
                            x = o["x"]?.jsonPrimitive?.intOrNull,
                            y = o["y"]?.jsonPrimitive?.intOrNull,
                            endX = o["endX"]?.jsonPrimitive?.intOrNull,
                            endY = o["endY"]?.jsonPrimitive?.intOrNull,
                            width = o["width"]?.jsonPrimitive?.intOrNull,
                            height = o["height"]?.jsonPrimitive?.intOrNull,
                            amount = o["amount"]?.jsonPrimitive?.intOrNull,
                            text = o["text"]?.jsonPrimitive?.contentOrNull,
                            target = o["target"]?.jsonPrimitive?.contentOrNull,
                        )
                    }.orEmpty()
                    if (steps.isNotEmpty()) listener.onToolCalls(id, steps)
                }
            }
            if (serverContent?.get("turnComplete")?.jsonPrimitive?.contentOrNull == "true") {
                listener.onTurnComplete()
            }
        }
    }
}
