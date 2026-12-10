package com.wangzan101.mika.plus.tts

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Обработка, которая делает синтезированный голос «Джарвисом» и при этом чистым: ниже тон (ресемплинг на [pitch]),
 * чистка (срез гула < 70 Гц и шипения синтеза > 8.5 кГц, немного «бархата» на 180 Гц), едва заметный «цифровой»
 * отблеск и маленькая комната, одинаковая громкость от фразы к фразе (RMS −20 dBFS, пик ≤ −1 dBFS), мягкие края.
 * Чистая функция над float-PCM, без Android; те же числа — в tools/plus/jarvis_fx.py (на нём подобраны на слух и по ASR).
 */
class JarvisFx(
    /** Во сколько раз ниже тон: 0.90 ≈ −1.8 полутона (выбран на слух). Речь при этом в 1/pitch раз длиннее. */
    val pitch: Float = 0.90f,
    private val sheenMs: Float = 6f,
    private val sheen: Float = 0.04f,
    private val reflections: List<Pair<Float, Float>> = listOf(19f to 0.07f, 31f to 0.045f, 47f to 0.025f),
) {
    fun process(input: FloatArray, sampleRate: Int): FloatArray {
        if (input.isEmpty()) return input
        var low = stretch(input, pitch)
        low = Biquad.highPass(70.0, sampleRate).run(low)
        low = Biquad.lowPass(8500.0, sampleRate).run(low)
        low = Biquad.peak(180.0, sampleRate, q = 0.9, gainDb = 2.0).run(low)
        val out = low.copyOf()
        val d = (sheenMs * sampleRate / 1000f).toInt()
        for (i in d until out.size) out[i] += sheen * low[i - d]
        for ((ms, gain) in reflections) {
            val r = (ms * sampleRate / 1000f).toInt()
            for (i in r until out.size) out[i] += gain * low[i - r]
        }
        normalize(out)
        fade(out, (0.008f * sampleRate).toInt())
        return out
    }

    /** Ресемплинг Катмулла-Рома: длина / [factor]; при воспроизведении на той же частоте тон ниже в [factor] раз. */
    internal fun stretch(x: FloatArray, factor: Float): FloatArray {
        val n = (x.size / factor).toInt()
        val last = x.lastIndex
        return FloatArray(n) { i ->
            val pos = i * factor
            val j = floor(pos).toInt()
            val t = pos - j
            val p0 = x[(j - 1).coerceIn(0, last)]
            val p1 = x[j.coerceIn(0, last)]
            val p2 = x[(j + 1).coerceIn(0, last)]
            val p3 = x[(j + 2).coerceIn(0, last)]
            0.5f * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t + (-p0 + 3 * p1 - 3 * p2 + p3) * t * t * t)
        }
    }

    private fun normalize(x: FloatArray) {
        var sum = 0.0
        for (v in x) sum += v * v
        val rms = sqrt(sum / x.size).coerceAtLeast(1e-9)
        var k = (TARGET_RMS / rms).toFloat()
        val peak = x.maxOf { abs(it) } * k
        if (peak > PEAK) k *= PEAK / peak
        for (i in x.indices) x[i] *= k
    }

    private fun fade(x: FloatArray, len: Int) {
        val n = minOf(len, x.size / 2)
        for (i in 0 until n) {
            val g = i.toFloat() / n
            x[i] *= g
            x[x.lastIndex - i] *= g
        }
    }

    /** Двухполюсный фильтр по RBJ cookbook, коэффициенты нормированы на a0. */
    internal class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double,
    ) {
        fun run(x: FloatArray): FloatArray {
            val y = FloatArray(x.size)
            var x1 = 0.0
            var x2 = 0.0
            var y1 = 0.0
            var y2 = 0.0
            for (i in x.indices) {
                val v = x[i].toDouble()
                val o = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
                x2 = x1
                x1 = v
                y2 = y1
                y1 = o
                y[i] = o.toFloat()
            }
            return y
        }

        companion object {
            private const val Q = 0.7071

            private fun of(b: DoubleArray, a: DoubleArray) =
                Biquad(b[0] / a[0], b[1] / a[0], b[2] / a[0], a[1] / a[0], a[2] / a[0])

            fun highPass(f0: Double, sr: Int): Biquad {
                val w = 2 * PI * f0 / sr
                val c = cos(w)
                val alpha = sin(w) / (2 * Q)
                return of(doubleArrayOf((1 + c) / 2, -(1 + c), (1 + c) / 2), doubleArrayOf(1 + alpha, -2 * c, 1 - alpha))
            }

            fun lowPass(f0: Double, sr: Int): Biquad {
                val w = 2 * PI * f0 / sr
                val c = cos(w)
                val alpha = sin(w) / (2 * Q)
                return of(doubleArrayOf((1 - c) / 2, 1 - c, (1 - c) / 2), doubleArrayOf(1 + alpha, -2 * c, 1 - alpha))
            }

            fun peak(f0: Double, sr: Int, q: Double, gainDb: Double): Biquad {
                val w = 2 * PI * f0 / sr
                val c = cos(w)
                val alpha = sin(w) / (2 * q)
                val g = 10.0.pow(gainDb / 40)
                return of(doubleArrayOf(1 + alpha * g, -2 * c, 1 - alpha * g), doubleArrayOf(1 + alpha / g, -2 * c, 1 - alpha / g))
            }
        }
    }

    private companion object {
        const val TARGET_RMS = 0.1 // −20 dBFS
        const val PEAK = 0.89f // −1 dBFS
    }
}
