package com.wangzan101.mika.plus.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class JarvisFxTest {
    private val sr = 22050

    private fun tone(hz: Double, seconds: Double, amp: Float = 0.3f) =
        FloatArray((sr * seconds).toInt()) { (amp * sin(2 * PI * hz * it / sr)).toFloat() }

    private fun rms(x: FloatArray) = sqrt(x.sumOf { (it * it).toDouble() } / x.size)

    @Test
    fun lowersPitchAndLengthensByFactor() {
        val fx = JarvisFx(pitch = 0.9f)
        val out = fx.stretch(tone(1000.0, 1.0), 0.9f)
        assertEquals((sr / 0.9f).toInt(), out.size)
        // число переходов через ноль ≈ 2 * 1000 Гц * 0.9 на секунду исходной длины
        var crossings = 0
        for (i in 1 until sr) if ((out[i - 1] < 0) != (out[i] < 0)) crossings++
        assertEquals(1800.0, crossings.toDouble(), 20.0)
    }

    @Test
    fun loudnessIsLevelledAndPeakBounded() {
        val fx = JarvisFx()
        val quiet = fx.process(tone(300.0, 1.0, 0.01f), sr)
        val loud = fx.process(tone(300.0, 1.0, 0.9f), sr)
        assertEquals(rms(quiet), rms(loud), 0.01)
        assertTrue(loud.maxOf { abs(it) } <= 0.891f)
    }

    @Test
    fun removesRumbleAndHiss() {
        val fx = JarvisFx(pitch = 1f, sheen = 0f, reflections = emptyList())
        val voice = tone(400.0, 1.0)
        val dirty = FloatArray(voice.size) { voice[it] + 0.3f * sin(2 * PI * 30 * it / sr).toFloat() + 0.3f * sin(2 * PI * 10500 * it / sr).toFloat() }
        val clean = fx.process(voice, sr)
        val cleaned = fx.process(dirty, sr)
        var diff = 0.0
        for (i in sr / 4 until clean.size) diff += abs(clean[i] - cleaned[i])
        assertTrue("остаток помех ${diff / clean.size}", diff / clean.size < 0.03)
    }

    @Test
    fun emptyAndEdgesAreSafe() {
        val fx = JarvisFx()
        assertEquals(0, fx.process(FloatArray(0), sr).size)
        val out = fx.process(tone(200.0, 0.2), sr)
        assertEquals(0f, out.first(), 1e-6f)
    }
}
