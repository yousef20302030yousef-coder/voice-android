package com.yousef.voiceassistant.data

import android.content.Context

data class Cfg(
    val baseUrl: String = DEFAULT_BASE,
    val pass: String = DEFAULT_PASS,
    val geminiKey: String = "",
    val geminiModel: String = "gemini-2.5-flash-lite",
    val ttsMode: String = "auto", // auto | device | server
    val ttsPath: String = "/api/tts-chunk",
    val liveMode: Boolean = true,
    val livePath: String = "/api/live-token",
    val liveModel: String = "gemini-4-live",
    val search: Boolean = false,
    val language: String = "ar-EG",
) {
    companion object {
        const val DEFAULT_BASE = "https://yousef-voice-assistant.vercel.app"
        const val DEFAULT_PASS = "yousef123"
    }
}

class Settings(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("voice_prefs", Context.MODE_PRIVATE)

    fun load(): Cfg = Cfg(
        baseUrl = sp.getString("baseUrl", Cfg.DEFAULT_BASE) ?: Cfg.DEFAULT_BASE,
        pass = sp.getString("pass", Cfg.DEFAULT_PASS) ?: Cfg.DEFAULT_PASS,
        geminiKey = sp.getString("geminiKey", "") ?: "",
        geminiModel = sp.getString("geminiModel", "gemini-2.5-flash-lite") ?: "gemini-2.5-flash-lite",
        ttsMode = sp.getString("ttsMode", "auto") ?: "auto",
        ttsPath = sp.getString("ttsPath", "/api/tts-chunk") ?: "/api/tts-chunk",
        liveMode = sp.getBoolean("liveMode", true),
        livePath = sp.getString("livePath", "/api/live-token") ?: "/api/live-token",
        liveModel = sp.getString("liveModel", "gemini-4-live") ?: "gemini-4-live",
        search = sp.getBoolean("search", false),
        language = sp.getString("language", "ar-EG") ?: "ar-EG",
    )

    fun save(c: Cfg) {
        sp.edit()
            .putString("baseUrl", c.baseUrl.trim().trimEnd('/'))
            .putString("pass", c.pass)
            .putString("geminiKey", c.geminiKey.trim())
            .putString("geminiModel", c.geminiModel.trim())
            .putString("ttsMode", c.ttsMode)
            .putString("ttsPath", c.ttsPath)
            .putBoolean("liveMode", c.liveMode)
            .putString("livePath", c.livePath)
            .putString("liveModel", c.liveModel)
            .putBoolean("search", c.search)
            .putString("language", c.language.trim())
            .apply()
    }
}
