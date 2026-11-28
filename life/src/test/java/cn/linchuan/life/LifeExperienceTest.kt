package cn.linchuan.life

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class LifeExperienceTest {
    private fun state(now: Long = 360) = LifeState("r", enabled = true, events = (1..4).map {
        LifeEvent("e$it", "r", "已确认经历", it * 100L, it * 100L + 50, important = true,
            outcome = HiddenOutcome(99, OutcomeLevel.VERY_GOOD, "揭晓结果$it", 0))
    }).let { EventEngine.advance(it, now) }

    @Test fun thresholdRevealedOnlyAndDurableQueue() {
        val state = LifeExperience.enqueueEvents(state(), 360)
        assertEquals(listOf("e1", "e2", "e3"), state.subjective.pending.single().eventIds)
        assertFalse(state.subjective.pending.single().evidence.contains("揭晓结果4"))
        assertFalse(state.subjective.pending.single().evidence.contains("99"))
        assertEquals(state, LifeExperience.enqueueEvents(state, 360))
        assertEquals(state, Json.decodeFromString<LifeState>(Json.encodeToString(state)))
        assertTrue(LifeExperience.enqueueEvents(state(240), 240).subjective.pending.isEmpty())
    }

    @Test fun atomicSettlementAndNoMechanicalMoodChanges() {
        val queued = LifeExperience.enqueueEvents(state(), 360)
        val request = queued.subjective.pending.single()
        val result = LifeExperience.apply(queued, ExperienceDecision(request.id, 0, mood = 21, intimacy = 88,
            reason = "我对经历有自己的感受", preferences = listOf(PreferenceDecision("hobby", "想换一种兴趣", "自主尝试"))), 400)
        assertEquals(21, result.subjective.mood)
        assertEquals(88, result.subjective.intimacy)
        assertEquals(1L, result.subjective.version)
        assertEquals(3, result.subjective.evaluations.single().eventIds.size)
        assertTrue(result.subjective.pending.isEmpty())
        assertEquals(400L, result.subjective.preferences.single().effectiveAt)
        assertEquals(result.subjective, EventEngine.advance(result, 999999).subjective)
        assertTrue(LifeExperience.enqueueEvents(result, 400).subjective.pending.isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun staleVersionCannotSettleEventIds() {
        val queued = LifeExperience.enqueueEvents(state(), 360)
        LifeExperience.apply(queued, ExperienceDecision(queued.subjective.pending.single().id, 1, reason = "stale"), 400)
    }

    @Test fun explicitChatDedupAndReconsideration() {
        val request = ExperienceRequest("q", "chat:window:ids:revision", "[USER] 我明确选择这段经历", createdAt = 100)
        val queued = LifeExperience.enqueue(state(), request, 360)
        assertEquals(queued, LifeExperience.enqueue(queued, request.copy(id = "retry"), 360))
        val settled = LifeExperience.apply(queued, ExperienceDecision("q", 0, reason = "主观评价"), 400)
        assertEquals(settled, LifeExperience.enqueue(settled, request, 400))
        assertEquals(1, LifeExperience.enqueue(settled, request.copy(id = "again", sourceKey = "explicit:again", reconsideration = true), 400).subjective.pending.size)
        assertTrue(settled.subjective.evaluations.single().eventIds.isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun selectedEvidenceCannotSilentlyTruncate() {
        LifeRequests.build(LifeMode.MAIN_REFLECT, "main", "fast", "persona", state(), 360,
            selectedEvidence = "x".repeat(1000), maxContextChars = 300)
    }
}
