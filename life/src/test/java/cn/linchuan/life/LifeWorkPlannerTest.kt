package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class LifeWorkPlannerTest {
    private fun life() = LifeState("r", enabled = true, configuration = LifeConfiguration(zoneId = "Asia/Shanghai"))
    private fun world() = LifeWorldSave(LifeWorldMeta("r", linchuanPreset = true), LifeEconomy("r"))
    @Test fun nativePlanIsReproducibleBoundedAndDoesNotOverwriteCommitments() {
        val now = Instant.parse("2026-11-30T00:00:00Z").toEpochMilli()
        val hard = LifeEvent("hard", "r", "既有承诺", now + 3 * 3600000, now + 4 * 3600000)
        val state = life().copy(events = listOf(hard))
        val plan = LifeWorkPlanner.prepare(state, world(), now, 123)
        assertEquals(plan, LifeWorkPlanner.prepare(state, world(), now, 123))
        assertTrue(plan.events.all { it.startsAt >= now + 60000 && (it.endsAt <= hard.startsAt || it.startsAt >= hard.endsAt) })
        assertTrue(plan.events.all { it.outcome != null })
        assertTrue(plan.events.filter { it.workTemplateId?.startsWith("W") == true }.sumOf { (it.endsAt - it.startsAt) / 60000 } <= 180)
        assertTrue(plan.events.none { it.workTemplateId in setOf("W01", "W02", "W04", "W06") })
    }
    @Test fun weekendHasNoAutomaticWorkAndWeekPlanDoesNotDrawFutureResults() {
        val sunday = Instant.parse("2026-11-29T00:00:00Z").toEpochMilli()
        assertTrue(LifeWorkPlanner.prepare(life(), world(), sunday, 123).events.isEmpty())
        val week = LifeWorkPlanner.prepare(life(), world(), sunday, 123, week = true)
        assertTrue(week.events.isNotEmpty())
        assertTrue(week.events.all { it.outcome == null && it.descriptionSafeForMain })
        assertTrue(week.bindings.isEmpty())
    }
}
