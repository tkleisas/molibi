package com.tkleisas.athina.speech.core

import kotlin.math.sqrt

/** Configuration for the dependency-free energy VAD/utterance segmenter. */
data class VadConfig(
    val frameMs: Int = 20,
    val speechThresholdRms: Float = 0.012f,
    val minSpeechMs: Int = 200,
    val minSilenceMs: Int = 450,
    val maxSegmentMs: Int = 15_000,
    val padMs: Int = 100,
)

/**
 * Splits audio into speech utterances by frame RMS with silence hangover.
 * Useful for batch STT engines (Cohere Nano) and as a simple IVR endpointing VAD.
 */
object EnergyVad {
    fun segment(audio: PcmAudio, config: VadConfig = VadConfig()): List<PcmAudio> {
        val mono = audio.mono()
        val samples = mono.samples
        val rate = mono.sampleRateHz
        if (samples.isEmpty()) return emptyList()
        val frame = (rate * config.frameMs / 1000).coerceAtLeast(1)
        val minSpeechFrames = (config.minSpeechMs / config.frameMs).coerceAtLeast(1)
        val minSilenceFrames = (config.minSilenceMs / config.frameMs).coerceAtLeast(1)
        val maxFrames = (config.maxSegmentMs / config.frameMs).coerceAtLeast(1)
        val padFrames = (config.padMs / config.frameMs).coerceAtLeast(0)

        val segments = mutableListOf<PcmAudio>()
        var speechStartFrame = -1
        var lastSpeechFrame = -1
        var silentRun = 0
        var frameIndex = 0
        var pos = 0
        while (pos < samples.size) {
            val end = (pos + frame).coerceAtMost(samples.size)
            var sum = 0.0
            for (i in pos until end) sum += samples[i].toDouble() * samples[i].toDouble()
            val rms = sqrt(sum / (end - pos))
            val voice = rms >= config.speechThresholdRms
            if (voice) {
                if (speechStartFrame < 0) speechStartFrame = frameIndex
                lastSpeechFrame = frameIndex
                silentRun = 0
            } else if (speechStartFrame >= 0) {
                silentRun++
                if (silentRun >= minSilenceFrames || (frameIndex - speechStartFrame + 1) >= maxFrames) {
                    val length = lastSpeechFrame - speechStartFrame + 1
                    if (length >= minSpeechFrames) {
                        val startSample = ((speechStartFrame - padFrames).coerceAtLeast(0)) * frame
                        val endSample = ((lastSpeechFrame + 1 + padFrames) * frame).coerceAtMost(samples.size)
                        segments += PcmAudio(samples.copyOfRange(startSample, endSample), rate, 1)
                    }
                    speechStartFrame = -1
                    lastSpeechFrame = -1
                    silentRun = 0
                }
            }
            pos = end
            frameIndex++
        }
        if (speechStartFrame >= 0) {
            val length = lastSpeechFrame - speechStartFrame + 1
            if (length >= minSpeechFrames) {
                val startSample = ((speechStartFrame - padFrames).coerceAtLeast(0)) * frame
                val endSample = ((lastSpeechFrame + 1 + padFrames) * frame).coerceAtMost(samples.size)
                segments += PcmAudio(samples.copyOfRange(startSample, endSample), rate, 1)
            }
        }
        return segments
    }
}
