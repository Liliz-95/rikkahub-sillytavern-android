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
    @Query("SELECT * FROM life_voice ORDER BY sentAt DESC") fun observeVoice(): Flow<List<LifeVoice>>
    @Query("SELECT * FROM life_voice") suspend fun allVoice(): List<LifeVoice>
    @Query("SELECT * FROM life_voice WHERE id=:id") suspend fun voice(id: String): LifeVoice?
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertVoice(voice: LifeVoice)
    @Update suspend fun updateVoice(voice: LifeVoice)
    @Query("UPDATE life_voice SET status='CANCELLED', errorCode='CONFIG_CHANGED' WHERE roleId=:roleId AND status IN ('QUEUED','GENERATING')")
    suspend fun cancelVoice(roleId: String)
    @Query("SELECT * FROM life_joint_source WHERE roleId=:roleId ORDER BY windowId, position")
    suspend fun jointSources(roleId: String): List<StoredJointSource>
    @Query("DELETE FROM life_joint_source WHERE roleId=:roleId AND windowId=:windowId")
    suspend fun deleteJointWindow(roleId: String, windowId: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putJointSources(rows: List<StoredJointSource>)
    @Query("SELECT * FROM life_joint_candidate WHERE roleId=:roleId ORDER BY id")
    suspend fun jointCandidates(roleId: String): List<StoredJointCandidate>
    @Query("DELETE FROM life_joint_candidate WHERE roleId=:roleId AND id=:id")
    suspend fun deleteJointCandidate(roleId: String, id: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putJointCandidate(row: StoredJointCandidate)
}

data class LifeRunSummary(val mode: String, val status: String, val day: String, val reservedTokens: Int, val actualTokens: Int?)
data class LifeSocialOverview(val subjective: SubjectiveState = SubjectiveState(), val items: List<JointItem> = emptyList(),
    val pendingCandidates: Int = 0, val sequence: Long = 0, val cursor: Long = 0,
    val batchMessages: Int = 20, val intervalMillis: Long = 7200000)
data class LifeOverview(val roleId: String, val enabled: Boolean, val configVersion: Long,
    val configuration: LifeConfiguration, val events: List<VisibleEvent>, val monthlySummary: String)
data class LifeModelResult(val events: List<LifeEvent> = emptyList(), val monthlySummary: String? = null,
    val opportunities: List<LifeOpportunity> = emptyList(), val evaluation: ExperienceDecision? = null,
    val jointItems: List<JointItem> = emptyList(), val jointResults: List<JointClassification> = emptyList(),
    val jointThroughSequence: Long? = null, val voiceText: String? = null)

@Serializable
private data class LifeArchive(val version: Int = 1, val states: List<LifeState>, val runs: List<LifeRun>,
    val voice: List<LifeVoice> = emptyList())

/** Separate database: never changes or substitutes the official chat database. */
@Database(entities = [StoredLifeState::class, LifeRun::class, LifeVoice::class, StoredJointSource::class, StoredJointCandidate::class], version = 4, exportSchema = true)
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
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS life_voice (id TEXT NOT NULL PRIMARY KEY, roleId TEXT NOT NULL, runId TEXT NOT NULL, day TEXT NOT NULL, epoch INTEGER NOT NULL, text TEXT NOT NULL, sentAt INTEGER NOT NULL, placeId TEXT, reservedCharacters INTEGER NOT NULL, status TEXT NOT NULL, audioPath TEXT, durationMillis INTEGER, `read` INTEGER NOT NULL, errorCode TEXT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_life_voice_roleId_day ON life_voice(roleId, day)")
                db.execSQL("CREATE TABLE IF NOT EXISTS life_joint_source (roleId TEXT NOT NULL, windowId TEXT NOT NULL, messageId TEXT NOT NULL, position INTEGER NOT NULL, digest TEXT NOT NULL, sequence INTEGER NOT NULL, PRIMARY KEY(roleId, windowId, messageId))")
                db.execSQL("CREATE TABLE IF NOT EXISTS life_joint_candidate (roleId TEXT NOT NULL, id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(roleId, id))")
            }
        }
        @Volatile private var instance: LifeDatabase? = null
        fun open(context: Context, name: String): LifeDatabase =
            Room.databaseBuilder(context.applicationContext, LifeDatabase::class.java, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build()
        fun get(context: Context): LifeDatabase = instance ?: synchronized(this) {
            instance ?: open(context, NAME).also { instance = it }
        }
    }
}

class LifeRepository(private val db: LifeDatabase) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val states: Flow<List<LifeState>> = db.dao().observe().map {
        db.withTransaction { db.dao().states().map { decode(it) } }
    }
    val voice: Flow<List<LifeVoice>> = db.dao().observeVoice()
    fun social(roleId: String): Flow<LifeSocialOverview> = states.map { values ->
        val state = values.find { it.roleId == roleId } ?: LifeState(roleId)
        LifeSocialOverview(state.subjective, state.joint.items, state.joint.candidates.count { it.revision != it.settledRevision },
            state.joint.sequence, state.joint.cursor, state.joint.batchMessages, state.joint.intervalMillis)
    }
    /** Foreground data boundary: no hidden outcome/roll/private run input exists in this DTO. */
    val overviews: Flow<List<LifeOverview>> = states.map { values ->
        val now = System.currentTimeMillis()
        values.map { LifeOverview(it.roleId, it.enabled, it.configVersion, it.configuration, EventEngine.visibleEvents(it, now), it.monthlySummary) }
    }
    fun runs(roleId: String): Flow<List<LifeRunSummary>> = db.dao().observeRuns(roleId).map { runs ->
        runs.map { LifeRunSummary(it.mode, it.status, it.day, it.reservedTokens, it.actualTokens) }
    }
    private suspend fun decode(row: StoredLifeState): LifeState {
        val state = json.decodeFromString<LifeState>(row.payload)
        val sources = db.dao().jointSources(row.roleId)
        val windows = sources.groupBy { it.windowId }.map { (id, rows) ->
            JointWindow(id, rows.map { JointMessageRef(it.messageId, it.digest, it.sequence) })
        }
        val candidates = db.dao().jointCandidates(row.roleId).map { json.decodeFromString<JointCandidate>(it.payload) }
        return state.copy(joint = state.joint.copy(windows = (state.joint.windows + windows).distinctBy { it.id },
            candidates = (state.joint.candidates + candidates).distinctBy { it.id }))
    }
    private suspend fun read(roleId: String) = db.dao().state(roleId)?.let { decode(it) } ?: LifeState(roleId)
    private suspend fun write(state: LifeState) {
        val stored = state.copy(joint = state.joint.copy(windows = emptyList(), candidates = emptyList()))
        db.dao().put(StoredLifeState(state.roleId, json.encodeToString(LifeState.serializer(), stored)))
        val previous = db.dao().jointSources(state.roleId).groupBy { it.windowId }
        val desired = state.joint.windows.associate { window -> window.id to window.messages.mapIndexed { index, message ->
            StoredJointSource(state.roleId, window.id, message.id, index, message.digest, message.sequence)
        } }
        (previous.keys + desired.keys).forEach { window ->
            if (previous[window].orEmpty() != desired[window].orEmpty()) {
                db.dao().deleteJointWindow(state.roleId, window)
                if (!desired[window].isNullOrEmpty()) db.dao().putJointSources(desired.getValue(window))
            }
        }
        val oldCandidates = db.dao().jointCandidates(state.roleId).associateBy { it.id }
        val nextCandidates = state.joint.candidates.associate { it.id to StoredJointCandidate(state.roleId, it.id, json.encodeToString(JointCandidate.serializer(), it)) }
        oldCandidates.keys.filter { it !in nextCandidates }.forEach { db.dao().deleteJointCandidate(state.roleId, it) }
        nextCandidates.values.filter { it != oldCandidates[it.id] }.forEach { db.dao().putJointCandidate(it) }
    }
    suspend fun exportBackup(): String = db.withTransaction {
        json.encodeToString(LifeArchive.serializer(), LifeArchive(states = db.dao().states().map { decode(it) }, runs = db.dao().allRuns(),
            voice = db.dao().allVoice().map { it.copy(audioPath = null, status = "TEXT_ONLY") }))
    }
    /** Used only on a new staging database, before the common atomic restore journal publishes it. */
    suspend fun importBackup(contents: String) = db.withTransaction {
        val archive = json.decodeFromString<LifeArchive>(contents)
        require(archive.version == 1)
        require(archive.states.map { it.roleId }.distinct().size == archive.states.size)
        require(archive.runs.map { it.id }.distinct().size == archive.runs.size)
        require(db.dao().states().isEmpty() && db.dao().allRuns().isEmpty() && db.dao().allVoice().isEmpty())
        val roles = archive.states.map { it.roleId }.toSet()
        archive.runs.forEach { run ->
            require(run.roleId in roles && run.reservedTokens > 0 && (run.actualTokens ?: 0) >= 0)
            require(run.mode in LifeMode.entries.map { it.name })
            db.dao().insert(run)
        }
        archive.states.forEach { write(it.copy(enabled = false, epoch = it.epoch + 1)) }
        require(archive.voice.map { it.id }.distinct().size == archive.voice.size)
        archive.voice.forEach { require(it.roleId in roles); db.dao().insertVoice(it.copy(audioPath = null, status = "TEXT_ONLY")) }
    }
    suspend fun snapshot(roleId: String, now: Long): String = db.withTransaction {
        // Foreground snapshots never load full-history joint indexes or evidence bodies.
        val state = db.dao().state(roleId)?.let { json.decodeFromString<LifeState>(it.payload) } ?: LifeState(roleId)
        if (!state.enabled) return@withTransaction ""
        val advanced = EventEngine.advance(state, now)
        if (advanced != state) db.dao().put(StoredLifeState(roleId, json.encodeToString(LifeState.serializer(), advanced)))
        StateSnapshotBuilder.build(advanced, now)
    }
    suspend fun jointSnapshot(roleId: String, now: Long): String = db.withTransaction {
        val state = db.dao().state(roleId)?.let { json.decodeFromString<LifeState>(it.payload) } ?: LifeState(roleId)
        if (state.enabled) JointEngine.injection(state.joint, now) else ""
    }
    suspend fun change(roleId: String, transform: (LifeState) -> LifeState): LifeState = db.withTransaction {
        val old = read(roleId)
        transform(old).also {
            require(it.roleId == roleId)
            if (it != old) {
                write(it)
                if (it.epoch != old.epoch) db.dao().cancelVoice(roleId)
            }
        }
    }
    suspend fun advanceAll(now: Long, enqueueReflections: Boolean = true): List<LifeState> = db.withTransaction {
            db.dao().states().map { row ->
                val old = decode(row)
                val advanced = EventEngine.advance(old, now)
                val next = if (advanced.enabled && enqueueReflections) LifeExperience.enqueueEvents(advanced, now) else advanced
                if (old != next) write(next)
                next
            }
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
        opportunities: List<LifeOpportunity> = emptyList(), evaluation: ExperienceDecision? = null,
        jointItems: List<JointItem> = emptyList(), jointResults: List<JointClassification> = emptyList(),
        jointThroughSequence: Long? = null, voiceText: String? = null): Boolean = db.withTransaction {
        require(actualTokens >= 0)
        val run = db.dao().run(runId) ?: return@withTransaction false
        if (run.status != "RESERVED") return@withTransaction false
        var state = read(run.roleId)
        val valid = state.enabled && state.epoch == run.epoch && state.configVersion == run.configVersion
        if (valid) {
            if (voiceText != null) {
                require(run.mode == "MAIN_ACTION" && voiceText.length in 1..2000)
                val used = db.dao().allVoice().filter { it.roleId == run.roleId && it.day == run.day }.sumOf { it.reservedCharacters.toLong() }
                if (state.configuration.voiceEnabled && used + voiceText.length <= state.configuration.voiceDailyCharacters) {
                    val now = System.currentTimeMillis()
                    val place = state.events.find { it.status == EventStatus.RUNNING && it.category != "FREE_WINDOW" && it.startsAt <= now && now < it.endsAt }?.placeId
                    db.dao().insertVoice(LifeVoice("${run.id}:voice", run.roleId, run.id, run.day, run.epoch, voiceText, now, place, voiceText.length))
                }
            }
            if (evaluation != null) {
                require(run.mode in setOf("MAIN_ACTION", "MAIN_REFLECT"))
                val now = System.currentTimeMillis()
                val decision = if (run.mode == "MAIN_ACTION" && evaluation.requestId == "SELF") {
                    val key = "${run.id}:self"
                    state = LifeExperience.enqueue(state, ExperienceRequest(key, key, "主模型在既有行动窗口自主审视自己的偏好与主观状态；不推断用户未表达的情绪。", createdAt = now), now)
                    evaluation.copy(requestId = key)
                } else evaluation
                state = LifeExperience.apply(state, decision, now)
            }
            if (jointItems.isNotEmpty()) {
                require(run.mode == "MAIN_ACTION" && jointItems.size <= 3)
                jointItems.forEach { item ->
                    require(state.joint.items.none { it.id == item.id })
                    state = state.copy(joint = JointEngine.put(state.joint, item))
                }
            }
            if (jointResults.isNotEmpty() || jointThroughSequence != null) {
                require(run.mode == "FAST_JOINT" && jointThroughSequence != null && events.isEmpty())
                state = state.copy(joint = JointEngine.apply(state.joint, jointResults, jointThroughSequence))
            }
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
            events.forEach { event ->
                if (event.sharedBackground && state.events.none { it.id == event.id })
                    require(run.mode == "MAIN_ACTION" && state.configuration.sharedBackgroundEnabled && event.outcome == null)
                state = EventEngine.acceptPlannedEvent(state, run.epoch, run.configVersion, event)
            }
            write(state)
        }
        db.dao().update(run.copy(actualTokens = actualTokens, status = if (valid) "COMPLETED" else "STALE"))
        valid
    }

    suspend fun claimVoice(id: String): Pair<LifeVoice, String>? = db.withTransaction {
        val voice = db.dao().voice(id) ?: return@withTransaction null
        val state = read(voice.roleId)
        if (voice.status != "QUEUED" || !state.enabled || !state.configuration.voiceEnabled || state.epoch != voice.epoch) return@withTransaction null
        val claimed = voice.copy(status = "GENERATING")
        db.dao().updateVoice(claimed)
        claimed to state.configuration.voiceProviderId
    }
    suspend fun finishVoice(id: String, path: String?, durationMillis: Long?, errorCode: String?): Boolean = db.withTransaction {
        val voice = db.dao().voice(id) ?: return@withTransaction false
        val state = read(voice.roleId)
        if (voice.status != "GENERATING" || !state.enabled || !state.configuration.voiceEnabled || state.epoch != voice.epoch) return@withTransaction false
        require((path != null) != (errorCode != null))
        db.dao().updateVoice(voice.copy(status = if (path != null) "READY" else "FAILED", audioPath = path,
            durationMillis = durationMillis, errorCode = errorCode))
        true
    }
}
