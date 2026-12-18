package com.tkleisas.athina.speech.core

/** Mono audio is the only format exchanged by the speech libraries. */
class PcmAudio(
    val samples: FloatArray,
    val sampleRateHz: Int,
    val channels: Int = 1,
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be positive" }
        require(channels >= 1) { "channels must be >= 1" }
    }

    val frameCount: Int get() = samples.size / channels
    val durationSeconds: Double get() = frameCount.toDouble() / sampleRateHz

    /** Returns a mono view (downmixing when needed). */
    fun mono(): PcmAudio {
        if (channels == 1) return PcmAudio(samples, sampleRateHz, 1)
        val frames = frameCount
        val out = FloatArray(frames)
        for (f in 0 until frames) {
            var sum = 0f
            val base = f * channels
            for (c in 0 until channels) sum += samples[base + c]
            out[f] = sum / channels
        }
        return PcmAudio(out, sampleRateHz, 1)
    }

    fun resample(targetSampleRateHz: Int): PcmAudio {
        if (targetSampleRateHz == sampleRateHz && channels == 1) return this
        val monoView = mono()
        if (targetSampleRateHz == sampleRateHz) return monoView
        return PcmAudio(Resampler.resample(monoView.samples, sampleRateHz, targetSampleRateHz), targetSampleRateHz, 1)
    }

    fun rms(): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s.toDouble()
        return kotlin.math.sqrt(sum / samples.size)
    }

    fun peak(): Float {
        var p = 0f
        for (s in samples) {
            val a = kotlin.math.abs(s)
            if (a > p) p = a
        }
        return p
    }

    fun sliceFrames(startFrame: Int, endFrame: Int): PcmAudio {
        val from = (startFrame.coerceIn(0, frameCount)) * channels
        val to = (endFrame.coerceIn(0, frameCount)) * channels
        return PcmAudio(samples.copyOfRange(from, to), sampleRateHz, channels)
    }

    fun padSilence(seconds: Double): PcmAudio {
        val frames = (seconds.coerceAtLeast(0.0) * sampleRateHz + 0.5).toInt()
        if (frames == 0) return this
        return PcmAudio(samples + FloatArray(frames * channels), sampleRateHz, channels)
    }

    fun concat(other: PcmAudio): PcmAudio {
        require(sampleRateHz == other.sampleRateHz) { "Cannot concat audio with different sample rates" }
        require(channels == other.channels) { "Cannot concat audio with different channel counts" }
        val out = FloatArray(samples.size + other.samples.size)
        samples.copyInto(out, 0)
        other.samples.copyInto(out, samples.size)
        return PcmAudio(out, sampleRateHz, channels)
    }
}

/** Stateless audio I/O abstraction so mic/speaker/telephony adapters plug into the libraries. */
interface AudioSource {
    suspend fun read(): PcmAudio?
    fun close()
}

interface AudioSink {
    suspend fun write(audio: PcmAudio)
    fun close()
}
