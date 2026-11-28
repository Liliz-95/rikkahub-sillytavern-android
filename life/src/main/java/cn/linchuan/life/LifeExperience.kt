package cn.linchuan.life

import kotlinx.serialization.Serializable

@Serializable
data class LifePreference(val id: String, val description: String, val reason: String,
    val effectiveAt: Long, val version: Long) {
    init { require(id.isNotBlank() && description.length in 1..500 && reason.length in 1..1000 && version > 0) }
}

/** A source is settled once. Explicit reconsiderations have their own source key and no event settlement. */
@Serializable
data class ExperienceRequest(val id: String, val sourceKey: String, val evidence: String,
    val eventIds: List<String> = emptyList(), val createdAt: Long, val reconsideration: Boolean = false,
    val deferred: Boolean = false) {
    init {
        require(id.isNotBlank() && sourceKey.isNotBlank() && evidence.length in 1..30000)
        require(eventIds.distinct().size == eventIds.size && (!reconsideration || eventIds.isEmpty()))
    }
}

@Serializable
data class ExperienceEvaluation(val id: String, val sourceKey: String, val eventIds: List<String>,
    val mood: Int?, val intimacy: Int?, val reason: String, val evaluatedAt: Long, val version: Long)

@Serializable
data class SubjectiveState(val version: Long = 0, val mood: Int? = null, val intimacy: Int? = null,
    val preferences: List<LifePreference> = emptyList(), val evaluations: List<ExperienceEvaluation> = emptyList(),
    val pending: List<ExperienceRequest> = emptyList(), val preferenceHistory: List<LifePreference> = emptyList()) {
    init {
        require(version >= 0 && (mood == null || mood in 0..100) && (intimacy == null || intimacy in 0..100))
        require(preferences.map { it.id }.distinct().size == preferences.size)
        require(evaluations.map { it.sourceKey }.distinct().size == evaluations.size)
        require(pending.map { it.sourceKey }.distinct().size == pending.size)
    }
}

@Serializable
data class ExperienceDecision(val requestId: String, val expectedVersion: Long,
    val mood: Int? = null, val intimacy: Int? = null, val reason: String,
    val preferences: List<PreferenceDecision> = emptyList())

@Serializable
data class PreferenceDecision(val id: String, val description: String, val reason: String)

object LifeExperience {
    fun unevaluated(state: LifeState, now: Long): List<VisibleEvent> {
        val settled = state.subjective.evaluations.flatMap { it.eventIds }.toSet()
        return EventEngine.visibleEvents(state, now).filter {
            it.status == EventStatus.COMPLETED && it.endsAt <= now && it.category == "ACTIVITY" && it.id !in settled &&
                state.events.any { raw -> raw.id == it.id && (raw.important || raw.outcome != null) }
        }.sortedBy { it.endsAt }
    }

    fun enqueue(state: LifeState, request: ExperienceRequest, now: Long): LifeState {
        if (state.subjective.pending.any { it.sourceKey == request.sourceKey } ||
            state.subjective.evaluations.any { it.sourceKey == request.sourceKey }) return state
        val available = unevaluated(state, now).map { it.id }.toSet()
        require(request.eventIds.all { it in available }) { "Only revealed, unsettled events can be evaluated" }
        return state.copy(subjective = state.subjective.copy(pending = state.subjective.pending + request))
    }

    /** Automatic evaluation sees revealed facts only, never the hidden roll or an unrevealed result. */
    fun enqueueEvents(state: LifeState, now: Long, minimum: Int = 3, deferred: Boolean = false): LifeState {
        val pendingIds = state.subjective.pending.flatMap { it.eventIds }.toSet()
        var chars = 0
        val events = unevaluated(state, now).filter { it.id !in pendingIds }.take(10).takeWhile {
            chars += evidence(it).length + 1
            chars <= 30000
        }
        if (events.size < minimum) return state
        val ids = events.map { it.id }
        val key = "events:" + ids.joinToString("|")
        val evidence = events.joinToString("\n", transform = ::evidence)
        return enqueue(state, ExperienceRequest(key, key, evidence, ids, now, deferred = deferred), now)
    }

    private fun evidence(event: VisibleEvent) =
        "${event.id} ${event.title} ${event.startsAt}-${event.endsAt} ${event.revealedDescription.orEmpty()} ${event.revealedSummary.orEmpty()}"

    /** Called in the same Room transaction as the model run and event changes. Failures settle nothing. */
    fun apply(state: LifeState, decision: ExperienceDecision, now: Long): LifeState {
        val subjective = state.subjective
        require(decision.expectedVersion == subjective.version) { "Subjective state changed during evaluation" }
        val request = subjective.pending.find { it.id == decision.requestId } ?: error("Unknown evaluation request")
        require(subjective.evaluations.none { it.sourceKey == request.sourceKey })
        require(decision.mood == null || decision.mood in 0..100)
        require(decision.intimacy == null || decision.intimacy in 0..100)
        require(decision.reason.length in 1..2000 && decision.preferences.size <= 16)
        require(decision.preferences.map { it.id }.distinct().size == decision.preferences.size)
        val settled = subjective.evaluations.flatMap { it.eventIds }.toSet()
        require(request.eventIds.none { it in settled }) { "An event cannot be settled twice" }
        val revealed = unevaluated(state, now).map { it.id }.toSet()
        require(request.eventIds.all { it in revealed })
        val version = subjective.version + 1
        val replacements = decision.preferences.map { LifePreference(it.id, it.description, it.reason, now, version) }
        val evaluation = ExperienceEvaluation(request.id, request.sourceKey, request.eventIds, decision.mood,
            decision.intimacy, decision.reason, now, version)
        return state.copy(subjective = subjective.copy(version = version, mood = decision.mood ?: subjective.mood,
            intimacy = decision.intimacy ?: subjective.intimacy,
            preferences = subjective.preferences.filter { old -> replacements.none { it.id == old.id } } + replacements,
            preferenceHistory = subjective.preferenceHistory + replacements,
            evaluations = subjective.evaluations + evaluation,
            pending = subjective.pending.filterNot { it.id == request.id }))
    }

    fun context(state: LifeState): String = buildString {
        append("主观状态版本=${state.subjective.version}；心情=${state.subjective.mood ?: "未设定"}；亲密度=${state.subjective.intimacy ?: "未设定"}\n")
        append("这些值由你主观评价，不按事件好坏机械增减，不因用户离线、拒绝或不回复而惩罚。\n")
        state.subjective.preferences.forEach { append("偏好${it.id} v${it.version}（${it.effectiveAt}）：${it.description}；原因：${it.reason}\n") }
        state.subjective.pending.firstOrNull()?.let {
            append("待评价requestId=${it.id}；以下仅为已揭晓经历或用户明确选定片段：\n${it.evidence}\n")
        }
    }
}
