package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class StateSnapshotBuilderTest {
    @Test fun boundedAndNoFutureResultsOrDisabledDisclosure() {
        val event = LifeEvent("future", "a", "明日会议", 1000, 2000,
            outcome = HiddenOutcome(99, OutcomeLevel.VERY_GOOD, "SECRET_FUTURE_RESULT", 0))
        val state = LifeState("a", enabled = true, events = listOf(event))
        val summary = StateSnapshotBuilder.build(state, 0)
        assertTrue(summary.contains("明日会议"))
        assertFalse(summary.contains("SECRET_FUTURE_RESULT"))
        assertTrue(summary.length <= 300)
        assertEquals("", StateSnapshotBuilder.build(state.copy(enabled = false), 0))
    }
}
