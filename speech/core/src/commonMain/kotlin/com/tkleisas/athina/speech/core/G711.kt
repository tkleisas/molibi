package com.tkleisas.athina.speech.core

import kotlin.math.roundToInt

/**
 * ITU-T G.711 companding (μ-law and A-law). Telephony/IVR audio is normally
 * 8 kHz mono G.711; these helpers convert between it and float PCM.
 */
object G711 {
    private const val BIAS = 0x84
    private const val CLIP = 32635

    fun encodeMuLaw(samples: FloatArray): ByteArray {
        val out = ByteArray(samples.size)
        for (i in samples.indices) {
            var pcm = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
            val sign = if (pcm < 0) 0x80 else 0
            if (pcm < 0) pcm = -pcm
            if (pcm > CLIP) pcm = CLIP
            pcm += BIAS
            var exponent = 7
            var mask = 0x4000
            while (exponent > 0 && (pcm and mask) == 0) {
                exponent--
                mask = mask shr 1
            }
            val mantissa = (pcm shr (exponent + 3)) and 0x0F
            val ulaw = (sign or (exponent shl 4) or mantissa).inv() and 0xFF
            out[i] = ulaw.toByte()
        }
        return out
    }

    fun decodeMuLaw(bytes: ByteArray): FloatArray {
        val out = FloatArray(bytes.size)
        for (i in bytes.indices) {
            val u = bytes[i].toInt().inv() and 0xFF
            val sign = u and 0x80
            val exponent = (u shr 4) and 0x07
            val mantissa = u and 0x0F
            var sample = ((mantissa shl 3) + BIAS) shl exponent
            sample -= BIAS
            if (sign != 0) sample = -sample
            out[i] = sample / 32768f
        }
        return out
    }

    private val ALAW_END = intArrayOf(0x1F, 0x3F, 0x7F, 0xFF, 0x1FF, 0x3FF, 0x7FF, 0xFFF)

    fun encodeALaw(samples: FloatArray): ByteArray {
        // Sun/ITU reference algorithm: 16-bit linear -> 13-bit -> 8-bit A-law.
        val out = ByteArray(samples.size)
        for (i in samples.indices) {
            var pcm = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt() shr 3
            val mask: Int
            if (pcm >= 0) {
                mask = 0xD5
            } else {
                mask = 0x55
                pcm = -pcm - 1
            }
            var seg = 8
            for (k in 0 until 8) {
                if (pcm <= ALAW_END[k]) {
                    seg = k
                    break
                }
            }
            val aval: Int = if (seg >= 8) {
                0x7F
            } else {
                var a = seg shl 4
                a = a or if (seg < 2) ((pcm shr 1) and 0x0F) else ((pcm shr seg) and 0x0F)
                a
            }
            out[i] = (aval xor mask).toByte()
        }
        return out
    }

    fun decodeALaw(bytes: ByteArray): FloatArray {
        val out = FloatArray(bytes.size)
        for (i in bytes.indices) {
            val a = (bytes[i].toInt() and 0xFF) xor 0x55
            var t = (a and 0x0F) shl 4
            val seg = (a and 0x70) shr 4
            when (seg) {
                0 -> t += 8
                1 -> t += 0x108
                else -> {
                    t += 0x108
                    t = t shl (seg - 1)
                }
            }
            val sample = if ((a and 0x80) != 0) t else -t
            out[i] = (sample / 32768f).coerceIn(-1f, 1f)
        }
        return out
    }
}
