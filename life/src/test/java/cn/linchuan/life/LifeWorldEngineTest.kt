package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifeWorldEngineTest {
    private fun world(): LifeWorldSave {
        val economy = LifeEconomyEngine.initialize(LifeEconomy("r"), 0)
        return LifeWorldSave(LifeWorldMeta("r", initializedAt = 0), economy)
    }
    private fun event(id: String, start: Long, end: Long) = LifeEvent(id, "r", "模拟活动", start, end,
        outcome = HiddenOutcome(42, OutcomeLevel.GOOD, "仅在完成后揭晓", 0))

    @Test fun progressAndFoodSettleTogetherOnceAndCancelledActivityNeverAdvances() {
        var world = world()
        val order = LifeOrder("food-order", "household", listOf(LifeOrderLine("food", "食材", 3, 100, food = true)),
            300, 0, false, LifeOrderStatus.PAID, "main")
        world = world.copy(economy = LifeEconomyEngine.purchase(world.economy, order), tracks = listOf(
            LifeActivityTrack("book", "r", LifeTrackKind.BOOK, "书籍", status = LifeTrackStatus.ACTIVE)))
        val life = LifeState("r", enabled = true, events = listOf(event("first", 100, 200), event("cancelled", 300, 400)))
        world = LifeWorldEngine.bind(life, world, life.events.map { LifeEventBinding(it.id, trackId = "book",
            ruleSnapshot = LifeProgressRule(), foodRequirements = mapOf("food" to 1)) })
        assertEquals(0, LifeWorldEngine.advance(life, world, 150).world.tracks.single().current)
        val cancelled = EventEngine.cancel(life, "cancelled")
        val result = LifeWorldEngine.advance(cancelled, world, 500)
        assertEquals(30, result.world.tracks.single().current)
        assertEquals(2, result.world.economy.stock.single().quantity)
        assertEquals("CANCELLED", result.world.bindings.last().settlement!!.status)
        assertEquals(result.world, LifeWorldEngine.advance(result.life, result.world, 600).world)
    }

    @Test fun restartCannotConsumeLaterDeliveryAndShortageDoesNotBackfillAfterRestock() {
        var world = world()
        val order = LifeOrder("online", "household", listOf(LifeOrderLine("food", "食材", 3, 100, food = true)),
            300, 0, true, LifeOrderStatus.PAID, "main")
        world = world.copy(economy = LifeEconomyEngine.planDelivery(LifeEconomyEngine.purchase(world.economy, order), "online", 250, 300))
        val life = LifeState("r", enabled = true, events = listOf(event("early", 100, 200), event("later", 400, 500)))
        world = LifeWorldEngine.bind(life, world, life.events.map { LifeEventBinding(it.id, foodRequirements = mapOf("food" to 2)) })
        val catchUp = LifeWorldEngine.advance(life, world, 1000)
        assertEquals(mapOf("food" to 2), catchUp.world.bindings.first().settlement!!.foodShortages)
        assertTrue(catchUp.world.bindings.last().settlement!!.foodShortages.isEmpty())
        assertEquals(1, catchUp.world.economy.stock.single().quantity)
        assertEquals(catchUp.world, LifeWorldEngine.advance(catchUp.life, catchUp.world, 2000).world)
    }

    @Test fun nativeRuleSnapshotAndOldProjectCycleCannotBeRedirectedIntoNewStage() {
        val project = LifeProjectEngine.startCurrent(LifeProjectEngine.create("project", "r", "模拟研究", LifeProjectKind.QUANT))
        val life = LifeState("r", enabled = true, events = listOf(event("first", 100, 200), event("second", 300, 400)))
        var world = world().copy(projects = listOf(project))
        val finish = LifeProgressRule(increments = listOf(0, 0, 0, 100, 100))
        world = LifeWorldEngine.bind(life, world, life.events.map { LifeEventBinding(it.id, projectId = project.id,
            projectStageId = "RESEARCH", expectedProjectTrackId = project.stages.first().track.id, ruleSnapshot = finish) })
        val result = LifeWorldEngine.advance(life, world, 1000)
        assertEquals(1, result.world.projects.single().currentStage)
        assertEquals(0, result.world.projects.single().stages[1].track.current)
        assertEquals("STAGE_CHANGED", result.world.bindings.last().settlement!!.status)
        assertEquals(LifeTrackStatus.WANTED, result.world.projects.single().stages[1].track.status)
    }

    @Test fun pauseRetainsLedgerAndDoesNotDeliverOrConsume() {
        val world = world()
        val life = LifeState("r", enabled = false, events = listOf(event("event", 100, 200)))
        assertEquals(LifeWorldEngine.Advance(life, world), LifeWorldEngine.advance(life, world, 1000))
    }
}
