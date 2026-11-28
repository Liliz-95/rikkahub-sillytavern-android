package cn.linchuan.life

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

@Entity(tableName = "life_state")
data class StoredLifeState(@PrimaryKey val roleId: String, val payload: String)

@Entity(tableName = "life_run", indices = [Index(value = ["roleId", "day"])])
data class LifeRun(
    @PrimaryKey val id: String,
    val roleId: String,
    val day: String,
    val mode: String,
    val epoch: Long,
    val configVersion: Long,
    val reservedTokens: Int,
    val actualTokens: Int? = null,
    val status: String = "RESERVED"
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
}

/** Separate database: never changes or substitutes the official chat database. */
@Database(entities = [StoredLifeState::class, LifeRun::class], version = 2, exportSchema = true)
abstract class LifeDatabase : RoomDatabase() {
    abstract fun dao(): LifeDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS life_run (id TEXT NOT NULL PRIMARY KEY, roleId TEXT NOT NULL, day TEXT NOT NULL, mode TEXT NOT NULL, epoch INTEGER NOT NULL, configVersion INTEGER NOT NULL, reservedTokens INTEGER NOT NULL, actualTokens INTEGER, status TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_life_run_roleId_day ON life_run(roleId, day)")
            }
        }
        @Volatile private var instance: LifeDatabase? = null
        fun get(context: Context): LifeDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, LifeDatabase::class.java, "linchuan-life.db")
                .addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}

class LifeRepository(private val db: LifeDatabase) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val states: Flow<List<LifeState>> = db.dao().observe().map { rows -> rows.map { decode(it) } }
    private fun decode(row: StoredLifeState): LifeState = json.decodeFromString<LifeState>(row.payload)
    private suspend fun read(roleId: String) = db.dao().state(roleId)?.let(::decode) ?: LifeState(roleId)
    private suspend fun write(state: LifeState) = db.dao().put(StoredLifeState(state.roleId, json.encodeToString(LifeState.serializer(), state)))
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
    suspend fun complete(runId: String, actualTokens: Int, events: List<LifeEvent>): Boolean = db.withTransaction {
        require(actualTokens >= 0)
        val run = db.dao().run(runId) ?: return@withTransaction false
        if (run.status != "RESERVED") return@withTransaction false
        var state = read(run.roleId)
        val valid = state.enabled && state.epoch == run.epoch && state.configVersion == run.configVersion
        if (valid) {
            events.forEach { state = EventEngine.acceptPlannedEvent(state, run.epoch, run.configVersion, it) }
            write(state)
        }
        db.dao().update(run.copy(actualTokens = actualTokens, status = if (valid) "COMPLETED" else "STALE"))
        valid
    }
}
