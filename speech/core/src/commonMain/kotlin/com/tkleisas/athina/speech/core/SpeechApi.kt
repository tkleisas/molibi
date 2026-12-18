package com.tkleisas.athina.speech.core

import kotlinx.coroutines.flow.Flow

/** Result of one speech recognition request. */
data class Transcript(
    val text: String,
    val language: String,
    val audioSeconds: Double,
    val processingMs: Long,
)

data class TranscribeOptions(
    /** "en", "el", ... or null to let the engine auto-detect. */
    val language: String? = null,
    /** Engine-specific clean transcript mode (Cohere). */
    val clean: Boolean = false,
)

/**
 * Engine-agnostic batch speech recognizer. Implementations are safe to call
 * from coroutines on a background dispatcher and must accept any PCM rate
 * (they resample internally to the rate their model needs).
 */
interface SpeechRecognizer : AutoCloseable {
    val languages: List<String>
    suspend fun transcribe(audio: PcmAudio, options: TranscribeOptions = TranscribeOptions()): Transcript
}

/** A presenter voice offered by a speech synthesizer. */
data class VoiceInfo(val id: String, val gender: String = "unknown")

data class TtsRequest(
    val text: String,
    val language: String = "en",
    val voice: String,
    val speed: Float = 1.0f,
    val maxChunkChars: Int = 300,
)

/**
 * Engine-agnostic text-to-speech synthesizer. Output is mono PCM at [sampleRateHz]
 * (Supertonic: 44.1 kHz). [stream] emits audio chunk by chunk for long text.
 */
interface SpeechSynthesizer : AutoCloseable {
    val voices: List<VoiceInfo>
    val sampleRateHz: Int
    suspend fun synthesize(request: TtsRequest): PcmAudio
    fun stream(request: TtsRequest): Flow<PcmAudio>
}

/** Language helpers shared by apps and IVR flows. */
object SpeechLanguages {
    fun isGreek(text: String): Boolean =
        text.any { it in '\u0370'..'\u03FF' || it in '\u1F00'..'\u1FFF' }

    /** Picks "el" when the text contains Greek letters, otherwise "en". */
    fun detect(text: String): String = if (isGreek(text)) "el" else "en"
}
