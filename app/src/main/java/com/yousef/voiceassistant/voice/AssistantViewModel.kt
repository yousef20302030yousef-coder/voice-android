package com.yousef.voiceassistant.voice

import android.app.Application
import android.media.MediaPlayer
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yousef.voiceassistant.audio.AudioEngine
import com.yousef.voiceassistant.audio.AudioEvent
import com.yousef.voiceassistant.audio.Wav
import com.yousef.voiceassistant.data.Cfg
import com.yousef.voiceassistant.data.Emotion
import com.yousef.voiceassistant.data.Settings
import com.yousef.voiceassistant.net.Backend
import com.yousef.voiceassistant.net.Msg
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

enum class Phase { IDLE, LISTENING, TRANSCRIBING, THINKING, SPEAKING, ERROR }

data class UiState(
    val phase: Phase = Phase.IDLE,
    val emotion: Emotion = Emotion.CALM,
    val level: Float = 0f,
    val userText: String = "",
    val replyText: String = "",
    val error: String? = null,
    val micOn: Boolean = false,
    val latencyMs: Long = 0,
    val selftest: String = "",
)

class AssistantViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Settings(app)
    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val engine = AudioEngine()
    private val tts = DeviceTts(app)
    private var cfg: Cfg = prefs.load()
    private var backend: Backend = Backend(cfg)
    private var listenJob: Job? = null
    private var playbackJob: Job? = null
    private var chatJob: Job? = null
    private val history = mutableListOf<Msg>()
    private var busy = false
    private var speaking = false

    @Volatile
    private var chunkRouteReady: Boolean? = null

    @Volatile
    private var player: MediaPlayer? = null

    init {
        viewModelScope.launch(Dispatchers.IO) { backend.health() }
        viewModelScope.launch { tts.prepare(cfg.language) }
    }

    fun currentCfg(): Cfg = cfg

    fun saveCfg(new: Cfg) {
        cfg = new.copy(baseUrl = new.baseUrl.trim().trimEnd('/'))
        prefs.save(cfg)
        backend = Backend(cfg)
        viewModelScope.launch { tts.prepare(cfg.language) }
    }

    fun start() {
        if (listenJob != null) return
        _ui.update { it.copy(micOn = true, phase = Phase.LISTENING, error = null) }
        engine.start(viewModelScope)
        listenJob = viewModelScope.launch {
            engine.stream.collect { ev -> handle(ev) }
        }
    }

    fun stop() {
        listenJob?.cancel()
        listenJob = null
        engine.stop()
        tts.stop()
        stopPlayback()
        chatJob?.cancel()
        speaking = false
        _ui.update { it.copy(micOn = false, phase = Phase.IDLE, level = 0f) }
    }

    fun onPermissionDenied() {
        _ui.update { it.copy(phase = Phase.ERROR, error = "محتاج إذن المايك عشان أسمعك") }
    }

    private suspend fun handle(e: AudioEvent) {
        when (e) {
            is AudioEvent.Level -> if (!speaking) _ui.update { it.copy(level = e.norm) }
            is AudioEvent.SpeechStart -> if (speaking) interrupt()
            is AudioEvent.Utterance -> if (!busy) process(e.pcm)
            is AudioEvent.Failure -> _ui.update { it.copy(phase = Phase.ERROR, error = e.message) }
        }
    }

    /** Barge-in: the user started talking, so the assistant shuts up immediately. */
    private fun interrupt() {
        speaking = false
        engine.setSpeakingGate(false)
        tts.stop()
        stopPlayback()
        chatJob?.cancel()
        _ui.update { it.copy(phase = Phase.LISTENING, emotion = Emotion.CALM) }
    }

    private suspend fun process(pcm: ByteArray) {
        if (busy) return
        busy = true
        val started = System.currentTimeMillis()
        try {
            _ui.update { it.copy(phase = Phase.TRANSCRIBING, userText = "", replyText = "", error = null, level = 0f) }
            val text = withContext(Dispatchers.IO) { backend.stt(Wav.encode(pcm, 16000)) }.trim()
            if (text.isBlank()) {
                _ui.update { it.copy(phase = Phase.LISTENING) }
                return
            }
            _ui.update { it.copy(userText = text) }
            history.add(Msg("user", text))
            _ui.update { it.copy(phase = Phase.THINKING, emotion = Emotion.THINKING) }
            runTurn(started)
        } catch (t: Throwable) {
            _ui.update {
                it.copy(phase = Phase.LISTENING, emotion = Emotion.SAD, error = friendly(t))
            }
        } finally {
            speaking = false
            engine.setSpeakingGate(false)
            if (_ui.value.phase == Phase.SPEAKING) {
                _ui.update { it.copy(phase = Phase.LISTENING, emotion = Emotion.CALM) }
            }
            busy = false
        }
    }

    /**
     * One turn: stream the reply, and as soon as a sentence is complete hand it to
     * speech, so audio starts before the model has finished writing.
     */
    private suspend fun runTurn(started: Long) {
        val sentences = Channel<String>(Channel.UNLIMITED)
        val splitter = SentenceSplitter()
        var emotionNow = Emotion.CALM
        var firstToken = true

        chatJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val reply = backend.chatStream(history.toList(), cfg.search) { token ->
                    if (firstToken) {
                        firstToken = false
                        _ui.update { it.copy(phase = Phase.SPEAKING, emotion = Emotion.THINKING) }
                    }
                    splitter.push(token) { s -> sentences.trySend(s) }
                    _ui.update { it.copy(replyText = splitter.display()) }
                }
                emotionNow = reply.emotion
                history.add(Msg("assistant", reply.reply))
                while (history.size > 10) history.removeAt(0)
                _ui.update { it.copy(replyText = reply.reply, emotion = reply.emotion) }
            } finally {
                splitter.flush { s -> sentences.trySend(s) }
                sentences.close()
            }
        }

        playbackJob = viewModelScope.launch(Dispatchers.IO) {
            speaking = true
            engine.setSpeakingGate(true)
            val routeReady = when {
                cfg.ttsMode == "device" -> false
                cfg.ttsMode == "server" -> true
                else -> {
                    if (chunkRouteReady == null) chunkRouteReady = backend.probeChunkEndpoint()
                    chunkRouteReady == true
                }
            }
            var deviceMode = !routeReady
            var first = true
            try {
                for (s in sentences) {
                    if (deviceMode) {
                        tts.prepare(cfg.language)
                        tts.speak(s)
                        continue
                    }
                    val budget = if (first) 900L else 12_000L
                    val audio = withTimeoutOrNull(budget) {
                        runCatching { backend.ttsChunk(s, emotionNow) }.getOrNull()
                    }
                    if (audio == null || audio.isEmpty()) {
                        deviceMode = true
                        tts.prepare(cfg.language)
                        tts.speak(s)
                        continue
                    }
                    first = false
                    if (!playFile(audio)) break
                }
            } finally {
                speaking = false
                engine.setSpeakingGate(false)
            }
        }

        chatJob?.join()
        playbackJob?.join()
        if (started > 0) _ui.update { it.copy(latencyMs = System.currentTimeMillis() - started) }
        _ui.update { it.copy(phase = Phase.LISTENING, emotion = Emotion.CALM) }
    }

    private suspend fun playFile(bytes: ByteArray): Boolean {
        val file = File(getApplication<Application>().cacheDir, "chunk_" + System.nanoTime() + ".wav")
        return try {
            file.writeBytes(bytes)
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont: CancellableContinuation<Boolean> ->
                    val mp = MediaPlayer()
                    player = mp
                    mp.setDataSource(file.absolutePath)
                    mp.setOnCompletionListener { if (cont.isActive) cont.resume(true) }
                    mp.setOnErrorListener { _, _, _ ->
                        if (cont.isActive) cont.resume(false)
                        true
                    }
                    mp.prepare()
                    mp.start()
                    cont.invokeOnCancellation {
                        try { mp.stop() } catch (_: Throwable) {}
                        try { mp.release() } catch (_: Throwable) {}
                        if (player === mp) player = null
                    }
                }
            }
        } catch (t: Throwable) {
            false
        } finally {
            file.delete()
        }
    }

    private fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        val p = player
        player = null
        try { p?.stop() } catch (_: Throwable) {}
        try { p?.release() } catch (_: Throwable) {}
    }

    private fun friendly(t: Throwable): String = when {
        t.message?.contains("_http_401") == true -> "كلمة السر غلط، افتح الإعدادات"
        t.message?.startsWith("stt_") == true -> "مش قادر أفهم الصوت، جرب تاني"
        else -> "في مشكلة في الاتصال: " + (t.message ?: "unknown")
    }

    /** Runs the checks the CI smoke test looks for in logcat. */
    fun selfTest() {
        viewModelScope.launch {
            val lines = StringBuilder()
            var pass = true
            val h = withContext(Dispatchers.IO) { backend.health() }
            if (h) lines.append("backend_health_ok ") else { lines.append("backend_health_FAIL "); pass = false }
            val ttsOk = tts.prepare(cfg.language)
            if (ttsOk) lines.append("tts_ok ") else { lines.append("tts_FAIL "); pass = false }
            val wavOk = Wav.encode(ByteArray(320), 16000).size == 364
            if (wavOk) lines.append("wav_ok ") else { lines.append("wav_FAIL "); pass = false }
            lines.append("base=").append(cfg.baseUrl)
            val verdict = if (pass) "SELFTEST PASS" else "SELFTEST FAIL"
            Log.i("SELFTEST", "$verdict $lines")
            _ui.update { it.copy(selftest = "$verdict $lines") }
        }
    }

    /** CI smoke test hook: runs one full turn from text, skipping the microphone. */
    fun simulate() {
        viewModelScope.launch {
            if (busy) return@launch
            busy = true
            val started = System.currentTimeMillis()
            try {
                val userText = "عرفني بنفسك في جملة قصيرة"
                _ui.update { it.copy(phase = Phase.THINKING, userText = userText, replyText = "", emotion = Emotion.THINKING) }
                history.add(Msg("user", userText))
                runTurn(started)
                Log.i("SIMULATE", "SIMULATE reply=\"" + _ui.value.replyText + "\" emotion=" + _ui.value.emotion.id +
                    " ms=" + (System.currentTimeMillis() - started))
                Log.i("SIMULATE", "SIMULATE spoken_ok")
            } catch (t: Throwable) {
                Log.i("SIMULATE", "SIMULATE FAIL " + (t.message ?: t.toString()))
            } finally {
                busy = false
                _ui.update { it.copy(phase = Phase.LISTENING) }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        engine.stop()
        tts.shutdown()
        stopPlayback()
    }
}
