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
    val maxOutputTokens: Int = 2048,
    val outcomeWeights: OutcomeWeights = OutcomeWeights(),
    val places: List<VerifiedPlace> = emptyList(),
    val mapCity: String = "",
    val worldSummary: String = "",
    val dailySimulationAt: String = "05:45",
    val actionTimes: List<String> = listOf("10:00", "17:00"),
    val weeklySimulationAt: String = "19:00",
    val monthlySimulationAt: String = "20:00",
    val reflectMergeMinutes: Int = 45,
    val sharedBackgroundEnabled: Boolean = false,
    val sharedBackgroundScope: String = "",
    val sharedBackgroundCoLocated: Boolean = false,
    val voiceEnabled: Boolean = false,
    val voiceProviderId: String = "",
    val voiceDailyCharacters: Int = 2000,
    val worldVersion: Long = 0,
    val mainReasoningLevel: String = "AUTO",
    val fastReasoningLevel: String = "AUTO",
    val media: LifeMediaConfiguration = LifeMediaConfiguration()
) {
    init {
        ZoneId.of(zoneId)
        require(fastDailyCalls in 0..10 && mainDailyCalls in 0..10)
        require(fastDailyTokens in 0..1000000 && mainDailyTokens in 0..1000000)
        require(maxContextChars in 300..50000 && maxOutputTokens in 1..16384)
        require(worldSummary.length <= 2000 && actionTimes.size <= 3)
        require(reflectMergeMinutes in 0..180)
        require(sharedBackgroundScope.length <= 2000 && (!sharedBackgroundEnabled || sharedBackgroundScope.isNotBlank()))
        require(voiceDailyCharacters in 0..100000 && (!voiceEnabled || voiceProviderId.isNotBlank()))
        require(worldVersion >= 0)
        val reasoning = setOf("AUTO", "OFF", "LOW", "MEDIUM", "HIGH", "XHIGH", "MAX")
        require(mainReasoningLevel in reasoning && fastReasoningLevel in reasoning)
        val times = listOf(dailySimulationAt, weeklySimulationAt, monthlySimulationAt) + actionTimes
        times.forEach { LocalTime.parse(it) }
        require(times.map { LocalTime.parse(it) }.distinct().size == times.size)
    }
}

@Serializable
data class VerifiedPlace(val id: String, val name: String, val address: String,
    val longitude: Double, val latitude: Double) {
    init {
        require(id.isNotBlank() && name.isNotBlank())
        require(longitude.isFinite() && latitude.isFinite() && longitude in -180.0..180.0 && latitude in -90.0..90.0)
    }
}

data class LifeSlot(val mode: LifeMode, val at: Long, val day: String) {
    fun runId(roleId: String, epoch: Long): String = "$roleId:$epoch:${mode.name}:$at"
}

object LifeTaskClock {
    fun mergeReflection(state: LifeState, now: Long): Boolean = nextAction(state, now)?.let {
        it - now <= state.configuration.reflectMergeMinutes * 60000L
    } ?: false
    fun nextAction(state: LifeState, now: Long): Long? {
        val zone = ZoneId.of(state.configuration.zoneId)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val dynamic = state.events.filter { it.category == "FREE_WINDOW" && it.status == EventStatus.PLANNED && it.startsAt > now }
            .minOfOrNull { it.startsAt }
        val defaults = (0L..7L).flatMap { offset ->
            val date = today.plusDays(offset)
            if (state.lastPlannedDay == date.toString()) emptyList() else state.configuration.actionTimes.map {
                date.atTime(LocalTime.parse(it)).atZone(zone).toInstant().toEpochMilli()
            }
        }.filter { it > now }.minOrNull()
        return listOfNotNull(dynamic, defaults).minOrNull()
    }
    fun nextModelSlot(state: LifeState, now: Long): LifeSlot {
        val zone = ZoneId.of(state.configuration.zoneId)
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString()
        val configuration = if (state.lastPlannedDay == day) state.configuration.copy(actionTimes = emptyList()) else state.configuration
        val regular = next(now, configuration)
        val dynamic = state.events.filter { it.category == "FREE_WINDOW" && it.status == EventStatus.PLANNED &&
            it.startsAt > now && Instant.ofEpochMilli(it.startsAt).atZone(zone).toLocalDate().toString() == day }
            .minByOrNull { it.startsAt }?.let { LifeSlot(LifeMode.MAIN_ACTION, it.startsAt, day) }
        return if (dynamic != null && dynamic.at < regular.at) dynamic else regular
    }
    /** Only future slots. Doze/reboot never queues a burst of missed actions. */
    fun next(now: Long, zoneId: String): LifeSlot {
        return next(now, LifeConfiguration(zoneId = zoneId))
    }
    fun next(now: Long, configuration: LifeConfiguration): LifeSlot {
        val zone = ZoneId.of(configuration.zoneId)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return (0L..7L).flatMap { offset ->
            val date = today.plusDays(offset)
            buildList {
                fun addSlot(mode: LifeMode, time: String) {
                    val at = date.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()
                    if (at > now) add(LifeSlot(mode, at, date.toString()))
                }
                addSlot(LifeMode.FAST_DAY, configuration.dailySimulationAt)
                configuration.actionTimes.forEach { addSlot(LifeMode.MAIN_ACTION, it) }
                if (date.dayOfWeek.value == 7) addSlot(LifeMode.FAST_WEEK, configuration.weeklySimulationAt)
                if (date.dayOfMonth == date.lengthOfMonth()) addSlot(LifeMode.FAST_MONTH, configuration.monthlySimulationAt)
            }
        }.minBy { it.at }
    }

    fun configure(state: LifeState, configuration: LifeConfiguration): LifeState {
        if (configuration == state.configuration) return state
        val revoke = state.configuration.sharedBackgroundEnabled && (!configuration.sharedBackgroundEnabled ||
            configuration.sharedBackgroundScope != state.configuration.sharedBackgroundScope ||
            (state.configuration.sharedBackgroundCoLocated && !configuration.sharedBackgroundCoLocated))
        return state.copy(configuration = configuration, configVersion = state.configVersion + 1, epoch = state.epoch + 1,
            events = if (revoke) state.events.map {
                if (it.sharedBackground && it.status in setOf(EventStatus.PLANNED, EventStatus.RUNNING)) it.copy(status = EventStatus.CANCELLED) else it
            } else state.events)
    }
}
