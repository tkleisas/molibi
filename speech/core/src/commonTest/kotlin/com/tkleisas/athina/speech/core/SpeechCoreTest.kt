package com.tkleisas.athina.speech.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SpeechCoreTest {
    @Test
    fun decodesPcm16Mono() {
        val samples = floatArrayOf(0f, 0.5f, -0.5f, 1f, -1f)
        val wav = buildWav(formatTag = 1, channels = 1, sampleRate = 16_000, bits = 16, samples = samples)
        val decoded = WavCodec.decode(wav, "mono.wav", targetSampleRateHz = 16_000)
        assertEquals("mono.wav", decoded.name)
        assertEquals(16_000, decoded.sourceSampleRateHz)
        assertEquals(1, decoded.sourceChannels)
        assertEquals(samples.size, decoded.audio.samples.size)
        for (i in samples.indices) assertTrue(abs(samples[i] - decoded.audio.samples[i]) < 0.001f, "sample $i")
    }

    @Test
    fun downmixesStereoPcm16() {
        val interleaved = floatArrayOf(1f, 0f, 0.5f, 0.5f, -1f, 1f)
        val wav = buildWav(formatTag = 1, channels = 2, sampleRate = 16_000, bits = 16, samples = interleaved)
        val decoded = WavCodec.decode(wav, "stereo.wav")
        assertEquals(2, decoded.sourceChannels)
        assertEquals(3, decoded.audio.samples.size)
        assertTrue(abs(decoded.audio.samples[0] - 0.5f) < 0.001f)
        assertTrue(abs(decoded.audio.samples[1] - 0.5f) < 0.001f)
        assertTrue(abs(decoded.audio.samples[2] - 0f) < 0.001f)
    }

    @Test
    fun decodesFloat32AndPcm24() {
        val samples = floatArrayOf(0.25f, -0.75f, 0.125f)
        val floatWav = buildWav(formatTag = 3, channels = 1, sampleRate = 16_000, bits = 32, samples = samples)
        val decodedFloat = WavCodec.decode(floatWav, "f32.wav").audio.samples
        for (i in samples.indices) assertTrue(abs(samples[i] - decodedFloat[i]) < 1e-4f)

        val pcm24Wav = buildWav(formatTag = 1, channels = 1, sampleRate = 16_000, bits = 24, samples = samples)
        val decoded24 = WavCodec.decode(pcm24Wav, "pcm24.wav").audio.samples
        for (i in samples.indices) assertTrue(abs(samples[i] - decoded24[i]) < 1e-3f)
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val samples = FloatArray(800) { i -> (0.5 * sin(2 * PI * 220 * i / 16_000.0)).toFloat() }
        val wav = WavCodec.encode(PcmAudio(samples, 16_000), 16)
        val decoded = WavCodec.decode(wav, "round.wav", targetSampleRateHz = 16_000)
        assertEquals(16_000, decoded.audio.sampleRateHz)
        assertEquals(samples.size, decoded.audio.samples.size)
        for (i in samples.indices) assertTrue(abs(samples[i] - decoded.audio.samples[i]) < 1e-3f)
    }

    @Test
    fun resamples48kTo16kAndPreservesToneAmplitude() {
        val inputRate = 48_000
        val freq = 440.0
        val input = FloatArray(inputRate) { i -> (0.6 * sin(2.0 * PI * freq * i / inputRate)).toFloat() }
        val output = Resampler.resample(input, inputRate, 16_000)
        assertEquals(16_000, output.size)
        var peak = 0f
        for (i in 200 until output.size - 200) peak = maxOf(peak, abs(output[i]))
        assertTrue(peak in 0.50f..0.70f, "unexpected peak $peak")
        var crossings = 0
        for (i in 1 until output.size) if (output[i - 1] <= 0f && output[i] > 0f) crossings++
        assertTrue(crossings in 430..450, "unexpected crossings $crossings")
    }

    @Test
    fun rejectsNonWavData() {
        assertFailsWith<IllegalArgumentException> { WavCodec.decode(ByteArray(100), "bad.wav") }
    }

    @Test
    fun g711RoundTripKeepsSignalShape() {
        val samples = FloatArray(8_000) { i -> (0.6 * sin(2 * PI * 300 * i / 8_000.0)).toFloat() }
        val mu = G711.decodeMuLaw(G711.encodeMuLaw(samples))
        val a = G711.decodeALaw(G711.encodeALaw(samples))
        assertEquals(samples.size, mu.size)
        assertEquals(samples.size, a.size)
        var maxErrMu = 0f
        var maxErrA = 0f
        for (i in samples.indices) {
            maxErrMu = maxOf(maxErrMu, abs(samples[i] - mu[i]))
            maxErrA = maxOf(maxErrA, abs(samples[i] - a[i]))
        }
        // G.711 is lossy companding; tolerance is intentionally generous.
        assertTrue(maxErrMu < 0.06f, "mu-law max error $maxErrMu")
        assertTrue(maxErrA < 0.06f, "a-law max error $maxErrA")
        assertTrue(abs(mu[10]) > 0.1f && abs(a[10]) > 0.1f)
    }

    @Test
    fun energyVadFindsTwoUtterances() {
        val rate = 16_000
        fun tone(ms: Int) = FloatArray(rate * ms / 1000) { i -> (0.3 * sin(2 * PI * 220 * i / rate)).toFloat() }
        fun silence(ms: Int) = FloatArray(rate * ms / 1000)
        val audio = PcmAudio(tone(400) + silence(800) + tone(400), rate)
        val segments = EnergyVad.segment(audio, VadConfig())
        assertEquals(2, segments.size)
        assertTrue(segments.all { it.durationSeconds > 0.35 && it.durationSeconds < 0.9 }, segments.map { it.durationSeconds }.toString())
    }

    @Test
    fun chunkerRespectsLimitAndKeepsSentences() {
        val text = "Hello there. " + "This is a somewhat longer sentence that keeps going, with commas, and more words to exceed the limit. ".repeat(3) +
            "Final short sentence!"
        val chunks = TextChunker.chunk(text, maxLen = 120)
        assertTrue(chunks.size >= 2, "expected several chunks, got ${chunks.size}")
        assertTrue(chunks.all { it.length <= 120 }, chunks.map { it.length }.toString())
        assertTrue(chunks.joinToString(" ").contains("Final short sentence!"))
        val greek = "Γεια σου! Τι κάνεις; Είμαι καλά, ευχαριστώ. " + "Αυτή είναι μια μεγαλύτερη πρόταση στα ελληνικά που πρέπει να χωριστεί σε κομμάτια. ".repeat(2)
        assertTrue(TextChunker.chunk(greek, maxLen = 100).all { it.length <= 100 })
    }

    private fun buildWav(formatTag: Int, channels: Int, sampleRate: Int, bits: Int, samples: FloatArray): ByteArray {
        val bytesPerSample = bits / 8
        val dataSize = samples.size * bytesPerSample
        val out = ArrayList<Byte>(44 + dataSize)
        fun ascii(s: String) = s.forEach { out.add(it.code.toByte()) }
        fun u32(v: Int) {
            out.add((v and 0xFF).toByte()); out.add(((v shr 8) and 0xFF).toByte())
            out.add(((v shr 16) and 0xFF).toByte()); out.add(((v shr 24) and 0xFF).toByte())
        }
        fun u16(v: Int) { out.add((v and 0xFF).toByte()); out.add(((v shr 8) and 0xFF).toByte()) }

        ascii("RIFF"); u32(36 + dataSize); ascii("WAVE")
        ascii("fmt "); u32(16); u16(formatTag); u16(channels); u32(sampleRate)
        u32(sampleRate * channels * bytesPerSample); u16(channels * bytesPerSample); u16(bits)
        ascii("data"); u32(dataSize)
        for (s in samples) {
            when {
                formatTag == 3 && bits == 32 -> u32(s.toRawBits())
                formatTag == 1 && bits == 16 -> u16((s.coerceIn(-1f, 1f) * 32767f).toInt())
                formatTag == 1 && bits == 24 -> {
                    val v = (s.coerceIn(-1f, 1f) * 8_388_607f).toInt()
                    out.add((v and 0xFF).toByte()); out.add(((v shr 8) and 0xFF).toByte()); out.add(((v shr 16) and 0xFF).toByte())
                }
                else -> error("unsupported in test")
            }
        }
        return out.toByteArray()
    }
}
