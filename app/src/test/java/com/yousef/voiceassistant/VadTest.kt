package com.yousef.voiceassistant

import com.yousef.voiceassistant.audio.Vad
import com.yousef.voiceassistant.audio.VadEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VadTest {

    @Test
    fun quietRoomStaysSilent() {
        val vad = Vad()
        var starts = 0
        repeat(200) { if (vad.feed(-72f) == VadEvent.Start) starts++ }
        assertEquals(0, starts)
        assertFalse(vad.inSpeech)
    }

    @Test
    fun speechThenSilenceProducesStartAndEnd() {
        val vad = Vad()
        repeat(40) { vad.feed(-70f) }
        var started = false
        repeat(20) {
            if (vad.feed(-28f) == VadEvent.Start) started = true
        }
        assertTrue(started)
        assertTrue(vad.inSpeech)
        var ended = false
        repeat(40) {
            if (vad.feed(-70f) == VadEvent.End) ended = true
        }
        assertTrue(ended)
        assertFalse(vad.inSpeech)
    }

    @Test
    fun shortBlipIsNotAnUtterance() {
        val vad = Vad()
        repeat(40) { vad.feed(-70f) }
        var started = false
        repeat(4) {
            if (vad.feed(-28f) == VadEvent.Start) started = true
        }
        assertTrue(started)
        var ended = false
        repeat(40) {
            if (vad.feed(-70f) == VadEvent.End) ended = true
        }
        // the blip is shorter than minSpeechMs, so the VAD must not report a usable utterance
        assertFalse(ended)
    }

    @Test
    fun speakingGateRaisesTheThreshold() {
        val vad = Vad()
        repeat(40) { vad.feed(-60f) }
        val quiet = vad.threshold()
        vad.speakingGate = true
        assertTrue(vad.threshold() > quiet)
    }
}
