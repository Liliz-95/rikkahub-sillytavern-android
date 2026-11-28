package me.rerere.rikkahub.data.ai

import android.content.Context
import cn.linchuan.life.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.search.*
import org.koin.core.context.GlobalContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.*
import okhttp3.Request

/** Called only by the existing worker. No screen collector, model request, timer or extra wake. */
class LifeMediaProcessor(private val context: Context) {
    private val db=LifeDatabase.get(context)
    private val repository=LifeMediaRepository(db)
    private fun service(settings: Settings,id: String)=settings.searchServices.filterIsInstance<SearchServiceOptions.TavilyOptions>()
        .let { list -> if(id.isBlank())list.firstOrNull() else list.find { it.id.toString()==id } }
    suspend fun query(state: LifeState,intent: LifeWebRecord,settings: Settings,diagnostic: Boolean=false): LifeWebRecord? {
        val config=state.configuration.media
        val selected=service(settings,if(intent.kind in setOf("IMAGE","TEST_IMAGE"))config.imageServiceId else config.webServiceId) ?: return null
        if(selected.apiKey.isBlank())return null
        val request=repository.reserve(intent,config,"Tavily:"+selected.id,System.currentTimeMillis(),diagnostic) ?: return null
        if(request.status=="CACHED")return request
        val completed=try {
            val result=withTimeout(config.timeoutSeconds*1000L) { BackgroundTavily.search(request.query,selected,if(intent.kind in setOf("IMAGE","TEST_IMAGE"))config.imageBaseUrl.ifBlank { config.baseUrl } else config.baseUrl,intent.kind in setOf("IMAGE","TEST_IMAGE"),config.language,config.country,config.safeSearch,config.timeoutSeconds) }
            request.copy(status="COMPLETED",requestId=result.requestId,actualCredits=result.credits,
                results=result.sources.map { LifeWebSource(it.title,it.url,it.summary) },images=result.images.map { LifeImageSource(it.url,it.originalPage,"Tavily") })
        } catch(cancelled: CancellationException) {
            withContext(NonCancellable) { repository.finishWeb(request.copy(status="FAILED",errorCode="CANCELLED_UNCERTAIN")) };throw cancelled
        } catch(e: Exception) {
            val http=Regex("SEARCH_HTTP_([0-9]{3})").find(e.message.orEmpty())?.groupValues?.get(1)
            request.copy(status="FAILED",errorCode=if(http!=null)"PROVIDER_HTTP_"+http else "NETWORK_OR_RESPONSE_UNCERTAIN")
        }
        return if(repository.finishWeb(completed))completed else null
    }
    suspend fun test(role: String,images: Boolean=false): String {
        val state=LifeRepository(db).states.first().firstOrNull { it.roleId==role } ?: return "先配置此角色的生活服务。"
        val now=System.currentTimeMillis();val day=Instant.ofEpochMilli(now).atZone(ZoneId.of(state.configuration.zoneId)).toLocalDate().toString()
        val settings=GlobalContext.get().get<SettingsStore>().settingsFlow.first()
        val result=query(state,LifeWebRecord("test:"+role+":"+now,role,state.epoch,"public museum exhibition",if(images)"TEST_IMAGE" else "TEST",null,now,day),settings,true)
        return result?.let { it.status+" · "+(it.errorCode ?: "返回 "+it.results.size+" 条真实来源、"+it.images.size+" 个有出处图片链接；占用同一搜索预算") } ?: "服务未配置、未启用或预算不足；没有发送请求。"
    }
    suspend fun process(states: List<LifeState>,now: Long) {
        repository.advance(states,now)
        val settings=GlobalContext.get().get<SettingsStore>().settingsFlow.first()
        states.filter { it.enabled && it.configuration.media.enabled }.forEach { state ->
            repository.web().filter { it.roleId==state.roleId && it.status=="PLANNED" }.take(2).forEach { record ->
                if(now-record.createdAt>86400000) {
                    // Expired work is terminally recorded by the same bounded reservation route, never replayed in a flood.
                    val expired=record.copy(query="expired request")
                    repository.cancelPending(expired.id,"EXPIRED_NO_CATCHUP")
                } else if(query(state,record,settings)==null)repository.cancelPending(record.id,"SERVICE_MISSING_OR_BUDGET")
            }
            repository.photos().filter { it.roleId==state.roleId && LifeMediaPolicy.eligible(state,it,now) }.take(2).forEach { candidate ->
                val claimed=repository.claimPhoto(candidate.id,now) ?: return@forEach
                val result=try { fetchPhoto(state,claimed,settings,now) }
                catch(cancelled: CancellationException) {
                    withContext(NonCancellable) { repository.finishPhoto(claimed.copy(status="FAILED",errorCode="CANCELLED_UNCERTAIN")) };throw cancelled
                } catch(_: Exception) { claimed.copy(status="FAILED",errorCode="IMAGE_NETWORK_OR_FORMAT") }
                if(!repository.finishPhoto(result))result.fileName?.let { name -> if(repository.photos().none { it.fileName==name })safeImageFile(name)?.delete() }
            }
        }
    }
    private suspend fun fetchPhoto(state: LifeState,photo: LifePhoto,settings: Settings,now: Long): LifePhoto {
        val config=state.configuration.media
        if(!LifeMediaPolicy.publicQuery(photo.query))return photo.copy(status="SKIPPED",errorCode="QUERY_PRIVACY_OR_FORMAT")
        val day=Instant.ofEpochMilli(now).atZone(ZoneId.of(state.configuration.zoneId)).toLocalDate().toString()
        var images=emptyList<LifeImageSource>()
        if(photo.placeId!=null) {
            val amap=AmapLifeService(context)
            if(!amap.configured())return photo.copy(status="SKIPPED",errorCode="AMAP_KEY_MISSING")
            if(config.amapPhotoRights.isNotBlank()) {
                val intent=LifeWebRecord(photo.id+":amap",state.roleId,state.epoch,photo.query,"AMAP_IMAGE",photo.eventId,now,day)
                val reserved=repository.reserve(intent,config,"Amap",now)
                if(reserved!=null) {
                    if(reserved.status=="CACHED")images=reserved.images else {
                        try {
                            images=amap.photos(requireNotNull(photo.placeId)).filter { LifeMediaPolicy.publicUrl(it) }.map { LifeImageSource(it,"https://www.amap.com/detail/"+photo.placeId,"Amap",config.amapPhotoRights,"高德POI地点资料图") }
                            repository.finishWeb(reserved.copy(status="COMPLETED",images=images,actualCredits=0))
                        } catch(cancelled: CancellationException) { repository.finishWeb(reserved.copy(status="FAILED",errorCode="CANCELLED_UNCERTAIN"));throw cancelled }
                        catch(_: Exception) { repository.finishWeb(reserved.copy(status="FAILED",errorCode="AMAP_REQUEST_FAILED")) }
                    }
                }
            }
        }
        if(images.isEmpty()) {
            val result=query(state,LifeWebRecord(photo.id+":image",state.roleId,state.epoch,photo.query,"IMAGE",photo.eventId,now,day),settings)
                ?: return photo.copy(status="SKIPPED",errorCode="SERVICE_MISSING_OR_BUDGET")
            if(result.status !in setOf("COMPLETED","CACHED"))return photo.copy(status="FAILED",errorCode=result.errorCode ?: "SEARCH_FAILED")
            images=result.images
        }
        val source=images.firstOrNull { image -> image.license!=null || config.authorizedImageHosts[java.net.URI(image.url).host]!=null }
            ?: return photo.copy(status="SKIPPED",errorCode=if(images.isEmpty())"NO_SOURCED_IMAGE" else "LICENSE_UNKNOWN",
                originalPage=images.firstOrNull()?.originalPage,provider=images.firstOrNull()?.provider)
        val license=source.license ?: config.authorizedImageHosts.getValue(java.net.URI(source.url).host)
        if(!repository.activePhoto(photo.id,System.currentTimeMillis()))return photo.copy(status="SKIPPED",errorCode="STALE_CALLBACK")
        return withContext(Dispatchers.IO) {
            var mime: String? = null
            val bytes=BackgroundPublicNetwork.client(config.timeoutSeconds).newCall(Request.Builder().url(source.url).build()).execute().use { response ->
                check(response.isSuccessful)
                mime=response.body.contentType()?.toString()?.substringBefore(';')
                require(mime in setOf("image/jpeg","image/png","image/webp"))
                BackgroundPublicNetwork.bytes(response.body,config.maxImageBytes)
            }
            val (name,hash)=LifeImageFiles.save(File(context.filesDir,"life-images"),bytes,mime,config.maxImageBytes)
            photo.copy(status="SAVED",fetchedAt=now,originalPage=source.originalPage,imageUrl=source.url,provider=source.provider,
                license=license,attribution=source.attribution ?: "用户已记录授权依据："+license,hash=hash,fileName=name)
        }
    }
    fun safeImageFile(name: String): File? {
        if(!name.matches(Regex("[a-f0-9]{64}\\.image")))return null
        val root=File(context.filesDir,"life-images").canonicalFile
        return File(root,name).canonicalFile.takeIf { it.parentFile==root }
    }
}
