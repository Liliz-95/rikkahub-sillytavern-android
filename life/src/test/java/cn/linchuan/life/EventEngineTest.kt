package cn.linchuan.life

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class EventEngineTest {
    private val outcome = HiddenOutcome(42, OutcomeLevel.GOOD, "private future result", 0)
    private val event = LifeEvent("meeting", "role-a", "Meeting", 100, 200, outcome = outcome)
    private fun planned() = EventEngine.acceptPlannedEvent(LifeState("role-a", enabled = true), 0, 0, event)

    @Test
    fun defaultDistributionAndEveryBoundary() {
        val weights = OutcomeWeights()
        assertEquals(listOf(3, 12, 25, 55, 5), OutcomeLevel.entries.map { level ->
            (1..100).count { weights.levelFor(it) == level }
        })
        assertEquals(OutcomeLevel.VERY_BAD, weights.levelFor(3))
        assertEquals(OutcomeLevel.BAD, weights.levelFor(4))
        assertEquals(OutcomeLevel.GOOD, weights.levelFor(95))
        assertEquals(OutcomeLevel.VERY_GOOD, weights.levelFor(96))
        assertEquals(OutcomeLevel.GOOD, OutcomeWeights(listOf(0, 0, 0, 100, 0)).levelFor(1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidDistributionRejected() { OutcomeWeights(listOf(3, 12, 25, 55, 6)) }

    @Test
    fun revealOnlyAfterEndAndCompletion() {
        val running = EventEngine.advance(planned(), 199)
        assertEquals(EventStatus.RUNNING, running.events.single().status)
        val encoded = Json.encodeToString(EventEngine.visibleEvents(running, 199))
        assertFalse(encoded.contains(outcome.summary))
        assertFalse(encoded.contains("roll"))
        assertNull(EventEngine.visibleEvents(planned(), 999).single().revealedSummary)
        val completed = EventEngine.advance(running, 200)
        assertEquals(outcome.summary, EventEngine.visibleEvents(completed, 200).single().revealedSummary)
        assertNull(EventEngine.visibleEvents(completed, 199).single().revealedSummary)
    }

    @Test
    fun serializationAndRepeatedCatchUpPreserveDraw() {
        val completed = EventEngine.advance(planned(), 250)
        val restored = Json.decodeFromString<LifeState>(Json.encodeToString(completed))
        assertEquals(completed, EventEngine.advance(restored, 250))
        assertEquals(completed, EventEngine.advance(restored, 100))
        assertEquals(outcome, restored.events.single().outcome)
        assertEquals(restored, EventEngine.acceptPlannedEvent(restored, 0, 0, event))
    }

    @Test
    fun cancelledEventNeverCompletesOrReveals() {
        val cancelled = EventEngine.cancel(planned(), event.id)
        val later = EventEngine.advance(cancelled, 999)
        assertEquals(EventStatus.CANCELLED, later.events.single().status)
        assertNull(EventEngine.visibleEvents(later, 999).single().revealedSummary)
    }

    @Test
    fun reschedulingKeepsDrawAndDelaysRevealAcrossMidnight() {
        val moved = EventEngine.reschedule(planned(), event.id, 86_399_000, 86_401_000)
        assertEquals(outcome, moved.events.single().outcome)
        assertEquals(EventStatus.RUNNING, EventEngine.advance(moved, 86_400_000).events.single().status)
        assertNull(EventEngine.visibleEvents(EventEngine.advance(moved, 86_400_000), 86_400_000)
            .single().revealedSummary)
        assertEquals(EventStatus.COMPLETED, EventEngine.advance(moved, 86_401_000).events.single().status)
    }

    @Test
    fun defaultOffAndOldCallbacksAfterDisableClearOrConfigChangeAreIgnored() {
        val disabled = LifeState("role-a")
        assertEquals(disabled, EventEngine.acceptPlannedEvent(disabled, 0, 0, event))
        val stopped = EventEngine.setEnabled(planned(), false)
        assertEquals(stopped, EventEngine.advance(stopped, 999))
        val resumed = EventEngine.setEnabled(stopped, true)
        assertEquals(resumed, EventEngine.acceptPlannedEvent(resumed, 0, 0, event.copy(id = "late")))
        val cleared = EventEngine.setEnabled(EventEngine.clear(planned()), true)
        assertEquals(cleared, EventEngine.acceptPlannedEvent(cleared, 0, 0, event))
        val changed = planned().copy(configVersion = 1)
        assertEquals(changed, EventEngine.acceptPlannedEvent(changed, 0, 0, event.copy(id = "late")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun otherRolesCannotWriteState() {
        EventEngine.acceptPlannedEvent(planned(), 0, 0, event.copy(id = "foreign", roleId = "role-b"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun conflictingRetryCannotReroll() {
        EventEngine.acceptPlannedEvent(planned(), 0, 0, event.copy(outcome = outcome.copy(roll = 99)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun noUnconfirmedBackfillAfterCatchUp() {
        EventEngine.acceptPlannedEvent(EventEngine.advance(planned(), 300), 0, 0, event.copy(id = "past"))
    }

    @Test fun weeklyCommitmentGetsOneDailyHiddenResultWithoutChangingPlan() {
        val weekly = event.copy(outcome = null)
        val state = EventEngine.acceptPlannedEvent(LifeState("role-a", enabled = true), 0, 0, weekly)
        val bound = EventEngine.acceptPlannedEvent(state, 0, 0, weekly.copy(outcome = outcome))
        assertEquals(1, bound.events.size)
        assertEquals(weekly.startsAt, bound.events.single().startsAt)
        assertEquals(outcome, bound.events.single().outcome)
        assertEquals(bound, EventEngine.acceptPlannedEvent(bound, 0, 0, weekly.copy(outcome = outcome)))
        assertNull(EventEngine.visibleEvents(bound, 150).single().revealedSummary)
    }
    @Test fun futureFastModelWordingCannotLeakOutcomeThroughTitleDetails() {
        val state = planned().copy(events = listOf(event.copy(privateDescription = "SECRET_SUCCESS_TITLE")))
        assertNull(EventEngine.visibleEvents(state, 150).single().revealedDescription)
        assertEquals("SECRET_SUCCESS_TITLE", EventEngine.visibleEvents(EventEngine.advance(state, 200), 200).single().revealedDescription)
        val independentPlan = state.copy(events = listOf(event.copy(outcome = null,
            privateDescription = "主模型自行决定的周末读书计划", descriptionSafeForMain = true)))
        assertEquals("主模型自行决定的周末读书计划", EventEngine.visibleEvents(independentPlan, 150).single().revealedDescription)
    }
    @Test(expected = IllegalArgumentException::class)
    fun staleConcurrentPlannerCannotCommitAnOverlappingSchedule() {
        EventEngine.acceptPlannedEvent(planned(), 0, 0, event.copy(id = "other-request"))
    }
    @Test fun actionMayUseAnExistingFreeWindowWithoutTreatingItAsAnObligation() {
        val free = event.copy(id = "free", outcome = null, category = "FREE_WINDOW")
        val state = EventEngine.acceptPlannedEvent(LifeState("role-a", enabled = true), 0, 0, free)
        assertEquals(2, EventEngine.acceptPlannedEvent(state, 0, 0, event).events.size)
    }
    @Test(expected = IllegalArgumentException::class)
    fun rescheduleCannotOverwriteAnotherCommittedSlot() {
        val state = EventEngine.acceptPlannedEvent(planned(), 0, 0,
            event.copy(id = "later", startsAt = 300, endsAt = 400))
        EventEngine.reschedule(state, event.id, 250, 350)
    }
}
