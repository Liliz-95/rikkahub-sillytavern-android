package cn.linchuan.life

import kotlinx.serialization.Serializable

@Serializable
enum class EventStatus { PLANNED, RUNNING, COMPLETED, CANCELLED, SKIPPED, FAILED }

@Serializable
enum class OutcomeLevel { VERY_BAD, BAD, NEUTRAL, GOOD, VERY_GOOD }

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
    val placeId: String? = null
) {
    init {
        require(id.isNotBlank() && roleId.isNotBlank())
        require(endsAt > startsAt)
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
    val monthlySummary: String = ""
) {
    init {
        require(roleId.isNotBlank() && epoch >= 0 && configVersion >= 0)
        require(events.all { it.roleId == roleId })
        require(events.map { it.id }.distinct().size == events.size)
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
    val placeId: String? = null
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
        return state.copy(events = state.events + event)
    }

    /** Pure deterministic catch-up: no model calls, notifications, random draws or device tools. */
    fun advance(state: LifeState, now: Long): LifeState {
        if (!state.enabled || now <= state.lastAdvancedAt) return state
        return state.copy(
            lastAdvancedAt = now,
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
            placeId = event.placeId
        )
    }
}
