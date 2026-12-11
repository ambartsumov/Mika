package com.wangzan101.mika.plus.wake

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Тексты — то, что проверочная модель распознала на записях с телефона владельца (настоящие фразы и ложные). */
class WakeNameTest {
    private fun named(text: String) = WakeWordEngine.NAME.containsMatchIn(text)

    @Test
    fun realWakePhrasesPass() {
        listOf("эй мика", "эмика", "мика", "и мика", "э мика", "мика эй мика", "мига", "эй ника", "да и мика", "эймика")
            .forEach { assertTrue(it, named(it)) }
    }

    @Test
    fun noiseAndForeignSpeechAreRejected() {
        listOf(
            "", "да", "после кладбища никому не же в", "никому недели в магазин", "большей машине",
            "больше агрей тип", "тогда даже как у белыхалочка з", "микро", "мыка и мама", "эльмиков",
        ).forEach { assertFalse(it, named(it)) }
    }
}
