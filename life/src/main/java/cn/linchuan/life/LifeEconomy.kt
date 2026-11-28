package cn.linchuan.life

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

@Serializable
enum class LifeAssetKind { CASH, MARKET, FIXED }
@Serializable
data class LifeAccount(val id: String, val name: String, val kind: LifeAssetKind, val balanceCents: Long) {
    init { require(id.isNotBlank() && name.isNotBlank() && balanceCents >= 0) }
}
@Serializable
data class LifeLedgerEntry(val id: String, val transactionId: String, val accountId: String, val deltaCents: Long,
    val beforeCents: Long, val afterCents: Long, val kind: String, val sourceId: String, val at: Long) {
    init { require(beforeCents >= 0 && afterCents >= 0 && Math.addExact(beforeCents, deltaCents) == afterCents) }
}
@Serializable
enum class LifeOrderStatus { PAID, SHIPPED, DELIVERED, CANCELLED, RETURN_REQUESTED, RETURNED, REFUNDED }
@Serializable
data class LifeOrderLine(val sku: String, val name: String, val quantity: Int, val unitPriceCents: Long,
    val unit: String = "份", val food: Boolean = false, val sourceUrl: String? = null, val sourceFetchedAt: Long? = null) {
    init {
        require(sku.length in 1..100 && name.length in 1..200 && quantity in 1..10000 && unitPriceCents >= 0)
        require(unit in setOf("份", "件", "个"))
        require(sourceUrl == null || sourceUrl.startsWith("https://") || sourceUrl.startsWith("http://"))
    }
    val totalCents: Long get() = Math.multiplyExact(quantity.toLong(), unitPriceCents)
}
@Serializable
data class LifeOrder(val id: String, val accountId: String, val lines: List<LifeOrderLine>, val totalCents: Long,
    val purchasedAt: Long, val online: Boolean, val status: LifeOrderStatus, val sourceId: String,
    val dispatchAt: Long? = null, val arrivalAt: Long? = null, val shipments: List<LifeShipment> = emptyList(),
    val returnAt: Long? = null, val logisticsNote: String = "") {
    init {
        require(id.isNotBlank() && sourceId.isNotBlank() && lines.isNotEmpty() && lines.size <= 30)
        require(totalCents == lines.fold(0L) { sum, line -> Math.addExact(sum, line.totalCents) })
        require((dispatchAt == null && arrivalAt == null) || (dispatchAt != null && arrivalAt != null && dispatchAt >= purchasedAt && arrivalAt > dispatchAt))
    }
}
@Serializable
data class LifeStock(val id: String, val sku: String, val name: String, val quantity: Int, val unit: String,
    val food: Boolean, val sourceOrderId: String, val receivedAt: Long) {
    init { require(id.isNotBlank() && sku.isNotBlank() && quantity >= 0) }
}
@Serializable
data class EconomyReceipt(val id: String, val fingerprint: String)
@Serializable
data class LifeEconomy(val roleId: String, val initializedAt: Long? = null, val accounts: List<LifeAccount> = emptyList(),
    val ledger: List<LifeLedgerEntry> = emptyList(), val orders: List<LifeOrder> = emptyList(),
    val stock: List<LifeStock> = emptyList(), val receipts: List<EconomyReceipt> = emptyList()) {
    init {
        require(roleId.isNotBlank())
        require(accounts.map { it.id }.distinct().size == accounts.size)
        require(orders.map { it.id }.distinct().size == orders.size)
        require(stock.map { it.id }.distinct().size == stock.size)
        require(receipts.map { it.id }.distinct().size == receipts.size)
        require(ledger.map { it.id }.distinct().size == ledger.size && ledger.all { entry -> accounts.any { it.id == entry.accountId } })
        if (initializedAt == null) require(accounts.isEmpty() && ledger.isEmpty() && orders.isEmpty() && stock.isEmpty() && receipts.isEmpty())
        else {
            require(accounts.isNotEmpty())
            accounts.forEach { account ->
                var balance = 0L
                val history = ledger.filter { it.accountId == account.id }
                require(history.isNotEmpty())
                history.forEach { require(it.beforeCents == balance); balance = it.afterCents }
                require(balance == account.balanceCents) { "Account must match its immutable ledger" }
            }
        }
    }
    val totalAssetsCents: Long get() = accounts.fold(0L) { sum, account -> Math.addExact(sum, account.balanceCents) }
    val liquidAssetsCents: Long get() = accounts.filter { it.kind == LifeAssetKind.CASH }.fold(0L) { sum, account -> Math.addExact(sum, account.balanceCents) }
}

/** Native rules only. No executable model code, real payment, historical income backfill or balance setter. */
object LifeEconomyEngine {
    private val seed = listOf(
        Triple("household", "家庭日常", 50L), Triple("personal", "个人消费", 150L),
        Triple("partner", "伴侣专项储备", 500L), Triple("reserve", "现金及短期理财储备", 2980L),
        Triple("securities", "个人证券投资", 2630L), Triple("fund", "基金合伙权益", 9850L),
        Triple("property", "房产", 2750L), Triple("other", "其他资产", 790L))

    /** User-selected FY2026 snapshot; 19700万元, with no invented gains between September and activation. */
    fun initialize(state: LifeEconomy, at: Long, openingOverrides: Map<String, Long> = emptyMap()): LifeEconomy {
        require(openingOverrides.keys.all { key -> seed.any { it.first == key } } && openingOverrides.values.all { it >= 0 })
        if (state.initializedAt != null) return state
        require(state.accounts.isEmpty() && state.ledger.isEmpty() && state.orders.isEmpty() && state.stock.isEmpty() && state.receipts.isEmpty())
        val accounts = seed.mapIndexed { index, (id, name, amount) ->
            LifeAccount(id, name, if (index < 4) LifeAssetKind.CASH else if (index < 6) LifeAssetKind.MARKET else LifeAssetKind.FIXED,
                openingOverrides[id] ?: Math.multiplyExact(amount, 1000000L))
        }
        val entries = accounts.map { LifeLedgerEntry("opening:${it.id}", "opening", it.id, it.balanceCents, 0,
            it.balanceCents, "OPENING", "FY2026_USER_SNAPSHOT", at) }
        return state.copy(initializedAt = at, accounts = accounts, ledger = entries)
    }

    private fun fingerprint(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private fun duplicate(state: LifeEconomy, id: String, value: String): Boolean {
        require(state.initializedAt != null && id.isNotBlank())
        val previous = state.receipts.find { it.id == id } ?: return false
        require(previous.fingerprint == fingerprint(value)) { "Conflicting economy operation ID" }
        return true
    }
    private fun receipt(state: LifeEconomy, id: String, value: String) =
        state.copy(receipts = state.receipts + EconomyReceipt(id, fingerprint(value)))

    private fun move(state: LifeEconomy, transaction: String, accountId: String, delta: Long, kind: String, source: String, at: Long): LifeEconomy {
        return book(state, transaction, accountId, delta, kind, source, at)
    }

    internal fun book(state: LifeEconomy, transaction: String, accountId: String, delta: Long, kind: String, source: String, at: Long, nonCash: Boolean = false): LifeEconomy {
        val account = state.accounts.first { it.id == accountId }
        require(account.kind == LifeAssetKind.CASH || nonCash && account.kind == LifeAssetKind.MARKET) { "Non-cash assets cannot directly fund purchases or transfers" }
        val after = Math.addExact(account.balanceCents, delta)
        require(after >= 0) { "Insufficient simulated funds" }
        val entry = LifeLedgerEntry("$transaction:$accountId", transaction, accountId, delta, account.balanceCents, after, kind, source, at)
        require(state.ledger.none { it.id == entry.id })
        return state.copy(accounts = state.accounts.map { if (it.id == accountId) it.copy(balanceCents = after) else it }, ledger = state.ledger + entry)
    }

    fun transfer(state: LifeEconomy, id: String, from: String, to: String, cents: Long, source: String, at: Long): LifeEconomy {
        require(cents > 0 && from != to && source.isNotBlank())
        val command = "transfer:" + Json.encodeToString(listOf(from, to, cents.toString(), source))
        if (duplicate(state, id, command)) return state
        val debited = move(state, id, from, -cents, "TRANSFER", source, at)
        return receipt(move(debited, id, to, cents, "TRANSFER", source, at), id, command)
    }

    fun purchase(state: LifeEconomy, order: LifeOrder): LifeEconomy {
        require(order.status == LifeOrderStatus.PAID && order.dispatchAt == null && order.arrivalAt == null)
        val command = "purchase:" + Json.encodeToString(order)
        if (duplicate(state, order.id, command)) return state
        require(state.orders.none { it.id == order.id })
        val debited = move(state, order.id, order.accountId, -order.totalCents, "PURCHASE", order.sourceId, order.purchasedAt)
            .copy(orders = state.orders + order)
        val result = if (order.online) debited else deliver(debited, order.id, order.purchasedAt)
        return receipt(result, order.id, command)
    }

    fun planDelivery(state: LifeEconomy, id: String, dispatchAt: Long, arrivalAt: Long): LifeEconomy {
        val order = state.orders.first { it.id == id }
        require(order.online && order.status == LifeOrderStatus.PAID)
        require(dispatchAt >= order.purchasedAt && arrivalAt > dispatchAt)
        if (order.dispatchAt != null) { require(order.dispatchAt == dispatchAt && order.arrivalAt == arrivalAt); return state }
        return state.copy(orders = state.orders.map { if (it.id == id) it.copy(dispatchAt = dispatchAt, arrivalAt = arrivalAt) else it })
    }

    fun advance(state: LifeEconomy, now: Long): LifeEconomy {
        var next = LifeLogistics.advance(state, now)
        for (order in next.orders) {
            if (order.shipments.isNotEmpty()) continue
            if (!order.online || order.status !in setOf(LifeOrderStatus.PAID, LifeOrderStatus.SHIPPED)) continue
            val dispatchAt = order.dispatchAt ?: continue
            val arrivalAt = order.arrivalAt ?: continue
            if (now >= dispatchAt && order.status == LifeOrderStatus.PAID)
                next = next.copy(orders = next.orders.map { if (it.id == order.id) it.copy(status = LifeOrderStatus.SHIPPED) else it })
            if (now >= arrivalAt) next = deliver(next, order.id, arrivalAt)
        }
        return next
    }

    private fun deliver(state: LifeEconomy, id: String, at: Long): LifeEconomy {
        val order = state.orders.first { it.id == id }
        if (order.status == LifeOrderStatus.DELIVERED) return state
        require((!order.online && order.status == LifeOrderStatus.PAID) || order.status == LifeOrderStatus.SHIPPED)
        val stock = order.lines.mapIndexed { index, line ->
            LifeStock("$id:$index", line.sku, line.name, line.quantity, line.unit, line.food, id, at)
        }
        require(state.stock.none { old -> stock.any { it.id == old.id } })
        return state.copy(orders = state.orders.map { if (it.id == id) it.copy(status = LifeOrderStatus.DELIVERED) else it }, stock = state.stock + stock)
    }

    fun cancel(state: LifeEconomy, id: String): LifeEconomy {
        val order = state.orders.first { it.id == id }
        if (order.status in setOf(LifeOrderStatus.CANCELLED, LifeOrderStatus.REFUNDED)) return state
        require(order.status == LifeOrderStatus.PAID)
        return state.copy(orders = state.orders.map { if (it.id == id) it.copy(status = LifeOrderStatus.CANCELLED) else it })
    }

    fun refund(state: LifeEconomy, id: String, at: Long): LifeEconomy {
        val order = state.orders.first { it.id == id }
        if (order.status == LifeOrderStatus.REFUNDED) return state
        require(order.status in setOf(LifeOrderStatus.CANCELLED, LifeOrderStatus.RETURNED))
        val credited = move(state, "refund:$id", order.accountId, order.totalCents, "REFUND", id, at)
        return credited.copy(orders = credited.orders.map { if (it.id == id) it.copy(status = LifeOrderStatus.REFUNDED) else it })
    }

    fun requestReturn(state: LifeEconomy, id: String): LifeEconomy {
        val order = state.orders.first { it.id == id }
        if (order.status in setOf(LifeOrderStatus.RETURN_REQUESTED, LifeOrderStatus.RETURNED, LifeOrderStatus.REFUNDED)) return state
        require(order.status in setOf(LifeOrderStatus.SHIPPED, LifeOrderStatus.DELIVERED))
        return state.copy(orders = state.orders.map { if (it.id == id) it.copy(status = LifeOrderStatus.RETURN_REQUESTED) else it })
    }

    fun receiveReturn(state: LifeEconomy, id: String): LifeEconomy {
        val order = state.orders.first { it.id == id }
        if (order.status in setOf(LifeOrderStatus.RETURNED, LifeOrderStatus.REFUNDED)) return state
        require(order.status == LifeOrderStatus.RETURN_REQUESTED)
        val lots = state.stock.filter { it.sourceOrderId == id }
        if (lots.isNotEmpty()) order.lines.forEachIndexed { index, line ->
            require(lots.first { it.id == "$id:$index" }.quantity == line.quantity) { "Consumed goods cannot be returned as an untouched full order" }
        }
        return state.copy(orders = state.orders.map { if (it.id == id) it.copy(status = LifeOrderStatus.RETURNED) else it },
            stock = state.stock.map { if (it.sourceOrderId == id) it.copy(quantity = 0) else it })
    }

    fun consume(state: LifeEconomy, event: LifeEvent, sku: String, quantity: Int, now: Long): LifeEconomy {
        require(event.roleId == state.roleId && event.status == EventStatus.COMPLETED && event.endsAt <= now && quantity > 0)
        val id = "consume:${event.id}:$sku"
        val command = Json.encodeToString(listOf(sku, quantity.toString()))
        if (duplicate(state, id, command)) return state
        // A restart must not use tomorrow's delivery to fund yesterday's meal.
        val lots = state.stock.filter { it.sku == sku && it.food && it.receivedAt <= event.endsAt }.sortedBy { it.receivedAt }
        require(lots.sumOf { it.quantity.toLong() } >= quantity) { "Insufficient discrete food units" }
        var remaining = quantity
        val changed = lots.associate { lot ->
            val used = minOf(remaining, lot.quantity)
            remaining -= used
            lot.id to lot.copy(quantity = lot.quantity - used)
        }
        return receipt(state.copy(stock = state.stock.map { changed[it.id] ?: it }), id, command)
    }
}
