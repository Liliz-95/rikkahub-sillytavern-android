package cn.linchuan.life

import kotlinx.serialization.Serializable

@Serializable
enum class LifeProjectKind { QUANT, INFRASTRUCTURE }
@Serializable
enum class LifeProjectStatus { WANTED, ACTIVE, PAUSED, ABANDONED, COMPLETED }
@Serializable
data class LifeProjectStage(val id: String, val name: String, val track: LifeActivityTrack,
    val requiresGate: Boolean = false, val unlocked: Boolean = false, val gateEventId: String? = null,
    val completed: Boolean = false)
@Serializable
data class LifeProjectGate(val eventId: String, val stageId: String, val passed: Boolean, val ruleVersion: Long, val at: Long)
@Serializable
data class LifeProject(val id: String, val roleId: String, val name: String, val kind: LifeProjectKind,
    val status: LifeProjectStatus = LifeProjectStatus.WANTED, val stages: List<LifeProjectStage>,
    val currentStage: Int = 0, val gates: List<LifeProjectGate> = emptyList(),
    val archivedCycles: List<LifeActivityTrack> = emptyList()) {
    init {
        require(id.isNotBlank() && roleId.isNotBlank() && name.length in 1..200 && stages.isNotEmpty() && currentStage in stages.indices)
        require(stages.map { it.id }.distinct().size == stages.size && stages.all { it.track.roleId == roleId })
        require(stages.all { it.track.kind == LifeTrackKind.WORK } && stages.map { it.track.id }.distinct().size == stages.size)
        require(gates.map { it.eventId }.distinct().size == gates.size)
    }
}

/** Project stages use the SAME progress reducer as books, games and skills. */
object LifeProjectEngine {
    fun create(id: String, roleId: String, name: String, kind: LifeProjectKind): LifeProject {
        val definitions = if (kind == LifeProjectKind.QUANT) listOf(
            "RESEARCH" to "研究立项", "DESIGN" to "模型设计", "BACKTEST" to "历史回测", "RISK" to "风险验证",
            "PAPER" to "模拟盘测试", "REVIEW" to "上线审核", "RUN" to "正式运行/监控") else listOf(
            "REQUIREMENTS" to "需求", "DESIGN" to "设计", "IMPLEMENTATION" to "实现", "TEST" to "测试", "ACCEPTANCE" to "验收")
        return LifeProject(id, roleId, name, kind, stages = definitions.mapIndexed { index, (stageId, title) ->
            LifeProjectStage(stageId, title, LifeActivityTrack("$id:$stageId:cycle1", roleId, LifeTrackKind.WORK, "$name · $title"),
                requiresGate = stageId in setOf("RISK", "PAPER", "REVIEW", "TEST", "ACCEPTANCE"), unlocked = index == 0)
        })
    }

    fun startCurrent(project: LifeProject): LifeProject {
        require(project.status !in setOf(LifeProjectStatus.ABANDONED, LifeProjectStatus.COMPLETED))
        val stage = project.stages[project.currentStage]
        require(stage.unlocked && !stage.completed && stage.track.status != LifeTrackStatus.FINISHED)
        return project.copy(status = LifeProjectStatus.ACTIVE, stages = project.stages.mapIndexed { index, current ->
            if (index == project.currentStage) current.copy(track = LifeProgressEngine.choose(current.track, LifeTrackStatus.ACTIVE)) else current
        })
    }

    fun settle(project: LifeProject, event: LifeEvent, snapshot: LifeProgressRule, now: Long): LifeProject {
        if (project.status == LifeProjectStatus.COMPLETED || project.stages.any { it.track.settlements.any { it.eventId == event.id } } ||
            project.archivedCycles.any { it.settlements.any { it.eventId == event.id } }) return project
        val stage = project.stages[project.currentStage]
        require(stage.unlocked && !stage.completed)
        val track = LifeProgressEngine.settle(stage.track, event, snapshot, now)
        val updated = project.copy(stages = project.stages.mapIndexed { index, current ->
            if (index == project.currentStage) current.copy(track = track) else current
        })
        return if (project.status == LifeProjectStatus.ACTIVE) unlock(updated) else updated
    }

    /** passed comes from native verification rules for a dedicated completed review event, never a model balance/progress setter. */
    fun verify(project: LifeProject, event: LifeEvent, stageId: String, passed: Boolean, ruleVersion: Long, now: Long): LifeProject {
        require(event.roleId == project.roleId && event.status == EventStatus.COMPLETED && event.endsAt <= now && ruleVersion > 0)
        val existing = project.gates.find { it.eventId == event.id }
        if (existing != null) {
            require(existing.stageId == stageId && existing.passed == passed && existing.ruleVersion == ruleVersion)
            return project
        }
        val stage = project.stages[project.currentStage]
        require(project.status == LifeProjectStatus.ACTIVE && stage.id == stageId && stage.requiresGate &&
            stage.track.status == LifeTrackStatus.FINISHED && stage.track.settlements.none { it.eventId == event.id })
        val gate = LifeProjectGate(event.id, stageId, passed, ruleVersion, event.endsAt)
        return unlock(project.copy(gates = project.gates + gate, stages = project.stages.mapIndexed { index, current ->
            if (index == project.currentStage && passed) current.copy(gateEventId = event.id) else current
        }))
    }

    private fun unlock(project: LifeProject): LifeProject {
        val stage = project.stages[project.currentStage]
        if (stage.track.status != LifeTrackStatus.FINISHED || stage.requiresGate && stage.gateEventId == null) return project
        val next = project.currentStage + 1
        return project.copy(status = if (next == project.stages.size) LifeProjectStatus.COMPLETED else project.status,
            currentStage = if (next < project.stages.size) next else project.currentStage,
            stages = project.stages.mapIndexed { index, current ->
                when (index) { project.currentStage -> current.copy(completed = true); next -> current.copy(unlocked = true); else -> current }
            })
    }

    fun pause(project: LifeProject, abandon: Boolean = false): LifeProject {
        require(project.status != LifeProjectStatus.COMPLETED)
        val status = if (abandon) LifeProjectStatus.ABANDONED else LifeProjectStatus.PAUSED
        return project.copy(status = status, stages = project.stages.mapIndexed { index, stage ->
            if (index == project.currentStage && stage.track.status != LifeTrackStatus.FINISHED)
                stage.copy(track = LifeProgressEngine.choose(stage.track, if (abandon) LifeTrackStatus.ABANDONED else LifeTrackStatus.PAUSED)) else stage
        })
    }

    fun reworkCurrent(project: LifeProject, newTrackId: String): LifeProject {
        val stage = project.stages[project.currentStage]
        require(project.status == LifeProjectStatus.ACTIVE && stage.requiresGate && stage.track.status == LifeTrackStatus.FINISHED && stage.gateEventId == null)
        val cycle = LifeProgressEngine.newCycle(stage.track, newTrackId)
        return project.copy(archivedCycles = project.archivedCycles + stage.track,
            stages = project.stages.mapIndexed { index, current -> if (index == project.currentStage) current.copy(track = cycle) else current })
    }
}
