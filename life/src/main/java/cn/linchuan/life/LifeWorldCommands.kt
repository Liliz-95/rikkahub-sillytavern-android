package cn.linchuan.life

import kotlinx.serialization.Serializable

/** Finite simulated commands; never exposes a balance/progress setter, SQL, URLs or real tools. */
@Serializable
data class LifeWorldCommand(val action: String, val localId: String = "", val targetId: String = "",
    val name: String = "", val kind: String = "", val fromAccount: String = "", val toAccount: String = "",
    val amountCents: Long = 0, val lines: List<LifeOrderLine> = emptyList(), val online: Boolean = true,
    val detail: String = "")

@Serializable
data class LifeDeliveryPlan(val orderId: String, val dispatchAt: Long, val arrivalAt: Long,
    val shipmentId: String? = null, val lineQuantities: Map<Int, Int> = emptyMap(), val delay: Boolean = false)

object LifeWorldCommands {
    fun resolve(runId: String, id: String) = "$runId:world:$id"

    fun apply(world: LifeWorldSave, commands: List<LifeWorldCommand>, runId: String, now: Long): LifeWorldSave {
        require(runId.isNotBlank() && commands.size <= 8)
        require(commands.map { it.localId }.distinct().size == commands.size)
        var next = world
        commands.forEach { command ->
            require(command.localId.matches(Regex("[A-Za-z0-9_-]{1,40}")) && command.detail.length <= 2000)
            val operationId = resolve(runId, command.localId)
            fun target(ids: List<String>) = command.targetId.takeIf { it in ids } ?: resolve(runId, command.targetId)
            when (command.action) {
                "TRANSFER" -> next = next.copy(economy = LifeEconomyEngine.transfer(next.economy, operationId,
                    command.fromAccount, command.toAccount, command.amountCents, runId, now))
                "INVEST" -> next = LifeFinance.invest(next, operationId, command.fromAccount, command.toAccount, command.amountCents, runId, now)
                "REALIZE" -> next = LifeFinance.realize(next, operationId, command.fromAccount, command.toAccount, command.amountCents, runId, now)
                "PURCHASE" -> {
                    require(command.lines.isNotEmpty())
                    // Model-generated prices are simulated estimates, never verified web quotations.
                    val lines = command.lines.map { it.copy(sourceUrl = null, sourceFetchedAt = null) }
                    val total = lines.fold(0L) { sum, line -> Math.addExact(sum, line.totalCents) }
                    val order = LifeOrder(operationId, command.fromAccount, lines, total, now, command.online, LifeOrderStatus.PAID, runId)
                    next = next.copy(economy = LifeEconomyEngine.purchase(next.economy, order))
                }
                "CANCEL_ORDER" -> {
                    val id = target(next.economy.orders.map { it.id })
                    next = next.copy(economy = LifeEconomyEngine.refund(LifeEconomyEngine.cancel(next.economy, id), id, now))
                }
                "REQUEST_RETURN" -> {
                    val id = target(next.economy.orders.map { it.id })
                    val returned = LifeEconomyEngine.requestReturn(next.economy, id)
                    next = next.copy(economy = returned.copy(orders = returned.orders.map { if(it.id == id && it.status == LifeOrderStatus.RETURN_REQUESTED && it.returnAt == null) it.copy(returnAt = now + 2 * 86400000L) else it }))
                }
                "CREATE_TRACK" -> {
                    require(next.tracks.none { it.id == operationId })
                    val kind = LifeTrackKind.valueOf(command.kind)
                    val track = LifeActivityTrack(operationId, world.meta.roleId, kind, command.name,
                        unit = if (kind == LifeTrackKind.COLLECTION) LifeProgressUnit.COMPLETION else LifeProgressUnit.PERCENT)
                    next = next.copy(tracks = next.tracks + track)
                }
                "START_TRACK", "PAUSE_TRACK", "ABANDON_TRACK", "REVIEW_TRACK", "NEW_CYCLE" -> {
                    val id = target(next.tracks.map { it.id })
                    val old = next.tracks.first { it.id == id }
                    val changed = when (command.action) {
                        "START_TRACK" -> LifeProgressEngine.choose(old, LifeTrackStatus.ACTIVE)
                        "PAUSE_TRACK" -> LifeProgressEngine.choose(old, LifeTrackStatus.PAUSED)
                        "ABANDON_TRACK" -> LifeProgressEngine.choose(old, LifeTrackStatus.ABANDONED)
                        "REVIEW_TRACK" -> old.copy(review = command.detail)
                        else -> LifeProgressEngine.newCycle(old, operationId)
                    }
                    next = next.copy(tracks = if (command.action == "NEW_CYCLE") next.tracks + changed else next.tracks.map { if (it.id == id) changed else it })
                }
                "CREATE_PROJECT" -> {
                    require(next.projects.none { it.id == operationId })
                    next = next.copy(projects = next.projects + LifeProjectEngine.create(operationId, world.meta.roleId, command.name, LifeProjectKind.valueOf(command.kind)))
                }
                "START_PROJECT", "PAUSE_PROJECT", "ABANDON_PROJECT", "REWORK_PROJECT" -> {
                    val id = target(next.projects.map { it.id })
                    val old = next.projects.first { it.id == id }
                    val changed = when (command.action) {
                        "START_PROJECT" -> {
                            require(old.status == LifeProjectStatus.ACTIVE || next.projects.count { it.status == LifeProjectStatus.ACTIVE } < next.meta.configuration.maxActiveProjects)
                            LifeProjectEngine.startCurrent(old)
                        }
                        "PAUSE_PROJECT" -> LifeProjectEngine.pause(old)
                        "ABANDON_PROJECT" -> LifeProjectEngine.pause(old, abandon = true)
                        else -> LifeProjectEngine.reworkCurrent(old, operationId)
                    }
                    next = next.copy(projects = next.projects.map { if (it.id == id) changed else it })
                }
                "ADD_IDEA" -> {
                    require(next.ideas.none { it.id == operationId })
                    next = next.copy(ideas = next.ideas + LifeIdea(operationId, command.kind, command.name, command.detail, now))
                }
                "CREATE_CONTACT" -> {
                    require(next.contacts.none { it.id == operationId || it.name.trim().equals(command.name.trim(), true) })
                    next = next.copy(contacts = next.contacts + LifeContact(operationId, command.name, command.kind, command.detail.take(300)))
                }
                "RESOLVE_IDEA" -> {
                    require(command.kind in setOf("FULFILLED", "ARCHIVED"))
                    val id = target(next.ideas.map { it.id })
                    require(next.ideas.any { it.id == id })
                    next = next.copy(ideas = next.ideas.map { if (it.id == id) it.copy(status = command.kind) else it })
                }
                "CONTACT_NOTE", "CONTACT_PREFERENCE" -> {
                    val contact = next.contacts.first { it.id == command.targetId }
                    next = next.copy(contacts = next.contacts.map { if (it.id == contact.id) if (command.action == "CONTACT_PREFERENCE") it.copy(contactPreference = command.detail.take(300), version = it.version + 1) else it.copy(history = command.detail, version = it.version + 1) else it })
                }
                else -> error("LIFE_WORLD_COMMAND_UNSUPPORTED")
            }
        }
        return next
    }

    fun deliveries(world: LifeWorldSave, plans: List<LifeDeliveryPlan>, now: Long): LifeWorldSave {
        require(plans.size <= 30 && plans.map { it.orderId + ":" + it.shipmentId.orEmpty() }.distinct().size == plans.size)
        var economy = world.economy
        plans.forEach { plan ->
            economy = LifeLogistics.plan(economy, plan, now)
        }
        return world.copy(economy = economy)
    }
}
