package gr.molibi.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/** Text helpers for read-aloud and dictation. */
object SpeechText {
    fun paragraphAt(text: String, caretOffset: Int): String {
        if (text.isEmpty()) return ""
        val offset = caretOffset.coerceIn(0, text.length)
        var start = offset
        while (start > 0 && text[start - 1] != '\n') start--
        var end = offset
        while (end < text.length && text[end] != '\n') end++
        return text.substring(start, end).trim()
    }

    fun isGreek(text: String): Boolean = text.any { it in '\u0370'..'\u03FF' || it in '\u1F00'..'\u1FFF' }
    fun detectLanguage(text: String): String = if (isGreek(text)) "el" else "en"

    /** Selection if non-empty, otherwise the paragraph at the caret. */
    fun textToRead(text: String, selectionStart: Int, selectionEnd: Int, caretOffset: Int): String {
        if (selectionStart != selectionEnd) {
            val s = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
            val e = maxOf(selectionStart, selectionEnd).coerceIn(0, text.length)
            val selected = text.substring(s, e).trim()
            if (selected.isNotEmpty()) return selected
        }
        return paragraphAt(text, caretOffset)
    }
}

data class SttOptions(
    val sampleRate: Int = 16000,
    val rmsThreshold: Float = 0.01f,
    val silenceCutoffSeconds: Double = 0.8,
    val maxChunkSeconds: Double = 10.0,
    val minSpeechSeconds: Double = 0.3,
    val preRollSeconds: Double = 0.3,
    val trailingPaddingSeconds: Double = 0.2,
)

fun interface SttEngine {
    suspend fun transcribe(samples: FloatArray, sampleRate: Int): String
}

private class FloatList(initialCapacity: Int = 0) {
    private var data = FloatArray(maxOf(16, initialCapacity))
    var size: Int = 0
        private set

    fun clear() { size = 0 }
    fun add(value: Float) { ensure(size + 1); data[size++] = value }
    fun addAll(values: FloatArray) { ensure(size + values.size); values.copyInto(data, size); size += values.size }
    fun addAll(values: FloatList) { ensure(size + values.size); values.data.copyInto(data, size, 0, values.size); size += values.size }
    operator fun get(index: Int): Float = data[index]
    fun removeFront(count: Int) {
        if (count <= 0) return
        if (count >= size) { size = 0; return }
        System.arraycopy(data, count, data, 0, size - count)
        size -= count
    }
    fun takeFirst(count: Int): FloatArray {
        val out = data.copyOfRange(0, count)
        removeFront(count)
        return out
    }
    fun slice(count: Int): FloatArray = data.copyOfRange(0, count.coerceAtMost(size))
    fun toArray(): FloatArray = data.copyOf(size)
    private fun ensure(capacity: Int) {
        if (capacity <= data.size) return
        data = data.copyOf(maxOf(capacity, data.size * 2))
    }
}

/**
 * Live dictation orchestration: energy VAD cuts incoming 16 kHz mono float
 * samples into utterance chunks (silence >= SilenceCutoffSeconds closes a
 * chunk; MaxChunkSeconds forces one), and a single serialized pump transcribes
 * them in order, invoking [onTextReady] per chunk. Feed samples with [feed],
 * call [start] before and [stop] after recording.
 */
class SttService(private val engine: SttEngine, private val options: SttOptions = SttOptions()) {
    private val frameSamples = options.sampleRate * FRAME_MS / 1000
    private val silenceCutoffSamples = (options.silenceCutoffSeconds * options.sampleRate).toInt()
    private val maxChunkSamples = (options.maxChunkSeconds * options.sampleRate).toInt()
    private val minSpeechSamples = (options.minSpeechSeconds * options.sampleRate).toInt()
    private val preRollSamples = (options.preRollSeconds * options.sampleRate).toInt()
    private val trailingPaddingSamples = (options.trailingPaddingSeconds * options.sampleRate).toInt()

    private val lock = Any()
    private val pendingSamples = FloatList(frameSamples * 2)
    private val preRoll = FloatList(preRollSamples + frameSamples)
    private var chunk = FloatList(maxChunkSamples)
    private var channel: Channel<FloatArray>? = null
    private var pump: Job? = null
    private var inSpeech = false
    private var silenceRun = 0
    private var speechSamples = 0
    private var level = 0f
    private var pendingTranscriptions = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    var onTextReady: ((String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    var onDiagnostic: ((String) -> Unit)? = null

    val currentInputLevel: Float get() = synchronized(lock) { level }
    val pendingCount: Int get() = synchronized(lock) { pendingTranscriptions }
    val isActive: Boolean get() = synchronized(lock) { channel != null }

    fun start() {
        val newChannel = synchronized(lock) {
            if (channel != null) return
            pendingSamples.clear(); preRoll.clear(); chunk = FloatList(maxChunkSamples)
            resetVad(); pendingTranscriptions = 0; level = 0f
            Channel<FloatArray>(Channel.UNLIMITED).also { channel = it }
        }
        pump = scope.launch { pumpLoop(newChannel) }
    }

    fun feed(samples: FloatArray) {
        if (samples.isEmpty()) return
        synchronized(lock) {
            if (channel == null) return
            pendingSamples.addAll(samples)
            while (pendingSamples.size >= frameSamples) {
                processFrame(pendingSamples.takeFirst(frameSamples))
            }
        }
    }

    fun stop() {
        val ch = synchronized(lock) {
            val active = channel ?: return
            if (pendingSamples.size > 0) {
                processFrame(pendingSamples.toArray())
                pendingSamples.clear()
            }
            if (chunk.size > 0 && speechSamples > 0) {
                enqueueChunk(chunk.toArray())
                diagnostic("final chunk on stop: ${audioSeconds(chunk.size)}s audio")
            }
            resetVad()
            level = 0f
            channel = null
            active.close()
            active
        }
        ch.close()
    }

    suspend fun awaitIdle() {
        val job = synchronized(lock) { pump }
        job?.join()
    }

    fun shutdown() {
        stop()
        scope.cancel()
    }

    private fun processFrame(frame: FloatArray) {
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s.toDouble()
        val rms = sqrt(sum / frame.size).toFloat()
        level = rms
        val speech = rms >= options.rmsThreshold

        if (!inSpeech) {
            if (!speech) {
                preRoll.addAll(frame)
                if (preRoll.size > preRollSamples) preRoll.removeFront(preRoll.size - preRollSamples)
                return
            }
            inSpeech = true
            silenceRun = 0
            speechSamples = 0
            chunk = FloatList(maxChunkSamples)
            chunk.addAll(preRoll)
            preRoll.clear()
        }

        chunk.addAll(frame)
        if (speech) {
            speechSamples += frame.size
            silenceRun = 0
        } else {
            silenceRun += frame.size
            if (silenceRun >= silenceCutoffSamples) {
                val keep = chunk.size - silenceRun + minOf(trailingPaddingSamples, silenceRun)
                cutChunk(keep)
                return
            }
        }
        if (chunk.size >= maxChunkSamples) cutChunk(chunk.size)
    }

    private fun cutChunk(keep: Int) {
        if (speechSamples >= minSpeechSamples) {
            val clamped = keep.coerceIn(0, chunk.size)
            enqueueChunk(chunk.slice(clamped))
            diagnostic("chunk cut: ${audioSeconds(clamped)}s audio (${audioSeconds(speechSamples)}s speech), queue=$pendingTranscriptions")
        }
        resetVad()
    }

    private fun enqueueChunk(samples: FloatArray) {
        if (channel?.trySend(samples)?.isSuccess == true) pendingTranscriptions++
    }

    private fun resetVad() {
        chunk = FloatList(maxChunkSamples)
        inSpeech = false
        silenceRun = 0
        speechSamples = 0
    }

    private suspend fun pumpLoop(ch: Channel<FloatArray>) {
        for (samples in ch) {
            try {
                val started = System.nanoTime()
                val text = engine.transcribe(samples, options.sampleRate).trim()
                val ms = (System.nanoTime() - started) / 1_000_000
                diagnostic("done: ${ms}ms for ${audioSeconds(samples.size)}s audio, ${text.length} chars")
                if (text.isNotEmpty()) onTextReady?.invoke(text)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                diagnostic("failed: ${t.message}")
                onError?.invoke(t.message ?: "Σφάλμα μεταγραφής")
            } finally {
                synchronized(lock) { pendingTranscriptions = (pendingTranscriptions - 1).coerceAtLeast(0) }
            }
        }
    }

    private fun audioSeconds(samples: Int): Double = samples.toDouble() / options.sampleRate

    private fun diagnostic(message: String) {
        onDiagnostic?.invoke("[stt] $message")
    }

    companion object {
        private const val FRAME_MS = 30
    }
}
