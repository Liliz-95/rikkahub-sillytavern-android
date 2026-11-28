package cn.linchuan.life

import kotlinx.serialization.Serializable

@Serializable
enum class EventStatus { PLANNED, RUNNING, COMPLETED, CANCELLED, SKIPPED, FAILED }

@Serializable
enum class OutcomeLevel { VERY_BAD, BAD, NEUTRAL, GOOD, VERY_GOOD }

@Serializable
enum class LifeActivityType(val neutralTitle: String) {
    WORK("工作安排"), MEETING("会议"), MEAL("用餐"), SLEEP("休息"), EXERCISE("运动"),
    TRAVEL("出行"), LEISURE("兴趣活动"), SOCIAL("社交安排"), ERRAND("日常事务"), OTHER("生活活动")
}

/** Configuration is captured when a result is drawn, never reapplied to an existing event. */
@Serializable
data class OutcomeWeights(val weights: List<Int> = listOf(3, 12, 25, 55, 5)) {
    init {
        require(weights.size == OutcomeLevel.entries.size)
        require(weights.all { it in 0..100 } && weights.sum() == 100)
    }

    fun levelFor(roll: Int): OutcomeLevel {
        require(roll in 1..100)
        var cumulative = 0
        return OutcomeLevel.entries.first { level ->
            cumulative += weights[level.ordinal]
            roll <= cumulative
        }
    }
}

@Serializable
data class HiddenOutcome(
    val roll: Int,
    val level: OutcomeLevel,
    val summary: String,
    val configVersion: Long
) {
    init {
        require(roll in 1..100 && configVersion >= 0)
    }
}

@Serializable
data class LifeEvent(
    val id: String,
    val roleId: String,
    val title: String,
    val startsAt: Long,
    val endsAt: Long,
    val status: EventStatus = EventStatus.PLANNED,
    val outcome: HiddenOutcome? = null,
    val placeId: String? = null,
    val category: String = "ACTIVITY",
    val privateDescription: String = "",
    val opportunityId: String? = null,
    val descriptionSafeForMain: Boolean = false,
    val important: Boolean = false,
    val sharedBackground: Boolean = false,
    val parentEventId: String? = null,
    val chainId: String? = null,
    val projectId: String? = null, val workTemplateId: String? = null,
    val projectStageId: String? = null, val projectTrackId: String? = null,
    val photoCategory: String = "NONE"
) {
    init {
        require(id.isNotBlank() && roleId.isNotBlank())
        require(endsAt > startsAt)
        require(category in setOf("ACTIVITY", "FREE_WINDOW", "COMMUTE"))
        require(category != "FREE_WINDOW" || outcome == null)
        require(privateDescription.length <= 2000)
    }
}

@Serializable
data class LifeOpportunity(val id: String, val summary: String, val availableFrom: Long, val expiresAt: Long,
    val sourceRunId: String, val status: String = "OPEN") {
    init {
        require(id.isNotBlank() && sourceRunId.isNotBlank() && summary.length in 1..500)
        require(expiresAt > availableFrom && status in setOf("OPEN", "ACCEPTED", "EXPIRED"))
    }
}

/** Persist this private state atomically. Never send it to a model, log or search index. */
@Serializable
data class LifeState(
    val roleId: String,
    val enabled: Boolean = false,
    val epoch: Long = 0,
    val configVersion: Long = 0,
    val lastAdvancedAt: Long = Long.MIN_VALUE,
    val events: List<LifeEvent> = emptyList(),
    val configuration: LifeConfiguration = LifeConfiguration(),
    val monthlySummary: String = "",
    val lastPlannedDay: String = "",
    val opportunities: List<LifeOpportunity> = emptyList(),
    val subjective: SubjectiveState = SubjectiveState(),
    val joint: JointState = JointState(),
    val nextWorldBoundary: Long? = null
) {
    init {
        require(roleId.isNotBlank() && epoch >= 0 && configVersion >= 0)
        require(events.all { it.roleId == roleId })
        require(events.map { it.id }.distinct().size == events.size)
        require(opportunities.map { it.id }.distinct().size == opportunities.size)
    }
}

/** The only event shape intended for foreground and MAIN model context. No roll or future result. */
@Serializable
data class VisibleEvent(
    val id: String,
    val title: String,
    val startsAt: Long,
    val endsAt: Long,
    val status: EventStatus,
    val revealedSummary: String? = null,
    val placeId: String? = null,
    val category: String = "ACTIVITY",
    val revealedDescription: String? = null
)

object EventEngine {
    /** Disabling invalidates in-flight work while retaining the user's stored history. */
    fun setEnabled(state: LifeState, enabled: Boolean): LifeState =
        if (state.enabled == enabled) state else state.copy(enabled = enabled, epoch = state.epoch + 1)

    fun clear(state: LifeState): LifeState = state.copy(
        enabled = false,
        epoch = state.epoch + 1,
        events = emptyList(),
        monthlySummary = "",
        lastPlannedDay = "",
        opportunities = emptyList(),
        subjective = SubjectiveState(),
        joint = JointState(),
        nextWorldBoundary = null,
        lastAdvancedAt = Long.MIN_VALUE
    )

    /** A repeated callback is a no-op; a conflicting ID is rejected rather than overwriting facts. */
    fun acceptPlannedEvent(
        state: LifeState,
        expectedEpoch: Long,
        expectedConfigVersion: Long,
        event: LifeEvent
    ): LifeState {
        if (!state.enabled || state.epoch != expectedEpoch || state.configVersion != expectedConfigVersion) return state
        require(event.roleId == state.roleId && event.status == EventStatus.PLANNED)
        require(event.outcome == null || event.outcome.configVersion == state.configVersion)
        val existing = state.events.find { it.id == event.id }
        if (existing != null) {
            if (existing.status == EventStatus.PLANNED && existing.outcome == null && event.outcome != null &&
                existing.startsAt >= state.lastAdvancedAt && existing.copy(outcome = event.outcome) == event) {
                return state.copy(events = state.events.map { if (it.id == event.id) event else it })
            }
            // Lifecycle changes do not make a retry a new event or a new roll.
            require(existing.copy(status = EventStatus.PLANNED) == event) { "Conflicting event ID" }
            return state
        }
        require(event.startsAt >= state.lastAdvancedAt) { "Cannot backfill unconfirmed history" }
        require(state.events.none { existingEvent ->
            (existingEvent.category != "FREE_WINDOW" || event.category == "FREE_WINDOW") &&
                existingEvent.status in setOf(EventStatus.PLANNED, EventStatus.RUNNING, EventStatus.COMPLETED) &&
                event.startsAt < existingEvent.endsAt && event.endsAt > existingEvent.startsAt
        }) { "Conflicting committed schedule" }
        return state.copy(events = state.events + event)
    }

    /** Pure deterministic catch-up: no model calls, notifications, random draws or device tools. */
    fun advance(state: LifeState, now: Long): LifeState {
        if (!state.enabled || now <= state.lastAdvancedAt) return state
        return state.copy(
            lastAdvancedAt = now,
            opportunities = state.opportunities.map {
                if (it.status == "OPEN" && now >= it.expiresAt) it.copy(status = "EXPIRED") else it
            },
            events = state.events.map { event ->
                if (event.status != EventStatus.PLANNED && event.status != EventStatus.RUNNING) event else event.copy(
                    status = when {
                        now >= event.endsAt -> EventStatus.COMPLETED
                        now >= event.startsAt -> EventStatus.RUNNING
                        else -> EventStatus.PLANNED
                    }
                )
            }
        )
    }

    fun cancel(state: LifeState, eventId: String): LifeState = state.copy(events = state.events.map { event ->
        if (event.id != eventId) event else {
            require(event.status == EventStatus.PLANNED || event.status == EventStatus.RUNNING ||
                event.status == EventStatus.CANCELLED)
            event.copy(status = EventStatus.CANCELLED)
        }
    })

    /** Rescheduling preserves the original draw and moves its reveal boundary with the event. */
    fun reschedule(state: LifeState, eventId: String, startsAt: Long, endsAt: Long): LifeState {
        require(endsAt > startsAt && startsAt >= state.lastAdvancedAt)
        val target = state.events.first { it.id == eventId }
        require(state.events.none { existing ->
            existing.id != eventId && (existing.category != "FREE_WINDOW" || target.category == "FREE_WINDOW") &&
                existing.status in setOf(EventStatus.PLANNED, EventStatus.RUNNING, EventStatus.COMPLETED) &&
                startsAt < existing.endsAt && endsAt > existing.startsAt
        }) { "Reschedule conflicts with a committed event" }
        return state.copy(events = state.events.map { event ->
            if (event.id != eventId) event else {
                require(event.status == EventStatus.PLANNED)
                event.copy(startsAt = startsAt, endsAt = endsAt)
            }
        })
    }

    fun visibleEvents(state: LifeState, now: Long): List<VisibleEvent> = state.events.map { event ->
        VisibleEvent(
            id = event.id,
            title = event.title,
            startsAt = event.startsAt,
            endsAt = event.endsAt,
            status = event.status,
            revealedSummary = event.outcome?.summary?.takeIf {
                event.status == EventStatus.COMPLETED && now >= event.endsAt
            },
            placeId = event.placeId,
            category = event.category,
            revealedDescription = event.privateDescription.takeIf {
                (event.descriptionSafeForMain || (event.status == EventStatus.COMPLETED && now >= event.endsAt)) && it.isNotBlank()
            }
        )
    }
}
