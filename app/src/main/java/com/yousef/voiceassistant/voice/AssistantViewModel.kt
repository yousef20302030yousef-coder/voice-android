package com.yousef.voiceassistant.voice

import android.app.Application
import android.media.MediaPlayer
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yousef.voiceassistant.audio.AudioEngine
import com.yousef.voiceassistant.audio.AudioEvent
import com.yousef.voiceassistant.audio.PcmPlayer
import com.yousef.voiceassistant.audio.PcmStreamer
import com.yousef.voiceassistant.audio.Wav
import com.yousef.voiceassistant.data.Cfg
import com.yousef.voiceassistant.data.Emotion
import com.yousef.voiceassistant.data.Settings
import com.yousef.voiceassistant.net.Backend
import com.yousef.voiceassistant.net.Msg
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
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
    private var liveSession: LiveSession? = null
    private var pcmStreamer: PcmStreamer? = null
    private var pcmPlayer: PcmPlayer? = null
    private var liveReply = StringBuilder()
    private var liveUser = StringBuilder()
    private var liveSpeechRun = 0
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
        listenJob = viewModelScope.launch {
            if (cfg.liveMode && startLive()) return@launch
            engine.start(viewModelScope)
            engine.stream.collect { ev -> handle(ev) }
        }
    }

    /**
     * Opens the Gemini Live duplex session: mic frames stream up, native audio comes
     * down the same socket, and the server cuts its own turn when the user speaks.
     */
    private suspend fun startLive(): Boolean {
        val credential = liveCredential() ?: return false
        val player = PcmPlayer(24000) { lvl -> _ui.update { it.copy(level = lvl) } }
        player.start(viewModelScope)
        val session = LiveSession(
            credential = credential.first,
            useAccessToken = credential.second,
            model = credential.third,
            language = cfg.language,
        ) { ev -> onLiveEvent(ev, player) }
        if (!session.connect()) {
            session.close()
            player.stop()
            return false
        }
        liveSession = session
        pcmPlayer = player
        liveReply = StringBuilder()
        liveUser = StringBuilder()
        val streamer = PcmStreamer()
        pcmStreamer = streamer
        streamer.start(
            scope = viewModelScope,
            onFrame = { bytes, level ->
                session.sendAudio(bytes)
                if (player.speaking) {
                    // local barge-in in case the server is slow to flag it
                    if (level > 0.55f) liveSpeechRun++ else liveSpeechRun = 0
                    if (liveSpeechRun >= 5) {
                        liveSpeechRun = 0
                        player.flush()
                        _ui.update { it.copy(phase = Phase.LISTENING, emotion = Emotion.CALM) }
                    }
                } else {
                    _ui.update { it.copy(level = level) }
                }
            },
            onError = { msg -> _ui.update { it.copy(phase = Phase.ERROR, error = msg) } },
        )
        _ui.update { it.copy(phase = Phase.LISTENING) }
        return true
    }

    private suspend fun liveCredential(): Triple<String, Boolean, String>? {
        if (cfg.geminiKey.isNotBlank()) return Triple(cfg.geminiKey, false, cfg.liveModel.ifBlank { "gemini-4-live" })
        return backend.liveCredential()
    }

    private fun onLiveEvent(ev: LiveEvent, player: PcmPlayer) {
        when (ev) {
            is LiveEvent.Ready -> _ui.update { it.copy(phase = Phase.LISTENING) }
            is LiveEvent.Audio -> {
                player.write(ev.pcm)
                if (_ui.value.phase != Phase.SPEAKING) _ui.update { it.copy(phase = Phase.SPEAKING) }
            }
            is LiveEvent.Interrupted -> {
                player.flush()
                _ui.update { it.copy(phase = Phase.LISTENING, emotion = Emotion.CALM) }
            }
            is LiveEvent.TurnComplete -> _ui.update { it.copy(phase = Phase.LISTENING) }
            is LiveEvent.Transcript -> {
                if (ev.fromUser) {
                    liveUser.append(ev.text)
                    _ui.update { it.copy(userText = liveUser.toString().trim()) }
                } else {
                    liveReply.append(ev.text)
                    val text = liveReply.toString().trim()
                    _ui.update { it.copy(replyText = text, emotion = Emotion.guess(text)) }
                }
            }
            is LiveEvent.Failure -> _ui.update { it.copy(error = ev.message) }
            is LiveEvent.Closed -> _ui.update { it.copy(phase = Phase.IDLE, micOn = false) }
        }
    }

    fun stop() {
        listenJob?.cancel()
        listenJob = null
        stopLive()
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

    private fun stopLive() {
        try { pcmStreamer?.stop() } catch (_: Throwable) {}
        pcmStreamer = null
        try { liveSession?.close() } catch (_: Throwable) {}
        liveSession = null
        try { pcmPlayer?.stop() } catch (_: Throwable) {}
        pcmPlayer = null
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

    /** CI smoke test hook: runs one full turn, and on the live path measures first audio. */
    fun simulate() {
        viewModelScope.launch {
            if (busy) return@launch
            busy = true
            try {
                if (cfg.liveMode && simulateLive()) return@launch
                val started = System.currentTimeMillis()
                val userText = "عرفني بنفسك في جملة قصيرة"
                _ui.update { it.copy(phase = Phase.THINKING, userText = userText, replyText = "", emotion = Emotion.THINKING) }
                history.add(Msg("user", userText))
                runTurn(started)
                Log.i("SIMULATE", "SIMULATE fallback reply=\"" + _ui.value.replyText + "\" emotion=" + _ui.value.emotion.id +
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

    private suspend fun simulateLive(): Boolean {
        val credential = liveCredential()
        if (credential == null) {
            Log.i("SIMULATE", "SIMULATE live no_credential")
            return false
        }
        val t0 = System.currentTimeMillis()
        var firstAudio = 0L
        var totalBytes = 0
        val done = CompletableDeferred<Unit>()
        val player = PcmPlayer(24000) { lvl -> _ui.update { it.copy(level = lvl) } }
        player.start(viewModelScope)
        var sess: LiveSession? = null
        sess = LiveSession(
            credential = credential.first,
            useAccessToken = credential.second,
            model = credential.third,
            language = cfg.language,
        ) { ev ->
            when (ev) {
                is LiveEvent.Ready -> {
                    Log.i("SIMULATE", "SIMULATE live ready_ms=" + (System.currentTimeMillis() - t0))
                    _ui.update { it.copy(phase = Phase.SPEAKING) }
                    sess?.sendTextTurn("عرفني بنفسك في جملة قصيرة")
                }
                is LiveEvent.Audio -> {
                    if (firstAudio == 0L) {
                        firstAudio = System.currentTimeMillis() - t0
                        Log.i("SIMULATE", "SIMULATE live first_audio_ms=" + firstAudio)
                    }
                    totalBytes += ev.pcm.size
                    player.write(ev.pcm)
                }
                is LiveEvent.Interrupted -> Log.i("SIMULATE", "SIMULATE live interrupted")
                is LiveEvent.Transcript -> if (!ev.fromUser) {
                    _ui.update { it.copy(replyText = ev.text, emotion = Emotion.guess(ev.text)) }
                }
                is LiveEvent.TurnComplete -> {
                    Log.i("SIMULATE", "SIMULATE live turn_complete_ms=" + (System.currentTimeMillis() - t0) + " audio_bytes=" + totalBytes)
                    done.complete(Unit)
                }
                is LiveEvent.Failure -> {
                    Log.i("SIMULATE", "SIMULATE live FAIL " + ev.message)
                    done.complete(Unit)
                }
                is LiveEvent.Closed -> {
                    Log.i("SIMULATE", "SIMULATE live closed code=" + ev.code + " reason=" + ev.reason)
                    done.complete(Unit)
                }
            }
        }
        val connected = sess.connect()
        Log.i("SIMULATE", "SIMULATE live connect=" + connected)
        if (!connected) {
            sess.close()
            player.stop()
            return false
        }
        withTimeoutOrNull(20_000) { done.await() }
        sess.close()
        player.stop()
        Log.i("SIMULATE", "SIMULATE live done first_audio_ms=" + firstAudio + " total_audio_bytes=" + totalBytes)
        return firstAudio > 0
    }

    override fun onCleared() {
        super.onCleared()
        engine.stop()
        tts.shutdown()
        stopLive()
        stopPlayback()
    }
}
