package cn.linchuan.life

import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

@Entity(tableName="life_photo")
data class StoredLifePhoto(@PrimaryKey val id: String,val roleId: String,val payload: String)
@Entity(tableName="life_web")
data class StoredLifeWeb(@PrimaryKey val id: String,val roleId: String,val payload: String)
@Dao
interface LifeMediaDao {
    @Query("SELECT * FROM life_photo") suspend fun photos(): List<StoredLifePhoto>
    @Query("SELECT * FROM life_photo WHERE roleId=:role") fun observePhotos(role: String): Flow<List<StoredLifePhoto>>
    @Upsert suspend fun photo(row: StoredLifePhoto)
    @Query("SELECT * FROM life_web") suspend fun web(): List<StoredLifeWeb>
    @Query("SELECT * FROM life_web WHERE roleId=:role") fun observeWeb(role: String): Flow<List<StoredLifeWeb>>
    @Upsert suspend fun web(row: StoredLifeWeb)
    @Query("DELETE FROM life_photo WHERE roleId=:role") suspend fun clearPhotos(role: String)
}
object LifeMediaSchema {
    fun create(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS life_photo (id TEXT NOT NULL PRIMARY KEY, roleId TEXT NOT NULL, payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS life_web (id TEXT NOT NULL PRIMARY KEY, roleId TEXT NOT NULL, payload TEXT NOT NULL)")
    }
}
class LifeMediaRepository(private val db: LifeDatabase) {
    private val json=Json { encodeDefaults=true; ignoreUnknownKeys=true }
    private val dao get()=db.mediaDao()
    suspend fun photos()=dao.photos().map { json.decodeFromString<LifePhoto>(it.payload) }
    suspend fun web()=dao.web().map { json.decodeFromString<LifeWebRecord>(it.payload) }
    private suspend fun put(p: LifePhoto)=dao.photo(StoredLifePhoto(p.id,p.roleId,json.encodeToString(p)))
    private suspend fun put(w: LifeWebRecord)=dao.web(StoredLifeWeb(w.id,w.roleId,json.encodeToString(w)))
    fun visiblePhotos(role: String): Flow<List<LifePhoto>> = dao.observePhotos(role).map { rows -> db.withTransaction {
        val life=life(role) ?: return@withTransaction emptyList()
        rows.map { json.decodeFromString<LifePhoto>(it.payload) }.filter { p -> life.events.any { it.id==p.eventId && it.status==EventStatus.COMPLETED } && p.status!="CANDIDATE" && p.errorCode!="NATIVE_PROBABILITY" }.sortedByDescending { it.simulatedAt }
    } }
    fun browser(role: String)=dao.observeWeb(role).map { rows -> rows.map { json.decodeFromString<LifeWebRecord>(it.payload) }.sortedByDescending { it.createdAt } }
    private suspend fun life(role: String)=db.dao().state(role)?.let { json.decodeFromString<LifeState>(it.payload) }
    /** Independent random seed is persisted in the enclosing run BEFORE any model request. */
    suspend fun candidates(state: LifeState,events: List<LifeEvent>,seed: Long,now: Long): List<LifePhoto> = db.withTransaction {
        if(!state.configuration.media.enabled) return@withTransaction emptyList()
        val existing=photos().filter { it.roleId==state.roleId }
        events.filter { it.category=="ACTIVITY" && it.endsAt>=now-86400000L && it.startsAt<=now+8L*86400000 }.forEach { e ->
            val category=LifeMediaPolicy.category(e)
            val key=e.chainId ?: e.id
            val id=state.roleId+":auto-photo:"+key
            if(existing.none { it.id==id } && photos().none { it.id==id }) {
                val draw=(java.math.BigInteger(LifeMediaPolicy.hash(seed.toString()+":photo:"+key),16).mod(java.math.BigInteger.valueOf(100)).toInt()+1)
                val probability=state.configuration.media.probabilities[category] ?: 0
                put(LifePhoto(id,state.roleId,e.id,state.epoch,draw,category,now,status=if(draw<=probability)"CANDIDATE" else "SKIPPED",
                    errorCode=if(draw<=probability)null else "NATIVE_PROBABILITY",simulatedAt=e.endsAt,placeId=e.placeId,tripId=e.chainId))
            }
        }
        photos().filter { p -> p.roleId==state.roleId && p.epoch==state.epoch && p.status=="CANDIDATE" && events.any { it.id==p.eventId && it.endsAt>=now-86400000L } }.take(16)
    }
    suspend fun submit(state: LifeState,runId: String,seed: Long,decisions: List<LifePhotoDecision>,searches: List<LifeWebIntent>,mode: String,now: Long) = db.withTransaction {
        require(decisions.size<=8 && searches.size<=2)
        require(decisions.all { it.source in setOf("AUTO","MAIN") })
        if(!state.configuration.media.enabled) return@withTransaction
        candidates(state,state.events,seed,now)
        decisions.forEachIndexed { index,d ->
            val e=state.events.find { it.id==d.eventId && it.category=="ACTIVITY" } ?: return@forEachIndexed
            if(LifeMediaPolicy.category(e)=="NONE" && e.photoCategory=="PRIVATE") return@forEachIndexed
            require(d.caption.length<=200)
            if(d.source=="MAIN") {
                require(mode=="MAIN_ACTION")
                require(e.status==EventStatus.COMPLETED && e.endsAt<=now)
                val id=state.roleId+":main-photo:"+(e.chainId ?: e.id)
                if(photos().none { it.id==id || it.roleId==state.roleId && (it.eventId==e.id || e.chainId!=null && it.tripId==e.chainId) && it.status in setOf("PLANNED","FETCHING","SAVED") })
                    put(LifePhoto(id,state.roleId,e.id,state.epoch,0,LifeMediaPolicy.category(e),now,status="PLANNED",source="MAIN",query=d.query,caption=d.caption,simulatedAt=e.endsAt,placeId=e.placeId,tripId=e.chainId))
            } else {
                require(mode=="FAST_DAY")
                val p=photos().find { it.roleId==state.roleId && it.eventId==e.id && it.status=="CANDIDATE" } ?: return@forEachIndexed
                if(d.keep && !LifeMediaPolicy.publicQuery(d.query)) put(p.copy(status="SKIPPED",errorCode="QUERY_PRIVACY_OR_FORMAT"))
                else put(p.copy(status=if(d.keep)"PLANNED" else "SKIPPED",query=if(d.keep)d.query else "",caption=d.caption,errorCode=if(d.keep)null else "MODEL_DECLINED"))
            }
        }
        require(searches.isEmpty() || mode=="MAIN_ACTION")
        searches.forEachIndexed { index,s ->
            if(!LifeMediaPolicy.publicQuery(s.query)) return@forEachIndexed
            if(s.eventId!=null && state.events.none { it.id==s.eventId && it.status==EventStatus.COMPLETED }) return@forEachIndexed
            val day=Instant.ofEpochMilli(now).atZone(ZoneId.of(state.configuration.zoneId)).toLocalDate().toString()
            val id=runId+":web:"+index
            if(web().none { it.id==id })put(LifeWebRecord(id,state.roleId,state.epoch,s.query,"WEB",s.eventId,now,day))
        }
    }
    suspend fun advance(states: List<LifeState>,now: Long) = db.withTransaction {
        photos().forEach { p ->
            val state=states.find { it.roleId==p.roleId } ?: return@forEach
            val event=state.events.find { it.id==p.eventId }
            if(p.status in setOf("CANDIDATE","PLANNED","FETCHING")) {
                when {
                    p.status=="FETCHING" && now-(p.fetchedAt ?: now)>120000 -> put(p.copy(status="FAILED",errorCode="INTERRUPTED_UNCERTAIN"))
                    p.epoch!=state.epoch || !state.enabled || !state.configuration.media.enabled -> put(p.copy(status="CANCELLED",errorCode="CONFIG_CHANGED"))
                    event?.status in setOf(EventStatus.CANCELLED,EventStatus.SKIPPED,EventStatus.FAILED) -> put(p.copy(status="CANCELLED",errorCode="EVENT_CANCELLED"))
                    event==null && now-p.createdAt>86400000 -> put(p.copy(status="CANCELLED",errorCode="EVENT_NOT_COMMITTED"))
                    event!=null && (p.simulatedAt!=event.endsAt || p.placeId!=event.placeId) -> put(p.copy(simulatedAt=event.endsAt,placeId=event.placeId))
                }
            }
        }
        web().filter { it.status=="FETCHING" && now-(it.startedAt ?: it.createdAt)>120000 }.forEach { put(it.copy(status="FAILED",errorCode="INTERRUPTED_UNCERTAIN")) }
    }
    suspend fun claimPhoto(id: String,now: Long): LifePhoto? = db.withTransaction {
        val p=photos().find { it.id==id } ?: return@withTransaction null
        val s=life(p.roleId) ?: return@withTransaction null
        if(!LifeMediaPolicy.eligible(s,p,now)) return@withTransaction null
        if(now-(if(p.source=="MAIN")p.createdAt else p.simulatedAt)>86400000) { put(p.copy(status="SKIPPED",errorCode="EXPIRED_NO_CATCHUP"));return@withTransaction null }
        p.copy(status="FETCHING",fetchedAt=now).also { put(it) }
    }
    suspend fun activePhoto(id: String,now: Long): Boolean = db.withTransaction {
        val p=photos().find { it.id==id && it.status=="FETCHING" } ?: return@withTransaction false
        val s=life(p.roleId) ?: return@withTransaction false
        LifeMediaPolicy.eligible(s,p.copy(status="PLANNED"),now) && s.events.any { it.id==p.eventId && it.endsAt==p.simulatedAt }
    }
    suspend fun finishPhoto(value: LifePhoto): Boolean = db.withTransaction {
        val old=photos().find { it.id==value.id } ?: return@withTransaction false
        val s=life(value.roleId) ?: return@withTransaction false
        if(old.status!="FETCHING" || !s.enabled || s.epoch!=value.epoch || !s.configuration.media.enabled ||
            s.events.none { it.id==value.eventId && it.status==EventStatus.COMPLETED && it.endsAt==value.simulatedAt }) return@withTransaction false
        require(value.status in setOf("SAVED","SKIPPED","FAILED"))
        if(value.status=="SAVED")require(value.hash?.matches(Regex("[a-f0-9]{64}"))==true && value.fileName==value.hash+".image" &&
            value.license?.isNotBlank()==true && value.originalPage?.let { LifeMediaPolicy.publicUrl(it) }==true && value.imageUrl?.let { LifeMediaPolicy.publicUrl(it) }==true)
        put(value);true
    }
    /** Reservation and cache lookup are atomic; failure/unknown usage never releases a paid request. */
    suspend fun reserve(request: LifeWebRecord,config: LifeMediaConfiguration,service: String,now: Long,diagnostic: Boolean=false): LifeWebRecord? = db.withTransaction {
        val s=life(request.roleId) ?: return@withTransaction null
        if(!config.enabled || s.epoch!=request.epoch || !diagnostic && !s.enabled || !LifeMediaPolicy.publicQuery(request.query)) return@withTransaction null
        val old=web().find { it.id==request.id }
        if(old!=null && old.status!="PLANNED") return@withTransaction old.takeIf { it.status=="CACHED" }
        val key=LifeMediaPolicy.cacheKey(request.query,request.kind,service,config)
        val records=web()
        val cached=records.findLast { config.cacheHours>0 && it.roleId==request.roleId && it.status=="COMPLETED" && it.cacheKey==key && now-it.createdAt in 0..config.cacheHours*3600000L }
        if(cached!=null) return@withTransaction request.copy(status="CACHED",cacheKey=key,reservedCredits=0,actualCredits=0,provider=service,results=cached.results,images=cached.images,cachedFrom=cached.id).also { put(it) }
        val chargeDay=Instant.ofEpochMilli(now).atZone(ZoneId.of(s.configuration.zoneId)).toLocalDate().toString()
        val charged=records.filter { it.roleId==request.roleId && it.status in setOf("FETCHING","COMPLETED","FAILED") }
        val daily=charged.filter { it.day==chargeDay };val monthly=charged.filter { it.day.take(7)==chargeDay.take(7) }
        if(daily.size>=config.dailyQueries || monthly.size>=config.monthlyQueries || daily.sumOf { (it.actualCredits ?: it.reservedCredits).toLong() }+1>config.dailyCredits || monthly.sumOf { (it.actualCredits ?: it.reservedCredits).toLong() }+1>config.monthlyCredits) {
            put(request.copy(status="SKIPPED",errorCode="BUDGET_EXHAUSTED"));return@withTransaction null
        }
        request.copy(status="FETCHING",provider=service,cacheKey=key,day=chargeDay,startedAt=now).also { put(it) }
    }
    suspend fun finishWeb(record: LifeWebRecord): Boolean = db.withTransaction {
        val old=web().find { it.id==record.id } ?: return@withTransaction false
        val s=life(record.roleId) ?: return@withTransaction false
        if(old.status!="FETCHING" || old.epoch!=record.epoch) return@withTransaction false
        val valid=(s.enabled || record.kind.startsWith("TEST")) && s.epoch==record.epoch && s.configuration.media.enabled
        put(if(valid)record.copy(finishedAt=System.currentTimeMillis()) else old.copy(status="FAILED",errorCode="STALE_CALLBACK",
            actualCredits=record.actualCredits ?: old.actualCredits, requestId=record.requestId ?: old.requestId,
            finishedAt=System.currentTimeMillis(),results=emptyList(),images=emptyList()))
        valid
    }
    suspend fun cancelPending(id: String,reason: String) = db.withTransaction {
        web().find { it.id==id && it.status=="PLANNED" }?.let { put(it.copy(status="SKIPPED",errorCode=reason)) }
    }
    suspend fun editCaption(role: String,id: String,caption: String) = db.withTransaction {
        require(caption.length<=200)
        photos().find { it.id==id && it.roleId==role }?.let { put(it.copy(caption=caption)) }
    }
    suspend fun clearCache(role: String): List<String> = db.withTransaction {
        val names=photos().filter { it.roleId==role }.mapNotNull { it.fileName }
        photos().filter { it.roleId==role }.forEach { put(it.copy(fileName=null,status=if(it.status=="SAVED")"SKIPPED" else it.status,errorCode=if(it.status=="SAVED")"CACHE_CLEARED" else it.errorCode)) }
        names
    }
    suspend fun reset(role: String,day: String) = db.withTransaction {
        dao.clearPhotos(role)
        web().filter { it.roleId==role }.forEach { put(it.copy(status=if(it.status=="PLANNED")"CANCELLED" else it.status,query="",results=emptyList(),images=emptyList())) }
    }
    suspend fun restore(photos: List<LifePhoto>,web: List<LifeWebRecord>,roles: Set<String>,files: java.io.File?) {
        require(photos.map { it.id }.distinct().size==photos.size && web.map { it.id }.distinct().size==web.size)
        photos.forEach { p ->
            require(p.roleId in roles)
            val name=p.fileName?.takeIf { it.matches(Regex("[a-f0-9]{64}\\.image")) }
            val valid=name!=null && files!=null && java.io.File(files,name).let { f -> f.isFile && f.length() in 1L..10485760L && p.hash==LifeMediaPolicy.hashBytes(f.readBytes()) }
            put(p.copy(fileName=if(valid)name else null,status=if(valid)"SAVED" else "SKIPPED",errorCode=if(valid)null else "RESTORED_NO_ASSET"))
        }
        web.forEach { w -> require(w.roleId in roles);put(if(w.status in setOf("FETCHING","PLANNED"))w.copy(status="FAILED",errorCode="RESTORED_UNCERTAIN") else w) }
    }
}
