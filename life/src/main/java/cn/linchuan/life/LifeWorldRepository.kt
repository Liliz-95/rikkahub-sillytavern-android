package cn.linchuan.life

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class LifeWorldSave(val meta: LifeWorldMeta, val economy: LifeEconomy,
    val tracks: List<LifeActivityTrack> = emptyList(), val projects: List<LifeProject> = emptyList(),
    val offers: List<LifeFollowUp> = emptyList(), val contacts: List<LifeContact> = emptyList(),
    val ideas: List<LifeIdea> = emptyList(), val bindings: List<LifeEventBinding> = emptyList()) {
    init {
        require(meta.roleId == economy.roleId && meta.initializedAt == economy.initializedAt)
        require(tracks.all { it.roleId == meta.roleId } && projects.all { it.roleId == meta.roleId } && offers.all { it.roleId == meta.roleId })
        require(tracks.map { it.id }.distinct().size == tracks.size && projects.map { it.id }.distinct().size == projects.size)
        require(offers.map { it.id }.distinct().size == offers.size && contacts.map { it.id }.distinct().size == contacts.size)
        require(ideas.map { it.id }.distinct().size == ideas.size && bindings.map { it.eventId }.distinct().size == bindings.size)
        require(bindings.all { binding -> (binding.trackId == null || tracks.any { it.id == binding.trackId }) &&
            (binding.projectId == null || projects.any { it.id == binding.projectId }) })
    }
    companion object { fun empty(roleId: String) = LifeWorldSave(LifeWorldMeta(roleId), LifeEconomy(roleId)) }
}

data class LifeWorldOverview(val roleId: String, val initializedAt: Long?, val configuration: LifeWorldConfiguration,
    val accounts: List<LifeAccount>, val recentLedger: List<LifeLedgerEntry>, val orders: List<LifeOrder>,
    val stock: List<LifeStock>, val tracks: List<LifeActivityTrack>, val projects: List<LifeProject>,
    val offers: List<VisibleFollowUp>, val contacts: List<LifeContact>, val ideas: List<LifeIdea>, val fundNavBps: Long, val background: LifeRoleBackground?)

data class LifeProjectPlanningStage(val stageId: String, val trackId: String)
data class LifeWorldPlanningView(val configuration: LifeWorldConfiguration, val context: String,
    val projectStages: Map<String, LifeProjectPlanningStage>, val completionTrackIds: Set<String>, val nativeWork: Boolean, val followUps: Map<String, VisibleFollowUp>)

/** All economic/progress writes share the SAME database transaction as life events and run completion. */
class LifeWorldRepository(private val db: LifeDatabase) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val dao get() = db.worldDao()

    suspend fun nativePlan(life: LifeState, now: Long, seed: Long, week: Boolean): NativeLifePlan = db.withTransaction {
        LifeWorkPlanner.prepare(life, read(life.roleId), now, seed, week)
    }

    suspend fun planning(role: String, mode: LifeMode, now: Long): LifeWorldPlanningView = db.withTransaction {
        require(mode in setOf(LifeMode.MAIN_ACTION, LifeMode.FAST_DAY, LifeMode.FAST_WEEK, LifeMode.FAST_MONTH))
        val world = read(role)
        val life = db.dao().state(role)?.let { json.decodeFromString<LifeState>(it.payload) } ?: LifeState(role)
        val context = buildString {
            append("模拟世界：钱包初始化=${world.meta.initializedAt != null}；金额单位为分；模型不得设置余额或进度；未配置税率时为税前模拟值。\n")
            val background=world.meta.background ?: LifeRoleBackground.LINCHUAN.takeIf { world.meta.linchuanPreset }
            background?.let { append("固定职业背景："+it.occupation+"；初始兴趣种子（不是已开始/已完成记录，可自主演变）："+it.interests.joinToString()+"\n") }
            world.economy.accounts.forEach { append("账户 ${it.id} ${it.name} ${it.kind} 余额=${it.balanceCents}\n") }
            world.economy.orders.sortedByDescending { it.purchasedAt }.take(8).forEach {
                append("订单 ${it.id} 状态=${it.status} online=${it.online} 总价=${it.totalCents} 发货=${it.dispatchAt} 到货=${it.arrivalAt} 拆单=${it.shipments} 说明=${it.logisticsNote}\n")
            }
            world.economy.stock.filter { it.quantity > 0 }.take(30).forEach { append("库存 sku=${it.sku} ${it.name} ${it.quantity}${it.unit} food=${it.food}\n") }
            world.tracks.filter { it.status != LifeTrackStatus.ABANDONED }.takeLast(12).forEach {
                append("兴趣 ${it.id} ${it.kind} ${it.name} ${it.status} 进度=${it.current}/${it.target} 周期=${it.cycle}\n")
            }
            world.projects.filter { it.status in setOf(LifeProjectStatus.WANTED, LifeProjectStatus.ACTIVE, LifeProjectStatus.PAUSED) }.take(10).forEach {
                val stage = it.stages[it.currentStage]
                append("项目 ${it.id} ${it.name} ${it.status} 阶段=${stage.id} 状态=${stage.track.status} 进度=${stage.track.current}/100 独立验证=${stage.requiresGate}\n")
            }
            life.events.filter { it.projectId != null && it.endsAt > now && it.status in setOf(EventStatus.PLANNED, EventStatus.RUNNING) }
                .take(20).forEach { append("既有项目安排 ${it.id} projectId=${it.projectId}\n") }
            world.contacts.take(10).forEach { append("虚拟关系 ${it.id} ${it.name} ${it.relationship} ${it.history.take(200)}\n") }
            if (mode == LifeMode.FAST_DAY) world.offers.filter { it.status == FollowUpStatus.OPEN && it.counterPending }.take(5).forEach {
                append("待模拟第三方确认的反提案 id="+it.id+" version="+it.version+" 时间="+it.counterStart+"-"+it.counterEnd+" 摘要="+it.summary+"\n")
            }
            if (mode == LifeMode.MAIN_ACTION) {
                LifeFollowUpEngine.visible(life, world.offers, now).forEach { append("可选后续 ${it.id} v=${it.version} ${it.summary} 截止=${it.expiresAt} 需用户确认=${it.requiresUserAgreement} 已明确确认=${it.userAgreed} 待第三方确认=${it.counterPending} 模拟费用=${it.feeCents}\n") }
                world.ideas.filter { it.status == "OPEN" }.takeLast(5).forEach { append("${it.kind} ${it.id} ${it.title} ${it.detail.take(100)}\n") }
                world.bindings.filter { !it.settlement?.foodShortages.isNullOrEmpty() }.takeLast(5).forEach { append("菜单待调整 ${it.eventId} 缺少=${it.settlement!!.foodShortages}\n") }
            }
        }
        LifeWorldPlanningView(world.meta.configuration, context, world.projects.associate { project ->
            val stage = project.stages[project.currentStage]
            project.id to LifeProjectPlanningStage(stage.id, stage.track.id)
        }, world.tracks.filter { it.unit == LifeProgressUnit.COMPLETION }.map { it.id }.toSet(), world.meta.linchuanPreset, LifeFollowUpEngine.visible(life, world.offers, now).associateBy { it.id })
    }

    fun overview(role: String): Flow<LifeWorldOverview> = dao.observe(role).map {
        db.withTransaction {
            val world = read(role)
            val life = db.dao().state(role)?.let { row -> json.decodeFromString<LifeState>(row.payload) } ?: LifeState(role)
            LifeWorldOverview(role, world.meta.initializedAt, world.meta.configuration, world.economy.accounts,
                world.economy.ledger.takeLast(100).reversed(), world.economy.orders.sortedByDescending { it.purchasedAt }.take(100),
                world.economy.stock.filter { it.quantity > 0 }, world.tracks, world.projects,
                LifeFollowUpEngine.visible(life, world.offers, System.currentTimeMillis()), world.contacts, world.ideas, world.meta.fundNavBps, world.meta.background ?: LifeRoleBackground.LINCHUAN.takeIf { world.meta.linchuanPreset })
        }
    }

    internal suspend fun read(role: String): LifeWorldSave {
        val meta = dao.world(role)?.let { json.decodeFromString<LifeWorldMeta>(it.payload) } ?: return LifeWorldSave.empty(role)
        val economy = LifeEconomy(role, meta.initializedAt,
            dao.accounts(role).map { json.decodeFromString<LifeAccount>(it.payload) },
            dao.ledger(role).map { json.decodeFromString<LifeLedgerEntry>(it.payload) },
            dao.orders(role).map { json.decodeFromString<LifeOrder>(it.payload) },
            dao.stock(role).map { json.decodeFromString<LifeStock>(it.payload) },
            dao.receipts(role).map { json.decodeFromString<EconomyReceipt>(it.payload) })
        return LifeWorldSave(meta, economy, dao.tracks(role).map { json.decodeFromString<LifeActivityTrack>(it.payload) },
            dao.projects(role).map { json.decodeFromString<LifeProject>(it.payload) },
            dao.offers(role).map { json.decodeFromString<LifeFollowUp>(it.payload) },
            dao.contacts(role).map { json.decodeFromString<LifeContact>(it.payload) },
            dao.ideas(role).map { json.decodeFromString<LifeIdea>(it.payload) },
            dao.bindings(role).map { json.decodeFromString<LifeEventBinding>(it.payload) })
    }

    private fun <T> preserve(old: List<T>, next: List<T>, id: (T) -> String) {
        require(next.map(id).toSet().containsAll(old.map(id))) { "World history cannot be silently removed" }
    }

    internal suspend fun write(previous: LifeWorldSave, next: LifeWorldSave) {
        val role = previous.meta.roleId
        require(next.meta.roleId == role)
        require(next.economy.ledger.take(previous.economy.ledger.size) == previous.economy.ledger) { "Ledger is append-only" }
        preserve(previous.economy.accounts, next.economy.accounts) { it.id }
        preserve(previous.economy.orders, next.economy.orders) { it.id }
        preserve(previous.economy.stock, next.economy.stock) { it.id }
        preserve(previous.economy.receipts, next.economy.receipts) { it.id }
        preserve(previous.tracks, next.tracks) { it.id }; preserve(previous.projects, next.projects) { it.id }
        preserve(previous.offers, next.offers) { it.id }; preserve(previous.contacts, next.contacts) { it.id }
        preserve(previous.ideas, next.ideas) { it.id }; preserve(previous.bindings, next.bindings) { it.eventId }
        val previousReceipts = previous.economy.receipts.associateBy { it.id }
        require(next.economy.receipts.all { previousReceipts[it.id] == null || previousReceipts[it.id] == it })
        val previousBindings = previous.bindings.associateBy { it.eventId }
        require(next.bindings.all { current -> previousBindings[current.eventId]?.let { old ->
            old.copy(settlement = null) == current.copy(settlement = null) &&
                (old.settlement == null || old.settlement == current.settlement)
        } ?: true }) { "Event rules and completed settlements are immutable" }
        next.economy.accounts.forEach { account ->
            next.economy.ledger.lastOrNull { it.accountId == account.id }?.let { require(it.afterCents == account.balanceCents) }
        }
        dao.putAccounts(next.economy.accounts.map { StoredLifeAccount(role, it.id, json.encodeToString(it)) })
        val oldLedgerCount = previous.economy.ledger.size
        dao.addLedger(next.economy.ledger.drop(oldLedgerCount).mapIndexed { index, entry ->
            StoredLifeLedger(role, entry.id, (oldLedgerCount + index).toLong(), json.encodeToString(entry))
        })
        dao.putOrders(next.economy.orders.map { StoredLifeOrder(role, it.id, json.encodeToString(it)) })
        dao.putStock(next.economy.stock.map { StoredLifeStock(role, it.id, json.encodeToString(it)) })
        dao.addReceipts(next.economy.receipts.filter { it.id !in previousReceipts }.map { StoredEconomyReceipt(role, it.id, json.encodeToString(it)) })
        dao.putTracks(next.tracks.map { StoredLifeTrack(role, it.id, json.encodeToString(it)) })
        dao.putProjects(next.projects.map { StoredLifeProject(role, it.id, json.encodeToString(it)) })
        dao.putOffers(next.offers.map { StoredLifeFollowUp(role, it.id, json.encodeToString(it)) })
        dao.putContacts(next.contacts.map { StoredLifeContact(role, it.id, json.encodeToString(it)) })
        dao.putIdeas(next.ideas.map { StoredLifeIdea(role, it.id, json.encodeToString(it)) })
        dao.addBindings(next.bindings.filter { it.eventId !in previousBindings }.map { StoredLifeBinding(role, it.eventId, json.encodeToString(it)) })
        dao.updateBindings(next.bindings.filter { it.eventId in previousBindings && it != previousBindings[it.eventId] }
            .map { StoredLifeBinding(role, it.eventId, json.encodeToString(it)) })
        // Emits one overview invalidation even when only a balance/order/progress row changed.
        dao.put(StoredLifeWorld(role, json.encodeToString(next.meta)))
    }

    suspend fun change(role: String, transform: (LifeWorldSave) -> LifeWorldSave): LifeWorldSave = db.withTransaction {
        val old = read(role)
        transform(old).also { if (it != old) write(old, it) }
    }

    /** Explicit user preset selection only. No activation-date income or invented historical return. */
    suspend fun initializeLinchuan(role: String, now: Long): LifeWorldSave = db.withTransaction {
        val world = change(role) { old ->
            if (old.meta.initializedAt != null) {
                if(old.meta.linchuanPreset && old.meta.background==null)old.copy(meta=old.meta.copy(background=LifeRoleBackground.LINCHUAN)) else old
            } else {
                val economy = LifeEconomyEngine.initialize(old.economy, now, old.meta.configuration.openingAccountCents)
                val contacts = if (old.contacts.isNotEmpty()) old.contacts else listOf(
                    LifeContact("lu_chengan", "陆承安", "律师", "虚拟大学挚友"),
                    LifeContact("zhou_xubai", "周叙白", "基金合伙人", "虚拟工作伙伴"),
                    LifeContact("chen_yan", "陈砚", "技术负责人", "虚拟旧工作伙伴"),
                    LifeContact("cheng_yue", "程越", "建筑设计师", "虚拟健身及网球搭子", sharedInterests = listOf("网球", "建筑")),
                    LifeContact("parents", "父母", "", "虚拟家庭关系"))
                old.copy(meta = old.meta.copy(initializedAt = economy.initializedAt, linchuanPreset = true, background=LifeRoleBackground.LINCHUAN), economy = economy, contacts = contacts)
            }
        }
        LifeRepository(db).change(role) { LifeTaskClock.configure(it, it.configuration.copy(worldVersion = world.meta.version)) }
        world
    }

    suspend fun configure(role: String, configuration: LifeWorldConfiguration): LifeWorldSave = db.withTransaction {
        val repository = LifeRepository(db)
        val changedAt = System.currentTimeMillis()
        val old = read(role)
        if (old.meta.configuration != configuration) {
            val life = repository.change(role) { it }
            val settled = LifeWorldEngine.advance(life, old, changedAt)
            if (settled.world != old) write(old, settled.world)
            if (settled.life != life) repository.change(role) { settled.life }
        }
        val world = change(role) { current ->
            if(current.meta.configuration == configuration) current else {
                val resetCarry = current.meta.configuration.fundAumCents != configuration.fundAumCents ||
                    current.meta.configuration.carryRateBps != configuration.carryRateBps || current.meta.configuration.carryShareBps != configuration.carryShareBps
                val changedSupplies = configuration.supplies.filter { rule -> current.meta.configuration.supplies.find { it.id == rule.id } != rule }.map { it.id }
                current.copy(meta = current.meta.copy(configuration = configuration, version = current.meta.version + 1,
                    supplyStarts = current.meta.supplyStarts + changedSupplies.associateWith { changedAt },
                    supplyPeriods = current.meta.supplyPeriods + changedSupplies.associateWith { 0L },
                    fundHighWaterNavBps = if(resetCarry) current.meta.fundNavBps else current.meta.fundHighWaterNavBps))
            }
        }
        if (dao.world(role) == null) write(LifeWorldSave.empty(role), world)
        repository.change(role) { LifeTaskClock.configure(it, it.configuration.copy(worldVersion = world.meta.version)) }
        world
    }

    suspend fun agreeToFollowUp(role: String,id: String,version: Long,now: Long) = change(role) { world ->
        val offer=world.offers.first { it.id==id && it.roleId==role }
        require(offer.status==FollowUpStatus.OPEN && offer.version==version && offer.expiresAt>now)
        world.copy(offers=world.offers.map { if(it.id==id) it.copy(userAgreedAt=now,version=it.version+1) else it })
    }

    internal suspend fun exportAll(): List<LifeWorldSave> = dao.worlds().map { read(it.roleId) }
    internal suspend fun importAll(worlds: List<LifeWorldSave>, roles: Set<String>) {
        require(dao.worlds().isEmpty() && worlds.map { it.meta.roleId }.distinct().size == worlds.size)
        worlds.forEach { world -> require(world.meta.roleId in roles); write(LifeWorldSave.empty(world.meta.roleId), world) }
    }
}
