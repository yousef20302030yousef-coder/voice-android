package com.yousef.voiceassistant.net

import com.yousef.voiceassistant.data.Cfg
import com.yousef.voiceassistant.data.Emotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class Msg(val role: String, val content: String)
data class ChatReply(val reply: String, val emotion: Emotion, val sources: List<String> = emptyList())

class BackendException(message: String) : Exception(message)

/** Talks to the deployed assistant backend (Vercel functions). */
class Backend(private val cfg: Cfg) {
    private val json = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(75, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun url(path: String) = cfg.baseUrl.trimEnd('/') + path

    suspend fun health(): Boolean = withContext(Dispatchers.IO) {
        for (attempt in 0 until 2) {
            try {
                val req = Request.Builder().url(url("/api/health"))
                    .header("x-app-pass", cfg.pass)
                    .get().build()
                val ok = client.newCall(req).execute().use { it.isSuccessful }
                if (ok) return@withContext true
            } catch (t: Throwable) {
                // retry once
            }
            kotlinx.coroutines.delay(1200)
        }
        false
    }

    suspend fun chat(history: List<Msg>, search: Boolean): ChatReply = withContext(Dispatchers.IO) {
        val arr = JSONArray()
        history.forEach { m ->
            arr.put(JSONObject().put("role", m.role).put("content", m.content))
        }
        val body = JSONObject().put("messages", arr).put("search", search).toString()
        val req = Request.Builder().url(url("/api/chat"))
            .header("x-app-pass", cfg.pass)
            .post(body.toRequestBody(json))
            .build()
        client.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw BackendException("chat_http_${res.code}")
            val o = JSONObject(text)
            val reply = o.optString("reply", "")
            if (reply.isBlank()) throw BackendException("chat_empty")
            val sources = ArrayList<String>()
            val s = o.optJSONArray("sources")
            if (s != null) for (i in 0 until s.length()) {
                val u = s.optJSONObject(i)?.optString("url", "").orEmpty()
                if (u.isNotBlank()) sources.add(u)
            }
            ChatReply(reply, Emotion.from(o.optString("emotion", "calm")), sources)
        }
    }


    /**
     * Streams a reply from the backend. The current deployment answers /api/chat with
     * server-sent events (token, then done); older builds answered with one JSON object.
     * Both shapes are accepted here.
     */
    suspend fun chatStream(history: List<Msg>, search: Boolean, onToken: (String) -> Unit): ChatReply =
        withContext(Dispatchers.IO) {
            val arr = JSONArray()
            history.forEach { m -> arr.put(JSONObject().put("role", m.role).put("content", m.content)) }
            val body = JSONObject().put("messages", arr).put("search", search).toString()
            val req = Request.Builder().url(url("/api/chat"))
                .header("x-app-pass", cfg.pass)
                .post(body.toRequestBody(json))
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw BackendException("chat_http_" + res.code)
                val source = res.body?.source() ?: throw BackendException("chat_empty")
                val contentType = res.header("content-type").orEmpty()
                if (!contentType.contains("event-stream")) {
                    val text = source.readUtf8()
                    val o = JSONObject(text)
                    val reply = o.optString("reply", "")
                    if (reply.isBlank()) throw BackendException("chat_empty")
                    onToken(reply)
                    return@withContext ChatReply(reply, Emotion.from(o.optString("emotion", "calm")), emptyList())
                }
                val acc = StringBuilder()
                var finalReply = ""
                var emotion = "calm"
                val sources = ArrayList<String>()
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload.isEmpty() || payload == "[DONE]") continue
                    val o = try { JSONObject(payload) } catch (t: Throwable) { continue }
                    when (o.optString("type")) {
                        "token" -> {
                            val t = o.optString("text", "")
                            if (t.isNotEmpty()) {
                                acc.append(t)
                                onToken(t)
                            }
                        }
                        "done" -> {
                            finalReply = o.optString("reply", "")
                            emotion = o.optString("emotion", "calm")
                            val s = o.optJSONArray("sources")
                            if (s != null) for (i in 0 until s.length()) {
                                val u = s.optJSONObject(i)?.optString("url", "").orEmpty()
                                if (u.isNotBlank()) sources.add(u)
                            }
                        }
                    }
                }
                val cleaned = acc.toString().replace(Regex("\\[\\[emotion:[a-z]+\\]\\]"), "").trim()
                val reply = if (finalReply.isNotBlank()) finalReply else cleaned
                if (reply.isBlank()) throw BackendException("chat_empty")
                ChatReply(reply, Emotion.from(emotion), sources)
            }
        }


    /**
     * Asks the backend for the Gemini credential at session start, so the key is
     * never stored in the app. Tries the key route first, then the token route.
     * Returns (credential, isAccessToken, model) or null.
     */
    suspend fun liveCredential(): Triple<String, Boolean, String>? = withContext(Dispatchers.IO) {
        val paths = listOf(cfg.livePath, "/api/live-key", "/api/live-token")
            .filter { it.isNotBlank() }
            .distinct()
        for (path in paths) {
            try {
                val body = JSONObject().put("model", cfg.liveModel).toString()
                val req = Request.Builder().url(url(path))
                    .header("x-app-pass", cfg.pass)
                    .post(body.toRequestBody(json))
                    .build()
                client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val text = res.body?.string().orEmpty()
                    val o = try { JSONObject(text) } catch (t: Throwable) { return@use }
                    val model = o.optString("model", cfg.liveModel).ifBlank { cfg.liveModel }
                    val key = firstNonBlank(
                        o.optString("key", ""),
                        o.optString("apiKey", ""),
                        o.optString("geminiKey", ""),
                        o.optString("api_key", ""),
                    )
                    if (key.isNotBlank()) return@withContext Triple(key, false, model)
                    val token = firstNonBlank(
                        o.optString("access_token", ""),
                        o.optString("accessToken", ""),
                        o.optString("token", ""),
                        o.optString("name", ""),
                    )
                    if (token.isNotBlank()) return@withContext Triple(token, true, model)
                }
            } catch (t: Throwable) {
                // try the next path
            }
        }
        null
    }

    private fun firstNonBlank(vararg values: String): String = values.firstOrNull { it.isNotBlank() } ?: ""

    suspend fun stt(wav: ByteArray): String = withContext(Dispatchers.IO) {
        val b64 = android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP)
        val body = JSONObject().put("audio", b64).put("mime", "audio/wav").toString()
        val req = Request.Builder().url(url("/api/stt"))
            .header("x-app-pass", cfg.pass)
            .post(body.toRequestBody(json))
            .build()
        client.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw BackendException("stt_http_${res.code}")
            JSONObject(text).optString("text", "")
        }
    }



    /** Cheap check for the chunked-TTS route: 404 means it is not deployed yet. */
    suspend fun probeChunkEndpoint(): Boolean = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject().put("text", "").put("emotion", "calm").toString()
            val req = Request.Builder().url(url(cfg.ttsPath.ifBlank { "/api/tts-chunk" }))
                .header("x-app-pass", cfg.pass)
                .post(body.toRequestBody(json))
                .build()
            client.newCall(req).execute().use { it.code != 404 && it.code != 405 }
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * One sentence of speech. Uses the chunk endpoint when the backend has it and
     * falls back to /api/tts, accepting either raw audio bytes or the JSON+base64 shape.
     */
    suspend fun ttsChunk(text: String, emotion: Emotion): ByteArray = withContext(Dispatchers.IO) {
        val body = JSONObject().put("text", text).put("emotion", emotion.id).toString()
        val paths = listOf(cfg.ttsPath.ifBlank { "/api/tts-chunk" }, "/api/tts").distinct()
        var lastError: String = "tts_chunk_failed"
        for (path in paths) {
            val req = Request.Builder().url(url(path))
                .header("x-app-pass", cfg.pass)
                .post(body.toRequestBody(json))
                .build()
            try {
                client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) {
                        lastError = "tts_http_${res.code}"
                        return@use
                    }
                    val bytes = res.body?.bytes() ?: return@use
                    if (bytes.isEmpty()) return@use
                    if (bytes[0] == '{'.code.toByte()) {
                        val audio = JSONObject(String(bytes)).optString("audio", "")
                        if (audio.isNotBlank()) return@withContext android.util.Base64.decode(audio, android.util.Base64.DEFAULT)
                    } else {
                        return@withContext bytes
                    }
                }
            } catch (t: Throwable) {
                lastError = t.message ?: "tts_error"
            }
        }
        throw BackendException(lastError)
    }

    suspend fun tts(text: String, emotion: Emotion): ByteArray = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("text", text)
            .put("emotion", emotion.id)
            .toString()
        val req = Request.Builder().url(url("/api/tts"))
            .header("x-app-pass", cfg.pass)
            .post(body.toRequestBody(json))
            .build()
        client.newCall(req).execute().use { res ->
            val text2 = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw BackendException("tts_http_${res.code}")
            val o = JSONObject(text2)
            val audio = o.optString("audio", "")
            if (audio.isBlank()) throw BackendException(o.optString("error", "tts_empty"))
            android.util.Base64.decode(audio, android.util.Base64.DEFAULT)
        }
    }
}
