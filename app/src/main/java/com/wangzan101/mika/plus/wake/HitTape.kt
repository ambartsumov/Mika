package com.wangzan101.mika.plus.wake

import android.content.Context
import android.util.Log
import java.io.File
import java.io.RandomAccessFile

/**
 * Последние [SECONDS] с микрофона (до усиления) — при срабатывании ([kind] hit) и при отброшенном перепроверкой
 * (rejected) сохраняются WAV-файлом в
 * Android/data/<пакет>/files/wake-hits/, чтобы разобрать ложные срабатывания. Хранятся последние [KEEP] файлов,
 * из телефона никуда не уходят.
 */
internal class HitTape(context: Context) {
    private val dir = context.getExternalFilesDir("wake-hits")
    private val ring = ShortArray(WakeWordEngine.SAMPLE_RATE * SECONDS)
    private var pos = 0
    private var full = false

    fun add(pcm: ShortArray, count: Int) {
        for (i in 0 until count) {
            ring[pos] = pcm[i]
            pos = (pos + 1) % ring.size
            if (pos == 0) full = true
        }
    }

    fun save(gain: Float, kind: String) {
        val d = dir ?: return
        runCatching {
            d.mkdirs()
            val samples = if (full) ShortArray(ring.size) { ring[(pos + it) % ring.size] } else ring.copyOf(pos)
            val f = File(d, "$kind-${System.currentTimeMillis()}-g${"%.1f".format(java.util.Locale.ROOT, gain)}.wav")
            RandomAccessFile(f, "rw").use { out ->
                out.setLength(0)
                val bytes = samples.size * 2
                fun i32(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
                fun i16(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
                out.writeBytes("RIFF"); i32(36 + bytes); out.writeBytes("WAVEfmt "); i32(16); i16(1); i16(1)
                i32(WakeWordEngine.SAMPLE_RATE); i32(WakeWordEngine.SAMPLE_RATE * 2); i16(2); i16(16)
                out.writeBytes("data"); i32(bytes)
                val buf = ByteArray(bytes)
                for (i in samples.indices) { buf[2 * i] = samples[i].toByte(); buf[2 * i + 1] = (samples[i].toInt() shr 8).toByte() }
                out.write(buf)
            }
            d.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP)?.forEach { it.delete() }
            Log.i("MikaWake", "hit saved ${f.name}")
        }.onFailure { Log.w("MikaWake", "hit tape failed", it) }
    }

    private companion object {
        const val SECONDS = 4
        const val KEEP = 30
    }
}
