package cn.linchuan.life

/** Deterministic local settlement. No prompts, tools, network, additional draws or subjective choices. */
object LifeWorldEngine {
    data class Advance(val life: LifeState, val world: LifeWorldSave)

    fun nextBoundary(world: LifeWorldSave, now: Long): Long? = world.economy.orders
        .filter { it.online && it.status in setOf(LifeOrderStatus.PAID, LifeOrderStatus.SHIPPED) }
        .flatMap { listOfNotNull(it.dispatchAt, it.arrivalAt) }.filter { it > now }.minOrNull()

    fun bind(life: LifeState, world: LifeWorldSave, bindings: List<LifeEventBinding>): LifeWorldSave {
        require(life.roleId == world.meta.roleId && bindings.map { it.eventId }.distinct().size == bindings.size)
        var next = world
        bindings.forEach { binding ->
            require(binding.settlement == null)
            val event = life.events.first { it.id == binding.eventId }
            require(event.category == "ACTIVITY" && !event.sharedBackground && event.status == EventStatus.PLANNED)
            val existing = next.bindings.find { it.eventId == binding.eventId }
            if (existing != null) require(existing.copy(settlement = null) == binding) else {
                binding.trackId?.let { id ->
                    require(next.tracks.any { it.id == id && it.roleId == life.roleId && it.status == LifeTrackStatus.ACTIVE })
                    require(binding.projectStageId == null && !binding.gateCheck)
                }
                binding.projectId?.let { id ->
                    val project = next.projects.first { it.id == id && it.status == LifeProjectStatus.ACTIVE }
                    val stage = project.stages[project.currentStage]
                    require(stage.id == binding.projectStageId && stage.track.id == binding.expectedProjectTrackId)
                    if (binding.gateCheck) require(stage.requiresGate && stage.track.status == LifeTrackStatus.FINISHED)
                    else require(stage.track.status == LifeTrackStatus.ACTIVE)
                }
                if (binding.trackId != null || binding.projectId != null) require(event.outcome != null ||
                    binding.trackId?.let { id -> next.tracks.first { it.id == id }.unit == LifeProgressUnit.COMPLETION } == true)
                if (binding.foodRequirements.isNotEmpty()) require(next.meta.initializedAt != null)
                next = next.copy(bindings = next.bindings + binding)
            }
        }
        return next
    }

    fun advance(life: LifeState, world: LifeWorldSave, now: Long): Advance {
        require(life.roleId == world.meta.roleId)
        if (!life.enabled) return Advance(life, world)
        val advanced = EventEngine.advance(life, now)
        var next = world.copy(economy = LifeEconomyEngine.advance(world.economy, now))
        val events = advanced.events.associateBy { it.id }
        // Chronological processing gives the same inventory allocation after a restart as live execution.
        world.bindings.filter { it.settlement == null }.sortedBy { events[it.eventId]?.endsAt ?: Long.MAX_VALUE }.forEach { binding ->
            val event = events[binding.eventId] ?: return@forEach
            if (event.status in setOf(EventStatus.CANCELLED, EventStatus.SKIPPED, EventStatus.FAILED)) {
                next = settled(next, binding, LifeBindingSettlement(now, event.status.name))
                return@forEach
            }
            if (event.status != EventStatus.COMPLETED || event.endsAt > now) return@forEach
            var applied = false
            var status = "COMPLETED"
            binding.trackId?.let { id ->
                val track = next.tracks.first { it.id == id }
                if (event.outcome == null && track.unit != LifeProgressUnit.COMPLETION) status = "OUTCOME_MISSING" else {
                    val changed = LifeProgressEngine.settle(track, event, requireNotNull(binding.ruleSnapshot), now)
                    applied = changed.current != track.current
                    next = next.copy(tracks = next.tracks.map { if (it.id == id) changed else it })
                }
            }
            binding.projectId?.let { id ->
                val project = next.projects.first { it.id == id }
                val stage = project.stages[project.currentStage]
                when {
                    stage.id != binding.projectStageId || stage.track.id != binding.expectedProjectTrackId || project.status == LifeProjectStatus.COMPLETED -> status = "STAGE_CHANGED"
                    event.outcome == null -> status = "OUTCOME_MISSING"
                    binding.gateCheck && project.status != LifeProjectStatus.ACTIVE -> status = "SKIPPED"
                    else -> {
                        val snapshot = requireNotNull(binding.ruleSnapshot)
                        val changed = if (binding.gateCheck) LifeProjectEngine.verify(project, event, stage.id,
                            event.outcome.level.ordinal >= OutcomeLevel.GOOD.ordinal, snapshot.version, now)
                        else LifeProjectEngine.settle(project, event, snapshot, now)
                        applied = changed != project
                        next = next.copy(projects = next.projects.map { if (it.id == id) changed else it })
                    }
                }
            }
            val shortages = binding.foodRequirements.mapValues { (sku, required) ->
                val available = next.economy.stock.filter { it.food && it.sku == sku && it.receivedAt <= event.endsAt }.sumOf { it.quantity.toLong() }
                (required.toLong() - available).coerceAtLeast(0).toInt()
            }.filterValues { it > 0 }
            // A rejected menu does not consume a partial set of ingredients or block every future event.
            if (shortages.isEmpty()) binding.foodRequirements.forEach { (sku, quantity) ->
                next = next.copy(economy = LifeEconomyEngine.consume(next.economy, event, sku, quantity, now))
            }
            next = settled(next, binding, LifeBindingSettlement(event.endsAt, status, applied, shortages))
        }
        next = next.copy(offers = LifeFollowUpEngine.advance(advanced, next.offers, now))
        return Advance(advanced.copy(nextWorldBoundary = nextBoundary(next, now)), next)
    }

    private fun settled(world: LifeWorldSave, binding: LifeEventBinding, result: LifeBindingSettlement) =
        world.copy(bindings = world.bindings.map { if (it.eventId == binding.eventId) it.copy(settlement = result) else it })
}
