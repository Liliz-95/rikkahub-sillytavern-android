package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifeProjectTest {
    private fun event(id: String) = LifeEvent(id, "r", "模拟项目工作", 100, 200, status = EventStatus.COMPLETED,
        outcome = HiddenOutcome(42, OutcomeLevel.GOOD, "已发生的工作记录", 0))
    private val finish = LifeProgressRule(increments = listOf(0, 5, 10, 100, 100))

    @Test fun ordinaryStageUnlocksNextWithoutStartingItOrRepeatingSettlement() {
        val initial = LifeProjectEngine.startCurrent(LifeProjectEngine.create("p", "r", "模拟策略", LifeProjectKind.QUANT))
        val next = LifeProjectEngine.settle(initial, event("research"), finish, 300)
        assertEquals(1, next.currentStage)
        assertTrue(next.stages.first().completed)
        assertTrue(next.stages[1].unlocked)
        assertEquals(LifeTrackStatus.WANTED, next.stages[1].track.status)
        assertEquals(next, LifeProjectEngine.settle(next, event("research"), finish, 400))
    }

    @Test fun riskPaperAndReviewCannotBeSkippedByOrdinaryGoodRoll() {
        var project = LifeProjectEngine.startCurrent(LifeProjectEngine.create("p", "r", "模拟策略", LifeProjectKind.QUANT))
        for (index in 0..2) {
            project = LifeProjectEngine.settle(project, event("stage$index"), finish, 300)
            project = LifeProjectEngine.startCurrent(project)
        }
        assertEquals("RISK", project.stages[project.currentStage].id)
        val waiting = LifeProjectEngine.settle(project, event("risk-work"), finish, 300)
        assertEquals(3, waiting.currentStage)
        assertEquals(LifeTrackStatus.FINISHED, waiting.stages[3].track.status)
        assertFalse(waiting.stages[4].unlocked)
        val failed = LifeProjectEngine.verify(waiting, event("risk-check-failed"), "RISK", false, 1, 300)
        assertEquals(3, failed.currentStage)
        val passed = LifeProjectEngine.verify(failed, event("risk-check-passed"), "RISK", true, 1, 300)
        assertEquals(4, passed.currentStage)
        assertEquals(LifeTrackStatus.WANTED, passed.stages[4].track.status)
        assertEquals(passed, LifeProjectEngine.verify(passed, event("risk-check-passed"), "RISK", true, 1, 400))
        assertEquals(2, passed.gates.size)
    }

    @Test fun explicitReworkCreatesNewCycleAndKeepsConfirmedHistory() {
        var project = LifeProjectEngine.startCurrent(LifeProjectEngine.create("p", "r", "模拟基础设施", LifeProjectKind.INFRASTRUCTURE))
        repeat(3) { index ->
            project = LifeProjectEngine.settle(project, event("phase$index"), finish, 300)
            project = LifeProjectEngine.startCurrent(project)
        }
        val waiting = LifeProjectEngine.settle(project, event("testing"), finish, 300)
        val reworked = LifeProjectEngine.reworkCurrent(waiting, "test-cycle2")
        assertEquals(100, reworked.archivedCycles.single().current)
        assertEquals(0, reworked.stages[3].track.current)
        assertEquals(2, reworked.stages[3].track.cycle)
        assertEquals(reworked, LifeProjectEngine.settle(reworked, event("testing"), finish, 400))
    }

    @Test fun pausedProjectDoesNotAccumulateDeferredWorkAfterResume() {
        val active = LifeProjectEngine.startCurrent(LifeProjectEngine.create("p", "r", "模拟策略", LifeProjectKind.QUANT))
        val paused = LifeProjectEngine.pause(active)
        val settled = LifeProjectEngine.settle(paused, event("paused-work"), finish, 300)
        assertEquals(0, settled.stages.first().track.current)
        val resumed = LifeProjectEngine.startCurrent(settled)
        assertEquals(resumed, LifeProjectEngine.settle(resumed, event("paused-work"), finish, 400))
    }
}
