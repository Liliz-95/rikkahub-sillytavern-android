package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifeLogisticsTest {
    private fun order(): LifeEconomy {
        val state = LifeEconomyEngine.initialize(LifeEconomy("r"), 0)
        return LifeEconomyEngine.purchase(state, LifeOrder("o", "household", listOf(LifeOrderLine("food", "食材", 3, 100, food = true)),
            300, 10, true, LifeOrderStatus.PAID, "main"))
    }
    @Test fun splitDeliveryCreditsOnlyItsQuantityAndCanDelayRemainingParcelWithoutChargingTwice() {
        var state = order()
        state = LifeLogistics.plan(state, LifeDeliveryPlan("o", 100, 200, "a", mapOf(0 to 1)), 50)
        state = LifeLogistics.plan(state, LifeDeliveryPlan("o", 110, 300, "b", mapOf(0 to 2)), 50)
        val first = LifeEconomyEngine.advance(state, 250)
        assertEquals(1, first.stock.sumOf { it.quantity })
        assertEquals(LifeOrderStatus.SHIPPED, first.orders.single().status)
        val delayed = LifeLogistics.plan(first, LifeDeliveryPlan("o", 110, 400, "b", mapOf(0 to 2), delay = true), 250)
        assertEquals(1, LifeEconomyEngine.advance(delayed, 350).stock.sumOf { it.quantity })
        val complete = LifeEconomyEngine.advance(delayed, 500)
        assertEquals(3, complete.stock.sumOf { it.quantity })
        assertEquals(LifeOrderStatus.DELIVERED, complete.orders.single().status)
        assertEquals(complete, LifeEconomyEngine.advance(complete, 600))
        assertEquals(1, complete.ledger.count { it.kind == "PURCHASE" })
        try { LifeLogistics.plan(state, LifeDeliveryPlan("o", 120, 400, "c", mapOf(0 to 1)), 50); fail() }
        catch (_: IllegalArgumentException) { }
    }
    @Test fun localReturnRefundsOnceAndDoesNotRefundConsumedGoods() {
        val planned = LifeLogistics.plan(order(), LifeDeliveryPlan("o", 100, 200, "a", mapOf(0 to 3)), 50)
        val delivered = LifeEconomyEngine.advance(planned, 300)
        fun request(state: LifeEconomy) = LifeEconomyEngine.requestReturn(state, "o").let { it.copy(orders = it.orders.map { o -> o.copy(returnAt = 500) }) }
        val refunded = LifeEconomyEngine.advance(request(delivered), 600)
        assertEquals(LifeOrderStatus.REFUNDED, refunded.orders.single().status)
        assertEquals(0, refunded.stock.sumOf { it.quantity })
        assertEquals(refunded, LifeEconomyEngine.advance(refunded, 700))
        val event = LifeEvent("meal", "r", "用餐", 200, 300, status = EventStatus.COMPLETED)
        val consumed = LifeEconomyEngine.consume(delivered, event, "food", 1, 350)
        val blocked = LifeEconomyEngine.advance(request(consumed), 600)
        assertEquals(LifeOrderStatus.RETURN_REQUESTED, blocked.orders.single().status)
        assertFalse(blocked.ledger.any { it.kind == "REFUND" })
        assertNull(blocked.orders.single().returnAt)
    }
}
