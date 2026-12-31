package com.yousef.voiceassistant.audio

sealed class VadEvent {
    object None : VadEvent()
    object Start : VadEvent()
    object End : VadEvent()
}

/**
 * Energy based voice activity detection over 20ms frames.
 * The noise floor adapts while the room is quiet, and the threshold goes up
 * while the assistant is speaking so its own voice is less likely to trigger.
 */
class Vad(
    private val frameMs: Int = 20,
    private val startFrames: Int = 3,
    private val endSilenceMs: Int = 600,
    private val minSpeechMs: Int = 300,
    private val maxUtteranceMs: Int = 20000,
) {
    var noiseFloorDb: Float = -62f
        private set
    var inSpeech: Boolean = false
        private set
    var speakingGate: Boolean = false

    fun threshold(): Float {
        val pad = if (speakingGate) 13f else 8f
        return (noiseFloorDb + pad).coerceIn(-52f, -22f)
    }

    fun feed(db: Float): VadEvent {
        val th = threshold()
        if (!inSpeech) {
            if (db < th) noiseFloorDb = noiseFloorDb * 0.97f + db * 0.03f
            return if (db > th) {
                startRun++
                if (startRun >= startFrames) {
                    inSpeech = true
                    speechMs = startRun * frameMs
                    silenceMs = 0
                    VadEvent.Start
                } else VadEvent.None
            } else {
                startRun = 0
                VadEvent.None
            }
        }
        speechMs += frameMs
        if (db <= th) {
            silenceMs += frameMs
            if (silenceMs >= endSilenceMs) {
                val ok = speechMs - silenceMs >= minSpeechMs
                reset()
                return if (ok) VadEvent.End else VadEvent.None
            }
        } else {
            silenceMs = 0
        }
        if (speechMs >= maxUtteranceMs) {
            reset()
            return VadEvent.End
        }
        return VadEvent.None
    }

    fun reset() {
        inSpeech = false
        startRun = 0
        silenceMs = 0
        speechMs = 0
    }

    private var startRun = 0
    private var silenceMs = 0
    private var speechMs = 0
}
