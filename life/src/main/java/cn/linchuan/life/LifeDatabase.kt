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
    @ColumnInfo(defaultValue = "''") val privateInput: String = "",
    @ColumnInfo(defaultValue = "'SIMULATION'") val purpose: String = "SIMULATION",
    @ColumnInfo(defaultValue = "0") val createdAt: Long = 0,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    @ColumnInfo(defaultValue = "''") val modelId: String = "",
    @ColumnInfo(defaultValue = "''") val modelName: String = "",
    @ColumnInfo(defaultValue = "''") val providerId: String = "",
    val requestId: String? = null,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    @ColumnInfo(defaultValue = "0") val inputBytes: Int = 0,
    @ColumnInfo(defaultValue = "0") val outputLimit: Int = 0,
    val errorCode: String? = null,
    val errorDetail: String? = null,
    val retryOf: String? = null,
    val responseId: String? = null,
    val responseModel: String? = null,
    val httpStatus: Int? = null,
    val reasoningLevel: String? = null,
    val finishReason: String? = null
)

@Dao
interface LifeDao {
    @Query("DELETE FROM life_voice WHERE roleId=:role") suspend fun clearRoleVoices(role: String)
    @Query("DELETE FROM life_voice_reference WHERE roleId=:role") suspend fun clearRoleVoiceReferences(role: String)
    @Query("DELETE FROM life_run WHERE roleId=:role AND day!=:day") suspend fun clearPastRuns(role: String,day: String)
    @Query("UPDATE life_run SET privateInput='' WHERE roleId=:role") suspend fun clearRunInputs(role: String)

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
    @Query("SELECT * FROM life_voice_reference") suspend fun voiceReferences(): List<LifeVoiceReference>
    @Upsert suspend fun putVoiceReference(reference: LifeVoiceReference)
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

data class LifeRunSummary(val id: String, val mode: String, val status: String, val day: String, val reservedTokens: Int,
    val actualTokens: Int?, val purpose: String, val createdAt: Long, val startedAt: Long?, val finishedAt: Long?,
    val modelId: String, val modelName: String, val providerId: String, val requestId: String?,
    val promptTokens: Int?, val completionTokens: Int?, val inputBytes: Int, val outputLimit: Int,
    val errorCode: String?, val errorDetail: String?, val retryOf: String?, val responseId: String?, val responseModel: String?,
    val httpStatus: Int?, val reasoningLevel: String?, val finishReason: String?)
data class LifeSocialOverview(val subjective: SubjectiveState = SubjectiveState(), val items: List<JointItem> = emptyList(),
    val pendingCandidates: Int = 0, val sequence: Long = 0, val cursor: Long = 0,
    val batchMessages: Int = 20, val intervalMillis: Long = 7200000)
data class LifeOverview(val roleId: String, val enabled: Boolean, val configVersion: Long,
    val configuration: LifeConfiguration, val events: List<VisibleEvent>, val monthlySummary: String)
data class LifeModelResult(val events: List<LifeEvent> = emptyList(), val monthlySummary: String? = null,
    val opportunities: List<LifeOpportunity> = emptyList(), val evaluation: ExperienceDecision? = null,
    val jointItems: List<JointItem> = emptyList(), val jointResults: List<JointClassification> = emptyList(),
    val jointThroughSequence: Long? = null, val voiceText: String? = null,
    val worldCommands: List<LifeWorldCommand> = emptyList(), val worldBindings: List<LifeEventBinding> = emptyList(),
    val deliveries: List<LifeDeliveryPlan> = emptyList(),
    val followUpProposals: List<LifeFollowUpProposal> = emptyList(), val followUpDecisions: List<LifeFollowUpDecision> = emptyList(),
    val followUpResponses: List<LifeFollowUpResponse> = emptyList(),
    val photoDecisions: List<LifePhotoDecision> = emptyList(), val webSearches: List<LifeWebIntent> = emptyList())

@Serializable
private data class LifeArchive(val version: Int = 4, val states: List<LifeState>, val runs: List<LifeRun>,
    val voice: List<LifeVoice> = emptyList(), val worlds: List<LifeWorldSave> = emptyList(),
    val voiceReferences: List<LifeVoiceReference> = emptyList(),
    val photos: List<LifePhoto> = emptyList(), val web: List<LifeWebRecord> = emptyList())

/** Separate database: never changes or substitutes the official chat database. */
@Database(entities = [StoredLifeState::class, LifeRun::class, LifeVoice::class, StoredJointSource::class, StoredJointCandidate::class,
    StoredLifeWorld::class, StoredLifeAccount::class, StoredLifeLedger::class, StoredLifeOrder::class, StoredLifeStock::class,
    StoredEconomyReceipt::class, StoredLifeTrack::class, StoredLifeProject::class, StoredLifeFollowUp::class,
    StoredLifeContact::class, StoredLifeIdea::class, StoredLifeBinding::class, LifeVoiceReference::class, StoredLifePhoto::class, StoredLifeWeb::class], version = 7, exportSchema = true)
abstract class LifeDatabase : RoomDatabase() {
    abstract fun dao(): LifeDao
    abstract fun worldDao(): LifeWorldDao
    abstract fun mediaDao(): LifeMediaDao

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
                listOf("purpose TEXT NOT NULL DEFAULT 'SIMULATION'", "createdAt INTEGER NOT NULL DEFAULT 0",
                    "startedAt INTEGER", "finishedAt INTEGER", "modelId TEXT NOT NULL DEFAULT ''",
                    "modelName TEXT NOT NULL DEFAULT ''", "providerId TEXT NOT NULL DEFAULT ''", "requestId TEXT",
                    "promptTokens INTEGER", "completionTokens INTEGER", "inputBytes INTEGER NOT NULL DEFAULT 0",
                    "outputLimit INTEGER NOT NULL DEFAULT 0", "errorCode TEXT", "errorDetail TEXT", "retryOf TEXT", "responseId TEXT", "responseModel TEXT").forEach {
                    db.execSQL("ALTER TABLE life_run ADD COLUMN $it")
                }
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) = LifeWorldSchema.create(db)
        }
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS life_voice_reference (messageId TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, voiceId TEXT NOT NULL, roleId TEXT NOT NULL, text TEXT NOT NULL, sentAt INTEGER NOT NULL)")
            }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) = LifeMediaSchema.create(db)
        }
        @Volatile private var instance: LifeDatabase? = null
        fun open(context: Context, name: String): LifeDatabase =
            Room.databaseBuilder(context.applicationContext, LifeDatabase::class.java, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7).build()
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
        runs.map { LifeRunSummary(it.id, it.mode, it.status, it.day, it.reservedTokens, it.actualTokens,
            it.purpose, it.createdAt, it.startedAt, it.finishedAt, it.modelId, it.modelName, it.providerId, it.requestId,
            it.promptTokens, it.completionTokens, it.inputBytes, it.outputLimit, it.errorCode, it.errorDetail, it.retryOf, it.responseId, it.responseModel,
            it.httpStatus, it.reasoningLevel, it.finishReason) }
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
    suspend fun exportBackup(includeAudio: Boolean = false): String = db.withTransaction {
        json.encodeToString(LifeArchive.serializer(), LifeArchive(states = db.dao().states().map { decode(it) }, runs = db.dao().allRuns(),
            voice = db.dao().allVoice().map { voice ->
                val name = if (includeAudio && voice.status == "READY") voice.audioPath?.let { java.io.File(it).name } else null
                voice.copy(audioPath = name, status = if (name != null) "READY" else "TEXT_ONLY")
            }, worlds = LifeWorldRepository(db).exportAll(), voiceReferences = db.dao().voiceReferences(),
            photos = LifeMediaRepository(db).photos().map { it.copy(fileName = if(includeAudio) it.fileName else null) },
            web = LifeMediaRepository(db).web()))
    }
    /** Used only on a new staging database, before the common atomic restore journal publishes it. */
    suspend fun importBackup(contents: String, stagedAudio: java.io.File? = null, publishedAudio: java.io.File? = null, stagedImages: java.io.File? = null) = db.withTransaction {
        val archive = json.decodeFromString<LifeArchive>(contents)
        require(archive.version in 1..4)
        require(archive.states.map { it.roleId }.distinct().size == archive.states.size)
        require(archive.runs.map { it.id }.distinct().size == archive.runs.size)
        require(db.dao().states().isEmpty() && db.dao().allRuns().isEmpty() && db.dao().allVoice().isEmpty() && db.worldDao().worlds().isEmpty())
        val roles = archive.states.map { it.roleId }.toSet()
        archive.runs.forEach { run ->
            require(run.roleId in roles && run.reservedTokens > 0 && (run.actualTokens ?: 0) >= 0)
            require(run.mode in LifeMode.entries.map { it.name })
            db.dao().insert(if (run.status in setOf("RESERVED", "RUNNING", "RECEIVED")) run.copy(status = "FAILED",
                finishedAt = System.currentTimeMillis(), errorCode = "RESTORED_UNCERTAIN",
                errorDetail = "备份恢复时原请求结果未确认，未恢复付费调用，保留原预留及已知用量。") else run)
        }
        archive.states.forEach { write(it.copy(enabled = false, epoch = it.epoch + 1)) }
        require(archive.voice.map { it.id }.distinct().size == archive.voice.size)
        archive.voice.forEach {
            require(it.roleId in roles)
            val name = it.audioPath?.takeIf { name -> name.matches(Regex("[a-f0-9]{64}\\.audio")) }
            val valid = name != null && stagedAudio != null && publishedAudio != null && java.io.File(stagedAudio, name).let { f -> f.isFile && f.length() in 1L..10485760L }
            db.dao().insertVoice(it.copy(audioPath = if (valid) java.io.File(publishedAudio, name!!).absolutePath else null,
                status = if (valid) "READY" else "TEXT_ONLY"))
        }
        require(archive.voiceReferences.map { it.messageId }.distinct().size == archive.voiceReferences.size)
        archive.voiceReferences.forEach { ref ->
            require(ref.roleId in roles && archive.voice.any { it.id == ref.voiceId && it.roleId == ref.roleId })
            db.dao().putVoiceReference(ref)
        }
        LifeWorldRepository(db).importAll(archive.worlds, roles)
        LifeMediaRepository(db).restore(archive.photos, archive.web, roles, stagedImages)
    }
    /** Explicit user reset only. Current-day uncertain billing remains, and callbacks lose their epoch. */
    suspend fun resetSimulation(role: String): List<LifeVoice> = db.withTransaction {
        val state=read(role)
        val voices=db.dao().allVoice().filter { it.roleId==role }
        val oldWorld=LifeWorldRepository(db).read(role)
        val today=java.time.Instant.now().atZone(java.time.ZoneId.of(state.configuration.zoneId)).toLocalDate().toString()
        LifeMediaRepository(db).reset(role,today)
        db.worldDao().clearRole(role)
        db.dao().clearRoleVoices(role)
        db.dao().clearRoleVoiceReferences(role)
        db.dao().clearPastRuns(role,today)
        db.dao().clearRunInputs(role)
        val nextMeta=LifeWorldMeta(role,version=oldWorld.meta.version+1,configuration=oldWorld.meta.configuration)
        LifeWorldRepository(db).write(LifeWorldSave.empty(role),LifeWorldSave.empty(role).copy(meta=nextMeta))
        write(EventEngine.clear(state).copy(configVersion=state.configVersion+1,
            configuration=state.configuration.copy(worldVersion=nextMeta.version),
            joint=state.joint.copy(items=emptyList(),candidates=emptyList(),cursor=state.joint.sequence,pendingSince=null)))
        voices
    }
    suspend fun markVoiceRead(id: String, read: Boolean) = db.withTransaction {
        db.dao().voice(id)?.let { db.dao().updateVoice(it.copy(read = read)) }
    }
    suspend fun clearVoiceAudio(id: String): String? = db.withTransaction {
        val voice = db.dao().voice(id) ?: return@withTransaction null
        db.dao().updateVoice(voice.copy(audioPath = null, status = "TEXT_ONLY"))
        voice.audioPath
    }
    suspend fun snapshot(roleId: String, now: Long): String = db.withTransaction {
        // Foreground snapshots never load full-history joint indexes or evidence bodies.
        val state = db.dao().state(roleId)?.let { json.decodeFromString<LifeState>(it.payload) } ?: LifeState(roleId)
        if (!state.enabled) return@withTransaction ""
        val advanced = EventEngine.advance(state, now)
        // A foreground read must not commit event status ahead of the atomic world settlement.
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
                val worldRepository = LifeWorldRepository(db)
                val world = worldRepository.read(old.roleId)
                val settled = LifeWorldEngine.advance(old, world, now)
                if (world != settled.world) worldRepository.write(world, settled.world)
                val advanced = settled.life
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
        val used = db.dao().runs(run.roleId, run.day).filter { it.status != "REJECTED" && it.mode.startsWith("FAST_") == run.mode.startsWith("FAST_") }
        if (used.size >= dailyCalls || used.sumOf { (it.actualTokens ?: it.reservedTokens).toLong() } + run.reservedTokens > dailyTokens) return@withTransaction false
        require(run.purpose in setOf("SIMULATION", "DIAGNOSTIC"))
        if (run.mode == "FAST_DAY" && run.purpose == "SIMULATION") {
            if (run.retryOf == null) {
                if (used.any { it.mode == run.mode && it.purpose == "SIMULATION" }) return@withTransaction false
            } else {
                val parent = db.dao().run(run.retryOf) ?: return@withTransaction false
                if (!canRetry(parent, run.roleId, run.day, run.epoch, run.configVersion) ||
                    used.any { it.retryOf == parent.id || (it.mode == "FAST_DAY" && it.purpose == "SIMULATION" && it.status == "COMPLETED") } ||
                    run.privateInput != parent.privateInput) return@withTransaction false
                if (parent.status == "RESERVED") db.dao().update(parent.copy(status = "FAILED", errorCode = "LEGACY_UNKNOWN",
                    errorDetail = "用户显式选择一次恢复；旧版结果未知，原预留未释放。", finishedAt = System.currentTimeMillis()))
            }
        } else require(run.retryOf == null)
        db.dao().insert(run)
        true
    }
    suspend fun complete(runId: String, actualTokens: Int, events: List<LifeEvent>, monthlySummary: String? = null,
        opportunities: List<LifeOpportunity> = emptyList(), evaluation: ExperienceDecision? = null,
        jointItems: List<JointItem> = emptyList(), jointResults: List<JointClassification> = emptyList(),
        jointThroughSequence: Long? = null, voiceText: String? = null,
        worldCommands: List<LifeWorldCommand> = emptyList(), worldBindings: List<LifeEventBinding> = emptyList(),
        deliveries: List<LifeDeliveryPlan> = emptyList(), followUpProposals: List<LifeFollowUpProposal> = emptyList(),
        followUpDecisions: List<LifeFollowUpDecision> = emptyList(), followUpResponses: List<LifeFollowUpResponse> = emptyList(),
        photoDecisions: List<LifePhotoDecision> = emptyList(), webSearches: List<LifeWebIntent> = emptyList()): Boolean = db.withTransaction {
        require(actualTokens >= 0)
        val run = db.dao().run(runId) ?: return@withTransaction false
        if (run.status !in setOf("RESERVED", "RUNNING", "RECEIVED")) return@withTransaction false
        var state = read(run.roleId)
        val valid = state.enabled && state.epoch == run.epoch && state.configVersion == run.configVersion
        if (run.purpose == "DIAGNOSTIC") require(events.isEmpty() && monthlySummary == null && opportunities.isEmpty() &&
            evaluation == null && jointItems.isEmpty() && jointResults.isEmpty() && jointThroughSequence == null && voiceText == null &&
            worldCommands.isEmpty() && worldBindings.isEmpty() && deliveries.isEmpty() && followUpProposals.isEmpty() && followUpDecisions.isEmpty() && followUpResponses.isEmpty() && photoDecisions.isEmpty() && webSearches.isEmpty())
        if (valid && run.purpose != "DIAGNOSTIC") {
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
            if (run.mode == "FAST_DAY" && run.purpose == "SIMULATION") state = state.copy(lastPlannedDay = run.day)
            if (monthlySummary != null) {
                require(run.mode == "FAST_MONTH" && monthlySummary.length in 1..2000 && events.isEmpty())
                state = state.copy(monthlySummary = monthlySummary)
            }
            val followAcceptIds = followUpDecisions.filter { it.action == "ACCEPT" }.map { it.offerId + ":accepted" }.toSet()
            events.filter { it.id !in followAcceptIds }.forEach { event ->
                if (event.sharedBackground && state.events.none { it.id == event.id })
                    require(run.mode == "MAIN_ACTION" && state.configuration.sharedBackgroundEnabled &&
                        state.configuration.sharedBackgroundCoLocated && event.outcome == null)
                state = EventEngine.acceptPlannedEvent(state, run.epoch, run.configVersion, event)
            }
            if (worldCommands.isNotEmpty() || worldBindings.isNotEmpty() || deliveries.isNotEmpty() || followUpProposals.isNotEmpty() || followUpDecisions.isNotEmpty() || followUpResponses.isNotEmpty()) {
                require(followUpProposals.isEmpty() && followUpResponses.isEmpty() || run.mode == "FAST_DAY")
                require(followUpDecisions.isEmpty() || run.mode == "MAIN_ACTION")
                require(worldCommands.isEmpty() || run.mode == "MAIN_ACTION")
                require(deliveries.isEmpty() || run.mode == "FAST_DAY")
                require(worldBindings.isEmpty() || run.mode in setOf("MAIN_ACTION", "FAST_DAY"))
                val worldRepository = LifeWorldRepository(db)
                val oldWorld = worldRepository.read(run.roleId)
                val now = System.currentTimeMillis()
                var world = LifeWorldCommands.apply(oldWorld, worldCommands, run.id, now)
                world = LifeWorldCommands.deliveries(world, deliveries, now)
                val followed = LifeFollowUpTransactions.apply(state, world, run.id, events, followUpProposals, followUpDecisions, followUpResponses, now)
                state = followed.life
                world = LifeWorldEngine.bind(state, followed.world, worldBindings)
                if (world != oldWorld) worldRepository.write(oldWorld, world)
                state = state.copy(nextWorldBoundary = LifeWorldEngine.nextBoundary(world, now))
            }
            val seed = runCatching { json.parseToJsonElement(run.privateInput).let { (it as? kotlinx.serialization.json.JsonObject)?.get("photoSeed")?.toString()?.toLongOrNull() } }.getOrNull() ?: 0L
            LifeMediaRepository(db).submit(state,run.id,seed,photoDecisions,webSearches,run.mode,System.currentTimeMillis())
            write(state)
        }
        val knownUsage = if (run.status == "RECEIVED" || !valid) run.actualTokens else actualTokens
        db.dao().update(run.copy(actualTokens = knownUsage, finishedAt = System.currentTimeMillis(), status = if (valid) "COMPLETED" else "STALE"))
        valid
    }

    suspend fun startRun(id: String, modelId: String, modelName: String, providerId: String, inputBytes: Int, outputLimit: Int,
        reasoningLevel: String? = null) = db.withTransaction {
        val run = db.dao().run(id) ?: error("Unknown life run")
        require(run.status == "RESERVED")
        db.dao().update(run.copy(status = "RUNNING", startedAt = System.currentTimeMillis(), modelId = modelId,
            modelName = modelName, providerId = providerId, inputBytes = inputBytes, outputLimit = outputLimit, reasoningLevel = reasoningLevel))
    }
    /** Persist known billing/response identity BEFORE any output schema/route validation. */
    suspend fun receiveRun(id: String, requestId: String?, prompt: Int?, completion: Int?, responseId: String? = null,
        responseModel: String? = null, finishReason: String? = null, httpStatus: Int? = null, reportedTotal: Int? = null) = db.withTransaction {
        val run = db.dao().run(id) ?: error("Unknown life run")
        require(run.status == "RUNNING")
        require((prompt == null || prompt >= 0) && (completion == null || completion >= 0))
        require(httpStatus == null || httpStatus in 200..299)
        require(reportedTotal==null || reportedTotal>=0)
        val componentTotal=if(prompt!=null && completion!=null)prompt.toLong()+completion else 0L
        val actual=maxOf(componentTotal,(reportedTotal ?: 0).toLong()).takeIf { it>0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
        db.dao().update(run.copy(status = "RECEIVED", requestId = requestId?.take(200), promptTokens = prompt,
            completionTokens = completion, actualTokens = actual, responseId = responseId?.take(200), responseModel = responseModel?.take(200),
            httpStatus = httpStatus, finishReason = finishReason?.takeIf { it in setOf("stop", "length", "tool_calls", "function_call", "content_filter",
                "end_turn", "max_tokens", "stop_sequence", "tool_use", "pause_turn", "refusal", "safety", "recitation", "unknown") } ?: finishReason?.let { "other" }))
    }
    suspend fun failRun(id: String, code: String, detail: String, httpStatus: Int? = null, requestId: String? = null) = db.withTransaction {
        require(code.matches(Regex("[A-Z_]{1,60}")) && detail.length <= 300)
        val run = db.dao().run(id) ?: return@withTransaction
        if (run.status !in setOf("RESERVED", "RUNNING", "RECEIVED")) return@withTransaction
        db.dao().update(run.copy(status = "FAILED", finishedAt = System.currentTimeMillis(), errorCode = code, errorDetail = detail,
            httpStatus = httpStatus ?: run.httpStatus, requestId = requestId?.take(200) ?: run.requestId))
    }
    suspend fun reservationRejection(run: LifeRun,calls: Int,tokens: Int): Pair<String,String> = db.withTransaction {
        val state=read(run.roleId)
        val used=db.dao().runs(run.roleId,run.day).filter { it.status!="REJECTED" && it.mode.startsWith("FAST_")==run.mode.startsWith("FAST_") }
        val spent=used.sumOf { (it.actualTokens ?: it.reservedTokens).toLong() }
        when {
            !state.enabled || state.epoch!=run.epoch || state.configVersion!=run.configVersion -> "STATE_CHANGED" to "角色已暂停或配置版本/epoch已变化；未发出请求。"
            used.size>=calls -> "CALL_BUDGET_EXHAUSTED" to ("调用已用"+used.size+"/"+calls+"，失败和独立测试均计入；未发出请求。")
            spent+run.reservedTokens>tokens -> "TOKEN_BUDGET_EXHAUSTED" to ("Token已用"+spent+"/"+tokens+"，本次需预留"+run.reservedTokens+"；原未知预留未释放，未发出请求。")
            else -> "BUDGET_OR_STATE_REJECTED" to "已有同任务、当日完成记录或恢复资格已变；未重复发出请求。"
        }
    }
    suspend fun rejectRun(run: LifeRun, code: String,detail: String?=null) = db.withTransaction {
        require(code in setOf("CONFIG_INVALID", "BUDGET_OR_STATE_REJECTED","STATE_CHANGED","CALL_BUDGET_EXHAUSTED","TOKEN_BUDGET_EXHAUSTED"))
        if (db.dao().run(run.id) == null) db.dao().insert(run.copy(status = "REJECTED", actualTokens = 0,
            createdAt = System.currentTimeMillis(), finishedAt = System.currentTimeMillis(), errorCode = code,
            errorDetail = (detail ?: "请求未发出；检查模型配置、预算或角色版本。此条不占用付费预算，不释放其他调用的预留。").take(300)))
    }
    /** Deterministic reconciliation only. Never release uncertain billing or replay a model request. */
    suspend fun expireRuns(now: Long) = db.withTransaction {
        db.dao().allRuns().filter { run ->
            val started = run.startedAt ?: run.createdAt
            val limit = if (run.status == "RECEIVED") 12 * 60000L else 3 * 60000L
            started > 0 && run.status in setOf("RESERVED", "RUNNING", "RECEIVED") && now - started > limit
        }.forEach { run -> db.dao().update(run.copy(status = "FAILED", finishedAt = now, errorCode = "INTERRUPTED_UNCERTAIN",
            errorDetail = "超出等待期限，可能被系统中断；原结果和费用未确认，不自动重试，未知用量继续占用预留。")) }
    }
    suspend fun recoveryStatus(role: String,parentId: String,now: Long): LifeRecoveryEligibility = db.withTransaction {
        LifeRecoveryPolicy.assess(read(role),db.dao().run(parentId),db.dao().allRuns(),now)
    }
    suspend fun recoveryRejected(role: String,parentId: String,check: LifeRecoveryEligibility,now: Long) = db.withTransaction {
        val state=read(role)
        val row=LifeRun("recovery-rejected:"+role+":"+java.util.UUID.randomUUID(),role,check.day,"FAST_DAY",state.epoch,state.configVersion,
            maxOf(1,check.referenceReserve),actualTokens=0,status="REJECTED",createdAt=now,finishedAt=now,retryOf=parentId,
            errorCode="RECOVERY_"+check.code,errorDetail=check.detail.take(300))
        db.dao().insert(row)
    }
    suspend fun noteRunAudit(id: String,note: String) = db.withTransaction {
        val run=db.dao().run(id) ?: return@withTransaction
        db.dao().update(run.copy(errorDetail=(note.take(180)+"；"+run.errorDetail.orEmpty()).take(300)))
    }
    private fun canRetry(run: LifeRun, role: String, day: String, epoch: Long, config: Long) =
        run.roleId == role && run.day == day && run.epoch == epoch && run.configVersion == config &&
            run.mode == "FAST_DAY" && run.purpose == "SIMULATION" && run.retryOf == null && run.privateInput.isNotBlank() &&
            (run.status == "FAILED" || (run.status == "RESERVED" && run.createdAt == 0L))
    suspend fun retrySource(id: String, role: String, day: String, epoch: Long, config: Long): LifeRun? = db.withTransaction {
        db.dao().run(id)?.takeIf { canRetry(it, role, day, epoch, config) }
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
