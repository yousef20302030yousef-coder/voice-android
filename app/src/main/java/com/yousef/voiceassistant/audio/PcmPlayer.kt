package com.yousef.voiceassistant.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.sqrt

/** Streams raw PCM from the model straight to the speaker, with no file in between. */
class PcmPlayer(
    private val sampleRate: Int = 24000,
    private val onLevel: (Float) -> Unit,
) {
    private val chunks = Channel<ByteArray>(Channel.UNLIMITED)
    private var job: Job? = null
    private var track: AudioTrack? = null

    @Volatile
    var speaking: Boolean = false
        private set

    fun start(scope: CoroutineScope) {
        if (job != null) return
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val at = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(max(minBuf * 2, sampleRate / 2))
            .build()
        track = at
        at.play()
        job = scope.launch(Dispatchers.IO) {
            try {
                for (chunk in chunks) {
                    if (!isActive) break
                    val at2 = track ?: break
                    speaking = true
                    at2.write(chunk, 0, chunk.size)
                    onLevel(levelOf(chunk))
                }
            } finally {
                speaking = false
            }
        }
    }

    fun write(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        chunks.trySend(pcm)
    }

    /** Barge-in: drop whatever is still queued and stop the speaker at once. */
    fun flush() {
        while (true) {
            val c = chunks.tryReceive().getOrNull() ?: break
            if (c.isEmpty()) break
        }
        val at = track
        try {
            at?.pause()
            at?.flush()
            at?.play()
        } catch (_: Throwable) {}
        speaking = false
        onLevel(0f)
    }

    fun stop() {
        job?.cancel()
        job = null
        chunks.close()
        val at = track
        track = null
        try { at?.pause() } catch (_: Throwable) {}
        try { at?.flush() } catch (_: Throwable) {}
        try { at?.release() } catch (_: Throwable) {}
        speaking = false
    }

    private fun levelOf(pcm: ByteArray): Float {
        var sum = 0.0
        var n = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val s = ((pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)).toShort().toDouble()
            sum += s * s
            n++
            i += 2
        }
        if (n == 0) return 0f
        val rms = sqrt(sum / n) / 32768.0
        return (rms * 3.2).coerceIn(0.0, 1.0).toFloat()
    }
}
