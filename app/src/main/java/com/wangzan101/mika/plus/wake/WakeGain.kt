package com.wangzan101.mika.plus.wake

import kotlin.math.sqrt

/**
 * Программная АРУ перед распознавателем: тихий далёкий голос подтягивается до рабочего уровня, громкий не режется.
 * Усиление плавно идёт к целевому RMS, но не выше [maxGain] (≈ +12 дБ): при 16× далёкая речь из ТВ/видео
 * раздувалась до уровня голоса рядом и давала ложные срабатывания (проверено на записях с телефона). Пока сигнал тише [floorRms] (фон), усиление не растёт.
 */
class WakeGain(
    private val targetRms: Float = 3_000f,
    private val maxGain: Float = 4f,
    private val floorRms: Float = 60f,
    private val attack: Float = 0.5f,
    private val release: Float = 0.05f,
) {
    var gain = 1f
        private set

    /** Усилить [count] отсчётов на месте. */
    fun apply(pcm: ShortArray, count: Int) {
        if (count <= 0) return
        var sum = 0.0
        for (i in 0 until count) sum += pcm[i].toDouble() * pcm[i]
        val rms = sqrt(sum / count).toFloat()
        if (rms > floorRms) {
            val wanted = (targetRms / rms).coerceIn(1f, maxGain)
            // громче цели — быстро убираем усиление (атака), тише — медленно поднимаем (отпускание)
            gain += (wanted - gain) * if (wanted < gain) attack else release
        }
        if (gain <= 1.001f) return
        for (i in 0 until count) {
            val v = pcm[i] * gain
            pcm[i] = v.coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat()).toInt().toShort()
        }
    }
}
