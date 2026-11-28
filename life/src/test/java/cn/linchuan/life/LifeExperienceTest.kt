package cn.linchuan.life

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class LifeExperienceTest {
    @Test fun withdrawingSharedScopeCancelsOnlyUnfinishedBackground() {
        val event = LifeEvent("shared", "r", "模拟共同背景", 100, 200, sharedBackground = true)
        val state = LifeState("r", enabled = true, configuration = LifeConfiguration(sharedBackgroundEnabled = true,
            sharedBackgroundScope = "允许虚构一起用餐"), events = listOf(event, event.copy(id = "history", status = EventStatus.COMPLETED)))
        val revoked = LifeTaskClock.configure(state, state.configuration.copy(sharedBackgroundEnabled = false))
        assertEquals(EventStatus.CANCELLED, revoked.events.first().status)
        assertEquals(EventStatus.COMPLETED, revoked.events.last().status)
        assertEquals(1L, revoked.epoch)
        assertEquals(1L, revoked.configVersion)
    }
    @Test fun reflectionDoesNotRequireConfiguredFastModel() {
        val request = LifeRequests.build(LifeMode.MAIN_REFLECT, "main", "", "persona", state(), 360,
            selectedEvidence = "用户明确选定的片段")
        assertEquals("main", request.modelId)
        assertTrue(request.context.contains("用户明确选定的片段"))
    }
    @Test fun mergeBoundaryUsesExistingFreeWindowAndBusyDayDoesNotInventAction() {
        val now = java.time.Instant.parse("2026-11-28T08:00:00Z").toEpochMilli()
        val configuration = LifeConfiguration(zoneId = "UTC", actionTimes = emptyList())
        val base = LifeState("r", enabled = true, configuration = configuration, lastPlannedDay = "2026-11-28")
        assertNull(LifeTaskClock.nextAction(base, now))
        assertFalse(LifeTaskClock.mergeReflection(base, now))
        val event = LifeEvent("window", "r", "自由窗口", now + 45 * 60000, now + 60 * 60000, category = "FREE_WINDOW")
        assertTrue(LifeTaskClock.mergeReflection(base.copy(events = listOf(event)), now))
        assertFalse(LifeTaskClock.mergeReflection(base.copy(events = listOf(event.copy(startsAt = event.startsAt + 1))), now))
    }

    @Test fun selectedEvidenceSurvivesLargeUnrelatedHistory() {
        val request = ExperienceRequest("q", "q", "完整证据必须保留END", createdAt = 1)
        val queued = LifeExperience.enqueue(state(), request, 360).copy(monthlySummary = "x".repeat(2000))
        val result = LifeRequests.build(LifeMode.MAIN_ACTION, "main", "fast", "persona", queued, 360, maxContextChars = 400)
        assertTrue(result.context.contains(request.evidence))
        assertTrue(result.context.length <= 400)
        assertTrue(result.context.contains("截断"))
    }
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
