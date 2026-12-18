package gr.molibi.app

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
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.roundToInt

/** Desktop speech controller: live Cohere dictation + Supertonic 3 read-aloud (Java Sound). */
class DesktopSpeechController(
    private val dataDir: File,
    private val userDir: File,
) : SpeechController {
    override val state = SpeechUiState()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loadMutex = Mutex()

    private var recognizer: CohereSpeechRecognizer? = null
    private var synthesizer: SupertonicSynthesizer? = null
    private var sttService: SttService? = null
    private var recorder: DesktopMicCapture? = null
    private var pendingDictatedCallback: ((String) -> Unit)? = null
    private var levelJob: Job? = null
    private var speakJob: Job? = null
    private var speakGeneration = 0
    private var stopPlayback = false
    private var currentLine: SourceDataLine? = null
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
        startRecording(onText)
    }

    private fun startRecording(onText: (String) -> Unit) {
        pendingDictatedCallback = onText
        val service = sttService ?: SttService(sttEngine, SttOptions()).also {
            it.onDiagnostic = { message -> println(message) }
            it.onError = { message -> state.status = "Φωνή: $message" }
            sttService = it
        }
        service.onTextReady = { text ->
            scope.launch(Dispatchers.Main) {
                state.status = null
                pendingDictatedCallback?.invoke(text)
            }
        }
        service.start()
        val capture = DesktopMicCapture(
            onSamples = { samples -> service.feed(samples) },
            onError = { error ->
                scope.launch(Dispatchers.Main) {
                    stopDictationInternal(transcribe = false)
                    state.status = "Μικρόφωνο: ${error.message ?: error.javaClass.simpleName}"
                }
            },
        )
        runCatching { capture.start() }.onFailure {
            service.stop()
            state.status = "Μικρόφωνο: ${it.message ?: "αποτυχία"}"
            return
        }
        recorder = capture
        state.dictating = true
        state.status = "Ακούω…"
        levelJob?.cancel()
        levelJob = scope.launch(Dispatchers.Main) {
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
        runCatching { currentLine?.stop() }
        runCatching { currentLine?.flush() }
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
                state.status = "Δεν βρέθηκε μοντέλο Cohere Nano"
                return@withLock null
            }
            state.loadingStt = true
            state.status = "Φόρτωση Cohere Nano…"
            try {
                val created = withContext(Dispatchers.IO) {
                    val started = System.currentTimeMillis()
                    val engine = CohereSpeechRecognizer(model.absolutePath, threads = 4)
                    println("[stt] Cohere loaded in ${System.currentTimeMillis() - started}ms")
                    engine
                }
                recognizer = created
                state.status = null
                created
            } catch (t: Throwable) {
                state.status = "Φωνή: ${t.message ?: "αποτυχία φόρτωσης"}"
                null
            } finally {
                state.loadingStt = false
            }
        }
    }

    private suspend fun getSynthesizer(): SupertonicSynthesizer? {
        synthesizer?.let { return it }
        return loadMutex.withLock {
            synthesizer?.let { return@withLock it }
            val dir = findTtsDir()
            if (dir == null) {
                state.status = "Δεν βρέθηκε μοντέλο Supertonic 3"
                return@withLock null
            }
            state.loadingTts = true
            state.status = "Φόρτωση Supertonic 3…"
            try {
                val created = withContext(Dispatchers.IO) {
                    val started = System.currentTimeMillis()
                    val tts = SupertonicSynthesizer(dir, preferInt8 = true, threads = 6)
                    println("[tts] Supertonic loaded in ${System.currentTimeMillis() - started}ms")
                    tts
                }
                synthesizer = created
                state.status = null
                created
            } catch (t: Throwable) {
                state.status = "Ανάγνωση: ${t.message ?: "αποτυχία φόρτωσης"}"
                null
            } finally {
                state.loadingTts = false
            }
        }
    }

    private suspend fun playPcm(pcm: PcmAudio, shouldStop: () -> Boolean) = withContext(Dispatchers.IO) {
        val rate = pcm.sampleRateHz
        val samples = pcm.mono().samples
        if (samples.isEmpty()) return@withContext
        val format = AudioFormat(rate.toFloat(), 16, 1, true, false)
        val info = DataLine.Info(SourceDataLine::class.java, format)
        if (!AudioSystem.isLineSupported(info)) throw IllegalStateException("Δεν υποστηρίζεται έξοδος ήχου")
        val line = AudioSystem.getLine(info) as SourceDataLine
        line.open(format, 8192)
        line.start()
        currentLine = line
        try {
            val bytes = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val value = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort().toInt()
                bytes[i * 2] = (value and 0xFF).toByte()
                bytes[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
            }
            var offset = 0
            while (offset < bytes.size && !shouldStop()) {
                val count = minOf(4096, bytes.size - offset)
                val written = line.write(bytes, offset, count)
                if (written <= 0) break
                offset += written
            }
            if (!shouldStop()) line.drain()
        } finally {
            runCatching { line.stop() }
            runCatching { line.flush() }
            runCatching { line.close() }
            if (currentLine === line) currentLine = null
        }
    }

    private fun findSttModel(): File? {
        val explicit = System.getenv("MOLIBI_STT_MODEL")?.takeIf { it.isNotBlank() }?.let { File(it) }
        if (explicit?.isFile == true && explicit.length() > 50L * 1024 * 1024) return explicit
        val roots = listOf(
            dataDir,
            userDir,
            File("../editor/data"),
            File("../../editor/data"),
            File("../../LocalSpeechRecognition/models"),
        )
        val candidates = ArrayList<File>()
        for (root in roots) {
            candidates.add(File(root, "models/cohere-nano/cohere-nano-Q8_0.gguf"))
            candidates.add(File(root, "cohere-nano/cohere-nano-Q8_0.gguf"))
            val dir = File(root, "models/cohere-nano")
            if (dir.isDirectory) dir.listFiles { f -> f.isFile && f.name.endsWith(".gguf") }?.forEach { candidates.add(it) }
            val local = File(root, "cohere-nano")
            if (local.isDirectory) local.listFiles { f -> f.isFile && f.name.endsWith(".gguf") }?.forEach { candidates.add(it) }
        }
        return candidates.firstOrNull { it.isFile && it.length() > 50L * 1024 * 1024 }
    }

    private fun findTtsDir(): File? {
        val explicit = System.getenv("MOLIBI_TTS_DIR")?.takeIf { it.isNotBlank() }?.let { File(it) }
        if (explicit != null && TtsFiles.isComplete(explicit)) return explicit
        val roots = listOf(
            dataDir,
            userDir,
            File("../editor/data"),
            File("../../editor/data"),
            File("../../LocalSpeechRecognition/models/tts"),
        )
        val names = listOf(
            "models/supertonic-3-int8", "models/supertonic-3",
            "supertonic-3-int8", "supertonic-3",
            "tts/supertonic-3-int8", "tts/supertonic-3",
        )
        for (root in roots) {
            for (name in names) {
                val dir = File(root, name)
                if (TtsFiles.isComplete(dir)) return dir
            }
        }
        return null
    }
}

private class DesktopMicCapture(
    private val onSamples: (FloatArray) -> Unit,
    private val onError: (Throwable) -> Unit,
) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var line: TargetDataLine? = null

    fun start() {
        var chosen: TargetDataLine? = null
        var chosenFormat: AudioFormat? = null
        for (rate in listOf(16000f, 44100f, 48000f)) {
            val format = AudioFormat(rate, 16, 1, true, false)
            val info = DataLine.Info(TargetDataLine::class.java, format)
            if (!AudioSystem.isLineSupported(info)) continue
            runCatching {
                val candidate = AudioSystem.getLine(info) as TargetDataLine
                candidate.open(format, (rate.toInt() * 2 * 2).coerceAtLeast(4096))
                chosen = candidate
                chosenFormat = format
            }.onFailure { /* try next rate */ }
            if (chosen != null) break
        }
        val audioLine = chosen ?: throw IllegalStateException("Δεν βρέθηκε μικρόφωνο")
        val format = chosenFormat ?: throw IllegalStateException("Μη έγκυρη μορφή μικροφώνου")
        line = audioLine
        running = true
        thread = Thread({
            try {
                audioLine.start()
                val buffer = ByteArray(3200)
                while (running) {
                    val n = audioLine.read(buffer, 0, buffer.size)
                    if (n <= 0) continue
                    val count = n / 2
                    val floats = FloatArray(count) { i ->
                        val value = ((buffer[i * 2].toInt() and 0xFF) or (buffer[i * 2 + 1].toInt() shl 8)).toShort()
                        value / 32768f
                    }
                    val samples = if (format.sampleRate.toInt() == 16000) floats
                    else PcmAudio(floats, format.sampleRate.toInt(), 1).resample(16000).samples
                    onSamples(samples)
                }
            } catch (t: Throwable) {
                if (running) onError(t)
            } finally {
                runCatching { audioLine.stop() }
            }
        }, "molibi-mic").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        runCatching { line?.stop() }
        thread?.join(1200)
        thread = null
        runCatching { line?.close() }
        line = null
    }
}
