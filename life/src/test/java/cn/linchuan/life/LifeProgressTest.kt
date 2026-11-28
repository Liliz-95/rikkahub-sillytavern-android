package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifeProgressTest {
    private fun track() = LifeActivityTrack("book", "r", LifeTrackKind.BOOK, "已选择的作品", status = LifeTrackStatus.ACTIVE)
    private fun event(id: String = "event", status: EventStatus = EventStatus.COMPLETED, level: OutcomeLevel = OutcomeLevel.GOOD) =
        LifeEvent(id, "r", "阅读", 100, 200, status = status, outcome = HiddenOutcome(42, level, "已揭晓", 0))

    @Test fun nativeProgressTableCapsAtHundredAndDoesNotRerollOrRepeat() {
        var state = track()
        repeat(4) { state = LifeProgressEngine.settle(state, event("event$it"), LifeProgressRule(), 300) }
        assertEquals(100, state.current)
        assertEquals(LifeTrackStatus.FINISHED, state.status)
        assertEquals(400L, state.accumulatedMillis)
        assertEquals(10, state.settlements.last().increment)
        assertEquals(state, LifeProgressEngine.settle(state, event("event3"), LifeProgressRule(version = 2, increments = listOf(0, 0, 0, 99, 100)), 500))
    }

    @Test fun cancelledFailedOrUnrevealedEventsNeverAdvance() {
        val track = track()
        for (status in listOf(EventStatus.PLANNED, EventStatus.RUNNING, EventStatus.CANCELLED, EventStatus.FAILED, EventStatus.SKIPPED))
            assertEquals(track, LifeProgressEngine.settle(track, event(status = status), LifeProgressRule(), 300))
        assertEquals(track, LifeProgressEngine.settle(track, event(), LifeProgressRule(), 199))
    }

    @Test fun pauseKeepsHistoryAndDoesNotBackfillProgressAfterResume() {
        val paused = LifeProgressEngine.choose(track(), LifeTrackStatus.PAUSED)
        val settled = LifeProgressEngine.settle(paused, event(), LifeProgressRule(), 300)
        assertEquals(0, settled.current)
        assertEquals(0L, settled.accumulatedMillis)
        val resumed = LifeProgressEngine.choose(settled, LifeTrackStatus.ACTIVE)
        assertEquals(resumed, LifeProgressEngine.settle(resumed, event(), LifeProgressRule(), 400))
    }

    @Test fun newCycleKeepsOldRecordAndUnknownPageTotalsStayUnknown() {
        val old = LifeProgressEngine.settle(track(), event(), LifeProgressRule(), 300)
        assertNull(old.derivedCompletedUnits)
        val next = LifeProgressEngine.newCycle(old, "book-cycle-2")
        assertEquals(0, next.current)
        assertEquals("book", next.previousCycleId)
        assertEquals(2, next.cycle)
        assertEquals(30, old.current)
        assertEquals(90, old.copy(verifiedTotal = 300, sourceUrl = "https://example.invalid/book").derivedCompletedUnits)
        assertNull(LifeActivityTrack("series", "r", LifeTrackKind.SERIES, "集数待核实", unit = LifeProgressUnit.EPISODE).target)
    }

    @Test fun collectionCompletionNeedsNoArtificialPercentageOrDice() {
        val collection = LifeActivityTrack("exhibition", "r", LifeTrackKind.COLLECTION, "模拟到访记录",
            unit = LifeProgressUnit.COMPLETION, status = LifeTrackStatus.ACTIVE)
        val completed = LifeProgressEngine.settle(collection, event().copy(outcome = null), LifeProgressRule(), 300)
        assertEquals(1, completed.current)
        assertEquals(LifeTrackStatus.FINISHED, completed.status)
        assertNull(completed.settlements.single().outcome)
    }

    @Test fun tenTemplatesUseConfiguredWeightsOnlyInsideEligiblePool() {
        val defaults = LifeWorkTemplates.defaults
        assertEquals(10, defaults.size)
        assertEquals(100, defaults.sumOf { it.weight })
        val eligible = LifeWorkTemplates.eligible(defaults, "BACKTEST", 60)
        assertTrue(eligible.any { it.id == "W02" })
        assertFalse(eligible.any { it.id == "W01" || it.id == "W04" || it.id == "W06" })
        val total = eligible.sumOf { it.weight }
        val counts = (0 until total).map { LifeWorkTemplates.select(eligible, it.toLong())!!.id }.groupingBy { it }.eachCount()
        eligible.forEach { assertEquals(it.weight, counts[it.id]) }
        assertNull(LifeWorkTemplates.select(emptyList(), 0))
    }
}
