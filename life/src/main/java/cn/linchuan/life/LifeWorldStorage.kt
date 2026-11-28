package cn.linchuan.life

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import androidx.sqlite.db.SupportSQLiteDatabase

@Serializable
data class LifeWorldConfiguration(val maxActiveProjects: Int = 3,
    val readingRule: LifeProgressRule = LifeProgressRule(), val workRule: LifeProgressRule = LifeProgressRule.WORK,
    val workTemplates: List<LifeWorkTemplate> = LifeWorkTemplates.defaults,
    val followUpLimits: FollowUpLimits = FollowUpLimits(), val effectiveTaxRateBps: Int? = null,
    val marketSeed: Long = 20260901, val dailyVolatilityBps: Int = 100, val dailyExpectedReturnBps: Int = 0,
    val drawdownAlertBps: Int = 2000, val tradingDays: Set<Int> = setOf(1,2,3,4,5),
    val workDays: Set<Int> = setOf(1,2,3,4,5), val workStart: String = "09:30", val workEnd: String = "17:30",
    val workPlaceId: String? = null, val maxWeightedMinutesPerDay: Int = 180, val minimumFreeWorkMinutes: Int = 120,
    val confirmedQuarterlyManagementFeeCents: Long = 0, val fundAumCents: Long? = null,
    val carryRateBps: Int = 0, val carryShareBps: Int = 0,
    val openingAccountCents: Map<String, Long> = emptyMap(),
    val supplies: List<LifeSupplyRule> = listOf(LifeSupplyRule("tissue", "纸巾",14,2000), LifeSupplyRule("detergent", "洗衣液",30,3000))) {
    init {
        require(workDays.all { it in 1..7 } && java.time.LocalTime.parse(workStart) < java.time.LocalTime.parse(workEnd))
        require(maxWeightedMinutesPerDay in 0..480 && minimumFreeWorkMinutes in 0..480)
        require(tradingDays.all { it in 1..7 } && confirmedQuarterlyManagementFeeCents in 0..100000000000L && (fundAumCents == null || fundAumCents >= 0))
        require(carryRateBps in 0..10000 && carryShareBps in 0..10000 && openingAccountCents.values.all { it >= 0 })
        require(supplies.size <= 30 && supplies.map { it.id }.distinct().size == supplies.size)
        require(maxActiveProjects in 1..10 && workTemplates.size <= 100 && workTemplates.map { it.id }.distinct().size == workTemplates.size)
        require(effectiveTaxRateBps == null || effectiveTaxRateBps in 0..10000)
        require(marketSeed != 0L && dailyVolatilityBps in 0..10000 && dailyExpectedReturnBps in -9999..9999 && drawdownAlertBps in 1..10000)
    }
}

@Serializable
data class LifeWorldMeta(val roleId: String, val initializedAt: Long? = null, val version: Long = 1,
    val configuration: LifeWorldConfiguration = LifeWorldConfiguration(), val background: LifeRoleBackground? = null, val lastMarketDay: String = "",
    val marketPeakCents: Long = 0, val lastDrawdownAlertDay: String = "", val linchuanPreset: Boolean = false, val marketCostBasis: Map<String, Long> = emptyMap(),
    val supplyPeriods: Map<String, Long> = emptyMap(), val supplyStarts: Map<String, Long> = emptyMap(), val fundNavBps: Long = 10000, val fundHighWaterNavBps: Long = 10000) {
    init { require(roleId.isNotBlank() && version > 0 && marketPeakCents >= 0 && marketCostBasis.values.all { it >= 0 } && fundNavBps >= 0 && fundHighWaterNavBps >= 0) }
}

@Serializable
data class LifeSupplyRule(val id: String, val name: String, val periodDays: Int, val priceCents: Long,
    val accountId: String = "household", val enabled: Boolean = true) {
    init { require(id.isNotBlank() && name.length in 1..100 && periodDays in 1..365 && priceCents in 1..100000000) }
}

@Serializable
data class LifeContact(val id: String, val name: String, val occupation: String, val relationship: String,
    val history: String = "", val sharedInterests: List<String> = emptyList(), val lastContactAt: Long? = null,
    val contactPreference: String = "", val version: Long = 0) {
    init {
        require(id.isNotBlank() && name.length in 1..100 && occupation.length <= 200 && relationship.length <= 300 && history.length <= 2000)
        require(sharedInterests.size <= 20 && sharedInterests.all { it.length in 1..100 } && contactPreference.length <= 300 && version >= 0)
    }
}

@Serializable
data class LifeIdea(val id: String, val kind: String, val title: String, val detail: String, val createdAt: Long,
    val sourceEventId: String? = null, val status: String = "OPEN") {
    init {
        require(id.isNotBlank() && kind in setOf("WISH", "INSPIRATION", "COLLECTION") && title.length in 1..200 && detail.length <= 2000)
        require(status in setOf("OPEN", "FULFILLED", "ARCHIVED"))
    }
}

@Serializable
data class LifeEventBinding(val eventId: String, val trackId: String? = null, val projectId: String? = null,
    val projectStageId: String? = null, val workTemplateId: String? = null, val ruleSnapshot: LifeProgressRule? = null,
    val foodRequirements: Map<String, Int> = emptyMap(), val gateCheck: Boolean = false,
    val expectedProjectTrackId: String? = null, val settlement: LifeBindingSettlement? = null) {
    init {
        require(eventId.isNotBlank() && (trackId == null || projectId == null))
        require(projectId == null || projectStageId != null && expectedProjectTrackId != null)
        require(foodRequirements.size <= 20 && foodRequirements.all { it.key.isNotBlank() && it.value in 1..1000 })
        require((trackId == null && projectId == null) || ruleSnapshot != null)
    }
}

@Serializable
data class LifeBindingSettlement(val at: Long, val status: String, val progressApplied: Boolean = false,
    val foodShortages: Map<String, Int> = emptyMap()) {
    init { require(status in setOf("COMPLETED", "CANCELLED", "SKIPPED", "FAILED", "OUTCOME_MISSING", "STAGE_CHANGED")) }
}

@Entity(tableName = "life_world")
data class StoredLifeWorld(@PrimaryKey val roleId: String, val payload: String)
@Entity(tableName = "life_account", primaryKeys = ["roleId", "id"])
data class StoredLifeAccount(val roleId: String, val id: String, val payload: String)
@Entity(tableName = "life_ledger", primaryKeys = ["roleId", "id"], indices = [Index(value = ["roleId", "sequence"], unique = true)])
data class StoredLifeLedger(val roleId: String, val id: String, val sequence: Long, val payload: String)
@Entity(tableName = "life_order", primaryKeys = ["roleId", "id"])
data class StoredLifeOrder(val roleId: String, val id: String, val payload: String)
@Entity(tableName = "life_stock", primaryKeys = ["roleId", "id"])
data class StoredLifeStock(val roleId: String, val id: String, val payload: String)
@Entity(tableName = "life_economy_receipt", primaryKeys = ["roleId", "id"])
data class StoredEconomyReceipt(val roleId: String, val id: String, val payload: String)
@Entity(tableName = "life_track", primaryKeys = ["roleId", "id"])
data class StoredLifeTrack(val roleId: String, val id: String, val payload: String)
@Entity(tableName = "life_project", primaryKeys = ["roleId", "id"])
data class StoredLifeProject(val roleId: String, val id: String, val payload: String)
@Entity(tableName = "life_follow_up", primaryKeys = ["roleId", "id"])
data class StoredLifeFollowUp(val roleId: String, val id: String, val payload: String)
@Entity(tableName = "life_contact", primaryKeys = ["roleId", "id"])
data class StoredLifeContact(val roleId: String, val id: String, val payload: String)
@Entity(tableName = "life_idea", primaryKeys = ["roleId", "id"])
data class StoredLifeIdea(val roleId: String, val id: String, val payload: String)
@Entity(tableName = "life_event_binding", primaryKeys = ["roleId", "id"])
data class StoredLifeBinding(val roleId: String, val id: String, val payload: String)

@Dao
interface LifeWorldDao {
    @Query("DELETE FROM life_account WHERE roleId=:role") suspend fun clearAccounts(role: String)
    @Query("DELETE FROM life_ledger WHERE roleId=:role") suspend fun clearLedger(role: String)
    @Query("DELETE FROM life_order WHERE roleId=:role") suspend fun clearOrders(role: String)
    @Query("DELETE FROM life_stock WHERE roleId=:role") suspend fun clearStock(role: String)
    @Query("DELETE FROM life_economy_receipt WHERE roleId=:role") suspend fun clearReceipts(role: String)
    @Query("DELETE FROM life_track WHERE roleId=:role") suspend fun clearTracks(role: String)
    @Query("DELETE FROM life_project WHERE roleId=:role") suspend fun clearProjects(role: String)
    @Query("DELETE FROM life_follow_up WHERE roleId=:role") suspend fun clearOffers(role: String)
    @Query("DELETE FROM life_contact WHERE roleId=:role") suspend fun clearContacts(role: String)
    @Query("DELETE FROM life_idea WHERE roleId=:role") suspend fun clearIdeas(role: String)
    @Query("DELETE FROM life_event_binding WHERE roleId=:role") suspend fun clearBindings(role: String)
    @Query("DELETE FROM life_world WHERE roleId=:role") suspend fun clearWorld(role: String)
    suspend fun clearRole(role: String) {
        clearAccounts(role)
        clearLedger(role)
        clearOrders(role)
        clearStock(role)
        clearReceipts(role)
        clearTracks(role)
        clearProjects(role)
        clearOffers(role)
        clearContacts(role)
        clearIdeas(role)
        clearBindings(role)
        clearWorld(role)
    }

    @Query("SELECT * FROM life_world WHERE roleId=:role") fun observe(role: String): Flow<StoredLifeWorld?>
    @Query("SELECT * FROM life_world WHERE roleId=:role") suspend fun world(role: String): StoredLifeWorld?
    @Query("SELECT * FROM life_world") suspend fun worlds(): List<StoredLifeWorld>
    @Upsert suspend fun put(value: StoredLifeWorld)
    @Query("SELECT * FROM life_account WHERE roleId=:role ORDER BY id") suspend fun accounts(role: String): List<StoredLifeAccount>
    @Upsert suspend fun putAccounts(values: List<StoredLifeAccount>)
    @Query("SELECT * FROM life_ledger WHERE roleId=:role ORDER BY sequence") suspend fun ledger(role: String): List<StoredLifeLedger>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun addLedger(values: List<StoredLifeLedger>)
    @Query("SELECT * FROM life_order WHERE roleId=:role ORDER BY id") suspend fun orders(role: String): List<StoredLifeOrder>
    @Upsert suspend fun putOrders(values: List<StoredLifeOrder>)
    @Query("SELECT * FROM life_stock WHERE roleId=:role ORDER BY id") suspend fun stock(role: String): List<StoredLifeStock>
    @Upsert suspend fun putStock(values: List<StoredLifeStock>)
    @Query("SELECT * FROM life_economy_receipt WHERE roleId=:role ORDER BY id") suspend fun receipts(role: String): List<StoredEconomyReceipt>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun addReceipts(values: List<StoredEconomyReceipt>)
    @Query("SELECT * FROM life_track WHERE roleId=:role ORDER BY id") suspend fun tracks(role: String): List<StoredLifeTrack>
    @Upsert suspend fun putTracks(values: List<StoredLifeTrack>)
    @Query("SELECT * FROM life_project WHERE roleId=:role ORDER BY id") suspend fun projects(role: String): List<StoredLifeProject>
    @Upsert suspend fun putProjects(values: List<StoredLifeProject>)
    @Query("SELECT * FROM life_follow_up WHERE roleId=:role ORDER BY id") suspend fun offers(role: String): List<StoredLifeFollowUp>
    @Upsert suspend fun putOffers(values: List<StoredLifeFollowUp>)
    @Query("SELECT * FROM life_contact WHERE roleId=:role ORDER BY id") suspend fun contacts(role: String): List<StoredLifeContact>
    @Upsert suspend fun putContacts(values: List<StoredLifeContact>)
    @Query("SELECT * FROM life_idea WHERE roleId=:role ORDER BY id") suspend fun ideas(role: String): List<StoredLifeIdea>
    @Upsert suspend fun putIdeas(values: List<StoredLifeIdea>)
    @Query("SELECT * FROM life_event_binding WHERE roleId=:role ORDER BY id") suspend fun bindings(role: String): List<StoredLifeBinding>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun addBindings(values: List<StoredLifeBinding>)
    @Update suspend fun updateBindings(values: List<StoredLifeBinding>)
}

internal object LifeWorldSchema {
    fun create(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE life_run ADD COLUMN httpStatus INTEGER")
        db.execSQL("ALTER TABLE life_run ADD COLUMN reasoningLevel TEXT")
        db.execSQL("ALTER TABLE life_run ADD COLUMN finishReason TEXT")
        db.execSQL("CREATE TABLE IF NOT EXISTS life_world (roleId TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)")
        listOf("life_account", "life_order", "life_stock", "life_economy_receipt", "life_track", "life_project",
            "life_follow_up", "life_contact", "life_idea", "life_event_binding").forEach { table ->
            db.execSQL("CREATE TABLE IF NOT EXISTS $table (roleId TEXT NOT NULL, id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(roleId, id))")
        }
        db.execSQL("CREATE TABLE IF NOT EXISTS life_ledger (roleId TEXT NOT NULL, id TEXT NOT NULL, sequence INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(roleId, id))")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_life_ledger_roleId_sequence ON life_ledger(roleId, sequence)")
    }
}
