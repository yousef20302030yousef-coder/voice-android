package com.yousef.voiceassistant

import com.yousef.voiceassistant.audio.Wav
import org.junit.Assert.assertEquals
import org.junit.Test

class WavTest {

    @Test
    fun headerIsFortyFourBytesAndCarriesTheRate() {
        val pcm = ByteArray(320)
        val wav = Wav.encode(pcm, 16000)
        assertEquals(364, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals("data", String(wav, 36, 4))
        // sample rate little endian at offset 24
        assertEquals(16000, (wav[24].toInt() and 0xff) or ((wav[25].toInt() and 0xff) shl 8))
        // mono, 16 bit
        assertEquals(1, (wav[22].toInt() and 0xff) or ((wav[23].toInt() and 0xff) shl 8))
        assertEquals(16, (wav[34].toInt() and 0xff))
        assertEquals(320, (wav[40].toInt() and 0xff) or ((wav[41].toInt() and 0xff) shl 8))
    }
}
