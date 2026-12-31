package com.yousef.voiceassistant.net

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

/**
 * Direct Gemini call, used when the user puts their own key in settings.
 * It skips the backend round trip, which is the slow part of the voice loop.
 */
class GeminiBrain(private val apiKey: String, private val model: String) {
    private val json = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()

    suspend fun chat(history: List<Msg>): ChatReply = withContext(Dispatchers.IO) {
        val contents = JSONArray()
        history.takeLast(8).forEach { m ->
            contents.put(
                JSONObject()
                    .put("role", if (m.role == "assistant") "model" else "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", m.content))),
            )
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM))))
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.85)
                    .put("maxOutputTokens", 400)
                    .put("thinkingConfig", JSONObject().put("thinkingBudget", 0)),
            )
            .toString()

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(body.toRequestBody(json))
            .build()
        client.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw BackendException("gemini_http_${res.code}")
            val raw = JSONObject(text)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
                ?.optJSONObject(0)?.optString("text", "").orEmpty()
            if (raw.isBlank()) throw BackendException("gemini_empty")
            parse(raw)
        }
    }

    private fun parse(raw: String): ChatReply {
        var t = raw.trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```json").removePrefix("```").trim()
            if (t.endsWith("```")) t = t.dropLast(3).trim()
        }
        val start = t.indexOf('{')
        val end = t.lastIndexOf('}')
        if (start >= 0 && end > start) {
            try {
                val o = JSONObject(t.substring(start, end + 1))
                val reply = o.optString("reply", "")
                if (reply.isNotBlank()) return ChatReply(reply, Emotion.from(o.optString("emotion", "")))
            } catch (_: Throwable) {
                // fall through to plain text
            }
        }
        return ChatReply(t, Emotion.guess(t))
    }

    companion object {
        private const val SYSTEM = """انت "المساعد الصوتي" بتاع يوسف. بتتكلم مصري بسيط وقريب من الناس.
قواعد صارمة:
- ردودك قصيرة: جملة أو جملتين بالكتير، لأن كلامك بيتقرا بصوت عالي.
- مفيش رموز ولا ماركداون ولا قوايم ولا إيموجي.
- لو مش متأكد من حاجة قول مش متأكد، ومتألفش معلومات.
- ردّك يكون JSON بس بالشكل ده: {"reply":"نص الرد","emotion":"calm|happy|excited|sad|thinking"}"""
    }
}
