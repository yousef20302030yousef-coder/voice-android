package com.yousef.voiceassistant.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

sealed class AudioEvent {
    data class Level(val db: Float, val norm: Float) : AudioEvent()
    object SpeechStart : AudioEvent()
    data class Utterance(val pcm: ByteArray, val ms: Int) : AudioEvent()
    data class Failure(val message: String) : AudioEvent()
}

/**
 * Keeps one AudioRecord open for the whole session. Frames stream through a VAD;
 * complete utterances come out as raw PCM so they can be wrapped in a WAV and sent
 * for transcription. The microphone never closes between turns.
 */
class AudioEngine(
    private val sampleRate: Int = 16000,
    private val frameMs: Int = 20,
) {
    private val frameSamples = sampleRate * frameMs / 1000
    private val vad = Vad(frameMs = frameMs)
    private val events = MutableSharedFlow<AudioEvent>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val stream: SharedFlow<AudioEvent> = events
    private var job: Job? = null
    private var record: AudioRecord? = null

    fun setSpeakingGate(on: Boolean) {
        vad.speakingGate = on
    }

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope) {
        if (job != null) return
        job = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val bufSize = max(minBuf * 2, frameSamples * 2 * 10)
            val rec = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                )
            } catch (t: Throwable) {
                events.tryEmit(AudioEvent.Failure("mic_open_failed: ${t.message}"))
                return@launch
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                events.tryEmit(AudioEvent.Failure("mic_init_failed"))
                rec.release()
                return@launch
            }
            record = rec
            rec.startRecording()

            val frame = ShortArray(frameSamples)
            val utter = java.io.ByteArrayOutputStream()
            val preRoll = ArrayDeque<ByteArray>()
            val preRollFrames = 400 / frameMs
            var utterMs = 0
            var justStarted = false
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
                    events.tryEmit(AudioEvent.Level(db, norm))

                    val bytes = toBytes(frame)
                    preRoll.addLast(bytes)
                    while (preRoll.size > preRollFrames) preRoll.removeFirst()

                    when (val e = vad.feed(db)) {
                        is VadEvent.Start -> {
                            utter.reset()
                            utterMs = 0
                            for (b in preRoll) {
                                utter.write(b)
                                utterMs += frameMs
                            }
                            justStarted = true
                            events.tryEmit(AudioEvent.SpeechStart)
                        }
                        is VadEvent.End -> {
                            utter.write(bytes)
                            utterMs += frameMs
                            val data = utter.toByteArray()
                            utter.reset()
                            val ms = utterMs
                            utterMs = 0
                            justStarted = false
                            if (ms >= 300) events.tryEmit(AudioEvent.Utterance(data, ms))
                        }
                        is VadEvent.None -> {
                            if (vad.inSpeech) {
                                if (!justStarted) {
                                    utter.write(bytes)
                                    utterMs += frameMs
                                }
                                justStarted = false
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                if (isActive) events.tryEmit(AudioEvent.Failure("mic_read_failed: ${t.message}"))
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
        vad.reset()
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
