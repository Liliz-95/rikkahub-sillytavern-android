package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifeEconomyTest {
    private fun wallet() = LifeEconomyEngine.initialize(LifeEconomy("r"), 100)
    private fun order(online: Boolean = true) = LifeOrder("order", "household",
        listOf(LifeOrderLine("food", "模拟食材", 3, 1500, food = true)), 4500, 200, online, LifeOrderStatus.PAID, "main-run")

    @Test fun snapshotTotalsAndNoInventedHistoricalIncome() {
        val state = wallet()
        assertEquals(19700000000L, state.totalAssetsCents)
        assertEquals(3680000000L, state.liquidAssetsCents)
        assertEquals(8, state.ledger.size)
        assertTrue(state.ledger.all { it.kind == "OPENING" && it.at == 100L })
        assertEquals(state, LifeEconomyEngine.initialize(state, 999999999))
    }

    @Test fun transferPreservesAssetsAndRejectsConflictingId() {
        val state = wallet()
        val next = LifeEconomyEngine.transfer(state, "transfer", "reserve", "personal", 20000, "main-run", 200)
        assertEquals(state.totalAssetsCents, next.totalAssetsCents)
        assertEquals(0L, next.ledger.takeLast(2).sumOf { it.deltaCents })
        assertEquals(next, LifeEconomyEngine.transfer(next, "transfer", "reserve", "personal", 20000, "main-run", 300))
        try { LifeEconomyEngine.transfer(next, "transfer", "reserve", "personal", 30000, "main-run", 300); fail() }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun offlinePurchaseAndDiscreteFoodConsumptionSettleOnce() {
        val state = LifeEconomyEngine.purchase(wallet(), order(online = false))
        assertEquals(LifeOrderStatus.DELIVERED, state.orders.single().status)
        assertEquals(3, state.stock.single().quantity)
        assertEquals(state, LifeEconomyEngine.purchase(state, order(online = false)))
        val event = LifeEvent("meal", "r", "用餐", 200, 300, status = EventStatus.COMPLETED)
        val consumed = LifeEconomyEngine.consume(state, event, "food", 2, 400)
        assertEquals(1, consumed.stock.single().quantity)
        assertEquals(consumed, LifeEconomyEngine.consume(consumed, event, "food", 2, 500))
        try { LifeEconomyEngine.consume(consumed, event.copy(id = "other"), "food", 2, 500); fail() }
        catch (_: IllegalArgumentException) { }
        assertEquals(1, consumed.stock.single().quantity)
    }

    @Test fun onlineDeliveryCatchesUpOnceAndCancellationRefundReversesExpense() {
        val purchased = LifeEconomyEngine.purchase(wallet(), order())
        val planned = LifeEconomyEngine.planDelivery(purchased, "order", 300, 600)
        assertTrue(planned.stock.isEmpty())
        val shipped = LifeEconomyEngine.advance(planned, 500)
        assertEquals(LifeOrderStatus.SHIPPED, shipped.orders.single().status)
        val delivered = LifeEconomyEngine.advance(shipped, 1000)
        assertEquals(3, delivered.stock.single().quantity)
        assertEquals(600L, delivered.stock.single().receivedAt)
        assertEquals(delivered, LifeEconomyEngine.advance(delivered, 2000))
        val cancelled = LifeEconomyEngine.cancel(purchased, "order")
        val refunded = LifeEconomyEngine.refund(cancelled, "order", 400)
        assertEquals(wallet().totalAssetsCents, refunded.totalAssetsCents)
        assertEquals(refunded, LifeEconomyEngine.refund(refunded, "order", 999))
        assertTrue(refunded.stock.isEmpty())
    }

    @Test fun goodsMustBeReturnedBeforeDeliveredOrderRefundAndConsumedGoodsCannotBeReturnedWhole() {
        val delivered = LifeEconomyEngine.purchase(wallet(), order(false))
        try { LifeEconomyEngine.refund(delivered, "order", 1000); fail() } catch (_: IllegalArgumentException) { }
        val requested = LifeEconomyEngine.requestReturn(delivered, "order")
        val returned = LifeEconomyEngine.receiveReturn(requested, "order")
        val refunded = LifeEconomyEngine.refund(returned, "order", 1000)
        assertEquals(0, refunded.stock.single().quantity)
        assertEquals(wallet().totalAssetsCents, refunded.totalAssetsCents)
        val meal = LifeEvent("meal", "r", "用餐", 200, 300, status = EventStatus.COMPLETED)
        val consumed = LifeEconomyEngine.consume(delivered, meal, "food", 1, 400)
        try { LifeEconomyEngine.receiveReturn(LifeEconomyEngine.requestReturn(consumed, "order"), "order"); fail() }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun insufficientFundsOrNonCashAccountCannotPartiallyDebitWallet() {
        val state = wallet()
        val oversized = order().copy(lines = listOf(LifeOrderLine("item", "模拟商品", 2, 50000000)), totalCents = 100000000)
        try { LifeEconomyEngine.purchase(state, oversized); fail() } catch (_: IllegalArgumentException) { }
        try { LifeEconomyEngine.transfer(state, "bad", "property", "household", 100, "main", 200); fail() }
        catch (_: IllegalArgumentException) { }
        assertEquals(8, state.ledger.size)
        assertEquals(19700000000L, state.totalAssetsCents)
    }
}
