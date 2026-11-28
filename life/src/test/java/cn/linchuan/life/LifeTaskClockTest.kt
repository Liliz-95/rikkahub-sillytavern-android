package cn.linchuan.life

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class LifeTaskClockTest {
    @Test fun onlyNextFutureSlotAfterDelayAndAcrossMidnight() {
        val now = Instant.parse("2026-11-28T10:00:00Z").toEpochMilli()
        val slot = LifeTaskClock.next(now, "Asia/Shanghai")
        assertEquals(LifeMode.FAST_DAY, slot.mode)
        assertEquals("2026-11-29", slot.day)
        assertTrue(slot.at > now)
    }
    @Test fun configureInvalidatesInFlightEpochWithoutDeletingEvents() {
        val state = LifeState("a", enabled = true)
        val changed = LifeTaskClock.configure(state, state.configuration.copy(fastDailyTokens = 5000))
        assertEquals(state.epoch + 1, changed.epoch)
        assertEquals(state.configVersion + 1, changed.configVersion)
        assertEquals(state.events, changed.events)
        assertEquals(changed, LifeTaskClock.configure(changed, changed.configuration))
    }
    @Test fun daylightSavingAndMonthlyBoundaryUseRoleZone() {
        val now = Instant.parse("2026-03-08T06:30:00Z").toEpochMilli()
        val next = LifeTaskClock.next(now, "America/New_York")
        assertEquals(Instant.parse("2026-03-08T09:45:00Z").toEpochMilli(), next.at)
        val monthEnd = Instant.parse("2026-11-30T11:59:00Z").toEpochMilli()
        assertEquals(LifeMode.FAST_MONTH, LifeTaskClock.next(monthEnd, "Asia/Shanghai").mode)
    }
    @Test fun dailyFreeWindowsReplaceFallbackActionsAndBusyDayDoesNotWakeMain() {
        val now = Instant.parse("2026-11-28T00:00:00Z").toEpochMilli()
        val configuration = LifeConfiguration(zoneId = "Asia/Shanghai")
        val busy = LifeState("a", enabled = true, configuration = configuration, lastPlannedDay = "2026-11-28")
        assertEquals(LifeMode.FAST_DAY, LifeTaskClock.nextModelSlot(busy, now).mode)
        val at = Instant.parse("2026-11-28T01:00:00Z").toEpochMilli()
        val free = busy.copy(events = listOf(LifeEvent("free", "a", "自由窗口", at, at + 1800000, category = "FREE_WINDOW")))
        val slot = LifeTaskClock.nextModelSlot(free, now)
        assertEquals(LifeMode.MAIN_ACTION, slot.mode)
        assertEquals(at, slot.at)
    }
}
