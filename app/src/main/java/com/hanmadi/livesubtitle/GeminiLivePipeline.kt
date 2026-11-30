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

class GeminiLivePipeline(
    private val apiKey: String,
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

    @Volatile
    private var ws: WebSocket? = null

    @Volatile
    private var setupComplete = false

    @Volatile
    private var running = false

    fun start() {
        running = true
        connectWebSocket()
    }

    private fun connectWebSocket() {
        if (!running) return
        setupComplete = false
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        val request = Request.Builder().url(url).build()

        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onStatusChange("$sourceLangName 실시간 음성 연결됨")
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
                    scope.launch {
                        delay(800)
                        connectWebSocket()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onStatusChange("재연결 중: ${t.localizedMessage ?: "네트워크 확인"}")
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
                    val ko = translateToColloquialKorean(finalized)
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

    private fun translateToColloquialKorean(sourceText: String): String {
        val ctxText = synchronized(history) {
            if (history.isEmpty()) "(이전 문맥 없음)"
            else history.joinToString("\n") { "- ${it.first} -> ${it.second}" }
        }
        val userContent = "[출발 언어]: $sourceLangName\n[이전 문맥(참고용, 재번역 금지)]:\n$ctxText\n\n[현재 대사]:\n$sourceText"

        val reqJson = JSONObject().apply {
            put("model", translationModel)
            put("reasoning_effort", "low")
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
        }

        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions")
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(reqJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return "번역 오류 (${resp.code})"
                val bodyStr = resp.body?.string().orEmpty()
                val json = JSONObject(bodyStr)
                json.getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                    .trim()
                    .trim('"', '\'')
            }
        } catch (e: Exception) {
            "연결 확인 필요"
        }
    }

    fun stop() {
        running = false
        setupComplete = false
        ws?.close(1000, "User stopped")
        ws = null
        scope.cancel()
    }
}
