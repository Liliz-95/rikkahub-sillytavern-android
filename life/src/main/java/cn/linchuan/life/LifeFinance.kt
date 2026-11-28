package cn.linchuan.life

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Pure simulated accounting; no payment or market-data connection. Forecasts do not create cash. */
object LifeFinance {
    private fun portion(value: Long, numerator: Long, denominator: Long): Long = BigDecimal.valueOf(value)
        .multiply(BigDecimal.valueOf(numerator)).divide(BigDecimal.valueOf(denominator), 0, RoundingMode.DOWN).longValueExact()
    private fun fingerprint(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun duplicate(world: LifeWorldSave, id: String, command: String): Boolean {
        val old = world.economy.receipts.find { it.id == id } ?: return false
        require(old.fingerprint == fingerprint(command)); return true
    }
    private fun record(world: LifeWorldSave, id: String, command: String) = world.copy(economy = world.economy.copy(
        receipts = world.economy.receipts + EconomyReceipt(id, fingerprint(command))))

    fun income(world: LifeWorldSave, id: String, gross: Long, source: String, at: Long, account: String = "reserve"): LifeWorldSave {
        require(gross >= 0 && source.isNotBlank() && world.meta.initializedAt != null)
        val taxRate = world.meta.configuration.effectiveTaxRateBps
        val command = "income:$gross:$source:$account:$taxRate"
        if (duplicate(world, id, command)) return world
        val tax = taxRate?.let { portion(gross, it.toLong(), 10000) } ?: 0
        var economy = LifeEconomyEngine.book(world.economy, "$id:gross", account, gross, if (taxRate == null) "PRE_TAX_INCOME" else "GROSS_INCOME", source, at)
        if (tax > 0) economy = LifeEconomyEngine.book(economy, "$id:tax", account, -tax, "SIMULATED_TAX", source, at)
        return record(world.copy(economy = economy), id, command)
    }

    fun invest(world: LifeWorldSave, id: String, cash: String, market: String, cents: Long, source: String, at: Long): LifeWorldSave {
        require(cents > 0 && world.economy.accounts.first { it.id == cash }.kind == LifeAssetKind.CASH)
        val asset = world.economy.accounts.first { it.id == market && it.kind == LifeAssetKind.MARKET }
        val command = "invest:$cash:$market:$cents:$source"
        if (duplicate(world,id,command)) return world
        var economy = LifeEconomyEngine.book(world.economy,"$id:cash",cash,-cents,"SIMULATED_INVESTMENT",source,at)
        economy = LifeEconomyEngine.book(economy,"$id:asset",market,cents,"SIMULATED_INVESTMENT",source,at,nonCash=true)
        val basis = world.meta.marketCostBasis[market] ?: asset.balanceCents
        return record(world.copy(economy=economy,meta=world.meta.copy(marketCostBasis=world.meta.marketCostBasis + (market to Math.addExact(basis,cents)))),id,command)
    }

    fun realize(world: LifeWorldSave, id: String, market: String, cash: String, cents: Long, source: String, at: Long): LifeWorldSave {
        require(cents > 0 && world.economy.accounts.first { it.id == cash }.kind == LifeAssetKind.CASH)
        val asset = world.economy.accounts.first { it.id == market && it.kind == LifeAssetKind.MARKET }
        val command = "realize:$market:$cash:$cents:$source"
        if (duplicate(world,id,command)) return world
        require(cents <= asset.balanceCents)
        val basis = world.meta.marketCostBasis[market] ?: asset.balanceCents
        val soldBasis = portion(basis,cents,asset.balanceCents)
        val gain = cents - soldBasis
        val tax = world.meta.configuration.effectiveTaxRateBps?.let { portion(gain.coerceAtLeast(0),it.toLong(),10000) } ?: 0
        var economy = LifeEconomyEngine.book(world.economy,"$id:asset",market,-cents,"ASSET_REALIZATION",source,at,nonCash=true)
        economy = LifeEconomyEngine.book(economy,"$id:cash",cash,cents,"REALIZED_PROCEEDS","$source;costBasis=$soldBasis;gain=$gain",at)
        if (tax > 0) economy = LifeEconomyEngine.book(economy,"$id:tax",cash,-tax,"SIMULATED_TAX",source,at)
        return record(world.copy(economy=economy,meta=world.meta.copy(marketCostBasis=world.meta.marketCostBasis + (market to (basis-soldBasis)))),id,command)
    }

    private fun movement(seed: Long, key: String, volatility: Int, expected: Int): Long {
        val digest=MessageDigest.getInstance("SHA-256").digest((seed.toString()+":"+key).toByteArray())
        return (expected + BigInteger(1,digest).mod(BigInteger.valueOf(2L*volatility+1)).toLong()-volatility).coerceAtLeast(-10000)
    }

    fun advance(world: LifeWorldSave, life: LifeState, now: Long): LifeWorldSave {
        val activation=world.meta.initializedAt ?: return world
        val config=world.meta.configuration
        val zone=ZoneId.of(life.configuration.zoneId)
        val start=Instant.ofEpochMilli(activation).atZone(zone).toLocalDate()
        val today=Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        var day=if(world.meta.lastMarketDay.isBlank()) start else LocalDate.parse(world.meta.lastMarketDay).plusDays(1)
        var next=world
        if(next.meta.marketCostBasis.isEmpty()) next=next.copy(meta=next.meta.copy(marketCostBasis=next.economy.accounts.filter { it.kind==LifeAssetKind.MARKET }.associate { it.id to it.balanceCents }))
        while(!day.isAfter(today)) {
            val close=day.atTime(16,0).atZone(zone).toInstant().toEpochMilli()
            if(close>now) break
            if(close>activation && day.dayOfWeek.value in config.tradingDays) {
                val assets=next.economy.accounts.filter { it.kind==LifeAssetKind.MARKET }
                var peak=maxOf(next.meta.marketPeakCents,assets.sumOf { it.balanceCents })
                assets.forEach { asset ->
                    val key="market:"+asset.id+":"+day
                    if(next.economy.receipts.none { it.id==key }) {
                        val bps=movement(config.marketSeed,asset.id+":"+day,config.dailyVolatilityBps,config.dailyExpectedReturnBps)
                        next=record(next.copy(economy=LifeEconomyEngine.book(next.economy,key,asset.id,portion(asset.balanceCents,bps,10000),"VIRTUAL_MARKET_VALUATION",day.toString(),close,nonCash=true)),key,"market:$bps")
                    }
                }
                val fundBps=movement(config.marketSeed,"work-nav:"+day,config.dailyVolatilityBps,config.dailyExpectedReturnBps)
                next=next.copy(meta=next.meta.copy(fundNavBps=Math.addExact(next.meta.fundNavBps,portion(next.meta.fundNavBps,fundBps,10000))))
                val total=next.economy.accounts.filter { it.kind==LifeAssetKind.MARKET }.sumOf { it.balanceCents }
                peak=maxOf(peak,total)
                if(peak>0 && portion(peak-total,10000,peak)>=config.drawdownAlertBps && next.meta.lastDrawdownAlertDay!=day.toString()) {
                    next=next.copy(ideas=next.ideas+LifeIdea("market-drawdown:$day","WISH","模拟市场出现显著回撤","本地虚拟估值达到风险阈值；由下次既有行动窗口自主决定。",close),meta=next.meta.copy(lastDrawdownAlertDay=day.toString()))
                }
                next=next.copy(meta=next.meta.copy(marketPeakCents=peak))
            }
            if(close>activation && day.monthValue%3==0 && day.dayOfMonth==day.lengthOfMonth()) {
                if(config.confirmedQuarterlyManagementFeeCents>0) next=income(next,"management:$day",config.confirmedQuarterlyManagementFeeCents,"USER_CONFIRMED_MANAGEMENT_CONTRACT",close)
                val aum=config.fundAumCents
                val excess=(next.meta.fundNavBps-next.meta.fundHighWaterNavBps).coerceAtLeast(0)
                if(aum!=null && excess>0 && config.carryRateBps>0 && config.carryShareBps>0) {
                    val gain=portion(aum,excess,10000)
                    val gross=portion(portion(gain,config.carryRateBps.toLong(),10000),config.carryShareBps.toLong(),10000)
                    next=income(next,"carry:$day",gross,"VIRTUAL_FUND_HIGH_WATER_CONTRACT",close)
                    next=next.copy(meta=next.meta.copy(fundHighWaterNavBps=next.meta.fundNavBps))
                }
            }
            next=next.copy(meta=next.meta.copy(lastMarketDay=day.toString())); day=day.plusDays(1)
        }
        config.supplies.filter { it.enabled }.forEach { rule ->
            val period=rule.periodDays*86400000L
            val ruleStart=next.meta.supplyStarts[rule.id] ?: activation
            val duePeriods=((now-ruleStart)/period).coerceAtLeast(0)
            var completed=next.meta.supplyPeriods[rule.id] ?: 0
            while(completed<duePeriods) {
                val ordinal=completed+1
                val at=ruleStart+ordinal*period
                val id="supply:"+rule.id+":"+ruleStart+":"+ordinal
                val account=next.economy.accounts.find { it.id==rule.accountId && it.kind==LifeAssetKind.CASH }
                if(account==null || account.balanceCents<rule.priceCents) {
                    val need="supply-funds:"+rule.id
                    if(next.ideas.none { it.id==need }) next=next.copy(ideas=next.ideas+LifeIdea(need,"WISH",rule.name+"补货待资金安排","账户不足，不自动划拨、不透支。",now))
                    break
                }
                if(next.economy.receipts.none { it.id==id }) next=record(next.copy(economy=LifeEconomyEngine.book(next.economy,id,rule.accountId,-rule.priceCents,"PERIODIC_SUPPLY",rule.id,at)),id,"supply:"+rule.priceCents)
                completed=ordinal
            }
            next=next.copy(meta=next.meta.copy(supplyPeriods=next.meta.supplyPeriods+(rule.id to completed)))
        }
        return next
    }
}
