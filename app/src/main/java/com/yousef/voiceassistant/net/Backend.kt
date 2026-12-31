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
        try {
            val req = Request.Builder().url(url("/api/health"))
                .header("x-app-pass", cfg.pass)
                .get().build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (t: Throwable) {
            false
        }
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
