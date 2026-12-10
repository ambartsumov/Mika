package com.wangzan101.mika.plus.wake

/**
 * Ключевая фраза «Эй, Мика» для keyword spotting на русской потоковой модели (vosk small-streaming-ru, zipformer,
 * BPE 500). Фраза задана BPE-токенами в тех произношениях, как её реально слышит модель («эй мика», слитно
 * «эймика», «эмика», «хей мика», «ай мика»); все варианты дают одну метку [LABEL].
 *
 * Строка в формате sherpa-onnx `createStream(keywords)`: варианты через `/`, у каждого `:boost` (насколько охотнее
 * поиск идёт по фразе) и `#threshold` (минимальная уверенность). Чувствительность 0..1 из настроек линейно
 * переводится в эти числа. Модель дообучена на записях владельца (tools/plus/kws); на отложенных повторах при
 * boost 1.0 — 16/16 чистых, 45/48 зашумлённых, 1 ложное срабатывание на 0.9 ч чужой речи (Golos); boost 1.5 даёт
 * 4 ложных и не прибавляет полноты, порог 0.35..0.8 почти ни на что не влияет.
 */
object WakeKeywords {
    const val LABEL = "HEY_MIKA"

    internal val VARIANTS = listOf(
        "▁э й ▁ми ка",
        "▁э й ми ка",
        "▁э ми ка",
        "▁х ей ▁ми ка",
        "▁а й ▁ми ка",
    )

    /** Порог уверенности: чем выше чувствительность, тем ниже порог. */
    internal fun threshold(sensitivity: Float): Float = lerp(0.5f, 0.25f, sensitivity.coerceIn(0f, 1f))

    internal fun boost(sensitivity: Float): Float = lerp(0.8f, 1.5f, sensitivity.coerceIn(0f, 1f))

    fun spec(sensitivity: Float): String {
        val t = "%.3f".format(java.util.Locale.ROOT, threshold(sensitivity))
        val b = "%.2f".format(java.util.Locale.ROOT, boost(sensitivity))
        return VARIANTS.joinToString("/") { "$it :$b #$t @$LABEL" }
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
