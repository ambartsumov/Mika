package com.wangzan101.mika.plus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryImportTest {
    @Test fun linesBecomeFacts() {
        val text = "# Обо мне\n- Меня зовут Слава.\n\n* Живу в Малайзии.\n• Люблю короткие ответы."
        assertEquals(listOf("Меня зовут Слава.", "Живу в Малайзии.", "Люблю короткие ответы."), MemoryImport.facts(text))
    }

    @Test fun longLinesSplitBySentence() {
        val long = "Первое предложение довольно длинное. ".repeat(4) + "Второе: " + "x".repeat(150) + "."
        val facts = MemoryImport.facts(long)
        assertTrue(facts.size > 1)
        assertTrue(facts.all { it.length <= 200 })
    }
}
