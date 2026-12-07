package com.hanmadi.livesubtitle

import android.util.Base64
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class GeminiLivePipeline(
    private val apiKeys: List<String>,
    private val sourceLangCode: String,
    private val sourceLangName: String,
    private val translationModel: String,
    private val systemPrompt: String,
    private val onSubtitleUpdate: (orig: String, ko: String?, isInterim: Boolean) -> Unit,
    private val onStatusChange: (String) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val history = ArrayDeque<Pair<String, String>>(3)
    private val keyIndex = AtomicInteger(0)

    private val fallbackModels: List<String> = listOf(
        translationModel,
        "gemini-4-hydrogen",
        "gemini-3.6-flash",
        "gemini-3.5-flash-lite"
    ).distinct()

    @Volatile
    private var ws: WebSocket? = null

    @Volatile
    private var setupComplete = false

    @Volatile
    private var running = false

    private fun currentKey(): String {
        if (apiKeys.isEmpty()) return ""
        return apiKeys[keyIndex.get() % apiKeys.size]
    }

    private fun currentKeyLabel(): String {
        if (apiKeys.size <= 1) return "키 1/1"
        return "키 ${(keyIndex.get() % apiKeys.size) + 1}/${apiKeys.size}"
    }

    private fun rotateKey(reason: String): Boolean {
        if (apiKeys.size <= 1) return false
        val next = (keyIndex.incrementAndGet()) % apiKeys.size
        keyIndex.set(next)
        onStatusChange("$reason -> ${currentKeyLabel()} 전환")
        return true
    }

    fun start() {
        running = true
        connectWebSocket()
    }

    private fun connectWebSocket() {
        if (!running) return
        val key = currentKey()
        if (key.isBlank()) {
            onStatusChange("API 키가 비어 있습니다")
            return
        }
        setupComplete = false
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$key"
        val request = Request.Builder().url(url).build()

        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onStatusChange("$sourceLangName 연결됨 (${currentKeyLabel()})")
                val setupJson = JSONObject().apply {
                    put("setup", JSONObject().apply {
                        put("model", "models/gemini-3.5-transcribe-live")
                        put("generationConfig", JSONObject().apply {
                            put("responseModalities", JSONArray().put("TEXT"))
                        })
                        put("inputAudioTranscription", JSONObject().apply {
                            put("languageCodes", JSONArray().put(sourceLangCode))
                        })
                    })
                }
                webSocket.send(setupJson.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerFrame(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                handleServerFrame(bytes.utf8())
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (running) {
                    val lower = reason.lowercase()
                    if (lower.contains("quota") || lower.contains("limit") || lower.contains("429") || code == 1011) {
                        rotateKey("음성 한도 도달")
                    }
                    scope.launch {
                        delay(800)
                        connectWebSocket()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code ?: 0
                if (code == 429 || code == 403 || code == 400) {
                    rotateKey("음성 키 오류($code)")
                } else {
                    onStatusChange("재연결 중 (${currentKeyLabel()})")
                }
                if (running) {
                    scope.launch {
                        delay(1500)
                        connectWebSocket()
                    }
                }
            }
        })
    }

    private fun handleServerFrame(raw: String) {
        try {
            val root = JSONObject(raw)
            if (root.has("setupComplete")) {
                setupComplete = true
                return
            }
            val sc = root.optJSONObject("serverContent") ?: return
            val interim = sc.optJSONObject("interimInputTranscription")?.optString("text", "")?.trim().orEmpty()
            if (interim.isNotEmpty()) {
                onSubtitleUpdate(interim, null, true)
            }

            val finalized = sc.optJSONObject("inputTranscription")?.optString("text", "")?.trim().orEmpty()
            if (finalized.isNotEmpty()) {
                scope.launch {
                    val ko = translateWithAutoFailover(finalized)
                    synchronized(history) {
                        if (history.size >= 3) history.removeFirst()
                        history.addLast(finalized to ko)
                    }
                    onSubtitleUpdate(finalized, ko, false)
                }
            }
        } catch (_: Exception) {
        }
    }

    fun sendPcm16kChunk(pcmBytes: ByteArray, length: Int) {
        val socket = ws ?: return
        if (!running || !setupComplete || length <= 0) return
        val b64 = Base64.encodeToString(pcmBytes, 0, length, Base64.NO_WRAP)
        val frame = JSONObject().apply {
            put("realtimeInput", JSONObject().apply {
                put("audio", JSONObject().apply {
                    put("data", b64)
                    put("mimeType", "audio/pcm;rate=16000")
                })
            })
        }
        socket.send(frame.toString())
    }

    private fun translateWithAutoFailover(sourceText: String): String {
        val maxKeyAttempts = apiKeys.size.coerceAtLeast(1)
        var lastError = "연결 확인 필요"

        for (modelIdx in fallbackModels.indices) {
            val activeModel = fallbackModels[modelIdx]
            var keyTry = 0

            while (keyTry < maxKeyAttempts) {
                val key = currentKey()
                val ctxText = synchronized(history) {
                    if (history.isEmpty()) "(이전 문맥 없음)"
                    else history.joinToString("\n") { "- ${it.first} -> ${it.second}" }
                }
                val userContent = "[출발 언어]: $sourceLangName\n[이전 문맥(참고용, 재번역 금지)]:\n$ctxText\n\n[현재 대사]:\n$sourceText"

                val reqJson = JSONObject().apply {
                    put("model", activeModel)
                    put("reasoning_effort", "low")
                    put("messages", JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", systemPrompt))
                        put(JSONObject().put("role", "user").put("content", userContent))
                    })
                }

                val req = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions")
                    .addHeader("Authorization", "Bearer $key")
                    .addHeader("Content-Type", "application/json")
                    .post(reqJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                var action = "RETURN"
                var translatedResult = ""

                try {
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val bodyStr = resp.body?.string().orEmpty()
                            val json = JSONObject(bodyStr)
                            translatedResult = json.getJSONArray("choices")
                                .getJSONObject(0)
                                .getJSONObject("message")
                                .getString("content")
                                .trim()
                                .trim('"', '\'')
                            action = "SUCCESS"
                        } else {
                            val code = resp.code
                            lastError = "번역 오류 ($code)"
                            if (code == 503 || code == 500 || code == 502 || code == 504) {
                                action = "NEXT_MODEL"
                            } else if ((code == 429 || code == 403 || code == 401) && keyTry < maxKeyAttempts - 1) {
                                rotateKey("한도 초과($code)")
                                action = "NEXT_KEY"
                            }
                        }
                    }
                } catch (_: Exception) {
                    lastError = "네트워크 확인 필요"
                    if (keyTry < maxKeyAttempts - 1) {
                        rotateKey("연결 실패")
                        action = "NEXT_KEY"
                    } else {
                        action = "NEXT_MODEL"
                    }
                }

                if (action == "SUCCESS") {
                    if (modelIdx > 0) {
                        onStatusChange("자동 우회: $activeModel (${currentKeyLabel()})")
                    }
                    return translatedResult
                } else if (action == "NEXT_KEY") {
                    keyTry++
                } else if (action == "NEXT_MODEL") {
                    if (modelIdx < fallbackModels.size - 1) {
                        val nextModel = fallbackModels[modelIdx + 1]
                        onStatusChange("서버 혼잡(503) -> $nextModel 우회")
                        try { Thread.sleep(300) } catch (_: Exception) {}
                    }
                    keyTry = maxKeyAttempts
                } else {
                    return lastError
                }
            }
        }
        return lastError
    }

    fun stop() {
        running = false
        setupComplete = false
        ws?.close(1000, "User stopped")
        ws = null
        scope.cancel()
    }
}
