package com.yousef.voiceassistant.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** On-device speech output: instant and free, used as the default voice. */
class DeviceTts(context: Context) {
    private val init = CompletableDeferred<Boolean>()
    private var tts: TextToSpeech? = null
    private var current: CompletableDeferred<Unit>? = null

    @Volatile
    var ready: Boolean = false
        private set

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        current?.complete(Unit)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        current?.complete(Unit)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        current?.complete(Unit)
                    }
                })
            }
            if (!init.isCompleted) init.complete(ready)
        }
    }

    suspend fun prepare(language: String): Boolean {
        val ok = init.await()
        if (!ok) return false
        return withContext(Dispatchers.Main) {
            val parts = language.replace('_', '-').split('-')
            val locale = if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale(parts[0])
            val r = tts?.setLanguage(locale) ?: TextToSpeech.LANG_NOT_SUPPORTED
            val usable = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
            if (usable) true else {
                val fallback = tts?.setLanguage(Locale("ar")) ?: TextToSpeech.LANG_NOT_SUPPORTED
                fallback != TextToSpeech.LANG_MISSING_DATA && fallback != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
    }

    suspend fun speak(text: String, rate: Float = 1.05f): Boolean {
        if (!ready || text.isBlank()) return false
        val done = CompletableDeferred<Unit>()
        current = done
        withContext(Dispatchers.Main) {
            try {
                tts?.setSpeechRate(rate)
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u" + System.nanoTime())
            } catch (t: Throwable) {
                done.complete(Unit)
            }
        }
        withTimeoutOrNull(90_000) { done.await() }
        current = null
        return true
    }

    fun stop() {
        try { tts?.stop() } catch (_: Throwable) {}
        current?.complete(Unit)
        current = null
    }

    fun shutdown() {
        try { tts?.stop(); tts?.shutdown() } catch (_: Throwable) {}
        tts = null
        ready = false
    }
}
