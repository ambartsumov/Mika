package com.wangzan101.mika.plus.wake

/**
 * Ключевая фраза «Эй, Мика» для модели keyword spotting (sherpa-onnx, английская zipformer gigaspeech 3.3M).
 * Русского KWS-набора нет, поэтому фраза задана английскими BPE-токенами в нескольких произношениях;
 * все варианты дают одну метку [LABEL].
 *
 * Строка в формате sherpa-onnx `createStream(keywords)`: варианты через `/`, у каждого
 * `:boost` (насколько охотнее поиск идёт по этой фразе) и `#threshold` (минимальная уверенность срабатывания).
 * Чувствительность 0..1 из настроек линейно переводится в эти два числа.
 */
object WakeKeywords {
    const val LABEL = "HEY_MIKA"

    /** BPE-токены вариантов (`bpe.model` модели): «эй мика», «хей мика», «эй мика» с «и» подлиннее. */
    internal val VARIANTS = listOf(
        "▁HE Y ▁MI K A",
        "▁E Y ▁MI K A",
        "▁HE Y ▁MI CA",
        "▁HE Y ▁ME E K A",
        "▁A Y ▁MI K A",
    )

    /** Порог уверенности: чем выше чувствительность, тем ниже порог. */
    internal fun threshold(sensitivity: Float): Float = lerp(0.40f, 0.12f, sensitivity.coerceIn(0f, 1f))

    internal fun boost(sensitivity: Float): Float = lerp(1.0f, 3.0f, sensitivity.coerceIn(0f, 1f))

    fun spec(sensitivity: Float): String {
        val t = "%.3f".format(java.util.Locale.ROOT, threshold(sensitivity))
        val b = "%.2f".format(java.util.Locale.ROOT, boost(sensitivity))
        return VARIANTS.joinToString("/") { "$it :$b #$t @$LABEL" }
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
