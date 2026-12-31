package com.yousef.voiceassistant.voice

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class LiveEvent {
    object Ready : LiveEvent()
    data class Audio(val pcm: ByteArray) : LiveEvent()
    object Interrupted : LiveEvent()
    object TurnComplete : LiveEvent()
    data class Transcript(val text: String, val fromUser: Boolean) : LiveEvent()
    data class Closed(val code: Int, val reason: String) : LiveEvent()
    data class Failure(val message: String) : LiveEvent()
}

/**
 * Gemini Live (BidiGenerateContent) over one WebSocket: microphone PCM goes up,
 * native audio PCM comes down in the same stream, and the server flags barge-in
 * with `interrupted` so playback can be cut the moment the user speaks.
 */
class LiveSession(
    private val credential: String,
    private val useAccessToken: Boolean,
    private val model: String = "gemini-4-live",
    private val language: String = "ar-EG",
    private val voiceName: String = "Aoede",
    private val onEvent: (LiveEvent) -> Unit,
) {
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var socket: WebSocket? = null
    private val ready = CompletableDeferred<Boolean>()

    suspend fun connect(): Boolean {
        val param = if (useAccessToken) "access_token=" else "key="
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?" +
            param + credential
        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(request, listener)
        return withTimeoutOrNull(12_000) { ready.await() } ?: false
    }

    fun sendAudio(pcm: ByteArray) {
        val ws = socket ?: return
        if (pcm.isEmpty()) return
        val msg = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "audio",
                JSONObject()
                    .put("data", Base64.encodeToString(pcm, Base64.NO_WRAP))
                    .put("mimeType", "audio/pcm;rate=16000"),
            ),
        )
        ws.send(msg.toString())
    }

    /** Sends one typed turn; used by the CI smoke test because an emulator has no microphone. */
    fun sendTextTurn(text: String) {
        val ws = socket ?: return
        val msg = JSONObject().put(
            "clientContent",
            JSONObject()
                .put("turns", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))))
                .put("turnComplete", true),
        )
        ws.send(msg.toString())
    }

    fun close() {
        try { socket?.close(1000, "bye") } catch (_: Throwable) {}
        socket = null
    }

    private fun setupMessage(): String {
        val speech = JSONObject()
            .put("languageCode", language)
            .put(
                "voiceConfig",
                JSONObject().put(
                    "prebuiltVoiceConfig",
                    JSONObject().put("voiceName", voiceName),
                ),
            )
        val generation = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("speechConfig", speech)
        return JSONObject().put(
            "setup",
            JSONObject()
                .put("model", if (model.startsWith("models/")) model else "models/$model")
                .put("generationConfig", generation)
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM))))
                .put("inputAudioTranscription", JSONObject())
                .put("outputAudioTranscription", JSONObject()),
        ).toString()
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(setupMessage())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handle(text)
        }

        // the Live API delivers its server messages as binary frames
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            handle(bytes.utf8())
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.i("LIVE", "socket failure: " + t.message + " http=" + (response?.code ?: 0))
            if (!ready.isCompleted) ready.complete(false)
            onEvent(LiveEvent.Failure(t.message ?: "socket_failed"))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.i("LIVE", "socket closed " + code + " " + reason)
            if (!ready.isCompleted) ready.complete(false)
            onEvent(LiveEvent.Closed(code, reason))
        }
    }

    private fun handle(text: String) {
        val o = try { JSONObject(text) } catch (t: Throwable) { return }
        if (o.has("setupComplete")) {
            if (!ready.isCompleted) ready.complete(true)
            onEvent(LiveEvent.Ready)
            return
        }
        o.optJSONObject("error")?.let {
            Log.i("LIVE", "server error " + it.optInt("code") + " " + it.optString("message"))
            onEvent(LiveEvent.Failure(it.optString("message", "live_error")))
            return
        }
        val content = o.optJSONObject("serverContent") ?: return
        if (content.optBoolean("interrupted", false)) onEvent(LiveEvent.Interrupted)
        content.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }
            ?.let { onEvent(LiveEvent.Transcript(it, true)) }
        content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }
            ?.let { onEvent(LiveEvent.Transcript(it, false)) }
        val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                val data = inline.optString("data", "")
                if (data.isNotEmpty()) {
                    runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull()?.let { onEvent(LiveEvent.Audio(it)) }
                }
            }
        }
        if (content.optBoolean("turnComplete", false)) onEvent(LiveEvent.TurnComplete)
    }

    companion object {
        private const val SYSTEM = """انت "المساعد الصوتي" بتاع يوسف. بتتكلم مصري بسيط وطبيعي، زي صاحب بيساعده صاحبه.
- ردودك قصيرة: جملة أو جملتين، وبطبيعة كلام مش مكتوب.
- مفيش رموز ولا ماركداون ولا قوايم.
- لو مش متأكد قول مش متأكد، ومتألفش معلومات.
- لو المستخدم قاطعك، اسمعه ورد على اللي قاله."""
    }
}
