package com.tkleisas.athina.speech.core

import kotlin.math.roundToInt

/** Result of decoding a WAV file: always mono (stereo/multi-channel are downmixed). */
class DecodedWav(
    val audio: PcmAudio,
    val sourceSampleRateHz: Int,
    val sourceChannels: Int,
    val name: String,
)

/**
 * Dependency-free WAV decoder/encoder. Decoding supports PCM 8/16/24/32-bit and
 * IEEE float 32/64-bit, any channel count 1..8, and optional resampling.
 */
object WavCodec {
    fun decode(bytes: ByteArray, fileName: String = "audio.wav", targetSampleRateHz: Int? = null): DecodedWav {
        require(bytes.size >= 44) { "File is too small to be a WAV audio file." }
        require(bytes.ascii(0, 4) == "RIFF" && bytes.ascii(8, 4) == "WAVE") {
            "Not a RIFF/WAVE file. Choose a .wav recording."
        }

        var formatTag = -1
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataSize = 0
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = bytes.ascii(offset, 4)
            val size = bytes.u32(offset + 4).coerceAtMost((bytes.size - offset - 8).toLong()).toInt()
            val body = offset + 8
            when (id) {
                "fmt " -> {
                    require(size >= 16) { "Invalid WAV fmt chunk." }
                    formatTag = bytes.u16(body)
                    channels = bytes.u16(body + 2)
                    sampleRate = bytes.u32(body + 4).toInt()
                    bitsPerSample = bytes.u16(body + 14)
                    if (formatTag == 0xFFFE && size >= 40) {
                        formatTag = bytes.u16(body + 24) // first two bytes of SubFormat GUID
                    }
                }
                "data" -> {
                    dataOffset = body
                    dataSize = size
                }
            }
            offset = body + size + (size and 1)
            if (dataOffset >= 0 && formatTag >= 0) break
        }
        require(formatTag >= 0 && dataOffset >= 0) { "WAV file is missing a fmt or data chunk." }
        require(channels in 1..8) { "Unsupported channel count: $channels" }
        require(sampleRate in 4_000..384_000) { "Unsupported sample rate: $sampleRate" }

        val bytesPerSample = bitsPerSample / 8
        require(bytesPerSample > 0) { "Invalid sample size: $bitsPerSample bits" }
        val frameBytes = bytesPerSample * channels
        val frames = dataSize / frameBytes
        require(frames > 0) { "WAV file contains no audio frames." }

        val mono = FloatArray(frames)
        val invChannels = 1f / channels
        for (frame in 0 until frames) {
            var sum = 0f
            val base = dataOffset + frame * frameBytes
            for (ch in 0 until channels) {
                val pos = base + ch * bytesPerSample
                sum += when (formatTag) {
                    1 -> when (bitsPerSample) {
                        8 -> ((bytes[pos].toInt() and 0xFF) - 128) / 128f
                        16 -> bytes.i16(pos) / 32768f
                        24 -> {
                            val v = (bytes[pos].toInt() and 0xFF) or
                                ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
                                (bytes[pos + 2].toInt() shl 16)
                            v / 8_388_608f
                        }
                        32 -> (bytes.i32(pos) / 2_147_483_648f)
                        else -> error("Unsupported PCM bit depth: $bitsPerSample")
                    }
                    3 -> when (bitsPerSample) {
                        32 -> Float.fromBits(bytes.i32(pos))
                        64 -> Double.fromBits(bytes.i64(pos)).toFloat()
                        else -> error("Unsupported float bit depth: $bitsPerSample")
                    }
                    else -> error("Unsupported WAV encoding (format tag $formatTag). Use PCM or float WAV.")
                }
            }
            mono[frame] = sum * invChannels
        }

        val audio = PcmAudio(mono, sampleRate, 1)
        val finalAudio = if (targetSampleRateHz != null && targetSampleRateHz != sampleRate) {
            audio.resample(targetSampleRateHz)
        } else {
            audio
        }
        return DecodedWav(finalAudio, sampleRate, channels, fileName)
    }

    /** Encodes mono audio as a canonical 44-byte-header PCM16 WAV. */
    fun encode(audio: PcmAudio, bitsPerSample: Int = 16): ByteArray {
        require(bitsPerSample == 16) { "Only 16-bit WAV encoding is supported" }
        val samples = audio.mono()
        val data = floatsToPcm16(samples.samples)
        val out = ByteArray(44 + data.size)
        fun putAscii(offset: Int, value: String) {
            for (i in value.indices) out[offset + i] = value[i].code.toByte()
        }
        fun putU32(offset: Int, value: Int) {
            out[offset] = (value and 0xFF).toByte()
            out[offset + 1] = ((value shr 8) and 0xFF).toByte()
            out[offset + 2] = ((value shr 16) and 0xFF).toByte()
            out[offset + 3] = ((value shr 24) and 0xFF).toByte()
        }
        fun putU16(offset: Int, value: Int) {
            out[offset] = (value and 0xFF).toByte()
            out[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
        putAscii(0, "RIFF")
        putU32(4, 36 + data.size)
        putAscii(8, "WAVE")
        putAscii(12, "fmt ")
        putU32(16, 16)
        putU16(20, 1)
        putU16(22, 1)
        putU32(24, samples.sampleRateHz)
        putU32(28, samples.sampleRateHz * 2)
        putU16(32, 2)
        putU16(34, 16)
        putAscii(36, "data")
        putU32(40, data.size)
        data.copyInto(out, 44)
        return out
    }

    private fun ByteArray.u16(o: Int): Int = (this[o].toInt() and 0xFF) or ((this[o + 1].toInt() and 0xFF) shl 8)
    private fun ByteArray.i16(o: Int): Int = u16(o).toShort().toInt()
    private fun ByteArray.u32(o: Int): Long =
        (this[o].toLong() and 0xFF) or
            ((this[o + 1].toLong() and 0xFF) shl 8) or
            ((this[o + 2].toLong() and 0xFF) shl 16) or
            ((this[o + 3].toLong() and 0xFF) shl 24)
    private fun ByteArray.i32(o: Int): Int = u32(o).toInt()
    private fun ByteArray.i64(o: Int): Long = (u32(o)) or (u32(o + 4) shl 32)
    private fun ByteArray.ascii(o: Int, n: Int): String = buildString(n) {
        for (i in 0 until n) append((this@ascii[o + i].toInt() and 0xFF).toChar())
    }
}

/** PCM16 little-endian bytes -> float32 samples. */
fun pcm16ToFloats(bytes: ByteArray, length: Int = bytes.size): FloatArray {
    val n = length / 2
    val out = FloatArray(n)
    for (i in 0 until n) {
        val lo = bytes[i * 2].toInt() and 0xFF
        val hi = bytes[i * 2 + 1].toInt()
        out[i] = ((lo or (hi shl 8)).toShort().toInt()) / 32768f
    }
    return out
}

/** float32 samples -> PCM16 little-endian bytes. */
fun floatsToPcm16(samples: FloatArray): ByteArray {
    val out = ByteArray(samples.size * 2)
    for (i in samples.indices) {
        val v = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
        out[i * 2] = (v and 0xFF).toByte()
        out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
    }
    return out
}
