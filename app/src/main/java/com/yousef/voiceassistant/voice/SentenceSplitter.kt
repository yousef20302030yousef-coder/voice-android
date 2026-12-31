package com.yousef.voiceassistant.voice

/**
 * Turns a token stream into speakable sentences, so the first sentence can be
 * sent to speech while the model is still writing the rest of the reply.
 */
class SentenceSplitter {
    private val sb = StringBuilder()
    private var consumed = 0

    fun display(): String = clean(sb.toString())

    fun push(token: String, out: (String) -> Unit) {
        sb.append(token)
        drain(false, out)
    }

    fun flush(out: (String) -> Unit) {
        drain(true, out)
    }

    private fun drain(force: Boolean, out: (String) -> Unit) {
        val t = sb.toString()
        var cut = -1
        var i = consumed
        while (i < t.length) {
            val c = t[i]
            if (c == '.' || c == '!' || c == '?' || c == '\u061F' || c == '\n') cut = i + 1
            i++
        }
        if (force && cut < consumed) cut = t.length
        if (cut > consumed) {
            val chunk = clean(t.substring(consumed, cut))
            consumed = cut
            if (chunk.isNotEmpty()) out(chunk)
        }
    }

    private fun clean(s: String): String =
        s.replace(Regex("\\[\\[emotion:[a-z]+\\]\\]"), " ").replace(Regex("\\s+"), " ").trim()
}
