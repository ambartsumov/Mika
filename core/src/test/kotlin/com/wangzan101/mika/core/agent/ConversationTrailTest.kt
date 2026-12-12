package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTrailTest {
    private fun text(turns: List<Turn>, trails: Map<String, String> = emptyMap(), maxTurns: Int = 12) =
        (Conversation.context(turns, maxTurns = maxTurns, maxTokens = 12_000, trails = trails)!!.parts.single() as Part.Text).text

    @Test fun turnsCarryTheToolsTheyUsed() {
        val turns = listOf(
            Turn("закажи такси", "Grab, 12 RM", status = "succeeded", runId = "r1"),
            Turn("а сколько ехать", "20 минут", status = "succeeded", runId = "r2"),
        )
        val t = text(turns, mapOf("r1" to "phone_launch_app(Grab) → phone_tap"))
        assertTrue(t.contains("закажи такси; result: Grab, 12 RM; tools Mika used: phone_launch_app(Grab) → phone_tap"))
        assertFalse(t.lines().last().contains("tools Mika used"))
    }

    @Test fun moreTurnsFitWithTheBiggerBudget() {
        val turns = (1..12).map { Turn("вопрос $it", "ответ $it", status = "succeeded") }
        assertEquals(12, text(turns).lines().count { it.contains("The user said") })
    }

    @Test fun priorBudgetFollowsTheWindow() {
        assertEquals(2_500, priorBudget(null))
        assertEquals(4_000, priorBudget(128_000))
        assertEquals(12_000, priorBudget(1_000_000))
    }
}
