package gr.molibi.app

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.TextChunker
import com.tkleisas.athina.speech.core.TranscribeOptions
import com.tkleisas.athina.speech.core.TtsRequest
import com.tkleisas.athina.speech.stt.CohereSpeechRecognizer
import com.tkleisas.athina.speech.tts.SupertonicSynthesizer
import com.tkleisas.athina.speech.tts.TtsFiles
import gr.molibi.core.SpeechText
import gr.molibi.core.SttEngine
import gr.molibi.core.SttOptions
import gr.molibi.core.SttService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** Android speech controller: live Cohere dictation + Supertonic 3 read-aloud. */
class AndroidSpeechController(
    private val context: Context,
    private val requestMicPermission: (onGranted: () -> Unit, onDenied: () -> Unit) -> Unit,
) : SpeechController {
    override val state = SpeechUiState()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val loadMutex = Mutex()

    private var recognizer: CohereSpeechRecognizer? = null
    private var synthesizer: SupertonicSynthesizer? = null
    private var sttService: SttService? = null
    private var recorder: AndroidMicRecorder? = null
    private var pendingDictatedCallback: ((String) -> Unit)? = null
    private var levelJob: Job? = null

    private var speakJob: Job? = null
    private var speakGeneration = 0
    private var stopPlayback = false
    private var currentTrack: AudioTrack? = null
    private var closed = false

    private val sttEngine = SttEngine { samples, rate ->
        val engine = getRecognizer() ?: throw IllegalStateException("Δεν βρέθηκε μοντέλο Cohere Nano")
        withContext(Dispatchers.Default) {
            engine.transcribe(PcmAudio(samples, rate, 1), TranscribeOptions(language = null, clean = true)).text
        }
    }

    override fun toggleDictation(onText: (String) -> Unit) {
        if (closed) return
        if (state.dictating) {
            stopDictationInternal(transcribe = true)
            return
        }
        if (state.loadingStt) return
        stopSpeakingInternal()
        requestMicPermission(
            { if (!closed && !state.dictating) startRecording(onText) },
            { state.status = "Χρειάζεται άδεια μικροφώνου" },
        )
    }

    private fun startRecording(onText: (String) -> Unit) {
        pendingDictatedCallback = onText
        val service = sttService ?: SttService(sttEngine, SttOptions()).also {
            it.onDiagnostic = { message -> Log.d(TAG, message) }
            it.onError = { message -> scope.launch { state.status = "Φωνή: $message" } }
            sttService = it
        }
        service.onTextReady = { text ->
            scope.launch {
                state.status = null
                pendingDictatedCallback?.invoke(text)
            }
        }
        service.start()
        val micJob = Job()
        val micScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rec = AndroidMicRecorder(
            onSamples = { samples -> service.feed(samples) },
            onError = { error ->
                scope.launch {
                    Log.e(TAG, "Mic error", error)
                    stopDictationInternal(transcribe = false)
                    state.status = "Μικρόφωνο: ${error.message ?: error.javaClass.simpleName}"
                }
            },
        )
        runCatching { rec.start() }.onFailure {
            service.stop()
            state.status = "Μικρόφωνο: ${it.message}"
            micScope.cancel()
            return
        }
        recorder = rec
        state.dictating = true
        state.status = "Ακούω…"
        levelJob?.cancel()
        levelJob = scope.launch {
            while (state.dictating) {
                state.inputLevel = service.currentInputLevel
                state.pendingTranscriptions = service.pendingCount
                delay(100)
            }
            state.inputLevel = 0f
        }
    }

    private fun stopDictationInternal(transcribe: Boolean) {
        val rec = recorder
        recorder = null
        state.dictating = false
        state.inputLevel = 0f
        levelJob?.cancel()
        levelJob = null
        if (rec != null) runCatching { rec.stop() }.onFailure { state.status = "Μικρόφωνο: ${it.message}" }
        val service = sttService
        if (service != null && service.isActive) {
            service.stop()
            state.pendingTranscriptions = service.pendingCount
        }
        if (!transcribe) {
            pendingDictatedCallback = null
            state.pendingTranscriptions = 0
            state.status = null
        } else {
            state.status = if ((service?.pendingCount ?: 0) > 0) "Μεταγραφή…" else null
        }
    }

    override fun stopDictation() = stopDictationInternal(transcribe = true)

    override fun speak(text: String, voice: String, speed: Float) {
        if (closed) return
        if (state.loadingTts) return
        stopDictationInternal(transcribe = false)
        stopSpeakingInternal()
        val generation = ++speakGeneration
        stopPlayback = false
        speakJob = scope.launch {
            state.speaking = true
            var errorMessage: String? = null
            try {
                val synth = getSynthesizer()
                if (synth == null) {
                    if (generation == speakGeneration) state.speaking = false
                    return@launch
                }
                val chunks = TextChunker.chunk(text, 300)
                if (chunks.isEmpty()) return@launch
                val channel = Channel<PcmAudio>(2)
                var producerError: String? = null
                val producer = launch(Dispatchers.Default) {
                    try {
                        for (chunk in chunks) {
                            if (!isActive || stopPlayback) break
                            val language = SpeechText.detectLanguage(chunk)
                            val pcm = synth.synthesize(
                                TtsRequest(text = chunk, language = language, voice = voice, speed = speed, maxChunkChars = 300),
                            )
                            if (pcm.samples.isNotEmpty()) channel.send(pcm)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.e(TAG, "TTS synthesize failed", t)
                        producerError = t.message ?: t.javaClass.simpleName
                    } finally {
                        channel.close()
                    }
                }
                for (pcm in channel) {
                    if (!isActive || stopPlayback) break
                    playPcm(pcm) { !isActive || stopPlayback }
                }
                producer.join()
                if (producerError != null) errorMessage = producerError
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "TTS failed", t)
                errorMessage = t.message ?: t.javaClass.simpleName
            } finally {
                if (generation == speakGeneration) {
                    state.speaking = false
                    if (errorMessage != null) state.status = "Ανάγνωση: $errorMessage"
                }
            }
        }
    }

    override fun stopSpeaking() = stopSpeakingInternal()

    private fun stopSpeakingInternal() {
        speakGeneration++
        stopPlayback = true
        speakJob?.cancel()
        speakJob = null
        state.speaking = false
        runCatching { currentTrack?.stop() }
    }

    override fun showStatus(message: String) { state.status = message }
    override fun clearStatus() { state.status = null }

    override fun close() {
        if (closed) return
        closed = true
        stopDictationInternal(transcribe = false)
        stopSpeakingInternal()
        sttService?.shutdown()
        sttService = null
        runCatching { recognizer?.close() }
        recognizer = null
        runCatching { synthesizer?.close() }
        synthesizer = null
        scope.cancel()
    }

    private suspend fun getRecognizer(): CohereSpeechRecognizer? {
        recognizer?.let { return it }
        return loadMutex.withLock {
            recognizer?.let { return@withLock it }
            val model = findSttModel()
            if (model == null) {
                scope.launch { state.status = "Δεν βρέθηκε μοντέλο Cohere Nano" }
                return@withLock null
            }
            scope.launch {
                state.loadingStt = true
                state.status = "Φόρτωση Cohere Nano…"
            }
            try {
                val created = withContext(Dispatchers.IO) {
                    val started = System.currentTimeMillis()
                    val engine = CohereSpeechRecognizer(model.absolutePath, threads = 4)
                    Log.i(TAG, "Cohere loaded from ${model.absolutePath} in ${System.currentTimeMillis() - started}ms")
                    engine
                }
                recognizer = created
                scope.launch { state.status = null }
                created
            } catch (t: Throwable) {
                Log.e(TAG, "Cohere load failed", t)
                scope.launch { state.status = "Φωνή: ${t.message ?: "αποτυχία φόρτωσης"}" }
                null
            } finally {
                scope.launch { state.loadingStt = false }
            }
        }
    }

    private suspend fun getSynthesizer(): SupertonicSynthesizer? {
        synthesizer?.let { return it }
        return loadMutex.withLock {
            synthesizer?.let { return@withLock it }
            val dir = findTtsDir()
            if (dir == null) {
                scope.launch { state.status = "Δεν βρέθηκε μοντέλο Supertonic 3" }
                return@withLock null
            }
            state.loadingTts = true
            state.status = "Φόρτωση Supertonic 3…"
            try {
                val created = withContext(Dispatchers.IO) {
                    val started = System.currentTimeMillis()
                    val tts = SupertonicSynthesizer(dir, preferInt8 = true, threads = 4)
                    Log.i(TAG, "Supertonic loaded from ${dir.absolutePath} in ${System.currentTimeMillis() - started}ms")
                    tts
                }
                synthesizer = created
                created
            } catch (t: Throwable) {
                Log.e(TAG, "Supertonic load failed", t)
                state.status = "Ανάγνωση: ${t.message ?: "αποτυχία φόρτωσης"}"
                null
            } finally {
                state.loadingTts = false
                if (synthesizer != null) state.status = null
            }
        }
    }

    private suspend fun playPcm(pcm: PcmAudio, shouldStop: () -> Boolean) = withContext(Dispatchers.IO) {
        val sampleRate = pcm.sampleRateHz
        val samples = pcm.mono().samples
        val shorts = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        }
        if (shorts.isEmpty()) return@withContext
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) throw IllegalStateException("AudioTrack unsupported ($minBuffer)")
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer * 2, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        currentTrack = track
        try {
            track.play()
            var offset = 0
            while (offset < shorts.size && !shouldStop()) {
                val count = minOf(2048, shorts.size - offset)
                val written = track.write(shorts, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written < 0) throw IllegalStateException("AudioTrack write failed ($written)")
                offset += written
            }
            if (!shouldStop()) {
                val deadline = System.currentTimeMillis() + (shorts.size.toLong() * 1000L / sampleRate) + 2500L
                while (!shouldStop() && track.playbackHeadPosition < shorts.size && System.currentTimeMillis() < deadline) {
                    delay(15)
                }
            }
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
            if (currentTrack === track) currentTrack = null
        }
    }

    private fun findSttModel(): File? {
        val roots = listOfNotNull(context.filesDir, context.getExternalFilesDir(null))
        val candidates = ArrayList<File>()
        for (root in roots) {
            candidates.add(File(root, "models/cohere-nano/cohere-nano-Q8_0.gguf"))
            candidates.add(File(root, "data/models/cohere-nano/cohere-nano-Q8_0.gguf"))
            val dir = File(root, "models/cohere-nano")
            if (dir.isDirectory) {
                dir.listFiles { f -> f.isFile && f.name.endsWith(".gguf") }?.forEach { candidates.add(it) }
            }
        }
        return candidates.firstOrNull { it.isFile && it.length() > 50L * 1024 * 1024 }
    }

    private fun findTtsDir(): File? {
        val roots = listOfNotNull(context.filesDir, context.getExternalFilesDir(null))
        val names = listOf(
            "models/supertonic-3-int8", "models/supertonic-3",
            "models/tts/supertonic-3-int8", "models/tts/supertonic-3",
            "data/models/supertonic-3-int8", "data/models/supertonic-3",
        )
        for (root in roots) {
            for (name in names) {
                val dir = File(root, name)
                if (TtsFiles.isComplete(dir)) return dir
            }
        }
        return null
    }

    companion object {
        private const val TAG = "MolibiSpoken"
    }
}

/** Streams 16 kHz mono PCM16 from AudioRecord as float samples. */
private class AndroidMicRecorder(
    private val onSamples: (FloatArray) -> Unit,
    private val onError: (Throwable) -> Unit,
) {
    private val sampleRate = 16000
    @Volatile private var running = true
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start() {
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuffer * 2,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IllegalStateException("Το μικρόφωνο δεν αρχικοποιήθηκε")
        }
        record = recorder
        thread = Thread({
            try {
                recorder.startRecording()
                val buffer = ShortArray(1600)
                while (running) {
                    val n = recorder.read(buffer, 0, buffer.size)
                    if (n > 0) {
                        val floats = FloatArray(n) { i -> buffer[i] / 32768f }
                        onSamples(floats)
                    } else if (n < 0) {
                        throw IllegalStateException("Αποτυχία ανάγνωσης μικροφώνου ($n)")
                    }
                }
            } catch (t: Throwable) {
                if (running) onError(t)
            } finally {
                runCatching { recorder.stop() }
            }
        }, "molibi-mic").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        runCatching { record?.stop() }
        thread?.join(1500)
        thread = null
        runCatching { record?.release() }
        record = null
    }
}
