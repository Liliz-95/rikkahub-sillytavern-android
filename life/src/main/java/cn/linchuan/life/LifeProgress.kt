package cn.linchuan.life

import kotlinx.serialization.Serializable

@Serializable
enum class LifeTrackKind { BOOK, FILM, SERIES, VARIETY, GAME, SKILL, WORK, COLLECTION }
@Serializable
enum class LifeTrackStatus { WANTED, ACTIVE, FINISHED, PAUSED, ABANDONED }
@Serializable
enum class LifeProgressUnit { PERCENT, EPISODE, MILESTONE, COMPLETION }

@Serializable
data class LifeProgressRule(val version: Long = 1, val increments: List<Int> = listOf(0, 5, 15, 30, 45)) {
    init { require(version > 0 && increments.size == 5 && increments.all { it in 0..10000 }) }
    companion object { val WORK = LifeProgressRule(increments = listOf(0, 5, 10, 20, 35)) }
}

@Serializable
data class LifeProgressSettlement(val eventId: String, val ruleVersion: Long, val outcome: OutcomeLevel?,
    val before: Int, val increment: Int, val after: Int, val eventDurationMillis: Long, val settledAt: Long) {
    init { require(before >= 0 && increment >= 0 && after.toLong() == before.toLong() + increment && eventDurationMillis > 0) }
}

@Serializable
data class LifeActivityTrack(val id: String, val roleId: String, val kind: LifeTrackKind, val name: String,
    val creator: String? = null, val sourceUrl: String? = null, val verifiedTotal: Int? = null,
    val unit: LifeProgressUnit = LifeProgressUnit.PERCENT,
    val target: Int? = when (unit) { LifeProgressUnit.PERCENT -> 100; LifeProgressUnit.COMPLETION -> 1; else -> null }, val current: Int = 0,
    val status: LifeTrackStatus = LifeTrackStatus.WANTED, val cycle: Int = 1, val previousCycleId: String? = null,
    val accumulatedMillis: Long = 0, val settlements: List<LifeProgressSettlement> = emptyList(),
    val review: String = "") {
    init {
        require(id.isNotBlank() && roleId.isNotBlank() && name.length in 1..200)
        require(current >= 0 && (target == null || target > 0 && current <= target) && accumulatedMillis >= 0 && cycle > 0)
        require(unit != LifeProgressUnit.PERCENT || target == 100)
        require(unit != LifeProgressUnit.COMPLETION || target == 1)
        require(verifiedTotal == null || verifiedTotal > 0 && sourceUrl != null)
        require(settlements.map { it.eventId }.distinct().size == settlements.size && review.length <= 2000)
    }
    /** A derived display only; missing source/total never produces a fabricated page or episode count. */
    val derivedCompletedUnits: Int? get() = if (unit == LifeProgressUnit.PERCENT && verifiedTotal != null)
        (current.toLong() * verifiedTotal / 100).toInt() else null
}

object LifeProgressEngine {
    fun choose(track: LifeActivityTrack, status: LifeTrackStatus): LifeActivityTrack {
        if (track.status == status) return track
        require(status != LifeTrackStatus.FINISHED) { "Completion is settled by native progress" }
        require(track.status != LifeTrackStatus.FINISHED || status == LifeTrackStatus.FINISHED) { "Use a new cycle instead of rewriting completed history" }
        return track.copy(status = status)
    }

    /** The rule is the immutable snapshot captured when planning this event, not today's edited defaults. */
    fun settle(track: LifeActivityTrack, event: LifeEvent, rule: LifeProgressRule, now: Long): LifeActivityTrack {
        require(track.roleId == event.roleId)
        if (track.settlements.any { it.eventId == event.id }) return track
        if (event.status != EventStatus.COMPLETED || event.endsAt > now) return track
        val outcome = event.outcome?.level
        if (outcome == null && track.unit != LifeProgressUnit.COMPLETION) return track
        val before = track.current
        val allowed = if (track.status == LifeTrackStatus.ACTIVE)
            (if (track.unit == LifeProgressUnit.COMPLETION) 1 else rule.increments[outcome!!.ordinal]) else 0
        val after = minOf(before.toLong() + allowed, track.target?.toLong() ?: Int.MAX_VALUE.toLong()).toInt()
        val duration = Math.subtractExact(event.endsAt, event.startsAt)
        val settlement = LifeProgressSettlement(event.id, rule.version, outcome, before, after - before, after, duration, event.endsAt)
        return track.copy(current = after,
            accumulatedMillis = if (track.status == LifeTrackStatus.ACTIVE) Math.addExact(track.accumulatedMillis, duration) else track.accumulatedMillis,
            status = if (track.target != null && after == track.target) LifeTrackStatus.FINISHED else track.status,
            settlements = track.settlements + settlement)
    }

    fun newCycle(track: LifeActivityTrack, id: String): LifeActivityTrack {
        require(id.isNotBlank() && id != track.id)
        return track.copy(id = id, current = 0, accumulatedMillis = 0, settlements = emptyList(), review = "",
            cycle = Math.addExact(track.cycle, 1), previousCycleId = track.id, status = LifeTrackStatus.WANTED)
    }
}

@Serializable
data class LifeWorkTemplate(val id: String, val name: String, val weight: Int, val minMinutes: Int,
    val maxMinutes: Int, val eligibleStages: Set<String> = emptySet(), val recurring: Boolean = false) {
    init { require(id.isNotBlank() && name.isNotBlank() && weight >= 0 && minMinutes > 0 && maxMinutes >= minMinutes) }
}

object LifeWorkTemplates {
    val defaults = listOf(
        LifeWorkTemplate("W01", "策略研究与算法设计", 22, 60, 120, setOf("RESEARCH", "DESIGN")),
        LifeWorkTemplate("W02", "模型回测与参数优化", 15, 60, 120, setOf("BACKTEST")),
        LifeWorkTemplate("W03", "市场分析与交易监控", 13, 30, 90),
        LifeWorkTemplate("W04", "技术架构与系统研发", 12, 60, 120, setOf("REQUIREMENTS", "IMPLEMENTATION", "DESIGN", "TEST", "ACCEPTANCE")),
        LifeWorkTemplate("W05", "团队会议与技术指导", 10, 30, 60),
        LifeWorkTemplate("W06", "风险评估与组合审查", 8, 30, 90, setOf("RISK", "PAPER", "REVIEW")),
        LifeWorkTemplate("W07", "阅读研报与技术资料", 7, 30, 90),
        LifeWorkTemplate("W08", "合伙人经营会议", 5, 45, 90),
        LifeWorkTemplate("W09", "投资人沟通与业绩汇报", 5, 30, 90),
        LifeWorkTemplate("W10", "招聘、行政与其他事务", 3, 30, 60))

    fun eligible(templates: List<LifeWorkTemplate>, stage: String?, freeMinutes: Int): List<LifeWorkTemplate> =
        templates.filter { !it.recurring && it.weight > 0 && it.minMinutes <= freeMinutes &&
            (it.eligibleStages.isEmpty() || stage != null && stage in it.eligibleStages) }

    /** The caller draws once from the normalized legal pool and persists that draw with the event. */
    fun select(eligible: List<LifeWorkTemplate>, draw: Long): LifeWorkTemplate? {
        val total = eligible.sumOf { it.weight.toLong() }
        if (total == 0L) return null
        require(eligible.none { it.recurring || it.weight <= 0 } && draw in 0 until total)
        var bound = 0L
        return eligible.first { bound += it.weight; draw < bound }
    }
}
