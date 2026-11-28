package cn.linchuan.life

import kotlinx.serialization.Serializable
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

@Serializable
data class LifeMediaConfiguration(
    val enabled: Boolean = false, val webServiceId: String = "", val imageServiceId: String = "",
    val baseUrl: String = "https://api.tavily.com", val imageBaseUrl: String = "", val dailyQueries: Int = 3, val monthlyQueries: Int = 60,
    val dailyCredits: Int = 3, val monthlyCredits: Int = 60, val timeoutSeconds: Int = 20,
    val language: String = "zh", val country: String = "", val safeSearch: Boolean = true,
    val cacheHours: Int = 24, val maxImageBytes: Int = 5242880,
    val authorizedImageHosts: Map<String,String> = emptyMap(), val amapPhotoRights: String = "",
    val probabilities: Map<String,Int> = mapOf("WORK" to 0,"EXERCISE" to 5,"FRIEND_MEAL" to 20,
        "BUSINESS_TRIP" to 50,"CONFERENCE" to 40,"EXHIBITION" to 70,"SHARED_TRAVEL" to 80,"HOME" to 10)
) {
    init {
        require(dailyQueries in 0..100 && monthlyQueries in 0..3000 && dailyCredits in 0..300 && monthlyCredits in 0..9000)
        require(timeoutSeconds in 5..60 && cacheHours in 0..168 && maxImageBytes in 1024..10485760)
        require(language.matches(Regex("[a-z-]{2,12}")) && country.length<=50)
        require(probabilities.size<=20 && probabilities.values.all { it in 0..100 })
        require(authorizedImageHosts.size<=30 && authorizedImageHosts.all { (h,v) -> h.matches(Regex("[a-z0-9.-]+")) && v.length in 10..500 })
        require(imageBaseUrl.isBlank() || LifeMediaPolicy.publicUrl(imageBaseUrl) && URI(imageBaseUrl).rawQuery==null && URI(imageBaseUrl).fragment==null)
        require(amapPhotoRights.length<=500 && LifeMediaPolicy.publicUrl(baseUrl) && URI(baseUrl).rawQuery==null && URI(baseUrl).fragment==null)
    }
}

@Serializable
data class LifePhotoDecision(val eventId: String? = null,val sourceActivityIndex: Int? = null,
    val keep: Boolean = false,val query: String = "",val caption: String = "",val source: String = "AUTO")
@Serializable
data class LifeWebIntent(val query: String,val eventId: String? = null)
@Serializable
data class LifePhoto(val id: String,val roleId: String,val eventId: String,val epoch: Long,val draw: Int,
    val category: String,val createdAt: Long,val status: String = "CANDIDATE",val source: String = "AUTO",
    val query: String = "",val caption: String = "",val errorCode: String? = null,val fetchedAt: Long? = null,
    val originalPage: String? = null,val imageUrl: String? = null,val provider: String? = null,
    val license: String? = null,val attribution: String? = null,val hash: String? = null,val fileName: String? = null,
    val simulatedAt: Long = 0,val placeId: String? = null,val tripId: String? = null)
@Serializable
data class LifeWebRecord(val id: String,val roleId: String,val epoch: Long,val query: String,val kind: String,
    val eventId: String?,val createdAt: Long,val day: String,val status: String = "PLANNED",
    val startedAt: Long? = null,val finishedAt: Long? = null,
    val cacheKey: String = "",val reservedCredits: Int = 1,val actualCredits: Int? = null,
    val provider: String = "",val requestId: String? = null,val results: List<LifeWebSource> = emptyList(),
    val images: List<LifeImageSource> = emptyList(),val errorCode: String? = null,val cachedFrom: String? = null)
@Serializable
data class LifeWebSource(val title: String,val url: String,val summary: String)
@Serializable
data class LifeImageSource(val url: String,val originalPage: String,val provider: String,val license: String? = null,val attribution: String? = null)

object LifeMediaPolicy {
    fun hashBytes(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }
    fun hash(value: String) = hashBytes(value.toByteArray())
    fun publicUrl(value: String): Boolean = runCatching {
        val u=URI(value); val h=u.host?.lowercase() ?: return false
        u.scheme=="https" && u.userInfo==null && (u.port==-1 || u.port==443) && h.contains('.') &&
            !h.endsWith(".local") && !h.endsWith(".internal") && h!="localhost" && !h.matches(Regex("[0-9.]+")) && !h.contains(':')
    }.getOrDefault(false)
    fun publicQuery(value: String): Boolean = value.length in 2..120 && !value.contains('\n') &&
        !Regex("(?i)(https?://|@|api[_ -]?key|bearer |\\d{7,}|\\d{1,3}\\.\\d{3,}|病历|经期|月经|私密|身份证|我家地址|用户地址|聊天记录|user address|medical record)").containsMatchIn(value)
    fun category(event: LifeEvent): String {
        if(event.category!="ACTIVITY" || event.photoCategory=="PRIVATE") return "NONE"
        if(event.photoCategory in setOf("WORK","EXERCISE","FRIEND_MEAL","BUSINESS_TRIP","CONFERENCE","EXHIBITION","SHARED_TRAVEL","HOME")) return event.photoCategory
        return when(event.title) { "工作安排","会议" -> "WORK"; "运动" -> "EXERCISE"; else -> "NONE" }
    }
    fun eligible(life: LifeState,photo: LifePhoto,now: Long): Boolean {
        val event=life.events.find { it.id==photo.eventId } ?: return false
        return life.enabled && life.configuration.media.enabled && life.epoch==photo.epoch &&
            event.status==EventStatus.COMPLETED && event.endsAt<=now && photo.status=="PLANNED"
    }
    fun groups(photo: LifePhoto,zone: String): Set<String> = setOfNotNull(
        Instant.ofEpochMilli(photo.simulatedAt).atZone(ZoneId.of(zone)).toLocalDate().toString().take(7),
        photo.category,photo.tripId?.let { "行程:"+it },photo.placeId?.let { "地点:"+it })
    fun cacheKey(query: String,kind: String,service: String,config: LifeMediaConfiguration) = hash(
        query.trim().lowercase(java.util.Locale.ROOT)+":"+kind+":"+service+":"+(if(kind in setOf("IMAGE","TEST_IMAGE"))config.imageBaseUrl.ifBlank { config.baseUrl } else config.baseUrl)+":"+config.language+":"+config.country+":"+config.safeSearch)
}
