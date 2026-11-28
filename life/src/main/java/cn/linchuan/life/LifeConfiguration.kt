package cn.linchuan.life

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@Serializable
data class LifeConfiguration(
    val mainModelId: String = "",
    val fastModelId: String = "",
    val zoneId: String = ZoneId.systemDefault().id,
    val fastDailyCalls: Int = 3,
    val mainDailyCalls: Int = 3,
    val fastDailyTokens: Int = 24000,
    val mainDailyTokens: Int = 32000,
    val maxContextChars: Int = 8000,
    val maxOutputTokens: Int = 2048
) {
    init {
        ZoneId.of(zoneId)
        require(fastDailyCalls in 0..10 && mainDailyCalls in 0..10)
        require(fastDailyTokens in 0..1000000 && mainDailyTokens in 0..1000000)
        require(maxContextChars in 300..50000 && maxOutputTokens in 1..16384)
    }
}

data class LifeSlot(val mode: LifeMode, val at: Long, val day: String) {
    fun runId(roleId: String, epoch: Long): String = "$roleId:$epoch:${mode.name}:$at"
}

object LifeTaskClock {
    /** Only future slots. Doze/reboot never queues a burst of missed actions. */
    fun next(now: Long, zoneId: String): LifeSlot {
        val zone = ZoneId.of(zoneId)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return (0L..7L).flatMap { offset ->
            val date = today.plusDays(offset)
            buildList {
                fun addSlot(mode: LifeMode, time: String) {
                    val at = date.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()
                    if (at > now) add(LifeSlot(mode, at, date.toString()))
                }
                addSlot(LifeMode.FAST_DAY, "05:45")
                addSlot(LifeMode.MAIN_ACTION, "10:00")
                addSlot(LifeMode.MAIN_ACTION, "17:00")
                if (date.dayOfWeek.value == 7) addSlot(LifeMode.FAST_WEEK, "19:00")
                if (date.dayOfMonth == date.lengthOfMonth()) addSlot(LifeMode.FAST_MONTH, "20:00")
            }
        }.minBy { it.at }
    }

    fun configure(state: LifeState, configuration: LifeConfiguration): LifeState =
        if (configuration == state.configuration) state else state.copy(configuration = configuration,
            configVersion = state.configVersion + 1, epoch = state.epoch + 1)
}
