package com.yousef.voiceassistant.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Continuous 16 kHz mono capture for the live (full duplex) path. Unlike AudioEngine
 * it does not wait for a full utterance: every 20 ms frame goes straight to the model.
 */
class PcmStreamer(
    private val sampleRate: Int = 16000,
    private val frameMs: Int = 20,
) {
    private val frameSamples = sampleRate * frameMs / 1000
    private var job: Job? = null
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope, onFrame: (ByteArray, Float) -> Unit, onError: (String) -> Unit) {
        if (job != null) return
        job = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val rec = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf * 2, frameSamples * 2 * 10),
                )
            } catch (t: Throwable) {
                onError("mic_open_failed: " + t.message)
                return@launch
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                onError("mic_init_failed")
                rec.release()
                return@launch
            }
            record = rec
            rec.startRecording()
            val frame = ShortArray(frameSamples)
            try {
                while (isActive) {
                    var read = 0
                    while (read < frameSamples && isActive) {
                        val n = rec.read(frame, read, frameSamples - read)
                        if (n <= 0) break
                        read += n
                    }
                    if (read < frameSamples) {
                        delay(5)
                        continue
                    }
                    var sum = 0.0
                    for (s in frame) sum += s.toDouble() * s.toDouble()
                    val rms = sqrt(sum / frameSamples)
                    val db = if (rms < 1.0) -90f else (20.0 * log10(rms / 32768.0)).toFloat()
                    val norm = ((db + 58f) / 52f).coerceIn(0f, 1f)
                    onFrame(toBytes(frame), norm)
                }
            } catch (t: Throwable) {
                if (isActive) onError("mic_read_failed: " + t.message)
            } finally {
                try { rec.stop() } catch (_: Throwable) {}
                rec.release()
                record = null
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        try { record?.stop() } catch (_: Throwable) {}
    }

    private fun toBytes(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            out[i * 2] = (v and 0xff).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
        }
        return out
    }
}
