package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class LifeFinanceTest {
    private val activation = Instant.parse("2026-09-01T08:00:00Z").toEpochMilli()
    private fun world(config: LifeWorldConfiguration = LifeWorldConfiguration()) = LifeWorldSave(
        LifeWorldMeta("r", activation, configuration = config), LifeEconomyEngine.initialize(LifeEconomy("r"), activation))
    private val life = LifeState("r", enabled = true, configuration = LifeConfiguration(zoneId = "Asia/Shanghai"))
    @Test fun valuationsAreReproducibleDoNotCreateCashAndNeverBackfillBeforeActivation() {
        val start = world()
        val now = activation + 10 * 86400000L
        val result = LifeFinance.advance(start, life, now)
        assertEquals(result, LifeFinance.advance(start, life, now))
        assertEquals(result, LifeFinance.advance(result, life, now))
        assertEquals(start.economy.accounts.filter { it.kind == LifeAssetKind.CASH }, result.economy.accounts.filter { it.kind == LifeAssetKind.CASH })
        assertTrue(result.economy.ledger.drop(8).all { it.at > activation && it.kind == "VIRTUAL_MARKET_VALUATION" })
        assertTrue(result.economy.ledger.none { it.kind.contains("INCOME") })
    }
    @Test fun realizationMovesExistingAssetRatherThanCountingProfitTwiceAndTaxIsSeparate() {
        val start = world(LifeWorldConfiguration(dailyVolatilityBps = 0, dailyExpectedReturnBps = 100, effectiveTaxRateBps = 2000, supplies = emptyList()))
        val marked = LifeFinance.advance(start, life, activation + 86400000L)
        val sold = LifeFinance.realize(marked, "sale", "securities", "reserve", 1000000, "main", activation + 86400001L)
        val tax = sold.economy.ledger.filter { it.kind == "SIMULATED_TAX" }.sumOf { -it.deltaCents }
        assertEquals(marked.economy.totalAssetsCents - tax, sold.economy.totalAssetsCents)
        assertEquals(sold, LifeFinance.realize(sold, "sale", "securities", "reserve", 1000000, "main", activation + 86400002L))
        assertTrue(sold.meta.marketCostBasis.getValue("securities") < marked.meta.marketCostBasis.getValue("securities"))
    }
    @Test fun suppliesAndConfirmedIncomeAreNativeIdempotentAndAumIsNotPersonalWealth() {
        val config = LifeWorldConfiguration(dailyVolatilityBps = 0, fundAumCents = 900000000000L,
            confirmedQuarterlyManagementFeeCents = 100000, effectiveTaxRateBps = 1000,
            supplies = listOf(LifeSupplyRule("paper", "纸巾", 14, 2000)))
        val start = world(config)
        val now = Instant.parse("2026-10-01T00:00:00Z").toEpochMilli()
        val result = LifeFinance.advance(start, life, now)
        assertEquals(start.economy.totalAssetsCents + 90000 - 4000, result.economy.totalAssetsCents)
        assertEquals(result, LifeFinance.advance(result, life, now))
        assertEquals(2, result.economy.ledger.count { it.kind == "PERIODIC_SUPPLY" })
        assertEquals(1, result.economy.ledger.count { it.kind == "GROSS_INCOME" })
    }
}
