package com.tkleisas.athina.speech.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Windowed-sinc resampler used by both platforms and the IVR tools. */
object Resampler {
    fun resample(input: FloatArray, inRate: Int, outRate: Int): FloatArray {
        require(inRate > 0 && outRate > 0) { "Sample rates must be positive" }
        if (inRate == outRate || input.isEmpty()) return input.copyOf()
        val ratio = inRate.toDouble() / outRate.toDouble()
        val outLength = ((input.size / ratio).roundToInt()).coerceAtLeast(1)
        val cutoff = min(1.0, 1.0 / ratio)
        val halfWidth = 12.0 / cutoff
        val out = FloatArray(outLength)
        for (i in 0 until outLength) {
            val center = i * ratio
            val lo = floor(center - halfWidth).toInt().coerceAtLeast(0)
            val hi = ceil(center + halfWidth).toInt().coerceAtMost(input.size - 1)
            var sum = 0.0
            var weightSum = 0.0
            for (j in lo..hi) {
                val d = center - j
                val w = if (abs(d) >= halfWidth) {
                    0.0
                } else {
                    val x = d * cutoff
                    val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
                    val win = 0.5 * (1.0 + cos(PI * d / halfWidth))
                    sinc * win
                }
                sum += input[j] * w
                weightSum += w
            }
            out[i] = if (weightSum != 0.0) (sum / weightSum).toFloat() else 0f
        }
        return out
    }
}
