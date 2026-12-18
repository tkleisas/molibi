package com.tkleisas.athina.speech.stt

import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.SpeechLanguages
import com.tkleisas.athina.speech.core.SpeechRecognizer
import com.tkleisas.athina.speech.core.Transcript
import com.tkleisas.athina.speech.core.TranscribeOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.TimeSource

/** JNI declarations implemented by libs/speech-stt/native/cohere_jni.cpp. Class name is part of the ABI. */
internal object CohereJni {
    external fun nativeLoad(modelPath: String, threads: Int): Long
    external fun nativeTranscribe(handle: Long, pcm: FloatArray, language: String?, clean: Boolean): String
    external fun nativeUnload(handle: Long)
    external fun nativeVersion(): String
}

/** Loads libcohere_jni.so on Android (System.loadLibrary) or desktop (bundled resource). */
internal object CohereLibrary {
    private val loaded: Unit by lazy { load() }

    fun ensureLoaded() {
        loaded
    }

    private fun load() {
        val explicit = System.getProperty("cohere.jni.lib") ?: System.getenv("COHERE_JNI_LIB")
        if (!explicit.isNullOrBlank()) {
            val file = File(explicit)
            if (file.isFile) {
                System.load(file.absolutePath)
                return
            }
        }
        try {
            System.loadLibrary("cohere_jni")
            return
        } catch (_: UnsatisfiedLinkError) {
            // Fall through to the copy bundled in this library's JVM resources.
        }
        val resourcePath = "/native/linux-x64/libcohere_jni.so"
        val stream = CohereLibrary::class.java.getResourceAsStream(resourcePath)
            ?: error("Native library not found ($resourcePath). Run libs/speech-stt/scripts/build-native.sh desktop.")
        val extracted = stream.use { input ->
            val temp = File.createTempFile("cohere_jni-", ".so")
            temp.deleteOnExit()
            temp.outputStream().use { output -> input.copyTo(output) }
            temp.setExecutable(true)
            temp
        }
        System.load(extracted.absolutePath)
    }
}

/**
 * Cohere Transcribe 2 Nano speech recognizer (English/Greek and 12 more languages)
 * backed by transcribe.cpp through JNI. Construction loads the GGUF model, so
 * create instances on a background thread. [transcribe] resamples any input to
 * 16 kHz mono automatically.
 */
class CohereSpeechRecognizer(
    modelPath: String,
    threads: Int = defaultThreads(),
) : SpeechRecognizer {
    private val modelFile = File(modelPath)
    private val handle: Long
    private val mutex = Mutex()
    @Volatile
    private var closed = false

    override val languages: List<String> = listOf("en", "el")

    init {
        require(modelFile.isFile) { "Cohere GGUF model not found: $modelPath" }
        CohereLibrary.ensureLoaded()
        handle = CohereJni.nativeLoad(modelFile.absolutePath, threads.coerceAtLeast(1))
        check(handle != 0L) { "Cohere failed to load model: $modelPath" }
    }

    override suspend fun transcribe(audio: PcmAudio, options: TranscribeOptions): Transcript {
        check(!closed) { "Speech recognizer is closed" }
        require(audio.samples.isNotEmpty()) { "Audio is empty" }
        val prepared = audio.mono().resample(TARGET_SAMPLE_RATE)
        require(prepared.samples.isNotEmpty()) { "Audio is empty after resampling" }
        val mark = TimeSource.Monotonic.markNow()
        val text = mutex.withLock {
            withContext(Dispatchers.Default) {
                CohereJni.nativeTranscribe(handle, prepared.samples, options.language, options.clean)
            }
        }.trim()
        val elapsedMs = mark.elapsedNow().inWholeMilliseconds.coerceAtLeast(1L)
        val language = if (text.isEmpty()) (options.language ?: "en") else SpeechLanguages.detect(text)
        return Transcript(
            text = text,
            language = language,
            audioSeconds = prepared.durationSeconds,
            processingMs = elapsedMs,
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { CohereJni.nativeUnload(handle) }
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 16_000

        fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        fun nativeVersion(): String {
            CohereLibrary.ensureLoaded()
            return CohereJni.nativeVersion()
        }
    }
}
