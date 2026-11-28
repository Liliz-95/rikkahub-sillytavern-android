package cn.linchuan.life

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.Serializable

@Entity(tableName = "life_state")
data class StoredLifeState(@PrimaryKey val roleId: String, val payload: String)

@Entity(tableName = "life_run", indices = [Index(value = ["roleId", "day"])])
@Serializable
data class LifeRun(
    @PrimaryKey val id: String,
    val roleId: String,
    val day: String,
    val mode: String,
    val epoch: Long,
    val configVersion: Long,
    val reservedTokens: Int,
    val actualTokens: Int? = null,
    val status: String = "RESERVED",
    @ColumnInfo(defaultValue = "''") val privateInput: String = ""
)

@Dao
interface LifeDao {
    @Query("SELECT * FROM life_state") fun observe(): Flow<List<StoredLifeState>>
    @Query("SELECT * FROM life_state") suspend fun states(): List<StoredLifeState>
    @Query("SELECT * FROM life_state WHERE roleId=:roleId") suspend fun state(roleId: String): StoredLifeState?
    @Upsert suspend fun put(state: StoredLifeState)
    @Query("SELECT * FROM life_run WHERE id=:id") suspend fun run(id: String): LifeRun?
    @Query("SELECT * FROM life_run WHERE roleId=:roleId AND day=:day")
    suspend fun runs(roleId: String, day: String): List<LifeRun>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insert(run: LifeRun)
    @Update suspend fun update(run: LifeRun)
    @Query("SELECT * FROM life_run") suspend fun allRuns(): List<LifeRun>
    @Query("SELECT * FROM life_run WHERE roleId=:roleId ORDER BY rowid DESC LIMIT 10")
    fun observeRuns(roleId: String): Flow<List<LifeRun>>
}

data class LifeRunSummary(val mode: String, val status: String, val day: String, val reservedTokens: Int, val actualTokens: Int?)
data class LifeOverview(val roleId: String, val enabled: Boolean, val configVersion: Long,
    val configuration: LifeConfiguration, val events: List<VisibleEvent>, val monthlySummary: String)
data class LifeModelResult(val events: List<LifeEvent> = emptyList(), val monthlySummary: String? = null,
    val opportunities: List<LifeOpportunity> = emptyList())

@Serializable
private data class LifeArchive(val version: Int = 1, val states: List<LifeState>, val runs: List<LifeRun>)

/** Separate database: never changes or substitutes the official chat database. */
@Database(entities = [StoredLifeState::class, LifeRun::class], version = 3, exportSchema = true)
abstract class LifeDatabase : RoomDatabase() {
    abstract fun dao(): LifeDao

    companion object {
        const val NAME = "linchuan-life.db"
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS life_run (id TEXT NOT NULL PRIMARY KEY, roleId TEXT NOT NULL, day TEXT NOT NULL, mode TEXT NOT NULL, epoch INTEGER NOT NULL, configVersion INTEGER NOT NULL, reservedTokens INTEGER NOT NULL, actualTokens INTEGER, status TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_life_run_roleId_day ON life_run(roleId, day)")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE life_run ADD COLUMN privateInput TEXT NOT NULL DEFAULT ''")
            }
        }
        @Volatile private var instance: LifeDatabase? = null
        fun open(context: Context, name: String): LifeDatabase =
            Room.databaseBuilder(context.applicationContext, LifeDatabase::class.java, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()
        fun get(context: Context): LifeDatabase = instance ?: synchronized(this) {
            instance ?: open(context, NAME).also { instance = it }
        }
    }
}

class LifeRepository(private val db: LifeDatabase) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val states: Flow<List<LifeState>> = db.dao().observe().map { rows -> rows.map { decode(it) } }
    /** Foreground data boundary: no hidden outcome/roll/private run input exists in this DTO. */
    val overviews: Flow<List<LifeOverview>> = states.map { values ->
        val now = System.currentTimeMillis()
        values.map { LifeOverview(it.roleId, it.enabled, it.configVersion, it.configuration, EventEngine.visibleEvents(it, now), it.monthlySummary) }
    }
    fun runs(roleId: String): Flow<List<LifeRunSummary>> = db.dao().observeRuns(roleId).map { runs ->
        runs.map { LifeRunSummary(it.mode, it.status, it.day, it.reservedTokens, it.actualTokens) }
    }
    private fun decode(row: StoredLifeState): LifeState = json.decodeFromString<LifeState>(row.payload)
    private suspend fun read(roleId: String) = db.dao().state(roleId)?.let(::decode) ?: LifeState(roleId)
    private suspend fun write(state: LifeState) = db.dao().put(StoredLifeState(state.roleId, json.encodeToString(LifeState.serializer(), state)))
    suspend fun exportBackup(): String = db.withTransaction {
        json.encodeToString(LifeArchive.serializer(), LifeArchive(states = db.dao().states().map(::decode), runs = db.dao().allRuns()))
    }
    /** Used only on a new staging database, before the common atomic restore journal publishes it. */
    suspend fun importBackup(contents: String) = db.withTransaction {
        val archive = json.decodeFromString<LifeArchive>(contents)
        require(archive.version == 1)
        require(archive.states.map { it.roleId }.distinct().size == archive.states.size)
        require(archive.runs.map { it.id }.distinct().size == archive.runs.size)
        require(db.dao().states().isEmpty() && db.dao().allRuns().isEmpty())
        val roles = archive.states.map { it.roleId }.toSet()
        archive.runs.forEach { run ->
            require(run.roleId in roles && run.reservedTokens > 0 && (run.actualTokens ?: 0) >= 0)
            require(run.mode in LifeMode.entries.map { it.name })
            db.dao().insert(run)
        }
        archive.states.forEach { write(it.copy(enabled = false, epoch = it.epoch + 1)) }
    }
    suspend fun snapshot(roleId: String, now: Long): String = db.withTransaction {
        val state = read(roleId)
        if (!state.enabled) return@withTransaction ""
        val advanced = EventEngine.advance(state, now)
        if (advanced != state) write(advanced)
        StateSnapshotBuilder.build(advanced, now)
    }
    suspend fun change(roleId: String, transform: (LifeState) -> LifeState): LifeState = db.withTransaction {
        transform(read(roleId)).also { require(it.roleId == roleId); write(it) }
    }
    suspend fun advanceAll(now: Long): List<LifeState> = db.withTransaction {
        db.dao().states().map { row -> EventEngine.advance(decode(row), now).also { write(it) } }
    }
    /** Reserve before any network request; uncertain results retain their reservation, never auto retry. */
    suspend fun reserve(run: LifeRun, dailyCalls: Int, dailyTokens: Int): Boolean = db.withTransaction {
        val state = read(run.roleId)
        if (!state.enabled || state.epoch != run.epoch || state.configVersion != run.configVersion ||
            run.reservedTokens <= 0 || db.dao().run(run.id) != null) return@withTransaction false
        require(run.mode in LifeMode.entries.map { it.name } && run.mode != "FRONT_CHAT")
        val used = db.dao().runs(run.roleId, run.day).filter { it.mode.startsWith("FAST_") == run.mode.startsWith("FAST_") }
        if (used.size >= dailyCalls || used.sumOf { (it.actualTokens ?: it.reservedTokens).toLong() } + run.reservedTokens > dailyTokens) return@withTransaction false
        if (run.mode == "FAST_DAY" && used.any { it.mode == run.mode }) return@withTransaction false
        db.dao().insert(run)
        true
    }
    suspend fun complete(runId: String, actualTokens: Int, events: List<LifeEvent>, monthlySummary: String? = null,
        opportunities: List<LifeOpportunity> = emptyList()): Boolean = db.withTransaction {
        require(actualTokens >= 0)
        val run = db.dao().run(runId) ?: return@withTransaction false
        if (run.status != "RESERVED") return@withTransaction false
        var state = read(run.roleId)
        val valid = state.enabled && state.epoch == run.epoch && state.configVersion == run.configVersion
        if (valid) {
            if (opportunities.isNotEmpty()) {
                require(run.mode.startsWith("FAST_") && opportunities.size <= 16 && opportunities.all { it.sourceRunId == run.id })
                state = state.copy(opportunities = (state.opportunities + opportunities).distinctBy { it.id })
            }
            val accepted = events.filter { event -> state.events.none { it.id == event.id } }.mapNotNull { it.opportunityId }.toSet()
            if (accepted.isNotEmpty()) {
                require(run.mode == "MAIN_ACTION")
                require(accepted.all { id -> state.opportunities.any { it.id == id && it.status == "OPEN" } })
                state = state.copy(opportunities = state.opportunities.map {
                    if (it.id in accepted) it.copy(status = "ACCEPTED") else it
                })
            }
            if (run.mode == "FAST_DAY") state = state.copy(lastPlannedDay = run.day)
            if (monthlySummary != null) {
                require(run.mode == "FAST_MONTH" && monthlySummary.length in 1..2000 && events.isEmpty())
                state = state.copy(monthlySummary = monthlySummary)
            }
            events.forEach { state = EventEngine.acceptPlannedEvent(state, run.epoch, run.configVersion, it) }
            write(state)
        }
        db.dao().update(run.copy(actualTokens = actualTokens, status = if (valid) "COMPLETED" else "STALE"))
        valid
    }
}
